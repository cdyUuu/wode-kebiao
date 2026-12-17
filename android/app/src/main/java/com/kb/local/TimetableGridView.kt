package com.kb.local

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat

/**
 * 原生「星期 × 节次」表格视图：
 * - 纸面浅色课程卡 + 左侧色条 + 墨色文字（对比度 ≥ 4.5:1）
 * - 今天列使用浅色底 + 标题胶囊标记（不只靠颜色区分）
 * - 字号与行高随系统字体缩放自适应
 * - 按下课程卡有按压反馈
 */
class TimetableGridView(context: Context) : View(context) {

    var week: Int = 1
    var courses: List<Course> = emptyList()
    var periods: Map<Int, Pair<String, String>> = DEFAULT_PERIODS
    var todayIdx: Int = -1
    var mondayDay: Int = 0
    var dayDates: IntArray = IntArray(0)
    var onCourseClick: ((Course) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val fontScale = resources.configuration.fontScale.coerceIn(1f, 1.45f)
    private val rowH = 58f * d * maxOf(1f, fontScale * 0.96f)
    private val headH = 46f * d * maxOf(1f, fontScale * 0.9f)
    private val leftW = 38f * d
    private val gap = 2.5f * d
    private val hit = ArrayList<Pair<RectF, Course>>()
    private var pressed: Course? = null
    private val textScale = minOf(resources.displayMetrics.scaledDensity, d * 1.45f)

    private val pText = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pSmall = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f }
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pCard = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pHead = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pPill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pInk = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pMeta = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pPress = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardPath = Path()
    private val dayNames = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    private val courseInk = intArrayOf(
        R.color.c1, R.color.c2, R.color.c3, R.color.c4,
        R.color.c5, R.color.c6, R.color.c7, R.color.c8
    )
    private val courseBg = intArrayOf(
        R.color.c1_bg, R.color.c2_bg, R.color.c3_bg, R.color.c4_bg,
        R.color.c5_bg, R.color.c6_bg, R.color.c7_bg, R.color.c8_bg
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (headH + PERIOD_ROWS.size * rowH + 4 * d).toInt()
        setMeasuredDimension(w, h)
    }

    private fun color(id: Int): Int = ContextCompat.getColor(context, id)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val colW = (w - leftW) / 7f
        val line = color(R.color.line)
        val textColor = color(R.color.text)
        val muted = color(R.color.muted)
        val accent = color(R.color.accent)
        val primary = color(R.color.primary)

        pText.textSize = 12f * textScale
        pSmall.textSize = 11f * textScale
        pHead.textSize = 12f * textScale
        pLine.color = line

        // 今天列：浅色底
        if (todayIdx in 1..7) {
            pFill.color = color(R.color.soft)
            canvas.drawRect(leftW + (todayIdx - 1) * colW, 0f, leftW + todayIdx * colW, height.toFloat(), pFill)
        }

