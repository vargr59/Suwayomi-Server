package suwayomi.tachidesk.manga.impl.util

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import eu.kanade.tachiyomi.util.lang.withIOContext
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction
import suwayomi.tachidesk.manga.impl.util.source.GetSource
import suwayomi.tachidesk.manga.model.dataclass.ChapterDataClass
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.MangaUserTable
import suwayomi.tachidesk.server.ApplicationDirs
import suwayomi.tachidesk.server.serverConfig
import uy.kohesive.injekt.injectLazy
import xyz.nulldev.androidcompat.util.SafePath
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.Path
import kotlin.io.path.moveTo
import kotlin.io.path.notExists

private val applicationDirs: ApplicationDirs by injectLazy()

private val logger = KotlinLogging.logger { }

private fun getMangaDir(
    title: String,
    sourceName: String,
): String {
    val sourceDir = SafePath.buildValidFilename(sourceName)
    val mangaDir = SafePath.buildValidFilename(title)

    return "$sourceDir/$mangaDir"
}

private suspend fun getMangaDir(mangaId: Int): String =
    suspendTransaction {
        val mangaEntry = MangaTable.selectAll().where { MangaTable.id eq mangaId }.first()
        val source = GetSource.getSourceOrStub(mangaEntry[MangaTable.sourceReference])

        getMangaDir(mangaEntry[MangaTable.title], source.toString())
    }

private fun getChapterDirName(
    title: String,
    scanlator: String?,
): String =
    SafePath.buildValidFilename(
        when {
            scanlator != null -> "${scanlator}_$title"
            else -> title
        },
    )

/** The title of the manga gets shortened if the name would be too long, the chapters must keep different names. */
internal fun getPdfFileName(
    mangaTitle: String,
    title: String,
    scanlator: String?,
): String {
    val scanlatorSuffix = if (scanlator.isNullOrBlank()) "" else " [${scanlator.trim()}]"
    val chapterName = SafePath.buildValidFilename(title.trim() + scanlatorSuffix)
    var shortTitle = mangaTitle.trim()
    while (shortTitle.isNotEmpty() && "$shortTitle - $chapterName".toByteArray().size > MAX_PDF_NAME_BYTES) {
        shortTitle = shortTitle.substring(0, shortTitle.offsetByCodePoints(shortTitle.length, -1)).trim()
    }
    val prefix = if (shortTitle.isEmpty()) "" else "$shortTitle - "
    return SafePath.buildValidFilename(prefix + chapterName) + ".pdf"
}

private const val MAX_PDF_NAME_BYTES = 200

/** The name that previous versions used */
private fun getLegacyPdfFileName(
    title: String,
    scanlator: String?,
): String = getChapterDirName(title, scanlator) + ".pdf"

private suspend fun getChapterDir(
    mangaId: Int,
    title: String,
    scanlator: String?,
): String = getMangaDir(mangaId) + "/" + getChapterDirName(title, scanlator)

private suspend fun getChapterDir(
    mangaId: Int,
    chapterId: Int,
): String =
    suspendTransaction {
        val chapterEntry = ChapterTable.selectAll().where { ChapterTable.id eq chapterId }.first()

        // Get manga directory and combine with chapter directory
        // Note: This creates a nested transaction, but Exposed handles this with useNestedTransactions=true
        getChapterDir(mangaId, chapterEntry[ChapterTable.name], chapterEntry[ChapterTable.scanlator])
    }

fun getThumbnailDownloadPath(mangaId: Int): String = applicationDirs.thumbnailDownloadsRoot + "/$mangaId"

fun getMangaDownloadDir(
    title: String,
    sourceName: String,
): String = applicationDirs.mangaDownloadsRoot + "/" + getMangaDir(title, sourceName)

suspend fun getMangaDownloadDir(mangaId: Int): String = applicationDirs.mangaDownloadsRoot + "/" + getMangaDir(mangaId)

/** A custom folder has no folders for the sources, [dir] starts with the one of the source. */
private fun getPdfPath(dir: String): String {
    val customPath = serverConfig.pdfDownloadsPath.value
    return if (customPath.isBlank()) "${applicationDirs.mangaPdfRoot}/$dir" else "$customPath/${dir.substringAfter("/")}"
}

private fun getMangaPdfDir(
    title: String,
    sourceName: String,
): String = getPdfPath(getMangaDir(title, sourceName))

