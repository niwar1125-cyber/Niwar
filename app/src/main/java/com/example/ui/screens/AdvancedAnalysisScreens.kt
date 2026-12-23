package com.example.ui.screens

import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.advanced.CrossFileConflictItem
import com.example.ui.AdvancedWorkspaceState

@Composable
fun AdvancedIntelligenceTabContent(
    advancedState: AdvancedWorkspaceState,
    onRunDeepScan: () -> Unit,
    onApplySafeConflict: (CrossFileConflictItem) -> Unit,
    onCleanTempCache: () -> Unit,
    modifier: Modifier = Modifier
) {
    var sectionIndex by remember { mutableIntStateOf(0) }
    val sectionTitles = listOf(
        "ترتيب التحميل والتعارضات",
        "خريطة الاعتماد والسلوك",
        "النصوص المركبة والمختلطة",
        "الصيغ والتراخيص والأداء",
        "ملفات قواعد الألعاب"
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
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.AccountTree, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("منظومة التحليل الهندسي وحماية المود", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Button(
                        onClick = onRunDeepScan,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("run_advanced_mod_scan_button")
                    ) {
                        Text("تشغيل الفحص الهندسي العميق (15 محركاً)", maxLines = 1, softWrap = false)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        sectionTitles.forEachIndexed { idx, title ->
                            FilterChip(
                                selected = sectionIndex == idx,
                                onClick = { sectionIndex = idx },
                                label = { Text(title, maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag("adv_section_chip_$idx")
                            )
                        }
                    }
                }
            }
        }

        when (sectionIndex) {
            0 -> {
                val lo = advancedState.loadOrderReport
                if (lo == null) {
                    item {
                        HintCard("اضغط زر الفحص أعلاه لتحليل ترتيب تحميل المودات (Load Order) وتعارضات الملفات.")
                    }
                } else {
                    item {
                        ElevatedCard(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("ذكاء ترتيب التحميل (Load Order)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                Text(lo.summaryAr, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                lo.loadSequence.forEachIndexed { idx, s ->
                                    Text("${idx + 1}. $s", style = MaterialTheme.typography.labelSmall)
                                }
                                Text("أسباب استبدال/حجب الترجمة:", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
                                lo.overrideReasonsAr.forEach { r ->
                                    Text("• $r", style = MaterialTheme.typography.bodySmall)
                                }
                                if (lo.shadowedFiles.isNotEmpty()) {
                                    Text("ملفات متداخلة (${lo.shadowedFiles.size}):", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                                    lo.shadowedFiles.take(12).forEach { sh ->
                                        Text("• ${sh.path}: ${sh.reasonAr}", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                if (lo.unusedByGameFiles.isNotEmpty()) {
                                    Text("ملفات خارج مسارات اللعبة (${lo.unusedByGameFiles.size}): ${lo.unusedByGameFiles.take(6).joinToString()}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                item {
                    Text(
                        text = "محلّل التعارضات عبر الملفات (${advancedState.crossFileConflicts.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                    )
                }
                items(advancedState.crossFileConflicts.take(30), key = { it.id }) { conf ->
                    Card(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "[${conf.kind.labelAr}] ${conf.symbolOrKey}",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (conf.isHighRisk) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                            Text(conf.causeAr, style = MaterialTheme.typography.bodySmall)
                            Text("المقترح: ${conf.proposedSafeResolutionAr}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                            if (conf.canApplySafely && !conf.isHighRisk) {
                                FilledTonalButton(
                                    onClick = { onApplySafeConflict(conf) },
                                    modifier = Modifier.testTag("apply_safe_conflict_${conf.id}")
                                ) {
                                    Text("موافقة وتطبيق الحل الآمن")
                                }
                            } else {
                                Text("محمي: التعديل عالي المخاطر ولا يُنفذ تلقائياً.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                    }
                }
            }

            1 -> {
                val bg = advancedState.behaviorAndGraph
                if (bg == null) {
                    item { HintCard("شغّل الفحص الهندسي لبناء خريطة الاعتماد وسلوك المود.") }
                } else {
                    item {
                        ElevatedCard(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("سلوك المود وخريطة العلاقات", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                Text(bg.behaviorExplanationAr, style = MaterialTheme.typography.bodySmall)
                                if (bg.edges.isNotEmpty()) {
                                    DependencyGraphVisualBar(edgeCount = bg.edges.size, alertCount = bg.highImpactAlerts.size)
                                }
                            }
                        }
                    }
                    items(bg.highImpactAlerts.take(15)) { alert ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                        ) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                Column {
                                    Text(alert.warningAr, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    Text("المرتبطة: ${alert.dependentFiles.take(5).joinToString()}", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    items(bg.edges.take(35)) { edge ->
                        Card(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("[${edge.edgeType.labelAr}] ${edge.fromFile} ⇢ ${edge.toTarget}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text(edge.detailAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            2 -> {
                item {
                    Text(
                        text = "النصوص الديناميكية المركّبة (${advancedState.dynamicStrings.size}) واللغات المدمجة (${advancedState.mixedLanguages.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                    )
                }
                if (advancedState.dynamicStrings.isEmpty() && advancedState.mixedLanguages.isEmpty()) {
                    item { HintCard("لا توجد نصوص ديناميكية أو لغات مختلطة مكتشفة (أو لم يُشغّل الفحص بعد).") }
                }
                items(advancedState.dynamicStrings.take(30)) { dyn ->
                    Card(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("${dyn.filePath}:${dyn.lineNumber}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text("النموذج: ${dyn.compositionPattern}", style = MaterialTheme.typography.bodySmall)
                            Text(dyn.translatableSafeHintAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
                items(advancedState.mixedLanguages.take(25)) { seg ->
                    Card(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("[${seg.language.labelAr}] ${seg.filePath} [${seg.startOffset}..${seg.endOffset}]", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                            Text(seg.preview, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(seg.noteAr, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            3 -> {
                val resProf = advancedState.resourceProfile
                item {
                    ElevatedCard(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Filled.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("أداء التطبيق والموارد وحماية التكامل", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            if (resProf != null) {
                                Text(resProf.recommendationAr, style = MaterialTheme.typography.bodySmall)
                            }
                            OutlinedButton(
                                onClick = onCleanTempCache,
                                modifier = Modifier.fillMaxWidth().testTag("clean_temp_cache_button")
                            ) {
                                Icon(Icons.Filled.CleaningServices, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("تنظيف الملفات المؤقتة وإعادة قياس الذاكرة")
                            }
                            advancedState.integrityReport?.let { integ ->
                                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(Icons.Filled.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Text(integ.summaryAr, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            advancedState.externalDeps?.let { deps ->
                                Text("الاعتمادات الخارجية: ${deps.summaryAr}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                                deps.missingAssetPaths.take(6).forEach { miss ->
                                    Text("• مورد مرجعي غير موجود محلياً: $miss", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                                }
                            }
                        }
                    }
                }

                if (advancedState.licenseFindings.isNotEmpty()) {
                    item {
                        Text("التراخيص وحقوق التوزيع (${advancedState.licenseFindings.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth())
                    }
                    items(advancedState.licenseFindings.take(15)) { lic ->
                        Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text("${lic.filePath} · ${lic.detectedLicense}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text(lic.redistributionWarningAr, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }

                items(advancedState.formatFingerprints.take(30)) { fp ->
                    Card(modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "${fp.filePath} [${fp.detectedSignatureType}]",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (fp.extensionMismatch) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                            Text(fp.recommendedAnalyzerAr, style = MaterialTheme.typography.bodySmall)
                            if (fp.embeddedPreview.isNotEmpty()) {
                                Text("نصوص مخفية مكتشفة (قراءة فقط): ${fp.embeddedPreview.joinToString(" | ")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                            }
                        }
                    }
                }
            }

            else -> {
                items(advancedState.gameProfiles, key = { it.id }) { prof ->
                    ElevatedCard(
                        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(prof.gameNameAr, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Text("الأنواع المدعومة: ${prof.fileTypesAr}", style = MaterialTheme.typography.labelSmall)
                            Text("مسارات اللغة: ${prof.languagePathsAr}", style = MaterialTheme.typography.labelSmall)
                            Text("الاستخراج والتوليد: ${prof.extractionRulesAr} / ${prof.generationRulesAr}", style = MaterialTheme.typography.bodySmall)
                            Text("الحفظ والاختبار: ${prof.saveRulesAr} — ${prof.testingProcedureAr}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HintCard(message: String) {
    Card(
        modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(14.dp)
        )
    }
}

@Composable
private fun DependencyGraphVisualBar(edgeCount: Int, alertCount: Int) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val errorColor = MaterialTheme.colorScheme.error
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().height(76.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(12.dp)) {
            val hMid = size.height / 2f
            val nodes = 5
            val step = size.width / (nodes - 1).coerceAtLeast(1)
            for (i in 0 until nodes - 1) {
                drawLine(
                    color = if (alertCount > 0 && i == 1) errorColor else primaryColor.copy(alpha = 0.7f),
                    start = Offset(i * step, hMid),
                    end = Offset((i + 1) * step, hMid),
                    strokeWidth = 5f
                )
            }
            for (i in 0 until nodes) {
                val c: Color = when {
                    i == 2 && alertCount > 0 -> errorColor
                    i == 0 -> tertiaryColor
                    else -> primaryColor
                }
                drawCircle(color = c, radius = 12f, center = Offset(i * step, hMid))
            }
        }
    }
}
