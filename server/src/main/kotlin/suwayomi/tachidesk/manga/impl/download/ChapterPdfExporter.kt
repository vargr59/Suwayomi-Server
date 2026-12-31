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
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import suwayomi.tachidesk.manga.impl.ChapterDownloadHelper
import suwayomi.tachidesk.manga.impl.Page
import suwayomi.tachidesk.manga.impl.util.getChapterCbzPath
import suwayomi.tachidesk.manga.impl.util.getChapterDownloadPath
import suwayomi.tachidesk.manga.impl.util.getChapterPdfPath
import suwayomi.tachidesk.manga.impl.util.storage.ImageUtil
import suwayomi.tachidesk.server.serverConfig
import suwayomi.tachidesk.util.ConversionUtil
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.ImageWriteParam
import javax.imageio.metadata.IIOMetadataNode

/** Saves a downloaded chapter as a PDF with a single, continuous page. */
object ChapterPdfExporter {
    private val logger = KotlinLogging.logger {}

    /** Whether PDFs get created without a request of the user */
    val isAutomatic: Boolean
        get() = serverConfig.pdfEnabled.value && serverConfig.downloadAsPdf.value

    private const val PAGE_WIDTH = 595f

    private const val JPEG_QUALITY = 0.95f

    /** @return the PDF of a downloaded chapter, which is only created if there is no complete one yet */
    suspend fun getOrCreate(
        mangaId: Int,
        chapterId: Int,
    ): File = save(mangaId, chapterId, keepExisting = true)

    /** Creates the PDF of a downloaded chapter with all of its pages. There is no PDF if a page is missing. */
    suspend fun export(
        mangaId: Int,
        chapterId: Int,
    ): File = save(mangaId, chapterId, keepExisting = false)

    /** Deletes the PDF if a previous version saved it without all pages. */
    suspend fun deletePartial(
        mangaId: Int,
        chapterId: Int,
    ) {
        withIOContext {
            val pdfFile = File(getChapterPdfPath(mangaId, chapterId))
            if (pdfFile.exists()) deletePartial(pdfFile, ChapterDownloadHelper.getImageCount(mangaId, chapterId))
        }
    }

    /**
     * Whether the PDF of the chapter was saved by a previous version, which made the pages of long chapters narrower. Many readers
     * ignore the user unit that should have scaled them up again.
     */
    suspend fun isOutdated(
        mangaId: Int,
        chapterId: Int,
    ): Boolean =
        withIOContext {
            val pdfFile = File(getChapterPdfPath(mangaId, chapterId))
            pdfFile.exists() && isOutdated(pdfFile)
        }

    private fun isOutdated(pdfFile: File): Boolean =
        checkOwnPdf(pdfFile) { document -> document.numberOfPages == 1 && document.getPage(0).userUnit != 1f }

    private fun deletePartial(
        pdfFile: File,
        pageCount: Int,
    ) {
        if (isPartial(pdfFile, pageCount)) {
            logger.warn { "deleting $pdfFile, it does not have all $pageCount pages" }
            pdfFile.delete()
        }
    }

    private suspend fun save(
        mangaId: Int,
        chapterId: Int,
        keepExisting: Boolean,
    ): File =
        withIOContext {
            val cbzFile = File(getChapterCbzPath(mangaId, chapterId))
            val chapterFolder = File(getChapterDownloadPath(mangaId, chapterId))
            val pdfFile = File(getChapterPdfPath(mangaId, chapterId))

            // the download can contain empty files for pages the source did not send
            suspend fun ByteArray.orFromSource(index: Int): ByteArray =
                if (isNotEmpty()) this else Page.getPageImage(mangaId, chapterId, index = index).first.use { it.readBytes() }

            suspend fun save(pages: List<suspend () -> ByteArray>) {
                if (pdfFile.exists()) {
                    deletePartial(pdfFile, pages.size)
                    if (keepExisting && pdfFile.exists() && !isOutdated(pdfFile)) return
                }
                write(pages, pdfFile)
                logger.debug { "saved $pdfFile" }
            }

            if (cbzFile.exists()) {
                ZipFile.builder().setFile(cbzFile).get().use { zipFile ->
                    val pages =
                        zipFile.entries
                            .toList()
                            .filter { !it.isDirectory && it.name != COMIC_INFO_FILE }
                            .sortedBy { it.name }
                    save(
                        pages.mapIndexed { index, entry ->
                            { zipFile.getInputStream(entry).use { it.readBytes() }.orFromSource(index) }
                        },
                    )
                }
            } else {
                val pages =
                    chapterFolder
                        .listFiles()
                        .orEmpty()
                        .filter { it.isFile && it.name != COMIC_INFO_FILE }
                        .sortedBy { it.name }
                save(pages.mapIndexed { index, file -> { file.readBytes().orFromSource(index) } })
            }
            pdfFile
        }

