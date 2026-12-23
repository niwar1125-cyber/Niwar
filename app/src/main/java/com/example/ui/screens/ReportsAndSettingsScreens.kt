package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.advanced.EvidenceVerdict
import com.example.core.advanced.ReleasePackageVerificationReport
import com.example.core.advanced.TranslationEvidenceReport
import com.example.core.api.EngineTestResult
import com.example.core.api.GeminiModelOption
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationEngine
import com.example.core.exchange.ComprehensiveProjectReport
import com.example.core.exchange.EnginePerformanceSummary
import com.example.core.exchange.FileReportOutcome
import com.example.core.exchange.FileStatusSummary
import com.example.core.parsers.PzArabicCodeMode
import com.example.core.qa.FinalModVerificationReport
import com.example.data.local.ChangeHistoryEntity
import com.example.data.local.ModProjectEntity
import com.example.data.security.ArabicStyleMode
import com.example.data.security.TranslatorSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ReportsScreen(
    currentProject: ModProjectEntity?,
    report: ComprehensiveProjectReport?,
    history: List<ChangeHistoryEntity>,
    onRefreshReport: () -> Unit,
    onExportReportJson: (Uri) -> Unit,
    onExportReportTxt: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    finalVerification: FinalModVerificationReport? = null,
    onRunFinalVerification: () -> Unit = {},
    evidenceReport: TranslationEvidenceReport? = null,
    onRunEvidenceCheck: () -> Unit = {},
    releaseVerification: ReleasePackageVerificationReport? = null,
    onExportReportHtml: (Uri) -> Unit = {},
    onExportReportPdf: (Uri) -> Unit = {},
    onLoadDemoMod: (() -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null
) {
    if (currentProject == null) {
        EmptyProjectState(
            message = "لا يوجد مشروع مفتوح لعرض تقاريره. حمّل موداً أو استورد ZIP أولاً.",
            modifier = modifier,
            onLoadDemoMod = onLoadDemoMod,
            onOpenImport = onOpenImport
        )
        return
    }

    LaunchedEffect(currentProject.id) {
        onRefreshReport()
    }

    var selectedOutcome by remember(currentProject.id) { mutableStateOf<FileReportOutcome?>(null) }

    val jsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) onExportReportJson(uri)
    }
    val txtLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) onExportReportTxt(uri)
    }
    val htmlLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        if (uri != null) onExportReportHtml(uri)
    }
    val pdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) onExportReportPdf(uri)
    }

    val fileStatuses = report?.fileStatuses.orEmpty()
    val filteredFiles = remember(fileStatuses, selectedOutcome) {
        if (selectedOutcome == null) emptyList()
        else fileStatuses.filter { it.outcome == selectedOutcome }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("reports_lazy_column"),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (report == null) {
            item {
                ElevatedCard(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .testTag("reports_loading_card")
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text("جاري تجهيز التقرير التفصيلي…", style = MaterialTheme.typography.titleSmall)
                            Text("يتم حساب إحصائيات المحركات وحالة كل ملف.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(onClick = onRefreshReport) {
                            Text("تحديث")
                        }
                    }
                }
            }
        }
        if (report != null) {
            item {
                MultiEngineReportCard(report = report)
            }
            item {
                ElevatedCard(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth(),
                    colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("حالة ملفات المود (اضغط للتصفية)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            if (selectedOutcome != null) {
                                Text(
                                    text = "إظهار الكل",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.clickable { selectedOutcome = null }
                                )
                            }
                        }

                        val cSuccess = fileStatuses.count { it.outcome == FileReportOutcome.TRANSLATED_SUCCESS }
                        val cFailed = fileStatuses.count { it.outcome == FileReportOutcome.FAILED }
                        val cIncomplete = fileStatuses.count { it.outcome == FileReportOutcome.UNABLE_OR_INCOMPLETE }
                        val cSkipped = fileStatuses.count { it.outcome == FileReportOutcome.SKIPPED_NO_TEXT }
                        val cErrors = fileStatuses.count { it.outcome == FileReportOutcome.HAS_ERRORS }

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CompactReportStatusBox(
                                title = "تمت بنجاح",
                                count = cSuccess,
                                accentColor = MaterialTheme.colorScheme.primary,
                                icon = Icons.Filled.CheckCircle,
                                selected = selectedOutcome == FileReportOutcome.TRANSLATED_SUCCESS,
                                onClick = {
                                    selectedOutcome = if (selectedOutcome == FileReportOutcome.TRANSLATED_SUCCESS) null else FileReportOutcome.TRANSLATED_SUCCESS
                                },
                                modifier = Modifier.weight(1f).testTag("report_file_box_success")
                            )
                            CompactReportStatusBox(
                                title = "فشلت ترجمتها",
                                count = cFailed,
                                accentColor = MaterialTheme.colorScheme.error,
                                icon = Icons.Filled.ErrorOutline,
                                selected = selectedOutcome == FileReportOutcome.FAILED,
                                onClick = {
                                    selectedOutcome = if (selectedOutcome == FileReportOutcome.FAILED) null else FileReportOutcome.FAILED
                                },
                                modifier = Modifier.weight(1f).testTag("report_file_box_failed")
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CompactReportStatusBox(
                                title = "لم تستطع الترجمة",
                                count = cIncomplete,
                                accentColor = MaterialTheme.colorScheme.secondary,
                                icon = Icons.Filled.HourglassEmpty,
                                selected = selectedOutcome == FileReportOutcome.UNABLE_OR_INCOMPLETE,
                                onClick = {
                                    selectedOutcome = if (selectedOutcome == FileReportOutcome.UNABLE_OR_INCOMPLETE) null else FileReportOutcome.UNABLE_OR_INCOMPLETE
                                },
                                modifier = Modifier.weight(1f).testTag("report_file_box_incomplete")
                            )
                            CompactReportStatusBox(
                                title = "بلا نصوص (متجاوز)",
                                count = cSkipped,
                                accentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                icon = Icons.Filled.SkipNext,
                                selected = selectedOutcome == FileReportOutcome.SKIPPED_NO_TEXT,
                                onClick = {
                                    selectedOutcome = if (selectedOutcome == FileReportOutcome.SKIPPED_NO_TEXT) null else FileReportOutcome.SKIPPED_NO_TEXT
                                },
                                modifier = Modifier.weight(1f).testTag("report_file_box_skipped")
                            )
                        }
                        CompactReportStatusBox(
                            title = "أخطاء تحتاج إلى إصلاح",
                            count = cErrors,
                            accentColor = MaterialTheme.colorScheme.tertiary,
                            icon = Icons.Filled.Build,
                            selected = selectedOutcome == FileReportOutcome.HAS_ERRORS,
                            onClick = {
                                selectedOutcome = if (selectedOutcome == FileReportOutcome.HAS_ERRORS) null else FileReportOutcome.HAS_ERRORS
                            },
                            modifier = Modifier.fillMaxWidth().testTag("report_file_box_errors")
                        )
                    }
                }
            }

            if (selectedOutcome != null) {
                item {
                    Text(
                        text = "${selectedOutcome?.labelAr} (${filteredFiles.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                    )
                }
                if (filteredFiles.isEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Text(
                                text = "لا توجد ملفات ضمن هذه الفئة حالياً.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                } else {
                    items(filteredFiles.take(80), key = { "${it.outcome.name}:${it.path}" }) { fs ->
                        ReportFileStatusRow(fs)
                    }
                }
            }
        }

        item {
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("التقرير الشامل للتعريب", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        IconButton(onClick = onRefreshReport) {
                            Icon(Icons.Filled.Refresh, contentDescription = "تحديث التقرير")
                        }
                    }

                    if (report != null) {
                        Text(report.toPlainText(), style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { jsonLauncher.launch("${currentProject.archiveName}_report.json") },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("export_report_json_button")
                            ) {
                                Icon(Icons.Filled.Download, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("تصدير JSON", maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = { txtLauncher.launch("${currentProject.archiveName}_report.txt") },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("export_report_txt_button")
                            ) {
                                Icon(Icons.Filled.Download, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("تصدير TXT", maxLines = 1, softWrap = false)
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                onClick = { htmlLauncher.launch("${currentProject.archiveName}_report.html") },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("export_report_html_button")
                            ) {
                                Icon(Icons.Filled.Download, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("تصدير HTML", maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = { pdfLauncher.launch("${currentProject.archiveName}_report.pdf") },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("export_report_pdf_button")
                            ) {
                                Icon(Icons.Filled.Download, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("تصدير PDF", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }

        item {
            ElevatedCard(
                modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("فاحص أدلة الترجمة (Evidence Checker)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Button(
                        onClick = onRunEvidenceCheck,
                        modifier = Modifier.fillMaxWidth().testTag("run_evidence_check_button")
                    ) {
                        Text("تدقيق الأدلة قبل التصدير النهائي", maxLines = 1, softWrap = false)
                    }
                    if (evidenceReport != null) {
                        val badgeColor = when (evidenceReport.overallVerdict) {
                            EvidenceVerdict.PASSED -> MaterialTheme.colorScheme.primary
                            EvidenceVerdict.NEEDS_REVIEW -> MaterialTheme.colorScheme.tertiary
                            EvidenceVerdict.FAILED -> MaterialTheme.colorScheme.error
                        }
                        Text(evidenceReport.summaryAr, style = MaterialTheme.typography.labelLarge, color = badgeColor, fontWeight = FontWeight.Bold)
                        evidenceReport.checks.forEach { chk ->
                            Text("• [${chk.verdict.labelAr}] ${chk.titleAr}: ${chk.detailAr}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (releaseVerification != null) {
                        Surface(
                            color = if (releaseVerification.verified) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "تحقق حزمة ZIP النهائية: ${releaseVerification.summaryAr}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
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

        item {
            Row(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Filled.History, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                Text("سجل التعديلات (${history.size})", style = MaterialTheme.typography.titleSmall)
            }
        }

        items(history.take(50), key = { it.id }) { event ->
            val timeStr = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(event.timestampMillis))
            Card(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "[${event.sourceType}] $timeStr · ${event.filePath}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = "${event.previousText.ifBlank { "(فارغ)" }} ⇢ ${event.newText}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    settings: TranslatorSettings,
    engineTestResult: EngineTestResult?,
    isTestingEngine: Boolean,
    onTestEngine: (TranslatorSettings) -> Unit,
    onSaveSettings: (TranslatorSettings) -> Unit,
    onResetDefaults: () -> Unit,
    modifier: Modifier = Modifier,
    perEngineTestResults: Map<TranslationEngine, EngineTestResult> = emptyMap(),
    testingEngines: Set<TranslationEngine> = emptySet(),
    onTestSpecificEngine: (TranslationEngine, TranslatorSettings) -> Unit = { _, _ -> }
) {
    var selectedEngineName by remember(settings.engineName) { mutableStateOf(settings.engineName) }
    var multiEngineModeName by remember(settings.multiEngineModeName) { mutableStateOf(settings.multiEngineModeName) }
    var enabledEngineNames by remember(settings.enabledEngines) { mutableStateOf(settings.enabledEngines) }
    var sourceLang by remember(settings.sourceLang) { mutableStateOf(settings.sourceLang) }
    var targetLang by remember(settings.targetLang) { mutableStateOf(settings.targetLang) }

    var microsoftApiKey by remember(settings.microsoftApiKey) { mutableStateOf(settings.microsoftApiKey) }
    var microsoftRegion by remember(settings.microsoftRegion) { mutableStateOf(settings.microsoftRegion) }
    var showMicrosoftOptional by remember { mutableStateOf(settings.microsoftApiKey.isNotBlank()) }
    var deeplEndpoint by remember(settings.deeplEndpoint) { mutableStateOf(settings.deeplEndpoint) }
    var deeplApiKey by remember(settings.deeplApiKey) { mutableStateOf(settings.deeplApiKey) }
    var libreEndpoint by remember(settings.libreEndpoint) { mutableStateOf(settings.libreEndpoint) }
    var libreApiKey by remember(settings.libreApiKey) { mutableStateOf(settings.libreApiKey) }
    var openaiEndpoint by remember(settings.openaiEndpoint) { mutableStateOf(settings.openaiEndpoint) }
    var openaiApiKey by remember(settings.openaiApiKey) { mutableStateOf(settings.openaiApiKey) }
    var openaiModel by remember(settings.openaiModel) { mutableStateOf(settings.openaiModel) }

    var customEndpoint by remember(settings.customEndpoint) { mutableStateOf(settings.customEndpoint) }
    var optionalApiKey by remember(settings.optionalApiKey) { mutableStateOf(settings.optionalApiKey) }
    var optionalModel by remember(settings.optionalModel) { mutableStateOf(settings.optionalModel) }

    var batchSize by remember(settings.batchSize) { mutableStateOf(settings.batchSize.toString()) }
    var delayMs by remember(settings.delayBetweenBatchesMs) { mutableStateOf(settings.delayBetweenBatchesMs.toString()) }
    var maxRetries by remember(settings.maxRetries) { mutableStateOf(settings.maxRetries.toString()) }
    var timeoutSec by remember(settings.timeoutSeconds) { mutableStateOf(settings.timeoutSeconds.toString()) }
    var autoTranslateOnImport by remember(settings.autoTranslateOnImport) { mutableStateOf(settings.autoTranslateOnImport) }
    var createArabicFolder by remember(settings.createArabicFolder) { mutableStateOf(settings.createArabicFolder) }
    var allowPartialExport by remember(settings.allowPartialExport) { mutableStateOf(settings.allowPartialExport) }
    var overwriteArabicConflicts by remember(settings.overwriteArabicConflicts) { mutableStateOf(settings.overwriteArabicConflicts) }
    var shapeArabicOnExport by remember(settings.shapeArabicOnExport) { mutableStateOf(settings.shapeArabicOnExport) }
    var pzArabicModeName by remember(settings.pzArabicCodeMode) { mutableStateOf(settings.pzArabicCodeMode) }
    var generateLanguageTxt by remember(settings.generateLanguageTxt) { mutableStateOf(settings.generateLanguageTxt) }
    var externalizeLuaToTranslate by remember(settings.externalizeLuaToTranslate) { mutableStateOf(settings.externalizeLuaToTranslate) }
    var arabicStyleModeName by remember(settings.arabicStyleMode) { mutableStateOf(settings.arabicStyleMode) }
    var fontScale by remember(settings.uiFontScale) { mutableFloatStateOf(settings.uiFontScale) }
    var uiLanguage by remember(settings.uiLanguage) { mutableStateOf(settings.uiLanguage) }
    var aiMultiPassEnabled by remember(settings.aiMultiPassEnabled) { mutableStateOf(settings.aiMultiPassEnabled) }
    var enableBackTranslationCheck by remember(settings.enableBackTranslationCheck) { mutableStateOf(settings.enableBackTranslationCheck) }
    var geminiModelOptionName by remember(settings.geminiModelOption) { mutableStateOf(settings.geminiModelOption) }
    var onlyChangedFilesOnBatch by remember(settings.onlyChangedFilesOnBatch) { mutableStateOf(settings.onlyChangedFilesOnBatch) }

    val activeEngine = runCatching { TranslationEngine.valueOf(selectedEngineName) }
        .getOrDefault(TranslationEngine.GOOGLE_TRANSLATE)
    val activeMultiMode = runCatching { MultiEngineMode.valueOf(multiEngineModeName) }
        .getOrDefault(MultiEngineMode.FAST_PARALLEL)
    val activePzMode = runCatching { PzArabicCodeMode.valueOf(pzArabicModeName) }
        .getOrDefault(PzArabicCodeMode.AUTO)
    val activeStyleMode = runCatching { ArabicStyleMode.valueOf(arabicStyleModeName) }
        .getOrDefault(ArabicStyleMode.FUSHA_CLEAR)
    val activeGeminiModel = runCatching { GeminiModelOption.valueOf(geminiModelOptionName) }
        .getOrDefault(GeminiModelOption.AUTO_ADAPTIVE)

    fun switchPrimaryEngine(target: TranslationEngine) {
        selectedEngineName = target.name
        // Auto-ensure newly chosen primary engine is enabled
        enabledEngineNames = enabledEngineNames + target.name
        when (target) {
            TranslationEngine.DEEPL -> {
                customEndpoint = deeplEndpoint
                optionalApiKey = deeplApiKey
            }
            TranslationEngine.LIBRE_TRANSLATE -> {
                customEndpoint = libreEndpoint
                optionalApiKey = libreApiKey
            }
            TranslationEngine.OPENAI_COMPATIBLE -> {
                customEndpoint = openaiEndpoint
                optionalApiKey = openaiApiKey
                optionalModel = openaiModel
            }
            else -> {
                customEndpoint = ""
                optionalApiKey = ""
            }
        }
    }

    fun buildCandidateSettings(): TranslatorSettings = settings.copy(
        engineName = activeEngine.name,
        multiEngineModeName = activeMultiMode.name,
        enabledEngines = enabledEngineNames.ifEmpty { setOf(activeEngine.name) },
        sourceLang = sourceLang.ifBlank { "en" },
        targetLang = targetLang.ifBlank { "ar" },
        customEndpoint = customEndpoint.trim(),
        optionalApiKey = optionalApiKey.trim(),
        optionalModel = optionalModel.ifBlank { "gpt-4o-mini" },
        microsoftApiKey = microsoftApiKey.trim(),
        microsoftRegion = microsoftRegion.trim(),
        deeplEndpoint = deeplEndpoint.trim(),
        deeplApiKey = deeplApiKey.trim(),
        libreEndpoint = libreEndpoint.trim(),
        libreApiKey = libreApiKey.trim(),
        openaiEndpoint = openaiEndpoint.trim(),
        openaiApiKey = openaiApiKey.trim(),
        openaiModel = optionalModel.ifBlank { "gpt-4o-mini" },
        batchSize = (batchSize.toIntOrNull() ?: 32).coerceIn(1, 60),
        delayBetweenBatchesMs = (delayMs.toIntOrNull() ?: 80).coerceIn(0, 5000),
        maxRetries = (maxRetries.toIntOrNull() ?: 4).coerceIn(0, 6),
        timeoutSeconds = (timeoutSec.toIntOrNull() ?: 30).coerceIn(10, 120),
        autoTranslateOnImport = autoTranslateOnImport,
        createArabicFolder = createArabicFolder,
        allowPartialExport = allowPartialExport,
        overwriteArabicConflicts = overwriteArabicConflicts,
        shapeArabicOnExport = shapeArabicOnExport,
        pzArabicCodeMode = activePzMode.name,
        generateLanguageTxt = generateLanguageTxt,
        externalizeLuaToTranslate = externalizeLuaToTranslate,
        arabicStyleMode = activeStyleMode.name,
        uiFontScale = fontScale.coerceIn(0.85f, 1.35f),
        uiLanguage = uiLanguage,
        aiMultiPassEnabled = aiMultiPassEnabled,
        enableBackTranslationCheck = enableBackTranslationCheck,
        geminiModelOption = activeGeminiModel.name,
        onlyChangedFilesOnBatch = onlyChangedFilesOnBatch
    )

    val candidateSettings = buildCandidateSettings()
    val hasUnsavedChanges = candidateSettings != settings

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (hasUnsavedChanges) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .testTag("settings_unsaved_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "لديك تعديلات غير محفوظة — اضغط حفظ لتطبيقها فوراً.",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { onSaveSettings(candidateSettings) },
                        modifier = Modifier.testTag("settings_quick_save_button")
                    ) {
                        Text("حفظ الآن", maxLines = 1, softWrap = false)
                    }
                }
            }
        }

        // Card 1: Multi-Engine Translation System + Toggles + Live Connection Tests
        ElevatedCard(
                modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Translate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("نظام الترجمة متعدد المحركات", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    }

                    Text(
                        text = activeMultiMode.descriptionAr,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        MultiEngineMode.entries.forEach { mode ->
                            FilterChip(
                                selected = activeMultiMode == mode,
                                onClick = { multiEngineModeName = mode.name },
                                label = { Text(mode.labelAr, maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag("mode_chip_${mode.name}")
                            )
                        }
                    }

                    Text("المحرك الأساسي وإعدادات الخوادم", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
                    Text(activeEngine.descriptionAr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(activeEngine.usageLimitNoteAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TranslationEngine.entries.forEach { eng ->
                            FilterChip(
                                selected = activeEngine == eng,
                                onClick = { switchPrimaryEngine(eng) },
                                label = { Text(eng.labelAr.substringBefore(" ("), maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag("engine_chip_${eng.name}")
                            )
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = sourceLang,
                            onValueChange = { sourceLang = it.trim().take(8) },
                            label = { Text("لغة المصدر (en)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = targetLang,
                            onValueChange = { targetLang = it.trim().take(8) },
                            label = { Text("لغة الهدف (ar)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Optional Azure credentials for Microsoft (hidden by default so keyless test assertions stay intact)
                    if (activeEngine == TranslationEngine.MICROSOFT_TRANSLATOR) {
                        TextButton(
                            onClick = { showMicrosoftOptional = !showMicrosoftOptional },
                            modifier = Modifier.testTag("ms_azure_toggle")
                        ) {
                            Text(if (showMicrosoftOptional) "إخفاء مفتاح Azure الاختياري" else "إضافة مفتاح Azure الاختياري (غير مطلوب للتشغيل)")
                        }
                        if (showMicrosoftOptional) {
                            OutlinedTextField(
                                value = microsoftApiKey,
                                onValueChange = { microsoftApiKey = it },
                                label = { Text("مفتاح Azure Translator (اختياري)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("ms_azure_key_input")
                            )
                            OutlinedTextField(
                                value = microsoftRegion,
                                onValueChange = { microsoftRegion = it },
                                label = { Text("منطقة Azure (مثل westeurope — اختياري)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("ms_azure_region_input")
                            )
                        }
                    }

                    // Render custom endpoint / optional key ONLY when user selects a custom-endpoint engine
                    if (activeEngine.requiresCustomEndpoint) {
                        OutlinedTextField(
                            value = customEndpoint,
                            onValueChange = { value ->
                                customEndpoint = value
                                when (activeEngine) {
                                    TranslationEngine.DEEPL -> deeplEndpoint = value
                                    TranslationEngine.LIBRE_TRANSLATE -> libreEndpoint = value
                                    TranslationEngine.OPENAI_COMPATIBLE -> openaiEndpoint = value
                                    else -> Unit
                                }
                            },
                            label = { Text("رابط الخادم المخصص (اختياري)") },
                            placeholder = {
                                Text(
                                    when (activeEngine) {
                                        TranslationEngine.DEEPL -> "https://api-free.deepl.com/v2/translate أو رابط DeepLX"
                                        TranslationEngine.LIBRE_TRANSLATE -> "https://libretranslate.com/translate"
                                        else -> "https://api.openai.com/v1/chat/completions"
                                    }
                                )
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_endpoint_input")
                        )
                        OutlinedTextField(
                            value = optionalApiKey,
                            onValueChange = { value ->
                                optionalApiKey = value
                                when (activeEngine) {
                                    TranslationEngine.DEEPL -> deeplApiKey = value
                                    TranslationEngine.LIBRE_TRANSLATE -> libreApiKey = value
                                    TranslationEngine.OPENAI_COMPATIBLE -> openaiApiKey = value
                                    else -> Unit
                                }
                            },
                            label = {
                                Text(
                                    if (activeEngine == TranslationEngine.DEEPL) "مفتاح DeepL-Auth-Key (اختياري مع DeepLX)"
                                    else "مفتاح الخادم الخاص (اختياري لهذا المحرك فقط)"
                                )
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_apikey_input")
                        )
                        if (activeEngine == TranslationEngine.OPENAI_COMPATIBLE) {
                            OutlinedTextField(
                                value = optionalModel,
                                onValueChange = { value ->
                                    optionalModel = value
                                    openaiModel = value
                                },
                                label = { Text("اسم النموذج (مثل gpt-4o-mini أو qwen2.5:7b)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("openai_model_input")
                            )
                            Text("قوالب سريعة للخوادم المفتوحة و OpenAI:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                FilterChip(
                                    selected = customEndpoint.contains("11434") || customEndpoint.contains("localhost") || customEndpoint.contains("127.0.0.1"),
                                    onClick = {
                                        val ep = "http://127.0.0.1:11434/v1/chat/completions"
                                        customEndpoint = ep
                                        openaiEndpoint = ep
                                        optionalModel = "qwen2.5:7b"
                                        openaiModel = "qwen2.5:7b"
                                    },
                                    label = { Text("Ollama محلي (بلا مفتاح)", maxLines = 1, softWrap = false) },
                                    modifier = Modifier.testTag("openai_preset_ollama")
                                )
                                FilterChip(
                                    selected = customEndpoint.contains("api.openai.com"),
                                    onClick = {
                                        val ep = "https://api.openai.com/v1/chat/completions"
                                        customEndpoint = ep
                                        openaiEndpoint = ep
                                        optionalModel = "gpt-4o-mini"
                                        openaiModel = "gpt-4o-mini"
                                    },
                                    label = { Text("OpenAI GPT-4o-mini", maxLines = 1, softWrap = false) },
                                    modifier = Modifier.testTag("openai_preset_openai")
                                )
                                FilterChip(
                                    selected = customEndpoint.contains("api.groq.com"),
                                    onClick = {
                                        val ep = "https://api.groq.com/openai/v1/chat/completions"
                                        customEndpoint = ep
                                        openaiEndpoint = ep
                                        optionalModel = "llama-3.3-70b-versatile"
                                        openaiModel = "llama-3.3-70b-versatile"
                                    },
                                    label = { Text("Groq Llama 3.3", maxLines = 1, softWrap = false) },
                                    modifier = Modifier.testTag("openai_preset_groq")
                                )
                                FilterChip(
                                    selected = customEndpoint.contains("openrouter.ai"),
                                    onClick = {
                                        val ep = "https://openrouter.ai/api/v1/chat/completions"
                                        customEndpoint = ep
                                        openaiEndpoint = ep
                                        optionalModel = "google/gemini-2.5-flash"
                                        openaiModel = "google/gemini-2.5-flash"
                                    },
                                    label = { Text("OpenRouter", maxLines = 1, softWrap = false) },
                                    modifier = Modifier.testTag("openai_preset_openrouter")
                                )
                            }
                        }
                    }

                    // Gemini AI tiered model picker (shown whenever Gemini is primary or enabled)
                    if (activeEngine == TranslationEngine.GEMINI_AI || TranslationEngine.GEMINI_AI.name in enabledEngineNames) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().testTag("gemini_model_selector_card")
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "اختيار نموذج Gemini AI (التبديل المرن حسب الصعوبة)",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = activeGeminiModel.tierNoteAr,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                @OptIn(ExperimentalLayoutApi::class)
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    GeminiModelOption.entries.forEach { opt ->
                                        FilterChip(
                                            selected = activeGeminiModel == opt,
                                            onClick = { geminiModelOptionName = opt.name },
                                            label = { Text(opt.shortLabelAr, maxLines = 1, softWrap = false) },
                                            modifier = Modifier.testTag("gemini_model_chip_${opt.name}")
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Enable / disable & test each engine independently
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "تفعيل وتعطيل المحركات والاختبار الفوري (${enabledEngineNames.size}/${TranslationEngine.entries.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            TranslationEngine.entries.forEach { eng ->
                                val isEnabled = eng.name in enabledEngineNames
                                val isEngTesting = eng in testingEngines
                                val engRes = perEngineTestResults[eng]
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = eng.labelAr + if (eng == activeEngine) " (أساسي)" else "",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (isEnabled) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (engRes != null) {
                                            val modelBadge = if (engRes.modelUsed.isNotBlank()) " · ${engRes.modelUsed}" else ""
                                            Text(
                                                text = if (engRes.success) "متصل (${engRes.latencyMs}ms$modelBadge): ${engRes.sampleOutput}" else engRes.detailMessage,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (engRes.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { onTestSpecificEngine(eng, buildCandidateSettings()) },
                                        enabled = !isEngTesting,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        modifier = Modifier.testTag("engine_test_btn_${eng.name}")
                                    ) {
                                        if (isEngTesting) {
                                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                        } else {
                                            Text("فحص", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                                        }
                                    }
                                    Switch(
                                        checked = isEnabled,
                                        onCheckedChange = { checked ->
                                            val next = if (checked) {
                                                enabledEngineNames + eng.name
                                            } else {
                                                val reduced = enabledEngineNames - eng.name
                                                if (reduced.isEmpty()) enabledEngineNames else reduced
                                            }
                                            enabledEngineNames = next
                                        },
                                        modifier = Modifier.testTag("engine_toggle_${eng.name}")
                                    )
                                }
                            }
                        }
                    }

                    // Real HTTP connectivity test trigger & genuine result card
                    FilledTonalButton(
                        onClick = { onTestEngine(buildCandidateSettings()) },
                        enabled = !isTestingEngine,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("test_engine_connection_button")
                    ) {
                        if (isTestingEngine) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("جاري فحص الاتصال بالمحرك…")
                        } else {
                            Icon(Icons.Filled.NetworkCheck, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("فحص المحرك الأساسي الآن (اختبار حي)", maxLines = 1, softWrap = false)
                        }
                    }

                    if (engineTestResult != null) {
                        Surface(
                            color = if (engineTestResult.success) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (engineTestResult.success) Icons.Filled.CloudDone else Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (engineTestResult.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = engineTestResult.detailMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (engineTestResult.success) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
            }

        // Card 2: Batching, Font Zoom & Export Defaults
        ElevatedCard(
            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("ضبط الدفعات والمظهر", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = batchSize,
                            onValueChange = { batchSize = it.filter { ch -> ch.isDigit() } },
                            label = { Text("حجم الدفعة (1-60)") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_batch_size_input")
                        )
                        OutlinedTextField(
                            value = delayMs,
                            onValueChange = { delayMs = it.filter { ch -> ch.isDigit() } },
                            label = { Text("فاصل الدفعات (ms)") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_delay_input")
                        )
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = maxRetries,
                            onValueChange = { maxRetries = it.filter { ch -> ch.isDigit() } },
                            label = { Text("إعادة المحاولة (0-6)") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_retries_input")
                        )
                        OutlinedTextField(
                            value = timeoutSec,
                            onValueChange = { timeoutSec = it.filter { ch -> ch.isDigit() } },
                            label = { Text("المهلة (ثانية)") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_timeout_input")
                        )
                    }

                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("حجم خط التطبيق", style = MaterialTheme.typography.titleSmall)
                            Text("${(fontScale * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(
                            value = fontScale,
                            onValueChange = { fontScale = it },
                            valueRange = 0.85f..1.35f,
                            steps = 9,
                            modifier = Modifier.testTag("settings_font_scale_slider")
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = autoTranslateOnImport, onCheckedChange = { autoTranslateOnImport = it })
                        Text("بدء الترجمة للعربية تلقائياً فور استيراد المود", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = createArabicFolder, onCheckedChange = { createArabicFolder = it })
                        Text("إنشاء مجلد Translate/AR تلقائياً ودمج الموجود", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = allowPartialExport, onCheckedChange = { allowPartialExport = it })
                        Text("السماح بالتصدير الجزئي افتراضياً", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = overwriteArabicConflicts, onCheckedChange = { overwriteArabicConflicts = it })
                        Text("تحديث تعارضات Translate/AR الموجودة مسبقاً", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = shapeArabicOnExport, onCheckedChange = { shapeArabicOnExport = it })
                        Text("تشكيل الحروف يدوياً (للخطوط القديمة فقط — اتركه معطلاً لـ Zomdroid)", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = generateLanguageTxt, onCheckedChange = { generateLanguageTxt = it })
                        Text("إنشاء/تحديث ملف language.txt (UTF-8) تلقائياً عند التصدير", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = externalizeLuaToTranslate, onCheckedChange = { externalizeLuaToTranslate = it })
                        Text("تحويل نصوص .lua العربية إلى Translate/AR عبر getText() لمنع رموز B'&E", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = aiMultiPassEnabled,
                            onCheckedChange = { aiMultiPassEnabled = it },
                            modifier = Modifier.testTag("settings_ai_multipass_checkbox")
                        )
                        Text("تفعيل خط الترجمة الذكي متعدد المراحل (تحليل دلالي + صياغة + تدقيق عربي)", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = enableBackTranslationCheck,
                            onCheckedChange = { enableBackTranslationCheck = it },
                            modifier = Modifier.testTag("settings_back_translation_checkbox")
                        )
                        Text("تفعيل التحقق العكسي الذكي (Back-Translation) لاكتشاف النفي المفقود والترجمة الحرفية", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = onlyChangedFilesOnBatch,
                            onCheckedChange = { onlyChangedFilesOnBatch = it },
                            modifier = Modifier.testTag("settings_only_changed_files_checkbox")
                        )
                        Text("ترجمة الملفات المتغيرة فقط (Incremental) عند التشغيل الجماعي — يتخطى غير المعدّلة", style = MaterialTheme.typography.bodySmall)
                    }

                    Text("أسلوب اللغة العربية للترجمة (Style Control)", style = MaterialTheme.typography.titleSmall)
                    Text(activeStyleMode.descriptionAr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ArabicStyleMode.entries.forEach { st ->
                            FilterChip(
                                selected = activeStyleMode == st,
                                onClick = { arabicStyleModeName = st.name },
                                label = { Text(st.labelAr.substringBefore(" ("), maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag("arabic_style_chip_${st.name}")
                            )
                        }
                    }

                    Text("معيار مجلد اللغة لـ Project Zomboid (AR / ARB)", style = MaterialTheme.typography.titleSmall)
                    Text(activePzMode.descriptionAr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PzArabicCodeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = activePzMode == mode,
                                onClick = { pzArabicModeName = mode.name },
                                label = { Text(mode.labelAr.substringBefore(" ("), maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag("pz_mode_chip_${mode.name}")
                            )
                        }
                    }

                    Text("لغة واجهة التطبيق واتجاه التخطيط", style = MaterialTheme.typography.titleSmall)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = uiLanguage != "en",
                            onClick = { uiLanguage = "ar" },
                            label = { Text("العربية (RTL افتراضي)", maxLines = 1, softWrap = false) },
                            modifier = Modifier.testTag("ui_lang_ar_chip")
                        )
                        FilterChip(
                            selected = uiLanguage == "en",
                            onClick = { uiLanguage = "en" },
                            label = { Text("English Layout (LTR)", maxLines = 1, softWrap = false) },
                            modifier = Modifier.testTag("ui_lang_en_chip")
                        )
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onSaveSettings(buildCandidateSettings()) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("save_settings_button")
                        ) {
                            Icon(Icons.Filled.Save, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("حفظ الإعدادات", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }

                        OutlinedButton(
                            onClick = onResetDefaults,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("reset_settings_button")
                        ) {
                            Icon(Icons.Filled.RestartAlt, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("افتراضي", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
    }
}

@Composable
private fun CompactReportStatusBox(
    title: String,
    count: Int,
    accentColor: Color,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (selected) accentColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    val borderColor = if (selected) accentColor else accentColor.copy(alpha = 0.30f)
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .border(if (selected) 2.dp else 1.dp, borderColor, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(icon, contentDescription = title, tint = accentColor, modifier = Modifier.size(16.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = accentColor,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun MultiEngineReportCard(report: ComprehensiveProjectReport) {
    ElevatedCard(
        modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth()
            .testTag("multi_engine_report_card"),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "تقرير محركات الترجمة",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "${"%.1f".format(report.completionPercent)}%",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("ترجمات ناجحة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = report.totalSuccessfulTranslations.toString(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("ترجمات فاشلة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = report.totalFailedTranslations.toString(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            if (report.bestEngineLabelAr.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "أفضل محرك أداءً: ${report.bestEngineLabelAr}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                        if (report.bestEngineReasonAr.isNotBlank()) {
                            Text(
                                text = report.bestEngineReasonAr,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (report.engineStats.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    report.engineStats.forEach { st ->
                        EnginePerformanceRow(st)
                    }
                }
            }
        }
    }
}

@Composable
private fun EnginePerformanceRow(stat: EnginePerformanceSummary) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stat.engineLabelAr,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "ناجحة: ${stat.successCount} · فاشلة: ${stat.failureCount} · فوز بالمقارنة: ${stat.wonComparisonCount} · ${stat.avgLatencyMs}ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = "${stat.successRatePercent}%",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ReportFileStatusRow(fs: FileStatusSummary) {
    Card(
        modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = fs.path,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = fs.outcome.labelAr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (fs.primaryEngine.isNotBlank()) {
                Text(
                    text = "المحرك: ${fs.primaryEngine}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                text = fs.detailAr,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
