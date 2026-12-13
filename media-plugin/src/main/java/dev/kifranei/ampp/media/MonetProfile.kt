package dev.kifranei.ampp.media

import org.json.JSONArray
import org.json.JSONObject

internal enum class AccentRole { ACCENT, PRESSED, ROLLOVER, GRADIENT_START }

internal enum class SurfaceRole { BACKGROUND, SURFACE, SURFACE_VARIANT, ACCENT_CONTAINER }

internal data class AccentResource(val name: String, val role: AccentRole)

internal data class SurfaceResource(val name: String, val role: SurfaceRole)

/** Colour resource names (not numeric ids, which change per build) the plugin may recolour. */
internal data class MonetProfile(
    val accent: List<AccentResource>,
    val player: List<String>,
    val playerRootId: String,
    val surface: List<SurfaceResource> = defaultSurfaces,
    val composeThemes: ComposeThemeHolders = ComposeThemeHolders(),
) {
    companion object {
        /** Verified Apple Music 7.x page background, card, material, and fill resources (excludes player_* and lyrics_*). */
        val defaultSurfaces: List<SurfaceResource> = listOf(
            SurfaceResource("background_color", SurfaceRole.BACKGROUND),
            SurfaceResource("settings_background_color", SurfaceRole.BACKGROUND),
            SurfaceResource("credits_page_background_color", SurfaceRole.BACKGROUND),
            SurfaceResource("background_material_dark", SurfaceRole.BACKGROUND),
            SurfaceResource("background_material_light", SurfaceRole.BACKGROUND),
            SurfaceResource("design_dark_default_color_background", SurfaceRole.BACKGROUND),
            SurfaceResource("design_default_color_background", SurfaceRole.BACKGROUND),
            SurfaceResource("m3_sys_color_dark_background", SurfaceRole.BACKGROUND),
            SurfaceResource("m3_sys_color_light_background", SurfaceRole.BACKGROUND),
            SurfaceResource("m3_sys_color_dynamic_dark_background", SurfaceRole.BACKGROUND),
            SurfaceResource("m3_sys_color_dynamic_light_background", SurfaceRole.BACKGROUND),
            SurfaceResource("material_personalized_color_background", SurfaceRole.BACKGROUND),
            SurfaceResource("m3_sys_color_dynamic_dark_surface_container_lowest", SurfaceRole.BACKGROUND),
            SurfaceResource("m3_sys_color_dynamic_light_surface_container_lowest", SurfaceRole.BACKGROUND),
            SurfaceResource("material_personalized_color_surface_container_lowest", SurfaceRole.BACKGROUND),
            SurfaceResource("m3_sys_color_dark_surface_container_lowest", SurfaceRole.BACKGROUND),
            SurfaceResource("m3_sys_color_light_surface_container_lowest", SurfaceRole.BACKGROUND),
            SurfaceResource("header_background", SurfaceRole.BACKGROUND),
            SurfaceResource("background_color_layer1", SurfaceRole.SURFACE),
            SurfaceResource("background_floating_material_dark", SurfaceRole.SURFACE),
            SurfaceResource("background_floating_material_light", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dark_surface", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_light_surface", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dark_surface_container_low", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_light_surface_container_low", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dark_surface_container", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_light_surface_container", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dark_surface_dim", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_light_surface_dim", SurfaceRole.SURFACE),
            SurfaceResource("design_dark_default_color_surface", SurfaceRole.SURFACE),
            SurfaceResource("design_default_color_surface", SurfaceRole.SURFACE),
            SurfaceResource("cardview_dark_background", SurfaceRole.SURFACE),
            SurfaceResource("cardview_light_background", SurfaceRole.SURFACE),
            SurfaceResource("dialog_background", SurfaceRole.SURFACE),
            SurfaceResource("bottomsheet_background", SurfaceRole.SURFACE),
            SurfaceResource("mtrl_dialog_background", SurfaceRole.SURFACE),
            SurfaceResource("card_background", SurfaceRole.SURFACE),
            SurfaceResource("surface_container", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dynamic_dark_surface", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dynamic_light_surface", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dynamic_dark_surface_container_low", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dynamic_light_surface_container_low", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dynamic_dark_surface_container", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dynamic_light_surface_container", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dynamic_dark_surface_dim", SurfaceRole.SURFACE),
            SurfaceResource("m3_sys_color_dynamic_light_surface_dim", SurfaceRole.SURFACE),
            SurfaceResource("material_personalized_color_surface", SurfaceRole.SURFACE),
            SurfaceResource("material_personalized_color_surface_container_low", SurfaceRole.SURFACE),
            SurfaceResource("material_personalized_color_surface_container", SurfaceRole.SURFACE),
            SurfaceResource("material_personalized_color_surface_dim", SurfaceRole.SURFACE),
            SurfaceResource("tab_background", SurfaceRole.SURFACE),
            SurfaceResource("secondary_background_color", SurfaceRole.SURFACE),
            SurfaceResource("system_gray_6", SurfaceRole.SURFACE),
            SurfaceResource("apple_material_background", SurfaceRole.SURFACE),
            SurfaceResource("apple_material_background_light", SurfaceRole.SURFACE),
            SurfaceResource("apple_material_background_dark", SurfaceRole.SURFACE),
            SurfaceResource("apple_material_background_thick", SurfaceRole.SURFACE),
            SurfaceResource("apple_material_background_thick_light", SurfaceRole.SURFACE),
            SurfaceResource("apple_material_background_thick_dark", SurfaceRole.SURFACE),
            SurfaceResource("credits_section_background_color", SurfaceRole.SURFACE),
            SurfaceResource("gray_background", SurfaceRole.SURFACE),
            SurfaceResource("query_context_background_color", SurfaceRole.SURFACE),
            SurfaceResource("tertiary_background_color", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dark_surface_container_high", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_light_surface_container_high", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dark_surface_container_highest", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_light_surface_container_highest", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dark_surface_variant", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_light_surface_variant", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dark_surface_bright", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_light_surface_bright", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("system_gray_5", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("system_gray_5_dark", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("system_gray_5_light", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("system_light_gray", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("search_view_background", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("collection_search_filter_uber_background", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("button_background", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("play_button_background", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("toolbar_back_button_background", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("primary_fill_color", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("secondary_fill_color", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("tertiary_fill_color", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("tertiary_fill_color_opaque", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("quaternary_fill_color", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("placeholder_background_color", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("placeholder_background_color_light", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("placeholder_background_color_dark", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("snack_bar_color", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dynamic_dark_surface_container_high", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dynamic_light_surface_container_high", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dynamic_dark_surface_container_highest", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dynamic_light_surface_container_highest", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dynamic_dark_surface_variant", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dynamic_light_surface_variant", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dynamic_dark_surface_bright", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("m3_sys_color_dynamic_light_surface_bright", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("material_personalized_color_surface_container_high", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("material_personalized_color_surface_container_highest", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("material_personalized_color_surface_variant", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("material_personalized_color_surface_bright", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("tooltip_background_color", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("tooltip_background_dark", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("tooltip_background_light", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("separator_color", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("translucent_separator_color", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("gray_divider", SurfaceRole.SURFACE_VARIANT),
            SurfaceResource("bottom_navigation_active_indicator", SurfaceRole.ACCENT_CONTAINER),
        )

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
                AccentResource("color_primary_pressed", AccentRole.PRESSED),
                AccentResource("color_primary_rollover", AccentRole.ROLLOVER),
                AccentResource("color_primary_gradient_start", AccentRole.GRADIENT_START),
                AccentResource("color_primary_crossfade_bottom", AccentRole.ACCENT),
                AccentResource("download_button_tint_color", AccentRole.ACCENT),
                AccentResource("actionitem_more_tint_color", AccentRole.ACCENT),
                AccentResource("transfer_progress_bar", AccentRole.ACCENT),
                AccentResource("vector_tint_theme_color", AccentRole.ACCENT),
                AccentResource("social_profile_follow_button_text_color", AccentRole.ACCENT),
                AccentResource("preference_fallback_accent_color", AccentRole.ACCENT),
            ),
            player = listOf(
                "player_vibrant_primary", "player_vibrant_secondary", "player_vibrant_tertiary",
                "player_vibrant_quarternary", "player_vibrant_35", "player_seekbar_color", "player_progress_path_color",
            ),
            playerRootId = "player_root",
            surface = defaultSurfaces,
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
            val parsedSurface = monet.optJSONArray("surface")?.let { array ->
                (0 until array.length()).map {
                    val item = array.getJSONObject(it)
                    SurfaceResource(item.getString("name"), when (item.getString("role")) {
                        "background" -> SurfaceRole.BACKGROUND
                        "surface" -> SurfaceRole.SURFACE
                        "surfaceVariant" -> SurfaceRole.SURFACE_VARIANT
                        "accentContainer" -> SurfaceRole.ACCENT_CONTAINER
                        else -> error("Unknown surface role")
                    })
                }
            }.orEmpty()
            val surface = (parsedSurface + defaultSurfaces).distinctBy { it.name }
            val composeThemes = parseComposeThemes(monet.optJSONObject("composeThemes"))
            check(accent.isNotEmpty() && player.isNotEmpty())
            return MonetProfile(accent, player, monet.getString("playerRootId"), surface, composeThemes)
        }

        private fun parseComposeThemes(json: JSONObject?): ComposeThemeHolders {
            json ?: return ComposeThemeHolders()
            fun JSONArray?.strings(): List<String> =
                if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf(String::isNotBlank) }
            val apple = json.optJSONObject("appleColors")
            val material = json.optJSONObject("materialColorSchemes")
            return ComposeThemeHolders(
                appleColorsLight = apple?.optJSONArray("lightHolders").strings(),
                appleColorsDark = apple?.optJSONArray("darkHolders").strings(),
                appleColorsField = apple?.optString("field", "a").takeUnless { it.isNullOrBlank() } ?: "a",
                materialSchemeLight = material?.optJSONArray("lightHolders").strings(),
                materialSchemeDark = material?.optJSONArray("darkHolders").strings(),
                materialSchemeField = material?.optString("field", "a").takeUnless { it.isNullOrBlank() } ?: "a",
            )
        }
    }
}
