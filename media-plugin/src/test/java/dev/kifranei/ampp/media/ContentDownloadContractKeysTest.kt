package dev.kifranei.ampp.media

import android.app.Application
import dev.amenhancer.plugin.api.PluginContext
import dev.amenhancer.plugin.api.PluginHook
import dev.amenhancer.plugin.api.PluginHooks
import dev.amenhancer.plugin.api.PluginObserver
import dev.amenhancer.plugin.api.PluginRegistration
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.lang.reflect.Executable

class ContentDownloadContractKeysTest {
    private val assets = File("src/main/assets")
    private val entries get() = ProfileIndex.parse(File(assets, ProfileIndex.ASSET).readText())

    private class TestHost(val name: String, val code: Long, val files: File) : PluginContext {
        override fun getApplication(): Application = error("Not used")
        override fun getHostClassLoader(): ClassLoader = javaClass.classLoader!!
        override fun getHostPackageName() = "com.apple.android.music"
        override fun getHostVersionName() = name
        override fun getHostVersionCode() = code
        override fun getDataDirectory(): File = error("Not used")
        override fun getCacheDirectory(): File = error("Not used")
        override fun openAsset(path: String): InputStream = File(files, path).inputStream()
        override fun log(message: String, error: Throwable?) = Unit
        override fun onClose(action: Runnable) = Unit
        override fun claimResource(key: String, exclusive: Boolean) = PluginRegistration { }
        override fun getHooks(): PluginHooks = object : PluginHooks {
            override fun hook(target: Executable, exclusive: Boolean, callback: PluginHook) = PluginRegistration { }
            override fun observe(target: Executable, callback: PluginObserver) = PluginRegistration { }
        }
    }

    @Test fun `strict content download fields carry the contract prefix and resolve per profile`() {
        CONTENT_DOWNLOAD_FIELDS.forEach { key ->
            assertTrue("strict key must be prefixed: $key", key.startsWith("content-download-"))
        }
        CONTENT_DOWNLOAD_OPTIONAL_FIELDS.forEach { key ->
            assertTrue("optional key must be prefixed: $key", key.startsWith("content-download-"))
        }
    }

    @Test fun `strict content download contracts exist in every enabled shipped profile`() {
        entries.forEach { entry ->
            val document = JSONObject(File(assets, entry.asset).readText())
            if (!document.has("contentDownloads")) return@forEach
            val support = document.optJSONObject("featureSupport")
            if (support != null && !support.optBoolean("contentDownloads", true)) return@forEach
            val fields = document.getJSONObject("indexed").getJSONObject("fieldContracts")
            CONTENT_DOWNLOAD_FIELDS.forEach { key ->
                assertTrue("${entry.versionCode} missing field contract $key", fields.has(key))
            }
        }
    }

    @Test fun `optional resume label returns null cleanly on 1629 1631 1635 and exists on 1626`() {
        val names = entries.associate { it.versionCode to it.versionName }
        val key = "content-download-loader-resume-label"
        listOf(1629L, 1631L, 1635L).forEach { code ->
            PluginProfiles.load(TestHost(names.getValue(code), code, assets))
            val fields = PluginProfiles.document.getJSONObject("indexed").getJSONObject("fieldContracts")
            assertFalse("$code should omit optional $key", fields.has(key))
            assertNull("optionalField must return null without throwing on $code", PluginProfiles.optionalField(key))
        }
        val legacy = JSONObject(File(assets, entries.first { it.versionCode == 1626L }.asset).readText())
        assertTrue(legacy.getJSONObject("indexed").getJSONObject("fieldContracts").has(key))
    }
}
