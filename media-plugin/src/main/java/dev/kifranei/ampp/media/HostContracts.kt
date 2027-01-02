package dev.kifranei.ampp.media

import dev.amenhancer.plugin.api.PluginContext
import dev.amenhancer.plugin.api.PluginUnsupportedException
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal data class TargetBuild(val packageName: String, val versionName: String, val versionCode: Long) {
    val displayName get() = "$versionName ($versionCode)"
}
/** One shipped host profile: the exact host build it describes and the asset holding its contracts. */
internal data class ProfileEntry(val packageName: String, val versionName: String, val versionCode: Long, val asset: String) {
    val displayName get() = "$versionName / $versionCode"
}

/** assets/profiles.json lists every shipped profile; adding a host version is one JSON file plus one entry. */
internal object ProfileIndex {
    const val ASSET = "profiles.json"
    fun parse(text: String): List<ProfileEntry> {
        val root = JSONObject(text)
        val packageName = root.getString("packageName")
        val array = root.getJSONArray("profiles")
        val entries = (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            ProfileEntry(packageName, item.getString("versionName"), item.getLong("versionCode"), item.getString("asset"))
        }
        check(entries.map { it.versionCode to it.versionName }.toSet().size == entries.size) { "Duplicate profile version" }
        return entries
    }
    /** Exact (package, versionName, versionCode) match; degraded mode never substitutes a different exact profile. */
    fun select(entries: List<ProfileEntry>, packageName: String, versionName: String, versionCode: Long): ProfileEntry? =
        entries.firstOrNull { it.packageName == packageName && it.versionName == versionName && it.versionCode == versionCode }
    /** Nearest shipped profile at or below the host build. Candidate for the validation-gated degraded
     *  fallback only: an exact match is always preferred, and the candidate must still pass reflection
     *  validation before any hook is installed. */
    fun selectFallback(entries: List<ProfileEntry>, packageName: String, versionCode: Long): ProfileEntry? =
        entries.filter { it.packageName == packageName && it.versionCode <= versionCode }.maxByOrNull { it.versionCode }
    fun unsupportedMessage(entries: List<ProfileEntry>) =
        "仅适配 Apple Music " + entries.joinToString("、") { it.displayName }
}

