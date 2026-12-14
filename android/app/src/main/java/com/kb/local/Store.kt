package com.kb.local

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** 本地存储：全部数据只在本机，首次安装没有任何内置账号/课表 */
object Store {
    private const val PREF = "kb_native"
    private lateinit var sp: SharedPreferences
    private lateinit var appCtx: Context

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        sp = appCtx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    }

    fun ctx(): Context = appCtx

    // ---------- 配置 ----------
    fun loadCfg(): Cfg {
        val d = Cfg()
        return Cfg(
            cookie = sp.getString("cookie", d.cookie) ?: "",
            xnm = sp.getString("xnm", d.xnm) ?: d.xnm,
            xqm = sp.getString("xqm", d.xqm) ?: d.xqm,
            interval = sp.getInt("interval", d.interval),
            notify = sp.getInt("notify", d.notify),
            lock = sp.getInt("lock", d.lock),
            theme = sp.getString("theme", d.theme) ?: d.theme,
            authed = sp.getBoolean("authed", false),
            loggedIn = sp.getBoolean("loggedIn", false),
            onboarded = sp.getBoolean("onboarded", false),
            currentWeek = sp.getInt("currentWeek", 0)
        )
    }

    fun saveCfg(c: Cfg) {
        sp.edit()
            .putString("cookie", c.cookie)
            .putString("xnm", c.xnm)
            .putString("xqm", c.xqm)
            .putInt("interval", c.interval)
            .putInt("notify", c.notify)
            .putInt("lock", c.lock)
            .putString("theme", c.theme)
            .putBoolean("authed", c.authed)
            .putBoolean("loggedIn", c.loggedIn)
            .putBoolean("onboarded", c.onboarded)
            .putInt("currentWeek", c.currentWeek)
            .apply()
    }

    // ---------- 课表数据 ----------
    var fullJson: String?
        get() = sp.getString("full", null)
        set(v) { sp.edit().putString("full", v).apply() }

    var zcJson: String?
        get() = sp.getString("zc", null)
        set(v) { sp.edit().putString("zc", v).apply() }

    var scoreJson: String?
        get() = sp.getString("score", null)
        set(v) { sp.edit().putString("score", v).apply() }

    var examJson: String?
        get() = sp.getString("exam", null)
        set(v) { sp.edit().putString("exam", v).apply() }

    var lastUpdate: Long
        get() = sp.getLong("lastUpdate", 0L)
        set(v) { sp.edit().putLong("lastUpdate", v).apply() }

    var unlockedTs: Long
        get() = sp.getLong("unlockedTs", 0L)
        set(v) { sp.edit().putLong("unlockedTs", v).apply() }

    var payloadJson: String?
        get() = sp.getString("payload", null)
        set(v) { sp.edit().putString("payload", v).apply() }

    var remindersJson: String?
        get() = sp.getString("reminders", "[]")
        set(v) { sp.edit().putString("reminders", v).apply() }

    var bgWeek: Int
        get() = sp.getInt("bgWeek", -1)
        set(v) { sp.edit().putInt("bgWeek", v).apply() }

    var lastUpdateCheck: Long
        get() = sp.getLong("lastUpdateCheck", 0L)
        set(v) { sp.edit().putLong("lastUpdateCheck", v).apply() }

    // ---------- 教务消息 ----------
    var msgJson: String?
        get() = sp.getString("msgJson", null)
        set(v) { sp.edit().putString("msgJson", v).apply() }

    var msgKnownIds: String
        get() = sp.getString("msgKnown", "") ?: ""
        set(v) { sp.edit().putString("msgKnown", v).apply() }

    var msgInited: Boolean
        get() = sp.getBoolean("msgInited", false)
        set(v) { sp.edit().putBoolean("msgInited", v).apply() }

    var msgLastView: String
        get() = sp.getString("msgLastView", "") ?: ""
        set(v) { sp.edit().putString("msgLastView", v).apply() }

    // ---------- 节次时间 ----------
    fun loadPeriods(): MutableMap<Int, Pair<String, String>> {
        val out = LinkedHashMap<Int, Pair<String, String>>()
        out.putAll(DEFAULT_PERIODS)
        val raw = sp.getString("periods", null) ?: return out
        try {
            val o = JSONObject(raw)
            for (k in o.keys()) {
                val n = k.toIntOrNull() ?: continue
                val arr = o.optJSONArray(k) ?: continue
                val s = arr.optString(0, "")
                val e = arr.optString(1, "")
                if (s.isNotEmpty() && e.isNotEmpty()) out[n] = s to e
            }
        } catch (_: Exception) {}
        return out
    }

    fun savePeriods(p: Map<Int, Pair<String, String>>) {
        val o = JSONObject()
        for ((k, v) in p) o.put(k.toString(), JSONArray().put(v.first).put(v.second))
        sp.edit().putString("periods", o.toString()).apply()
    }

    fun clearAllData() {
        sp.edit().remove("full").remove("zc").remove("score").remove("exam")
            .remove("lastUpdate").remove("currentWeek").remove("payload").apply()
    }
}
