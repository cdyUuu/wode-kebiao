package com.kb.local

import android.content.Context
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density).toInt()

fun Context.col(id: Int): Int = ContextCompat.getColor(this, id)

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
