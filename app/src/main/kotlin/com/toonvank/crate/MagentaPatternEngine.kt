package com.toonvank.crate

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import fm1.core.MagentaManifest
import fm1.core.MagentaModelStore
import fm1.core.MagentaPattern
import fm1.core.PatternGenerateRequest
import fm1.core.PatternGenerateResult
import fm1.core.PatternGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * On-device Magenta.js MusicVAE `drums_2bar_lokl_small` pattern engine (Apache-2.0).
 *
 * Runs an offscreen [WebView] on the main thread with a local page from `assets/magenta/`
 * (`index.html` + `magentamusic.js`, the TF.js runtime is inside the bundle) and feeds the
 * checkpoint from `filesDir/models/magenta` through [WebViewClient.shouldInterceptRequest] — every
 * http(s) request to the fake host `https://magenta.local/` is answered from assets or the model
 * directory, everything else is a 404, so the engine NEVER touches the network. The checkpoint is
 * downloaded on demand in Settings → Assistant → Генеративные модели; a missing model, unavailable
 * WebView or timeout is an honest error, never a fabricated pattern.
 *
 * JS generates 2 bars (32 steps) in 9 DrumsConverter classes; Kotlin keeps one 16-step bar
 * (`bars` = 1 or 2) and returns 16-bit masks per class. [close] destroys the WebView.
 */
