package suwayomi.tachidesk.manga.impl.download.fileProvider

import eu.kanade.tachiyomi.source.local.metadata.COMIC_INFO_FILE
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.withContext
import libcore.net.MimeUtils
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import suwayomi.tachidesk.manga.impl.Page
import suwayomi.tachidesk.manga.impl.chapter.getChapterDownloadReady
import suwayomi.tachidesk.manga.impl.chapter.restoreChapterPageList
import suwayomi.tachidesk.manga.impl.chapter.saveChapterPageList
import suwayomi.tachidesk.manga.impl.download.model.DownloadQueueItem
import suwayomi.tachidesk.manga.impl.util.KoreaderHelper
import suwayomi.tachidesk.manga.impl.util.createComicInfoFile
import suwayomi.tachidesk.manga.impl.util.getChapterCachePath
import suwayomi.tachidesk.manga.impl.util.getChapterCbzPath
import suwayomi.tachidesk.manga.impl.util.getChapterDownloadPath
import suwayomi.tachidesk.manga.impl.util.storage.ImageResponse
import suwayomi.tachidesk.manga.impl.util.storage.ImageUtil
import suwayomi.tachidesk.manga.impl.util.storage.NoImageException
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import eu.kanade.tachiyomi.source.model.Page as SourcePage

sealed class FileType {
    data class RegularFile(
        val file: File,
    ) : FileType()

    data class ZipFile(
        val entry: ZipArchiveEntry,
    ) : FileType()

    fun getName(): String =
        when (this) {
            is RegularFile -> {
                this.file.name
            }

            is ZipFile -> {
                this.entry.name
            }
        }

    fun getExtension(): String =
        when (this) {
            is RegularFile -> {
                this.file.extension
            }

            is ZipFile -> {
                this.entry.name.substringAfterLast(".")
            }
        }

    fun getSize(): Long =
        when (this) {
            is RegularFile -> {
                this.file.length()
            }

            is ZipFile -> {
                this.entry.size
            }
        }
}

