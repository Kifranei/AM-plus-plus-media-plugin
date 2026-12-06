package dev.kifranei.ampp.media

import org.json.JSONObject

internal enum class AccentRole { ACCENT, PRESSED, ROLLOVER, GRADIENT_START }

internal data class AccentResource(val name: String, val role: AccentRole)

/** Colour resource names (not numeric ids, which change per build) the plugin may recolour. */
internal data class MonetProfile(val accent: List<AccentResource>, val player: List<String>, val playerRootId: String) {
    companion object {
        /** Resource names stable across the Apple Music 7.x colour system. Unlike the obfuscated media contracts,
         * every name is checked with getIdentifier before hooking, so absence fails open without touching the host. */
        val fallback = MonetProfile(
            accent = listOf(
                AccentResource("key_color", AccentRole.ACCENT),
                AccentResource("key_color_light", AccentRole.ACCENT),
                AccentResource("key_color_dark", AccentRole.ACCENT),
                AccentResource("color_primary", AccentRole.ACCENT),
                AccentResource("color_primary_disabled", AccentRole.ACCENT),
                AccentResource("color_primary_disabled_track", AccentRole.ACCENT),
                AccentResource("color_primary_pressed", AccentRole.ACCENT),
                AccentResource("color_primary_rollover", AccentRole.ACCENT),
                AccentResource("color_primary_gradient_start", AccentRole.ACCENT),
                AccentResource("color_primary_crossfade_bottom", AccentRole.ACCENT),
            ),
            player = listOf(
                "player_vibrant_primary", "player_vibrant_secondary", "player_vibrant_tertiary",
                "player_vibrant_quarternary", "player_vibrant_35", "player_seekbar_color", "player_progress_path_color",
            ),
            playerRootId = "player_root",
        )
        /** Parses the optional Monet section of a media host profile; null means this host build has no verified colour contract. */
        fun parse(document: JSONObject): MonetProfile? {
            val monet = document.optJSONObject("monet") ?: return null
            check(monet.getInt("schemaVersion") == 1) { "Unsupported monet schema" }
            val accent = monet.getJSONArray("accent").let { array ->
                (0 until array.length()).map {
                    val item = array.getJSONObject(it)
                    AccentResource(item.getString("name"), when (item.getString("role")) {
                        "accent" -> AccentRole.ACCENT
                        "pressed" -> AccentRole.PRESSED
                        "rollover" -> AccentRole.ROLLOVER
                        "gradientStart" -> AccentRole.GRADIENT_START
                        else -> error("Unknown role")
                    })
                }
            }
            val player = monet.getJSONArray("player").let { array ->
                (0 until array.length()).map { array.getJSONObject(it).getString("name") }
            }
            check(accent.isNotEmpty() && player.isNotEmpty())
            return MonetProfile(accent, player, monet.getString("playerRootId"))
        }
    }
}
