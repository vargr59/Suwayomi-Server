package suwayomi.tachidesk.manga.impl.download

import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.test.assertEquals

class DownloaderErrorMessageTest {
    @Test
    fun containsTheTypeOfTheError() {
        assertEquals("java.io.InterruptedIOException: timeout", Downloader.getErrorMessage(InterruptedIOException("timeout")))
    }

    @Test
    fun containsTheCauses() {
        val error = IOException("page failed", IllegalStateException("no image"))

        assertEquals(
            "java.io.IOException: page failed\nCaused by: java.lang.IllegalStateException: no image",
            Downloader.getErrorMessage(error),
        )
    }

    @Test
    fun endsWithCircularCauses() {
        val error = IOException("first")
        error.initCause(IOException("second", error))

        assertEquals(5, Downloader.getErrorMessage(error).lines().size)
    }
}
