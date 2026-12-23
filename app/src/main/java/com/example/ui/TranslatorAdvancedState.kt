package com.example.ui

import com.example.core.advanced.CrossFileConflictItem
import com.example.core.advanced.DuplicateCluster
import com.example.core.advanced.DynamicStringDiscoveryItem
import com.example.core.advanced.ExternalDependencyReport
import com.example.core.advanced.FormatFingerprintItem
import com.example.core.advanced.FuzzSuiteReport
import com.example.core.advanced.GameRuleProfile
import com.example.core.advanced.GameRuleProfileRegistry
import com.example.core.advanced.IntegrityGuardReport
import com.example.core.advanced.LicenseFindingItem
import com.example.core.advanced.MixedLanguageSegment
import com.example.core.advanced.ModBehaviorAndDependencyReport
import com.example.core.advanced.ModLoadOrderReport
import com.example.core.advanced.ModUpdateIntelligenceReport
import com.example.core.advanced.PreviewSandboxReport
import com.example.core.advanced.ReconstructedSourceContext
import com.example.core.advanced.RegisteredExtensionEntry
import com.example.core.advanced.ReleasePackageVerificationReport
import com.example.core.advanced.ResourceProfileSnapshot
import com.example.core.advanced.RuntimeDiagnosticsReport
import com.example.core.advanced.TerminologyTermCluster
import com.example.core.advanced.ToneAnalysisReport
import com.example.core.advanced.TranslationEvidenceReport

data class AdvancedWorkspaceState(
    val loadOrderReport: ModLoadOrderReport? = null,
    val updateDiffReport: ModUpdateIntelligenceReport? = null,
    val behaviorAndGraph: ModBehaviorAndDependencyReport? = null,
    val dynamicStrings: List<DynamicStringDiscoveryItem> = emptyList(),
    val mixedLanguages: List<MixedLanguageSegment> = emptyList(),
    val crossFileConflicts: List<CrossFileConflictItem> = emptyList(),
    val reconstructedContexts: Map<Long, ReconstructedSourceContext> = emptyMap(),
    val duplicateClusters: List<DuplicateCluster> = emptyList(),
    val toneReport: ToneAnalysisReport? = null,
    val runtimeDiagnostics: RuntimeDiagnosticsReport? = null,
    val evidenceReport: TranslationEvidenceReport? = null,
    val terminologyClusters: List<TerminologyTermCluster> = emptyList(),
    val formatFingerprints: List<FormatFingerprintItem> = emptyList(),
    val externalDeps: ExternalDependencyReport? = null,
    val licenseFindings: List<LicenseFindingItem> = emptyList(),
    val integrityReport: IntegrityGuardReport? = null,
    val previewSandbox: PreviewSandboxReport? = null,
    val resourceProfile: ResourceProfileSnapshot? = null,
    val fuzzReport: FuzzSuiteReport? = null,
    val releaseVerification: ReleasePackageVerificationReport? = null,
    val gameProfiles: List<GameRuleProfile> = GameRuleProfileRegistry.allProfiles(),
    val extensions: List<RegisteredExtensionEntry> = emptyList()
)
