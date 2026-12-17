package com.kb.local

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 教务消息：本地缓存、已读基线、新消息通知 */
object MessageCenter {
    /** 每 10 分钟检查一次新消息（教务无 WebSocket 接口，前端只提供 HTTP 轮询） */
    const val POLL_MINUTES = 10

    fun parseCached(): List<JwMessage> {
        val raw = Store.msgJson ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<JwMessage>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "")
                if (id.isBlank()) continue
                out.add(JwMessage(
                    id = id,
                    title = o.optString("title", ""),
                    content = o.optString("content", ""),
                    time = o.optString("time", ""),
                    zjxx = o.optString("zjxx", id)
                ))
            }
            out.sortedByDescending { it.time }
        } catch (_: Exception) { emptyList() }
    }

    private fun saveCache(list: List<JwMessage>) {
        val arr = JSONArray()
        for (m in list) {
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("title", m.title)
                put("content", m.content)
                put("time", m.time)
                put("zjxx", m.zjxx)
            })
        }
        Store.msgJson = arr.toString()
    }

    /**
     * 保存最新消息并找出新消息。
     * 首次抓取只建立基线（不把历史消息全通知一遍）。
     * @param allowNotify 是否允许发系统通知（在消息页主动查看时传 false）
     */
    fun saveAndFindNew(ctx: Context, list: List<JwMessage>, allowNotify: Boolean): List<JwMessage> {
        saveCache(list)
        val known = Store.msgKnownIds.split("\n").filter { it.isNotBlank() }.toMutableSet()

        if (!Store.msgInited) {
            known.addAll(list.map { it.id })
            Store.msgKnownIds = known.toList().takeLast(300).joinToString("\n")
            Store.msgInited = true
            Logs.log(ctx, "INFO", "msg", "消息基线建立：${list.size} 条")
            return emptyList()
        }

        val fresh = list.filter { it.id !in known }
        if (fresh.isNotEmpty()) {
            known.addAll(fresh.map { it.id })
            Store.msgKnownIds = known.toList().takeLast(300).joinToString("\n")
            Logs.log(ctx, "INFO", "msg", "发现 ${fresh.size} 条新消息")
            if (allowNotify) {
                try {
                    if (fresh.size == 1) {
                        val m = fresh[0]
                        Notify.showMessage(ctx, m.title, m.content, m.time, 1)
                    } else {
                        Notify.showMessage(
                            ctx,
                            "教务有 ${fresh.size} 条新消息",
                            fresh.take(3).joinToString("\n") { "· ${it.title}" },
                            "",
                            fresh.size
                        )
                    }
                } catch (_: Exception) {}
            }
        }
        return fresh
    }

    /** 后台定时检查（由 AlarmManager 每 10 分钟唤醒） */
    fun checkInBackground(ctx: Context) {
        val cfg = Store.loadCfg()
        if (!cfg.authed || !cfg.loggedIn || cfg.cookie.isBlank()) {
            Logs.log(ctx, "WARN", "msg", "后台消息检查跳过：未登录/无 CK")
            return
        }
        try {
            val list = Api.fetchMessages(cfg.cookie)
            val fresh = saveAndFindNew(ctx, list, true)
            Logs.log(ctx, "INFO", "msg", "后台检查消息：共 ${list.size} 条，新 ${fresh.size} 条")
        } catch (e: Api.LoginExpiredException) {
            Logs.log(ctx, "WARN", "msg", "后台消息检查：登录已失效，尝试本机账号自动重登")
            if (AutoLogin.tryRelogin(ctx, cfg.cookie, "消息检查")) {
                try {
                    val list2 = Api.fetchMessages(Store.loadCfg().cookie)
                    val fresh2 = saveAndFindNew(ctx, list2, true)
                    Logs.log(ctx, "INFO", "msg", "重登后检查消息：共 ${list2.size} 条，新 ${fresh2.size} 条")
                } catch (e2: Exception) {
                    Logs.log(ctx, "WARN", "msg", "重登后消息检查失败：${e2.message}")
                }
            } else {
                Logs.log(ctx, "WARN", "msg", "后台消息检查：登录已失效")
            }
        } catch (e: Exception) {
            Logs.log(ctx, "WARN", "msg", "后台消息检查失败：${e.message}")
        }
    }
}
