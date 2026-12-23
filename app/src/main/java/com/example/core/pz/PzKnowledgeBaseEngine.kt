package com.example.core.pz

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

enum class PzVersionScope(val labelAr: String) {
    B41("Build 41"),
    B42("Build 42"),
    BOTH("Build 41 & 42")
}

enum class PzKnowledgeCategory(val labelAr: String) {
    MOD_STRUCTURE("بنية المود والمجلدات"),
    TRANSLATION_SYSTEM("نظام الترجمة والملفات"),
    LUA_API_EVENTS("Lua API والأحداث"),
    KAHLUA_RUNTIME("بيئة Kahlua والتكامل"),
    SCRIPTS_RECIPES("ملفات Scripts والوصفات"),
    SANDBOX_UI("Sandbox وواجهات المستخدم"),
    CHARACTERS_NPC_DIALOGUE("الشخصيات والـ NPC والحوارات"),
    MAPS_VEHICLES("الخرائط والمركبات"),
    B41_TO_B42_DIFF("فروقات B41 وB42"),
    CANONICAL_TERMINOLOGY("المصطلحات والأماكن المعتمدة")
}

data class PzKnowledgeEntry(
    val id: String,
    val titleAr: String,
    val titleEn: String,
    val versionScope: PzVersionScope,
    val category: PzKnowledgeCategory,
    val summaryAr: String,
    val technicalDetail: String,
    val keywords: List<String>,
    val sourceName: String,
    val lastUpdatedDate: String,
    val authoritativeWeight: Double = 0.95,
    val deprecatedInB42: Boolean = false,
    val replacementHintB42: String? = null
)

data class PzApiDiffRecord(
    val id: String,
    val symbolOrPattern: String,
    val b41Behavior: String,
    val b42Behavior: String,
    val impactLevel: String, // HIGH, MEDIUM, LOW
    val migrationNoteAr: String,
    val sourceName: String,
    val lastUpdatedDate: String
)

data class PzKnowledgeUpdateSummary(
    val addedCount: Int,
    val updatedCount: Int,
    val preservedLegacyCount: Int,
    val deprecatedInB42Count: Int,
    val summaryAr: String
)

/**
 * PROJECT ZOMBOID AI KNOWLEDGE ENGINE
 * Authoritative, version-scoped (B41 / B42 / BOTH) and source-cited knowledge repository.
 * Designed for incremental updates and low-footprint on-demand indexing.
 */
object PzKnowledgeBaseEngine {

    private val entriesStore = CopyOnWriteArrayList<PzKnowledgeEntry>(initialAuthoritativeEntries())
    private val diffsStore = CopyOnWriteArrayList<PzApiDiffRecord>(initialB41VsB42Diffs())
    private val customEntriesById = ConcurrentHashMap<String, PzKnowledgeEntry>()

    fun allEntries(): List<PzKnowledgeEntry> = entriesStore.toList()

    fun allApiDiffs(): List<PzApiDiffRecord> = diffsStore.toList()

    fun entriesForVersion(version: PzVersionScope): List<PzKnowledgeEntry> =
        entriesStore.filter { it.versionScope == PzVersionScope.BOTH || it.versionScope == version }

    fun mergeKnowledgeUpdates(
        incoming: List<PzKnowledgeEntry>,
        preserveLegacyB41: Boolean = true
    ): PzKnowledgeUpdateSummary {
        var added = 0
        var updated = 0
        var preservedLegacy = 0

        for (item in incoming) {
            val idx = entriesStore.indexOfFirst { it.id == item.id }
            if (idx >= 0) {
                val existing = entriesStore[idx]
                if (preserveLegacyB41 && existing.versionScope == PzVersionScope.B41 && item.versionScope == PzVersionScope.B42) {
                    val legacyCopy = existing.copy(
                        id = "${existing.id}_legacy_b41",
                        deprecatedInB42 = true,
                        replacementHintB42 = item.titleEn
                    )
                    if (entriesStore.none { it.id == legacyCopy.id }) {
                        entriesStore.add(legacyCopy)
                        preservedLegacy++
                    }
                }
                entriesStore[idx] = item
                customEntriesById[item.id] = item
                updated++
            } else {
                entriesStore.add(item)
                customEntriesById[item.id] = item
                added++
            }
        }
        val deprecatedCount = entriesStore.count { it.deprecatedInB42 }
        return PzKnowledgeUpdateSummary(
            addedCount = added,
            updatedCount = updated,
            preservedLegacyCount = preservedLegacy,
            deprecatedInB42Count = deprecatedCount,
            summaryAr = "تحديث قاعدة معرفة PZ: أُضيف $added، حُدّث $updated، حُفظ $preservedLegacy مرجع B41 قديم ($deprecatedCount متقادم في B42)."
        )
    }

