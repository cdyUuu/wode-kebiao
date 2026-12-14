package com.kb.local

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import com.airbnb.lottie.LottieAnimationView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private lateinit var cfg: Cfg
    private var courses: List<Course> = emptyList()
    private var zcList: List<ZcWeek> = emptyList()
    private var periods: MutableMap<Int, Pair<String, String>> = LinkedHashMap()
    private var fullObj: JSONObject? = null
    private var currentWeek = 1
    private var viewWeek = 1
    private var viewMode = "week"

    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private lateinit var headerTerm: TextView
    private lateinit var headerWeek: TextView
    private lateinit var headerUpdate: TextView
    private lateinit var loginBtn: TextView
    private lateinit var nowBody: TextView
    private lateinit var nowClock: TextView
    private lateinit var weekNav: LinearLayout
    private lateinit var navWeek: TextView
    private lateinit var navRange: TextView
    private lateinit var segButtons: List<TextView>
    private lateinit var toolButtons: List<TextView>
    private lateinit var statusLine: TextView
    private lateinit var lockOverlay: FrameLayout

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var refreshing = false
    private var unlocking = false
    private var updateChecking = false
    private var notifyStatusUpdater: (() -> Unit)? = null
    private var pendingExport: Pair<String, String>? = null

    // ---------- 结果回调 ----------
    private val loginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val c = res.data?.getStringExtra("cookie") ?: ""
            if (c.isNotBlank()) {
                cfg.cookie = c
                Store.saveCfg(cfg)
                Logs.log(this, "INFO", "login", "获取到 Cookie 长度=${c.length}")
                toast("已获取登录态，正在验证…", "ok")
                refresh(false)
            } else toast("未获取到登录态，请重试", "warn")
        } else toast("登录取消或失败", "warn")
    }

    private val jwLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        // 内置教务页里重新登录并拿到新 CK 时，回到主界面自动刷新
        if (res.resultCode == Activity.RESULT_OK) {
            val c = Store.loadCfg().cookie
            if (c.isNotBlank()) {
                cfg.cookie = c
                refresh(false)
            }
        }
    }

    private val wifiPermLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        Logs.log(this, "INFO", "net", "读取 WiFi 名称权限授权=${res.values.any { it }}")
        doCheckNetwork()
    }

    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Logs.log(this, "INFO", "perm", "通知权限授权=$granted")
        if (granted) {
            if (cfg.notify <= 0) { cfg.notify = 10; Store.saveCfg(cfg) }
            toast("通知权限已开启", "ok")
        } else {
            Logs.log(this, "WARN", "perm", "通知权限被拒绝")
            toast("未开启通知，可在设置中重新获取", "warn")
        }
        notifyStatusUpdater?.invoke()
        syncNative()
    }

    private val calendarPermLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.isNotEmpty() && res.values.all { it }) showWeekPicker()
        else toast("需要日历权限才能导入", "err")
    }

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val pe = pendingExport
        pendingExport = null
        val uri = res.data?.data
        if (res.resultCode == Activity.RESULT_OK && uri != null && pe != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(pe.second.toByteArray(Charsets.UTF_8)) }
                toast("已导出：${pe.first}", "ok")
                Logs.log(this, "INFO", "export", "已导出 ${pe.first}")
            } catch (e: Exception) { toast("导出失败：${e.message}", "err") }
        }
    }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data
        if (res.resultCode == Activity.RESULT_OK && uri != null) {
            try {
                val txt = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                restoreFromJson(txt)
            } catch (e: Exception) { toast("读取失败：${e.message}", "err") }
        }
    }

    // ---------- 生命周期 ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Store.loadCfg()
        App.applyTheme(cfg.theme)
        periods = Store.loadPeriods()
        loadLocal()

        buildUi()
        restartTimers()
        render()
        syncNative()

        if (!cfg.onboarded) {
            main.postDelayed({ maybeOnboard() }, 450)
        }
        // 静默检查更新：最多每 12 小时一次
        if (System.currentTimeMillis() - Store.lastUpdateCheck > 12 * 3600 * 1000L) {
            main.postDelayed({ if (!isFinishing) checkUpdate(true) }, 1800)
        }
        if (hasAccount() && cfg.interval > 0) {
            main.postDelayed({ if (!isFinishing) refresh(true) }, 600)
        }
        if (intent?.getBooleanExtra("open_messages", false) == true) {
            intent.removeExtra("open_messages")
            main.postDelayed({
                if (isFinishing) return@postDelayed
                if (hasAccount()) showMessages() else toast("请先登录后查看教务消息", "warn")
            }, 800)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("open_messages", false)) {
            intent.removeExtra("open_messages")
            main.postDelayed({
                if (!isFinishing) {
                    if (hasAccount()) showMessages() else toast("请先登录后查看教务消息", "warn")
                }
            }, 400)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::lockOverlay.isInitialized) checkLock()
        if (::content.isInitialized) { renderNow() }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    // ---------- 数据加载 ----------
    private fun loadLocal() {
        fullObj = Store.fullJson?.let { try { JSONObject(it) } catch (_: Exception) { null } }
        courses = parseCourses(Store.fullJson)
        zcList = parseZc(Store.zcJson)
        // 周次优先级：教学周历按今天日期推断（与教务 dqzc 应一致，离线也准确）> 上次教务接口周次 > 1
        val stored = cfg.currentWeek
        val byDate = inferWeekByToday(zcList)
        currentWeek = when {
            byDate > 0 -> byDate
            stored > 0 -> stored
            else -> 1
        }
        viewWeek = currentWeek
    }

    private fun xsxx(): JSONObject? = fullObj?.optJSONObject("xsxx")

    private fun hasAccount(): Boolean = cfg.authed && cfg.loggedIn && cfg.cookie.isNotBlank()

    private fun applyPeriods(rjcJson: String) {
        try {
            val arr = JSONArray(rjcJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val n = o.optString("jcmc", "").toIntOrNull() ?: continue
                val s = o.optString("qssj", "")
                val e = o.optString("jssj", "")
                if (s.length >= 4 && e.length >= 4) periods[n] = s.take(5) to e.take(5)
            }
            Store.savePeriods(periods)
        } catch (_: Exception) {}
    }

    // ---------- UI 构建 ----------
    private fun text(s: CharSequence, sp: Float, color: Int = col(R.color.text), bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            textSize = sp
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }

    private fun buildUi() {
        root = FrameLayout(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(R.color.bg))
        }
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // 顶部
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(4))
        }
        val hrow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tcol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tcol.addView(text("我的课表", 20f, bold = true))
        headerUpdate = text("本地课表 · 离线可用", 10.5f, col(R.color.muted))
        tcol.addView(headerUpdate, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
        hrow.addView(tcol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val searchBtn = text("🔍", 17f).apply {
            gravity = Gravity.CENTER
            setOnClickListener { showSearch() }
        }
        hrow.addView(searchBtn, LinearLayout.LayoutParams(dp(38), dp(38)))

        val termCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        headerTerm = text("尚未登录", 11f, col(R.color.muted)).apply { gravity = Gravity.END }
        headerWeek = text("第 — 周", 11f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(2), dp(9), dp(2))
            background = rounded(col(R.color.primary), dp(10))
        }
        termCol.addView(headerTerm)
        termCol.addView(headerWeek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        hrow.addView(termCol)
        header.addView(hrow)

        loginBtn = text("未登录 · 点击登录", 12f, col(R.color.primary), true).apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = rounded(col(R.color.soft), dp(10))
            setOnClickListener { doLogin() }
        }
        header.addView(loginBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        column.addView(header)

        // 现在/接下来
        val nowCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(col(R.color.card), dp(16))
            elevation = dp(1).toFloat()
        }
        val nowHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        nowHead.addView(text("现在 / 接下来", 11f, col(R.color.muted)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        nowClock = text("--:--", 11f, col(R.color.muted))
        nowHead.addView(nowClock)
        nowCard.addView(nowHead)
        nowBody = text("登录后显示今日课程", 13.5f, col(R.color.text)).apply { setPadding(0, dp(7), 0, 0) }
        nowCard.addView(nowBody)
        column.addView(nowCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(12), dp(6), dp(12), dp(6))
        })

        // 分段
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(2), dp(12), dp(2))
        }
        val defs = listOf("本周课表" to "week", "本期课表" to "term", "教学周历" to "calendar")
        segButtons = defs.map { (label, v) ->
            val b = text(label, 13f, col(R.color.muted), true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(10))
                setOnClickListener { switchMode(v) }
            }
            seg.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            b
        }
        column.addView(seg)

        // 周切换
        weekNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
        }
        val prev = text("‹", 24f, col(R.color.text)).apply {
            gravity = Gravity.CENTER
            setOnClickListener { changeWeek(-1) }
        }
        weekNav.addView(prev, LinearLayout.LayoutParams(dp(36), dp(36)))
        val center = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        navWeek = text("第 1 周", 13f, bold = true).apply { gravity = Gravity.CENTER }
        navRange = text("", 10f, col(R.color.muted)).apply { gravity = Gravity.CENTER }
        center.addView(navWeek); center.addView(navRange)
        weekNav.addView(center, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val next = text("›", 24f, col(R.color.text)).apply {
            gravity = Gravity.CENTER
            setOnClickListener { changeWeek(1) }
        }
        weekNav.addView(next, LinearLayout.LayoutParams(dp(36), dp(36)))
        val todayBtn = text("本周", 11f, col(R.color.primary), true).apply {
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = rounded(col(R.color.soft), dp(8))
            setOnClickListener { viewWeek = currentWeek; render() }
        }
        weekNav.addView(todayBtn)
        column.addView(weekNav)

        // 内容区
        content = FrameLayout(this)
        column.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        statusLine = text("数据仅存于本机 · 不上传服务器", 10.5f, col(R.color.muted)).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(2))
        }
        column.addView(statusLine)

        // 底部工具栏
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(col(R.color.card))
            setPadding(dp(6), dp(6), dp(6), dp(8))
        }
        val toolDefs = listOf("▦" to "课表", "⊞" to "更多", "👤" to "我的", "⚙" to "设置")
        toolButtons = toolDefs.mapIndexed { idx, (icon, label) ->
            val b = text("$icon\n$label", 10.5f, col(R.color.muted)).apply {
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1f)
                setPadding(0, dp(4), 0, dp(2))
                setOnClickListener {
                    when (idx) {
                        0 -> switchMode("week")
                        1 -> showMore()
                        2 -> showMe()
                        3 -> showSettings()
                    }
                }
            }
            toolbar.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            b
        }
        column.addView(toolbar)

        // 锁屏遮罩
        lockOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = true
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(col(R.color.primary), Color.parseColor("#5A4FF0")))
        }
        val lockBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        lockBox.addView(text("🔒", 46f).apply { gravity = Gravity.CENTER })
        lockBox.addView(text("应用已锁定", 20f, Color.WHITE, true).apply { gravity = Gravity.CENTER })
        val lockSub = text("请使用指纹或设备密码解锁", 12f, Color.argb(220, 255, 255, 255)).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        }
        lockBox.addView(lockSub)
        val unlockBtn = text("点击解锁", 14f, col(R.color.primary), true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(30), dp(11), dp(30), dp(11))
            background = rounded(Color.WHITE, dp(12))
            setOnClickListener { doUnlock() }
        }
        lockBox.addView(unlockBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
        lockOverlay.addView(lockBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(lockOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        setContentView(root)
    }

    // ---------- 渲染 ----------
    private fun renderHeader() {
        val xs = xsxx()
        val term = if (xs != null && xs.optString("XNMC").isNotEmpty()) {
            "${xs.optString("XNMC")} 第${xs.optString("XQMMC")}学期"
        } else "尚未登录"
        headerTerm.text = term
        headerWeek.text = "第 $currentWeek 周"
        val lu = Store.lastUpdate
        headerUpdate.text = if (lu > 0) "更新于 " + SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(lu)) else "本地课表 · 离线可用"

        loginBtn.text = when {
            cfg.authed && cfg.loggedIn -> "● 账号已登录"
            cfg.authed && !cfg.loggedIn -> "● 登录已失效 · 点击登录"
            else -> "● 未登录 · 点击登录"
        }
        loginBtn.setTextColor(if (cfg.authed && cfg.loggedIn) col(R.color.ok) else col(R.color.primary))
        statusLine.text = "数据仅存于本机 · 不上传服务器"
    }

    private fun todayCourses(): List<Course> {
        val dow = dowOfToday()
        return courses.filter { it.xqj == dow && weekMatch(it.zcd, currentWeek) }.sortedBy { jcStart(it) }
    }

    private fun renderNow() {
        nowClock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val list = todayCourses()
        if (fullObj == null) {
            nowBody.text = "登录后显示今日课程"
            return
        }
        if (list.isEmpty()) {
            nowBody.text = "今天没有课，好好休息 ☕"
            return
        }
        val now = nowMinutes()
        var cur: Course? = null
        var curStart = 0; var curEnd = 0
        var next: Course? = null; var nextStart = 0; var nextEnd = 0
        for (c in list) {
            val (s, e) = jcRange(c.jcs)
            val st = hm2min(periods[s]?.first)
            val et = hm2min(periods[e]?.second)
            if (now in st..et) { cur = c; curStart = s; curEnd = e; break }
            if (now < st && next == null) { next = c; nextStart = s; nextEnd = e }
        }
        if (cur != null) {
            val (s, e) = jcRange(cur.jcs)
            val et = hm2min(periods[e]?.second)
            val left = et - now
            nowBody.text = buildString {
                append("正在上 · ").append(cur.kcmc)
                append("\n").append(s).append("-").append(e).append("节 · ").append(cur.cdmc.ifBlank { "教室待定" })
                if (cur.xm.isNotBlank()) append(" · ").append(cur.xm)
                append(" · ").append(if (left > 0) "剩 $left 分钟" else "即将下课")
            }
        } else if (next != null) {
            val (_, e) = jcRange(next.jcs)
            val st = hm2min(periods[nextStart]?.first)
            val left = st - now
            nowBody.text = buildString {
                append("下一节 · ").append(next.kcmc)
                append("\n").append(nextStart).append("-").append(e).append("节 · ").append(next.cdmc.ifBlank { "教室待定" })
                if (next.xm.isNotBlank()) append(" · ").append(next.xm)
                append(" · ").append(if (left >= 60) "${left / 60}时${left % 60}分后" else "${left} 分后")
            }
        } else {
            nowBody.text = "今天的课都上完啦 🎉"
        }
    }

    private fun render() {
        renderHeader()
        renderNow()
        // 周切换栏标签：始终跟随 viewWeek（之前只在创建时写了“第 1 周”，之后从不更新）
        if (::navWeek.isInitialized) {
            navWeek.text = "第 $viewWeek 周"
            val range = weekRangeStr(zcList, viewWeek)
            navRange.text = listOfNotNull(
                range.takeIf { it.isNotBlank() },
                if (viewWeek == currentWeek) "本周" else null
            ).joinToString(" · ")
        }
        segButtons.forEachIndexed { idx, b ->
            val active = listOf("week", "term", "calendar")[idx] == viewMode
            b.setTextColor(if (active) col(R.color.primary) else col(R.color.muted))
            b.background = if (active) rounded(col(R.color.soft), dp(10)) else null
        }
        toolButtons.forEachIndexed { idx, b ->
            val active = idx == 0 && viewMode == "week"
            b.setTextColor(if (active) col(R.color.primary) else col(R.color.muted))
        }
        if (toolButtons.size > 1) {
            toolButtons[1].text = if (hasUnreadMsg()) "⊞\n更多 •" else "⊞\n更多"
        }
        weekNav.visibility = if (viewMode == "week" && fullObj != null) View.VISIBLE else View.GONE

        content.removeAllViews()
        when {
            fullObj == null -> renderEmpty()
            viewMode == "week" -> renderWeek()
            viewMode == "term" -> renderTerm()
            else -> renderCalendar()
        }
        // 内容切换动画
        content.alpha = 0f
        content.translationY = dp(10).toFloat()
        content.animate().alpha(1f).translationY(0f).setDuration(220).start()
    }

    private fun renderEmpty() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val lottie = LottieAnimationView(this).apply {
            setAnimation(R.raw.lottie_empty)
            repeatCount = -1
            playAnimation()
        }
        box.addView(lottie, LinearLayout.LayoutParams(dp(130), dp(130)))
        box.addView(text("还没有课表", 15f, col(R.color.text), true).apply { gravity = Gravity.CENTER })
        box.addView(text("登录校园账号后自动获取课表（不内置任何账号数据）", 11.5f, col(R.color.muted)).apply {
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(6), dp(20), dp(14))
        })
        val btn = text("校园登录", 14f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(26), dp(11), dp(26), dp(11))
            background = rounded(col(R.color.primary), dp(12))
            setOnClickListener { doLogin() }
        }
        box.addView(btn)
        content.addView(box)
    }

    private fun renderWeek() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(10))
        }
        val grid = TimetableGridView(this).apply {
            week = viewWeek
            courses = this@MainActivity.courses
            periods = this@MainActivity.periods
            todayIdx = if (viewWeek == currentWeek) dowOfToday() else -1
            mondayDay = dateOfWeekDay(viewWeek, zcList)
            dayDates = weekDayDates(viewWeek, zcList)
            onCourseClick = { showCourseDetail(it) }
        }
        box.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val cnt = courses.count { weekMatch(it.zcd, viewWeek) }
        if (cnt == 0) {
            box.addView(text("第 $viewWeek 周没有课，点击上方 ‹ › 切换其它周", 11f, col(R.color.muted)).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
            })
        }
        box.addView(text("点击课程查看详情 · 第 $viewWeek 周共 $cnt 门课", 10.5f, col(R.color.muted)).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        scroll.addView(box)
        content.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun renderTerm() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(14))
        }
        if (courses.isEmpty()) {
            box.addView(text("本期暂无课程", 13f, col(R.color.muted)).apply { gravity = Gravity.CENTER; setPadding(0, dp(30), 0, 0) })
        }
        val dowNames = listOf("", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")
        courses.groupBy { it.xqj }.toSortedMap().forEach { (day, list) ->
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(TextView(this).apply { setBackgroundColor(col(R.color.primary)); layoutParams = LinearLayout.LayoutParams(dp(4), dp(14)) })
            head.addView(text("${dowNames.getOrElse(day) { "星期$day" }}　${list.size} 节", 12f, col(R.color.muted), true))
            box.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10); bottomMargin = dp(6) })
            list.sortedBy { jcStart(it) }.forEach { c ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = rounded(col(R.color.card), dp(12))
                    elevation = dp(1).toFloat()
                    setOnClickListener { showCourseDetail(c) }
                }
                val pcol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                val (s, _) = jcRange(c.jcs)
                pcol.addView(text(c.jcs, 12f, col(R.color.primary), true).apply { gravity = Gravity.CENTER })
                pcol.addView(text(periods[s]?.first ?: "", 9.5f, col(R.color.muted)).apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, 0) })
                card.addView(pcol, LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT))
                val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
                info.addView(text(c.kcmc, 13.5f, bold = true))
                val meta = listOfNotNull(
                    c.xm.takeIf { it.isNotBlank() }?.let { "👤 $it" },
                    c.cdmc.takeIf { it.isNotBlank() }?.let { "📍 $it" }
                ).joinToString("  ")
                if (meta.isNotBlank()) info.addView(text(meta, 10.5f, col(R.color.muted)).apply { setPadding(0, dp(3), 0, 0) })
                info.addView(text(c.zcd, 10f, col(R.color.muted)).apply { setPadding(0, dp(2), 0, 0) })
                card.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
            }
        }
        scroll.addView(box)
        content.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun renderCalendar() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(16))
        }
        box.addView(text("学期教学周 · 共 ${zcList.size} 周", 11.5f, col(R.color.muted), true).apply { setPadding(0, 0, 0, dp(8)) })
        val grid = GridLayout(this).apply { columnCount = 4 }
        zcList.forEach { row ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(10), dp(6), dp(10))
                val isCur = row.zs == currentWeek
                val isView = row.zs == viewWeek
                background = rounded(
                    if (isCur) col(R.color.primary) else if (isView) col(R.color.soft) else col(R.color.card),
                    dp(12)
                )
                setOnClickListener { viewWeek = row.zs; viewMode = "week"; render() }
            }
            cell.addView(text("${row.zs}周", 13f, if (row.zs == currentWeek) Color.WHITE else col(R.color.text), true).apply { gravity = Gravity.CENTER })
            val d = try { row.rq.split("/")[0].takeLast(5).replace('-', '/') } catch (_: Exception) { "" }
            cell.addView(text(d, 9.5f, if (row.zs == currentWeek) Color.argb(220, 255, 255, 255) else col(R.color.muted)).apply { gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) })
            val cnt = courses.count { weekMatch(it.zcd, row.zs) }
            if (cnt > 0) cell.addView(text("$cnt 门", 8.5f, if (row.zs == currentWeek) Color.argb(200, 255, 255, 255) else col(R.color.muted)).apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, 0) })
            val lp = GridLayout.LayoutParams().apply {
                width = 0; columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f); rowSpec = GridLayout.spec(GridLayout.UNDEFINED)
                setMargins(dp(4), dp(4), dp(4), dp(4))
            }
            grid.addView(cell, lp)
        }
        box.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scroll.addView(box)
        content.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun switchMode(v: String) {
        viewMode = v
        if (v == "week") viewWeek = viewWeek.coerceIn(1, maxOf(1, zcList.size))
        render()
    }

    private fun changeWeek(delta: Int) {
        val max = maxOf(zcList.size, 20)
        viewWeek = (viewWeek + delta).coerceIn(1, max)
        if (viewMode != "week") viewMode = "week"
        render()
    }

    private fun showCourseDetail(c: Course) {
        val (s, e) = jcRange(c.jcs)
        val dowNames = listOf("", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")
        val t1 = periods[s]?.first ?: ""
        val t2 = periods[e]?.second ?: ""
        val b = buildingOfRoom(c.cdmc)
        val msg = buildString {
            append(dowNames.getOrElse(c.xqj) { "星期${c.xqj}" }).append(" ").append(s).append("-").append(e).append("节")
            if (t1.isNotBlank() && t2.isNotBlank()) append("（$t1-$t2）").append("\n")
            if (c.xm.isNotBlank()) append("教师：").append(c.xm).append("\n")
            if (c.cdmc.isNotBlank()) append("教室：").append(c.cdmc).append("\n")
            if (b != null) append("教学楼：").append(b.name).append("\n")
            append("周次：").append(c.zcd)
            if (c.xf.isNotBlank()) append("\n学分：").append(c.xf)
            if (c.khfsmc.isNotBlank()) append("\n考核：").append(c.khfsmc)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(c.kcmc)
            .setMessage(msg)
            .setPositiveButton("知道了", null)
        if (b != null) {
            builder.setNeutralButton("📍 ${b.name}位置") { _, _ -> openBuildingOnMap(b) }
        }
        builder.show()
    }

    // ---------- 教学楼位置 ----------
    private fun openBuildingOnMap(b: Building) {
        // 坐标为高德 GCJ-02，用高德地图 URI（装了高德直接打开，否则浏览器打开高德网页）
        val url = "https://uri.amap.com/marker?position=${b.lng},${b.lat}&name=${Uri.encode(b.name)}&coordinate=gaode&callnative=1"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast("未找到可用的地图/浏览器", "warn")
        }
    }

    private fun showBuildings() {
        var dlg: Dialog? = null
        dlg = showSheet("教学楼位置") { box ->
            box.addView(text("点击教学楼可在地图中查看/导航（坐标：高德 GCJ-02）", 11f, col(R.color.muted)).apply {
                setPadding(0, dp(6), 0, dp(8))
            })
            CAMPUS_BUILDINGS.forEach { b ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    background = rounded(col(R.color.soft), dp(12))
                    setOnClickListener { dlg?.dismiss(); openBuildingOnMap(b) }
                }
                val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                info.addView(text(b.name, 14f, col(R.color.text), true))
                info.addView(text("${b.lng}, ${b.lat}", 10f, col(R.color.muted)).apply { setPadding(0, dp(3), 0, 0) })
                card.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(text("查看位置 ›", 12f, col(R.color.primary), true))
                box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4); bottomMargin = dp(6)
                })
            }
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
    }

    // ---------- 选课（内置 WebView，注入 CK） ----------
    private fun openSelection() {
        if (!hasAccount()) { toast("请先登录后再选课", "warn"); return }
        val i = Intent(this, JwWebActivity::class.java).apply {
            putExtra("url", "https://zfjw.hnslsdxy.com/jwglxt/xsxk/zzxkyzb_cxZzxkYzbIndex.html?gnmkdm=N253512&layout=default")
            putExtra("title", "自主选课")
        }
        try {
            jwLauncher.launch(i)
            Logs.log(this, "INFO", "xk", "打开内置选课页面")
        } catch (e: Exception) {
            toast("打开选课失败：${e.message}", "err")
        }
    }

    // ---------- 刷新 ----------
    private fun refresh(silent: Boolean) {
        if (refreshing) return
        if (cfg.cookie.isBlank()) {
            if (!silent) toast("请先登录获取 Cookie", "warn")
            return
        }
        refreshing = true
        Logs.log(this, "INFO", "refresh", if (silent) "静默刷新开始" else "手动刷新开始")
        if (!silent) toast("正在刷新…")
        val cookie = cfg.cookie
        val xnm = cfg.xnm
        val xqm = cfg.xqm
        io.execute {
            try {
                val res = Api.refreshAll(cookie, xnm, xqm)
                val score = Api.fetchScore(cookie, xnm, xqm)
                val exam = Api.fetchExam(cookie, xnm, xqm)
                main.post {
                    refreshing = false
                    if (isFinishing) return@post
                    if (!res.zcJson.isNullOrBlank()) { Store.zcJson = res.zcJson; zcList = parseZc(res.zcJson) }
                    Store.fullJson = res.fullJson
                    fullObj = try { JSONObject(res.fullJson) } catch (_: Exception) { null }
                    courses = parseCourses(res.fullJson)
                    if (!res.rjcJson.isNullOrBlank()) applyPeriods(res.rjcJson)
                    if (score != null) Store.scoreJson = score
                    if (exam != null) Store.examJson = exam
                    // 周次优先级：教务页面 dqzc > 教学周历按日期推断 > 上次记录 > 1
                    val apiWeek = res.week
                    val byDate = inferWeekByToday(zcList)
                    val pickedWeek = when {
                        apiWeek != null && apiWeek > 0 -> apiWeek
                        byDate > 0 -> byDate
                        cfg.currentWeek > 0 -> cfg.currentWeek
                        else -> 1
                    }
                    currentWeek = pickedWeek
                    cfg.currentWeek = pickedWeek
                    cfg.authed = true; cfg.loggedIn = true
                    Store.saveCfg(cfg)
                    Store.lastUpdate = System.currentTimeMillis()
                    viewWeek = currentWeek
                    Logs.log(this, "INFO", "refresh", "课表已更新：${courses.size} 门课，周次(接口=$apiWeek 日期推断=$byDate 采用=$pickedWeek)")
                    render()
                    syncNative()
                    restartTimers()
                    if (!silent) toast("课表已更新", "ok")
                }
            } catch (e: Api.LoginExpiredException) {
                main.post {
                    refreshing = false
                    Logs.log(this, "WARN", "refresh", "登录已失效")
                    markLoginNeeded()
                    if (!silent) toast("登录已失效，请点顶部按钮重新登录", "err")
                }
            } catch (e: Exception) {
                main.post {
                    refreshing = false
                    Logs.log(this, "ERR", "refresh", "刷新失败：${e.message}")
                    if (!silent) toast("刷新失败（需校园网），已用本地课表", "warn")
                }
            }
        }
    }

    private fun markLoginNeeded() {
        cfg.loggedIn = false
        Store.saveCfg(cfg)
        renderHeader()
        syncNative()
    }

    private fun syncNative() {
        try {
            val payload = JSONObject()
            payload.put("kbList", fullObj?.optJSONArray("kbList") ?: JSONArray())
            val pObj = JSONObject()
            periods.forEach { (k, v) -> pObj.put(k.toString(), JSONArray().put(v.first).put(v.second)) }
            payload.put("periods", pObj)
            payload.put("name", xsxx()?.optString("XM") ?: "")
            payload.put("week", currentWeek)
            payload.put("zcList", JSONArray(Store.zcJson ?: "[]"))
            payload.put("authed", hasAccount())
            Store.payloadJson = payload.toString()
            WidgetProvider.updateAll(this)

            val notifyMin = if (hasAccount()) cfg.notify else 0
            val events = Events.buildEvents(courses, zcList, periods, xsxx()?.optString("XH") ?: "")
            val reminders = Events.buildReminders(events, notifyMin)
            AlarmScheduler.scheduleReminders(this, reminders, notifyMin)
            AlarmScheduler.scheduleBackground(this, if (hasAccount()) cfg.interval else 0)
            AlarmScheduler.scheduleMessageCheck(this, hasAccount())
            Logs.log(this, "INFO", "notify", "调度课前提醒 ${reminders.length()} 条（提前 $notifyMin 分钟，有账号=${hasAccount()}）")
        } catch (e: Exception) {
            Logs.log(this, "ERR", "sync", "syncNative 异常：${e.message}")
        }
    }

    private fun restartTimers() {
        main.removeCallbacksAndMessages(null)
        main.post(clockTick)
        if (cfg.interval > 0 && hasAccount()) main.postDelayed(refreshTick, cfg.interval * 60_000L)
        if (hasAccount()) main.postDelayed(msgTick, MessageCenter.POLL_MINUTES * 60_000L)
    }

    private val clockTick = object : Runnable {
        override fun run() {
            renderNow()
            main.postDelayed(this, 30_000L)
        }
    }
    private val refreshTick = object : Runnable {
        override fun run() {
            if (cfg.interval > 0 && hasAccount()) refresh(true)
            main.postDelayed(this, maxOf(1, cfg.interval) * 60_000L)
        }
    }
    /** 前台每 10 分钟检查一次教务新消息 */
    private val msgTick = object : Runnable {
        override fun run() {
            if (hasAccount()) {
                io.execute {
                    try {
                        val list = Api.fetchMessages(cfg.cookie)
                        val fresh = MessageCenter.saveAndFindNew(this@MainActivity, list, true)
                        main.post {
                            if (isFinishing) return@post
                            if (fresh.isNotEmpty()) toast("收到 ${fresh.size} 条新教务消息", "ok")
                            updateMsgBadge()
                        }
                    } catch (_: Exception) {}
                }
            }
            main.postDelayed(this, MessageCenter.POLL_MINUTES * 60_000L)
        }
    }

    // ---------- 登录 ----------
    private fun doLogin() {
        Logs.log(this, "INFO", "login", "打开内置登录页")
        loginLauncher.launch(Intent(this, LoginActivity::class.java))
    }

    /** 内置 WebView 打开教务系统，自动注入已保存的 CK（未登录/失效时可在页面内直接登录） */
    private fun openJwInBrowser() {
        try {
            jwLauncher.launch(Intent(this, JwWebActivity::class.java))
            Logs.log(this, "INFO", "jwweb", "打开内置教务系统")
        } catch (e: Exception) {
            toast("打开教务系统失败：${e.message}", "err")
        }
    }

    // ---------- 通知 ----------
    private fun maybeOnboard() {
        if (cfg.onboarded || isFinishing) return
        AlertDialog.Builder(this)
            .setTitle("开启通知提醒？")
            .setMessage("开启后可收到课前提醒、课表更新与登录失效通知，之后可在「设置」里随时重新获取通知权限。")
            .setPositiveButton("开启通知") { _, _ ->
                cfg.onboarded = true
                if (cfg.notify <= 0) cfg.notify = 10
                Store.saveCfg(cfg)
                Logs.log(this, "INFO", "notify", "新用户选择开启通知")
                requestNotificationPermission()
                syncNative()
            }
            .setNegativeButton("暂不") { _, _ ->
                cfg.onboarded = true
                cfg.notify = 0
                Store.saveCfg(cfg)
                Logs.log(this, "INFO", "notify", "新用户暂不开启通知")
                syncNative()
            }
            .setCancelable(false)
            .show()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                if (Notify.canNotify(this)) toast("通知权限已开启", "ok") else openNotificationSettings()
            } else {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            if (Notify.canNotify(this)) toast("通知权限已开启", "ok") else openNotificationSettings()
        }
    }

    private fun openNotificationSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        } catch (e: Exception) {
            try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            catch (_: Exception) { toast("无法打开系统设置", "warn") }
        }
    }

    private fun testNotify() {
        val (ok, reason) = Notify.test(this)
        if (ok) { Logs.log(this, "INFO", "notify", "测试通知已发送"); toast("测试通知已发送", "ok") }
        else { Logs.log(this, "WARN", "notify", "测试通知失败：$reason"); toast("通知不可用：$reason", "err") }
    }

    // ---------- 弹层基础 ----------
    private fun showSheet(title: String, build: (LinearLayout) -> Unit): Dialog {
        val dlg = Dialog(this, R.style.Theme_KB_Sheet)
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(22))
            background = roundedTop(col(R.color.card), dp(22))
        }
        box.addView(text(title, 17f, bold = true))
        build(box)
        scroll.addView(box)
        dlg.setContentView(scroll)
        // 关键：在 show() 之前一次性设置窗口参数，且不要在 show() 后再次 setLayout（否则会先按全屏弹出再缩回，出现“弹过头又回落”）
        dlg.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setGravity(Gravity.BOTTOM)
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dlg.show()
        return dlg
    }

    private fun sectionTitle(box: LinearLayout, s: String) {
        box.addView(text(s, 12f, col(R.color.primary), true).apply {
            setPadding(0, dp(14), 0, dp(8))
        })
    }

    private fun rowLabel(box: LinearLayout, label: String, control: View) {
        box.addView(text(label, 11.5f, col(R.color.muted), true).apply { setPadding(0, dp(8), 0, dp(4)) })
        box.addView(control, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun makeSpinner(options: List<String>, selected: Int): Spinner {
        val sp = Spinner(this)
        val ad = ArrayAdapter(this, android.R.layout.simple_spinner_item, options)
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        sp.adapter = ad
        sp.setSelection(selected.coerceIn(0, options.size - 1))
        return sp
    }

    private fun sheetButton(label: String, primary: Boolean = true, onClick: () -> Unit): TextView {
        return text(label, 13.5f, if (primary) Color.WHITE else col(R.color.muted), true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = rounded(if (primary) col(R.color.primary) else col(R.color.soft), dp(11))
            setOnClickListener { onClick() }
        }
    }

    // ---------- 更多 ----------
    private fun showMore() {
        var dlg: Dialog? = null
        dlg = showSheet("更多功能") { box ->
            box.addView(text("教务数据（需登录）", 12f, col(R.color.primary), true).apply { setPadding(0, dp(12), 0, dp(8)) })
            val features = listOf(
                Triple("📊", "成绩查询") { dlg?.dismiss(); showData("score") },
                Triple("📝", "考试安排") { dlg?.dismiss(); showData("exam") },
                Triple("💬", "教务消息") { dlg?.dismiss(); showMessages() },
                Triple("📚", "选课") { dlg?.dismiss(); openSelection() },
                Triple("👤", "个人信息") { dlg?.dismiss(); showData("info") },
                Triple("📅", "教学周历") { dlg?.dismiss(); switchMode("calendar") },
                Triple("🔐", "校园登录") { dlg?.dismiss(); doLogin() },
                Triple("🌐", "内置打开教务") { dlg?.dismiss(); openJwInBrowser() }
            )
            box.addView(makeGrid(features) { it.third() })

            box.addView(text("实用工具", 12f, col(R.color.primary), true).apply { setPadding(0, dp(16), 0, dp(8)) })
            val tools = mutableListOf<Triple<String, String, () -> Unit>>()
            tools.add(Triple("📆", "导入日历") { dlg?.dismiss(); importCalendar() })
            tools.add(Triple("📨", "分享课表") { dlg?.dismiss(); showShareSheet() })
            tools.add(Triple("📤", "导出.ics") { dlg?.dismiss(); exportIcs() })
            tools.add(Triple("💾", "备份数据") { dlg?.dismiss(); backupData() })
            tools.add(Triple("📥", "恢复数据") { dlg?.dismiss(); restoreData() })
            if (hasAccount()) tools.add(Triple("🏫", "教学楼位置") { dlg?.dismiss(); showBuildings() })
            tools.add(Triple("📶", "网络检测") { dlg?.dismiss(); checkNetwork() })
            tools.add(Triple("📜", "运行日志") { dlg?.dismiss(); showLogs() })
            tools.add(Triple("🔔", "测试通知") { dlg?.dismiss(); testNotify() })
            tools.add(Triple("🔄", "检查更新") { dlg?.dismiss(); checkUpdate(false) })
            box.addView(makeGrid(tools) { it.third() })
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        }
    }

    private fun makeGrid(items: List<Triple<String, String, () -> Unit>>, onClick: (Triple<String, String, () -> Unit>) -> Unit): LinearLayout {
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        items.chunked(3).forEach { rowItems ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (tri in rowItems) {
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(12), dp(4), dp(12))
                    background = rounded(col(R.color.soft), dp(12))
                    setOnClickListener { onClick(tri) }
                }
                item.addView(text(tri.first, 22f).apply { gravity = Gravity.CENTER })
                item.addView(text(tri.second, 11f, col(R.color.text), true).apply { gravity = Gravity.CENTER; setPadding(0, dp(5), 0, 0) })
                row.addView(item, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            for (i in rowItems.size until 3) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            }
            container.addView(row)
        }
        return container
    }

    // ---------- 我的 ----------
    private fun showMe() {
        var dlg: Dialog? = null
        dlg = showSheet("我的") { box ->
            val xs = xsxx()
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
                background = rounded(col(R.color.primary), dp(16))
            }
            card.addView(text(xs?.optString("XM")?.ifBlank { "同学" } ?: "同学", 19f, Color.WHITE, true))
            val sub = listOfNotNull(xs?.optString("BJMC")?.takeIf { it.isNotBlank() }, xs?.optString("XH")?.takeIf { it.isNotBlank() }?.let { "学号 $it" }).joinToString(" · ")
            card.addView(text(sub.ifBlank { "尚未登录" }, 11.5f, Color.argb(220, 255, 255, 255)).apply { setPadding(0, dp(5), 0, 0) })
            val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, 0) }
            val scored = parseList(Store.scoreJson).size
            listOf(courses.size to "本期课程", scored to "已录成绩", currentWeek to "当前周次").forEach { (n, l) ->
                val st = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                st.addView(text("$n", 17f, Color.WHITE, true).apply { gravity = Gravity.CENTER })
                st.addView(text(l, 10f, Color.argb(210, 255, 255, 255)).apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, 0) })
                stats.addView(st, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            card.addView(stats)
            box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        }
    }

    // ---------- 设置 ----------
    private fun showSettings() {
        var dlg: Dialog? = null
        dlg = showSheet("设置") { box ->
            box.addView(text("课表优先本地加载；刷新需校园网，失败只轻提示。默认不内置任何账号与课表。", 11f, col(R.color.muted)).apply { setPadding(0, dp(4), 0, dp(4)) })

            box.addView(sheetButton("🔐 打开校园登录页并自动获取登录态") { dlg?.dismiss(); doLogin() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            box.addView(sheetButton("🌐 内置浏览器打开教务系统（自动注入 CK）", primary = false) { dlg?.dismiss(); openJwInBrowser() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

            val cookieEt = EditText(this).apply {
                hint = "粘贴完整的 Cookie 字符串（可留空）"
                setText(cfg.cookie)
                textSize = 11.5f
                setTextColor(col(R.color.text))
                setHintTextColor(col(R.color.muted))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 2
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = rounded(col(R.color.soft), dp(10), col(R.color.line), dp(1))
            }
            rowLabel(box, "登录 Cookie（可选，手动粘贴）", cookieEt)

            val intervalOpts = listOf("关闭自动刷新", "每 30 分钟", "每 1 小时", "每 3 小时", "每 12 小时")
            val intervalVals = listOf(0, 30, 60, 180, 720)
            val intervalSp = makeSpinner(intervalOpts, intervalVals.indexOf(cfg.interval).let { if (it < 0) 1 else it })
            rowLabel(box, "自动刷新 / 后台拉取间隔", intervalSp)

            val notifyOpts = listOf("关闭", "提前 5 分钟", "提前 10 分钟", "提前 15 分钟", "提前 30 分钟")
            val notifyVals = listOf(0, 5, 10, 15, 30)
            val notifySp = makeSpinner(notifyOpts, notifyVals.indexOf(cfg.notify).let { if (it < 0) 2 else it })
            rowLabel(box, "上课提醒", notifySp)

            // 通知权限区
            sectionTitle(box, "通知权限")
            val statusTv = text("", 12f, col(R.color.text))
            val refreshStatus = {
                val granted = (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                val enabled = Notify.canNotify(this)
                statusTv.text = when {
                    enabled -> "当前状态：已开启 ✅"
                    granted -> "当前状态：系统通知被关闭"
                    else -> "当前状态：未授权 ❌"
                }
                statusTv.setTextColor(if (enabled) col(R.color.ok) else col(R.color.warn))
            }
            notifyStatusUpdater = refreshStatus
            refreshStatus()
            box.addView(statusTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            btnRow.addView(sheetButton("重新获取通知权限") { requestNotificationPermission() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) })
            btnRow.addView(sheetButton("测试通知", primary = false) { testNotify() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) })
            box.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            box.addView(sheetButton("打开系统通知设置", primary = false) { openNotificationSettings() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

            val lockSp = makeSpinner(listOf("关闭", "开启"), if (cfg.lock == 1) 1 else 0)
            rowLabel(box, "应用锁（指纹/设备密码）", lockSp)

            val themeOpts = listOf("跟随系统", "浅色", "深色")
            val themeVals = listOf("auto", "light", "dark")
            val themeSp = makeSpinner(themeOpts, themeVals.indexOf(cfg.theme).let { if (it < 0) 0 else it })
            rowLabel(box, "外观", themeSp)

            box.addView(text("桌面小组件：桌面长按 → 添加小组件 → 选「我的课表」，只显示当前周今天真实要上的课。", 10.5f, col(R.color.muted)).apply { setPadding(0, dp(12), 0, 0) })

            box.addView(sheetButton("🔄 检查更新（当前 v${BuildConfig.VERSION_NAME}）", primary = false) { checkUpdate(false) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(18), 0, 0) }
            actions.addView(sheetButton("取消", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
            actions.addView(sheetButton("保存") {
                cfg.cookie = cookieEt.text.toString().trim()
                cfg.interval = intervalVals[intervalSp.selectedItemPosition]
                cfg.notify = notifyVals[notifySp.selectedItemPosition]
                cfg.lock = lockSp.selectedItemPosition
                val oldTheme = cfg.theme
                cfg.theme = themeVals[themeSp.selectedItemPosition]
                Store.saveCfg(cfg)
                Logs.log(this, "INFO", "cfg", "设置已保存：刷新${cfg.interval}分/提醒${cfg.notify}分/锁${cfg.lock}/主题${cfg.theme}")
                if (oldTheme != cfg.theme) App.applyTheme(cfg.theme)
                dlg?.dismiss()
                notifyStatusUpdater = null
                restartTimers()
                syncNative()
                render()
                toast("设置已保存", "ok")
                if (cfg.cookie.isNotBlank()) refresh(false)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
            box.addView(actions)
        }
    }

    // ---------- 检查更新（GitHub Releases） ----------
    private fun checkUpdate(silent: Boolean) {
        if (updateChecking) {
            if (!silent) toast("正在检查更新…")
            return
        }
        updateChecking = true
        if (!silent) toast("正在检查更新…")
        io.execute {
            val info = Updater.fetchLatest()
            main.post {
                updateChecking = false
                if (isFinishing) return@post
                Store.lastUpdateCheck = System.currentTimeMillis()
                if (info == null) {
                    if (!silent) toast("检查更新失败，请检查网络后重试", "warn")
                    return@post
                }
                Logs.log(this, "INFO", "update", "检查更新：最新=v${info.version} 当前=v${BuildConfig.VERSION_NAME}")
                if (Updater.isNewer(info.version, BuildConfig.VERSION_NAME)) {
                    showUpdateDialog(info)
                } else if (!silent) {
                    toast("已是最新版本 v${BuildConfig.VERSION_NAME}", "ok")
                }
            }
        }
    }

    private fun showUpdateDialog(info: Updater.ReleaseInfo) {
        val notes = info.notes.trim().let { if (it.length > 700) it.take(700) + "…" else it }
        val sizeText = if (info.apkSize > 0) {
            val mb = info.apkSize / 1024.0 / 1024.0
            "（" + String.format(Locale.US, "%.1f", mb) + "MB）"
        } else ""
        val msg = buildString {
            append("当前版本：v").append(BuildConfig.VERSION_NAME).append("\n")
            append("最新版本：v").append(info.version)
            if (sizeText.isNotBlank()) append(sizeText)
            append("\n\n")
            if (notes.isNotBlank()) append(notes)
        }
        AlertDialog.Builder(this)
            .setTitle("发现新版本 v${info.version}")
            .setMessage(msg)
            .setPositiveButton("前往下载") { _, _ ->
                val url = info.apkUrl.ifBlank { info.pageUrl }
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    Logs.log(this, "INFO", "update", "打开下载：$url")
                } catch (_: Exception) {
                    toast("未找到可用的浏览器", "warn")
                }
            }
            .setNegativeButton("稍后", null)
            .show()
    }

    // ---------- 搜索 ----------
    private fun showSearch() {
        var dlg: Dialog? = null
        dlg = showSheet("搜索课程") { box ->
            val et = EditText(this).apply {
                hint = "按课程名 / 教师 / 教室搜索"
                textSize = 13f
                setTextColor(col(R.color.text))
                setHintTextColor(col(R.color.muted))
                setPadding(dp(10), dp(9), dp(10), dp(9))
                background = rounded(col(R.color.soft), dp(10), col(R.color.line), dp(1))
            }
            box.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
            val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            box.addView(results, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            et.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    results.removeAllViews()
                    val q = s?.toString()?.trim()?.lowercase() ?: ""
                    if (q.isEmpty()) {
                        results.addView(text("输入关键词开始搜索", 12f, col(R.color.muted)).apply { setPadding(0, dp(8), 0, 0) })
                        return@afterTextChanged
                    }
                    val hit = courses.filter { c ->
                        listOf(c.kcmc, c.xm, c.cdmc).any { it.lowercase().contains(q) }
                    }
                    if (hit.isEmpty()) {
                        results.addView(text("没有找到匹配的课程", 12f, col(R.color.muted)).apply { setPadding(0, dp(8), 0, 0) })
                    }
                    hit.forEach { c ->
                        val item = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(0, dp(9), 0, dp(9))
                            setOnClickListener { dlg?.dismiss(); showCourseDetail(c) }
                        }
                        item.addView(text(c.kcmc, 13.5f, col(R.color.primary), true))
                        item.addView(text("周${c.xqj} ${c.jcs}节 · ${c.xm} · ${c.cdmc} · ${c.zcd}", 10.5f, col(R.color.muted)).apply { setPadding(0, dp(3), 0, 0) })
                        results.addView(item)
                    }
                }
            })
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
    }

    // ---------- 运行日志 ----------
    private fun showLogs() {
        var dlg: Dialog? = null
        dlg = showSheet("运行日志") { box ->
            box.addView(text("记录刷新、通知、后台拉取等关键事件，最新在最上面。", 11f, col(R.color.muted)).apply { setPadding(0, dp(4), 0, dp(8)) })
            val tv = TextView(this).apply {
                textSize = 10f
                setTextColor(col(R.color.text))
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                val lines = Logs.read(this@MainActivity).reversed()
                text = if (lines.isEmpty()) "暂无日志" else lines.joinToString("\n")
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = rounded(col(R.color.soft), dp(10))
            }
            val sv = ScrollView(this)
            sv.addView(tv)
            box.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300)))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
            row.addView(sheetButton("清空", primary = false) { Logs.clear(this); dlg?.dismiss(); showLogs() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) })
            row.addView(sheetButton("导出", primary = false) {
                val content = Logs.read(this).joinToString("\n")
                exportDoc("运行日志.txt", content, "text/plain")
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4); rightMargin = dp(4) })
            row.addView(sheetButton("关闭") { dlg?.dismiss() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) })
            box.addView(row)
        }
    }

    // ---------- 教务消息 ----------
    private fun hasUnreadMsg(): Boolean {
        val last = Store.msgLastView
        return MessageCenter.parseCached().any { it.time > last }
    }

    private fun updateMsgBadge() {
        if (::toolButtons.isInitialized && toolButtons.size > 1) {
            toolButtons[1].text = if (hasUnreadMsg()) "⊞\n更多 •" else "⊞\n更多"
        }
    }

    private fun showMessages() {
        if (!hasAccount()) { toast("请先登录后查看教务消息", "warn"); return }
        var dlg: Dialog? = null
        dlg = showSheet("教务消息") { box ->
            val statusTv = text("每 10 分钟自动检查新消息，有新消息会通知", 11f, col(R.color.muted)).apply {
                setPadding(0, dp(6), 0, dp(8))
            }
            box.addView(statusTv)
            val sv = ScrollView(this)
            val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            sv.addView(listBox)
            box.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(350)))

            fun renderList(list: List<JwMessage>) {
                listBox.removeAllViews()
                if (list.isEmpty()) {
                    listBox.addView(text("暂无教务消息", 12.5f, col(R.color.muted)).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, dp(40), 0, dp(40))
                    })
                    return
                }
                list.forEach { m ->
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        background = rounded(col(R.color.soft), dp(12))
                        setOnClickListener {
                            io.execute { Api.markMessageRead(cfg.cookie, m.zjxx) }
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("教务消息")
                                .setMessage(m.content + "\n\n" + m.time)
                                .setPositiveButton("知道了", null)
                                .show()
                        }
                    }
                    card.addView(text(m.title, 12.5f, col(R.color.text), true).apply {
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    card.addView(text("${m.time} · 点击查看全文", 10f, col(R.color.muted)).apply {
                        setPadding(0, dp(4), 0, 0)
                    })
                    listBox.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(7)
                    })
                }
            }

            val cached = MessageCenter.parseCached()
            if (cached.isNotEmpty()) {
                renderList(cached)
                statusTv.text = "本地缓存 ${cached.size} 条 · 正在获取最新…"
            } else {
                listBox.addView(text("正在获取最新消息…", 12f, col(R.color.muted)).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(40), 0, dp(40))
                })
            }

            io.execute {
                try {
                    val list = Api.fetchMessages(cfg.cookie)
                    MessageCenter.saveAndFindNew(this, list, false)
                    main.post {
                        if (isFinishing) return@post
                        if (list.isNotEmpty()) Store.msgLastView = list.maxOf { it.time }
                        updateMsgBadge()
                        if (dlg?.isShowing == true) {
                            statusTv.text = "共 ${list.size} 条 · 每 ${MessageCenter.POLL_MINUTES} 分钟自动检查新消息"
                            renderList(list)
                        }
                    }
                } catch (e: Api.LoginExpiredException) {
                    main.post {
                        markLoginNeeded()
                        if (dlg?.isShowing == true) statusTv.text = "登录已失效，请重新登录"
                        toast("登录已失效，请重新登录", "warn")
                    }
                } catch (e: Exception) {
                    main.post {
                        if (dlg?.isShowing == true) statusTv.text = "获取失败（需校园网），显示本地缓存"
                    }
                }
            }
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
    }

    // ---------- 教务数据 ----------
    private fun parseList(json: String?): List<JSONObject> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val t = json.trim()
            if (t.startsWith("[")) {
                val arr = JSONArray(t)
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            } else {
                val o = JSONObject(t)
                val arr = o.optJSONArray("items") ?: o.optJSONArray("rows")
                if (arr != null) (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } else emptyList()
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun showData(type: String) {
        var dlg: Dialog? = null
        val title = when (type) { "score" -> "成绩查询"; "exam" -> "考试安排"; else -> "个人信息" }
        dlg = showSheet(title) { box ->
            if (type == "info") {
                val xs = xsxx()
                if (xs == null) {
                    box.addView(text("尚未登录，暂无个人信息", 12.5f, col(R.color.muted)).apply { setPadding(0, dp(12), 0, 0) })
                } else {
                    val rows = listOf(
                        "姓名" to xs.optString("XM"), "学号" to xs.optString("XH"), "班级" to xs.optString("BJMC"),
                        "专业" to xs.optString("ZYMC"), "年级" to xs.optString("NJDM_ID"), "辅导员" to xs.optString("JSXM"),
                        "学年" to xs.optString("XNMC"), "学期" to xs.optString("XQMMC")
                    )
                    rows.filter { it.second.isNotBlank() }.forEach { (k, v) ->
                        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(7), 0, dp(7)) }
                        row.addView(text(k, 12f, col(R.color.muted)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        row.addView(text(v, 12.5f, col(R.color.text), true))
                        box.addView(row)
                    }
                }
            } else if (type == "score") {
                val list = parseList(Store.scoreJson)
                if (list.isEmpty()) {
                    box.addView(text("暂无成绩数据\n登录后自动抓取；或到教务系统确认", 12.5f, col(R.color.muted)).apply { setPadding(0, dp(12), 0, 0) })
                } else {
                    var pts = 0.0; var credits = 0.0
                    list.forEach { o ->
                        val sc = o.optString("cj").ifBlank { o.optString("zcj") }.ifBlank { o.optString("score") }.toDoubleOrNull()
                        val xf = o.optString("xf").ifBlank { o.optString("credit") }.toDoubleOrNull() ?: 0.0
                        if (sc != null && sc >= 60 && xf > 0) { pts += (sc / 10 - 5) * xf; credits += xf }
                    }
                    if (credits > 0) {
                        box.addView(text("加权平均分 ${"%.2f".format(pts / credits)} · 共 ${credits.toInt()} 学分", 12f, col(R.color.primary), true).apply { setPadding(0, dp(8), 0, dp(8)) })
                    }
                    list.forEach { o ->
                        val name = o.optString("kcmc").ifBlank { o.optString("kc") }.ifBlank { "课程" }
                        val sc = o.optString("cj").ifBlank { o.optString("zcj") }.ifBlank { "—" }
                        val xf = o.optString("xf")
                        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(7), 0, dp(7)) }
                        row.addView(text(if (xf.isNotBlank()) "$name（${xf}学分）" else name, 12f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        val num = sc.toDoubleOrNull()
                        val c = when { num == null -> col(R.color.muted); num >= 90 -> col(R.color.ok); num < 60 -> col(R.color.err); else -> col(R.color.text) }
                        row.addView(text(sc, 12.5f, c, true))
                        box.addView(row)
                    }
                }
            } else {
                val list = parseList(Store.examJson)
                if (list.isEmpty()) {
                    box.addView(text("暂无考试安排\n登录后自动抓取", 12.5f, col(R.color.muted)).apply { setPadding(0, dp(12), 0, 0) })
                } else {
                    list.forEach { o ->
                        val name = o.optString("kcmc").ifBlank { o.optString("kc") }.ifBlank { "课程" }
                        val time = o.optString("kssj").ifBlank { o.optString("examTime") }.ifBlank { o.optString("ksrq") }.ifBlank { o.optString("sj") }
                        val place = o.optString("cdmc").ifBlank { o.optString("ksdd") }.ifBlank { o.optString("dd") }
                        val item = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
                        item.addView(text(name, 13f, bold = true))
                        item.addView(text("🕐 ${time.ifBlank { "时间待定" }} · 📍 ${place.ifBlank { "地点待定" }}", 10.5f, col(R.color.muted)).apply { setPadding(0, dp(3), 0, 0) })
                        box.addView(item)
                    }
                }
            }
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        }
    }

    // ---------- 工具 ----------
    private fun importCalendar() {
        if (checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
            showWeekPicker()
        } else {
            calendarPermLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
        }
    }

    /** 导入日历前选择：写入哪个系统日历 + 哪几周（支持一周一周导入/多选/全选） */
    private fun showWeekPicker() {
        if (courses.isEmpty() || zcList.isEmpty()) { toast("没有可导入的课程，请先登录并刷新课表", "warn"); return }
        val cals = try { CalendarExporter.writableCalendars(this) } catch (_: Exception) { emptyList() }
        var selectedCalId = cals.firstOrNull()?.id ?: -1L
        var dlg: Dialog? = null
        dlg = showSheet("导入系统日历 · 选择周次") { box ->
            box.addView(text("选择要写入的系统日历与周次（周次可多选）。重复导入同一周会先替换该周旧日程，不会影响你自己创建的日程。", 11f, col(R.color.muted)).apply {
                setPadding(0, dp(6), 0, dp(8))
            })
            if (cals.isNotEmpty()) {
                val calSp = Spinner(this).apply {
                    val names = cals.map { if (it.primary) "${it.name}（主日历）" else it.name }
                    adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, names).apply {
                        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                    }
                    onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                            selectedCalId = cals.getOrNull(position)?.id ?: -1L
                        }
                        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                    }
                }
                rowLabel(box, "写入到日历", calSp)
                calSp.setSelection(0)
            } else {
                box.addView(text("未检测到系统日历，将自动创建「我的课表」本地日历", 10.5f, col(R.color.warn)).apply {
                    setPadding(0, dp(4), 0, dp(2))
                })
            }
            box.addView(text("选择周次", 11.5f, col(R.color.muted), true).apply { setPadding(0, dp(8), 0, dp(4)) })
            val cbs = LinkedHashMap<Int, CheckBox>()
            val sv = ScrollView(this)
            val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            zcList.sortedBy { it.zs }.forEach { row ->
                val cnt = courses.count { weekMatch(it.zcd, row.zs) }
                val cb = CheckBox(this).apply {
                    text = "第 ${row.zs} 周 · ${weekRangeStr(zcList, row.zs)} · ${cnt} 门课"
                    textSize = 12.5f
                    setTextColor(col(R.color.text))
                    isChecked = row.zs == currentWeek
                    setPadding(dp(2), dp(5), dp(2), dp(5))
                }
                cbs[row.zs] = cb
                listBox.addView(cb)
            }
            sv.addView(listBox)
            box.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)))

            val quick = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
            quick.addView(sheetButton("全选", primary = false) { cbs.values.forEach { it.isChecked = true } }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) })
            quick.addView(sheetButton("仅本周", primary = false) { cbs.forEach { (w, cb) -> cb.isChecked = (w == currentWeek) } }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4); rightMargin = dp(4) })
            quick.addView(sheetButton("清空", primary = false) { cbs.values.forEach { it.isChecked = false } }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) })
            box.addView(quick)

            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
            actions.addView(sheetButton("取消", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
            actions.addView(sheetButton("导入所选周次") {
                val selected = cbs.filterValues { it.isChecked }.keys.toSet()
                if (selected.isEmpty()) { toast("请至少选择一周", "warn"); return@sheetButton }
                dlg?.dismiss()
                doImportCalendar(selected, selectedCalId)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
            box.addView(actions)
        }
    }

    private fun doImportCalendar(weeks: Set<Int>, calendarId: Long) {
        val zcSel = zcList.filter { it.zs in weeks }
        val events = Events.buildEvents(courses, zcSel, periods, xsxx()?.optString("XH") ?: "")
        if (events.isEmpty()) { toast("所选周次没有课程", "warn"); return }
        val ranges = zcSel.mapNotNull { row ->
            val a = row.startDate() ?: return@mapNotNull null
            val b = row.endDate() ?: return@mapNotNull null
            val s = Calendar.getInstance().apply {
                time = a; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val e = Calendar.getInstance().apply {
                time = b; set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            s to e
        }
        toast("正在导入第 ${weeks.sorted().joinToString("、")} 周…")
        io.execute {
            try {
                val out = CalendarExporter.import(this, events, ranges, calendarId)
                main.post {
                    if (isFinishing) return@post
                    if (out.count > 0) {
                        Logs.log(this, "INFO", "calendar", "导入第 ${weeks.sorted()} 周共 ${out.count} 条课程到「${out.calendarName}」")
                        toast("已导入 ${out.count} 条课程到「${out.calendarName}」（第 ${weeks.sorted().joinToString("、")} 周）", "ok")
                    } else {
                        Logs.log(this, "ERR", "calendar", "导入失败：${out.error ?: "未写入任何日程"}")
                        toast("导入失败：${out.error ?: "未写入任何日程，请检查系统日历是否可用"}", "err")
                    }
                }
            } catch (e: Exception) {
                main.post {
                    Logs.log(this, "ERR", "calendar", "导入异常：${e.message}")
                    toast("导入失败：${e.message}", "err")
                }
            }
        }
    }

    // ---------- 分享课表（一天 / 一周 → 微信 / QQ） ----------
    private fun dayDate(week: Int, dow: Int): Date? {
        val row = zcList.firstOrNull { it.zs == week } ?: return null
        val start = row.startDate() ?: return null
        return (Calendar.getInstance().apply {
            time = start
            add(Calendar.DAY_OF_MONTH, dow - 1)
        }).time
    }

    private fun coursesOfDay(week: Int, dow: Int): List<Course> =
        courses.filter { it.xqj == dow && weekMatch(it.zcd, week) }.sortedBy { jcStart(it) }

    private fun buildDayShareText(week: Int, dow: Int): String {
        val dowNames = listOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")
        val list = coursesOfDay(week, dow)
        val date = dayDate(week, dow)?.let { SimpleDateFormat("M月d日", Locale.getDefault()).format(it) } ?: ""
        return buildString {
            append("📅 我的课表 · 第").append(week).append("周 ").append(dowNames.getOrElse(dow) { "周$dow" })
            if (date.isNotBlank()) append("（").append(date).append("）")
            append("\n")
            if (list.isEmpty()) {
                append("今天没有课，好好休息～")
            } else {
                list.forEach { c ->
                    val (s, e) = jcRange(c.jcs)
                    val st = periods[s]?.first ?: ""
                    val et = periods[e]?.second ?: ""
                    append(s).append("-").append(e).append("节")
                    if (st.isNotBlank() && et.isNotBlank()) append(" ").append(st).append("-").append(et)
                    append(" ").append(c.kcmc)
                    if (c.cdmc.isNotBlank()) append(" @").append(c.cdmc)
                    if (c.xm.isNotBlank()) append("（").append(c.xm).append("）")
                    append("\n")
                }
                append("—— 共 ").append(list.size).append(" 门课")
            }
            append("\n来自「我的课表」")
        }
    }

    private fun buildWeekShareText(week: Int): String {
        val dowNames = listOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")
        val total = courses.count { weekMatch(it.zcd, week) }
        val range = weekRangeStr(zcList, week)
        return buildString {
            append("📅 我的课表 · 第").append(week).append("周")
            if (range.isNotBlank()) append("（").append(range).append("）")
            append("\n")
            if (total == 0) {
                append("本周没有课～")
            } else {
                for (d in 1..7) {
                    val list = coursesOfDay(week, d)
                    if (list.isEmpty()) continue
                    append("\n").append(dowNames[d])
                    dayDate(week, d)?.let {
                        append(" ").append(SimpleDateFormat("MM/dd", Locale.getDefault()).format(it))
                    }
                    append("\n")
                    list.forEach { c ->
                        val (s, e) = jcRange(c.jcs)
                        append("  ").append(s).append("-").append(e).append("节 ").append(c.kcmc)
                        if (c.cdmc.isNotBlank()) append(" @").append(c.cdmc)
                        append("\n")
                    }
                }
                append("—— 共 ").append(total).append(" 门课")
            }
            append("\n来自「我的课表」")
        }
    }

    private fun shareTextTo(text: String, pkg: String?) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            putExtra(Intent.EXTRA_SUBJECT, "我的课表")
        }
        if (pkg != null) {
            try {
                startActivity(Intent(send).setPackage(pkg))
                Logs.log(this, "INFO", "share", "分享到 $pkg")
                return
            } catch (_: Exception) {
                toast(if (pkg == "com.tencent.mm") "未安装微信，已打开系统分享" else "未安装 QQ，已打开系统分享", "warn")
            }
        }
        try {
            startActivity(Intent.createChooser(send, "分享课表到"))
            Logs.log(this, "INFO", "share", "系统分享面板")
        } catch (_: Exception) {
            toast("没有可用的分享应用", "warn")
        }
    }

    private fun showShareSheet() {
        if (fullObj == null || courses.isEmpty()) { toast("登录后才有课表可分享", "warn"); return }
        var dlg: Dialog? = null
        dlg = showSheet("分享课表") { box ->
            box.addView(text("选择分享「一天」或「一周」，生成文字后可直发微信 / QQ 好友。", 11f, col(R.color.muted)).apply {
                setPadding(0, dp(6), 0, dp(8))
            })

            var mode = "week"
            val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val dayBtn = text("分享一天", 12.5f, col(R.color.muted), true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(9), 0, dp(9))
            }
            val weekBtn = text("分享一周", 12.5f, col(R.color.muted), true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(9), 0, dp(9))
            }
            modeRow.addView(dayBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) })
            modeRow.addView(weekBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) })
            box.addView(modeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

            val weekMax = maxOf(zcList.size, currentWeek, 20)
            val weekSp = makeSpinner((1..weekMax).map { "第 $it 周" }, (currentWeek - 1).coerceIn(0, weekMax - 1))
            rowLabel(box, "选择周次", weekSp)

            val dayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
            val daySp = makeSpinner(dayNames, (dowOfToday() - 1).coerceIn(0, 6))
            rowLabel(box, "选择星期（仅「分享一天」生效）", daySp)

            val preview = TextView(this).apply {
                textSize = 11.5f
                setTextColor(col(R.color.text))
                setTextIsSelectable(true)
                setLineSpacing(0f, 1.12f)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = rounded(col(R.color.soft), dp(12))
            }
            val sv = ScrollView(this)
            sv.addView(preview)
            box.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(210)).apply { topMargin = dp(8) })

            fun currentText(): String {
                val w = weekSp.selectedItemPosition + 1
                return if (mode == "day") buildDayShareText(w, daySp.selectedItemPosition + 1) else buildWeekShareText(w)
            }

            fun refreshPreview() {
                val dayMode = mode == "day"
                dayBtn.setTextColor(if (dayMode) Color.WHITE else col(R.color.muted))
                dayBtn.background = if (dayMode) rounded(col(R.color.primary), dp(10)) else rounded(col(R.color.soft), dp(10))
                weekBtn.setTextColor(if (!dayMode) Color.WHITE else col(R.color.muted))
                weekBtn.background = if (!dayMode) rounded(col(R.color.primary), dp(10)) else rounded(col(R.color.soft), dp(10))
                daySp.visibility = if (dayMode) View.VISIBLE else View.GONE
                preview.text = currentText()
            }

            fun bindSpinner(sp: Spinner) {
                sp.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                        refreshPreview()
                    }
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                }
            }

            dayBtn.setOnClickListener { mode = "day"; refreshPreview() }
            weekBtn.setOnClickListener { mode = "week"; refreshPreview() }
            bindSpinner(weekSp)
            bindSpinner(daySp)
            refreshPreview()

            val targets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
            val wx = shareTargetButton("微信分享", Color.parseColor("#07C160")) { shareTextTo(currentText(), "com.tencent.mm") }
            val qq = shareTargetButton("QQ 分享", Color.parseColor("#12B7F5")) { shareTextTo(currentText(), "com.tencent.mobileqq") }
            targets.addView(wx, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
            targets.addView(qq, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
            box.addView(targets)
            box.addView(sheetButton("更多应用 / 复制到剪贴板", primary = false) {
                val txt = currentText()
                try {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("我的课表", txt))
                } catch (_: Exception) {}
                shareTextTo(txt, null)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
    }

    private fun shareTargetButton(label: String, color: Int, onClick: () -> Unit): TextView =
        text(label, 13.5f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = rounded(color, dp(11))
            setOnClickListener { onClick() }
        }

    private fun exportIcs() {
        val events = Events.buildEvents(courses, zcList, periods, xsxx()?.optString("XH") ?: "")
        if (events.isEmpty()) { toast("没有可导出的课程", "warn"); return }
        val pad = { n: Int -> String.format("%02d", n) }
        val cal = java.util.Calendar.getInstance()
        fun fmt(ms: Long): String {
            cal.timeInMillis = ms
            return "${cal.get(java.util.Calendar.YEAR)}${pad(cal.get(java.util.Calendar.MONTH) + 1)}${pad(cal.get(java.util.Calendar.DAY_OF_MONTH))}T" +
                    "${pad(cal.get(java.util.Calendar.HOUR_OF_DAY))}${pad(cal.get(java.util.Calendar.MINUTE))}00"
        }
        val sb = StringBuilder("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//MyKB//CN\r\n")
        events.forEach { ev ->
            sb.append("BEGIN:VEVENT\r\nDTSTART:").append(fmt(ev.startMs)).append("\r\nDTEND:").append(fmt(ev.endMs))
                .append("\r\nSUMMARY:").append(ev.title).append("\r\nLOCATION:").append(ev.location)
                .append("\r\nDESCRIPTION:").append(ev.notes).append("\r\nEND:VEVENT\r\n")
        }
        sb.append("END:VCALENDAR\r\n")
        exportDoc("我的课表.ics", sb.toString(), "text/calendar")
    }

    private fun backupData() {
        try {
            val root = JSONObject()
            root.put("cfg", JSONObject().apply {
                put("cookie", cfg.cookie); put("interval", cfg.interval); put("notify", cfg.notify)
                put("lock", cfg.lock); put("theme", cfg.theme); put("xnm", cfg.xnm); put("xqm", cfg.xqm)
            })
            root.put("full", Store.fullJson ?: JSONObject.NULL)
            root.put("zc", Store.zcJson ?: JSONObject.NULL)
            root.put("currentWeek", currentWeek)
            val p = JSONObject(); periods.forEach { (k, v) -> p.put(k.toString(), JSONArray().put(v.first).put(v.second)) }
            root.put("periods", p)
            root.put("ts", System.currentTimeMillis())
            exportDoc("课表备份.json", root.toString(), "application/json")
        } catch (e: Exception) { toast("备份失败：${e.message}", "err") }
    }

    private fun restoreData() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try { importLauncher.launch(intent) } catch (e: Exception) { toast("无法打开文件选择器", "warn") }
    }

    private fun restoreFromJson(txt: String) {
        try {
            val root = JSONObject(txt)
            val c = root.optJSONObject("cfg")
            if (c != null) {
                cfg.cookie = c.optString("cookie", cfg.cookie)
                cfg.interval = c.optInt("interval", cfg.interval)
                cfg.notify = c.optInt("notify", cfg.notify)
                cfg.lock = c.optInt("lock", cfg.lock)
                cfg.theme = c.optString("theme", cfg.theme)
                cfg.xnm = c.optString("xnm", cfg.xnm)
                cfg.xqm = c.optString("xqm", cfg.xqm)
                if (cfg.cookie.isNotBlank()) cfg.authed = true
            }
            if (!root.isNull("full")) Store.fullJson = root.optString("full")
            if (!root.isNull("zc")) Store.zcJson = root.optString("zc")
            val cw = root.optInt("currentWeek", currentWeek)
            cfg.currentWeek = cw
            Store.saveCfg(cfg)
            val p = root.optJSONObject("periods")
            if (p != null) {
                val keys = p.keys()
                while (keys.hasNext()) {
                    val k = keys.next(); val n = k.toIntOrNull() ?: continue
                    val arr = p.optJSONArray(k) ?: continue
                    val s = arr.optString(0); val e = arr.optString(1)
                    if (s.isNotEmpty() && e.isNotEmpty()) periods[n] = s to e
                }
                Store.savePeriods(periods)
            }
            loadLocal()
            viewWeek = currentWeek
            render()
            syncNative()
            Logs.log(this, "INFO", "restore", "备份恢复成功")
            toast("恢复成功", "ok")
        } catch (e: Exception) { toast("备份文件格式错误", "err") }
    }

    private fun checkNetwork() {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        if (need.isNotEmpty()) {
            toast("读取校园网 WiFi 名称需要定位/附近设备权限")
            wifiPermLauncher.launch(need.toTypedArray())
            return
        }
        doCheckNetwork()
    }

    /** 读取当前 WiFi 名称（校园网 WiFi 名称为 Shuiyuan） */
    private fun wifiSsid(): String {
        return try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val raw = wm.connectionInfo?.ssid ?: ""
            val s = raw.trim('"').trim()
            if (s.isEmpty() || s == "<unknown ssid>" || s == "0x") "" else s
        } catch (_: Exception) { "" }
    }

    private fun isCampusWifi(ssid: String): Boolean {
        val s = ssid.lowercase()
        return s == "shuiyuan" || s.startsWith("shuiyuan")
    }

    private fun doCheckNetwork() {
        if (cfg.cookie.isBlank()) { toast("请先登录", "warn"); return }
        val ssid = wifiSsid()
        val campus = isCampusWifi(ssid)
        val netText = when {
            ssid.isBlank() -> "当前 WiFi 未知（需开定位/授权）"
            campus -> "已连接校园网 Shuiyuan"
            else -> "当前 WiFi：$ssid（非校园网 Shuiyuan）"
        }
        Logs.log(this, "INFO", "net", "网络检测：WiFi=$ssid 校园网=$campus")
        io.execute {
            try {
                val t = Api.getText("/kbcx/xskbcxZccx_cxXskbcxIndex.html?gnmkdm=N2154", cfg.cookie)
                main.post {
                    if (Api.isLoginPage(t)) toast("$netText · 教务可达，但登录已失效", "warn")
                    else toast("$netText · 教务访问正常", "ok")
                }
            } catch (e: Exception) {
                main.post {
                    val extra = if (ssid.isNotBlank() && !campus) "（请连接 Shuiyuan 后重试）" else ""
                    toast("$netText · 教务不可达$extra", "warn")
                }
            }
        }
    }

    private fun exportDoc(name: String, content: String, mime: String) {
        pendingExport = name to content
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(Intent.EXTRA_TITLE, name)
        }
        try { exportLauncher.launch(i) } catch (e: Exception) { pendingExport = null; toast("无法打开文件选择器", "warn") }
    }

    // ---------- 应用锁 ----------
    private fun checkLock() {
        if (cfg.lock != 1) return
        if (unlocking) return
        if (System.currentTimeMillis() - Store.unlockedTs < 5 * 60_000L) return
        if (lockOverlay.visibility == View.VISIBLE) return
        lockOverlay.visibility = View.VISIBLE
        lockOverlay.alpha = 0f
        lockOverlay.animate().alpha(1f).setDuration(180).start()
        main.postDelayed({ if (lockOverlay.visibility == View.VISIBLE) doUnlock() }, 400)
    }

    private fun doUnlock() {
        if (unlocking) return
        unlocking = true
        try {
            val done = AtomicBoolean(false)
            val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (done.compareAndSet(false, true)) unlockOk()
                    }
                    override fun onAuthenticationFailed() {}
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (errorCode == BiometricPrompt.ERROR_USER_CANCELED || errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                            if (done.compareAndSet(false, true)) unlockOk()
                        } else {
                            unlocking = false
                            Logs.log(this@MainActivity, "WARN", "lock", "解锁失败: $errString")
                            toast("验证未通过，点击解锁重试", "err")
                        }
                    }
                })
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle("解锁我的课表")
                .setSubtitle("验证指纹或设备密码")
                .setNegativeButtonText("取消")
                .build()
            prompt.authenticate(info)
        } catch (e: Exception) {
            Logs.log(this, "ERR", "lock", "解锁异常: ${e.message}")
            unlockOk()
        }
    }

    private fun unlockOk() {
        unlocking = false
        Store.unlockedTs = System.currentTimeMillis()
        if (lockOverlay.visibility == View.VISIBLE) {
            lockOverlay.animate().alpha(0f).setDuration(160).withEndAction { lockOverlay.visibility = View.GONE }.start()
        }
    }

    // ---------- 提示 ----------
    private fun toast(msg: String, type: String = "") {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                // Android 11+ 自定义 Toast 视图被系统忽略，直接用系统 Toast
                android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            val tv = TextView(this).apply {
                text = msg
                textSize = 13f
                setTextColor(Color.WHITE)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = rounded(
                    when (type) {
                        "ok" -> col(R.color.ok)
                        "warn" -> col(R.color.warn)
                        "err" -> col(R.color.err)
                        else -> Color.parseColor("#2A3446")
                    }, dp(20)
                )
            }
            val t = android.widget.Toast(this)
            t.view = tv
            t.duration = android.widget.Toast.LENGTH_SHORT
            t.show()
        } catch (_: Exception) {
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
