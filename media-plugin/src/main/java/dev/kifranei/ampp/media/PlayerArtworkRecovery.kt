package dev.kifranei.ampp.media

import android.animation.Animator
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * The native square container owns the big cover size; a transition-sized child does not.
 * The former hook on the artwork resize setter (player-artwork-resize, fragment.l.E1(boolean, Size)) was
 * removed: it collided with another registration on the same target. Only view lifecycle observers remain.
 */
internal class PlayerArtworkRecovery(private val build: TargetBuild) {
    companion object {
        private const val MAX_UNWRAP_DEPTH = 8

        /** Host AutoMix owns the cover animation; never resize/hide its ImageView. */
        @Volatile var hostAutoMixActive = false

        internal enum class PrepareLayoutAction { EXPAND_TO_MATCH_PARENT, APPLY_ASPECT_ONLY }

        /** 决定 prepare() 时是否先扩展为 MATCH_PARENT；非 WRAP_CONTENT 分支仍需继续应用比例修正。 */
        internal fun decidePrepareLayout(width: Int, height: Int): PrepareLayoutAction =
            if (width == ViewGroup.LayoutParams.WRAP_CONTENT || height == ViewGroup.LayoutParams.WRAP_CONTENT) {
                PrepareLayoutAction.EXPAND_TO_MATCH_PARENT
            } else {
                PrepareLayoutAction.APPLY_ASPECT_ONLY
            }

        /**
         * 仅在宿主 AutoMix 过渡动画进行中跳过 player-artwork-resize。
         * [hostAutoMixActive] 表示宿主 AutoMix 开关常开，而非过渡期；若据此一直跳过，宿主保存的
         * 目标尺寸始终是正方形，下一次重新测量会把异形卡片刷回 1:1。
         */
        internal fun shouldResizeHost(hostAutoMixActive: Boolean, transitionActive: Boolean): Boolean =
            !(hostAutoMixActive && transitionActive)

        /**
         * Defer card resizing / host resize sync while the host size animation is running
         * (play/pause scale on seek). Scale/translation alone must NOT defer:
         * the card's resting transform is not identity, so deferring on it
         * left the card square indefinitely (2026-12-29 device test).
         * Resizing the irregular card mid-animation shifts its scale anchor
         * sideways for a few frames, and the host resize call cancels the
         * running animation outright (sheet dismiss included, so back
         * appears to do nothing until the activity finishes). The pre-draw
         * watch retries every frame, so the sync lands right after the
         * animation settles.
         */
        internal fun shouldDeferArtworkSync(sizeAnimationRunning: Boolean): Boolean =
            sizeAnimationRunning

        /** Scale anchor must be the view's own centre, not the square slot's. */
        internal fun centrePivot(size: Int): Float = size / 2f

        /** Fit [ratio] (w/h) inside a square box of [side], touching one pair of edges. */
        internal fun fitRatioInSquare(side: Int, ratio: Float): Pair<Int, Int> =
            if (ratio >= 1f) side to (side / ratio).toInt().coerceAtLeast(1)
            else (side * ratio).toInt().coerceAtLeast(1) to side


        /** 沿包装链向内解包，直到 [next] 返回 null；带深度上限防止环引用。 */
        internal fun <T : Any> innermost(root: T, maxDepth: Int = MAX_UNWRAP_DEPTH, next: (T) -> T?): T {
            var current = root
            repeat(maxDepth) { current = next(current)?.takeIf { it !== current } ?: return current }
            return current
        }

        /** 图层中自顶向下第一个具备有效尺寸的图层（TransitionDrawable 末层即新封面）。 */
        internal fun <T> topSized(layers: List<T?>, size: (T) -> Pair<Int, Int>): T? =
            layers.asReversed().firstOrNull { layer -> layer != null && size(layer).let { it.first > 0 && it.second > 0 } }

        private fun unwrapGeneric(drawable: Drawable): Drawable? {
            runCatching { drawable.current }.getOrNull()?.takeIf { it !== drawable }?.let { return it }
            runCatching { drawable.javaClass.getMethod("getWrappedDrawable").invoke(drawable) as? Drawable }
                .getOrNull()?.takeIf { it !== drawable }?.let { return it }
            return runCatching { drawable.javaClass.getMethod("getDrawable").invoke(drawable) as? Drawable }
                .getOrNull()?.takeIf { it !== drawable }
        }

        /** 取 ImageView 实际展示的封面 Drawable，穿透 TransitionDrawable / LayerDrawable / DrawableWrapper / 圆角包装。 */
        private fun contentDrawable(drawable: Drawable, maxDepth: Int = MAX_UNWRAP_DEPTH): Drawable {
            if (maxDepth <= 0) return drawable
            return innermost(drawable, maxDepth) { current ->
                when (current) {
                    is BitmapDrawable -> null
                    is DissolveDrawable -> current.newDrawable
                    is LayerDrawable -> topSized((0 until current.numberOfLayers).map(current::getDrawable)) {
                        if (it === current) -1 to -1 else drawableDimensionsInner(it, maxDepth - 1)
                    }
                    is DrawableWrapper -> current.drawable
                    else -> unwrapGeneric(current)
                }
            }
        }

        /** 解包 Drawable 后提取位图（兼容 BitmapDrawable 与 RoundedBitmapDrawable 等含 getBitmap() 的包装）。 */
        internal fun extractBitmap(drawable: Drawable?): Bitmap? {
            if (drawable == null) return null
            val inner = contentDrawable(drawable)
            if (inner is BitmapDrawable) return inner.bitmap
            return runCatching {
                inner.javaClass.getMethod("getBitmap").invoke(inner) as? Bitmap
            }.getOrNull()
        }

        /** 提取真实封面宽高：优先解包后的位图尺寸，缺失时回退 intrinsicWidth/Height。 */
        internal fun drawableDimensions(drawable: Drawable): Pair<Int, Int> =
            drawableDimensionsInner(drawable, MAX_UNWRAP_DEPTH)

        private fun drawableDimensionsInner(drawable: Drawable, maxDepth: Int): Pair<Int, Int> {
            val inner = contentDrawable(drawable, maxDepth)
            val bitmap = if (inner is BitmapDrawable) inner.bitmap else runCatching {
                inner.javaClass.getMethod("getBitmap").invoke(inner) as? Bitmap
            }.getOrNull()
            if (bitmap != null && bitmap.width > 0 && bitmap.height > 0) {
                return bitmap.width to bitmap.height
            }
            return inner.intrinsicWidth to inner.intrinsicHeight
        }
    }

