package com.kb.local

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity

/** 内置教务系统页面：WebView 打开教务并自动注入已保存的 Cookie（CK） */
class JwWebActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var titleView: TextView
    private var cookieChanged = false
    private var pageTitle = "教务系统"

    companion object {
        const val URL_HOME = "https://zfjw.hnslsdxy.com/jwglxt/xtgl/index_initMenu.html?jsdm=xs"
        const val DOMAIN = "zfjw.hnslsdxy.com"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pageTitle = intent.getStringExtra("title") ?: "教务系统"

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
            text = pageTitle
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
            setOnClickListener { webView.reload() }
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
            settings.userAgentString = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
        }
        root.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        applySystemBars()

        // 注入已保存的 Cookie（CK），直接进入已登录的教务系统
        injectSavedCookie()
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                titleView.text = if (url != null && url.contains("sso.hnslsdxy.com")) "统一身份认证登录" else pageTitle
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val u = url ?: return
                val lower = u.lowercase()
                // 只有真正进入教务系统页面才抓 Cookie，避免把未登录的 login_slogin 会话误当成登录态
                if (u.contains(DOMAIN) && lower.contains("/jwglxt/") &&
                    !lower.contains("login_slogin") && !lower.contains("init_cxbrowser") && !lower.contains("jasiglogin")) {
                    view?.postDelayed({ captureFreshCookie() }, 600)
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                val u = request?.url?.toString() ?: return
                if (request.isForMainFrame) {
                    Toast.makeText(this@JwWebActivity, "页面加载失败：${error?.description ?: "网络异常"}（校园网 WiFi：Shuiyuan）", Toast.LENGTH_SHORT).show()
                }
            }
        }

        webView.loadUrl(intent.getStringExtra("url") ?: URL_HOME)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
        Logs.log(this, "INFO", "jwweb", "内置教务页打开，注入 CK 长度=${Store.loadCfg().cookie.length}")
    }

    /** 把已保存的 Cookie 逐项注入 WebView 的 CookieManager（教务 https/http 域都写，避免 CAS 回调丢失） */
    private fun injectSavedCookie() {
        val raw = Store.loadCfg().cookie.trim()
        if (raw.isBlank()) return
        val cm = CookieManager.getInstance()
        val pairs = raw.split(";").map { it.trim() }.filter { it.contains("=") }
        val urls = listOf(
            "https://$DOMAIN/",
            "https://$DOMAIN/jwglxt/",
            "http://$DOMAIN/"
        )
        for (u in urls) {
            for (p in pairs) cm.setCookie(u, p)
        }
        cm.flush()
    }

    /** 若在内置页里重新登录成功，抓回新的 CK 并保存，回主界面后自动刷新课表 */
    private fun captureFreshCookie() {
        try {
            val c = CookieManager.getInstance().getCookie("https://$DOMAIN/") ?: return
            if (!c.contains("JSESSIONID")) return
            val cfg = Store.loadCfg()
            if (c != cfg.cookie) {
                cfg.cookie = c
                cfg.authed = true
                cfg.loggedIn = true
                Store.saveCfg(cfg)
                cookieChanged = true
                setResult(RESULT_OK)
                Logs.log(this, "INFO", "jwweb", "内置教务页更新 CK 长度=${c.length}")
            }
        } catch (_: Exception) {}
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
