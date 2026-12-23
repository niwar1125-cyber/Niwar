package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FontDownload
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.core.arabic.ArabicGameAuditReport
import com.example.core.arabic.ArabicPzShaper
import com.example.core.parsers.PzLanguageProfile
import com.example.core.parsers.TranslateTxtParser
import com.example.core.qa.FinalModVerificationReport
import com.example.core.qa.QaSeverity
import com.example.core.qa.QualityReport
import com.example.core.zip.ExportReport
import com.example.data.local.ModProjectEntity
import com.example.data.security.TranslatorSettings
import java.io.File

@Composable
fun QualityAndExportScreen(
    currentProject: ModProjectEntity?,
    qualityReport: QualityReport?,
    arabicGameAudit: ArabicGameAuditReport?,
    exportReport: ExportReport?,
    settings: TranslatorSettings,
    onRunQualityCheck: () -> Unit,
    onRunArabicGameAudit: () -> Unit,
    onBuildExportZip: (
        allowPartial: Boolean,
        createArabicFolder: Boolean,
        overwriteConflicts: Boolean,
        shapeArabicForGame: Boolean,
        visualRtlForGame: Boolean
    ) -> Unit,
    onSaveZipToUri: (Uri) -> Unit,
    onOpenReports: () -> Unit,
    modifier: Modifier = Modifier,
    languageProfile: PzLanguageProfile? = null,
    finalVerification: FinalModVerificationReport? = null,
    onRunFinalVerification: () -> Unit = {},
    advancedState: com.example.ui.AdvancedWorkspaceState = com.example.ui.AdvancedWorkspaceState(),
    operations: List<com.example.data.local.OperationRecordEntity> = emptyList(),
    provenance: List<com.example.data.local.TranslationProvenanceEntity> = emptyList(),
    onPickUpdatedZip: (Uri) -> Unit = {},
    onAnalyzeRuntimeLogText: (String) -> Unit = {},
    onImportRuntimeLogUri: (Uri) -> Unit = {},
    onBuildPreviewSandbox: () -> Unit = {},
    onApplyApprovedTerminology: (com.example.core.advanced.TerminologyTermCluster, String) -> Unit = { _, _ -> },
    onRevertSingleOperation: (Long) -> Unit = {},
    onRunFuzzSuite: () -> Unit = {},
    onToggleExtension: (String, Boolean) -> Unit = { _, _ -> },
    onLoadDemoMod: (() -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null
) {
    if (currentProject == null) {
        EmptyProjectState(
            message = "لا يوجد مشروع مفتوح للفحص والتصدير. استورد مود ZIP أو مجلداً أولاً، أو حمّل المود التجريبي.",
            modifier = modifier,
            onLoadDemoMod = onLoadDemoMod,
            onOpenImport = onOpenImport
        )
        return
    }

    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var allowPartial by remember(settings.allowPartialExport) { mutableStateOf(settings.allowPartialExport) }
    var createArabicFolder by remember(settings.createArabicFolder) { mutableStateOf(settings.createArabicFolder) }
    var overwriteConflicts by remember(settings.overwriteArabicConflicts) { mutableStateOf(settings.overwriteArabicConflicts) }
    var shapeArabicForGame by remember(settings.shapeArabicOnExport) { mutableStateOf(settings.shapeArabicOnExport) }
    var visualRtlForGame by remember(settings.visualRtlOnExport) { mutableStateOf(settings.visualRtlOnExport) }
    var previewInput by remember { mutableStateOf("حقيبة إسعافات أولية (%1\$s) - سلاح AK-47") }

    val saveZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) onSaveZipToUri(uri)
    }

    Column(modifier = modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 8.dp) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("فحص الجودة", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_quality_qa")
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("دعم العربية باللعبة", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_arabic_game_support")
            )
            Tab(
                selected = selectedTab == 2,
                onClick = { selectedTab = 2 },
                text = { Text("تصدير ZIP", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_export_zip")
            )
            Tab(
                selected = selectedTab == 3,
                onClick = { selectedTab = 3 },
                text = { Text("الأدوات الاحترافية", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_pro_tools")
            )
        }

        if (selectedTab == 3) {
            LocalizationProToolsTabContent(
                advancedState = advancedState,
                operations = operations,
                provenance = provenance,
                onPickUpdatedZip = onPickUpdatedZip,
                onAnalyzeRuntimeLogText = onAnalyzeRuntimeLogText,
                onImportRuntimeLogUri = onImportRuntimeLogUri,
                onBuildPreviewSandbox = onBuildPreviewSandbox,
                onApplyApprovedTerminology = onApplyApprovedTerminology,
                onRevertSingleOperation = onRevertSingleOperation,
                onRunFuzzSuite = onRunFuzzSuite,
                onToggleExtension = onToggleExtension,
                modifier = Modifier.weight(1f)
            )
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            when (selectedTab) {
                0 -> {
                    item {
                        ElevatedCard(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("فحص جودة الترجمة الشامل", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                Text(
                                    text = "يفحص المتغيرات المحمية، علامات الترقيم، الكلمات المكررة، النصوص الفارغة، غير المترجمة، تناسق المصطلحات، والتكرار.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = onRunQualityCheck,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("run_quality_check_button")
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.FactCheck, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text("تشغيل الفحص", maxLines = 1, softWrap = false)
                                    }
                                    OutlinedButton(
                                        onClick = onOpenReports,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Filled.Assessment, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text("تصدير التقرير", maxLines = 1, softWrap = false)
                                    }
                                }

                                if (qualityReport != null) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        StatPill("أخطاء", qualityReport.errorCount.toString(), Modifier.weight(1f))
                                        StatPill("تحذيرات", qualityReport.warningCount.toString(), Modifier.weight(1f))
                                        StatPill("ملاحظات", qualityReport.infoCount.toString(), Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }

                    item {
                        FinalModVerificationCard(
                            report = finalVerification,
                            onRunFinalVerification = onRunFinalVerification
                        )
                    }

                    if (qualityReport != null && qualityReport.issues.isNotEmpty()) {
                        items(qualityReport.issues.take(50)) { issue ->
                            val sevColor = when (issue.severity) {
                                QaSeverity.ERROR -> MaterialTheme.colorScheme.error
                                QaSeverity.WARNING -> MaterialTheme.colorScheme.tertiary
                                QaSeverity.INFO -> MaterialTheme.colorScheme.secondary
                            }
                            Card(
                                modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "[${issue.severity.labelAr}] ${issue.code.labelAr} · ${issue.filePath}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = sevColor
                                    )
                                    Text(issue.message, style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        text = "${issue.sourceText} ⇢ ${issue.translatedText.ifBlank { "(فارغ)" }}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                1 -> {
                    item {
                        ElevatedCard(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Filled.FontDownload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Text("نظام دعم العربية داخل اللعبة", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                }
                                Text(
                                    text = "يفحص ملفات خطوط المود (.fnt / .ttf)، ويكشف احتمالية انعكاس النصوص أو انفصال الحروف في محرك Project Zomboid دون تعديل ملفات اللعبة الأساسية.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = onRunArabicGameAudit,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("run_arabic_game_audit_button")
                                ) {
                                    Text("فحص الخطوط والاتجاه RTL الآن", maxLines = 1, softWrap = false)
                                }

                                if (arabicGameAudit != null) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        StatPill("عربية", arabicGameAudit.totalArabicEntries.toString(), Modifier.weight(1f))
                                        StatPill("مشكّل", arabicGameAudit.preShapedCount.toString(), Modifier.weight(1f))
                                        StatPill("خطر BiDi", arabicGameAudit.reversedHazardCount.toString(), Modifier.weight(1f))
                                    }
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(arabicGameAudit.fontCheck.note, style = MaterialTheme.typography.bodySmall)
                                            arabicGameAudit.fontCheck.fontsSupportingArabic.forEach { fontPath ->
                                                Text(
                                                    text = "• يدعم العربية: $fontPath",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            arabicGameAudit.fontCheck.fontsMissingArabic.forEach { fontPath ->
                                                Text(
                                                    text = "• خط بدون محارف عربية: $fontPath",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.tertiary
                                                )
                                            }
                                            arabicGameAudit.diagnostics.take(15).forEach { diag ->
                                                Text(
                                                    text = "• ${diag.issueTitle} (${diag.filePath}): ${diag.detail}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.tertiary
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (languageProfile != null) {
                        item {
                            ElevatedCard(
                                modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp).testTag("pz_language_profile_card"),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text("توافق بنية اللغة التلقائي (AR / ARB & Build 41/42)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                    Text(languageProfile.detectionSummaryAr, style = MaterialTheme.typography.bodySmall)
                                    if (languageProfile.detectedLanguageCodes.isNotEmpty()) {
                                        Text(
                                            text = "اللغات المكتشفة: ${languageProfile.detectedLanguageCodes.joinToString(", ")}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                    languageProfile.compatibilityWarnings.forEach { warn ->
                                        Text(
                                            text = "• $warn",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.tertiary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Live Interactive Arabic Shaping + BiDi Preview for PZ bitmap fonts
                    item {
                        ElevatedCard(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            val shapedOnly = remember(previewInput) {
                                ArabicPzShaper.shapeArabicLetters(previewInput)
                            }
                            val visualPz = remember(previewInput) {
                                ArabicPzShaper.prepareForProjectZomboid(previewInput, visualRtlForLtrRenderer = true)
                            }
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("معاينة تشكيل الحروف واتجاه العرض داخل اللعبة", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
                                OutlinedTextField(
                                    value = previewInput,
                                    onValueChange = { previewInput = it },
                                    label = { Text("جرّب نصاً عربياً مختلطاً برموز أو أرقام") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text("1) حروف متصلة (Presentation Forms):", style = MaterialTheme.typography.labelMedium)
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(shapedOnly, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                                }
                                Text("2) مخرج محاذاة LTR داخل اللعبة (Visual RTL + إبقاء اللاتيني والأرقام %1\$s):", style = MaterialTheme.typography.labelMedium)
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(visualPz, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    item {
                        ElevatedCard(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("تصدير المود المعرّب (ZIP)", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                Surface(
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = TranslateTxtParser.arabicEngineAdvisory(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                                if (languageProfile != null) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(languageProfile.detectionSummaryAr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                            if (languageProfile.languageTxtPaths.isNotEmpty()) {
                                                Text(
                                                    text = "ملفات language.txt المعتمدة: ${languageProfile.languageTxtPaths.joinToString(", ")}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.secondary
                                                )
                                            }
                                        }
                                    }
                                }
                                val activeCode = languageProfile?.resolvedArabicCode ?: "AR"
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = createArabicFolder, onCheckedChange = { createArabicFolder = it })
                                    Text("إنشاء مجلد Translate/$activeCode ودمجه مع إبقاء EN سليمة", style = MaterialTheme.typography.bodySmall)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = allowPartial, onCheckedChange = { allowPartial = it })
                                    Text("السماح بالتصدير الجزئي مع إبقاء النصوص غير المترجمة", style = MaterialTheme.typography.bodySmall)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = overwriteConflicts, onCheckedChange = { overwriteConflicts = it })
                                    Text("تحديث قيم Translate/$activeCode الموجودة عند التعارض", style = MaterialTheme.typography.bodySmall)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = shapeArabicForGame, onCheckedChange = { shapeArabicForGame = it })
                                    Text("تشكيل الحروف المتصلة يدوياً (للخطوط القديمة فقط — اتركه معطلاً لـ Zomdroid)", style = MaterialTheme.typography.bodySmall)
                                }
                                if (shapeArabicForGame) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "تحذير مهم: خطوط Zomdroid و PZ Build 41/42 العربية تعرض الحروف المشكلة يدوياً كـ ????. أبقِ هذا الخيار معطلاً ما لم تستخدم خطاً نقطياً قديماً لا يدعم العربية (مع حماية mod.info تلقائياً).",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = visualRtlForGame, onCheckedChange = { visualRtlForGame = it })
                                        Text("إعادة ترتيب RTL لمحركات العرض LTR", style = MaterialTheme.typography.bodySmall)
                                    }
                                }

                                Button(
                                    onClick = {
                                        onBuildExportZip(
                                            allowPartial,
                                            createArabicFolder,
                                            overwriteConflicts,
                                            shapeArabicForGame,
                                            visualRtlForGame
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp)
                                        .testTag("build_export_zip_button")
                                ) {
                                    Icon(Icons.Filled.Archive, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("فحص الملفات وبناء ZIP المعرّب", maxLines = 1, softWrap = false)
                                }

                                if (exportReport != null) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                                Text("تم إنشاء ZIP والتحقق من CRC32 بنجاح (${exportReport.resolvedArabicCode})", fontWeight = FontWeight.Bold)
                                            }
                                            Text(
                                                text = "الملفات الأصلية: ${exportReport.originalFileCount} · الناتجة: ${exportReport.outputFileCount}\n" +
                                                    "ملفات ${exportReport.resolvedArabicCode} جديدة: ${exportReport.newArabicFiles} · مدمجة: ${exportReport.mergedArabicFiles} (مضاف ${exportReport.mergedKeysAdded}، محدث ${exportReport.mergedKeysUpdated})\n" +
                                                    "مفاتيح Lua المحوّلة إلى getText: ${exportReport.externalizedLuaKeysCount} · language.txt: ${exportReport.languageTxtFilesCount} · ترجمات: ${exportReport.appliedTranslationsCount}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                            if (exportReport.diffAuditSummary.isNotBlank()) {
                                                Text(
                                                    text = exportReport.diffAuditSummary,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                                )
                                            }
                                            advancedState.releaseVerification?.let { rv ->
                                                Text(
                                                    text = "التحقق بإعادة فتح الحزمة: ${rv.summaryAr}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (rv.verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                                )
                                            }
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Button(
                                                    onClick = { saveZipLauncher.launch(exportReport.outputZipFile.name) },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .testTag("save_exported_zip_button")
                                                ) {
                                                    Icon(Icons.Filled.Download, contentDescription = null)
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("حفظ في الجهاز", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                                                }
                                                FilledTonalButton(
                                                    onClick = { shareExportedZip(context, exportReport.outputZipFile) },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .testTag("share_exported_zip_button")
                                                ) {
                                                    Icon(Icons.Filled.Share, contentDescription = null)
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("مشاركة", maxLines = 1, softWrap = false)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun shareExportedZip(context: android.content.Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "مشاركة المود المعرّب"))
}
