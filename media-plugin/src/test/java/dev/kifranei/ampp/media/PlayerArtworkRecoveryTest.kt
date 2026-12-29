package dev.kifranei.ampp.media

import android.view.ViewGroup
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlayerArtworkRecoveryTest {
    private class Node(val w: Int, val h: Int, val wrapped: Node? = null, val layers: List<Node?>? = null)

    private fun unwrap(root: Node): Node = PlayerArtworkRecovery.innermost(root) { node ->
        node.wrapped ?: node.layers?.let { PlayerArtworkRecovery.topSized(it) { l -> l.w to l.h } }
    }

    @Test fun `transition layers resolve to the incoming top cover instead of the max square bounds`() {
        val old = Node(1000, 1000)
        val incoming = Node(900, 1200)
        val transition = Node(1000, 1200, layers = listOf(old, incoming))
        assertSame(incoming, unwrap(transition))
    }

    @Test fun `rounded wrapper around a layer with an unsized overlay resolves to the real cover`() {
        val cover = Node(1200, 800)
        val overlay = Node(-1, -1)
        val rounded = Node(1200, 1200, wrapped = Node(1200, 1200, layers = listOf(cover, overlay, null)))
        assertSame(cover, unwrap(rounded))
    }

    @Test fun `unsized layers keep the original drawable and self references terminate`() {
        val empty = Node(-1, -1, layers = listOf(Node(0, 0)))
        assertSame(empty, unwrap(empty))
        var hops = 0
        val loop = Node(1, 1)
        assertSame(loop, PlayerArtworkRecovery.innermost(loop) { hops++; it })
        assertEquals(1, hops)
    }

    @Test fun `artwork sync defers only while host size animation runs`() {
        assertFalse(PlayerArtworkRecovery.shouldDeferArtworkSync(false))
        assertTrue(PlayerArtworkRecovery.shouldDeferArtworkSync(true))
    }

    @Test fun `scale pivot is the irregular card centre not the square slot`() {
        assertEquals(444f, PlayerArtworkRecovery.centrePivot(888), 0.01f)
        assertEquals(636f, PlayerArtworkRecovery.centrePivot(1272), 0.01f)
    }

    @Test fun `placeholder cover fits ratio inside square box`() {
        assertEquals(888 to 1272, PlayerArtworkRecovery.fitRatioInSquare(1272, 1272f / 1821f))
        assertEquals(1272 to 1272, PlayerArtworkRecovery.fitRatioInSquare(1272, 1f))
        assertEquals(1272 to 954, PlayerArtworkRecovery.fitRatioInSquare(1272, 4f / 3f))
    }

    @Test fun `host resize is skipped only during an active AutoMix transition`() {
        assertTrue(PlayerArtworkRecovery.shouldResizeHost(hostAutoMixActive = false, transitionActive = false))
        assertTrue(PlayerArtworkRecovery.shouldResizeHost(hostAutoMixActive = false, transitionActive = true))
        // AutoMix 开关常开但不在过渡期：必须同步宿主目标尺寸，否则重新测量会刷回正方形。
        assertTrue(PlayerArtworkRecovery.shouldResizeHost(hostAutoMixActive = true, transitionActive = false))
        assertFalse(PlayerArtworkRecovery.shouldResizeHost(hostAutoMixActive = true, transitionActive = true))
    }

    @Test fun `prepare layout decision expands wrap content and still applies aspect for reused views`() {
        assertEquals(
            PlayerArtworkRecovery.Companion.PrepareLayoutAction.EXPAND_TO_MATCH_PARENT,
            PlayerArtworkRecovery.decidePrepareLayout(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        assertEquals(
            PlayerArtworkRecovery.Companion.PrepareLayoutAction.EXPAND_TO_MATCH_PARENT,
            PlayerArtworkRecovery.decidePrepareLayout(ViewGroup.LayoutParams.WRAP_CONTENT, 1272),
        )
        assertEquals(
            PlayerArtworkRecovery.Companion.PrepareLayoutAction.EXPAND_TO_MATCH_PARENT,
            PlayerArtworkRecovery.decidePrepareLayout(954, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        assertEquals(
            PlayerArtworkRecovery.Companion.PrepareLayoutAction.APPLY_ASPECT_ONLY,
            PlayerArtworkRecovery.decidePrepareLayout(1272, 1272),
        )
        assertEquals(
            PlayerArtworkRecovery.Companion.PrepareLayoutAction.APPLY_ASPECT_ONLY,
            PlayerArtworkRecovery.decidePrepareLayout(954, 1272),
        )
        assertEquals(
            PlayerArtworkRecovery.Companion.PrepareLayoutAction.APPLY_ASPECT_ONLY,
            PlayerArtworkRecovery.decidePrepareLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        assertEquals(
            PlayerArtworkRecovery.Companion.PrepareLayoutAction.APPLY_ASPECT_ONLY,
            PlayerArtworkRecovery.decidePrepareLayout(0, 0),
        )
    }

    @Test fun `player artwork contracts match the reflection types used by PlayerArtworkRecovery`() {
        val document = JSONObject(File("src/main/assets/applemusic-1635.json").readText())
        val recovery = document.getJSONObject("playerRecovery")
        listOf("containerId", "cardId", "imageId").forEach { assertTrue(it, recovery.optString(it).isNotBlank()) }
        assertEquals("artwork_image", recovery.getString("imageId"))
        val indexed = document.getJSONObject("indexed")
        val methods = indexed.getJSONObject("methodContracts")
        val fields = indexed.getJSONObject("fieldContracts")
        val pane = methods.getJSONObject("player-pane-view-created")
        val resize = methods.getJSONObject("player-artwork-resize")
        val videoMode = fields.getJSONObject("player-artwork-video-mode")
        val sizeAnimation = fields.getJSONObject("player-artwork-size-animation")
        val targetSize = fields.getJSONObject("player-artwork-target-size")
        val staticBaseline = fields.getJSONObject("player-artwork-static-baseline")
        // owners[card] 存放 pane（player-pane-view-created 的 this），resize/字段读取都以它为接收者。
        val owner = pane.getString("owner")
        assertEquals(owner, resize.getString("owner"))
        assertEquals(owner, videoMode.getString("owner"))
        assertEquals(owner, sizeAnimation.getString("owner"))
        assertEquals(owner, targetSize.getString("owner"))
        assertEquals(listOf("android.view.View", "android.os.Bundle"), pane.getJSONArray("parameters").strings())
        assertEquals(listOf("boolean", "android.util.Size"), resize.getJSONArray("parameters").strings())
        assertFalse(resize.getBoolean("static"))
        assertEquals("boolean", videoMode.getString("type"))
        assertTrue(sizeAnimation.getString("type") in setOf("android.animation.AnimatorSet", "android.animation.Animator", "android.animation.ValueAnimator"))
        assertEquals("android.util.Size", targetSize.getString("type"))
        assertEquals("android.util.Size", staticBaseline.getString("type"))
        assertEquals("android.view.View", methods.getJSONObject("player-fragment-view").getString("returns"))
    }

    private fun JSONArray.strings() = (0 until length()).map(::getString)
}
