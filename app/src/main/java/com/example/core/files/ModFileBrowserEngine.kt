package com.example.core.files

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.example.core.parsers.FileAnalyzer
import com.example.core.parsers.TranslateTxtParser
import com.example.core.zip.ZipEngine
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile

enum class BrowserSourceMode(val labelAr: String) {
    WORKSPACE("ملفات المشروع المستخرجة"),
    ZIP_ARCHIVE("استكشاف ZIP مباشر"),
    SAF_FOLDER("مجلد الهاتف (SAF)")
}

data class BrowserNode(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val extension: String,
    val isLanguageFile: Boolean,
    val hasBackup: Boolean = false,
    val documentUri: Uri? = null,
    val documentId: String? = null
)

data class FileTextSearchHit(
    val relativePath: String,
    val lineNumber: Int,
    val linePreview: String,
    val isLanguageFile: Boolean
)

enum class DiffKind { EQUAL, ADDED, REMOVED }

data class DiffLine(
    val kind: DiffKind,
    val oldLineNumber: Int?,
    val newLineNumber: Int?,
    val content: String
)

object ModFileBrowserEngine {

    private val TEXT_EXTENSIONS = setOf(
        "lua", "txt", "json", "xml", "csv", "ini", "cfg", "info", "properties", "md", "log", "yml", "yaml", "po", "pot"
    )

