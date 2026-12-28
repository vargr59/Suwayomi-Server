package xyz.nulldev.androidcompat.webkit

/**
 * The identity the embedded Chromium really has. Cloudflare compares the announced
 * user agent (and its client hints) with the engine's own fingerprint, so announcing
 * anything else (e.g. an Android phone) makes every challenge loop.
 */
object DesktopIdentity {
    @Volatile
    var chromeMajorVersion: String = "144"

    val isWindows: Boolean =
        System
            .getProperty("os.name")
            .orEmpty()
            .lowercase()
            .contains("win")
    private val isMac: Boolean =
        System
            .getProperty("os.name")
            .orEmpty()
            .lowercase()
            .contains("mac")

    /**
     * Whether Chromium may use a GPU. Without one, WebGL renders with SwiftShader, which sites' bot checks flag.
     * On Linux a render node must be passed in (e.g. Docker `devices: /dev/dri`); `KCEF_GPU=false` turns it off.
     */
    val useGpu: Boolean by lazy {
        when (System.getenv("KCEF_GPU")?.lowercase()) {
            "false", "0", "off" -> false
            "true", "1", "on" -> true
            else -> isWindows || isMac || java.io.File("/dev/dri/renderD128").let { it.exists() && it.canRead() && it.canWrite() }
        }
    }

    val isLinux: Boolean get() = !isWindows && !isMac

    /** Accepts a JCEF version such as `144.0.15-g72717cf-chromium-144.0.7559.172-api-1.21-262-b37`. */
    fun setFromJcefVersion(jcefVersion: String) {
        Regex("chromium-(\\d+)\\.")
            .find(jcefVersion)
            ?.groupValues
            ?.get(1)
            ?.let { chromeMajorVersion = it }
    }

    fun userAgent(): String {
        val osToken =
            when {
                isWindows -> "Windows NT 10.0; Win64; x64"
                isMac -> "Macintosh; Intel Mac OS X 10_15_7"
                else -> "X11; Linux x86_64"
            }
        // Chrome only exposes the major version in its reduced user agent
        return "Mozilla/5.0 ($osToken) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromeMajorVersion.0.0.0 Safari/537.36"
    }
}
