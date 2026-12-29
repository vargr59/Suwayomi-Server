package suwayomi.tachidesk.manga.impl.download

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.io.TempDir
import suwayomi.tachidesk.manga.impl.ChapterDownloadHelper
import suwayomi.tachidesk.manga.impl.download.model.DownloadQueueItem
import suwayomi.tachidesk.manga.impl.util.getChapterDownloadPath
import suwayomi.tachidesk.manga.impl.util.lang.EMPTY
import suwayomi.tachidesk.manga.impl.util.updateMangaDownloadDir
import suwayomi.tachidesk.manga.model.table.ChapterTable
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
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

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
    fun scalesLongChaptersWithTheUserUnit() =
        runTest {
            val pdf = File(dir, "chapter.pdf")
            ChapterPdfExporter.write(List(10) { { image(Color.RED, 100, 1000, "jpg") } }, pdf)

            Loader.loadPDF(pdf).use { document ->
                val page = document.getPage(0)
                assertEquals(14400f, page.mediaBox.height, 1f)
                assertEquals(595f, page.mediaBox.width * page.userUnit, 0.1f)
            }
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

                val pdf = File(pdfFolder, "Chapter 1.pdf")
                Loader.loadPDF(pdf).use { assertEquals(595f * 2, it.getPage(0).mediaBox.height) }
                assertFalse(File(chapterFolder.parentFile, "Chapter 1.pdf").exists())

                val sourceName = pdfFolder.parentFile.name
                assertTrue(updateMangaDownloadDir(mangaId, "PDF_EXPORT_TEST", sourceName, "PDF_RENAMED_TEST"))
                assertTrue(File(pdfFolder.parentFile, "PDF_RENAMED_TEST/Chapter 1.pdf").exists())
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
                assertEquals(1, ChapterPdfQueue.add(listOf(chapterId, -1)).total)
                withContext(Dispatchers.Default) {
                    withTimeout(10.seconds) { ChapterPdfQueue.status.first { it.done == it.total } }
                }
                assertEquals(ChapterPdfQueue.Status(total = 1, done = 1, failed = 0), ChapterPdfQueue.status.value)
                assertTrue(pdf.exists())

                serverConfig.pdfDownloadsPath.value = dir.path
                val otherFile = File(dir, "PDF_EXPORT_TEST/other.cbz")
                otherFile.parentFile.mkdirs()
                otherFile.createNewFile()
                ChapterDownloadHelper.download(mangaId, chapterId, item, this) { _, _ -> }
                assertTrue(File(dir, "PDF_EXPORT_TEST/Chapter 1.pdf").exists())
                assertTrue(updateMangaDownloadDir(mangaId, "PDF_EXPORT_TEST", sourceName, "PDF_RENAMED_TEST"))
                assertTrue(File(dir, "PDF_RENAMED_TEST/Chapter 1.pdf").exists())
                assertContentEquals(arrayOf("other.cbz"), otherFile.parentFile.list())
                assertTrue(updateMangaDownloadDir(mangaId, "PDF_RENAMED_TEST", sourceName, "PDF_EXPORT_TEST"))
                assertFalse(File(dir, "PDF_RENAMED_TEST").exists())
                serverConfig.pdfDownloadsPath.value = ""

                pdf.delete()
                serverConfig.downloadAsPdf.value = false
                ChapterDownloadHelper.download(mangaId, chapterId, item, this) { _, _ -> }
                assertFalse(pdf.exists())
            } finally {
                serverConfig.downloadAsPdf.value = true
                serverConfig.pdfDownloadsPath.value = ""
                chapterFolder.parentFile.deleteRecursively()
                pdfFolder.deleteRecursively()
            }
        }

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
