package dev.kifranei.ampp.media

import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * Profiled Compose theme palette holder classes (e.g. Apple Music's hardcoded `AppleColors` and
 * Material 3 `ColorScheme` singletons that bypass `Resources.getColor`).
 */
internal data class ComposeThemeHolders(
    val appleColorsLight: List<String> = emptyList(),
    val appleColorsDark: List<String> = emptyList(),
    val appleColorsField: String = "a",
    val materialSchemeLight: List<String> = emptyList(),
    val materialSchemeDark: List<String> = emptyList(),
    val materialSchemeField: String = "a",
) {
    val isEmpty: Boolean
        get() = appleColorsLight.isEmpty() && appleColorsDark.isEmpty() &&
            materialSchemeLight.isEmpty() && materialSchemeDark.isEmpty()
}

/**
 * Syncs Apple Music's Jetpack Compose theme singletons (`AppleColors` and Material 3 `ColorScheme`)
 * with the active [MonetState] so Compose screens such as Settings render tinted cards, surfaces,
 * dividers, and switches instead of hardcoded neutral grays.
 *
 * Strictly fail-open and self-verifying: before mutating any field, verifies `toString()` matches
 * `"AppleColors("` or `"ColorScheme("`, preserves each field's original alpha, and never touches
 * text labels, literal black/white, semantic colours, or `playerSubtitleBackground`.
 */
