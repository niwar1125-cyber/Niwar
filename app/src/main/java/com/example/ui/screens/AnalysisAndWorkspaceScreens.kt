package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.core.api.MultiEngineMode
import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationEngine
import com.example.core.code.CodeAnalysisReport
import com.example.core.code.CodeIssue
import com.example.core.files.BrowserNode
import com.example.core.files.BrowserSourceMode
import com.example.core.files.DiffLine
import com.example.core.files.FileTextSearchHit
import com.example.core.games.GameStructureAnalysis
import com.example.core.parsers.FileKind
import com.example.core.parsers.LocalizationAuditResult
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.EntryQaEvaluation
import com.example.core.qa.LiveTranslationMetrics
import com.example.core.qa.PlaceholderProtector
import com.example.core.qa.QaInputItem
import com.example.core.qa.QualityAssuranceEngine
import com.example.core.qa.TranslationProgressCalculator
import com.example.core.universal.LocalizationPipelineMode
import com.example.core.universal.StressTestResult
import com.example.core.universal.UniversalOrchestrationReport
import com.example.data.local.CodePatchEntity
import com.example.data.local.ModFileEntity
import com.example.data.local.ModProjectEntity
import com.example.data.local.TranslationCheckpointEntity
import com.example.data.local.TranslationEntryEntity
import com.example.data.security.TranslatorSettings
import com.example.ui.TranslationRunState
import com.example.workers.TranslationCheckpointStatus

private val ARABIC_CHAR_REGEX = Regex("""[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF]""")
private val LATIN_CHAR_REGEX = Regex("""[A-Za-z]{2,}""")

private enum class ReviewBucket {
    SUCCESS,
    FAILED,
    UNTRANSLATED,
    NEEDS_REVIEW
}

private data class ClassifiedEntry(
    val entry: TranslationEntryEntity,
    val bucket: ReviewBucket,
    val qaEval: EntryQaEvaluation
)

private fun classifyReviewEntry(
    entry: TranslationEntryEntity,
    keepUntranslatedTerms: Set<String>
): ClassifiedEntry {
    val statusEnum = runCatching { TranslationStatus.valueOf(entry.status) }.getOrDefault(TranslationStatus.PENDING)
    val qaEval = QualityAssuranceEngine.evaluateEntryQuality(
        item = QaInputItem(
            id = entry.id,
            entryUid = entry.entryUid,
            filePath = entry.filePath,
            sourceText = entry.sourceText,
            translatedText = entry.translatedText,
            status = statusEnum
        ),
        keepUntranslatedTerms = keepUntranslatedTerms
    )
    val bucket = when {
        statusEnum == TranslationStatus.FAILED -> ReviewBucket.FAILED
        entry.translatedText.isBlank() ||
            statusEnum == TranslationStatus.PENDING ||
            statusEnum == TranslationStatus.SKIPPED ||
            statusEnum == TranslationStatus.REJECTED -> ReviewBucket.UNTRANSLATED
        statusEnum == TranslationStatus.NEEDS_REVIEW || !qaEval.passed -> ReviewBucket.NEEDS_REVIEW
        else -> ReviewBucket.SUCCESS
    }
    return ClassifiedEntry(entry = entry, bucket = bucket, qaEval = qaEval)
}

