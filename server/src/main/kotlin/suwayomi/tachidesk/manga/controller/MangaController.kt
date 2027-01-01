package suwayomi.tachidesk.manga.controller

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import io.javalin.http.Context
import io.javalin.http.HandlerType
import io.javalin.http.HttpStatus
import io.javalin.http.NotFoundResponse
import kotlinx.serialization.json.Json
import suwayomi.tachidesk.manga.impl.Chapter
import suwayomi.tachidesk.manga.impl.ChapterDownloadHelper
import suwayomi.tachidesk.manga.impl.Manga
import suwayomi.tachidesk.manga.impl.MissingChapters
import suwayomi.tachidesk.manga.impl.Page
import suwayomi.tachidesk.manga.impl.download.ChapterCheckQueue
import suwayomi.tachidesk.manga.impl.sync.KoreaderSyncService
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.JavalinSetup.future
import suwayomi.tachidesk.server.JavalinSetup.getAttribute
import suwayomi.tachidesk.server.serverConfig
import suwayomi.tachidesk.server.settings.userConfig
import suwayomi.tachidesk.server.settings.value
import suwayomi.tachidesk.server.user.UserPermission
import suwayomi.tachidesk.server.user.requirePermissions
import suwayomi.tachidesk.server.user.requireUser
import suwayomi.tachidesk.server.user.requireUserWithBasicFallback
import suwayomi.tachidesk.server.util.formParam
import suwayomi.tachidesk.server.util.handler
import suwayomi.tachidesk.server.util.pathParam
import suwayomi.tachidesk.server.util.queryParam
import suwayomi.tachidesk.server.util.withOperation
import uy.kohesive.injekt.injectLazy
import java.net.URLEncoder
import kotlin.time.Duration.Companion.days

object MangaController {
    private val json: Json by injectLazy()

    /** manga thumbnail */
    val thumbnail =
        handler(
            pathParam<Int>("mangaId"),
            queryParam<Boolean?>("opds"),
            documentWith = {
                withOperation {
                    summary("Get a manga thumbnail")
                    description("Get a manga thumbnail from the source or the cache.")
                }
            },
            behaviorOf = { ctx, mangaId, opds ->
                if (opds == true) {
                    ctx.getAttribute(Attribute.TachideskUser).requireUserWithBasicFallback(ctx)
                } else {
                    ctx.getAttribute(Attribute.TachideskUser).requireUser()
                }
                ctx.future {
                    future { Manga.getMangaThumbnail(mangaId) }
                        .thenApply {
                            ctx.header("content-type", it.second)
                            val httpCacheSeconds = 1.days.inWholeSeconds
                            ctx.header("cache-control", "max-age=$httpCacheSeconds")
                            ctx.result(it.first)
                        }
                }
            },
            withResults = {
                image(HttpStatus.OK)
                httpCode(HttpStatus.NOT_FOUND)
            },
        )

    /** get page at index "index" */
    val pageRetrieve =
        handler(
            pathParam<Int>("mangaId"),
            pathParam<Int>("chapterIndex"),
            pathParam<Int>("index"),
            queryParam<Boolean?>("updateProgress"),
            queryParam<String?>("format"),
            queryParam<Boolean?>("opds"),
            documentWith = {
                withOperation {
                    summary("Get a chapter page")
                    description(
                        "Get a chapter page for a given index. Cache use can be disabled so it only retrieves it directly from the source.",
                    )
                }
            },
            behaviorOf = { ctx, mangaId, chapterIndex, index, updateProgress, format, opds ->
                val userId =
                    if (opds == true) {
                        ctx.getAttribute(Attribute.TachideskUser).requireUserWithBasicFallback(ctx)
                    } else {
                        ctx.getAttribute(Attribute.TachideskUser).requireUser()
                    }
                ctx.future {
                    future {
                        Page.getPageImageServe(
                            userId = userId,
                            mangaId = mangaId,
                            chapterIndex = chapterIndex,
                            index = index,
                            format = format,
                        )
                    }.thenApply {
                        ctx.header("content-type", it.second)
                        val httpCacheSeconds = 1.days.inWholeSeconds
                        ctx.header("cache-control", "max-age=$httpCacheSeconds")
                        ctx.result(it.first)

                        if (updateProgress == true) {
                            val chapterId = Chapter.updateChapterProgress(userId, mangaId, chapterIndex, pageNo = index)
                            // Sync progress with KoreaderSync if chapter update was successful
                            if (chapterId != -1) {
                                KoreaderSyncService.schedulePushProgress(userId, chapterId)
                            }
                        }
                    }
                }
            },
            withResults = {
                image(HttpStatus.OK)
                httpCode(HttpStatus.NOT_FOUND)
            },
        )

