package com.example.core.zip

import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object DemoModGenerator {

    fun createDemoModZip(targetFile: File): File {
        targetFile.parentFile?.mkdirs()
        val files = linkedMapOf(
            "mod.info" to """
                name=PZ Survival Toolkit Demo
                id=PZSurvivalToolkitDemo
                description=A helpful survival toolkit mod for Project Zomboid testing
            """.trimIndent() + "\n",
            "media/lua/shared/Translate/EN/IGUI_EN.txt" to """
                IGUI_EN = {
                    IGUI_Demo_Welcome = "Welcome to the demo mod",
                    IGUI_Demo_Inventory = "Inventory",
                    IGUI_Demo_Take = "Take",
                    IGUI_Demo_Close = "Close",
                    IGUI_Demo_Plank = "Wooden Plank",
                    IGUI_Demo_Description = "A sturdy wooden plank with %1${'$'}s durability",
                    IGUI_Demo_Press = "Press E to open {0}",
                }
            """.trimIndent() + "\n",
            "media/lua/shared/Translate/EN/Tooltip_EN.txt" to """
                Tooltip_EN = {
                    Tooltip_Demo_FirstAid = "First Aid Kit",
                    Tooltip_Demo_Health = "Restores Character Health quickly",
                }
            """.trimIndent() + "\n",
            "media/lua/shared/Translate/AR/IGUI_AR.txt" to """
                IGUI_AR = {
                    IGUI_Demo_Inventory = "المخزون",
                }
            """.trimIndent() + "\n",
            "media/lua/client/DemoMessages.lua" to """
                local function showDemo(player)
                    local label = getText("IGUI_Demo_Welcome")
                    player:Say("Hello survivor")
                    local tooltip = "Press E to open"
                    local description = [[
                A multiline description
                for survival equipment]]
                    print("debug-only-string")
                end
            """.trimIndent() + "\n",
            "media/scripts/Items/DemoItems.json" to """
                {
                  "module": "DemoMod",
                  "displayName": "Wooden Plank",
                  "description": "A sturdy wooden plank",
                  "texture": "Item_WoodenPlank"
                }
            """.trimIndent() + "\n",
            "media/ui/DemoPanel.xml" to """
                <panel title="Survivor Information">
                    <label text="Welcome survivor"/>
                    <label id="health_value" text="Health"/>
                </panel>
            """.trimIndent() + "\n",
            "media/config/Demo.cfg" to """
                # Demo settings
                welcome_message = Welcome to our safe house
                max_players = 16
            """.trimIndent() + "\n",
            "media/data/Demo.csv" to """
                id,label,description
                item_plank,Wooden Plank,A sturdy wooden plank
                item_kit,First Aid Kit,A small first aid kit
            """.trimIndent() + "\n"
        )

        ZipOutputStream(targetFile.outputStream().buffered()).use { zos ->
            for ((path, content) in files) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        return targetFile
    }
}