internal object PluginProfiles {
    /** Degraded fallback gate: the nearest lower profile is substituted only when at least this fraction of
     *  its method/field contracts still resolve verbatim against the running host. A minor version bump keeps
     *  obfuscated names stable and passes easily; a reshuffle (the 1626 → 1629 case) fails the gate and the
     *  build is refused exactly as before — never silently hooking wrong-shaped code. */
    private const val DEGRADED_MIN_PASS_RATE = 0.9
    lateinit var document: JSONObject
    private lateinit var loader: ClassLoader
    private var selected: ProfileEntry? = null
    private var hostBuild: TargetBuild? = null
    /** True when running on a profile built for an older host, accepted only through the validation gate. */
    var degraded = false
        private set
    /** Human-readable degraded-mode validation outcome for diagnostics; null in exact-profile mode. */
    var degradedReport: String? = null
        private set
    /** Choose the profile for the host build; unsupported builds are refused before any hook is installed. */
    fun load(context: PluginContext) {
        val entries = context.openAsset(ProfileIndex.ASSET).bufferedReader().use { ProfileIndex.parse(it.readText()) }
        degraded = false
        degradedReport = null
        var entry = ProfileIndex.select(entries, context.hostPackageName, context.hostVersionName, context.hostVersionCode)
        var fallback = false
        if (entry == null) {
            val candidate = ProfileIndex.selectFallback(entries, context.hostPackageName, context.hostVersionCode)
                ?: throw PluginUnsupportedException(ProfileIndex.unsupportedMessage(entries) +
                    "；当前为 ${context.hostVersionName} / ${context.hostVersionCode}")
            entry = candidate
            fallback = true
        }
        val loaded = context.openAsset(entry.asset).bufferedReader().use { JSONObject(it.readText()) }
        check(loaded.getString("packageName") == entry.packageName && loaded.getString("versionName") == entry.versionName &&
            loaded.getLong("versionCode") == entry.versionCode) { "Profile ${entry.asset} does not describe ${entry.displayName}" }
        loader = context.hostClassLoader
        document = loaded
        selected = entry
        hostBuild = TargetBuild(context.hostPackageName, context.hostVersionName, context.hostVersionCode)
        if (fallback) applyDegradedGate(context, entries, entry)
    }
    /** Reflection-validate every contract of the fallback profile against the running host; refuse the build
     *  when the pass rate proves an obfuscation reshuffle, otherwise continue in degraded mode where surviving
     *  contracts install normally and broken ones fail open per feature at install time. */
    private fun applyDegradedGate(context: PluginContext, entries: List<ProfileEntry>, entry: ProfileEntry) {
        val indexed = document.getJSONObject("indexed")
        val total = (indexed.optJSONObject("methodContracts")?.length() ?: 0) + (indexed.optJSONObject("fieldContracts")?.length() ?: 0)
        val broken = selfCheck()
        val resolved = total - broken.size
        val rate = if (total == 0) 0.0 else resolved.toDouble() / total
        val summary = "degraded fallback ${entry.displayName} -> ${context.hostVersionName} / ${context.hostVersionCode}: " +
            "$resolved/$total contracts resolve (${(rate * 100).toInt()}%)"
        if (total == 0 || rate < DEGRADED_MIN_PASS_RATE) {
            degradedReport = "$summary — refused"
            context.log("profile: $degradedReport", null)
            throw PluginUnsupportedException(ProfileIndex.unsupportedMessage(entries) +
                "；当前为 ${context.hostVersionName} / ${context.hostVersionCode}，兼容模式校验仅 ${(rate * 100).toInt()}% 契约存活（需 ≥90%），判定为混淆重排，已拒绝")
        }
        degraded = true
        degradedReport = "$summary — degraded mode active" + if (broken.isNotEmpty()) "; broken: " + broken.take(8).joinToString("; ") else ""
        context.log("profile: $degradedReport", null)
    }
    val selectedAsset: String? get() = selected?.asset
    /** Optional per-feature evidence gate. Profiles without this object are fully supported legacy profiles. */
    fun supports(feature: String): Boolean = runCatching {
        document.optJSONObject("featureSupport")?.optBoolean(feature, true) ?: true
    }.getOrDefault(true)
    /** Matches the host build this profile was loaded for. In degraded mode the selected profile describes an
     *  older build but still applies to the running host, so the comparison is against the host, not the profile. */
    fun find(packageName: String, versionName: String, versionCode: Long): PluginProfiles? =
        takeIf { hostBuild?.let { it.packageName == packageName && it.versionName == versionName && it.versionCode == versionCode } == true }
    fun type(name: String): Class<*> = when (name) {
        "void" -> Void.TYPE
        "int" -> Integer.TYPE
        "long" -> java.lang.Long.TYPE
        "float" -> java.lang.Float.TYPE
        "boolean" -> java.lang.Boolean.TYPE
        // ClassLoader.loadClass cannot resolve array descriptors such as "[Lfoo.Bar;" (self-check reported
        // editorial-video-url-selector as ClassNotFoundException on every build); Class.forName can.
        else -> if (name.startsWith("[")) Class.forName(name, false, loader) else loader.loadClass(name)
    }
    fun method(key: String): Method = try { resolveMethod(key) } catch (error: Throwable) {
        MediaDiag.event("contract", "method '$key' unresolved: ${describeContract("methodContracts", key)} " +
            "(capability ${MediaDiag.capability ?: "late"})", error, key = "contract|m|$key")
        throw error
    }
    private fun resolveMethod(key: String): Method {
        val contract = document.getJSONObject("indexed").getJSONObject("methodContracts").getJSONObject(key)
        val parameters = contract.getJSONArray("parameters")
        return type(contract.getString("owner")).getDeclaredMethod(contract.getString("name"),
            *(0 until parameters.length()).map { type(parameters.getString(it)) }.toTypedArray()).apply {
            check(returnType == type(contract.getString("returns")) && Modifier.isStatic(modifiers) == contract.getBoolean("static")) {
                "return/static mismatch"
            }
            isAccessible = true
        }
    }
    private fun resolveField(key: String): java.lang.reflect.Field {
        val contract = document.getJSONObject("indexed").getJSONObject("fieldContracts").getJSONObject(key)
        return type(contract.getString("owner")).getDeclaredField(contract.getString("name")).apply {
            check(type == PluginProfiles.type(contract.getString("type")) && !Modifier.isStatic(modifiers)) { "type/static mismatch" }
            isAccessible = true
        }
    }
    /** Human-readable `owner.name(params)` of a contract for diagnostics; never throws. */
    fun describeContract(section: String, key: String): String = runCatching {
        val contract = document.getJSONObject("indexed").getJSONObject(section).optJSONObject(key) ?: return "missing in ${selected?.asset}"
        val params = contract.optJSONArray("parameters")?.let { array -> (0 until array.length()).joinToString(",") { array.getString(it) } }
        "${contract.optString("owner")}.${contract.optString("name")}" + (params?.let { "($it)" } ?: ":${contract.optString("type")}")
    }.getOrDefault("?")
    /** Resolves every method/field contract in the selected profile once; returns the unresolved keys. Never throws. */
    fun selfCheck(): List<String> {
        val broken = ArrayList<String>()
        runCatching {
            val indexed = document.getJSONObject("indexed")
            for ((section, resolve) in listOf<Pair<String, (String) -> Any>>("methodContracts" to ::resolveMethod, "fieldContracts" to ::resolveField)) {
                val keys = indexed.optJSONObject(section)?.keys()?.asSequence()?.toList() ?: continue
                keys.forEach { key ->
                    runCatching { resolve(key) }.onFailure { broken += "$section/$key=${describeContract(section, key)} (${it.javaClass.simpleName})" }
                }
            }
        }.onFailure { broken += "selfCheck:${it.javaClass.simpleName}" }
        return broken
    }
    fun field(key: String): java.lang.reflect.Field = try { resolveField(key) } catch (error: Throwable) {
        MediaDiag.event("contract", "field '$key' unresolved: ${describeContract("fieldContracts", key)} " +
            "(capability ${MediaDiag.capability ?: "late"})", error, key = "contract|f|$key")
        throw error
    }
    /** 读取可选字段契约；profile 未声明该键时静默返回 null，不触发错误堆栈日志。 */
    fun optionalField(key: String): java.lang.reflect.Field? {
        val fields = runCatching {
            document.optJSONObject("indexed")?.optJSONObject("fieldContracts")
        }.getOrNull() ?: return null
        if (!fields.has(key)) return null
        return runCatching { field(key) }.getOrNull()
    }
}
internal sealed interface TargetCapabilityInstall {
    val message: String
    data class Active(override val message: String) : TargetCapabilityInstall
    data class Unsupported(override val message: String) : TargetCapabilityInstall
}
internal fun interface LyriconTarget { fun install(): TargetCapabilityInstall }
internal fun interface PlayerAudioOutputTarget { fun install(): TargetCapabilityInstall }
internal fun interface AudioQualityDialogTarget { fun install(present: (AudioQualityDialogSurface) -> Boolean): TargetCapabilityInstall }
internal fun interface CardSharingTarget { fun install(export: (NativeShareImage, Boolean) -> Unit): TargetCapabilityInstall }

internal data class SongIdentity(val appleMusicId: Long)
internal data class CurrentSong(val item: Any, val details: SongIdentity)
internal class CurrentSongCache {
    @Volatile private var song: CurrentSong? = null
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    fun current() = song
    fun publish(item: Any, id: Long) {
        if (id <= 0L) return
        song = CurrentSong(item, SongIdentity(id))
        listeners.forEach { it() }
    }
    fun addListener(listener: () -> Unit): AutoCloseable {
        listeners += listener
        if (song != null) listener()
        return AutoCloseable { listeners -= listener }
    }
}