    fun diffKnownSymbols(codeOrPath: String): List<PzApiDiffRecord> {
        val lower = codeOrPath.lowercase(Locale.ROOT)
        return diffsStore.filter { diff ->
            lower.contains(diff.symbolOrPattern.lowercase(Locale.ROOT)) ||
                diff.symbolOrPattern.split(' ', '/', '|')
                    .any { tok -> tok.length >= 4 && lower.contains(tok.lowercase(Locale.ROOT)) }
        }
    }

    private fun initialAuthoritativeEntries(): List<PzKnowledgeEntry> = listOf(
        PzKnowledgeEntry(
            id = "pz_struct_b41_layout",
            titleAr = "بنية مجلدات مود Project Zomboid Build 41",
            titleEn = "B41 Standard Mod Directory Layout",
            versionScope = PzVersionScope.B41,
            category = PzKnowledgeCategory.MOD_STRUCTURE,
            summaryAr = "في B41 توضع ملفات المود مباشرة تحت جذر المود: mod.info و poster.png و media/lua/(client|server|shared)/ و media/lua/shared/Translate/ و media/scripts/.",
            technicalDetail = "mod.info at root; Lua entrypoints in media/lua/client, media/lua/server, media/lua/shared; translations in media/lua/shared/Translate/<CODE>/<Category>_<CODE>.txt",
            keywords = listOf("mod.info", "b41", "media", "lua", "translate", "scripts", "client", "server", "shared"),
            sourceName = "The Indie Stone Modding Docs / PZwiki",
            lastUpdatedDate = "2026-10-15"
        ),
        PzKnowledgeEntry(
            id = "pz_struct_b42_layout",
            titleAr = "بنية مجلدات Build 42 الهجينة والمفصولة",
            titleEn = "B42 Mod Layout (42/ & common/)",
            versionScope = PzVersionScope.B42,
            category = PzKnowledgeCategory.MOD_STRUCTURE,
            summaryAr = "يدعم B42 مجلدي 42/ (أو 42.0/) و common/ إلى جانب الجذر، ويستخدم versionMin=42.0 أو versionMax في mod.info. وضع ملفات B41 مباشرة دون التحقق في مجلد 42/ قد يتسبب في فشل التحميل.",
            technicalDetail = "B42 prioritizes 42/media/... or 42.0/media/... over root, merges shared assets from common/media/..., and adds Print_Media, Entity, Fluid, CraftRecipe translation categories.",
            keywords = listOf("b42", "42/", "42.0/", "common/", "versionMin", "versionMax", "mod.info", "craftrecipe", "entity", "fluid"),
            sourceName = "The Indie Stone B42 Patch Notes / PZwiki",
            lastUpdatedDate = "2026-11-20"
        ),
        PzKnowledgeEntry(
            id = "pz_translate_ar_vs_arb",
            titleAr = "نظام ملفات الترجمة الرسمية AR مقابل ARB ومحدد الترميز language.txt",
            titleEn = "Official Translate/AR vs Custom ARB & language.txt UTF-8",
            versionScope = PzVersionScope.BOTH,
            category = PzKnowledgeCategory.TRANSLATION_SYSTEM,
            summaryAr = "المعيار الرسمي في Project Zomboid هو المجلد Translate/AR/ ولاحقة *_AR.txt مع ملف language.txt يحتوي (text = Arabic و charset = UTF-8). أما ARB فهو مخصص فقط لأدوات تعديل خطوط مخصصة ويجب التحقق من دعمه قبل التصدير.",
            technicalDetail = "Required file names: UI_AR.txt, IG_UI_AR.txt, Tooltip_AR.txt, ItemName_AR.txt, Recipes_AR.txt, Sandbox_AR.txt, ContextMenu_AR.txt, Moodles_AR.txt, Moveables_AR.txt, Farming_AR.txt, DynamicRadio_AR.txt, Recorded_Media_AR.txt, Stash_AR.txt, SurvivalGuide_AR.txt, MakeUp_AR.txt; B42 adds Entity_AR.txt, Fluid_AR.txt, CraftRecipe_AR.txt, Print_Media_AR.txt.",
            keywords = listOf("translate", "language.txt", "utf-8", "charset", "ar", "arb", "ui_en", "ig_ui", "tooltip", "itemname", "sandbox", "contextmenu"),
            sourceName = "Vanilla PZ B41/B42 Translate Specs / PZwiki",
            lastUpdatedDate = "2026-11-28"
        ),
        PzKnowledgeEntry(
            id = "pz_kahlua_gettext",
            titleAr = "استدعاءات الترجمة في بيئة Kahlua: getText و getTextOrNull",
            titleEn = "Kahlua Localization API: getText & getTextOrNull & Placeholders",
            versionScope = PzVersionScope.BOTH,
            category = PzKnowledgeCategory.KAHLUA_RUNTIME,
            summaryAr = "تعمل ملفات Lua في Project Zomboid فوق آلة Kahlua (توافق Lua 5.1). تُقرأ النصوص عبر getText(\"Key\", arg1, arg2) وتستبدل العناصر %1 و %2 أو %1\$s أثناء التشغيل — حذف أو تغيير %1 يسبب انهيار واجهة المستخدم أو نصاً مشوهاً.",
            technicalDetail = "Kahlua 5.1 VM bridges Java classes (Translator.getText). Format placeholders: %1, %2, %1\$s, %d, <LINE>, <RGB:r,g,b>, <SPACE>, <INDENT:n>. Never translate Lua table keys or getText string IDs.",
            keywords = listOf("kahlua", "gettext", "gettextornull", "translator", "%1", "%s", "<line>", "<rgb:", "lua", "5.1"),
            sourceName = "PZ Lua API / Kahlua VM Reference",
            lastUpdatedDate = "2026-10-30"
        ),
        PzKnowledgeEntry(
            id = "pz_lua_events_hooks",
            titleAr = "أحداث Project Zomboid الأساسية وربط السكربتات Client/Server/Shared",
            titleEn = "PZ Events Lifecycle & Client/Server/Shared Execution Scope",
            versionScope = PzVersionScope.BOTH,
            category = PzKnowledgeCategory.LUA_API_EVENTS,
            summaryAr = "تُشغَّل ملفات client للواجهات والقوائم (ISPanel/ISCollapsableWindow/OnFillWorldObjectContextMenu)، وملفات server للمنطق والعالم (OnGameStart/OnInitGlobalModData/OnClientCommand)، وshared للتعريفات المشتركة. الخلط بين دوال العميل والخادم يسبب أخطاء nil في الطور الجماعي MP.",
            technicalDetail = "Core Events: OnGameBoot, OnGameStart, OnCreatePlayer, OnPlayerUpdate, OnFillWorldObjectContextMenu, OnFillInventoryObjectContextMenu, EveryOneMinute, EveryTenMinutes, OnInitGlobalModData, OnClientCommand, OnServerCommand, OnKeyPressed.",
            keywords = listOf("events.", ".add(", "onfillworldobjectcontextmenu", "ongamestart", "oncreateplayer", "oninitglobalmoddata", "client", "server", "shared", "multiplayer"),
            sourceName = "PZwiki Lua Event Reference / The Indie Stone",
            lastUpdatedDate = "2026-11-12"
        ),
        PzKnowledgeEntry(
            id = "pz_lua_java_integration",
            titleAr = "التكامل بين Java وLua في Project Zomboid",
            titleEn = "Java-Lua Integration & Sandboxed Globals",
            versionScope = PzVersionScope.BOTH,
            category = PzKnowledgeCategory.KAHLUA_RUNTIME,
            summaryAr = "تُعرَّف كائنات اللعبة مثل IsoPlayer وInventoryItem وSandboxVars عبر الجسر Java-Kahlua، واستدعاء توابع مثل player:getInventory() يعتمد على طريقة (: method call) وليس (.) لدوال الكائنات.",
            technicalDetail = "Java methods exposed via Kahlua use colon syntax obj:method() (passes self) vs module/static functions using dot syntax getPlayer(), instanceof(obj, \"IsoZombie\"), luautils.split(...).",
            keywords = listOf("isoplayer", "inventoryitem", "isozombie", "instanceof", "getplayer", "getinventory", "luautils", "java"),
            sourceName = "PZ Java-Lua API Documentation",
            lastUpdatedDate = "2026-10-18"
        ),
        PzKnowledgeEntry(
            id = "pz_scripts_recipes_b41_vs_b42",
            titleAr = "ملفات Scripts: صيغة recipe في B41 مقابل craftRecipe و entity في B42",
            titleEn = "Media/Scripts: B41 recipe blocks vs B42 craftRecipe & entity components",
            versionScope = PzVersionScope.B42,
            category = PzKnowledgeCategory.SCRIPTS_RECIPES,
            summaryAr = "في B41 تُعرّف الوصفات بكتل (recipe Name { ... }) وتُعرب في Recipes_AR.txt. في B42 استُبدلت غالبية وصفات التصنيع بـ (craftRecipe Name { inputs { ... } outputs { ... } }) ونظام Entity/Fluid، ولها ملفات CraftRecipe_AR.txt و Entity_AR.txt و Fluid_AR.txt.",
            technicalDetail = "B41 scripts: module Base { item X { DisplayName = ... }, recipe Craft X { ... } }. B42 adds craftRecipe, entity definitions with CraftBench/FluidContainer components, and ScriptTools tags.",
            keywords = listOf("recipe", "craftrecipe", "entity", "fluid", "module base", "displayname", "media/scripts", "b42"),
            sourceName = "The Indie Stone B42 Crafting & Entity System",
            lastUpdatedDate = "2026-11-25"
        ),
        PzKnowledgeEntry(
            id = "pz_sandbox_and_ui",
            titleAr = "إعدادات Sandbox_AR.txt وعناصر واجهة ISUIElement",
            titleEn = "Sandbox Options Naming Convention & ISUI Controls",
            versionScope = PzVersionScope.BOTH,
            category = PzKnowledgeCategory.SANDBOX_UI,
            summaryAr = "تُربط خيارات sandbox-options.txt تلقائياً بمفاتيح Sandbox_<Key> و Sandbox_<Key>_tooltip داخل Sandbox_AR.txt، وتستخدم واجهات المود فئات ISPanel و ISCollapsableWindow و ISToolTip مع نصوص <RGB:1,1,1>.",
            technicalDetail = "sandbox-options.txt declares option MyMod.DropRate { type = double, default = 1.0 }. PZ auto-looks up Sandbox_MyMod_DropRate and Sandbox_MyMod_DropRate_tooltip. UI uses ISUIElement, ISPanel, ISToolTip.",
            keywords = listOf("sandbox", "sandboxvars", "sandbox-options.txt", "tooltip", "ispanel", "iscollapsablewindow", "istooltip"),
            sourceName = "PZwiki Sandbox Modding Guide",
            lastUpdatedDate = "2026-10-22"
        ),
        PzKnowledgeEntry(
            id = "pz_characters_dialogue_npc",
            titleAr = "ملفات الشخصيات والسمات والـ NPC والحوارات والراديو",
            titleEn = "Traits, Professions, NPCs, DynamicRadio & Recorded_Media",
            versionScope = PzVersionScope.BOTH,
            category = PzKnowledgeCategory.CHARACTERS_NPC_DIALOGUE,
            summaryAr = "ترتبط الحوارات والراديو والأقراص بملفات DynamicRadio_AR.txt و Recorded_Media_AR.txt و Dialogue/Speech، بينما تُعرَّف المهن والسمات في NPCs/Traits/Professions وتنعكس في UI_trait_* و UI_prof_*. توحيد اسم الشخصية عبر هذه الملفات يمنع التضارب.",
            technicalDetail = "Links TraitFactory.addTrait / ProfessionFactory.addProfession with UI_trait_* and UI_prof_*; RecordedMedia.registerCategory / radio lines map GUIDs to Recorded_Media_*.txt; Survivor/NPC names bind speech lines to character profiles.",
            keywords = listOf("trait", "profession", "npc", "survivor", "dialogue", "recorded_media", "dynamicradio", "radio", "character", "ui_trait", "ui_prof"),
            sourceName = "PZwiki Character & Recorded Media Systems",
            lastUpdatedDate = "2026-11-10"
        ),
        PzKnowledgeEntry(
            id = "pz_maps_vehicles_json_xml",
            titleAr = "الخرائط والمركبات وملفات JSON/XML (ModOptions وRadioData)",
            titleEn = "Maps, Vehicles, Radio XML, and Mod JSON Configurations",
            versionScope = PzVersionScope.BOTH,
            category = PzKnowledgeCategory.MAPS_VEHICLES,
            summaryAr = "مجلدات media/maps/<Map>/ تحتوي map.info و spawnregions.lua و objects.lua، والمركبات في media/scripts/vehicles/ ومفتاح VehicleName_*. بينما تستخدم بعض المودات ملفات JSON/XML لإعدادات RadioData أو القوائم وتُفحص بنيوياً دون كسر المعرفات.",
            technicalDetail = "Maps: media/maps/<Name>/map.info, spawnregions.lua, worldobjects. Vehicles: media/scripts/vehicles/*.txt + ItemName/IG_UI Vehicle entries. Radio/TV scripts may include XML data (media/radio/RadioData.xml).",
            keywords = listOf("map.info", "spawnregions", "vehicles", "radiodata.xml", "json", "xml", "muldraugh", "louisville", "echo creek"),
            sourceName = "PZwiki Mapping & Vehicle Modding Docs",
            lastUpdatedDate = "2026-11-18"
        ),
        PzKnowledgeEntry(
            id = "pz_canonical_terms_knox",
            titleAr = "المصطلحات والأماكن المعتمدة داخل عالم Project Zomboid",
            titleEn = "Canonical Knox Country Locations, Moodles, & Lore Terms",
            versionScope = PzVersionScope.BOTH,
            category = PzKnowledgeCategory.CANONICAL_TERMINOLOGY,
            summaryAr = "يجب تثبيت أسماء المدن والمواقع والمصطلحات الأساسية دون تحريف: Knox Country (مقاطعة نوكس)، Muldraugh (مولدرو)، West Point (ويست بوينت)، Rosewood (روزوود)، Riverside (ريفرسايد)، Louisville (لويفيل)، Echo Creek (إيكو كريك)، Brandenburg (براندنبورغ)، Irvington (إيرفينغتون)، Spiffo (سبيفو)، Moodle (مؤشر الحالة)، Knox Event (حادثة نوكس).",
            technicalDetail = "Preserve proper nouns in canonical Arabic transliteration/translation: Knox Country=مقاطعة نوكس, Spiffo=سبيفو, Muldraugh=مولدرو, Louisville=لويفيل, Echo Creek=إيكو كريك, Moodle=مؤشر الحالة, Sandbox=وضع الصندوق الحر, Bandage=ضمادة, Crowbar=عتلة.",
            keywords = listOf("knox", "muldraugh", "west point", "rosewood", "riverside", "louisville", "echo creek", "brandenburg", "irvington", "spiffo", "moodle", "bandage", "crowbar"),
            sourceName = "Project Zomboid Vanilla Lore & Community Glossary",
            lastUpdatedDate = "2026-11-29"
        )
    )

