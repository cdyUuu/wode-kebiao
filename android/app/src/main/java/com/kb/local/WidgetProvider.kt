package com.kb.local

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** 桌面小组件：只显示「当前周」今天真实要上的课（按 zcd 周次过滤，修复满课 bug） */
class WidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) updateOne(context, appWidgetManager, id)
    }

    private data class WItem(val jc: String, val name: String, val room: String, val start: Int, val single: Int)

    companion object {
        fun updateAll(context: Context) {
            val awm = AppWidgetManager.getInstance(context)
            val ids = awm.getAppWidgetIds(ComponentName(context, WidgetProvider::class.java))
            for (id in ids) updateOne(context, awm, id)
        }

        private fun updateOne(context: Context, awm: AppWidgetManager, id: Int) {
            val rv = RemoteViews(context.packageName, R.layout.widget_layout)
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            if (launch != null) {
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
                rv.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 0, launch, flags))
            }

            var title = "我的课表"
            val body = StringBuilder()
            try {
                val payloadStr = Store.payloadJson
                val cfg = Store.loadCfg()
                val authed = payloadStr?.let { JSONObject(it).optBoolean("authed", false) } ?: false
                if (payloadStr.isNullOrBlank() || !authed) {
                    title = "我的课表"
                    body.append("尚未登录\n点开应用登录后获取课表")
                } else {
                    val p = JSONObject(payloadStr)
                    val kb = p.optJSONArray("kbList") ?: JSONArray()
                    val periods = p.optJSONObject("periods")
                    val zcList = parseZc(p.optJSONArray("zcList")?.toString() ?: "[]")
                    val storedWeek = p.optInt("week", 1)
                    val week = if (storedWeek > 0) storedWeek else inferCurrentWeek(zcList, 1)

                    val dow = ((Calendar.getInstance().get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
                    val dowName = listOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")[dow]
                    title = "今日课程 · $dowName · 第${week}周"

                    val list = ArrayList<WItem>()
                    for (i in 0 until kb.length()) {
                        val c = kb.optJSONObject(i) ?: continue
                        if (c.optString("xqj", "0").toIntOrNull() != dow) continue
                        val zcd = c.optString("zcd", "")
                        // 关键修复：必须按周次过滤，不能把整学期同一天的课全列出来
                        if (!weekMatch(zcd, week)) continue
                        val jcs = c.optString("jcs", "")
                        val nums = Regex("\\d+").findAll(jcs).map { it.value.toInt() }.toList()
                        if (nums.isEmpty()) continue
                        val firstJc = nums[0]
                        val span = if (nums.size > 1 && nums[1] >= firstJc) nums[1] - firstJc + 1 else 1
                        var start = 24 * 60
                        val pa = periods?.optJSONArray(firstJc.toString())
                        if (pa != null && pa.length() > 0) start = hm2min(pa.optString(0, ""))
                        list.add(WItem("${jcs}节", c.optString("kcmc", ""), c.optString("cdmc", ""), start, span))
                    }
                    list.sortBy { it.start }

                    if (list.isEmpty()) {
                        body.append("今天没有课，好好休息 ☕")
                    } else {
                        val nowMin = nowMinutes()
                        val next = list.firstOrNull { it.start >= nowMin }
                        if (next != null) {
                            body.append("下一节 ").append(next.jc).append(" ").append(next.name)
                            if (next.room.isNotBlank()) body.append("\n").append(next.room)
                            body.append("\n\n")
                        }
                        val totalPeriods = list.sumOf { it.single }
                        body.append("今日共 ").append(list.size).append(" 门课 · ").append(totalPeriods).append(" 节：\n")
                        for (it in list.take(4)) {
                            body.append("• ").append(it.jc).append(" ").append(it.name)
                            if (it.room.isNotBlank()) body.append(" @").append(it.room)
                            body.append("\n")
                        }
                    }
                }
            } catch (e: Exception) {
                title = "我的课表"
                body.setLength(0)
                body.append("点开应用查看课表")
            }

            rv.setTextViewText(R.id.widget_title, title)
            rv.setTextViewText(R.id.widget_body, body.toString().trimEnd())
            awm.updateAppWidget(id, rv)
        }
    }
}
