package suwayomi.tachidesk.manga.impl.download

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import eu.kanade.tachiyomi.source.online.HttpSource
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.PDFRenderer
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.io.TempDir
import suwayomi.tachidesk.manga.impl.ChapterDownloadHelper
import suwayomi.tachidesk.manga.impl.Page
import suwayomi.tachidesk.manga.impl.download.model.DownloadQueueItem
import suwayomi.tachidesk.manga.impl.util.getChapterCachePath
import suwayomi.tachidesk.manga.impl.util.getChapterCbzPath
import suwayomi.tachidesk.manga.impl.util.getChapterDownloadPath
import suwayomi.tachidesk.manga.impl.util.getChapterPdfPath
import suwayomi.tachidesk.manga.impl.util.getPdfFileName
import suwayomi.tachidesk.manga.impl.util.lang.EMPTY
import suwayomi.tachidesk.manga.impl.util.renameLegacyPdfs
import suwayomi.tachidesk.manga.impl.util.source.GetSource
import suwayomi.tachidesk.manga.impl.util.storage.NoImageException
import suwayomi.tachidesk.manga.impl.util.updateMangaDownloadDir
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.PageTable
import suwayomi.tachidesk.server.serverConfig
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.createLibraryManga
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import eu.kanade.tachiyomi.source.model.Page as SourcePage

class ChapterPdfExporterTest : ApplicationTest() {
    @TempDir
    lateinit var dir: File

    @Test
    fun stacksAllPagesInOrderOnOnePage() =
        runTest {
            val pdf = File(dir, "chapter.pdf")
            ChapterPdfExporter.write(
                listOf(
                    { image(Color.RED, 100, 200, "jpg") },
                    { image(Color.BLUE, 200, 200, "png") },
                    { image(Color.GREEN, 200, 200, "webp") },
                ),
                pdf,
            )

            Loader.loadPDF(pdf).use { document ->
                assertEquals(1, document.numberOfPages)
                assertEquals(595f, document.getPage(0).mediaBox.width)
                assertEquals(595f * 4, document.getPage(0).mediaBox.height)

                val rendered = PDFRenderer(document).renderImage(0)
                assertTrue(Color(rendered.getRGB(300, 600)).run { red > 200 && blue < 50 })
                assertTrue(Color(rendered.getRGB(300, 1500)).run { blue > 200 && red < 50 })
                assertTrue(Color(rendered.getRGB(300, 2100)).run { green > 200 && blue < 50 })
            }
            assertContentEquals(arrayOf("chapter.pdf"), dir.list())
        }

    @Test
    fun keepsTheWidthOfLongChapters() =
        runTest {
            val pdf = File(dir, "chapter.pdf")
            ChapterPdfExporter.write(List(10) { { image(Color.RED, 100, 1000, "jpg") } }, pdf)

            Loader.loadPDF(pdf).use { document ->
                val page = document.getPage(0)
                assertEquals(59500f, page.mediaBox.height, 1f)
                assertEquals(595f, page.mediaBox.width)
                assertEquals(1f, page.userUnit)
            }
        }

    @Test
    fun keepsTheQualityOfTheImages() =
        runTest {
            val pdf = File(dir, "chapter.pdf")
            // thin colored lines get blurred if the colors are saved with half of the resolution
            val image = BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB)
            for (x in 0 until 64) for (y in 0 until 64) image.setRGB(x, y, if (x % 2 == 0) 0xff0000 else 0x0000ff)
            val images = listOf("png", "webp").map { format -> ByteArrayOutputStream().also { check(ImageIO.write(image, format, it)) } }
            ChapterPdfExporter.write(images.map { { it.toByteArray() } }, pdf)

