package dev.kifranei.ampp.media

import android.content.Context
import android.content.SharedPreferences
import java.lang.ref.WeakReference

/**
 * 宿主 AM++ 的 AutoMix 状态桥。
 *
 * AM++ 1.7.3+ 已在宿主里实现自己的 AutoMix（per-deck tempo、PCM EQ、封面溶解），
 * 插件不能再同时跑一套全局 AutoTransition。这里只读取宿主的公开设置：
 * `ampp-embedded-settings` 里的 `auto_mix_enabled`。
 */
internal object HostAutoMix {
    private const val PREFS = "ampp-embedded-settings"
    private const val KEY = "auto_mix_enabled"
    private var listenerRef: WeakReference<SharedPreferences.OnSharedPreferenceChangeListener>? = null

    fun isEnabled(context: Context): Boolean = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }.getOrDefault(false)

    /** 宿主是否带 AutoMix 功能（1.7.3 之后的 CI/main 构建才有这个设置项）。 */
    fun isSupported(context: Context): Boolean = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY)
    }.getOrDefault(false)

    /** 让插件按钮/开关真正写回宿主 AutoMix 设置。 */
    fun setEnabled(context: Context, enabled: Boolean) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, enabled).apply()
        }
    }

    /** 监听宿主设置变化；插件关闭或进程结束时移除。 */
    fun watch(context: Context, onChange: (Boolean) -> Unit): AutoCloseable {
        val prefs = runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }.getOrNull()
            ?: return AutoCloseable { }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY) runCatching { onChange(prefs.getBoolean(KEY, false)) }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        listenerRef = WeakReference(listener)
        return AutoCloseable {
            runCatching { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
    }
}