fun getMangaCacheDir(
    title: String,
    sourceName: String,
): String = applicationDirs.tempMangaCacheRoot + "/" + getMangaDir(title, sourceName)

suspend fun getChapterDownloadPath(
    mangaId: Int,
    title: String,
    scanlator: String?,
): String = applicationDirs.mangaDownloadsRoot + "/" + getChapterDir(mangaId, title, scanlator)

suspend fun getChapterDownloadPath(
    mangaId: Int,
    chapterId: Int,
): String = applicationDirs.mangaDownloadsRoot + "/" + getChapterDir(mangaId, chapterId)

suspend fun getChapterCbzPath(
    mangaId: Int,
    title: String,
    scanlator: String?,
): String = getChapterDownloadPath(mangaId, title, scanlator) + ".cbz"

suspend fun getChapterCbzPath(
    mangaId: Int,
    chapterId: Int,
): String = getChapterDownloadPath(mangaId, chapterId) + ".cbz"

suspend fun getChapterPdfPath(
    mangaId: Int,
    title: String,
    scanlator: String?,
): String =
    suspendTransaction {
        val mangaTitle = MangaTable.selectAll().where { MangaTable.id eq mangaId }.first()[MangaTable.title]
        getPdfPath(getMangaDir(mangaId)) + "/" + getPdfFileName(mangaTitle, title, scanlator)
    }

suspend fun getChapterPdfPath(
    mangaId: Int,
    chapterId: Int,
): String =
    suspendTransaction {
        val chapterEntry = ChapterTable.selectAll().where { ChapterTable.id eq chapterId }.first()
        getChapterPdfPath(mangaId, chapterEntry[ChapterTable.name], chapterEntry[ChapterTable.scanlator])
    }

suspend fun getChapterCachePath(
    mangaId: Int,
    title: String,
    scanlator: String?,
): String = applicationDirs.tempMangaCacheRoot + "/" + getChapterDir(mangaId, title, scanlator)

suspend fun getChapterCachePath(
    mangaId: Int,
    chapterId: Int,
): String = applicationDirs.tempMangaCacheRoot + "/" + getChapterDir(mangaId, chapterId)

private fun updateDir(
    currentDir: String,
    newDir: String,
): Boolean {
    val currentDirPath = Path(currentDir)
    val newDirPath = Path(newDir)

    if (currentDirPath.notExists()) {
        return true
    }

    return try {
        currentDirPath.moveTo(newDirPath)

        if (newDirPath.notExists()) {
            return false
        }

        return true
    } catch (e: Exception) {
        logger.error(e) { "updateDownloadDir: failed to rename download folder from \"$currentDir\" to \"$newDir\"" }
        false
    }
}

private fun updateDownloadDir(
    currentDownloadDir: String,
    newDownloadDir: String,
    currentCacheDir: String,
    newCacheDir: String,
): Boolean {
    val renamed = updateDir(currentDownloadDir, newDownloadDir)

    val tryToKeepCachedFilesUsable = renamed
    if (tryToKeepCachedFilesUsable) {
        updateDir(currentCacheDir, newCacheDir)
    }

    return renamed
}

private val mutexByManga = ConcurrentHashMap<Int, Mutex>()

suspend fun updateChapterDownloadDir(
    oldChapter: ChapterDataClass,
    newChapter: ChapterDataClass,
): Boolean {
    if (oldChapter.mangaId != newChapter.mangaId) {
        return false
    }

    return mutexByManga.getOrPut(oldChapter.mangaId) { Mutex() }.withLock {
        val currentDownloadDir = getChapterDownloadPath(oldChapter.mangaId, oldChapter.name, oldChapter.scanlator)
        val newDownloadDir = getChapterDownloadPath(oldChapter.mangaId, newChapter.name, newChapter.scanlator)
        val currentDownloadCbz = getChapterCbzPath(oldChapter.mangaId, oldChapter.name, oldChapter.scanlator)
        val newDownloadCbz = getChapterCbzPath(oldChapter.mangaId, newChapter.name, newChapter.scanlator)

        val currentPdf = getChapterPdfPath(oldChapter.mangaId, oldChapter.name, oldChapter.scanlator)
        val newPdf = getChapterPdfPath(oldChapter.mangaId, newChapter.name, newChapter.scanlator)

        val currentCacheDir = getChapterCachePath(oldChapter.mangaId, oldChapter.name, oldChapter.scanlator)
        val newCacheDir = getChapterCachePath(oldChapter.mangaId, newChapter.name, newChapter.scanlator)

        withIOContext {
            val dirRename = updateDownloadDir(currentDownloadDir, newDownloadDir, currentCacheDir, newCacheDir)
            val cbzRename = updateDownloadDir(currentDownloadCbz, newDownloadCbz, currentCacheDir, newCacheDir)

            updateDir(currentPdf, newPdf)

            dirRename && cbzRename
        }
    }
}

