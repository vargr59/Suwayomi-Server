package suwayomi.tachidesk.manga.impl

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.manga.impl.download.DownloadManager
import suwayomi.tachidesk.manga.impl.util.source.GetSource
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.SourceTable
import java.text.Normalizer
import kotlin.math.floor
import kotlin.time.Duration.Companion.seconds

/** Finds the chapters that the source of a manga does not have in the other installed sources. */
object MissingChapters {
    private val logger = KotlinLogging.logger {}

    private const val MIN_TITLE_SIMILARITY = 0.75
    private const val MAX_MATCHES_PER_SOURCE = 3
    private val SOURCE_TIMEOUT = 60.seconds

    /** @property sources the sources to search in, they have the same language as the one of the manga */
    data class Info(
        val numbers: List<Int>,
        val sources: List<SourceInfo>,
    )

    data class SourceInfo(
        val id: String,
        val name: String,
    )

    /** A manga of another source that has some of the missing chapters. */
    data class Match(
        val mangaId: Int,
        val title: String,
        val chapters: List<MatchChapter>,
    )

    data class MatchChapter(
        val id: Int,
        val number: Float,
    )

    suspend fun getInfo(mangaId: Int): Info {
        val sourceId =
            transaction {
                MangaTable.select(MangaTable.sourceReference).where { MangaTable.id eq mangaId }.first()[MangaTable.sourceReference]
            }
        val lang = GetSource.getSourceOrStub(sourceId).lang
        val sources =
            transaction {
                SourceTable
                    .select(SourceTable.id, SourceTable.name)
                    .where { (SourceTable.lang eq lang) and (SourceTable.id neq sourceId) }
                    .orderBy(SourceTable.name)
                    .map { SourceInfo(it[SourceTable.id].value.toString(), it[SourceTable.name]) }
            }
        return Info(getMissingNumbers(mangaId), sources)
    }

    private fun getMissingNumbers(mangaId: Int): List<Int> =
        getMissingNumbers(
            transaction {
                ChapterTable
                    .select(ChapterTable.chapter_number)
                    .where { ChapterTable.manga eq mangaId }
                    .map { it[ChapterTable.chapter_number] }
            },
        )

    /** The same gaps that the WebUI shows, chapters after the last one are not known to be missing. */
    internal fun getMissingNumbers(chapterNumbers: List<Float>): List<Int> {
        val numbers = chapterNumbers.filter { it >= 0f }.map { floor(it).toInt() }.toSet()
        return (1..(numbers.maxOrNull() ?: 0)).filter { it !in numbers }
    }

    /** Searches the title of the manga in the source. */
    suspend fun search(
        mangaId: Int,
        sourceId: Long,
    ): List<Match> =
        withTimeout(SOURCE_TIMEOUT) {
            val title = transaction { MangaTable.select(MangaTable.title).where { MangaTable.id eq mangaId }.first()[MangaTable.title] }
            val missingNumbers = getMissingNumbers(mangaId).toSet()
            if (missingNumbers.isEmpty()) return@withTimeout emptyList()

            searchTitle(title, sourceId).mapNotNull { (id, matchTitle) ->
                try {
                    val chapters =
                        Chapter
                            .getChapterList(id, onlineFetch = true)
                            .filter { it.chapterNumber >= 0f && floor(it.chapterNumber).toInt() in missingNumbers }
                            // several groups can have translated the same chapter
                            .distinctBy { it.chapterNumber }
                            .sortedBy { it.chapterNumber }
                            .map { MatchChapter(it.id, it.chapterNumber) }
                    if (chapters.isEmpty()) null else Match(id, matchTitle, chapters)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn(e) { "Failed to get the chapters of \"$matchTitle\" ($id)" }
                    null
                }
            }
        }

    private suspend fun searchTitle(
        title: String,
        sourceId: Long,
    ): List<Pair<Int, String>> {
        // the search of many sites finds nothing if the punctuation is different
        val searchTerms = listOf(title, getWords(title).take(3).joinToString(" ")).filter { it.isNotBlank() }.distinct()
        for (searchTerm in searchTerms) {
            val matches =
                Search
                    .sourceSearch(sourceId, searchTerm, 1)
                    .mangaList
                    .map { Triple(it.id, it.title, getTitleSimilarity(title, it.title)) }
                    .filter { (_, _, similarity) -> similarity >= MIN_TITLE_SIMILARITY }
                    .sortedByDescending { (_, _, similarity) -> similarity }
                    .take(MAX_MATCHES_PER_SOURCE)
            if (matches.isNotEmpty()) return matches.map { (id, matchTitle) -> id to matchTitle }
        }
        return emptyList()
    }

    private fun getWords(title: String): List<String> =
        Normalizer
            .normalize(title, Normalizer.Form.NFKD)
            .replace(Regex("\\p{M}+|['’]"), "")
            .lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotEmpty() }

    /** @return 1 for the same words, 0 if no word is the same */
    internal fun getTitleSimilarity(
        title: String,
        otherTitle: String,
    ): Double {
        val words = getWords(title).toSet()
        val otherWords = getWords(otherTitle).toSet()
        if (words.isEmpty() || otherWords.isEmpty()) return 0.0
        if (words.joinToString("") == otherWords.joinToString("")) return 1.0
        return 2.0 * words.intersect(otherWords).size / (words.size + otherWords.size)
    }

    /** Downloads the chapters and adds their manga to the library of the user, they would be hard to find otherwise. */
    fun download(
        userId: Int,
        chapterIds: List<Int>,
    ) {
        val mangaIds =
            transaction {
                ChapterTable
                    .select(ChapterTable.manga)
                    .where { ChapterTable.id inList chapterIds }
                    .map { it[ChapterTable.manga].value }
                    .distinct()
            }
        mangaIds.forEach { Library.addMangaToLibrary(userId, it) }
        DownloadManager.enqueue(userId, chapterIds)
    }
}
