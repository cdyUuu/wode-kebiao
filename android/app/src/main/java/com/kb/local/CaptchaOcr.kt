package com.kb.local

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/**
 * 本地离线验证码识别（面向学校统一认证的蓝色 4 位校验码）。
 * 识别失败或图片格式异常时返回 null，由调用方回退到手动输入/内置网页登录。
 */
object CaptchaOcr {
    @Volatile
    private var net: CaptchaNet? = null

    private fun model(): CaptchaNet? {
        net?.let { return it }
        synchronized(this) {
            net?.let { return it }
            return try {
                val bytes = Store.ctx().assets.open("captcha_ocr.bin").use { it.readBytes() }
                CaptchaNet.fromBytes(bytes).also { net = it }
            } catch (e: Exception) {
                Logs.log(Store.ctx(), "WARN", "ocr", "校验码模型加载失败：${e.message}")
                null
            }
        }
    }

    /** 识别 PNG/JPEG 字节流；返回 4 位字符，失败返回 null */
    fun recognize(bytes: ByteArray): String? {
        if (bytes.size < 64) return null
        return try {
            val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val result = recognizeBitmap(src)
            src.recycle()
            result
        } catch (e: Exception) {
            Logs.log(Store.ctx(), "WARN", "ocr", "校验码识别异常：${e.message}")
            null
        }
    }

    fun recognizeBitmap(src: Bitmap): String? {
        val m = model() ?: return null
        // 先合成白底（验证码为透明背景），再缩放到 96x40，与训练预处理保持一致
        val white = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(white)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        val scaled = Bitmap.createScaledBitmap(white, CaptchaNet.W, CaptchaNet.H, true)
        val pixels = IntArray(CaptchaNet.W * CaptchaNet.H)
        scaled.getPixels(pixels, 0, CaptchaNet.W, 0, 0, CaptchaNet.W, CaptchaNet.H)
        white.recycle()
        if (scaled !== white) scaled.recycle()
        val input = FloatArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val gray = 0.299f * r + 0.587f * g + 0.114f * b
            input[i] = (255f - gray) / 255f
        }
        val text = m.recognize(input)
        return text.takeIf { it.length == 4 && it.all { c -> CaptchaNet.CHARS.indexOf(c) >= 0 } }
    }
}
