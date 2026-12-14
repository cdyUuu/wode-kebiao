package com.kb.local

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** GitHub Releases 检查更新（公开仓库，无需 Token） */
object Updater {
    private const val API_URL = "https://api.github.com/repos/cdyUuu/wode-kebiao/releases/latest"
    private const val RELEASES_URL = "https://github.com/cdyUuu/wode-kebiao/releases"

    data class ReleaseInfo(
        val version: String,
        val title: String,
        val notes: String,
        val pageUrl: String,
        val apkUrl: String,
        val apkName: String,
        val apkSize: Long
    )

    fun fetchLatest(): ReleaseInfo? {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 12000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "wode-kebiao-android")
            }
            if (conn.responseCode !in 200..299) return null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val o = JSONObject(text)
            val tag = o.optString("tag_name", "").trim()
            if (tag.isBlank()) return null
            val version = tag.trimStart('v', 'V')
            val title = o.optString("name", "").ifBlank { "我的课表 $tag" }
            val notes = o.optString("body", "")
            val page = o.optString("html_url", RELEASES_URL).ifBlank { RELEASES_URL }

            var apkUrl = ""
            var apkName = ""
            var apkSize = 0L
            val assets = o.optJSONArray("assets") ?: JSONArray()
            val list = ArrayList<JSONObject>()
            for (i in 0 until assets.length()) {
                assets.optJSONObject(i)?.let { list.add(it) }
            }
            val pick = list.firstOrNull { it.optString("name").contains("universal", true) }
                ?: list.firstOrNull {
                    it.optString("name").endsWith(".apk", true) && it.optString("name").contains("arm64", true)
                }
                ?: list.firstOrNull { it.optString("name").endsWith(".apk", true) }
            if (pick != null) {
                apkUrl = pick.optString("browser_download_url")
                apkName = pick.optString("name")
                apkSize = pick.optLong("size", 0L)
            }
            return ReleaseInfo(version, title, notes, page, apkUrl, apkName, apkSize)
        } catch (_: Exception) {
            return null
        } finally {
            conn?.disconnect()
        }
    }

    /** 比较版本号：latest 是否比 current 新（如 1.0.1 > 1.0.0） */
    fun isNewer(latest: String, current: String): Boolean {
        val a = parse(latest)
        val b = parse(current)
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun parse(v: String): List<Int> =
        v.trim().trimStart('v', 'V').substringBefore('-').split('.')
            .map { it.toIntOrNull() ?: 0 }
}
