package dev.kifranei.ampp.media

import java.util.concurrent.ConcurrentHashMap

/** What a colour found in a view means: an accent role, a global surface role, or a player white-alpha tone. */
internal sealed interface ColorRole {
    data class Accent(val role: AccentRole) : ColorRole
    data class Surface(val role: SurfaceRole) : ColorRole
    data object Player : ColorRole
}

/**
 * Remembers which ARGB values are the host's native colours (learned when a profiled resource is read)
 * and which were produced by this plugin, so already-inflated views can be re-tinted later without
 * guessing: a view colour that is in neither set is never touched. Thread-safe and Android-free.
 *
 * For plugin-applied colours, 24-bit RGB is also tracked so views that derive translucent scrims or
 * blur overlays by modulating the alpha of a Monet colour (e.g. top-bar blur/header fade) still track
 * subsequent cover changes without lagging behind.
 */
internal class ColorRoleBook(private val appliedLimit: Int = 160) {
    private val native = ConcurrentHashMap<Int, ColorRole>()
    private val applied = object : LinkedHashMap<Int, ColorRole>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ColorRole>) = size > appliedLimit
    }
    private val appliedRgb = object : LinkedHashMap<Int, ColorRole>(16, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ColorRole>) = size > appliedLimit
    }

    fun rememberNative(argb: Int, role: ColorRole) {
        if (role is ColorRole.Surface) {
            val rgb = argb and 0x00FFFFFF
            // Pure black/white are shared by text, icons, and backgrounds across light/dark modes;
            // never register them as mode-agnostic native surfaces.
            if (rgb == 0x000000 || rgb == 0xFFFFFF) return
        }
        native.putIfAbsent(argb, role)
    }

    fun rememberApplied(argb: Int, role: ColorRole) {
        if (native.containsKey(argb)) return
        synchronized(applied) {
            applied[argb] = role
            val rgb = argb and 0x00FFFFFF
            // Never index pure black/white in the RGB fallback map so native text/scrims stay safe.
            if (rgb != 0x000000 && rgb != 0xFFFFFF) {
                appliedRgb[rgb] = role
            }
        }
    }

    fun roleOf(argb: Int): ColorRole? {
        native[argb]?.let { return it }
        synchronized(applied) {
            applied[argb]?.let { return it }
            if ((argb ushr 24) > 0) {
                appliedRgb[argb and 0x00FFFFFF]?.let { return it }
            }
        }
        return null
    }

    /** Variant for GradientDrawable fade-out stops where the endpoint has alpha == 0 but carries the old hue. */
    fun roleOfIgnoringAlpha(argb: Int): ColorRole? {
        roleOf(argb)?.let { return it }
        return synchronized(applied) { appliedRgb[argb and 0x00FFFFFF] }
    }

    /** The replacement for a view's current colour under [scheme], or null when it is not ours to change. */
    fun replacement(
        argb: Int,
        scheme: MonetScheme,
        includePlayer: Boolean,
        includeAccent: Boolean,
        includeSurface: Boolean = includeAccent,
        ignoreAlphaForApplied: Boolean = false,
    ): Int? {
        val role = (if (ignoreAlphaForApplied) roleOfIgnoringAlpha(argb) else roleOf(argb)) ?: return null
        val next = when (role) {
            is ColorRole.Accent -> if (includeAccent) MonetColors.accent(role.role, scheme, argb) else return null
            is ColorRole.Surface -> if (includeSurface) MonetColors.surface(role.role, scheme, argb) else return null
            ColorRole.Player -> if (includePlayer) MonetColors.player(scheme, argb) else return null
        }
        return next.takeIf { it != argb }
    }
}
