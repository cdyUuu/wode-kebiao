package com.kb.local

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * 故障报修（微哨 / 网上办事大厅 relax 页面）内置浏览页。
 *  - 正常情况：拿到 Weishao 登录后的 sid 会话，注入 Cookie 后直接打开报修表单；
 *  - 备用网页登录：加载微哨登录页并自动填充学校/账号/密码，验证码由用户手动输入，
 *    跳转回调后自动补全 OAuth 授权码并进入报修页面。
 *
 * 说明：学校办事大厅前面有加速乐（JSL）防火墙，并发加载大量 JS/CSS 时偶尔会随机返回 403 拦截页，
 * 导致 RequireJS 模块加载失败、页面只剩「返回」按钮。这里通过 shouldInterceptRequest 用原生请求
 * 限流 + 重试 + 保存 Set-Cookie 的方式来加载静态资源，并在页面被拦截或渲染过短时自动刷新。
 */
class RelaxActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private lateinit var titleView: TextView
    private var manualMode = false
    private var loadedTarget = false
    private var injectedLogin = false

    private val assetCache = HashMap<String, Pair<String, ByteArray>>()
    private val assetLock = Any()
    private val assetSem = Semaphore(3, true)
    private var assetFailCount = 0
    private var consoleErrorCount = 0
    private var autoReloadCount = 0
    private var lastReloadAt = 0L
    private var pageLoadGen = 0

    private val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        manualMode = intent.getBooleanExtra("manual", false)
        val sid = intent.getStringExtra("sid").orEmpty()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(col(R.color.card))
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val back = TextView(this).apply {
            text = "‹ 返回"
            textSize = 14f
            setTextColor(col(R.color.accent))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minimumHeight = dp(48)
            setOnClickListener { finish() }
        }
        bar.addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        titleView = TextView(this).apply {
            text = if (manualMode) "微哨登录" else "故障报修"
            textSize = 16f
            setTextColor(col(R.color.text))
            gravity = Gravity.CENTER
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        bar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val refresh = TextView(this).apply {
            text = "刷新"
            textSize = 14f
            setTextColor(col(R.color.accent))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minimumHeight = dp(48)
            setOnClickListener {
                autoReloadCount = 0
                if (manualMode && webView.url?.contains(Weishao.RELAX_DOMAIN) == true &&
                    webView.url?.contains("v2.workorder.serviceintroduce") != true) {
                    webView.loadUrl(Weishao.REPAIR_URL)
                } else {
                    webView.reload()
                }
            }
        }
        bar.addView(refresh, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.userAgentString = ua
        }
        root.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        applySystemBars()

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)
        if (!manualMode && sid.isNotBlank()) {
            try {
                cm.setCookie("https://${Weishao.RELAX_DOMAIN}/", "sid=$sid; path=/")
                cm.flush()
            } catch (_: Exception) {}
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage?): Boolean {
                val msg = message?.message().orEmpty()
                if (message?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    val lower = msg.lowercase()
                    if (consoleErrorCount < 8 && (lower.contains("script error") || lower.contains("requirejs") ||
                            lower.contains("uncaught") || lower.contains("403"))) {
                        consoleErrorCount++
                        Logs.log(this@RelaxActivity, "WARN", "weishao", "页面脚本错误：${msg.take(140)}")
                    }
                }
                return false
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                pageLoadGen++
                val u = url ?: return
                if (manualMode) {
                    val lower = u.lowercase()
                    // 微哨登录成功后会直接跳到回调页（不带 code），这里自动走一次授权地址补全 code
                    if (lower.startsWith("https://${Weishao.RELAX_DOMAIN}/relax/authc/login") &&
                        !lower.contains("code=") && !lower.contains("error=")) {
                        view?.loadUrl(Weishao.AUTHORIZE_URL)
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val u = url ?: return
                val lower = u.lowercase()
                if (manualMode) {
                    if (lower.contains("api.weishao.com.cn/login") && !injectedLogin) {
                        injectedLogin = true
                        val user = Store.loginUser
                        val pass = Store.loginPass
                        if (user.isNotBlank()) {
                            val js = "(function(){" +
                                "var s=document.getElementById('schoolcode');if(s){s.value='hnslsdxy';try{s.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}}" +
                                "var u=document.getElementById('username');if(u){u.value=${JSONObject.quote(user)};}" +
                                "var p=document.getElementById('password');if(p){p.value=${JSONObject.quote(pass)};}" +
                                "})()"
                            view?.evaluateJavascript(js, null)
                            Toast.makeText(this@RelaxActivity, "已填入账号，如需验证码请手动输入后登录", Toast.LENGTH_LONG).show()
                        }
                    }
                    // 成功进入办事大厅后，切换到故障报修表单
                    if (lower.startsWith("https://${Weishao.RELAX_DOMAIN}/relax/#") && !loadedTarget) {
                        if (!u.contains("v2.workorder.serviceintroduce") && !u.contains("v2.eui.editor.view")) {
                            loadedTarget = true
                            view?.loadUrl(Weishao.REPAIR_URL)
                        } else {
                            loadedTarget = true
                        }
                    }
                }
                checkPageAfterFinish(view)
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                val status = errorResponse?.statusCode ?: 0
                val u = request?.url?.toString() ?: return
                if (status < 400) return
                if (request?.isForMainFrame == true) {
                    Logs.log(this@RelaxActivity, "WARN", "weishao", "主页面 HTTP $status（可能被网站防火墙拦截）：${u.take(100)}")
                    scheduleAutoReload(view, "主页面被拦截 HTTP $status")
                } else {
                    Logs.log(this@RelaxActivity, "WARN", "weishao", "资源 HTTP $status：${u.takeLast(70)}")
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    val desc = error?.description?.toString() ?: "网络异常"
                    Logs.log(this@RelaxActivity, "WARN", "weishao", "页面加载失败：$desc")
                    Toast.makeText(this@RelaxActivity, "页面加载失败：$desc", Toast.LENGTH_SHORT).show()
                }
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                if (request.method != "GET") return null
                if (request.isForMainFrame) return null
                if (!url.startsWith("https://${Weishao.RELAX_DOMAIN}/relax/assets/")) return null
                return loadAsset(url)
            }
        }

        if (manualMode) {
            webView.loadUrl(Weishao.LOGIN_URL)
        } else {
            webView.loadUrl(Weishao.REPAIR_URL)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
        Logs.log(this, "INFO", "weishao", if (manualMode) "打开微哨网页登录" else "打开故障报修页面（已注入会话）")
    }

    /** 页面加载完成后检测是否被加速乐拦截或脚本未正常渲染，必要时自动刷新 */
    private fun checkPageAfterFinish(view: WebView?) {
        val gen = pageLoadGen
        view?.postDelayed({
            if (isFinishing || gen != pageLoadGen) return@postDelayed
            view.evaluateJavascript(
                "(function(){var t=(document.body&&document.body.innerText||'').replace(/\\s+/g,' ').trim();return JSON.stringify({len:t.length,tail:t.slice(0,80),title:document.title||''});})()"
            ) { raw ->
                if (isFinishing || gen != pageLoadGen) return@evaluateJavascript
                val s = raw ?: return@evaluateJavascript
                val blocked = s.contains("已被拦截") || s.contains("安全威胁") || s.contains("请求可能")
                val len = Regex("\"len\":(\\d+)").find(s)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 99
                val shortPage = len <= 12 && !manualMode
                if (blocked || shortPage) {
                    Logs.log(this, "WARN", "weishao", if (blocked) "页面被网站防火墙拦截，准备自动刷新" else "页面渲染内容过短（$s），准备自动刷新")
                    scheduleAutoReload(view, if (blocked) "被拦截" else "渲染空白")
                } else if (assetFailCount > 0) {
                    Logs.log(this, "INFO", "weishao", "页面已正常渲染（忽略 ${assetFailCount} 个资源失败重试）")
                }
            }
        }, 5000)
    }

    private fun scheduleAutoReload(view: WebView?, reason: String) {
        val now = System.currentTimeMillis()
        if (autoReloadCount >= 3 || now - lastReloadAt < 1200) return
        autoReloadCount++
        lastReloadAt = now
        Logs.log(this, "WARN", "weishao", "自动刷新（第 $autoReloadCount 次）：$reason")
        view?.postDelayed({
            if (!isFinishing) {
                if (manualMode && webView.url?.contains("api.weishao.com.cn") == true) webView.reload()
                else if (webView.url?.contains(Weishao.RELAX_DOMAIN) == true) {
                    if (manualMode) webView.loadUrl(Weishao.REPAIR_URL) else webView.reload()
                } else webView.reload()
            }
        }, 700L * autoReloadCount)
    }

    /**
     * 原生加载 relax 静态资源：限制并发、403/5xx 自动重试、保存服务端 Set-Cookie（加速乐会下发校验 Cookie）。
     * 命中内存缓存时直接返回，避免页面刷新重复拉取。
     */
    private fun loadAsset(url: String): WebResourceResponse? {
        val key = url.substringBefore("?")
        synchronized(assetLock) {
            assetCache[key]?.let { return buildAssetResponse(url, it.first, it.second) }
        }
        var acquired = false
        try {
            acquired = assetSem.tryAcquire(8, TimeUnit.SECONDS)
            if (!acquired) return null
            synchronized(assetLock) {
                assetCache[key]?.let { return buildAssetResponse(url, it.first, it.second) }
            }
            var lastCode = -1
            for (attempt in 0..3) {
                var conn: HttpURLConnection? = null
                try {
                    conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 12000
                        readTimeout = 15000
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", ua)
                        setRequestProperty("Accept", "*/*")
                        setRequestProperty("Accept-Encoding", "identity")
                        setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
                        val ck = try { CookieManager.getInstance().getCookie(url) } catch (_: Exception) { null }
                        if (!ck.isNullOrBlank()) setRequestProperty("Cookie", ck)
                    }
                    val code = conn.responseCode
                    // 保存服务端下发的 Cookie（加速乐校验、会话等），供后续重试与页面使用
                    try {
                        for ((k, vals) in conn.headerFields) {
                            if (k != null && k.equals("Set-Cookie", ignoreCase = true)) {
                                for (v in vals) CookieManager.getInstance().setCookie(url, v)
                            }
                        }
                    } catch (_: Exception) {}
                    if (code in 200..299) {
                        val bytes = conn.inputStream.use { it.readBytes() }
                        val ct = conn.contentType ?: guessMime(url)
                        synchronized(assetLock) {
                            if (bytes.size <= 2_000_000) assetCache[key] = Pair(ct, bytes)
                        }
                        return buildAssetResponse(url, ct, bytes)
                    }
                    lastCode = code
                    try { conn.errorStream?.close() } catch (_: Exception) {}
                    if (code != 403 && code < 500) break
                } catch (_: Exception) {
                    lastCode = -1
                } finally {
                    try { conn?.disconnect() } catch (_: Exception) {}
                }
                try { Thread.sleep(140L + attempt * 220L) } catch (_: InterruptedException) {}
            }
            assetFailCount++
            if (assetFailCount <= 8) {
                Logs.log(this, "WARN", "weishao", "静态资源加载失败($lastCode)：${url.takeLast(70)}，交由系统重试")
            }
            return null
        } catch (_: Exception) {
            return null
        } finally {
            if (acquired) assetSem.release()
        }
    }

    private fun buildAssetResponse(url: String, contentType: String, bytes: ByteArray): WebResourceResponse {
        val mime = contentType.substringBefore(';').trim().ifBlank { guessMime(url) }
        val charset = Regex("charset=([^;]+)", RegexOption.IGNORE_CASE).find(contentType)?.groupValues?.getOrNull(1)?.trim()
            ?: if (mime.contains("javascript") || mime.startsWith("text/") || mime.contains("json")) "utf-8" else null
        val headers = HashMap<String, String>()
        headers["Cache-Control"] = "no-store"
        headers["Access-Control-Allow-Origin"] = "https://${Weishao.RELAX_DOMAIN}"
        return WebResourceResponse(mime, charset, 200, "OK", headers, ByteArrayInputStream(bytes))
    }

    private fun guessMime(url: String): String {
        val path = url.substringBefore("?").lowercase()
        return when {
            path.endsWith(".js") -> "application/javascript"
            path.endsWith(".css") -> "text/css"
            path.endsWith(".json") -> "application/json"
            path.endsWith(".png") -> "image/png"
            path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
            path.endsWith(".gif") -> "image/gif"
            path.endsWith(".svg") -> "image/svg+xml"
            path.endsWith(".woff2") -> "font/woff2"
            path.endsWith(".woff") -> "font/woff"
            path.endsWith(".ttf") -> "font/ttf"
            path.endsWith(".eot") -> "application/vnd.ms-fontobject"
            else -> "application/octet-stream"
        }
    }

    override fun onPause() {
        try { CookieManager.getInstance().flush() } catch (_: Exception) {}
        super.onPause()
    }

    override fun onDestroy() {
        try {
            webView.stopLoading()
            webView.destroy()
        } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun col(id: Int): Int = androidx.core.content.ContextCompat.getColor(this, id)
}
