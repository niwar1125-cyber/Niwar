package com.example.core.dev

import com.example.data.local.ModFileEntity
import java.io.File
import java.nio.charset.StandardCharsets

data class DeveloperIntentReport(
    val docFilesFound: List<String>,
    val installSteps: List<String>,
    val declaredDependencies: List<String>,
    val coreFilesMentioned: List<String>,
    val developerWarnings: List<String>,
    val protectedFunctionsOrSymbols: List<String>,
    val constraintRulesForRepair: List<String>,
    val summaryAr: String
)

enum class DocIssueSeverity(val labelAr: String) {
    WARNING("تحذير"),
    ERROR("تعارض حرج")
}

data class DocumentationQualityIssue(
    val docFilePath: String,
    val severity: DocIssueSeverity,
    val categoryAr: String,
    val detailAr: String,
    val suggestedUpdateAr: String
)

data class DocumentationQualityReport(
    val analyzedDocFiles: List<String>,
    val issues: List<DocumentationQualityIssue>,
    val undocumentedDependencies: List<String>,
    val missingSetupSteps: List<String>,
    val versionConflicts: List<String>,
    val summaryAr: String
)

/**
 * Developer Intent Analyzer & Documentation Quality Analyzer:
 * Reads README, markdown docs, mod.info/package manifests, and source code comments
 * to extract hard developer constraints, dependencies, warnings, and verify docs match actual files.
 */
object DeveloperIntentAndDocEngine {

    private val DOC_FILE_REGEX = Regex("""(?i)(readme|changelog|docs?|guide|install|contributing|license|notes).*\.(md|txt|rst)$|^(readme|changelog|install)$""")
    private val COMMENT_LINE_REGEX = Regex("""^\s*(?:--|//|#|/\*+|\*)\s*(.+)$""")
    private val WARNING_KEYWORDS = Regex("""(?i)\b(warning|caution|do not modify|don't modify|do not edit|never touch|critical|important|deprecated|breaking|تحذير|لا تعدل|ممنوع)\b""")
    private val PROTECTED_SYMBOL_REGEX = Regex("""(?i)(?:do\s*not\s*(?:modify|edit|rename)|@protected|protected|core)\s*[:\-]?\s*([A-Za-z_][A-Za-z0-9_.]{2,})""")
    private val PATH_REF_REGEX = Regex("""(?:`|"|')([A-Za-z0-9_.\-/\\]+\.(?:lua|json|xml|txt|ini|yaml|yml|kt|java|py|js|ts|info|properties|cfg|toml))(?:`|"|')""")
    private val VERSION_REGEX = Regex("""(?i)(?:\bv?(?:version|ver|modversion)\s*[:=]?\s*|(?<=^|\s)v)([0-9]+\.[0-9]+(?:\.[0-9]+)?)""")
    private val REQUIRE_DEP_REGEX = Regex("""(?i)(?:requires?|depends?\s*on|dependencies?)\s*[:=]\s*([^\r\n]+)""")
    private val CODE_DEP_REGEX = Regex("""(?i)(?:require\s*\(\s*["']([^"']+)["']\s*\)|require\s*=\s*([^\r\n]+))""")

