package com.project.lol.bridge

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.widget.Toast
import com.project.lol.R
import com.project.lol.offline.DownloadManager
import com.project.lol.service.MediaNotificationService
import com.project.lol.spicy.SpicyLyricsClient
import com.project.lol.util.Logger
import com.project.lol.webview.WebViewHost
import com.project.lol.webview.helpers.AdIdStore
import com.project.lol.webview.helpers.NavToken
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class SpotifyBridge(activityRef: WeakReference<Activity>) {

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"

        private val FILTERED_HEADERS = setOf(
            "x-requested-with",
            "sec-ch-ua-full-version-list",
            "sec-ch-ua-platform-version",
            "sec-ch-ua-arch",
            "sec-ch-ua-bitness",
            "sec-ch-ua-model"
        )

        private val REQUEST_ID_REGEX = Regex("[A-Za-z0-9_-]{1,64}")
        private val TEXT_MIME_HINTS = listOf("json", "text", "xml", "javascript", "form-urlencoded")

        private const val TAG = "bridge"
        private const val CALL = "bridge.call"
    }

    private class PendingRequest(
        val connection: AtomicReference<HttpURLConnection?>,
        val task: FutureTask<Unit>
    ) {
        fun cancel() {
            task.cancel(true)
            runCatching { connection.getAndSet(null)?.disconnect() }
        }
    }

    @Volatile
    private var activityRef = activityRef
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingNetwork = ConcurrentHashMap<String, PendingRequest>()
    private val networkExecutor = ThreadPoolExecutor(
        2, 4, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(48),
        { runnable -> Thread(runnable, "spl-network-bridge").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    )

    private inline fun postIfCurrent(crossinline action: () -> Unit) {
        val generation = NavToken.current()
        mainHandler.post {
            if (generation == NavToken.current()) action()
        }
    }

    fun rebind(ref: WeakReference<Activity>) {
        activityRef = ref
    }
    var onLoginDetected: (() -> Unit)? = null
    var onPlayLoaded: (() -> Unit)? = null
    var onMediaStatus: ((String) -> Unit)? = null
    var onMediaPosition: ((Long) -> Unit)? = null
    var onTimerDialogRequest: (() -> Unit)? = null
    var onVolumeDialogRequest: (() -> Unit)? = null
    var onEnterPipRequest: (() -> Unit)? = null
    var onEnterPipVideoRequest: ((Int, Int) -> Unit)? = null
    var onEnterVideoFullscreen: (() -> Unit)? = null
    var onExitVideoFullscreen: (() -> Unit)? = null
    var onEnterLyricsPipRequest: (() -> Unit)? = null
    var onDownloadTrack: ((String) -> Unit)? = null
    var onDownloadCollection: ((String) -> Unit)? = null
    var onPlayerExpanded: ((Boolean) -> Unit)? = null
    var onWideVideo: ((Boolean) -> Unit)? = null
    var onCtxMenuState: ((Boolean) -> Unit)? = null

    @JavascriptInterface
    fun loginDetected() {
        val activity = activityRef.get() ?: return
        Logger.i(TAG, "login detected")
        activity.getSharedPreferences("spotilol_prefs", Activity.MODE_PRIVATE)
            .edit()
            .putBoolean("LoggedIn", true)
            .apply()
        activity.runOnUiThread {
            onLoginDetected?.invoke()
        }
    }

    @JavascriptInterface
    fun deferMessage(msg: String?) {
        val activity = activityRef.get() ?: return
        if (msg == "adblock") return
        val display = when (msg) {
            "unlock" -> activity.getString(R.string.bridge_player_unlocked)
            "reload" -> activity.getString(R.string.bridge_reloading)
            else -> msg
        }
        Logger.d(CALL, "deferMessage: $display")
        activity.runOnUiThread {
            Toast.makeText(activity, display, Toast.LENGTH_SHORT).show()
        }
    }

    @JavascriptInterface
    fun isWoke(): Boolean {
        val activity = activityRef.get() ?: return true
        val visible = activity.window?.decorView?.visibility == View.VISIBLE
        Logger.v(CALL, "isWoke -> $visible")
        return visible
    }

    @JavascriptInterface
    fun setLyricsKeepScreenOn(enabled: Boolean) {
        val activity = activityRef.get() ?: return
        activity.runOnUiThread {
            activity.window?.decorView?.keepScreenOn = enabled
        }
    }

    @JavascriptInterface
    fun wakeUp() {
        Logger.v(CALL, "wakeUp")
    }

    @JavascriptInterface
    fun wakeOff() {
        Logger.v(CALL, "wakeOff")
    }

    @JavascriptInterface
    fun cssInjected() {
        Logger.v(CALL, "cssInjected")
    }

    @JavascriptInterface
    fun dbg(level: String?, msg: String?) {
        if (!Logger.isEnabled()) return
        Logger.js(level, msg)
    }

    @JavascriptInterface
    fun clearDebugLog() {
        Logger.clear()
        Logger.d(CALL, "logger buffer cleared from js")
    }

    @JavascriptInterface
    fun recAdContentIds(json: String?) {
        val payload = json ?: return
        val arr = try { JSONArray(payload) } catch (e: Exception) { return }
        val ids = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.optString(i, "")
            if (v.isNotEmpty()) ids.add(v)
        }
        if (ids.isEmpty()) return
        val token = NavToken.current()
        mainHandler.post {
            if (token != NavToken.current()) {
                Logger.d(CALL, "recAdContentIds: dropped ${ids.size} stale ids")
                return@post
            }
            if (AdIdStore.addAll(ids)) Logger.d(CALL, "recAdContentIds: ${ids.size}")
        }
    }

    @JavascriptInterface
    fun playLoaded() {
        Logger.i(TAG, "play loaded, web player ready")
        MediaNotificationService.onPlayerLoaded()
        activityRef.get()?.runOnUiThread {
            onPlayLoaded?.invoke()
        }
    }

    @JavascriptInterface
    fun recMediaPosition(position: Long) {
        postIfCurrent {
            Logger.v(CALL, "position=$position")
            onMediaPosition?.invoke(position)
            MediaNotificationService.instance?.updatePlaybackPosition(position)
        }
    }

    @JavascriptInterface
    fun recMediaStatus(json: String?) {
        if (json.isNullOrBlank()) return
        postIfCurrent {
            Logger.d(CALL, "media status (${json.length} chars)")
            onMediaStatus?.invoke(json)
            MediaNotificationService.instance?.updateFromMediaStatus(json)
        }
    }

    @JavascriptInterface
    fun onMediaItemsLoaded(parentId: String?, json: String?) {
        Logger.d(CALL, "media items parent=$parentId size=${json?.length ?: 0}")
        parentId?.let { MediaNotificationService.onMediaItemsLoaded(it, json ?: "[]") }
    }

    @JavascriptInterface
    fun onSearchCompleted(query: String?, json: String?) {
        Logger.d(CALL, "search completed query=$query size=${json?.length ?: 0}")
        query?.let { MediaNotificationService.onSearchCompleted(it, json ?: "[]") }
    }

    @JavascriptInterface
    fun manageTShut(enabled: Boolean) {
        Logger.v(CALL, "manageTShut=$enabled")
    }

    @JavascriptInterface
    fun manageTSleep(enabled: Boolean) {
        Logger.v(CALL, "manageTSleep=$enabled")
    }

    @JavascriptInterface
    fun recAccountName(name: String) {
        val activity = activityRef.get() ?: return
        val trimmed = name.trim()
        if (trimmed.isNotEmpty()) {
            Logger.i(TAG, "account name: $trimmed")
            activity.getSharedPreferences("spotilol_prefs", Activity.MODE_PRIVATE)
                .edit()
                .putString("CurrentAccountName", trimmed)
                .apply()
        }
    }

    @JavascriptInterface
    fun openTimerDialog() {
        val activity = activityRef.get() ?: return
        Logger.d(CALL, "openTimerDialog")
        activity.runOnUiThread {
            onTimerDialogRequest?.invoke()
        }
    }

    @JavascriptInterface
    fun openVolumeDialog() {
        val activity = activityRef.get() ?: return
        Logger.d(CALL, "openVolumeDialog")
        activity.runOnUiThread {
            onVolumeDialogRequest?.invoke()
        }
    }

    @JavascriptInterface
    fun playerExpanded(expanded: Boolean) {
        val activity = activityRef.get() ?: return
        Logger.v(CALL, "playerExpanded=$expanded")
        activity.runOnUiThread {
            onPlayerExpanded?.invoke(expanded)
        }
    }

    @JavascriptInterface
    fun wideVideo(showing: Boolean) {
        val activity = activityRef.get() ?: return
        Logger.v(CALL, "wideVideo=$showing")
        activity.runOnUiThread {
            onWideVideo?.invoke(showing)
        }
    }

    @JavascriptInterface
    fun ctxMenuState(open: Boolean) {
        val activity = activityRef.get() ?: return
        Logger.v(CALL, "ctxMenuState=$open")
        activity.runOnUiThread {
            onCtxMenuState?.invoke(open)
        }
    }

    @JavascriptInterface
    fun enterPip() {
        val activity = activityRef.get() ?: return
        Logger.i(CALL, "enterPip")
        activity.runOnUiThread {
            onEnterPipRequest?.invoke()
        }
    }

    @JavascriptInterface
    fun enterPipVideo(w: Int, h: Int) {
        val activity = activityRef.get() ?: return
        Logger.i(CALL, "enterPipVideo ${w}x$h")
        activity.runOnUiThread {
            onEnterPipVideoRequest?.invoke(w, h)
        }
    }

    @JavascriptInterface
    fun enterVideoFullscreen() {
        val activity = activityRef.get() ?: return
        Logger.i(CALL, "enterVideoFullscreen")
        activity.runOnUiThread {
            onEnterVideoFullscreen?.invoke()
        }
    }

    @JavascriptInterface
    fun exitVideoFullscreen() {
        val activity = activityRef.get() ?: return
        Logger.i(CALL, "exitVideoFullscreen")
        activity.runOnUiThread {
            onExitVideoFullscreen?.invoke()
        }
    }

    @JavascriptInterface
    fun enterLyricsPip() {
        val activity = activityRef.get() ?: return
        Logger.i(CALL, "enterLyricsPip")
        activity.runOnUiThread {
            onEnterLyricsPipRequest?.invoke()
        }
    }

    @JavascriptInterface
    fun downloadTrack(json: String?) {
        Logger.i(CALL, "downloadTrack (${json?.length ?: 0} chars)")
        json?.let { onDownloadTrack?.invoke(it) }
    }

    @Suppress("unused")
    @JavascriptInterface
    fun downloadCollection(json: String?) {
        Logger.i(CALL, "downloadCollection (${json?.length ?: 0} chars)")
        json?.let { onDownloadCollection?.invoke(it) }
    }

    @Suppress("unused")
    @JavascriptInterface
    fun skipDownload() {
        Logger.i(CALL, "skipDownload")
        DownloadManager.skipCurrent()
    }

    @Suppress("unused")
    @JavascriptInterface
    fun cancelDownload() {
        Logger.i(CALL, "cancelDownload")
        DownloadManager.cancelAll()
    }

    private fun permittedHost(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val allowed = uri.scheme.equals("https", true) && uri.userInfo == null && (
            host == "spotify.com" || host.endsWith(".spotify.com") ||
                host == "scdn.co" || host.endsWith(".scdn.co") ||
                host == "music.163.com"
            )
        return if (allowed) host else null
    }

    private fun deliverBridgeResult(id: String, jsFunction: String, payload: String, generation: Long) {
        if (generation != NavToken.current()) return
        val webView = WebViewHost.webView ?: return
        webView.post {
            if (generation != NavToken.current() || WebViewHost.webView !== webView) return@post
            webView.evaluateJavascript(
                "if(typeof window.$jsFunction==='function')window.$jsFunction(" +
                    "${JSONObject.quote(id)},${JSONObject.quote(payload)});",
                null
            )
        }
    }

    private fun submitAsync(
        id: String,
        jsFunction: String,
        fallbackPayload: String,
        action: (AtomicReference<HttpURLConnection?>) -> String
    ) {
        if (!REQUEST_ID_REGEX.matches(id)) return
        val generation = NavToken.current()
        val connRef = AtomicReference<HttpURLConnection?>(null)
        lateinit var entry: PendingRequest
        val task = FutureTask(Runnable {
            try {
                val response = action(connRef)
                if (!Thread.currentThread().isInterrupted) {
                    deliverBridgeResult(id, jsFunction, response, generation)
                }
            } finally {
                connRef.set(null)
                pendingNetwork.remove(id, entry)
            }
        }, Unit)
        entry = PendingRequest(connRef, task)
        if (pendingNetwork.putIfAbsent(id, entry) != null) return
        try {
            networkExecutor.execute(task)
        } catch (_: RejectedExecutionException) {
            pendingNetwork.remove(id, entry)
            deliverBridgeResult(id, jsFunction, fallbackPayload, generation)
        }
    }

    fun cancelAllNativeRequests() {
        val entries = pendingNetwork.values.toList()
        pendingNetwork.clear()
        entries.forEach { it.cancel() }
    }

    fun closeNetworkBridge() {
        cancelAllNativeRequests()
        networkExecutor.shutdownNow()
    }

    @Suppress("unused")
    @JavascriptInterface
    fun cancelFetch(id: String) {
        pendingNetwork.remove(id)?.cancel()
    }

    @Suppress("unused")
    @JavascriptInterface
    fun nFetchAsync(id: String, url: String, optsJson: String?) {
        val host = permittedHost(url)
        if (host == null) {
            if (REQUEST_ID_REGEX.matches(id)) {
                deliverBridgeResult(
                    id, "__splNativeFetchDone",
                    "{\"status\":0,\"body\":\"URL not permitted\",\"headers\":{}}",
                    NavToken.current()
                )
            }
            return
        }
        submitAsync(
            id = id,
            jsFunction = "__splNativeFetchDone",
            fallbackPayload = "{\"status\":0,\"body\":\"Native network queue full\",\"headers\":{}}"
        ) { connRef ->
            executeFetch(url, host, optsJson, connRef)
        }
    }

    @Suppress("unused")
    @JavascriptInterface
    fun spicyLyricsAsync(id: String, trackId: String?, title: String?, artist: String?, duration: Int) {
        submitAsync(id = id, jsFunction = "__splNativeLyricsDone", fallbackPayload = "null") {
            val cleanId = trackId?.trim().orEmpty()
            if (cleanId.length != 22) return@submitAsync "null"
            try {
                val payload = SpicyLyricsClient.fetch(cleanId, title?.trim(), artist?.trim(), duration)
                Logger.d(
                    TAG,
                    "spicyLyrics $cleanId [${title ?: "-"}] dur=$duration -> ${if (payload == null) "miss" else "${payload.length} bytes"}"
                )
                payload ?: "null"
            } catch (e: Exception) {
                Logger.e(TAG, "spicyLyrics failed $cleanId", e)
                "null"
            }
        }
    }

    private fun executeFetch(
        url: String,
        host: String,
        optsJson: String?,
        connRef: AtomicReference<HttpURLConnection?>
    ): String {
        val errorResult = { e: Exception ->
            runCatching {
                JSONObject().apply {
                    put("status", 0)
                    put("body", e.toString())
                    put("headers", JSONObject())
                }.toString()
            }.getOrDefault("{\"status\":0,\"body\":\"error\",\"headers\":{}}")
        }

        var conn: HttpURLConnection? = null
        return try {
            val opts = if (optsJson.isNullOrBlank()) JSONObject() else JSONObject(optsJson)
            val method = opts.optString("method", "GET")
            val body = if (opts.has("body") && !opts.isNull("body")) opts.getString("body") else null
            val headersJson =
                if (opts.has("headers") && !opts.isNull("headers")) opts.getJSONObject("headers") else JSONObject()

            Logger.d(TAG, "nFetch $method ${url.take(140)} body=${body?.length ?: 0} headers=${headersJson.length()}")

            conn = (URL(url).openConnection() as HttpURLConnection).also { c ->
                connRef.set(c)
                if (Thread.currentThread().isInterrupted) {
                    c.disconnect()
                    throw InterruptedException("Native fetch cancelled")
                }
                c.requestMethod = method
                c.connectTimeout = 10000
                c.readTimeout = 10000
                val keys = headersJson.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (!FILTERED_HEADERS.contains(key.lowercase(Locale.ROOT))) {
                        c.setRequestProperty(key, headersJson.getString(key))
                    }
                }
                c.setRequestProperty("User-Agent", DESKTOP_UA)
                c.setRequestProperty("sec-ch-ua-platform", "\"Windows\"")
                c.setRequestProperty("sec-ch-ua-mobile", "?0")
                c.setRequestProperty("sec-ch-ua", "\"Not;A=Brand\";v=\"8\", \"Chromium\";v=\"150\", \"Google Chrome\";v=\"150\"")
                if (host == "spotify.com" || host.endsWith(".spotify.com") || host == "scdn.co" || host.endsWith(".scdn.co")) {
                    c.setRequestProperty("Origin", "https://open.spotify.com")
                    c.setRequestProperty("Referer", "https://open.spotify.com/")
                }
                val cookie = CookieManager.getInstance().getCookie(url)
                if (!cookie.isNullOrEmpty()) c.setRequestProperty("Cookie", cookie)
                if (!body.isNullOrEmpty()) {
                    c.doOutput = true
                    c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
            }

            val code = conn.responseCode
            val headerFields = conn.headerFields
            headerFields.forEach { (key, values) ->
                if (key != null && key.equals("Set-Cookie", ignoreCase = true)) {
                    values.forEach { CookieManager.getInstance().setCookie(url, it) }
                }
            }
            CookieManager.getInstance().flush()

            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val rawBytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            val mime = conn.contentType.orEmpty().lowercase(Locale.ROOT)
            val binary = mime.isNotBlank() && TEXT_MIME_HINTS.none { mime.contains(it) }
            val responseBody = if (binary) "" else rawBytes.toString(Charsets.UTF_8)
            Logger.d(TAG, "nFetch <- $code ${rawBytes.size} bytes")

            val responseHeaders = JSONObject()
            headerFields.forEach { (key, values) ->
                if (key != null && values.isNotEmpty()) responseHeaders.put(key, values.first())
            }
            JSONObject().apply {
                put("status", code)
                put("body", responseBody)
                if (binary) put("bodyBase64", Base64.encodeToString(rawBytes, Base64.NO_WRAP))
                put("headers", responseHeaders)
            }.toString()
        } catch (e: Exception) {
            if (!Thread.currentThread().isInterrupted) {
                Logger.e(TAG, "nFetch failed ${url.take(140)}", e)
            }
            errorResult(e)
        } finally {
            connRef.set(null)
            runCatching { conn?.disconnect() }
        }
    }
}
