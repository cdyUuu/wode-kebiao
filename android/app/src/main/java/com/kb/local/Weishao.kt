package com.kb.local

import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 微哨（Weishao / 锐捷）纯 HTTP 登录，使用与教务相同的学工号和密码。
 * 登录成功后通过 OAuth 授权码回调换取办事大厅 relax.hnslsdxy.com 的 sid 会话，
 * 供内置 WebView 打开「故障报修」页面。
 */
object Weishao {
    const val API_BASE = "https://api.weishao.com.cn"
    const val RELAX_DOMAIN = "relax.hnslsdxy.com"
    /** 故障报修：服务介绍 + 申请表单页（需带 serviceCatalogId，直接打开 editor.view 会因缺少上下文而空白） */
    const val REPAIR_URL = "https://relax.hnslsdxy.com/relax/#/v2.workorder.serviceintroduce.introduce?serviceCatalogId=cbfe10e6-0c4a-11eb-9599-c380a7985883"

    /** 用户提供的微哨授权登录来源（已按页面格式编码，可直接拼接） */
    const val OAUTH_SOURCE = "/oauth/authorize?scope=base_api&response_type=code&redirect_uri=https%3A%2F%2Frelax.hnslsdxy.com%2Frelax%2Fauthc%2Flogin&state=%23%2Fcommon%2Foffice%2FapplyView%2Fcbfe10e6-0c4a-11eb-9599-c380a7985883%2Frequest&client_id=d84e087ddd316985"
    val LOGIN_URL: String = "$API_BASE/login?source=" + URLEncoder.encode(OAUTH_SOURCE, "UTF-8")
    const val AUTHORIZE_URL: String = API_BASE + OAUTH_SOURCE

    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    sealed class Result {
        data class Success(val sid: String) : Result()
        data class NeedCaptcha(val message: String) : Result()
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

        fun find(name: String, host: String): String? =
            list.lastOrNull { it.name == name && (host == it.domain || host.endsWith("." + it.domain)) }?.value
    }

    private class Resp(val code: Int, val url: String, val location: String?, val body: String)

    private fun storeCookies(conn: HttpURLConnection, jar: Jar, host: String) {
        try {
            for ((k, vals) in conn.headerFields) {
                if (k != null && k.equals("Set-Cookie", ignoreCase = true)) {
                    for (sc in vals) jar.store(sc, host)
                }
            }
        } catch (_: Exception) {}
    }

    private fun request(
        jar: Jar, urlStr: String, method: String = "GET", form: String? = null,
        follow: Boolean = true, referer: String? = null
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
            if (!referer.isNullOrBlank()) conn.setRequestProperty("Referer", referer)
            val ck = jar.headerFor(url)
            if (ck.isNotEmpty()) conn.setRequestProperty("Cookie", ck)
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
            if (follow && (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) &&
                !loc.isNullOrBlank() && redirects < 10) {
                current = URL(url, loc).toString()
                m = "GET"
                body = null
                redirects++
                continue
            }
            return Resp(code, current, loc, text)
        }
    }

    private fun parseCsrf(html: String): String =
        Regex("id\\s*=\\s*[\"']csrf[\"'][^>]*value\\s*=\\s*[\"']([^\"']+)[\"']")
            .find(html)?.groupValues?.getOrNull(1)?.trim().orEmpty()

    private fun parseMessage(body: String): String {
        Regex("\"message\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.getOrNull(1)?.let { return it }
        Regex("id=\"login-error-msg\"[^>]*>([\\s\\S]*?)</div>").find(body)?.groupValues?.getOrNull(1)?.let {
            return it.replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " ").trim()
        }
        return ""
    }

    fun login(username: String, password: String): Result {
        return try {
            val jar = Jar()
            val page = request(jar, LOGIN_URL)
            if (page.code != 200) return Result.Fail("微哨登录页加载失败（HTTP ${page.code}）")
            val csrf = parseCsrf(page.body)
            if (csrf.isBlank()) return Result.Fail("微哨登录页解析失败")

            val form = buildString {
                append("schoolcode=hnslsdxy")
                append("&username=").append(URLEncoder.encode(username, "UTF-8"))
                append("&password=").append(URLEncoder.encode(password, "UTF-8"))
                append("&verifyKey=").append(URLEncoder.encode(username + "_hnslsdxy", "UTF-8"))
                append("&verifyValue=")
                append("&ssokey=")
                append("&csrf=").append(URLEncoder.encode(csrf, "UTF-8"))
            }
            val resp = request(jar, LOGIN_URL, "POST", form, follow = false, referer = LOGIN_URL)
            val loc = resp.location.orEmpty()
            val okRedirect = resp.code in 301..308 &&
                (loc.contains(RELAX_DOMAIN) || loc.contains("/oauth/authorize"))
            if (!okRedirect) {
                val msg = parseMessage(resp.body)
                val needCaptcha = loc.contains("c=3") || resp.body.contains("verifyImage") ||
                    msg.contains("验证码") || msg.contains("校验码") || msg.contains("captcha", ignoreCase = true)
                if (needCaptcha) return Result.NeedCaptcha(msg.ifBlank { "微哨需要输入验证码" })
                return Result.Fail(msg.ifBlank { "微哨登录失败（HTTP ${resp.code}）" })
            }

            // 登录成功后走 OAuth 授权码流程，拿到 relax 办事大厅的 sid 会话
            val auth = request(jar, AUTHORIZE_URL, follow = false, referer = LOGIN_URL)
            val codeLoc = auth.location
            if (auth.code !in 301..308 || codeLoc.isNullOrBlank()) {
                return Result.Fail("微哨授权失败（HTTP ${auth.code}）")
            }
            val callback = request(jar, URL(URL(API_BASE), codeLoc).toString(), follow = false)
            var sid = jar.find("sid", RELAX_DOMAIN)
            if (sid.isNullOrBlank() && callback.location != null) {
                // 某些情况下回调还会再跳一次才写入 sid
                request(jar, URL(URL("https://$RELAX_DOMAIN/"), callback.location).toString(), follow = false)
                sid = jar.find("sid", RELAX_DOMAIN)
            }
            if (sid.isNullOrBlank()) return Result.Fail("微哨登录未获取到办事大厅会话")
            try { Logs.log(Store.ctx(), "INFO", "weishao", "微哨登录成功，已获取办事大厅会话") } catch (_: Exception) {}
            Result.Success(sid)
        } catch (e: Exception) {
            Result.Fail("网络异常：${e.message ?: "请连接校园网 WiFi（Shuiyuan）"}")
        }
    }
}
