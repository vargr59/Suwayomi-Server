package suwayomi.tachidesk.manga.impl.download

import eu.kanade.tachiyomi.source.model.MangasPage
import io.github.oshai.kotlinlogging.KotlinLogging
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.upsert
import suwayomi.tachidesk.manga.impl.Library
import suwayomi.tachidesk.manga.impl.Manga
import suwayomi.tachidesk.manga.impl.MangaList.insertOrUpdate
import suwayomi.tachidesk.manga.impl.util.source.GetSource.getSourceOrNull
import suwayomi.tachidesk.manga.model.table.CategoryMangaTable
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.ChapterUserTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.SourceTable

private val logger = KotlinLogging.logger {}

object DownloadSourceFallback {
    data class FallbackResult(
        val newMangaId: Int,
        val newSourceId: Long,
        val chapterMapping: Map<Int, Int>,
    )

    suspend fun findAlternativeSource(
        mangaId: Int,
        failedSourceId: Long,
        failedChapterIds: List<Int>,
    ): FallbackResult? {
        val mangaTitle =
            transaction {
                MangaTable
                    .select(MangaTable.title)
                    .where { MangaTable.id eq mangaId }
                    .firstOrNull()
                    ?.get(MangaTable.title)
            } ?: return null

        val failedChapters =
            transaction {
                ChapterTable
                    .selectAll()
                    .where { ChapterTable.id inList failedChapterIds }
                    .map { it[ChapterTable.chapter_number] to it[ChapterTable.id].value }
            }

        val sourceLang =
            transaction {
                SourceTable
                    .select(SourceTable.lang)
                    .where { SourceTable.id eq failedSourceId }
                    .firstOrNull()
                    ?.get(SourceTable.lang)
            }

        val candidateSources =
            transaction {
                SourceTable
                    .selectAll()
                    .where {
                        (SourceTable.id neq failedSourceId) and
                            if (sourceLang != null) SourceTable.lang eq sourceLang else SourceTable.id neq failedSourceId
                    }.map { it[SourceTable.id].value }
            }

        logger.info { "Searching for '$mangaTitle' on ${candidateSources.size} alternative sources" }

        for (altSourceId in candidateSources) {
            try {
                val source = getSourceOrNull(altSourceId) ?: continue
                val searchResult = source.getSearchManga(1, mangaTitle, source.getFilterList())

                val match =
                    searchResult.mangas.firstOrNull { sManga ->
                        sManga.title.equals(mangaTitle, ignoreCase = true) ||
                            normalizeTitle(sManga.title) == normalizeTitle(mangaTitle)
                    } ?: continue

                logger.info { "Found match on source $altSourceId: '${match.title}'" }

                val mangaPage = MangasPage(listOf(match), false)
                val newMangaIds = mangaPage.insertOrUpdate(altSourceId)
                val newMangaId = newMangaIds.firstOrNull() ?: continue

                Manga.updateMangaAndChapters(newMangaId, updateManga = true, updateChapters = true)

                val chapterMapping = mutableMapOf<Int, Int>()
                transaction {
                    val existingChapters =
                        ChapterTable
                            .selectAll()
                            .where { ChapterTable.manga eq newMangaId }
                            .map { it[ChapterTable.chapter_number] to it[ChapterTable.id].value }
                            .toMap()

                    for ((chapterNum, oldChapterId) in failedChapters) {
                        val newChapterId = existingChapters[chapterNum]
                        if (newChapterId != null) {
                            chapterMapping[oldChapterId] = newChapterId
                        }
                    }
                }

                if (chapterMapping.isNotEmpty()) {
                    return FallbackResult(
                        newMangaId = newMangaId,
                        newSourceId = altSourceId,
                        chapterMapping = chapterMapping,
                    )
                }
            } catch (e: Exception) {
                logger.debug(e) { "Failed to search on source $altSourceId" }
                continue
            }
        }

        logger.info { "No alternative source found for '$mangaTitle'" }
        return null
    }

    fun migrateLibraryEntry(
        userId: Int,
        oldMangaId: Int,
        newMangaId: Int,
    ) {
        val categories =
            transaction {
                CategoryMangaTable
                    .selectAll()
                    .where { CategoryMangaTable.manga eq oldMangaId and (CategoryMangaTable.user eq userId) }
                    .map { it[CategoryMangaTable.category].value }
            }

        Library.addMangaToLibrary(userId, newMangaId)

        transaction {
            for (categoryId in categories) {
                CategoryMangaTable.upsert(CategoryMangaTable.manga, CategoryMangaTable.category) {
                    it[CategoryMangaTable.category] = categoryId
                    it[CategoryMangaTable.manga] = newMangaId
                    it[CategoryMangaTable.user] = userId
                }
            }
        }

        Library.removeMangaFromLibrary(userId, oldMangaId)

        logger.info { "Migrated library entry from manga $oldMangaId to $newMangaId for user $userId" }
    }

    fun transferReadProgress(
        userId: Int,
        oldChapterId: Int,
        newChapterId: Int,
    ) {
        transaction {
            val oldProgress =
                ChapterUserTable
                    .selectAll()
                    .where {
                        (ChapterUserTable.chapter eq oldChapterId) and
                            (ChapterUserTable.user eq userId)
                    }.firstOrNull()

            if (oldProgress != null) {
                ChapterUserTable.upsert(
                    ChapterUserTable.chapter,
                    ChapterUserTable.user,
                ) {
                    it[ChapterUserTable.chapter] = newChapterId
                    it[ChapterUserTable.user] = userId
                    it[ChapterUserTable.isRead] = oldProgress[ChapterUserTable.isRead]
                    it[ChapterUserTable.lastPageRead] = oldProgress[ChapterUserTable.lastPageRead]
                    it[ChapterUserTable.isBookmarked] = oldProgress[ChapterUserTable.isBookmarked]
                }
            }
        }
    }

    private fun normalizeTitle(title: String): String =
        title
            .lowercase()
            .replace(Regex("[^a-z0-9]"), "")
}
