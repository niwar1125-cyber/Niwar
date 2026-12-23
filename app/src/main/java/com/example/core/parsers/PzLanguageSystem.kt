package com.example.core.parsers

import java.io.File
import java.nio.charset.StandardCharsets

enum class PzArabicCodeMode(val labelAr: String, val descriptionAr: String) {
    AUTO(
        labelAr = "تلقائي ذكي (AR افتراضي / ARB عند وجوده)",
        descriptionAr = "يعتمد المعيار الرسمي AR (Build 41/42) ويستخدم ARB فقط إذا كان المود مبنياً عليه أصلاً."
    ),
    FORCE_AR(
        labelAr = "AR الرسمي (موصى به لـ Project Zomboid)",
        descriptionAr = "يُنشئ مجلد Translate/AR وملفات *_AR.txt مع language.txt المعتمد رسمياً."
    ),
    FORCE_ARB(
        labelAr = "ARB مخصص (لمودات أدوات ARB فقط)",
        descriptionAr = "يُنشئ مجلد Translate/ARB وملفات *_ARB.txt فقط عند حاجة مود مخصص له."
    )
}

data class PzTranslateRootInfo(
    val translateBasePath: String, // e.g., "media/lua/shared/Translate" or "42/media/lua/shared/Translate"
    val existingLangFolders: List<String>,
    val englishFilesCount: Int,
    val existingArFilesCount: Int,
    val existingArbFilesCount: Int,
    val hasArLanguageTxt: Boolean,
    val hasArbLanguageTxt: Boolean
)

data class PzLanguageProfile(
    val isBuild42Layout: Boolean,
    val isMultiModArchive: Boolean,
    val translateRoots: List<PzTranslateRootInfo>,
    val detectedLanguageCodes: List<String>,
    val hasOfficialAr: Boolean,
    val hasCustomArb: Boolean,
    val hasEnglishSource: Boolean,
    val resolvedArabicCode: String, // Always "AR" or "ARB"
    val languageTxtWillBeCreated: Int,
    val languageTxtPaths: List<String>,
    val compatibilityWarnings: List<String>,
    val detectionSummaryAr: String
)

object PzLanguageDetector {

    private val TRANSLATE_ROOT_REGEX = Regex(
        """^((?:.+/)?Translate)/([^/]+)(?:/(.*))?$""",
        RegexOption.IGNORE_CASE
    )
    private val LANG_CODE_REGEX = Regex("""^[A-Z]{2,3}$""", RegexOption.IGNORE_CASE)
    private val SUFFIX_AR_REGEX = Regex("""_AR\.txt$""", RegexOption.IGNORE_CASE)
    private val SUFFIX_ARB_REGEX = Regex("""_ARB\.txt$""", RegexOption.IGNORE_CASE)
    private val BUILD42_PATH_REGEX = Regex("""(?:^|/)(?:42|42\.0|common)/media/""", RegexOption.IGNORE_CASE)

