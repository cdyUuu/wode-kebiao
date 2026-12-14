package com.kb.local

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 运行日志：写到应用私有文件 runtime.log，供 App 内查看/导出 */
object Logs {
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
    private val lock = Any()

    private fun file(ctx: Context) = File(ctx.filesDir, "runtime.log")

    @Synchronized
    fun log(ctx: Context, level: String, tag: String, msg: String) {
        val line = "[${fmt.format(Date())}] $level [$tag] $msg"
        Log.println(if (level == "ERR") Log.ERROR else Log.INFO, "KB", line)
        try {
            synchronized(lock) {
                val f = file(ctx)
                f.appendText(line + "\n")
                if (f.length() > 300_000L) {
                    val lines = f.readLines()
                    val keep = lines.takeLast(500).joinToString("\n")
                    f.writeText(keep + "\n")
                }
            }
        } catch (_: Exception) {}
    }

    fun read(ctx: Context): List<String> {
        return try {
            val f = file(ctx)
            if (!f.exists()) emptyList() else f.readLines().takeLast(500)
        } catch (e: Exception) { emptyList() }
    }

    fun clear(ctx: Context) {
        try { file(ctx).writeText("") } catch (_: Exception) {}
    }
}
