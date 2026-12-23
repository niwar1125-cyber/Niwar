package com.example.ui.screens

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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.ai.PzRagAiAnalysisResult
import com.example.core.pz.AgentExecutionState
import com.example.core.pz.AndroidDeviceHealthSnapshot
import com.example.core.pz.AutonomousDashboardSnapshot
import com.example.core.pz.CodeChangeAuditLogEntry
import com.example.core.pz.LearnedTerminologyProfile
import com.example.core.pz.PzApiDiffRecord
import com.example.core.pz.PzKnowledgeEntry
import com.example.core.pz.PzModIntelligenceReport
import com.example.core.pz.PzVersionScope
import com.example.core.pz.RagQueryResult
import com.example.data.local.ModProjectEntity
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PzAiControlCenterScreen(
    currentProject: ModProjectEntity?,
    dashboard: AutonomousDashboardSnapshot,
    deviceHealth: AndroidDeviceHealthSnapshot,
    ragResult: RagQueryResult?,
    knowledgeEntries: List<PzKnowledgeEntry>,
    apiDiffs: List<PzApiDiffRecord>,
    lastRagAiAnalysis: PzRagAiAnalysisResult?,
    learnedProfile: LearnedTerminologyProfile?,
    pzIntelReport: PzModIntelligenceReport?,
    onStartAutonomousPipeline: (approveDangerous: Boolean) -> Unit,
    onPauseAutonomousPipeline: () -> Unit,
    onRefreshDeviceHealth: () -> Unit,
    onRunPzIntelScan: () -> Unit,
    onQueryRag: (filePath: String, query: String, version: PzVersionScope) -> Unit,
    onAnalyzeWithGeminiRag: (filePath: String, snippet: String, version: PzVersionScope) -> Unit,
    onApplyLearnedSafely: () -> Unit,
    onRevertChangeLogBackup: (CodeChangeAuditLogEntry) -> Unit,
    modifier: Modifier = Modifier,
    busyLabel: String? = null,
    onLoadDemoMod: (() -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var approveDangerousEdits by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (!busyLabel.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pz_hub_busy_banner")
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(busyLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
        PrimaryTabRow(
            selectedTabIndex = selectedTab,
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
        ) {
            listOf("القيادة الذاتية (10)", "معرفة PZ وRAG", "العلاقات والتعلّم").forEachIndexed { idx, label ->
                Tab(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.testTag("pz_hub_tab_$idx")
                )
            }
        }

        when (selectedTab) {
            0 -> AutonomousControlTab(
                currentProject = currentProject,
                dashboard = dashboard,
                deviceHealth = deviceHealth,
                approveDangerousEdits = approveDangerousEdits,
                onToggleApproveDangerous = { approveDangerousEdits = it },
                onStartPipeline = { onStartAutonomousPipeline(approveDangerousEdits) },
                onPausePipeline = onPauseAutonomousPipeline,
                onRefreshHealth = onRefreshDeviceHealth,
                onRevertBackup = onRevertChangeLogBackup,
                onLoadDemoMod = onLoadDemoMod,
                onOpenImport = onOpenImport
            )
            1 -> KnowledgeAndRagTab(
                ragResult = ragResult,
                knowledgeEntries = knowledgeEntries,
                apiDiffs = apiDiffs,
                lastRagAiAnalysis = lastRagAiAnalysis,
                isBusy = !busyLabel.isNullOrBlank(),
                onQueryRag = onQueryRag,
                onAnalyzeWithGeminiRag = onAnalyzeWithGeminiRag
            )
            else -> RelationsAndLearningTab(
                currentProject = currentProject,
                intelReport = pzIntelReport,
                learnedProfile = learnedProfile,
                isBusy = !busyLabel.isNullOrBlank(),
                onRunIntelScan = onRunPzIntelScan,
                onApplyLearnedSafely = onApplyLearnedSafely,
                onLoadDemoMod = onLoadDemoMod,
                onOpenImport = onOpenImport
            )
        }
    }
}

@Composable
private fun AutonomousControlTab(
    currentProject: ModProjectEntity?,
    dashboard: AutonomousDashboardSnapshot,
    deviceHealth: AndroidDeviceHealthSnapshot,
    approveDangerousEdits: Boolean,
    onToggleApproveDangerous: (Boolean) -> Unit,
    onStartPipeline: () -> Unit,
    onPausePipeline: () -> Unit,
    onRefreshHealth: () -> Unit,
    onRevertBackup: (CodeChangeAuditLogEntry) -> Unit,
    onLoadDemoMod: (() -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("pz_autonomous_lazy_list"),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .testTag("device_health_card"),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        if (deviceHealth.isCharging) Icons.Filled.BatteryChargingFull else Icons.Filled.Memory,
                        contentDescription = "صحة الجهاز",
                        tint = if (deviceHealth.lowBatteryConservationActive || deviceHealth.isLowMemory) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "حالة ذاكرة Android والبطارية",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = deviceHealth.summaryAr,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "توصية التوازي الآمن: ${deviceHealth.recommendedMaxWorkers} عمال · حد الدفعة ${deviceHealth.recommendedBatchCap}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    IconButton(
                        onClick = onRefreshHealth,
                        modifier = Modifier.testTag("refresh_device_health_btn")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "تحديث حالة الجهاز")
                    }
                }
            }
        }

        item {
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val modName = currentProject?.let { it.modDisplayName.ifBlank { it.archiveName } } ?: "لم يُختر مود"
                    Text(
                        text = "مركز التشغيل الذاتي (10 وكلاء · 10 مراحل)",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "المود: $modName (${dashboard.pzVersionLabel}) | المحرك: ${dashboard.activeEngineLabel}" +
                            if (dashboard.activeModelLabel.isNotBlank()) " · ${dashboard.activeModelLabel}" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Text(
                            text = "السماح بإصلاح تعديلات الكود الخطرة بعد النسخ الاحتياطي",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = approveDangerousEdits,
                            onCheckedChange = onToggleApproveDangerous,
                            modifier = Modifier.testTag("approve_dangerous_code_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onStartPipeline,
                            enabled = currentProject != null && !dashboard.isRunning,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("start_autonomous_pipeline_btn")
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (dashboard.isPaused) "استئناف الخطة الذاتية" else "تشغيل خطة 10 مراحل",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        FilledTonalButton(
                            onClick = onPausePipeline,
                            enabled = dashboard.isRunning,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("pause_autonomous_btn")
                        ) {
                            Icon(Icons.Filled.Pause, contentDescription = "إيقاف مؤقت")
                            Spacer(Modifier.width(4.dp))
                            Text("إيقاف")
                        }
                    }

                    if (currentProject == null && (onLoadDemoMod != null || onOpenImport != null)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (onLoadDemoMod != null) {
                                OutlinedButton(
                                    onClick = onLoadDemoMod,
                                    modifier = Modifier.weight(1f).height(46.dp).testTag("pz_hub_load_demo_button")
                                ) { Text("تحميل مود تجريبي", maxLines = 1) }
                            }
                            if (onOpenImport != null) {
                                OutlinedButton(
                                    onClick = onOpenImport,
                                    modifier = Modifier.weight(1f).height(46.dp).testTag("pz_hub_import_button")
                                ) { Text("استيراد مود ZIP", maxLines = 1) }
                            }
                        }
                    }

                    ProgressMetricRow("التحليل", dashboard.analysisPercent)
                    ProgressMetricRow("الترجمة", dashboard.translationPercent)
                    ProgressMetricRow("مراجعة الجودة", dashboard.qualityReviewPercent)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatPill("ملفات مكتملة", "${dashboard.completedFilesCount}", Modifier.weight(1f))
                        StatPill("ملفات متبقية", "${dashboard.remainingFilesCount}", Modifier.weight(1f))
                        StatPill("أخطاء/مُصلح", "${dashboard.detectedErrorsCount}/${dashboard.fixedErrorsCount}", Modifier.weight(1f))
                        StatPill("تحتاج مراجعة", "${dashboard.needsReviewStringsCount}", Modifier.weight(1f))
                    }
                    Text(
                        text = "السرعة المباشرة: ${"%.1f".format(Locale.US, dashboard.stringsPerSecond)} نص/ث · المرحلة الحالية: ${dashboard.currentStageNumber}/10",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }
        }

        if (dashboard.pendingDangerousApprovals.isNotEmpty()) {
            item {
                ElevatedCard(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth(),
                    colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            Text("تعديلات خطرة معلّقة بانتظار موافقتك", style = MaterialTheme.typography.titleSmall)
                        }
                        dashboard.pendingDangerousApprovals.take(6).forEach { msg ->
                            Text("• $msg", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        item {
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("حدود بيئة Android", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(
                        text = dashboard.postAudit?.gameTestLimitationNoteAr
                            ?: "تشغيل لعبة Project Zomboid المكتبية غير متاح على نظام Android؛ الاختبارات تتحقق من البنية، Lua/JSON/XML، الترميز، ومطابقة المفاتيح والأصل.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    dashboard.postAudit?.let { audit ->
                        Text(
                            text = audit.summaryAr,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    if (!dashboard.exportedZipPath.isNullOrBlank()) {
                        Text(
                            text = "حزمة ZIP النهائية: ${dashboard.exportedZipPath}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        item {
            Text(
                text = "حالة وكلاء الذكاء الاصطناعي (10 وكلاء)",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
            )
        }

        items(dashboard.agents, key = { it.agentId.name }) { agent ->
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .testTag("agent_card_${agent.agentId.name}")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Filled.Psychology,
                        contentDescription = null,
                        tint = when (agent.state) {
                            AgentExecutionState.DONE -> MaterialTheme.colorScheme.primary
                            AgentExecutionState.WARNING, AgentExecutionState.FAILED -> MaterialTheme.colorScheme.error
                            AgentExecutionState.RUNNING -> MaterialTheme.colorScheme.secondary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${agent.agentId.titleAr} — ${agent.state.labelAr}", style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = agent.detailAr.ifBlank { agent.agentId.roleAr },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (agent.processedCount > 0 || agent.durationMs > 0L) {
                        Text(
                            text = "${agent.processedCount} | ${agent.durationMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }
        }

        if (dashboard.stages.isNotEmpty()) {
            item {
                ElevatedCard(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("سير المراحل العشر", style = MaterialTheme.typography.titleSmall)
                        dashboard.stages.forEach { st ->
                            Text(
                                text = "${st.stageNumber}. [${st.status.labelAr}] ${st.titleAr}" +
                                    if (st.detailAr.isNotBlank()) " — ${st.detailAr}" else "",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }

        if (dashboard.changeLog.isNotEmpty()) {
            item {
                Text(
                    text = "سجل التعديلات والنسخ الاحتياطي (${dashboard.changeLog.size})",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                )
            }
            itemsIndexed(dashboard.changeLog) { idx, entry ->
                ElevatedCard(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.filePath, style = MaterialTheme.typography.labelLarge)
                            Text(entry.reasonAr, style = MaterialTheme.typography.bodySmall)
                        }
                        if (!entry.dangerousRequiresApproval && entry.backupPath.isNotBlank()) {
                            OutlinedButton(
                                onClick = { onRevertBackup(entry) },
                                enabled = !entry.reverted,
                                modifier = Modifier.testTag("revert_changelog_btn_$idx")
                            ) {
                                Icon(Icons.Filled.Restore, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text(if (entry.reverted) "مُستعاد" else "تراجع")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KnowledgeAndRagTab(
    ragResult: RagQueryResult?,
    knowledgeEntries: List<PzKnowledgeEntry>,
    apiDiffs: List<PzApiDiffRecord>,
    lastRagAiAnalysis: PzRagAiAnalysisResult?,
    isBusy: Boolean = false,
    onQueryRag: (filePath: String, query: String, version: PzVersionScope) -> Unit,
    onAnalyzeWithGeminiRag: (filePath: String, snippet: String, version: PzVersionScope) -> Unit
) {
    var query by remember { mutableStateOf("craftRecipe Kahlua language.txt ARB") }
    var filePath by remember { mutableStateOf("42/media/lua/shared/Translate/AR/UI_AR.txt") }
    var selectedVersion by remember { mutableStateOf(PzVersionScope.B42) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("محرك معرفة Project Zomboid وRAG المانع للهلوسة", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PzVersionScope.entries.forEach { ver ->
                            FilterChip(
                                selected = selectedVersion == ver,
                                onClick = { selectedVersion = ver },
                                label = { Text(ver.labelAr) },
                                modifier = Modifier.testTag("rag_version_${ver.name}")
                            )
                        }
                    }
                    OutlinedTextField(
                        value = filePath,
                        onValueChange = { filePath = it },
                        label = { Text("مسار الملف داخل المود") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rag_filepath_input")
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("الكود أو الاستعلام (Lua / Recipe / Translate)") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rag_query_input")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { onQueryRag(filePath, query, selectedVersion) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("run_rag_search_btn")
                        ) {
                            Icon(Icons.Filled.Search, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("استرجاع RAG")
                        }
                        FilledTonalButton(
                            onClick = { onAnalyzeWithGeminiRag(filePath, query, selectedVersion) },
                            enabled = !isBusy,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("run_gemini_rag_btn")
                        ) {
                            Icon(Icons.Filled.Psychology, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (isBusy) "جاري التحليل…" else "تحليل Gemini RAG", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        ragResult?.let { res ->
            item {
                ElevatedCard(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .testTag("rag_result_card"),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = if (res.requiresUserSourceVerification) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "نتيجة RAG · ${res.targetVersion.labelAr} · الثقة ${(res.confidenceScore * 100).toInt()}%",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(res.antiHallucinationNoticeAr, style = MaterialTheme.typography.bodySmall)
                        res.chunks.forEach { ch ->
                            Text(
                                text = "• [${ch.entry.versionScope.labelAr}] ${ch.entry.titleAr}: ${ch.entry.summaryAr} (المصدر: ${ch.entry.sourceName})",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }

        lastRagAiAnalysis?.let { ai ->
            item {
                ElevatedCard(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("تحليل Gemini RAG (${ai.modelUsed})", style = MaterialTheme.typography.titleSmall)
                        Text(ai.analysisSummaryAr, style = MaterialTheme.typography.bodySmall)
                        ai.detectedSemanticIssuesAr.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }

        item {
            Text(
                text = "فروقات Build 41 ↔ Build 42 الموثقة (${apiDiffs.size})",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
            )
        }
        items(apiDiffs, key = { it.id }) { diff ->
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("${diff.symbolOrPattern} [${diff.impactLevel}]", style = MaterialTheme.typography.labelLarge)
                    Text("B41: ${diff.b41Behavior}", style = MaterialTheme.typography.bodySmall)
                    Text("B42: ${diff.b42Behavior}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Text(diff.migrationNoteAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                }
            }
        }

        item {
            Text(
                text = "موسوعة معرفة PZ (${knowledgeEntries.size} مرجع)",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
            )
        }
        items(knowledgeEntries.take(12), key = { it.id }) { entry ->
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${entry.titleAr} (${entry.versionScope.labelAr})", style = MaterialTheme.typography.labelLarge)
                    Text(entry.summaryAr, style = MaterialTheme.typography.bodySmall)
                    Text("المصدر: ${entry.sourceName} · تحديث ${entry.lastUpdatedDate}", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun RelationsAndLearningTab(
    currentProject: ModProjectEntity?,
    intelReport: PzModIntelligenceReport?,
    learnedProfile: LearnedTerminologyProfile?,
    isBusy: Boolean = false,
    onRunIntelScan: () -> Unit,
    onApplyLearnedSafely: () -> Unit,
    onLoadDemoMod: (() -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("ذكاء المود الشامل والعلاقات بين الملفات", style = MaterialTheme.typography.titleMedium)
                    if (currentProject == null && onLoadDemoMod != null) {
                        OutlinedButton(
                            onClick = onLoadDemoMod,
                            modifier = Modifier.fillMaxWidth().height(46.dp)
                        ) {
                            Text("لا يوجد مود مفتوح — تحميل مود تجريبي لتشغيل المسح")
                        }
                    }
                    Button(
                        onClick = onRunIntelScan,
                        enabled = currentProject != null && !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("run_pz_intel_scan_btn")
                    ) {
                        Text(if (isBusy) "جاري الفحص…" else "تشغيل مسح العلاقات ومحمل AR/ARB")
                    }
                    intelReport?.let { rep ->
                        Text(rep.summaryAr, style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = "محمل ${rep.loaderVerification.resolvedCode}: ${rep.loaderVerification.summaryAr}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cross_file_db_card")
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(rep.crossFileDb.summaryAr, style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "شخصيات=${rep.crossFileDb.charactersCount} · أماكن=${rep.crossFileDb.locationsCount} · عناصر=${rep.crossFileDb.itemsCount} · حوارات=${rep.crossFileDb.dialoguesCount} · روابط=${rep.crossFileDb.crossFileLinksCount}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                rep.crossFileDb.relations.take(5).forEach { rel ->
                                    Text(
                                        "• ${rel.sourceFile.substringAfterLast('/')} → ${rel.targetFile.substringAfterLast('/')} (${rel.relationType})",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("التعلّم من التصحيحات وحماية المعتمد", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = learnedProfile?.summaryAr ?: "اضغط المسح أو شغّل الخطة الذاتية لبناء ملف التعلم والمصطلحات الموحدة.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    FilledTonalButton(
                        onClick = onApplyLearnedSafely,
                        enabled = currentProject != null && !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("apply_learned_safely_btn")
                    ) {
                        Text("تطبيق التصحيحات المكتسبة (مع حماية APPROVED)")
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressMetricRow(label: String, percent: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text("$percent%", style = MaterialTheme.typography.labelMedium)
        }
        LinearProgressIndicator(
            progress = { (percent / 100f).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth()
        )
    }
}
