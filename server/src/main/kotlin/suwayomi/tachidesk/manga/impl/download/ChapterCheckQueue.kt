package suwayomi.tachidesk.manga.impl.download

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.reactivecircus.cache4k.Cache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.manga.impl.ChapterDownloadHelper
import suwayomi.tachidesk.manga.impl.util.renameLegacyPdfs
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.server.serverConfig
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Repairs downloaded chapters with missing pages and creates missing PDFs.
 * The checks run one after the other, and at the same time the PDF creations do. The jobs are only kept in memory, finished ones until they get removed.
 */
object ChapterCheckQueue {
    data class State(
        val isPdfEnabled: Boolean,
        val isRepairPaused: Boolean,
        val isPdfPaused: Boolean,
        val jobs: List<Job>,
    )

    /** Runs the jobs of one type. */
    private class Worker(
        val isRepair: Boolean,
    ) {
        @Volatile
        var isPaused = false

        /** Signals that there can be a chapter to start */
        val wakeUps = Channel<Unit>(Channel.CONFLATED)
    }

    private val repairWorker = Worker(isRepair = true)
    private val pdfWorker = Worker(isRepair = false)

    private fun getWorker(isRepair: Boolean) = if (isRepair) repairWorker else pdfWorker

    /**
     * The chapters of one manga.
     *
     * @property isRepair whether missing pages get fetched, otherwise only PDFs get created
     * @property isAutomatic whether the server added the job on its own
     * @property isStopping whether the job was removed and only waits for the current chapter
     * @property repaired names of the chapters that had missing pages and are complete now
     */
    data class Job(
        val id: Int,
        val mangaId: Int,
        val title: String,
        val isRepair: Boolean,
        val isAutomatic: Boolean,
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

    private val AUTOMATIC_CHECK_DELAY = 2.minutes
    private val AUTOMATIC_CHECK_INTERVAL = 24.hours

    private val logger = KotlinLogging.logger {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val jobsFlow = MutableStateFlow<List<Job>>(emptyList())
    val jobs: StateFlow<List<Job>> = jobsFlow.asStateFlow()

    val state: State
        get() = State(serverConfig.pdfEnabled.value, repairWorker.isPaused, pdfWorker.isPaused, jobs.value)

    /** Chapters by the id of their job, only accessed with the lock of this object */
    private val waitingChapters = mutableMapOf<Int, ArrayDeque<Chapter>>()
    private var lastJobId = 0

    /** A check and a PDF creation must not work on the same chapter at the same time */
    private val mutexByChapterId: Cache<Int, Mutex> =
        Cache
            .Builder<Int, Mutex>()
            .expireAfterAccess(1.hours)
            .build()

    /**
     * Only one chapter at a time gets missing pages from its source. Some sources can only have a few chapters open, and the user
     * can be reading at the same time.
     */
    private val sourceMutex = Mutex()

    init {
        listOf(repairWorker, pdfWorker).forEach { worker ->
            scope.launch {
                for (wakeUp in worker.wakeUps) {
                    while (true) {
                        val (job, chapter) = startNextChapter(worker) ?: break
                        process(job, chapter)
                    }
                }
            }
        }
    }

    /** Checks all downloaded chapters of the mangas, their PDFs only get created if these are enabled. */
    fun addMangas(mangaIds: List<Int>): List<Job> = add(ChapterTable.manga inList mangaIds, isRepair = true, mangaIds)

    /** Creates the PDFs of the chapters. */
    fun addPdfs(chapterIds: List<Int>): List<Job> = add(ChapterTable.id inList chapterIds, isRepair = false)

    /**
     * Checks the downloaded chapters on its own, a while after the start and then once a day. Sources that never send certain pages
     * must not get asked for them too often.
     */
    fun startAutomaticChecks() {
        scope.launch {
            try {
                if (serverConfig.pdfEnabled.value) renameLegacyPdfs()
            } catch (e: Exception) {
                logger.error(e) { "Failed to rename the PDFs" }
            }
            delay(AUTOMATIC_CHECK_DELAY)
            while (true) {
                try {
                    addIncomplete()
                } catch (e: Exception) {
                    logger.error(e) { "Failed to check the downloaded chapters" }
                }
                delay(AUTOMATIC_CHECK_INTERVAL)
            }
        }
    }

    /** Adds the downloaded chapters with missing pages, and the ones whose PDF has to be created again. */
    suspend fun addIncomplete(): List<Job> {
        val chapters =
            transaction {
                ChapterTable
                    .select(ChapterTable.id, ChapterTable.manga)
                    .where { ChapterTable.isDownloaded eq true }
                    .map { it[ChapterTable.manga].value to it[ChapterTable.id].value }
            }
        val incompleteIds = mutableListOf<Int>()
        val outdatedPdfIds = mutableListOf<Int>()
        chapters.forEach { (mangaId, chapterId) ->
            try {
                if (ChapterDownloadHelper.hasMissingPages(mangaId, chapterId)) {
                    incompleteIds += chapterId
                } else if (serverConfig.pdfEnabled.value && ChapterPdfExporter.isOutdated(mangaId, chapterId)) {
                    outdatedPdfIds += chapterId
                }
            } catch (e: Exception) {
                // for example deleted files
                logger.debug(e) { "Failed to check chapter $chapterId of manga $mangaId" }
            }
        }
        return addAutomatic(incompleteIds, isRepair = true) + addAutomatic(outdatedPdfIds, isRepair = false)
    }

    /** Checks a chapter that was just downloaded, sources often send a missing page at the second attempt. */
    suspend fun addDownloaded(
        mangaId: Int,
        chapterId: Int,
    ) {
        if (ChapterDownloadHelper.hasMissingPages(mangaId, chapterId)) addAutomatic(listOf(chapterId), isRepair = true)
    }

    private fun addAutomatic(
        chapterIds: List<Int>,
        isRepair: Boolean,
    ): List<Job> =
        // databases limit the number of parameters
        chapterIds.chunked(1000).flatMap { add(ChapterTable.id inList it, isRepair, isAutomatic = true) }

    /** Starts no more chapters for the checks or the PDF creations, the current chapter gets finished. */
    fun pause(isRepair: Boolean) {
        getWorker(isRepair).isPaused = true
    }

    fun resume(isRepair: Boolean) {
        getWorker(isRepair).apply {
            isPaused = false
            wakeUps.trySend(Unit)
        }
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
        isAutomatic: Boolean = false,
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

        return chaptersByManga.flatMap { (manga, chapters) -> addJob(manga.first, manga.second, chapters, isRepair, isAutomatic) }.also {
            getWorker(isRepair).wakeUps.trySend(Unit)
        }
    }

    @Synchronized
    private fun addJob(
        mangaId: Int,
        title: String,
        chapters: List<Chapter>,
        isRepair: Boolean,
        isAutomatic: Boolean,
    ): List<Job> {
        val sameJobs = jobsFlow.value.filter { it.mangaId == mangaId && it.isRepair == isRepair && !it.isStopping }
        val (activeJobs, finishedJobs) = sameJobs.partition { it.done < it.total }
        val newChapters =
            if (isRepair && activeJobs.any { !it.isAutomatic }) {
                // contains all chapters of the manga
                emptyList()
            } else {
                chapters - activeJobs.flatMap { waitingChapters[it.id].orEmpty() }.toSet()
            }
        if (newChapters.isEmpty()) return activeJobs

        val job = Job(++lastJobId, mangaId, title, isRepair, isAutomatic, total = newChapters.size)
        waitingChapters[job.id] = ArrayDeque(newChapters)
        jobsFlow.update { it - finishedJobs.toSet() + job }
        return listOf(job)
    }

    @Synchronized
    private fun startNextChapter(worker: Worker): Pair<Job, Chapter>? {
        if (worker.isPaused) return null
        val job =
            jobsFlow.value.firstOrNull { it.isRepair == worker.isRepair && !waitingChapters[it.id].isNullOrEmpty() }
                ?: return null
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
            val isRepaired =
                mutexByChapterId.get(chapter.id) { Mutex() }.withLock {
                    if (ChapterDownloadHelper.hasMissingPages(job.mangaId, chapter.id)) {
                        sourceMutex.withLock { process(job.id, job.mangaId, chapter, job.isRepair) }
                    } else {
                        process(job.id, job.mangaId, chapter, job.isRepair)
                    }
                }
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
                if (ChapterPdfExporter.isAutomatic) ChapterPdfExporter.deletePartial(mangaId, chapter.id)
                throw e
            }
        update(jobId) { it.copy(current = CurrentChapter(chapter.name)) }
        if (ChapterPdfExporter.isAutomatic) ChapterPdfExporter.getOrCreate(mangaId, chapter.id)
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
