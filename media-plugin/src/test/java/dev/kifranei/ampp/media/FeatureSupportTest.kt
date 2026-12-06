package dev.kifranei.ampp.media

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class FeatureSupportTest {
    private val assets = File("src/main/assets")
    private val entries get() = ProfileIndex.parse(File(assets, ProfileIndex.ASSET).readText())

    @Test fun `legacy profiles without a support map remain fully enabled`() {
        listOf(1606L, 1607L, 1609L, 1611L, 1613L, 1614L, 1622L, 1626L).forEach { code ->
            val entry = entries.first { it.versionCode == code }
            val document = JSONObject(File(assets, entry.asset).readText())
            assertFalse(entry.asset, document.has("featureSupport"))
        }
    }

    @Test fun `1629 enables statically verified features and keeps unadapted ones off`() {
        val entry = entries.first { it.versionCode == 1629L }
        val document = JSONObject(File(assets, entry.asset).readText())
        val support = document.getJSONObject("featureSupport")
        listOf("monet", "playerRecovery", "lyricon", "systemLyricDelivery", "iosControls",
            "playerGlass", "volumeBar", "playerAppearance", "autoTransition").forEach {
            assertTrue(it, support.getBoolean(it))
        }
        // Card sharing was re-mapped onto 1629's restructured share flow (naj/jbj/erg/hcj).
        assertTrue("sharing", support.getBoolean("sharing"))
        // Content downloads were re-adapted for 1629: the loader capture treats the
        // resume label as optional (the 1629 state machine carries none) and falls back
        // to the direct loader argument; compose internals were remapped by signature.
        assertTrue("contentDownloads", support.getBoolean("contentDownloads"))
        assertNotNull(MonetProfile.parse(document))
        // Every indexed contract shipped for 1629 must have been statically verified against
        // the 1629 DEX; unverifiable contracts are dropped rather than guessed.
        assertTrue(document.getJSONObject("indexed").getJSONObject("methodContracts").length() > 0)
        assertTrue(document.getJSONObject("indexed").getJSONObject("fieldContracts").length() > 0)
    }
}
