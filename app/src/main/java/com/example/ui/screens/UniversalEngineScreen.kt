package com.example.ui.screens

import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.universal.EngineExecStatus
import com.example.core.universal.LocalizationPipelineMode
import com.example.core.universal.StressTestResult
import com.example.core.universal.UniversalOrchestrationReport
import java.util.Locale

@Composable
fun UniversalOrchestratorTabContent(
    pipelineMode: LocalizationPipelineMode,
    isRunning: Boolean,
    universalReport: UniversalOrchestrationReport?,
    stressTestResult: StressTestResult?,
    onSelectPipelineMode: (LocalizationPipelineMode) -> Unit,
    onRunUniversalOrchestrator: () -> Unit,
    onRunAdaptivePrep: () -> Unit,
    onRunStressTest: () -> Unit,
    modifier: Modifier = Modifier
) {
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
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Hub, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            text = "منسق المحركات الشامل (Universal Engine)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        text = "يشغّل محركات الترميز وكشف الإطار والتبعيات وعمق النصوص والسياق والذاكرة والتوافق والأصول مع تبادل الرسائل وسجل الأخطاء الحقيقي.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LocalizationPipelineMode.entries.forEach { mode ->
                            FilterChip(
                                selected = pipelineMode == mode,
                                onClick = { onSelectPipelineMode(mode) },
                                label = { Text(mode.labelAr, maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag("pipeline_mode_${mode.name}")
                            )
                        }
                    }
                    Text(
                        text = pipelineMode.descriptionAr,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )

                    if (isRunning) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    Button(
                        onClick = onRunUniversalOrchestrator,
                        enabled = !isRunning,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("run_universal_orchestrator_button")
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("تشغيل المحرك الشامل (${LocalizationPipelineMode.entries.size} أوضاع / 28 محركاً)", maxLines = 1, softWrap = false)
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = onRunAdaptivePrep,
                            enabled = !isRunning,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("run_adaptive_prep_button")
                        ) {
                            Icon(Icons.Filled.Memory, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("تجهيز الذاكرة التكيفي", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = onRunStressTest,
                            enabled = !isRunning,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("run_stress_test_button")
                        ) {
                            Icon(Icons.Filled.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("اختبار الضغط الفعلي", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        if (stressTestResult != null) {
            item {
                Card(
                    modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("نتيجة اختبار الضغط والتحمل الفعلي", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatPill("محللات", stressTestResult.parsersTestedCount.toString(), Modifier.weight(1f))
                            StatPill("نصوص", stressTestResult.stringsProcessed.toString(), Modifier.weight(1f))
                            StatPill("الزمن ms", stressTestResult.elapsedMs.toString(), Modifier.weight(1f))
                            StatPill("نصوص/ث", "%.0f".format(Locale.US, stressTestResult.stringsPerSecond), Modifier.weight(1f))
                        }
                        Text(stressTestResult.notesAr, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        if (universalReport != null) {
            item {
                ElevatedCard(
                    modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                    colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("ملخص التقرير المتكامل", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatPill("نجح", universalReport.stagesSucceeded.toString(), Modifier.weight(1f))
                            StatPill("تحذير", universalReport.stagesWarning.toString(), Modifier.weight(1f))
                            StatPill("فشل", universalReport.stagesFailed.toString(), Modifier.weight(1f))
                            StatPill("الرسائل", universalReport.busMessages.size.toString(), Modifier.weight(1f))
                        }
                        Text(universalReport.summaryAr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "اللعبة: ${universalReport.gameTypeLabelAr} · الإطار: ${universalReport.frameworkLabelAr} · العربية: ${universalReport.resolvedArabicCode}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = "التحقق داخل اللعبة: ${universalReport.validationReport.summaryAr}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "تحسين الذاكرة: ${universalReport.memoryReport.recommendationAr}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (universalReport.recommendedActionsAr.isNotEmpty()) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                        Text("التوصيات التنفيذية:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                    }
                                    universalReport.recommendedActionsAr.forEach { act ->
                                        Text("• $act", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            items(universalReport.records, key = { it.engineId.name }) { rec ->
                val tint = when (rec.status) {
                    EngineExecStatus.SUCCESS -> MaterialTheme.colorScheme.primary
                    EngineExecStatus.WARNING -> MaterialTheme.colorScheme.tertiary
                    EngineExecStatus.FAILED -> MaterialTheme.colorScheme.error
                    EngineExecStatus.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Card(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, tint.copy(alpha = 0.25f), RoundedCornerShape(12.dp)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                                Icon(
                                    imageVector = when (rec.status) {
                                        EngineExecStatus.SUCCESS -> Icons.Filled.CheckCircle
                                        EngineExecStatus.WARNING -> Icons.Filled.Warning
                                        else -> Icons.Filled.ErrorOutline
                                    },
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = rec.engineId.titleAr,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = tint
                                )
                            }
                            Text(
                                text = "${rec.status.labelAr} · ${rec.durationMs}ms",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(rec.engineId.roleAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("المدخل: ${rec.inputSummaryAr} ⇠ المخرج: ${rec.outputSummaryAr}", style = MaterialTheme.typography.bodySmall)
                        rec.logs.take(3).forEach { logLine ->
                            Text("↳ $logLine", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                        }
                        rec.errors.take(3).forEach { err ->
                            Text("⚠️ [${err.code}] ${err.messageAr}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            if (universalReport.busMessages.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "ناقل الرسائل بين المحركات (${universalReport.busMessages.size} رسالة)",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            universalReport.busMessages.take(30).forEach { msg ->
                                Text(
                                    text = "#${msg.id} [${msg.from.titleAr}] ⇢ ${msg.topic}: ${msg.payloadSummary}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
