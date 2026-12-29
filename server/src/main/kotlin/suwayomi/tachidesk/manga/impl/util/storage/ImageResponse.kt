package suwayomi.tachidesk.manga.impl.util.storage

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import kotlinx.coroutines.delay
import libcore.net.MimeUtils
import okhttp3.Response
import okhttp3.internal.closeQuietly
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

/** The source answered, but not with an image */
class NoImageException(
    message: String,
) : IOException(message)

object ImageResponse {
    private val EMPTY_IMAGE_RETRY_DELAYS = listOf(1.seconds, 3.seconds)

    private fun pathToInputStream(path: String): InputStream = FileInputStream(path).buffered()

    private val knownExtensions = ImageUtil.ImageType.entries.map { it.extension } + listOf("jpeg", "tmp")

    /** find file with name when file extension is not known */
    fun findFileNameStartingWith(
        directoryPath: String,
        fileName: String,
    ): String? {
        // avoids listing the whole directory when possible
        knownExtensions.firstOrNull { File(directoryPath, "$fileName.$it").isFile }?.let {
            return "$directoryPath/$fileName.$it"
        }

        val target = "$fileName."
        File(directoryPath).listFiles().orEmpty().forEach { file ->
            if (file.name.startsWith(target)) {
                return "$directoryPath/${file.name}"
            }
        }
        return null
    }

    /** Finds a completely saved image, unlike [findFileNameStartingWith] this ignores empty and partial files */
    fun findSavedImage(
        directoryPath: String,
        fileName: String,
    ): String? = findFileNameStartingWith(directoryPath, fileName)?.takeIf { !it.endsWith(".tmp") && File(it).length() > 0 }

    fun getCachedImageResponse(
        cachedFile: String,
        filePath: String,
    ): Pair<InputStream, String> {
        val fileType = cachedFile.substringAfter("$filePath.")
        return Pair(
            pathToInputStream(cachedFile),
            "image/$fileType",
        )
    }

    /**
     * Get a cached image response
     *
     * Note: The caller should also call [ImageResponse.clearCachedImage] when appropriate
     *
     * @param cacheSavePath where to save the cached image. Caller should decide to use perma cache or temp cache (OS temp dir)
     * @param fileName what the saved cache file should be named
     */
    suspend fun getImageResponse(
        saveDir: String,
        fileName: String,
        staleBefore: Long = 0,
        fetcher: suspend () -> Response,
    ): Pair<InputStream, String> {
        File(saveDir).mkdirs()

        val filePath = "$saveDir/$fileName"

        // in case the cached file is empty or a ".tmp" file something went wrong with the previous download, and it has to be downloaded again
        val reusableCachedFile = findSavedImage(saveDir, fileName)

        if (reusableCachedFile == null) {
            // the new image can have a different extension
            findFileNameStartingWith(saveDir, fileName)?.takeUnless { it.endsWith(".tmp") }?.let { File(it).delete() }

            EMPTY_IMAGE_RETRY_DELAYS.forEach { retryDelay ->
                try {
                    return fetchAndSaveImage(saveDir, fileName, fetcher)
                } catch (_: NoImageException) {
                    delay(retryDelay)
                }
            }
            return fetchAndSaveImage(saveDir, fileName, fetcher)
        }

        if (File(reusableCachedFile).lastModified() >= staleBefore) {
            return getCachedImageResponse(reusableCachedFile, filePath)
        }

        return try {
            refreshCachedImage(reusableCachedFile, filePath, fetcher)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            getCachedImageResponse(reusableCachedFile, filePath)
        }
    }

    private suspend fun fetchAndSaveImage(
        saveDir: String,
        fileName: String,
        fetcher: suspend () -> Response,
    ): Pair<InputStream, String> {
        val filePath = "$saveDir/$fileName"
        val response = fetcher()

        try {
            if (response.code == 200) {
                val (actualSavePath, imageType) =
                    saveImage(
                        filePath,
                        response.body.byteStream(),
                        response.header("Content-Type"),
                    )
                return pathToInputStream(actualSavePath) to imageType
            } else {
                throw Exception("request error! ${response.code}")
            }
        } catch (e: IOException) {
            // make sure no partial download remains
            clearCachedImage(saveDir, fileName)
            throw e
        } finally {
            response.closeQuietly()
        }
    }

    private suspend fun refreshCachedImage(
        cachedFile: String,
        filePath: String,
        fetcher: suspend () -> Response,
    ): Pair<InputStream, String> {
        val response = fetcher()

        try {
            if (response.code != 200) {
                throw Exception("request error! ${response.code}")
            }

            val newImage = response.body.bytes()
            if (newImage.isEmpty()) throw NoImageException("The source sent an empty file instead of an image")
            val currentImage = File(cachedFile)

            if (currentImage.readBytes().contentEquals(newImage)) {
                currentImage.setLastModified(System.currentTimeMillis())
                return getCachedImageResponse(cachedFile, filePath)
            }

            val (actualSavePath, imageType) =
                saveImage(
                    filePath,
                    newImage.inputStream(),
                    response.header("Content-Type"),
                )
            if (actualSavePath != cachedFile) {
                currentImage.delete()
            }
            return pathToInputStream(actualSavePath) to imageType
        } catch (e: IOException) {
            File("$filePath.tmp").delete()
            throw e
        } finally {
            response.closeQuietly()
        }
    }

    /**
     * Save image safely
     *
     * @throws NoImageException if there is nothing to save or if it is a web page, e.g. an error page
     */
    fun saveImage(
        filePath: String,
        image: InputStream,
        mimeType: String?,
    ): Pair<String, String> {
        val isWebPage = mimeType?.startsWith("text/html", ignoreCase = true) == true
        val mimeType = mimeType?.takeIf { it.startsWith("image/") }?.lowercase()
        val tmpSavePath = "$filePath.tmp"
        val tmpSaveFile = File(tmpSavePath)
        image.use { input -> tmpSaveFile.outputStream().use { output -> input.copyTo(output) } }

        // find image type
        val imageType =
            ImageUtil.findImageType { tmpSaveFile.inputStream() }
                ?: ImageUtil.ImageType.entries.find {
                    it.mime == mimeType
                }
        if (tmpSaveFile.length() == 0L || (isWebPage && imageType == null)) {
            tmpSaveFile.delete()
            throw NoImageException("The source sent ${if (isWebPage) "a web page" else "an empty file"} instead of an image")
        }

        val extension =
            imageType?.extension ?: mimeType?.let {
                MimeUtils.guessExtensionFromMimeType(it)
            } ?: "jpg"

        val actualSavePath = "$filePath.$extension"

        Files.move(tmpSaveFile.toPath(), File(actualSavePath).toPath(), StandardCopyOption.REPLACE_EXISTING)
        return Pair(actualSavePath, imageType?.mime ?: mimeType ?: "image/jpeg")
    }

    fun clearCachedImage(
        saveDir: String,
        fileName: String,
    ) {
        val cachedFile = findFileNameStartingWith(saveDir, fileName)
        cachedFile?.also {
            File(it).delete()
        }
    }

    fun clearImages(saveDir: String): Boolean = File(saveDir).deleteRecursively()
}
