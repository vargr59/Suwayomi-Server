package suwayomi.tachidesk.server.util

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import suwayomi.tachidesk.global.impl.GlobalMeta

/**
 * Restyles the official WebUI without changing it: adds a theme to the custom themes of the WebUI, as if it had been
 * created in its appearance settings, and selects it once, together with the dark mode, continuous vertical reading and pages that fit the width.
 * Everything stays changeable in the WebUI.
 */
object WebUITheme {
    private val logger = KotlinLogging.logger {}

    const val THEME_ID = "Modern"
    const val CUSTOM_THEMES_KEY = "webUI_customThemes"
    const val APP_THEME_KEY = "webUI_appTheme"
    const val READING_MODE_KEY = "webUI_readingMode"
    const val THEME_MODE_KEY = "webUI_themeMode"
    const val PAGE_SCALE_MODE_KEY = "webUI_pageScaleMode"
    const val TAP_ZONE_PREVIEW_KEY = "webUI_shouldShowTapZoneLayoutPreview"
    const val READING_MODE_PREVIEW_KEY = "webUI_shouldShowReadingModePreview"

    /** Version of the theme that was installed last */
    const val INSTALLED_VERSION_KEY = "modernTheme_version"

    /** Increase to install the theme again on existing installations */
    private const val VERSION = 4

    /** "ReadingMode.WEBTOON" of the WebUI: continuous vertical scrolling without gaps */
    private const val CONTINUOUS_READING_MODE = "4"

    /** "ReaderPageScaleMode.WIDTH" of the WebUI: pages that are wider than the screen are not cut off */
    private const val FIT_WIDTH_PAGE_SCALE_MODE = "0"

    /** Settings by the version that selects them, so that an update does not reset the ones of earlier versions */
    private val SELECTIONS =
        mapOf(
            2 to
                mapOf(
                    APP_THEME_KEY to THEME_ID,
                    THEME_MODE_KEY to "dark",
                    READING_MODE_KEY to CONTINUOUS_READING_MODE,
                ),
            3 to mapOf(PAGE_SCALE_MODE_KEY to FIT_WIDTH_PAGE_SCALE_MODE),
            4 to
                mapOf(
                    TAP_ZONE_PREVIEW_KEY to "false",
                    READING_MODE_PREVIEW_KEY to "false",
                ),
        )

    /** The WebUI splits longer values into "<key>_<index>" and "<key>_length" */
    private const val MAX_VALUE_LENGTH = 4000

    private const val DEFAULT_USER_ID = 1

    fun install(userId: Int = DEFAULT_USER_ID) {
        try {
            val meta = GlobalMeta.getMetaMap(userId)
            val installedVersion = meta[INSTALLED_VERSION_KEY]?.toInt() ?: 0
            if (installedVersion >= VERSION) {
                return
            }

            val newMeta = customThemesMeta(meta) + (INSTALLED_VERSION_KEY to VERSION.toString())
            val selection =
                SELECTIONS
                    .filterKeys { it > installedVersion }
                    .values
                    .flatMap { it.toList() }
                    .toMap()

            GlobalMeta.modifyMetas(userId, newMeta + selection)
        } catch (e: Exception) {
            logger.error(e) { "Failed to install the WebUI theme" }
        }
    }

    private fun customThemesMeta(meta: Map<String, String>): Map<String, String> {
        val chunkCount = meta["${CUSTOM_THEMES_KEY}_length"]?.toInt()
        val currentThemes =
            if (chunkCount != null) {
                (0 until chunkCount).joinToString("") { meta.getValue("${CUSTOM_THEMES_KEY}_$it") }
            } else {
                meta[CUSTOM_THEMES_KEY] ?: "{}"
            }

        val theme =
            buildJsonObject {
                put("id", THEME_ID)
                put("isCustom", true)
                put("muiTheme", loadTheme())
            }
        val themes = JsonObject(Json.parseToJsonElement(currentThemes).jsonObject + (THEME_ID to theme)).toString()

        if (chunkCount == null && themes.length <= MAX_VALUE_LENGTH) {
            return mapOf(CUSTOM_THEMES_KEY to themes)
        }

        val chunks = themes.chunked(MAX_VALUE_LENGTH)
        return chunks.withIndex().associate { (index, chunk) -> "${CUSTOM_THEMES_KEY}_$index" to chunk } +
            ("${CUSTOM_THEMES_KEY}_length" to chunks.size.toString())
    }

    private fun loadTheme(): JsonObject =
        WebUITheme::class.java
            .getResource("/webui-theme/modern.json")!!
            .readText()
            .let { Json.parseToJsonElement(it).jsonObject }
}
