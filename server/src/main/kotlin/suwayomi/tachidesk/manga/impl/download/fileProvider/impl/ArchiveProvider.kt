package suwayomi.tachidesk.manga.impl.download.fileProvider.impl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import suwayomi.tachidesk.manga.impl.download.fileProvider.ChaptersFilesProvider
import suwayomi.tachidesk.manga.impl.download.fileProvider.FileType
import suwayomi.tachidesk.manga.impl.util.getChapterCachePath
import suwayomi.tachidesk.manga.impl.util.getChapterCbzPath
import suwayomi.tachidesk.manga.impl.util.getChapterDownloadPath
import suwayomi.tachidesk.manga.impl.util.getMangaDownloadDir
import suwayomi.tachidesk.manga.impl.util.storage.FileDeletionHelper
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.server.ApplicationDirs
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.util.zip.Deflater

private val applicationDirs: ApplicationDirs by injectLazy()

class ArchiveProvider(
    mangaId: Int,
    chapterId: Int,
) : ChaptersFilesProvider<FileType.ZipFile>(mangaId, chapterId) {
    override suspend fun getImageFiles(): List<FileType.ZipFile> {
        val cbzPath = getChapterCbzPath(mangaId, chapterId)
        return try {
            ZipFile.builder().setFile(cbzPath).get().use { zipFile ->
                zipFile.entries
                    .toList()
                    .filter { !it.isDirectory }
                    .map { FileType.ZipFile(it) }
            }
        } catch (e: NoSuchFileException) {
            // "no download present" should throw NoSuchElementException
            throw NoSuchElementException("CBZ archive does not exist", e)
        }
    }

    override suspend fun getImageInputStream(image: FileType.ZipFile): InputStream {
        val zipFile = ZipFile.builder().setFile(getChapterCbzPath(mangaId, chapterId)).get()
        return try {
            // closing the stream of an entry does not close the archive
            object : FilterInputStream(zipFile.getInputStream(image.entry)) {
                override fun close() = zipFile.use { super.close() }
            }
        } catch (e: Throwable) {
            zipFile.close()
            throw e
        }
    }

    override suspend fun extractExistingDownload() {
        val outputFile = File(getChapterCbzPath(mangaId, chapterId))
        val chapterDownloadFolder = File(getChapterDownloadPath(mangaId, chapterId))

        if (!outputFile.exists()) {
            return
        }

        extractCbzFile(outputFile, chapterDownloadFolder)
    }

    override suspend fun handleSuccessfulDownload() {
        val mangaDownloadFolder = File(getMangaDownloadDir(mangaId))
        val outputFile = File(getChapterCbzPath(mangaId, chapterId))
        val chapterCacheFolder = File(getChapterCachePath(mangaId, chapterId))

        withContext(Dispatchers.IO) {
            mangaDownloadFolder.mkdirs()
            outputFile.createNewFile()
        }

        ZipArchiveOutputStream(outputFile.outputStream()).use { zipOut ->
            zipOut.setMethod(ZipArchiveOutputStream.DEFLATED)
            zipOut.setLevel(Deflater.DEFAULT_COMPRESSION)
            if (chapterCacheFolder.isDirectory) {
                chapterCacheFolder.listFiles()?.sortedBy { it.name }?.forEach {
                    val entry = ZipArchiveEntry(it.name)
                    entry.time = 0L
                    try {
                        zipOut.putArchiveEntry(entry)
                        it.inputStream().use { inputStream ->
                            inputStream.copyTo(zipOut)
                        }
                    } finally {
                        zipOut.closeArchiveEntry()
                    }
                }
            }
        }

        if (chapterCacheFolder.exists() && chapterCacheFolder.isDirectory) {
            chapterCacheFolder.deleteRecursively()
        }
    }

    override suspend fun replaceImages(newImages: Map<String, Pair<String, ByteArray>>) {
        val cbzFile = File(getChapterCbzPath(mangaId, chapterId))
        withContext(Dispatchers.IO) {
            // the download must not get lost if this gets interrupted
            val tempFile = File.createTempFile(cbzFile.name, ".tmp", cbzFile.parentFile)
            try {
                ZipFile.builder().setFile(cbzFile).get().use { zipFile ->
                    ZipArchiveOutputStream(tempFile.outputStream().buffered()).use { zipOut ->
                        zipOut.setMethod(ZipArchiveOutputStream.DEFLATED)
                        zipOut.setLevel(Deflater.DEFAULT_COMPRESSION)
                        zipFile.entries.asSequence().filter { !it.isDirectory }.forEach { oldEntry ->
                            val newImage = newImages[oldEntry.name]
                            val entry = ZipArchiveEntry(newImage?.first ?: oldEntry.name)
                            entry.time = 0L
                            zipOut.putArchiveEntry(entry)
                            (newImage?.second?.inputStream() ?: zipFile.getInputStream(oldEntry)).use { it.copyTo(zipOut) }
                            zipOut.closeArchiveEntry()
                        }
                    }
                }
                Files.move(tempFile.toPath(), cbzFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                tempFile.delete()
            }
        }
    }

    override suspend fun replaceDownload(newFolder: File) {
        val cbzFile = File(getChapterCbzPath(mangaId, chapterId))
        withContext(Dispatchers.IO) {
            val tempFile = File.createTempFile(cbzFile.name, ".tmp", cbzFile.parentFile)
            try {
                FolderProvider.writeArchive(newFolder, tempFile.outputStream().buffered())
                Files.move(tempFile.toPath(), cbzFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                tempFile.delete()
            }
        }
    }

    override suspend fun delete(): Boolean {
        val cbzFile = File(getChapterCbzPath(mangaId, chapterId))
        if (!cbzFile.exists()) {
            return true
        }

        val cbzDeleted = cbzFile.delete()
        if (cbzDeleted) {
            transaction {
                ChapterTable.update({ ChapterTable.id eq chapterId }) {
                    it[koreaderHash] = null
                }
            }
        }
        FileDeletionHelper.cleanupParentFoldersFor(cbzFile, applicationDirs.mangaDownloadsRoot)
        return cbzDeleted
    }

    override suspend fun getAsArchiveStream(): Pair<InputStream, Long> {
        val cbzFile =
            File(getChapterCbzPath(mangaId, chapterId))
                .takeIf { it.exists() }
                ?: throw IllegalArgumentException("CBZ file not found for chapter ID: $chapterId (Manga ID: $mangaId)")

        return cbzFile.inputStream() to cbzFile.length()
    }

    override suspend fun getArchiveSize(): Long {
        val cbzFile = File(getChapterCbzPath(mangaId, chapterId))
        return if (cbzFile.exists()) cbzFile.length() else 0L
    }

    private fun extractCbzFile(
        cbzFile: File,
        chapterFolder: File,
    ) {
        if (!chapterFolder.exists()) chapterFolder.mkdirs()
        ZipArchiveInputStream(cbzFile.inputStream()).use { zipInputStream ->
            var zipEntry = zipInputStream.nextEntry
            while (zipEntry != null) {
                val file = File(chapterFolder, zipEntry.name)
                if (!file.exists()) {
                    file.parentFile.mkdirs()
                    file.createNewFile()
                }
                file.outputStream().use { outputStream ->
                    zipInputStream.copyTo(outputStream)
                }
                zipEntry = zipInputStream.nextEntry
            }
        }
        cbzFile.delete()
    }
}
