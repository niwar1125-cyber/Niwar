package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.api.EngineTestResult
import com.example.core.games.GameStructureAnalysis
import com.example.core.parsers.TranslationStatus
import com.example.core.pz.UnifiedMissionState
import com.example.core.qa.LiveTranslationMetrics
import com.example.core.qa.TranslationProgressCalculator
import com.example.data.local.ChangeHistoryEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationCheckpointEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.repository.AnalysisProgress
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.FilterChip
import com.example.data.security.AppMode
import com.example.data.security.TranslatorSettings
import com.example.workers.TranslationCheckpointStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(
    currentProject: ModProjectEntity?,
    allProjects: List<ModProjectEntity>,
    currentFiles: List<ModFileEntity>,
    currentEntries: List<TranslationEntryEntity>,
    recentHistory: List<ChangeHistoryEntity>,
    settings: TranslatorSettings,
    engineTestResult: EngineTestResult?,
    isTestingEngine: Boolean,
    liveMetrics: LiveTranslationMetrics = TranslationProgressCalculator.calculate(currentProject, currentFiles, currentEntries, null),
    checkpoint: TranslationCheckpointEntity? = null,
    gameStructure: GameStructureAnalysis? = null,
    unifiedMissionState: UnifiedMissionState = UnifiedMissionState(),
    onStartUnifiedMission: () -> Unit = {},
    onPauseUnifiedMission: () -> Unit = {},
    onResumeUnifiedMission: () -> Unit = {},
    onCancelUnifiedMission: () -> Unit = {},
    onSaveUnifiedZip: (Uri) -> Unit = {},
    onSelectQuickTargetConfig: (String, String) -> Unit = { _, _ -> },
    onTestEngine: () -> Unit,
    onOpenImport: () -> Unit,
    onResumeProject: (String) -> Unit,
    onDeleteProject: (String) -> Unit,
    onOpenFiles: () -> Unit = {},
    onOpenTranslate: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenReports: () -> Unit,
    onOpenQualityExport: () -> Unit,
    onPauseBackground: () -> Unit = {},
    onResumeBackground: () -> Unit = {},
    onCancelBackground: () -> Unit = {},
    onSelectAppMode: (AppMode) -> Unit = {},
    onOpenDevStudio: () -> Unit = {},
    onOpenPzAiHub: () -> Unit = {},
    onLoadDemoMod: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val activeAppMode = settings.appMode()
    val doneCount = liveMetrics.translatedSuccessCount
    val totalCount = liveMetrics.totalStrings
    val remainingCount = liveMetrics.untranslatedCount
    val errorOrReviewCount = liveMetrics.failedCount + liveMetrics.needsReviewCount
    val progressRatio = (liveMetrics.completionPercent / 100f).coerceIn(0f, 1f)
    val engineConfig = settings.toEngineConfig()
    var showActivityDrawer by remember { mutableStateOf(false) }
    val saveUnifiedZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) onSaveUnifiedZip(uri)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
        // Compact Hero Header
            Box(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.surfaceVariant,
                                MaterialTheme.colorScheme.surface
                            )
                        )
                    )
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
                    .padding(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.app_icon_foreground_1796506920810),
                        contentDescription = "شعار التطبيق",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "نظام تعريب مودات Project Zomboid",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val activeCount = engineConfig.orderedActiveEngines().size
                        Text(
                            text = "${gameStructure?.gameDisplayName ?: "Project Zomboid"} • ${engineConfig.multiEngineMode.labelAr} ($activeCount)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            text = "${allProjects.size} مود",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }

        // Unified AI Control & Tracking Dashboard (Single Primary Execution Button)
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(16.dp)
                    )
                    .testTag("unified_mission_dashboard"),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "النظام المركزي (AI Orchestrator)",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = unifiedMissionState.projectStatusAr,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = "${unifiedMissionState.overallPercent}%",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val activeCodeMode = settings.pzArabicCodeMode
                        listOf(
                            "AUTO" to "عربي تلقائي",
                            "FORCE_AR" to "AR رسمي",
                            "FORCE_ARB" to "ARB"
                        ).forEach { (modeKey, label) ->
                            FilterChip(
                                selected = activeCodeMode == modeKey,
                                onClick = { onSelectQuickTargetConfig("ar", modeKey) },
                                enabled = !unifiedMissionState.isRunning,
                                label = { Text(label, maxLines = 1, softWrap = false) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("home_target_mode_$modeKey")
                            )
                        }
                    }

                    Button(
                        onClick = {
                            if (currentProject == null) {
                                onOpenImport()
                            } else {
                                onStartUnifiedMission()
                            }
                        },
                        enabled = !unifiedMissionState.isRunning,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("start_unified_ai_mission_button")
                    ) {
                        if (unifiedMissionState.isRunning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(Icons.Filled.AutoFixHigh, contentDescription = null)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (unifiedMissionState.isRunning) {
                                "جارٍ التحليل والإصلاح والتعريب (${unifiedMissionState.currentStageNumber}/${unifiedMissionState.totalStages})"
                            } else {
                                "«تحليل وإصلاح وتعريب المود»"
                            },
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (unifiedMissionState.isRunning || unifiedMissionState.isPaused) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (unifiedMissionState.isRunning) {
                                OutlinedButton(
                                    onClick = onPauseUnifiedMission,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("unified_pause_button")
                                ) {
                                    Icon(Icons.Filled.Pause, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("إيقاف مؤقت", maxLines = 1, softWrap = false)
                                }
                            } else if (unifiedMissionState.isPaused) {
                                Button(
                                    onClick = onResumeUnifiedMission,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("unified_resume_button")
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("استئناف", maxLines = 1, softWrap = false)
                                }
                            }
                            OutlinedButton(
                                onClick = onCancelUnifiedMission,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("unified_cancel_button")
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("إلغاء", maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    LinearProgressIndicator(
                        progress = { (unifiedMissionState.overallPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                    Text(
                        text = "المرحلة (${unifiedMissionState.currentStageNumber}/${unifiedMissionState.totalStages}): ${unifiedMissionState.currentStageLabelAr}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (unifiedMissionState.selectedToolsSummaryAr.isNotBlank()) {
                        Text(
                            text = "الأدوات المختارة: ${unifiedMissionState.selectedToolsSummaryAr}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CompactStatPill("ملفات مفحوصة", maxOf(unifiedMissionState.checkedFilesCount, unifiedMissionState.totalFiles).toString(), Modifier.weight(1f))
                        CompactStatPill("ملفات مكتملة", unifiedMissionState.completedVerifiedFilesCount.toString(), Modifier.weight(1f))
                        CompactStatPill("مُصلحة", unifiedMissionState.repairedFilesCount.toString(), Modifier.weight(1f))
                        CompactStatPill("ملفات فشلت", unifiedMissionState.failedFilesCount.toString(), Modifier.weight(1f))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CompactStatPill("نصوص ناجحة", unifiedMissionState.succeededTranslations.toString(), Modifier.weight(1f))
                        CompactStatPill("نصوص متبقية", unifiedMissionState.remainingStringsCount.toString(), Modifier.weight(1f))
                        CompactStatPill("عمليات فاشلة", unifiedMissionState.failedOpsCount.toString(), Modifier.weight(1f))
                        CompactStatPill("غير معدلة", unifiedMissionState.unchangedFilesCount.toString(), Modifier.weight(1f))
                    }

                    if (unifiedMissionState.setupOrNetworkNotices.isNotEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "ملاحظات البيئة والاتصال",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                                unifiedMissionState.setupOrNetworkNotices.take(4).forEach { notice ->
                                    Text(
                                        text = "• $notice",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                        }
                    }

                    if (unifiedMissionState.needsInterventionErrors.isNotEmpty() ||
                        unifiedMissionState.failedFilePaths.isNotEmpty() ||
                        unifiedMissionState.errorAndRepairReportAr.isNotBlank()
                    ) {
                        val isErrorHighlight = unifiedMissionState.needsInterventionErrors.isNotEmpty() ||
                            unifiedMissionState.failedFilesCount > 0
                        Surface(
                            color = if (isErrorHighlight) {
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        if (isErrorHighlight) Icons.Filled.Warning else Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = if (isErrorHighlight) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "تقرير الأخطاء والإصلاحات",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (isErrorHighlight) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                if (unifiedMissionState.errorAndRepairReportAr.isNotBlank()) {
                                    Text(
                                        text = unifiedMissionState.errorAndRepairReportAr,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isErrorHighlight) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                unifiedMissionState.needsInterventionErrors.take(5).forEach { err ->
                                    Text(
                                        text = "• $err",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isErrorHighlight) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    if (unifiedMissionState.finalReportSummaryAr.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "الإنجاز الفعلي للملفات: ${unifiedMissionState.realCompletionPercent}% • تراجع آمن (Rollback): ${unifiedMissionState.rolledBackFilesCount}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = unifiedMissionState.finalReportSummaryAr,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (unifiedMissionState.perFileReportSummaryAr.isNotBlank()) {
                                    Text(
                                        text = unifiedMissionState.perFileReportSummaryAr,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 8,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    if (unifiedMissionState.exportedZipPath != null) {
                        val defaultZipName = (currentProject?.modId?.takeIf { it.isNotBlank() }
                            ?: currentProject?.archiveName?.substringBeforeLast('.')
                            ?: "arabic_mod") + "_AR.zip"
                        FilledTonalButton(
                            onClick = { saveUnifiedZipLauncher.launch(defaultZipName) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("unified_save_zip_button")
                        ) {
                            Icon(Icons.Filled.SaveAlt, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("تصدير المود النهائي (ZIP)", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            Button(
                onClick = onOpenImport,
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("home_import_mod_button")
            ) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("استيراد مود (ZIP أو مجلد)", maxLines = 1, softWrap = false)
            }

        // Secondary Modes & Advanced Hubs (positioned in upper-middle viewport clear of bottom snackbars)
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "أدوات التطوير والوضع المتقدم (${activeAppMode.labelAr})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AppMode.entries.forEach { mode ->
                            FilterChip(
                                selected = activeAppMode == mode,
                                onClick = { onSelectAppMode(mode) },
                                label = { Text(mode.shortLabelAr, maxLines = 1, softWrap = false) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("mode_switch_${mode.name}")
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = onOpenDevStudio,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("home_open_dev_studio_button")
                    ) {
                        Icon(Icons.Filled.Terminal, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("فتح استوديو التطوير الذكي ومختبر AI", maxLines = 1, softWrap = false)
                    }
                    Button(
                        onClick = onOpenPzAiHub,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("home_open_pz_hub_button")
                    ) {
                        Icon(Icons.Filled.Psychology, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("القيادة الذاتية لـ PZ (10 وكلاء وRAG)", maxLines = 1, softWrap = false)
                    }
                }
            }

        // Quick Action Buttons (Demo Mod, Files, Settings, Reports)
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (currentProject == null && onLoadDemoMod != null) {
                    FilledTonalButton(
                        onClick = onLoadDemoMod,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("home_quick_demo_button")
                    ) {
                        Icon(Icons.Filled.Science, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("تحميل مود تجريبي للتجربة الفورية", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilledTonalButton(
                        onClick = onOpenFiles,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .testTag("home_files_button")
                    ) {
                        Text("الملفات والكود", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        onClick = onOpenSettings,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .testTag("home_settings_button")
                    ) {
                        Text("الإعدادات", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onOpenReports,
                        enabled = currentProject != null,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .testTag("home_reports_button")
                    ) {
                        Text("التقارير", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

        // Dashboard KPI Grid + Live Engine Health + 5 Stage Progress Bars
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "لوحة المؤشرات المباشرة",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${engineConfig.sourceLang.uppercase()} ⇢ ${engineConfig.targetLang.uppercase()}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatPill("الإجمالي", totalCount.toString(), Modifier.weight(1f))
                        StatPill("مترجم", doneCount.toString(), Modifier.weight(1f))
                        StatPill("متبقية", remainingCount.toString(), Modifier.weight(1f))
                        StatPill("فاشل/مراجعة", errorOrReviewCount.toString(), Modifier.weight(1f))
                    }

                    // Live Engine Status Row
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = when {
                                    engineTestResult == null -> Icons.Filled.NetworkCheck
                                    engineTestResult.success -> Icons.Filled.CloudDone
                                    else -> Icons.Filled.ErrorOutline
                                },
                                contentDescription = null,
                                tint = when {
                                    engineTestResult == null -> MaterialTheme.colorScheme.secondary
                                    engineTestResult.success -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.error
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${engineConfig.engine.labelAr} · (${engineConfig.orderedActiveEngines().size} محركات مفعّلة)",
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = engineTestResult?.detailMessage
                                        ?: if (errorOrReviewCount > 0) "فاشلة: ${liveMetrics.failedCount} · تحتاج مراجعة: ${liveMetrics.needsReviewCount}" else "جاهز بدون مفتاح API",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (engineTestResult?.success == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            FilledTonalButton(
                                onClick = onTestEngine,
                                enabled = !isTestingEngine,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("dashboard_test_engine_button")
                            ) {
                                if (isTestingEngine) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Text("فحص", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }

                    if (currentProject != null) {
                        val modTitle = currentProject.modDisplayName.ifBlank { currentProject.archiveName }
                        val verLabel = if (currentProject.modVersion.isNotBlank()) " · v${currentProject.modVersion}" else ""
                        Text(
                            text = "المود النشط: $modTitle$verLabel",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "اللعبة: ${gameStructure?.gameDisplayName ?: currentProject.gameType} · ملفات: ${liveMetrics.totalFilesCount} (محللة ${liveMetrics.analyzedFilesCount} · معدّلة ${liveMetrics.modifiedFilesCount})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        LinearProgressIndicator(
                            progress = { progressRatio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "الإنجاز: ${"%.1f".format(liveMetrics.completionPercent)}% (${doneCount}/${liveMetrics.translatableStrings}) · النجاح: ${"%.0f".format(liveMetrics.successRatePercent)}%",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val etaLabel = TranslationProgressCalculator.formatDurationAr(liveMetrics.estimatedRemainingSeconds)
                            if (etaLabel != "—") {
                                Text(
                                    text = "المتبقي ~ $etaLabel",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        // 5 Separate Stage Progress Bars
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text("مراحل المشروع الخمس", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                StageProgressRow("1. التحليل", liveMetrics.stages.analysisRatio)
                                StageProgressRow("2. الترجمة", liveMetrics.stages.translationRatio)
                                StageProgressRow("3. إصلاح الكود", liveMetrics.stages.codeRepairRatio)
                                StageProgressRow("4. فحص الجودة", liveMetrics.stages.qualityRatio)
                                StageProgressRow("5. بناء ZIP", liveMetrics.stages.exportZipRatio)
                            }
                        }

                        if (checkpoint != null && checkpoint.status != TranslationCheckpointStatus.IDLE) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "الترجمة بالخلفية (${checkpoint.status}): ${checkpoint.statusMessage}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (checkpoint.status == TranslationCheckpointStatus.RUNNING) {
                                            OutlinedButton(
                                                onClick = onPauseBackground,
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("إيقاف مؤقت", maxLines = 1, softWrap = false)
                                            }
                                            OutlinedButton(
                                                onClick = onCancelBackground,
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("إلغاء", maxLines = 1, softWrap = false)
                                            }
                                        } else if (checkpoint.status == TranslationCheckpointStatus.PAUSED || checkpoint.status == TranslationCheckpointStatus.FAILED) {
                                            Button(
                                                onClick = onResumeBackground,
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("استئناف من التوقف", maxLines = 1, softWrap = false)
                                            }
                                            OutlinedButton(
                                                onClick = onCancelBackground,
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Text("إلغاء", maxLines = 1, softWrap = false)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onOpenTranslate,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp)
                                    .testTag("resume_current_project_button")
                            ) {
                                Icon(Icons.Filled.Translate, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("محرر الترجمة", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = onOpenQualityExport,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp)
                            ) {
                                Icon(Icons.Filled.Archive, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("الفحص والتصدير", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    } else {
                        Text(
                            text = "استورد ملف ZIP أو مجلد مود Project Zomboid للبدء الفوري بالتعريب.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            }
        }

        // Collapsible Recent Activity & File Breakdown
        if (recentHistory.isNotEmpty() || currentFiles.isNotEmpty()) {
            item {
                Card(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showActivityDrawer = !showActivityDrawer },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "تفاصيل الملفات وآخر العمليات (${recentHistory.size})",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Icon(
                                imageVector = if (showActivityDrawer) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = "تبديل التفاصيل"
                            )
                        }
                        AnimatedVisibility(visible = showActivityDrawer) {
                            Column(
                                modifier = Modifier.padding(top = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (currentFiles.isNotEmpty()) {
                                    val byType = currentFiles.groupBy { it.kind }.entries
                                        .joinToString(" · ") { "${it.key}: ${it.value.size}" }
                                    Text(
                                        text = "توزيع الملفات: $byType",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                                recentHistory.take(5).forEach { ev ->
                                    Text(
                                        text = "• [${ev.sourceType}] ${ev.filePath}: ${ev.newText.take(45)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Saved Projects Section
        item {
            Row(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Filled.History, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                Text(
                    text = "المودات المحفوظة (${allProjects.size})",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }

        if (allProjects.isEmpty()) {
            item {
                Card(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Text(
                        text = "لا توجد مودات محفوظة بعد. يُحفظ كل مود وتعديله محلياً تلقائياً.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(allProjects, key = { it.id }) { proj ->
                val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(proj.updatedAtMillis))
                val title = proj.modDisplayName.ifBlank { proj.archiveName }
                val versionTag = if (proj.modVersion.isNotBlank()) " v${proj.modVersion}" else ""
                Card(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .clickable {
                            onResumeProject(proj.id)
                            onOpenTranslate()
                        }
                        .testTag("saved_project_card_${proj.fingerprint}"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "$title$versionTag",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${proj.archiveName} · ملفات: ${proj.totalFiles} · $dateStr",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = { onResumeProject(proj.id); onOpenTranslate() },
                            modifier = Modifier.testTag("resume_project_btn_${proj.fingerprint}")
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = "استكمال المشروع", tint = MaterialTheme.colorScheme.primary)
                        }
                        IconButton(
                            onClick = { onDeleteProject(proj.id) },
                            modifier = Modifier.testTag("delete_project_btn_${proj.fingerprint}")
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = "حذف المشروع", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ImportScreen(
    currentProject: ModProjectEntity?,
    importProgress: AnalysisProgress?,
    settings: TranslatorSettings,
    onToggleAutoTranslate: (Boolean) -> Unit,
    onPickZip: (Uri) -> Unit,
    onPickFolder: (Uri) -> Unit,
    onLoadDemoMod: () -> Unit,
    onOpenFilesAnalysis: () -> Unit,
    onOpenTranslate: () -> Unit,
    modifier: Modifier = Modifier
) {
    val zipPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onPickZip(uri)
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) onPickFolder(uri)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "استيراد مود Project Zomboid",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "يدعم أرشيفات ZIP الكبيرة والمجلدات المفكوكة وجميع المجلدات الفرعية (.lua, .txt, .json, .xml, .csv, .ini, .info) مع قراءة mod.info.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*")) },
                            enabled = importProgress == null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("pick_zip_button")
                        ) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("ملف ZIP", maxLines = 1, softWrap = false)
                        }
                        FilledTonalButton(
                            onClick = { folderPicker.launch(null) },
                            enabled = importProgress == null,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("pick_folder_button")
                        ) {
                            Icon(Icons.Filled.CreateNewFolder, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("مجلد مود", maxLines = 1, softWrap = false)
                        }
                    }

                    OutlinedButton(
                        onClick = onLoadDemoMod,
                        enabled = importProgress == null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .testTag("load_demo_mod_button")
                    ) {
                        Icon(Icons.Filled.Science, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("تحميل مود تجريبي لاختبار التعريب", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("الترجمة الفورية للعربية بعد الاستيراد", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "المحرك: ${settings.toEngineConfig().engine.labelAr} (${settings.sourceLang} ⇢ ${settings.targetLang})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = settings.autoTranslateOnImport,
                                onCheckedChange = onToggleAutoTranslate
                            )
                        }
                    }

                    if (importProgress != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(importProgress.stageLabel, style = MaterialTheme.typography.titleSmall)
                                val frac = if (importProgress.total > 0) {
                                    importProgress.processed.toFloat() / importProgress.total.toFloat()
                                } else 0f
                                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                                Text(
                                    text = "${importProgress.processed} / ${importProgress.total} · ${importProgress.currentFile}",
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        if (currentProject != null) {
            item {
                Card(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("بيانات المود المحمّل", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            text = currentProject.modDisplayName.ifBlank { currentProject.archiveName } +
                                if (currentProject.modVersion.isNotBlank()) " (v${currentProject.modVersion})" else "",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        if (currentProject.modId.isNotBlank()) {
                            Text("معرّف المود (id): ${currentProject.modId}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                        }
                        Text(
                            "الحجم: ${formatBytes(currentProject.archiveSizeBytes)} · البصمة: ${currentProject.fingerprint}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StatPill("الملفات", currentProject.totalFiles.toString(), Modifier.weight(1f))
                            StatPill("المدعومة", currentProject.supportedFiles.toString(), Modifier.weight(1f))
                            StatPill("المتجاهلة", currentProject.ignoredFiles.toString(), Modifier.weight(1f))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onOpenFilesAnalysis,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("goto_files_analysis_button")
                            ) {
                                Text("تحليل الملفات", maxLines = 1, softWrap = false)
                            }
                            Button(
                                onClick = onOpenTranslate,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("goto_translate_button")
                            ) {
                                Text("بدء الترجمة", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StatPill(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun CompactStatPill(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun StageProgressRow(label: String, ratio: Float) {
    val clamped = ratio.coerceIn(0f, 1f)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(96.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        LinearProgressIndicator(
            progress = { clamped },
            modifier = Modifier
                .weight(1f)
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
        )
        Text(
            text = "${(clamped * 100).toInt()}%",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(34.dp),
            maxLines = 1,
            softWrap = false
        )
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    return "%.2f MB".format(mb)
}