            Loader.loadPDF(pdf).use { document ->
                val resources = document.getPage(0).resources
                val (png, webp) = resources.xObjectNames.map { (resources.getXObject(it) as PDImageXObject).image }
                for (x in 0 until 64) assertEquals(image.getRGB(x, 32), png.getRGB(x, 32))
                val decoded = ImageIO.read(images[1].toByteArray().inputStream())
                for (x in 0 until 64) {
                    val expected = Color(decoded.getRGB(x, 32))
                    val actual = Color(webp.getRGB(x, 32))
                    assertEquals(expected.red.toFloat(), actual.red.toFloat(), 24f)
                    assertEquals(expected.blue.toFloat(), actual.blue.toFloat(), 24f)
                }
            }
        }

    @Test
    fun namesPdfsAfterTheMangaAndTheChapter() {
        assertEquals("Title - Chapter 1.pdf", getPdfFileName("Title", "Chapter 1", null))
        assertEquals("Title - Chapter 1 [Group].pdf", getPdfFileName("Title", "Chapter 1", "Group"))
        assertEquals("A_B - Chapter 1_2.pdf", getPdfFileName("A/B", "Chapter 1:2", " "))
        val longName = getPdfFileName("é".repeat(300), "Chapter 12", null)
        assertTrue(longName.endsWith("é - Chapter 12.pdf"))
        assertTrue(longName.toByteArray().size < 220)
    }

    @Test
    fun leavesNoFileBehindWhenAPageIsNotAnImage() =
        runTest {
            assertFailsWith<IOException> {
                ChapterPdfExporter.write(listOf { "not an image".toByteArray() }, File(dir, "chapter.pdf"))
            }
            assertContentEquals(emptyArray(), dir.list())
        }

    @Test
    fun savesThePdfInThePdfFolderAndKeepsItOnRename() =
        runTest {
            val mangaId = createLibraryManga("PDF_EXPORT_TEST")
            val chapterId =
                transaction {
                    ChapterTable
                        .insertAndGetId {
                            it[url] = "1"
                            it[name] = "Chapter 1"
                            it[sourceOrder] = 1
                            it[manga] = mangaId
                            it[memo] = JsonObject.EMPTY
                        }.value
                }
            val chapterFolder = File(getChapterDownloadPath(mangaId, chapterId))
            val pdfFolder = chapterFolder.parentFile.run { File(parentFile.parentFile.parentFile, "mangas-pdf/${parentFile.name}/$name") }
            chapterFolder.mkdirs()
            File(chapterFolder, "001.jpg").writeBytes(image(Color.RED, 100, 200, "jpg"))
            File(chapterFolder, "ComicInfo.xml").writeText("<ComicInfo/>")

            val item = DownloadQueueItem(chapterId, 1, mangaId, 0L, pageCount = 1)
            try {
                ChapterDownloadHelper.download(mangaId, chapterId, item, this) { _, _ -> }

                val pdf = File(pdfFolder, "PDF_EXPORT_TEST - Chapter 1.pdf")
                Loader.loadPDF(pdf).use { assertEquals(595f * 2, it.getPage(0).mediaBox.height) }
                assertFalse(File(chapterFolder.parentFile, "Chapter 1.pdf").exists())

                val sourceName = pdfFolder.parentFile.name
                assertTrue(updateMangaDownloadDir(mangaId, "PDF_EXPORT_TEST", sourceName, "PDF_RENAMED_TEST"))
                assertTrue(File(pdfFolder.parentFile, "PDF_RENAMED_TEST/PDF_RENAMED_TEST - Chapter 1.pdf").exists())
                assertTrue(updateMangaDownloadDir(mangaId, "PDF_RENAMED_TEST", sourceName, "PDF_EXPORT_TEST"))

                pdf.delete()
                transaction {
                    ChapterTable.update({ ChapterTable.id eq chapterId }) {
                        it[isDownloaded] = true
                        it[pageCount] = 1
                    }
                }
                val (stream, fileName, size) = ChapterDownloadHelper.getPdfForDownload(1, mangaId, 1)
                stream.use { assertEquals(size, it.readBytes().size.toLong()) }
                assertEquals("PDF_EXPORT_TEST - Chapter 1.pdf", fileName)
                assertTrue(pdf.exists())

                pdf.delete()
                assertEquals(1, waitForJob(ChapterCheckQueue.addPdfs(listOf(chapterId, -1))).run { done - failed.size })
                assertTrue(pdf.exists())

                // previous versions had other names and made long pages narrower
                val legacyPdf = File(pdfFolder, "Chapter 1.pdf")
                PDDocument().use {
                    it.addPage(PDPage().apply { userUnit = 2f })
                    it.save(legacyPdf)
                }
                pdf.delete()
                renameLegacyPdfs()
                assertFalse(legacyPdf.exists())
                assertTrue(ChapterPdfExporter.isOutdated(mangaId, chapterId))
                val automaticJob = waitForJob(ChapterCheckQueue.addIncomplete().filter { it.mangaId == mangaId })
                assertTrue(automaticJob.isAutomatic && !automaticJob.isRepair)
                assertFalse(ChapterPdfExporter.isOutdated(mangaId, chapterId))
                Loader.loadPDF(pdf).use { assertEquals(595f * 2, it.getPage(0).mediaBox.height) }
                assertEquals(emptyList(), ChapterCheckQueue.addIncomplete().filter { it.mangaId == mangaId })

                serverConfig.pdfDownloadsPath.value = dir.path
                val otherFile = File(dir, "PDF_EXPORT_TEST/other.cbz")
                otherFile.parentFile.mkdirs()
                otherFile.createNewFile()
                ChapterDownloadHelper.download(mangaId, chapterId, item, this) { _, _ -> }
                assertTrue(File(dir, "PDF_EXPORT_TEST/PDF_EXPORT_TEST - Chapter 1.pdf").exists())
                assertTrue(updateMangaDownloadDir(mangaId, "PDF_EXPORT_TEST", sourceName, "PDF_RENAMED_TEST"))
                assertTrue(File(dir, "PDF_RENAMED_TEST/PDF_RENAMED_TEST - Chapter 1.pdf").exists())
                assertContentEquals(arrayOf("other.cbz"), otherFile.parentFile.list())
                assertTrue(updateMangaDownloadDir(mangaId, "PDF_RENAMED_TEST", sourceName, "PDF_EXPORT_TEST"))
                assertFalse(File(dir, "PDF_RENAMED_TEST").exists())
                serverConfig.pdfDownloadsPath.value = ""

                pdf.delete()
                serverConfig.downloadAsPdf.value = false
                ChapterDownloadHelper.download(mangaId, chapterId, item, this) { _, _ -> }
                assertFalse(pdf.exists())

                serverConfig.downloadAsPdf.value = true
                serverConfig.pdfEnabled.value = false
                ChapterDownloadHelper.download(mangaId, chapterId, item, this) { _, _ -> }
                assertFalse(pdf.exists())
            } finally {
                serverConfig.pdfEnabled.value = true
                serverConfig.downloadAsPdf.value = true
                serverConfig.pdfDownloadsPath.value = ""
                chapterFolder.parentFile.deleteRecursively()
                pdfFolder.deleteRecursively()
            }
        }

    @Test
    fun onlySavesPdfsWithAllPages() =
        runTest {
            val mangaId = createLibraryManga("PDF_EMPTY_PAGES_TEST")
            val chapterId =
                transaction {
                    val chapterId =
                        ChapterTable.insertAndGetId {
                            it[url] = "1"
                            it[name] = "Chapter 1"
                            it[sourceOrder] = 1
                            it[manga] = mangaId
                            it[pageCount] = 4
                            it[memo] = JsonObject.EMPTY
                        }
                    PageTable.batchInsert(0 until 4) {
                        this[PageTable.index] = it
                        this[PageTable.url] = "$it"
                        this[PageTable.imageUrl] = "$it"
                        this[PageTable.chapter] = chapterId
                    }
                    chapterId.value
                }

            var image = image(Color.RED, 100, 200, "jpg")
            val fetchCounts = IntArray(4)
            var isPage3Available = false
            var isPage4Available = false
            val source = mockk<HttpSource>()
            coEvery { source.getImage(any()) } answers {
                val index = firstArg<SourcePage>().index
                fetchCounts[index]++
                val isEmpty =
                    when (index) {
                        0 -> false
                        1 -> fetchCounts[index] == 1
                        2 -> !isPage3Available
                        else -> !isPage4Available
                    }
                imageResponse(if (isEmpty) ByteArray(0) else image)
            }
            GetSource.registerSource(1L to source)

            val isCbz = serverConfig.downloadAsCbz.value
            val cbzFile = File(getChapterCbzPath(mangaId, chapterId))
            val pdfFile = File(getChapterPdfPath(mangaId, chapterId))
            // the path contains the name of the source
            val cacheFolder = File(getChapterCachePath(mangaId, chapterId))
            try {
                serverConfig.downloadAsCbz.value = true
                serverConfig.downloadAsPdf.value = false
                val item = DownloadQueueItem(chapterId, 1, mangaId, 0L, pageCount = 4)
                assertTrue(ChapterDownloadHelper.download(mangaId, chapterId, item, this) { _, _ -> })
                transaction { ChapterTable.update({ ChapterTable.id eq chapterId }) { it[isDownloaded] = true } }

                fun getCbzSizes(): Map<String, Int> =
                    ZipFile.builder().setFile(cbzFile).get().use { zipFile ->
                        zipFile.entries
                            .toList()
                            .filter { it.name != "ComicInfo.xml" }
                            .associate { it.name to it.size.toInt() }
                    }
                assertEquals(mapOf("001.jpg" to image.size, "002.jpg" to image.size, "003.jpg" to 0, "004.jpg" to 0), getCbzSizes())

                isPage3Available = true
                assertContentEquals(image, Page.getPageImage(mangaId, chapterId, index = 2).first.use { it.readBytes() })
                assertFailsWith<NoImageException> { Page.getPageImage(mangaId, chapterId, index = 3) }

                suspend fun createPdf() = waitForJob(ChapterCheckQueue.addPdfs(listOf(chapterId)))

                suspend fun checkManga() = waitForJob(ChapterCheckQueue.addMangas(listOf(mangaId)))

                // PDFs of other programs are kept
                PDDocument().use {
                    it.addPage(PDPage())
                    it.documentInformation.producer = "Other program"
                    it.save(pdfFile.apply { parentFile.mkdirs() })
                }
                assertEquals(0 to 0, createPdf().result())
                assertTrue(pdfFile.exists())

                // a previous version could save a PDF without the missing page
                ChapterPdfExporter.write(List(3) { { image } }, pdfFile)
                assertEquals(0 to 1, createPdf().result())
                assertContentEquals(emptyArray(), pdfFile.parentFile.list())

                ChapterPdfExporter.write(List(3) { { image } }, pdfFile)
                isPage4Available = true
                assertEquals(0 to 0, createPdf().result())
                Loader.loadPDF(pdfFile).use { assertEquals(595f * 8, it.getPage(0).mediaBox.height) }

                val lastModified = pdfFile.lastModified()
                val fetchCount = fetchCounts.sum()
                assertEquals(0 to 0, createPdf().result())
                assertEquals(lastModified, pdfFile.lastModified())
                assertEquals(fetchCount, fetchCounts.sum())

                // the check of the manga replaces the empty files of the download with the pages that are available
                fun getKoreaderHash() =
                    transaction { ChapterTable.selectAll().where { ChapterTable.id eq chapterId }.first()[ChapterTable.koreaderHash] }
                val oldHash = getKoreaderHash()
                pdfFile.delete()
                cacheFolder.deleteRecursively()
                isPage4Available = false
                assertEquals(0 to 1, checkManga().result())
                assertEquals(
                    mapOf("001.jpg" to image.size, "002.jpg" to image.size, "003.jpg" to image.size, "004.jpg" to 0),
                    getCbzSizes(),
                )
                assertNotEquals(oldHash, getKoreaderHash())

                // without a request of the user
                image = image(Color.BLUE, 100, 200, "png")
                isPage4Available = true
                val automaticJob = waitForJob(ChapterCheckQueue.addIncomplete().filter { it.mangaId == mangaId })
                assertTrue(automaticJob.isAutomatic)
                assertEquals(1 to 0, automaticJob.result())
                assertEquals(image.size, getCbzSizes()["004.png"])
                assertEquals(4, getCbzSizes().size)
                ZipFile
                    .builder()
                    .setFile(cbzFile)
                    .get()
                    .use { assertNotNull(it.getEntry("ComicInfo.xml")) }
                assertContentEquals(arrayOf(cbzFile.name), cbzFile.parentFile.list())
                assertFalse(pdfFile.exists())

                serverConfig.downloadAsPdf.value = true
                assertEquals(0 to 0, checkManga().result())
                assertTrue(pdfFile.exists())

                // downloads that are folders
                cbzFile.delete()
                cacheFolder.deleteRecursively()
                serverConfig.downloadAsCbz.value = false
                // the database can miss the page list
                transaction { PageTable.deleteWhere { PageTable.chapter eq chapterId } }
                coEvery { source.getPageList(any()) } returns List(4) { SourcePage(it, "$it", "$it") }
                val chapterFolder = File(getChapterDownloadPath(mangaId, chapterId)).apply { mkdirs() }
                listOf("001.png", "002.png", "003.jpg", "004.png").forEach {
                    File(chapterFolder, it).writeBytes(if (it == "003.jpg") ByteArray(0) else image)
                }
                assertEquals(1 to 0, checkManga().result())
                assertEquals(listOf("001.png", "002.png", "003.png", "004.png"), chapterFolder.list()?.sorted())
                assertContentEquals(image, File(chapterFolder, "003.png").readBytes())

                // the source has another page now, the download only gets replaced if all pages are there
                val oldImage = image
                image = image(Color.GREEN, 100, 200, "png")
                coEvery { source.getImage(any()) } answers {
                    imageResponse(if (firstArg<SourcePage>().index == 4 && !isPage4Available) ByteArray(0) else image)
                }

                fun setSourcePageCount(count: Int) =
                    coEvery { source.getPageList(any()) } returns List(count) { SourcePage(it, "new$it", "new$it") }

                fun getPageCounts() =
                    transaction {
                        ChapterTable.selectAll().where { ChapterTable.id eq chapterId }.first()[ChapterTable.pageCount] to
                            PageTable.selectAll().where { PageTable.chapter eq chapterId }.count()
                    }
                File(chapterFolder, "002.png").writeBytes(ByteArray(0))
                transaction { PageTable.deleteWhere { PageTable.chapter eq chapterId } }
                setSourcePageCount(5)
                isPage4Available = false
                val failed = checkManga().failed.single()
                assertEquals("The source has 5 pages instead of 4, page 5 is missing: ", failed.error.substringBefore(": ") + ": ")
                assertEquals(listOf("001.png", "002.png", "003.png", "004.png"), chapterFolder.list()?.sorted())
                assertContentEquals(oldImage, File(chapterFolder, "001.png").readBytes())
                assertEquals(4 to 0L, getPageCounts())

                setSourcePageCount(2)
                assertEquals("The download has 4 pages but the source has 2", checkManga().failed.single().error)

                setSourcePageCount(5)
                isPage4Available = true
                assertEquals(1 to 0, checkManga().result())
                assertEquals(
                    listOf("001.png", "002.png", "003.png", "004.png", "005.png", "ComicInfo.xml"),
                    chapterFolder.list()?.sorted(),
                )
                assertContentEquals(image, File(chapterFolder, "001.png").readBytes())
                assertContentEquals(arrayOf(chapterFolder.name), chapterFolder.parentFile.list())
                assertEquals(5 to 5L, getPageCounts())
                Loader.loadPDF(pdfFile).use { assertEquals(595f * 10, it.getPage(0).mediaBox.height) }

                // the same for an archive
                chapterFolder.deleteRecursively()
                ZipArchiveOutputStream(cbzFile.outputStream()).use { zipOut ->
                    listOf("001.png" to oldImage, "002.png" to ByteArray(0)).forEach { (name, bytes) ->
                        zipOut.putArchiveEntry(ZipArchiveEntry(name))
                        zipOut.write(bytes)
                        zipOut.closeArchiveEntry()
                    }
                }
                setSourcePageCount(3)
                transaction { PageTable.deleteWhere { PageTable.chapter eq chapterId } }
                assertEquals(1 to 0, checkManga().result())
                assertEquals(List(3) { image.size }, getCbzSizes().values.toList())
                assertContentEquals(arrayOf(cbzFile.name), cbzFile.parentFile.list())
                assertEquals(3 to 3L, getPageCounts())
            } finally {
                GetSource.unregisterSource(1L)
                serverConfig.downloadAsCbz.value = isCbz
                serverConfig.downloadAsPdf.value = true
                cbzFile.parentFile.deleteRecursively()
                pdfFile.parentFile.deleteRecursively()
                cacheFolder.deleteRecursively()
            }
        }

    private suspend fun waitForJob(jobs: List<ChapterCheckQueue.Job>): ChapterCheckQueue.Job {
        val id = jobs.single().id
        return withContext(Dispatchers.Default) {
            withTimeout(30.seconds) { ChapterCheckQueue.jobs.first { it.first { job -> job.id == id }.run { done == total } } }
        }.first { it.id == id }
    }

    private fun ChapterCheckQueue.Job.result() = repaired.size to failed.size

    private fun imageResponse(body: ByteArray): Response =
        Response
            .Builder()
            .request(Request.Builder().url("https://example.com").build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "image/jpeg")
            .body(body.toResponseBody())
            .build()

    private fun image(
        color: Color,
        width: Int,
        height: Int,
        format: String,
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.color = color
        graphics.fillRect(0, 0, width, height)
        graphics.dispose()
        return ByteArrayOutputStream().also { check(ImageIO.write(image, format, it)) }.toByteArray()
    }
}
