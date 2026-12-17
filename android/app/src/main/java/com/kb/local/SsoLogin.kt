package com.kb.local

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 学校统一身份认证（金智 SSO）纯 HTTP 登录：
 *  - GET 登录页解析 login-croypto / login-page-flowkey
 *  - 密码用 AES-128-CBC（key=croypto 的 Base64 解码，IV 全 0，PKCS7 填充）加密
 *  - POST /login 后手动跟随 302/307 重定向并维护各域名/路径的 Cookie
 *  - 若服务端要求校验码：本地离线 OCR 识别蓝色校验码后携带 captcha_code 自动重试（最多 3 次）
 *  - 最终从教务域名 /jwglxt 路径提取有效 Cookie 串
 * 仍失败时返回 NeedCaptcha，由界面回退到内置登录页手动输入。
 */
object SsoLogin {
    private const val SSO_BASE = "https://sso.hnslsdxy.com"
    private const val LOGIN_URL = "$SSO_BASE/login?service=http:%2F%2Fzfjw.hnslsdxy.com%2Fsso%2Fjasiglogin"
    private const val CAPTCHA_URL = "$SSO_BASE/api/protected/captcha/generate/DEFAULT"
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    sealed class Result {
        data class Success(val cookie: String) : Result()
        data class NeedCaptcha(val message: String = "需要输入验证码") : Result()
        data class Fail(val message: String) : Result()
    }

    private data class Cookie(val domain: String, val path: String, val name: String, val value: String)

    private class Jar {
        private val list = ArrayList<Cookie>()

        fun store(header: String, requestHost: String) {
            val parts = header.split(";").map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) return
            val nv = parts[0].split("=", limit = 2)
            if (nv.size != 2) return
            val name = nv[0].trim()
            val value = nv[1].trim()
            var path = "/"
            var domain = requestHost.lowercase()
            var expire = false
            for (a in parts.drop(1)) {
                val kv = a.split("=", limit = 2)
                val k = kv[0].trim().lowercase()
                val v = kv.getOrNull(1)?.trim() ?: ""
                when (k) {
                    "path" -> if (v.isNotEmpty()) path = v
                    "domain" -> if (v.isNotEmpty()) domain = v.trimStart('.').lowercase()
                    "max-age" -> if ((v.toLongOrNull() ?: 1L) <= 0L) expire = true
                    "expires" -> if (v.contains("1970") || v.contains("1969")) expire = true
                }
            }
            list.removeAll { it.domain == domain && it.path == path && it.name == name }
            if (!expire && value != "deleteMe") list.add(Cookie(domain, path, name, value))
        }

