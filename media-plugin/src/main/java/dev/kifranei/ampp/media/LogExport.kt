package dev.kifranei.ampp.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Exports the full diagnostics bundle from the plugin settings page.
 *
 * The file contains the session log, device/host/plugin versions, capability status,
 * persisted settings and a bounded Logcat snapshot. Written through MediaStore so it
 * lands in Download/AM++ without requiring legacy storage permissions.
 */
internal object LogExport {
    data class Result(val displayPath: String, val bytes: Int, val uri: Uri?)

    fun export(context: Context): Result {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "ampp-diagnostics-$stamp.txt"
        val body = build(context, stamp)
        val bytes = body.toByteArray(Charsets.UTF_8)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AM++")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                FileLogger.log("LOG_EXPORT", "exported ${bytes.size} bytes to Download/AM++/$name")
                return Result("Download/AM++/$name", bytes.size, uri)
            }
        }

        // Fallback for API < 29 or a rejected MediaStore insert.
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(downloads, "AM++").apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(bytes)
        FileLogger.log("LOG_EXPORT", "exported ${bytes.size} bytes to ${file.absolutePath}")
        return Result(file.absolutePath, bytes.size, null)
    }

    private fun build(context: Context, stamp: String): String = buildString {
        appendLine("===== AM media plugin diagnostics export =====")
        appendLine("exported_at=$stamp")
        appendLine("plugin=${PLUGIN_BUILD}")
        appendLine("host=${FileLogger.hostVersion}")
        appendLine("app=${context.packageName}")
        appendLine("android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT} model=${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("pid=${android.os.Process.myPid()} thread=${Thread.currentThread().name}")
        appendLine("log_file=${FileLogger.currentFile()?.absolutePath ?: "not-initialized"}")
        appendLine()
        appendLine("===== plugin log =====")
        appendLine(FileLogger.snapshot().ifBlank { "(empty: plugin not started or log not initialized)" })
        appendLine()
        appendLine("===== logcat snapshot (bounded) =====")
        appendLine(logcatSnapshot())
    }

    private fun logcatSnapshot(): String = runCatching {
        val process = ProcessBuilder("logcat", "-d", "-t", "2500", "-v", "threadtime")
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { reader ->
            val text = reader.readText()
            if (!process.waitFor(4, TimeUnit.SECONDS)) process.destroy()
            text
        }
        if (output.length > 1_500_000) output.takeLast(1_500_000) else output
    }.getOrElse { error ->
        "logcat unavailable: ${error.javaClass.simpleName}: ${error.message}"
    }
}
