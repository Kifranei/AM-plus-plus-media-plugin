package dev.kifranei.ampp.media

import dev.amenhancer.plugin.api.PluginContext
import java.util.concurrent.Executors

/** Installs cover-derived colour hooks. Monet uses framework/resource contracts only, not obfuscated host methods. */
internal class MonetIntegration(
    private val runtime: PluginContext,
    private val mode: MonetMode,
) {
    fun install(): TargetCapabilityInstall {
        val profile = MonetProfile.parse(PluginProfiles.document) ?: MonetProfile.fallback
        val io = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "AM monet cover colour").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
        return try {
            MonetDiag.start(runtime, PluginProfiles.selectedAsset ?: "?")
            val seeds = SeedStore(runtime.dataDirectory)
            val state = MonetState(seeds.read())
            val book = ColorRoleBook()
            val pipeline = CoverColorPipeline(io, SeedCache(), state, ArtworkSampler::pixels, seeds::write)
            val app = runtime.application
            val status = ResourceColorHooks(runtime, mode, profile, state, book).install(app.resources)
            status.forEach { runtime.log("Monet: $it", null) }
            val source = CoverMetadataSource(pipeline).install(runtime)
            val playerRoot = app.resources.getIdentifier(profile.playerRootId, "id", runtime.hostPackageName)
            val live = LiveRecolor(app, mode, state, book, playerRoot)
            live.start()
            runtime.onClose {
                runCatching { source.close() }
                runCatching { live.close() }
                io.shutdown()
            }
            runtime.log("Monet cover colour active: $mode", null)
            MonetDiag.event("capability", "Monet $mode -> ACTIVE (${status.size} note(s): ${status.joinToString("; ").ifEmpty { "none" }})", key = null)
            TargetCapabilityInstall.Active("Monet cover colour active: $mode")
        } catch (error: Throwable) {
            MonetDiag.event("capability", "Monet $mode -> FAILED at start; Apple Music keeps native colours", error, key = null)
            io.shutdown()
            throw error
        }
    }
}
