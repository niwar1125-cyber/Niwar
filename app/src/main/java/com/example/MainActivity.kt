package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.core.ai.configureAppCheck
import com.example.data.security.AppMode
import com.example.ui.TranslatorViewModel
import com.example.ui.navigation.AppRoute
import com.example.ui.screens.DeveloperStudioScreen
import com.example.ui.screens.FileAnalysisScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ImportScreen
import com.example.ui.screens.PzAiControlCenterScreen
import com.example.ui.screens.QualityAndExportScreen
import com.example.ui.screens.ReportsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TranslationWorkspaceScreen
import com.example.ui.theme.AIModTranslatorTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        enableEdgeToEdge()
        setContent {
            val sharedVm: TranslatorViewModel = viewModel()
            val settings by sharedVm.settings.collectAsStateWithLifecycle()
            val dir = if (settings.uiLanguage == "en") LayoutDirection.Ltr else LayoutDirection.Rtl
            AIModTranslatorTheme(
                fontScale = settings.uiFontScale,
                layoutDirection = dir
            ) {
                AIModTranslatorApp(viewModel = sharedVm)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AIModTranslatorApp(
    viewModel: TranslatorViewModel = viewModel()
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRouteStr = backStackEntry?.destination?.route ?: AppRoute.HOME.route
    val currentRoute = AppRoute.entries.find { it.route == currentRouteStr } ?: AppRoute.HOME

    val allProjects by viewModel.allProjects.collectAsStateWithLifecycle()
    val allRecentHistory by viewModel.allRecentHistory.collectAsStateWithLifecycle()
    val currentProject by viewModel.currentProject.collectAsStateWithLifecycle()
    val projectFiles by viewModel.projectFiles.collectAsStateWithLifecycle()
    val projectEntries by viewModel.projectEntries.collectAsStateWithLifecycle()
    val projectHistory by viewModel.projectHistory.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val translationRun by viewModel.translationRun.collectAsStateWithLifecycle()
    val qualityReport by viewModel.qualityReport.collectAsStateWithLifecycle()
    val localizationAudit by viewModel.localizationAudit.collectAsStateWithLifecycle()
    val arabicGameAudit by viewModel.arabicGameAudit.collectAsStateWithLifecycle()
    val lastExportReport by viewModel.lastExportReport.collectAsStateWithLifecycle()
    val comprehensiveReport by viewModel.comprehensiveReport.collectAsStateWithLifecycle()
    val languageProfile by viewModel.languageProfile.collectAsStateWithLifecycle()
    val engineTestResult by viewModel.engineTestResult.collectAsStateWithLifecycle()
    val isTestingEngine by viewModel.isTestingEngine.collectAsStateWithLifecycle()
    val perEngineTestResults by viewModel.perEngineTestResults.collectAsStateWithLifecycle()
    val testingEngines by viewModel.testingEngines.collectAsStateWithLifecycle()
    val canUndo by viewModel.canUndo.collectAsStateWithLifecycle()
    val canRedo by viewModel.canRedo.collectAsStateWithLifecycle()
    val banner by viewModel.banner.collectAsStateWithLifecycle()
    val liveMetrics by viewModel.liveMetrics.collectAsStateWithLifecycle()
    val projectCheckpoint by viewModel.projectCheckpoint.collectAsStateWithLifecycle()
    val projectCodePatches by viewModel.projectCodePatches.collectAsStateWithLifecycle()
    val unifiedMissionState by viewModel.unifiedMissionState.collectAsStateWithLifecycle()
    val gameStructure by viewModel.gameStructure.collectAsStateWithLifecycle()
    val codeAnalysis by viewModel.codeAnalysis.collectAsStateWithLifecycle()
    val finalVerification by viewModel.finalVerification.collectAsStateWithLifecycle()
    val browserMode by viewModel.browserMode.collectAsStateWithLifecycle()
    val browserSubDir by viewModel.browserSubDir.collectAsStateWithLifecycle()
    val safCurrentTitle by viewModel.safCurrentTitle.collectAsStateWithLifecycle()
    val browserOnlyLangFiles by viewModel.browserOnlyLangFiles.collectAsStateWithLifecycle()
    val browserNodes by viewModel.browserNodes.collectAsStateWithLifecycle()
    val browserSearchHits by viewModel.browserSearchHits.collectAsStateWithLifecycle()
    val openedFilePath by viewModel.openedFilePath.collectAsStateWithLifecycle()
    val openedFileContent by viewModel.openedFileContent.collectAsStateWithLifecycle()
    val openedFileDiff by viewModel.openedFileDiff.collectAsStateWithLifecycle()
    val pipelineMode by viewModel.pipelineMode.collectAsStateWithLifecycle()
    val isRunningUniversal by viewModel.isRunningUniversal.collectAsStateWithLifecycle()
    val universalReport by viewModel.universalReport.collectAsStateWithLifecycle()
    val stressTestResult by viewModel.stressTestResult.collectAsStateWithLifecycle()
    val advancedState by viewModel.advancedState.collectAsStateWithLifecycle()
    val projectOperations by viewModel.projectOperations.collectAsStateWithLifecycle()
    val projectProvenance by viewModel.projectProvenance.collectAsStateWithLifecycle()
    val projectSnapshots by viewModel.projectSnapshots.collectAsStateWithLifecycle()
    val projectFileEditHistory by viewModel.projectFileEditHistory.collectAsStateWithLifecycle()
    val projectGeneratedTests by viewModel.projectGeneratedTests.collectAsStateWithLifecycle()
    val projectAutonomousTasks by viewModel.projectAutonomousTasks.collectAsStateWithLifecycle()
    val feedbackMemory by viewModel.feedbackMemory.collectAsStateWithLifecycle()
    val moduleHealth by viewModel.moduleHealth.collectAsStateWithLifecycle()
    val moduleErrorLogs by viewModel.moduleErrorLogs.collectAsStateWithLifecycle()
    val devState by viewModel.devState.collectAsStateWithLifecycle()
    val autonomousDashboard by viewModel.autonomousDashboard.collectAsStateWithLifecycle()
    val deviceHealth by viewModel.deviceHealth.collectAsStateWithLifecycle()
    val ragSearchResult by viewModel.ragSearchResult.collectAsStateWithLifecycle()
    val pzKnowledgeEntries by viewModel.pzKnowledgeEntries.collectAsStateWithLifecycle()
    val pzApiDiffs by viewModel.pzApiDiffs.collectAsStateWithLifecycle()
    val lastRagAiAnalysis by viewModel.lastRagAiAnalysis.collectAsStateWithLifecycle()
    val learnedProfile by viewModel.learnedProfile.collectAsStateWithLifecycle()
    val pzIntelReport by viewModel.pzIntelReport.collectAsStateWithLifecycle()
    val pzHubBusyLabel by viewModel.pzHubBusyLabel.collectAsStateWithLifecycle()

    var editorInitialFileFilter by remember { mutableStateOf<String?>(null) }
    var showFontMenu by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(banner) {
        val current = banner
        if (current != null) {
            snackbarHostState.showSnackbar(current.message)
            viewModel.clearBanner()
        }
    }

    fun navigateTopLevel(route: AppRoute) {
        navController.navigate(route.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val activeAppMode = settings.appMode()
    val bottomRoutes = remember(activeAppMode) {
        if (activeAppMode == AppMode.AI_PROJECT_DEVELOPMENT) {
            listOf(AppRoute.HOME, AppRoute.FILES, AppRoute.DEV_STUDIO, AppRoute.REPORTS)
        } else {
            AppRoute.entries.filter { it.showInBottomBar }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 700.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = if (currentRoute == AppRoute.HOME) {
                                if (activeAppMode == AppMode.AI_PROJECT_DEVELOPMENT) "مطور المشاريع الذكي" else "مترجم مودات Zomboid"
                            } else currentRoute.titleAr,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    navigationIcon = {
                        if (currentRoute !in bottomRoutes) {
                            IconButton(
                                onClick = { navController.popBackStack() },
                                modifier = Modifier.testTag("topbar_back_button")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showFontMenu = true },
                            modifier = Modifier.testTag("topbar_font_size_button")
                        ) {
                            Icon(Icons.Filled.TextFields, contentDescription = "حجم الخط")
                        }
                        DropdownMenu(
                            expanded = showFontMenu,
                            onDismissRequest = { showFontMenu = false }
                        ) {
                            listOf(
                                0.88f to "خط صغير (88%)",
                                1.0f to "خط قياسي (100%)",
                                1.15f to "خط متوسط الكبر (115%)",
                                1.30f to "خط كبير (130%)"
                            ).forEach { (scale, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        viewModel.setUiFontScale(scale)
                                        showFontMenu = false
                                    }
                                )
                            }
                        }
                        IconButton(
                            onClick = { navigateTopLevel(AppRoute.IMPORT) },
                            modifier = Modifier.testTag("topbar_import_button")
                        ) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = "استيراد مود")
                        }
                        IconButton(
                            onClick = { navigateTopLevel(AppRoute.PZ_AI_HUB) },
                            modifier = Modifier.testTag("topbar_pz_hub_button")
                        ) {
                            Icon(Icons.Filled.Psychology, contentDescription = "القيادة الذاتية ومعرفة PZ")
                        }
                        IconButton(
                            onClick = { navigateTopLevel(AppRoute.REPORTS) },
                            modifier = Modifier.testTag("topbar_reports_button")
                        ) {
                            Icon(Icons.Filled.Assessment, contentDescription = "التقارير")
                        }
                        IconButton(
                            onClick = { navigateTopLevel(AppRoute.SETTINGS) },
                            modifier = Modifier.testTag("topbar_settings_button")
                        ) {
                            Icon(Icons.Filled.Settings, contentDescription = "الإعدادات")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    )
                )
            },
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar {
                        bottomRoutes.forEach { route ->
                            NavigationBarItem(
                                selected = currentRoute == route,
                                onClick = { navigateTopLevel(route) },
                                icon = { Icon(route.icon, contentDescription = route.titleAr) },
                                label = {
                                    Text(
                                        text = route.navLabelAr,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag("nav_bar_${route.route}")
                            )
                        }
                    }
                }
            },
            snackbarHost = {
                SnackbarHost(snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        containerColor = if (banner?.isError == true) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        contentColor = if (banner?.isError == true) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail {
                        bottomRoutes.forEach { route ->
                            NavigationRailItem(
                                selected = currentRoute == route,
                                onClick = { navigateTopLevel(route) },
                                icon = { Icon(route.icon, contentDescription = route.titleAr) },
                                label = { Text(route.navLabelAr, maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag("nav_rail_${route.route}")
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = AppRoute.HOME.route,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(AppRoute.HOME.route) {
                        HomeScreen(
                            currentProject = currentProject,
                            allProjects = allProjects,
                            currentFiles = projectFiles,
                            currentEntries = projectEntries,
                            recentHistory = allRecentHistory,
                            settings = settings,
                            engineTestResult = engineTestResult,
                            isTestingEngine = isTestingEngine,
                            liveMetrics = liveMetrics,
                            checkpoint = projectCheckpoint,
                            gameStructure = gameStructure,
                            unifiedMissionState = unifiedMissionState,
                            onStartUnifiedMission = { viewModel.startUnifiedAutonomousMission() },
                            onPauseUnifiedMission = { viewModel.pauseUnifiedMission() },
                            onResumeUnifiedMission = { viewModel.resumeUnifiedMission() },
                            onCancelUnifiedMission = { viewModel.cancelUnifiedMission() },
                            onSaveUnifiedZip = { viewModel.writeExportedZipToUri(it) },
                            onSelectQuickTargetConfig = { lang, pzMode ->
                                viewModel.updateQuickTargetLanguage(lang, pzMode)
                            },
                            onTestEngine = { viewModel.testTranslationEngine() },
                            onOpenImport = { navigateTopLevel(AppRoute.IMPORT) },
                            onResumeProject = { viewModel.selectProject(it) },
                            onDeleteProject = { viewModel.deleteProject(it) },
                            onOpenFiles = { navigateTopLevel(AppRoute.FILES) },
                            onOpenTranslate = { navigateTopLevel(AppRoute.TRANSLATE) },
                            onOpenSettings = { navigateTopLevel(AppRoute.SETTINGS) },
                            onOpenReports = { navigateTopLevel(AppRoute.REPORTS) },
                            onOpenQualityExport = { navigateTopLevel(AppRoute.QUALITY_EXPORT) },
                            onPauseBackground = { viewModel.pauseBackgroundTranslation() },
                            onResumeBackground = { viewModel.resumeBackgroundTranslation() },
                            onCancelBackground = { viewModel.cancelBackgroundTranslation() },
                            onSelectAppMode = { mode ->
                                viewModel.setAppMode(mode)
                                if (mode == AppMode.AI_PROJECT_DEVELOPMENT) {
                                    navigateTopLevel(AppRoute.DEV_STUDIO)
                                }
                            },
                            onOpenDevStudio = { navigateTopLevel(AppRoute.DEV_STUDIO) },
                            onOpenPzAiHub = { navigateTopLevel(AppRoute.PZ_AI_HUB) },
                            onLoadDemoMod = { viewModel.importDemoMod() }
                        )
                    }
                    composable(AppRoute.IMPORT.route) {
                        ImportScreen(
                            currentProject = currentProject,
                            importProgress = importProgress,
                            settings = settings,
                            onToggleAutoTranslate = { enabled ->
                                viewModel.saveSettings(settings.copy(autoTranslateOnImport = enabled))
                            },
                            onPickZip = { viewModel.importZipFromUri(it) },
                            onPickFolder = { viewModel.importFolderFromTreeUri(it) },
                            onLoadDemoMod = { viewModel.importDemoMod() },
                            onOpenFilesAnalysis = { navigateTopLevel(AppRoute.FILES) },
                            onOpenTranslate = { navigateTopLevel(AppRoute.TRANSLATE) }
                        )
                    }
                    composable(AppRoute.FILES.route) {
                        FileAnalysisScreen(
                            currentProject = currentProject,
                            files = projectFiles,
                            localizationAudit = localizationAudit,
                            gameStructure = gameStructure,
                            codeAnalysis = codeAnalysis,
                            codePatches = projectCodePatches,
                            browserMode = browserMode,
                            browserSubDir = browserSubDir,
                            safCurrentTitle = safCurrentTitle,
                            browserOnlyLangFiles = browserOnlyLangFiles,
                            browserNodes = browserNodes,
                            browserSearchHits = browserSearchHits,
                            openedFilePath = openedFilePath,
                            openedFileContent = openedFileContent,
                            openedFileDiff = openedFileDiff,
                            onChangeBrowserMode = { viewModel.setBrowserMode(it) },
                            onToggleBrowserOnlyLang = { viewModel.setBrowserOnlyLangFiles(it) },
                            onBrowserNavigateUp = { viewModel.navigateBrowserUp() },
                            onOpenSafTree = { viewModel.openSafFolder(it) },
                            onOpenBrowserNode = { viewModel.openBrowserNodeFile(it) },
                            onSearchBrowserFiles = { viewModel.searchInBrowserFiles(it) },
                            onJumpToBrowserHit = { viewModel.openSearchHit(it) },
                            onCreateBrowserFolder = { viewModel.createBrowserFolder(it) },
                            onCopyOrMoveBrowserFiles = { paths, dest, move -> viewModel.copyOrMoveSelectedFiles(paths, dest, move) },
                            onSaveOpenedBrowserFile = { viewModel.saveOpenedBrowserFile(it) },
                            onRestoreOpenedFileBackup = { viewModel.restoreOpenedFileBackup() },
                            onReplaceOpenedFile = { viewModel.replaceOpenedWorkspaceFile(it) },
                            onCloseOpenedFile = { viewModel.closeOpenedBrowserFile() },
                            onInspectCode = { viewModel.inspectProjectCode() },
                            onApplySingleCodeFix = { viewModel.applySingleCodeFix(it) },
                            onApplyAllSafeCodeFixes = { viewModel.applyAllSafeCodeFixes() },
                            onRevertCodePatch = { viewModel.revertCodePatch(it) },
                            pipelineMode = pipelineMode,
                            isRunningUniversal = isRunningUniversal,
                            universalReport = universalReport,
                            stressTestResult = stressTestResult,
                            onSelectPipelineMode = { viewModel.setPipelineMode(it) },
                            onRunUniversalOrchestrator = { viewModel.runUniversalOrchestrator() },
                            onRunAdaptivePrep = { viewModel.runAdaptiveOfflinePreparation() },
                            onRunStressTest = { viewModel.runStressBenchmark() },
                            onRunLocalizationAudit = { viewModel.runLocalizationAudit() },
                            onJumpToFileInEditor = { path ->
                                editorInitialFileFilter = path
                                navigateTopLevel(AppRoute.TRANSLATE)
                            },
                            advancedState = advancedState,
                            onRunAdvancedModScan = { viewModel.runAdvancedModScan() },
                            onApplySafeConflict = { viewModel.applySafeCrossFileConflict(it) },
                            onCleanTempCache = { viewModel.cleanTempCacheAndProfile() },
                            onLoadDemoMod = { viewModel.importDemoMod() },
                            onOpenImport = { navigateTopLevel(AppRoute.IMPORT) }
                        )
                    }
                    composable(AppRoute.TRANSLATE.route) {
                        TranslationWorkspaceScreen(
                            currentProject = currentProject,
                            entries = projectEntries,
                            translationRun = translationRun,
                            settings = settings,
                            initialFileFilter = editorInitialFileFilter,
                            canUndo = canUndo,
                            canRedo = canRedo,
                            liveMetrics = liveMetrics,
                            checkpoint = projectCheckpoint,
                            onUndo = { viewModel.undoLastEdit() },
                            onRedo = { viewModel.redoLastEdit() },
                            onUpdateTranslation = { id, txt -> viewModel.updateManualTranslation(id, txt) },
                            onApprove = { viewModel.approveEntry(it) },
                            onReject = { viewModel.rejectEntry(it) },
                            onSkip = { viewModel.skipEntry(it) },
                            onRetranslateSingle = { id -> viewModel.retranslateSingleEntry(id) },
                            onStartBatchApi = { retryOnly, selectedIds -> viewModel.startBatchTranslation(retryOnly, selectedIds) },
                            onStopBatchApi = { viewModel.stopTranslation() },
                            onStartBackgroundApi = { retryOnly, selectedIds -> viewModel.startBackgroundTranslation(retryOnly, selectedIds) },
                            onPauseBackground = { viewModel.pauseBackgroundTranslation() },
                            onResumeBackground = { viewModel.resumeBackgroundTranslation() },
                            onCancelBackground = { viewModel.cancelBackgroundTranslation() },
                            onBatchFindReplace = { find, replace, matchCase, wholeWord, targetIds ->
                                viewModel.batchFindAndReplace(find, replace, matchCase, wholeWord, targetIds)
                            },
                            onClearAll = { viewModel.clearAllTranslations() },
                            onExportCsv = { viewModel.exportCsvToUri(it) },
                            onImportCsv = { viewModel.importCsvFromUri(it) },
                            onExportMemory = { viewModel.exportMemoryToUri(it) },
                            onImportMemory = { viewModel.importMemoryFromUri(it) },
                            onExportSessionBackup = { viewModel.exportSessionBackupToUri(it) },
                            onRestoreSessionBackup = { viewModel.restoreSessionBackupFromUri(it) },
                            onLoadDemoMod = { viewModel.importDemoMod() },
                            onOpenImport = { navigateTopLevel(AppRoute.IMPORT) }
                        )
                    }
                    composable(AppRoute.QUALITY_EXPORT.route) {
                        QualityAndExportScreen(
                            currentProject = currentProject,
                            qualityReport = qualityReport,
                            arabicGameAudit = arabicGameAudit,
                            exportReport = lastExportReport,
                            settings = settings,
                            languageProfile = languageProfile,
                            finalVerification = finalVerification,
                            onRunQualityCheck = { viewModel.runQualityInspection() },
                            onRunArabicGameAudit = { viewModel.runArabicGameAudit() },
                            onRunFinalVerification = { viewModel.runFinalVerification() },
                            onBuildExportZip = { allowPartial, createAr, overwriteAr, shapeAr, visualRtl ->
                                viewModel.buildAndSaveProjectZip(allowPartial, createAr, overwriteAr, shapeAr, visualRtl)
                            },
                            onSaveZipToUri = { viewModel.writeExportedZipToUri(it) },
                            onOpenReports = { navigateTopLevel(AppRoute.REPORTS) },
                            advancedState = advancedState,
                            operations = projectOperations,
                            provenance = projectProvenance,
                            onPickUpdatedZip = { viewModel.compareWithUpdatedZipUri(it) },
                            onAnalyzeRuntimeLogText = { viewModel.analyzeRuntimeLogText(it) },
                            onImportRuntimeLogUri = { viewModel.importRuntimeLogUri(it) },
                            onBuildPreviewSandbox = { viewModel.buildPreviewSandbox() },
                            onApplyApprovedTerminology = { c, t -> viewModel.applyApprovedTerminology(c, t) },
                            onRevertSingleOperation = { viewModel.revertSingleOperation(it) },
                            onRunFuzzSuite = { viewModel.runParserFuzzSuite() },
                            onToggleExtension = { id, en -> viewModel.toggleExtension(id, en) },
                            onLoadDemoMod = { viewModel.importDemoMod() },
                            onOpenImport = { navigateTopLevel(AppRoute.IMPORT) }
                        )
                    }
                    composable(AppRoute.REPORTS.route) {
                        ReportsScreen(
                            currentProject = currentProject,
                            report = comprehensiveReport,
                            history = projectHistory,
                            onRefreshReport = { viewModel.refreshComprehensiveReport() },
                            onExportReportJson = { viewModel.exportReportToUri(it, asJson = true) },
                            onExportReportTxt = { viewModel.exportReportToUri(it, asJson = false) },
                            finalVerification = finalVerification,
                            onRunFinalVerification = { viewModel.runFinalVerification() },
                            evidenceReport = advancedState.evidenceReport,
                            onRunEvidenceCheck = { viewModel.runEvidenceCheck() },
                            releaseVerification = advancedState.releaseVerification,
                            onExportReportHtml = { viewModel.exportReportHtmlToUri(it) },
                            onExportReportPdf = { viewModel.exportReportPdfToUri(it) },
                            onLoadDemoMod = { viewModel.importDemoMod() },
                            onOpenImport = { navigateTopLevel(AppRoute.IMPORT) }
                        )
                    }
                    composable(AppRoute.SETTINGS.route) {
                        SettingsScreen(
                            settings = settings,
                            engineTestResult = engineTestResult,
                            isTestingEngine = isTestingEngine,
                            onTestEngine = { candidate -> viewModel.testTranslationEngine(candidate) },
                            onSaveSettings = { updated -> viewModel.saveSettings(updated) },
                            onResetDefaults = { viewModel.resetSettingsToDefault() },
                            perEngineTestResults = perEngineTestResults,
                            testingEngines = testingEngines,
                            onTestSpecificEngine = { engine, candidate ->
                                viewModel.testSpecificEngine(engine, candidate)
                            }
                        )
                    }
                    composable(AppRoute.DEV_STUDIO.route) {
                        DeveloperStudioScreen(
                            currentProject = currentProject,
                            files = projectFiles,
                            snapshots = projectSnapshots,
                            fileEditHistory = projectFileEditHistory,
                            generatedTests = projectGeneratedTests,
                            autonomousTasks = projectAutonomousTasks,
                            feedbackMemory = feedbackMemory,
                            moduleHealth = moduleHealth,
                            moduleErrorLogs = moduleErrorLogs,
                            devState = devState,
                            onReconstructProject = { apply -> viewModel.reconstructProject(apply) },
                            onAnalyzeIntentAndDocs = { viewModel.analyzeIntentAndDocs() },
                            onSearchSymbols = { query -> viewModel.searchSymbols(query) },
                            onProposeCodeEdit = { path, goal, overrideCode ->
                                viewModel.proposeCodeEdit(path, goal, overrideCode)
                            },
                            onApplyCodeEdit = { approved -> viewModel.applyCodeEdit(approved) },
                            onRunAutoTests = { viewModel.runAutoTests() },
                            onAnalyzeRootCause = { trace -> viewModel.analyzeRootCause(trace) },
                            onMigrateFormat = { raw, srcFmt, dstFmt, hint ->
                                viewModel.migrateDataFormat(raw, srcFmt, dstFmt, hint)
                            },
                            onCreateSnapshot = { ver, tag, notes ->
                                viewModel.createProjectSnapshot(ver, tag, notes)
                            },
                            onCompareSnapshots = { older, newer ->
                                viewModel.compareSnapshots(older, newer)
                            },
                            onRestoreSnapshot = { id -> viewModel.restoreProjectSnapshot(id) },
                            onToggleSnapshotTag = { id, tag -> viewModel.updateSnapshotTag(id, tag) },
                            onStartAutonomousPlan = { goal -> viewModel.startAutonomousPlan(goal) },
                            onResumeAutonomousPlan = { planId -> viewModel.resumeAutonomousPlan(planId) },
                            onEvaluateDevice = { viewModel.evaluateDeviceResources() },
                            onRunEightStageAiSample = { src, path, role ->
                                viewModel.runEightStageAiSample(src, path, role)
                            },
                            onRecordFeedback = { src, rejected, corrected, role ->
                                viewModel.recordFeedbackCorrection(src, rejected, corrected, role)
                            },
                            onRunModelBenchmark = { viewModel.runTranslationModelBenchmark() },
                            onLoadDemoMod = { viewModel.importDemoMod() },
                            onOpenImport = { navigateTopLevel(AppRoute.IMPORT) },
                            onRunSelfDiagnostics = { viewModel.runSelfDiagnostics() }
                        )
                    }
                    composable(AppRoute.PZ_AI_HUB.route) {
                        PzAiControlCenterScreen(
                            currentProject = currentProject,
                            dashboard = autonomousDashboard,
                            deviceHealth = deviceHealth,
                            ragResult = ragSearchResult,
                            knowledgeEntries = pzKnowledgeEntries,
                            apiDiffs = pzApiDiffs,
                            lastRagAiAnalysis = lastRagAiAnalysis,
                            learnedProfile = learnedProfile,
                            pzIntelReport = pzIntelReport,
                            onStartAutonomousPipeline = { approve ->
                                viewModel.runAutonomousTenStagePipeline(approve)
                            },
                            onPauseAutonomousPipeline = { viewModel.pauseAutonomousPipeline() },
                            onRefreshDeviceHealth = { viewModel.refreshDeviceHealth() },
                            onRunPzIntelScan = { viewModel.runPzModIntelligenceScan() },
                            onQueryRag = { path, q, ver -> viewModel.queryPzKnowledgeRag(path, q, ver) },
                            onAnalyzeWithGeminiRag = { path, snip, ver ->
                                viewModel.analyzeFileWithGeminiRag(path, snip, ver)
                            },
                            onApplyLearnedSafely = { viewModel.applyLearnedCorrectionsSafely() },
                            onRevertChangeLogBackup = { entry -> viewModel.revertAutonomousChangeLogBackup(entry) },
                            busyLabel = pzHubBusyLabel,
                            onLoadDemoMod = { viewModel.importDemoMod() },
                            onOpenImport = { navigateTopLevel(AppRoute.IMPORT) }
                        )
                    }
                }
            }
        }
    }
}