    fun install(): TargetCapabilityInstall {
        val profile = PluginProfiles.find(build.packageName, build.versionName, build.versionCode)
            ?: return TargetCapabilityInstall.Unsupported("No verified artwork layout")
        val names = profile.document.getJSONObject("playerRecovery")
        val imageIdName = names.getString("imageId")
        val getView = PluginProfiles.method("player-fragment-view")
        val mainType = PluginProfiles.method("player-controller-create-view").declaringClass
        val videoMode = PluginProfiles.field("player-artwork-video-mode")
        val sizeAnimation = PluginProfiles.field("player-artwork-size-animation")
        val resizeMethod = runCatching { PluginProfiles.method("player-artwork-resize") }.getOrNull()
        val originals = WeakHashMap<View, Pair<Int, Int>>()
        val owners = WeakHashMap<View, WeakReference<Any>>()
        val syncedSizes = WeakHashMap<View, Pair<Int, Int>>()
        val watches = WeakHashMap<View, ArtworkAspectWatch>()
        val scope = PluginScope()
        val uiHandler = Handler(Looper.getMainLooper())
        var hostRoot: WeakReference<View>? = null
        var hostTransitionActive = false

        fun card(root: View): View? {
            val view = root.findViewById<View>(root.resources.getIdentifier(names.getString("cardId"), "id", build.packageName)) ?: return null
            val parent = view.parent as? ViewGroup ?: return null
            return view.takeIf { parent.id == root.resources.getIdentifier(names.getString("containerId"), "id", build.packageName) }
        }
        fun nativeSize(view: View) {
            val original = originals[view] ?: return
            val params = view.layoutParams ?: return
            if (params.width != original.first || params.height != original.second) {
                params.width = original.first
                params.height = original.second
                view.layoutParams = params
            }
            syncedSizes.remove(view)
        }

        fun hasTransitionText(view: View): Boolean {
            if (view is TextView && view.text?.toString()?.contains("过渡") == true) return true
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    if (hasTransitionText(view.getChildAt(i))) return true
                }
            }
            return false
        }
        fun applyAspectNow(root: View, forcedRatio: Float? = null) {
            if (!root.isAttachedToWindow || root.width <= 0) return
            val card = card(root) ?: return
            val container = card.parent as? ViewGroup ?: return
            val image = card.findViewById<ImageView>(
                root.resources.getIdentifier(imageIdName, "id", build.packageName),
            ) ?: return
            if (image.scaleType != ImageView.ScaleType.FIT_CENTER) {
                image.scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val ownerForAnim = owners[card]?.get()
            val sizeAnimationRunning = ownerForAnim != null &&
                (runCatching { sizeAnimation.get(ownerForAnim) as? Animator }.getOrNull()?.isRunning == true)
            if (shouldDeferArtworkSync(sizeAnimationRunning)) {
                // Paused state stops pre-draw passes, so a deferred sync
                // would never run and the refilled portrait cover stays
                // shifted in the square slot. Retry after the animation.
                root.postDelayed({ if (scope.isActive) applyAspectNow(root) }, 400L)
                return
            }
            // 圆角/过渡/图层包装的 intrinsic 尺寸可能是各层最大值（常为正方形），需解包到真实封面。
            val side = minOf(container.width, container.height)
            if (side <= 0) return
            val rawDrawable = image.drawable
            val (width, height) = rawDrawable?.let { drawableDimensions(it) } ?: (0 to 0)
            // Cover not loaded yet (black placeholder): pre-size the card
            // from the current track's MediaSession artwork ratio, checked
            // per track, instead of keeping the previous track's shape
            // (portrait rectangle for a square cover and vice versa).
            val imageRatio = if (width > 0 && height > 0) width.toFloat() / height.toFloat()
                else ArtworkAspectDiag.lastMetadataRatio ?: ArtworkAspectDiag.lastRatio ?: return
            // During a crossfade the ImageView can still hold the previous track's
            // irregular drawable after MediaSession metadata already describes the next
            // normal cover. Trust the fresh metadata ratio so the next square cover is not
            // forced into the previous portrait/landscape card shape.
            val metadataRatio = ArtworkAspectDiag.lastRatio
            // The MediaSession metadata can already describe the PRELOADED NEXT track
            // while the ImageView still shows the current irregular cover. Trust the
            // actual drawable ratio; the next normal drawable will reset the card itself.
            val ratio = forcedRatio ?: imageRatio
            if (metadataRatio != null && kotlin.math.abs(metadataRatio - imageRatio) > 0.05f) {
                // Kept for diagnostics only: metadata is not authoritative here.
                FileLogger.log(
                    "player_artwork: metadata differs but drawable wins image=$imageRatio " +
                        "metadata=$metadataRatio source=${width}x$height",
                )
            }
            val (targetW, targetH) = fitRatioInSquare(side, ratio)
            val cardParams = card.layoutParams ?: return
            if (cardParams.width != targetW || cardParams.height != targetH) {
                originals.putIfAbsent(card, cardParams.width to cardParams.height)
                // Hide the incoming cover for the single relayout frame. Otherwise the new
                // normal square cover is painted inside the old irregular card first and
                // looks cropped/stretched even though the final card is correct.
                runCatching {
                    cardParams.javaClass.getField("dimensionRatio").apply { isAccessible = true }
                        .set(cardParams, "$targetW:$targetH")
                }
                cardParams.width = targetW
                cardParams.height = targetH
                card.layoutParams = cardParams
                syncedSizes.remove(card)
                MediaRuntime.log("player_artwork: aspect ${width}x$height card=${targetW}x$targetH")
            }
            // The host's player-artwork-resize call cancels its own AutoMix cover
            // animation. Only skip it while that animation is actually running;
            // track syncedSizes so delayed owner readiness or post-transition passes still sync once.
            val owner = owners[card]?.get()
            val targetSize = targetW to targetH
            if (shouldResizeHost(hostAutoMixActive, hostTransitionActive) &&
                owner != null &&
                resizeMethod != null &&
                resizeMethod.declaringClass.isInstance(owner) &&
                syncedSizes[card] != targetSize) {
                runCatching {
                    resizeMethod.invoke(owner, false, android.util.Size(targetW, targetH))
                    syncedSizes[card] = targetSize
                }
            }
            val imageParams = image.layoutParams ?: return
            // FIT_CENTER preserves the cover's aspect while the card is transitioning
            // from an irregular shape to a square. FIT_XY stretched/cropped the incoming
            // normal cover for one frame (B→C / B→A).
            if (image.scaleType != ImageView.ScaleType.FIT_CENTER ||
                imageParams.width != ViewGroup.LayoutParams.MATCH_PARENT ||
                imageParams.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                image.scaleType = ImageView.ScaleType.FIT_CENTER
                imageParams.width = ViewGroup.LayoutParams.MATCH_PARENT
                imageParams.height = ViewGroup.LayoutParams.MATCH_PARENT
                image.layoutParams = imageParams
            }
            // The square slot's own fill is what produces the colour band beside a portrait cover.
            if (container.background != null) runCatching { container.background = null }
        }

        fun applyAspect(root: View) {
            if (Looper.myLooper() != Looper.getMainLooper()) return
            hostRoot = WeakReference(root)
            if (hostAutoMixActive && hasTransitionText(root)) {
                // Do not resize the host card while its AutoMix cover animation is running.
                hostTransitionActive = true
                return
            }
            // 过渡文案已消失即过渡结束；立即复位，避免 250ms 监视器尚未复位时 resize 被跳过。
            hostTransitionActive = false
            // Always follow the actual ImageView drawable. Changing the card from
            // MediaSession metadata happens before the host starts its cover animation and
            // cancels that animation; it also races with the preloaded next track.
            applyAspectNow(root)
        }

        val hostTransitionMonitor = object : Runnable {
            override fun run() {
                val root = hostRoot?.get()
                if (hostAutoMixActive && root != null) {
                    if (hasTransitionText(root)) {
                        hostTransitionActive = true
                    } else if (hostTransitionActive) {
                        hostTransitionActive = false
                        // Host animation has finished; now it is safe to restore the
                        // correct irregular/square card for the incoming track.
                        applyAspectNow(root)
                    }
                } else {
                    hostTransitionActive = false
                }
                uiHandler.postDelayed(this, 250L)
            }
        }
        uiHandler.postDelayed(hostTransitionMonitor, 250L)
        scope.onClose { uiHandler.removeCallbacks(hostTransitionMonitor) }

        fun watchAspect(root: View) {
            watches[root]?.takeIf { it.root === root }?.let {
                it.attach()
                return
            }
            val watch = ArtworkAspectWatch(root, ::applyAspect)
            watches[root] = watch
            watch.attach()
        }

        fun prepare(root: View, pane: Any? = null) {
            if (Looper.myLooper() != Looper.getMainLooper()) return
            watchAspect(root)
            val card = card(root) ?: return
            if (pane != null && videoMode.declaringClass.isInstance(pane)) owners[card] = WeakReference(pane)
            val owner = owners[card]?.get()
            if (owner != null && (videoMode.getBoolean(owner) || (sizeAnimation.get(owner) as? Animator)?.isRunning == true)) {
                nativeSize(card); return
            }
            val params = card.layoutParams ?: return
            originals.putIfAbsent(card, params.width to params.height)
            if (decidePrepareLayout(params.width, params.height) == PrepareLayoutAction.EXPAND_TO_MATCH_PARENT) {
                // Preserve G0.P's absolute play/pause scale. Match the native artwork slot,
                // including its density, before shared elements are captured.
                params.width = ViewGroup.LayoutParams.MATCH_PARENT
                params.height = ViewGroup.LayoutParams.MATCH_PARENT
                card.layoutParams = params
                MediaRuntime.log("player_artwork: cover measurement follows native container; playback scale preserved")
            }
            applyAspect(root)
        }
        try {
            runCatching {
                val imageChanged = ImageView::class.java.getDeclaredMethod(
                    "setImageDrawable", Drawable::class.java,
                )
                MediaRuntime.observeMethod(imageChanged, object : PluginMethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val image = param.thisObject as? ImageView ?: return
                        val entry = runCatching { image.resources.getResourceEntryName(image.id) }.getOrNull()
                        if (entry != imageIdName) return
                        image.post { if (scope.isActive) applyAspect(image.rootView) }
                    }
                }, scope)
            }
            check(MediaRuntime.observeMethod(PluginProfiles.method("player-pane-view-created"), object : PluginMethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.throwable == null) (param.args.firstOrNull() as? View)?.let { prepare(it, param.thisObject) }
                }
            }, scope))
            check(MediaRuntime.observeMethod(PluginProfiles.method("player-controller-create-view"), object : PluginMethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.throwable == null) (param.result as? View)?.let { root ->
                        prepare(root)
                    }
                }
            }, scope))
            check(MediaRuntime.observeMethod(PluginProfiles.method("player-controller-resume"), object : PluginMethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.throwable == null && mainType.isInstance(param.thisObject))
                        (getView.invoke(param.thisObject) as? View)?.let { root ->
                            prepare(root)
                        }
                }
            }, scope))
            scope.onClose {
                watches.values.forEach { runCatching { it.close() } }
                watches.clear()
                originals.keys.toList().forEach(::nativeSize)
                originals.clear(); owners.clear(); syncedSizes.clear()
            }
            scope.activate()
            return TargetCapabilityInstall.Active("Native artwork slot measurement restored")
        } catch (error: Throwable) { scope.close(); throw error }
    }

    private class ArtworkAspectWatch(
        val root: View,
        private val apply: (View) -> Unit,
    ) : ViewTreeObserver.OnPreDrawListener {
        private var observer: ViewTreeObserver? = null
        private var attachListenerRegistered = false
        private val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = attach()
            override fun onViewDetachedFromWindow(v: View) {
                observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this@ArtworkAspectWatch)
                observer = null
            }
        }
        fun attach() {
            if (!attachListenerRegistered) {
                runCatching {
                    root.addOnAttachStateChangeListener(attachListener)
                    attachListenerRegistered = true
                }
            }
            if (!root.isAttachedToWindow) return
            val tree = root.viewTreeObserver ?: return
            if (tree === observer && tree.isAlive) return
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = tree
            tree.addOnPreDrawListener(this)
        }
        override fun onPreDraw(): Boolean { apply(root); return true }
        fun close() {
            if (attachListenerRegistered) {
                runCatching { root.removeOnAttachStateChangeListener(attachListener) }
                attachListenerRegistered = false
            }
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = null
        }
    }
}
