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
internal const val PLUGIN_BUILD = "1.4.9/31"

class MediaIntegrationsPlugin : AmppPlugin() {
    private lateinit var runtime: PluginContext
    private lateinit var store: MediaSettingsStore
    private lateinit var configured: MediaSettings
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AM media plugin settings").apply { isDaemon = true }
    }
    private val status = ArrayList<String>()
    private var standaloneHost = false

    /** AM++ 1.7.6+ replaces the expanded player with its own Compose player. Native player-view hooks are not applicable there. */
    private fun detectStandaloneHost(hostLoader: ClassLoader): Boolean {
        val classes = listOf(
            "dev.amenhancer.player.StandalonePlayerRoot",
            "dev.amenhancer.player.StandalonePlayerRootKt",
            "dev.amenhancer.module.hook.StandalonePlayerSession",
        )
        val loaders = listOf(hostLoader, PluginContext::class.java.classLoader, javaClass.classLoader).filterNotNull().distinct()
        return classes.any { name ->
            loaders.any { loader -> runCatching { Class.forName(name, false, loader) }.isSuccess }
        }
    }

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
        context.onClose { writer.shutdown() }
        // Resolve contracts before any capability registers; all host knowledge stays in this ZIP.
        // A profile without these contracts only loses Lyricon (its install reports Unsupported); never the whole plugin.
        val needsLyricContracts = configured.lyricon || configured.meizuTicker ||
            configured.superLyric || configured.lyricGetter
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
        runCatching {
            val diag = ArtworkAspectDiag.install(runtime)
            runtime.onClose { runCatching { diag.close() } }
        }
        runCatching {
            val gpuDiag = ArtistPageGpuDiag.install(app)
            runtime.onClose { runCatching { gpuDiag.close() } }
        }
        val loader = runtime.hostClassLoader
        val build = TargetBuild(runtime.hostPackageName, runtime.hostVersionName, runtime.hostVersionCode)
        standaloneHost = detectStandaloneHost(loader)
        FileLogger.log("HOST_COMPAT", "standalonePlayer=$standaloneHost host=${runtime.hostVersionName}/${runtime.hostVersionCode}")
        if (standaloneHost) {
            status += "AM++ 1.7.6 独立播放器: 播放器内旧增强已停用，保留内容下载与分享"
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
        install(text.fantasticLogGuard, configured.fantasticLogGuard, "shared:applemusic-fantastic-log-guard") {
            val guard = FantasticLyricLogGuard.install(); runtime.onClose { runCatching { guard.close() } }; guard.status()
        }
        install(text.monetCoverColor, !standaloneHost && configured.monetMode.isEnabled && PluginProfiles.supports("monet"), "shared:applemusic-monet-cover-color") {
            MonetIntegration(runtime, configured.monetMode).install()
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
        install(text.lyricon, !standaloneHost && configured.lyricon && PluginProfiles.supports("lyricon"), "shared:applemusic-lyricon-provider") {
            LyriconIntegration(app, loader, build, CurrentSongCache()).install()
        }
        val systemLyricOptions = SystemLyricDeliveryIntegration.Options(
            meizuTicker = configured.meizuTicker,
            superLyric = configured.superLyric,
            lyricGetter = configured.lyricGetter,
        )
        install(text.systemLyricDelivery, !standaloneHost && systemLyricOptions.anyEnabled && PluginProfiles.supports("systemLyricDelivery"), "shared:applemusic-system-lyric-delivery") {
            SystemLyricDeliveryIntegration(app, loader, build, systemLyricOptions).install()
        }
        install(text.iosControls, !standaloneHost && configured.iosControls && PluginProfiles.supports("iosControls"), "shared:applemusic-player-output-button") {
            IosMediaControls(app, loader, build).install()
        }
        install(text.sharing, configured.sharing && PluginProfiles.supports("sharing"), "shared:applemusic-lyric-share-image") {
            CardSharingFeature().install(CardSharingIntegration(app, loader, build))
        }
        // Liquid-glass player UI and glass dialog styles were removed. These four
        // capabilities (quality dialog, More menu, delete confirmation, sleep timer)
        // stay uninstalled even if an old settings.json still has playerGlass=true.
        // Auto transition, liquid-glass player UI, player drag handle, system-corner chrome
        // and the volume bar are removed in this fork. Old settings.json values are ignored.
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
                        featureSupport = (if (standaloneHost) listOf(
                            "sharing", "contentDownloads", "hdCover", "artistGpuFix"
                        ) else listOf(
                            "lyricon", "systemLyricDelivery", "iosControls",
                            "sharing", "contentDownloads", "monet", "hdCover", "artistGpuFix"
                        ))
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
