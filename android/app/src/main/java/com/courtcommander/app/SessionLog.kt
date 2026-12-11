package com.courtcommander.app

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What happened on court, a line per event, a file per day: heat and charging as they change, the
 * camera dropping and coming back, each piece checked or skipped and how, players lost from view, and
 * any crash with its trace. One file then says why a session went wrong, where screenshots each show a
 * moment. Kept for [KEEP_DAYS] days; a busy day is well under a megabyte.
 */
internal object SessionLog {
    private const val DIR = "logs"
    private const val KEEP_DAYS = 14
    private var dir: File? = null
    // A copy beside the clips, readable over USB: the app's own folder is private, and a session that
    // went wrong is otherwise only guessed at from file times.
    private var mirror: File? = null

    fun init(context: Context) {
        if (dir != null) return
        val d = File(context.filesDir, DIR).apply { mkdirs() }
        dir = d
        mirror = context.getExternalFilesDir(DIR)?.also { m -> m.listFiles().orEmpty().filter { it.lastModified() < System.currentTimeMillis() - KEEP_DAYS * 24 * 3600_000L }.forEach { it.delete() } }
        // Old days go; today's file is the one that matters when something just failed.
        val cutoff = System.currentTimeMillis() - KEEP_DAYS * 24 * 3600_000L
        d.listFiles().orEmpty().filter { it.lastModified() < cutoff }.forEach { it.delete() }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            event("crash", "thread" to t.name, "error" to e.toString(), "trace" to e.stackTrace.take(12).joinToString(" | "))
            previous?.uncaughtException(t, e)
        }
        event("app_open")
    }

    /** One event and its details, as `key=value`; safe from any thread. */
    @Synchronized
    fun event(what: String, vararg details: Pair<String, Any?>) {
        val d = dir ?: return
        val now = Date()
        val line = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(now) + " " + what +
            details.joinToString("") { (k, v) -> " $k=" + v.toString().replace('\n', ' ') } + "\n"
        val name = SimpleDateFormat("yyyyMMdd", Locale.US).format(now) + ".log"
        runCatching { File(d, name).appendText(line) }
        mirror?.let { m -> runCatching { File(m, name).appendText(line) } }
    }

    /** Every day kept, newest first. */
    fun days(context: Context): List<File> = File(context.filesDir, DIR).listFiles().orEmpty().sortedByDescending { it.name }
}
