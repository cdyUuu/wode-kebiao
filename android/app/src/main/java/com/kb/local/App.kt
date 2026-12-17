package com.kb.local

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.tencent.bugly.crashreport.CrashReport

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Zxl.init(this)
        Notify.ensureChannel(this)
        // 前台守护服务常驻：避免国产 ROM 冻结后台导致闹钟被积压到打开应用才投递
        ReminderService.start(this)

        // 第三方崩溃统计 SDK：Bugly（未配置 AppID 时不初始化，不影响使用）
        if (BuildConfig.BUGLY_APP_ID.isNotBlank()) {
            try {
                CrashReport.initCrashReport(this, BuildConfig.BUGLY_APP_ID, false)
                CrashReport.setAppChannel(this, "native")
            } catch (e: Throwable) {
                Logs.log(this, "WARN", "sdk", "Bugly 初始化失败: ${e.message}")
            }
        } else {
            Logs.log(this, "INFO", "sdk", "Bugly 未配置 AppID，跳过初始化")
        }

        // 本地崩溃兜底日志
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { Logs.log(this, "ERR", "crash", "未捕获异常: ${t.name}: ${e.stackTraceToString().take(2000)}") } catch (_: Throwable) {}
            prev?.uncaughtException(t, e)
        }

        applyTheme(Store.loadCfg().theme)
        Logs.log(this, "INFO", "app", "启动 v${BuildConfig.VERSION_NAME}（纯 Kotlin 原生）")
    }

    companion object {
        /** 外观始终跟随系统深浅色（dark-mode.md › Best practices：不提供应用内独立外观开关） */
        @Suppress("UNUSED_PARAMETER")
        fun applyTheme(theme: String) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        }
    }
}
