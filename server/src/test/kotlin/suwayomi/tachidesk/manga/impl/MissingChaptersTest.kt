package suwayomi.tachidesk.manga.impl

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import suwayomi.tachidesk.manga.impl.download.DownloadManager
import suwayomi.tachidesk.manga.impl.util.source.GetSource
import suwayomi.tachidesk.manga.impl.util.source.StubSource
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaUserTable
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.createChapters
import suwayomi.tachidesk.test.createLibraryManga
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MissingChaptersTest : ApplicationTest() {
    private class FakeSource(
        id: Long,
    ) : StubSource(id) {
        val searchTerms = mutableListOf<String>()

        override suspend fun getSearchManga(
            page: Int,
            query: String,
            filters: FilterList,
        ): MangasPage {
            searchTerms += query
            // like a site that does not find titles with punctuation
            val titles = if ("-" in query) emptyList() else listOf("Something else", "My Love Story with Yamada kun at Lv999!")
            return MangasPage(
                titles.map { mangaTitle ->
                    SManga.create().apply {
                        title = mangaTitle
                        url = mangaTitle
                    }
                },
                false,
            )
        }

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate =
            SMangaUpdate(
                manga,
                listOf(5f, 4f, 2.5f, 2f, 2f, 1f).mapIndexed { index, number ->
                    SChapter.create().apply {
                        url = "$index"
                        name = "Chapter $number"
                        chapter_number = number
                    }
                },
            )
    }

    @Test
    fun findsTheSameGapsAsTheWebUI() {
        assertEquals(listOf(1, 2, 5), MissingChapters.getMissingNumbers(listOf(6f, 4f, 3.5f, -1f)))
        assertEquals(emptyList(), MissingChapters.getMissingNumbers(listOf(0f, 1f, 2f)))
        assertEquals(emptyList(), MissingChapters.getMissingNumbers(emptyList()))
    }

    @Test
    fun comparesTitles() {
        assertEquals(1.0, MissingChapters.getTitleSimilarity("L’Été du Roi", "l'ete du roi !"))
        assertEquals(1.0, MissingChapters.getTitleSimilarity("Yamada-kun", "Yamadakun"))
        assertEquals(1.0, MissingChapters.getTitleSimilarity("山田くん", "山田くん"))
        assertTrue(MissingChapters.getTitleSimilarity("Love Story", "Love Hotel Nights") < 0.75)
        assertEquals(0.0, MissingChapters.getTitleSimilarity("...", "..."))
    }

    @Test
    fun findsAndDownloadsMissingChapters() {
        val mangaId = createLibraryManga("My Love Story with Yamada-kun at Lv999")
        createChapters(mangaId, 1, read = false, start = 3)
        transaction { ChapterTable.update({ ChapterTable.manga eq mangaId }) { it[chapter_number] = 3f } }
        val source = FakeSource(SOURCE_ID)
        GetSource.registerSource(SOURCE_ID to source)
        mockkObject(DownloadManager)
        try {
            every { DownloadManager.enqueue(any<Int>(), any()) } returns emptyList()

            val match = runBlocking { MissingChapters.search(mangaId, SOURCE_ID) }.single()
            assertEquals(listOf("My Love Story with Yamada-kun at Lv999", "my love story"), source.searchTerms)
            assertEquals("My Love Story with Yamada kun at Lv999!", match.title)
            // chapter 3 exists, and the ones after it are not known to be missing
            assertEquals(listOf(1f, 2f, 2.5f), match.chapters.map { it.number })

            val chapterIds = match.chapters.map { it.id }
            MissingChapters.download(1, chapterIds)
            verify { DownloadManager.enqueue(1, chapterIds) }
            assertTrue(
                transaction {
                    MangaUserTable
                        .selectAll()
                        .where { (MangaUserTable.manga eq match.mangaId) and (MangaUserTable.inLibrary eq true) }
                        .any()
                },
            )
        } finally {
            unmockkObject(DownloadManager)
            GetSource.unregisterSource(SOURCE_ID)
        }
    }

    private companion object {
        const val SOURCE_ID = 4242L
    }
}
