package com.kb.local

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject

object Notify {
    const val CHANNEL = "kb_class"
    const val MSG_CHANNEL = "kb_msg"
    const val TEST_ID = 90909
    private const val CHANNEL_GROUP = "kb_group"
    private const val COLOR = 0xFF2F53D6.toInt()
    private const val REQ_OPEN = 91100
    private const val REQ_OPEN_MSG = 91101

    private var largeIconCache: Bitmap? = null

    private fun largeIcon(ctx: Context): Bitmap? {
        if (largeIconCache == null) {
            try {
                largeIconCache = BitmapFactory.decodeResource(ctx.resources, R.mipmap.ic_launcher)
            } catch (_: Exception) { }
        }
        return largeIconCache
    }

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            try {
                nm.createNotificationChannelGroup(NotificationChannelGroup(CHANNEL_GROUP, "我的课表"))
            } catch (_: Exception) {}
            val ch = NotificationChannel(CHANNEL, "上课 / 下课提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "课前提醒与下课提醒：上课时间、教室、下节课内容"
                enableVibration(true)
                enableLights(true)
                lightColor = COLOR
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                group = CHANNEL_GROUP
            }
            val mch = NotificationChannel(MSG_CHANNEL, "教务消息", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "教务系统新消息（调课、补课等）"
                enableVibration(true)
                enableLights(true)
                lightColor = COLOR
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                group = CHANNEL_GROUP
            }
            nm.createNotificationChannel(ch)
            nm.createNotificationChannel(mch)
        }
    }

    fun canNotify(ctx: Context): Boolean {
        return try { NotificationManagerCompat.from(ctx).areNotificationsEnabled() } catch (_: Exception) { false }
    }

    /** 指定通知渠道是否开启（渠道不存在或被用户关闭都返回 false） */
    fun channelEnabled(ctx: Context, channelId: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return true
            val ch = nm.getNotificationChannel(channelId) ?: return false
            ch.importance != NotificationManager.IMPORTANCE_NONE
        } catch (_: Exception) { true }
    }

    /** 渠道重要性：-1=未创建，其余对应 NotificationManager.IMPORTANCE_* */
    fun channelImportance(ctx: Context, channelId: String): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return NotificationManager.IMPORTANCE_HIGH
        return try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return NotificationManager.IMPORTANCE_HIGH
            nm.getNotificationChannel(channelId)?.importance ?: -1
        } catch (_: Exception) { -1 }
    }

    private fun channelText(imp: Int): String = when {
        imp < 0 -> "未创建 ❌"
        imp == NotificationManager.IMPORTANCE_NONE -> "已关闭 ❌"
        imp >= NotificationManager.IMPORTANCE_HIGH -> "高（可弹横幅）✅"
        imp >= NotificationManager.IMPORTANCE_DEFAULT -> "默认（可能不弹横幅）"
        else -> "低（静默，不弹横幅）"
    }

    /** 是否处于勿扰模式（勿扰下横幅/声音会被系统静音） */
    fun isDndActive(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
            nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        } catch (_: Exception) { false }
    }

    /** 通知自检：逐项列出权限、总开关、渠道重要性、勿扰模式 */
    fun diagnose(ctx: Context): String {
        ensureChannel(ctx)
        val granted = Build.VERSION.SDK_INT < 33 ||
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val appOn = canNotify(ctx)
        val c1 = channelImportance(ctx, CHANNEL)
        val c2 = channelImportance(ctx, MSG_CHANNEL)
        return buildString {
            append("系统通知权限：").append(if (granted) "已授权 ✅" else "未授权 ❌")
            append("\n应用通知总开关：").append(if (appOn) "已开启 ✅" else "已关闭 ❌")
            append("\n上课/下课提醒渠道：").append(channelText(c1))
            append("\n教务消息渠道：").append(channelText(c2))
            append("\n勿扰模式：").append(if (isDndActive(ctx)) "开启中（横幅/声音可能被静音）" else "已关闭")
        }
    }

    /** 当前通知栏里是否存在本应用指定 id 的通知 */
    fun isActive(ctx: Context, id: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return true
            nm.activeNotifications.any { it.id == id }
        } catch (_: Exception) { true }
    }

    fun openChannelSettings(ctx: Context, channelId: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            val i = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            true
        } catch (_: Exception) { false }
    }

    private fun piFlags(): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)

    private fun openAppPi(ctx: Context, reqCode: Int): PendingIntent? {
        return try {
            val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return null
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            PendingIntent.getActivity(ctx, reqCode, open, piFlags())
        } catch (_: Exception) { null }
    }

    /** 通用系统通知（登录失效、周次变化等） */
    fun show(ctx: Context, title: String, text: String, id: Int = (System.currentTimeMillis() % 100000).toInt()): Boolean {
        ensureChannel(ctx)
        if (!canNotify(ctx)) {
            Logs.log(ctx, "WARN", "notify", "发送失败：通知权限未开启")
            return false
        }
        if (!channelEnabled(ctx, CHANNEL)) {
            Logs.log(ctx, "WARN", "notify", "发送失败：上课提醒渠道被关闭")
            return false
        }
        try {
            val pi = openAppPi(ctx, REQ_OPEN)
            val b = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_kb)
                .setColor(COLOR)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setLargeIcon(largeIcon(ctx))
                .setSubText("我的课表")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis())
            if (pi != null) b.setContentIntent(pi)
            NotificationManagerCompat.from(ctx).notify(id, b.build())
            return true
        } catch (e: SecurityException) {
            Logs.log(ctx, "WARN", "notify", "发送失败(无通知权限): ${e.message}")
            return false
        } catch (e: Exception) {
            Logs.log(ctx, "ERR", "notify", "发送异常: ${e.message}")
            return false
        }
    }

    /**
     * 课前提醒通知（优化版）：大标题、完整信息、可展开大文本、查看课表按钮，
     * 下课后自动消失，避免通知栏堆积。
     */
    fun showReminder(
        ctx: Context,
        title: String,
        location: String,
        teacher: String,
        jc: String,
        timeText: String,
        minutes: Int,
        startMs: Long,
        id: Int,
        test: Boolean = false
    ): Boolean {
        ensureChannel(ctx)
        if (!canNotify(ctx)) {
            Logs.log(ctx, "WARN", "notify", "发送失败：通知权限未开启")
            return false
        }
        if (!channelEnabled(ctx, CHANNEL)) {
            Logs.log(ctx, "WARN", "notify", "发送失败：上课提醒渠道被关闭")
            return false
        }
        try {
            val now = System.currentTimeMillis()
            val header = if (minutes > 0) "${minutes} 分钟后上课" else "即将上课"
            val where = location.ifBlank { "教室待定" }
            val short = "$header · $where"
            val big = buildString {
                append(header)
                val t = listOf(jc, timeText).filter { it.isNotBlank() }.joinToString(" ")
                if (t.isNotBlank()) append("\n").append(t)
                append("\n地点：").append(where)
                if (teacher.isNotBlank()) append("\n教师：").append(teacher)
            }
            val pi = openAppPi(ctx, REQ_OPEN)
            val b = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_kb)
                .setColor(COLOR)
                .setContentTitle(title.ifBlank { "上课提醒" })
                .setContentText(short)
                .setStyle(NotificationCompat.BigTextStyle().bigText(big))
                .setLargeIcon(largeIcon(ctx))
                .setSubText("我的课表")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setShowWhen(true)
                .setWhen(now)
            if (pi != null) {
                b.setContentIntent(pi)
                b.addAction(R.drawable.ic_stat_kb, "查看课表", pi)
            }
            val timeout = if (test) 45_000L else ((startMs + 10 * 60_000L) - now).coerceAtLeast(60_000L)
            if (timeout > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) b.setTimeoutAfter(timeout)
            NotificationManagerCompat.from(ctx).notify(id, b.build())
            Logs.log(ctx, "INFO", "notify", "已发送通知：$title（渠道重要性=${channelImportance(ctx, CHANNEL)}）")
            return true
        } catch (e: SecurityException) {
            Logs.log(ctx, "WARN", "notify", "发送失败(无通知权限): ${e.message}")
            return false
        } catch (e: Exception) {
            Logs.log(ctx, "ERR", "notify", "发送异常: ${e.message}")
            return false
        }
    }

    /** 教务新消息通知：点击直接打开应用的消息列表 */
    fun showMessage(ctx: Context, title: String, text: String, time: String = "", count: Int = 1): Boolean {
        ensureChannel(ctx)
        if (!canNotify(ctx)) {
            Logs.log(ctx, "WARN", "notify", "消息通知失败：通知权限未开启")
            return false
        }
        if (!channelEnabled(ctx, MSG_CHANNEL)) {
            Logs.log(ctx, "WARN", "notify", "消息通知失败：教务消息渠道被关闭")
            return false
        }
        try {
            val intent = Intent(ctx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("open_messages", true)
            }
            val pi = PendingIntent.getActivity(ctx, REQ_OPEN_MSG, intent, piFlags())
            val big = buildString {
                append(text)
                if (time.isNotBlank()) append("\n\n时间：").append(time)
            }
            val b = NotificationCompat.Builder(ctx, MSG_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_kb)
                .setColor(COLOR)
                .setContentTitle(title.ifBlank { "教务消息" })
                .setContentText(text.lineSequence().firstOrNull().orEmpty())
                .setStyle(NotificationCompat.BigTextStyle().bigText(big))
                .setLargeIcon(largeIcon(ctx))
                .setSubText("我的课表 · 教务消息")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setNumber(count)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis())
                .setContentIntent(pi)
                .addAction(R.drawable.ic_stat_kb, "查看消息", pi)
            NotificationManagerCompat.from(ctx).notify(92001, b.build())
            Logs.log(ctx, "INFO", "notify", "已发送教务消息通知：$title")
            return true
        } catch (e: SecurityException) {
            Logs.log(ctx, "WARN", "notify", "消息通知失败(无权限): ${e.message}")
            return false
        } catch (e: Exception) {
            Logs.log(ctx, "ERR", "notify", "消息通知异常: ${e.message}")
            return false
        }
    }

    /**
     * 下课提醒通知：告知刚下课的课程，并提示下一节课的课程 / 时间 / 教室 / 教师；
     * 后续没有课时提示课程结束。到下一节课开始后自动消失，避免通知栏堆积。
     */
    fun showEndReminder(
        ctx: Context,
        title: String,
        location: String,
        teacher: String,
        jc: String,
        timeText: String,
        nextTitle: String,
        nextLocation: String,
        nextTeacher: String,
        nextJc: String,
        nextTime: String,
        nextDay: String,
        endMs: Long,
        id: Int,
        test: Boolean = false
    ): Boolean {
        ensureChannel(ctx)
        if (!canNotify(ctx)) {
            Logs.log(ctx, "WARN", "notify", "下课提醒发送失败：通知权限未开启")
            return false
        }
        if (!channelEnabled(ctx, CHANNEL)) {
            Logs.log(ctx, "WARN", "notify", "下课提醒发送失败：通知渠道被关闭")
            return false
        }
        try {
            val now = System.currentTimeMillis()
            val curTitle = title.ifBlank { "本堂课" }
            val hasNext = nextTitle.isNotBlank()
            val nextWhen = listOf(
                nextDay.takeIf { it.isNotBlank() && it != "今天" } ?: "",
                nextTime.substringBefore("-").takeIf { it.isNotBlank() } ?: "",
                nextLocation.ifBlank { "" }
            ).filter { it.isNotBlank() }.joinToString(" · ")
            val short = if (hasNext) {
                buildString {
                    append("下节课：").append(nextTitle)
                    if (nextWhen.isNotBlank()) append(" · ").append(nextWhen)
                }
            } else "今天的课结束啦，后续没有课程"
            val big = buildString {
                append("《").append(curTitle).append("》已下课")
                if (hasNext) {
                    append("\n下节课：").append(nextTitle)
                    val whenText = listOf(nextDay, nextTime).filter { it.isNotBlank() }.joinToString(" ")
                    val jcPart = if (nextJc.isNotBlank()) "（$nextJc）" else ""
                    if (whenText.isNotBlank() || jcPart.isNotBlank()) append("\n时间：").append(whenText).append(jcPart)
                    append("\n地点：").append(nextLocation.ifBlank { "教室待定" })
                    if (nextTeacher.isNotBlank()) append("\n教师：").append(nextTeacher)
                } else {
                    append("\n接下来没有课了，好好休息")
                }
            }
            val pi = openAppPi(ctx, REQ_OPEN)
            val b = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_kb)
                .setColor(COLOR)
                .setContentTitle("下课了 · $curTitle")
                .setContentText(short)
                .setStyle(NotificationCompat.BigTextStyle().bigText(big))
                .setLargeIcon(largeIcon(ctx))
                .setSubText("我的课表 · 下课提醒")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setShowWhen(true)
                .setWhen(now)
            if (pi != null) {
                b.setContentIntent(pi)
                b.addAction(R.drawable.ic_stat_kb, "查看课表", pi)
            }
            val timeout = if (test) 45_000L else ((endMs + 30 * 60_000L) - now).coerceAtLeast(60_000L)
            if (timeout > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) b.setTimeoutAfter(timeout)
            NotificationManagerCompat.from(ctx).notify(id, b.build())
            Logs.log(ctx, "INFO", "notify", "已发送下课提醒：$curTitle → 下节课 ${nextTitle.ifBlank { "无" }}")
            return true
        } catch (e: SecurityException) {
            Logs.log(ctx, "WARN", "notify", "下课提醒发送失败(无权限): ${e.message}")
            return false
        } catch (e: Exception) {
            Logs.log(ctx, "ERR", "notify", "下课提醒发送异常: ${e.message}")
            return false
        }
    }

    /**
     * 测试通知：不再发送示例/测试文案，而是按当前真实课表找出「下一条将要触发的提醒」
     * （可能是正在上的这节下课提醒，也可能是下一节课的课前提醒），用真实内容和样式发送。
     */
    /** 按当前真实课表找出下一条将要触发的提醒（课前或下课），没有则返回 null */
    fun nextReminderItem(ctx: Context): JSONObject? {
        val cfg = Store.loadCfg()
        val courses = parseCourses(Store.fullJson)
        if (courses.isEmpty()) return null
        val events = Events.buildEvents(courses, parseZc(Store.zcJson), Store.loadPeriods(), "")
        if (events.isEmpty()) return null
        val now = System.currentTimeMillis()
        val items = Events.buildReminders(events, if (cfg.notify > 0) cfg.notify else 0, cfg.endNotify, now)
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            if (o.optLong("ts", 0L) > now) return o
        }
        return null
    }

    fun test(ctx: Context): Pair<Boolean, String> {
        ensureChannel(ctx)
        if (!canNotify(ctx)) return false to "系统通知总开关未开启"
        if (!channelEnabled(ctx, CHANNEL)) return false to "「上课 / 下课提醒」通知渠道被关闭，请在系统通知设置中开启"
        val cfg = Store.loadCfg()
        val courses = parseCourses(Store.fullJson)
        if (courses.isEmpty()) return false to "本地还没有课表，请先登录获取课表"
        if (cfg.notify <= 0 && !cfg.endNotify) return false to "上课提醒和下课提醒都已关闭，请先开启一项"
        val events = Events.buildEvents(courses, parseZc(Store.zcJson), Store.loadPeriods(), "")
        if (events.isEmpty()) return false to "课表里暂时没有可提醒的课程"
        val now = System.currentTimeMillis()
        val item = nextReminderItem(ctx) ?: return false to "当前课表里没有后续课程可提醒"
        val kind = item.optString("kind", "before")
        val sent = if (kind == "after") {
            showEndReminder(
                ctx,
                title = item.optString("title", ""),
                location = item.optString("location", ""),
                teacher = item.optString("teacher", ""),
                jc = item.optString("jc", ""),
                timeText = item.optString("time", ""),
                nextTitle = item.optString("nextTitle", ""),
                nextLocation = item.optString("nextLocation", ""),
                nextTeacher = item.optString("nextTeacher", ""),
                nextJc = item.optString("nextJc", ""),
                nextTime = item.optString("nextTime", ""),
                nextDay = item.optString("nextDay", ""),
                endMs = item.optLong("end", item.optLong("ts", now)),
                id = TEST_ID,
                test = true
            )
        } else {
            showReminder(
                ctx,
                title = item.optString("title", "上课提醒"),
                location = item.optString("location", ""),
                teacher = item.optString("teacher", ""),
                jc = item.optString("jc", ""),
                timeText = item.optString("time", ""),
                minutes = item.optInt("minutes", if (cfg.notify > 0) cfg.notify else 10),
                startMs = item.optLong("start", now),
                id = TEST_ID,
                test = true
            )
        }
        if (!sent) return false to "通知发送失败，请查看运行日志"
        Logs.log(ctx, "INFO", "notify", "测试通知按真实课表发送（${if (kind == "after") "下课提醒" else "课前提醒"}）：${item.optString("title", "")}")
        val imp = channelImportance(ctx, CHANNEL)
        val hint = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && imp < NotificationManager.IMPORTANCE_HIGH ->
                "（渠道重要性偏低，可能不弹横幅）"
            isDndActive(ctx) -> "（勿扰模式开启，可能被静音）"
            else -> ""
        }
        return true to hint
    }
}
