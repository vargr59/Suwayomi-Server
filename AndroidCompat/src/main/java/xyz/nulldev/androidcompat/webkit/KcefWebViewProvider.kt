package xyz.nulldev.androidcompat.webkit

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.net.http.SslCertificate
import android.os.Bundle
import android.os.Handler
import android.os.Message
import android.print.PrintDocumentAdapter
import android.text.TextUtils
import android.util.Log
import android.util.SparseArray
import android.view.DragEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.view.WindowInsets
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.view.autofill.AutofillValue
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.textclassifier.TextClassifier
import android.webkit.DownloadListener
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebBackForwardList
import android.webkit.WebChromeClient
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebView.HitTestResult
import android.webkit.WebView.PictureListener
import android.webkit.WebView.VisualStateCallback
import android.webkit.WebViewClient
import android.webkit.WebViewProvider
import android.webkit.WebViewProvider.ScrollDelegate
import android.webkit.WebViewProvider.ViewDelegate
import android.webkit.WebViewRenderProcess
import android.webkit.WebViewRenderProcessClient
import com.android.webview.chromium.Profile
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.cef.CefClient
import org.cef.CefSettings
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.CefMessageRouter
import org.cef.browser.CefRendering
import org.cef.callback.CefCallback
import org.cef.callback.CefMediaAccessCallback
import org.cef.callback.CefQueryCallback
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefMessageRouterHandlerAdapter
import org.cef.handler.CefPermissionHandler
import org.cef.handler.CefRenderHandlerAdapter
import org.cef.handler.CefScreenInfo
import org.cef.handler.CefRequestHandler
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceHandler
import org.cef.handler.CefResourceHandlerAdapter
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.input.CefTouchEvent
import org.cef.misc.BoolRef
import org.cef.misc.IntRef
import org.cef.misc.StringRef
import org.cef.network.CefPostData
import org.cef.network.CefPostDataElement
import org.cef.network.CefRequest
import org.cef.network.CefResponse
import org.chromium.android_webview.JavaScriptExecutionCallback
import org.chromium.android_webview.JsReplyProxy
import org.chromium.android_webview.ScriptHandler
import org.chromium.android_webview.WebMessageListener
import org.chromium.content_public.browser.MessagePayload
import org.chromium.content_public.browser.MessagePayloadType
import org.koin.mp.KoinPlatformTools
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.MouseEvent as AwtMouseEvent
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import javax.swing.JPanel
import kotlin.io.encoding.Base64
import kotlin.math.min
import kotlin.reflect.KFunction
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.jvm.javaMethod
import kotlin.runCatching

