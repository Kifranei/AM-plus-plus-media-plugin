package dev.kifranei.ampp.media

import android.app.Application
import android.app.Dialog
import android.os.Build
import dev.amenhancer.plugin.api.PluginCall
import dev.amenhancer.plugin.api.PluginContext
import dev.amenhancer.plugin.api.PluginHook
import java.util.concurrent.Executors

/**
 * Installs Monet colour hooks:
 * - [MonetMode.COVER]: currently playing song's album cover applied to controls/accents only.
 * - [MonetMode.SYSTEM]: Android 12+ system dynamic wallpaper palette applied globally across controls,
 *   page backgrounds, and surfaces (Light & Dark), while strictly excluding Player and Lyrics screens.
 */
internal class MonetIntegration(
    private val runtime: PluginContext,
    private val mode: MonetMode,
    private val standaloneHost: Boolean = false,
) {
    fun install(): TargetCapabilityInstall {
        val profile = MonetProfile.parse(PluginProfiles.document) ?: MonetProfile.fallback
        val io = if (mode.usesCover) {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "AM monet cover colour").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
            }
        } else null
        return try {
            MonetDiag.start(runtime, PluginProfiles.selectedAsset ?: "?")
            val app = runtime.application
            val seeds = SeedStore(runtime.dataDirectory)
            val state = when (mode) {
                MonetMode.SYSTEM -> MonetState(
                    initialSeed = readSystemSeed(app) ?: FALLBACK_SYSTEM_SEED,
                    schemeOverride = { night -> readSystemScheme(app, night) },
                )
                MonetMode.COVER -> MonetState(seeds.read())
                MonetMode.OFF -> MonetState(null)
            }
            val book = ColorRoleBook()
            val status = ResourceColorHooks(runtime, mode, profile, state, book).install(app.resources)
            status.forEach { runtime.log("Monet: $it", null) }
            val composeSync = if (mode.affectsSurfaces && !profile.composeThemes.isEmpty) {
                ComposeThemeSync(app.classLoader, profile.composeThemes, state).also { it.start() }
            } else null
            val coverSource = if (mode.usesCover && io != null) {
                val pipeline = CoverColorPipeline(io, SeedCache(), state, ArtworkSampler::pixels, seeds::write)
                CoverMetadataSource(pipeline).install(runtime)
            } else null
            val playerRoot = app.resources.getIdentifier(profile.playerRootId, "id", runtime.hostPackageName)
            val live = LiveRecolor(app, mode, state, book, playerRoot)
            live.start()
            val dialogHook = if (mode.affectsSurfaces) {
                runCatching {
                    val showMethod = Dialog::class.java.getDeclaredMethod("show")
                    val guard = FailOpen("dialog monet hook") {}
                    runtime.hooks.hook(showMethod, false, object : PluginHook {
                        override fun after(call: PluginCall) = guard.run(Unit) {
                            if (call.throwable != null) return@run
                            (call.receiver as? Dialog)?.let { live.recolorDialog(it) }
                            Unit
                        }
                    })
                }.getOrNull()
            } else null
            runtime.onClose {
                runCatching { dialogHook?.close() }
                runCatching { coverSource?.close() }
                runCatching { composeSync?.close() }
                runCatching { live.close() }
                io?.shutdown()
            }
            val seedHex = state.currentSeed()?.let { Integer.toHexString(it) } ?: "none"
            val scopeSuffix = if (standaloneHost) "（仅非播放页）" else ""
            runtime.log("Monet active: mode=$mode standaloneHost=$standaloneHost seed=$seedHex", null)
            MonetDiag.event("capability", "Monet $mode -> ACTIVE$scopeSuffix (${status.size} note(s): ${status.joinToString("; ").ifEmpty { "none" }})", key = null)
            TargetCapabilityInstall.Active("Monet active: $mode$scopeSuffix")
        } catch (error: Throwable) {
            MonetDiag.event("capability", "Monet $mode -> FAILED at start; Apple Music keeps native colours", error, key = null)
            io?.shutdown()
            throw error
        }
    }

    private fun readSystemSeed(app: Application): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching { app.resources.getColor(android.R.color.system_accent1_500, null) }.getOrNull()
    }

    private fun readSystemScheme(app: Application, night: Boolean): MonetScheme? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            val res = app.resources
            val seed = res.getColor(android.R.color.system_accent1_500, null)
            val a1_10 = res.getColor(android.R.color.system_accent1_10, null)
            val a1_100 = res.getColor(android.R.color.system_accent1_100, null)
            val a1_200 = res.getColor(android.R.color.system_accent1_200, null)
            val a1_300 = res.getColor(android.R.color.system_accent1_300, null)
            val a1_400 = res.getColor(android.R.color.system_accent1_400, null)
            val a1_600 = res.getColor(android.R.color.system_accent1_600, null)
            val a1_700 = res.getColor(android.R.color.system_accent1_700, null)
            val a1_800 = res.getColor(android.R.color.system_accent1_800, null)
            val a1_900 = res.getColor(android.R.color.system_accent1_900, null)

            val n1_10 = res.getColor(android.R.color.system_neutral1_10, null)
            val n1_50 = res.getColor(android.R.color.system_neutral1_50, null)
            val n1_800 = res.getColor(android.R.color.system_neutral1_800, null)
            val n1_900 = res.getColor(android.R.color.system_neutral1_900, null)
            val n2_100 = res.getColor(android.R.color.system_neutral2_100, null)
            val n2_800 = res.getColor(android.R.color.system_neutral2_800, null)

            if (night) {
                MonetScheme(
                    seed = seed,
                    accent = a1_200,
                    accentPressed = a1_300,
                    accentRollover = a1_400,
                    accentGradientStart = a1_100,
                    playerTint = a1_10,
                    onAccent = a1_900,
                    night = true,
                    background = MonetCoverPalette.lerp(n1_900, a1_900, 0.42f),
                    surface = MonetCoverPalette.lerp(n1_800, a1_900, 0.35f),
                    surfaceVariant = MonetCoverPalette.lerp(n2_800, a1_800, 0.35f),
                    accentContainer = a1_800,
                )
            } else {
                MonetScheme(
                    seed = seed,
                    accent = a1_600,
                    accentPressed = a1_700,
                    accentRollover = a1_800,
                    accentGradientStart = a1_400,
                    playerTint = a1_10,
                    onAccent = a1_10,
                    night = false,
                    background = MonetCoverPalette.lerp(n1_10, a1_100, 0.22f),
                    surface = MonetCoverPalette.lerp(n1_50, a1_100, 0.32f),
                    surfaceVariant = MonetCoverPalette.lerp(n2_100, a1_100, 0.40f),
                    accentContainer = a1_100,
                )
            }
        }.getOrNull()
    }

    private companion object {
        const val FALLBACK_SYSTEM_SEED = 0xFF3A6EA5.toInt()
    }
}
