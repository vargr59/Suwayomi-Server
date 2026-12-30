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
import kotlinx.coroutines.launch
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.manga.impl.ChapterDownloadHelper
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.server.serverConfig

/**
 * Repairs downloaded chapters with missing pages and creates missing PDFs.
 * The jobs run one after the other. They are only kept in memory, finished ones until they get removed.
 */
object ChapterCheckQueue {
    data class State(
        val isPaused: Boolean,
        val jobs: List<Job>,
    )

    /**
     * The chapters of one manga.
     *
     * @property isRepair whether missing pages get fetched, otherwise only PDFs get created
     * @property isStopping whether the job was removed and only waits for the current chapter
     * @property repaired names of the chapters that had missing pages and are complete now
     */
    data class Job(
        val id: Int,
        val mangaId: Int,
        val title: String,
        val isRepair: Boolean,
        val total: Int,
        val done: Int = 0,
        val isStopping: Boolean = false,
        val current: CurrentChapter? = null,
        val repaired: List<String> = emptyList(),
        val failed: List<FailedChapter> = emptyList(),
    )

    /** @property page number of the missing page that gets fetched, null if none gets fetched right now */
    data class CurrentChapter(
        val name: String,
        val page: Int? = null,
        val pageCount: Int? = null,
    )

    data class FailedChapter(
        val name: String,
        val error: String,
    )

    private data class Chapter(
        val id: Int,
        val name: String,
    )

