package com.kb.local

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object Api {
    const val BASE = "https://zfjw.hnslsdxy.com"
    const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

    class LoginExpiredException : Exception("登录已失效")

    fun isLoginPage(text: String?): Boolean {
        if (text.isNullOrEmpty()) return true
        val head = text.take(3000)
        if (head.contains("统一身份认证")) return true
        if (Regex("<title>[^<]*(登录|身份认证|Login)", RegexOption.IGNORE_CASE).containsMatchIn(head)) return true
        if (head.contains("j_username") || head.contains("j_password")) return true
        if (Regex("dqzc|xskbcx|xsxx|kbList|index_initMenu|zftal-ui|_path").containsMatchIn(head)) return false
        return false
    }

    fun getText(path: String, cookie: String): String {
        val conn = (URL(BASE + "/jwglxt" + path).openConnection() as HttpURLConnection)
        conn.requestMethod = "GET"
        conn.connectTimeout = 20000
        conn.readTimeout = 20000
        conn.setRequestProperty("Cookie", cookie)
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("X-Requested-With", "XMLHttpRequest")
        return readAll(conn)
    }

    fun post(path: String, params: Map<String, String>, cookie: String): String {
        val conn = (URL(BASE + "/jwglxt" + path).openConnection() as HttpURLConnection)
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 20000
        conn.readTimeout = 20000
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        conn.setRequestProperty("Cookie", cookie)
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("X-Requested-With", "XMLHttpRequest")
        conn.setRequestProperty("Referer", BASE + "/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N253508")
        val body = params.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }
        OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(body) }
        return readAll(conn)
    }

    private fun readAll(conn: HttpURLConnection): String {
        val code = conn.responseCode
        val stream = if (code >= 400) conn.errorStream else conn.inputStream
        val sb = StringBuilder()
        if (stream != null) {
            BufferedReader(InputStreamReader(stream, "UTF-8")).use { br ->
                var line: String?
                var total = 0
                while (true) {
                    line = br.readLine() ?: break
                    sb.append(line).append('\n')
                    total += line.length
                    if (total > 3_000_000) break
                }
            }
        }
        conn.disconnect()
        return sb.toString()
    }

    /** 兼容教务页面里 dqzc 的多种写法：name="dqzc" / id="dqzc_hide"，属性间可有空格或换行 */
    fun parseWeek(page: String): Int? {
        // 1) 优先找包含 dqzc 的整个 input 标签，再取其中的 value（不依赖属性顺序）
        val tag = Regex("<input[^>]*dqzc[^>]*>", RegexOption.IGNORE_CASE).find(page)?.value
        if (tag != null) {
            val v = Regex("value\\s*=\\s*[\"']?(\\d+)").find(tag)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (v != null && v > 0) return v
        }
        // 2) 兼容 dqzc 在其它标签属性、JS 变量中的写法
        val patterns = listOf(
            Regex("id\\s*=\\s*[\"']dqzc_hide[\"'][^>]*value\\s*=\\s*[\"'](\\d+)[\"']"),
            Regex("name\\s*=\\s*[\"']dqzc[\"'][^>]*value\\s*=\\s*[\"'](\\d+)[\"']"),
            Regex("dqzc[^>]{0,160}?value\\s*=\\s*[\"'](\\d+)[\"']"),
            Regex("dqzc[\"'\\s:=,;(]+(\\d{1,2})", RegexOption.IGNORE_CASE)
        )
        for (p in patterns) {
            val v = p.find(page)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (v != null && v > 0) return v
        }
        return null
    }

    data class RefreshResult(
        val week: Int?,
        val zcJson: String?,
        val fullJson: String,
        val rjcJson: String?
    )

    /** 拉取课表；登录失效抛 LoginExpiredException，网络错误抛 Exception */
    fun refreshAll(cookie: String, xnm: String, xqm: String): RefreshResult {
        val page = getText("/kbcx/xskbcxZccx_cxXskbcxIndex.html?gnmkdm=N2154", cookie)
        if (isLoginPage(page)) throw LoginExpiredException()
        val week = parseWeek(page)

        var zc: String? = null
        try {
            val z = post("/kbcx/xskbcxZccx_cxZcByXnxq.html", mapOf("xnm" to xnm, "xqm" to xqm), cookie)
            if (!isLoginPage(z)) { JSONArray(z); zc = z }
        } catch (_: Exception) {}

        val full = post("/kbcx/xskbcx_cxXsgrkb.html",
            mapOf("xnm" to xnm, "xqm" to xqm, "kzlx" to "ck", "xsdm" to "", "kclbdm" to "", "kclxdm" to ""), cookie)
        if (isLoginPage(full)) throw LoginExpiredException()
        JSONObject(full)

        var rjc: String? = null
        try {
            val r = post("/kbcx/xskbcx_cxRjc.html", mapOf("xnm" to xnm, "xqm" to xqm, "xqh_id" to "00001"), cookie)
            if (!isLoginPage(r)) { JSONArray(r); rjc = r }
        } catch (_: Exception) {}

        return RefreshResult(week, zc, full, rjc)
    }

    fun fetchScore(cookie: String, xnm: String, xqm: String): String? {
        return try {
            val t = post("/cjcx/cjcx_cxDgXscj.html",
                mapOf("xnm" to xnm, "xqm" to xqm, "doType" to "query", "gnmkdm" to "N305005"), cookie)
            if (t.isNotBlank() && !isLoginPage(t)) t else null
        } catch (_: Exception) { null }
    }

    fun fetchExam(cookie: String, xnm: String, xqm: String): String? {
        return try {
            val t = post("/kwgl/kscx_cxXsksxx.html", mapOf("xnm" to xnm, "xqm" to xqm), cookie)
            if (t.isNotBlank() && !isLoginPage(t)) t else null
        } catch (_: Exception) { null }
    }

    /** 教务消息列表（消息总览接口，返回待阅/全部消息，按时间倒序） */
    fun fetchMessages(cookie: String): List<JwMessage> {
        val raw = post(
            "/xtgl/index_cxDbsy.html?doType=query",
            mapOf(
                "flag" to "1", "sfyy" to "0", "page" to "1", "rows" to "100",
                "sidx" to "", "sord" to "asc"
            ),
            cookie
        )
        if (isLoginPage(raw)) throw LoginExpiredException()
        val root = JSONObject(raw)
        val arr = root.optJSONArray("items") ?: JSONArray()
        val out = ArrayList<JwMessage>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").ifBlank { o.optString("zjxx", "") }
            if (id.isBlank()) continue
            val title = o.optString("xxbt", "").ifBlank { o.optString("xxbtjc", "") }
            val content = o.optString("xxnr", "").ifBlank { title }
            out.add(JwMessage(
                id = id,
                title = title,
                content = content,
                time = o.optString("cjsj", ""),
                zjxx = o.optString("zjxx", "").ifBlank { id }
            ))
        }
        out.sortByDescending { it.time }
        return out
    }

    /** 标记消息已读（教务消息状态同步，失败忽略） */
    fun markMessageRead(cookie: String, zjxx: String) {
        try {
            if (zjxx.isNotBlank()) post("/xtgl/index_cxXxdlztgx.html", mapOf("zjxx" to zjxx), cookie)
        } catch (_: Exception) {}
    }
}
