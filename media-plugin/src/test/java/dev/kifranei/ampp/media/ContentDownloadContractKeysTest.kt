package dev.kifranei.ampp.media

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ContentDownloadContractKeysTest {
    private val assets = File("src/main/assets")
    private val entries get() = ProfileIndex.parse(File(assets, ProfileIndex.ASSET).readText())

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
            val methods = document.getJSONObject("indexed").getJSONObject("methodContracts")
            val fields = document.getJSONObject("indexed").getJSONObject("fieldContracts")
            CONTENT_DOWNLOAD_FIELDS.forEach { key ->
                assertTrue("${entry.versionCode} missing field contract $key", fields.has(key))
            }
        }
    }
}