    val downloadChapter =
        handler(
            pathParam<Int>("chapterId"),
            queryParam<Boolean?>("markAsRead"),
            queryParam<Boolean?>("opds"),
            documentWith = {
                withOperation {
                    summary("Download chapter as CBZ")
                    description("Get the CBZ file of the specified chapter, or its metadata via a HEAD request.")
                }
            },
            behaviorOf = { ctx, chapterId, markAsRead, opds ->
                val userId =
                    if (opds == true) {
                        ctx.getAttribute(Attribute.TachideskUser).requireUserWithBasicFallback(ctx)
                    } else {
                        ctx.getAttribute(Attribute.TachideskUser).requireUser()
                    }
                ctx.disableCompression()
                val contentType = userConfig.opdsCbzMimetype.value(userId).mediaType
                if (ctx.method() == HandlerType.HEAD) {
                    ctx.future {
                        future { ChapterDownloadHelper.getCbzMetadataForDownload(chapterId) }
                            .thenApply { (fileName, fileSize) ->
                                ctx.header("Content-Type", contentType)
                                ctx.header("Content-Disposition", "attachment; filename=\"$fileName\"")
                                ctx.header("Content-Length", fileSize.toString())
                                ctx.status(HttpStatus.OK)
                            }
                    }
                } else {
                    val shouldMarkAsRead = markAsRead ?: false
                    ctx.future {
                        future { ChapterDownloadHelper.getCbzForDownload(userId, chapterId, shouldMarkAsRead) }
                            .thenApply { (inputStream, fileName, fileSize) ->
                                ctx.header("Content-Type", contentType)
                                ctx.header("Content-Disposition", "attachment; filename=\"$fileName\"")
                                ctx.header("Content-Length", fileSize.toString())
                                ctx.result(inputStream)
                            }
                    }
                }
            },
            withResults = {
                httpCode(HttpStatus.OK)
                httpCode(HttpStatus.NOT_FOUND)
            },
        )

    val downloadChapterPdf =
        handler(
            pathParam<Int>("mangaId"),
            pathParam<Int>("chapterIndex"),
            documentWith = {
                withOperation {
                    summary("Download chapter as PDF")
                    description("Get the specified chapter as a PDF with one continuous page.")
                }
            },
            behaviorOf = { ctx, mangaId, chapterIndex ->
                val userId = ctx.getAttribute(Attribute.TachideskUser).requireUser()
                requirePdfEnabled()
                ctx.disableCompression()
                ctx.future {
                    future { ChapterDownloadHelper.getPdfForDownload(userId, mangaId, chapterIndex) }
                        .thenApply { (inputStream, fileName, fileSize) ->
                            val encodedFileName = URLEncoder.encode(fileName, Charsets.UTF_8).replace("+", "%20")
                            ctx.header("Content-Type", "application/pdf")
                            ctx.header("Content-Disposition", "attachment; filename*=UTF-8''$encodedFileName")
                            ctx.header("Content-Length", fileSize.toString())
                            ctx.result(inputStream)
                        }
                }
            },
            withResults = {
                httpCode(HttpStatus.OK)
                httpCode(HttpStatus.NOT_FOUND)
            },
        )

    val createChapterPdfs =
        handler(
            formParam<String>("chapterIds"),
            documentWith = {
                withOperation {
                    summary("Create PDFs of downloaded chapters")
                    description("Creates the missing PDFs of the specified, comma separated chapters in the background.")
                }
            },
            behaviorOf = { ctx, chapterIds ->
                ctx.requireDownloadPermission()
                requirePdfEnabled()
                ctx.json(ChapterCheckQueue.addPdfs(chapterIds.toIds()))
            },
            withResults = {
                json<Array<ChapterCheckQueue.Job>>(HttpStatus.OK)
            },
        )

    val checkMangas =
        handler(
            formParam<String>("mangaIds"),
            documentWith = {
                withOperation {
                    summary("Check the downloaded chapters of mangas")
                    description(
                        "Fetches the missing pages of all downloaded chapters of the specified, comma separated mangas and creates " +
                            "missing PDFs, if these are enabled, in the background.",
                    )
                }
            },
            behaviorOf = { ctx, mangaIds ->
                ctx.requireDownloadPermission()
                ctx.json(ChapterCheckQueue.addMangas(mangaIds.toIds()))
            },
            withResults = {
                json<Array<ChapterCheckQueue.Job>>(HttpStatus.OK)
            },
        )

