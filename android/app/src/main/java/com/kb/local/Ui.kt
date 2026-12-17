package com.kb.local

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density).toInt()

fun Context.col(id: Int): Int = ContextCompat.getColor(this, id)

/** 统一的字号阶梯（sp）：最小 11，正文 15，标题 17/22 */
object Type {
    const val TITLE = 22f
    const val HEADLINE = 17f
    const val BODY = 15f
    const val SUBHEAD = 13f
    const val CAPTION = 12f
    const val MICRO = 11f
}

fun Context.isNight(): Boolean =
    (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

fun Context.rounded(color: Int, radius: Int, stroke: Int? = null, strokeW: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = radius.toFloat()
        if (stroke != null && strokeW > 0) setStroke(strokeW, stroke)
    }

fun Context.roundedTop(color: Int, radius: Int): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        val r = radius.toFloat()
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }

/** 圆角水波纹背景：自定义按钮也有按压反馈（buttons.md › Best practices） */
fun Context.rippleBg(fill: Int, radius: Int, ripple: Int = 0x1F000000): RippleDrawable {
    val content = rounded(fill, radius)
    val mask = rounded(Color.WHITE, radius)
    return RippleDrawable(ColorStateList.valueOf(ripple), content, mask)
}

fun Context.rippleBgStroke(fill: Int, radius: Int, stroke: Int, strokeW: Int = 1, ripple: Int = 0x1F000000): RippleDrawable {
    val content = rounded(fill, radius, stroke, strokeW)
    val mask = rounded(Color.WHITE, radius)
    return RippleDrawable(ColorStateList.valueOf(ripple), content, mask)
}

fun View.touchTarget(minDp: Int = 48) {
    minimumHeight = context.dp(minDp)
    minimumWidth = context.dp(minDp)
}

/** 单色图标：统一视觉语言，颜色随语义色走（light / dark 自动适配） */
fun Context.iconView(resId: Int, tint: Int, sizeDp: Int = 24): ImageView =
    ImageView(this).apply {
        setImageResource(resId)
        imageTintList = ColorStateList.valueOf(tint)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        layoutParams = android.view.ViewGroup.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

fun TextView.iconStart(resId: Int, tint: Int, sizeDp: Int = 18) {
    val d = ContextCompat.getDrawable(context, resId)?.mutate()
    d?.setTintList(ColorStateList.valueOf(tint))
    d?.setBounds(0, 0, context.dp(sizeDp), context.dp(sizeDp))
    setCompoundDrawables(d, null, null, null)
    compoundDrawablePadding = context.dp(8)
}

/** 统一顶部/底部系统栏图标明暗，浅色背景不再出现白字白图标 */
fun Activity.applySystemBars() {
    val night = isNight()
    try {
        window.statusBarColor = col(R.color.bg)
        window.navigationBarColor = col(R.color.card)
    } catch (_: Exception) {}
    WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = !night
        isAppearanceLightNavigationBars = !night
    }
}

/** 选项选择器：替代系统 Spinner，行高 ≥ 48dp、字号跟随主题 */
fun Context.pickOption(title: String, options: List<String>, selected: Int, onPick: (Int) -> Unit) {
    AlertDialog.Builder(this)
        .setTitle(title)
        .setSingleChoiceItems(options.toTypedArray(), selected.coerceIn(-1, options.size - 1)) { d, which ->
            onPick(which)
            d.dismiss()
        }
        .setNegativeButton("取消", null)
        .show()
}

fun Drawable.tint(color: Int): Drawable {
    mutate().setTintList(ColorStateList.valueOf(color))
    return this
}
