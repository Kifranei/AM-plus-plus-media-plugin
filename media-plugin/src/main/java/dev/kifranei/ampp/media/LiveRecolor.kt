package dev.kifranei.ampp.media

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.CompoundButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import java.lang.ref.WeakReference

/**
 * Re-tints views that were inflated before the theme colour changed (resource hooks only affect future reads).
 * Runs on the main thread, strictly skipping Player and Lyrics subtrees in [MonetMode.APP] so song artwork
 * and lyrics rendering remain untouched.
 */
internal class LiveRecolor(
    private val application: Application,
    private val mode: MonetMode,
    private val state: MonetState,
    private val book: ColorRoleBook,
    private val playerRootId: Int,
) : Application.ActivityLifecycleCallbacks, AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private var resumed = WeakReference<Activity>(null)
    private var walkedActivity = WeakReference<Activity>(null)
    private var animator: ValueAnimator? = null
    private var activeTargets: List<Target> = emptyList()
    private var generation = 0
    private var listener: AutoCloseable? = null
    private var closed = false
    private var walkedSeed: Int? = null
    private var walkedNight: Boolean? = null
    // Main-thread work: any failure here would crash Apple Music, so it is contained and live recolour stops.
    private val guard = FailOpen("live recolour") { close() }

    fun start() {
        application.registerActivityLifecycleCallbacks(this)
        listener = state.addListener { main.post { guard.run(Unit) { schedule(SETTLE_MS, animate = true) } } }
        // Plugin onStart() often runs after MainActivity has already inflated and called onResume().
        // Discover the active Activity immediately so the persisted last-song seed (or Custom/System
        // colour) applies on cold start without waiting for a dark/light toggle or Activity recreate.
        main.post {
            guard.run(Unit) {
                if (closed) return@run
                val current = resumed.get() ?: findCurrentActivity()?.also { resumed = WeakReference(it) }
                if (current != null) {
                    recolor(current, animate = false)
                    // Follow-up passes catch asynchronously inflated tabs/fragments after cold start.
                    postColdStartFollowUp(350L)
                    postColdStartFollowUp(1100L)
                }
            }
        }
    }

    private fun postColdStartFollowUp(delayMs: Long) {
        main.postDelayed({
            guard.run(Unit) {
                if (closed) return@run
                val activity = resolveActiveActivity() ?: return@run
                recolor(activity, animate = false)
            }
        }, delayMs)
    }

    private fun schedule(delayMs: Long = SETTLE_MS, animate: Boolean = true) {
        if (closed) return
        val mine = ++generation
        if (delayMs <= 0L) {
            main.post { guard.run(Unit) { if (!closed && mine == generation) resolveActiveActivity()?.let { recolor(it, animate) } } }
        } else {
            main.postDelayed({
                guard.run(Unit) { if (!closed && mine == generation) resolveActiveActivity()?.let { recolor(it, animate) } }
            }, delayMs)
        }
    }

    private fun resolveActiveActivity(): Activity? {
        val current = resumed.get()
        if (current != null && !current.isFinishing && !current.isDestroyed) return current
        return findCurrentActivity()?.also { resumed = WeakReference(it) }
    }

    private fun findCurrentActivity(): Activity? {
        val fromThread = runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val current = atClass.getMethod("currentActivityThread").invoke(null) ?: return@runCatching null
            val field = atClass.getDeclaredField("mActivities").apply { isAccessible = true }
            val activities = field.get(current) as? Map<*, *> ?: return@runCatching null
            var fallback: Activity? = null
            for (record in activities.values) {
                if (record == null) continue
                val recClass = record.javaClass
                val activity = recClass.getDeclaredField("activity").apply { isAccessible = true }.get(record) as? Activity ?: continue
                if (activity.isFinishing || activity.isDestroyed) continue
                val paused = runCatching {
                    recClass.getDeclaredField("paused").apply { isAccessible = true }.getBoolean(record)
                }.getOrDefault(false)
                if (!paused) return@runCatching activity
                if (fallback == null) fallback = activity
            }
            fallback
        }.getOrNull()
        if (fromThread != null) return fromThread

        return runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val wmg = wmgClass.getMethod("getInstance").invoke(null) ?: return@runCatching null
            val viewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            val views = viewsField.get(wmg) as? List<*> ?: return@runCatching null
            for (i in views.indices.reversed()) {
                val v = views[i] as? View ?: continue
                val act = unwrapActivity(v.context)
                if (act != null && !act.isFinishing && !act.isDestroyed) return@runCatching act
            }
            null
        }.getOrNull()
    }

    /** Re-tints a newly shown Dialog / BottomSheetDialog window (outside Activity.window). */
    fun recolorDialog(dialog: Dialog) {
        if (closed || !mode.affectsSurfaces) return
        if (!mode.affectsPlayer && isExcludedClassName(dialog.javaClass.name)) return
        val ref = WeakReference(dialog)
        fun pass() {
            guard.run(Unit) {
                if (closed) return@run
                val d = ref.get() ?: return@run
                if (!d.isShowing) return@run
                val root = d.window?.peekDecorView() ?: return@run
                val night = (d.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                val scheme = state.scheme(night) ?: return@run
                recolorStandaloneRoot(root, scheme)
            }
        }
        main.post { pass() }
        main.postDelayed({ pass() }, 120L)
    }

    private fun recolorStandaloneRoot(root: View, scheme: MonetScheme) {
        val targets = ArrayList<Target>()
        val stack = ArrayDeque<View>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited++ < MAX_VIEWS && targets.size < MAX_TARGETS) {
            val view = stack.removeLast()
            val inPlayer = isExcludedView(view)
            if (inPlayer && !mode.affectsPlayer) continue
            val navigation = collectNavigation(view, scheme, into = targets)
            if (!navigation) {
                collect(
                    view = view,
                    scheme = scheme,
                    includeAccent = mode.affectsApp && !inPlayer,
                    includeSurface = mode.affectsSurfaces && !inPlayer,
                    includePlayer = mode.affectsPlayer && inPlayer,
                    into = targets,
                )
            }
            if (view is ViewGroup && !navigation) {
                for (i in 0 until view.childCount) stack.addLast(view.getChildAt(i))
            }
        }
        if (targets.isEmpty()) return
        targets.forEach { it.remember(book) }
        targets.forEach { if (it.view.isAttachedToWindow) it.apply(1f) }
        root.invalidate()
    }

    private fun findExtraWindowRoots(activityRoot: View): List<View> = runCatching {
        val wmgClass = Class.forName("android.view.WindowManagerGlobal")
        val wmg = wmgClass.getMethod("getInstance").invoke(null) ?: return@runCatching emptyList()
        val viewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
        val views = viewsField.get(wmg) as? List<*> ?: return@runCatching emptyList()
        val out = ArrayList<View>()
        for (item in views) {
            val v = item as? View ?: continue
            if (v === activityRoot || !v.isAttachedToWindow) continue
            if (!mode.affectsPlayer && isExcludedClassName(v.javaClass.name)) continue
            out += v
        }
        out
    }.getOrDefault(emptyList())

    private fun unwrapActivity(context: Context?): Activity? {
        var c = context
        var depth = 0
        while (c is ContextWrapper && depth++ < 16) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return c as? Activity
    }

    private open class Target(
        val view: View,
        val from: Int,
        val to: Int,
        val explicitRole: ColorRole? = null,
        val set: (Int) -> Unit,
    ) {
        open fun apply(t: Float) = set(MonetCoverPalette.lerp(from, to, t))
        open fun remember(book: ColorRoleBook) {
            val role = explicitRole ?: book.roleOf(from)
            if (role != null) book.rememberApplied(to, role)
        }
    }

    /** A selector (e.g. the native non-glass bottom navigation, issue #1): every state colour animates. */
    private class StatefulTarget(
        view: View,
        val parts: StatefulColors.Parts,
        val colors: IntArray,
        val explicitRoles: Array<ColorRole?>? = null,
        val setList: (ColorStateList) -> Unit,
    ) : Target(view, 0, 0, null, {}) {
        override fun apply(t: Float) = setList(StatefulColors.lerp(parts, colors, t))
        override fun remember(book: ColorRoleBook) {
            parts.colors.forEachIndexed { i, from ->
                val role = explicitRoles?.getOrNull(i) ?: book.roleOf(from)
                if (role != null) book.rememberApplied(colors[i], role)
            }
        }
    }

    /** Multi-stop GradientDrawable (e.g. top header/toolbar ambient glow or blur fade scrim). */
    private class GradientColorsTarget(
        view: View,
        val fromColors: IntArray,
        val toColors: IntArray,
        val roles: Array<ColorRole?>,
        val setColors: (IntArray) -> Unit,
    ) : Target(view, 0, 0, null, {}) {
        override fun apply(t: Float) {
            val out = IntArray(fromColors.size) { i -> MonetCoverPalette.lerp(fromColors[i], toColors[i], t) }
            setColors(out)
        }
        override fun remember(book: ColorRoleBook) {
            toColors.forEachIndexed { i, to ->
                roles.getOrNull(i)?.let { book.rememberApplied(to, it) }
            }
        }
    }

    private fun finishRunningAnimation() {
        val running = animator
        if (running != null) {
            animator = null
            running.cancel()
        }
        if (activeTargets.isNotEmpty()) {
            val pending = activeTargets
            activeTargets = emptyList()
            // Snap views to their remembered end colours before collecting the next transition so
            // rapid track skips never leave a view at an unrecognised mid-lerp ARGB value.
            pending.forEach { if (it.view.isAttachedToWindow) it.apply(1f) }
        }
    }

    private fun recolor(activity: Activity, animate: Boolean = true) {
        if (mode.affectsApp && !mode.affectsPlayer && isExcludedClassName(activity.javaClass.name)) return
        val root = activity.window?.peekDecorView() ?: return
        val night = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val scheme = state.scheme(night) ?: return
        finishRunningAnimation()
        walkedActivity = WeakReference(activity)
        walkedSeed = scheme.seed
        walkedNight = night
        if (mode.affectsSurfaces) {
            activity.window?.let { win ->
                val existingBg = win.decorView.background
                if (existingBg is ColorDrawable) {
                    (existingBg.mutate() as? ColorDrawable)?.color = scheme.background
                    win.decorView.invalidate()
                } else {
                    win.setBackgroundDrawable(ColorDrawable(scheme.background))
                }
                @Suppress("DEPRECATION")
                val sb = win.statusBarColor
                if ((sb ushr 24) > 0 || isAppleMusicRed(sb)) {
                    @Suppress("DEPRECATION")
                    win.statusBarColor = MonetCoverPalette.withAlpha(scheme.background, sb ushr 24)
                }
                @Suppress("DEPRECATION")
                val nb = win.navigationBarColor
                if ((nb ushr 24) > 0 || isAppleMusicRed(nb)) {
                    @Suppress("DEPRECATION")
                    win.navigationBarColor = MonetCoverPalette.withAlpha(scheme.background, nb ushr 24)
                }
            }
        }
        val targets = ArrayList<Target>()
        val blurTargets = LinkedHashSet<View>()
        val blurViews = LinkedHashSet<View>()
        val playerRoot: View? = if (playerRootId != 0) root.findViewById(playerRootId) else null
        val stack = ArrayDeque<View>()
        stack.addLast(root)
        if (mode.affectsSurfaces) {
            for (extra in findExtraWindowRoots(root)) {
                stack.addLast(extra)
            }
        }
        var visited = 0
        while (stack.isNotEmpty() && visited++ < MAX_VIEWS && targets.size < MAX_TARGETS) {
            val view = stack.removeLast()
            val inPlayer = (playerRoot != null && (view === playerRoot || view.isDescendantOf(playerRoot))) ||
                isExcludedView(view)
            // In Full-App Monet mode, never enter or recolor Player / Lyrics subtrees.
            if (inPlayer && !mode.affectsPlayer) continue
            if (mode.affectsSurfaces && !inPlayer) {
                if (isBlurTarget(view)) blurTargets += view
                if (isBlurView(view)) {
                    blurViews += view
                    collectBlurView(view, scheme, targets, blurTargets)
                }
            }
            val navigation = collectNavigation(view, scheme, into = targets)
            if (!navigation) {
                collect(
                    view = view,
                    scheme = scheme,
                    includeAccent = mode.affectsApp && !inPlayer,
                    includeSurface = mode.affectsSurfaces && !inPlayer,
                    includePlayer = mode.affectsPlayer && inPlayer,
                    into = targets,
                )
            }
            if (view is ViewGroup && !navigation) {
                for (i in 0 until view.childCount) stack.addLast(view.getChildAt(i))
            }
        }
        fun invalidateBlurs(postFollowUp: Boolean) {
            blurTargets.forEach { if (it.isAttachedToWindow) it.invalidate() }
            blurViews.forEach { if (it.isAttachedToWindow) it.invalidate() }
            if (postFollowUp && (blurTargets.isNotEmpty() || blurViews.isNotEmpty())) {
                root.postOnAnimation {
                    guard.run(Unit) {
                        blurTargets.forEach { if (it.isAttachedToWindow) it.invalidate() }
                        blurViews.forEach { if (it.isAttachedToWindow) it.invalidate() }
                    }
                }
            }
        }
        if (targets.isEmpty()) {
            root.invalidate()
            invalidateBlurs(postFollowUp = true)
            return
        }
        val toApply = targets.toList()
        // Remember the final colours first so a following cover/theme change can find them again.
        toApply.forEach { it.remember(book) }
        if (!animate) {
            toApply.forEach { if (it.view.isAttachedToWindow) it.apply(1f) }
            root.invalidate()
            invalidateBlurs(postFollowUp = true)
            return
        }
        activeTargets = toApply
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DURATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                guard.run(Unit) {
                    val t = a.animatedValue as Float
                    toApply.forEach { if (it.view.isAttachedToWindow) it.apply(t) }
                    invalidateBlurs(postFollowUp = false)
                    if (t >= 1f) {
                        activeTargets = emptyList()
                        root.invalidate()
                        invalidateBlurs(postFollowUp = true)
                    }
                }
            }
            start()
        }
    }

    private fun View.isDescendantOf(ancestor: View): Boolean {
        var parent: Any? = this
        var depth = 0
        while (parent is View && depth++ < 64) {
            if (parent === ancestor) return true
            parent = parent.parent
        }
        return false
    }

    private fun isExcludedView(view: View): Boolean {
        if (isExcludedClassName(view.javaClass.name)) return true
        val id = view.id
        if (id != View.NO_ID && (id ushr 24) != 0x01) {
            val entry = runCatching { view.resources.getResourceEntryName(id) }.getOrNull()
            if (entry != null && isMonetExcludedEntryName(entry)) return true
        }
        return false
    }

    private fun isExcludedClassName(name: String): Boolean = isMonetExcludedClassName(name)

    private fun collect(view: View, scheme: MonetScheme, includeAccent: Boolean, includeSurface: Boolean, includePlayer: Boolean, into: MutableList<Target>) {
        fun add(current: Int?, includeSurface: Boolean, set: (Int) -> Unit) {
            val from = current ?: return
            val to = book.replacement(from, scheme, includePlayer, includeAccent, includeSurface)
            if (to != null) {
                into += Target(view, from, to, null, set)
            } else if (includeAccent && isAppleMusicRed(from)) {
                val mapped = MonetCoverPalette.withAlpha(scheme.accent, from ushr 24)
                into += Target(view, from, mapped, ColorRole.Accent(AccentRole.ACCENT), set)
            }
        }
        fun tint(list: ColorStateList?, includeSurface: Boolean, set: (ColorStateList) -> Unit) {
            if (list == null) return
            if (list.isStateful) { stateful(view, list, scheme, includePlayer, includeAccent, includeSurface, into, set); return }
            add(list.defaultColor, includeSurface) { set(ColorStateList.valueOf(it)) }
        }
        // Text and foreground icons only take Accent/Player roles, never SurfaceRole.
        if (view is TextView) {
            if (view.textColors.isStateful) tint(view.textColors, includeSurface = false) { view.setTextColor(it) }
            else add(view.currentTextColor, includeSurface = false) { view.setTextColor(it) }
        }
        if (view is ImageView) {
            tint(view.imageTintList, includeSurface = false) { view.imageTintList = it }
            // Recolor GradientDrawable image layers (e.g. top ambient header glow/blur fade) without touching artwork bitmaps.
            val img = view.drawable
            if (img is GradientDrawable) {
                collectDrawable(view, img, scheme, includeAccent, includeSurface, includePlayer, into, depth = 0)
            }
        }
        if (view is CompoundButton) {
            tint(view.buttonTintList, includeSurface = false) { view.buttonTintList = it }
            if (includeAccent) collectSwitch(view, scheme, into)
        }
        tint(view.backgroundTintList, includeSurface = includeSurface) { view.backgroundTintList = it }
        if (view is ProgressBar) {
            tint(view.progressTintList, includeSurface = false) { view.progressTintList = it }
        }
        if (view is SeekBar) tint(view.thumbTintList, includeSurface = false) { view.thumbTintList = it }
        if (includeSurface) {
            collectCardView(view, scheme, into)
            collectCollapsingToolbar(view, scheme, includePlayer, into)
        }
        view.background?.let { bg ->
            collectDrawable(view, bg, scheme, includeAccent, includeSurface, includePlayer, into, depth = 0)
        }
        if (Build.VERSION.SDK_INT >= 23) {
            view.foreground?.let { fg ->
                collectDrawable(view, fg, scheme, includeAccent, includeSurface, includePlayer, into, depth = 0)
            }
        }
    }

    private fun isBlurView(view: View): Boolean =
        hasSuperclassNamed(view.javaClass, "eightbitlab.com.blurview.BlurView")

    private fun isBlurTarget(view: View): Boolean =
        hasSuperclassNamed(view.javaClass, "eightbitlab.com.blurview.BlurTarget")

    /**
     * Updates `eightbitlab.com.blurview.BlurView` (used by `top_nav_blur`, `bottom_nav_blur`, etc.)
     * and its `RenderNodeBlurController`:
     *  - updates `frameClearDrawable` (the controller's `Drawable` field, which otherwise stays stuck
     *    on the pre-Monet black window background on cold start or the previous song's drawable),
     *  - updates non-zero neutral `overlayColor` (`int` field on BlurView and its controller) while
     *    preserving its original alpha,
     *  - records the linked `BlurTarget` so its `RenderNode` re-records synchronously with the new
     *    Monet background and eliminates top-bar blur lag.
     */
    private fun collectBlurView(
        view: View,
        scheme: MonetScheme,
        into: MutableList<Target>,
        blurTargets: MutableSet<View>,
    ) {
        runCatching {
            var c: Class<*>? = view.javaClass
            while (c != null && c != View::class.java) {
                for (field in c.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(field.modifiers)) continue
                    field.isAccessible = true
                    when {
                        field.type == Int::class.javaPrimitiveType -> {
                            val current = field.getInt(view)
                            collectBlurOverlayInt(view, view, field, current, scheme, into)
                        }
                        !field.type.isPrimitive && !View::class.java.isAssignableFrom(field.type) -> {
                            val controller = field.get(view) ?: continue
                            collectBlurController(view, controller, scheme, into, blurTargets)
                        }
                    }
                }
                c = c.superclass
            }
        }
    }

    private fun collectBlurController(
        blurView: View,
        controller: Any,
        scheme: MonetScheme,
        into: MutableList<Target>,
        blurTargets: MutableSet<View>,
    ) {
        val cls = controller.javaClass
        val fields = cls.declaredFields
        val hasBlurTargetOrDrawable = fields.any { f ->
            !java.lang.reflect.Modifier.isStatic(f.modifiers) && (
                Drawable::class.java.isAssignableFrom(f.type) ||
                    f.type.name == "eightbitlab.com.blurview.BlurTarget"
                )
        }
        if (!hasBlurTargetOrDrawable) return

        for (field in fields) {
            if (java.lang.reflect.Modifier.isStatic(field.modifiers)) continue
            field.isAccessible = true
            when {
                field.type.name == "eightbitlab.com.blurview.BlurTarget" -> {
                    (field.get(controller) as? View)?.let { blurTargets += it }
                }
                Drawable::class.java.isAssignableFrom(field.type) -> {
                    val existing = field.get(controller) as? Drawable
                    val fromColor = when (existing) {
                        is ColorDrawable -> existing.color
                        else -> if (scheme.night) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
                    }
                    if (existing !is ColorDrawable || fromColor != scheme.background) {
                        val backing = (existing?.mutate() as? ColorDrawable) ?: ColorDrawable(fromColor).also {
                            runCatching { field.set(controller, it) }
                        }
                        into += Target(blurView, fromColor, scheme.background, ColorRole.Surface(SurfaceRole.BACKGROUND)) { color ->
                            backing.color = color
                            runCatching {
                                if (field.get(controller) !== backing) field.set(controller, backing)
                            }
                            blurView.invalidate()
                        }
                    }
                }
                field.type == Int::class.javaPrimitiveType -> {
                    val current = field.getInt(controller)
                    collectBlurOverlayInt(blurView, controller, field, current, scheme, into)
                }
            }
        }
    }

    private fun collectBlurOverlayInt(
        view: View,
        owner: Any,
        field: java.lang.reflect.Field,
        current: Int,
        scheme: MonetScheme,
        into: MutableList<Target>,
    ) {
        if (current == 0) return
        val alpha = (current ushr 24) and 0xFF
        if (alpha == 0) return
        val mapped = book.replacement(
            argb = current,
            scheme = scheme,
            includePlayer = false,
            includeAccent = true,
            includeSurface = true,
            ignoreAlphaForApplied = true,
        )
        val (targetColor, role) = when {
            mapped != null -> mapped to (book.roleOfIgnoringAlpha(current) ?: ColorRole.Surface(SurfaceRole.BACKGROUND))
            isAppleMusicRed(current) -> MonetCoverPalette.withAlpha(scheme.accent, alpha) to ColorRole.Accent(AccentRole.ACCENT)
            isNeutralScrimStop(current, scheme.night) -> MonetCoverPalette.withAlpha(scheme.background, alpha) to ColorRole.Surface(SurfaceRole.BACKGROUND)
            else -> return
        }
        if (targetColor == current) return
        into += Target(view, current, targetColor, role) { color ->
            runCatching { field.setInt(owner, color) }
            view.invalidate()
        }
    }

    private fun collectCollapsingToolbar(
        view: View,
        scheme: MonetScheme,
        includePlayer: Boolean,
        into: MutableList<Target>,
    ) {
        if (!hasSuperclassNamed(view.javaClass, "com.google.android.material.appbar.CollapsingToolbarLayout")) return
        runCatching {
            val contentScrim = view.javaClass.getMethod("getContentScrim").invoke(view) as? Drawable
            if (contentScrim != null) {
                collectDrawable(view, contentScrim, scheme, includeAccent = true, includeSurface = true, includePlayer = includePlayer, into = into, depth = 0)
            }
            val statusScrim = view.javaClass.getMethod("getStatusBarScrim").invoke(view) as? Drawable
            if (statusScrim != null) {
                collectDrawable(view, statusScrim, scheme, includeAccent = true, includeSurface = true, includePlayer = includePlayer, into = into, depth = 0)
            }
        }
    }

    private fun collectDrawable(
        view: View,
        drawable: Drawable,
        scheme: MonetScheme,
        includeAccent: Boolean,
        includeSurface: Boolean,
        includePlayer: Boolean,
        into: MutableList<Target>,
        depth: Int,
    ) {
        if (depth > 4) return
        when (drawable) {
            is ColorDrawable -> {
                val from = drawable.color
                val mapped = book.replacement(from, scheme, includePlayer, includeAccent, includeSurface = includeSurface)
                if (mapped != null) {
                    into += Target(view, from, mapped) {
                        (drawable.mutate() as? ColorDrawable)?.color = it
                        view.invalidate()
                    }
                } else if (includeAccent) {
                    when {
                        isAppleMusicRed(from) -> {
                            val to = MonetCoverPalette.withAlpha(scheme.accent, from ushr 24)
                            into += Target(view, from, to, ColorRole.Accent(AccentRole.ACCENT)) {
                                (drawable.mutate() as? ColorDrawable)?.color = it
                                view.invalidate()
                            }
                        }
                        includeSurface && view is ViewGroup && isNeutralPageBackground(from, scheme.night) -> {
                            into += Target(view, from, scheme.background, ColorRole.Surface(SurfaceRole.BACKGROUND)) {
                                (drawable.mutate() as? ColorDrawable)?.color = it
                                view.invalidate()
                            }
                        }
                        includeSurface && isHeaderOrScrimView(view) && isNeutralScrimStop(from, scheme.night) -> {
                            val to = MonetCoverPalette.withAlpha(scheme.background, from ushr 24)
                            into += Target(view, from, to, ColorRole.Surface(SurfaceRole.BACKGROUND)) {
                                (drawable.mutate() as? ColorDrawable)?.color = it
                                view.invalidate()
                            }
                        }
                        includeSurface && view is ViewGroup && isNeutralSurface(from, scheme.night) -> {
                            into += Target(view, from, scheme.surface, ColorRole.Surface(SurfaceRole.SURFACE)) {
                                (drawable.mutate() as? ColorDrawable)?.color = it
                                view.invalidate()
                            }
                        }
                        includeSurface && isDividerView(view) && isNeutralDivider(from, scheme.night) -> {
                            val to = MonetCoverPalette.withAlpha(scheme.surfaceVariant, from ushr 24)
                            into += Target(view, from, to, ColorRole.Surface(SurfaceRole.SURFACE_VARIANT)) {
                                (drawable.mutate() as? ColorDrawable)?.color = it
                                view.invalidate()
                            }
                        }
                    }
                }
            }
            is GradientDrawable -> {
                val csl = drawable.color
                if (csl != null) {
                    if (csl.isStateful) {
                        stateful(view, csl, scheme, includePlayer, includeAccent, includeSurface = includeSurface, into) {
                            (drawable.mutate() as? GradientDrawable)?.color = it
                            view.invalidate()
                        }
                    } else {
                        val from = csl.defaultColor
                        val mapped = book.replacement(from, scheme, includePlayer, includeAccent, includeSurface = includeSurface)
                        if (mapped != null) {
                            into += Target(view, from, mapped) {
                                (drawable.mutate() as? GradientDrawable)?.color = ColorStateList.valueOf(it)
                                view.invalidate()
                            }
                        } else if (includeAccent) {
                            when {
                                isAppleMusicRed(from) -> {
                                    val to = MonetCoverPalette.withAlpha(scheme.accent, from ushr 24)
                                    into += Target(view, from, to, ColorRole.Accent(AccentRole.ACCENT)) {
                                        (drawable.mutate() as? GradientDrawable)?.color = ColorStateList.valueOf(it)
                                        view.invalidate()
                                    }
                                }
                                includeSurface && isHeaderOrScrimView(view) && isNeutralScrimStop(from, scheme.night) -> {
                                    val to = MonetCoverPalette.withAlpha(scheme.background, from ushr 24)
                                    into += Target(view, from, to, ColorRole.Surface(SurfaceRole.BACKGROUND)) {
                                        (drawable.mutate() as? GradientDrawable)?.color = ColorStateList.valueOf(it)
                                        view.invalidate()
                                    }
                                }
                                includeSurface && isNeutralSurface(from, scheme.night) -> {
                                    val role = if (view is ViewGroup) SurfaceRole.SURFACE else SurfaceRole.SURFACE_VARIANT
                                    val targetRgb = if (role == SurfaceRole.SURFACE) scheme.surface else scheme.surfaceVariant
                                    val to = MonetCoverPalette.withAlpha(targetRgb, from ushr 24)
                                    into += Target(view, from, to, ColorRole.Surface(role)) {
                                        (drawable.mutate() as? GradientDrawable)?.color = ColorStateList.valueOf(it)
                                        view.invalidate()
                                    }
                                }
                            }
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= 24) {
                    val stops = drawable.colors
                    if (stops != null && stops.size >= 2) {
                        val isScrim = isHeaderOrScrimView(view)
                        var changed = false
                        val toStops = IntArray(stops.size)
                        val roles = arrayOfNulls<ColorRole>(stops.size)
                        for (i in stops.indices) {
                            val c = stops[i]
                            val replaced = book.replacement(
                                argb = c,
                                scheme = scheme,
                                includePlayer = includePlayer,
                                includeAccent = includeAccent,
                                includeSurface = includeSurface,
                                ignoreAlphaForApplied = true,
                            )
                            if (replaced != null) {
                                toStops[i] = replaced
                                roles[i] = book.roleOfIgnoringAlpha(c)
                                changed = true
                            } else if (includeAccent && isAppleMusicRed(c)) {
                                toStops[i] = MonetCoverPalette.withAlpha(scheme.accentGradientStart, c ushr 24)
                                roles[i] = ColorRole.Accent(AccentRole.GRADIENT_START)
                                changed = true
                            } else if (includeSurface && isScrim && isNeutralScrimStop(c, scheme.night, allowTransparent = true)) {
                                toStops[i] = MonetCoverPalette.withAlpha(scheme.background, c ushr 24)
                                roles[i] = ColorRole.Surface(SurfaceRole.BACKGROUND)
                                changed = true
                            } else {
                                toStops[i] = c
                            }
                        }
                        if (changed) {
                            val fromCopy = stops.copyOf()
                            into += GradientColorsTarget(view, fromCopy, toStops, roles) {
                                (drawable.mutate() as? GradientDrawable)?.colors = it
                                view.invalidate()
                            }
                        }
                    }
                }
            }
            is LayerDrawable -> {
                for (i in 0 until drawable.numberOfLayers) {
                    drawable.getDrawable(i)?.let { child ->
                        collectDrawable(view, child, scheme, includeAccent, includeSurface, includePlayer, into, depth + 1)
                    }
                }
            }
            is DrawableWrapper -> {
                drawable.drawable?.let { child ->
                    collectDrawable(view, child, scheme, includeAccent, includeSurface, includePlayer, into, depth + 1)
                }
            }
            is StateListDrawable -> {
                drawable.current?.takeIf { it !== drawable }?.let { child ->
                    collectDrawable(view, child, scheme, includeAccent, includeSurface, includePlayer, into, depth + 1)
                }
            }
            else -> {
                if (includeSurface && drawable.javaClass.name.endsWith("MaterialShapeDrawable")) {
                    collectMaterialShapeDrawable(view, drawable, scheme, into)
                }
            }
        }
    }

    private fun collectMaterialShapeDrawable(
        view: View,
        drawable: Drawable,
        scheme: MonetScheme,
        into: MutableList<Target>,
    ) {
        runCatching {
            val getFill = drawable.javaClass.getMethod("getFillColor")
            val setFill = drawable.javaClass.getMethod("setFillColor", ColorStateList::class.java)
            val csl = getFill.invoke(drawable) as? ColorStateList ?: return
            if (csl.isStateful) return
            val from = csl.defaultColor
            val mapped = book.replacement(from, scheme, false, true, includeSurface = true)
            if (mapped != null) {
                into += Target(view, from, mapped) {
                    setFill.invoke(drawable, ColorStateList.valueOf(it))
                    view.invalidate()
                }
            } else if (isHeaderOrScrimView(view) && isNeutralScrimStop(from, scheme.night)) {
                val to = MonetCoverPalette.withAlpha(scheme.background, from ushr 24)
                into += Target(view, from, to, ColorRole.Surface(SurfaceRole.BACKGROUND)) {
                    setFill.invoke(drawable, ColorStateList.valueOf(it))
                    view.invalidate()
                }
            } else if (isNeutralSurface(from, scheme.night)) {
                val to = MonetCoverPalette.withAlpha(scheme.surface, from ushr 24)
                into += Target(view, from, to, ColorRole.Surface(SurfaceRole.SURFACE)) {
                    setFill.invoke(drawable, ColorStateList.valueOf(it))
                    view.invalidate()
                }
            }
        }
    }

    private fun collectCardView(view: View, scheme: MonetScheme, into: MutableList<Target>) {
        if (!hasSuperclassNamed(view.javaClass, "androidx.cardview.widget.CardView")) return
        runCatching {
            val getBg = view.javaClass.getMethod("getCardBackgroundColor")
            val setBg = view.javaClass.getMethod("setCardBackgroundColor", ColorStateList::class.java)
            val csl = getBg.invoke(view) as? ColorStateList ?: return
            val from = csl.defaultColor
            val mapped = book.replacement(from, scheme, false, true, includeSurface = true)
            if (mapped != null) {
                into += Target(view, from, mapped) { setBg.invoke(view, ColorStateList.valueOf(it)) }
            } else if (isNeutralSurface(from, scheme.night)) {
                val to = MonetCoverPalette.withAlpha(scheme.surface, from ushr 24)
                into += Target(view, from, to, ColorRole.Surface(SurfaceRole.SURFACE)) {
                    setBg.invoke(view, ColorStateList.valueOf(it))
                }
            }
        }
    }

    private fun collectSwitch(view: CompoundButton, scheme: MonetScheme, into: MutableList<Target>) {
        val isSwitch = view is Switch || hasSuperclassNamed(view.javaClass, "androidx.appcompat.widget.SwitchCompat")
        if (!isSwitch) return
        val checkedTrack = scheme.accent
        val uncheckedTrack = scheme.surfaceVariant
        runCatching {
            val setTrack: (ColorStateList) -> Unit = if (view is Switch) {
                { list -> view.trackTintList = list }
            } else {
                val m = view.javaClass.getMethod("setTrackTintList", ColorStateList::class.java)
                val fn: (ColorStateList) -> Unit = { list -> m.invoke(view, list) }
                fn
            }
            val current = if (view is Switch) view.trackTintList else {
                view.javaClass.getMethod("getTrackTintList").invoke(view) as? ColorStateList
            }
            val currentUnchecked = current?.getColorForState(intArrayOf(), uncheckedTrack) ?: uncheckedTrack
            val currentChecked = current?.getColorForState(intArrayOf(android.R.attr.state_checked), checkedTrack) ?: checkedTrack
            if (current == null || currentChecked != checkedTrack || currentUnchecked != uncheckedTrack) {
                val parts = StatefulColors.Parts(
                    states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    colors = intArrayOf(currentChecked, currentUnchecked),
                )
                into += StatefulTarget(
                    view = view,
                    parts = parts,
                    colors = intArrayOf(checkedTrack, uncheckedTrack),
                    explicitRoles = arrayOf(ColorRole.Accent(AccentRole.ACCENT), ColorRole.Surface(SurfaceRole.SURFACE_VARIANT)),
                    setList = { setTrack(it) },
                )
            }
        }
    }

    private fun isHeaderOrScrimView(view: View): Boolean {
        val cls = view.javaClass.name.lowercase()
        if (cls.contains("toolbar") || cls.contains("appbar") || cls.contains("blur") ||
            cls.contains("scrim") || cls.contains("header") || cls.contains("backdrop")) {
            return true
        }
        val id = view.id
        if (id != View.NO_ID && (id ushr 24) != 0x01) {
            val entry = runCatching { view.resources.getResourceEntryName(id) }.getOrNull()?.lowercase()
            if (entry != null && (entry.contains("header") || entry.contains("toolbar") ||
                entry.contains("app_bar") || entry.contains("appbar") || entry.contains("scrim") ||
                entry.contains("blur") || entry.contains("top_bar") || entry.contains("status_bar") ||
                entry.contains("gradient") || entry.contains("fade") || entry.contains("overlay"))) {
                return true
            }
        }
        return false
    }

    private fun hasSuperclassNamed(type: Class<*>, targetName: String): Boolean {
        var c: Class<*>? = type
        while (c != null && c != View::class.java) {
            if (c.name == targetName) return true
            c = c.superclass
        }
        return false
    }

    private fun isAppleMusicRed(argb: Int): Boolean {
        val a = (argb ushr 24) and 0xFF
        if (a < 0x10) return false
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return r >= 175 && g <= 105 && b <= 130 && (r - g) >= 85 && (r - b) >= 60
    }

    private fun isNeutralPageBackground(argb: Int, night: Boolean): Boolean {
        if ((argb ushr 24) < 0xF0) return false
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val spread = maxOf(r, g, b) - minOf(r, g, b)
        if (spread > 10) return false
        return if (night) maxOf(r, g, b) <= 22 else minOf(r, g, b) >= 244
    }

    private fun isNeutralScrimStop(argb: Int, night: Boolean, allowTransparent: Boolean = false): Boolean {
        val alpha = (argb ushr 24) and 0xFF
        if (!allowTransparent && alpha < 0x18) return false
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val spread = maxOf(r, g, b) - minOf(r, g, b)
        if (spread > 14) return false
        return if (night) maxOf(r, g, b) <= 40 else minOf(r, g, b) >= 220
    }

    private fun isNeutralSurface(argb: Int, night: Boolean): Boolean {
        if ((argb ushr 24) < 0xB0) return false
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val spread = maxOf(r, g, b) - minOf(r, g, b)
        if (spread > 14) return false
        val avg = (r + g + b) / 3
        return if (night) avg in 18..76 else avg in 226..255
    }

    private fun isDividerView(view: View): Boolean {
        if (view is ViewGroup) return false
        val h = view.height
        return h in 1..6 && view.width >= 60
    }

    private fun isNeutralDivider(argb: Int, night: Boolean): Boolean {
        if ((argb ushr 24) < 0x18) return false
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val spread = maxOf(r, g, b) - minOf(r, g, b)
        if (spread > 14) return false
        val avg = (r + g + b) / 3
        return if (night) avg in 30..115 else avg in 175..242
    }

    private fun stateful(
        view: View, list: ColorStateList, scheme: MonetScheme, includePlayer: Boolean, includeAccent: Boolean,
        includeSurface: Boolean, into: MutableList<Target>, set: (ColorStateList) -> Unit,
    ) {
        val parts = StatefulColors.parts(list) ?: return
        val colors = StatefulColors.remap(parts) { c ->
            book.replacement(c, scheme, includePlayer, includeAccent, includeSurface)
                ?: if (includeAccent && isAppleMusicRed(c)) MonetCoverPalette.withAlpha(scheme.accent, c ushr 24) else null
        } ?: return
        into += StatefulTarget(view, parts, colors, setList = set)
    }

    /**
     * Material navigation bars (BottomNavigationView) re-apply their item tints to every item view, so the bar's
     * own item icon/text tint lists are retinted instead of its children. Returns true when [view] is one.
     */
    private fun collectNavigation(view: View, scheme: MonetScheme, into: MutableList<Target>): Boolean {
        if (!mode.affectsApp || !isNavigationBar(view.javaClass)) return false
        fun pair(getter: String, setter: String) = runCatching {
            val get = view.javaClass.getMethod(getter)
            val set = view.javaClass.getMethod(setter, ColorStateList::class.java)
            val list = get.invoke(view) as? ColorStateList ?: return@runCatching
            val apply: (ColorStateList) -> Unit = { set.invoke(view, it) }
            if (list.isStateful) stateful(view, list, scheme, false, true, includeSurface = false, into, apply)
            else book.replacement(list.defaultColor, scheme, false, true, includeSurface = false)?.let { to ->
                into += Target(view, list.defaultColor, to) { apply(ColorStateList.valueOf(it)) }
            }
        }.onFailure { MonetDiag.event("navigation", "bottom navigation $getter unavailable", it, key = getter) }
        pair("getItemIconTintList", "setItemIconTintList")
        pair("getItemTextColor", "setItemTextColor")
        return true
    }

    private fun isNavigationBar(type: Class<*>): Boolean =
        hasSuperclassNamed(type, "com.google.android.material.bottomnavigation.BottomNavigationView")

    override fun onActivityResumed(activity: Activity) = guard.run(Unit) {
        resumed = WeakReference(activity)
        val night = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val activeSeed = state.scheme(night)?.seed
        val sameActivity = walkedActivity.get() === activity
        if (activeSeed != null && (!sameActivity || activeSeed != walkedSeed || night != walkedNight)) {
            schedule(delayMs = 0L, animate = false)
        }
    }
    override fun onActivityPaused(activity: Activity) { if (resumed.get() === activity) resumed = WeakReference(null) }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) {
        if (resumed.get() == null) resumed = WeakReference(activity)
    }
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        animator?.cancel()
        animator = null
        activeTargets = emptyList()
        runCatching { listener?.close() }
        listener = null
        runCatching { application.unregisterActivityLifecycleCallbacks(this) }
    }

    private companion object {
        const val SETTLE_MS = 60L
        const val DURATION_MS = 320L
        const val MAX_VIEWS = 2500
        const val MAX_TARGETS = 500
    }
}

