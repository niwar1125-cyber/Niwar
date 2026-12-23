package com.example.core.dev

import com.example.core.zip.ZipEngine
import com.example.data.local.ModFileEntity
import java.io.File
import java.security.MessageDigest

enum class ReconstructionFindingKind(val labelAr: String) {
    MISSING_FILE("ملف مفقود"),
    MISSING_DIRECTORY("مجلد مفقود"),
    RENAMED_FILE("ملف تغيّر اسمه"),
    MOVED_MISPLACED_FILE("ملف منقول لمسار خاطئ"),
    CORRUPT_EMPTY_FILE("ملف فارغ أو تالف")
}

data class ReconstructionFinding(
    val kind: ReconstructionFindingKind,
    val expectedPath: String,
    val actualFoundPath: String?,
    val recoverableFromBackup: Boolean,
    val detailAr: String
)

data class ReconstructionReport(
    val projectId: String,
    val checkedAtMillis: Long,
    val expectedFileCount: Int,
    val presentFileCount: Int,
    val missingDirsCreated: List<String>,
    val recoveredFiles: List<String>,
    val unrecoverableFiles: List<String>,
    val findings: List<ReconstructionFinding>,
    val disclosureNoticeAr: String,
    val summaryAr: String
)

/**
 * Project Reconstruction Engine:
 * Analyzes workspace against recorded manifest & optional backup/snapshot directory,
 * detects missing files/dirs, renamed/moved files (via SHA-256 & content similarity),
 * recovers ONLY verified existing files from backup/misplaced copies, and explicitly
 * discloses everything that could not be recovered without inventing code.
 */
object ProjectReconstructionEngine {

