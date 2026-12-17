package com.kb.local

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.URI

/**
 * 内置校园统一身份认证登录。
 *
 * 关键修复（v1.0.3）：
 *  - 不再在 SSO 回调中间页 / 加载失败时提前抓 Cookie（之前会拿到旧的过期 JSESSIONID，导致“刚登录就提示过期”）；
 *  - 只有真正进入教务系统页面（/jwglxt/ 且不是 login_slogin）才抓取 Cookie；
 *  - 抓取后先用教务课表接口校验登录态，校验通过才返回主界面；失败则提示并重新打开认证页。
 */
class LoginActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var statusTv: TextView
    private var domain = "zfjw.hnslsdxy.com"
    private var startUrl = ""
    private var done = false
    private var processing = false
    private var verifyRetries = 1
    private var pageError = false
    private val handler = Handler(Looper.getMainLooper())
    private var timeout: Runnable? = null
    private var fallback: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        domain = intent.getStringExtra("domain") ?: domain
        startUrl = intent.getStringExtra("url")
            ?: "https://sso.hnslsdxy.com/login?service=http:%2F%2Fzfjw.hnslsdxy.com%2Fsso%2Fjasiglogin"

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(col(R.color.card))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(8, 4, 8, 4)
        }
        val browserBtn = Button(this).apply {
            text = "教务系统"
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(col(R.color.accent))
            textSize = 14f
            isAllCaps = false
            minimumHeight = dp(48)
            setOnClickListener {
                // 用内置教务页打开并注入已保存的 CK（而不是跳到外部浏览器）
                try {
                    startActivity(Intent(this@LoginActivity, JwWebActivity::class.java))
                    Logs.log(this@LoginActivity, "INFO", "jwweb", "从登录页打开内置教务系统")
                } catch (_: Exception) {
                    Toast.makeText(this@LoginActivity, "打开失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
        bar.addView(browserBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val close = Button(this).apply {
            text = "关闭"
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(col(R.color.accent))
            textSize = 14f
            isAllCaps = false
            minimumHeight = dp(48)
            setOnClickListener { finish() }
        }
        bar.addView(close)
        root.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        statusTv = TextView(this).apply {
            text = "请在下方登录校园统一身份认证，登录成功会自动返回"
            textSize = 13f
            setTextColor(col(R.color.text))
            setBackgroundColor(col(R.color.soft))
            setPadding(24, 16, 24, 16)
        }
        root.addView(statusTv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        webView = WebView(this)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            userAgentString = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
        }
        root.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        applySystemBars()

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress == 100 && !processing) title = "登录完成"
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                pageError = false
            }

            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                if (pageError) return
                handlePage(pageUrl)
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    pageError = true
                    val u = request.url?.toString() ?: ""
                    Logs.log(this@LoginActivity, "WARN", "login", "登录页加载失败：${error?.description ?: "网络异常"} url=${u.take(80)}")
                    if (!done) {
                        statusTv.text = "页面加载失败：请确认已连接校园网 WiFi（Shuiyuan）后重试"
                        Toast.makeText(this@LoginActivity, "页面加载失败，请检查校园网", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        webView.loadUrl(startUrl)

        timeout = Runnable {
            if (!done && !isFinishing) {
                statusTv.text = "登录耗时较长，请确认已连接校园网并完成登录"
                Toast.makeText(this, "登录超时，请检查校园网后重试", Toast.LENGTH_LONG).show()
            }
        }
        handler.postDelayed(timeout!!, 90000)
        Logs.log(this, "INFO", "login", "打开内置登录页")
    }

    /** 统一处理页面跳转阶段：只有真正进入教务系统才抓 Cookie */
    private fun handlePage(pageUrl: String?) {
        if (done || processing || pageUrl == null) return
        try {
            val uri = URI(pageUrl)
            val host = uri.host ?: return
            if (!(host == domain || host.endsWith(".$domain"))) return
            val lower = pageUrl.lowercase()
            val path = (uri.path ?: "").lowercase()

            if (lower.contains("jasiglogin") || lower.contains("ticket=")) {
                // CAS 回调中间页：等待它 302 跳到 /jwglxt/，不要在这里提前抓 Cookie
                statusTv.text = "正在完成统一身份认证跳转…"
                scheduleFallback(3000)
                return
            }
            if (path.contains("login_slogin") || path.contains("init_cxbrowser")) {
                // 还停在教务登录页：说明尚未登录成功，等待用户在页面里点统一身份认证
                fallback?.let { handler.removeCallbacks(it) }
                fallback = null
                statusTv.text = "尚未登录，请在页面内完成统一身份认证"
                return
            }
            if (lower.contains("/jwglxt/")) {
                fallback?.let { handler.removeCallbacks(it) }
                fallback = null
                statusTv.text = "已进入教务系统，正在校验登录状态…"
                handler.postDelayed({ captureAndVerify() }, 500)
            }
        } catch (_: Exception) {}
    }

    /** 中间页迟迟没有继续跳转时的兜底：3 秒后直接尝试抓取并校验 */
    private fun scheduleFallback(ms: Long) {
        if (fallback != null) return
        val r = Runnable {
            fallback = null
            if (!done && !processing) {
                statusTv.text = "正在校验登录状态…"
                captureAndVerify()
            }
        }
        fallback = r
        handler.postDelayed(r, ms)
    }

    private fun currentCookie(): String {
        val cm = CookieManager.getInstance()
        // 优先取当前教务页面（路径 /jwglxt）实际携带的 Cookie，避免拿到旧路径下的过期 JSESSIONID
        val pageCookie = cm.getCookie(webView.url ?: "https://$domain/jwglxt/")
        if (!pageCookie.isNullOrEmpty() && pageCookie.contains("JSESSIONID")) return pageCookie.trim()
        val root = cm.getCookie("https://$domain/")
        if (!root.isNullOrEmpty() && root.contains("JSESSIONID")) return root.trim()
        val alt = cm.getCookie(webView.url ?: "")
        return (if (!alt.isNullOrEmpty() && alt.length > (root?.length ?: 0)) alt else root ?: "").trim()
    }

    /** 抓取 Cookie 后先用教务接口校验，确认有效才返回主界面 */
    private fun captureAndVerify() {
        if (done || processing) return
        val cookie = currentCookie()
        if (!cookie.contains("JSESSIONID")) {
            statusTv.text = "尚未获取到登录态，请继续完成登录"
            return
        }
        processing = true
        statusTv.text = "正在校验登录状态…"
        Thread {
            var ok = false
            var reason = ""
            for (i in 0..1) {
                try {
                    val page = Api.getText("/kbcx/xskbcxZccx_cxXskbcxIndex.html?gnmkdm=N2154", cookie)
                    if (!Api.isLoginPage(page)) { ok = true; break }
                    reason = "登录态无效"
                } catch (e: Exception) {
                    reason = "网络异常"
                }
                if (i == 0) {
                    try { Thread.sleep(1200) } catch (_: InterruptedException) {}
                }
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (ok) {
                    processing = false
                    done = true
                    try { CookieManager.getInstance().flush() } catch (_: Exception) {}
                    timeout?.let { handler.removeCallbacks(it) }
                    fallback?.let { handler.removeCallbacks(it) }
                    Logs.log(this, "INFO", "login", "登录成功并校验通过，Cookie 长度=${cookie.length}")
                    setResult(RESULT_OK, Intent().putExtra("cookie", cookie))
                    Toast.makeText(this, "登录成功", Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    processing = false
                    Logs.log(this, "WARN", "login", "登录校验失败：$reason（Cookie 长度=${cookie.length}）")
                    if (reason == "登录态无效" && verifyRetries > 0) {
                        // 可能 Cookie 在跳转后才更新，稍等再抓一次重试
                        verifyRetries--
                        statusTv.text = "正在重试校验登录状态…"
                        handler.postDelayed({
                            if (!isFinishing && !done) {
                                val c2 = currentCookie()
                                if (c2.contains("JSESSIONID")) {
                                    fallback = null
                                    processing = false
                                    retryWithCookie(c2)
                                } else {
                                    captureAndVerify()
                                }
                            }
                        }, 900)
                    } else if (reason == "登录态无效") {
                        // 清掉旧的 SSO / 教务会话 Cookie，强制重新输入账号密码，避免反复拿到旧票据
                        statusTv.text = "登录未成功，请重新输入账号密码登录"
                        Toast.makeText(this, "登录未成功，请重新登录", Toast.LENGTH_LONG).show()
                        verifyRetries = 1
                        CookieManager.getInstance().removeAllCookies {
                            runOnUiThread {
                                if (!isFinishing && !done) {
                                    webView.loadUrl(startUrl)
                                    Logs.log(this, "INFO", "login", "已清除旧登录缓存并重新打开认证页")
                                }
                            }
                        }
                    } else {
                        // 网络异常：保留当前页面，提示检查校园网；用户可直接重新登录
                        statusTv.text = "网络异常，无法校验登录状态，请连接校园网 Shuiyuan 后重试"
                        Toast.makeText(this, "网络异常：请确认已连接校园网 WiFi（Shuiyuan）", Toast.LENGTH_LONG).show()
                        verifyRetries = 1
                    }
                }
            }
        }.start()
    }

    /** 用最新 Cookie 再校验一次，避免页面跳转过程中 Cookie 尚未更新造成的误判 */
    private fun retryWithCookie(cookie: String) {
        if (done) return
        processing = true
        Thread {
            var ok = false
            try {
                val page = Api.getText("/kbcx/xskbcxZccx_cxXskbcxIndex.html?gnmkdm=N2154", cookie)
                ok = !Api.isLoginPage(page)
            } catch (_: Exception) {}
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (ok) {
                    processing = false
                    done = true
                    try { CookieManager.getInstance().flush() } catch (_: Exception) {}
                    timeout?.let { handler.removeCallbacks(it) }
                    Logs.log(this, "INFO", "login", "登录成功并校验通过（重试），Cookie 长度=${cookie.length}")
                    setResult(RESULT_OK, Intent().putExtra("cookie", cookie))
                    Toast.makeText(this, "登录成功", Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    processing = false
                    statusTv.text = "登录未成功，请重新输入账号密码登录"
                    Toast.makeText(this, "登录未成功，请重新登录", Toast.LENGTH_LONG).show()
                    verifyRetries = 1
                    CookieManager.getInstance().removeAllCookies {
                        runOnUiThread {
                            if (!isFinishing && !done) {
                                webView.loadUrl(startUrl)
                                Logs.log(this, "INFO", "login", "已清除旧登录缓存并重新打开认证页")
                            }
                        }
                    }
                }
            }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else finish()
    }

    override fun onDestroy() {
        timeout?.let { handler.removeCallbacks(it) }
        fallback?.let { handler.removeCallbacks(it) }
        if (!done) Logs.log(this, "WARN", "login", "登录被取消")
        super.onDestroy()
    }
}
