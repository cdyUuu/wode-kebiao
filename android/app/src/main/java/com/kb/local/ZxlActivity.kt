package com.kb.local

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

/**
 * 智校乐账号登录 + 门禁二维码页面。
 *  - 未登录：手机号 + 短信验证码登录（验证码由学校短信下发，60 秒重发倒计时）；
 *  - 已登录：门禁码 / 消费码切换，二维码本地渲染，60 秒自动刷新倒计时。
 * 全部为原生界面，遵循项目设计令牌（字阶 / 语义色 / 48dp 触控 / 水波纹反馈）。
 */
class ZxlActivity : AppCompatActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private fun text(s: CharSequence, sp: Float, color: Int = col(R.color.text), bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            textSize = sp
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
    private var countdown = 0
    private var autoLeft = 0
    private var doorMode = true
    private var logged = false

    private lateinit var root: LinearLayout
    private lateinit var statusTv: TextView
    private lateinit var btnSend: TextView
    private lateinit var btnLogin: TextView
    private lateinit var mobileEt: EditText
    private lateinit var codeEt: EditText

    private lateinit var tabDoor: TextView
    private lateinit var tabPay: TextView
    private lateinit var qrImage: ImageView
    private lateinit var codeTv: TextView
    private lateinit var qrStatusTv: TextView
    private lateinit var btnRefresh: TextView
    private lateinit var infoTv: TextView

    private val tick = object : Runnable {
        override fun run() {
            if (countdown > 0) {
                btnSend.text = "${countdown}s"
                btnSend.setTextColor(col(R.color.muted))
                btnSend.alpha = 0.6f
                btnSend.isEnabled = false
                countdown--
                main.postDelayed(this, 1000)
            } else {
                btnSend.text = "获取验证码"
                btnSend.setTextColor(col(R.color.accent))
                btnSend.alpha = 1f
                btnSend.isEnabled = true
            }
        }
    }

    private val autoTick = object : Runnable {
        override fun run() {
            if (autoLeft > 0) {
                btnRefresh.text = "刷新二维码（${autoLeft}s）"
                autoLeft--
                main.postDelayed(this, 1000)
            } else {
                btnRefresh.text = "刷新二维码"
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Zxl.init(this)
        logged = Zxl.logged()
        build()
        if (logged) loadQr()
    }

    private fun build() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(R.color.bg))
        }
        setContentView(root)
        applySystemBars()
        if (logged) buildQr() else buildLogin()
    }

    private fun header(title: String) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(col(R.color.card))
            setPadding(dp(6), dp(10), dp(6), dp(10))
        }
        val back = TextView(this).apply {
            text = "‹ 返回"
            textSize = Type.SUBHEAD
            setTextColor(col(R.color.accent))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(14), dp(6))
            setOnClickListener { finish() }
        }
        bar.addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bar.addView(text(title, Type.HEADLINE, bold = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(View(this), LinearLayout.LayoutParams(dp(60), dp(1)))
        root.addView(bar)
    }

    // ---------- 登录页 ----------
    private fun buildLogin() {
        root.removeAllViews()
        header("门禁二维码 · 登录")
        val sv = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        box.addView(text("智校乐账号", Type.HEADLINE, col(R.color.text), true).apply { setPadding(0, dp(4), 0, dp(4)) })
        box.addView(text("使用本人手机号 + 短信验证码登录，用于获取宿舍门禁与消费二维码。验证码由学校短信下发。",
            Type.CAPTION, col(R.color.muted)).apply { setLineSpacing(dp(3).toFloat(), 1.2f); setPadding(0, 0, 0, dp(16)) })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(16))
            background = rounded(col(R.color.card), dp(18), col(R.color.line), dp(1))
        }
        card.addView(text("手机号", Type.CAPTION, col(R.color.muted), true).apply { setPadding(dp(2), dp(12), 0, dp(6)) })
        mobileEt = field("请输入 11 位手机号", InputType.TYPE_CLASS_PHONE).apply { setText(Zxl.mobile()) }
        card.addView(mobileEt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        card.addView(text("验证码", Type.CAPTION, col(R.color.muted), true).apply { setPadding(dp(2), dp(14), 0, dp(6)) })
        val codeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        codeEt = field("6 位短信验证码", InputType.TYPE_CLASS_NUMBER)
        codeRow.addView(codeEt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btnSend = text("获取验证码", Type.SUBHEAD, col(R.color.accent), true).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rounded(col(R.color.soft), dp(10))
            touchTarget(48)
            gravity = Gravity.CENTER
            setOnClickListener { doSendCode() }
        }
        codeRow.addView(btnSend, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        card.addView(codeRow)

        btnLogin = text("登 录", Type.BODY, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = rippleBg(col(R.color.primary), dp(13), 0x33FFFFFF)
            touchTarget(48)
            setOnClickListener { doLogin() }
        }
        card.addView(btnLogin, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        statusTv = text("", Type.CAPTION, col(R.color.muted)).apply {
            gravity = Gravity.CENTER
            setLineSpacing(dp(2).toFloat(), 1.15f)
            setPadding(0, dp(12), 0, dp(2))
        }
        card.addView(statusTv)
        box.addView(card)

        box.addView(text("说明：账号信息仅保存在本机；密码不参与登录，验证码由学校短信下发。",
            Type.CAPTION, col(R.color.muted)).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(18), dp(16), 0) })
        sv.addView(box)
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun field(hint: String, inputType: Int): EditText = EditText(this).apply {
        this.hint = hint
        this.inputType = inputType
        textSize = Type.BODY
        setTextColor(col(R.color.text))
        setHintTextColor(col(R.color.muted))
        setSingleLine(true)
        setPadding(dp(12), dp(11), dp(12), dp(11))
        background = rounded(col(R.color.soft), dp(11), col(R.color.line), dp(1))
        touchTarget(48)
    }

    private fun status(msg: String, isError: Boolean = false) {
        main.post {
            if (!::statusTv.isInitialized) return@post
            statusTv.text = msg
            statusTv.setTextColor(col(if (isError) R.color.err else R.color.muted))
        }
    }

    private fun doSendCode() {
        val m = mobileEt.text.toString().trim()
        if (m.length != 11 || !m.startsWith("1")) { toast("请输入正确的 11 位手机号"); return }
        status("正在发送验证码…")
        io.execute {
            val r = Zxl.sendCode(m)
            main.post {
                if (r.ok) {
                    status("验证码已发送，请注意查收（新验证码会顶掉旧的）")
                    countdown = 60
                    main.post(tick)
                } else {
                    status("发送失败：${r.message.ifBlank { "未知错误" }}", true)
                }
            }
        }
    }

    private fun doLogin() {
        val m = mobileEt.text.toString().trim()
        val code = codeEt.text.toString().trim()
        if (m.length != 11) { toast("请输入正确的手机号"); return }
        if (code.length < 4) { toast("请输入短信验证码"); return }
        btnLogin.isEnabled = false
        btnLogin.text = "登录中…"
        status("正在验证…")
        io.execute {
            val r = Zxl.login(m, code)
            main.post {
                btnLogin.isEnabled = true
                btnLogin.text = "登 录"
                if (!r.ok) { status("登录失败：${r.message.ifBlank { "验证码错误或已过期" }}", true); return@post }
                Zxl.saveSession(m, r)
                Logs.log(this, "INFO", "zxl", "智校乐登录成功（手机号 ${AutoLogin.maskUser(m)}）")
                logged = true
                buildQr()
                loadQr()
            }
        }
    }

    // ---------- 二维码页 ----------
    private fun buildQr() {
        root.removeAllViews()
        header("门禁二维码")
        val sv = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(20))
        }
        val name = Zxl.realname().ifBlank { "同学" }
        infoTv = text("你好，$name · 学号 ${Zxl.studentId().ifBlank { "-" }}", Type.SUBHEAD, col(R.color.text), true).apply {
            setPadding(dp(2), dp(2), dp(2), dp(12))
        }
        box.addView(infoTv)

        // 门禁码 / 消费码 分段控件
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = rounded(col(R.color.soft), dp(12))
        }
        tabDoor = text("门禁码", Type.SUBHEAD, col(R.color.accent), true).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(10)); setOnClickListener { if (!doorMode) { doorMode = true; paintTabs(); loadQr() } } }
        tabPay = text("消费码", Type.SUBHEAD, col(R.color.muted), true).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(10)); setOnClickListener { if (doorMode) { doorMode = false; paintTabs(); loadQr() } } }
        seg.addView(tabDoor, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        seg.addView(tabPay, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(seg)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(18), dp(16), dp(18))
            background = rounded(col(R.color.card), dp(18), col(R.color.line), dp(1))
        }
        qrImage = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "门禁二维码"
        }
        val qrSize = (resources.displayMetrics.widthPixels - dp(96)).coerceAtMost(dp(300))
        card.addView(qrImage, LinearLayout.LayoutParams(qrSize, qrSize))
        codeTv = text("", Type.CAPTION, col(R.color.muted)).apply {
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
            setPadding(dp(6), dp(12), dp(6), 0)
        }
        card.addView(codeTv)
        qrStatusTv = text("把二维码对准门禁 / 消费机扫码即可", Type.CAPTION, col(R.color.muted)).apply {
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(8), dp(6), 0)
        }
        card.addView(qrStatusTv)
        box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        btnRefresh = text("刷新二维码", Type.BODY, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rippleBg(col(R.color.primary), dp(13), 0x33FFFFFF)
            touchTarget(48)
            setOnClickListener { loadQr() }
        }
        box.addView(btnRefresh, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        val cfgCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(10))
            background = rounded(col(R.color.card), dp(16), col(R.color.line), dp(1))
        }
        cfgCard.addView(text("参数（异常时可修改）", Type.CAPTION, col(R.color.muted), true).apply { setPadding(dp(2), dp(10), 0, dp(6)) })
        cfgCard.addView(listRow("卡号 vcard_no", Zxl.vcardNo().ifBlank { "未设置" }) { editParam(true) })
        cfgCard.addView(listRow("渠道 provider_code", Zxl.providerCode()) { editParam(false) })
        box.addView(cfgCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        val logout = text("退出登录", Type.BODY, col(R.color.err), true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rippleBg(col(R.color.soft), dp(13))
            touchTarget(48)
            setOnClickListener {
                androidx.appcompat.app.AlertDialog.Builder(this@ZxlActivity)
                    .setTitle("退出登录？")
                    .setMessage("将清除本机保存的智校乐登录态，之后需重新用短信验证码登录。")
                    .setPositiveButton("退出") { _, _ -> Zxl.logout(); logged = false; buildLogin() }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
        box.addView(logout, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        paintTabs()
        sv.addView(box)
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun listRow(label: String, value: String, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(8), dp(2), dp(8))
            background = rippleBg(Color.TRANSPARENT, dp(8))
            isClickable = true
            setOnClickListener { onClick() }
        }
        row.addView(text(label, Type.CAPTION, col(R.color.muted)).apply { setPadding(dp(4), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(text(value, Type.SUBHEAD, col(R.color.text), true))
        row.addView(text("  修改", Type.CAPTION, col(R.color.accent)))
        return row
    }

    private fun editParam(isVcard: Boolean) {
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(if (isVcard) Zxl.vcardNo() else Zxl.providerCode())
            textSize = Type.BODY
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("修改 ${if (isVcard) "卡号" else "渠道"}")
            .setView(et)
            .setPositiveButton("保存") { _, _ ->
                val v = et.text.toString().trim()
                if (isVcard) Zxl.saveVcard(v) else Zxl.saveProvider(v)
                toast("已保存，正在刷新")
                loadQr()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun paintTabs() {
        if (!::tabDoor.isInitialized) return
        tabDoor.setTextColor(col(if (doorMode) R.color.accent else R.color.muted))
        tabDoor.typeface = if (doorMode) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        tabPay.setTextColor(col(if (doorMode) R.color.muted else R.color.accent))
        tabPay.typeface = if (doorMode) android.graphics.Typeface.DEFAULT else android.graphics.Typeface.DEFAULT_BOLD
    }

    private fun loadQr() {
        if (!::qrStatusTv.isInitialized) return
        qrStatusTv.text = "正在获取二维码…"
        codeTv.text = ""
        btnRefresh.isEnabled = false
        io.execute {
            val r = if (doorMode) Zxl.doorQrcode() else Zxl.payQrcode()
            main.post {
                if (!::qrStatusTv.isInitialized) return@post
                btnRefresh.isEnabled = true
                if (!r.ok) { qrStatusTv.text = "获取失败：${r.message.ifBlank { "未知错误" }}"; return@post }
                val code = r.str("code")
                if (code.isBlank()) { qrStatusTv.text = "服务端未返回二维码（${r.message.ifBlank { "data.code 为空" }}）"; return@post }
                val bmp = Zxl.qrBitmap(code, dp(300))
                if (bmp == null) { qrStatusTv.text = "二维码渲染失败"; return@post }
                qrImage.setImageBitmap(bmp)
                codeTv.text = code
                qrStatusTv.text = "${if (doorMode) "门禁码" else "消费码"} 已生成 · 渠道 ${Zxl.providerCode()}"
                Logs.log(this, "INFO", "zxl", "获取${if (doorMode) "门禁" else "消费"}码成功")
                autoLeft = 60
                main.removeCallbacks(autoTick)
                main.post(autoTick)
            }
        }
    }

    private fun toast(msg: String) = android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacks(tick)
        main.removeCallbacks(autoTick)
        io.shutdownNow()
    }
}
