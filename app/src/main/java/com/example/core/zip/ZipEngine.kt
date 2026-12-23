package com.example.core.zip

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile as CommonsZipFile
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipException

data class ExtractedZipEntryMeta(
    val relativePath: String,
    val sizeBytes: Long,
    val compressedBytes: Long,
    val crc32: Long
)

data class ZipImportResult(
    val archiveName: String,
    val archiveSizeBytes: Long,
    val fingerprint: String,
    val workspaceDir: File,
    val entries: List<ExtractedZipEntryMeta>,
    val logs: List<String>
)

object ZipEngine {
    const val MAX_ENTRIES = 10_000
    const val MAX_ENTRY_BYTES = 64L * 1024L * 1024L
    const val MAX_TOTAL_BYTES = 512L * 1024L * 1024L
    const val MAX_COMPRESSION_RATIO = 200.0

    fun sanitizeZipPath(rawName: String): String {
        val normalized = rawName.replace('\\', '/')
        require(normalized.isNotBlank()) { "مسار فارغ داخل الأرشيف." }
        require(!normalized.contains('\u0000')) { "مسار غير صالح يحتوي محرف Null: $rawName" }
        require(!normalized.startsWith("/")) { "مسار مطلق غير مسموح به (ZIP Slip): $rawName" }
        require(!Regex("""^[A-Za-z]:""").containsMatchIn(normalized)) {
            "مسار محرك أقراص غير مسموح به (ZIP Slip): $rawName"
        }
        val segments = normalized.split('/')
        require(segments.none { it == ".." }) { "مسار خروج من المجلد '..' غير مسموح به (ZIP Slip): $rawName" }
        val cleaned = segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
        require(cleaned.isNotEmpty()) { "مسار غير صالح داخل الأرشيف: $rawName" }
        return cleaned
    }

    private fun isDirectoryLikeEntry(rawName: String, isDirectoryFlag: Boolean): Boolean {
        if (isDirectoryFlag) return true
        val norm = rawName.replace('\\', '/')
        if (norm.endsWith("/")) return true
        val stripped = norm.split('/').filter { it.isNotEmpty() && it != "." }
        return stripped.isEmpty()
    }

    fun validateEntryLimits(
        entryCount: Int,
        compressedSize: Long,
        uncompressedSize: Long,
        totalUncompressedSoFar: Long
    ) {
        require(entryCount <= MAX_ENTRIES) {
            "الأرشيف يحتوي على عدد ملفات أكبر من الحد الآمن ($MAX_ENTRIES)."
        }
        require(uncompressedSize <= MAX_ENTRY_BYTES) {
            "أحد الملفات أكبر من الحد الآمن 64 MiB."
        }
        require(totalUncompressedSoFar + uncompressedSize <= MAX_TOTAL_BYTES) {
            "الحجم الإجمالي بعد فك الضغط يتجاوز 512 MiB."
        }
        if (uncompressedSize > 1024L * 1024L && compressedSize >= 0L) {
            val ratio = if (compressedSize == 0L) Double.POSITIVE_INFINITY else uncompressedSize.toDouble() / compressedSize.toDouble()
            require(ratio <= MAX_COMPRESSION_RATIO) {
                "نسبة ضغط الملف مرتفعة بشكل غير آمن؛ احتمال وجود ZIP bomb."
            }
        }
    }

