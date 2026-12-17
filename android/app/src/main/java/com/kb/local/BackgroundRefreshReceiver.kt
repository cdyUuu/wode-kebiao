package com.kb.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.Executors

/** 后台保活拉取：周期唤醒，用已登录 Cookie 探测登录态与当前周变化 */
class BackgroundRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        val pending = goAsync()
        Executors.newSingleThreadExecutor().execute {
            try { work(ctx) } catch (e: Exception) {
                Logs.log(ctx, "ERR", "bg", "后台刷新异常: ${e.message}")
            } finally {
                // 一次性闹钟：执行完成后续期下一次，同时补齐提醒闹钟链条（防止被系统清理后断链）
                try { AlarmScheduler.restoreBackground(ctx) } catch (_: Exception) {}
                try { AlarmScheduler.rebuildFromStore(ctx) } catch (_: Exception) {}
                pending.finish()
            }
        }
    }

    private fun work(ctx: Context) {
        val cfg = Store.loadCfg()
        if (!cfg.authed || !cfg.loggedIn || cfg.interval <= 0 || cfg.cookie.isBlank()) {
            Logs.log(ctx, "WARN", "bg", "后台刷新跳过: 无账号/未开启/无Cookie")
            return
        }
        Logs.log(ctx, "INFO", "bg", "后台探测开始")
        val html: String = try {
            Api.getText("/kbcx/xskbcxZccx_cxXskbcxIndex.html?gnmkdm=N2154", cfg.cookie)
        } catch (e: Exception) {
            Logs.log(ctx, "WARN", "bg", "后台请求失败(需校园网): ${e.message}")
            return
        }
        val head = html.take(3000)
        val loginPage = head.contains("统一身份认证") || head.contains("j_username") ||
                Regex("<title>[^<]*(登录|Login)", RegexOption.IGNORE_CASE).containsMatchIn(head)
        val hasData = head.contains("dqzc") || head.contains("xskbcx") || head.contains("kbList")
        if (loginPage && !hasData) {
            Logs.log(ctx, "WARN", "bg", "后台探测：登录已失效，尝试本机账号自动重登")
            if (AutoLogin.tryRelogin(ctx, cfg.cookie, "后台刷新")) {
                Logs.log(ctx, "INFO", "bg", "后台探测：已用本机账号自动重登成功")
                WidgetProvider.updateAll(ctx)
                return
            }
            Logs.log(ctx, "WARN", "bg", "后台探测：登录已失效")
            val c = Store.loadCfg(); c.authed = false; c.loggedIn = false; Store.saveCfg(c)
            Notify.show(ctx, "登录已失效", "课表无法刷新，点开应用重新登录", 91001)
            WidgetProvider.updateAll(ctx)
            return
        }
        val week = Api.parseWeek(html)
        if (week != null) {
            val last = Store.bgWeek
            Logs.log(ctx, "INFO", "bg", "后台探测成功：当前第 $week 周（上次 $last）")
            if (last != -1 && last != week) {
                Notify.show(ctx, "课表已更新", "现在是第 $week 周，点开查看本周课程", 91002)
            }
            Store.bgWeek = week
        }
        WidgetProvider.updateAll(ctx)
    }
}