internal class ComposeThemeSync(
    private val classLoader: ClassLoader,
    private val holders: ComposeThemeHolders,
    private val state: MonetState,
) : AutoCloseable {
    private data class BoundField(
        val field: Field,
        val role: ColorRole,
        val originalLong: Long,
    )

    private data class BoundTarget(
        val instance: Any,
        val night: Boolean,
        val fields: List<BoundField>,
        val cacheFields: List<Field>,
    )

    private var boundTargets: List<BoundTarget>? = null
    private var listener: AutoCloseable? = null
    private var closed = false
    private val guard = FailOpen("compose theme sync") { close() }

    fun start() {
        if (holders.isEmpty) return
        applyNow()
        listener = state.addListener { applyNow() }
    }

    fun applyNow() = guard.run(Unit) {
        if (closed || holders.isEmpty) return@run
        val lightScheme = state.scheme(night = false)
        val darkScheme = state.scheme(night = true)
        if (lightScheme == null && darkScheme == null) return@run
        val targets = boundTargets ?: resolveTargets().also { boundTargets = it }
        if (targets.isEmpty()) return@run
        for (target in targets) {
            val scheme = if (target.night) darkScheme else lightScheme
            if (scheme == null) continue
            for (bf in target.fields) {
                val origArgb = (bf.originalLong ushr 32).toInt()
                val mapped = when (val role = bf.role) {
                    is ColorRole.Accent -> MonetColors.accent(role.role, scheme, origArgb)
                    is ColorRole.Surface -> MonetColors.surface(role.role, scheme, origArgb)
                    ColorRole.Player -> origArgb
                }
                val packed = (mapped.toLong() and 0xFFFFFFFFL) shl 32
                bf.field.setLong(target.instance, packed)
            }
            for (cache in target.cacheFields) {
                runCatching { cache.set(target.instance, null) }
            }
        }
    }

    private fun resolveTargets(): List<BoundTarget> {
        val out = ArrayList<BoundTarget>()
        holders.appleColorsLight.forEach { name ->
            resolveHolder(name, holders.appleColorsField, night = false, expectedPrefix = "AppleColors(", roleMap = APPLE_COLORS_ROLES, clearCaches = false)
                ?.let { out += it }
        }
        holders.appleColorsDark.forEach { name ->
            resolveHolder(name, holders.appleColorsField, night = true, expectedPrefix = "AppleColors(", roleMap = APPLE_COLORS_ROLES, clearCaches = false)
                ?.let { out += it }
        }
        holders.materialSchemeLight.forEach { name ->
            resolveHolder(name, holders.materialSchemeField, night = false, expectedPrefix = "ColorScheme(", roleMap = MATERIAL_SCHEME_ROLES, clearCaches = true)
                ?.let { out += it }
        }
        holders.materialSchemeDark.forEach { name ->
            resolveHolder(name, holders.materialSchemeField, night = true, expectedPrefix = "ColorScheme(", roleMap = MATERIAL_SCHEME_ROLES, clearCaches = true)
                ?.let { out += it }
        }
        return out
    }

    private fun resolveHolder(
        holderClassName: String,
        staticFieldName: String,
        night: Boolean,
        expectedPrefix: String,
        roleMap: Map<String, ColorRole>,
        clearCaches: Boolean,
    ): BoundTarget? {
        return runCatching {
            val holderClass = Class.forName(holderClassName, true, classLoader)
            val holderField = holderClass.getDeclaredField(staticFieldName).apply { isAccessible = true }
            if (!Modifier.isStatic(holderField.modifiers)) return@runCatching null
            val instance = holderField.get(null) ?: return@runCatching null
            val sig = runCatching { instance.toString() }.getOrNull().orEmpty()
            if (!sig.startsWith(expectedPrefix)) return@runCatching null

            val boundFields = ArrayList<BoundField>()
            val cacheFields = ArrayList<Field>()
            for (field in instance.javaClass.declaredFields) {
                if (Modifier.isStatic(field.modifiers)) continue
                field.isAccessible = true
                if (field.type == Long::class.javaPrimitiveType) {
                    val role = roleMap[field.name] ?: continue
                    val orig = field.getLong(instance)
                    // Only remap standard sRGB packed Compose Color values (low 32 bits == 0).
                    if ((orig and 0xFFFFFFFFL) != 0L) continue
                    boundFields += BoundField(field, role, orig)
                } else if (clearCaches && !field.type.isPrimitive && !Modifier.isFinal(field.modifiers)) {
                    cacheFields += field
                }
            }
            if (boundFields.isEmpty()) null else BoundTarget(instance, night, boundFields, cacheFields)
        }.getOrNull()
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { listener?.close() }
        listener = null
    }

    companion object {
        /**
         * Verified `AppleColors` (`ju0` in Apple Music 1631) field-to-role map.
         * Explicitly excludes `Q` (`playerSubtitleBackground`), `z..F`/`K` (text labels),
         * `c`/`l` (literal black/white), and `h..n` (semantic red/green/yellow/blue/teal/indigo).
         */
        internal val APPLE_COLORS_ROLES: Map<String, ColorRole> = mapOf(
            "p" to ColorRole.Surface(SurfaceRole.BACKGROUND),       // systemBackground
            "s" to ColorRole.Surface(SurfaceRole.BACKGROUND),       // systemGroupedBackground
            "q" to ColorRole.Surface(SurfaceRole.SURFACE),          // secondarySystemBackground (Settings cards)
            "t" to ColorRole.Surface(SurfaceRole.SURFACE),          // secondarySystemGroupedBackground
            "g" to ColorRole.Surface(SurfaceRole.SURFACE),          // systemGray6
            "S" to ColorRole.Surface(SurfaceRole.SURFACE),          // appleMaterialBackground
            "Y" to ColorRole.Surface(SurfaceRole.SURFACE),          // tooltipBackgroundColor
            "e0" to ColorRole.Surface(SurfaceRole.SURFACE),         // searchLandingUpsellCardBgColor
            "r" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // tertiarySystemBackground
            "u" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // tertiarySystemGroupedBackground
            "f" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // systemGray5
            "v" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // fill
            "w" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // secondaryFill
            "x" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // tertiaryFill
            "y" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // quaternaryFill
            "o" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // systemDivider
            "G" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // separator (Settings dividers)
            "H" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // systemDividerVibrant
            "I" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // opaqueSeparator
            "R" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),  // iconPlatterColor
            "a0" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT), // largeButtonPlatterColor
            "J" to ColorRole.Accent(AccentRole.ACCENT),             // keyColor
        )

        /**
         * Verified Material 3 `ColorScheme` (`cr3` in Apple Music 1631) field-to-role map.
         * Explicitly excludes `on*` text/icon colours and `error*` semantic colours.
         */
        internal val MATERIAL_SCHEME_ROLES: Map<String, ColorRole> = mapOf(
            "a" to ColorRole.Accent(AccentRole.ACCENT),                     // primary
            "t" to ColorRole.Accent(AccentRole.ACCENT),                     // surfaceTint
            "K" to ColorRole.Accent(AccentRole.ACCENT),                     // primaryFixed
            "L" to ColorRole.Accent(AccentRole.ACCENT),                     // primaryFixedDim
            "c" to ColorRole.Surface(SurfaceRole.ACCENT_CONTAINER),         // primaryContainer
            "h" to ColorRole.Surface(SurfaceRole.ACCENT_CONTAINER),         // secondaryContainer
            "l" to ColorRole.Surface(SurfaceRole.ACCENT_CONTAINER),         // tertiaryContainer
            "n" to ColorRole.Surface(SurfaceRole.BACKGROUND),               // background
            "J" to ColorRole.Surface(SurfaceRole.BACKGROUND),               // surfaceContainerLowest
            "p" to ColorRole.Surface(SurfaceRole.SURFACE),                  // surface
            "E" to ColorRole.Surface(SurfaceRole.SURFACE),                  // surfaceDim
            "I" to ColorRole.Surface(SurfaceRole.SURFACE),                  // surfaceContainerLow
            "F" to ColorRole.Surface(SurfaceRole.SURFACE),                  // surfaceContainer
            "r" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),          // surfaceVariant
            "D" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),          // surfaceBright
            "G" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),          // surfaceContainerHigh
            "H" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),          // surfaceContainerHighest
            "A" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),          // outline
            "B" to ColorRole.Surface(SurfaceRole.SURFACE_VARIANT),          // outlineVariant
        )
    }
}
