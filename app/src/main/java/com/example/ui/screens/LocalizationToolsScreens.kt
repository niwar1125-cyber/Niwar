package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Preview
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.core.advanced.CommunityExtensionRegistry
import com.example.core.advanced.TerminologyTermCluster
import com.example.data.local.OperationRecordEntity
import com.example.data.local.TranslationProvenanceEntity
import com.example.ui.AdvancedWorkspaceState

@Composable
fun LocalizationProToolsTabContent(
    advancedState: AdvancedWorkspaceState,
    operations: List<OperationRecordEntity>,
    provenance: List<TranslationProvenanceEntity>,
    onPickUpdatedZip: (Uri) -> Unit,
    onAnalyzeRuntimeLogText: (String) -> Unit,
    onImportRuntimeLogUri: (Uri) -> Unit,
    onBuildPreviewSandbox: () -> Unit,
    onApplyApprovedTerminology: (TerminologyTermCluster, String) -> Unit,
    onRevertSingleOperation: (Long) -> Unit,
    onRunFuzzSuite: () -> Unit,
    onToggleExtension: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var toolTab by remember { mutableIntStateOf(0) }
    val toolLabels = listOf(
        "تحديث المود والدلالة",
        "تشخيص سجلات اللعبة",
        "معاينة Sandbox",
        "المصطلحات والتكرار",
        "التراجع والتتبع",
        "SDK واختبار Fuzz"
    )
    var logInput by remember { mutableStateOf("") }
    var showSdkDocs by remember { mutableStateOf(false) }

    val updateZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPickUpdatedZip(uri)
    }
    val logFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportRuntimeLogUri(uri)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            Row(
                modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                toolLabels.forEachIndexed { idx, label ->
                    FilterChip(
                        selected = toolTab == idx,
                        onClick = { toolTab = idx },
                        label = { Text(label, maxLines = 1, softWrap = false) },
                        modifier = Modifier.testTag("pro_tool_chip_$idx")
                    )
                }
            }
        }

        when (toolTab) {
            0 -> {
                item {
                    ElevatedCard(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Filled.SystemUpdateAlt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("ذكاء تحديث المودات وكشف التغيّر الدلالي", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            Text(
                                "قارن المود الحالي بإصدار أحدث (.zip) للاحتفاظ بالترجمات الثابتة وإعادة ترجمة النصوص الجديدة أو المنقلبة دلالياً فقط.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Button(
                                onClick = { updateZipLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
                                modifier = Modifier.fillMaxWidth().testTag("pick_update_zip_button")
                            ) {
                                Text("اختيار حزمة الإصدار الجديد (.zip) للمقارنة", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
                advancedState.updateDiffReport?.let { rep ->
                    item {
                        ElevatedCard(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(rep.summaryAr, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                Text("توافق الإصدار: ${rep.compatibilityReport.oldGameLayout} ⇢ ${rep.compatibilityReport.newGameLayout}", style = MaterialTheme.typography.labelSmall)
                                rep.compatibilityReport.preExportWarningsAr.forEach { w ->
                                    Text("• $w", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                    items(rep.items.take(40)) { item ->
                        Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("[${item.changeKind.labelAr}] ${item.filePath}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                if (item.oldSourceText.isNotBlank()) Text("السابق: ${item.oldSourceText}", style = MaterialTheme.typography.labelSmall)
                                if (item.newSourceText.isNotBlank()) Text("الجديد: ${item.newSourceText}", style = MaterialTheme.typography.labelSmall)
                                Text(item.reasonAr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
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
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("تشخيص سجلات تشغيل اللعبة (console.txt)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Text(
                                "يعزل نظام Android ذاكرة التطبيقات الأخرى؛ استورد سجل اللعبة أو الصق نص الخطأ لربطه بملف المود.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedTextField(
                                value = logInput,
                                onValueChange = { logInput = it },
                                label = { Text("الصق سطور السجل أو الأخطاء هنا") },
                                minLines = 3,
                                maxLines = 6,
                                modifier = Modifier.fillMaxWidth().testTag("runtime_log_input")
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onAnalyzeRuntimeLogText(logInput) },
                                    modifier = Modifier.weight(1f).testTag("analyze_runtime_log_button")
                                ) {
                                    Text("تحليل السجل", maxLines = 1, softWrap = false)
                                }
                                OutlinedButton(
                                    onClick = { logFileLauncher.launch(arrayOf("text/*", "*/*")) },
                                    modifier = Modifier.weight(1f).testTag("import_runtime_log_button")
                                ) {
                                    Text("استيراد ملف .txt", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
                advancedState.runtimeDiagnostics?.let { diag ->
                    item {
                        Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(diag.summaryAr, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                Text(diag.platformLimitationNoteAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                    }
                    items(diag.findings.take(35)) { f ->
                        Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("[${f.kind.labelAr}] ${f.linkedModFile}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                                Text(f.rawLogLine, style = MaterialTheme.typography.labelSmall)
                                Text("الإصلاح المقترح: ${f.suggestedFixAr}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }

            2 -> {
                item {
                    ElevatedCard(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Filled.Preview, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("معاينة الترجمة Sandbox (RTL / قياس الأزرار / BiDi)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            Button(
                                onClick = onBuildPreviewSandbox,
                                modifier = Modifier.fillMaxWidth().testTag("build_preview_sandbox_button")
                            ) {
                                Text("إنشاء معاينة Sandbox الآن", maxLines = 1, softWrap = false)
                            }
                            advancedState.previewSandbox?.let { sb ->
                                Text(sb.summaryAr, style = MaterialTheme.typography.labelLarge)
                                Text(sb.disclaimerAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                    }
                }
                items(advancedState.previewSandbox?.items.orEmpty().take(35), key = { it.entryId }) { item ->
                    Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${item.filePath} · ${item.uiRole.labelAr}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(6.dp), modifier = Modifier.weight(1f)) {
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Text(item.sourceText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                                    }
                                }
                                Surface(
                                    color = if (item.overflowRisk) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(item.rtlFormattedPreview, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                                }
                            }
                            if (item.highlightedPlaceholders.isNotEmpty()) {
                                Text("متغيرات محمية: ${item.highlightedPlaceholders.joinToString()}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            if (item.overflowWarningAr.isNotBlank()) {
                                Text(item.overflowWarningAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            3 -> {
                advancedState.toneReport?.let { tone ->
                    item {
                        Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("محلل النبرة والأسلوب: ${tone.dominantToneAr}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                Text(tone.summaryAr, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                item {
                    Text("مجموعات المصطلحات والتوحيد السياقي (${advancedState.terminologyClusters.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth())
                }
                items(advancedState.terminologyClusters.take(25)) { cluster ->
                    Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${cluster.displaySource} [${cluster.uiRole.labelAr}] (${cluster.matchingEntryIds.size})", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text("الترجمات: ${cluster.translationsWithCounts.entries.joinToString(" | ") { "${it.key}(${it.value})" }}", style = MaterialTheme.typography.bodySmall)
                            if (cluster.hasDivergence && cluster.preferredTranslation.isNotBlank()) {
                                FilledTonalButton(
                                    onClick = { onApplyApprovedTerminology(cluster, cluster.preferredTranslation) },
                                    modifier = Modifier.testTag("apply_term_btn_${cluster.sourceNormalized.hashCode()}")
                                ) {
                                    Icon(Icons.Filled.Translate, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("توحيد السياق على: ${cluster.preferredTranslation}")
                                }
                            }
                        }
                    }
                }
                items(advancedState.duplicateClusters.take(20)) { dup ->
                    Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("تكرار (${dup.occurrenceCount}x): ${dup.normalizedSource}", style = MaterialTheme.typography.labelMedium)
                            Text(dup.explanationAr, style = MaterialTheme.typography.labelSmall, color = if (dup.hasConflictingContexts) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            }

            4 -> {
                item {
                    Text(
                        text = "استرجاع العمليات الفردية (${operations.size}) وسجل المنشأ (${provenance.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                    )
                }
                items(operations.take(30), key = { it.id }) { op ->
                    Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("[${op.operationType}] ${op.summaryAr}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = if (op.reverted) "تم التراجع عنها" else if (op.causedError) "تنبيه خطأ: ${op.errorDetail}" else "نسخة احتياطية متوفرة",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (op.causedError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (!op.reverted) {
                                OutlinedButton(
                                    onClick = { onRevertSingleOperation(op.id) },
                                    modifier = Modifier.testTag("revert_op_btn_${op.id}")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "تراجع")
                                    Spacer(Modifier.width(4.dp))
                                    Text("تراجع", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
                items(provenance.take(20), key = { "prov_${it.id}" }) { pv ->
                    Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("[${pv.engineOrOrigin}] ${pv.contextSummary}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                            Text("${pv.sourceText} ⇢ ${pv.translatedText}", style = MaterialTheme.typography.bodySmall)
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
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Filled.BugReport, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("اختبار متانة المحللات (Parser Fuzz Suite)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            Button(
                                onClick = onRunFuzzSuite,
                                modifier = Modifier.fillMaxWidth().testTag("run_fuzz_suite_button")
                            ) {
                                Text("تشغيل اختبارات الضغط والملفات المعطوبة (10 حالات)", maxLines = 1, softWrap = false)
                            }
                            advancedState.fuzzReport?.let { fuzz ->
                                Text(fuzz.summaryAr, style = MaterialTheme.typography.labelLarge, color = if (fuzz.failedCases == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                items(advancedState.fuzzReport?.results.orEmpty(), key = { it.caseId }) { fc ->
                    Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("${if (fc.passed) "✓" else "✗"} ${fc.titleAr} (${fc.durationMs}ms)", style = MaterialTheme.typography.labelMedium, color = if (fc.passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                            Text(fc.detailAr, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                item {
                    ElevatedCard(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Filled.Extension, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("منظومة إضافات المجتمع (Community SDK الآمنة)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            OutlinedButton(
                                onClick = { showSdkDocs = !showSdkDocs },
                                modifier = Modifier.testTag("toggle_sdk_docs_button")
                            ) {
                                Text(if (showSdkDocs) "إخفاء دليل المطور" else "عرض دليل وتوثيق SDK")
                            }
                            if (showSdkDocs) {
                                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Text(CommunityExtensionRegistry.SDK_DOCUMENTATION_AR, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                                }
                            }
                            advancedState.extensions.forEach { ext ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${ext.manifest.nameAr} (${ext.manifest.version})", style = MaterialTheme.typography.labelMedium)
                                        Text("${ext.kindLabelAr} — ${ext.manifest.descriptionAr}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Switch(
                                        checked = ext.enabled,
                                        onCheckedChange = { onToggleExtension(ext.manifest.id, it) },
                                        modifier = Modifier.testTag("sdk_toggle_${ext.manifest.id}")
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
