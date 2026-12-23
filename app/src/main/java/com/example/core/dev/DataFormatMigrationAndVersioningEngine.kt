package com.example.core.dev

import com.example.core.parsers.JsonModParser
import com.example.core.parsers.XmlModParser
import com.example.data.local.FileEditHistoryDao
import com.example.data.local.FileEditHistoryEntity
import com.example.data.local.ProjectSnapshotDao
import com.example.data.local.ProjectSnapshotEntity
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import javax.xml.parsers.DocumentBuilderFactory

enum class StructuredDataFormat(val ext: String, val labelAr: String) {
    JSON("json", "JSON"),
    XML("xml", "XML"),
    CSV("csv", "CSV"),
    YAML("yaml", "YAML"),
    PROPERTIES("properties", "Properties"),
    INI("ini", "INI")
}

data class FormatMigrationResult(
    val sourceFormat: StructuredDataFormat,
    val targetFormat: StructuredDataFormat,
    val convertedContent: String,
    val recordCount: Int,
    val potentialLossWarningsAr: List<String>,
    val validationPassed: Boolean,
    val blockedForGameCompatibility: Boolean,
    val blockReasonAr: String?,
    val summaryAr: String
)

data class SnapshotComparisonReport(
    val olderLabel: String,
    val newerLabel: String,
    val addedFiles: List<String>,
    val removedFiles: List<String>,
    val modifiedFiles: List<String>,
    val summaryAr: String
)

/**
 * Data Format Migration Engine (JSON/XML/CSV/YAML/Properties/INI) +
 * Local Project Versioning Engine (offline snapshots, tags, diffs, restore).
 */
object DataFormatMigrationAndVersioningEngine {

    fun migrateDataFormat(
        sourceContent: String,
        sourceFormat: StructuredDataFormat,
        targetFormat: StructuredDataFormat,
        targetFilePathHint: String = "",
        allowForceConversion: Boolean = false
    ): FormatMigrationResult {
        val lowerPath = targetFilePathHint.lowercase()
        // Game compatibility safeguard: Project Zomboid requires INI for sandbox/mod.info and lua-table TXT for Translate
        if (!allowForceConversion && lowerPath.endsWith("mod.info") && targetFormat != StructuredDataFormat.INI) {
            return FormatMigrationResult(
                sourceFormat = sourceFormat,
                targetFormat = targetFormat,
                convertedContent = "",
                recordCount = 0,
                potentialLossWarningsAr = listOf("ملف mod.info يجب أن يبقى بصيغة INI= حتى تتعرف عليه اللعبة."),
                validationPassed = false,
                blockedForGameCompatibility = true,
                blockReasonAr = "مرفوض تلقائياً: تغيير صيغة mod.info من INI يكسر تحميل المود داخل اللعبة.",
                summaryAr = "رُفض التحويل التلقائي لحماية توافق اللعبة."
            )
        }

        val warnings = mutableListOf<String>()
        if (sourceContent.lines().any { l ->
                val t = l.trim()
                t.startsWith("#") || t.startsWith(";") || t.startsWith("<!--") || t.startsWith("//")
            } && targetFormat == StructuredDataFormat.JSON
        ) {
            warnings.add("صيغة JSON لا تدعم التعليقات؛ ستُفقد سطور التعليقات الأصلية أثناء التحويل.")
        }

        val orderedRecords = parseIntoOrderedMap(sourceContent, sourceFormat, warnings)
        if (orderedRecords.isEmpty()) {
            return FormatMigrationResult(
                sourceFormat = sourceFormat,
                targetFormat = targetFormat,
                convertedContent = "",
                recordCount = 0,
                potentialLossWarningsAr = warnings + "تعذر استخراج أزواج مفتاح/قيمة صالحة من المحتوى المصدري.",
                validationPassed = false,
                blockedForGameCompatibility = false,
                blockReasonAr = null,
                summaryAr = "فشل التحويل: لم تُرصد بيانات مهيكلة صالحة."
            )
        }

        val output = serializeFromOrderedMap(orderedRecords, targetFormat)
        val valid = validateConvertedOutput(output, targetFormat)
        return FormatMigrationResult(
            sourceFormat = sourceFormat,
            targetFormat = targetFormat,
            convertedContent = output,
            recordCount = orderedRecords.size,
            potentialLossWarningsAr = warnings.distinct(),
            validationPassed = valid,
            blockedForGameCompatibility = false,
            blockReasonAr = null,
            summaryAr = if (valid) {
                "حُوّل ${orderedRecords.size} حقلاً من ${sourceFormat.labelAr} إلى ${targetFormat.labelAr} بنجاح."
            } else {
                "فشل التحقق البنيوي للناتج بعد التحويل إلى ${targetFormat.labelAr}."
            }
        )
    }

