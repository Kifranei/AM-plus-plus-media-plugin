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

    @Test fun `image laid out at the square slot inside an irregular card is pulled back to the card box`() {
        // 2026-12-29 19:56:31.086: card=955x1272, image=1272x1272 at 0,0 (FIT_CENTER tx≈158).
        val fix = PlayerArtworkRecovery.alignedImageFrame(955, 1272, 0, 0, 0, 0, 955 to 1272, 0, 0, 1272, 1272)
        assertTrue(fix != null)
        assertEquals(listOf(0, 0, 955, 1272), fix!!.toList())
    }

    @Test fun `image shifted by a left offset inside the card is realigned and padding is respected`() {
        val shifted = PlayerArtworkRecovery.alignedImageFrame(954, 1272, 0, 0, 0, 0, 954 to 1272, 159, 0, 1113, 1272)
        assertEquals(listOf(0, 0, 954, 1272), shifted!!.toList())
        val padded = PlayerArtworkRecovery.alignedImageFrame(954, 1272, 4, 6, 4, 6, 954 to 1272, 0, 0, 954, 1272)
        assertEquals(listOf(4, 6, 950, 1266), padded!!.toList())
    }

    @Test fun `aligned image, square covers and host-owned card sizes are left alone`() {
        assertEquals(null, PlayerArtworkRecovery.alignedImageFrame(955, 1272, 0, 0, 0, 0, 955 to 1272, 0, 0, 955, 1272))
        // No irregular target recorded (normal square cover / video): host owns the children.
        assertEquals(null, PlayerArtworkRecovery.alignedImageFrame(1272, 1272, 0, 0, 0, 0, null, 0, 0, 1272, 1272))
        // Card not (yet) at the plugin target, e.g. mid shape transition: do not touch.
        assertEquals(null, PlayerArtworkRecovery.alignedImageFrame(1272, 1272, 0, 0, 0, 0, 955 to 1272, 0, 0, 1272, 1272))
        assertEquals(null, PlayerArtworkRecovery.alignedImageFrame(0, 0, 0, 0, 0, 0, 955 to 1272, 0, 0, 0, 0))
    }

    @Test fun `host target drift triggers a re-sync only after the plugin synced that target`() {
        val target = 955 to 1272
        assertTrue(PlayerArtworkRecovery.hostTargetDrifted(1272, 1272, target, target))
        assertFalse(PlayerArtworkRecovery.hostTargetDrifted(955, 1272, target, target))
        assertFalse(PlayerArtworkRecovery.hostTargetDrifted(1272, 1272, null, target))
        assertFalse(PlayerArtworkRecovery.hostTargetDrifted(1272, 1272, 1272 to 1272, target))
        assertFalse(PlayerArtworkRecovery.hostTargetDrifted(0, 0, target, target))
    }

    private class FakeConstraintParams(var width: Int, var height: Int, @JvmField var dimensionRatio: String?)
    private class PlainParams(var width: Int, var height: Int)

    @Test fun `switching from irregular cover back to square restores dimensionRatio`() {
        val params = FakeConstraintParams(1272, 1272, "1:1")
        val original = PlayerArtworkRecovery.captureCardLayout(params.width, params.height, params)

        assertTrue(
            PlayerArtworkRecovery.applyCardAspectLayout(
                params = params,
                original = original,
                currentWidth = params.width,
                currentHeight = params.height,
                targetW = 955,
                targetH = 1272,
                irregular = true,
            ) { w, h -> params.width = w; params.height = h },
        )
        assertEquals(955, params.width)
        assertEquals(1272, params.height)
        assertEquals(null, params.dimensionRatio)

        assertTrue(
            PlayerArtworkRecovery.applyCardAspectLayout(
                params = params,
                original = original,
                currentWidth = params.width,
                currentHeight = params.height,
                targetW = 1272,
                targetH = 1272,
                irregular = false,
            ) { w, h -> params.width = w; params.height = h },
        )
        assertEquals(1272, params.width)
        assertEquals(1272, params.height)
        assertEquals("1:1", params.dimensionRatio)

        assertFalse(
            PlayerArtworkRecovery.applyCardAspectLayout(
                params = params,
                original = original,
                currentWidth = params.width,
                currentHeight = params.height,
                targetW = 1272,
                targetH = 1272,
                irregular = false,
            ) { w, h -> params.width = w; params.height = h },
        )
    }

    @Test fun `restoreNativeCardLayout restores original size and dimensionRatio even when size already matches`() {
        val params = FakeConstraintParams(1272, 1272, "1:1")
        val original = PlayerArtworkRecovery.captureCardLayout(params.width, params.height, params)

        params.width = 955
        params.height = 1272
        params.dimensionRatio = null
        assertTrue(
            PlayerArtworkRecovery.restoreNativeCardLayout(params, original, params.width, params.height) { w, h ->
                params.width = w; params.height = h
            },
        )
        assertEquals(1272, params.width)
        assertEquals(1272, params.height)
        assertEquals("1:1", params.dimensionRatio)

        // 宽高已等于原值但约束比例仍被清空时，必须依然恢复 "1:1" 并返回 true。
        params.dimensionRatio = null
        assertTrue(
            PlayerArtworkRecovery.restoreNativeCardLayout(params, original, params.width, params.height) { w, h ->
                params.width = w; params.height = h
            },
        )
        assertEquals("1:1", params.dimensionRatio)
    }

    @Test fun `card layout helpers ignore missing dimensionRatio field safely`() {
        val params = PlainParams(1272, 1272)
        val original = PlayerArtworkRecovery.captureCardLayout(params.width, params.height, params)
        assertFalse(original.hasDimensionRatio)
        assertTrue(
            PlayerArtworkRecovery.applyCardAspectLayout(
                params, original, params.width, params.height, 955, 1272, irregular = true,
            ) { w, h -> params.width = w; params.height = h },
        )
        assertEquals(955, params.width)
        assertTrue(
            PlayerArtworkRecovery.restoreNativeCardLayout(params, original, params.width, params.height) { w, h ->
                params.width = w; params.height = h
            },
        )
        assertEquals(1272, params.width)
    }

    private fun JSONArray.strings() = (0 until length()).map(::getString)
}