    private fun initialB41VsB42Diffs(): List<PzApiDiffRecord> = listOf(
        PzApiDiffRecord(
            id = "diff_folder_root",
            symbolOrPattern = "42/media|common/media",
            b41Behavior = "توضع جميع الملفات تحت media/ في جذر المود مباشرة.",
            b42Behavior = "يعتمد B42 على 42/media/ للملفات الخاصة بـ B42 و common/media/ للمشتركة.",
            impactLevel = "HIGH",
            migrationNoteAr = "لا تطبق قواعد مسارات B41 داخل مجلد 42/ ولا تحذف مجلدات B41 إذا كان المود هجيناً.",
            sourceName = "The Indie Stone B42 Modding Migration Guide",
            lastUpdatedDate = "2026-11-20"
        ),
        PzApiDiffRecord(
            id = "diff_recipe_syntax",
            symbolOrPattern = "craftRecipe|recipe",
            b41Behavior = "يستخدم كتلة recipe التقليدية في media/scripts/ و Recipes_AR.txt.",
            b42Behavior = "أضاف نظام craftRecipe و Entity/Component وملفات CraftRecipe_AR.txt و Entity_AR.txt و Fluid_AR.txt.",
            impactLevel = "HIGH",
            migrationNoteAr = "يجب إبقاء تعريفات recipe عند دعم B41 وعدم تحويلها عشوائياً إلى craftRecipe إلا في مجلد 42/.",
            sourceName = "The Indie Stone B42 Scripting Specs",
            lastUpdatedDate = "2026-11-25"
        ),
        PzApiDiffRecord(
            id = "diff_mod_info_version",
            symbolOrPattern = "versionMin|versionMax",
            b41Behavior = "يكتفي mod.info عادة بـ name و id و description و poster.",
            b42Behavior = "يستخدم B42 حقول versionMin=42.0 أو versionMax لاختيار التوافق الآلي.",
            impactLevel = "MEDIUM",
            migrationNoteAr = "الحفاظ على كافة حقول mod.info التقنية وترجمة name و description بأمان فقط.",
            sourceName = "PZwiki mod.info Specification",
            lastUpdatedDate = "2026-11-20"
        ),
        PzApiDiffRecord(
            id = "diff_ui_print_media",
            symbolOrPattern = "Print_Media|Entity_|Fluid_",
            b41Behavior = "غير موجودة في B41.",
            b42Behavior = "ملفات ترجمة جديدة في B42 للصحف والمجلات والكيانات والسوائل.",
            impactLevel = "MEDIUM",
            migrationNoteAr = "يجب استخراج وترجمة هذه الملفات في Translate/AR/ عند رصد B42 وعدم تجاهلها.",
            sourceName = "Vanilla PZ B42 Translate Directory",
            lastUpdatedDate = "2026-11-28"
        )
    )
}
