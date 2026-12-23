package com.example.ui

import com.example.core.ai.EightStageTranslationTrace
import com.example.core.ai.SelfDiagnosticReport
import com.example.core.ai.TranslationBenchmarkReport
import com.example.core.dev.*

data class DevStudioState(
    val isBusy: Boolean = false,
    val busyLabelAr: String = "",
    val reconstructionReport: ReconstructionReport? = null,
    val developerIntent: DeveloperIntentReport? = null,
    val docQualityReport: DocumentationQualityReport? = null,
    val symbolHits: List<SymbolSearchHit> = emptyList(),
    val proposedCodeEdit: ProposedCodeEdit? = null,
    val lastAppliedCodeEdit: AppliedCodeEditOutcome? = null,
    val formatMigrationResult: FormatMigrationResult? = null,
    val snapshotComparison: SnapshotComparisonReport? = null,
    val autoTestReport: GeneratedTestSuiteReport? = null,
    val rootCauseReport: RootCauseReport? = null,
    val devicePlan: DeviceResourcePlan? = null,
    val eightStageTrace: EightStageTranslationTrace? = null,
    val benchmarkReport: TranslationBenchmarkReport? = null,
    val selfDiagnosticReport: SelfDiagnosticReport? = null
)
