package dev.zxilly.freeclipfinder.ui.login

import android.annotation.SuppressLint
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.zxilly.freeclipfinder.R
import dev.zxilly.freeclipfinder.ui.components.FinderIcon
import dev.zxilly.freeclipfinder.ui.components.Page
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

@Composable
@SuppressLint("SetJavaScriptEnabled")
internal fun BrowserLoginScreen(onCookie: (String) -> Unit, onLeave: (Int) -> Unit) {
    val cookies = remember { CookieManager.getInstance() }
    val lifecycle = LocalLifecycleOwner.current
    var browser by remember { mutableStateOf<WebView?>(null) }
    var host by remember { mutableStateOf(BrowserLoginPolicy.portalHost) }
    var committedTrustedPage by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var finished by remember { mutableStateOf(false) }
    fun leave(message: Int) {
        if (finished) return
        finished = true
        browser?.stopLoading()
        cookies.removeAllCookies(null)
        onLeave(message)
    }
    BackHandler { leave(R.string.login_browser_cancelled) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var loggedState = false
            val cookie = withTimeoutOrNull(300_000) {
                var candidate: String? = null
                while (!finished && candidate == null) {
                    if (committedTrustedPage) {
                        val raw = cookies.getCookie(BrowserLoginPolicy.PORTAL_PAGE)
                        candidate = raw?.let(BrowserLoginPolicy::importable)
                        if (candidate == null && raw != null && !loggedState) {
                            loggedState = true
                            android.util.Log.w(
                                "FinderBrowser",
                                "portal cookies not importable: " + raw.split(";").map { it.substringBefore('=').trim() }
                                    .filter(String::isNotBlank).joinToString(",")
                            )
                        }
                    }
                    if (candidate == null) delay(400)
                }
                val found = candidate
                if (found == null || browser == null) found else harvestServiceToken(browser!!, found)
            }
            if (!finished && cookie != null) {
                finished = true
                browser?.stopLoading()
                cookies.removeAllCookies(null)
                onCookie(cookie)
            } else if (!finished) {
                leave(R.string.login_browser_timeout)
            }
        }
    }
    Page(host, navigation = {
        TextButton(onClick = { leave(R.string.login_browser_cancelled) }) { Text(stringResource(R.string.cancel)) }
    }, action = {
        FinderIcon(R.drawable.finder_lock, stringResource(R.string.login_browser_secure))
        TextButton(onClick = { browser?.reload() }, enabled = progress > 0 && !finished) { Text(stringResource(R.string.refresh)) }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (progress < 100) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).also { view ->
                        browser = view
                        view.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        }
                        cookies.setAcceptThirdPartyCookies(view, true)
                        view.webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) {
                                progress = newProgress
                            }
                        }
                        view.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                if (BrowserLoginPolicy.allows(request.url.toString())) return false
                                leave(R.string.login_browser_blocked)
                                return true
                            }

                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                if (!request.isForMainFrame || BrowserLoginPolicy.allows(request.url.toString())) return null
                                view.post { leave(R.string.login_browser_blocked) }
                                return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), byteArrayOf().inputStream())
                            }

                            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                                committedTrustedPage = false
                                updateHost(url)
                            }

                            override fun onPageCommitVisible(view: WebView, url: String) {
                                committedTrustedPage = updateHost(url)
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) leave(R.string.login_browser_failed)
                            }

                            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                                handler.cancel()
                                leave(R.string.login_browser_failed)
                            }

                            private fun updateHost(url: String): Boolean {
                                if (!BrowserLoginPolicy.allows(url)) {
                                    android.util.Log.w("FinderBrowser", "blocked navigation: $url")
                                    leave(R.string.login_browser_blocked)
                                    return false
                                }
                                host = url.toUri().host.orEmpty()
                                android.util.Log.i("FinderBrowser", "committed: $url")
                                return true
                            }
                        }
                        // The application's encrypted session storage is separate from WebView cookies.
                        // Never gate the first load on the cookie-clear callback: if the cookie
                        // store is mid-recovery the callback may never fire and the page would
                        // never load. Clear fire-and-forget, then load immediately.
                        cookies.removeAllCookies(null)
                        if (!finished) view.loadUrl(BrowserLoginPolicy.PORTAL_PAGE)
                    }
                },
                onRelease = { view ->
                    val needsCleanup = !finished
                    finished = true
                    browser = null
                    view.stopLoading()
                    view.clearHistory()
                    view.destroy()
                    if (needsCleanup) cookies.removeAllCookies(null)
                }
            )
        }
    }
}

private suspend fun harvestServiceToken(view: WebView, cookie: String): String {
    val script = """
        (function(){
          function names(store, prefix){
            var out=[];
            try { for (var i=0;i<store.length;i++) out.push(prefix+store.key(i)); } catch (e) {}
            return out;
          }
          function read(store, name){ try { return store.getItem(name)||''; } catch (e) { return ''; } }
          var keys=['serviceToken','service_token'];
          var value='';
          for (var i=0;i<keys.length && !value;i++) value = read(localStorage, keys[i]) || read(sessionStorage, keys[i]);
          return JSON.stringify({keys:names(localStorage,'L:').concat(names(sessionStorage,'S:')), value:value});
        })()
    """.trimIndent()
    val raw = suspendCancellableCoroutine { continuation ->
        view.post {
            view.evaluateJavascript(script) { continuation.resume(it.orEmpty()) }
        }
    }
    val payload = runCatching {
        val decoded = JSONTokener(raw).nextValue()
        JSONObject(if (decoded is String) decoded else raw)
    }.getOrNull()
    val keys = payload?.optJSONArray("keys")?.let { array ->
        List(array.length()) { array.optString(it) }.filter(String::isNotBlank)
    }.orEmpty()
    android.util.Log.i("FinderBrowser", "login storage keys: " + keys.joinToString(","))
    val serviceToken = payload?.optString("value").orEmpty()
    return if (serviceToken.length >= 20 && serviceToken.none { it == ';' || it.isISOControl() }) {
        "$cookie; serviceToken=$serviceToken"
    } else {
        cookie
    }
}