        fun headerFor(url: URL): String {
            val host = url.host.lowercase()
            val path = url.path.ifBlank { "/" }
            return list.filter { c ->
                val domainOk = host == c.domain || host.endsWith("." + c.domain)
                val p = if (c.path.endsWith("/")) c.path else c.path + "/"
                val pathOk = c.path == "/" || path == c.path || path.startsWith(p)
                domainOk && pathOk
            }.joinToString("; ") { "${it.name}=${it.value}" }
        }
    }

    private class Resp(val code: Int, val url: String, val body: String)

    private fun encrypt(text: String, croypto: String): String {
        val key = Base64.decode(croypto, Base64.DEFAULT)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16)))
        return Base64.encodeToString(cipher.doFinal(text.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun storeCookies(conn: HttpURLConnection, jar: Jar, host: String) {
        try {
            for ((k, vals) in conn.headerFields) {
                if (k != null && k.equals("Set-Cookie", ignoreCase = true)) {
                    for (sc in vals) jar.store(sc, host)
                }
            }
        } catch (_: Exception) {}
    }

    /** 发送请求并手动跟随重定向（HttpURLConnection 默认跟随会丢中间 Set-Cookie） */
    private fun request(
        jar: Jar,
        urlStr: String,
        method: String = "GET",
        form: String? = null,
        headers: Map<String, String> = emptyMap()
    ): Resp {
        var current = urlStr
        var m = method
        var body = form
        var redirects = 0
        while (true) {
            val url = URL(current)
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.requestMethod = m
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            val ck = jar.headerFor(url)
            if (ck.isNotEmpty()) conn.setRequestProperty("Cookie", ck)
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(body) }
            }
            val code = conn.responseCode
            storeCookies(conn, jar, url.host)
            val loc = conn.getHeaderField("Location")
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = try {
                stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            } catch (_: Exception) { "" }
            conn.disconnect()
            if ((code == 301 || code == 302 || code == 303 || code == 307 || code == 308) &&
                !loc.isNullOrBlank() && redirects < 10) {
                current = URL(url, loc).toString()
                m = "GET"
                body = null
                redirects++
                continue
            }
            return Resp(code, current, text)
        }
    }

    /** 下载二进制内容（校验码图片），不经过字符串解码 */
    private fun requestBytes(jar: Jar, urlStr: String, headers: Map<String, String> = emptyMap()): ByteArray? {
        return try {
            val url = URL(urlStr)
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            val ck = jar.headerFor(url)
            if (ck.isNotEmpty()) conn.setRequestProperty("Cookie", ck)
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            val code = conn.responseCode
            storeCookies(conn, jar, url.host)
            val bytes = if (code == 200) {
                try {
                    conn.inputStream.use { ins ->
                        val bos = ByteArrayOutputStream()
                        val buf = ByteArray(4096)
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            bos.write(buf, 0, n)
                        }
                        bos.toByteArray()
                    }
                } catch (_: Exception) { null }
            } else null
            conn.disconnect()
            bytes
        } catch (_: Exception) { null }
    }

    private fun parseTag(html: String, id: String): String =
        Regex("id=\"" + Regex.escape(id) + "\"[^>]*>([^<]*)<").find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()

    private fun parseError(body: String): String =
        Regex("id=\"login-error-msg\"[^>]*>([\\s\\S]*?)</div>")
            .find(body)?.groupValues?.getOrNull(1)
            ?.replace(Regex("<[^>]+>"), "")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()

    private fun needsCaptcha(body: String, msg: String): Boolean =
        msg.contains("验证码") || msg.contains("校验码") ||
            msg.contains("reCAPTCHA", ignoreCase = true) ||
            body.contains("校验码不区分大小写")

    private fun postLogin(
        jar: Jar, username: String, password: String,
        croypto: String, flowkey: String, captchaCode: String?
    ): Resp {
        val form = buildString {
            append("username=").append(URLEncoder.encode(username, "UTF-8"))
            append("&type=UsernamePassword")
            append("&_eventId=submit")
            append("&execution=").append(URLEncoder.encode(flowkey, "UTF-8"))
            append("&croypto=").append(URLEncoder.encode(croypto, "UTF-8"))
            append("&password=").append(URLEncoder.encode(encrypt(password, croypto), "UTF-8"))
            append("&captcha_payload=").append(URLEncoder.encode(encrypt("{}", croypto), "UTF-8"))
            if (!captchaCode.isNullOrBlank()) {
                append("&captcha_code=").append(URLEncoder.encode(captchaCode, "UTF-8"))
            }
        }
        return request(
            jar, "$SSO_BASE/login", "POST", form,
            mapOf("Referer" to LOGIN_URL, "Origin" to SSO_BASE)
        )
    }

    /** 检查是否已经真正登录成功，成功则返回可用的教务 Cookie 串 */
    private fun successCookie(jar: Jar, resp: Resp): String? {
        val finalLower = resp.url.lowercase()
        if (finalLower.contains("zfjw.hnslsdxy.com") && finalLower.contains("/jwglxt/") &&
            !finalLower.contains("login_slogin") && !finalLower.contains("jasiglogin")) {
            val cookie = jar.headerFor(URL("https://zfjw.hnslsdxy.com/jwglxt/kbcx/xskbcxZccx_cxXskbcxIndex.html?gnmkdm=N2154"))
            if (cookie.contains("JSESSIONID")) return cookie
        }
        return null
    }

    fun login(username: String, password: String): Result {
        return try {
            val jar = Jar()
            val page = request(jar, LOGIN_URL)
            if (page.code != 200) return Result.Fail("统一认证页面加载失败（HTTP ${page.code}）")
            var croypto = parseTag(page.body, "login-croypto")
            var flowkey = parseTag(page.body, "login-page-flowkey")
            if (croypto.isBlank() || flowkey.isBlank()) return Result.Fail("统一认证页面解析失败")

            var resp = postLogin(jar, username, password, croypto, flowkey, null)
            successCookie(jar, resp)?.let { return Result.Success(it) }
            var msg = parseError(resp.body)

            // 若服务端要求校验码（或被风控触发），本地 OCR 识别后自动重试
            var captchaUsed = 0
            var ocrAttempts = 0
            while (captchaUsed < 3 && ocrAttempts < 4 && needsCaptcha(resp.body, msg)) {
                // 失败响应里带有新的 croypto / flowkey
                val nc = parseTag(resp.body, "login-croypto")
                val nf = parseTag(resp.body, "login-page-flowkey")
                if (nc.isNotBlank() && nf.isNotBlank()) {
                    croypto = nc; flowkey = nf
                } else {
                    val p = request(jar, LOGIN_URL)
                    val pc = parseTag(p.body, "login-croypto")
                    val pf = parseTag(p.body, "login-page-flowkey")
                    if (pc.isNotBlank() && pf.isNotBlank()) { croypto = pc; flowkey = pf }
                }
                val img = requestBytes(jar, CAPTCHA_URL, mapOf("Referer" to LOGIN_URL))
                if (img == null) {
                    try { Logs.log(Store.ctx(), "WARN", "ocr", "校验码图片获取失败") } catch (_: Exception) {}
                    break
                }
                val code = CaptchaOcr.recognize(img)
                if (code == null) {
                    ocrAttempts++
                    try { Logs.log(Store.ctx(), "WARN", "ocr", "校验码识别失败（第 $ocrAttempts 次）") } catch (_: Exception) {}
                    continue
                }
                try { Logs.log(Store.ctx(), "INFO", "ocr", "校验码识别成功，自动提交登录") } catch (_: Exception) {}
                captchaUsed++
                resp = postLogin(jar, username, password, croypto, flowkey, code)
                successCookie(jar, resp)?.let { return Result.Success(it) }
                msg = parseError(resp.body)
                if (!needsCaptcha(resp.body, msg)) break
            }

            if (needsCaptcha(resp.body, msg)) return Result.NeedCaptcha(msg.ifBlank { "需要输入验证码" })
            Result.Fail(msg.ifBlank { "登录未成功（HTTP ${resp.code}）" })
        } catch (e: Exception) {
            Result.Fail("网络异常：${e.message ?: "请连接校园网 WiFi（Shuiyuan）"}")
        }
    }
}
