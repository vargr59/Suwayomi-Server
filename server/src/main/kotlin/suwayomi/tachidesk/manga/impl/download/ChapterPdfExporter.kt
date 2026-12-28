package suwayomi.tachidesk.manga.impl.download

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import eu.kanade.tachiyomi.source.local.metadata.COMIC_INFO_FILE
import eu.kanade.tachiyomi.util.lang.withIOContext
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import suwayomi.tachidesk.manga.impl.util.getChapterCbzPath
import suwayomi.tachidesk.manga.impl.util.getChapterDownloadPath
import suwayomi.tachidesk.manga.impl.util.getChapterPdfPath
import suwayomi.tachidesk.manga.impl.util.storage.ImageUtil
import suwayomi.tachidesk.util.ConversionUtil
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Saves a downloaded chapter as a PDF with a single, continuous page. */
object ChapterPdfExporter {
    private val logger = KotlinLogging.logger {}

    private const val PAGE_WIDTH = 595f

    /** Larger pages are cut off or refused by some readers, the user unit scales the page up instead */
    private const val MAX_PAGE_HEIGHT = 14400f

    private const val JPEG_QUALITY = 0.9f

    suspend fun export(
        mangaId: Int,
        chapterId: Int,
    ): File =
        withIOContext {
            val cbzFile = File(getChapterCbzPath(mangaId, chapterId))
            val chapterFolder = File(getChapterDownloadPath(mangaId, chapterId))
            val pdfFile = File(getChapterPdfPath(mangaId, chapterId))

            if (cbzFile.exists()) {
                ZipFile.builder().setFile(cbzFile).get().use { zipFile ->
                    val pages =
                        zipFile.entries
                            .toList()
                            .filter { !it.isDirectory && it.name != COMIC_INFO_FILE }
                            .sortedBy { it.name }
                    write(pages.map { entry -> { zipFile.getInputStream(entry).use { it.readBytes() } } }, pdfFile)
                }
            } else {
                val pages =
                    chapterFolder
                        .listFiles()
                        .orEmpty()
                        .filter { it.isFile && it.name != COMIC_INFO_FILE }
                        .sortedBy { it.name }
                write(pages.map { file -> { file.readBytes() } }, pdfFile)
            }

            logger.debug { "saved $pdfFile" }
            pdfFile
        }

    internal suspend fun write(
        pages: List<suspend () -> ByteArray>,
        pdfFile: File,
    ) {
        if (pages.isEmpty()) throw IOException("No pages to save as PDF")

        pdfFile.parentFile.mkdirs()
        val tempFile = File.createTempFile(pdfFile.name, ".tmp", pdfFile.parentFile)
        try {
            PDDocument(IOUtils.createTempFileOnlyStreamCache()).use { document ->
                val images =
                    pages.map { readPage ->
                        currentCoroutineContext().ensureActive()
                        toPdfImage(document, readPage())
                    }

                val heights = images.map { it.height * PAGE_WIDTH / it.width }
                val scale = maxOf(1f, heights.sum() / MAX_PAGE_HEIGHT)
                val pageWidth = PAGE_WIDTH / scale
                val pageHeight = heights.sum() / scale

                val page = PDPage(PDRectangle(pageWidth, pageHeight))
                page.userUnit = scale
                document.addPage(page)

                PDPageContentStream(document, page).use { content ->
                    var y = pageHeight
                    images.zip(heights).forEach { (image, height) ->
                        y -= height / scale
                        content.drawImage(image, 0f, y, pageWidth, height / scale)
                    }
                }

                document.save(tempFile)
            }
            Files.move(tempFile.toPath(), pdfFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tempFile.delete()
        }
    }

    private fun toPdfImage(
        document: PDDocument,
        bytes: ByteArray,
    ): PDImageXObject {
        val type = ImageUtil.findImageType(bytes.inputStream())
        if (type == ImageUtil.ImageType.JPEG) {
            return JPEGFactory.createFromByteArray(document, bytes)
        }

        val image =
            type?.let { ConversionUtil.readImage(bytes.inputStream(), it.mime) }
                ?: throw IOException("Unsupported image type: $type")

        val opaqueImage = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        val graphics = opaqueImage.createGraphics()
        try {
            graphics.drawImage(image, 0, 0, Color.WHITE, null)
        } finally {
            graphics.dispose()
        }
        return JPEGFactory.createFromImage(document, opaqueImage, JPEG_QUALITY)
    }
}
