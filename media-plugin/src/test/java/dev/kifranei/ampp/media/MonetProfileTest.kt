package dev.kifranei.ampp.media

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MonetProfileTest {
    private val assets = File("src/main/assets")
    private val entries get() = ProfileIndex.parse(File(assets, ProfileIndex.ASSET).readText())
    private fun document(code: Long) = JSONObject(File(assets, entries.first { it.versionCode == code }.asset).readText())

    @Test fun `verified Monet sections ship with the builds inherited from the standalone plugin`() {
        val expected = setOf(1606L, 1607L, 1609L, 1611L, 1613L, 1614L, 1629L)
        val actual = entries.filter { document(it.versionCode).has("monet") }.map { it.versionCode }.toSet()
        assertEquals(expected, actual)
    }

    @Test fun `every Monet section parses and describes stable resource names`() {
        entries.forEach { entry ->
            val profile = MonetProfile.parse(document(entry.versionCode)) ?: return@forEach
            assertTrue(profile.accent.any { it.name == "key_color" })
            assertTrue(profile.player.contains("player_vibrant_primary"))
            assertEquals("player_root", profile.playerRootId)
            assertEquals(profile.accent.size, profile.accent.map { it.name }.toSet().size)
            assertEquals(profile.player.size, profile.player.toSet().size)
        }
    }

    @Test fun `profiles inherited from the standalone plugin keep their original role mapping`() {
        fun roles(code: Long) = MonetProfile.parse(document(code))!!.accent.map { it.role }.toSet()
        assertEquals(setOf(AccentRole.ACCENT), roles(1611))
        assertEquals(MonetProfile.parse(document(1611)), MonetProfile.parse(document(1613)))
        assertEquals(MonetProfile.parse(document(1613)), MonetProfile.parse(document(1614)))
        assertTrue(roles(1609).containsAll(setOf(AccentRole.PRESSED, AccentRole.ROLLOVER)))
    }


    @Test fun `fallback contract is the verified 1614-style aliased resource family`() {
        assertEquals(MonetProfile.parse(document(1614)), MonetProfile.fallback)
    }

    @Test fun `broken Monet sections are rejected`() {
        assertThrows(Exception::class.java) { MonetProfile.parse(JSONObject("""{"monet":{"schemaVersion":2}}""")) }
        assertThrows(Exception::class.java) {
            MonetProfile.parse(JSONObject("""{"monet":{"schemaVersion":1,"playerRootId":"x","accent":[{"name":"a","role":"zzz"}],"player":[{"name":"p"}]}}"""))
        }
        assertNull(MonetProfile.parse(JSONObject("""{"indexed":{}}""")))
    }
}
