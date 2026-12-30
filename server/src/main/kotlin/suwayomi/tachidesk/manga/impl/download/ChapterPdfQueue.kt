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
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.manga.impl.ChapterDownloadHelper
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.server.serverConfig
import java.util.concurrent.ConcurrentHashMap

/** Creates the missing PDFs of downloaded chapters and repairs chapters with missing pages, one chapter after the other. */
object ChapterPdfQueue {
    /**
     * @property repaired chapters with missing pages that have all pages now
     * @property failedChapters names of the chapters that still miss pages or have no PDF
     */
    data class Status(
        val total: Int = 0,
        val done: Int = 0,
        val failed: Int = 0,
        val repaired: Int = 0,
        val failedChapters: List<String> = emptyList(),
    )

    private data class Item(
        val mangaId: Int,
        val chapterId: Int,
        val chapterName: String,
        val repair: Boolean,
        val createPdf: Boolean,
    )

    private val logger = KotlinLogging.logger {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val queue = Channel<Item>(Channel.UNLIMITED)

    /** Items in the [queue] and the one that is processed right now */
    private val pendingItems = ConcurrentHashMap.newKeySet<Item>()

    private val statusFlow = MutableStateFlow(Status())
    val status: StateFlow<Status> = statusFlow.asStateFlow()

    init {
        scope.launch {
            for (item in queue) {
                try {
                    val isRepaired = process(item)
                    statusFlow.update { it.copy(done = it.done + 1, repaired = it.repaired + if (isRepaired) 1 else 0) }
                } catch (e: Exception) {
                    logger.error(e) { "Failed to process $item" }
                    statusFlow.update {
                        it.copy(done = it.done + 1, failed = it.failed + 1, failedChapters = it.failedChapters + item.chapterName)
                    }
                } finally {
                    pendingItems -= item
                }
            }
        }
    }

    /** @return whether the download had missing pages */
    private suspend fun process(item: Item): Boolean {
        val (mangaId, chapterId) = item
        val repairedPages =
            try {
                if (item.repair) ChapterDownloadHelper.repair(mangaId, chapterId) else 0
            } catch (e: Exception) {
                if (item.createPdf) ChapterPdfExporter.deletePartial(mangaId, chapterId)
                throw e
            }
        if (item.createPdf) ChapterPdfExporter.getOrCreate(mangaId, chapterId)
        return repairedPages > 0
    }

    /** Creates the PDFs of the chapters. Ignores chapters that are not downloaded. */
    fun add(chapterIds: List<Int>): Status = add(ChapterTable.id inList chapterIds, repair = false, createPdf = true)

    /** Repairs all downloaded chapters of the manga and creates their PDFs if these are enabled. */
    fun addManga(mangaId: Int): Status = add(ChapterTable.manga eq mangaId, repair = true, createPdf = serverConfig.downloadAsPdf.value)

    private fun add(
        condition: Op<Boolean>,
        repair: Boolean,
        createPdf: Boolean,
    ): Status {
        val items =
            transaction {
                ChapterTable
                    .select(ChapterTable.manga, ChapterTable.id, ChapterTable.name)
                    .where { condition and (ChapterTable.isDownloaded eq true) }
                    .orderBy(ChapterTable.sourceOrder)
                    .map { Item(it[ChapterTable.manga].value, it[ChapterTable.id].value, it[ChapterTable.name], repair, createPdf) }
            }.filter { pendingItems.add(it) }

        val newStatus =
            statusFlow.updateAndGet {
                val isIdle = it.done == it.total
                if (isIdle) Status(total = items.size) else it.copy(total = it.total + items.size)
            }
        items.forEach { queue.trySend(it) }
        return newStatus
    }
}