/** The current and the previous names of the PDFs of all chapters */
private suspend fun getPdfFileNames(
    mangaId: Int,
    title: String,
    newTitle: String,
): List<Pair<String, String>> =
    suspendTransaction {
        ChapterTable
            .select(ChapterTable.name, ChapterTable.scanlator)
            .where { ChapterTable.manga eq mangaId }
            .flatMap {
                val name = it[ChapterTable.name]
                val scanlator = it[ChapterTable.scanlator]
                val newFileName = getPdfFileName(newTitle, name, scanlator)
                listOf(
                    getPdfFileName(title, name, scanlator) to newFileName,
                    getLegacyPdfFileName(name, scanlator) to newFileName,
                )
            }.distinct()
    }

/** A custom folder can be shared with other sources and other files, so that only the PDFs of the manga are moved. */
private suspend fun movePdfs(
    mangaId: Int,
    title: String,
    newTitle: String,
    currentDir: File,
    newDir: File,
) {
    if (!currentDir.exists()) {
        return
    }

    newDir.mkdirs()
    getPdfFileNames(mangaId, title, newTitle).forEach { (fileName, newFileName) ->
        val newFile = File(newDir, newFileName)
        if (!newFile.exists()) updateDir(File(currentDir, fileName).path, newFile.path)
    }

    if (currentDir != newDir) {
        // only deletes empty folders
        currentDir.delete()
        newDir.delete()
    }
}

/** Previous versions saved the PDFs without the title of the manga in their name. */
suspend fun renameLegacyPdfs() {
    val mangas =
        suspendTransaction {
            MangaTable
                .select(MangaTable.id, MangaTable.title, MangaTable.sourceReference)
                .where {
                    MangaTable.id inSubQuery ChapterTable.select(ChapterTable.manga).where { ChapterTable.isDownloaded eq true } or
                        (MangaTable.id inSubQuery MangaUserTable.select(MangaUserTable.manga).where { MangaUserTable.inLibrary eq true })
                }.map { Triple(it[MangaTable.id].value, it[MangaTable.title], it[MangaTable.sourceReference]) }
        }
    withIOContext {
        mangas.groupBy { it.third }.forEach { (sourceId, sourceMangas) ->
            val sourceName = GetSource.getSourceOrStub(sourceId).toString()
            sourceMangas.forEach { (mangaId, title) ->
                mutexByManga.getOrPut(mangaId) { Mutex() }.withLock {
                    val dir = File(getMangaPdfDir(title, sourceName))
                    movePdfs(mangaId, title, title, dir, dir)
                }
            }
        }
    }
}

/** return value says if rename/move was successful */
suspend fun updateMangaDownloadDir(
    mangaId: Int,
    title: String,
    sourceName: String,
    newTitle: String,
): Boolean =
    mutexByManga.getOrPut(mangaId) { Mutex() }.withLock {
        val currentDownloadDir = getMangaDownloadDir(title, sourceName)
        val newDownloadDir = getMangaDownloadDir(newTitle, sourceName)

        val currentCacheDir = getMangaCacheDir(title, sourceName)
        val newCacheDir = getMangaCacheDir(newTitle, sourceName)

        withIOContext {
            val currentPdfDir = getMangaPdfDir(title, sourceName)
            val newPdfDir = getMangaPdfDir(newTitle, sourceName)
            if (serverConfig.pdfDownloadsPath.value.isBlank()) {
                // also keeps the PDFs of chapters that do not exist anymore
                updateDir(currentPdfDir, newPdfDir)
                movePdfs(mangaId, title, newTitle, File(newPdfDir), File(newPdfDir))
            } else {
                movePdfs(mangaId, title, newTitle, File(currentPdfDir), File(newPdfDir))
            }

            updateDownloadDir(currentDownloadDir, newDownloadDir, currentCacheDir, newCacheDir)
        }
    }
