// NostrClient.kt - the Nostr client: the KEY's own PWA, unchanged, in a web
// view. The page and the bridge are the iPhone app's own copies
// (favilla-ios Nostr/pwa.html and Nostr/bridge.js), put into the APK by CI
// (scripts/sync_nostr.sh); they are not checked in here.
//
// The iPhone bridge talks to its app through window.webkit.messageHandlers.
// SHIM below gives the page the same object on Android, carried by a web
// message listener, so bridge.js runs as it is. Both run at document start,
// before the page's own scripts, and are not bound by its Content-Security-Policy.
// The twin of App/NostrClientView.swift.
//
// NOT RUN ON A PHONE YET (written 2 Dec 2026): CI loads the page in the emulator.
package io.favillakey.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Message
import android.util.Base64
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.favillakey.protocol.ApiRequest
import io.favillakey.protocol.KeyFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.toArgb
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream

class NostrClient(private val activity: Activity) {
    companion object {
        /** The page's own address: a reserved name that never resolves, served from the APK. A secure origin, so the page's crypto works. */
        const val HOST = "appassets.androidplatform.net"
        const val ORIGIN = "https://$HOST"

        /** window.webkit.messageHandlers for bridge.js: each postMessage returns a promise the app answers. */
        const val SHIM = """(function(){
  if (window.webkit && window.webkit.messageHandlers) return;
  var n = 0, waiting = {}, wired = false;
  function port() {
    var p = window.favillaNative;
    if (p && !wired) {
      wired = true;
      p.onmessage = function (e) {
        var r; try { r = JSON.parse(e.data); } catch (x) { return; }
        var w = waiting[r.n]; if (!w) return; delete waiting[r.n];
        if (r.err != null) w[1](new Error(r.err)); else w[0](r.v);
      };
    }
    return p;
  }
  function handler(name) {
    return { postMessage: function (m) {
      return new Promise(function (res, rej) {
        var p = port(); if (!p) { rej(new Error('no app')); return; }
        var id = ++n; waiting[id] = [res, rej];
        p.postMessage(JSON.stringify({ h: name, n: id, m: m }));
      });
    } };
  }
  window.webkit = { messageHandlers: {
    favillaKey: handler('favillaKey'), favillaKeyCancel: handler('favillaKeyCancel'),
    favillaApp: handler('favillaApp'), favillaPreview: handler('favillaPreview') } };
  port();
})();"""

        /** The keys the client keeps for its device pairing; cleared after the app is paired again. */
        const val CLEAR = "try{['kv_device_pub','kv_session','kv_phone_id','kv_pair_eph'].forEach(function(k){localStorage.removeItem(k);});}catch(e){}"

        fun supported(): Boolean =
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val calls = HashMap<Int, Job>()
    private val scripts = ArrayList<ScriptHandler>()
    private var loadedRoute = ""
    var view: WebView? = null
        private set

    /** Why the client can't run, when it can't: shown in place of the page. */
    var problem: String? = null
        private set

    /** The page's background colour, for the strip behind the status bar. */
    var onPageColour: (Int) -> Unit = {}
    var onOpenSettings: () -> Unit = {}
    var onOpenModes: () -> Unit = {}
    /** The page wants a file (a picture to post): answer with the chosen files or null. */
    var onChooseFile: (ValueCallback<Array<Uri>>, Intent) -> Unit = { cb, _ -> cb.onReceiveValue(null) }

    private val page: ByteArray? by lazy { try { activity.assets.open("nostr/pwa.html").use { it.readBytes() } } catch (e: Exception) { null } }
    private val bridge: String? by lazy {
        // The iPhone's bridge, with the one word that is wrong on this phone changed.
        try { activity.assets.open("nostr/bridge.js").bufferedReader().use { it.readText() }.replace("iPhone", "phone") } catch (e: Exception) { null }
    }

    /** Make the web view (once) and load the client. */
    @SuppressLint("SetJavaScriptEnabled")
    fun start(): WebView? {
        view?.let { if (loadedRoute != Store.nostrRoute) reload(); return it }
        if (page == null || bridge == null) { problem = "This build has no Nostr client in it (the page is added when the app is built)."; return null }
        if (!supported()) { problem = "The Android System WebView on this phone is too old for the Nostr client. Update it in the Play Store, then open Favilla again."; return null }
        val wv = WebView(activity)
        wv.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        wv.setBackgroundColor(Color.rgb(0x0E, 0x0D, 0x0C))
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
        }
        wv.webViewClient = object : WebViewClient() {
            // Only the bundled page is served at the page's own address; anything else it asks for there is a 404.
            override fun shouldInterceptRequest(v: WebView, req: WebResourceRequest): WebResourceResponse? {
                if (req.url.host != HOST) return null
                val path = req.url.path ?: "/"
                val d = page
                return if (d != null && (path == "/" || path == "/index.html" || path == "/pwa.html"))
                    WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(d))
                else WebResourceResponse("text/plain", "utf-8", 404, "Not Found", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))
            }
            // Only the bundled page loads here. Links open outside the app; frames (video embeds) load in place.
            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                if (!req.isForMainFrame) return false
                if (req.url.host == HOST && req.url.scheme == "https") return false
                openOutside(req.url)
                return true
            }
            override fun onRenderProcessGone(v: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                KeyClient.log("client: the page's process went; starting it again")
                stop()
                return true
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            // A web view writes the page's console to the phone's system log. In a release build it is kept
            // out (firmware issue #174: nothing of the owner's notes, keys or contacts in the log); a debug
            // build keeps it, for the bench and for CI.
            override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean = !BuildConfig.DEBUG
            // window.open and target=_blank: outside the app.
            override fun onCreateWindow(v: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val tmp = WebView(activity)
                tmp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(t: WebView, req: WebResourceRequest): Boolean {
                        openOutside(req.url)
                        t.post { t.destroy() }
                        return true
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = tmp
                resultMsg.sendToTarget()
                return true
            }
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                return try { onChooseFile(cb, params.createIntent()); true } catch (e: Exception) { false }
            }
        }
        WebViewCompat.addWebMessageListener(wv, "favillaNative", setOf(ORIGIN)) { _, message, _, isMainFrame, reply ->
            if (isMainFrame) received(message, reply)
        }
        view = wv
        install(wv)
        wv.loadUrl("$ORIGIN/")
        return wv
    }

    /** The route goes in ahead of bridge.js, so the bridge knows it before the page's own scripts run. */
    private fun install(wv: WebView) {
        scripts.forEach { it.remove() }
        scripts.clear()
        loadedRoute = Store.nostrRoute
        val origin = setOf(ORIGIN)
        if (Store.clientReset) { scripts.add(WebViewCompat.addDocumentStartJavaScript(wv, CLEAR, origin)); Store.clientReset = false; clearOnce = true }
        scripts.add(WebViewCompat.addDocumentStartJavaScript(wv, "window.__favillaInitialRoute = '$loadedRoute';", origin))
        scripts.add(WebViewCompat.addDocumentStartJavaScript(wv, SHIM, origin))
        scripts.add(WebViewCompat.addDocumentStartJavaScript(wv, bridge ?: "", origin))
    }
    private var clearOnce = false

    /** The route changed, or the app was paired again: the page starts over. */
    fun reload() {
        val wv = view ?: return
        install(wv)
        wv.reload()
    }

    /** Tell the page how this phone reaches the KEY (its Settings row and its Bluetooth Connect). */
    fun pushRoute() {
        val wv = view ?: return
        val text = if (Store.nostrRoute == "bluetooth") "Bluetooth" else if (Store.wifiHost.isEmpty()) "Wi-Fi" else "Wi-Fi: ${Store.wifiHost}"
        val arg = JSONArray(listOf(text, Store.nostrRoute, "off")).toString()
        wv.evaluateJavascript("window.__favillaSetRoute && window.__favillaSetRoute($arg[0], $arg[1], $arg[2])", null)
    }

    fun stop() {
        calls.values.forEach { it.cancel() }
        calls.clear()
        val wv = view
        view = null
        if (wv != null) { (wv.parent as? ViewGroup)?.removeView(wv); wv.destroy() }
        scripts.clear()
    }

    fun destroy() { stop(); scope.cancel() }

    private fun openOutside(url: Uri) {
        if (url.scheme !in setOf("http", "https", "lightning", "bitcoin", "nostr", "mailto")) return
        // Web links open in an in-app browser tab (like the iPhone app); wallet and mail links go to their apps.
        if (url.scheme == "http" || url.scheme == "https") {
            val night = (activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
            val pal = if (night) DarkPalette else LightPalette
            val colors = androidx.browser.customtabs.CustomTabColorSchemeParams.Builder().setToolbarColor(pal.bg.toArgb()).build()
            val tab = androidx.browser.customtabs.CustomTabsIntent.Builder().setDefaultColorSchemeParams(colors).setShowTitle(true).build()
            try { tab.launchUrl(activity, url); return } catch (e: Exception) {}
        }
        try { activity.startActivity(Intent(Intent.ACTION_VIEW, url)) } catch (e: Exception) { KeyClient.log("client: nothing on this phone opens ${url.scheme} links") }
    }

    // ---- messages from the page (bridge.js through SHIM)

    private fun answer(reply: JavaScriptReplyProxy, n: Int, value: Any?, err: String? = null) {
        val o = JSONObject().put("n", n)
        if (err != null) o.put("err", err) else o.put("v", value ?: JSONObject.NULL)
        try { reply.postMessage(o.toString()) } catch (e: Exception) { }
    }

    private fun received(message: WebMessageCompat, reply: JavaScriptReplyProxy) {
        val o = try { JSONObject(message.data ?: return) } catch (e: Exception) { return }
        val n = o.optInt("n")
        val m = o.optJSONObject("m") ?: JSONObject()
        when (o.optString("h")) {
            "favillaKey" -> keyCall(n, m, reply)
            "favillaKeyCancel" -> { calls.remove(m.optInt("id"))?.cancel(); answer(reply, n, null) }
            "favillaPreview" -> answer(reply, n, null)          // link cards are read by the iPhone app only, for now
            "favillaApp" -> { app(m); answer(reply, n, null) }
            else -> answer(reply, n, null, "refused")
        }
    }

    /** A call to the KEY from the page. Answered with {status, contentType, body (base64)} or an error, which the page sees as a network failure. */
    private fun keyCall(n: Int, m: JSONObject, reply: JavaScriptReplyProxy) {
        val path = m.optString("path")
        if (!path.startsWith("/api/")) { answer(reply, n, null, "refused"); return }
        val headers = HashMap<String, String>()
        m.optJSONObject("headers")?.let { h -> for (k in h.keys()) headers[k] = h.optString(k) }
        val body = try { Base64.decode(m.optString("body"), Base64.DEFAULT) } catch (e: Exception) { ByteArray(0) }
        val ms = m.optDouble("timeoutMs", 30000.0).toLong().coerceIn(1000, 120_000)
        val req = ApiRequest(m.optString("method", "GET").uppercase(), m.optString("host"), path, headers, body, ms)
        val id = m.optInt("id")
        calls[id] = scope.launch {
            try {
                val r = NostrLink.send(activity, req)
                answer(reply, n, JSONObject().put("status", r.status).put("contentType", r.contentType).put("body", Base64.encodeToString(r.body, Base64.NO_WRAP)))
            } catch (e: KeyFailure) {
                answer(reply, n, null, e.text)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                answer(reply, n, null, e.javaClass.simpleName)
            } finally {
                calls.remove(id)
            }
        }
    }

    /** Requests from the page to the app. */
    private fun app(m: JSONObject) {
        when {
            m.optString("open") == "settings" || m.optString("open") == "bunkerLog" -> onOpenSettings()
            m.optString("open") == "modes" -> onOpenModes()
            m.has("bunker") -> view?.evaluateJavascript(
                "window.__favillaSetBunker && window.__favillaSetBunker(false, 'Signing for other apps over Bluetooth is not in the Android app yet.', false)", null)
            m.has("youtube") -> openOutside(Uri.parse("https://www.youtube.com/watch?v=" + Uri.encode(m.optString("youtube"))))
            m.has("log") -> KeyClient.log("pwa: " + m.optString("log").take(300))
            m.has("bg") -> parseColour(m.optString("bg"))?.let { c -> view?.setBackgroundColor(c); onPageColour(c) }
            // identity, calls ringing, the chip: the iPhone app's push bridge and call screen use these; nothing here yet.
        }
    }

    /** "rgb(r, g, b)" or "rgba(r, g, b, a)" from getComputedStyle. */
    private fun parseColour(css: String): Int? {
        if (!css.startsWith("rgb")) return null
        val p = Regex("[0-9.]+").findAll(css).mapNotNull { it.value.toDoubleOrNull() }.toList()
        if (p.size < 3) return null
        return Color.rgb(p[0].toInt().coerceIn(0, 255), p[1].toInt().coerceIn(0, 255), p[2].toInt().coerceIn(0, 255))
    }
}
