package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.core.code.CodeAnalysisReport
import com.example.core.code.CodeIssue
import com.example.core.code.CodeIssueSeverity
import com.example.core.files.BrowserNode
import com.example.core.files.BrowserSourceMode
import com.example.core.files.DiffKind
import com.example.core.files.DiffLine
import com.example.core.files.FileTextSearchHit
import com.example.core.qa.FinalModVerificationReport
import com.example.data.local.CodePatchEntity

@Composable
fun FileBrowserTabContent(
    browserMode: BrowserSourceMode,
    subDir: String,
    safCurrentTitle: String,
    onlyLangFiles: Boolean,
    nodes: List<BrowserNode>,
    searchHits: List<FileTextSearchHit>,
    openedFilePath: String?,
    openedFileContent: String,
    openedFileDiff: List<DiffLine>,
    onChangeMode: (BrowserSourceMode) -> Unit,
    onToggleOnlyLang: (Boolean) -> Unit,
    onNavigateUp: () -> Unit,
    onOpenSafTree: (Uri) -> Unit,
    onOpenNode: (BrowserNode) -> Unit,
    onSearchInFiles: (String) -> Unit,
    onJumpToHit: (FileTextSearchHit) -> Unit,
    onCreateFolder: (String) -> Unit,
    onCopyOrMove: (paths: List<String>, destSubDir: String, move: Boolean) -> Unit,
    onSaveOpenedFile: (String) -> Unit,
    onRestoreBackup: () -> Unit,
    onReplaceOpenedFile: (Uri) -> Unit,
    onCloseOpenedFile: () -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var copyOrMoveMode by remember { mutableStateOf<Boolean?>(null) } // false = copy, true = move
    val selectedPaths = remember(browserMode, subDir) { mutableStateListOf<String>() }

    val safTreeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onOpenSafTree(uri)
    }
    val replaceFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onReplaceOpenedFile(uri)
    }

    var editableText by remember(openedFilePath, openedFileContent) { mutableStateOf(openedFileContent) }
    var showDiffMode by remember(openedFilePath) { mutableStateOf(false) }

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
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "مستعرض الملفات الحقيقي (المشروع / ZIP / الهاتف SAF)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BrowserSourceMode.entries.forEach { mode ->
                            FilterChip(
                                selected = browserMode == mode,
                                onClick = { onChangeMode(mode) },
                                label = { Text(mode.labelAr, maxLines = 1, softWrap = false) },
                                modifier = Modifier.testTag("browser_mode_${mode.name}")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Filled.Translate, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.secondary)
                            Text("ملفات اللغة فقط", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = onlyLangFiles, onCheckedChange = onToggleOnlyLang)
                    }

                    if (browserMode == BrowserSourceMode.SAF_FOLDER) {
                        FilledTonalButton(
                            onClick = { safTreeLauncher.launch(null) },
                            modifier = Modifier.fillMaxWidth().testTag("pick_saf_browser_button")
                        ) {
                            Icon(Icons.Filled.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("اختيار مجلد من ذاكرة الهاتف (SAF)", maxLines = 1, softWrap = false)
                        }
                    }

                    // Breadcrumb + Up button
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            IconButton(
                                onClick = onNavigateUp,
                                modifier = Modifier.testTag("browser_up_button")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "المجلد الأعلى")
                            }
                            Text(
                                text = when (browserMode) {
                                    BrowserSourceMode.SAF_FOLDER -> safCurrentTitle
                                    else -> "/${subDir}"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // Search inside all files
                    if (browserMode != BrowserSourceMode.SAF_FOLDER) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("بحث نصي داخل محتوى الملفات…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                singleLine = true,
                                modifier = Modifier.weight(1f).testTag("browser_search_input")
                            )
                            Button(
                                onClick = { onSearchInFiles(searchQuery) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                                modifier = Modifier.testTag("browser_search_button")
                            ) {
                                Text("بحث", maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    // Folder/File Manipulation Toolbar
                    if (browserMode != BrowserSourceMode.ZIP_ARCHIVE) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AssistChip(
                                onClick = { showCreateFolderDialog = true },
                                label = { Text("مجلد جديد", maxLines = 1, softWrap = false) },
                                leadingIcon = { Icon(Icons.Filled.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                modifier = Modifier.testTag("browser_create_folder_button")
                            )
                            if (browserMode == BrowserSourceMode.WORKSPACE) {
                                AssistChip(
                                    onClick = { copyOrMoveMode = false },
                                    enabled = selectedPaths.isNotEmpty(),
                                    label = { Text("نسخ (${selectedPaths.size})", maxLines = 1, softWrap = false) },
                                    leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                                AssistChip(
                                    onClick = { copyOrMoveMode = true },
                                    enabled = selectedPaths.isNotEmpty(),
                                    label = { Text("نقل (${selectedPaths.size})", maxLines = 1, softWrap = false) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Opened File Inspector + Editor + Diff Viewer
        if (openedFilePath != null) {
            item {
                ElevatedCard(
                    modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                    colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = openedFilePath,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = onCloseOpenedFile) {
                                Icon(Icons.Filled.Close, contentDescription = "إغلاق الملف")
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = !showDiffMode,
                                onClick = { showDiffMode = false },
                                label = { Text("تحرير النص", maxLines = 1, softWrap = false) },
                                leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(15.dp)) }
                            )
                            if (browserMode == BrowserSourceMode.WORKSPACE) {
                                FilterChip(
                                    selected = showDiffMode,
                                    onClick = { showDiffMode = true },
                                    label = { Text("الأصل vs المعدل (${openedFileDiff.count { it.kind != DiffKind.EQUAL }})", maxLines = 1, softWrap = false) },
                                    leadingIcon = { Icon(Icons.Filled.Difference, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                )
                                AssistChip(
                                    onClick = onRestoreBackup,
                                    label = { Text("استعادة الأصل", maxLines = 1, softWrap = false) },
                                    leadingIcon = { Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                )
                                AssistChip(
                                    onClick = { replaceFileLauncher.launch(arrayOf("*/*")) },
                                    label = { Text("استبدال الملف", maxLines = 1, softWrap = false) },
                                    leadingIcon = { Icon(Icons.Filled.SwapHoriz, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                )
                            }
                        }

                        if (showDiffMode && browserMode == BrowserSourceMode.WORKSPACE) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 120.dp, max = 320.dp)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .verticalScroll(rememberScrollState())
                                            .horizontalScroll(rememberScrollState())
                                            .padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        if (openedFileDiff.isEmpty()) {
                                            Text("لا توجد فروقات مسجلة عن النسخة الأصلية.", style = MaterialTheme.typography.bodySmall)
                                        } else {
                                            openedFileDiff.take(250).forEach { dl ->
                                                val bg = when (dl.kind) {
                                                    DiffKind.ADDED -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                                    DiffKind.REMOVED -> MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
                                                    DiffKind.EQUAL -> Color.Transparent
                                                }
                                                val prefix = when (dl.kind) {
                                                    DiffKind.ADDED -> "+"
                                                    DiffKind.REMOVED -> "-"
                                                    DiffKind.EQUAL -> " "
                                                }
                                                val ln = dl.newLineNumber ?: dl.oldLineNumber ?: 0
                                                Text(
                                                    text = "$prefix [$ln] ${dl.content}",
                                                    fontFamily = FontFamily.Monospace,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .background(bg)
                                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                OutlinedTextField(
                                    value = editableText,
                                    onValueChange = { if (browserMode != BrowserSourceMode.ZIP_ARCHIVE) editableText = it },
                                    readOnly = browserMode == BrowserSourceMode.ZIP_ARCHIVE,
                                    minLines = 6,
                                    maxLines = 14,
                                    modifier = Modifier.fillMaxWidth().testTag("browser_file_editor_input")
                                )
                            }
                            if (browserMode != BrowserSourceMode.ZIP_ARCHIVE) {
                                Button(
                                    onClick = { onSaveOpenedFile(editableText) },
                                    modifier = Modifier.fillMaxWidth().testTag("browser_save_file_button")
                                ) {
                                    Icon(Icons.Filled.Save, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("حفظ التعديل مع نسخة احتياطية", maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Search Hits
        if (searchHits.isNotEmpty()) {
            item {
                Text(
                    text = "نتائج البحث داخل الملفات (${searchHits.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                )
            }
            items(searchHits.take(40)) { hit ->
                Card(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .clickable { onJumpToHit(hit) },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "${hit.relativePath}:${hit.lineNumber}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = hit.linePreview,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Directory / File Nodes
        if (nodes.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Text(
                        text = if (browserMode == BrowserSourceMode.SAF_FOLDER) {
                            "اختر مجلداً من الهاتف عبر الزر أعلاه لعرض محتوياته."
                        } else {
                            "المجلد فارغ أو لا توجد ملفات مطابقة للتصفية الحالية."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(nodes, key = { "${it.isDirectory}:${it.relativePath}:${it.documentId ?: ""}" }) { node ->
                Card(
                    modifier = Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .clickable { onOpenNode(node) }
                        .testTag("browser_node_${node.name}"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (browserMode == BrowserSourceMode.WORKSPACE) {
                            val checked = node.relativePath in selectedPaths
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    if (isChecked) {
                                        if (!checked) selectedPaths.add(node.relativePath)
                                    } else {
                                        selectedPaths.remove(node.relativePath)
                                    }
                                }
                            )
                        }
                        Icon(
                            imageVector = if (node.isDirectory) Icons.Filled.Folder else Icons.Filled.Description,
                            contentDescription = null,
                            tint = if (node.isDirectory) MaterialTheme.colorScheme.secondary else if (node.isLanguageFile) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = node.name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val meta = buildString {
                                append(if (node.isDirectory) "مجلد" else formatBytes(node.sizeBytes))
                                if (node.isLanguageFile) append(" · ملف لغة")
                                if (node.hasBackup) append(" · نسخة احتياطية متوفرة")
                            }
                            Text(
                                text = meta,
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

    if (showCreateFolderDialog) {
        var folderName by remember { mutableStateOf("AR") }
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text("إنشاء مجلد جديد") },
            text = {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("اسم المجلد") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (folderName.isNotBlank()) onCreateFolder(folderName.trim())
                        showCreateFolderDialog = false
                    }
                ) { Text("إنشاء") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolderDialog = false }) { Text("إلغاء") }
            }
        )
    }

    if (copyOrMoveMode != null) {
        val isMove = copyOrMoveMode == true
        var destDir by remember { mutableStateOf(subDir) }
        AlertDialog(
            onDismissRequest = { copyOrMoveMode = null },
            title = { Text(if (isMove) "نقل الملفات المحددة" else "نسخ الملفات المحددة") },
            text = {
                OutlinedTextField(
                    value = destDir,
                    onValueChange = { destDir = it },
                    label = { Text("المجلد الهدف النسبي (اتركه فارغاً للجذر)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onCopyOrMove(selectedPaths.toList(), destDir, isMove)
                        selectedPaths.clear()
                        copyOrMoveMode = null
                    }
                ) { Text(if (isMove) "نقل" else "نسخ") }
            },
            dismissButton = {
                TextButton(onClick = { copyOrMoveMode = null }) { Text("إلغاء") }
            }
        )
    }
}

@Composable
fun CodeAnalyzerAndRepairTabContent(
    codeAnalysis: CodeAnalysisReport?,
    codePatches: List<CodePatchEntity>,
    onInspectCode: () -> Unit,
    onApplySingleFix: (CodeIssue) -> Unit,
    onApplyAllSafeFixes: () -> Unit,
    onRevertPatch: (Long) -> Unit,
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
                        Icon(Icons.Filled.Code, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("محلل ومصلح أكواد المود الآمن (6 خطوات)", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        text = "يفحص Lua و UTF-8 BOM و language.txt ومفاتيح getText، ويصلح الآمن مع نسخة احتياطية وتحقّق من الدوال والأقواس وإمكانية تراجع فوري.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onInspectCode,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f).testTag("inspect_code_button")
                        ) {
                            Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("فحص الكود", maxLines = 1, softWrap = false)
                        }
                        Button(
                            onClick = onApplyAllSafeFixes,
                            enabled = (codeAnalysis?.autoFixableCount ?: 0) > 0,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f).testTag("apply_all_code_fixes_button")
                        ) {
                            Icon(Icons.Filled.AutoFixHigh, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("إصلاح الآمن (${codeAnalysis?.autoFixableCount ?: 0})", maxLines = 1, softWrap = false)
                        }
                    }

                    if (codeAnalysis != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatPill("Lua", codeAnalysis.luaFilesCount.toString(), Modifier.weight(1f))
                            StatPill("سليمة", codeAnalysis.syntaxValidLuaCount.toString(), Modifier.weight(1f))
                            StatPill("دوال", codeAnalysis.totalFunctionsCount.toString(), Modifier.weight(1f))
                            StatPill("مشاكل", codeAnalysis.issues.size.toString(), Modifier.weight(1f))
                        }
                        Text(codeAnalysis.summaryAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                    }
                }
            }
        }

        if (codeAnalysis != null && codeAnalysis.issues.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Verified, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("ممتاز! لم تُرصد أي مشاكل ترميز أو صياغة أو مفاتيح مفقودة في الكود.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        if (codeAnalysis != null && codeAnalysis.issues.isNotEmpty()) {
            items(codeAnalysis.issues.take(80), key = { it.id }) { issue ->
                val sevColor = when (issue.severity) {
                    CodeIssueSeverity.ERROR -> MaterialTheme.colorScheme.error
                    CodeIssueSeverity.WARNING -> MaterialTheme.colorScheme.tertiary
                    CodeIssueSeverity.INFO -> MaterialTheme.colorScheme.secondary
                }
                Card(
                    modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "[${issue.severity.labelAr}] ${issue.titleAr}",
                                style = MaterialTheme.typography.titleSmall,
                                color = sevColor,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "سطر ${issue.lineNumber}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(issue.filePath, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                        Text(issue.descriptionAr, style = MaterialTheme.typography.bodySmall)
                        if (issue.autoFixable) {
                            FilledTonalButton(
                                onClick = { onApplySingleFix(issue) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("fix_issue_${issue.id}")
                            ) {
                                Icon(Icons.Filled.Build, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("إصلاح آمن مع نسخة احتياطية", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }

        if (codePatches.isNotEmpty()) {
            item {
                Text(
                    text = "سجل التعديلات البرمجية وإمكانية التراجع (${codePatches.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth()
                )
            }
            items(codePatches.take(40), key = { it.id }) { patch ->
                Card(
                    modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = patch.summaryAr,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
                            if (patch.reverted) {
                                Text("تم التراجع", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                            }
                        }
                        Text(
                            text = "${patch.filePath} · النوع: ${patch.issueType}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        if (patch.diffPreview.isNotBlank()) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = patch.diffPreview,
                                        fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(8.dp)
                                    )
                                }
                            }
                        }
                        if (!patch.reverted) {
                            OutlinedButton(
                                onClick = { onRevertPatch(patch.id) },
                                modifier = Modifier.testTag("revert_patch_${patch.id}")
                            ) {
                                Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("تراجع واستعادة النسخة الأصلية", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FinalModVerificationCard(
    report: FinalModVerificationReport?,
    onRunFinalVerification: () -> Unit,
    modifier: Modifier = Modifier
) {
    ElevatedCard(
        modifier = modifier.widthIn(max = 760.dp).fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Verified, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("الفحص النهائي للمود قبل التصدير (9 نقاط)", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                text = "يتحقق من النصوص المنسية، مفاتيح getText، علامات ???، صياغة Lua، language.txt، خلو المسارات وBOM، تعارض AR/ARB، المتغيرات، وسلامة CRC32.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = onRunFinalVerification,
                modifier = Modifier.fillMaxWidth().testTag("run_final_verification_button")
            ) {
                Icon(Icons.Filled.Verified, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("تشغيل الفحص النهائي الشامل الآن", maxLines = 1, softWrap = false)
            }

            if (report != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatPill("اجتاز", "${report.passedCount}/${report.totalChecks}", Modifier.weight(1f))
                    StatPill("تم إصلاحه", report.autoFixedCount.toString(), Modifier.weight(1f))
                    StatPill("متبقية", report.remainingIssuesCount.toString(), Modifier.weight(1f))
                }

                report.checks.forEach { chk ->
                    val tint = when {
                        chk.passed -> MaterialTheme.colorScheme.primary
                        chk.isBlocker -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.tertiary
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, tint.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = when {
                                    chk.passed -> Icons.Filled.CheckCircle
                                    chk.isBlocker -> Icons.Filled.ErrorOutline
                                    else -> Icons.Filled.Warning
                                },
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(chk.titleAr, style = MaterialTheme.typography.titleSmall, color = tint)
                                Text(chk.detailAr, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = report.inGameTestNoteAr,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }
    }
}
