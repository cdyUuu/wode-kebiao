package com.kb.local

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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
            smartWake = sp.getBoolean("smartWake", d.smartWake),
            notify = sp.getInt("notify", d.notify),
            endNotify = sp.getBoolean("endNotify", d.endNotify),
            lock = sp.getInt("lock", d.lock),
            theme = sp.getString("theme", d.theme) ?: d.theme,
            authed = sp.getBoolean("authed", false),
            loggedIn = sp.getBoolean("loggedIn", false),
            onboarded = sp.getBoolean("onboarded", false),
            currentWeek = sp.getInt("currentWeek", 0),
            calendarReminder = sp.getBoolean("calendarReminder", false)
        )
    }

    fun saveCfg(c: Cfg) {
        sp.edit()
            .putString("cookie", c.cookie)
            .putString("xnm", c.xnm)
            .putString("xqm", c.xqm)
            .putInt("interval", c.interval)
            .putBoolean("smartWake", c.smartWake)
            .putInt("notify", c.notify)
            .putBoolean("endNotify", c.endNotify)
            .putInt("lock", c.lock)
            .putString("theme", c.theme)
            .putBoolean("authed", c.authed)
            .putBoolean("loggedIn", c.loggedIn)
            .putBoolean("onboarded", c.onboarded)
            .putInt("currentWeek", c.currentWeek)
            .putBoolean("calendarReminder", c.calendarReminder)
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

    /** 实际向系统登记的最近提醒闹钟数量与最近一次触发时间 */
    var reminderAlarmCount: Int
        get() = sp.getInt("remAlarmCount", 0)
        set(v) { sp.edit().putInt("remAlarmCount", v).apply() }

    var nextAlarmTs: Long
        get() = sp.getLong("nextAlarmTs", 0L)
        set(v) { sp.edit().putLong("nextAlarmTs", v).apply() }

    /** 旧版本一次性登记 480 条闹钟，升级后需清理一次残留闹钟 */
    var legacyAlarmsCleared: Boolean
        get() = sp.getBoolean("legacyAlarmsCleared", false)
        set(v) { sp.edit().putBoolean("legacyAlarmsCleared", v).apply() }

    /** 最近一次提醒接收器触发记录（排查是否真的被系统唤醒） */
    var lastReminderFire: String
        get() = sp.getString("lastReminderFire", "") ?: ""
        set(v) { sp.edit().putString("lastReminderFire", v).apply() }

    /**
     * 已发通知的提醒键 -> 时间戳，用于系统闹钟与前台轮询双通道去重。
     * 键采用「kind|ts」（课程时间点稳定），成功标记才发，避免同一条提醒被发两次。
     */
    private var firedJson: String
        get() = sp.getString("firedReminders", "{}") ?: "{}"
        set(v) { sp.edit().putString("firedReminders", v).apply() }

    /** 尝试标记某条提醒为已发；返回 true=首次（应发送），false=已发过（跳过） */
    fun markReminderFired(key: String): Boolean {
        return try {
            val o = JSONObject(firedJson)
            val last = o.optLong(key, 0L)
            val now = System.currentTimeMillis()
            if (last > 0L && now - last < 7L * 24 * 3600_000L) {
                false
            } else {
                val keys = o.keys()
                val stale = mutableListOf<String>()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (now - o.optLong(k, 0L) >= 7L * 24 * 3600_000L) stale.add(k)
                }
                for (k in stale) o.remove(k)
                o.put(key, now)
                firedJson = o.toString()
                true
            }
        } catch (_: Exception) {
            true
        }
    }

    /** 待触发的测试闹钟（JSON），前台轮询据此兜底触发，避免测试闹钟也被 ROM 冻结 */
    var pendingTest: String
        get() = sp.getString("pendingTest", "") ?: ""
        set(v) { sp.edit().putString("pendingTest", v).apply() }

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

    // ---------- 本机账号密码（密码用 Android Keystore AES-GCM 加密，不上传） ----------
    var loginUser: String
        get() = sp.getString("loginUser", "") ?: ""
        set(v) { sp.edit().putString("loginUser", v.trim()).apply() }

    var loginPass: String
        get() = decryptPass(sp.getString("loginPassEnc", "") ?: "")
        set(v) { sp.edit().putString("loginPassEnc", if (v.isBlank()) "" else encryptPass(v)).apply() }

    fun hasSavedLogin(): Boolean = loginUser.isNotBlank() && loginPass.isNotBlank()

    fun clearSavedLogin() {
        sp.edit().remove("loginUser").remove("loginPassEnc").apply()
    }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encryptPass(plain: String): String? {
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, keystoreKey())
            val iv = c.iv
            val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
        } catch (_: Exception) { null }
    }

    private fun decryptPass(enc: String): String {
        if (enc.isBlank()) return ""
        return try {
            val parts = enc.split(":")
            if (parts.size != 2) return ""
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(
                Cipher.DECRYPT_MODE, keystoreKey(),
                GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP))
            )
            String(c.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (_: Exception) { "" }
    }

    private const val KEY_ALIAS = "kb_login_key"
}