    private fun parseIntoOrderedMap(
        raw: String,
        format: StructuredDataFormat,
        warnings: MutableList<String>
    ): LinkedHashMap<String, String> {
        val map = linkedMapOf<String, String>()
        when (format) {
            StructuredDataFormat.JSON -> {
                val trimmed = raw.trim()
                if (trimmed.startsWith("{")) {
                    val obj = JSONObject(trimmed)
                    flattenJson("", obj, map, warnings)
                } else if (trimmed.startsWith("[")) {
                    val arr = JSONArray(trimmed)
                    for (i in 0 until arr.length()) {
                        val el = arr.get(i)
                        if (el is JSONObject) flattenJson("item_$i", el, map, warnings)
                        else map["item_$i"] = el.toString()
                    }
                }
            }
            StructuredDataFormat.XML -> {
                val factory = DocumentBuilderFactory.newInstance().apply {
                    isNamespaceAware = false
                    setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                }
                val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(raw.toByteArray(StandardCharsets.UTF_8)))
                val root = doc.documentElement
                walkXml(root, root.tagName, map, warnings)
            }
            StructuredDataFormat.CSV -> {
                val lines = raw.lines().filter { it.isNotBlank() }
                lines.forEachIndexed { idx, line ->
                    val cols = splitCsvLine(line)
                    if (idx == 0 && cols.size >= 2 && cols[0].equals("key", ignoreCase = true)) {
                        return@forEachIndexed
                    }
                    if (cols.size >= 2) {
                        map[cols[0].trim()] = cols[1]
                    } else if (cols.size == 1) {
                        map["row_$idx"] = cols[0]
                    }
                }
            }
            StructuredDataFormat.YAML -> {
                val stack = mutableListOf<Pair<Int, String>>()
                for (line in raw.lines()) {
                    if (line.isBlank() || line.trim().startsWith("#")) continue
                    val indent = line.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                    val trimmed = line.trim()
                    val colon = trimmed.indexOf(':')
                    if (colon <= 0) continue
                    val key = trimmed.substring(0, colon).trim().trim('"', '\'')
                    val value = trimmed.substring(colon + 1).trim().trim('"', '\'')
                    while (stack.isNotEmpty() && stack.last().first >= indent) {
                        stack.removeAt(stack.lastIndex)
                    }
                    if (value.isEmpty()) {
                        stack.add(indent to key)
                    } else {
                        val fullKey = (stack.map { it.second } + key).joinToString(".")
                        map[fullKey] = value
                    }
                }
            }
            StructuredDataFormat.PROPERTIES, StructuredDataFormat.INI -> {
                var section = ""
                for (line in raw.lines()) {
                    val t = line.trim()
                    if (t.isEmpty() || t.startsWith("#") || t.startsWith(";") || t.startsWith("//")) continue
                    if (format == StructuredDataFormat.INI && t.startsWith("[") && t.endsWith("]")) {
                        section = t.substring(1, t.length - 1).trim()
                        continue
                    }
                    val eq = t.indexOf('=')
                    if (eq <= 0) continue
                    val k = t.substring(0, eq).trim()
                    val v = t.substring(eq + 1).trim()
                    val full = if (section.isNotBlank()) "$section.$k" else k
                    map[full] = v
                }
            }
        }
        return map
    }

    private fun flattenJson(
        prefix: String,
        obj: JSONObject,
        out: LinkedHashMap<String, String>,
        warnings: MutableList<String>
    ) {
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val full = if (prefix.isBlank()) k else "$prefix.$k"
            when (val v = obj.get(k)) {
                is JSONObject -> {
                    if (prefix.isNotBlank()) warnings.add("تم تسطيح بنية JSON متداخلة عند ($full).")
                    flattenJson(full, v, out, warnings)
                }
                is JSONArray -> {
                    warnings.add("حُوّلت مصفوفة JSON عند ($full) إلى عناصر مفهرسة.")
                    for (i in 0 until v.length()) {
                        out["$full[$i]"] = v.get(i).toString()
                    }
                }
                else -> out[full] = v.toString()
            }
        }
    }

    private fun walkXml(
        el: Element,
        prefix: String,
        out: LinkedHashMap<String, String>,
        warnings: MutableList<String>
    ) {
        if (el.hasAttributes()) {
            val attrs = el.attributes
            for (i in 0 until attrs.length) {
                val a = attrs.item(i)
                out["$prefix.@${a.nodeName}"] = a.nodeValue.orEmpty()
            }
            if (attrs.length > 0) {
                warnings.add("تحتوي عناصر XML على سمات (Attributes)؛ صُدّرت بصيغة @attribute.")
            }
        }
        val children = el.childNodes
        var hasElementChild = false
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element) {
                hasElementChild = true
                walkXml(node, "$prefix.${node.tagName}", out, warnings)
            }
        }
        if (!hasElementChild) {
            val txt = el.textContent.orEmpty().trim()
            if (txt.isNotEmpty()) out[prefix] = txt
        }
    }

    private fun splitCsvLine(line: String): List<String> {
        val res = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                    cur.append('"')
                    i++
                } else {
                    inQuotes = !inQuotes
                }
            } else if (ch == ',' && !inQuotes) {
                res.add(cur.toString())
                cur.setLength(0)
            } else {
                cur.append(ch)
            }
            i++
        }
        res.add(cur.toString())
        return res
    }

    private fun serializeFromOrderedMap(
        map: LinkedHashMap<String, String>,
        format: StructuredDataFormat
    ): String = when (format) {
        StructuredDataFormat.JSON -> {
            val root = JSONObject()
            for ((k, v) in map) root.put(k, v)
            root.toString(2)
        }
        StructuredDataFormat.XML -> buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("<entries>")
            for ((k, v) in map) {
                val safeKey = k.replace(Regex("""[^A-Za-z0-9_.-]"""), "_")
                val escapedVal = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                appendLine("""  <entry key="$safeKey">$escapedVal</entry>""")
            }
            appendLine("</entries>")
        }.trimEnd()
        StructuredDataFormat.CSV -> buildString {
            appendLine("key,value")
            for ((k, v) in map) {
                val ek = "\"" + k.replace("\"", "\"\"") + "\""
                val ev = "\"" + v.replace("\"", "\"\"") + "\""
                appendLine("$ek,$ev")
            }
        }.trimEnd()
        StructuredDataFormat.YAML -> buildString {
            for ((k, v) in map) {
                val escaped = v.replace("\"", "\\\"")
                appendLine("$k: \"$escaped\"")
            }
        }.trimEnd()
        StructuredDataFormat.PROPERTIES -> buildString {
            for ((k, v) in map) {
                appendLine("$k=$v")
            }
        }.trimEnd()
        StructuredDataFormat.INI -> {
            val bySection = linkedMapOf<String, MutableList<Pair<String, String>>>()
            for ((k, v) in map) {
                val dot = k.indexOf('.')
                val sec = if (dot > 0) k.substring(0, dot) else "General"
                val key = if (dot > 0) k.substring(dot + 1) else k
                bySection.getOrPut(sec) { mutableListOf() }.add(key to v)
            }
            buildString {
                for ((sec, pairs) in bySection) {
                    appendLine("[$sec]")
                    for ((k, v) in pairs) appendLine("$k=$v")
                    appendLine()
                }
            }.trimEnd()
        }
    }

    private fun validateConvertedOutput(output: String, format: StructuredDataFormat): Boolean = when (format) {
        StructuredDataFormat.JSON -> JsonModParser.validateSyntax(output).isSuccess
        StructuredDataFormat.XML -> XmlModParser.validateSyntax(output).isSuccess
        StructuredDataFormat.CSV -> output.lines().count { it.isNotBlank() } >= 2
        StructuredDataFormat.YAML -> output.lines().any { it.contains(':') }
        StructuredDataFormat.PROPERTIES, StructuredDataFormat.INI -> output.lines().any { it.contains('=') }
    }

    // ---- Local Project Versioning ----

    suspend fun createLocalSnapshot(
        projectId: String,
        workspaceDir: File,
        versionLabel: String,
        releaseTag: String, // "STABLE" or "EXPERIMENTAL"
        changelogAr: String,
        snapshotDao: ProjectSnapshotDao
    ): ProjectSnapshotEntity {
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }
        val existing = snapshotDao.getSnapshots(projectId)
        val snapNum = existing.size + 1
        val safeLabel = versionLabel.ifBlank { "v1.$snapNum" }
        val snapDir = File(workspaceDir, "snapshots/snap_${System.currentTimeMillis()}_$snapNum").apply { mkdirs() }

        val checksums = JSONObject()
        var fileCount = 0
        var totalBytes = 0L

        if (originalRoot.exists()) {
            originalRoot.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(originalRoot).invariantSeparatorsPath
                val dest = File(snapDir, rel)
                dest.parentFile?.mkdirs()
                f.copyTo(dest, overwrite = true)
                checksums.put(rel, ProjectReconstructionEngine.sha256Hex(f))
                fileCount++
                totalBytes += f.length()
            }
        }

        val entity = ProjectSnapshotEntity(
            projectId = projectId,
            versionLabel = safeLabel,
            releaseTag = if (releaseTag.equals("STABLE", ignoreCase = true)) "STABLE" else "EXPERIMENTAL",
            summaryAr = "لقطة $safeLabel ($fileCount ملفاً، ${totalBytes / 1024} KB)",
            changelogAr = changelogAr.ifBlank { "نقطة حفظ محلية قبل التعديلات" },
            fileChecksumsJson = checksums.toString(),
            snapshotDirPath = snapDir.absolutePath,
            fileCount = fileCount,
            totalBytes = totalBytes
        )
        val newId = snapshotDao.insert(entity)
        return entity.copy(id = newId)
    }

    fun compareSnapshots(
        older: ProjectSnapshotEntity,
        newer: ProjectSnapshotEntity
    ): SnapshotComparisonReport {
        val oldMap = parseChecksumsJson(older.fileChecksumsJson)
        val newMap = parseChecksumsJson(newer.fileChecksumsJson)
        val added = (newMap.keys - oldMap.keys).sorted()
        val removed = (oldMap.keys - newMap.keys).sorted()
        val modified = oldMap.keys.intersect(newMap.keys).filter { oldMap[it] != newMap[it] }.sorted()
        val summary = "مقارنة ${older.versionLabel} ⇢ ${newer.versionLabel}: +${added.size} مضاف، -${removed.size} محذوف، ~${modified.size} معدّل."
        return SnapshotComparisonReport(
            olderLabel = older.versionLabel,
            newerLabel = newer.versionLabel,
            addedFiles = added,
            removedFiles = removed,
            modifiedFiles = modified,
            summaryAr = summary
        )
    }

    suspend fun restoreSnapshot(
        projectId: String,
        workspaceDir: File,
        snapshot: ProjectSnapshotEntity,
        snapshotDao: ProjectSnapshotDao,
        fileEditHistoryDao: FileEditHistoryDao? = null
    ): Boolean {
        val snapDir = File(snapshot.snapshotDirPath)
        if (!snapDir.exists()) return false
        val originalRoot = File(workspaceDir, "original").let { if (it.exists()) it else workspaceDir }

        // Auto safety checkpoint of current state before restoring an older snapshot
        createLocalSnapshot(
            projectId = projectId,
            workspaceDir = workspaceDir,
            versionLabel = "auto-before-restore-${snapshot.versionLabel}",
            releaseTag = "EXPERIMENTAL",
            changelogAr = "نسخة أمان تلقائية قبل استعادة ${snapshot.versionLabel}",
            snapshotDao = snapshotDao
        )

        originalRoot.listFiles()?.forEach { it.deleteRecursively() }
        var restoredCount = 0
        snapDir.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = f.relativeTo(snapDir).invariantSeparatorsPath
            val dest = File(originalRoot, rel)
            dest.parentFile?.mkdirs()
            f.copyTo(dest, overwrite = true)
            restoredCount++
        }

        fileEditHistoryDao?.insert(
            FileEditHistoryEntity(
                projectId = projectId,
                filePath = "*",
                snapshotId = snapshot.id,
                operationSummaryAr = "استعادة الإصدار ${snapshot.versionLabel} ($restoredCount ملفاً)",
                beforeHash = "",
                afterHash = snapshot.versionLabel,
                diffPreview = "Restored from ${snapshot.snapshotDirPath}"
            )
        )
        return true
    }

    private fun parseChecksumsJson(raw: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        runCatching {
            val obj = JSONObject(raw)
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                out[k] = obj.optString(k, "")
            }
        }
        return out
    }
}
