package dev.kifranei.ampp.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StandaloneHostGatingTest {
    @Test fun `standalone host exposes only coexisting settings keys`() {
        val keys = settingsFeatureKeys(standaloneHost = true)
        assertEquals(
            listOf(
                "lyricon",
                "systemLyricDelivery",
                "monet",
                "sharing",
                "contentDownloads",
                "hdCover",
                "artistGpuFix",
            ),
            keys,
        )
        val allowList = keys.associateWith { true }
        keys.forEach { key ->
            assertTrue("standaloneHost allow-list must show $key", isSettingsFeatureSupported(key, allowList))
        }
        val forbidden = listOf(
            "iosControls",
            "fantasticLogGuard",
            "playerRecovery",
            "playerGlass",
            "playerAppearance",
            "volumeBar",
            "autoTransition",
        )
        forbidden.forEach { key ->
            assertFalse("standaloneHost must exclude $key", key in keys)
            assertFalse("standaloneHost allow-list must hide $key", isSettingsFeatureSupported(key, allowList))
        }
    }

    @Test fun `legacy host exposes only the 8 streamlined settings keys`() {
        val keys = settingsFeatureKeys(standaloneHost = false)
        val expected = listOf(
            "lyricon", "systemLyricDelivery", "iosControls",
            "sharing", "contentDownloads",
            "monet", "hdCover", "artistGpuFix",
        )
        assertEquals(expected, keys)
        val allowList = keys.associateWith { true }
        expected.forEach { key ->
            assertTrue("legacy host must include $key", key in keys)
            assertTrue("legacy host allow-list must show $key", isSettingsFeatureSupported(key, allowList))
        }
        val removed = listOf(
            "playerGlass", "playerAppearance", "volumeBar", "autoTransition", "fantasticLogGuard",
        )
        removed.forEach { key ->
            assertFalse("legacy host must exclude $key", key in keys)
            assertFalse("legacy host allow-list must hide $key", isSettingsFeatureSupported(key, allowList))
        }
    }

    @Test fun `settings allow-list hides unlisted keys when non-empty`() {
        assertTrue(isSettingsFeatureSupported("lyricon", emptyMap()))
        assertTrue(isSettingsFeatureSupported("iosControls", emptyMap()))

        val standaloneMap = mapOf(
            "lyricon" to true,
            "systemLyricDelivery" to true,
            "monet" to true,
            "sharing" to true,
            "contentDownloads" to true,
            "hdCover" to true,
            "artistGpuFix" to false,
        )
        assertTrue(isSettingsFeatureSupported("lyricon", standaloneMap))
        assertTrue(isSettingsFeatureSupported("systemLyricDelivery", standaloneMap))
        assertTrue(isSettingsFeatureSupported("monet", standaloneMap))
        assertTrue(isSettingsFeatureSupported("sharing", standaloneMap))
        assertTrue(isSettingsFeatureSupported("hdCover", standaloneMap))
        assertFalse(isSettingsFeatureSupported("artistGpuFix", standaloneMap))
        assertFalse(isSettingsFeatureSupported("iosControls", standaloneMap))
        assertFalse(isSettingsFeatureSupported("fantasticLogGuard", standaloneMap))
        assertFalse(isSettingsFeatureSupported("playerGlass", standaloneMap))
        assertFalse(isSettingsFeatureSupported("playerAppearance", standaloneMap))
        assertFalse(isSettingsFeatureSupported("volumeBar", standaloneMap))
        assertFalse(isSettingsFeatureSupported("autoTransition", standaloneMap))
    }

    @Test fun `monet excludes standalone 1_7_6 player classes and entries while keeping mini player`() {
        assertTrue(isMonetExcludedClassName("dev.amenhancer.player.StandalonePlayerRoot"))
        assertTrue(isMonetExcludedClassName("dev.amenhancer.player.StandalonePlayerRootKt"))
        assertTrue(isMonetExcludedClassName("dev.amenhancer.player.ui.SomeSheet"))
        assertTrue(isMonetExcludedClassName("com.apple.android.music.player.fragment.PlayerMainFragment"))
        assertFalse(isMonetExcludedClassName("com.apple.android.music.MiniPlayerView"))
        assertFalse(isMonetExcludedClassName("com.google.android.material.bottomnavigation.BottomNavigationView"))
        assertFalse(isMonetExcludedClassName("com.apple.android.music.HomeActivity"))

        assertTrue(isMonetExcludedEntryName("standalone_player"))
        assertTrue(isMonetExcludedEntryName("standalonePlayerContainer"))
        assertTrue(isMonetExcludedEntryName("player_container"))
        assertTrue(isMonetExcludedEntryName("fullplayerSongImage"))
        assertTrue(isMonetExcludedEntryName("player_lyrics"))
        assertFalse(isMonetExcludedEntryName("mini_player_bar"))
        assertFalse(isMonetExcludedEntryName("miniplayer_title"))
    }

    @Test fun `detectStandaloneHost matches any known 1_7_6 marker class`() {
        val emptyLoader = object : ClassLoader(null) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                throw ClassNotFoundException(name)
            }
        }
        assertFalse(detectStandaloneHost(listOf(null, emptyLoader)))

        STANDALONE_HOST_CLASSES.forEach { marker ->
            val loader = object : ClassLoader(null) {
                override fun findClass(name: String): Class<*> {
                    if (name == marker) {
                        val bytes = minimalClassBytes(name.replace('.', '/'))
                        return defineClass(name, bytes, 0, bytes.size)
                    }
                    throw ClassNotFoundException(name)
                }
            }
            assertTrue("expected standalone marker hit for $marker", detectStandaloneHost(listOf(emptyLoader, loader)))
        }
    }

    /** 构造最小合法 JVM 8 空公共类字节码（继承 java/lang/Object），供 Class.forName 类名校验测试使用。 */
    private fun minimalClassBytes(internalName: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val data = java.io.DataOutputStream(out)
        data.writeInt(0xCAFEBABE.toInt())
        data.writeShort(0) // minor
        data.writeShort(52) // major (Java 8)
        data.writeShort(5) // constant_pool_count = 4 entries + 1
        // #1: Utf8 internalName
        data.writeByte(1); data.writeUTF(internalName)
        // #2: Class #1
        data.writeByte(7); data.writeShort(1)
        // #3: Utf8 java/lang/Object
        data.writeByte(1); data.writeUTF("java/lang/Object")
        // #4: Class #3
        data.writeByte(7); data.writeShort(3)
        data.writeShort(0x0021) // ACC_PUBLIC | ACC_SUPER
        data.writeShort(2) // this_class
        data.writeShort(4) // super_class
        data.writeShort(0) // interfaces_count
        data.writeShort(0) // fields_count
        data.writeShort(0) // methods_count
        data.writeShort(0) // attributes_count
        data.flush()
        return out.toByteArray()
    }

    @Test fun `anchor probe dedup emits only non-empty changed snapshots`() {
        val first = listOf("node=1 cls=A", "node=2 cls=B")
        val changed = listOf("node=1 cls=A", "node=2 cls=C")
        assertFalse(shouldEmitContentDownloadAnchorProbe(null, emptyList()))
        assertTrue(shouldEmitContentDownloadAnchorProbe(null, first))
        assertFalse(shouldEmitContentDownloadAnchorProbe(first, first.toList()))
        assertFalse(shouldEmitContentDownloadAnchorProbe(first, emptyList()))
        assertTrue(shouldEmitContentDownloadAnchorProbe(first, changed))
    }
}
