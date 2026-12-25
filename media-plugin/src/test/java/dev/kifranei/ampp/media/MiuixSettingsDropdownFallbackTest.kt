package dev.kifranei.ampp.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiuixSettingsDropdownFallbackTest {
    @Test fun `canUseGlassDropdown respects SDK threshold and short-circuits below API 33`() {
        var probed = false
        assertFalse(canUseGlassDropdown(sdkInt = 31) { probed = true; true })
        assertFalse(canUseGlassDropdown(sdkInt = 32) { probed = true; true })
        assertFalse(probed)

        assertFalse(canUseGlassDropdown(sdkInt = 33) { false })
        assertFalse(canUseGlassDropdown(sdkInt = 34) { false })

        assertTrue(canUseGlassDropdown(sdkInt = 33) { true })
        assertTrue(canUseGlassDropdown(sdkInt = 36) { true })
    }

    @Test fun `isComposeComputedStateAvailable returns false when ComputedStateKt is missing`() {
        val parent = MiuixSettingsDropdownFallbackTest::class.java.classLoader
        val blockingLoader = object : ClassLoader(parent) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == COMPOSE_COMPUTED_STATE_CLASS) {
                    throw ClassNotFoundException(name)
                }
                return super.loadClass(name, resolve)
            }
        }
        assertFalse(isComposeComputedStateAvailable(blockingLoader))
        assertFalse(canUseGlassDropdown(sdkInt = 34) { isComposeComputedStateAvailable(blockingLoader) })

        val expected = runCatching { Class.forName(COMPOSE_COMPUTED_STATE_CLASS, false, parent) }.isSuccess
        assertEquals(expected, isComposeComputedStateAvailable(parent))
    }

    @Test fun `OverlayDropdownPreference popup path bytecode does not reference ComputedStateKt`() {
        val loader = checkNotNull(MiuixSettingsDropdownFallbackTest::class.java.classLoader)
        val classes = listOf(
            "top/yukonga/miuix/kmp/preference/OverlayDropdownPreferenceKt.class",
            "top/yukonga/miuix/kmp/popup/OverlayDropdownPopupKt.class",
            "top/yukonga/miuix/kmp/overlay/OverlayListPopupKt.class",
            "top/yukonga/miuix/kmp/layout/ListPopupLayoutKt.class",
            "top/yukonga/miuix/kmp/utils/MiuixPopupUtils.class",
        )
        classes.forEach { path ->
            val stream = loader.getResourceAsStream(path)
            assertNotNull("Missing class on test classpath: $path", stream)
            val content = stream!!.use { String(it.readBytes(), Charsets.ISO_8859_1) }
            assertFalse("$path unexpectedly references ComputedStateKt", content.contains("ComputedStateKt"))
        }
    }
}
