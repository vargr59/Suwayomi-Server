package suwayomi.tachidesk.server.util

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import java.io.File

/** Adds the PDF entries to the served copy of the official WebUI, the installed WebUI is not changed. */
object WebUIPdf {
    private const val SCRIPT = "webui-pdf.js"

    fun addTo(servedWebUI: File) {
        val indexHtml = File(servedWebUI, "index.html")
        if (!indexHtml.exists()) {
            return
        }

        val script = WebUIPdf::class.java.getResource("/webui-theme/$SCRIPT")!!.readBytes()
        File(servedWebUI, SCRIPT).writeBytes(script)

        // the version is not enough, it is the same for all Docker images
        val hash = script.contentHashCode().toUInt().toString(16)
        val scriptTag = "<script src=\"./$SCRIPT?v=$hash\"></script>"
        indexHtml.writeText(indexHtml.readText().replaceFirst("</head>", "$scriptTag</head>"))
    }
}