    fun analyze(
        relativePaths: List<String>,
        workspaceDir: File? = null,
        mode: PzArabicCodeMode = PzArabicCodeMode.AUTO
    ): PzLanguageProfile {
        val normalizedPaths = relativePaths.map { it.replace('\\', '/') }
        val isBuild42 = normalizedPaths.any { BUILD42_PATH_REGEX.containsMatchIn(it) }
        val modInfoDirs = normalizedPaths
            .filter { it.substringAfterLast('/').equals("mod.info", ignoreCase = true) }
            .map { it.substringBeforeLast('/', "") }
            .distinct()
        val isMultiMod = modInfoDirs.size > 1

        // Map translateBasePath -> paths inside it
        val rootBuckets = linkedMapOf<String, MutableList<Pair<String, String>>>() // base -> list of (langDir, subPath)
        val extraSuffixAr = normalizedPaths.any { SUFFIX_AR_REGEX.containsMatchIn(it) }
        val extraSuffixArb = normalizedPaths.any { SUFFIX_ARB_REGEX.containsMatchIn(it) }

        for (p in normalizedPaths) {
            val m = TRANSLATE_ROOT_REGEX.matchEntire(p) ?: continue
            val base = m.groupValues[1]
            val seg = m.groupValues[2]
            val rest = m.groupValues[3]
            val langDir = if (LANG_CODE_REGEX.matches(seg)) seg.uppercase() else ""
            rootBuckets.getOrPut(base) { mutableListOf() }.add(langDir to rest)
        }

        val rootInfos = mutableListOf<PzTranslateRootInfo>()
        val allLangs = linkedSetOf<String>()
        val warnings = mutableListOf<String>()
        var totalAr = if (extraSuffixAr) 1 else 0
        var totalArb = if (extraSuffixArb) 1 else 0
        var hasEn = false

        for ((base, items) in rootBuckets) {
            val langs = items.map { it.first }.filter { it.isNotEmpty() }.distinct().sorted()
            allLangs.addAll(langs)
            val enCount = items.count { it.first == "EN" && it.second.isNotBlank() && !it.second.equals("language.txt", ignoreCase = true) }
            val arCount = items.count { it.first == "AR" && it.second.isNotBlank() && !it.second.equals("language.txt", ignoreCase = true) }
            val arbCount = items.count { it.first == "ARB" && it.second.isNotBlank() && !it.second.equals("language.txt", ignoreCase = true) }
            if (enCount > 0) hasEn = true
            totalAr += arCount
            totalArb += arbCount

            val hasArLangTxt = items.any { it.first == "AR" && it.second.equals("language.txt", ignoreCase = true) }
            val hasArbLangTxt = items.any { it.first == "ARB" && it.second.equals("language.txt", ignoreCase = true) }

            // Check existing language.txt charset if workspaceDir is provided
            if (workspaceDir != null && hasArLangTxt) {
                val ltPath = "$base/AR/language.txt"
                val ltFile = File(workspaceDir, ltPath)
                if (ltFile.exists()) {
                    val ltText = runCatching { FileAnalyzer.decodeModTextWithFallback(ltFile.readBytes()) }.getOrDefault("")
                    if (!ltText.contains("UTF-8", ignoreCase = true)) {
                        warnings.add("ملف $ltPath لا يحدد charset = UTF-8؛ سيُحدّث تلقائياً عند التصدير.")
                    }
                }
            }
            if (arCount > 0 && arbCount > 0) {
                warnings.add("تم رصد مجلدي AR و ARB معاً تحت $base؛ سيُعتمد المسار المحدد لمنع التعارض داخل اللعبة.")
            }

            rootInfos.add(
                PzTranslateRootInfo(
                    translateBasePath = base,
                    existingLangFolders = langs,
                    englishFilesCount = enCount,
                    existingArFilesCount = arCount,
                    existingArbFilesCount = arbCount,
                    hasArLanguageTxt = hasArLangTxt,
                    hasArbLanguageTxt = hasArbLangTxt
                )
            )
        }

        val hasOfficialAr = totalAr > 0 || rootInfos.any { "AR" in it.existingLangFolders }
        val hasCustomArb = totalArb > 0 || rootInfos.any { "ARB" in it.existingLangFolders }

        val resolvedCode = when (mode) {
            PzArabicCodeMode.FORCE_AR -> "AR"
            PzArabicCodeMode.FORCE_ARB -> "ARB"
            PzArabicCodeMode.AUTO -> if (hasCustomArb && !hasOfficialAr) "ARB" else "AR"
        }

        val langTxtTargets = rootInfos.map { "${it.translateBasePath}/$resolvedCode/language.txt" }.distinct()
        val missingLangTxtCount = rootInfos.count { info ->
            if (resolvedCode == "ARB") !info.hasArbLanguageTxt else !info.hasArLanguageTxt
        }

        if (modInfoDirs.isEmpty() && normalizedPaths.isNotEmpty()) {
            warnings.add("لم يُعثر على ملف mod.info في جذر الأرشيف؛ تأكد أن المود يطابق بنية Steam Workshop.")
        }
        if (hasCustomArb && resolvedCode == "AR") {
            warnings.add("المود يحتوي آثار ARB غير قياسية؛ التصدير القياسي سيوحّده إلى AR الرسمي للعبة.")
        }

        val summary = buildString {
            val bTag = if (isBuild42) "Build 42 / مختلط" else "Build 41 قياسي"
            append("البنية: $bTag")
            if (isMultiMod) append(" (متعدد المجلدات: ${modInfoDirs.size})")
            append(" · جذور Translate: ${rootInfos.size}")
            append(" · المعيار العربي المعتمد: $resolvedCode")
            if (langTxtTargets.isNotEmpty()) {
                append(if (missingLangTxtCount > 0) " (سيُنشأ $missingLangTxtCount ملف language.txt تلقائياً)" else " (language.txt موجود)")
            }
        }

        return PzLanguageProfile(
            isBuild42Layout = isBuild42,
            isMultiModArchive = isMultiMod,
            translateRoots = rootInfos,
            detectedLanguageCodes = allLangs.toList(),
            hasOfficialAr = hasOfficialAr,
            hasCustomArb = hasCustomArb,
            hasEnglishSource = hasEn,
            resolvedArabicCode = resolvedCode,
            languageTxtWillBeCreated = missingLangTxtCount,
            languageTxtPaths = langTxtTargets,
            compatibilityWarnings = warnings,
            detectionSummaryAr = summary
        )
    }

    fun buildLanguageTxtContent(languageName: String = "Arabic", charset: String = "UTF-8"): String =
        "text = $languageName\ncharset = $charset\n"

    fun buildLanguageTxtBytes(): ByteArray =
        buildLanguageTxtContent().toByteArray(StandardCharsets.UTF_8)

    fun isValidLanguageTxt(content: String): Boolean {
        val hasText = Regex("""^\s*text\s*=\s*\S+""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)).containsMatchIn(content)
        val hasUtf8 = Regex("""^\s*charset\s*=\s*UTF-8\b""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)).containsMatchIn(content)
        return hasText && hasUtf8
    }
}
