package dev.kifranei.ampp.media

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoMixRoutingTest {
    @Test
    fun `host off from an active host AutoMix stays off after restart`() {
        // Reproduced path: auto_transition=false, auto_mix_enabled=true at startup.
        assertEquals(AutoMixEngine.HOST, AutoMixRouting.initial(hostEnabled = true, pluginStoredEnabled = false))
        // Turning host AutoMix OFF is an OFF intent, not a request for plugin takeover.
        assertEquals(AutoMixEngine.OFF, AutoMixRouting.onHostChanged(hostEnabled = false, current = AutoMixEngine.HOST))
        // After force-stop both persisted preferences are false, so a fresh start stays OFF.
        assertEquals(AutoMixEngine.OFF, AutoMixRouting.initial(hostEnabled = false, pluginStoredEnabled = false))
    }

    @Test
    fun `host off never switches an idle plugin engine on`() {
        assertEquals(AutoMixEngine.OFF, AutoMixRouting.onHostChanged(hostEnabled = false, current = AutoMixEngine.OFF))
    }

    @Test
    fun `late host off echo keeps an already running plugin engine on`() {
        assertEquals(AutoMixEngine.PLUGIN, AutoMixRouting.initial(hostEnabled = false, pluginStoredEnabled = true))
        assertEquals(AutoMixEngine.PLUGIN, AutoMixRouting.onHostChanged(hostEnabled = false, current = AutoMixEngine.PLUGIN))
    }

    @Test
    fun `host on suppresses a running plugin engine and stays host after restart`() {
        assertEquals(AutoMixEngine.PLUGIN, AutoMixRouting.initial(hostEnabled = false, pluginStoredEnabled = true))
        assertEquals(AutoMixEngine.HOST, AutoMixRouting.onHostChanged(hostEnabled = true, current = AutoMixEngine.PLUGIN))
        assertEquals(AutoMixEngine.HOST, AutoMixRouting.initial(hostEnabled = true, pluginStoredEnabled = false))
    }

    @Test
    fun `stale plugin flag does not resurrect after host was turned off`() {
        // Even if a stale stored true survived, host wins at startup and host OFF turns all off.
        assertEquals(AutoMixEngine.HOST, AutoMixRouting.initial(hostEnabled = true, pluginStoredEnabled = true))
        assertEquals(AutoMixEngine.OFF, AutoMixRouting.onHostChanged(hostEnabled = false, current = AutoMixEngine.HOST))
    }

    @Test
    fun `queue total switch on hands control to host and off turns everything off`() {
        assertEquals(AutoMixEngine.HOST, AutoMixRouting.onTotalSwitch(enabled = true))
        assertEquals(AutoMixEngine.HOST, AutoMixRouting.initial(hostEnabled = true, pluginStoredEnabled = false))
        assertEquals(AutoMixEngine.OFF, AutoMixRouting.onHostChanged(hostEnabled = false, current = AutoMixEngine.HOST))
        assertEquals(AutoMixEngine.OFF, AutoMixRouting.onTotalSwitch(enabled = false))
    }

    @Test
    fun `plugin switch on runs plugin engine and off turns it off`() {
        assertEquals(AutoMixEngine.PLUGIN, AutoMixRouting.onPluginSwitch(enabled = true))
        assertEquals(AutoMixEngine.PLUGIN, AutoMixRouting.onHostChanged(hostEnabled = false, current = AutoMixEngine.PLUGIN))
        assertEquals(AutoMixEngine.OFF, AutoMixRouting.onPluginSwitch(enabled = false))
    }
}