    private fun openZipFileWithCharsetFallback(archiveFile: File, logs: MutableList<String>): CommonsZipFile {
        val candidates = buildList {
            add(StandardCharsets.UTF_8)
            runCatching { java.nio.charset.Charset.forName("Cp437") }.getOrNull()?.let { add(it) }
            add(StandardCharsets.ISO_8859_1)
        }
        var lastError: Exception? = null
        for (charset in candidates) {
            try {
                @Suppress("DEPRECATION")
                val zf = CommonsZipFile(archiveFile, charset.name(), true)
                if (charset != StandardCharsets.UTF_8) {
                    logs.add("تم فتح الأرشيف بترميز أسماء بديل (${charset.name()}) عبر Apache Commons Compress.")
                }
                return zf
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw ZipException(lastError?.message ?: "تعذر فتح ملف ZIP بأي ترميز قياسي.")
    }

    fun extractArchive(
        archiveFile: File,
        archiveName: String,
        targetWorkspaceDir: File,
        onProgress: (processed: Int, total: Int, currentPath: String) -> Unit = { _, _, _ -> }
    ): ZipImportResult {
        val logs = mutableListOf<String>()
        require(archiveFile.exists() && archiveFile.length() > 0L) { "ملف ZIP فارغ أو غير موجود." }

        if (targetWorkspaceDir.exists()) {
            targetWorkspaceDir.deleteRecursively()
        }
        targetWorkspaceDir.mkdirs()

        val canonicalRoot = targetWorkspaceDir.canonicalFile
        val seenPaths = HashSet<String>()
        val entriesMeta = mutableListOf<ExtractedZipEntryMeta>()
        var totalUncompressed = 0L

        try {
            openZipFileWithCharsetFallback(archiveFile, logs).use { zip ->
                val allEntries = zip.entries.toList()
                val fileEntries = allEntries.filter { !isDirectoryLikeEntry(it.name, it.isDirectory) }
                require(fileEntries.isNotEmpty()) { "الأرشيف لا يحتوي أي ملفات." }
                require(fileEntries.size <= MAX_ENTRIES) {
                    "الأرشيف يحتوي على عدد ملفات (${fileEntries.size}) أكبر من الحد الآمن ($MAX_ENTRIES)."
                }
                logs.add("بدء فحص الأرشيف (Commons Compress): $archiveName (${fileEntries.size} ملفاً)")

                fileEntries.forEachIndexed { index, entry ->
                    val safePath = sanitizeZipPath(entry.name)
                    if (!seenPaths.add(safePath)) {
                        logs.add("تجاهل مسار مكرر داخل الأرشيف: $safePath")
                        onProgress(index + 1, fileEntries.size, safePath)
                        return@forEachIndexed
                    }

                    val declaredSize = entry.size
                    val compressedSize = entry.compressedSize
                    if (declaredSize >= 0) {
                        validateEntryLimits(
                            entryCount = entriesMeta.size + 1,
                            compressedSize = compressedSize,
                            uncompressedSize = declaredSize,
                            totalUncompressedSoFar = totalUncompressed
                        )
                    }

                    val destFile = File(targetWorkspaceDir, safePath)
                    val canonicalDest = destFile.canonicalFile
                    require(canonicalDest.path.startsWith(canonicalRoot.path + File.separator)) {
                        "محاولة خروج من مجلد العمل (ZIP Slip): $safePath"
                    }
                    destFile.parentFile?.mkdirs()

                    val crc = CRC32()
                    var actualBytes = 0L
                    try {
                        zip.getInputStream(entry).use { input ->
                            destFile.outputStream().buffered(32 * 1024).use { output ->
                                val buffer = ByteArray(32 * 1024)
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    actualBytes += read
                                    require(actualBytes <= MAX_ENTRY_BYTES) {
                                        "تجاوز الملف $safePath الحد الآمن 64 MiB أثناء فك الضغط."
                                    }
                                    require(totalUncompressed + actualBytes <= MAX_TOTAL_BYTES) {
                                        "تجاوز إجمالي فك الضغط الحد الآمن 512 MiB."
                                    }
                                    crc.update(buffer, 0, read)
                                    output.write(buffer, 0, read)
                                }
                            }
                        }
                    } catch (ze: ZipException) {
                        val msg = ze.message.orEmpty()
                        if (msg.contains("encrypted", ignoreCase = true) || msg.contains("password", ignoreCase = true)) {
                            throw IllegalStateException("الأرشيف مشفر بكلمة مرور أو يستخدم ضغطاً غير مدعوم ($safePath).")
                        }
                        throw IllegalStateException("فشل فك ضغط الملف '$safePath': ${ze.message}")
                    }

                    if (entry.crc != -1L && crc.value != entry.crc) {
                        throw IllegalStateException("فشل التحقق من سلامة CRC32 للملف التالف: $safePath")
                    }

                    totalUncompressed += actualBytes
                    entriesMeta.add(
                        ExtractedZipEntryMeta(
                            relativePath = safePath,
                            sizeBytes = actualBytes,
                            compressedBytes = compressedSize,
                            crc32 = crc.value
                        )
                    )
                    onProgress(index + 1, fileEntries.size, safePath)
                }
            }
        } catch (e: ZipException) {
            // Fallback to streaming ZipInputStream if Central Directory table has non-standard offsets
            logs.add("تعذر الفتح المباشر لجدول الأرشيف (${e.message})؛ جاري المحاولة بالمسح التسلسلي…")
            targetWorkspaceDir.deleteRecursively()
            targetWorkspaceDir.mkdirs()
            seenPaths.clear()
            entriesMeta.clear()
            totalUncompressed = 0L
            extractViaStreamFallback(
                archiveFile = archiveFile,
                targetWorkspaceDir = targetWorkspaceDir,
                canonicalRoot = canonicalRoot,
                seenPaths = seenPaths,
                entriesMeta = entriesMeta,
                logs = logs,
                onProgress = onProgress
            )
            require(entriesMeta.isNotEmpty()) {
                "ملف ZIP تالف أو غير صالح (${e.message ?: "لم يُعثر على إدخالات ZIP صالحة"})."
            }
        }

        val fingerprint = computeFingerprint(entriesMeta)
        logs.add("تم استخراج ${entriesMeta.size} ملفاً بنجاح. البصمة: $fingerprint")

        return ZipImportResult(
            archiveName = archiveName,
            archiveSizeBytes = archiveFile.length(),
            fingerprint = fingerprint,
            workspaceDir = targetWorkspaceDir,
            entries = entriesMeta,
            logs = logs
        )
    }

    private fun extractViaStreamFallback(
        archiveFile: File,
        targetWorkspaceDir: File,
        canonicalRoot: File,
        seenPaths: MutableSet<String>,
        entriesMeta: MutableList<ExtractedZipEntryMeta>,
        logs: MutableList<String>,
        onProgress: (processed: Int, total: Int, currentPath: String) -> Unit
    ) {
        var totalUncompressed = 0L
        try {
            ZipArchiveInputStream(
                FileInputStream(archiveFile).buffered(32 * 1024),
                StandardCharsets.UTF_8.name(),
                true,
                true
            ).use { zis ->
                val buffer = ByteArray(32 * 1024)
                var index = 0
                while (true) {
                    val entry: ZipArchiveEntry = zis.nextZipEntry ?: break
                    if (isDirectoryLikeEntry(entry.name, entry.isDirectory)) {
                        continue
                    }
                    val safePath = sanitizeZipPath(entry.name)
                    if (!seenPaths.add(safePath)) {
                        logs.add("تجاهل مسار مكرر أثناء البث: $safePath")
                        continue
                    }
                    index++
                    require(entriesMeta.size + 1 <= MAX_ENTRIES) {
                        "الأرشيف يحتوي على عدد ملفات أكبر من الحد الآمن ($MAX_ENTRIES)."
                    }
                    val destFile = File(targetWorkspaceDir, safePath)
                    val canonicalDest = destFile.canonicalFile
                    require(canonicalDest.path.startsWith(canonicalRoot.path + File.separator)) {
                        "محاولة خروج من مجلد العمل (ZIP Slip): $safePath"
                    }
                    destFile.parentFile?.mkdirs()

                    val crc = CRC32()
                    var actualBytes = 0L
                    destFile.outputStream().buffered(32 * 1024).use { output ->
                        while (true) {
                            val read = zis.read(buffer)
                            if (read <= 0) break
                            actualBytes += read
                            require(actualBytes <= MAX_ENTRY_BYTES) {
                                "تجاوز الملف $safePath الحد الآمن 64 MiB أثناء فك الضغط."
                            }
                            require(totalUncompressed + actualBytes <= MAX_TOTAL_BYTES) {
                                "تجاوز إجمالي فك الضغط الحد الآمن 512 MiB."
                            }
                            crc.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                        }
                    }
                    if (entry.crc != -1L && crc.value != entry.crc) {
                        throw IllegalStateException("فشل التحقق من سلامة CRC32 للملف التالف: $safePath")
                    }
                    totalUncompressed += actualBytes
                    entriesMeta.add(
                        ExtractedZipEntryMeta(
                            relativePath = safePath,
                            sizeBytes = actualBytes,
                            compressedBytes = entry.compressedSize,
                            crc32 = crc.value
                        )
                    )
                    onProgress(index, maxOf(index, entriesMeta.size), safePath)
                }
            }
        } catch (ze: ZipException) {
            val msg = ze.message.orEmpty()
            if (msg.contains("encrypted", ignoreCase = true) || msg.contains("password", ignoreCase = true)) {
                throw IllegalStateException("الأرشيف مشفر بكلمة مرور ولا يمكن فتحه.", ze)
            }
            throw IllegalStateException("ملف ZIP تالف أو غير صالح: ${ze.message}", ze)
        }
    }

    fun copyStreamToFile(input: InputStream, dest: File) {
        dest.parentFile?.mkdirs()
        input.use { src ->
            dest.outputStream().buffered(32 * 1024).use { dst ->
                src.copyTo(dst, 32 * 1024)
            }
        }
    }

    fun computeFingerprint(entries: List<ExtractedZipEntryMeta>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        entries.sortedBy { it.relativePath }.forEach { e ->
            val line = "${e.relativePath}\u0000${e.crc32.toString(16)}\u0000${e.sizeBytes}\n"
            digest.update(line.toByteArray(StandardCharsets.UTF_8))
        }
        return digest.digest().take(12).joinToString("") { "%02x".format(it) }
    }

    fun computeFileCrc32(file: File): Long {
        val crc = CRC32()
        FileInputStream(file).buffered(32 * 1024).use { input ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                crc.update(buf, 0, r)
            }
        }
        return crc.value
    }

    fun computeBytesCrc32(bytes: ByteArray): Long {
        val crc = CRC32()
        crc.update(bytes)
        return crc.value
    }
}
