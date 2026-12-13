package dev.kifranei.ampp.media

import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.os.Handler
import android.animation.Animator
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import java.util.WeakHashMap
import java.lang.ref.WeakReference

/**
 * The native square container owns the big cover size; a transition-sized child does not.
 * The former hook on the artwork resize setter (player-artwork-resize, fragment.l.E1(boolean, Size)) was
 * removed: it collided with another registration on the same target. Only view lifecycle observers remain.
 */
internal class PlayerArtworkRecovery(private val build: TargetBuild) {
    companion object {
        /** Host AutoMix owns the cover animation; never resize/hide its ImageView. */
        @Volatile var hostAutoMixActive = false
    }

    fun install(): TargetCapabilityInstall {
        val profile = PluginProfiles.find(build.packageName, build.versionName, build.versionCode)
            ?: return TargetCapabilityInstall.Unsupported("No verified artwork layout")
        val names = profile.document.getJSONObject("playerRecovery")
        val getView = PluginProfiles.method("player-fragment-view")
        val mainType = PluginProfiles.method("player-controller-create-view").declaringClass
        val videoMode = PluginProfiles.field("player-artwork-video-mode")
        val sizeAnimation = PluginProfiles.field("player-artwork-size-animation")
        val originals = WeakHashMap<View, Pair<Int, Int>>()
        val owners = WeakHashMap<View, WeakReference<Any>>()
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
            if (params.width == ViewGroup.LayoutParams.MATCH_PARENT && params.height == ViewGroup.LayoutParams.MATCH_PARENT) {
                params.width = original.first; params.height = original.second; view.layoutParams = params
            }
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
                root.resources.getIdentifier(names.getString("imageId"), "id", build.packageName),
            ) ?: return
            val drawable = image.drawable ?: return
            val bitmap = (drawable as? BitmapDrawable)?.bitmap
            val width = bitmap?.width ?: drawable.intrinsicWidth
            val height = bitmap?.height ?: drawable.intrinsicHeight
            if (width <= 0 || height <= 0) return
            val side = minOf(container.width, container.height)
            if (side <= 0) return
            val imageRatio = width.toFloat() / height.toFloat()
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
            val targetW: Int
            val targetH: Int
            if (ratio >= 1f) { targetW = side; targetH = (side / ratio).toInt().coerceAtLeast(1) }
            else { targetH = side; targetW = (side * ratio).toInt().coerceAtLeast(1) }
            val cardParams = card.layoutParams ?: return
            if (cardParams.width != targetW || cardParams.height != targetH) {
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
                runCatching {
                    val owner = owners[card]?.get()
                    val resize = PluginProfiles.method("player-artwork-resize")
                    // The host's player-artwork-resize call cancels its own AutoMix cover
                    // animation. Only resize the card params while host AutoMix is off.
                    if (!hostAutoMixActive && owner != null && resize.declaringClass.isInstance(owner)) {
                        resize.invoke(owner, false, android.util.Size(targetW, targetH))
                    }
                }
                MediaRuntime.log("player_artwork: aspect ${width}x$height card=${targetW}x$targetH")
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
            if (watches[root]?.root === root) return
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
            if (params.width != ViewGroup.LayoutParams.WRAP_CONTENT || params.height != ViewGroup.LayoutParams.WRAP_CONTENT) return
            originals.putIfAbsent(card, params.width to params.height)
            // Preserve G0.P's absolute play/pause scale. Match the native artwork slot,
            // including its density, before shared elements are captured.
            params.width = ViewGroup.LayoutParams.MATCH_PARENT
            params.height = ViewGroup.LayoutParams.MATCH_PARENT
            card.layoutParams = params
            watchAspect(root)
            applyAspect(root)
            MediaRuntime.log("player_artwork: cover measurement follows native container; playback scale preserved")
        }
        try {
            runCatching {
                val imageChanged = ImageView::class.java.getDeclaredMethod(
                    "setImageDrawable", android.graphics.drawable.Drawable::class.java,
                )
                MediaRuntime.observeMethod(imageChanged, object : PluginMethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val image = param.thisObject as? ImageView ?: return
                        val entry = runCatching { image.resources.getResourceEntryName(image.id) }.getOrNull()
                        if (entry != "artwork_image") return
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
                originals.clear(); owners.clear()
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
        private val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = attach()
            override fun onViewDetachedFromWindow(v: View) = Unit
        }
        fun attach() {
            if (!root.isAttachedToWindow) {
                runCatching { root.addOnAttachStateChangeListener(attachListener) }
                return
            }
            val tree = root.viewTreeObserver ?: return
            if (tree === observer) return
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = tree
            tree.addOnPreDrawListener(this)
        }
        override fun onPreDraw(): Boolean { apply(root); return true }
        fun close() {
            runCatching { root.removeOnAttachStateChangeListener(attachListener) }
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = null
        }
    }
}
