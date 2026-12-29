package suwayomi.tachidesk.manga.impl.download

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.manga.impl.util.getChapterPdfPath
import suwayomi.tachidesk.manga.model.table.ChapterTable
import java.io.File

/** Creates the missing PDFs of chapters that are already downloaded, one after the other. */
object ChapterPdfQueue {
    /** @property incomplete PDFs without the pages for which the source has no image */
    data class Status(
        val total: Int = 0,
        val done: Int = 0,
        val failed: Int = 0,
        val incomplete: Int = 0,
    )

    private val logger = KotlinLogging.logger {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Pairs of manga and chapter id */
    private val queue = Channel<Pair<Int, Int>>(Channel.UNLIMITED)

    private val statusFlow = MutableStateFlow(Status())
    val status: StateFlow<Status> = statusFlow.asStateFlow()

    init {
        scope.launch {
            for ((mangaId, chapterId) in queue) {
                val missingPages =
                    try {
                        if (File(getChapterPdfPath(mangaId, chapterId)).exists()) {
                            0
                        } else {
                            ChapterPdfExporter.export(mangaId, chapterId).missingPages
                        }
                    } catch (e: Exception) {
                        logger.error(e) { "Failed to save chapter $chapterId of manga $mangaId as PDF" }
                        null
                    }
                statusFlow.update {
                    it.copy(
                        done = it.done + 1,
                        failed = it.failed + if (missingPages == null) 1 else 0,
                        incomplete = it.incomplete + if (missingPages != null && missingPages > 0) 1 else 0,
                    )
                }
            }
        }
    }

    /** Ignores chapters that are not downloaded. */
    fun add(chapterIds: List<Int>): Status {
        val chapters =
            transaction {
                ChapterTable
                    .select(ChapterTable.manga, ChapterTable.id)
                    .where { (ChapterTable.id inList chapterIds) and (ChapterTable.isDownloaded eq true) }
                    .orderBy(ChapterTable.sourceOrder)
                    .map { it[ChapterTable.manga].value to it[ChapterTable.id].value }
            }

        val newStatus =
            statusFlow.updateAndGet {
                val isIdle = it.done == it.total
                if (isIdle) Status(total = chapters.size) else it.copy(total = it.total + chapters.size)
            }
        chapters.forEach { queue.trySend(it) }
        return newStatus
    }
}
