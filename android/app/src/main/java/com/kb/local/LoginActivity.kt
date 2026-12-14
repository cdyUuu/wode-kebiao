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
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.URI

class LoginActivity : Activity() {
    private lateinit var webView: WebView
    private var domain = "zfjw.hnslsdxy.com"
    private var done = false
    private val handler = Handler(Looper.getMainLooper())
    private var timeout: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        domain = intent.getStringExtra("domain") ?: domain
        val url = intent.getStringExtra("url")
            ?: "https://sso.hnslsdxy.com/login?service=http:%2F%2Fzfjw.hnslsdxy.com%2Fsso%2Fjasiglogin"

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#F5F6F8"))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 8, 12, 8)
        }
        val browserBtn = Button(this).apply {
            text = "🌐 教务系统"
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.parseColor("#3B6EF5"))
            isAllCaps = false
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
            text = "✕ 关闭"
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.parseColor("#3B6EF5"))
            isAllCaps = false
            setOnClickListener { finish() }
        }
        bar.addView(close)
        root.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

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

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress == 100) title = "登录完成"
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                checkFinished(pageUrl, false)
            }
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                val url = request?.url?.toString()
                if (url != null && url.lowercase().contains("jasiglogin")) checkFinished(url, true)
            }
        }
        webView.loadUrl(url)

        timeout = Runnable {
            if (!done && !isFinishing) Toast.makeText(this, "登录超时，请检查校园网后重试", Toast.LENGTH_LONG).show()
        }
        handler.postDelayed(timeout!!, 90000)
        Logs.log(this, "INFO", "login", "打开内置登录页")
    }

    private fun checkFinished(pageUrl: String?, isError: Boolean) {
        if (done || pageUrl == null) return
        try {
            val uri = URI(pageUrl)
            val host = uri.host ?: return
            if (!(host == domain || host.endsWith(".$domain"))) return
            val lower = pageUrl.lowercase()
            if (!isError && (lower.contains("ticket=") || lower.contains("jasiglogin"))) {
                webView.postDelayed({ grabCookie(pageUrl) }, 700)
                return
            }
            grabCookie(pageUrl)
        } catch (_: Exception) {}
    }

    private fun grabCookie(pageUrl: String?) {
        if (done) return
        val finalUrl = webView.url ?: pageUrl
        var cookie = CookieManager.getInstance().getCookie("https://$domain/")
        if (cookie.isNullOrEmpty() || !cookie.contains("JSESSIONID")) {
            val alt = CookieManager.getInstance().getCookie(finalUrl)
            if (alt != null && alt.length > (cookie?.length ?: 0)) cookie = alt
        }
        cookie = cookie ?: ""
        done = true
        timeout?.let { handler.removeCallbacks(it) }
        Logs.log(this, "INFO", "login", "登录页抓取 Cookie 长度=${cookie.length}")
        setResult(RESULT_OK, Intent().putExtra("cookie", cookie))
        Toast.makeText(this, "登录完成，正在验证…", Toast.LENGTH_SHORT).show()
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else finish()
    }

    override fun onDestroy() {
        timeout?.let { handler.removeCallbacks(it) }
        if (!done) Logs.log(this, "WARN", "login", "登录被取消")
        super.onDestroy()
    }
}
