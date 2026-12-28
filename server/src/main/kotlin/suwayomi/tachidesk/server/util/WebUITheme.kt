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
 * created in its appearance settings, and selects it once. Everything stays changeable in the WebUI.
 */
object WebUITheme {
    private val logger = KotlinLogging.logger {}

    const val THEME_ID = "Modern"
    const val CUSTOM_THEMES_KEY = "webUI_customThemes"
    const val APP_THEME_KEY = "webUI_appTheme"
    const val READING_MODE_KEY = "webUI_readingMode"

    /** Version of the theme that was installed last */
    const val INSTALLED_VERSION_KEY = "modernTheme_version"

    /** Increase to replace the theme of existing installations */
    private const val VERSION = "1"

    /** "ReadingMode.WEBTOON" of the WebUI: continuous vertical scrolling without gaps */
    private const val CONTINUOUS_READING_MODE = "4"

    /** The WebUI splits longer values into "<key>_<index>" and "<key>_length" */
    private const val MAX_VALUE_LENGTH = 4000

    private const val DEFAULT_USER_ID = 1

    fun install(userId: Int = DEFAULT_USER_ID) {
        try {
            val meta = GlobalMeta.getMetaMap(userId)
            if (meta[INSTALLED_VERSION_KEY] == VERSION) {
                return
            }

            val newMeta = customThemesMeta(meta) + (INSTALLED_VERSION_KEY to VERSION)
            val isFirstInstall = INSTALLED_VERSION_KEY !in meta
            val defaults =
                if (isFirstInstall) {
                    mapOf(READING_MODE_KEY to CONTINUOUS_READING_MODE) + meta.filterKeys { it == READING_MODE_KEY } +
                        (APP_THEME_KEY to THEME_ID)
                } else {
                    emptyMap()
                }

            GlobalMeta.modifyMetas(userId, newMeta + defaults)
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
