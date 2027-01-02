package dev.kifranei.ampp.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.*
import android.view.View
import dev.amenhancer.plugin.api.AmppPlugin
import dev.amenhancer.plugin.api.PluginContext
import dev.amenhancer.plugin.api.PluginSettingsSession
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** SDK v1 entry; registration, resources and configuration belong to this ZIP. */
/** Shown in diagnostics; kept in sync with media-plugin/plugin.json by PluginProfileSelectionTest. */
internal const val PLUGIN_BUILD = "1.4.11/33"

/** AM++ 1.7.6+ 独立播放器标记类，命中任一即停用原生播放页相关 Hook。 */
internal val STANDALONE_HOST_CLASSES = listOf(
    "dev.amenhancer.player.StandalonePlayerRoot",
    "dev.amenhancer.player.StandalonePlayerRootKt",
    "dev.amenhancer.module.hook.StandalonePlayerSession",
)

/** 在多个 ClassLoader 中无初始化探测是否存在 AM++ 1.7.6+ 独立播放器类。 */
internal fun detectStandaloneHost(loaders: Iterable<ClassLoader?>): Boolean {
    val distinctLoaders = loaders.filterNotNull().distinct()
    return STANDALONE_HOST_CLASSES.any { name ->
        distinctLoaders.any { loader -> runCatching { Class.forName(name, false, loader) }.isSuccess }
    }
}

/** 返回与当前宿主模式对齐的设置页功能白名单键。 */
internal fun settingsFeatureKeys(standaloneHost: Boolean): List<String> =
    if (standaloneHost) {
        listOf(
            "lyricon",
            "systemLyricDelivery",
            "monet",
            "sharing",
            "contentDownloads",
            "hdCover",
            "artistGpuFix",
        )
    } else {
        listOf(
            "lyricon",
            "systemLyricDelivery",
            "iosControls",
            "sharing",
            "contentDownloads",
            "monet",
            "hdCover",
            "artistGpuFix",
        )
    }

