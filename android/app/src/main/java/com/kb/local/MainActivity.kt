package com.kb.local

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Dialog
import android.content.ComponentName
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
import android.os.PowerManager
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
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
    private lateinit var refreshBar: android.widget.ProgressBar
    private lateinit var loginBtn: TextView
    private lateinit var nowBody: TextView
    private lateinit var nowClock: TextView
    private lateinit var weekNav: LinearLayout
    private lateinit var navWeek: TextView
    private lateinit var navRange: TextView
    private lateinit var todayBtn: TextView
    private lateinit var segButtons: List<TextView>
    private lateinit var toolButtons: List<TextView>
    private val toolIcons = ArrayList<ImageView>()
    private lateinit var lockOverlay: FrameLayout

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var refreshing = false
    private var unlocking = false
    private var updateChecking = false
    private var nativeLoginRunning = false
    private var repairLoading = false
    private var lastAutoRelogin = 0L
    private var lastSyncDay = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
    private var notifyStatusUpdater: (() -> Unit)? = null
    private var bgStatusUpdater: (() -> Unit)? = null
    private var lastCanNotify: Boolean? = null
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
        lastCanNotify = Notify.canNotify(this)
        if (granted) {
            if (cfg.notify <= 0) { cfg.notify = 10; cfg.endNotify = true; Store.saveCfg(cfg) }
            toast("通知权限已开启", "ok")
            main.postDelayed({ if (!isFinishing) promptExactAlarmIfNeeded() }, 400)
        } else {
            Logs.log(this, "WARN", "perm", "通知权限被拒绝")
            toast("未开启通知，可在设置中重新获取", "warn")
        }
        notifyStatusUpdater?.invoke()
        syncNative()
    }

    private var calendarPermForReminder = false
    private val calendarPermLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.isNotEmpty() && res.values.all { it }) {
            if (calendarPermForReminder) {
                // 为「系统日历可靠提醒」授权：直接补写提醒，不弹手动导入周次弹层
                syncNative()
                toast("日历权限已授予，系统日历提醒已写入", "ok")
            } else {
                showWeekPicker()
            }
        } else {
            toast("需要日历权限才能${if (calendarPermForReminder) "开启系统日历提醒" else "导入"}", "err")
        }
        calendarPermForReminder = false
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
        applySystemBars()
        restartTimers()
        render()
        syncNative()
        lastCanNotify = Notify.canNotify(this)

        // 新用户引导不放在启动时弹窗（alerts.md），而是内联在空状态页里由用户主动选择。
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
        val can = Notify.canNotify(this)
        if (lastCanNotify == false && can) {
            // 用户去系统设置里打开了通知权限，回来后立即重排提醒与后台任务
            Logs.log(this, "INFO", "perm", "检测到通知权限已在系统设置中开启，重新调度提醒")
            syncNative()
        }
        lastCanNotify = can
        notifyStatusUpdater?.invoke()
        bgStatusUpdater?.invoke()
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

        // 顶部：标题 + 学期/周次，尽量减少首屏垂直占用（layout.md › Visual hierarchy）
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(12), dp(4))
        }
        val hrow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tcol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tcol.addView(text("我的课表", Type.TITLE, bold = true))
        headerUpdate = text("本地课表 · 离线可用", Type.CAPTION, col(R.color.muted)).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        tcol.addView(headerUpdate, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
        hrow.addView(tcol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val searchBtn = FrameLayout(this).apply {
            background = rippleBg(Color.TRANSPARENT, dp(24), if (isNight()) 0x33FFFFFF else 0x1F000000)
            contentDescription = "搜索课程"
            setOnClickListener { showSearch() }
        }
        searchBtn.addView(iconView(R.drawable.ic_search, col(R.color.text)), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        hrow.addView(searchBtn, LinearLayout.LayoutParams(dp(48), dp(48)))

        val termCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            setPadding(0, 0, dp(8), 0)
        }
        headerTerm = text("尚未登录", Type.CAPTION, col(R.color.muted)).apply {
            gravity = Gravity.END
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dp(140)
        }
        headerWeek = text("第 — 周", Type.CAPTION, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = rounded(col(R.color.primary), dp(11))
        }
        termCol.addView(headerTerm)
        termCol.addView(headerWeek, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        hrow.addView(termCol)
        header.addView(hrow)

        loginBtn = text("登录 / 设置", Type.SUBHEAD, col(R.color.accent), true).apply {
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = rippleBg(col(R.color.soft), dp(12))
            touchTarget(48)
            gravity = Gravity.CENTER
            // 主页登录入口统一进设置，集中展示教务登录、门禁码等多种账号（design-principles › Hierarchy）
            setOnClickListener { showSettings() }
        }
        header.addView(loginBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        column.addView(header)

        // 刷新进度：固定在顶部同一位置（progress-indicators.md），只在刷新时显示
        refreshBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
        }
        column.addView(refreshBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)).apply {
            topMargin = dp(2)
        })

        // 现在 / 接下来（首屏最重要的一张卡）
        val nowCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(14))
            background = rounded(col(R.color.card), dp(18), col(R.color.line), dp(1))
        }
        val nowHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        nowHead.addView(text("现在 / 接下来", Type.CAPTION, col(R.color.muted), true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        nowClock = text("--:--", Type.CAPTION, col(R.color.muted))
        nowHead.addView(nowClock)
        nowCard.addView(nowHead)
        nowBody = text("登录后显示今日课程", Type.BODY, col(R.color.text)).apply {
            setPadding(0, dp(8), 0, 0)
            setLineSpacing(dp(4).toFloat(), 1.15f)
        }
        nowCard.addView(nowBody)
        column.addView(nowCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(16), dp(8), dp(16), dp(8))
        })

        // 分段控件：本周 / 全学期 / 周历
        val segWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(2), dp(16), dp(2))
        }
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = rounded(col(R.color.soft), dp(12))
        }
        val defs = listOf("本周" to "week", "全学期" to "term", "周历" to "calendar")
        segButtons = defs.map { (label, v) ->
            val b = text(label, Type.SUBHEAD, col(R.color.muted), true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(11), 0, dp(11))
                setOnClickListener { switchMode(v) }
            }
            seg.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            b
        }
        segWrap.addView(seg, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(segWrap)

        // 周切换
        weekNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(12), dp(2))
        }
        val prev = FrameLayout(this).apply {
            background = rippleBg(Color.TRANSPARENT, dp(24), if (isNight()) 0x33FFFFFF else 0x1F000000)
            contentDescription = "上一周"
            setOnClickListener { changeWeek(-1) }
        }
        prev.addView(iconView(R.drawable.ic_chevron_left, col(R.color.text)), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        weekNav.addView(prev, LinearLayout.LayoutParams(dp(48), dp(48)))
        val center = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        navWeek = text("第 1 周", Type.BODY, bold = true).apply { gravity = Gravity.CENTER }
        navRange = text("", Type.CAPTION, col(R.color.muted)).apply { gravity = Gravity.CENTER }
        center.addView(navWeek); center.addView(navRange)
        weekNav.addView(center, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val next = FrameLayout(this).apply {
            background = rippleBg(Color.TRANSPARENT, dp(24), if (isNight()) 0x33FFFFFF else 0x1F000000)
            contentDescription = "下一周"
            setOnClickListener { changeWeek(1) }
        }
        next.addView(iconView(R.drawable.ic_chevron_right, col(R.color.text)), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        weekNav.addView(next, LinearLayout.LayoutParams(dp(48), dp(48)))
        todayBtn = text("回到本周", Type.CAPTION, col(R.color.accent), true).apply {
            setPadding(dp(12), dp(8), dp(12), dp(8))
            gravity = Gravity.CENTER
            background = rippleBg(col(R.color.soft), dp(10))
            touchTarget(48)
            setOnClickListener { viewWeek = currentWeek; render() }
        }
        weekNav.addView(todayBtn)
        column.addView(weekNav)

        // 内容区
        content = FrameLayout(this)
        column.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 底部导航：单色图标 + 文字，触控区 ≥ 48dp
        column.addView(View(this).apply { setBackgroundColor(col(R.color.line)) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(col(R.color.card))
            setPadding(dp(8), dp(4), dp(8), dp(6))
        }
        val toolDefs = listOf(
            Triple(R.drawable.ic_calendar, "课表", "week"),
            Triple(R.drawable.ic_grid, "功能", "more"),
            Triple(R.drawable.ic_person, "我的", "me"),
            Triple(R.drawable.ic_settings, "设置", "settings")
        )
        toolButtons = toolDefs.mapIndexed { _, def ->
            val (iconRes, label, key) = def
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                touchTarget(56)
                setPadding(0, dp(6), 0, dp(4))
                background = rippleBg(Color.TRANSPARENT, dp(14), if (isNight()) 0x33FFFFFF else 0x1F000000)
                contentDescription = label
                setOnClickListener {
                    when (key) {
                        "week" -> switchMode("week")
                        "more" -> showMore()
                        "me" -> showMe()
                        "settings" -> showSettings()
                    }
                }
            }
            val iv = iconView(iconRes, col(R.color.muted), 24)
            item.addView(iv)
            val tv = text(label, Type.CAPTION, col(R.color.muted), true).apply { gravity = Gravity.CENTER }
            item.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
            toolbar.addView(item, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            toolIcons.add(iv)
            tv
        }
        column.addView(toolbar)

        // 锁屏遮罩
        lockOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = true
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(col(R.color.primary), col(R.color.primary_dark)))
        }
        val lockBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        lockBox.addView(iconView(R.drawable.ic_lock, Color.WHITE, 48).apply { setPadding(0, 0, 0, dp(8)) })
        lockBox.addView(text("应用已锁定", Type.TITLE, Color.WHITE, true).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
        val lockSub = text("请使用指纹或设备密码解锁", Type.SUBHEAD, Color.argb(230, 255, 255, 255)).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        }
        lockBox.addView(lockSub)
        val unlockBtn = text("点击解锁", Type.BODY, col(R.color.accent), true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(30), dp(12), dp(30), dp(12))
            touchTarget(48)
            background = rippleBg(Color.WHITE, dp(14), 0x33111111)
            setOnClickListener { doUnlock() }
        }
        lockBox.addView(unlockBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
        lockOverlay.addView(lockBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(lockOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        setContentView(root)
        applySystemBars()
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

        when {
            hasAccount() -> loginBtn.visibility = View.GONE
            cfg.authed -> {
                loginBtn.visibility = View.VISIBLE
                loginBtn.text = "登录已失效 · 点此设置"
                loginBtn.setTextColor(col(R.color.warn))
            }
            else -> {
                loginBtn.visibility = View.VISIBLE
                loginBtn.text = "登录 / 设置"
                loginBtn.setTextColor(col(R.color.accent))
            }
        }
        loginBtn.background = rippleBg(col(R.color.soft), dp(12))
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
        if (::navWeek.isInitialized) {
            navWeek.text = "第 $viewWeek 周"
            val range = weekRangeStr(zcList, viewWeek)
            navRange.text = listOfNotNull(
                range.takeIf { it.isNotBlank() },
                if (viewWeek == currentWeek) "本周" else null
            ).joinToString(" · ")
        }
        if (::todayBtn.isInitialized) todayBtn.visibility = if (viewWeek == currentWeek) View.GONE else View.VISIBLE
        segButtons.forEachIndexed { idx, b ->
            val active = listOf("week", "term", "calendar")[idx] == viewMode
            b.setTextColor(if (active) col(R.color.accent) else col(R.color.muted))
            b.background = if (active) rounded(col(R.color.card), dp(10)) else null
        }
        toolButtons.forEachIndexed { idx, b ->
            val active = idx == 0
            b.setTextColor(if (active) col(R.color.accent) else col(R.color.muted))
            if (idx < toolIcons.size) toolIcons[idx].imageTintList = android.content.res.ColorStateList.valueOf(if (active) col(R.color.accent) else col(R.color.muted))
        }
        if (toolButtons.size > 1) {
            toolButtons[1].text = if (hasUnreadMsg()) "功能 •" else "功能"
        }
        weekNav.visibility = if (viewMode == "week" && fullObj != null) View.VISIBLE else View.GONE

        content.removeAllViews()
        when {
            fullObj == null -> renderEmpty()
            viewMode == "week" -> renderWeek()
            viewMode == "term" -> renderTerm()
            else -> renderCalendar()
        }
        // 内容切换只做轻微淡入（motion.md › Best practices：克制、可取消）
        content.alpha = 0f
        content.animate().alpha(1f).setDuration(160).start()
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
        box.addView(lottie, LinearLayout.LayoutParams(dp(120), dp(120)))
        box.addView(text("还没有课表", Type.HEADLINE, col(R.color.text), true).apply { gravity = Gravity.CENTER })
        box.addView(text("登录校园账号后自动获取课表，数据只保存在本机", Type.SUBHEAD, col(R.color.muted)).apply {
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(8), dp(28), dp(18))
        })
        val btn = text("登录 / 设置账号", Type.BODY, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(12), dp(28), dp(12))
            touchTarget(48)
            background = rippleBg(col(R.color.primary), dp(14), 0x33FFFFFF)
            setOnClickListener { showSettings() }
        }
        box.addView(btn)
        // 通知引导内联在空状态里（alerts.md：不在启动时弹 alert；design-principles › Agency）
        if (!cfg.onboarded) {
            val tip = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = rounded(col(R.color.card), dp(14), col(R.color.line), dp(1))
            }
            tip.addView(text("课前提醒", Type.SUBHEAD, col(R.color.text), true))
            tip.addView(text("开启后可在上课前收到提醒，随时能在设置里关闭。", Type.CAPTION, col(R.color.muted)).apply {
                setPadding(0, dp(4), 0, dp(10))
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(sheetButton("开启提醒") {
                cfg.onboarded = true
                if (cfg.notify <= 0) cfg.notify = 10
                cfg.endNotify = true
                Store.saveCfg(cfg)
                Logs.log(this, "INFO", "notify", "新用户在空状态页选择开启通知")
                requestNotificationPermission()
                syncNative()
                render()
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
            row.addView(sheetButton("暂不", primary = false) {
                cfg.onboarded = true
                cfg.notify = 0
                cfg.endNotify = false
                Store.saveCfg(cfg)
                Logs.log(this, "INFO", "notify", "新用户在空状态页选择暂不开启通知")
                syncNative()
                render()
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
            tip.addView(row)
            box.addView(tip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })
        }
        content.addView(box)
    }

    private fun renderWeek() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(12))
        }
        val grid = TimetableGridView(this).apply {
            week = viewWeek
            courses = this@MainActivity.courses
            periods = this@MainActivity.periods
            todayIdx = if (viewWeek == currentWeek) dowOfToday() else -1
            mondayDay = dateOfWeekDay(viewWeek, zcList)
            dayDates = weekDayDates(viewWeek, zcList)
            onCourseClick = { showCourseDetail(it) }
            background = rounded(col(R.color.card), dp(18), col(R.color.line), dp(1))
            clipToOutline = true
        }
        box.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val cnt = courses.count { weekMatch(it.zcd, viewWeek) }
        if (cnt == 0) {
            box.addView(text("第 $viewWeek 周没有课，点上方箭头切换其它周", Type.SUBHEAD, col(R.color.muted)).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
        }
        box.addView(text("点课程卡片查看详情 · 第 $viewWeek 周共 $cnt 门课", Type.CAPTION, col(R.color.muted)).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        })
        scroll.addView(box)
        content.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun renderTerm() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
        }
        if (courses.isEmpty()) {
            box.addView(text("全学期暂无课程", Type.BODY, col(R.color.muted)).apply { gravity = Gravity.CENTER; setPadding(0, dp(30), 0, 0) })
        }
        val dowNames = listOf("", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")
        courses.groupBy { it.xqj }.toSortedMap().forEach { (day, list) ->
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(TextView(this).apply { setBackgroundColor(col(R.color.accent)); layoutParams = LinearLayout.LayoutParams(dp(4), dp(14)) })
            head.addView(text("  ${dowNames.getOrElse(day) { "星期$day" }}  ·  ${list.size} 节", Type.SUBHEAD, col(R.color.muted), true))
            box.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14); bottomMargin = dp(8) })
            list.sortedBy { jcStart(it) }.forEach { c ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    background = rippleBgStroke(col(R.color.card), dp(14), col(R.color.line), dp(1))
                    setOnClickListener { showCourseDetail(c) }
                }
                val pcol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                val (s, _) = jcRange(c.jcs)
                pcol.addView(text(c.jcs, Type.SUBHEAD, col(R.color.accent), true).apply { gravity = Gravity.CENTER })
                pcol.addView(text(periods[s]?.first ?: "", Type.MICRO, col(R.color.muted)).apply { gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) })
                card.addView(pcol, LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
                val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
                info.addView(text(c.kcmc, Type.BODY, bold = true))
                val meta = listOfNotNull(
                    c.xm.takeIf { it.isNotBlank() },
                    c.cdmc.takeIf { it.isNotBlank() }
                ).joinToString("  ·  ")
                if (meta.isNotBlank()) info.addView(text(meta, Type.CAPTION, col(R.color.muted)).apply { setPadding(0, dp(4), 0, 0) })
                info.addView(text(c.zcd, Type.MICRO, col(R.color.muted)).apply { setPadding(0, dp(3), 0, 0) })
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
            setPadding(dp(16), dp(8), dp(16), dp(18))
        }
        box.addView(text("学期教学周 · 共 ${zcList.size} 周", Type.SUBHEAD, col(R.color.muted), true).apply { setPadding(0, 0, 0, dp(10)) })
        val grid = GridLayout(this).apply { columnCount = 4 }
        zcList.forEach { row ->
            val isCur = row.zs == currentWeek
            val isView = row.zs == viewWeek
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(12), dp(6), dp(12))
                minimumHeight = dp(76)
                background = rippleBgStroke(
                    if (isCur) col(R.color.primary) else if (isView) col(R.color.soft) else col(R.color.card),
                    dp(14),
                    if (isCur) col(R.color.primary) else col(R.color.line),
                    dp(1)
                )
                setOnClickListener { viewWeek = row.zs; viewMode = "week"; render() }
            }
            cell.addView(text("${row.zs}周", 14f, if (isCur) Color.WHITE else col(R.color.text), true).apply { gravity = Gravity.CENTER })
            val d = try { row.rq.split("/")[0].takeLast(5).replace('-', '/') } catch (_: Exception) { "" }
            cell.addView(text(d, Type.MICRO, if (isCur) Color.WHITE else col(R.color.muted)).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
            val cnt = courses.count { weekMatch(it.zcd, row.zs) }
            if (cnt > 0) cell.addView(text("$cnt 门", Type.MICRO, if (isCur) Color.WHITE else col(R.color.muted)).apply { gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) })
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
        val dowName = dowNames.getOrElse(c.xqj) { "星期${c.xqj}" }
        val t1 = periods[s]?.first ?: ""
        val t2 = periods[e]?.second ?: ""
        val b = buildingOfRoom(c.cdmc)
        // 信息展示用 sheet，不用 alert 打断（alerts.md › Avoid using an alert merely to provide information）
        var dlg: Dialog? = null
        dlg = showSheet(c.kcmc.ifBlank { "课程详情" }) { box ->
            settingsCard(box) { card ->
                card.addView(infoRow("时间", "$dowName ${s}-${e}节${if (t1.isNotBlank() && t2.isNotBlank()) "（$t1-$t2）" else ""}"))
                divider(card)
                if (c.xm.isNotBlank()) { card.addView(infoRow("教师", c.xm)); divider(card) }
                if (c.cdmc.isNotBlank()) { card.addView(infoRow("教室", c.cdmc)); divider(card) }
                if (b != null) { card.addView(infoRow("教学楼", b.name)); divider(card) }
                card.addView(infoRow("周次", c.zcd))
                if (c.xf.isNotBlank()) { divider(card); card.addView(infoRow("学分", c.xf)) }
                if (c.khfsmc.isNotBlank()) { divider(card); card.addView(infoRow("考核", c.khfsmc)) }
            }
            if (b != null) {
                box.addView(sheetButton("在地图中查看${b.name}", primary = false) {
                    dlg?.dismiss(); openBuildingOnMap(b)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
            }
            box.addView(sheetButton("关闭") { dlg?.dismiss() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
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
            box.addView(text("点击教学楼可在地图中查看或导航（坐标：高德 GCJ-02）", Type.CAPTION, col(R.color.muted)).apply {
                setPadding(dp(2), dp(10), 0, dp(10))
            })
            CAMPUS_BUILDINGS.forEach { b ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    touchTarget(56)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    background = rippleBgStroke(col(R.color.card), dp(14), col(R.color.line), dp(1))
                    setOnClickListener { dlg?.dismiss(); openBuildingOnMap(b) }
                }
                val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                info.addView(text(b.name, Type.BODY, col(R.color.text), true))
                info.addView(text("${b.lng}, ${b.lat}", Type.MICRO, col(R.color.muted)).apply { setPadding(0, dp(3), 0, 0) })
                card.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(text("查看位置", Type.SUBHEAD, col(R.color.accent), true))
                box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                })
            }
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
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
        refreshBar.visibility = View.VISIBLE
        headerUpdate.text = "正在刷新课表…"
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
                    refreshBar.visibility = View.GONE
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
                val nowTs = System.currentTimeMillis()
                if (AutoLogin.hasCreds() && nowTs - lastAutoRelogin > 60_000L) {
                    lastAutoRelogin = nowTs
                    Logs.log(this, "WARN", "refresh", "登录已失效，尝试本机账号自动重登")
                    if (AutoLogin.tryRelogin(this, cookie, "刷新课表")) {
                        main.post {
                            refreshing = false
                            // 自动续期后立刻递归刷新，进度条保持显示，避免闪烁
                            cfg = Store.loadCfg()
                            if (!silent) toast("登录已自动续期，正在重新刷新…", "ok")
                            refresh(silent)
                        }
                        return@execute
                    }
                }
                main.post {
                    refreshing = false
                    refreshBar.visibility = View.GONE
                    Logs.log(this, "WARN", "refresh", "登录已失效")
                    markLoginNeeded()
                    if (!silent) toast("登录已失效，请重新登录（可在设置中保存账号密码自动续期）", "err")
                }
            } catch (e: Exception) {
                main.post {
                    refreshing = false
                    refreshBar.visibility = View.GONE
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

            // 课前 / 下课提醒只依赖本地课表（离线/登录失效也应正常提醒），不再受 hasAccount() 限制
            val notifyMin = if (cfg.notify > 0) cfg.notify else 0
            val endNotify = cfg.endNotify
            val events = Events.buildEvents(courses, zcList, periods, xsxx()?.optString("XH") ?: "")
            val reminders = Events.buildReminders(events, notifyMin, endNotify)
            AlarmScheduler.scheduleReminders(this, reminders, notifyMin > 0 || endNotify)
            AlarmScheduler.scheduleBackground(this, if (hasAccount()) cfg.interval else 0)
            AlarmScheduler.scheduleMessageCheck(this, hasAccount())
            var beforeCount = 0
            var afterCount = 0
            for (i in 0 until reminders.length()) {
                val o = reminders.optJSONObject(i) ?: continue
                if (o.optString("kind") == "after") afterCount++ else beforeCount++
            }
            Logs.log(this, "INFO", "notify",
                "调度提醒 ${reminders.length()} 条（课前 $beforeCount 条/提前 $notifyMin 分钟，下课 $afterCount 条/开关=$endNotify，课程=${courses.size} 门，有账号=${hasAccount()}）")

            // 系统日历可靠提醒：由系统日历 App 到点触发，穿透 vivo 等 ROM 对后台进程的冻结。
            // 用独立日历 + 独立标记，不干扰用户手动导入的课表；放后台线程执行。
            if (cfg.calendarReminder && events.isNotEmpty()) {
                val remindMin = if (notifyMin > 0) notifyMin else 0
                val calEvents = events
                io.execute {
                    val result = CalendarExporter.syncReminderEvents(this@MainActivity, calEvents, remindMin)
                    Logs.log(this@MainActivity, "INFO", "calendar",
                        "系统日历提醒同步：${result.count} 条${result.error?.let { "（$it）" } ?: ""}")
                }
            } else if (!cfg.calendarReminder) {
                // 关闭时清理此前写入的可靠提醒事件，避免残留继续提醒
                io.execute {
                    try {
                        val cr = contentResolver
                        cr.delete(android.provider.CalendarContract.Events.CONTENT_URI,
                            android.provider.CalendarContract.Events.DESCRIPTION + " LIKE ?", arrayOf("%MYKBR_%"))
                    } catch (_: Exception) {}
                }
            }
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
            val today = Calendar.getInstance().get(Calendar.DAY_OF_YEAR)
            if (today != lastSyncDay) {
                lastSyncDay = today
                Logs.log(this@MainActivity, "INFO", "alarm", "检测到日期变化，重新生成提醒与闹钟")
                syncNative()
            }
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
    /** 已保存账号密码时优先本机原生 HTTP 登录；否则/失败时回退内置登录页 */
    private fun doLogin() {
        if (!AutoLogin.hasCreds()) { openLoginWeb(); return }
        if (nativeLoginRunning) { toast("正在登录，请稍候…"); return }
        nativeLoginRunning = true
        toast("正在使用本机账号自动登录…")
        Logs.log(this, "INFO", "login", "尝试本机账号登录（${AutoLogin.maskUser(Store.loginUser)}）")
        io.execute {
            val user = Store.loginUser
            val pass = Store.loginPass
            val res = if (user.isNotBlank() && pass.isNotBlank()) SsoLogin.login(user, pass)
            else SsoLogin.Result.Fail("未保存账号密码")
            main.post {
                nativeLoginRunning = false
                if (isFinishing) return@post
                when (res) {
                    is SsoLogin.Result.Success -> {
                        cfg.cookie = res.cookie
                        cfg.authed = true
                        cfg.loggedIn = true
                        Store.saveCfg(cfg)
                        Logs.log(this, "INFO", "login", "本机账号登录成功，CK 长度=${res.cookie.length}")
                        toast("登录成功，正在刷新课表…", "ok")
                        refresh(false)
                    }
                    is SsoLogin.Result.NeedCaptcha -> {
                        Logs.log(this, "WARN", "login", "本机账号登录需要验证码：${res.message}")
                        toast("需要输入验证码，已打开登录页", "warn")
                        openLoginWeb()
                    }
                    is SsoLogin.Result.Fail -> {
                        Logs.log(this, "WARN", "login", "本机账号登录失败：${res.message}")
                        val m = res.message
                        val canWeb = m.contains("密码") || m.contains("账号") || m.contains("验证码") || m.contains("校验码") || m.contains("解析")
                        toast("自动登录失败：$m" + if (canWeb) "，已打开登录页" else "", "err")
                        if (canWeb) openLoginWeb()
                    }
                }
            }
        }
    }

    private fun openLoginWeb() {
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

    /** 智校乐账号登录 + 门禁 / 消费二维码 */
    private fun openZxl() {
        try {
            startActivity(Intent(this, ZxlActivity::class.java))
            Logs.log(this, "INFO", "zxl", "打开智校乐门禁二维码")
        } catch (e: Exception) {
            toast("打开门禁二维码失败：${e.message}", "err")
        }
    }

    /** 微哨登录（与教务同一账号密码）并打开故障报修页面 */
    private fun openRepair() {
        if (!AutoLogin.hasCreds()) {
            toast("请先在设置中保存学工号和密码（与教务相同）", "warn")
            return
        }
        if (repairLoading) { toast("正在登录微哨，请稍候…"); return }
        repairLoading = true
        val user = Store.loginUser
        val pass = Store.loginPass
        toast("正在登录微哨…")
        Logs.log(this, "INFO", "weishao", "开始登录微哨（${AutoLogin.maskUser(user)}）")
        io.execute {
            val res = Weishao.login(user, pass)
            main.post {
                repairLoading = false
                if (isFinishing) return@post
                when (res) {
                    is Weishao.Result.Success -> {
                        Logs.log(this, "INFO", "weishao", "微哨登录成功，打开故障报修")
                        try {
                            startActivity(Intent(this, RelaxActivity::class.java).putExtra("sid", res.sid))
                        } catch (e: Exception) {
                            toast("打开故障报修失败：${e.message}", "err")
                        }
                    }
                    is Weishao.Result.NeedCaptcha -> {
                        Logs.log(this, "WARN", "weishao", "微哨需要验证码：${res.message}")
                        toast("微哨需要验证码，已打开网页登录", "warn")
                        startActivity(Intent(this, RelaxActivity::class.java).putExtra("manual", true))
                    }
                    is Weishao.Result.Fail -> {
                        Logs.log(this, "WARN", "weishao", "微哨登录失败：${res.message}")
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("微哨登录失败")
                            .setMessage(res.message + "\n\n可以改用网页方式手动登录微哨后继续打开故障报修。")
                            .setPositiveButton("网页登录") { _, _ ->
                                startActivity(Intent(this@MainActivity, RelaxActivity::class.java).putExtra("manual", true))
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                }
            }
        }
    }

    // ---------- 通知 ----------
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                if (Notify.canNotify(this)) {
                    // 权限已开但提醒可能被关着（例如首启选了「暂不」），点此按钮一并恢复
                    if (cfg.notify <= 0) {
                        cfg.notify = 10; cfg.endNotify = true; Store.saveCfg(cfg)
                        restartTimers(); syncNative()
                        Logs.log(this, "INFO", "notify", "重新获取通知权限：已恢复上课提醒（提前 10 分钟）与下课提醒")
                    }
                    toast("通知权限已开启", "ok")
                } else openNotificationSettings()
            } else {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            if (Notify.canNotify(this)) {
                if (cfg.notify <= 0) {
                    cfg.notify = 10; cfg.endNotify = true; Store.saveCfg(cfg)
                    restartTimers(); syncNative()
                    Logs.log(this, "INFO", "notify", "重新获取通知权限：已恢复上课提醒（提前 10 分钟）与下课提醒")
                }
                toast("通知权限已开启", "ok")
            } else openNotificationSettings()
        }
    }

    /** 精确闹钟未授权时提示一次（Android 12+ 新安装默认关闭，会导致后台提醒延迟） */
    private fun promptExactAlarmIfNeeded() {
        if (exactAlarmAllowed()) return
        AlertDialog.Builder(this)
            .setTitle("允许精确闹钟，课前提醒才准时")
            .setMessage("系统默认关闭了本应用的「闹钟和提醒」权限，锁屏或后台时提醒可能延迟。请在接下来的系统页面中允许「闹钟和提醒」。")
            .setPositiveButton("去允许") { _, _ -> openExactAlarmSettings() }
            .setNegativeButton("稍后", null)
            .show()
    }

    private fun openNotificationSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        } catch (e: Exception) {
            try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            catch (_: Exception) { toast("无法打开系统设置", "warn") }
        }
    }

    private fun exactAlarmAllowed(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return try {
            val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am?.canScheduleExactAlarms() ?: true
        } catch (_: Exception) { false }
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) { toast("当前系统无需单独开启精确闹钟", "ok"); return }
        if (exactAlarmAllowed()) { toast("精确闹钟已允许", "ok"); return }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            catch (_: Exception) { toast("无法打开系统设置", "warn") }
        }
    }

    private fun batteryOptimizationIgnored(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(packageName) ?: false
        } catch (_: Exception) { false }
    }

    private fun requestIgnoreBatteryOptimization() {
        if (batteryOptimizationIgnored()) { toast("已忽略电池优化，后台不受限制", "ok"); return }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } else {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            catch (_: Exception) {
                try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
                catch (_: Exception) { toast("无法打开系统设置", "warn") }
            }
        }
    }

    private fun testNotify() {
        val (ok, reason) = Notify.test(this)
        if (!ok) {
            Logs.log(this, "WARN", "notify", "测试通知失败：$reason")
            toast("通知不可用：$reason", "err")
            return
        }
        Logs.log(this, "INFO", "notify", "已按真实课表发送测试通知$reason")
        toast(if (reason.isBlank()) "已按当前课表发送下一条提醒" else "已按当前课表发送下一条提醒$reason", "ok")
        main.postDelayed({
            if (isFinishing) return@postDelayed
            val shown = Notify.isActive(this, Notify.TEST_ID)
            Logs.log(this, if (shown) "INFO" else "WARN", "notify", if (shown) "测试通知已显示在通知栏" else "测试通知未显示在通知栏（可能被系统拦截）")
            if (!shown) toast("通知未显示，请查看设置里的「通知自检」", "err")
        }, 700)
    }

    /** 登记一个 60 秒后触发的真实闹钟：验证系统闹钟→接收器→通知整条链路是否通畅 */
    private fun testAlarm() {
        if (!Notify.canNotify(this) || !Notify.channelEnabled(this, Notify.CHANNEL)) {
            toast("通知权限或「上课/下课提醒」渠道未开启，请先处理", "err")
            return
        }
        val item = Notify.nextReminderItem(this)
        if (item == null) {
            toast("当前课表没有可提醒的课程，请先加载课表并开启提醒", "warn")
            return
        }
        val ts = AlarmScheduler.scheduleTestAlarm(this, item, 60_000L)
        if (ts <= 0L) {
            toast("测试闹钟登记失败，请查看运行日志", "err")
            return
        }
        toast("已登记 60 秒后的测试闹钟，可锁屏等待；到点会按真实课表发通知", "ok")
        notifyStatusUpdater?.invoke()
    }

    /** 打开系统应用详情（通知、自启动、权限等总入口） */
    private fun openAppDetailsSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) { toast("无法打开系统设置", "warn") }
    }

    /** 尝试跳转各厂商的自启动管理页，失败则回退应用详情 */
    private fun openAutostartSettings() {
        val candidates = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")
        )
        for (cn in candidates) {
            try {
                val i = Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (i.resolveActivity(packageManager) != null) {
                    startActivity(i)
                    Logs.log(this, "INFO", "perm", "打开自启动管理：${cn.packageName}")
                    return
                }
            } catch (_: Exception) {}
        }
        toast("未找到自启动管理页，请在应用详情中开启自启动与后台运行")
        openAppDetailsSettings()
    }

    /**
     * 打开 vivo / iQOO 的「后台耗电管理」页面：必须选「允许后台耗电」，
     * 否则系统会直接冻结本应用进程——闹钟、前台服务、轮询全部失效，直到打开 APP 才恢复。
     * 与 Android 标准「忽略电池优化(Doze 白名单)」是两回事，需单独设置。
     */
    private fun openVivoBgBatterySettings() {
        val candidates = listOf(
            // vivo / iQOO 后台耗电管理常见组件
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.vivo.smartpower", "com.vivo.smartpower.PowerManagerActivity"),
            ComponentName("com.vivo.powersave", "com.vivo.powersave.PowerSaveActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PermissionManagerActivity")
        )
        for (cn in candidates) {
            try {
                val i = Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (i.resolveActivity(packageManager) != null) {
                    startActivity(i)
                    Logs.log(this, "INFO", "perm", "打开后台耗电管理：${cn.packageName}")
                    toast("请选「允许后台耗电」（不要选限制/智能控制）", "warn")
                    return
                }
            } catch (_: Exception) {}
        }
        toast("未找到后台耗电管理页，请在应用详情 → 电池/后台中设为「允许后台耗电」", "warn")
        openAppDetailsSettings()
    }

    /** 读取已调度的最近一条课前提醒与下课提醒，用于设置页自检 */
    private fun nextReminderText(): String {
        val now = System.currentTimeMillis()
        val arr = try { JSONArray(Store.remindersJson ?: "[]") } catch (_: Exception) { JSONArray() }
        var bestBefore: JSONObject? = null
        var bestBeforeTs = Long.MAX_VALUE
        var bestAfter: JSONObject? = null
        var bestAfterTs = Long.MAX_VALUE
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ts = o.optLong("ts", 0L)
            if (ts <= now) continue
            if (o.optString("kind", "before") == "after") {
                if (ts < bestAfterTs) { bestAfterTs = ts; bestAfter = o }
            } else {
                if (ts < bestBeforeTs) { bestBeforeTs = ts; bestBefore = o }
            }
        }
        val lines = ArrayList<String>()
        bestBefore?.let { b ->
            val title = b.optString("title", "课程")
            val jc = b.optString("jc", "")
            val min = b.optInt("minutes", cfg.notify)
            lines.add("下次课前提醒：${WakePlan.formatShort(bestBeforeTs)} · $title（$jc，提前 $min 分钟）")
        }
        bestAfter?.let { b ->
            val title = b.optString("title", "课程")
            val nextTitle = b.optString("nextTitle", "")
            val nextTime = b.optString("nextTime", "")
            val nextDay = b.optString("nextDay", "")
            val nextLocation = b.optString("nextLocation", "")
            val whenText = listOf(nextDay.takeIf { it.isNotBlank() && it != "今天" } ?: "", nextTime.substringBefore("-"), nextLocation)
                .filter { it.isNotBlank() }.joinToString(" ")
            val tail = if (nextTitle.isNotBlank()) "下节课 $whenText $nextTitle".trim() else "后续没有课了"
            lines.add("下次下课提醒：${WakePlan.formatShort(bestAfterTs)} · $title → $tail")
        }
        if (lines.isEmpty()) lines.add("下次提醒：暂无（请确认已加载课表、提醒未关闭）")
        val count = Store.reminderAlarmCount
        val nextTs = Store.nextAlarmTs
        if (nextTs > 0L) {
            lines.add("已登记闹钟：$count 条 · 最近 ${WakePlan.formatShort(nextTs, now)}")
        } else {
            lines.add("已登记闹钟：0 条（请重新保存设置或重新打开应用）")
        }
        val lastFire = Store.lastReminderFire
        lines.add("最近触发：" + lastFire.ifBlank { "暂无记录（到期未响请点下方 60 秒模拟闹钟）" })
        return lines.joinToString("\n")
    }

    // ---------- 弹层基础 ----------
    private fun showSheet(title: String, build: (LinearLayout) -> Unit): Dialog {
        val dlg = Dialog(this, R.style.Theme_KB_Sheet)
        val maxH = (resources.displayMetrics.heightPixels * 0.9f).toInt()
        val scroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(24))
            background = roundedTop(col(R.color.bg), dp(24))
        }
        // 顶部抓手条，提示这是可下滑关闭的底部弹层
        val grab = View(this).apply { background = rounded(col(R.color.line), dp(2)) }
        box.addView(grab, LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(2); bottomMargin = dp(12)
        })
        box.addView(text(title, Type.HEADLINE, col(R.color.text), true))
        build(box)
        scroll.addView(box)
        dlg.setContentView(scroll)
        dlg.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setGravity(Gravity.BOTTOM)
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dlg.show()
        return dlg
    }

    private fun sectionTitle(box: LinearLayout, s: String) {
        box.addView(text(s, Type.SUBHEAD, col(R.color.muted), true).apply {
            setPadding(dp(4), dp(18), 0, dp(8))
        })
    }

    private fun settingsCard(box: LinearLayout, build: (LinearLayout) -> Unit): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(4))
            background = rounded(col(R.color.card), dp(16), col(R.color.line), dp(1))
        }
        build(card)
        box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun divider(parent: LinearLayout) {
        parent.addView(View(this).apply { setBackgroundColor(col(R.color.line)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { setMargins(0, dp(2), 0, dp(2)) })
    }

    private fun rowLabel(box: LinearLayout, label: String, control: View) {
        box.addView(text(label, Type.CAPTION, col(R.color.muted), true).apply { setPadding(dp(2), dp(10), 0, dp(5)) })
        box.addView(control, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun inputField(hint: String, value: String, password: Boolean = false, multiline: Boolean = false): EditText {
        return EditText(this).apply {
            this.hint = hint
            setText(value)
            textSize = Type.BODY
            setTextColor(col(R.color.text))
            setHintTextColor(col(R.color.muted))
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (multiline) { minLines = 2; gravity = Gravity.TOP or Gravity.START } else setSingleLine(true)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = rounded(col(R.color.card), dp(12), col(R.color.line), dp(1))
            touchTarget(48)
        }
    }

    /** 列表行：标题 + 可选副标题 + 右箭头，触控高度 ≥ 52dp */
    private fun listRow(title: String, subtitle: String = "", onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            touchTarget(52)
            setPadding(dp(4), dp(8), dp(2), dp(8))
            background = rippleBg(Color.TRANSPARENT, dp(10))
            isClickable = true
            setOnClickListener { onClick() }
        }
        val colBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        colBox.addView(text(title, Type.BODY, col(R.color.text)))
        if (subtitle.isNotBlank()) colBox.addView(text(subtitle, Type.CAPTION, col(R.color.muted)).apply { setPadding(0, dp(2), 0, 0) })
        row.addView(colBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(iconView(R.drawable.ic_chevron_right, col(R.color.muted), 20), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
        return row
    }

    private fun infoRow(title: String, value: String): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            touchTarget(52)
            setPadding(dp(4), dp(10), dp(2), dp(10))
        }
        row.addView(text(title, Type.BODY, col(R.color.text)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(text(value, Type.SUBHEAD, col(R.color.muted)))
        return row
    }

    /** 选项行：点按弹出单选列表，替代系统 Spinner（entering-data.md：优先给选择而非输入） */
    private fun pickerRow(title: String, options: List<String>, selected: Int, onChange: (Int) -> Unit = {}): LinearLayout {
        var cur = selected.coerceIn(0, maxOf(0, options.size - 1))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            touchTarget(52)
            setPadding(dp(4), dp(8), dp(2), dp(8))
            background = rippleBg(Color.TRANSPARENT, dp(10))
            isClickable = true
        }
        row.addView(text(title, Type.BODY, col(R.color.text)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val valTv = text(options.getOrElse(cur) { "" }, Type.SUBHEAD, col(R.color.muted), true)
        row.addView(valTv)
        row.addView(iconView(R.drawable.ic_chevron_right, col(R.color.muted), 20), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(6) })
        row.setOnClickListener {
            pickOption(title, options, cur) { idx ->
                cur = idx
                valTv.text = options[idx]
                onChange(idx)
            }
        }
        return row
    }

    private fun switchRow(title: String, subtitle: String, checked: Boolean): Pair<LinearLayout, SwitchCompat> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            touchTarget(56)
            setPadding(dp(4), dp(8), dp(2), dp(8))
        }
        val colBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        colBox.addView(text(title, Type.BODY, col(R.color.text)))
        if (subtitle.isNotBlank()) colBox.addView(text(subtitle, Type.CAPTION, col(R.color.muted)).apply { setPadding(0, dp(2), 0, 0) })
        row.addView(colBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = SwitchCompat(this).apply {
            isChecked = checked
            contentDescription = title
        }
        row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        return row to sw
    }

    private fun sheetButton(label: String, primary: Boolean = true, onClick: () -> Unit): TextView {
        val fill = if (primary) col(R.color.primary) else col(R.color.soft)
        val fg = if (primary) Color.WHITE else col(R.color.accent)
        val ripple = if (primary) 0x33FFFFFF else 0x1F000000
        return text(label, Type.BODY, fg, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(12), dp(14), dp(12))
            touchTarget(48)
            background = rippleBg(fill, dp(13), ripple)
            setOnClickListener { onClick() }
        }
    }

    // ---------- 功能 ----------
    private fun showMore() {
        var dlg: Dialog? = null
        dlg = showSheet("功能") { box ->
            sectionTitle(box, "教务数据")
            settingsCard(box) { card ->
                card.addView(listRow("成绩查询") { dlg?.dismiss(); showData("score") })
                divider(card)
                card.addView(listRow("考试安排") { dlg?.dismiss(); showData("exam") })
                divider(card)
                card.addView(listRow("教务消息", if (hasUnreadMsg()) "有未读消息" else "") { dlg?.dismiss(); showMessages() })
                divider(card)
                card.addView(listRow("选课") { dlg?.dismiss(); openSelection() })
                divider(card)
                card.addView(listRow("个人信息") { dlg?.dismiss(); showData("info") })
                divider(card)
                card.addView(listRow("教学周历") { dlg?.dismiss(); switchMode("calendar") })
                divider(card)
                card.addView(listRow("校园登录") { dlg?.dismiss(); doLogin() })
                divider(card)
                card.addView(listRow("内置打开教务", "自动注入登录态") { dlg?.dismiss(); openJwInBrowser() })
            }

            sectionTitle(box, "实用工具")
            settingsCard(box) { card ->
                card.addView(listRow("导入系统日历") { dlg?.dismiss(); importCalendar() })
                divider(card)
                card.addView(listRow("分享课表", "文字分享到微信 / QQ") { dlg?.dismiss(); showShareSheet() })
                divider(card)
                card.addView(listRow("导出 .ics") { dlg?.dismiss(); exportIcs() })
                divider(card)
                card.addView(listRow("备份数据") { dlg?.dismiss(); backupData() })
                divider(card)
                card.addView(listRow("恢复数据") { dlg?.dismiss(); restoreData() })
                if (hasAccount()) {
                    divider(card)
                    card.addView(listRow("教学楼位置") { dlg?.dismiss(); showBuildings() })
                }
                divider(card)
                card.addView(listRow("门禁二维码", "智校乐 · 扫码进门 / 消费") { dlg?.dismiss(); openZxl() })
                divider(card)
                card.addView(listRow("故障报修", "微哨登录后打开") { dlg?.dismiss(); openRepair() })
                divider(card)
                card.addView(listRow("网络检测") { dlg?.dismiss(); checkNetwork() })
                divider(card)
                card.addView(listRow("运行日志") { dlg?.dismiss(); showLogs() })
                divider(card)
                card.addView(listRow("测试通知", "按当前课表发送下一条提醒") { dlg?.dismiss(); testNotify() })
                divider(card)
                card.addView(listRow("检查更新", "当前 v${BuildConfig.VERSION_NAME}") { dlg?.dismiss(); checkUpdate(false) })
            }
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        }
    }

    // ---------- 我的 ----------
    private fun showMe() {
        var dlg: Dialog? = null
        dlg = showSheet("我的") { box ->
            val xs = xsxx()
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(18), dp(18), dp(18))
                background = rounded(col(R.color.primary), dp(18))
            }
            card.addView(text(xs?.optString("XM")?.ifBlank { "同学" } ?: "同学", Type.TITLE, Color.WHITE, true))
            val sub = listOfNotNull(xs?.optString("BJMC")?.takeIf { it.isNotBlank() }, xs?.optString("XH")?.takeIf { it.isNotBlank() }?.let { "学号 $it" }).joinToString(" · ")
            card.addView(text(sub.ifBlank { "尚未登录" }, Type.SUBHEAD, Color.WHITE).apply { setPadding(0, dp(6), 0, 0) })
            val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(18), 0, 0) }
            val scored = parseList(Store.scoreJson).size
            listOf(courses.size to "全学期课程", scored to "已录成绩", currentWeek to "当前周次").forEach { (n, l) ->
                val st = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                st.addView(text("$n", 20f, Color.WHITE, true).apply { gravity = Gravity.CENTER })
                st.addView(text(l, Type.CAPTION, Color.WHITE).apply { gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) })
                stats.addView(st, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            card.addView(stats)
            box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
            box.addView(text("数据只保存在本机，不上传服务器。", Type.CAPTION, col(R.color.muted)).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(14), 0, 0)
            })
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        }
    }

    // ---------- 设置 ----------
    private fun showSettings() {
        var dlg: Dialog? = null
        dlg = showSheet("设置") { box ->
            box.addView(text("课表优先本地加载；刷新需校园网。默认不内置任何账号与课表。", Type.CAPTION, col(R.color.muted)).apply {
                setPadding(dp(4), dp(8), dp(4), dp(10))
            })

            // 登录方式总览：主页点进来即可一眼看到所有账号入口（layout.md › Visual hierarchy）
            sectionTitle(box, "登录方式")
            settingsCard(box) { card ->
                val jwStat = if (cfg.loggedIn) "已登录 · 课表可刷新" else if (hasAccount()) "登录已失效 · 点此重登" else "登录以自动获取课表"
                card.addView(listRow("教务账号（课表 / 消息）", jwStat) { dlg?.dismiss(); doLogin() })
                divider(card)
                val zxlStat = if (Zxl.logged()) "已登录 · 点此查看二维码" else "手机号 + 验证码登录"
                card.addView(listRow("门禁二维码（智校乐）", zxlStat) { dlg?.dismiss(); openZxl() })
                divider(card)
                card.addView(listRow("故障报修（微哨）", "与教务同一账号密码") { dlg?.dismiss(); openRepair() })
            }

            // 账号
            sectionTitle(box, "教务账号 · 自动登录")
            settingsCard(box) { card ->
                val userEt = inputField("学工号", Store.loginUser)
                rowLabel(card, "学工号", userEt)
                // 密码框不预填明文（entering-data.md：Never prepopulate a password field）
                val hasPass = Store.loginPass.isNotBlank()
                val passEt = inputField(if (hasPass) "密码（已保存，留空则不修改）" else "密码", "", password = true)
                rowLabel(card, "密码", passEt)
                card.addView(text("仅本机 Android Keystore 加密保存，用于 Cookie 过期续期与微哨（故障报修）登录；不上传服务器。", Type.CAPTION, col(R.color.muted)).apply {
                    setPadding(dp(2), dp(2), dp(2), dp(8))
                })
                val acctRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                acctRow.addView(sheetButton("保存账号") {
                    val u = userEt.text.toString().trim()
                    val p = passEt.text.toString()
                    val finalPass = p.ifBlank { Store.loginPass }
                    if (u.isBlank() || finalPass.isBlank()) { toast("请填写学工号和密码", "warn") } else {
                        Store.loginUser = u
                        Store.loginPass = finalPass
                        if (Store.hasSavedLogin()) {
                            Logs.log(this, "INFO", "cfg", "已保存本机账号（${AutoLogin.maskUser(u)}）")
                            toast("账号密码已保存到本机", "ok")
                        } else toast("保存失败：系统安全存储不可用", "err")
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
                acctRow.addView(sheetButton("清除账号", primary = false) {
                    // 不可逆操作需确认（feedback.md / alerts.md）
                    AlertDialog.Builder(this)
                        .setTitle("清除本机账号？")
                        .setMessage("将删除本机保存的学工号和密码，之后不再自动续期登录，也无法直接打开故障报修。此操作不可撤销。")
                        .setPositiveButton("清除") { _, _ ->
                            Store.clearSavedLogin()
                            userEt.setText("")
                            passEt.setText("")
                            Logs.log(this, "INFO", "cfg", "已清除本机保存的账号密码")
                            toast("已清除本机账号密码", "ok")
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
                card.addView(acctRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
                card.addView(sheetButton("使用账号密码登录", primary = false) {
                    val u = userEt.text.toString().trim()
                    val p = passEt.text.toString().ifBlank { Store.loginPass }
                    if (u.isBlank() || p.isBlank()) { toast("请先填写学工号和密码", "warn") } else {
                        Store.loginUser = u
                        Store.loginPass = p
                        if (!Store.hasSavedLogin()) { toast("保存失败：系统安全存储不可用", "err"); return@sheetButton }
                        Logs.log(this, "INFO", "cfg", "保存账号并立即登录（${AutoLogin.maskUser(u)}）")
                        dlg?.dismiss()
                        doLogin()
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8); bottomMargin = dp(6) })
            }

            sectionTitle(box, "登录与教务")
            var cookieEt: EditText? = null
            settingsCard(box) { card ->
                card.addView(listRow("登录教务", "已保存账号时自动登录") { dlg?.dismiss(); doLogin() })
                divider(card)
                card.addView(listRow("网页登录", "验证码 / 备用") { dlg?.dismiss(); openLoginWeb() })
                divider(card)
                card.addView(listRow("内置浏览器打开教务系统", "自动注入 Cookie") { dlg?.dismiss(); openJwInBrowser() })

                val ce = inputField("粘贴完整的 Cookie 字符串（可留空）", cfg.cookie, multiline = true)
                cookieEt = ce
                val cookieWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
                cookieWrap.addView(text("登录 Cookie（手动粘贴）", Type.CAPTION, col(R.color.muted), true).apply { setPadding(dp(2), dp(10), 0, dp(5)) })
                cookieWrap.addView(ce)
                cookieWrap.addView(View(this), LinearLayout.LayoutParams(1, dp(8)))
                divider(card)
                val cookieRow = listRow("手动粘贴 Cookie", if (cfg.cookie.isBlank()) "未设置" else "已设置") { cookieWrap.visibility = if (cookieWrap.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
                card.addView(cookieRow)
                card.addView(cookieWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
            }

            sectionTitle(box, "课表与提醒")
            val intervalOpts = listOf("关闭自动刷新", "每 30 分钟", "每 1 小时", "每 3 小时", "每 12 小时")
            val intervalVals = listOf(0, 30, 60, 180, 720)
            var intervalIdx = intervalVals.indexOf(cfg.interval).let { if (it < 0) 1 else it }
            val wakeOpts = listOf("按当前课表智能唤醒（推荐）", "固定间隔")
            var wakeIdx = if (cfg.smartWake) 0 else 1
            val notifyOpts = listOf("关闭", "提前 5 分钟", "提前 10 分钟", "提前 15 分钟", "提前 30 分钟")
            val notifyVals = listOf(0, 5, 10, 15, 30)
            var notifyIdx = notifyVals.indexOf(cfg.notify).let { if (it < 0) 2 else it }
            var endSw: SwitchCompat? = null
            settingsCard(box) { card ->
                card.addView(pickerRow("自动刷新", intervalOpts, intervalIdx) { intervalIdx = it })
                divider(card)
                card.addView(pickerRow("主动唤醒时机", wakeOpts, wakeIdx) { wakeIdx = it })
                divider(card)
                card.addView(pickerRow("上课提醒", notifyOpts, notifyIdx) { notifyIdx = it })
                divider(card)
                val (endRow, sw) = switchRow("下课提醒", "下课后提醒下一节课的课程、时间与地点", cfg.endNotify)
                endSw = sw
                card.addView(endRow)
                card.addView(text("按课表唤醒：有课日首节课前 25 分钟、每段下课后 2 分钟、午间 / 傍晚 / 晚间；无课日 09:00 / 13:00 / 17:30 / 21:00；23:00–06:30 不唤醒。", Type.CAPTION, col(R.color.muted)).apply {
                    setPadding(dp(4), dp(6), dp(4), dp(10))
                })
            }

            // 通知与后台
            sectionTitle(box, "通知与后台")
            // vivo / iQOO 关键：后台耗电管理必须选「允许后台耗电」，否则进程被直接冻结（这才是"锁屏不提醒、打开APP才响"的根因）
            settingsCard(box) { card ->
                card.addView(text("⚠ vivo / iQOO 必做", Type.SUBHEAD, col(R.color.warn), true).apply { setPadding(dp(2), dp(10), dp(2), dp(6)) })
                card.addView(text("后台耗电管理若选「限制」或「智能控制」，系统会直接冻结本应用进程，所有闹钟/提醒都会失效，直到你打开 APP。请在下一页选「允许后台耗电」。",
                    Type.CAPTION, col(R.color.muted)).apply { setLineSpacing(dp(3).toFloat(), 1.2f); setPadding(dp(2), 0, dp(2), dp(10)) })
                card.addView(sheetButton("打开 vivo 后台耗电管理", primary = true) { openVivoBgBatterySettings() },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
                card.addView(sheetButton("打开自启动管理", primary = false) { openAutostartSettings() },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            }
            divider(box)
            // 前台守护服务：常驻通知栏，保持进程活跃，从根源解决"到点不响、打开 APP 才补发"
            settingsCard(box) { card ->
                val (guardRow, guardSw) = switchRow(
                    "提醒守护（常驻通知）",
                    "保持后台活跃，闹钟到点立即提醒；关闭后国产 ROM 可能延迟到打开应用才通知",
                    ReminderService.isOn(this)
                )
                card.addView(guardRow)
                guardSw.setOnCheckedChangeListener { _, on ->
                    ReminderService.setOn(this, on)
                    Logs.log(this, "INFO", "guard", "设置提醒守护：${if (on) "开启" else "关闭"}")
                    toast(if (on) "提醒守护已开启，通知栏显示常驻通知" else "提醒守护已关闭", "ok")
                }
                card.addView(text("建议开启：这是解决锁屏/后台到点不提醒的关键。常驻通知为静默、不响铃，仅在通知栏显示「课表提醒守护中」，点击可进入应用。",
                    Type.CAPTION, col(R.color.muted)).apply { setPadding(dp(4), dp(8), dp(4), dp(8)) })
                divider(card)
                card.addView(sheetButton("立即启动 / 重新连接守护服务", primary = false) {
                    if (!ReminderService.isOn(this)) { ReminderService.setOn(this, true); guardSw.isChecked = true }
                    else ReminderService.start(this)
                    toast("守护服务已启动", "ok")
                    syncNative()
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(6) })
            }

            // 系统日历可靠提醒：由系统日历 App 触发，穿透 vivo/小米对后台进程的冻结（终极兜底）
            var calSw: SwitchCompat? = null
            settingsCard(box) { card ->
                val (calRow, sw) = switchRow(
                    "系统日历提醒（最可靠）",
                    "到点由系统日历弹通知，即使本应用被冻结也照常提醒",
                    cfg.calendarReminder
                )
                calSw = sw
                card.addView(calRow)
                card.addView(text("vivo/小米等机型会冻结后台进程，任何应用内闹钟都可能被延迟。开启后会把未来 3 周课程写入系统独立日历「课表提醒」并设置提前提醒，由系统日历到点通知（通知样式为系统日历，非本应用卡片），最稳定。",
                    Type.CAPTION, col(R.color.muted)).apply { setPadding(dp(4), dp(8), dp(4), dp(8)) })
                card.addView(sheetButton("授权系统日历权限并立即写入", primary = false) {
                    calendarPermForReminder = true
                    calendarPermLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
            }

            var statusTv: TextView? = null
            val refreshStatus = {
                val tv = statusTv
                if (tv != null) {
                    val enabled = Notify.canNotify(this)
                    val channelOk = Notify.channelEnabled(this, Notify.CHANNEL)
                    val msgOk = Notify.channelEnabled(this, Notify.MSG_CHANNEL)
                    val dnd = Notify.isDndActive(this)
                    tv.text = Notify.diagnose(this) + "\n" + nextReminderText()
                    tv.setTextColor(if (enabled && channelOk && msgOk && !dnd) col(R.color.ok) else col(R.color.warn))
                }
            }
            notifyStatusUpdater = refreshStatus
            var bgTv: TextView? = null
            val refreshBg = {
                val tv = bgTv
                if (tv != null) {
                    val exactOk = exactAlarmAllowed()
                    val batteryOk = batteryOptimizationIgnored()
                    tv.text = buildString {
                        append("精确闹钟：")
                        append(if (Build.VERSION.SDK_INT >= 31) (if (exactOk) "已允许" else "未允许（提醒可能延迟）") else "系统默认")
                        append("\n电池优化：")
                        append(if (batteryOk) "已忽略（后台不被限制）" else "未忽略（后台可能受限）")
                        if (hasAccount()) {
                            val next = if (cfg.smartWake) WakePlan.next(this@MainActivity) else null
                            append("\n主动唤醒：")
                            append(if (cfg.smartWake) "按当前课表" else "固定间隔")
                            if (next != null) append(" · 下次 ${WakePlan.formatShort(next.at)}（${next.label}）")
                        }
                    }
                    tv.setTextColor(if (exactOk && batteryOk) col(R.color.ok) else col(R.color.warn))
                }
            }
            bgStatusUpdater = refreshBg

            settingsCard(box) { card ->
                val tv = text("", Type.CAPTION, col(R.color.text)).apply {
                    setLineSpacing(dp(2).toFloat(), 1.2f)
                    setPadding(dp(4), dp(10), dp(4), dp(8))
                }
                statusTv = tv
                refreshStatus()
                card.addView(tv)
                val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                btnRow.addView(sheetButton("重新获取通知权限") { requestNotificationPermission() },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
                btnRow.addView(sheetButton("测试通知", primary = false) { testNotify() },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
                card.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
                card.addView(sheetButton("60 秒后模拟真实闹钟", primary = false) { testAlarm() },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
                card.addView(text("「测试通知」立即发送；「60 秒后模拟真实闹钟」会像真实提醒一样由系统闹钟唤醒接收器后再发通知，可锁屏等待。", Type.CAPTION, col(R.color.muted)).apply {
                    setPadding(dp(4), dp(8), dp(4), dp(6))
                })
                divider(card)
                card.addView(listRow("打开系统通知设置") { openNotificationSettings() })
                divider(card)
                card.addView(listRow("通知渠道设置", "声音 / 震动 / 悬浮") {
                    if (!Notify.openChannelSettings(this, Notify.CHANNEL)) openNotificationSettings()
                })
                divider(card)
                val bgView = text("", Type.CAPTION, col(R.color.text)).apply {
                    setLineSpacing(dp(2).toFloat(), 1.2f)
                    setPadding(dp(4), dp(10), dp(4), dp(8))
                }
                bgTv = bgView
                refreshBg()
                card.addView(bgView)
                val bgRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                bgRow.addView(sheetButton("允许精确闹钟", primary = false) { openExactAlarmSettings() },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
                bgRow.addView(sheetButton("忽略电池优化", primary = false) { requestIgnoreBatteryOptimization() },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
                card.addView(bgRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
                card.addView(sheetButton("自启动 / 后台管理设置", primary = false) { openAutostartSettings() },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
                card.addView(text("vivo / 小米 / OPPO / 华为等机型建议在系统「电池 / 自启动管理」中允许自启动与后台运行，避免提醒被延迟。", Type.CAPTION, col(R.color.muted)).apply {
                    setPadding(dp(4), dp(8), dp(4), dp(10))
                })
            }

            // 隐私与外观
            sectionTitle(box, "隐私与外观")
            var lockSw: SwitchCompat? = null
            settingsCard(box) { card ->
                val (lockRow, sw) = switchRow("应用锁", "打开或回到应用时用指纹 / 设备密码解锁", cfg.lock == 1)
                lockSw = sw
                card.addView(lockRow)
                divider(card)
                card.addView(infoRow("外观", "跟随系统深浅色"))
                divider(card)
                card.addView(text("桌面小组件：长按桌面 → 添加小组件 → 「我的课表」，只显示当前周今天要上的课。", Type.CAPTION, col(R.color.muted)).apply {
                    setPadding(dp(4), dp(8), dp(4), dp(10))
                })
            }

            settingsCard(box) { card ->
                card.addView(listRow("检查更新", "当前 v${BuildConfig.VERSION_NAME}") { checkUpdate(false) })
            }

            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(18), 0, 0) }
            actions.addView(sheetButton("取消", primary = false) { dlg?.dismiss() },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
            actions.addView(sheetButton("保存") {
                cfg.cookie = cookieEt?.text?.toString()?.trim() ?: cfg.cookie
                cfg.interval = intervalVals[intervalIdx]
                cfg.smartWake = wakeIdx == 0
                cfg.notify = notifyVals[notifyIdx]
                cfg.endNotify = endSw?.isChecked ?: cfg.endNotify
                cfg.lock = if (lockSw?.isChecked == true) 1 else 0
                cfg.calendarReminder = calSw?.isChecked ?: cfg.calendarReminder
                Store.saveCfg(cfg)
                Logs.log(this, "INFO", "cfg", "设置已保存：刷新${cfg.interval}分/唤醒${if (cfg.smartWake) "按课表" else "固定"}/提醒${cfg.notify}分/下课提醒=${cfg.endNotify}/锁${cfg.lock}/日历提醒=${cfg.calendarReminder}/主题跟随系统")
                dlg?.dismiss()
                notifyStatusUpdater = null
                bgStatusUpdater = null
                restartTimers()
                syncNative()
                render()
                toast("设置已保存", "ok")
                if (cfg.calendarReminder &&
                    (checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED ||
                     checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED)) {
                    toast("需授予日历权限，系统日历提醒才能写入", "warn")
                    calendarPermForReminder = true
                    calendarPermLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                }
                if (cfg.cookie.isNotBlank()) refresh(false)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
            box.addView(actions)
        }
        dlg?.setOnDismissListener {
            notifyStatusUpdater = null
            bgStatusUpdater = null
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
            val et = inputField("按课程名 / 教师 / 教室搜索", "")
            et.setSingleLine(true)
            et.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            et.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(col(R.color.muted))
            et.compoundDrawablePadding = dp(8)
            box.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
            val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            box.addView(results, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            et.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    results.removeAllViews()
                    val q = s?.toString()?.trim()?.lowercase() ?: ""
                    if (q.isEmpty()) {
                        results.addView(text("输入关键词开始搜索", Type.SUBHEAD, col(R.color.muted)).apply { setPadding(dp(2), dp(12), 0, 0) })
                        return@afterTextChanged
                    }
                    val hit = courses.filter { c ->
                        listOf(c.kcmc, c.xm, c.cdmc).any { it.lowercase().contains(q) }
                    }
                    if (hit.isEmpty()) {
                        results.addView(text("没有找到匹配的课程", Type.SUBHEAD, col(R.color.muted)).apply { setPadding(dp(2), dp(12), 0, 0) })
                    }
                    hit.forEach { c ->
                        val item = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            touchTarget(52)
                            setPadding(dp(4), dp(10), dp(4), dp(10))
                            background = rippleBg(Color.TRANSPARENT, dp(10))
                            setOnClickListener { dlg?.dismiss(); showCourseDetail(c) }
                        }
                        item.addView(text(c.kcmc, Type.BODY, col(R.color.text), true))
                        item.addView(text("周${c.xqj} ${c.jcs}节 · ${c.xm} · ${c.cdmc} · ${c.zcd}", Type.CAPTION, col(R.color.muted)).apply { setPadding(0, dp(3), 0, 0) })
                        results.addView(item)
                    }
                }
            })
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        }
    }

    // ---------- 运行日志 ----------
    private fun showLogs() {
        var dlg: Dialog? = null
        dlg = showSheet("运行日志") { box ->
            box.addView(text("记录刷新、通知、后台拉取等关键事件，最新在最上面。", Type.CAPTION, col(R.color.muted)).apply { setPadding(dp(2), dp(10), 0, dp(10)) })
            val tv = TextView(this).apply {
                textSize = Type.CAPTION
                setTextColor(col(R.color.text))
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setLineSpacing(dp(2).toFloat(), 1.15f)
                val lines = Logs.read(this@MainActivity).reversed()
                text = if (lines.isEmpty()) "暂无日志" else lines.joinToString("\n")
                setPadding(dp(12), dp(12), dp(12), dp(12))
                background = rounded(col(R.color.card), dp(12), col(R.color.line), dp(1))
            }
            val sv = ScrollView(this)
            sv.addView(tv)
            box.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, 0) }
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
            toolButtons[1].text = if (hasUnreadMsg()) "功能 •" else "功能"
        }
    }

    private fun showMessages() {
        if (!hasAccount()) { toast("请先登录后查看教务消息", "warn"); return }
        var dlg: Dialog? = null
        dlg = showSheet("教务消息") { box ->
            val statusTv = text("每 10 分钟自动检查新消息，有新消息会通知", Type.CAPTION, col(R.color.muted)).apply {
                setPadding(dp(2), dp(10), 0, dp(10))
            }
            box.addView(statusTv)
            val sv = ScrollView(this)
            val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            sv.addView(listBox)
            box.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)))

            fun renderList(list: List<JwMessage>) {
                listBox.removeAllViews()
                if (list.isEmpty()) {
                    listBox.addView(text("暂无教务消息", Type.BODY, col(R.color.muted)).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, dp(40), 0, dp(40))
                    })
                    return
                }
                list.forEach { m ->
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        background = rippleBgStroke(col(R.color.card), dp(14), col(R.color.line), dp(1))
                        setOnClickListener {
                            io.execute { Api.markMessageRead(cfg.cookie, m.zjxx) }
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("教务消息")
                                .setMessage(m.content + "\n\n" + m.time)
                                .setPositiveButton("知道了", null)
                                .show()
                        }
                    }
                    card.addView(text(m.title, Type.BODY, col(R.color.text), true).apply {
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    card.addView(text("${m.time} · 点按查看全文", Type.CAPTION, col(R.color.muted)).apply {
                        setPadding(0, dp(5), 0, 0)
                    })
                    listBox.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    })
                }
            }

            val cached = MessageCenter.parseCached()
            if (cached.isNotEmpty()) {
                renderList(cached)
                statusTv.text = "本地缓存 ${cached.size} 条 · 正在获取最新…"
            } else {
                listBox.addView(text("正在获取最新消息…", Type.BODY, col(R.color.muted)).apply {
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
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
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
                    box.addView(text("尚未登录，暂无个人信息", Type.BODY, col(R.color.muted)).apply { setPadding(0, dp(14), 0, 0) })
                } else {
                    val rows = listOf(
                        "姓名" to xs.optString("XM"), "学号" to xs.optString("XH"), "班级" to xs.optString("BJMC"),
                        "专业" to xs.optString("ZYMC"), "年级" to xs.optString("NJDM_ID"), "辅导员" to xs.optString("JSXM"),
                        "学年" to xs.optString("XNMC"), "学期" to xs.optString("XQMMC")
                    ).filter { it.second.isNotBlank() }
                    settingsCard(box) { card ->
                        rows.forEachIndexed { i, (k, v) ->
                            if (i > 0) divider(card)
                            card.addView(infoRow(k, v))
                        }
                    }
                }
            } else if (type == "score") {
                val list = parseList(Store.scoreJson)
                if (list.isEmpty()) {
                    box.addView(text("暂无成绩数据\n登录后自动抓取，或到教务系统确认", Type.BODY, col(R.color.muted)).apply { setPadding(0, dp(14), 0, 0) })
                } else {
                    var pts = 0.0; var credits = 0.0
                    list.forEach { o ->
                        val sc = o.optString("cj").ifBlank { o.optString("zcj") }.ifBlank { o.optString("score") }.toDoubleOrNull()
                        val xf = o.optString("xf").ifBlank { o.optString("credit") }.toDoubleOrNull() ?: 0.0
                        if (sc != null && sc >= 60 && xf > 0) { pts += (sc / 10 - 5) * xf; credits += xf }
                    }
                    if (credits > 0) {
                        box.addView(text("加权平均分 ${"%.2f".format(pts / credits)} · 共 ${credits.toInt()} 学分", Type.SUBHEAD, col(R.color.accent), true).apply { setPadding(dp(2), dp(12), 0, dp(6)) })
                    }
                    settingsCard(box) { card ->
                        list.forEachIndexed { i, o ->
                            if (i > 0) divider(card)
                            val name = o.optString("kcmc").ifBlank { o.optString("kc") }.ifBlank { "课程" }
                            val sc = o.optString("cj").ifBlank { o.optString("zcj") }.ifBlank { "—" }
                            val xf = o.optString("xf")
                            val row = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                touchTarget(48)
                                setPadding(dp(4), dp(8), dp(2), dp(8))
                            }
                            row.addView(text(if (xf.isNotBlank()) "$name（${xf}学分）" else name, Type.SUBHEAD, col(R.color.text)),
                                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                            val num = sc.toDoubleOrNull()
                            val c = when { num == null -> col(R.color.muted); num >= 90 -> col(R.color.ok); num < 60 -> col(R.color.err); else -> col(R.color.text) }
                            row.addView(text(sc, Type.BODY, c, true))
                            card.addView(row)
                        }
                    }
                }
            } else {
                val list = parseList(Store.examJson)
                if (list.isEmpty()) {
                    box.addView(text("暂无考试安排\n登录后自动抓取", Type.BODY, col(R.color.muted)).apply { setPadding(0, dp(14), 0, 0) })
                } else {
                    settingsCard(box) { card ->
                        list.forEachIndexed { i, o ->
                            if (i > 0) divider(card)
                            val name = o.optString("kcmc").ifBlank { o.optString("kc") }.ifBlank { "课程" }
                            val time = o.optString("kssj").ifBlank { o.optString("examTime") }.ifBlank { o.optString("ksrq") }.ifBlank { o.optString("sj") }
                            val place = o.optString("cdmc").ifBlank { o.optString("ksdd") }.ifBlank { o.optString("dd") }
                            val item = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                setPadding(dp(4), dp(12), dp(2), dp(12))
                            }
                            item.addView(text(name, Type.BODY, col(R.color.text), true))
                            item.addView(text("时间：${time.ifBlank { "待定" }}  ·  地点：${place.ifBlank { "待定" }}", Type.CAPTION, col(R.color.muted)).apply { setPadding(0, dp(4), 0, 0) })
                            card.addView(item)
                        }
                    }
                }
            }
            box.addView(sheetButton("关闭", primary = false) { dlg?.dismiss() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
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
        dlg = showSheet("导入系统日历") { box ->
            box.addView(text("选择要写入的系统日历与周次（周次可多选）。重复导入同一周会先替换该周旧日程，不会影响你自己创建的日程。", Type.CAPTION, col(R.color.muted)).apply {
                setPadding(dp(2), dp(10), 0, dp(8))
            })
            if (cals.isNotEmpty()) {
                val names = cals.map { if (it.primary) "${it.name}（主日历）" else it.name }
                settingsCard(box) { card ->
                    card.addView(pickerRow("写入到日历", names, 0) { selectedCalId = cals.getOrNull(it)?.id ?: -1L })
                }
            } else {
                box.addView(text("未检测到系统日历，将自动创建「我的课表」本地日历", Type.CAPTION, col(R.color.warn)).apply {
                    setPadding(dp(2), dp(8), 0, dp(4))
                })
            }
            box.addView(text("选择周次", Type.SUBHEAD, col(R.color.muted), true).apply { setPadding(dp(4), dp(14), 0, dp(6)) })
            val cbs = LinkedHashMap<Int, CheckBox>()
            val sv = ScrollView(this)
            val listBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(4), dp(6), dp(4))
                background = rounded(col(R.color.card), dp(16), col(R.color.line), dp(1))
            }
            zcList.sortedBy { it.zs }.forEach { row ->
                val cnt = courses.count { weekMatch(it.zcd, row.zs) }
                val cb = CheckBox(this).apply {
                    text = "第 ${row.zs} 周 · ${weekRangeStr(zcList, row.zs)} · ${cnt} 门课"
                    textSize = Type.SUBHEAD
                    setTextColor(col(R.color.text))
                    isChecked = row.zs == currentWeek
                    touchTarget(48)
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    buttonTintList = android.content.res.ColorStateList.valueOf(col(R.color.primary))
                }
                cbs[row.zs] = cb
                listBox.addView(cb)
            }
            sv.addView(listBox)
            box.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)).apply { topMargin = dp(4) })

            val quick = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
            quick.addView(sheetButton("全选", primary = false) { cbs.values.forEach { it.isChecked = true } }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) })
            quick.addView(sheetButton("仅本周", primary = false) { cbs.forEach { (w, cb) -> cb.isChecked = (w == currentWeek) } }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4); rightMargin = dp(4) })
            quick.addView(sheetButton("清空", primary = false) { cbs.values.forEach { it.isChecked = false } }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) })
            box.addView(quick)

            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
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
            box.addView(text("选择分享「一天」或「一周」，生成文字后可直发微信 / QQ 好友。", Type.CAPTION, col(R.color.muted)).apply {
                setPadding(dp(2), dp(10), 0, dp(8))
            })

            var mode = "week"
            val segWrap = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = rounded(col(R.color.soft), dp(12))
            }
            val dayBtn = text("分享一天", Type.SUBHEAD, col(R.color.muted), true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(11), 0, dp(11))
            }
            val weekBtn = text("分享一周", Type.SUBHEAD, col(R.color.muted), true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(11), 0, dp(11))
            }
            segWrap.addView(dayBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            segWrap.addView(weekBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            box.addView(segWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })

            val weekMax = maxOf(zcList.size, currentWeek, 20)
            var pickWeek = currentWeek.coerceIn(1, weekMax)
            val dayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
            var pickDay = dowOfToday().coerceIn(1, 7)

            val preview = TextView(this).apply {
                textSize = Type.SUBHEAD
                setTextColor(col(R.color.text))
                setTextIsSelectable(true)
                setLineSpacing(dp(2).toFloat(), 1.2f)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rounded(col(R.color.card), dp(14), col(R.color.line), dp(1))
            }
            val sv = ScrollView(this)
            sv.addView(preview)

            fun currentText(): String =
                if (mode == "day") buildDayShareText(pickWeek, pickDay) else buildWeekShareText(pickWeek)

            fun refreshPreview() {
                val dayMode = mode == "day"
                dayBtn.setTextColor(if (dayMode) col(R.color.accent) else col(R.color.muted))
                dayBtn.background = if (dayMode) rounded(col(R.color.card), dp(10)) else null
                weekBtn.setTextColor(if (!dayMode) col(R.color.accent) else col(R.color.muted))
                weekBtn.background = if (!dayMode) rounded(col(R.color.card), dp(10)) else null
                preview.text = currentText()
            }

            dayBtn.setOnClickListener { mode = "day"; refreshPreview() }
            weekBtn.setOnClickListener { mode = "week"; refreshPreview() }

            settingsCard(box) { card ->
                card.addView(pickerRow("选择周次", (1..weekMax).map { "第 $it 周" }, pickWeek - 1) { pickWeek = it + 1; refreshPreview() })
                divider(card)
                card.addView(pickerRow("选择星期", dayNames, pickDay - 1) { pickDay = it + 1; refreshPreview() })
            }
            box.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)).apply { topMargin = dp(10) })
            refreshPreview()

            val targets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
            val wx = shareTargetButton("分享到微信", Color.parseColor("#0B7A43")) { shareTextTo(currentText(), "com.tencent.mm") }
            val qq = shareTargetButton("分享到 QQ", Color.parseColor("#0B6FB0")) { shareTextTo(currentText(), "com.tencent.mobileqq") }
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
        text(label, Type.BODY, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(12), dp(14), dp(12))
            touchTarget(48)
            background = rippleBg(color, dp(13), 0x33FFFFFF)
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
                put("endNotify", cfg.endNotify)
                put("smartWake", cfg.smartWake)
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
                cfg.smartWake = c.optBoolean("smartWake", cfg.smartWake)
                cfg.notify = c.optInt("notify", cfg.notify)
                cfg.endNotify = c.optBoolean("endNotify", cfg.endNotify)
                cfg.lock = c.optInt("lock", cfg.lock)
                cfg.theme = c.optString("theme", cfg.theme)
                cfg.xnm = c.optString("xnm", cfg.xnm)
                cfg.xqm = c.optString("xqm", cfg.xqm)
                if (cfg.cookie.isNotBlank()) { cfg.authed = true; cfg.loggedIn = true }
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
                textSize = Type.SUBHEAD
                setTextColor(Color.WHITE)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = rounded(
                    when (type) {
                        "ok" -> col(R.color.ok)
                        "warn" -> col(R.color.warn)
                        "err" -> col(R.color.err)
                        else -> col(R.color.primary_dark)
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