/*
* Base class for downloaded chapter files provider, example: Folder, Archive
*/
abstract class ChaptersFilesProvider<Type : FileType>(
    val mangaId: Int,
    val chapterId: Int,
) : DownloadedFilesProvider {
    protected val logger = KotlinLogging.logger {}

    protected abstract suspend fun getImageFiles(): List<Type>

    protected abstract suspend fun getImageInputStream(image: Type): InputStream

    suspend fun getImageImpl(index: Int): Pair<InputStream, String> {
        val images = getImageFiles().filter { it.getName() != COMIC_INFO_FILE }.sortedBy { it.getName() }

        if (images.isEmpty()) {
            throw NoSuchElementException("no downloaded images found")
        }

        val image = images[index]
        val imageFileType = image.getExtension()

        val stream = getImageInputStream(image).buffered()
        stream.mark(1)
        if (stream.read() == -1) {
            stream.close()
            throw IOException("${image.getName()} is empty")
        }
        stream.reset()

        return Pair(stream, MimeUtils.guessMimeTypeFromExtension(imageFileType) ?: "image/$imageFileType")
    }

    suspend fun getImageCount(): Int = getImageFiles().filter { it.getName() != COMIC_INFO_FILE }.size

    override suspend fun getImage(): RetrieveFile1Args<Int> = RetrieveFile1Args(::getImageImpl)

    /**
     * Extract the existing download to the base download folder (see [getChapterDownloadPath])
     */
    protected abstract suspend fun extractExistingDownload()

    protected abstract suspend fun handleSuccessfulDownload()

    @OptIn(FlowPreview::class)
    private suspend fun downloadImpl(
        download: DownloadQueueItem,
        scope: CoroutineScope,
        step: suspend (DownloadQueueItem?, Boolean) -> Unit,
    ): Boolean {
        val existingDownloadPageCount =
            try {
                getImageCount()
            } catch (_: Exception) {
                0
            }
        val pageCount = download.pageCount

        check(pageCount > 0) { "pageCount must be greater than 0 - ChapterForDownload#getChapterDownloadReady not called" }
        check(existingDownloadPageCount == 0 || existingDownloadPageCount == pageCount) {
            "existingDownloadPageCount must be 0 or equal to pageCount - ChapterForDownload#getChapterDownloadReady not called"
        }

        val doesUnrecognizedDownloadExist = existingDownloadPageCount == pageCount
        if (doesUnrecognizedDownloadExist) {
            download.progress = 1f
            step(download, false)

            return true
        }

        extractExistingDownload()

        val finalDownloadFolder = getChapterDownloadPath(mangaId, chapterId)

        val cacheChapterDir = getChapterCachePath(mangaId, chapterId)
        val downloadCacheFolder = File(cacheChapterDir)
        downloadCacheFolder.mkdirs()

        for (pageNum in 0 until pageCount) {
            var pageProgressJob: Job? = null
            val fileName = Page.getPageName(pageNum, pageCount) // might have to change this to index stored in database

            val pageExistsInFinalDownloadFolder = ImageResponse.findSavedImage(finalDownloadFolder, fileName) != null
            val pageExistsInCacheDownloadFolder = ImageResponse.findSavedImage(cacheChapterDir, fileName) != null

            val doesPageAlreadyExist = pageExistsInFinalDownloadFolder || pageExistsInCacheDownloadFolder
            if (doesPageAlreadyExist) {
                continue
            }

            try {
                Page
                    .getPageImageDownload(
                        mangaId = download.mangaId,
                        chapterId = download.chapterId,
                        index = pageNum,
                        downloadCacheFolder,
                        fileName,
                    ) { flow ->
                        pageProgressJob =
                            flow
                                .sample(100)
                                .distinctUntilChanged()
                                .onEach {
                                    download.progress = (pageNum.toFloat() + (it.toFloat() * 0.01f)) / pageCount
                                    step(
                                        null,
                                        false,
                                    ) // don't throw on canceled download here since we can't do anything
                                }.launchIn(scope)
                    }
            } catch (e: NoImageException) {
                // some sources never send an image for certain pages, these must not block the whole chapter
                // the empty file keeps the page numbers, the page gets fetched from the source again when it is needed
                logger.warn(e) { "No image for page ${pageNum + 1}/$pageCount of chapter $chapterId (manga $mangaId)" }
                File(downloadCacheFolder, "$fileName.jpg").createNewFile()
            } finally {
                // always cancel the page progress job even if it throws an exception to avoid memory leaks
                pageProgressJob?.cancel()
            }
            // TODO: retry on error with 2,4,8 seconds of wait
            download.progress = ((pageNum + 1).toFloat()) / pageCount
            step(download, false)
        }

        createComicInfoFile(
            downloadCacheFolder.toPath(),
            transaction {
                MangaTable.selectAll().where { MangaTable.id eq mangaId }.first()
            },
            transaction {
                ChapterTable.selectAll().where { ChapterTable.id eq chapterId }.first()
            },
        )

        handleSuccessfulDownload()

        // Calculate and save Koreader hash for CBZ files
        val koreaderHash = getCbzKoreaderHash()
        if (koreaderHash != null) {
            saveKoreaderHash(koreaderHash)
        }

        File(cacheChapterDir).deleteRecursively()

        return true
    }

    private suspend fun getCbzKoreaderHash(): String? =
        File(getChapterCbzPath(mangaId, chapterId)).takeIf { it.exists() }?.let { KoreaderHelper.hashContents(it.inputStream()) }

    private fun saveKoreaderHash(koreaderHash: String?) {
        transaction {
            ChapterTable.update({ ChapterTable.id eq chapterId }) {
                it[ChapterTable.koreaderHash] = koreaderHash
            }
        }
    }

    /** Whether the download has empty files for pages the source did not send. */
    suspend fun hasMissingPages(): Boolean = getImageFiles().any { it.getName() != COMIC_INFO_FILE && it.getSize() == 0L }

    /**
     * Replaces the empty files of the download, for which the source did not send an image, with the images of the source.
     * If the number of pages of the source changed, the whole download gets replaced.
     *
     * @param onPage gets the number of a missing page before it is fetched, and the number of pages
     * @return the number of replaced files
     * @throws IOException if the source still has no image for a page, the other pages are replaced nevertheless unless
     *  the number of pages changed
     */
    suspend fun repair(onPage: (page: Int, pageCount: Int) -> Unit): Int {
        val images = getImageFiles().filter { it.getName() != COMIC_INFO_FILE }.sortedBy { it.getName() }
        if (images.none { it.getSize() == 0L }) return 0
        val newPages = restoreChapterPageList(mangaId, chapterId, images.size)
        if (newPages != null) {
            // the source could have sent an incomplete list, no image must get lost
            if (newPages.size < images.count { it.getSize() != 0L }) {
                throw IOException("The download has ${images.size} pages but the source has ${newPages.size}")
            }
            replaceDownload(newPages, images.size, onPage)
            return newPages.size
        }

        var error: Exception? = null
        val missingPages = mutableListOf<Int>()
        val newImages = mutableMapOf<String, Pair<String, ByteArray>>()
        images.forEachIndexed { index, image ->
            if (image.getSize() != 0L) return@forEachIndexed
            onPage(index + 1, images.size)
            try {
                val bytes = Page.getPageImage(mangaId, chapterId, index = index).first.use { it.readBytes() }
                val extension =
                    ImageUtil.findImageType(bytes.inputStream())?.extension ?: throw NoImageException("The source did not send an image")
                newImages[image.getName()] = "${image.getName().substringBeforeLast(".")}.$extension" to bytes
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e
                missingPages += index + 1
            }
        }

        if (newImages.isNotEmpty()) {
            replaceImages(newImages)
            saveKoreaderHash(getCbzKoreaderHash())
        }
        if (missingPages.isNotEmpty()) {
            throw IOException("Pages $missingPages of ${images.size} are missing: ${error?.message}", error)
        }
        return newImages.size
    }

    /** The existing download only changes once all pages are there. */
    private suspend fun replaceDownload(
        pages: List<SourcePage>,
        oldPageCount: Int,
        onPage: (page: Int, pageCount: Int) -> Unit,
    ) {
        val folder = withContext(Dispatchers.IO) { Files.createTempDirectory("chapter-$chapterId-") }.toFile()
        try {
            pages.forEachIndexed { index, page ->
                onPage(index + 1, pages.size)
                try {
                    Page.fetchPageImage(mangaId, page, pages.size, folder)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw IOException(
                        "The source has ${pages.size} pages instead of $oldPageCount, page ${index + 1} is missing: ${e.message}",
                        e,
                    )
                }
            }
            createComicInfoFile(
                folder.toPath(),
                transaction { MangaTable.selectAll().where { MangaTable.id eq mangaId }.first() },
                transaction { ChapterTable.selectAll().where { ChapterTable.id eq chapterId }.first() },
            )

            logger.info {
                "Replacing the download of chapter $chapterId (manga $mangaId), it has ${pages.size} instead of $oldPageCount pages"
            }
            replaceDownload(folder)
            saveChapterPageList(chapterId, pages)
            saveKoreaderHash(getCbzKoreaderHash())
            File(getChapterCachePath(mangaId, chapterId)).deleteRecursively()
        } finally {
            folder.deleteRecursively()
        }
    }

    /** @param newFolder has all files of the new download */
    protected abstract suspend fun replaceDownload(newFolder: File)

    /** @param newImages the name and content of the new files by the name of the file they replace */
    protected abstract suspend fun replaceImages(newImages: Map<String, Pair<String, ByteArray>>)

    /**
     * This function should never be called without calling [getChapterDownloadReady] beforehand.
     */
    override fun download(): FileDownload3Args<DownloadQueueItem, CoroutineScope, suspend (DownloadQueueItem?, Boolean) -> Unit> =
        FileDownload3Args(::downloadImpl)

    abstract override suspend fun delete(): Boolean

    abstract suspend fun getAsArchiveStream(): Pair<InputStream, Long>

    abstract suspend fun getArchiveSize(): Long
}
