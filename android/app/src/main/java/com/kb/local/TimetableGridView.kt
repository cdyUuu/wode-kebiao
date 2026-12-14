package com.kb.local

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat

/** 原生「星期 × 节次」表格视图：左侧节次时间轴 + 7 天列 + 课程卡片，支持点击 */
class TimetableGridView(context: Context) : View(context) {

    var week: Int = 1
    var courses: List<Course> = emptyList()
    var periods: Map<Int, Pair<String, String>> = DEFAULT_PERIODS
    var todayIdx: Int = -1
    var mondayDay: Int = 0
    var dayDates: IntArray = IntArray(0)
    var onCourseClick: ((Course) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val rowH = 56 * d
    private val headH = 42 * d
    private val leftW = 44 * d
    private val gap = 2.5f * d
    private val hit = ArrayList<Pair<RectF, Course>>()

    private val pText = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pSmall = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f }
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pCard = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pHead = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (headH + PERIOD_ROWS.size * rowH + 6 * d).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val colW = (w - leftW) / 7f
        val scaleDensity = resources.displayMetrics.scaledDensity
        pText.textSize = 11.5f * scaleDensity
        pSmall.textSize = 8f * scaleDensity
        pHead.textSize = 11f * scaleDensity
        pLine.color = ContextCompat.getColor(context, R.color.line)
        val textColor = ContextCompat.getColor(context, R.color.text)
        val muted = ContextCompat.getColor(context, R.color.muted)
        val card = ContextCompat.getColor(context, R.color.card)

        canvas.drawColor(card)

        if (todayIdx in 1..7) {
            pFill.color = ContextCompat.getColor(context, R.color.soft)
            canvas.drawRect(leftW + (todayIdx - 1) * colW, 0f, leftW + todayIdx * colW, height.toFloat(), pFill)
        }

        // 表头
        pHead.color = textColor
        pHead.textAlign = Paint.Align.CENTER
        pHead.isFakeBoldText = false
        val cornerY = headH / 2f - (pHead.ascent() + pHead.descent()) / 2f
        canvas.drawText("节次", leftW / 2f, cornerY, pHead)
        for (i in 0 until 7) {
            val cx = leftW + (i + 0.5f) * colW
            val isToday = todayIdx == i + 1
            pHead.color = if (isToday) ContextCompat.getColor(context, R.color.primary) else textColor
            pHead.isFakeBoldText = isToday
            canvas.drawText(dayNames[i], cx, cornerY - 6 * d, pHead)
            val dayNum = if (i < dayDates.size) dayDates[i] else if (mondayDay > 0) mondayDay + i else 0
            if (dayNum > 0) {
                pSmall.color = muted
                pSmall.textAlign = Paint.Align.CENTER
                canvas.drawText("${dayNum}日", cx, headH - 6 * d, pSmall)
            }
        }
        pHead.isFakeBoldText = false

        // 网格线
        canvas.drawLine(0f, headH, w, headH, pLine)
        canvas.drawLine(leftW, 0f, leftW, height.toFloat(), pLine)
        for (r in 0..PERIOD_ROWS.size) {
            val y = headH + r * rowH
            canvas.drawLine(0f, y, w, y, pLine)
        }
        for (i in 1..6) {
            val x = leftW + i * colW
            canvas.drawLine(x, headH, x, height.toFloat(), pLine)
        }

        // 左侧时间轴
        PERIOD_ROWS.forEachIndexed { idx, jc ->
            val t = periods[jc] ?: ("" to "")
            val y0 = headH + idx * rowH
            pText.color = textColor
            pText.textAlign = Paint.Align.CENTER
            pText.isFakeBoldText = true
            pText.textSize = 11f * scaleDensity
            canvas.drawText("$jc", leftW / 2f, y0 + rowH / 2f - 1 * d, pText)
            pText.isFakeBoldText = false
            pText.textSize = 7.5f * scaleDensity
            pText.color = muted
            canvas.drawText(t.first, leftW / 2f, y0 + rowH / 2f + 11 * d, pText)
            canvas.drawText(t.second, leftW / 2f, y0 + rowH / 2f + 20 * d, pText)
        }

        // 课程卡片
        hit.clear()
        val list = courses.filter { weekMatch(it.zcd, week) }
        val colors = intArrayOf(R.color.c1, R.color.c2, R.color.c3, R.color.c4, R.color.c5, R.color.c6, R.color.c7, R.color.c8)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (c in list) {
            if (c.xqj !in 1..7) continue
            val (s, e) = jcRange(c.jcs)
            if (s !in 1..10) continue
            val top = headH + (s - 1) * rowH + gap
            val bottom = headH + minOf(e, 10) * rowH - gap
            val left = leftW + (c.xqj - 1) * colW + gap
            val right = leftW + c.xqj * colW - gap
            val rect = RectF(left, top, right, bottom)
            var h = 0
            for (ch in c.kcmc) h = (h * 31 + ch.code) and 0x7fffffff
            pCard.color = ContextCompat.getColor(context, colors[h % colors.size])
            canvas.drawRoundRect(rect, 7 * d, 7 * d, pCard)
            hit.add(rect to c)

            val maxW = rect.width() - 8 * d
            canvas.save()
            canvas.clipRect(rect.left + 4 * d, rect.top + 3 * d, rect.right - 4 * d, rect.bottom - 2 * d)
            paint.color = Color.WHITE
            paint.textSize = 10f * scaleDensity
            paint.isFakeBoldText = true
            var ty = rect.top + 15 * d
            val line1 = fitText(c.kcmc, paint, maxW)
            canvas.drawText(line1, rect.left + 4 * d, ty, paint)
            if (line1.length < c.kcmc.length) {
                val rest = c.kcmc.substring(line1.length)
                ty += 12 * d
                val line2 = fitText(rest, paint, maxW)
                val shown = if (line2.length < rest.length) line2.dropLast(1) + "…" else line2
                canvas.drawText(shown, rect.left + 4 * d, ty, paint)
            }
            paint.isFakeBoldText = false
            paint.textSize = 8.5f * scaleDensity
            paint.color = Color.argb(235, 255, 255, 255)
            ty += 13 * d
            if (c.cdmc.isNotBlank() && ty < rect.bottom - 2 * d) {
                canvas.drawText(fitText(c.cdmc, paint, maxW), rect.left + 4 * d, ty, paint)
                ty += 11 * d
            }
            if (c.xm.isNotBlank() && ty < rect.bottom - 2 * d) {
                canvas.drawText(fitText(c.xm, paint, maxW), rect.left + 4 * d, ty, paint)
            }
            canvas.restore()
        }
    }

    private fun fitText(s: String, p: Paint, maxW: Float): String {
        if (s.isEmpty()) return s
        if (p.measureText(s) <= maxW) return s
        var n = s.length
        while (n > 1 && p.measureText(s.substring(0, n)) > maxW) n--
        return s.substring(0, n)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) return true
        if (event.action == MotionEvent.ACTION_UP) {
            for ((r, c) in hit) {
                if (r.contains(event.x, event.y)) {
                    onCourseClick?.invoke(c)
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }
}