    fun analyzeIntent(
        workspaceDir: File,
        files: List<ModFileEntity>
    ): DeveloperIntentReport {
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        val docFiles = mutableListOf<String>()
        val installSteps = mutableListOf<String>()
        val dependencies = linkedSetOf<String>()
        val coreFiles = linkedSetOf<String>()
        val warnings = linkedSetOf<String>()
        val protectedSymbols = linkedSetOf<String>()

        for (mf in files) {
            val f = File(originalRoot, mf.relativePath)
            if (!f.exists() || !f.isFile || f.length() > 512 * 1024L) continue
            val content = runCatching { f.readText(StandardCharsets.UTF_8) }.getOrNull() ?: continue
            val name = f.name
            val isDoc = DOC_FILE_REGEX.containsMatchIn(name) || mf.relativePath.lowercase().contains("/docs/")
            val isManifest = name.equals("mod.info", ignoreCase = true) ||
                name.equals("package.json", ignoreCase = true) ||
                name.equals("manifest.json", ignoreCase = true)

            if (isDoc) {
                docFiles.add(mf.relativePath)
                var inInstallSection = false
                content.lineSequence().forEach { rawLine ->
                    val line = rawLine.trim()
                    if (line.startsWith("#")) {
                        inInstallSection = line.contains("install", ignoreCase = true) ||
                            line.contains("setup", ignoreCase = true) ||
                            line.contains("usage", ignoreCase = true) ||
                            line.contains("تثبيت")
                    } else if (inInstallSection && (line.startsWith("-") || line.startsWith("*") || Regex("""^\d+[.)]\s+""").containsMatchIn(line))) {
                        if (line.length > 4) installSteps.add(line)
                    }
                    REQUIRE_DEP_REGEX.findAll(line).forEach { m ->
                        m.groupValues[1].split(',', ';').map { it.trim() }.filter { it.isNotBlank() }.forEach {
                            dependencies.add(it)
                        }
                    }
                    PATH_REF_REGEX.findAll(line).forEach { m ->
                        coreFiles.add(m.groupValues[1].replace('\\', '/'))
                    }
                    if (WARNING_KEYWORDS.containsMatchIn(line)) {
                        warnings.add("${mf.relativePath}: ${line.take(160)}")
                    }
                    PROTECTED_SYMBOL_REGEX.findAll(line).forEach { m ->
                        protectedSymbols.add(m.groupValues[1])
                    }
                }
            } else if (isManifest) {
                content.lineSequence().forEach { line ->
                    REQUIRE_DEP_REGEX.findAll(line).forEach { m ->
                        m.groupValues[1].split(',', ';').map { it.trim() }.filter { it.isNotBlank() }.forEach {
                            dependencies.add(it)
                        }
                    }
                }
            } else {
                // Parse code comments for developer warnings & protected functions
                content.lineSequence().forEach { rawLine ->
                    val commentMatch = COMMENT_LINE_REGEX.find(rawLine) ?: return@forEach
                    val comment = commentMatch.groupValues[1].trim()
                    if (WARNING_KEYWORDS.containsMatchIn(comment)) {
                        warnings.add("${mf.relativePath}: ${comment.take(150)}")
                    }
                    PROTECTED_SYMBOL_REGEX.findAll(comment).forEach { m ->
                        protectedSymbols.add(m.groupValues[1])
                    }
                }
                // Detect Lua functions immediately following a "do not modify" comment
                val lines = content.lines()
                for (i in 0 until lines.size - 1) {
                    if (WARNING_KEYWORDS.containsMatchIn(lines[i])) {
                        val next = lines[i + 1]
                        val fnMatch = Regex("""(?:local\s+)?function\s+([A-Za-z0-9_.:]+)""").find(next)
                            ?: Regex("""fun\s+([A-Za-z0-9_]+)""").find(next)
                        if (fnMatch != null) {
                            protectedSymbols.add(fnMatch.groupValues[1])
                        }
                    }
                }
            }
        }

        val constraints = buildList {
            if (protectedSymbols.isNotEmpty()) {
                add("حظر تعديل أو إعادة تسمية الدوال/المعرّفات المحمية: ${protectedSymbols.joinToString(", ")}")
            }
            if (dependencies.isNotEmpty()) {
                add("احترام الاعتماديات المصرح بها: ${dependencies.joinToString(", ")}")
            }
            if (warnings.isNotEmpty()) {
                add("الالتزام بتحذيرات المطور المسجلة (${warnings.size} تحذيراً)")
            }
        }

        val summary = "قُرئت ${docFiles.size} ملفات توثيق: ${installSteps.size} خطوة تثبيت، ${dependencies.size} اعتمادية، ${warnings.size} تحذير مطور، و${protectedSymbols.size} رمز/دالة محمية."
        return DeveloperIntentReport(
            docFilesFound = docFiles,
            installSteps = installSteps.take(25),
            declaredDependencies = dependencies.toList(),
            coreFilesMentioned = coreFiles.toList(),
            developerWarnings = warnings.take(30),
            protectedFunctionsOrSymbols = protectedSymbols.toList(),
            constraintRulesForRepair = constraints,
            summaryAr = summary
        )
    }

