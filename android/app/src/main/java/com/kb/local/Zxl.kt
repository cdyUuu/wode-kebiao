package com.kb.local

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 智校乐（门禁 / 消费二维码）账号模块。
 *
 * 协议来自官方轻客户端（top.shuangmian.zhixiaole）：
 *  - 手机号 + 短信验证码登录：GET /v2/user/loginMobile?mobile=&smscode=
 *  - 发送验证码：GET /v2/user/forgetPwd?mobile=
 *  - 门禁码：GET /v2/vcard/doorQrcode，鉴权头 Authorization: <token>
 *  - 消费码：GET /v2/vcard/getQrcode，返回 data.code 即二维码文本，本地用 zxing 渲染。
 * 会话只保存在本机 SharedPreferences，不上传、不写入工程。
 */
object Zxl {
    private const val BASE = "https://apppro.zhixiaole.net"
    private const val UA = "Mozilla/5.0 (Linux; Android 13; M2012K11AC Build/TKQ1.220829.002) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    const val API_SEND_CODE = "/v2/user/forgetPwd"
    const val API_LOGIN = "/v2/user/loginMobile"
    const val API_DOOR_QR = "/v2/vcard/doorQrcode"
    const val API_PAY_QR = "/v2/vcard/getQrcode"
    const val API_QR_STATUS = "/v2/vcard/checkQrcodeStatus"
    const val API_USER_INFO = "/v2/user/getUserInfo"

    const val DEFAULT_PROVIDER = "1004"
    const val DEFAULT_SCHOOL = "34010"

    private const val PREF = "kb_zxl"
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    }

    data class Resp(val ok: Boolean, val code: Int, val message: String, val data: JSONObject?) {
        fun str(key: String): String {
            val v = data?.optString(key, "") ?: ""
            return if (v == "null") "" else v
        }
    }

    // ---------- 会话 ----------
    fun token(): String = sp.getString("token", "") ?: ""
    fun mobile(): String = sp.getString("mobile", "") ?: ""
    fun userid(): String = sp.getString("userid", "") ?: ""
    fun schoolId(): String = sp.getString("school_id", DEFAULT_SCHOOL) ?: DEFAULT_SCHOOL
    fun studentId(): String = sp.getString("student_id", "") ?: ""
    fun vcardNo(): String = sp.getString("vcard_no", "") ?: ""
    fun realname(): String = sp.getString("realname", "") ?: ""
    fun providerCode(): String = sp.getString("provider_code", DEFAULT_PROVIDER) ?: DEFAULT_PROVIDER
    fun logged(): Boolean = token().isNotBlank()

    fun saveVcard(v: String) { sp.edit().putString("vcard_no", v.trim()).apply() }
    fun saveProvider(v: String) { sp.edit().putString("provider_code", v.trim().ifBlank { DEFAULT_PROVIDER }).apply() }
    fun logout() { sp.edit().remove("token").apply() }

    /** 解析登录响应并保存会话（含 JWT payload 补充字段），逻辑对齐官方客户端 */
    fun saveSession(mobile: String, r: Resp) {
        var token = r.str("access_token").ifBlank { r.str("token") }
        var userid = r.str("id")
        var school = r.str("school_id")
        var student = r.str("student_id")
        var vcard = r.str("vcard_no")
        var realname = r.str("realname")
        val payload = jwtPayload(token)
        if (payload != null) {
            val info = payload.optJSONObject("user_info") ?: payload
            if (userid.isBlank()) userid = info.optString("id", "")
            if (school.isBlank()) school = info.optString("school_id", "")
            if (student.isBlank()) student = info.optString("student_id", "")
            if (realname.isBlank()) realname = info.optString("realname", "")
        }
        if (vcard.isBlank()) vcard = student
        sp.edit()
            .putString("token", token)
            .putString("mobile", mobile.trim())
            .putString("userid", userid)
            .putString("school_id", school.ifBlank { DEFAULT_SCHOOL })
            .putString("student_id", student)
            .putString("vcard_no", vcard)
            .putString("realname", realname)
            .apply()
    }

    // ---------- 接口 ----------
    fun sendCode(mobile: String): Resp =
        request(API_SEND_CODE, mapOf("mobile" to mobile.trim()), auth = false)

    fun login(mobile: String, smscode: String): Resp =
        request(API_LOGIN, mapOf("mobile" to mobile.trim(), "smscode" to smscode.trim()), auth = false)

    fun doorQrcode(): Resp = request(API_DOOR_QR, qrParams(), auth = true)
    fun payQrcode(): Resp = request(API_PAY_QR, qrParams(), auth = true)

    fun qrStatus(code: String): Resp {
        val p = qrParams().toMutableMap()
        p["code"] = code
        return request(API_QR_STATUS, p, auth = true)
    }

    fun userInfo(): Resp = request(API_USER_INFO, emptyMap(), auth = true)

    private fun qrParams(): Map<String, String> = linkedMapOf(
        "mobile" to mobile(),
        "user_id" to userid(),
        "userid" to userid(),
        "school_id" to schoolId(),
        "provider_code" to providerCode(),
        "vcard_no" to vcardNo()
    )

    private fun request(path: String, params: Map<String, String>, auth: Boolean): Resp {
        var conn: HttpURLConnection? = null
        try {
            val sb = StringBuilder(BASE).append(path)
            if (params.isNotEmpty()) {
                sb.append('?').append(params.entries.joinToString("&") { (k, v) ->
                    URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v.orEmpty(), "UTF-8")
                })
            }
            conn = URL(sb.toString()).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "application/json, text/plain, */*")
            conn.setRequestProperty("Referer", "$BASE/")
            if (auth && token().isNotBlank()) conn.setRequestProperty("Authorization", token())
            val http = conn.responseCode
            val stream = if (http >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (http >= 400) return Resp(false, -1, "HTTP $http", null)
            val j = JSONObject(text)
            val code = j.optInt("code", -1)
            val ok = code == 0 || code == 100 || j.optBoolean("success", false)
            return Resp(ok, code, j.optString("message", ""), j.optJSONObject("data"))
        } catch (e: Exception) {
            return Resp(false, -1, "网络异常：${e.javaClass.simpleName}${e.message?.let { " $it" } ?: ""}", null)
        } finally {
            conn?.disconnect()
        }
    }

    /** 解码 JWT 载荷（URL-safe Base64），用于补全登录响应字段 */
    fun jwtPayload(token: String): JSONObject? = try {
        val parts = token.split(".")
        if (parts.size < 2) null else {
            val raw = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            JSONObject(String(raw, Charsets.UTF_8))
        }
    } catch (_: Exception) {
        null
    }

    /** 本地把二维码文本渲染成位图（zxing），与官方客户端一致 */
    fun qrBitmap(text: String, size: Int): Bitmap? = try {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val w = matrix.width
        val h = matrix.height
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            px[y * w + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
        }
        Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    } catch (_: Exception) {
        null
    }
}