        // 表头
        pHead.textAlign = Paint.Align.CENTER
        val cornerY = headH / 2f - (pHead.ascent() + pHead.descent()) / 2f
        pHead.color = muted
        pHead.isFakeBoldText = true
        canvas.drawText("节次", leftW / 2f, cornerY + 5 * d, pHead)
        for (i in 0 until 7) {
            val cx = leftW + (i + 0.5f) * colW
            val isToday = todayIdx == i + 1
            val dayY = headH * 0.42f
            if (isToday) {
                // 今天的标题加实心胶囊，白字，避免仅靠颜色区分
                val tw = pHead.measureText(dayNames[i])
                val pr = RectF(cx - tw / 2f - 7 * d, dayY - 10 * d, cx + tw / 2f + 7 * d, dayY + 9 * d)
                pPill.color = primary
                canvas.drawRoundRect(pr, 9 * d, 9 * d, pPill)
                pHead.color = Color.WHITE
            } else {
                pHead.color = textColor
            }
            pHead.isFakeBoldText = true
            canvas.drawText(dayNames[i], cx, dayY + 4.5f * d, pHead)
            val dayNum = if (i < dayDates.size) dayDates[i] else if (mondayDay > 0) mondayDay + i else 0
            if (dayNum > 0) {
                pSmall.color = if (isToday) accent else muted
                pSmall.textAlign = Paint.Align.CENTER
                pSmall.isFakeBoldText = isToday
                canvas.drawText("${dayNum}日", cx, headH - 5 * d, pSmall)
            }
        }
        pHead.isFakeBoldText = false
        pSmall.isFakeBoldText = false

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
            pText.textSize = 12f * textScale
            canvas.drawText("$jc", leftW / 2f, y0 + rowH / 2f - 5 * d, pText)
            pText.isFakeBoldText = false
            pText.textSize = 10f * textScale
            pText.color = muted
            if (t.first.isNotBlank()) {
                canvas.drawText(t.first, leftW / 2f, y0 + rowH / 2f + 8 * d, pText)
                canvas.drawText(t.second, leftW / 2f, y0 + rowH / 2f + 19 * d, pText)
            }
        }

        // 课程卡片
        hit.clear()
        val list = courses.filter { weekMatch(it.zcd, week) }
        for (c in list) {
            if (c.xqj !in 1..7) continue
            val (s, e) = jcRange(c.jcs)
            if (s !in 1..10) continue
            val top = headH + (s - 1) * rowH + gap
            val bottom = headH + minOf(e, 10) * rowH - gap
            val left = leftW + (c.xqj - 1) * colW + gap
            val right = leftW + c.xqj * colW - gap
            if (right <= left || bottom <= top) continue
            val rect = RectF(left, top, right, bottom)
            var h = 0
            for (ch in c.kcmc) h = (h * 31 + ch.code) and 0x7fffffff
            val ci = h % courseInk.size
            val ink = color(courseInk[ci])
            val bg = color(courseBg[ci])

            // 纸面底 + 左侧色条
            cardPath.reset()
            cardPath.addRoundRect(rect, 8 * d, 8 * d, Path.Direction.CW)
            pCard.color = bg
            canvas.drawRoundRect(rect, 8 * d, 8 * d, pCard)
            canvas.save()
            canvas.clipPath(cardPath)
            pCard.color = ink
            canvas.drawRect(rect.left, rect.top, rect.left + 3 * d, rect.bottom, pCard)
            canvas.restore()
            hit.add(rect to c)

            if (pressed === c) {
                pPress.color = 0x16000000
                canvas.drawRoundRect(rect, 8 * d, 8 * d, pPress)
            }

            val contentLeft = rect.left + 6 * d
            val maxW = rect.width() - 10 * d
            canvas.save()
            canvas.clipRect(contentLeft, rect.top + 3 * d, rect.right - 4 * d, rect.bottom - 2 * d)
            pInk.color = ink
            pInk.isFakeBoldText = true
            pInk.textSize = 11f * textScale
            var ty = rect.top + 16 * d
            val lineH = 13f * textScale
            val line1 = fitText(c.kcmc, pInk, maxW)
            canvas.drawText(line1, contentLeft, ty, pInk)
            if (line1.length < c.kcmc.length && ty + lineH < rect.bottom - 2 * d) {
                val rest = c.kcmc.substring(line1.length)
                ty += lineH
                val line2 = fitText(rest, pInk, maxW)
                val shown = if (line2.length < rest.length) line2.dropLast(1) + "…" else line2
                canvas.drawText(shown, contentLeft, ty, pInk)
            }
            pInk.isFakeBoldText = false
            pMeta.color = ink
            pMeta.textSize = 10.5f * textScale
            ty += 13f * textScale
            if (c.cdmc.isNotBlank() && ty < rect.bottom - 2 * d) {
                val r1 = fitText(c.cdmc, pMeta, maxW)
                canvas.drawText(r1, contentLeft, ty, pMeta)
                if (r1.length < c.cdmc.length && ty + 12f * textScale < rect.bottom - 2 * d) {
                    ty += 12f * textScale
                    val rest = c.cdmc.substring(r1.length)
                    val r2 = fitText(rest, pMeta, maxW)
                    canvas.drawText(r2, contentLeft, ty, pMeta)
                }
            }
            canvas.restore()
        }

        // 供 TalkBack 朗读的摘要
        val desc = "第${week}周课表，共${list.size}门课"
        if (contentDescription?.toString() != desc) contentDescription = desc
    }

    private fun fitText(s: String, p: Paint, maxW: Float): String {
        if (s.isEmpty()) return s
        if (p.measureText(s) <= maxW) return s
        var n = s.length
        while (n > 1 && p.measureText(s.substring(0, n)) > maxW) n--
        return s.substring(0, n)
    }

    private fun courseAt(x: Float, y: Float): Course? {
        for ((r, c) in hit) if (r.contains(x, y)) return c
        return null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                pressed = courseAt(event.x, event.y)
                invalidate()
                return pressed != null
            }
            MotionEvent.ACTION_MOVE -> {
                val now = courseAt(event.x, event.y)
                if (now !== pressed) { pressed = now; invalidate() }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val target = courseAt(event.x, event.y)
                val was = pressed
                pressed = null
                invalidate()
                if (target != null && target === was) {
                    performClick()
                    onCourseClick?.invoke(target)
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = null
                invalidate()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
