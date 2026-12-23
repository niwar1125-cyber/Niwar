package com.example.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Translate
import androidx.compose.ui.graphics.vector.ImageVector

enum class AppRoute(
    val route: String,
    val titleAr: String,
    val icon: ImageVector,
    val showInBottomBar: Boolean = false,
    val navLabelAr: String = titleAr
) {
    HOME("home", "الرئيسية", Icons.Filled.Home, showInBottomBar = true),
    IMPORT("import", "الاستيراد", Icons.Filled.FolderZip, showInBottomBar = false),
    FILES("files", "الملفات", Icons.Filled.FolderZip, showInBottomBar = true),
    TRANSLATE("translate", "الترجمة", Icons.Filled.Translate, showInBottomBar = true),
    QUALITY_EXPORT("quality_export", "الفحص والتصدير", Icons.Filled.Build, showInBottomBar = true, navLabelAr = "التصدير"),
    DEV_STUDIO("dev_studio", "بيئة التطوير الذكية", Icons.Filled.Terminal, showInBottomBar = false, navLabelAr = "التطوير"),
    PZ_AI_HUB("pz_ai_hub", "القيادة الذاتية ومعرفة PZ", Icons.Filled.Psychology, showInBottomBar = false, navLabelAr = "PZ الذكي"),
    REPORTS("reports", "التقارير", Icons.Filled.Assessment, showInBottomBar = false),
    SETTINGS("settings", "الإعدادات", Icons.Filled.Settings, showInBottomBar = false)
}
