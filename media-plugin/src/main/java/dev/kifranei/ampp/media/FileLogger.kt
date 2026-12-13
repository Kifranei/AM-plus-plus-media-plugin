package dev.kifranei.ampp.media

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Session file log. Every line carries a level, thread and tag so a single exported file
 * answers "which component failed, on which host/plugin version, and with what stack".
 *
 * Path: Android/data/com.apple.android.music/files/ampp-diagnostics.log
 * The settings page can export it as a plain-text file under Download/AM++.
 */
internal object FileLogger {
    private const val MAX_BYTES = 4L * 1024 * 1024
    /** Release builds keep the actionable lifecycle/error lines and drop per-frame noise. */
    private const val QUIET = true
    private val NOISY_PREFIXES = listOf(
        "artwork_aspect ",
        "player_artwork:",
        "cover: setImageDrawable",
        "cover: 白屏占位",
        "cover: host blank",
        "cover: 缓存底栏",
        "cover: currentCoverDrawable",
        "cover: 等待溶解",
        "cover: 动画进行中",
        "cover: 手动切歌",
        "cover: global cache",
        "TRANSITION tick",
        "UI schedule attempt",
        "UI container not found",
        "UI native colors",
        "player_volume:",
        "player_audio_output:",
        "AudioAnalysis:",
        "entry: bars",
    )

    @Volatile private var logFile: File? = null
    @Volatile private var initialized = false
    @Volatile var hostVersion: String = "unknown"
        private set
    private val dateFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val lock = Any()

    fun init(context: Context) {
        synchronized(lock) {
            if (initialized) return
            runCatching {
                val dir = context.getExternalFilesDir(null) ?: context.filesDir
                val file = File(dir, "ampp-diagnostics.log")
                if (file.exists() && file.length() > MAX_BYTES) file.delete()
                logFile = file
                initialized = true
                appendHeader(context, file)
                installCrashHandler()
            }.onFailure {
                // Last resort: app-private file is still exportable from the settings page.
                runCatching {
                    val file = File(context.filesDir, "ampp-diagnostics.log")
                    logFile = file
                    initialized = true
                    appendHeader(context, file)
                    installCrashHandler()
                }
            }
        }
    }

    fun isReady(): Boolean = initialized

    fun setHostVersion(value: String) {
        hostVersion = value
    }

    fun log(message: String) = log("INFO", "APP", message)

    fun log(tag: String, message: String) = log("INFO", tag, message)

    fun log(message: String, error: Throwable?) =
        log(if (error == null) "INFO" else "ERROR", "APP", message, error)

    fun log(tag: String, message: String, error: Throwable?) =
        log(if (error == null) "INFO" else "ERROR", tag, message, error)

    fun log(level: String, tag: String, message: String, error: Throwable? = null) {
        if (!shouldLog(level, tag, message)) return
        val line = buildString {
            append(dateFormat.format(Date()))
            append(' ')
            append(level.padEnd(5))
            append(" [")
            append(Thread.currentThread().name)
            append("] ")
            append(tag)
            append(": ")
            append(message.replace('\n', ' '))
            if (error != null) {
                append(" | ")
                append(error.javaClass.name)
                append(": ")
                append(error.message)
                error.stackTrace.take(24).forEach { frame ->
                    append("\n    at ").append(frame)
                }
            }
        }
        append(line + "\n")
    }

    fun shouldLog(level: String, tag: String, message: String): Boolean {
        if (!QUIET || level != "INFO") return true
        return NOISY_PREFIXES.none { message.startsWith(it) || message.contains(it) }
    }

    fun snapshot(): String = synchronized(lock) {
        runCatching { logFile?.readText().orEmpty() }.getOrDefault("")
    }

    fun currentFile(): File? = logFile

    private fun appendHeader(context: Context, file: File) {
        append("===== AM media plugin diagnostics =====", file)
        append("session_start=${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())}", file)
        append("plugin=${PLUGIN_BUILD} host=${hostVersion.ifBlank { context.hostVersionNameOrUnknown() }}", file)
        append("android=${Build.VERSION.RELEASE}/${Build.VERSION.SDK_INT} model=${Build.MANUFACTURER} ${Build.MODEL}", file)
        append("app=${context.packageName} pid=${android.os.Process.myPid()}", file)
    }

    private fun Context.hostVersionNameOrUnknown(): String = runCatching {
        val info = packageManager.getPackageInfo("dev.amenhancer.module", 0)
        "${info.versionName}/${info.longVersionCode}"
    }.getOrDefault("unknown")

    private fun append(line: String) {
        val file = logFile ?: return
        synchronized(lock) {
            runCatching { file.appendText(line + "\n") }
        }
    }

    private fun append(line: String, file: File) = runCatching { file.appendText(line + "\n") }

    @Suppress("DEPRECATION")
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashHandler) return
        Thread.setDefaultUncaughtExceptionHandler(CrashHandler(previous))
    }

    private class CrashHandler(private val previous: Thread.UncaughtExceptionHandler?) :
        Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            runCatching {
                log("FATAL", "CRASH", "uncaught on thread ${thread.name}", throwable)
                log("FATAL", "CRASH", "export hint: plugin settings -> 导出诊断日志")
            }
            previous?.uncaughtException(thread, throwable)
        }
    }
}