    fun analyzeDocumentationQuality(
        workspaceDir: File,
        files: List<ModFileEntity>
    ): DocumentationQualityReport {
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        val actualPaths = files.map { it.relativePath.replace('\\', '/') }
        val actualPathSet = actualPaths.toSet()
        val actualNames = actualPaths.associateBy { it.substringAfterLast('/').lowercase() }

        val docFiles = files.filter {
            DOC_FILE_REGEX.containsMatchIn(File(it.relativePath).name) ||
                it.relativePath.lowercase().contains("/docs/")
        }

        val issues = mutableListOf<DocumentationQualityIssue>()
        val versionClaims = mutableMapOf<String, String>()
        val documentedDeps = linkedSetOf<String>()
        val codeDeps = linkedSetOf<String>()
        var hasInstallSection = false

        // Collect actual versions from manifests & dependencies from code
        val manifestVersions = mutableMapOf<String, String>()
        for (mf in files) {
            val f = File(originalRoot, mf.relativePath)
            if (!f.exists() || !f.isFile || f.length() > 512 * 1024L) continue
            val content = runCatching { f.readText(StandardCharsets.UTF_8) }.getOrNull() ?: continue
            val name = f.name.lowercase()
            if (name == "mod.info" || name == "package.json" || name == "manifest.json" || name == "build.gradle.kts") {
                val verMatch = Regex("""(?i)(?:modversion|version)\s*[:=]\s*["']?([0-9]+\.[0-9]+(?:\.[0-9]+)?)["']?""").find(content)
                if (verMatch != null) {
                    manifestVersions[mf.relativePath] = verMatch.groupValues[1]
                }
            }
            if (name.endsWith(".lua") || name == "mod.info") {
                CODE_DEP_REGEX.findAll(content).forEach { m ->
                    val raw = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim()
                    raw.split(',', ';').map { it.trim() }.filter { it.isNotBlank() }.forEach { dep ->
                        // Skip standard library requires if file itself exists in project
                        if (actualPaths.none { it.contains(dep.replace('.', '/'), ignoreCase = true) }) {
                            codeDeps.add(dep)
                        }
                    }
                }
            }
        }

        for (doc in docFiles) {
            val f = File(originalRoot, doc.relativePath)
            val content = runCatching { f.readText(StandardCharsets.UTF_8) }.getOrNull() ?: continue
            if (Regex("""(?i)(install|setup|usage|how to|تثبيت|تشغيل)""").containsMatchIn(content)) {
                hasInstallSection = true
            }
            REQUIRE_DEP_REGEX.findAll(content).forEach { m ->
                m.groupValues[1].split(',', ';').map { it.trim() }.filter { it.isNotBlank() }.forEach {
                    documentedDeps.add(it)
                }
            }

            // Check referenced paths inside README/docs against real project files
            PATH_REF_REGEX.findAll(content).forEach { m ->
                val refPath = m.groupValues[1].replace('\\', '/').trimStart('/', '.')
                val exactExists = actualPathSet.any { it.equals(refPath, ignoreCase = true) || it.endsWith("/$refPath", ignoreCase = true) }
                if (!exactExists) {
                    val fileName = refPath.substringAfterLast('/').lowercase()
                    val movedOrRenamed = actualNames[fileName]
                    if (movedOrRenamed != null) {
                        issues.add(
                            DocumentationQualityIssue(
                                docFilePath = doc.relativePath,
                                severity = DocIssueSeverity.WARNING,
                                categoryAr = "مسار قديم أو منقول",
                                detailAr = "التوثيق يشير إلى ($refPath) بينما الملف موجود فعلياً في ($movedOrRenamed).",
                                suggestedUpdateAr = "حدّث المرجع في ${doc.relativePath} إلى: `$movedOrRenamed`"
                            )
                        )
                    } else {
                        issues.add(
                            DocumentationQualityIssue(
                                docFilePath = doc.relativePath,
                                severity = DocIssueSeverity.ERROR,
                                categoryAr = "مرجع لملف غير موجود",
                                detailAr = "التوثيق يذكر الملف ($refPath) لكنه غير موجود داخل المشروع.",
                                suggestedUpdateAr = "أزل المرجع التالف ($refPath) أو أضف الملف الناقص."
                            )
                        )
                    }
                }
            }

            // Check version mismatch
            VERSION_REGEX.findAll(content).forEach { m ->
                versionClaims[doc.relativePath] = m.groupValues[1]
            }
        }

        val versionConflicts = mutableListOf<String>()
        for ((manifestPath, mVer) in manifestVersions) {
            for ((docPath, dVer) in versionClaims) {
                if (mVer != dVer) {
                    val msg = "تضارب إصدار: $docPath يذكر ($dVer) بينما $manifestPath يحدد ($mVer)"
                    versionConflicts.add(msg)
                    issues.add(
                        DocumentationQualityIssue(
                            docFilePath = docPath,
                            severity = DocIssueSeverity.ERROR,
                            categoryAr = "تضارب أرقام الإصدارات",
                            detailAr = msg,
                            suggestedUpdateAr = "حدّث رقم الإصدار في $docPath ليطابق $mVer"
                        )
                    )
                }
            }
        }

        val undocumentedDeps = codeDeps.filter { dep ->
            documentedDeps.none { it.equals(dep, ignoreCase = true) } &&
                docFiles.none { df ->
                    File(originalRoot, df.relativePath).takeIf { it.exists() }
                        ?.readText(StandardCharsets.UTF_8)?.contains(dep, ignoreCase = true) == true
                }
        }
        if (undocumentedDeps.isNotEmpty() && docFiles.isNotEmpty()) {
            issues.add(
                DocumentationQualityIssue(
                    docFilePath = docFiles.first().relativePath,
                    severity = DocIssueSeverity.WARNING,
                    categoryAr = "اعتماديات غير موثقة",
                    detailAr = "المشروع يعتمد على: ${undocumentedDeps.joinToString(", ")} دون ذكرها في التوثيق.",
                    suggestedUpdateAr = "أضف قسم Dependencies يوضح: ${undocumentedDeps.joinToString(", ")}"
                )
            )
        }

        val missingSetup = buildList {
            if (docFiles.isEmpty()) add("لا يوجد ملف README أو توثيق في المشروع.")
            if (docFiles.isNotEmpty() && !hasInstallSection) add("ملفات التوثيق تفتقر إلى خطوات التثبيت والتشغيل (Installation / Setup).")
        }
        missingSetup.forEach { step ->
            issues.add(
                DocumentationQualityIssue(
                    docFilePath = docFiles.firstOrNull()?.relativePath ?: "README.md",
                    severity = DocIssueSeverity.WARNING,
                    categoryAr = "نقص خطوات التشغيل",
                    detailAr = step,
                    suggestedUpdateAr = "أضف قسم خطوات التثبيت والمتطلبات الموصى بها."
                )
            )
        }

        val summaryAr = if (issues.isEmpty()) {
            "التوثيق متطابق مع بنية المشروع وإصداراته (${docFiles.size} ملفات)."
        } else {
            "اكتُشفت ${issues.size} ملاحظة في جودة التوثيق (${versionConflicts.size} تضارب إصدار، ${undocumentedDeps.size} اعتمادية غير موثقة)."
        }

        return DocumentationQualityReport(
            analyzedDocFiles = docFiles.map { it.relativePath },
            issues = issues,
            undocumentedDependencies = undocumentedDeps,
            missingSetupSteps = missingSetup,
            versionConflicts = versionConflicts,
            summaryAr = summaryAr
        )
    }
}