    private val logger = KotlinLogging.logger {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val jobsFlow = MutableStateFlow<List<Job>>(emptyList())
    val jobs: StateFlow<List<Job>> = jobsFlow.asStateFlow()

    @Volatile
    private var isPaused = false

    val state: State
        get() = State(isPaused, jobs.value)

    /** Chapters by the id of their job, only accessed with the lock of this object */
    private val waitingChapters = mutableMapOf<Int, ArrayDeque<Chapter>>()
    private var lastJobId = 0

    /** Signals that there can be a chapter to start */
    private val wakeUps = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (wakeUp in wakeUps) {
                while (true) {
                    val (job, chapter) = startNextChapter() ?: break
                    process(job, chapter)
                }
            }
        }
    }

    /** Checks all downloaded chapters of the mangas, their PDFs only get created if these are enabled. */
    fun addMangas(mangaIds: List<Int>): List<Job> = add(ChapterTable.manga inList mangaIds, isRepair = true, mangaIds)

    /** Creates the PDFs of the chapters. */
    fun addPdfs(chapterIds: List<Int>): List<Job> = add(ChapterTable.id inList chapterIds, isRepair = false)

    /** Starts no more chapters, a chapter that is already being checked gets finished. */
    fun pause() {
        isPaused = true
    }

    fun resume() {
        isPaused = false
        wakeUps.trySend(Unit)
    }

    /** Removes the job, a chapter that is already being checked gets finished. */
    @Synchronized
    fun remove(jobId: Int) {
        waitingChapters.remove(jobId)
        jobsFlow.update { jobs ->
            jobs.mapNotNull { job ->
                when {
                    job.id != jobId -> job
                    job.current == null -> null
                    else -> job.copy(isStopping = true)
                }
            }
        }
    }

    /**
     * Ignores chapters that are not downloaded.
     *
     * @return the new jobs, and the ones that already contain the chapters
     */
    private fun add(
        condition: Op<Boolean>,
        isRepair: Boolean,
        mangaOrder: List<Int> = emptyList(),
    ): List<Job> {
        val chaptersByManga =
            transaction {
                (ChapterTable innerJoin MangaTable)
                    .select(ChapterTable.id, ChapterTable.name, MangaTable.id, MangaTable.title)
                    .where { condition and (ChapterTable.isDownloaded eq true) }
                    .orderBy(ChapterTable.sourceOrder)
                    .groupBy(
                        { it[MangaTable.id].value to it[MangaTable.title] },
                        { Chapter(it[ChapterTable.id].value, it[ChapterTable.name]) },
                    ).entries
                    .sortedBy { (manga) -> mangaOrder.indexOf(manga.first) }
            }

        return chaptersByManga.flatMap { (manga, chapters) -> addJob(manga.first, manga.second, chapters, isRepair) }.also {
            wakeUps.trySend(Unit)
        }
    }

    @Synchronized
    private fun addJob(
        mangaId: Int,
        title: String,
        chapters: List<Chapter>,
        isRepair: Boolean,
    ): List<Job> {
        val sameJobs = jobsFlow.value.filter { it.mangaId == mangaId && it.isRepair == isRepair && !it.isStopping }
        val (activeJobs, finishedJobs) = sameJobs.partition { it.done < it.total }
        val newChapters =
            if (isRepair && activeJobs.isNotEmpty()) {
                emptyList()
            } else {
                chapters - activeJobs.flatMap { waitingChapters[it.id].orEmpty() }.toSet()
            }
        if (newChapters.isEmpty()) return activeJobs

        val job = Job(++lastJobId, mangaId, title, isRepair, total = newChapters.size)
        waitingChapters[job.id] = ArrayDeque(newChapters)
        jobsFlow.update { it - finishedJobs.toSet() + job }
        return listOf(job)
    }

    @Synchronized
    private fun startNextChapter(): Pair<Job, Chapter>? {
        if (isPaused) return null
        val job = jobsFlow.value.firstOrNull { !waitingChapters[it.id].isNullOrEmpty() } ?: return null
        val chapters = waitingChapters.getValue(job.id)
        val chapter = chapters.removeFirst()
        if (chapters.isEmpty()) waitingChapters.remove(job.id)
        update(job.id) { it.copy(current = CurrentChapter(chapter.name)) }
        return job to chapter
    }

    private suspend fun process(
        job: Job,
        chapter: Chapter,
    ) {
        try {
            val isRepaired = process(job.id, job.mangaId, chapter, job.isRepair)
            finishChapter(job.id) { if (isRepaired) it.copy(repaired = it.repaired + chapter.name) else it }
        } catch (e: Exception) {
            logger.error(e) { "Failed to process ${chapter.name} (${chapter.id}) of ${job.title} (${job.mangaId})" }
            finishChapter(job.id) { it.copy(failed = it.failed + FailedChapter(chapter.name, e.message ?: e.toString())) }
        }
    }

    /** @return whether the download had missing pages */
    private suspend fun process(
        jobId: Int,
        mangaId: Int,
        chapter: Chapter,
        isRepair: Boolean,
    ): Boolean {
        if (!isRepair) {
            ChapterPdfExporter.getOrCreate(mangaId, chapter.id)
            return false
        }

        val repairedPages =
            try {
                ChapterDownloadHelper.repair(mangaId, chapter.id) { page, pageCount ->
                    update(jobId) { it.copy(current = CurrentChapter(chapter.name, page, pageCount)) }
                }
            } catch (e: Exception) {
                if (serverConfig.downloadAsPdf.value) ChapterPdfExporter.deletePartial(mangaId, chapter.id)
                throw e
            }
        update(jobId) { it.copy(current = CurrentChapter(chapter.name)) }
        if (serverConfig.downloadAsPdf.value) ChapterPdfExporter.getOrCreate(mangaId, chapter.id)
        return repairedPages > 0
    }

    @Synchronized
    private fun finishChapter(
        jobId: Int,
        addResult: (Job) -> Job,
    ) {
        jobsFlow.update { jobs -> jobs.filterNot { it.id == jobId && it.isStopping } }
        update(jobId) { addResult(it).copy(done = it.done + 1, current = null) }
    }

    private fun update(
        jobId: Int,
        change: (Job) -> Job,
    ) {
        jobsFlow.update { jobs -> jobs.map { if (it.id == jobId) change(it) else it } }
    }
}