    fun isReadableTextExtension(path: String): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in TEXT_EXTENSIONS
    }

    fun isLanguageRelatedFile(path: String): Boolean {
        val norm = path.replace('\\', '/')
        val ext = norm.substringAfterLast('.', "").lowercase()
        val fileName = norm.substringAfterLast('/')
        return TranslateTxtParser.isTranslatePath(norm) ||
            fileName.equals("language.txt", ignoreCase = true) ||
            fileName.equals("mod.info", ignoreCase = true) ||
            ext in setOf("po", "pot", "properties") ||
            ((ext in setOf("yml", "yaml", "json", "xml")) &&
                (norm.contains("lang", ignoreCase = true) || norm.contains("loc", ignoreCase = true) || norm.contains("i18n", ignoreCase = true) || norm.contains("translate", ignoreCase = true)))
    }

    fun resolveSafeWorkspaceFile(workspaceDir: File, relativePath: String): File {
        val cleanRel = relativePath.replace('\\', '/').trim('/')
        require(cleanRel.isNotEmpty()) { "المسار النسبي فارغ." }
        require(!cleanRel.contains("..") && !cleanRel.startsWith("/")) { "مسار غير آمن: $relativePath" }
        val rootCanonical = workspaceDir.canonicalFile
        val target = File(workspaceDir, cleanRel)
        val targetCanonical = target.canonicalFile
        require(
            targetCanonical.path == rootCanonical.path ||
                targetCanonical.path.startsWith(rootCanonical.path + File.separator)
        ) {
            "محاولة وصول خارج مجلد المود: $relativePath"
        }
        return target
    }

    private fun resolveBackupRoot(workspaceDir: File): File {
        val projectRoot = workspaceDir.parentFile ?: workspaceDir
        return File(projectRoot, "backups")
    }

    fun listWorkspaceDirectory(
        workspaceDir: File,
        currentSubDir: String,
        onlyLanguageFiles: Boolean = false
    ): List<BrowserNode> {
        if (!workspaceDir.exists()) return emptyList()
        val cleanSub = currentSubDir.replace('\\', '/').trim('/')
        val dir = if (cleanSub.isEmpty()) workspaceDir else resolveSafeWorkspaceFile(workspaceDir, cleanSub)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val backupRoot = resolveBackupRoot(workspaceDir)
        val existingBackups = if (backupRoot.exists()) {
            backupRoot.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name }.orEmpty()
        } else emptyList()

        val children = dir.listFiles()?.toList().orEmpty()
        return children.mapNotNull { file ->
            val rel = if (cleanSub.isEmpty()) file.name else "$cleanSub/${file.name}"
            val isLang = if (file.isDirectory) {
                rel.contains("Translate", ignoreCase = true)
            } else {
                isLanguageRelatedFile(rel)
            }
            if (onlyLanguageFiles && !file.isDirectory && !isLang) {
                return@mapNotNull null
            }
            val hasBkp = !file.isDirectory && existingBackups.any { bDir -> File(bDir, rel).exists() }
            BrowserNode(
                name = file.name,
                relativePath = rel,
                isDirectory = file.isDirectory,
                sizeBytes = if (file.isDirectory) 0L else file.length(),
                extension = if (file.isDirectory) "" else file.name.substringAfterLast('.', "").lowercase(),
                isLanguageFile = isLang,
                hasBackup = hasBkp
            )
        }.sortedWith(compareByDescending<BrowserNode> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    fun listWorkspaceAllFiles(
        workspaceDir: File,
        onlyLanguageFiles: Boolean = false
    ): List<BrowserNode> {
        if (!workspaceDir.exists()) return emptyList()
        val rootPath = workspaceDir.canonicalFile.toPath()
        return workspaceDir.walkTopDown()
            .filter { it.isFile }
            .mapNotNull { file ->
                val rel = rootPath.relativize(file.canonicalFile.toPath()).toString().replace('\\', '/')
                val isLang = isLanguageRelatedFile(rel)
                if (onlyLanguageFiles && !isLang) return@mapNotNull null
                BrowserNode(
                    name = file.name,
                    relativePath = rel,
                    isDirectory = false,
                    sizeBytes = file.length(),
                    extension = file.name.substringAfterLast('.', "").lowercase(),
                    isLanguageFile = isLang
                )
            }
            .sortedBy { it.relativePath.lowercase() }
            .toList()
    }

    fun readWorkspaceText(workspaceDir: File, relativePath: String, maxBytes: Int = 512 * 1024): String {
        val file = resolveSafeWorkspaceFile(workspaceDir, relativePath)
        require(file.exists() && file.isFile) { "الملف غير موجود: $relativePath" }
        val bytes = if (file.length() > maxBytes) {
            file.inputStream().use { it.readNBytes(maxBytes) }
        } else {
            file.readBytes()
        }
        return FileAnalyzer.decodeModTextWithFallback(bytes)
    }

    fun createBackupForFile(workspaceDir: File, relativePath: String, stamp: String? = null): File? {
        val source = resolveSafeWorkspaceFile(workspaceDir, relativePath)
        if (!source.exists() || !source.isFile) return null
        val folderStamp = stamp ?: SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val backupDest = File(resolveBackupRoot(workspaceDir), "$folderStamp/$relativePath")
        backupDest.parentFile?.mkdirs()
        source.copyTo(backupDest, overwrite = true)
        return backupDest
    }

    fun saveWorkspaceTextWithBackup(
        workspaceDir: File,
        relativePath: String,
        newContent: String
    ): File? {
        val target = resolveSafeWorkspaceFile(workspaceDir, relativePath)
        val backup = if (target.exists()) createBackupForFile(workspaceDir, relativePath) else null
        target.parentFile?.mkdirs()
        target.writeText(newContent.removePrefix("\uFEFF"), StandardCharsets.UTF_8)
        return backup
    }

    fun restoreLatestBackup(workspaceDir: File, relativePath: String): Boolean {
        val target = resolveSafeWorkspaceFile(workspaceDir, relativePath)
        val backupRoot = resolveBackupRoot(workspaceDir)
        if (!backupRoot.exists()) return false
        val latestDir = backupRoot.listFiles()
            ?.filter { it.isDirectory && File(it, relativePath).exists() }
            ?.maxByOrNull { it.name }
            ?: return false
        val backupFile = File(latestDir, relativePath)
        target.parentFile?.mkdirs()
        backupFile.copyTo(target, overwrite = true)
        return true
    }

    fun createWorkspaceFolder(workspaceDir: File, parentSubDir: String, folderName: String): File {
        val cleanName = folderName.trim().replace('\\', '/').trim('/')
        require(cleanName.isNotEmpty() && !cleanName.contains("/") && !cleanName.contains("..")) {
            "اسم المجلد غير صالح: $folderName"
        }
        val rel = if (parentSubDir.isBlank()) cleanName else "${parentSubDir.trim('/')}/$cleanName"
        val dir = resolveSafeWorkspaceFile(workspaceDir, rel)
        require(!dir.exists()) { "المجلد موجود مسبقاً: $rel" }
        require(dir.mkdirs()) { "تعذر إنشاء المجلد: $rel" }
        return dir
    }

    fun copyWorkspaceItems(
        workspaceDir: File,
        sourceRelPaths: List<String>,
        destSubDir: String
    ): Int {
        var copied = 0
        val cleanDestDir = destSubDir.replace('\\', '/').trim('/')
        val destFolder = if (cleanDestDir.isEmpty()) workspaceDir else resolveSafeWorkspaceFile(workspaceDir, cleanDestDir)
        destFolder.mkdirs()

        for (srcRel in sourceRelPaths) {
            val src = resolveSafeWorkspaceFile(workspaceDir, srcRel)
            if (!src.exists()) continue
            val target = File(destFolder, src.name)
            require(target.canonicalPath != src.canonicalPath) {
                "الوجهة مطابقة للمصدر للملف ${src.name}"
            }
            if (src.isDirectory) {
                src.copyRecursively(target, overwrite = true)
            } else {
                src.copyTo(target, overwrite = true)
            }
            copied++
        }
        return copied
    }

    fun moveWorkspaceItems(
        workspaceDir: File,
        sourceRelPaths: List<String>,
        destSubDir: String
    ): Int {
        var moved = 0
        val cleanDestDir = destSubDir.replace('\\', '/').trim('/')
        val destFolder = if (cleanDestDir.isEmpty()) workspaceDir else resolveSafeWorkspaceFile(workspaceDir, cleanDestDir)
        destFolder.mkdirs()

        for (srcRel in sourceRelPaths) {
            val src = resolveSafeWorkspaceFile(workspaceDir, srcRel)
            if (!src.exists()) continue
            val target = File(destFolder, src.name)
            require(target.canonicalPath != src.canonicalPath) {
                "الوجهة مطابقة للمصدر للملف ${src.name}"
            }
            if (!src.isDirectory) createBackupForFile(workspaceDir, srcRel)
            if (src.isDirectory) {
                src.copyRecursively(target, overwrite = true)
                src.deleteRecursively()
            } else {
                src.copyTo(target, overwrite = true)
                src.delete()
            }
            moved++
        }
        return moved
    }

    fun replaceWorkspaceFileBytes(
        workspaceDir: File,
        relativePath: String,
        bytes: ByteArray
    ): File? {
        val target = resolveSafeWorkspaceFile(workspaceDir, relativePath)
        val backup = if (target.exists()) createBackupForFile(workspaceDir, relativePath) else null
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
        return backup
    }

    fun searchInsideWorkspaceFiles(
        workspaceDir: File,
        query: String,
        onlyLanguageFiles: Boolean = false,
        maxHits: Int = 150
    ): List<FileTextSearchHit> {
        val q = query.trim()
        if (q.isEmpty() || !workspaceDir.exists()) return emptyList()
        val hits = mutableListOf<FileTextSearchHit>()
        val rootPath = workspaceDir.canonicalFile.toPath()

        for (file in workspaceDir.walkTopDown()) {
            if (!file.isFile) continue
            val rel = rootPath.relativize(file.canonicalFile.toPath()).toString().replace('\\', '/')
            val isLang = isLanguageRelatedFile(rel)
            if (onlyLanguageFiles && !isLang) continue
            if (!isReadableTextExtension(rel) || file.length() > 2L * 1024L * 1024L) continue
            val content = runCatching { FileAnalyzer.decodeModTextWithFallback(file.readBytes()) }.getOrNull() ?: continue
            content.lineSequence().forEachIndexed { idx, line ->
                if (hits.size >= maxHits) return hits
                if (line.contains(q, ignoreCase = true)) {
                    hits.add(
                        FileTextSearchHit(
                            relativePath = rel,
                            lineNumber = idx + 1,
                            linePreview = line.trim().take(180),
                            isLanguageFile = isLang
                        )
                    )
                }
            }
        }
        return hits
    }

    // ---- Direct ZIP Archive Browsing (Inspect without external extraction) ----

    private fun openZipWithFallback(zipFile: File): ZipFile {
        val charsets = buildList {
            add(StandardCharsets.UTF_8)
            runCatching { Charset.forName("Cp437") }.getOrNull()?.let { add(it) }
            add(StandardCharsets.ISO_8859_1)
        }
        var last: Exception? = null
        for (cs in charsets) {
            try {
                return ZipFile(zipFile, cs)
            } catch (e: Exception) {
                last = e
            }
        }
        throw IllegalStateException(last?.message ?: "تعذر قراءة ملف ZIP.")
    }

    fun listZipEntries(
        zipFile: File,
        currentSubDir: String = "",
        onlyLanguageFiles: Boolean = false
    ): List<BrowserNode> {
        require(zipFile.exists() && zipFile.length() > 0L) { "ملف ZIP غير موجود." }
        val cleanPrefix = currentSubDir.replace('\\', '/').trim('/')
        val prefixWithSlash = if (cleanPrefix.isEmpty()) "" else "$cleanPrefix/"
        val nodes = linkedMapOf<String, BrowserNode>()

        openZipWithFallback(zipFile).use { zip ->
            val enumEntries = zip.entries()
            var count = 0
            while (enumEntries.hasMoreElements()) {
                val entry = enumEntries.nextElement()
                count++
                if (count > ZipEngine.MAX_ENTRIES) break
                val safe = runCatching { ZipEngine.sanitizeZipPath(entry.name) }.getOrNull() ?: continue
                if (prefixWithSlash.isNotEmpty() && !safe.startsWith(prefixWithSlash)) continue
                val remainder = safe.removePrefix(prefixWithSlash)
                if (remainder.isEmpty()) continue
                val slashIdx = remainder.indexOf('/')
                if (slashIdx >= 0 || entry.isDirectory) {
                    val dirName = if (slashIdx >= 0) remainder.substring(0, slashIdx) else remainder
                    val dirRel = if (cleanPrefix.isEmpty()) dirName else "$cleanPrefix/$dirName"
                    nodes.putIfAbsent(
                        "D:$dirRel",
                        BrowserNode(
                            name = dirName,
                            relativePath = dirRel,
                            isDirectory = true,
                            sizeBytes = 0L,
                            extension = "",
                            isLanguageFile = dirRel.contains("Translate", ignoreCase = true)
                        )
                    )
                } else {
                    val isLang = isLanguageRelatedFile(safe)
                    if (onlyLanguageFiles && !isLang) continue
                    nodes["F:$safe"] = BrowserNode(
                        name = remainder,
                        relativePath = safe,
                        isDirectory = false,
                        sizeBytes = maxOf(0L, entry.size),
                        extension = remainder.substringAfterLast('.', "").lowercase(),
                        isLanguageFile = isLang
                    )
                }
            }
        }
        return nodes.values.sortedWith(compareByDescending<BrowserNode> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    fun readZipEntryPreview(zipFile: File, entryPath: String, maxBytes: Int = 256 * 1024): String {
        val safeTarget = ZipEngine.sanitizeZipPath(entryPath)
        openZipWithFallback(zipFile).use { zip ->
            val entry = zip.entries().asSequence().firstOrNull {
                !it.isDirectory && runCatching { ZipEngine.sanitizeZipPath(it.name) == safeTarget }.getOrDefault(false)
            } ?: throw IllegalArgumentException("المسار غير موجود داخل الأرشيف: $entryPath")
            val bytes = zip.getInputStream(entry).use { it.readNBytes(maxBytes) }
            return FileAnalyzer.decodeModTextWithFallback(bytes)
        }
    }

    fun searchInsideZip(
        zipFile: File,
        query: String,
        onlyLanguageFiles: Boolean = false,
        maxHits: Int = 120
    ): List<FileTextSearchHit> {
        val q = query.trim()
        if (q.isEmpty() || !zipFile.exists()) return emptyList()
        val hits = mutableListOf<FileTextSearchHit>()
        openZipWithFallback(zipFile).use { zip ->
            for (entry in zip.entries().asSequence()) {
                if (entry.isDirectory) continue
                val safe = runCatching { ZipEngine.sanitizeZipPath(entry.name) }.getOrNull() ?: continue
                val isLang = isLanguageRelatedFile(safe)
                if (onlyLanguageFiles && !isLang) continue
                if (!isReadableTextExtension(safe) || entry.size > 1024L * 1024L) continue
                val text = runCatching {
                    zip.getInputStream(entry).use { FileAnalyzer.decodeModTextWithFallback(it.readNBytes(256 * 1024)) }
                }.getOrNull() ?: continue
                text.lineSequence().forEachIndexed { idx, line ->
                    if (hits.size >= maxHits) return hits
                    if (line.contains(q, ignoreCase = true)) {
                        hits.add(
                            FileTextSearchHit(
                                relativePath = safe,
                                lineNumber = idx + 1,
                                linePreview = line.trim().take(180),
                                isLanguageFile = isLang
                            )
                        )
                    }
                }
            }
        }
        return hits
    }

    // ---- SAF Tree Folder Browsing ----

    fun listSafDirectory(
        context: Context,
        treeUri: Uri,
        documentId: String? = null,
        onlyLanguageFiles: Boolean = false
    ): List<BrowserNode> {
        val targetDocId = documentId ?: DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, targetDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val nodes = mutableListOf<BrowserNode>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            while (cursor.moveToNext()) {
                val childId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) else continue
                val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else ""
                val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
                val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                val isLang = if (isDir) name.equals("Translate", ignoreCase = true) else isLanguageRelatedFile(name)
                if (onlyLanguageFiles && !isDir && !isLang) continue
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                nodes.add(
                    BrowserNode(
                        name = name,
                        relativePath = name,
                        isDirectory = isDir,
                        sizeBytes = size,
                        extension = if (isDir) "" else name.substringAfterLast('.', "").lowercase(),
                        isLanguageFile = isLang,
                        documentUri = docUri,
                        documentId = childId
                    )
                )
            }
        }
        return nodes.sortedWith(compareByDescending<BrowserNode> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    fun readSafDocumentText(context: Context, docUri: Uri, maxBytes: Int = 256 * 1024): String {
        val input = context.contentResolver.openInputStream(docUri)
            ?: throw IllegalStateException("تعذر فتح ملف SAF للقراءة.")
        val bytes = input.use { it.readNBytes(maxBytes) }
        return FileAnalyzer.decodeModTextWithFallback(bytes)
    }

    fun writeSafDocumentText(context: Context, docUri: Uri, content: String) {
        val output = context.contentResolver.openOutputStream(docUri, "wt")
            ?: throw IllegalStateException("تعذر الكتابة إلى ملف SAF.")
        output.bufferedWriter(StandardCharsets.UTF_8).use {
            it.write(content.removePrefix("\uFEFF"))
        }
    }

    fun createSafSubfolder(context: Context, treeUri: Uri, parentDocId: String?, name: String): DocumentFile {
        val parentUri = if (parentDocId == null) {
            treeUri
        } else {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        }
        val parentDoc = DocumentFile.fromTreeUri(context, treeUri)?.let { root ->
            if (parentDocId == null) root else DocumentFile.fromSingleUri(context, parentUri) ?: root
        } ?: throw IllegalStateException("تعذر الوصول إلى مجلد SAF.")
        return parentDoc.createDirectory(name.trim())
            ?: throw IllegalStateException("تعذر إنشاء المجلد '$name' داخل SAF.")
    }

    // ---- Real Line-by-Line Diff Engine (LCS) ----

    fun computeLineDiff(original: String, modified: String, maxLines: Int = 600): List<DiffLine> {
        val oldLines = original.replace("\r\n", "\n").split('\n').take(maxLines)
        val newLines = modified.replace("\r\n", "\n").split('\n').take(maxLines)
        val m = oldLines.size
        val n = newLines.size
        val dp = Array(m + 1) { IntArray(n + 1) }

        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (oldLines[i] == newLines[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        val out = mutableListOf<DiffLine>()
        var i = 0
        var j = 0
        var oldNum = 1
        var newNum = 1
        while (i < m && j < n) {
            when {
                oldLines[i] == newLines[j] -> {
                    out.add(DiffLine(DiffKind.EQUAL, oldNum++, newNum++, oldLines[i]))
                    i++
                    j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    out.add(DiffLine(DiffKind.REMOVED, oldNum++, null, oldLines[i]))
                    i++
                }
                else -> {
                    out.add(DiffLine(DiffKind.ADDED, null, newNum++, newLines[j]))
                    j++
                }
            }
        }
        while (i < m) {
            out.add(DiffLine(DiffKind.REMOVED, oldNum++, null, oldLines[i++]))
        }
        while (j < n) {
            out.add(DiffLine(DiffKind.ADDED, null, newNum++, newLines[j++]))
        }
        return out
    }
}
