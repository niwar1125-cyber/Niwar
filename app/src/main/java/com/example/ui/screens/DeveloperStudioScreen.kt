package com.example.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.ai.AiQualityVerdict
import com.example.core.architecture.AppModuleId
import com.example.core.architecture.ModuleHealthStatus
import com.example.core.dev.BreakingSeverity
import com.example.core.dev.RepairConfidenceVerdict
import com.example.core.dev.StructuredDataFormat
import com.example.data.local.*
import com.example.ui.DevStudioState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DeveloperStudioScreen(
    currentProject: ModProjectEntity?,
    files: List<ModFileEntity>,
    snapshots: List<ProjectSnapshotEntity>,
    fileEditHistory: List<FileEditHistoryEntity>,
    generatedTests: List<GeneratedTestResultEntity>,
    autonomousTasks: List<AutonomousTaskEntity>,
    feedbackMemory: List<TranslationFeedbackEntity>,
    moduleHealth: Map<AppModuleId, ModuleHealthStatus>,
    moduleErrorLogs: List<ModuleErrorLogEntity>,
    devState: DevStudioState,
    onReconstructProject: (Boolean) -> Unit,
    onAnalyzeIntentAndDocs: () -> Unit,
    onSearchSymbols: (String) -> Unit,
    onProposeCodeEdit: (String, String, String?) -> Unit,
    onApplyCodeEdit: (Boolean) -> Unit,
    onRunAutoTests: () -> Unit,
    onAnalyzeRootCause: (String) -> Unit,
    onMigrateFormat: (String, StructuredDataFormat, StructuredDataFormat, String) -> Unit,
    onCreateSnapshot: (String, String, String) -> Unit,
    onCompareSnapshots: (ProjectSnapshotEntity, ProjectSnapshotEntity) -> Unit,
    onRestoreSnapshot: (Long) -> Unit,
    onToggleSnapshotTag: (Long, String) -> Unit,
    onStartAutonomousPlan: (String) -> Unit,
    onResumeAutonomousPlan: (String) -> Unit,
    onEvaluateDevice: () -> Unit,
    onRunEightStageAiSample: (String, String, String) -> Unit,
    onRecordFeedback: (String, String, String, String) -> Unit,
    onRunModelBenchmark: () -> Unit,
    modifier: Modifier = Modifier,
    onLoadDemoMod: (() -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null,
    onRunSelfDiagnostics: () -> Unit = {}
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabLabels = listOf(
        "البنية والتوثيق",
        "المساعد والتعديلات",
        "الاختبارات والأعطال",
        "الإصدارات والصيغ",
        "المخطط والوحدات",
        "مختبر الترجمة AI"
    )

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            ElevatedCard(
                modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Terminal, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text("استوديو التطوير الذكي وإدارة المشاريع", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            Text(
                                text = currentProject?.archiveName ?: "لا يوجد مشروع مفتوح — حمّل المود التجريبي أو استورد ZIP لتفعيل جميع الأدوات",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (currentProject == null && (onLoadDemoMod != null || onOpenImport != null)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (onLoadDemoMod != null) {
                                Button(
                                    onClick = onLoadDemoMod,
                                    modifier = Modifier.weight(1f).height(46.dp).testTag("dev_load_demo_button")
                                ) { Text("تحميل مود تجريبي", maxLines = 1) }
                            }
                            if (onOpenImport != null) {
                                OutlinedButton(
                                    onClick = onOpenImport,
                                    modifier = Modifier.weight(1f).height(46.dp).testTag("dev_open_import_button")
                                ) { Text("استيراد ZIP / مجلد", maxLines = 1) }
                            }
                        }
                    }
                    if (devState.isBusy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(devState.busyLabelAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        tabLabels.forEachIndexed { idx, label ->
                            FilterChip(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                label = { Text(label, maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag("dev_studio_tab_$idx")
                            )
                        }
                    }
                }
            }
        }

        when (selectedTab) {
            // TAB 0: Reconstruction + Developer Intent + Doc Quality
            0 -> {
                item {
                    ElevatedCard(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("1. محرك إعادة بناء المشاريع", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { onReconstructProject(false) },
                                    enabled = currentProject != null && !devState.isBusy,
                                    modifier = Modifier.weight(1f).height(48.dp).testTag("dev_inspect_reconstruction_button")
                                ) { Text("فحص فقط", maxLines = 1) }
                                Button(
                                    onClick = { onReconstructProject(true) },
                                    enabled = currentProject != null && !devState.isBusy,
                                    modifier = Modifier.weight(1f).height(48.dp).testTag("dev_apply_reconstruction_button")
                                ) { Text("استعادة آمنة", maxLines = 1) }
                            }
                            devState.reconstructionReport?.let { rec ->
                                Text(rec.summaryAr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                Text(rec.disclosureNoticeAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                                rec.findings.take(10).forEach { f ->
                                    Text("• [${f.kind.labelAr}] ${f.detailAr}", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
                item {
                    ElevatedCard(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("2. فهم تعليمات المطور وجودة التوثيق", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Button(
                                onClick = onAnalyzeIntentAndDocs,
                                enabled = currentProject != null && !devState.isBusy,
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("dev_analyze_intent_docs_button")
                            ) { Text("تحليل README والتعليقات وتدقيق التوثيق") }
                            devState.developerIntent?.let { intent ->
                                Text(intent.summaryAr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                if (intent.protectedFunctionsOrSymbols.isNotEmpty()) {
                                    Text("رموز محمية: ${intent.protectedFunctionsOrSymbols.joinToString()}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                }
                                intent.developerWarnings.take(5).forEach { w ->
                                    Text("⚠ $w", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            devState.docQualityReport?.let { dq ->
                                Text(dq.summaryAr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                                dq.issues.take(8).forEach { iss ->
                                    Text("• [${iss.severity.labelAr}] ${iss.detailAr} ← ${iss.suggestedUpdateAr}", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }

            // TAB 1: AI Mod Dev Assistant + Symbol Search + Breaking Guard + Apply/Diff
            1 -> {
                item {
                    var symbolQuery by remember { mutableStateOf("") }
                    var targetFile by remember(currentProject?.id) {
                        mutableStateOf(
                            files.firstOrNull { it.relativePath.endsWith(".lua") || it.relativePath.endsWith(".json") }?.relativePath
                                ?: files.firstOrNull()?.relativePath.orEmpty()
                        )
                    }
                    LaunchedEffect(files) {
                        if (targetFile.isBlank() && files.isNotEmpty()) {
                            targetFile = files.firstOrNull { it.relativePath.endsWith(".lua") || it.relativePath.endsWith(".json") }?.relativePath
                                ?: files.first().relativePath
                        }
                    }
                    var requestGoal by remember { mutableStateOf("اشرح دور الملف واقترح تحسيناً آمناً دون كسر المعرّفات") }
                    var customCodeOverride by remember { mutableStateOf("") }
                    var approveBreaking by remember { mutableStateOf(false) }

                    ElevatedCard(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("بحث الدوال والرموز عبر المشروع", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = symbolQuery,
                                    onValueChange = { symbolQuery = it },
                                    label = { Text("اسم دالة أو معرّف") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f).testTag("dev_symbol_search_input")
                                )
                                Button(
                                    onClick = { onSearchSymbols(symbolQuery) },
                                    enabled = currentProject != null && symbolQuery.isNotBlank(),
                                    modifier = Modifier.height(48.dp).testTag("dev_symbol_search_button")
                                ) { Icon(Icons.Filled.Search, contentDescription = "بحث") }
                            }
                            devState.symbolHits.take(8).forEach { h ->
                                Text("[${h.kind}] ${h.filePath}:${h.lineNumber} → ${h.snippet}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                            }

                            Spacer(Modifier.height(4.dp))
                            Text("مساعد تطوير الأكواد والمودات (Gemini + حماية)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            OutlinedTextField(
                                value = targetFile,
                                onValueChange = { targetFile = it },
                                label = { Text("مسار الملف المستهدف") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("dev_assistant_target_file_input")
                            )
                            OutlinedTextField(
                                value = requestGoal,
                                onValueChange = { requestGoal = it },
                                label = { Text("وصف المطلوب (شرح أو تعديل)") },
                                modifier = Modifier.fillMaxWidth().testTag("dev_assistant_goal_input")
                            )
                            OutlinedTextField(
                                value = customCodeOverride,
                                onValueChange = { customCodeOverride = it },
                                label = { Text("كود مقترح مخصص (اختياري للمعاينة المباشرة)") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    approveBreaking = false
                                    onProposeCodeEdit(targetFile, requestGoal, customCodeOverride.takeIf { it.isNotBlank() })
                                },
                                enabled = currentProject != null && targetFile.isNotBlank() && !devState.isBusy,
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("dev_propose_edit_button")
                            ) {
                                Icon(Icons.Filled.AutoFixHigh, contentDescription = null)
                                Text("  تحليل الملف وتجهيز الاقتراح والفحص")
                            }

                            devState.proposedCodeEdit?.let { prop ->
                                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("المصدر: ${prop.aiModelOrEngine}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                                        prop.aiNoticeAr?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary) }
                                        Text("الدور: ${prop.fileRoleAr}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                        Text(prop.explanationAr, style = MaterialTheme.typography.bodySmall)
                                        Text("كاشف التغييرات الخارقة: ${prop.breakingChangeReport.summaryAr}", style = MaterialTheme.typography.labelSmall, color = if (prop.breakingChangeReport.requiresUserApproval) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                                        Text("الفروقات (Diff):\n${prop.diffPreview.take(900)}", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                                        if (prop.breakingChangeReport.requiresUserApproval) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Checkbox(checked = approveBreaking, onCheckedChange = { approveBreaking = it })
                                                Text("أوافق صراحةً على تطبيق تعديل يحتوي تغييراً خارقاً", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                        Button(
                                            onClick = { onApplyCodeEdit(approveBreaking) },
                                            enabled = (!prop.breakingChangeReport.requiresUserApproval || approveBreaking) && !devState.isBusy,
                                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("dev_apply_edit_button")
                                        ) { Text("اعتماد التعديل + نسخ احتياطي + فحص بعدي") }
                                    }
                                }
                            }

                            devState.lastAppliedCodeEdit?.let { out ->
                                Surface(
                                    color = if (out.confidenceReport.verdict == RepairConfidenceVerdict.CONFIRMED_FIXED) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("دليل التحقق: ${out.confidenceReport.summaryAr}", style = MaterialTheme.typography.labelLarge)
                                        out.confidenceReport.verificationChecks.forEach { (chk, ok) ->
                                            Text("${if (ok) "✓" else "✗"} $chk", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // TAB 2: Auto Tests + Root Cause Analysis
            2 -> {
                item {
                    ElevatedCard(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("توليد الاختبارات غير الإتلافية وتشغيلها", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Button(
                                onClick = onRunAutoTests,
                                enabled = currentProject != null && !devState.isBusy,
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("dev_run_auto_tests_button")
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                Text("  توليد وتشغيل اختبارات المشروع")
                            }
                            OutlinedButton(
                                onClick = onRunSelfDiagnostics,
                                enabled = !devState.isBusy,
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("dev_run_self_diagnostics_button")
                            ) {
                                Icon(Icons.Filled.Shield, contentDescription = null)
                                Text("  تشغيل التشخيص الذاتي الشامل (8 أنظمة + Rollback)")
                            }
                            devState.autoTestReport?.let { rep ->
                                Text(rep.summaryAr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            }
                            devState.selfDiagnosticReport?.let { diag ->
                                Surface(
                                    color = if (diag.overallHealthy) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(diag.summaryAr, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                        diag.checks.forEach { chk ->
                                            Text(
                                                "${if (chk.passed) "✓" else "✗"} ${chk.titleAr}: ${chk.detailAr}",
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                        Text(diag.limitationsNoteAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
                items(generatedTests.take(15), key = { it.id }) { tr ->
                    Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                imageVector = if (tr.passed) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                                contentDescription = null,
                                tint = if (tr.passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text("[${tr.category}] ${tr.testName}", style = MaterialTheme.typography.labelMedium)
                                Text(tr.evidenceDetailAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                item {
                    var traceInput by remember { mutableStateOf("ERROR: Lua runtime at media/lua/client/UI.lua:42 attempt to index field nil\nCaused by: SyntaxException: unexpected symbol near '}'") }
                    ElevatedCard(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Filled.BugReport, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                Text("محلّل السبب الجذري للأعطال (Root Cause Analysis)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            OutlinedTextField(
                                value = traceInput,
                                onValueChange = { traceInput = it },
                                label = { Text("ألصق مخرجات السجل أو تتبع الخطأ") },
                                modifier = Modifier.fillMaxWidth().testTag("dev_rca_input")
                            )
                            Button(
                                onClick = { onAnalyzeRootCause(traceInput) },
                                enabled = currentProject != null && traceInput.isNotBlank(),
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("dev_run_rca_button")
                            ) { Text("عزل السبب الجذري والملف المسؤول") }

                            devState.rootCauseReport?.let { rca ->
                                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("${rca.certainty.labelAr} • ${rca.explanationAr}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                        Text("الخطأ الجذري: ${rca.rootErrorLine}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                        rca.responsibleFile?.let { Text("الملف: $it", style = MaterialTheme.typography.labelSmall) }
                                        rca.triggeringOperation?.let { Text("العملية المسببة: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                                        Text("الحل المقترح: ${rca.suggestedFixAr}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // TAB 3: Local Versioning Snapshots + Format Migration
            3 -> {
                item {
                    var versionLabel by remember { mutableStateOf("v1.${snapshots.size + 1}") }
                    var changelog by remember { mutableStateOf("لقطة أمان قبل التعديل") }
                    ElevatedCard(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("إدارة الإصدارات المحلية (Offline Snapshots)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = versionLabel,
                                    onValueChange = { versionLabel = it },
                                    label = { Text("الإصدار") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = changelog,
                                    onValueChange = { changelog = it },
                                    label = { Text("ملاحظة التغيير") },
                                    singleLine = true,
                                    modifier = Modifier.weight(2f)
                                )
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onCreateSnapshot(versionLabel, "STABLE", changelog) },
                                    enabled = currentProject != null && !devState.isBusy,
                                    modifier = Modifier.weight(1f).height(48.dp).testTag("dev_create_snapshot_button")
                                ) { Text("حفظ نسخة Stable", maxLines = 1) }
                                OutlinedButton(
                                    onClick = { if (snapshots.size >= 2) onCompareSnapshots(snapshots[1], snapshots[0]) },
                                    enabled = snapshots.size >= 2,
                                    modifier = Modifier.weight(1f).height(48.dp).testTag("dev_compare_snapshots_button")
                                ) { Text("مقارنة آخر نسختين", maxLines = 1) }
                            }
                            devState.snapshotComparison?.let { cmp ->
                                Text(cmp.summaryAr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                items(snapshots.take(10), key = { it.id }) { snap ->
                    Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("${snap.versionLabel} [${snap.releaseTag}]", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                Text(SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(snap.createdAtMillis)), style = MaterialTheme.typography.labelSmall)
                            }
                            Text(snap.changelogAr, style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(
                                    onClick = { onRestoreSnapshot(snap.id) },
                                    modifier = Modifier.testTag("dev_restore_snapshot_${snap.id}")
                                ) {
                                    Icon(Icons.Filled.Restore, contentDescription = null)
                                    Text(" استعادة")
                                }
                                OutlinedButton(
                                    onClick = {
                                        val nextTag = if (snap.releaseTag == "STABLE") "EXPERIMENTAL" else "STABLE"
                                        onToggleSnapshotTag(snap.id, nextTag)
                                    }
                                ) { Text("تبديل الوسم") }
                            }
                        }
                    }
                }
                item {
                    var rawInput by remember { mutableStateOf("""{"title": "Survival Mod", "maxPlayers": 32}""") }
                    var srcFmt by remember { mutableStateOf(StructuredDataFormat.JSON) }
                    var dstFmt by remember { mutableStateOf(StructuredDataFormat.YAML) }
                    ElevatedCard(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Filled.SwapHoriz, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("محرك تحويل صيغ البيانات الآمن", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StructuredDataFormat.entries.forEach { fmt ->
                                    FilterChip(selected = srcFmt == fmt, onClick = { srcFmt = fmt }, label = { Text("من ${fmt.labelAr}") })
                                }
                            }
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StructuredDataFormat.entries.forEach { fmt ->
                                    FilterChip(selected = dstFmt == fmt, onClick = { dstFmt = fmt }, label = { Text("إلى ${fmt.labelAr}") })
                                }
                            }
                            OutlinedTextField(
                                value = rawInput,
                                onValueChange = { rawInput = it },
                                label = { Text("البيانات المصدرية") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = { onMigrateFormat(rawInput, srcFmt, dstFmt, "") },
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("dev_migrate_format_button")
                            ) { Text("تحويل والتحقق من البنية") }

                            devState.formatMigrationResult?.let { mig ->
                                Text(mig.summaryAr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                mig.potentialLossWarningsAr.forEach { w ->
                                    Text("⚠ $w", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                                }
                                if (mig.convertedContent.isNotBlank()) {
                                    Text(mig.convertedContent.take(800), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
            }

            // TAB 4: Autonomous Planner + Device Adaptation + Modular Architecture Health
            4 -> {
                item {
                    ElevatedCard(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Filled.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("المخطط الذاتي وتكييف موارد Android", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onEvaluateDevice,
                                    modifier = Modifier.weight(1f).height(48.dp).testTag("dev_profile_device_button")
                                ) { Text("فحص RAM وتنظيف المؤقت", maxLines = 1) }
                                Button(
                                    onClick = { onStartAutonomousPlan("مراجعة شاملة واختبارات المشروع") },
                                    enabled = currentProject != null && !devState.isBusy,
                                    modifier = Modifier.weight(1f).height(48.dp).testTag("dev_run_autonomous_plan_button")
                                ) { Text("تشغيل الخطة الذاتية", maxLines = 1) }
                            }
                            devState.devicePlan?.let { dp ->
                                Text(dp.summaryAr, style = MaterialTheme.typography.bodySmall)
                            }
                            val pausedPlanId = autonomousTasks.firstOrNull { it.status == "PAUSED" }?.planId
                            if (pausedPlanId != null) {
                                FilledTonalButton(onClick = { onResumeAutonomousPlan(pausedPlanId) }) {
                                    Text("استئناف الخطة المتوقفة")
                                }
                            }
                            autonomousTasks.forEach { st ->
                                Text("• [${st.status}] ${st.stageOrder}. ${st.stageTitleAr} (${st.parallelGroup}) ${if (st.outputSummaryAr.isNotBlank()) "→ ${st.outputSummaryAr}" else ""}", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                item {
                    ElevatedCard(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Filled.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("عزل الوحدات (10 وحدات مستقلة) وسجل الأخطاء (${moduleErrorLogs.size})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            moduleHealth.values.forEach { mh ->
                                Text("• ${mh.module.titleAr}: ${mh.lastStatusMessageAr} (نداءات=${mh.totalExecutions}, أعطال=${mh.failures})", style = MaterialTheme.typography.labelSmall, color = if (mh.degraded) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                            }
                            moduleErrorLogs.take(5).forEach { log ->
                                Text("⚠ [${log.exceptionType}] ${log.messageAr}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            // TAB 5: AI 8-Stage Translation Lab, Feedback Learning & Model Benchmark
            5 -> {
                item {
                    var sampleSource by remember { mutableStateOf("Don't break a leg! Press %s to check Base.Magazine.") }
                    var sampleRole by remember { mutableStateOf("DIALOGUE") }
                    var rejectedInput by remember { mutableStateOf("لا تكسر ساق!") }
                    var correctedInput by remember { mutableStateOf("بالتوفيق! لا تخسر.") }

                    ElevatedCard(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Filled.Psychology, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("مختبر الترجمة الدلالية (8 مراحل) ومقارنة النماذج", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            OutlinedTextField(
                                value = sampleSource,
                                onValueChange = { sampleSource = it },
                                label = { Text("نص اختباري (حوار / غموض / رموز)") },
                                modifier = Modifier.fillMaxWidth().testTag("ai_lab_sample_input")
                            )
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("DIALOGUE", "BUTTON", "WARNING", "SETTINGS", "ITEM_DESCRIPTION").forEach { role ->
                                    FilterChip(selected = sampleRole == role, onClick = { sampleRole = role }, label = { Text(role) })
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onRunEightStageAiSample(sampleSource, "dialogue.txt", sampleRole) },
                                    enabled = !devState.isBusy && sampleSource.isNotBlank(),
                                    modifier = Modifier.weight(1f).height(48.dp).testTag("ai_lab_run_8stage_button")
                                ) { Text("تشغيل 8 مراحل", maxLines = 1) }
                                OutlinedButton(
                                    onClick = onRunModelBenchmark,
                                    enabled = !devState.isBusy,
                                    modifier = Modifier.weight(1f).height(48.dp).testTag("ai_lab_run_benchmark_button")
                                ) { Text("Benchmark المحركات", maxLines = 1) }
                            }

                            devState.eightStageTrace?.let { tr ->
                                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("النتيجة [${tr.verdict.labelAr}] (${tr.engineUsed}): ${tr.finalArabic}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                                        Text("التحليل: ${tr.semanticAnalysis.summaryAr}", style = MaterialTheme.typography.labelSmall)
                                        if (tr.literalRisk.detectedLiteralRisk) {
                                            Text("تنبيه ترجمة حرفية: ${tr.literalRisk.reasonsAr.joinToString()}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                        }
                                        tr.stageLogs.forEach { st ->
                                            Text(st, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }

                            devState.benchmarkReport?.let { bm ->
                                Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(bm.summaryAr, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                        bm.categoryWinners.forEach { cw ->
                                            Text("• ${cw.categoryAr}: الأفضل = ${cw.bestEngine} (${cw.passedCases}/${cw.totalCases}, ${cw.avgLatencyMs}ms)", style = MaterialTheme.typography.labelSmall)
                                        }
                                        bm.freeTierNotes.take(4).forEach { note ->
                                            Text("ℹ $note", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }

                            Spacer(Modifier.height(4.dp))
                            Text("ذاكرة التعلم من تصحيحات المستخدم (${feedbackMemory.size})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(value = rejectedInput, onValueChange = { rejectedInput = it }, label = { Text("الترجمة المرفوضة") }, modifier = Modifier.weight(1f))
                                OutlinedTextField(value = correctedInput, onValueChange = { correctedInput = it }, label = { Text("التصحيح المعتمد") }, modifier = Modifier.weight(1f))
                            }
                            FilledTonalButton(
                                onClick = { onRecordFeedback(sampleSource, rejectedInput, correctedInput, sampleRole) },
                                modifier = Modifier.fillMaxWidth().testTag("ai_lab_save_feedback_button")
                            ) { Text("حفظ التصحيح في ذاكرة التعلم والمراجعة") }
                            feedbackMemory.take(5).forEach { fb ->
                                Text("• \"${fb.sourceText}\" ← \"${fb.correctedArabic}\" (${fb.confirmationCount}×)", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
