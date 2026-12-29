package suwayomi.tachidesk.server.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.global.impl.GlobalMeta
import suwayomi.tachidesk.global.model.table.GlobalMetaTable
import suwayomi.tachidesk.test.ApplicationTest
import kotlin.test.assertEquals

class WebUIThemeTest : ApplicationTest() {
    @AfterEach
    fun cleanUp() {
        transaction { GlobalMetaTable.deleteAll() }
    }

    private fun install(vararg existing: Pair<String, String>): Map<String, String> {
        cleanUp()
        GlobalMeta.modifyMetas(1, mapOf(*existing))
        WebUITheme.install()
        return GlobalMeta.getMetaMap(1)
    }

    private fun themeIds(meta: Map<String, String>): Set<String> {
        val key = WebUITheme.CUSTOM_THEMES_KEY
        val chunks = List(meta.getValue("${key}_length").toInt()) { meta.getValue("${key}_$it") }
        return Json.parseToJsonElement(chunks.joinToString("")).jsonObject.keys
    }

    @Test
    fun selectsTheThemeAndContinuousReading() {
        val meta = install()

        assertEquals("Modern", meta[WebUITheme.APP_THEME_KEY])
        assertEquals("4", meta[WebUITheme.READING_MODE_KEY])
        assertEquals("dark", meta[WebUITheme.THEME_MODE_KEY])
        assertEquals("0", meta[WebUITheme.PAGE_SCALE_MODE_KEY])
        assertEquals(setOf("Modern"), themeIds(meta))
    }

    @Test
    fun updateOnlySelectsNewSettings() {
        val meta =
            install(
                WebUITheme.INSTALLED_VERSION_KEY to "2",
                WebUITheme.APP_THEME_KEY to "default",
                WebUITheme.READING_MODE_KEY to "0",
            )

        assertEquals("default", meta[WebUITheme.APP_THEME_KEY])
        assertEquals("0", meta[WebUITheme.READING_MODE_KEY])
        assertEquals("0", meta[WebUITheme.PAGE_SCALE_MODE_KEY])
        assertEquals("false", meta[WebUITheme.TAP_ZONE_PREVIEW_KEY])
        assertEquals("false", meta[WebUITheme.READING_MODE_PREVIEW_KEY])
    }

    @Test
    fun keepsExistingThemes() {
        val meta = install(WebUITheme.CUSTOM_THEMES_KEY to """{"Mine":{}}""")

        assertEquals(setOf("Mine", "Modern"), themeIds(meta))
    }

    @Test
    fun keepsThemesThatAreSplitIntoChunks() {
        val key = WebUITheme.CUSTOM_THEMES_KEY
        val meta = install("${key}_length" to "2", "${key}_0" to """{"Mine":{"a":"${"x".repeat(3000)}""", "${key}_1" to "\"}}")

        assertEquals(setOf("Mine", "Modern"), themeIds(meta))
    }

    @Test
    fun doesNotTouchLaterChanges() {
        install()
        GlobalMeta.modifyMetas(1, mapOf(WebUITheme.APP_THEME_KEY to "default", WebUITheme.READING_MODE_KEY to "0"))
        WebUITheme.install()

        val meta = GlobalMeta.getMetaMap(1)
        assertEquals("default", meta[WebUITheme.APP_THEME_KEY])
        assertEquals("0", meta[WebUITheme.READING_MODE_KEY])
    }
}
