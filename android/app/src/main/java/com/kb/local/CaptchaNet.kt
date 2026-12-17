package com.kb.local

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * 轻量验证码识别网络（纯 Kotlin 推理，无第三方依赖）。
 *
 * 结构（输入 1x40x96 灰度反向图）：
 *   Conv(1→32) + ReLU + MaxPool2 -> 20x48
 *   Conv(32→64) + ReLU + MaxPool2 -> 10x24
 *   Conv(64→96) + ReLU + MaxPool(2,2) -> 5x12
 *   Conv(96→96) + ReLU + 高度均值池化 -> 96x12
 *   Linear(96→12) 逐时间步输出 -> CTC 贪心解码
 * BatchNorm 已折叠进卷积权重；字符集固定为 11 个字符，模型约 620KB。
 */
class CaptchaNet(private val w: FloatArray) {

    private val c1W = FloatArray(32 * 1 * 9)
    private val c1B = FloatArray(32)
    private val c2W = FloatArray(64 * 32 * 9)
    private val c2B = FloatArray(64)
    private val c3W = FloatArray(96 * 64 * 9)
    private val c3B = FloatArray(96)
    private val c4W = FloatArray(96 * 96 * 9)
    private val c4B = FloatArray(96)
    private val fcW = FloatArray(12 * 96)
    private val fcB = FloatArray(12)

    init {
        var p = 0
        System.arraycopy(w, p, c1W, 0, c1W.size); p += c1W.size
        System.arraycopy(w, p, c1B, 0, c1B.size); p += c1B.size
        System.arraycopy(w, p, c2W, 0, c2W.size); p += c2W.size
        System.arraycopy(w, p, c2B, 0, c2B.size); p += c2B.size
        System.arraycopy(w, p, c3W, 0, c3W.size); p += c3W.size
        System.arraycopy(w, p, c3B, 0, c3B.size); p += c3B.size
        System.arraycopy(w, p, c4W, 0, c4W.size); p += c4W.size
        System.arraycopy(w, p, c4B, 0, c4B.size); p += c4B.size
        System.arraycopy(w, p, fcW, 0, fcW.size); p += fcW.size
        System.arraycopy(w, p, fcB, 0, fcB.size)
    }

    /** input: 40x96 灰度图（越大表示笔画越深），返回识别出的字符串（可能为空） */
    fun recognize(input: FloatArray): String {
        if (input.size != H * W) return ""
        var x = conv(input, 1, H, W, 32, c1W, 0, c1B, 0)
        x = pool2(x, 32, H, W)
        x = conv(x, 32, 20, 48, 64, c2W, 0, c2B, 0)
        x = pool2(x, 64, 20, 48)
        x = conv(x, 64, 10, 24, 96, c3W, 0, c3B, 0)
        x = pool2(x, 96, 10, 24)
        x = conv(x, 96, 5, 12, 96, c4W, 0, c4B, 0)
        // 高度方向 5 行取均值 -> 96x12
        val feat = FloatArray(96 * 12)
        for (c in 0 until 96) {
            val base = c * 5 * 12
            val outBase = c * 12
            for (t in 0 until 12) {
                var s = 0f
                for (y in 0 until 5) s += x[base + y * 12 + t]
                feat[outBase + t] = s / 5f
            }
        }
        // 逐时间步分类
        val sb = StringBuilder()
        var prev = -1
        for (t in 0 until 12) {
            var best = 0
            var bestVal = -Float.MAX_VALUE
            for (cl in 0 until 12) {
                var s = fcB[cl]
                val row = cl * 96
                for (c in 0 until 96) s += fcW[row + c] * feat[c * 12 + t]
                if (s > bestVal) { bestVal = s; best = cl }
            }
            if (best != prev && best != 0) sb.append(CHARS[best - 1])
            prev = best
        }
        return sb.toString()
    }

    private fun conv(
        input: FloatArray, cin: Int, h: Int, wd: Int, cout: Int,
        weight: FloatArray, wOff: Int, bias: FloatArray, bOff: Int
    ): FloatArray {
        val out = FloatArray(cout * h * wd)
        val plane = h * wd
        for (co in 0 until cout) {
            val outBase = co * plane
            val wCo = wOff + co * cin * 9
            for (ci in 0 until cin) {
                val inBase = ci * plane
                val wCi = wCo + ci * 9
                for (ky in 0..2) {
                    val iy = ky - 1
                    val yStart = max(0, -iy)
                    val yEnd = min(h, h - iy)
                    for (kx in 0..2) {
                        val ix = kx - 1
                        val xStart = max(0, -ix)
                        val xEnd = min(wd, wd - ix)
                        val wv = weight[wCi + ky * 3 + kx]
                        if (wv == 0f) continue
                        for (y in yStart until yEnd) {
                            val inRow = inBase + (y + iy) * wd
                            val outRow = outBase + y * wd
                            for (x in xStart until xEnd) {
                                out[outRow + x] += input[inRow + x + ix] * wv
                            }
                        }
                    }
                }
            }
            val b = bias[bOff + co]
            for (i in outBase until outBase + plane) {
                val v = out[i] + b
                out[i] = if (v > 0f) v else 0f
            }
        }
        return out
    }

    private fun pool2(x: FloatArray, c: Int, h: Int, wd: Int): FloatArray {
        val oh = h / 2
        val ow = wd / 2
        val out = FloatArray(c * oh * ow)
        for (ch in 0 until c) {
            val inBase = ch * h * wd
            val outBase = ch * oh * ow
            for (y in 0 until oh) {
                val r0 = inBase + (y * 2) * wd
                val r1 = r0 + wd
                val o = outBase + y * ow
                for (xx in 0 until ow) {
                    val a = x[r0 + xx * 2]
                    val b = x[r0 + xx * 2 + 1]
                    val cc = x[r1 + xx * 2]
                    val d = x[r1 + xx * 2 + 1]
                    out[o + xx] = max(max(a, b), max(cc, d))
                }
            }
        }
        return out
    }

    companion object {
        const val CHARS = "2348adepkwx"
        const val H = 40
        const val W = 96

        fun fromBytes(data: ByteArray): CaptchaNet {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(8)
            buf.get(magic)
            val count = buf.int
            val flat = FloatArray(count)
            buf.asFloatBuffer().get(flat)
            return CaptchaNet(flat)
        }
    }
}