    val checkJobs =
        handler(
            documentWith = {
                withOperation {
                    summary("Get the waiting, running and finished checks and PDF creations")
                }
            },
            behaviorOf = { ctx ->
                ctx.getAttribute(Attribute.TachideskUser).requireUser()
                ctx.json(ChapterCheckQueue.state)
            },
            withResults = {
                json<ChapterCheckQueue.State>(HttpStatus.OK)
            },
        )

    val removeCheckJob =
        handler(
            pathParam<Int>("jobId"),
            documentWith = {
                withOperation {
                    summary("Remove a check or PDF creation")
                    description("A chapter that is already being checked gets finished.")
                }
            },
            behaviorOf = { ctx, jobId ->
                ctx.requireDownloadPermission()
                ChapterCheckQueue.remove(jobId)
                ctx.json(ChapterCheckQueue.state)
            },
            withResults = {
                json<ChapterCheckQueue.State>(HttpStatus.OK)
            },
        )

    val pauseChecks =
        handler(
            pathParam<Boolean>("isRepair"),
            documentWith = {
                withOperation {
                    summary("Pause the checks or the PDF creations")
                    description("A chapter that is already being checked gets finished.")
                }
            },
            behaviorOf = { ctx, isRepair ->
                ctx.requireDownloadPermission()
                ChapterCheckQueue.pause(isRepair)
                ctx.json(ChapterCheckQueue.state)
            },
            withResults = {
                json<ChapterCheckQueue.State>(HttpStatus.OK)
            },
        )

    val resumeChecks =
        handler(
            pathParam<Boolean>("isRepair"),
            documentWith = {
                withOperation {
                    summary("Resume the checks or the PDF creations")
                    description("Goes on with the next chapter.")
                }
            },
            behaviorOf = { ctx, isRepair ->
                ctx.requireDownloadPermission()
                ChapterCheckQueue.resume(isRepair)
                ctx.json(ChapterCheckQueue.state)
            },
            withResults = {
                json<ChapterCheckQueue.State>(HttpStatus.OK)
            },
        )

    val missingChapters =
        handler(
            pathParam<Int>("mangaId"),
            documentWith = {
                withOperation {
                    summary("Get the missing chapters of a manga")
                    description("Get the numbers of the missing chapters and the sources that could have them.")
                }
            },
            behaviorOf = { ctx, mangaId ->
                ctx.requireDownloadPermission()
                ctx.future {
                    future { MissingChapters.getInfo(mangaId) }
                        .thenApply { ctx.json(it) }
                }
            },
            withResults = {
                json<MissingChapters.Info>(HttpStatus.OK)
            },
        )

    val searchMissingChapters =
        handler(
            pathParam<Int>("mangaId"),
            pathParam<Long>("sourceId"),
            documentWith = {
                withOperation {
                    summary("Search the missing chapters of a manga in another source")
                }
            },
            behaviorOf = { ctx, mangaId, sourceId ->
                ctx.requireDownloadPermission()
                ctx.future {
                    future { MissingChapters.search(mangaId, sourceId) }
                        .thenApply { ctx.json(it) }
                }
            },
            withResults = {
                json<Array<MissingChapters.Match>>(HttpStatus.OK)
            },
        )

    val downloadMissingChapters =
        handler(
            formParam<String>("chapterIds"),
            documentWith = {
                withOperation {
                    summary("Download missing chapters from another source")
                    description("Downloads the specified, comma separated chapters and adds their manga to the library.")
                }
            },
            behaviorOf = { ctx, chapterIds ->
                ctx.requireDownloadPermission()
                MissingChapters.download(ctx.getAttribute(Attribute.TachideskUser).requireUser(), chapterIds.toIds())
                ctx.status(HttpStatus.OK)
            },
            withResults = {
                httpCode(HttpStatus.OK)
            },
        )

    private fun requirePdfEnabled() {
        if (!serverConfig.pdfEnabled.value) throw NotFoundResponse("PDFs are disabled")
    }

    private fun Context.requireDownloadPermission() {
        val user = getAttribute(Attribute.TachideskUser)
        user.requireUser()
        user.requirePermissions(UserPermission.DOWNLOAD_CHAPTERS)
    }

    private fun String.toIds(): List<Int> = split(",").mapNotNull { it.trim().toIntOrNull() }
}
