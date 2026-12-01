package io.github.theralley.purenotes

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The iCloud login, kept inside a WebView on the tablet.
 *
 * The person signs in on www.icloud.com themselves (Apple ID, password, two-factor code). The
 * session's cookies never leave the WebView: every iCloud call is made by script inside the
 * icloud.com page, exactly as the web app makes it, and only the answer comes back to Kotlin.
 * The app learns three things from the page's own sign-in call: the account id (dsid), the host
 * of the CloudKit database, and the page's build numbers that go on every call.
 */
class IcloudSession(context: Context, private val onAccount: (Account?) -> Unit) {

    data class Account(val dsid: String, val ckHost: String, val clientQuery: String)

    class SignedOut : IOException("Inte inloggad på iCloud")

    val webView: WebView = WebView(context)

    @Volatile
    var account: Account? = null
        private set

    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Pair<Int, String>>>()
    private val ids = AtomicInteger()

    init {
        setUp()
    }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    private fun setUp() {
        check(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            "WebView saknar WEB_MESSAGE_LISTENER; uppdatera Android System WebView"
        }
        check(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            "WebView saknar DOCUMENT_START_SCRIPT; uppdatera Android System WebView"
        }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = DESKTOP_UA
            setSupportMultipleWindows(false)
            allowFileAccess = false
            allowContentAccess = false
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            // Apple's sign-in runs in an idmsa.apple.com iframe inside icloud.com.
            setAcceptThirdPartyCookies(webView, true)
        }
        val debuggable = (webView.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (debuggable) WebView.setWebContentsDebuggingEnabled(true)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !isAppleHost(request.url)

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (debuggable && request.isForMainFrame) {
                    Log.w(TAG, "load failed ${request.url.host}: ${error.errorCode} ${error.description}")
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (debuggable && request.isForMainFrame) {
                    Log.w(TAG, "http ${response.statusCode} from ${request.url.host}${request.url.path}")
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (debuggable) Log.d(TAG, "page finished ${Uri.parse(url).host}${Uri.parse(url).path}")
            }
        }
        if (debuggable) {
            webView.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        Log.d(TAG, "console: ${message.message().take(300)}")
                    }
                    return true
                }
            }
        }
        // Only the icloud.com main frame may talk to the app, and only through this listener.
        WebViewCompat.addWebMessageListener(webView, BRIDGE, setOf(ORIGIN)) { _, message, _, isMainFrame, _ ->
            if (isMainFrame) message.data?.let(::handle)
        }
        WebViewCompat.addDocumentStartJavaScript(webView, HOOK_JS, setOf(ORIGIN))
        webView.loadUrl("$ORIGIN/")
    }

    fun reload() {
        webView.loadUrl("$ORIGIN/")
    }

    fun signOut() {
        account = null
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        webView.clearCache(true)
        webView.loadUrl("$ORIGIN/")
        onAccount(null)
    }

    private fun handle(raw: String) {
        val msg = try {
            JSONObject(raw)
        } catch (e: Exception) {
            return
        }
        when (msg.optString("t")) {
            "account" -> readAccount(msg)?.let {
                account = it
                CookieManager.getInstance().flush()
                onAccount(it)
            }
            "result" -> pending.remove(msg.optInt("id"))?.complete(msg.optInt("status") to msg.optString("text"))
        }
    }

    private fun readAccount(msg: JSONObject): Account? {
        if (msg.optBoolean("hsa")) return null // second factor still open
        val dsid = msg.optString("dsid").takeIf { it.isNotBlank() && it.all(Char::isDigit) } ?: return null
        val ck = msg.optString("ck").removeSuffix(":443").removeSuffix("/")
        if (!CK_HOST.matches(ck)) return null
        val loginUrl = Uri.parse(msg.optString("url"))
        if (loginUrl.host != "setup.icloud.com") return null
        val client = Uri.Builder()
        for (name in CLIENT_PARAMS) loginUrl.getQueryParameter(name)?.let { client.appendQueryParameter(name, it) }
        client.appendQueryParameter("dsid", dsid)
        return Account(dsid, ck, client.build().encodedQuery.orEmpty())
    }

    /** One CloudKit call on the Notes database, made from inside the page. */
    suspend fun notesCall(route: String, body: JSONObject): JSONObject {
        require(route == "records/query" || route == "records/lookup" ||
            (route == "records/modify" && NoteWriter.isNoteUpdate(body))) { "route not allowed" }
        val acc = account ?: throw SignedOut()
        val url = "${acc.ckHost}${Notes.CONTAINER_PATH}/$route?${acc.clientQuery}"
        val id = ids.incrementAndGet()
        val done = CompletableDeferred<Pair<Int, String>>()
        pending[id] = done
        val js = """
            (function () {
              const send = (s, t) => $BRIDGE.postMessage(JSON.stringify({t: "result", id: $id, status: s, text: t}));
              fetch(${JSONObject.quote(url)}, {method: "POST", credentials: "include", redirect: "error",
                    headers: {"Content-Type": "text/plain"}, body: ${JSONObject.quote(body.toString())}})
                .then(r => r.text().then(t => send(r.status, t)))
                .catch(() => send(0, ""));
            })();
        """.trimIndent()
        try {
            withContext(Dispatchers.Main) { webView.evaluateJavascript(js, null) }
            val (status, text) = withTimeout(90_000) { done.await() }
            if (status == 401) {
                account = null
                withContext(Dispatchers.Main) { onAccount(null) }
                throw SignedOut()
            }
            if (status !in 200..299) throw IOException("iCloud svarade $status")
            return JSONObject(text)
        } finally {
            pending.remove(id)
        }
    }

    companion object {
        const val ORIGIN = "https://www.icloud.com"
        private const val TAG = "PureNotesWeb"
        private const val BRIDGE = "PureNotesBridge"
        private val CLIENT_PARAMS = listOf("clientBuildNumber", "clientMasteringNumber", "clientId")
        private val CK_HOST = Regex("^https://p\\d{1,3}-ckdatabasews\\.icloud\\.com$")

        // iCloud's web apps refuse unknown mobile browsers; a desktop Chrome gets the full site.
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Safari/537.36"

        fun isAppleHost(url: Uri): Boolean {
            val host = url.host ?: return false
            if (url.scheme != "https") return false
            return host == "apple.com" || host.endsWith(".apple.com") ||
                host == "icloud.com" || host.endsWith(".icloud.com")
        }

        /**
         * Runs before the page's own scripts. It watches the page's sign-in answers (accountLogin,
         * and validate, which answers the same when a session is still alive) and passes on only
         * the account id, the CloudKit host and whether a second factor is still open.
         */
        private val HOOK_JS = """
            (() => {
              if (window.__pureNotesHook) return;
              window.__pureNotesHook = true;
              const wanted = u => /^https:\/\/setup\.icloud\.com\/setup\/ws\/1\/(accountLogin|validate)\b/.test(u || "");
              const report = (url, text) => {
                try {
                  const j = JSON.parse(text);
                  const ws = j.webservices || {};
                  const ck = ws.ckdatabasews || {};
                  $BRIDGE.postMessage(JSON.stringify({
                    t: "account", url: url,
                    dsid: String((j.dsInfo || {}).dsid || ""),
                    ck: ck.url || "",
                    hsa: !!j.hsaChallengeRequired
                  }));
                } catch (e) {}
              };
              const origFetch = window.fetch;
              window.fetch = function (input, init) {
                const url = typeof input === "string" ? input : (input && input.url) || String(input);
                const p = origFetch.apply(this, arguments);
                if (wanted(url)) p.then(r => { if (r.ok) r.clone().text().then(t => report(url, t)); }).catch(() => {});
                return p;
              };
              const open = XMLHttpRequest.prototype.open;
              XMLHttpRequest.prototype.open = function (method, url) {
                this.__pureNotesUrl = String(url);
                return open.apply(this, arguments);
              };
              const sendX = XMLHttpRequest.prototype.send;
              XMLHttpRequest.prototype.send = function () {
                const url = this.__pureNotesUrl;
                if (wanted(url)) this.addEventListener("load", () => {
                  if (this.status === 200) report(url, this.responseText);
                });
                return sendX.apply(this, arguments);
              };
            })();
        """.trimIndent()
    }
}
