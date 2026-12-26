package dev.kifranei.ampp.media

/** Which engine owns automatic transition for the current user intent. */
internal enum class AutoMixEngine { OFF, HOST, PLUGIN }

/**
 * Pure routing rules between host AutoMix (`auto_mix_enabled`) and the plugin auto transition.
 *
 * Kept free of Android types so the preference/UI paths can be unit-tested:
 *  - Host AutoMix ON always wins and suppresses the plugin engine.
 *  - Host AutoMix OFF is the user's OFF intent: it never silently turns the plugin engine on.
 *  - A late OFF echo (SharedPreferences listener) keeps an already-running plugin engine on.
 *  - The plugin settings switch ON runs the plugin engine; queue ∞ ON hands control to the host.
 */
internal object AutoMixRouting {
    /** Startup: host AutoMix wins over a stale stored plugin flag; both OFF stays OFF. */
    fun initial(hostEnabled: Boolean, pluginStoredEnabled: Boolean): AutoMixEngine = when {
        hostEnabled -> AutoMixEngine.HOST
        pluginStoredEnabled -> AutoMixEngine.PLUGIN
        else -> AutoMixEngine.OFF
    }

    /**
     * External host preference change. `false` never turns the plugin engine on; it only
     * keeps an already-running plugin engine alive (late echo of our own host write).
     */
    fun onHostChanged(hostEnabled: Boolean, current: AutoMixEngine): AutoMixEngine = when {
        hostEnabled -> AutoMixEngine.HOST
        current == AutoMixEngine.PLUGIN -> AutoMixEngine.PLUGIN
        else -> AutoMixEngine.OFF
    }

    /** Plugin settings switch: ON runs the plugin engine (the caller also turns host OFF). */
    fun onPluginSwitch(enabled: Boolean): AutoMixEngine =
        if (enabled) AutoMixEngine.PLUGIN else AutoMixEngine.OFF

    /** Queue ∞ total switch: ON hands control to host AutoMix; OFF turns everything off. */
    fun onTotalSwitch(enabled: Boolean): AutoMixEngine =
        if (enabled) AutoMixEngine.HOST else AutoMixEngine.OFF
}
