package suwayomi.tachidesk.manga.impl.download

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import io.mockk.coEvery
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.manga.impl.ChapterDownloadHelper
import suwayomi.tachidesk.manga.impl.util.lang.EMPTY
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.server.serverConfig
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.createLibraryManga
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ChapterCheckQueueTest : ApplicationTest() {
    private fun createManga(title: String): Int {
        val mangaId = createLibraryManga(title)
        transaction {
            repeat(3) { index ->
                ChapterTable.insertAndGetId {
                    it[url] = "$index"
                    it[name] = "$title $index"
                    it[sourceOrder] = index
                    it[manga] = mangaId
                    it[isDownloaded] = index < 2
                    it[memo] = JsonObject.EMPTY
                }
            }
        }
        return mangaId
    }

    private fun getChapterIds(mangaId: Int): List<Int> =
        transaction {
            ChapterTable
                .selectAll()
                .where { ChapterTable.manga eq mangaId }
                .orderBy(ChapterTable.sourceOrder)
                .map { it[ChapterTable.id].value }
        }

    private suspend fun waitFor(condition: (List<ChapterCheckQueue.Job>) -> Boolean): List<ChapterCheckQueue.Job> =
        withContext(Dispatchers.Default) { withTimeout(10.seconds) { ChapterCheckQueue.jobs.first(condition) } }

    @Test
    fun checksOneMangaAfterTheOther() =
        runTest {
            val mangaIds = listOf("B", "A", "C").map { createManga("QUEUE_$it") }
            val chapters = mutableListOf<Int>()
            val gate = CompletableDeferred<Unit>()
            val isPdf = serverConfig.downloadAsPdf.value
            val createdPdfs = mutableListOf<Int>()
            mockkObject(ChapterDownloadHelper, ChapterPdfExporter)
            try {
                serverConfig.downloadAsPdf.value = false
                coEvery { ChapterDownloadHelper.hasMissingPages(any(), any()) } answers { firstArg<Int>() != mangaIds[2] }
                coEvery { ChapterDownloadHelper.repair(any(), any(), any()) } coAnswers {
                    chapters += firstArg<Int>()
                    thirdArg<(Int, Int) -> Unit>()(2, 5)
                    gate.await()
                    if (firstArg<Int>() == mangaIds[1]) throw IOException("missing") else 1
                }

                coEvery { ChapterPdfExporter.getOrCreate(any(), any()) } answers {
                    createdPdfs += secondArg<Int>()
                    File("")
                }

                val jobIds = ChapterCheckQueue.addMangas(mangaIds + -1).map { it.id }
                assertEquals(3, jobIds.size)
                val current = waitFor { jobs -> jobs.any { it.current?.page != null } }.first { it.id == jobIds[0] }
                assertEquals(ChapterCheckQueue.CurrentChapter("QUEUE_B 0", 2, 5), current.current)
                assertEquals(2, current.total)

                // PDFs of complete chapters do not wait for the checks
                val chapterIds = getChapterIds(mangaIds[2])
                val pdfJobId = ChapterCheckQueue.addPdfs(chapterIds).single().id
                waitFor { jobs -> jobs.any { it.id == pdfJobId && it.done == it.total } }
                assertEquals(chapterIds.take(2), createdPdfs)
                assertTrue(ownJobs(jobIds).first().current != null)
                ChapterCheckQueue.remove(pdfJobId)

                // but only one chapter at a time gets missing pages
                val waitingPdfJobId = ChapterCheckQueue.addPdfs(getChapterIds(mangaIds[1])).single().id
                waitFor { jobs -> jobs.any { it.id == waitingPdfJobId && it.current != null } }
                withContext(Dispatchers.Default) { delay(200) }
                assertEquals(2, createdPdfs.size)
                assertEquals(1, chapters.size)
                ChapterCheckQueue.remove(waitingPdfJobId)

                // already in the queue
                assertEquals(listOf(jobIds[1]), ChapterCheckQueue.addMangas(listOf(mangaIds[1])).map { it.id })

                // the current chapter gets finished, waiting ones do not start
                ChapterCheckQueue.remove(jobIds[0])
                ChapterCheckQueue.remove(jobIds[2])
                assertEquals(listOf(jobIds[0] to true, jobIds[1] to false), ownJobs(jobIds).map { it.id to it.isStopping })

                // the next chapter only starts after the pause
                ChapterCheckQueue.pause(isRepair = true)
                gate.complete(Unit)
                waitFor { jobs -> jobs.none { it.id == jobIds[0] } }
                withContext(Dispatchers.Default) { delay(200) }
                assertTrue(ChapterCheckQueue.state.isRepairPaused)
                assertEquals(listOf(mangaIds[0]), chapters)
                assertEquals(0, ownJobs(jobIds).single().done)
                ChapterCheckQueue.resume(isRepair = true)

                waitFor { jobs -> jobs.any { it.id == jobIds[1] && it.done == it.total } }
                val job = ownJobs(jobIds).single()
                assertEquals(listOf("QUEUE_A 0", "QUEUE_A 1"), job.failed.map { it.name })
                assertEquals("missing", job.failed.first().error)
                assertEquals(listOf(mangaIds[0], mangaIds[1], mangaIds[1]), chapters)

                // a new check replaces the finished one
                val newId = ChapterCheckQueue.addMangas(listOf(mangaIds[1])).single().id
                waitFor { jobs -> jobs.any { it.id == newId && it.done == it.total } }
                assertTrue(ownJobs(jobIds).isEmpty())
                ChapterCheckQueue.remove(newId)
                assertTrue(ownJobs(listOf(newId)).isEmpty())
            } finally {
                gate.complete(Unit)
                ChapterCheckQueue.resume(isRepair = true)
                unmockkObject(ChapterDownloadHelper, ChapterPdfExporter)
                serverConfig.downloadAsPdf.value = isPdf
            }
        }

    private fun ownJobs(ids: List<Int>) = ChapterCheckQueue.jobs.value.filter { it.id in ids }
}