    /** Whether a previous version, which left out missing pages, saved the PDF without all pages. */
    private fun isPartial(
        pdfFile: File,
        pageCount: Int,
    ): Boolean =
        checkOwnPdf(pdfFile) { document ->
            document.numberOfPages == 1 &&
                (
                    document
                        .getPage(0)
                        .resources
                        ?.xObjectNames
                        ?.count() ?: 0
                ) in 1 until pageCount
        }

    /** The folder can also have PDFs of other programs, for which the result is always false. */
    private fun checkOwnPdf(
        pdfFile: File,
        check: (PDDocument) -> Boolean,
    ): Boolean =
        try {
            Loader.loadPDF(pdfFile).use { document ->
                val isFromOtherProgram = document.documentInformation.run { producer != null || creator != null }
                !isFromOtherProgram && check(document)
            }
        } catch (e: IOException) {
            logger.warn(e) { "Failed to read $pdfFile" }
            false
        }

    /** Either saves all pages or fails without leaving a file behind. */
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
                    pages.mapIndexed { index, readPage ->
                        currentCoroutineContext().ensureActive()
                        try {
                            toPdfImage(document, readPage())
                        } catch (e: IOException) {
                            throw IOException("Page ${index + 1} of ${pages.size} is missing: ${e.message}", e)
                        }
                    }

                val heights = images.map { it.height * PAGE_WIDTH / it.width }
                val pageHeight = heights.sum()

                val page = PDPage(PDRectangle(PAGE_WIDTH, pageHeight))
                document.addPage(page)

                PDPageContentStream(document, page).use { content ->
                    var y = pageHeight
                    images.zip(heights).forEach { (image, height) ->
                        y -= height
                        content.drawImage(image, 0f, y, PAGE_WIDTH, height)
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
        // the other types are already compressed with losses, saving them without would only make the PDF several times larger
        return when (type) {
            ImageUtil.ImageType.PNG, ImageUtil.ImageType.GIF -> LosslessFactory.createFromImage(document, opaqueImage)
            else -> JPEGFactory.createFromByteArray(document, toJpeg(opaqueImage))
        }
    }

    /** Keeps the full resolution of the colors, which is halved by default and blurs colored edges and text. */
    private fun toJpeg(image: BufferedImage): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            val params =
                writer.defaultWriteParam.apply {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = JPEG_QUALITY
                }
            val metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier(image), params)
            val root = metadata.getAsTree(metadata.nativeMetadataFormatName) as IIOMetadataNode
            val components = root.getElementsByTagName("componentSpec")
            for (i in 0 until components.length) {
                (components.item(i) as IIOMetadataNode).apply {
                    setAttribute("HsamplingFactor", "1")
                    setAttribute("VsamplingFactor", "1")
                }
            }
            metadata.setFromTree(metadata.nativeMetadataFormatName, root)

            val output = ByteArrayOutputStream()
            ImageIO.createImageOutputStream(output).use {
                writer.output = it
                writer.write(null, IIOImage(image, null, metadata), params)
            }
            return output.toByteArray()
        } finally {
            writer.dispose()
        }
    }
}
