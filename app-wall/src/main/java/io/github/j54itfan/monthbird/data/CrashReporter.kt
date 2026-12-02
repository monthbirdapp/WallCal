package io.github.monthbirdapp.monthbird.data

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Lightweight local crash capture — no cloud, fits the free/offline-first
 * app. Uncaught exceptions are written to files/crash/crash_N.txt (newest 5 kept);
 * the Settings screen surfaces the last one so users can copy details into a
 * bug report. Pro/release builds can swap in a reporting backend here.
 */
object CrashReporter {

    /** Report of the most recent crash, if the app has crashed before. */
    data class Report(val atMs: Long, val summary: String, val file: File)

    private const val DIR = "crash"
    private const val KEEP = 5

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { write(app, thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** Newest stored crash report, or null when the app has never crashed. */
    fun latest(context: Context): Report? {
        val files = dir(context).listFiles()?.filter { it.isFile } ?: return null
        val newest = files.maxByOrNull { it.lastModified() } ?: return null
        val head = runCatching { newest.useLines { it.take(3).joinToString("\n") } }
            .getOrDefault(newest.name)
        return Report(newest.lastModified(), head, newest)
    }

    fun clear(context: Context) {
        dir(context).listFiles()?.forEach { it.delete() }
    }

    private fun dir(context: Context) = File(context.filesDir, DIR).apply { mkdirs() }

    private fun write(context: Context, thread: Thread, throwable: Throwable) {
        val stamp = File.createTempFile("crash_", ".txt", dir(context))
        val trace = StringWriter().also { throwable.printStackTrace(PrintWriter(it)) }.toString()
        stamp.writeText(
            buildString {
                appendLine("time: ${java.time.Instant.ofEpochMilli(System.currentTimeMillis())}")
                appendLine("app: ${context.packageName} thread: ${thread.name}")
                appendLine("device: ${Build.MODEL} android ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT})")
                appendLine()
                append(trace.take(60_000))
            }
        )
        dir(context).listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(KEEP)
            ?.forEach { it.delete() }
    }
}