/** 排除原生播放页、歌词页以及 AM++ 1.7.6 独立 Compose 播放器子树/弹窗，保留 mini player。 */
internal fun isMonetExcludedClassName(name: String): Boolean {
    val lower = name.lowercase()
    if (lower.contains("miniplayer") || lower.contains("mini_player")) return false
    return lower.contains("playermainfragment") ||
        lower.contains("playerlyricsviewfragment") ||
        lower.contains("playeractivity") ||
        lower.contains("nowplaying") ||
        lower.contains("lyric") ||
        lower.contains("meshgradient") ||
        lower.contains("artworkbackground") ||
        lower.contains("playerbackground") ||
        lower.contains("standaloneplayer") ||
        lower.contains("standalone_player") ||
        lower.contains("dev.amenhancer.player.")
}

/** 按资源名排除播放页/歌词页及 1.7.6 独立播放器容器，保留 mini_player。 */
internal fun isMonetExcludedEntryName(entry: String): Boolean {
    val lower = entry.lowercase()
    if (lower.contains("mini_player") || lower.contains("miniplayer")) return false
    return lower.contains("lyric") ||
        lower.startsWith("player_main") ||
        lower.startsWith("player_background") ||
        lower.startsWith("player_lyrics") ||
        lower.contains("now_playing") ||
        lower.contains("standalone_player") ||
        lower.contains("standaloneplayer") ||
        lower.contains("player_container") ||
        lower.contains("fullplayer")
}