@Composable
fun FileAnalysisScreen(
    currentProject: ModProjectEntity?,
    files: List<ModFileEntity>,
    localizationAudit: LocalizationAuditResult?,
    gameStructure: GameStructureAnalysis? = null,
    codeAnalysis: CodeAnalysisReport? = null,
    codePatches: List<CodePatchEntity> = emptyList(),
    browserMode: BrowserSourceMode = BrowserSourceMode.WORKSPACE,
    browserSubDir: String = "",
    safCurrentTitle: String = "",
    browserOnlyLangFiles: Boolean = false,
    browserNodes: List<BrowserNode> = emptyList(),
    browserSearchHits: List<FileTextSearchHit> = emptyList(),
    openedFilePath: String? = null,
    openedFileContent: String = "",
    openedFileDiff: List<DiffLine> = emptyList(),
    onChangeBrowserMode: (BrowserSourceMode) -> Unit = {},
    onToggleBrowserOnlyLang: (Boolean) -> Unit = {},
    onBrowserNavigateUp: () -> Unit = {},
    onOpenSafTree: (Uri) -> Unit = {},
    onOpenBrowserNode: (BrowserNode) -> Unit = {},
    onSearchBrowserFiles: (String) -> Unit = {},
    onJumpToBrowserHit: (FileTextSearchHit) -> Unit = {},
    onCreateBrowserFolder: (String) -> Unit = {},
    onCopyOrMoveBrowserFiles: (List<String>, String, Boolean) -> Unit = { _, _, _ -> },
    onSaveOpenedBrowserFile: (String) -> Unit = {},
    onRestoreOpenedFileBackup: () -> Unit = {},
    onReplaceOpenedFile: (Uri) -> Unit = {},
    onCloseOpenedFile: () -> Unit = {},
    onInspectCode: () -> Unit = {},
    onApplySingleCodeFix: (CodeIssue) -> Unit = {},
    onApplyAllSafeCodeFixes: () -> Unit = {},
    onRevertCodePatch: (Long) -> Unit = {},
    pipelineMode: LocalizationPipelineMode = LocalizationPipelineMode.FULL_ARABIC_MODE,
    isRunningUniversal: Boolean = false,
    universalReport: UniversalOrchestrationReport? = null,
    stressTestResult: StressTestResult? = null,
    onSelectPipelineMode: (LocalizationPipelineMode) -> Unit = {},
    onRunUniversalOrchestrator: () -> Unit = {},
    onRunAdaptivePrep: () -> Unit = {},
    onRunStressTest: () -> Unit = {},
    onRunLocalizationAudit: () -> Unit,
    onJumpToFileInEditor: (String) -> Unit,
    modifier: Modifier = Modifier,
    advancedState: com.example.ui.AdvancedWorkspaceState = com.example.ui.AdvancedWorkspaceState(),
    onRunAdvancedModScan: () -> Unit = {},
    onApplySafeConflict: (com.example.core.advanced.CrossFileConflictItem) -> Unit = {},
    onCleanTempCache: () -> Unit = {},
    onLoadDemoMod: (() -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null
) {
    var selectedSubTab by remember { mutableIntStateOf(0) }
    var selectedKindFilter by remember { mutableStateOf<FileKind?>(null) }

    if (currentProject == null && selectedSubTab != 1) {
        Column(modifier = modifier.fillMaxSize()) {
            ScrollableTabRow(selectedTabIndex = selectedSubTab, edgePadding = 8.dp) {
                Tab(selected = selectedSubTab == 0, onClick = { selectedSubTab = 0 }, text = { Text("التحليل والبنية", maxLines = 1, softWrap = false) })
                Tab(selected = selectedSubTab == 1, onClick = { selectedSubTab = 1 }, text = { Text("متصفح الملفات", maxLines = 1, softWrap = false) })
                Tab(selected = selectedSubTab == 2, onClick = { selectedSubTab = 2 }, text = { Text("مصلح الكود", maxLines = 1, softWrap = false) })
                Tab(selected = selectedSubTab == 3, onClick = { selectedSubTab = 3 }, text = { Text("المحرك الشامل", maxLines = 1, softWrap = false) })
                Tab(selected = selectedSubTab == 4, onClick = { selectedSubTab = 4 }, text = { Text("الذكاء الهندسي", maxLines = 1, softWrap = false) })
            }
            EmptyProjectState(
                message = "لا يوجد مود محمّل لتحليل ملفاته. استورد ملف ZIP أو افتح تبويب متصفح الملفات لاختيار مجلد SAF.",
                modifier = Modifier.weight(1f),
                onLoadDemoMod = onLoadDemoMod,
                onOpenImport = onOpenImport
            )
        }
        return
    }

    val filteredFiles = remember(files, selectedKindFilter) {
        if (selectedKindFilter == null) files
        else files.filter { it.kind == selectedKindFilter?.name }
    }
    val analyzedCount = files.count { it.extractedCount > 0 }
    val unparsedOrIgnored = files.count { it.extractedCount == 0 }

    Column(modifier = modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = selectedSubTab, edgePadding = 8.dp) {
            Tab(
                selected = selectedSubTab == 0,
                onClick = { selectedSubTab = 0 },
                text = { Text("التحليل والبنية", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_files_analysis")
            )
            Tab(
                selected = selectedSubTab == 1,
                onClick = { selectedSubTab = 1 },
                text = { Text("متصفح الملفات", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_files_browser")
            )
            Tab(
                selected = selectedSubTab == 2,
                onClick = { selectedSubTab = 2 },
                text = { Text("مصلح الكود", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_files_code_repair")
            )
            Tab(
                selected = selectedSubTab == 3,
                onClick = { selectedSubTab = 3 },
                text = { Text("المحرك الشامل", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_files_universal")
            )
            Tab(
                selected = selectedSubTab == 4,
                onClick = { selectedSubTab = 4 },
                text = { Text("الذكاء الهندسي", maxLines = 1, softWrap = false) },
                modifier = Modifier.testTag("tab_files_intelligence")
            )
        }

        when (selectedSubTab) {
            1 -> {
                FileBrowserTabContent(
                    browserMode = browserMode,
                    subDir = browserSubDir,
                    safCurrentTitle = safCurrentTitle,
                    onlyLangFiles = browserOnlyLangFiles,
                    nodes = browserNodes,
                    searchHits = browserSearchHits,
                    openedFilePath = openedFilePath,
                    openedFileContent = openedFileContent,
                    openedFileDiff = openedFileDiff,
                    onChangeMode = onChangeBrowserMode,
                    onToggleOnlyLang = onToggleBrowserOnlyLang,
                    onNavigateUp = onBrowserNavigateUp,
                    onOpenSafTree = onOpenSafTree,
                    onOpenNode = onOpenBrowserNode,
                    onSearchInFiles = onSearchBrowserFiles,
                    onJumpToHit = onJumpToBrowserHit,
                    onCreateFolder = onCreateBrowserFolder,
                    onCopyOrMove = onCopyOrMoveBrowserFiles,
                    onSaveOpenedFile = onSaveOpenedBrowserFile,
                    onRestoreBackup = onRestoreOpenedFileBackup,
                    onReplaceOpenedFile = onReplaceOpenedFile,
                    onCloseOpenedFile = onCloseOpenedFile,
                    modifier = Modifier.weight(1f)
                )
            }
            2 -> {
                CodeAnalyzerAndRepairTabContent(
                    codeAnalysis = codeAnalysis,
                    codePatches = codePatches,
                    onInspectCode = onInspectCode,
                    onApplySingleFix = onApplySingleCodeFix,
                    onApplyAllSafeFixes = onApplyAllSafeCodeFixes,
                    onRevertPatch = onRevertCodePatch,
                    modifier = Modifier.weight(1f)
                )
            }
            3 -> {
                UniversalOrchestratorTabContent(
                    pipelineMode = pipelineMode,
                    isRunning = isRunningUniversal,
                    universalReport = universalReport,
                    stressTestResult = stressTestResult,
                    onSelectPipelineMode = onSelectPipelineMode,
                    onRunUniversalOrchestrator = onRunUniversalOrchestrator,
                    onRunAdaptivePrep = onRunAdaptivePrep,
                    onRunStressTest = onRunStressTest,
                    modifier = Modifier.weight(1f)
                )
            }
            4 -> {
                AdvancedIntelligenceTabContent(
                    advancedState = advancedState,
                    onRunDeepScan = onRunAdvancedModScan,
                    onApplySafeConflict = onApplySafeConflict,
                    onCleanTempCache = onCleanTempCache,
                    modifier = Modifier.weight(1f)
                )
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (gameStructure != null) {
                        item {
                            ElevatedCard(
                                modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("تحليل بنية اللعبة التلقائي", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                    Text(gameStructure.summaryAr, style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        text = "الجذر: ${gameStructure.modRootPath} · ملفات آمنة للتعديل: ${gameStructure.safeEditableFiles.size} · محمية/وسائط: ${gameStructure.protectedBinaryOrMediaFiles.size}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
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
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("تحليل ملفات المود وتدقيق التوطين", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    StatPill("الملفات", files.size.toString(), Modifier.weight(1f))
                                    StatPill("بها نصوص", analyzedCount.toString(), Modifier.weight(1f))
                                    StatPill("متجاهلة", unparsedOrIgnored.toString(), Modifier.weight(1f))
                                }
                                Button(
                                    onClick = onRunLocalizationAudit,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("run_gettext_audit_button")
                                ) {
                                    Icon(Icons.Filled.FindInPage, contentDescription = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text("فحص مفاتيح getText في Lua", maxLines = 1, softWrap = false)
                                }

                                if (localizationAudit != null) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                "Translate/EN: ${localizationAudit.translationKeyCount} · getText: ${localizationAudit.referenceCount}",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                "مطابقة: ${localizationAudit.foundCount} · مفقودة: ${localizationAudit.missingReferences.size} · غير مستخدمة: ${localizationAudit.unusedKeys.size}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (localizationAudit.missingReferences.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Row(
                            modifier = Modifier
                                .widthIn(max = 760.dp)
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = selectedKindFilter == null,
                                onClick = { selectedKindFilter = null },
                                label = { Text("الكل (${files.size})") }
                            )
                            FileKind.entries.forEach { kind ->
                                val count = files.count { it.kind == kind.name }
                                if (count > 0) {
                                    FilterChip(
                                        selected = selectedKindFilter == kind,
                                        onClick = { selectedKindFilter = kind },
                                        label = { Text("${kind.labelAr} ($count)") }
                                    )
                                }
                            }
                        }
                    }

                    items(filteredFiles, key = { it.id }) { file ->
                        val kind = runCatching { FileKind.valueOf(file.kind) }.getOrDefault(FileKind.UNSUPPORTED_TEXT)
                        Card(
                            modifier = Modifier
                                .widthIn(max = 760.dp)
                                .fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = file.relativePath,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = RoundedCornerShape(16.dp)
                                    ) {
                                        Text(
                                            text = kind.labelAr,
                                            style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "نصوص: ${file.extractedCount} · ${formatBytes(file.sizeBytes)}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    if (file.extractedCount > 0) {
                                        TextButton(onClick = { onJumpToFileInEditor(file.relativePath) }) {
                                            Text("عرض النصوص")
                                        }
                                    }
                                }
                                if (!file.skipOrErrorReason.isNullOrBlank()) {
                                    Text(
                                        text = file.skipOrErrorReason,
                                        style = MaterialTheme.typography.bodySmall,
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
}

@Composable
fun TranslationWorkspaceScreen(
    currentProject: ModProjectEntity?,
    entries: List<TranslationEntryEntity>,
    translationRun: TranslationRunState,
    settings: TranslatorSettings,
    initialFileFilter: String?,
    canUndo: Boolean,
    canRedo: Boolean,
    liveMetrics: LiveTranslationMetrics = TranslationProgressCalculator.calculate(currentProject, emptyList(), entries, null),
    checkpoint: TranslationCheckpointEntity? = null,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onUpdateTranslation: (Long, String) -> Unit,
    onApprove: (Long) -> Unit,
    onReject: (Long) -> Unit,
    onSkip: (Long) -> Unit,
    onRetranslateSingle: (Long) -> Unit,
    onStartBatchApi: (retryOnly: Boolean, selectedIds: Set<Long>?) -> Unit,
    onStopBatchApi: () -> Unit,
    onStartBackgroundApi: (retryOnly: Boolean, selectedIds: Set<Long>?) -> Unit = { _, _ -> },
    onPauseBackground: () -> Unit = {},
    onResumeBackground: () -> Unit = {},
    onCancelBackground: () -> Unit = {},
    onBatchFindReplace: (find: String, replace: String, matchCase: Boolean, wholeWord: Boolean, targetIds: Set<Long>?) -> Unit,
    onClearAll: () -> Unit,
    onExportCsv: (Uri) -> Unit,
    onImportCsv: (Uri) -> Unit,
    onExportMemory: (Uri) -> Unit,
    onImportMemory: (Uri) -> Unit,
    onExportSessionBackup: (Uri) -> Unit,
    onRestoreSessionBackup: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    onLoadDemoMod: (() -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null
) {
    if (currentProject == null) {
        EmptyProjectState(
            message = "لا يوجد مشروع مفتوح للترجمة. استورد ملف مود ZIP أو مجلداً، أو حمّل المود التجريبي مباشرة.",
            modifier = modifier,
            onLoadDemoMod = onLoadDemoMod,
            onOpenImport = onOpenImport
        )
        return
    }

    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var selectedFile by remember(initialFileFilter) { mutableStateOf(initialFileFilter.orEmpty()) }
    var statusFilter by remember { mutableStateOf("ALL") }
    var showFileDropdown by remember { mutableStateOf(false) }
    var showBackupBar by remember { mutableStateOf(false) }
    var sideBySideMode by remember { mutableStateOf(false) }
    var showFindReplaceDialog by remember { mutableStateOf(false) }
    val selectedIds = remember(currentProject.id) { mutableStateListOf<Long>() }
    var pendingBgArgs by remember { mutableStateOf<Pair<Boolean, Set<Long>?>?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        pendingBgArgs?.let { (retry, ids) ->
            onStartBackgroundApi(retry, ids)
        }
        pendingBgArgs = null
    }

    fun triggerBackgroundTranslation(retryOnly: Boolean, ids: Set<Long>?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingBgArgs = retryOnly to ids
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        onStartBackgroundApi(retryOnly, ids)
    }

    val csvExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) onExportCsv(uri)
    }
    val csvImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportCsv(uri)
    }
    val memExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) onExportMemory(uri)
    }
    val memImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportMemory(uri)
    }
    val sessionExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) onExportSessionBackup(uri)
    }
    val sessionRestoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onRestoreSessionBackup(uri)
    }

    val keepTermsSet = remember {
        TranslationApiClient.DEFAULT_PROTECTED_PROPER_NOUNS.toSet()
    }

    val classifiedEntries = remember(entries, keepTermsSet) {
        entries.map { classifyReviewEntry(it, keepTermsSet) }
    }
    val filePaths = remember(entries) { entries.map { it.filePath }.distinct().sorted() }
    val duplicateSources = remember(entries) {
        entries.groupingBy { it.sourceText.trim() }.eachCount().filter { it.value > 1 }.keys
    }

    val total = classifiedEntries.size
    val successCount = classifiedEntries.count { it.bucket == ReviewBucket.SUCCESS }
    val failedCount = classifiedEntries.count { it.bucket == ReviewBucket.FAILED }
    val untranslatedCount = classifiedEntries.count { it.bucket == ReviewBucket.UNTRANSLATED }
    val needsReviewCount = classifiedEntries.count { it.bucket == ReviewBucket.NEEDS_REVIEW }
    val duplicateCount = entries.count { it.sourceText.trim() in duplicateSources }
    val completionRatio = if (total > 0) successCount.toFloat() / total.toFloat() else 0f
    val successPct = if (total > 0) (successCount * 100) / total else 0
    val untranslatedPct = if (total > 0) (untranslatedCount * 100) / total else 0
    val reviewPct = if (total > 0) (needsReviewCount * 100) / total else 0

    val filteredEntries = remember(classifiedEntries, searchQuery, selectedFile, statusFilter, duplicateSources) {
        val q = searchQuery.trim().lowercase()
        classifiedEntries.filter { item ->
            val e = item.entry
            val fileOk = selectedFile.isEmpty() || e.filePath == selectedFile
            val queryOk = q.isEmpty() ||
                e.sourceText.lowercase().contains(q) ||
                e.translatedText.lowercase().contains(q) ||
                e.filePath.lowercase().contains(q) ||
                (e.keyName?.lowercase()?.contains(q) == true) ||
                (item.qaEval.primaryReason?.lowercase()?.contains(q) == true)
            val isArOnly = e.translatedText.isNotBlank() &&
                ARABIC_CHAR_REGEX.containsMatchIn(e.translatedText) &&
                !LATIN_CHAR_REGEX.containsMatchIn(e.translatedText.replace(Regex("""<[^>]+>|%[\d$]*[sdif]|\{\d+\}"""), ""))
            val isEnOnly = !ARABIC_CHAR_REGEX.containsMatchIn(e.translatedText.ifBlank { e.sourceText }) &&
                LATIN_CHAR_REGEX.containsMatchIn(e.translatedText.ifBlank { e.sourceText })
            val statusOk = when (statusFilter) {
                "SUCCESS" -> item.bucket == ReviewBucket.SUCCESS
                "FAILED" -> item.bucket == ReviewBucket.FAILED
                "UNTRANSLATED" -> item.bucket == ReviewBucket.UNTRANSLATED
                "REVIEW" -> item.bucket == ReviewBucket.NEEDS_REVIEW
                "EN_ONLY" -> isEnOnly
                "AR_ONLY" -> isArOnly
                "DUPLICATES" -> e.sourceText.trim() in duplicateSources
                "APPROVED" -> e.status == TranslationStatus.APPROVED.name
                else -> true
            }
            fileOk && queryOk && statusOk
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 1. Compact Header + Action Controls
        item {
            ElevatedCard(
                modifier = Modifier
                    .widthIn(max = 780.dp)
                    .fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = currentProject.modDisplayName.ifBlank { currentProject.archiveName },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val engineCfg = settings.toEngineConfig()
                            val activeCount = engineCfg.orderedActiveEngines().size
                            Text(
                                text = "${engineCfg.multiEngineMode.labelAr} ($activeCount محركات) · ${settings.sourceLang} ⇢ ${settings.targetLang}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = "${"%.1f".format(liveMetrics.completionPercent)}% ($successCount/$total)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    LinearProgressIndicator(
                        progress = { (liveMetrics.completionPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )

                    if (liveMetrics.estimatedRemainingSeconds > 0L || liveMetrics.inProgressCount > 0 || translationRun.isRunning || translationRun.processedInRun > 0) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("workspace_telemetry_panel")
                        ) {
                            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(translationRun.statusMessage, style = MaterialTheme.typography.labelSmall)
                                val etaText = TranslationProgressCalculator.formatDurationAr(
                                    maxOf(translationRun.estimatedRemainingSeconds, liveMetrics.estimatedRemainingSeconds)
                                )
                                val engineName = translationRun.activeEngineName.ifBlank { settings.toEngineConfig().engine.shortName }
                                val modelName = translationRun.activeModelName.ifBlank { settings.toEngineConfig().activeModelDisplayFor(settings.toEngineConfig().engine, false) }
                                val remainingCount = (translationRun.totalQueued - translationRun.processedInRun).coerceAtLeast(0)
                                val liveRatePerMin = maxOf(translationRun.stringsPerMinute, liveMetrics.stringsPerMinute)
                                val liveRatePerSec = if (translationRun.stringsPerSecond > 0.0) {
                                    translationRun.stringsPerSecond
                                } else {
                                    liveRatePerMin / 60.0
                                }
                                val avgMs = if (translationRun.avgMsPerString > 0.0) {
                                    translationRun.avgMsPerString
                                } else if (liveRatePerSec > 0.01) {
                                    1000.0 / liveRatePerSec
                                } else 0.0
                                val workersLabel = if (translationRun.activeWorkersCount > 0) " · ${translationRun.activeWorkersCount} مسارات" else ""

                                Text(
                                    text = "المحرك: $engineName · النموذج: $modelName$workersLabel",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("telemetry_engine_model")
                                )
                                Text(
                                    text = "مترجمة: ${translationRun.succeededInRun} · متبقية: $remainingCount · مراجعة: ${translationRun.needsReviewInRun} · فاشلة: ${translationRun.failedInRun}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("telemetry_counts")
                                )
                                Text(
                                    text = "السرعة: ${"%.1f".format(liveRatePerSec)} نص/ث (${"%.0f".format(liveRatePerMin)}/د) · متوسط النص: ${"%.1f".format(avgMs)} ms",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("telemetry_speed")
                                )
                                Text(
                                    text = "الطلبات الناجحة: ${translationRun.successfulRequests} · الفاشلة: ${translationRun.failedRequests} · المتبقي: ~ $etaText",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("telemetry_requests_eta")
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (!translationRun.isRunning) {
                            Button(
                                onClick = {
                                    val ids = selectedIds.toSet().takeIf { it.isNotEmpty() }
                                    onStartBatchApi(false, ids)
                                },
                                enabled = untranslatedCount > 0 || failedCount > 0 || selectedIds.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .testTag("start_api_translation_button")
                            ) {
                                Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                val engineCfg = settings.toEngineConfig()
                                val activeCount = engineCfg.orderedActiveEngines().size
                                val ctaText = when {
                                    selectedIds.isNotEmpty() -> "المحددة (${selectedIds.size})"
                                    engineCfg.multiEngineMode == MultiEngineMode.SMART_COMPARE && activeCount > 1 ->
                                        "ترجمة ذكية ($activeCount محركات)"
                                    activeCount > 1 -> "ترجمة (${engineCfg.engine.shortName}+)"
                                    else -> "ترجمة عبر ${engineCfg.engine.shortName}"
                                }
                                Text(
                                    text = ctaText,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            Button(
                                onClick = onStopBatchApi,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .testTag("stop_api_translation_button")
                            ) {
                                Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("إيقاف مؤقت", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }

                        OutlinedButton(
                            onClick = { onStartBatchApi(true, null) },
                            enabled = !translationRun.isRunning && (failedCount > 0 || needsReviewCount > 0),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .testTag("retry_failed_button")
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("إعادة الفاشلة", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    // Background WorkManager Row (Runs across screens + app minimize with Notification)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val cpStatus = checkpoint?.status
                        if (cpStatus == TranslationCheckpointStatus.RUNNING) {
                            FilledTonalButton(
                                onClick = onPauseBackground,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f).height(40.dp).testTag("pause_background_button")
                            ) {
                                Icon(Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("إيقاف الخلفية", maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = onCancelBackground,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f).height(40.dp).testTag("cancel_background_button")
                            ) {
                                Text("إلغاء الدفعة", maxLines = 1, softWrap = false)
                            }
                        } else if (cpStatus == TranslationCheckpointStatus.PAUSED || cpStatus == TranslationCheckpointStatus.FAILED) {
                            FilledTonalButton(
                                onClick = onResumeBackground,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f).height(40.dp).testTag("resume_background_button")
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("استئناف من التوقف", maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = onCancelBackground,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f).height(40.dp)
                            ) {
                                Text("إلغاء", maxLines = 1, softWrap = false)
                            }
                        } else {
                            FilledTonalButton(
                                onClick = {
                                    val ids = selectedIds.toSet().takeIf { it.isNotEmpty() }
                                    triggerBackgroundTranslation(false, ids)
                                },
                                enabled = !translationRun.isRunning && (untranslatedCount > 0 || failedCount > 0 || selectedIds.isNotEmpty()),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                modifier = Modifier.fillMaxWidth().height(40.dp).testTag("start_background_translation_button")
                            ) {
                                Icon(Icons.Filled.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("تشغيل بالخلفية مع إشعار ونقطة استئناف", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    // 2. The 4 Compact, Clickable Independent Status Boxes (2x2 Grid)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ReviewStatusBox(
                                title = "تمت الترجمة بنجاح",
                                count = successCount,
                                badgeText = "$successPct%",
                                accentColor = MaterialTheme.colorScheme.primary,
                                icon = Icons.Filled.CheckCircle,
                                selected = statusFilter == "SUCCESS",
                                onClick = { statusFilter = if (statusFilter == "SUCCESS") "ALL" else "SUCCESS" },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("review_box_success")
                            )
                            ReviewStatusBox(
                                title = "فشلت الترجمة",
                                count = failedCount,
                                badgeText = if (failedCount > 0) "إعادة متاحة" else "0%",
                                accentColor = MaterialTheme.colorScheme.error,
                                icon = Icons.Filled.ErrorOutline,
                                selected = statusFilter == "FAILED",
                                onClick = { statusFilter = if (statusFilter == "FAILED") "ALL" else "FAILED" },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("review_box_failed")
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ReviewStatusBox(
                                title = "لم تتم ترجمتها",
                                count = untranslatedCount,
                                badgeText = "$untranslatedPct%",
                                accentColor = MaterialTheme.colorScheme.secondary,
                                icon = Icons.Filled.HourglassEmpty,
                                selected = statusFilter == "UNTRANSLATED",
                                onClick = { statusFilter = if (statusFilter == "UNTRANSLATED") "ALL" else "UNTRANSLATED" },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("review_box_untranslated")
                            )
                            ReviewStatusBox(
                                title = "تحتاج إلى مراجعة",
                                count = needsReviewCount,
                                badgeText = "$reviewPct%",
                                accentColor = MaterialTheme.colorScheme.tertiary,
                                icon = Icons.Filled.Warning,
                                selected = statusFilter == "REVIEW",
                                onClick = { statusFilter = if (statusFilter == "REVIEW") "ALL" else "REVIEW" },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("review_box_needs_review")
                            )
                        }
                    }

                    // Compact Toolbox Chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AssistChip(
                            onClick = { showFindReplaceDialog = true },
                            label = { Text("بحث واستبدال", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.Filled.FindReplace, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("find_replace_button")
                        )
                        AssistChip(
                            onClick = { sideBySideMode = !sideBySideMode },
                            label = { Text(if (sideBySideMode) "عرض مدمج" else "جنباً إلى جنب", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.Filled.ViewColumn, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("toggle_side_by_side_button")
                        )
                        AssistChip(
                            onClick = {
                                if (selectedIds.size >= filteredEntries.size && filteredEntries.isNotEmpty()) {
                                    selectedIds.clear()
                                } else {
                                    selectedIds.clear()
                                    selectedIds.addAll(filteredEntries.map { it.entry.id })
                                }
                            },
                            label = { Text(if (selectedIds.isNotEmpty()) "إلغاء التحديد (${selectedIds.size})" else "تحديد الظاهر", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.Filled.SelectAll, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                        AssistChip(
                            onClick = onUndo,
                            enabled = canUndo,
                            label = { Text("تراجع", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("undo_edit_button")
                        )
                        AssistChip(
                            onClick = onRedo,
                            enabled = canRedo,
                            label = { Text("إعادة", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("redo_edit_button")
                        )
                        AssistChip(
                            onClick = { showBackupBar = !showBackupBar },
                            label = { Text("نسخ / CSV", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.Filled.Backup, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("toggle_backup_exchange_button")
                        )
                        AssistChip(
                            onClick = onClearAll,
                            enabled = (successCount + needsReviewCount) > 0 && !translationRun.isRunning,
                            label = { Text("مسح الكل", maxLines = 1, softWrap = false) },
                            leadingIcon = { Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.testTag("clear_translations_button")
                        )
                    }

                    AnimatedVisibility(visible = showBackupBar) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                AssistChip(
                                    onClick = { csvExportLauncher.launch("PZ_Worksheet.csv") },
                                    label = { Text("تصدير CSV", maxLines = 1, softWrap = false) },
                                    modifier = Modifier.weight(1f)
                                )
                                AssistChip(
                                    onClick = { csvImportLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "*/*")) },
                                    label = { Text("استيراد CSV", maxLines = 1, softWrap = false) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                AssistChip(
                                    onClick = { memExportLauncher.launch("PZ_Translation_Memory.json") },
                                    label = { Text("تصدير الذاكرة", maxLines = 1, softWrap = false) },
                                    modifier = Modifier.weight(1f)
                                )
                                AssistChip(
                                    onClick = { memImportLauncher.launch(arrayOf("application/json", "*/*")) },
                                    label = { Text("استيراد الذاكرة", maxLines = 1, softWrap = false) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                AssistChip(
                                    onClick = { sessionExportLauncher.launch("PZ_Session_Backup.json") },
                                    label = { Text("نسخة جلسة", maxLines = 1, softWrap = false) },
                                    modifier = Modifier.weight(1f)
                                )
                                AssistChip(
                                    onClick = { sessionRestoreLauncher.launch(arrayOf("application/json", "*/*")) },
                                    label = { Text("استعادة جلسة", maxLines = 1, softWrap = false) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Compact Search + File Picker + Secondary Quick Filters
        item {
            Column(
                modifier = Modifier
                    .widthIn(max = 780.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("ابحث بالملف أو النص…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("translation_search_input")
                    )
                    Box {
                        OutlinedButton(
                            onClick = { showFileDropdown = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp)
                        ) {
                            Icon(Icons.Filled.FilterList, contentDescription = "تصفية بالملف", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (selectedFile.isEmpty()) "الملفات (${filePaths.size})" else selectedFile.substringAfterLast('/'),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        DropdownMenu(
                            expanded = showFileDropdown,
                            onDismissRequest = { showFileDropdown = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("كل الملفات (${filePaths.size})") },
                                onClick = {
                                    selectedFile = ""
                                    showFileDropdown = false
                                }
                            )
                            filePaths.forEach { path ->
                                DropdownMenuItem(
                                    text = { Text(path) },
                                    onClick = {
                                        selectedFile = path
                                        showFileDropdown = false
                                    }
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "ALL" to "الكل ($total)",
                        "EN_ONLY" to "إنجليزية فقط",
                        "AR_ONLY" to "عربية فقط",
                        "DUPLICATES" to "مكررة ($duplicateCount)",
                        "APPROVED" to "معتمدة يدوياً"
                    ).forEach { (key, label) ->
                        FilterChip(
                            selected = statusFilter == key,
                            onClick = { statusFilter = key },
                            label = { Text(label, maxLines = 1, softWrap = false) }
                        )
                    }
                }
            }
        }

        if (filteredEntries.isEmpty()) {
            item {
                Card(
                    modifier = Modifier
                        .widthIn(max = 780.dp)
                        .fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Text(
                        text = when {
                            entries.isEmpty() -> "لم يُستخرج أي نص قابل للترجمة من هذا المود."
                            statusFilter == "FAILED" -> "لا توجد نصوص فاشلة حالياً."
                            statusFilter == "REVIEW" -> "ممتاز! لا توجد نصوص تحتاج مراجعة جودة حالياً."
                            statusFilter == "UNTRANSLATED" -> "تمت تغطية جميع النصوص."
                            else -> "لا توجد نصوص مطابقة للتصفية الحالية."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(filteredEntries, key = { it.entry.id }) { classified ->
                val entry = classified.entry
                TranslationEntryCard(
                    entry = entry,
                    bucket = classified.bucket,
                    qaEval = classified.qaEval,
                    isSelected = entry.id in selectedIds,
                    isDuplicateSource = entry.sourceText.trim() in duplicateSources,
                    sideBySideMode = sideBySideMode,
                    onToggleSelect = { checked ->
                        if (checked) {
                            if (entry.id !in selectedIds) selectedIds.add(entry.id)
                        } else {
                            selectedIds.remove(entry.id)
                        }
                    },
                    onUpdateTranslation = { onUpdateTranslation(entry.id, it) },
                    onApprove = { onApprove(entry.id) },
                    onReject = { onReject(entry.id) },
                    onSkip = { onSkip(entry.id) },
                    onRetranslate = { onRetranslateSingle(entry.id) }
                )
            }
        }
    }

    if (showFindReplaceDialog) {
        BatchFindReplaceDialog(
            selectedCount = selectedIds.size,
            onDismiss = { showFindReplaceDialog = false },
            onApply = { find, replace, matchCase, wholeWord, selectedOnly ->
                val targetIds = if (selectedOnly && selectedIds.isNotEmpty()) selectedIds.toSet() else null
                onBatchFindReplace(find, replace, matchCase, wholeWord, targetIds)
                showFindReplaceDialog = false
            }
        )
    }
}

@Composable
private fun ReviewStatusBox(
    title: String,
    count: Int,
    badgeText: String,
    accentColor: Color,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (selected) accentColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    val borderColor = if (selected) accentColor else accentColor.copy(alpha = 0.30f)
    val borderWidth = if (selected) 2.dp else 1.dp

    Surface(
        color = bgColor,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .border(borderWidth, borderColor, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(icon, contentDescription = title, tint = accentColor, modifier = Modifier.size(15.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = accentColor,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleLarge,
                color = accentColor,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun BatchFindReplaceDialog(
    selectedCount: Int,
    onDismiss: () -> Unit,
    onApply: (find: String, replace: String, matchCase: Boolean, wholeWord: Boolean, selectedOnly: Boolean) -> Unit
) {
    var findText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var matchCase by remember { mutableStateOf(false) }
    var wholeWord by remember { mutableStateOf(false) }
    var selectedOnly by remember { mutableStateOf(selectedCount > 0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("بحث واستبدال جماعي في الترجمات") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = findText,
                    onValueChange = { findText = it },
                    label = { Text("النص المطلوب البحث عنه") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("find_replace_query_input")
                )
                OutlinedTextField(
                    value = replaceText,
                    onValueChange = { replaceText = it },
                    label = { Text("الاستبدال بـ") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("find_replace_replacement_input")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("مطابقة حالة الأحرف", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = matchCase, onCheckedChange = { matchCase = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("كلمة كاملة فقط", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = wholeWord, onCheckedChange = { wholeWord = it })
                }
                if (selectedCount > 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("الأسطر المحددة فقط ($selectedCount)", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = selectedOnly, onCheckedChange = { selectedOnly = it })
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onApply(findText, replaceText, matchCase, wholeWord, selectedOnly) },
                enabled = findText.isNotBlank(),
                modifier = Modifier.testTag("apply_find_replace_button")
            ) {
                Text("تنفيذ الاستبدال")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
private fun TranslationEntryCard(
    entry: TranslationEntryEntity,
    bucket: ReviewBucket,
    qaEval: EntryQaEvaluation,
    isSelected: Boolean,
    isDuplicateSource: Boolean,
    sideBySideMode: Boolean,
    onToggleSelect: (Boolean) -> Unit,
    onUpdateTranslation: (String) -> Unit,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onSkip: () -> Unit,
    onRetranslate: () -> Unit
) {
    var localText by remember(entry.id, entry.translatedText) { mutableStateOf(entry.translatedText) }
    val statusEnum = runCatching { TranslationStatus.valueOf(entry.status) }.getOrDefault(TranslationStatus.PENDING)
    val badgeColor = when (bucket) {
        ReviewBucket.SUCCESS -> MaterialTheme.colorScheme.primary
        ReviewBucket.FAILED -> MaterialTheme.colorScheme.error
        ReviewBucket.NEEDS_REVIEW -> MaterialTheme.colorScheme.tertiary
        ReviewBucket.UNTRANSLATED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val badgeText = when (bucket) {
        ReviewBucket.SUCCESS -> if (statusEnum == TranslationStatus.APPROVED) "معتمد" else "تمت بنجاح"
        ReviewBucket.FAILED -> "فشلت الترجمة"
        ReviewBucket.NEEDS_REVIEW -> qaEval.issues.firstOrNull()?.code?.labelAr ?: "تحتاج مراجعة"
        ReviewBucket.UNTRANSLATED -> if (statusEnum == TranslationStatus.SKIPPED) "متجاوز" else "غير مترجم"
    }

    Card(
        modifier = Modifier
            .widthIn(max = 780.dp)
            .fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = isSelected, onCheckedChange = onToggleSelect)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.filePath,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!entry.keyName.isNullOrBlank()) {
                        Text(
                            text = "المفتاح: ${entry.keyName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    val engineBadgeLabel = remember(entry.translatedByEngine) {
                        val raw = entry.translatedByEngine.trim()
                        when {
                            raw.isEmpty() -> ""
                            raw == "MEMORY" -> "الذاكرة"
                            raw == "MANUAL" -> "يدوي"
                            else -> TranslationEngine.entries.find { it.name == raw }?.shortName ?: raw
                        }
                    }
                    if (engineBadgeLabel.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = engineBadgeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (isDuplicateSource) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = "مكرر",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Surface(
                        color = badgeColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.border(1.dp, badgeColor.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (sideBySideMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = entry.sourceText,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = localText,
                        onValueChange = {
                            localText = it
                            onUpdateTranslation(it)
                        },
                        label = { Text("العربية") },
                        minLines = 2,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("entry_input_${entry.id}")
                    )
                }
            } else {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = entry.sourceText,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = localText,
                    onValueChange = {
                        localText = it
                        onUpdateTranslation(it)
                    },
                    label = { Text("الترجمة العربية") },
                    placeholder = { Text("اكتب الترجمة العربية هنا…") },
                    minLines = 1,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("entry_input_${entry.id}")
                )
            }

            val warningOrErrorMsg = when (bucket) {
                ReviewBucket.FAILED -> entry.lastError ?: "تعذر الاتصال بمحرك الترجمة."
                ReviewBucket.NEEDS_REVIEW -> qaEval.primaryReason ?: entry.lastError
                else -> null
            }
            if (!warningOrErrorMsg.isNullOrBlank()) {
                val containerBg = if (bucket == ReviewBucket.FAILED) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer
                val fgColor = if (bucket == ReviewBucket.FAILED) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(containerBg)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = fgColor, modifier = Modifier.size(16.dp))
                    Text(
                        text = warningOrErrorMsg,
                        style = MaterialTheme.typography.labelSmall,
                        color = fgColor
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onApprove, modifier = Modifier.testTag("approve_entry_${entry.id}")) {
                    Icon(Icons.Filled.Check, contentDescription = "قبول الترجمة", tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = onReject, modifier = Modifier.testTag("reject_entry_${entry.id}")) {
                    Icon(Icons.Filled.Close, contentDescription = "رفض الترجمة", tint = MaterialTheme.colorScheme.error)
                }
                IconButton(onClick = onRetranslate, modifier = Modifier.testTag("retranslate_entry_${entry.id}")) {
                    Icon(Icons.Filled.Refresh, contentDescription = "ترجمة / إعادة محاولة", tint = MaterialTheme.colorScheme.secondary)
                }
                IconButton(onClick = onSkip, modifier = Modifier.testTag("skip_entry_${entry.id}")) {
                    Icon(Icons.Filled.SkipNext, contentDescription = "تخطي النص", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun EmptyProjectState(
    message: String,
    modifier: Modifier = Modifier,
    onLoadDemoMod: (() -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        ElevatedCard(
            modifier = Modifier.widthIn(max = 520.dp),
            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Filled.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(40.dp)
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (onLoadDemoMod != null || onOpenImport != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (onLoadDemoMod != null) {
                            Button(
                                onClick = onLoadDemoMod,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("empty_state_load_demo_button")
                            ) {
                                Text("تحميل مود تجريبي", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (onOpenImport != null) {
                            OutlinedButton(
                                onClick = onOpenImport,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("empty_state_import_button")
                            ) {
                                Text("استيراد ZIP / مجلد", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}