class MediaIntegrationsPlugin : AmppPlugin() {
    private lateinit var runtime: PluginContext
    private lateinit var store: MediaSettingsStore
    private lateinit var configured: MediaSettings
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AM media plugin settings").apply { isDaemon = true }
    }
    private val status = ArrayList<String>()
    private var standaloneHost = false

    private fun isStandaloneHost(hostLoader: ClassLoader): Boolean =
        detectStandaloneHost(
            listOf(
                hostLoader,
                PluginContext::class.java.classLoader,
                javaClass.classLoader,
                Thread.currentThread().contextClassLoader,
            ),
        )

    override fun onLoad(context: PluginContext) {
        runtime = context
        MediaRuntime.context = context
        FileLogger.setHostVersion("${context.hostVersionName}/${context.hostVersionCode}")
        FileLogger.init(context.application)
        FileLogger.log("STARTUP", "onLoad begin host=${context.hostVersionName}/${context.hostVersionCode} plugin=$PLUGIN_BUILD")
        val hostBuild = "${context.hostVersionName}/${context.hostVersionCode}"
        runCatching { PluginProfiles.load(context) }.onFailure {
            runCatching { MediaDiag.start(context.dataDirectory, hostBuild, "none", PLUGIN_BUILD) }
            MediaDiag.event("startup", "no usable profile; plugin refuses this host", it, key = null)
            throw it
        }
        MediaDiag.start(runCatching { context.dataDirectory }.getOrNull(), hostBuild, PluginProfiles.selectedAsset ?: "?", PLUGIN_BUILD)
        store = MediaSettingsStore(context.dataDirectory)
        configured = store.read()
        standaloneHost = isStandaloneHost(context.hostClassLoader)
        context.onClose { writer.shutdown() }
        // Resolve contracts before any capability registers; all host knowledge stays in this ZIP.
        // A profile without these contracts only loses Lyricon/system lyrics (fail-open); never the whole plugin.
        val needsLyricContracts = configured.lyricon || configured.meizuTicker ||
            configured.mediaNotificationLyrics || configured.superLyric || configured.lyricGetter
        if (needsLyricContracts) runCatching {
            listOf("lyrics-install-method", "player-metadata-publish-method", "metadata-to-playback-item-method")
                .forEach(PluginProfiles::method)
        }.onFailure { context.log("Lyric contracts unavailable for ${context.hostVersionName} (${context.hostVersionCode})", it) }
        context.log("SDK v1 media plugin prepared for ${context.hostVersionName} (${context.hostVersionCode})", null)
    }
    override fun onStart() {
        check(Looper.myLooper() == Looper.getMainLooper())
        FileLogger.log("STARTUP", "onStart begin")
        val app = runtime.application
        val loader = runtime.hostClassLoader
        val build = TargetBuild(runtime.hostPackageName, runtime.hostVersionName, runtime.hostVersionCode)
        standaloneHost = isStandaloneHost(loader)
        FileLogger.log("HOST_COMPAT", "standalonePlayer=$standaloneHost host=${runtime.hostVersionName}/${runtime.hostVersionCode}")
        if (standaloneHost) {
            status += "AM++ 1.7.6 独立播放器: 原生播放页增强与自动过渡已隔离，保留词幕、系统歌词投递、莫奈取色（非播放页）、高清封面（URL 放大）、歌手页滑动优化、内容下载与系统分享"
        } else {
            runCatching {
                val diag = ArtworkAspectDiag.install(runtime)
                runtime.onClose { runCatching { diag.close() } }
            }
        }
        val text = MediaSettingsText.forLanguage(app.resources.configuration.locales[0].language)
        // Contract self-check off the main thread: one log line lists every profile symbol this host lacks.
        Thread({
            val broken = PluginProfiles.selfCheck()
            MediaDiag.event("self-check", if (broken.isEmpty()) "all profile contracts resolve"
                else "${broken.size} unresolved contract(s): ${broken.joinToString(", ")}", key = null)
        }, "AM media plugin self-check").apply { isDaemon = true }.start()
        fun install(name: String, enabled: Boolean, claim: String, action: () -> TargetCapabilityInstall) {
            if (!enabled) { status += "$name: ${text.disabled}"; return }
            FileLogger.log("INSTALL", "begin $name")
            MediaDiag.capability = name
            try {
                runCatching {
                    val resource = runtime.claimResource(claim, true)
                    val result = try { action() } catch (error: Throwable) { resource.close(); throw error }
                    if (result is TargetCapabilityInstall.Unsupported) resource.close()
                    status += "$name: ${result.message}"
                    MediaRuntime.log("$name: ${result.message}", null)
                    MediaDiag.event("capability", "$name -> ${if (result is TargetCapabilityInstall.Active) "ACTIVE" else "UNSUPPORTED"}: ${result.message}", key = null)
                }.onFailure {
                    // Fail open: one capability's install failure never stops the others or the host.
                    status += "$name: ${it.message ?: text.startupFailed}"
                    MediaRuntime.log("$name startup failed", it)
                    MediaDiag.event("capability", "$name -> FAILED (skipped, host unchanged)", it, key = null)
                }
            } finally { MediaDiag.capability = null }
        }
        install(text.hdCover, (configured.hdCover || configured.hdCoverHome) && PluginProfiles.supports("hdCover"), "shared:applemusic-hd-artwork") {
            val hd = HdCoverIntegration(runtime, configured.hdCover, configured.hdCoverHome, standaloneHost) { FileLogger.log("HDCOVER", it) }
            runtime.onClose { runCatching { hd.close() } }
            hd.install()
        }
        install(text.artistGpuFix, configured.artistGpuFix && PluginProfiles.supports("artistGpuFix"), "shared:applemusic-artist-gpu-fix") {
            val fix = ArtistGpuFix.install(app, configured.artistGpuFix); runtime.onClose { runCatching { fix.close() } }; fix.status()
        }
        install(text.monetCoverColor, configured.monetMode.isEnabled && PluginProfiles.supports("monet"), "shared:applemusic-monet-cover-color") {
            MonetIntegration(runtime, configured.monetMode, standaloneHost).install()
        }
        install("Player artwork recovery", !standaloneHost && PluginProfiles.supports("playerRecovery"), "shared:applemusic-player-artwork-measurement") {
            PlayerArtworkRecovery(build).install()
        }
        install("Player background recovery", !standaloneHost && PluginProfiles.supports("playerRecovery"), "shared:applemusic-player-background-recovery") {
            PlayerBackgroundRecovery(build).install()
        }
        var downloads: ContentDownloadsIntegration? = null
        install(text.contentDownloads, configured.contentDownloads && PluginProfiles.supports("contentDownloads"), "shared:applemusic-content-downloads") {
            val integration = ContentDownloadsIntegration(app, loader, build)
            val result = integration.install()
            if (result is TargetCapabilityInstall.Active) {
                downloads = integration
                runtime.onClose { integration.close() }
            }
            result
        }
        install("Player TTML download", !standaloneHost && downloads != null && PluginProfiles.supports("contentDownloads"), "shared:applemusic-player-ttml-download") {
            PlayerContentDownloadsIntegration(build, checkNotNull(downloads)).install()
        }
        install(text.lyricon, configured.lyricon && PluginProfiles.supports("lyricon"), "shared:applemusic-lyricon-provider") {
            LyriconIntegration(app, loader, build, CurrentSongCache()).install()
        }
        val systemLyricOptions = SystemLyricDeliveryIntegration.Options(
            meizuTicker = configured.meizuTicker,
            mediaNotificationLyrics = configured.mediaNotificationLyrics,
            superLyric = configured.superLyric,
            lyricGetter = configured.lyricGetter,
        )
        install(text.systemLyricDelivery, systemLyricOptions.anyEnabled && PluginProfiles.supports("systemLyricDelivery"), "shared:applemusic-system-lyric-delivery") {
            SystemLyricDeliveryIntegration(app, loader, build, systemLyricOptions).install()
        }
        install(text.iosControls, !standaloneHost && configured.iosControls && PluginProfiles.supports("iosControls"), "shared:applemusic-player-output-button") {
            IosMediaControls(app, loader, build).install()
        }
        install(text.sharing, configured.sharing && PluginProfiles.supports("sharing"), "shared:applemusic-lyric-share-image") {
            CardSharingFeature().install(CardSharingIntegration(app, loader, build))
        }
        runCatching {
            FileLogger.init(app)
        }
        FileLogger.log("STARTUP", "onStart end")
    }
    override fun onStop() { MediaRuntime.log("Media plugin stopped; registered callbacks and provider released", null) }

    override fun createSettings(context: Context): PluginSettingsSession {
        // v2 host chrome: title and scroll contract are provided by the host page.
        val settingsText = MediaSettingsText.forLanguage(context.resources.configuration.locales[0].language)
        runCatching {
            val bridge = Class.forName("dev.amenhancer.module.ui.PluginSettingsScrollBridge")
            bridge.getMethod("updateTitle", String::class.java).invoke(null, settingsText.name)
            bridge.getMethod("updateLargeTitle", String::class.java).invoke(null, settingsText.name)
            bridge.getMethod("updateSupportsScroll", Boolean::class.javaPrimitiveType).invoke(null, true)
        }
        val closed = AtomicBoolean()
        val text = MediaSettingsText.forLanguage(context.resources.configuration.locales[0].language)
        val initial = store.read()
        fun persist(next: MediaSettings) {
            writer.execute {
                val result = runCatching { store.write(next) }
                Handler(Looper.getMainLooper()).post {
                    if (closed.get()) return@post
                    result.onSuccess {
                        Toast.makeText(context, text.saved, Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(context, text.saveFailed, Toast.LENGTH_SHORT).show()
                        MediaRuntime.log("Plugin settings write failed", it)
                    }
                }
            }
        }
        val view = runCatching {
            PluginGlassHostView(context, bleedDp = 0).apply {
                content {
                    MiuixSettingsPage(
                        text = text,
                        initial = initial,
                        hostVersionCode = runtime.hostVersionCode.toInt(),
                        oplusUnsupported = OplusRomDetector.current,
                        // hdCover/artistGpuFix stay switchable in standalone mode too:
                        // they still run there (URL upscale / artist page), only the
                        // native-player cover repair inside HdCover is gated off.
                        featureSupport = settingsFeatureKeys(standaloneHost)
                            .associateWith(PluginProfiles::supports),
                        status = ArrayList(status),
                        onPersist = ::persist,
                    )
                }
            }
        }.getOrElse { failure ->
            // A throwing session construction fails the whole plugin in the host; degrade to a
            // plain native error page so the plugin session and its features stay alive.
            MediaRuntime.log("Plugin settings view failed; showing native fallback", failure)
            TextView(context).apply {
                setPadding(48, 48, 48, 48)
                this.text = "${text.startupFailed}: ${failure.javaClass.simpleName}: ${failure.message}"
            }
        }
        return object : PluginSettingsSession {
            override fun getView(): View = view
            override fun close() {
                if (!closed.compareAndSet(false, true)) return
            }
        }
    }
}
