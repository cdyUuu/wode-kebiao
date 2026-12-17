package com.kb.local

import android.content.Context

/** 用本机加密保存的学工号/密码自动重新登录（Cookie 过期时静默续期） */
object AutoLogin {
    fun hasCreds(): Boolean = Store.loginUser.isNotBlank() && Store.loginPass.isNotBlank()

    /**
     * @param staleCookie 调用方认为已失效的 CK；若发现其他组件已换成新 CK 则直接复用，避免重复登录
     * @return true 表示当前已有有效新 CK 可重试
     */
    @Synchronized
    fun tryRelogin(ctx: Context, staleCookie: String = "", reason: String = ""): Boolean {
        if (!hasCreds()) return false
        val cfg = Store.loadCfg()
        if (cfg.loggedIn && cfg.cookie.isNotBlank() && cfg.cookie != staleCookie) {
            Logs.log(ctx, "INFO", "login", "已有更新的登录态，跳过重复自动登录")
            return true
        }
        val user = Store.loginUser
        val pass = Store.loginPass
        if (user.isBlank() || pass.isBlank()) return false
        Logs.log(ctx, "INFO", "login", "尝试本机账号自动登录（${maskUser(user)}${if (reason.isNotBlank()) "，$reason" else ""}）")
        return when (val r = SsoLogin.login(user, pass)) {
            is SsoLogin.Result.Success -> {
                cfg.cookie = r.cookie
                cfg.authed = true
                cfg.loggedIn = true
                Store.saveCfg(cfg)
                Logs.log(ctx, "INFO", "login", "本机账号自动登录成功，CK 长度=${r.cookie.length}")
                true
            }
            is SsoLogin.Result.NeedCaptcha -> {
                Logs.log(ctx, "WARN", "login", "本机账号自动登录触发验证码，需要手动登录")
                false
            }
            is SsoLogin.Result.Fail -> {
                Logs.log(ctx, "WARN", "login", "本机账号自动登录失败：${r.message}")
                false
            }
        }
    }

    fun maskUser(u: String): String =
        if (u.length <= 4) "****" else u.take(4) + "****" + u.takeLast(2)
}