class KcefWebViewProvider(
    private val view: WebView,
) : WebViewProvider {
    private val settings = KcefWebSettings()
    private var viewClient = WebViewClient()
    private var chromeClient = WebChromeClient()
    private val renderHandler = RenderHandler()
    private val profile = Profile("default", this)
    private val urlHttpMapping: MutableMap<String, String> = mutableMapOf()
    private val mappings: MutableList<FunctionMapping> = mutableListOf()
    private val webMessageMappings: MutableMap<Pair<String, String>, WebMessageMapping> = mutableMapOf()
    private val documentScripts: MutableMap<Int, InjectedScript> = mutableMapOf()
    private val frameIdentifierMapping: MutableMap<String, String> = mutableMapOf()
    private val worldMapping: MutableMap<Pair<String, String>, Int> = mutableMapOf()
    private val originMatchedHeaders: MutableMap<HeaderValuePair, LinkedHashSet<String>> = mutableMapOf()
    private var initialRequestData: InitialRequestData? = null
    private var documentScriptIdCounter = 1

    @Volatile
    private var cloudflareActive = false

    @Volatile
    private var lastPageTitle = ""

    @Volatile
    private var cfBypassJob: kotlinx.coroutines.Job? = null
    private val mainLoadCounter = java.util.concurrent.atomic.AtomicInteger()

    private var kcefClient: CefClient? = null
    private var browser: CefBrowser? = null
    private val initLatch = CountDownLatch(1)

    private val handler = Handler(view.webViewLooper)

    companion object {
        const val TAG = "KcefWebViewProvider"
        const val QUERY_FN = "__\$_suwayomiQuery"
        const val QUERY_CANCEL_FN = "__\$_suwayomiQueryCancel"

        // A narrow desktop window on a 1920x1080 screen: a viewport larger than the screen it reports is a bot tell.
        // Sources are written for a phone's WebView and read the layout sites serve to phones, which they switch to
        // below a width like this one: at full width they find none of the controls they look for.
        private val WIDTH = 500
        private val HEIGHT = 945
        private const val SCREEN_WIDTH = 1920
        private const val SCREEN_HEIGHT = 1080
        private const val TASKBAR_HEIGHT = 40

        const val WEBMESSAGE_FN = "__\$_suwayomiWebmessage"
        const val WEBMESSAGE_CANCEL_FN = "__\$_suwayomiWebmessageCancel"

        const val PAGE_WORLD_NAME = ""

        private const val PRELOAD_PAGE = "about:blank#suwayomipreloadingpage"

        private const val CF_BYPASS_TIMEOUT_MS = 45_000L

        // How far a finger may roll during a tap, in CSS pixels
        private const val TOUCH_SLOP = 8f

        // How long a source's swipe may wait for the page to scroll
        private const val SCROLL_TIMEOUT_MS = 2_000L

        // How long a visual state callback may wait for the page's next frame
        private const val VISUAL_STATE_TIMEOUT_MS = 500L
        private const val CF_MAX_CLICK_ATTEMPTS = 15

        private val STEALTH_JS: String by lazy {
            KcefWebViewProvider::class.java.getResource("/stealth.js")?.readText()
                ?: "Object.defineProperty(navigator, 'webdriver', { get: () => undefined });"
        }

        private const val CF_CHALLENGE_HOST = "challenges.cloudflare.com"

        // Only Cloudflare's own challenge page: a site's pages may hold a Turnstile widget of their own
        private const val CF_PAGE_JS = """
            (function() {
                var t = document.title.toLowerCase();
                if (t.indexOf('just a moment') !== -1 || t.indexOf('un instant') !== -1 ||
                    t.indexOf('attention required') !== -1 || t.indexOf('checking your browser') !== -1) return 'true';
                // The page's own globals aren't visible from our world: its inline setup script is
                var scripts = document.scripts;
                for (var i = 0; i < scripts.length; i++) if (scripts[i].textContent.indexOf('_cf_chl_opt') !== -1) return 'true';
                return 'false';
            })()
        """

        private const val CF_DETECT_JS = """
            (function() {
                var t = document.title.toLowerCase();
                if (t.indexOf('just a moment') !== -1 || t.indexOf('un instant') !== -1 ||
                    t.indexOf('attention required') !== -1 || t.indexOf('checking your browser') !== -1) return 'true';
                if (document.querySelector('iframe[src*="challenges.cloudflare.com"]')) return 'true';
                if (document.querySelector('.cf-turnstile, [data-sitekey]')) return 'true';
                return 'false';
            })()
        """

        private const val FIND_TURNSTILE_JS = """
            (function() {
                var iframes = document.querySelectorAll('iframe');
                for (var i = 0; i < iframes.length; i++) {
                    var src = iframes[i].src || '';
                    if (src.indexOf('challenges.cloudflare') !== -1 || src.indexOf('turnstile') !== -1) {
                        var rect = iframes[i].getBoundingClientRect();
                        if (rect.width > 20 && rect.height > 20) {
                            return JSON.stringify({x: Math.round(rect.left + 25), y: Math.round(rect.top + rect.height / 2)});
                        }
                    }
                }
                var input = document.querySelector('input[name="cf-turnstile-response"]');
                if (input && input.parentElement) {
                    var r = input.parentElement.getBoundingClientRect();
                    if (r.width > 20 && r.height > 20) {
                        return JSON.stringify({x: Math.round(r.left + 25), y: Math.round(r.top + r.height / 2)});
                    }
                }
                var divs = document.querySelectorAll('[class*="turnstile"], [class*="cf-turnstile"], [id*="turnstile"], [data-sitekey]');
                for (var j = 0; j < divs.length; j++) {
                    var r2 = divs[j].getBoundingClientRect();
                    if (r2.width > 20 && r2.height > 20) {
                        return JSON.stringify({x: Math.round(r2.left + 25), y: Math.round(r2.top + r2.height / 2)});
                    }
                }
                return 'null';
            })()
        """

        private const val PROBE_JS = """
            (function() {
                var main = document.querySelector('main');
                var links = main ? main.querySelectorAll('a[href^="/serie/"]') : [];
                var gpu = 'none';
                try {
                    var gl = document.createElement('canvas').getContext('webgl');
                    var ext = gl && gl.getExtension('WEBGL_debug_renderer_info');
                    gpu = ext ? gl.getParameter(ext.UNMASKED_RENDERER_WEBGL) : (gl ? 'webgl, no renderer info' : 'no webgl');
                } catch (e) { gpu = 'error ' + e; }
                var withCover = 0;
                for (var i = 0; i < links.length; i++) if (links[i].querySelector('img, video[poster]')) withCover++;
                return JSON.stringify({
                    gpu: gpu, webgpu: !!navigator.gpu,
                    title: document.title, ready: document.readyState, visibility: document.visibilityState,
                    viewport: innerWidth + 'x' + innerHeight, main: !!main, serieLinks: links.length, withCover: withCover,
                    images: document.images.length, anyserie: document.querySelectorAll('a[href*="/serie/"]').length,
                    links: Array.prototype.slice.call(document.querySelectorAll('main a[href]'), 0, 8).map(function(a) { return a.getAttribute('href'); }),
                    calls: performance.getEntriesByType('resource')
                        .filter(function(e) { return e.initiatorType === 'fetch' || e.initiatorType === 'xmlhttprequest'; })
                        .slice(-8).map(function(e) { return e.name.slice(0, 120) + ' ' + e.responseStatus; }),
                    text: (main ? main.innerText : document.body.innerText).replace(/\s+/g, ' ').slice(0, 400)
                });
            })()
        """

        private fun findHandler(): Lazy<InitBrowserHandler?> =
            runCatching { KoinPlatformTools.defaultContext().get() }.getOrNull()?.let { it.inject<InitBrowserHandler>() } ?: lazy { null }

        // match rules: https://developer.android.com/reference/androidx/webkit/WebViewCompat#addWebMessageListener(android.webkit.WebView,java.lang.String,java.util.Set%3Cjava.lang.String%3E,androidx.webkit.WebViewCompat.WebMessageListener)
        private fun URL.matchesSchemeOnly(pattern: String) = "${this.protocol}://" == pattern

        private fun URL.matchesFullHost(pattern: String) =
            if (this.port == -1 ||
                this.port == this.defaultPort
            ) {
                "${this.protocol}://${this.host}" == pattern ||
                    "${this.protocol}://${this.host}:${this.defaultPort}" == pattern
            } else {
                "${this.protocol}://${this.host}:${this.port}" ==
                    pattern
            }

        private fun URL.matchesFullPattern(pattern: String) =
            pattern.startsWith("${this.protocol}://*.") &&
                pattern.removePrefix("${this.protocol}://*").let { s ->
                    if (this.port == -1 ||
                        this.port == this.defaultPort
                    ) {
                        this.host.endsWith(s) || "${this.host}:${this.defaultPort}".endsWith(s)
                    } else {
                        "${this.host}:${this.port}".endsWith(s)
                    }
                }

        private fun matchesUrl(
            origins: Array<String>,
            url: String,
        ): Boolean = (origins.size == 1 && origins.first() == "*") || matchesUrl1(origins.asIterable(), url)

        private fun matchesUrl(
            origins: Collection<String>,
            url: String,
        ): Boolean = (origins.size == 1 && origins.first() == "*") || matchesUrl1(origins.asIterable(), url)

        private fun matchesUrl1(
            origins: Iterable<String>,
            url: String,
        ): Boolean =
            URI(url.removePrefix("blob:")).toURL().let {
                arrayOf("http", "https", "ws", "wss").contains(it.protocol) &&
                    origins.any { p -> it.matchesSchemeOnly(p) || it.matchesFullHost(p) || it.matchesFullPattern(p) }
            }

        private fun jsMatchCondition(origins: Array<String>): String =
            if (origins.size == 1 && origins[0] == "*") {
                "true"
            } else {
                """
            ${Json.encodeToString(
                    origins,
                )}.map(m => m.replace(/(?<origin>(?:https|wss):\/\/.*):443|(?<origin2>(?:http|ws):\/\/.*):80/, "$<origin>$<origin2>"))
                    .some(m => m === location.origin || m === location.protocol + "//" ||
                        (/(https?|wss?):\/\/\*\./.test(m) && m.startsWith(location.protocol + '//') && location.origin.endsWith(m.substring(location.protocol.length + 3))))
            """
            }

        private val initHandler by findHandler()
        private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    interface InitBrowserHandler {
        fun init(provider: KcefWebViewProvider): Unit
    }

    enum class ScriptType {
        DOCUMENT_START,
        DOCUMENT_END,
    }

    private inner class LifeSpanHandler : CefLifeSpanHandlerAdapter() {
        override fun onAfterCreated(browser: CefBrowser) {
            backgroundScope
                .launch(Dispatchers.IO) {
                    runCatching {
                        val res = browser.devToolsClient.executeDevToolsMethod("Page.enable").await()
                        Log.v(TAG, "Successfully enabled page notifications: $res")
                    }.exceptionOrNull()?.let {
                        Log.e(TAG, "Failed to enable page notifications", it)
                    }
                    runCatching {
                        val stealthArgs = buildJsonObject { put("source", STEALTH_JS) }
                        browser.devToolsClient.executeDevToolsMethod(
                            "Page.addScriptToEvaluateOnNewDocument",
                            stealthArgs.toString(),
                        ).await()
                        Log.v(TAG, "Stealth script injected")
                    }.exceptionOrNull()?.let {
                        Log.e(TAG, "Failed to inject stealth script", it)
                    }
                    injectDocumentStartScripts()
                    setUserAgent()
                    initLatch.countDown()
                }
        }

        override fun onBeforeClose(browser: CefBrowser) {
            Log.d(TAG, "Close browser")
        }

        override fun onBeforePopup(
            browser: CefBrowser,
            frame: CefFrame,
            target_url: String,
            target_frame_name: String,
        ): Boolean {
            Log.i(TAG, "Popup blocked: $target_url")
            return true
        }
    }

    private data class InitialRequestData(
        private val additionalHttpHeaders: Map<String, String>? = null,
        private val myPostData: ByteArray? = null,
    ) {
        fun apply(request: CefRequest?) {
            request?.apply {
                Log.v(TAG, "Initial request: applying headers and post data")
                if (!additionalHttpHeaders.isNullOrEmpty()) {
                    additionalHttpHeaders.forEach {
                        // TODO: Decide if this should really overwrite
                        // "Note that if this map contains any of the headers that are set by default by this WebView, such as those controlling caching, accept types or the User-Agent, their values may be overridden by this WebView's defaults."
                        setHeaderByName(it.key, it.value, true)
                    }
                }

                if (myPostData != null) {
                    this.postData =
                        CefPostData.create().apply {
                            addElement(
                                CefPostDataElement.create().apply {
                                    setToBytes(myPostData.size, myPostData)
                                },
                            )
                        }
                }
            }
        }
    }

    private class CefWebResourceRequest(
        val request: CefRequest?,
        val frame: CefFrame?,
        val redirect: Boolean,
        val includeCookies: Boolean,
    ) : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(request?.url)

        // Android only flags the main frame's own document; subresources the main frame loads are not "for" it
        override fun isForMainFrame(): Boolean =
            request?.resourceType?.let {
                it == CefRequest.ResourceType.RT_MAIN_FRAME || it == CefRequest.ResourceType.RT_NAVIGATION_PRELOAD_MAIN_FRAME
            } ?: (frame?.isMain ?: false)

        override fun isRedirect(): Boolean = redirect

        override fun hasGesture(): Boolean = false

        override fun getMethod(): String = request?.method ?: "GET"

        override fun getRequestHeaders(): Map<String, String> {
            val headers = mutableMapOf<String, String>()
            request?.getHeaderMap(headers)
            return if (includeCookies) headers else headers.filterKeys { !it.equals("Cookie", true) }
        }
    }

    private class CefPermissionRequest(
        private val url: String,
        private val permissionMask: Int,
        private val callback: CefMediaAccessCallback,
    ) : PermissionRequest() {
        override fun getOrigin(): Uri = Uri.parse(url)

        override fun getResources(): Array<String> {
            val retVal = mutableListOf<String>()
            if ((permissionMask and (1 shl 0)) > 0) retVal.add(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
            if ((permissionMask and (1 shl 1)) > 0) retVal.add(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
            return retVal.toTypedArray()
        }

        override fun grant(resources: Array<String>) {
            // TODO: respect given resource grant
            callback.Continue(permissionMask)
        }

        override fun deny() {
            callback.Cancel()
        }
    }

    private inner class DisplayHandler : CefDisplayHandlerAdapter() {
        override fun onConsoleMessage(
            browser: CefBrowser,
            level: CefSettings.LogSeverity,
            message: String,
            source: String,
            line: Int,
        ): Boolean {
            if (level == CefSettings.LogSeverity.LOGSEVERITY_ERROR || level == CefSettings.LogSeverity.LOGSEVERITY_WARNING) {
                Log.i(TAG, "Console $level $source:$line: ${message.take(300)}")
            } else {
                Log.v(TAG, "$source:$line[$level]: $message")
            }
            return true
        }

        override fun onAddressChange(
            browser: CefBrowser,
            frame: CefFrame,
            url: String,
        ) {
            Log.d(TAG, "Navigate to $url")
        }

        override fun onStatusMessage(
            browser: CefBrowser,
            value: String,
        ) {
            Log.v(TAG, "Status update: $value")
        }

        override fun onTitleChange(
            browser: CefBrowser,
            title: String,
        ) {
            lastPageTitle = title
            val tl = title.lowercase()
            val isCf =
                tl.contains("just a moment") || tl.contains("un instant") ||
                    tl.contains("attention required") || tl.contains("checking your browser")
            if (isCf && !cloudflareActive) {
                cloudflareActive = true
                Log.i(TAG, "Cloudflare challenge detected via title: $title")
            } else if (!isCf && cloudflareActive) {
                cloudflareActive = false
                Log.i(TAG, "Cloudflare challenge resolved, title: $title")
            }
        }
    }

    @Suppress("DEPRECATION")
    private inner class LoadHandler : CefLoadHandlerAdapter() {
        override fun onLoadEnd(
            browser: CefBrowser,
            frame: CefFrame,
            httpStatusCode: Int,
        ) {
            val url = frame.url ?: ""
            val isMain = frame.isMain // preserve, since it may not be valid in handler anymore
            Log.d(TAG, "Load end $url (is main frame? $isMain)")
            if (url == PRELOAD_PAGE) return

            val loadId = if (isMain) mainLoadCounter.incrementAndGet() else mainLoadCounter.get()
            if (!isMain || !url.startsWith("http")) {
                finishLoad(url, isMain, httpStatusCode)
                return
            }
            // Ask the page itself: once the challenge is passed, the real page must be reported at once,
            // even while the bypass loop has not noticed yet
            backgroundScope.launch(Dispatchers.IO) {
                val onChallenge =
                    runCatching { kotlinx.coroutines.withTimeoutOrNull(5000) { evaluateIsolatedAsync(CF_PAGE_JS) } }
                        .getOrNull()
                        ?.let { it == "true" }
                        ?: isCloudflareChallengePage()
                if (mainLoadCounter.get() != loadId) return@launch
                if (!onChallenge) {
                    if (cloudflareActive) Log.i(TAG, "Cloudflare challenge passed, loaded $url")
                    cloudflareActive = false
                    cfBypassJob?.cancel()
                    finishLoad(url, true, httpStatusCode)
                    probePage(url)
                    return@launch
                }
                cloudflareActive = true
                if (cfBypassJob?.isActive == true) {
                    Log.i(TAG, "Cloudflare challenge reloaded, bypass already running: $url")
                    return@launch
                }
                Log.i(TAG, "Cloudflare challenge on $url, starting auto-bypass")
                cfBypassJob =
                    backgroundScope.launch(Dispatchers.IO) {
                        performCloudflareBypass()
                        // Solving normally navigates to the real page, which finishes on its own.
                        // If nothing loaded since, report this page so the source gets its callback
                        delay(3000)
                        if (mainLoadCounter.get() == loadId) {
                            Log.i(TAG, "No navigation after Cloudflare bypass, finishing $url")
                            finishLoad(url, true, httpStatusCode)
                        }
                    }
            }
        }

        // Diagnostic: what a source's page really renders, to compare with what its reader expects
        private fun probePage(url: String) {
            backgroundScope.launch(Dispatchers.IO) {
                for (second in 1..15) {
                    delay(1000)
                    val snapshot =
                        runCatching { evaluateIsolatedAsync(PROBE_JS) }.getOrElse { "probe failed: ${it.message}" }
                    if (snapshot == "null") break
                    Log.i(TAG, "Page probe +${second}s $url -> $snapshot")
                }
            }
        }

        private fun finishLoad(
            url: String,
            isMain: Boolean,
            httpStatusCode: Int,
        ) {
            documentScripts.values.filter { it.type == ScriptType.DOCUMENT_END && it.matchesUrl(url) }.forEach {
                evaluateJavaScript(it.script, it.world)
            }

            handler.post {
                if (httpStatusCode == 404) {
                    viewClient.onReceivedError(
                        view,
                        WebViewClient.ERROR_FILE_NOT_FOUND,
                        "Not Found",
                        url,
                    )
                }
                if (httpStatusCode == 429) {
                    viewClient.onReceivedError(
                        view,
                        WebViewClient.ERROR_TOO_MANY_REQUESTS,
                        "Too Many Requests",
                        url,
                    )
                }
                if (httpStatusCode >= 400) {
                    // TODO: create request and response
                    // viewClient.onReceivedHttpError(_view, ...);
                }
                if (isMain) {
                    viewClient.onPageFinished(view, url)
                }
                chromeClient.onProgressChanged(view, 100)
            }
        }

        override fun onLoadError(
            browser: CefBrowser,
            frame: CefFrame,
            errorCode: CefLoadHandler.ErrorCode,
            errorText: String,
            failedUrl: String,
        ) {
            Log.w(TAG, "Load error ($failedUrl) [$errorCode]: $errorText")
            // TODO: translate correctly
            handler.post {
                viewClient.onReceivedError(view, WebViewClient.ERROR_UNKNOWN, errorText, frame.url)
            }
        }

        override fun onLoadStart(
            browser: CefBrowser,
            frame: CefFrame,
            transitionType: CefRequest.TransitionType,
        ) {
            val url = frame.url ?: ""
            if (url == PRELOAD_PAGE) return
            Log.v(TAG, "Load start, pushing mappings")
            mappings.forEach {
                val js =
                    """
                        window.${it.interfaceName} = window.${it.interfaceName} || {}
                        window.${it.interfaceName}.${it.functionName} = async function() {
                            const args = await Promise.all(Array.from(arguments));
                            return new Promise((resolve, reject) => {
                                window.${QUERY_FN}({
                                    request: JSON.stringify({
                                        functionName: ${Json.encodeToString(it.functionName)},
                                        interfaceName: ${Json.encodeToString(it.interfaceName)},
                                        args,
                                    }),
                                    persistent: false,
                                    onSuccess: resolve,
                                    onFailure: (_, err) => reject(err),
                                })
                            });
                        }
                        """
                browser.executeJavaScript(js, "SUWAYOMI ${it.toNice()}", 0)
            }

            // "This method is called once for each main frame load so a page with iframes or framesets will call onPageStarted one time for the main frame"
            if (frame.isMain) {
                handler.post { viewClient.onPageStarted(view, url, null) }
            }
        }
    }

    private inner class MessageRouterHandler : CefMessageRouterHandlerAdapter() {
        override fun onQuery(
            browser: CefBrowser,
            frame: CefFrame,
            queryId: Long,
            request: String,
            persistent: Boolean,
            callback: CefQueryCallback,
        ): Boolean {
            val invoke =
                try {
                    Json.decodeFromString<FunctionCall>(request)
                } catch (e: Exception) {
                    Log.w(TAG, "Invalid request received $e")
                    return false
                }
            // TODO: Use a map
            mappings
                .find {
                    it.functionName == invoke.functionName &&
                        it.interfaceName == invoke.interfaceName
                }?.let {
                    handler.post {
                        try {
                            Log.v(
                                TAG,
                                "Received request to invoke ${it.toNice()} with ${invoke.args.size} args",
                            )
                            // NOTE: first argument is
                            // implicitly this
                            val retval = it.fn.call(it.obj, *invoke.args)
                            callback.success(retval.toString())
                        } catch (e: Exception) {
                            Log.w(TAG, "JS-invoke on ${it.toNice()} failed:", e)
                            callback.failure(0, e.message)
                        }
                    }
                    return true
                }
            return false
        }
    }

    private inner class KcefWebMessageReplyProxy(
        val jsObject: String,
        val world: String,
    ) : JsReplyProxy.NativeJsReplyProxy {
        override fun postMessage(payload: MessagePayload) {
            val stringData =
                if (payload.type ==
                    MessagePayloadType.ARRAY_BUFFER
                ) {
                    Base64.Default.encode(payload.getAsArrayBuffer())
                } else {
                    payload.getAsString()
                }
            evaluateJavaScript(
                """window.$jsObject.__receiveMessage({
                    type: ${payload.type},
                    data: ${Json.encodeToString(stringData)}
                })""",
                world,
            ) {}
        }

        override fun executeJavaScript(
            script: String,
            callback: JavaScriptExecutionCallback,
        ) {
            evaluateJavaScript(script, world, callback)
        }

        override fun release() {
        }
    }

    private inner class WebMessageRouterHandler : CefMessageRouterHandlerAdapter() {
        override fun onQuery(
            browser: CefBrowser,
            frame: CefFrame,
            queryId: Long,
            request: String,
            persistent: Boolean,
            callback: CefQueryCallback,
        ): Boolean {
            val invoke =
                try {
                    Json.decodeFromString<WebMessageCall>(request)
                } catch (e: Exception) {
                    Log.w(TAG, "Invalid request received $e")
                    return false
                }
            webMessageMappings[Pair(invoke.world, invoke.jsObject)]?.let {
                handler.post {
                    try {
                        Log.v(
                            TAG,
                            "Received request to invoke ${invoke.jsObject} on world ${invoke.world} with ${if (invoke.type == 1) "buffer" else "string"} arg",
                        )
                        val message =
                            if (invoke.type ==
                                1
                            ) {
                                MessagePayload(Base64.Default.decode(invoke.data))
                            } else {
                                MessagePayload(invoke.data)
                            }
                        val replyProxy = JsReplyProxy.create(KcefWebMessageReplyProxy(invoke.jsObject, invoke.world))
                        it.listener.onPostMessage(
                            message,
                            Uri.parse(browser.url ?: ""),
                            Uri.parse(frame.url ?: ""),
                            frame.isMain,
                            replyProxy,
                            arrayOf(),
                        )
                        callback.success("")
                    } catch (e: Exception) {
                        Log.w(TAG, "JS-invoke ${invoke.jsObject} on world ${invoke.world} failed:", e)
                        callback.failure(0, e.message)
                    }
                }
                return true
            }
            return false
        }
    }

    private abstract class ArrayResponseResourceHandler : CefResourceHandlerAdapter() {
        protected var resolvedData: ByteArray? = null
        protected var readOffset = 0

        override fun getResponseHeaders(
            response: CefResponse,
            responseLength: IntRef,
            redirectUrl: StringRef,
        ) {
            responseLength.set(resolvedData?.size ?: 0)
            response.status = 200
            response.statusText = "OK"
            response.mimeType = "text/html"
        }

        override fun readResponse(
            dataOut: ByteArray,
            bytesToRead: Int,
            bytesRead: IntRef,
            callback: CefCallback,
        ): Boolean {
            val data = resolvedData ?: return false
            val bytesToTransfer = min(bytesToRead, data.size - readOffset)
            Log.v(
                TAG,
                "readResponse: $readOffset/${data.size}, reading $bytesToRead->$bytesToTransfer",
            )
            data.copyInto(dataOut, startIndex = readOffset, endIndex = readOffset + bytesToTransfer)
            bytesRead.set(bytesToTransfer)
            readOffset += bytesToTransfer
            return bytesToTransfer != 0
        }
    }

    private class WebResponseResourceHandler(
        val webResponse: WebResourceResponse,
        val includeCookies: Boolean,
    ) : ArrayResponseResourceHandler() {
        override fun processRequest(
            request: CefRequest,
            callback: CefCallback,
        ): Boolean {
            Log.v(TAG, "Handling request from client's response for ${request.url}")
            try {
                resolvedData = webResponse.data?.readAllBytes() ?: byteArrayOf()
                Log.v(TAG, "Resolved client response for ${resolvedData?.size} bytes")
            } catch (e: IOException) {
                Log.w(TAG, "Failed to read client data", e)
            }
            callback.Continue()
            return true
        }

        override fun getResponseHeaders(
            response: CefResponse,
            responseLength: IntRef,
            redirectUrl: StringRef,
        ) {
            super.getResponseHeaders(response, responseLength, redirectUrl)
            webResponse.responseHeaders
                ?.filterKeys { includeCookies || !it.equals("set-cookie", true) }
                ?.forEach { response.setHeaderByName(it.key, it.value, true) }
            response.status = webResponse.statusCode
            response.mimeType = webResponse.mimeType
        }
    }

    private class HtmlResponseResourceHandler(
        val html: String,
    ) : ArrayResponseResourceHandler() {
        override fun processRequest(
            request: CefRequest,
            callback: CefCallback,
        ): Boolean {
            Log.v(TAG, "Handling request from HTML cache for ${request.url}")
            resolvedData = html.toByteArray()
            callback.Continue()
            return true
        }
    }

    private inner class ResourceRequestHandler : CefResourceRequestHandlerAdapter() {
        override fun onBeforeResourceLoad(
            browser: CefBrowser?,
            frame: CefFrame?,
            request: CefRequest,
        ): Boolean {
            val isInitialLoad = frame?.url ?: "" == PRELOAD_PAGE && request.method == "GET"
            Log.v(TAG, "Resource request ${request.method} ${request.url} is initial? $isInitialLoad")

            initialRequestData?.apply(request)
            initialRequestData = null

            originMatchedHeaders.filter { matchesUrl(it.value, request.url) }.map { it.key }.groupBy { it.name.lowercase() }.forEach {
                // "If multiple headers with the same name but different values match a request, then all the values will be sent in a comma-separated list of values following the guidance for repeated header fields. This does not take into account whether such merging is safe."
                request.setHeaderByName(it.value.first().name, it.value.joinToString(", ") { it.value }, true)
            }

            // TODO: we should be calling this on the handler, since CEF calls us on its IO thread
            // thus if a client tried to use WebView#loadUrl as the docs suggest, this fails
            val cancel =
                !isInitialLoad &&
                    viewClient.shouldOverrideUrlLoading(
                        view,
                        CefWebResourceRequest(request, frame, false, settings.getIncludeCookiesOnIntercept()),
                    )
            Log.v(TAG, "Resource ${request.url}, result is cancel? $cancel")

            handler.post { viewClient.onLoadResource(view, frame?.url) }

            return cancel || settings.blockNetworkLoads
        }

        override fun getResourceHandler(
            browser: CefBrowser,
            frame: CefFrame,
            request: CefRequest,
        ): CefResourceHandler? {
            val isInitialLoad = frame.url == PRELOAD_PAGE && request.method == "GET"
            Log.v(TAG, "Request ${request.method} ${request.url} is initial? $isInitialLoad")
            // NOTE: we should be calling this on the handler, since CEF calls us on its IO thread
            // but docs say "This method is called on a thread other than the UI thread" so should be fine
            val requestHost = runCatching { URI(request.url).host }.getOrNull().orEmpty()
            // Turnstile also talks to subdomains of its host; a source that blocks them leaves the challenge looping
            val isChallengeRequest = requestHost == CF_CHALLENGE_HOST || requestHost.endsWith(".$CF_CHALLENGE_HOST")
            val response =
                if (isInitialLoad || isChallengeRequest) {
                    null
                } else {
                    viewClient.shouldInterceptRequest(
                        view,
                        CefWebResourceRequest(request, frame, false, settings.getIncludeCookiesOnIntercept()),
                    )
                }
            if (response == null) {
                // prefer user's response override
                urlHttpMapping[request.url.trimEnd('/')]?.let {
                    return HtmlResponseResourceHandler(it)
                }
            }
            if (response != null && response.statusCode >= 400) {
                Log.i(TAG, "Source answered ${request.method} ${request.url.take(200)} with ${response.statusCode} (${request.resourceType})")
            }
            return response?.let { WebResponseResourceHandler(it, settings.getIncludeCookiesOnIntercept()) }
        }
    }

    @Suppress("DEPRECATION")
    private inner class RequestHandler : CefRequestHandlerAdapter() {
        override fun getResourceRequestHandler(
            browser: CefBrowser,
            frame: CefFrame,
            request: CefRequest,
            isNavigation: Boolean,
            isDownload: Boolean,
            requestInitiator: String,
            disableDefaultHandling: BoolRef,
        ): CefResourceRequestHandler = ResourceRequestHandler()

        override fun onRenderProcessTerminated(
            browser: CefBrowser,
            status: CefRequestHandler.TerminationStatus,
            errorCode: Int,
            errorString: String,
        ) {
            handler.post {
                viewClient.onRenderProcessGone(
                    view,
                    object : RenderProcessGoneDetail() {
                        override fun didCrash(): Boolean = status == CefRequestHandler.TerminationStatus.TS_PROCESS_CRASHED

                        override fun rendererPriorityAtExit(): Int = -1
                    },
                )
            }
        }
    }

    private inner class PermissionHandler : CefPermissionHandler {
        override fun onRequestMediaAccessPermission(
            browser: CefBrowser,
            frame: CefFrame,
            requestingUrl: String,
            requestedPermissions: Int,
            callback: CefMediaAccessCallback,
        ): Boolean {
            handler.post {
                Log.v(TAG, "Checking permission for $requestingUrl: $requestedPermissions")
                chromeClient.onPermissionRequest(CefPermissionRequest(requestingUrl, requestedPermissions, callback))
            }
            return true
        }
    }

    private class RenderHandler : CefRenderHandlerAdapter() {
        override fun getViewRect(browser: CefBrowser): Rectangle = Rectangle(0, 0, WIDTH, HEIGHT)

        override fun getScreenInfo(
            browser: CefBrowser,
            screenInfo: CefScreenInfo,
        ): Boolean {
            screenInfo.Set(
                1.0,
                24,
                8,
                false,
                Rectangle(0, 0, SCREEN_WIDTH, SCREEN_HEIGHT),
                Rectangle(0, 0, SCREEN_WIDTH, SCREEN_HEIGHT - TASKBAR_HEIGHT),
            )
            return true
        }

        // The window sits below the browser's toolbar, as a real one would
        override fun getScreenPoint(
            browser: CefBrowser,
            viewPoint: Point,
        ): Point = Point(viewPoint.x, viewPoint.y + (SCREEN_HEIGHT - TASKBAR_HEIGHT - HEIGHT))

        override fun onPaint(
            browser: CefBrowser,
            popup: Boolean,
            dirtyRects: Array<Rectangle>,
            buffer: ByteBuffer,
            width: Int,
            height: Int,
        ) {
            // do nothing
        }
    }

    override fun init(
        javaScriptInterfaces: Map<String, Any>?,
        privateBrowsing: Boolean,
    ) {
        Log.v(TAG, "KcefWebViewProvider: initialize")
        destroy()
        kcefClient =
            runBlocking {
                CefHelper.createClient().apply {
                    addLifeSpanHandler(LifeSpanHandler())
                    addDisplayHandler(DisplayHandler())
                    addLoadHandler(LoadHandler())
                    addRequestHandler(RequestHandler())
                    addPermissionHandler(PermissionHandler())

                    val config = CefMessageRouter.CefMessageRouterConfig()
                    config.jsQueryFunction = QUERY_FN
                    config.jsCancelFunction = QUERY_CANCEL_FN
                    addMessageRouter(CefMessageRouter.create(config, MessageRouterHandler()))
                    val messageConfig = CefMessageRouter.CefMessageRouterConfig()
                    messageConfig.jsQueryFunction = WEBMESSAGE_FN
                    messageConfig.jsCancelFunction = WEBMESSAGE_CANCEL_FN
                    addMessageRouter(CefMessageRouter.create(messageConfig, WebMessageRouterHandler()))
                }
            }
        initHandler?.init(this)

        browser =
            kcefClient!!
                .createBrowser(
                    PRELOAD_PAGE,
                    CefRendering.CefRenderingWithHandler(renderHandler, JPanel()),
                    false,
                ).apply {
                    // NOTE: Without this, we don't seem to be receiving any events
                    createImmediately()
                }
        initLatch.await()
    }

    fun getSource(getter: (String) -> Unit) {
        browser!!.getSource(getter)
    }

    // Deprecated - should never be called
    override fun setHorizontalScrollbarOverlay(overlay: Boolean): Unit = throw RuntimeException("Stub!")

    // Deprecated - should never be called
    override fun setVerticalScrollbarOverlay(overlay: Boolean): Unit = throw RuntimeException("Stub!")

    // Deprecated - should never be called
    override fun overlayHorizontalScrollbar(): Boolean = throw RuntimeException("Stub!")

    // Deprecated - should never be called
    override fun overlayVerticalScrollbar(): Boolean = throw RuntimeException("Stub!")

    override fun getVisibleTitleHeight(): Int = throw RuntimeException("Stub!")

    override fun getCertificate(): SslCertificate = throw RuntimeException("Stub!")

    override fun setCertificate(certificate: SslCertificate): Unit = throw RuntimeException("Stub!")

    override fun savePassword(
        host: String,
        username: String,
        password: String,
    ): Unit = throw RuntimeException("Stub!")

    override fun setHttpAuthUsernamePassword(
        host: String,
        realm: String,
        username: String,
        password: String,
    ): Unit = throw RuntimeException("Stub!")

    override fun getHttpAuthUsernamePassword(
        host: String,
        realm: String,
    ): Array<String> = throw RuntimeException("Stub!")

    override fun destroy() {
        browser?.dispose()
        browser = null
        kcefClient?.dispose()
        kcefClient = null
    }

    override fun setNetworkAvailable(networkUp: Boolean): Unit = throw RuntimeException("Stub!")

    override fun saveState(outState: Bundle): WebBackForwardList = throw RuntimeException("Stub!")

    override fun savePicture(
        b: Bundle,
        dest: File,
    ): Boolean = throw RuntimeException("Stub!")

    override fun restorePicture(
        b: Bundle,
        src: File,
    ): Boolean = throw RuntimeException("Stub!")

    override fun restoreState(inState: Bundle): WebBackForwardList = throw RuntimeException("Stub!")

    override fun loadUrl(
        loadUrl: String,
        additionalHttpHeaders: Map<String, String>,
    ) {
        chromeClient.onProgressChanged(view, 0)
        initialRequestData = InitialRequestData(additionalHttpHeaders = additionalHttpHeaders)
        load(loadUrl)
        Log.d(TAG, "Page loaded at URL $loadUrl")
    }

    override fun loadUrl(url: String) {
        chromeClient.onProgressChanged(view, 0)
        load(url)
        Log.d(TAG, "Page loaded at URL $url")
    }

    override fun postUrl(
        url: String,
        postData: ByteArray,
    ) {
        chromeClient.onProgressChanged(view, 0)
        initialRequestData = InitialRequestData(myPostData = postData)
        load(url)
        Log.d(TAG, "Page posted at URL $url")
    }

    override fun loadData(
        data: String,
        mimeType: String?,
        encoding: String?,
    ) {
        loadDataWithBaseURL(null, data, mimeType, encoding, null)
    }

    override fun loadDataWithBaseURL(
        baseUrl: String?,
        data: String,
        mimeType: String?,
        encoding: String?,
        historyUrl: String?,
    ) {
        chromeClient.onProgressChanged(view, 0)
        val url = baseUrl ?: "about:blank"
        urlHttpMapping[url.trimEnd('/')] = data

        load(url)
        Log.d(TAG, "Page loaded from data at base URL $baseUrl")
    }

    private fun load(url: String) {
        runBlocking {
            backgroundScope
                .launch(Dispatchers.IO) {
                    setUserAgent()
                }.join()
        }
        // we load the preload page here briefly to ensure isInitialLoad can properly detect this Load* call
        browser!!.also {
            it.loadURL(PRELOAD_PAGE)
            it.stopLoad()
            it.loadURL(url)
        }
    }

    override fun evaluateJavaScript(
        script: String,
        resultCallback: ValueCallback<String>?,
    ) {
        browser!!.evaluateJavaScript(script.removePrefix("javascript:")) {
            Log.v(TAG, "JS returned: $it")
            handler.post { resultCallback?.onReceiveValue(it) }
        }
    }

    fun evaluateJavaScript(
        script: String,
        worldName: String,
        resultCallback: JavaScriptExecutionCallback,
    ) {
        val worldId = getJavaScriptWorld(worldName)
        browser!!.evaluateJavaScript(
            script,
            worldId,
            object : JavaScriptExecutionCallback {
                override fun onError(errorCode: Int) {
                    handler.post { resultCallback.onError(errorCode) }
                }

                override fun onSuccess(result: String) {
                    handler.post { resultCallback.onSuccess(result) }
                }
            },
        )
    }

    fun evaluateJavaScript(
        script: String,
        worldName: String,
        resultCallback: ValueCallback<String>? = null,
    ) {
        val worldId = getJavaScriptWorld(worldName)
        browser!!.evaluateJavaScript(script, worldId) {
            Log.v(TAG, "JS returned: $it")
            handler.post { resultCallback?.onReceiveValue(it) }
        }
    }

    override fun saveWebArchive(filename: String): Unit = throw RuntimeException("Stub!")

    override fun saveWebArchive(
        basename: String,
        autoname: Boolean,
        callback: ValueCallback<String>,
    ): Unit = throw RuntimeException("Stub!")

    override fun stopLoading() {
        browser?.stopLoad()
    }

    override fun reload() {
        browser!!.reload()
    }

    override fun canGoBack(): Boolean = browser!!.canGoBack()

    override fun goBack() {
        browser!!.goBack()
    }

    override fun canGoForward(): Boolean = browser!!.canGoForward()

    override fun goForward() {
        browser!!.goForward()
    }

    override fun canGoBackOrForward(steps: Int): Boolean = throw RuntimeException("Stub!")

    override fun goBackOrForward(steps: Int): Unit = throw RuntimeException("Stub!")

    override fun isPrivateBrowsingEnabled(): Boolean = throw RuntimeException("Stub!")

    override fun pageUp(top: Boolean): Boolean = throw RuntimeException("Stub!")

    override fun pageDown(bottom: Boolean): Boolean = throw RuntimeException("Stub!")

    override fun insertVisualStateCallback(
        requestId: Long,
        callback: VisualStateCallback,
    ) {
        // CEF does not expose RenderHost::InsertVisualStateCallback, so wait for the page's next frame instead:
        // sources wait on this before they touch the page, and without an answer only their own timeout let them go on,
        // a second late, after they had already read the page as it was before their last swipe
        backgroundScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(VISUAL_STATE_TIMEOUT_MS) {
                runCatching {
                    evaluateIsolatedAsync(
                        "new Promise(function(r){requestAnimationFrame(function(){requestAnimationFrame(function(){r(1)})})})",
                    )
                }
            }
            handler.post { callback.onComplete(requestId) }
        }
    }

    override fun clearView(): Unit = throw RuntimeException("Stub!")

    override fun capturePicture(): Picture = throw RuntimeException("Stub!")

    override fun createPrintDocumentAdapter(documentName: String): PrintDocumentAdapter = throw RuntimeException("Stub!")

    override fun getScale(): Float = throw RuntimeException("Stub!")

    override fun setInitialScale(scaleInPercent: Int): Unit = throw RuntimeException("Stub!")

    override fun invokeZoomPicker(): Unit = throw RuntimeException("Stub!")

    override fun getHitTestResult(): HitTestResult = throw RuntimeException("Stub!")

    override fun requestFocusNodeHref(hrefMsg: Message): Unit = throw RuntimeException("Stub!")

    override fun requestImageRef(msg: Message): Unit = throw RuntimeException("Stub!")

    override fun getUrl(): String = browser!!.url

    override fun getOriginalUrl(): String = browser!!.url

    override fun getTitle(): String = throw RuntimeException("Stub!")

    override fun getFavicon(): Bitmap = throw RuntimeException("Stub!")

    override fun getTouchIconUrl(): String = throw RuntimeException("Stub!")

    override fun getProgress(): Int = throw RuntimeException("Stub!")

    override fun getContentHeight(): Int = HEIGHT

    override fun getContentWidth(): Int = WIDTH

    override fun pauseTimers() {
        Log.v(TAG, "pauseTimers: doing nothing")
    }

    override fun resumeTimers() {
        Log.v(TAG, "resumeTimers: doing nothing")
    }

    override fun onPause() {
        Log.v(TAG, "onPause: doing nothing")
    }

    override fun onResume() {
        Log.v(TAG, "onResume: doing nothing")
    }

    override fun isPaused(): Boolean = false

    override fun freeMemory(): Unit = throw RuntimeException("Stub!")

    override fun clearCache(includeDiskFiles: Boolean): Unit = throw RuntimeException("Stub!")

    override fun clearFormData(): Unit = throw RuntimeException("Stub!")

    override fun clearHistory(): Unit = throw RuntimeException("Stub!")

    override fun clearSslPreferences(): Unit = throw RuntimeException("Stub!")

    override fun copyBackForwardList(): WebBackForwardList = throw RuntimeException("Stub!")

    override fun setFindListener(listener: WebView.FindListener): Unit = throw RuntimeException("Stub!")

    override fun findNext(forward: Boolean): Unit = throw RuntimeException("Stub!")

    override fun findAll(find: String): Int = throw RuntimeException("Stub!")

    override fun findAllAsync(find: String): Unit = throw RuntimeException("Stub!")

    override fun showFindDialog(
        text: String,
        showIme: Boolean,
    ): Boolean = throw RuntimeException("Stub!")

    override fun clearMatches(): Unit = throw RuntimeException("Stub!")

    override fun documentHasImages(response: Message): Unit = throw RuntimeException("Stub!")

    override fun setWebViewClient(client: WebViewClient) {
        viewClient = client
    }

    override fun getWebViewClient(): WebViewClient = viewClient

    override fun getWebViewRenderProcess(): WebViewRenderProcess? = throw RuntimeException("Stub!")

    override fun setWebViewRenderProcessClient(
        executor: Executor?,
        client: WebViewRenderProcessClient?,
    ): Unit = throw RuntimeException("Stub!")

    override fun getWebViewRenderProcessClient(): WebViewRenderProcessClient? = throw RuntimeException("Stub!")

    override fun setDownloadListener(listener: DownloadListener): Unit = throw RuntimeException("Stub!")

    override fun setWebChromeClient(client: WebChromeClient) {
        chromeClient = client
    }

    override fun getWebChromeClient(): WebChromeClient = chromeClient

    @Suppress("DEPRECATION")
    override fun setPictureListener(listener: PictureListener): Unit = throw RuntimeException("Stub!")

    @Serializable
    private data class FunctionCall(
        val interfaceName: String,
        val functionName: String,
        val args: Array<String>,
    )

    @Serializable
    private data class WebMessageCall(
        val jsObject: String,
        val world: String,
        val type: Int,
        val data: String,
    )

    private data class FunctionMapping(
        val interfaceName: String,
        val functionName: String,
        val obj: Any,
        val fn: KFunction<*>,
    ) {
        fun toNice(): String = "$interfaceName.$functionName"
    }

    override fun addJavascriptInterface(
        obj: Any,
        interfaceName: String,
    ) {
        val cls = obj::class
        mappings.addAll(
            cls.declaredMemberFunctions.map {
                // This is ridiculous, but necessary, otherwise "public final" throws
                it.javaMethod?.isAccessible = true
                val map = FunctionMapping(interfaceName, it.name, obj, it)
                Log.v(TAG, "Exposing: ${map.toNice()}")
                map
            },
        )
    }

    override fun removeJavascriptInterface(interfaceName: String) {
        val removed = mappings.removeAll { it.interfaceName == interfaceName }
        Log.v(TAG, if (removed) "Removed interface mappings for $interfaceName" else "No interface mappings for $interfaceName to remove")
    }

    override fun createWebMessageChannel(): Array<WebMessagePort> = throw RuntimeException("Stub!")

    override fun postMessageToMainFrame(
        message: WebMessage,
        targetOrigin: Uri,
    ): Unit = throw RuntimeException("Stub!")

    override fun getSettings(): WebSettings = settings

    override fun setMapTrackballToArrowKeys(setMap: Boolean): Unit = throw RuntimeException("Stub!")

    override fun flingScroll(
        vx: Int,
        vy: Int,
    ): Unit = throw RuntimeException("Stub!")

    override fun getZoomControls(): View = throw RuntimeException("Stub!")

    override fun canZoomIn(): Boolean = throw RuntimeException("Stub!")

    override fun canZoomOut(): Boolean = throw RuntimeException("Stub!")

    override fun zoomBy(zoomFactor: Float): Boolean = throw RuntimeException("Stub!")

    override fun zoomIn(): Boolean = throw RuntimeException("Stub!")

    override fun zoomOut(): Boolean = throw RuntimeException("Stub!")

    override fun dumpViewHierarchyWithProperties(
        out: BufferedWriter,
        level: Int,
    ): Unit = throw RuntimeException("Stub!")

    override fun findHierarchyView(
        className: String,
        hashCode: Int,
    ): View = throw RuntimeException("Stub!")

    override fun setRendererPriorityPolicy(
        rendererRequestedPriority: Int,
        waivedWhenNotVisible: Boolean,
    ): Unit = throw RuntimeException("Stub!")

    override fun getRendererRequestedPriority(): Int = throw RuntimeException("Stub!")

    override fun getRendererPriorityWaivedWhenNotVisible(): Boolean = throw RuntimeException("Stub!")

    @SuppressWarnings("unused")
    override fun setTextClassifier(textClassifier: TextClassifier?) {
    }

    override fun getTextClassifier(): TextClassifier = TextClassifier.NO_OP

    // -------------------------------------------------------------------------
    // Provider internal methods
    // -------------------------------------------------------------------------

    private val viewDelegate = KcefViewDelegate()

    override fun getViewDelegate(): ViewDelegate = viewDelegate

    override fun getScrollDelegate(): ScrollDelegate = throw RuntimeException("Stub!")

    override fun notifyFindDialogDismissed(): Unit = throw RuntimeException("Stub!")

    // -------------------------------------------------------------------------
    // View / ViewGroup delegation methods
    // -------------------------------------------------------------------------

    inner class KcefViewDelegate : ViewDelegate {
        override fun shouldDelayChildPressedState(): Boolean = throw RuntimeException("Stub!")

        override fun onProvideVirtualStructure(structure: android.view.ViewStructure): Unit = throw RuntimeException("Stub!")

        override fun onProvideAutofillVirtualStructure(
            @SuppressWarnings("unused") structure: android.view.ViewStructure,
            @SuppressWarnings("unused") flags: Int,
        ) {
        }

        override fun autofill(
            @SuppressWarnings("unused") values: SparseArray<AutofillValue>,
        ) {
        }

        override fun isVisibleToUserForAutofill(
            @SuppressWarnings("unused") virtualId: Int,
        ): Boolean {
            return true // true is the default value returned by View.isVisibleToUserForAutofill()
        }

        override fun onProvideContentCaptureStructure(
            @SuppressWarnings("unused") structure: android.view.ViewStructure,
            @SuppressWarnings("unused") flags: Int,
        ) {
        }

        override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = throw RuntimeException("Stub!")

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo): Unit = throw RuntimeException("Stub!")

        override fun onInitializeAccessibilityEvent(event: AccessibilityEvent): Unit = throw RuntimeException("Stub!")

        override fun performAccessibilityAction(
            action: Int,
            arguments: Bundle,
        ): Boolean = throw RuntimeException("Stub!")

        override fun setOverScrollMode(mode: Int): Unit = throw RuntimeException("Stub!")

        override fun setScrollBarStyle(style: Int): Unit = throw RuntimeException("Stub!")

        override fun onDrawVerticalScrollBar(
            canvas: Canvas,
            scrollBar: Drawable,
            l: Int,
            t: Int,
            r: Int,
            b: Int,
        ): Unit = throw RuntimeException("Stub!")

        override fun onOverScrolled(
            scrollX: Int,
            scrollY: Int,
            clampedX: Boolean,
            clampedY: Boolean,
        ): Unit = throw RuntimeException("Stub!")

        override fun onWindowVisibilityChanged(visibility: Int): Unit = throw RuntimeException("Stub!")

        override fun onDraw(canvas: Canvas): Unit = throw RuntimeException("Stub!")

        override fun setLayoutParams(layoutParams: LayoutParams): Unit = throw RuntimeException("Stub!")

        override fun performLongClick(): Boolean = throw RuntimeException("Stub!")

        override fun onConfigurationChanged(newConfig: Configuration): Unit = throw RuntimeException("Stub!")

        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection = throw RuntimeException("Stub!")

        override fun onDragEvent(event: DragEvent): Boolean = throw RuntimeException("Stub!")

        override fun onKeyMultiple(
            keyCode: Int,
            repeatCount: Int,
            event: KeyEvent,
        ): Boolean = throw RuntimeException("Stub!")

        override fun onKeyDown(
            keyCode: Int,
            event: KeyEvent,
        ): Boolean = throw RuntimeException("Stub!")

        override fun onKeyUp(
            keyCode: Int,
            event: KeyEvent,
        ): Boolean = throw RuntimeException("Stub!")

        override fun onAttachedToWindow(): Unit = throw RuntimeException("Stub!")

        override fun onDetachedFromWindow(): Unit = throw RuntimeException("Stub!")

        override fun onMovedToDisplay(
            displayId: Int,
            config: Configuration,
        ) {
        }

        override fun onVisibilityChanged(
            changedView: View,
            visibility: Int,
        ): Unit = throw RuntimeException("Stub!")

        override fun onWindowFocusChanged(hasWindowFocus: Boolean): Unit = throw RuntimeException("Stub!")

        override fun onFocusChanged(
            focused: Boolean,
            direction: Int,
            previouslyFocusedRect: Rect,
        ): Unit = throw RuntimeException("Stub!")

        override fun setFrame(
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ): Boolean = throw RuntimeException("Stub!")

        override fun onSizeChanged(
            w: Int,
            h: Int,
            ow: Int,
            oh: Int,
        ): Unit = throw RuntimeException("Stub!")

        override fun onScrollChanged(
            l: Int,
            t: Int,
            oldl: Int,
            oldt: Int,
        ): Unit = throw RuntimeException("Stub!")

        override fun dispatchKeyEvent(event: KeyEvent): Boolean = throw RuntimeException("Stub!")

        // Where the current finger went down and last was, in CSS pixels, and whether it moved far enough to scroll
        private var touchStart: Pair<Float, Float>? = null
        private var touchLast: Pair<Float, Float>? = null
        private var touchScrolling = false

        // The off-screen browser doesn't turn touches into taps or scrolls reliably, so a finger is replayed the way a
        // desktop user would do the same: a tap becomes a mouse click, a swipe scrolls the page by the distance moved.
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            val browser = browser ?: return false
            // the view gets physical pixels, the browser expects them in its own (css) pixels
            val density = view.resources.displayMetrics.density
            val x = ev.x / density
            val y = ev.y / density
            val component = browser.uiComponent ?: JPanel()
            fun mouse(
                id: Int,
                modifiers: Int = 0,
                button: Int = AwtMouseEvent.NOBUTTON,
            ) = browser.sendMouseEvent(
                AwtMouseEvent(component, id, System.currentTimeMillis(), modifiers, x.toInt(), y.toInt(), 1, false, button),
            )
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchStart = x to y
                    touchLast = x to y
                    touchScrolling = false
                    mouse(AwtMouseEvent.MOUSE_MOVED)
                }
                MotionEvent.ACTION_MOVE -> {
                    val start = touchStart ?: return true
                    if (!touchScrolling && hypot(x - start.first, y - start.second) > TOUCH_SLOP) touchScrolling = true
                    touchLast = x to y
                }
                MotionEvent.ACTION_UP -> {
                    if (touchStart != null && !touchScrolling) {
                        Log.i(TAG, "Source tap at ($x, $y)")
                        probeTap(x, y)
                        mouse(AwtMouseEvent.MOUSE_MOVED)
                        mouse(AwtMouseEvent.MOUSE_PRESSED, InputEvent.BUTTON1_DOWN_MASK, AwtMouseEvent.BUTTON1)
                        mouse(AwtMouseEvent.MOUSE_RELEASED, 0, AwtMouseEvent.BUTTON1)
                        // The source's pages are served to a phone, so their controls listen for touch, not a mouse:
                        // replay the tap as a real finger press and release too, so those touch handlers fire
                        fun tap(type: CefTouchEvent.EventType) =
                            browser.sendTouchEvent(
                                CefTouchEvent(
                                    0,
                                    x,
                                    y,
                                    10.0f,
                                    10.0f,
                                    0.0f,
                                    1.0f,
                                    type,
                                    0,
                                    CefTouchEvent.PointerType.TOUCH,
                                ),
                            )
                        tap(CefTouchEvent.EventType.PRESSED)
                        tap(CefTouchEvent.EventType.RELEASED)
                    } else if (touchScrolling) {
                        // One instant scroll by the whole distance, done before the source reads the page or taps again:
                        // scrolling as the finger moved left scrolls still running, or animating, when it next tapped
                        val start = touchStart!!
                        val dx = start.first - x
                        val dy = start.second - y
                        val scrolled =
                            runBlocking {
                                withTimeoutOrNull(SCROLL_TIMEOUT_MS) {
                                    runCatching {
                                        evaluateIsolatedAsync(
                                            "(function(){window.scrollBy({left:$dx,top:$dy,behavior:'instant'});return Math.round(scrollY)})()",
                                        )
                                    }.getOrNull()
                                }
                            }
                        Log.i(TAG, "Source swipe by $dy, page now at $scrolled")
                        probeTap(x, y)
                    }
                    touchStart = null
                    touchLast = null
                    touchScrolling = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    touchStart = null
                    touchLast = null
                    touchScrolling = false
                }
            }
            return true
        }

        override fun onHoverEvent(event: MotionEvent): Boolean = throw RuntimeException("Stub!")

        override fun onGenericMotionEvent(event: MotionEvent): Boolean = throw RuntimeException("Stub!")

        override fun onTrackballEvent(ev: MotionEvent): Boolean = throw RuntimeException("Stub!")

        override fun requestFocus(
            direction: Int,
            previouslyFocusedRect: Rect,
        ): Boolean = throw RuntimeException("Stub!")

        override fun onMeasure(
            widthMeasureSpec: Int,
            heightMeasureSpec: Int,
        ): Unit = throw RuntimeException("Stub!")

        override fun requestChildRectangleOnScreen(
            child: View,
            rect: Rect,
            immediate: Boolean,
        ): Boolean = throw RuntimeException("Stub!")

        override fun setBackgroundColor(color: Int): Unit = throw RuntimeException("Stub!")

        override fun setLayerType(
            layerType: Int,
            paint: Paint,
        ) {
            // ignore
        }

        override fun preDispatchDraw(canvas: Canvas): Unit = throw RuntimeException("Stub!")

        override fun onStartTemporaryDetach(): Unit = throw RuntimeException("Stub!")

        override fun onFinishTemporaryDetach(): Unit = throw RuntimeException("Stub!")

        override fun onActivityResult(
            requestCode: Int,
            resultCode: Int,
            data: Intent,
        ): Unit = throw RuntimeException("Stub!")

        override fun getHandler(originalHandler: Handler): Handler = throw RuntimeException("Stub!")

        override fun findFocus(originalFocusedView: View): View = throw RuntimeException("Stub!")

        @SuppressWarnings("unused")
        override fun onCheckIsTextEditor(): Boolean = false

        @SuppressWarnings("unused")
        override fun onApplyWindowInsets(insets: WindowInsets?): WindowInsets? = null

        @SuppressWarnings("unused")
        override fun onResolvePointerIcon(
            event: MotionEvent,
            pointerIndex: Int,
        ): PointerIcon? = null
    }

    class KcefScrollDelegate : ScrollDelegate {
        override fun computeHorizontalScrollRange(): Int = throw RuntimeException("Stub!")

        override fun computeHorizontalScrollOffset(): Int = throw RuntimeException("Stub!")

        override fun computeVerticalScrollRange(): Int = throw RuntimeException("Stub!")

        override fun computeVerticalScrollOffset(): Int = throw RuntimeException("Stub!")

        override fun computeVerticalScrollExtent(): Int = throw RuntimeException("Stub!")

        override fun computeScroll(): Unit = throw RuntimeException("Stub!")
    }

    // -------------------------------------------------------------------------
    // Chromium / Glue methods
    // -------------------------------------------------------------------------

    private data class InjectedScript(
        val script: String,
        val type: ScriptType,
        val origins: Array<String>,
        val world: String,
    ) {
        var injectedScriptIdentifier: String? = null

        fun matchesUrl(url: String): Boolean = matchesUrl(origins, url)
    }

    private data class WebMessageMapping(
        val listener: WebMessageListener,
        val origins: Array<String>,
    ) {
        var injectedScriptIdentifier: String? = null
    }

    private data class HeaderValuePair(
        val name: String,
        val value: String,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is HeaderValuePair) return false
            return name.equals(other.name, ignoreCase = true) && value.equals(other.value)
        }

        override fun hashCode(): Int = 31 * name.lowercase().hashCode() + value.hashCode()
    }

    fun getPrimaryContainerView(): WebView = view

    fun addJavaScriptOnEvent(
        script: String,
        type: ScriptType,
        allowedOrigin: Array<String>,
        worldName: String,
    ): ScriptHandler {
        if (allowedOrigin.any { TextUtils.isEmpty(it) }) throw Exception("allowedOriginRules can't be null or empty")

        val scriptId = documentScriptIdCounter++
        documentScripts[scriptId] =
            InjectedScript(
                script,
                type,
                if (allowedOrigin.size == 0 ||
                    allowedOrigin.contains("*")
                ) {
                    arrayOf("*")
                } else {
                    allowedOrigin
                },
                worldName,
            )
        runBlocking {
            backgroundScope
                .launch(Dispatchers.IO) {
                    injectDocumentStartScripts()
                }.join()
        }
        return ScriptHandler(this, scriptId)
    }

    fun addDocumentStartJavaScript(
        script: String,
        allowedOrigin: Array<String>,
    ) = addJavaScriptOnEvent(script, ScriptType.DOCUMENT_START, allowedOrigin, PAGE_WORLD_NAME)

    fun removeDocumentStartJavaScript(scriptId: Int) {
        documentScripts.remove(scriptId)?.let {
            it.injectedScriptIdentifier?.let {
                runBlocking {
                    backgroundScope
                        .launch(Dispatchers.IO) {
                            removeDocumentStartJavaScript(it)
                        }.join()
                }
            }
        }
    }

    private suspend fun removeDocumentStartJavaScript(id: String) {
        val args =
            buildJsonObject {
                put("identifier", id)
            }
        runCatching {
            val res = browser?.devToolsClient?.executeDevToolsMethod("Page.removeScriptToEvaluateOnNewDocument", args.toString())?.await()
            Log.v(TAG, "Successfully removed script: $res")
        }.exceptionOrNull()?.let {
            Log.e(TAG, "Failed to remove script", it)
        }
    }

    @OptIn(kotlin.ExperimentalStdlibApi::class)
    private fun getFrameId(): String =
        frameIdentifierMapping.getOrPutIfMissing(browser!!.mainFrame.identifier) {
            runBlocking {
                val res = browser!!.devToolsClient.executeDevToolsMethod("Page.getFrameTree").await()
                Json
                    .parseToJsonElement(res)
                    .jsonObject
                    .get("frameTree")!!
                    .jsonObject
                    .get("frame")!!
                    .jsonObject
                    .get("id")!!
                    .jsonPrimitive
                    .content
            }
        }

    @OptIn(kotlin.ExperimentalStdlibApi::class)
    fun getJavaScriptWorld(name: String): Int {
        if (TextUtils.isEmpty(name)) return 0
        val frameId = getFrameId()
        return worldMapping.getOrPutIfMissing(Pair(frameId, name)) {
            runBlocking {
                val args =
                    buildJsonObject {
                        put("frameId", frameId)
                        put("worldName", name)
                    }
                val res = browser!!.devToolsClient.executeDevToolsMethod("Page.createIsolatedWorld", args.toString()).await()
                Json
                    .parseToJsonElement(res)
                    .jsonObject
                    .get("executionContextId")!!
                    .jsonPrimitive
                    .int
            }
        }
    }

    fun addWebMessageListener(
        jsObjectName: String,
        allowedOriginRules: Array<String>,
        listener: WebMessageListener,
        worldName: String,
    ) {
        if (allowedOriginRules.any { TextUtils.isEmpty(it) }) throw Exception("allowedOriginRules can't be null or empty")
        if (webMessageMappings.containsKey(Pair(worldName, jsObjectName))) throw Exception("duplicate jsObjectName")
        webMessageMappings[Pair(worldName, jsObjectName)] =
            WebMessageMapping(
                listener,
                if (allowedOriginRules.size == 0 ||
                    allowedOriginRules.contains("*")
                ) {
                    arrayOf("*")
                } else {
                    allowedOriginRules
                },
            )

        // NOTE: "The injected object from addWebMessageListener API will be injected first and the script can rely on the injected object to send messages to the app."
        // So we unregister all documentStart scripts, then re-register them after the web message has been registered
        runBlocking {
            backgroundScope
                .launch(Dispatchers.IO) {
                    coroutineScope {
                        documentScripts.values
                            .filter { it.type == ScriptType.DOCUMENT_START && it.injectedScriptIdentifier != null }
                            .map {
                                async {
                                    val id = it.injectedScriptIdentifier!!
                                    it.injectedScriptIdentifier = null
                                    removeDocumentStartJavaScript(id)
                                }
                            }.awaitAll()
                    }
                    injectDocumentStartScripts()
                }.join()
        }
    }

    fun getProfile() = profile

    fun setOriginMatchedHeader(
        name: String,
        value: String,
        originRules: Set<String>,
    ) {
        originMatchedHeaders[HeaderValuePair(name, value)] = LinkedHashSet(originRules)
    }

    fun addOriginMatchedHeader(
        name: String,
        value: String,
        originRules: Set<String>,
    ) {
        val origins = originMatchedHeaders.getOrPut(HeaderValuePair(name, value)) { linkedSetOf() }
        origins.addAll(originRules)
    }

    fun hasOriginMatchedHeader(name: String): Boolean = originMatchedHeaders.keys.any { it.name.equals(name, ignoreCase = true) }

    fun clearOriginMatchedHeader(
        name: String,
        value: String,
    ) {
        originMatchedHeaders.remove(HeaderValuePair(name, value))
    }

    fun clearAllOriginMatchedHeaders() {
        originMatchedHeaders.clear()
    }

    private fun isCloudflareChallengePage(): Boolean {
        val tl = lastPageTitle.lowercase()
        return cloudflareActive ||
            tl.contains("just a moment") || tl.contains("un instant") ||
            tl.contains("attention required") || tl.contains("checking your browser")
    }

    // Temporary: what a source's tap hits and what the page shows a moment later
    private fun probeTap(
        x: Float,
        y: Float,
    ) {
        val js = """
            (function() {
                var el = document.elementFromPoint($x, $y);
                var main = document.querySelector('main');
                var describe = function(e) { return e ? (e.tagName + (e.id ? '#' + e.id : '') + ' "' + (e.textContent || '').trim().slice(0, 40) + '"') : 'none'; };
                var chain = [];
                for (var e = el; e && chain.length < 4; e = e.parentElement) chain.push(describe(e));
                var buttons = main ? Array.prototype.slice.call(main.querySelectorAll('button')).slice(0, 12).map(function(b) {
                    return (b.textContent || '').trim().slice(0, 20) + (b.getAttribute('aria-selected') === 'true' || b.getAttribute('aria-current') ? '*' : '') + (b.getAttribute('data-state') ? '[' + b.getAttribute('data-state') + ']' : '');
                }) : [];
                var tabs = main ? Array.prototype.slice.call(main.querySelectorAll('div > button:first-child + button:last-child')).filter(function(b) {
                    var n = b.parentElement.nextElementSibling; return n && n.matches('p, div');
                }).slice(0, 4).map(function(b) {
                    var r = b.getBoundingClientRect(); var cx = r.left + r.width / 2, cy = r.top + r.height / 2;
                    return describe(b.previousElementSibling) + '|' + describe(b) + ' @' + Math.round(cx) + ',' + Math.round(cy) + ' hit=' + describe(document.elementFromPoint(cx, cy));
                }) : [];
                return JSON.stringify({
                    tabs: tabs,
                    hit: chain,
                    scrollY: Math.round(scrollY),
                    statusLinks: main ? main.querySelectorAll('a[href*="status="]').length : -1,
                    chapterLinks: main ? main.querySelectorAll('a[href*="/chapter/"]').length : -1,
                    buttons: buttons,
                    fields: main ? Array.prototype.slice.call(main.querySelectorAll('div > span:first-child + span')).slice(0, 8).map(function(v) { return (v.previousElementSibling.textContent || '').trim().slice(0, 20); }) : []
                });
            })()
        """
        backgroundScope.launch(Dispatchers.IO) {
            Log.i(TAG, "Tap probe before: ${runCatching { evaluateIsolatedAsync(js) }.getOrElse { it.message }}")
            delay(1000)
            Log.i(TAG, "Tap probe after: ${runCatching { evaluateIsolatedAsync(js) }.getOrElse { it.message }}")
        }
    }

    // Runs in a world of its own, like a WebView's content scripts: the challenge's scripts can't see or hook our reads
    private suspend fun evaluateIsolatedAsync(script: String): String {
        val devTools = browser?.devToolsClient ?: return "null"
        val frameId = runCatching { getFrameId() }.getOrNull() ?: return "null"
        val worldArgs =
            buildJsonObject {
                put("frameId", frameId)
                put("worldName", "")
            }
        val world = devTools.executeDevToolsMethod("Page.createIsolatedWorld", worldArgs.toString()).await()
        val contextId =
            Json
                .parseToJsonElement(world)
                .jsonObject["executionContextId"]
                ?.jsonPrimitive
                ?.int ?: return "null"
        val evalArgs =
            buildJsonObject {
                put("expression", script)
                put("contextId", contextId)
                put("returnByValue", true)
                put("awaitPromise", true)
            }
        val res = devTools.executeDevToolsMethod("Runtime.evaluate", evalArgs.toString()).await()
        val value =
            Json
                .parseToJsonElement(res)
                .jsonObject["result"]
                ?.jsonObject
                ?.get("value")
                ?.jsonPrimitive ?: return "null"
        return value.content
    }

    @Suppress("unused")
    private suspend fun evaluateJsAsync(script: String): String {
        val b = browser ?: return "null"
        val future = CompletableFuture<String>()
        b.evaluateJavaScript(script) { result ->
            future.complete(result)
        }
        return decodeJsResult(future.await())
    }

    // CEF hands the result back JSON-encoded: a returned string arrives quoted and escaped
    private fun decodeJsResult(result: String?): String {
        if (result == null) return "null"
        if (!result.startsWith('"')) return result
        return runCatching { Json.decodeFromString<String>(result) }.getOrDefault(result)
    }

    private suspend fun performCloudflareBypass() {
        Log.i(TAG, "Starting Cloudflare auto-bypass")
        val startTime = System.currentTimeMillis()
        var clickAttempts = 0

        delay(3000)

        while (System.currentTimeMillis() - startTime < CF_BYPASS_TIMEOUT_MS && cloudflareActive) {
            val isCF =
                try {
                    evaluateIsolatedAsync(CF_DETECT_JS).trim('"') == "true"
                } catch (e: Exception) {
                    Log.w(TAG, "CF detection check failed", e)
                    true
                }
            if (!isCF) {
                Log.i(TAG, "Cloudflare challenge solved!")
                cloudflareActive = false
                return
            }

            if (clickAttempts < CF_MAX_CLICK_ATTEMPTS) {
                val coordsJson =
                    try {
                        evaluateIsolatedAsync(FIND_TURNSTILE_JS).trim('"')
                    } catch (e: Exception) {
                        Log.w(TAG, "Turnstile search failed", e)
                        "null"
                    }
                if (coordsJson != "null" && coordsJson.startsWith("{")) {
                    try {
                        val coords = Json.parseToJsonElement(coordsJson).jsonObject
                        val x = coords["x"]!!.jsonPrimitive.int
                        val y = coords["y"]!!.jsonPrimitive.int
                        clickAttempts++
                        Log.i(TAG, "Clicking Turnstile at ($x, $y), attempt $clickAttempts/$CF_MAX_CLICK_ATTEMPTS")
                        sendHumanClick(x, y)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to parse Turnstile coordinates", e)
                    }
                    // Turnstile verifies for several seconds after a click: a second click then restarts it
                    delay(8000 + (Math.random() * 3000).toLong())
                } else {
                    delay(1000)
                }
            }

            delay(2000 + (Math.random() * 1000).toLong())
        }

        Log.w(TAG, "Cloudflare bypass timed out after ${(System.currentTimeMillis() - startTime) / 1000}s")
        cloudflareActive = false
    }

    private fun sendHumanClick(
        targetX: Int,
        targetY: Int,
    ) {
        val b = browser ?: return
        val component = b.uiComponent ?: JPanel()

        val startX = 200 + (Math.random() * 300).toInt()
        val startY = 200 + (Math.random() * 200).toInt()
        val steps = 8 + (Math.random() * 7).toInt()

        for (s in 0..steps) {
            val t = s.toFloat() / steps
            val ease = if (t < 0.5f) 2 * t * t else -1 + (4 - 2 * t) * t
            val mx = (startX + (targetX - startX) * ease + (Math.random() - 0.5) * 3).toInt()
            val my = (startY + (targetY - startY) * ease + (Math.random() - 0.5) * 3).toInt()
            b.sendMouseEvent(
                AwtMouseEvent(component, AwtMouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, mx, my, 0, false),
            )
            Thread.sleep(15 + (Math.random() * 30).toLong())
        }

        b.sendMouseEvent(
            AwtMouseEvent(component, AwtMouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, targetX, targetY, 0, false),
        )
        Thread.sleep(50 + (Math.random() * 150).toLong())

        b.sendMouseEvent(
            AwtMouseEvent(
                component,
                AwtMouseEvent.MOUSE_PRESSED,
                System.currentTimeMillis(),
                InputEvent.BUTTON1_DOWN_MASK,
                targetX,
                targetY,
                1,
                false,
                AwtMouseEvent.BUTTON1,
            ),
        )
        Thread.sleep(40 + (Math.random() * 80).toLong())

        b.sendMouseEvent(
            AwtMouseEvent(
                component,
                AwtMouseEvent.MOUSE_RELEASED,
                System.currentTimeMillis(),
                0,
                targetX,
                targetY,
                1,
                false,
                AwtMouseEvent.BUTTON1,
            ),
        )
        b.sendMouseEvent(
            AwtMouseEvent(
                component,
                AwtMouseEvent.MOUSE_CLICKED,
                System.currentTimeMillis(),
                0,
                targetX,
                targetY,
                1,
                false,
                AwtMouseEvent.BUTTON1,
            ),
        )
    }

    private suspend fun injectDocumentStartScripts() {
        Log.v(TAG, "Injecting document start scripts")
        val devTools = browser?.devToolsClient ?: return

        coroutineScope {
            webMessageMappings.entries
                .filter { it.value.injectedScriptIdentifier == null }
                .map {
                    async {
                        val (world, obj) = it.key
                        val script = """
                            if (${jsMatchCondition(it.value.origins)}) {
                                window.$obj = (() => {
                                    const listeners = [];
                                    return {
                                        postMessage(message, ports) {
                                            if (ports) throw "Ports are not supported";
                                            window.${WEBMESSAGE_FN}({
                                                request: JSON.stringify({
                                                    jsObject: ${Json.encodeToString(obj)},
                                                    world: ${Json.encodeToString(world)},
                                                    ...(message instanceof window.ArrayBuffer ? {
                                                        type: 1,
                                                        data: (new window.Uint8Array(message)).toBase64(),
                                                    } : {
                                                        type: 0,
                                                        data: message?.toString() ?? "",
                                                    }),
                                                }),
                                                persistent: false,
                                                onFailure: console.error,
                                            })
                                        },

                                        onmessage: null,
                                        addEventListener(type, listener) {
                                            if (type != "message") throw "Invalid message type";
                                            listeners.push(listener);
                                        },
                                        removeEventListener(type, listener) {
                                            if (type != "message") throw "Invalid message type";
                                            const index = listeners.indexOf(listener);
                                            if (index > -1) {
                                              listeners.splice(index, 1);
                                            }
                                        },

                                        __receiveMessage(encoded) {
                                            var data = encoded.type === 1 ? window.Uint8Array.fromBase64(encoded.data).buffer : encoded.data;
                                            var evt = new window.MessageEvent("message", { data });
                                            for (let v of listeners) {
                                                try { v(evt); }
                                                catch (e) { console.error(e); }
                                            }
                                            if (this.onmessage) {
                                                try { this.onmessage(evt); }
                                                catch (e) { console.error(e); }
                                            }
                                        }
                                    };
                                })();
                            }
                            """
                        val args =
                            buildJsonObject {
                                put("source", script)
                                if (world != PAGE_WORLD_NAME) {
                                    put("worldName", world)
                                }
                            }
                        runCatching {
                            val res = devTools.executeDevToolsMethod("Page.addScriptToEvaluateOnNewDocument", args.toString()).await()
                            it.value.injectedScriptIdentifier =
                                Json
                                    .parseToJsonElement(res)
                                    .jsonObject
                                    .get("identifier")
                                    ?.jsonPrimitive
                                    ?.content
                            Log.v(TAG, "Successfully added script: $res -> ${it.value.injectedScriptIdentifier}")
                        }.exceptionOrNull()?.let {
                            Log.e(TAG, "Failed to add web message listener script", it)
                        }
                    }
                }.awaitAll()

            documentScripts.values
                .filter { it.type == ScriptType.DOCUMENT_START && it.injectedScriptIdentifier == null }
                .map {
                    async {
                        val script = """
                            if (${jsMatchCondition(it.origins)}) {
                                ${it.script}
                            }
                            """
                        val args =
                            buildJsonObject {
                                put("source", script)
                                if (it.world != PAGE_WORLD_NAME) {
                                    put("worldName", it.world)
                                }
                            }
                        runCatching {
                            val res = devTools.executeDevToolsMethod("Page.addScriptToEvaluateOnNewDocument", args.toString()).await()
                            it.injectedScriptIdentifier =
                                Json
                                    .parseToJsonElement(res)
                                    .jsonObject
                                    .get("identifier")
                                    ?.jsonPrimitive
                                    ?.content
                            Log.v(TAG, "Successfully added script: $res -> ${it.injectedScriptIdentifier}")
                        }.exceptionOrNull()?.let {
                            Log.e(TAG, "Failed to add script", it)
                        }
                    }
                }.awaitAll()
        }
    }

    private suspend fun setUserAgent() {
        val ua = settings.userAgentString ?: return
        val useNative =
            settings.getUserAgentMetadata() == null &&
                (ua == DesktopIdentity.userAgent() || ua == KcefWebSettings.defaultUserAgent())
        Log.i(TAG, if (useNative) "Using Chromium's native user agent" else "Using custom user agent from source: $ua")
        val args =
            buildJsonObject {
                // An empty override restores Chromium's own UA and client hints, which match its fingerprint
                put("userAgent", if (useNative) "" else ua)
                settings.getUserAgentMetadata()?.let {
                    Log.d(TAG, "Using user-agent $ua with metadata $it")
                    put("userAgentMetadata", Json.encodeToJsonElement(it))
                }
            }
        runCatching {
            val res = browser!!.devToolsClient.executeDevToolsMethod("Emulation.setUserAgentOverride", args.toString()).await()
            Log.v(TAG, "Successfully set user agent: $res")
        }.exceptionOrNull()?.let {
            Log.e(TAG, "Failed to set user agent", it)
        }
    }
}