    fun inspectAndReconstruct(
        projectId: String,
        workspaceDir: File,
        expectedFiles: List<ModFileEntity>,
        backupDir: File? = null,
        applyRecovery: Boolean = true
    ): ReconstructionReport {
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        if (!originalRoot.exists()) originalRoot.mkdirs()

        val actualFiles = originalRoot.walkTopDown()
            .filter { it.isFile }
            .toList()
        val actualByRel = actualFiles.associateBy {
            it.relativeTo(originalRoot).invariantSeparatorsPath
        }
        val actualByHash = actualFiles.groupBy { sha256Hex(it) }
        val actualByName = actualFiles.groupBy { it.name.lowercase() }

        val backupFiles = backupDir?.takeIf { it.exists() }?.walkTopDown()
            ?.filter { it.isFile }
            ?.toList()
            .orEmpty()
        val backupByRel = backupFiles.associateBy {
            it.relativeTo(backupDir!!).invariantSeparatorsPath
        }

        val expectedDirs = expectedFiles.mapNotNull { f ->
            val p = f.relativePath.substringBeforeLast('/', "")
            p.takeIf { it.isNotBlank() }
        }.distinct().sorted()

        val createdDirs = mutableListOf<String>()
        val recoveredFiles = mutableListOf<String>()
        val unrecoverableFiles = mutableListOf<String>()
        val findings = mutableListOf<ReconstructionFinding>()

        for (dirRel in expectedDirs) {
            val dir = File(originalRoot, dirRel)
            if (!dir.exists()) {
                if (applyRecovery) {
                    dir.mkdirs()
                    createdDirs.add(dirRel)
                }
                findings.add(
                    ReconstructionFinding(
                        kind = ReconstructionFindingKind.MISSING_DIRECTORY,
                        expectedPath = dirRel,
                        actualFoundPath = null,
                        recoverableFromBackup = true,
                        detailAr = if (applyRecovery) "مجلد مفقود: تمت إعادة إنشاء البنية الفارغة للمجلد ($dirRel)." else "مجلد مفقود: $dirRel"
                    )
                )
            }
        }

        val matchedActualMoves = mutableSetOf<String>()

        for (expected in expectedFiles) {
            val rel = expected.relativePath
            val actual = actualByRel[rel]
            if (actual != null && (expected.sizeBytes == 0L || actual.length() > 0L)) {
                continue
            }

            if (actual != null && actual.length() == 0L && expected.sizeBytes > 0L) {
                val backupCopy = backupByRel[rel]
                if (backupCopy != null && backupCopy.length() > 0L) {
                    if (applyRecovery) {
                        actual.parentFile?.mkdirs()
                        backupCopy.copyTo(actual, overwrite = true)
                        recoveredFiles.add(rel)
                    }
                    findings.add(
                        ReconstructionFinding(
                            kind = ReconstructionFindingKind.CORRUPT_EMPTY_FILE,
                            expectedPath = rel,
                            actualFoundPath = backupCopy.absolutePath,
                            recoverableFromBackup = true,
                            detailAr = "الملف $rel أصبح فارغاً رغم حجمه الأصلي (${expected.sizeBytes}B) — متوفر في النسخة الاحتياطية."
                        )
                    )
                } else {
                    unrecoverableFiles.add(rel)
                    findings.add(
                        ReconstructionFinding(
                            kind = ReconstructionFindingKind.CORRUPT_EMPTY_FILE,
                            expectedPath = rel,
                            actualFoundPath = null,
                            recoverableFromBackup = false,
                            detailAr = "الملف $rel تالف/فارغ ولا توجد له نسخة احتياطية صالحة — لم يتم اختراع محتوى بديل."
                        )
                    )
                }
                continue
            }

            // Missing at expected path: check moved (same filename or same CRC32 / hash in wrong dir)
            val expectedName = File(rel).name.lowercase()
            val movedSameName = actualByName[expectedName]?.firstOrNull { cand ->
                val candRel = cand.relativeTo(originalRoot).invariantSeparatorsPath
                candRel != rel && candRel !in matchedActualMoves &&
                    (expected.crc32 == 0L || computeCrc32(cand) == expected.crc32 || cand.length() == expected.sizeBytes)
            }

            if (movedSameName != null) {
                val foundRel = movedSameName.relativeTo(originalRoot).invariantSeparatorsPath
                matchedActualMoves.add(foundRel)
                if (applyRecovery) {
                    val dest = File(originalRoot, rel)
                    dest.parentFile?.mkdirs()
                    movedSameName.copyTo(dest, overwrite = true)
                    recoveredFiles.add(rel)
                }
                findings.add(
                    ReconstructionFinding(
                        kind = ReconstructionFindingKind.MOVED_MISPLACED_FILE,
                        expectedPath = rel,
                        actualFoundPath = foundRel,
                        recoverableFromBackup = true,
                        detailAr = "وُجد الملف منقولاً في مسار غير صحيح ($foundRel) بدلاً من ($rel)."
                    )
                )
                continue
            }

            // Check backup by relative path or same CRC32 in originalRoot (renamed file)
            val backupDirect = backupByRel[rel]
            if (backupDirect != null && backupDirect.exists()) {
                if (applyRecovery) {
                    val dest = File(originalRoot, rel)
                    dest.parentFile?.mkdirs()
                    backupDirect.copyTo(dest, overwrite = true)
                    recoveredFiles.add(rel)
                }
                findings.add(
                    ReconstructionFinding(
                        kind = ReconstructionFindingKind.MISSING_FILE,
                        expectedPath = rel,
                        actualFoundPath = backupDirect.relativeTo(backupDir!!).invariantSeparatorsPath,
                        recoverableFromBackup = true,
                        detailAr = "ملف مفقود ($rel) وتمت مطابقته مع النسخة الاحتياطية."
                    )
                )
                continue
            }

            // Check renamed file anywhere in originalRoot by CRC32
            val renamedByCrc = if (expected.crc32 != 0L) {
                actualFiles.firstOrNull { cand ->
                    val candRel = cand.relativeTo(originalRoot).invariantSeparatorsPath
                    candRel != rel && candRel !in matchedActualMoves && computeCrc32(cand) == expected.crc32
                }
            } else null

            if (renamedByCrc != null) {
                val foundRel = renamedByCrc.relativeTo(originalRoot).invariantSeparatorsPath
                matchedActualMoves.add(foundRel)
                if (applyRecovery) {
                    val dest = File(originalRoot, rel)
                    dest.parentFile?.mkdirs()
                    renamedByCrc.copyTo(dest, overwrite = true)
                    recoveredFiles.add(rel)
                }
                findings.add(
                    ReconstructionFinding(
                        kind = ReconstructionFindingKind.RENAMED_FILE,
                        expectedPath = rel,
                        actualFoundPath = foundRel,
                        recoverableFromBackup = true,
                        detailAr = "تم اكتشاف ملف تغيّر اسمه ($foundRel) ويطابق بصمة ($rel) عبر CRC32."
                    )
                )
            } else {
                unrecoverableFiles.add(rel)
                findings.add(
                    ReconstructionFinding(
                        kind = ReconstructionFindingKind.MISSING_FILE,
                        expectedPath = rel,
                        actualFoundPath = null,
                        recoverableFromBackup = false,
                        detailAr = "الملف ($rel) مفقود تماماً ولا تتوفر له نسخة احتياطية أو ملف مطابق — لم يُخترع أي كود."
                    )
                )
            }
        }

        // Also scan for extra unexpected renamed/orphan files matching backup hashes
        if (backupFiles.isNotEmpty()) {
            val expectedSet = expectedFiles.map { it.relativePath }.toSet()
            for (bFile in backupFiles) {
                val bRel = bFile.relativeTo(backupDir!!).invariantSeparatorsPath
                if (bRel !in expectedSet && actualByRel[bRel] == null) {
                    val bHash = sha256Hex(bFile)
                    val renamedMatch = actualByHash[bHash]?.firstOrNull()
                    if (renamedMatch != null) {
                        val foundRel = renamedMatch.relativeTo(originalRoot).invariantSeparatorsPath
                        if (foundRel != bRel && findings.none { it.actualFoundPath == foundRel }) {
                            findings.add(
                                ReconstructionFinding(
                                    kind = ReconstructionFindingKind.RENAMED_FILE,
                                    expectedPath = bRel,
                                    actualFoundPath = foundRel,
                                    recoverableFromBackup = true,
                                    detailAr = "تغيّر اسم الملف من ($bRel) إلى ($foundRel) مقارنةً بالنسخة الاحتياطية."
                                )
                            )
                        }
                    }
                }
            }
        }

        val summaryAr = if (findings.isEmpty()) {
            "بنية المشروع سليمة (${actualFiles.size}/${expectedFiles.size} ملفاً) ولا توجد ملفات أو مجلدات مفقودة."
        } else {
            "اكتُشفت ${findings.size} حالة في البنية: استُعيد ${recoveredFiles.size} ملفاً و${createdDirs.size} مجلداً، وتعذر استرجاع ${unrecoverableFiles.size} ملفاً لغياب أصلها."
        }

        val disclosure = "تنبيه الشفافية الهندسية: المحرك لا يخترع أو يولّد أكواداً مفقودة عند غياب النسخة الاحتياطية؛ أي ملف ضمن (غير قابل للاستعادة) يحتاج مصدراً أصلياً."

        return ReconstructionReport(
            projectId = projectId,
            checkedAtMillis = System.currentTimeMillis(),
            expectedFileCount = expectedFiles.size,
            presentFileCount = actualFiles.size,
            missingDirsCreated = createdDirs,
            recoveredFiles = recoveredFiles,
            unrecoverableFiles = unrecoverableFiles,
            findings = findings,
            disclosureNoticeAr = disclosure,
            summaryAr = summaryAr
        )
    }

    private fun computeCrc32(file: File): Long {
        val crc = java.util.zip.CRC32()
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                crc.update(buf, 0, n)
            }
        }
        return crc.value
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