class MagentaPatternEngine(
    private val context: Context,
    private val modelDir: File,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : PatternGenerator {
    private val mutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pending = AtomicReference<kotlinx.coroutines.CancellableContinuation<String>?>(null)

    @Volatile private var webView: WebView? = null
    @Volatile private var pageLoaded = false

    private val json = Json { ignoreUnknownKeys = true }

    private fun missingMessage(): String =
        "Модель Magenta drums не скачана. Скачай модель в настройках: Settings → Assistant → Генеративные модели → «Скачать Magenta drums (${MagentaManifest.SIZE_LABEL})»."

    private fun filesPresent(): Boolean =
        runCatching { MagentaModelStore(modelDir).ready() }.getOrDefault(false)

    override suspend fun generate(request: PatternGenerateRequest): PatternGenerateResult = mutex.withLock {
        if (!filesPresent()) return@withLock PatternGenerateResult(false, error = missingMessage())
        if (request.bars !in 1..MagentaPattern.GENERATED_BARS) {
            return@withLock PatternGenerateResult(false, error = "bars должен быть 1 или 2 (такт 2-барной генерации), получено ${request.bars}")
        }
        try {
            val raw = withTimeout(timeoutMs) {
                withContext(Dispatchers.Main) { runJs(request) }
            }
            parseResult(raw, request.bars)
        } catch (e: TimeoutCancellationException) {
            close()
            PatternGenerateResult(false, error = "таймаут движка Magenta (${timeoutMs / 1000} с): WebView/TF.js не успел сгенерировать паттерн. " +
                "Повтори на более мощном устройстве или закрой другие приложения; модель в порядке.")
        } catch (e: CancellationException) {
            close()
            throw e
        } catch (e: Throwable) {
            close()
            val msg = (e.message ?: e::class.simpleName ?: "неизвестно").take(240)
            val why = if (msg.contains("WebView", ignoreCase = true) || e is UnsupportedOperationException) {
                "WebView недоступен на устройстве: $msg"
            } else {
                "ошибка движка Magenta (WebView/TF.js): $msg"
            }
            PatternGenerateResult(false, error = why)
        }
    }

    /** Must be called on the main thread; resolves when JS calls back through [Bridge]. */
    private suspend fun runJs(request: PatternGenerateRequest): String = suspendCancellableCoroutine { cont ->
        try {
            pending.set(cont)
            currentRequest = request
            cont.invokeOnCancellation { pending.compareAndSet(cont, null) }
            val wv = webView
            if (wv == null) {
                val created = createWebView()
                webView = created
                pageLoaded = false
                created.loadUrl(PAGE_URL)
            } else if (pageLoaded) {
                eval(cont, wv, request)
            }
            // Otherwise onPageFinished will start the JS once the page is ready.
        } catch (e: Throwable) {
            pending.compareAndSet(cont, null)
            cont.resumeWithException(e)
        }
    }

    private fun eval(cont: kotlinx.coroutines.CancellableContinuation<String>, wv: WebView, request: PatternGenerateRequest) {
        if (pending.get() !== cont) return
        val js = "window.magentaGenerate(${request.temperature}, \"${request.seed}\")"
        wv.evaluateJavascript(js, null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        try {
            WebView.setWebContentsDebuggingEnabled(false)
        } catch (_: Throwable) {}
        val wv = WebView(context.applicationContext)
        wv.setBackgroundColor(Color.TRANSPARENT)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            mediaPlaybackRequiresUserGesture = false
        }
        wv.addJavascriptInterface(Bridge(), "MagentaAndroid")
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                intercept(request.url)

            override fun onPageFinished(view: WebView, url: String) {
                pageLoaded = true
                val cont = pending.get() ?: return
                val req = currentRequest ?: return
                eval(cont, view, req)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) fail("не удалось загрузить локальную страницу Magenta (${error.description})")
            }
        }
        return wv
    }

    @Volatile private var currentRequest: PatternGenerateRequest? = null

    /** Serves only the local Magenta page/JS and the checkpoint files; all other requests are 404. */
    private fun intercept(uri: Uri): WebResourceResponse {
        val none = WebResourceResponse(
            "text/plain", "utf-8", 404, "Not Found",
            emptyMap(), "not found".byteInputStream(),
        )
        if (uri.host != HOST) return none
        val path = uri.path ?: return none
        return try {
            when {
                path == "/" || path == "/index.html" ->
                    WebResourceResponse("text/html", "utf-8", context.assets.open("magenta/index.html"))
                path == "/magentamusic.js" ->
                    WebResourceResponse("application/javascript", "utf-8", context.assets.open("magenta/magentamusic.js"))
                path.startsWith("/ckpt/") -> {
                    val name = path.removePrefix("/ckpt/")
                    if (name.isEmpty() || name.contains('/') || name.contains("..") || MagentaManifest.FILES.none { it.name == name }) {
                        none
                    } else {
                        val f = File(modelDir, name)
                        if (!f.isFile) none
                        else WebResourceResponse("application/octet-stream", null, f.inputStream())
                    }
                }
                else -> none
            }
        } catch (_: Throwable) {
            none
        }
    }

    private fun parseResult(raw: String, bars: Int): PatternGenerateResult {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrElse {
            return PatternGenerateResult(false, error = "движок Magenta вернул некорректный ответ: ${(it.message ?: "ошибка").take(160)}")
        }
        if (root["ok"]?.jsonPrimitive?.booleanOrNull != true) {
            val why = root["error"]?.jsonPrimitive?.contentOrNull ?: "генератор Magenta вернул ошибку"
            return PatternGenerateResult(false, error = why.take(400))
        }
        val masks32 = root["masks32"]?.jsonObject
            ?: return PatternGenerateResult(false, error = "движок Magenta не вернул маски (masks32)")
        val offset = if (bars == 1) 0 else 16
        val masks = LinkedHashMap<String, Int>()
        for (cls in MagentaPattern.CLASSES) {
            val arr = masks32[cls]?.jsonArray?.map { it.jsonPrimitive.int }
                ?: return PatternGenerateResult(false, error = "движок Magenta не вернул класс '$cls'")
            if (arr.size < offset + 16) return PatternGenerateResult(false, error = "движок Magenta вернул неполную маску '$cls' (${arr.size} шагов)")
            var m = 0
            for (i in 0 until 16) if (arr[offset + i] != 0) m = m or (1 shl i)
            masks[cls] = m
        }
        val note = root["note"]?.jsonPrimitive?.contentOrNull
        return PatternGenerateResult(ok = true, masks = masks, seedNote = note)
    }

    private fun fail(message: String) {
        val cont = pending.getAndSet(null) ?: return
        if (cont.isActive) cont.resumeWithException(IllegalStateException(message))
    }

    private fun onResult(jsonText: String) {
        val cont = pending.getAndSet(null) ?: return
        if (cont.isActive) runCatching { cont.resume(jsonText) }
    }

    private fun onError(message: String) {
        val cont = pending.getAndSet(null) ?: return
        if (cont.isActive) runCatching { cont.resumeWithException(IllegalStateException(message)) }
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onResult(json: String) = this@MagentaPatternEngine.onResult(json)

        @JavascriptInterface
        fun onError(message: String) = this@MagentaPatternEngine.onError(message)
    }

    /** Destroys the offscreen WebView on the main thread (called from AssistantManager.close). Safe to call twice. */
    fun close() {
        currentRequest = null
        val cont = pending.getAndSet(null)
        if (cont != null && cont.isActive) cont.cancel()
        val wv = webView
        webView = null
        pageLoaded = false
        if (wv == null) return
        val destroy: () -> Unit = {
            runCatching { wv.stopLoading() }
            runCatching { wv.removeJavascriptInterface("MagentaAndroid") }
            runCatching { wv.loadUrl("about:blank") }
            runCatching { wv.destroy() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) destroy() else mainHandler.post(destroy)
    }

    companion object {
        const val HOST = "magenta.local"
        const val PAGE_URL = "https://$HOST/index.html"
        /** First initialize of the checkpoint in TF.js on a phone can take tens of seconds. */
        const val DEFAULT_TIMEOUT_MS = 120_000L
    }
}