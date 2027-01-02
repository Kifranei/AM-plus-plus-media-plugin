package dev.kifranei.ampp.media

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.Html
import io.github.proify.lyricon.lyric.model.Song
import io.github.proify.lyricon.provider.LyriconFactory
import io.github.proify.lyricon.provider.LyriconProvider
import io.github.proify.lyricon.provider.service.addConnectionListener

/** SDK v1 adapter for LyricProvider's native Apple Music song/position protocol. */
internal class LyriconIntegration(
    private val application: Application,
    private val loader: ClassLoader,
    private val build: TargetBuild,
    private val currentSong: CurrentSongCache,
) : LyriconTarget {
    private var result: TargetCapabilityInstall? = null
    private var provider: LyriconProvider? = null
    private val main = Handler(Looper.getMainLooper())
    private var playback: PlaybackState? = null
    private var session: Any? = null
    @Volatile private var running = false
    private val state: LyriconSongState = LyriconSongState(
        publish = { song ->
            val lines = song?.lyrics.orEmpty()
            val translatedLines = lines.count { !it.translation.isNullOrBlank() }
            val romaLines = lines.count { !it.roma.isNullOrBlank() }
            val duetLines = lines.count { it.isAlignedRight }
            provider?.player?.setDisplayTranslation(state.translationSelected && translatedLines > 0)
            provider?.player?.setDisplayRoma(state.pronunciationSelected && romaLines > 0)
            provider?.player?.setSong(song)
            val mismatches = lines.count { line -> !line.words.isNullOrEmpty() &&
                line.words!!.joinToString("") { word -> word.text.orEmpty() } != line.text }
            MediaRuntime.log("lyricon: song=${song?.id} src=${state.currentSource?.tag ?: "none"} lines=${lines.size} " +
                "translated=$translatedLines roma=$romaLines duetLines=$duetLines " +
                "transLang=${state.currentTranslationLanguage ?: "none"} " +
                "agents=${state.currentAgentSummary ?: "none"} " +
                "wordLines=${lines.count { !it.words.isNullOrEmpty() }} " +
                "multiWordLines=${lines.count { (it.words?.size ?: 0) > 1 }} " +
                "spacingMismatch=$mismatches")
        },
        onDecision = { message -> MediaRuntime.log(message) },
    )
    private val tick = object : Runnable {
        override fun run() {
            if (!running || playback?.state != PlaybackState.STATE_PLAYING || !screenOn()) return
            provider?.player?.setPosition(position())
            main.postDelayed(this, 50L)
        }
    }

    @Synchronized override fun install(): TargetCapabilityInstall {
        result?.let { return it }
        if (Build.VERSION.SDK_INT < 28) return TargetCapabilityInstall.Unsupported("Lyricon needs Android 9+")
        val names = PluginProfiles.find(build.packageName, build.versionName, build.versionCode)
            ?.document?.optJSONObject("lyricon")
            ?: return TargetCapabilityInstall.Unsupported("No verified Lyricon contract for ${build.displayName}")
        val scope = PluginScope()
        return try {
            val model = loader.loadClass(names.getString("viewModelClass"))
            val pointer = loader.loadClass("com.apple.android.music.ttml.javanative.model.SongInfo\$SongInfoPtr")
            val item = loader.loadClass(names.getString("itemClass"))
            val buildLyrics = model.getDeclaredMethod(names.getString("buildMethod"), pointer).apply { isAccessible = true }
            val loadLyrics = model.getDeclaredMethod(names.getString("loadMethod"), item).apply { isAccessible = true }
            // AM++ 1.7.6+ 若重构了替换歌词安装桥，降级为仅保留原生 REQUEST_MODEL/UI_BUILD 歌词与翻译合并。
            val installLyrics = runCatching { PluginProfiles.method("lyrics-install-method") }.getOrNull()
            val installedPointer = installLyrics?.let { method ->
                runCatching {
                    method.declaringClass.getDeclaredField(names.getString("installedPointerField"))
                        .apply { check(type == pointer); isAccessible = true }
                }.getOrNull()
            }
            val constructor = model.getConstructor(Application::class.java)
            val nativeType = loader.loadClass("com.apple.android.music.ttml.javanative.model.SongInfo\$SongInfoNative")
            val unwrap = pointer.getMethod("get")
            val selectTranslation = nativeType.getMethod("setTranslation", String::class.java)
            val systemLanguage = model.getMethod("getCurrentSystemLyricsLanguage")
            val pronunciationLanguages = nativeType.getMethod("getPronunciationLanguages")
            val selectPronunciation = nativeType.getMethod("setPronunciation", String::class.java)
            val matchPronunciation = loader.loadClass(names.getString("localeUtilClass"))
                .getMethod("matchToSystemLyricsScript", pronunciationLanguages.returnType)
            val translationSelected = model.getMethod("getTranslationSelectedLiveResult")
            val pronunciationSelected = model.getMethod("getPronunciationSelectedLiveResult")
            val observerType = loader.loadClass(names.getString("observerClass"))
            val requestModel = constructor.newInstance(application)
            val tcrrryNoticeGate = TcrrryNoticeGate()
            var discoverStandalone: (() -> Unit)? = null
            var requestedId: String? = null
            // Lyrics that land without translation (e.g. src=req translated=0 and no
            // later inst update) are re-requested every 5s, at most 3 times, while
            // translation display is selected; after that the original text stays.
            val translationRetry = LyriconTranslationRetry()
            var retryRunnable: Runnable? = null
            lateinit var maybeScheduleRetry: () -> Unit
            fun cancelRetry() {
                retryRunnable?.let(main::removeCallbacks)
                retryRunnable = null
                translationRetry.cancelPending()
            }
            scope.onClose { cancelRetry() }
            fun request(force: Boolean = false, trigger: String = "auto") {
                val current = currentSong.current()
                if (current == null) {
                    if (force) MediaRuntime.log("lyricon: request skipped trigger=$trigger reason=no_current_song song=${state.currentId}")
                    return
                }
                val id = current.details.appleMusicId.toString()
                if (id != state.currentId) {
                    if (force) MediaRuntime.log("lyricon: request skipped trigger=$trigger reason=id_mismatch current=$id state=${state.currentId}")
                    return
                }
                if (!item.isInstance(current.item)) {
                    if (force) MediaRuntime.log("lyricon: request skipped trigger=$trigger reason=invalid_item song=$id")
                    return
                }
                if (!force && (state.hasLyrics || requestedId == id)) return
                requestedId = id
                // 复用挂载了观察者的单一持久 requestModel，避免打断外挂歌词插件的单槽位桥接。
                runCatching {
                    loadLyrics.invoke(requestModel, current.item)
                    if (force || trigger == "metadata" || trigger == "current_song") {
                        MediaRuntime.log("lyricon: request dispatched trigger=$trigger song=$id")
                    }
                }.onFailure {
                    requestedId = null
                    MediaRuntime.log("lyricon lyric request failed trigger=$trigger song=$id", it)
                    main.post { if (scope.isActive) maybeScheduleRetry() }
                }
            }
            maybeScheduleRetry = {
                if (scope.isActive) {
                    // 仅真实翻译达标才停止重试；roma/发音不得冒充翻译完成。
                    val translationSatisfied = state.translationComplete
                    if (translationSatisfied || !state.translationSelected) {
                        cancelRetry()
                    } else {
                        val delay = translationRetry.onLyrics(state.currentId, state.hasLyrics,
                            translationSatisfied, state.translationSelected)
                        if (delay != null) {
                            val runnable = object : Runnable {
                                override fun run() {
                                    if (!scope.isActive) return
                                    val satisfiedNow = state.translationComplete
                                    if (translationRetry.onRetryFired(state.currentId, state.hasLyrics,
                                            satisfiedNow, state.translationSelected)) {
                                        val trigger = "retry_${translationRetry.attemptsUsed}/${LyriconTranslationRetry.MAX_ATTEMPTS}"
                                        MediaRuntime.log("lyricon: translation retry " +
                                            "${translationRetry.attemptsUsed}/${LyriconTranslationRetry.MAX_ATTEMPTS} " +
                                            "song=${state.currentId}")
                                        discoverStandalone?.invoke()
                                        request(force = true, trigger = trigger)
                                        // Keep the 5s cadence even if this retry produces
                                        // no new snapshot; a translated capture cancels it.
                                        maybeScheduleRetry()
                                    }
                                }
                            }
                            retryRunnable = runnable
                            main.postDelayed(runnable, delay)
                            MediaRuntime.log("lyricon: no translation yet, retry " +
                                "${translationRetry.attemptsUsed + 1}/${LyriconTranslationRetry.MAX_ATTEMPTS} " +
                                "in ${delay}ms song=${state.currentId}")
                        }
                    }
                }
            }
            fun hook(method: java.lang.reflect.Method, callback: PluginMethodHook) {
                check(MediaRuntime.observeMethod(method, callback, scope))
            }
            val publish = PluginProfiles.method("player-metadata-publish-method")
            val converter = PluginProfiles.method("metadata-to-playback-item-method")
            val getId = item.getMethod("getId")
            hook(publish, object : PluginMethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.throwable != null) return
                    runCatching {
                        val playbackItem = converter.invoke(null, param.args.firstOrNull()) ?: return@runCatching
                        val id = (getId.invoke(playbackItem) as? String)?.toLongOrNull() ?: return@runCatching
                        currentSong.publish(playbackItem, id)
                    }.onFailure { MediaRuntime.log("lyricon current song snapshot failed", it) }
                }
            })
            val parser = LyriconNativeSongParser { Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY).toString() }
            val getTranslationLanguages = runCatching { nativeType.getMethod("getTranslationLanguages") }.getOrNull()
            fun readStringVector(vector: Any?): List<String> {
                if (vector == null) return emptyList()
                val size = runCatching {
                    (vector.javaClass.getMethod("size").invoke(vector) as? Number)?.toInt()
                }.getOrNull() ?: return emptyList()
                if (size <= 0 || size > 256) return emptyList()
                val getLong = runCatching { vector.javaClass.getMethod("get", java.lang.Long.TYPE) }.getOrNull()
                val getInt = runCatching { vector.javaClass.getMethod("get", Integer.TYPE) }.getOrNull()
                return (0 until size).mapNotNull { i ->
                    val value = when {
                        getLong != null -> runCatching { getLong.invoke(vector, i.toLong()) }.getOrNull()
                        getInt != null -> runCatching { getInt.invoke(vector, i) }.getOrNull()
                        else -> null
                    }
                    value as? String
                }
            }
            fun selectTranslationBest(native: Any, language: String): String? {
                if (selectTranslation.invoke(native, language) == true) return language
                val normalized = language.trim().replace('_', '-')
                if (normalized.isNotEmpty() && normalized != language &&
                    runCatching { selectTranslation.invoke(native, normalized) == true }.getOrDefault(false)) {
                    return normalized
                }
                val available = getTranslationLanguages?.let { m ->
                    runCatching { readStringVector(m.invoke(native)) }.getOrNull()
                }.orEmpty()
                if (available.isNotEmpty()) {
                    val matched = pickTranslationLanguage(language, available) ?: return null
                    return if (runCatching { selectTranslation.invoke(native, matched) == true }.getOrDefault(false)) matched else null
                }
                return fallbackTranslationCandidates(language).firstOrNull { candidate ->
                    candidate != language && candidate != normalized &&
                        runCatching { selectTranslation.invoke(native, candidate) == true }.getOrDefault(false)
                }
            }
            fun selectPronunciationBest(native: Any) {
                val pronunciation = matchPronunciation.invoke(null, pronunciationLanguages.invoke(native)) as? String
                if (pronunciation != null) selectPronunciation.invoke(native, pronunciation)
            }
            fun capture(pointer: Any?, source: LyriconLyricSource, fromRequestModel: Boolean = false) {
                if (pointer == null) return
                runCatching {
                    var targetLanguage: String? = null
                    var selectedTranslationLang: String? = null
                    // 选择真实翻译语言，并在 requestModel 或已开启发音开关时同步选择发音轨。
                    runCatching {
                        val native = unwrap.invoke(pointer) ?: return@runCatching
                        val language = systemLanguage.invoke(requestModel) as String
                        targetLanguage = language
                        selectedTranslationLang = selectTranslationBest(native, language)
                        if (fromRequestModel || state.pronunciationSelected) {
                            runCatching { selectPronunciationBest(native) }
                        }
                    }.onFailure { MediaRuntime.log("lyricon translation selection failed", it) }
                    val parsed = parser.parseWithMeta(pointer) ?: return@runCatching
                    main.post {
                        if (!scope.isActive) return@post
                        state.lyrics(
                            song = parsed.song,
                            source = source,
                            agentSummary = parsed.agentSummary,
                            translationTargetLanguage = targetLanguage,
                            translationLanguage = selectedTranslationLang,
                        )
                        if (parsed.song.id == state.currentId) maybeScheduleRetry()
                    }
                }.onFailure { MediaRuntime.log("lyricon native lyric snapshot failed", it) }
            }
            hook(buildLyrics, object : PluginMethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.throwable == null) {
                        val fromRequestModel = param.thisObject === requestModel
                        val source = if (fromRequestModel) LyriconLyricSource.REQUEST_MODEL else LyriconLyricSource.UI_BUILD
                        capture(param.args.getOrNull(0), source, fromRequestModel = fromRequestModel)
                    }
                }
            })
            // This also receives the final manual/automatic replacement supplied by AM++.
            val installOwner = java.util.concurrent.atomic.AtomicReference<java.lang.ref.WeakReference<Any>?>(null)
            if (installLyrics != null && installedPointer != null) {
                runCatching {
                    hook(installLyrics, object : PluginMethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            param.thisObject?.let { installOwner.set(java.lang.ref.WeakReference(it)) }
                            if (param.throwable == null) runCatching {
                                val ptr = installedPointer.get(param.thisObject) ?: param.args.getOrNull(0)
                                capture(ptr, LyriconLyricSource.INSTALLED)
                            }.onFailure { MediaRuntime.log("lyricon installed lyric snapshot failed", it) }
                        }
                    })
                }.onFailure { MediaRuntime.log("lyricon installed hook unavailable; keeping native lyrics", it) }
            } else {
                MediaRuntime.log("lyricon installed bridge unavailable; keeping native lyrics")
            }
            // AM++ 1.7.6+ 独立播放器通过 LyricHost / 外挂同级 NativeLyricsView 渲染 LyricSong，
            // 当外挂仅推送 Standalone LyricKt 而未替换原生桥接时，在此以 fail-open 观察者捕获。
            runCatching {
                val loaders = listOf(
                    loader,
                    dev.amenhancer.plugin.api.PluginContext::class.java.classLoader,
                    javaClass.classLoader,
                    Thread.currentThread().contextClassLoader,
                ).filterNotNull().distinct()
                fun findOptionalClass(name: String): Class<*>? = loaders.firstNotNullOfOrNull { cl ->
                    runCatching { Class.forName(name, false, cl) }.getOrNull()
                }
                val lyricHostClass = findOptionalClass("dev.amenhancer.player.LyricHost")
                val hostNativeViewClass = findOptionalClass("io.github.zennmn.lyrickt.NativeLyricsView")
                if (lyricHostClass != null) {
                    val standaloneMapper = LyriconStandaloneSongMapper()
                    val observedPluginClasses = java.util.concurrent.ConcurrentHashMap.newKeySet<Class<*>>()
                    val observedPluginMethods = java.util.concurrent.ConcurrentHashMap.newKeySet<java.lang.reflect.Method>()
                    val lastHostView = java.util.concurrent.atomic.AtomicReference<java.lang.ref.WeakReference<android.view.View>?>(null)
                    val targetMethodNames = setOf("setPreparedSong", "replacePreparedSong", "setSong", "replaceSong")
                    val missingFieldSentinel = Any()
                    val docFieldBox = java.util.concurrent.ConcurrentHashMap<Class<*>, Any>()

                    fun captureStandalone(
                        preparedOrSong: Any?,
                        source: LyriconLyricSource,
                        playbackId: Any? = null,
                        origin: String,
                    ) {
                        if (preparedOrSong == null) return
                        val task = {
                            if (scope.isActive) {
                                runCatching {
                                    val songId = extractSongIdFromPlaybackId(playbackId)
                                        ?: state.currentId
                                        ?: currentSong.current()?.details?.appleMusicId?.toString()
                                        ?: return@runCatching
                                    if (state.currentId != null && songId != state.currentId) return@runCatching
                                    val parsed = standaloneMapper.parseWithMeta(songId, preparedOrSong) ?: return@runCatching
                                    val targetLang = runCatching { systemLanguage.invoke(requestModel) as? String }.getOrNull()
                                    val hasTrans = parsed.song.lyrics.orEmpty().any { !it.translation.isNullOrBlank() }
                                    state.lyrics(
                                        song = parsed.song,
                                        source = source,
                                        agentSummary = parsed.agentSummary,
                                        translationTargetLanguage = targetLang,
                                        translationLanguage = if (hasTrans) origin else null,
                                    )
                                    if (parsed.song.id == state.currentId) maybeScheduleRetry()
                                }.onFailure { MediaRuntime.log("lyricon standalone lyric snapshot failed", it) }
                            }
                        }
                        if (Looper.myLooper() == Looper.getMainLooper()) task() else main.post { task() }
                    }

                    val pluginViewObserver = object : PluginMethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if (param.throwable != null) return
                            val firstArg = param.args.getOrNull(0) ?: return
                            captureStandalone(firstArg, LyriconLyricSource.INSTALLED, origin = "standalone_plugin")
                        }
                    }

                    fun readDocumentField(target: Any): Any? {
                        val cached = docFieldBox.getOrPut(target.javaClass) {
                            val field = generateSequence(target.javaClass as Class<*>?) { it.superclass }
                                .firstNotNullOfOrNull { cls ->
                                    runCatching { cls.getDeclaredField("document").apply { isAccessible = true } }.getOrNull()
                                }
                            field ?: missingFieldSentinel
                        }
                        if (cached === missingFieldSentinel) return null
                        return runCatching { (cached as java.lang.reflect.Field).get(target) }.getOrNull()
                    }

                    fun discoverAndObservePluginViews(hostView: android.view.View?): Boolean {
                        if (hostView == null || Looper.myLooper() != Looper.getMainLooper()) return false
                        val parent = hostView.parent as? android.view.ViewGroup ?: return false
                        var pluginOwnsDisplay = false
                        for (index in 0 until parent.childCount) {
                            val child = parent.getChildAt(index) ?: continue
                            if (child === hostView) continue
                            if (hostNativeViewClass?.isInstance(child) == true) continue
                            val hierarchy = generateSequence(child.javaClass as Class<*>?) { it.superclass }.toList()
                            val matchedMethods = ArrayList<java.lang.reflect.Method>()
                            var declaringClass: Class<*>? = null
                            var hasPreparedSignature = false
                            for (cls in hierarchy) {
                                val methods = runCatching { cls.declaredMethods }.getOrNull() ?: continue
                                for (method in methods) {
                                    if (method.name in targetMethodNames &&
                                        method.parameterCount >= 1 &&
                                        !java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                                        !method.isSynthetic
                                    ) {
                                        if (method.name == "setPreparedSong" || method.name == "replacePreparedSong") {
                                            hasPreparedSignature = true
                                            if (declaringClass == null) declaringClass = method.declaringClass
                                        }
                                        matchedMethods += method
                                    }
                                }
                            }
                            if (!hasPreparedSignature || declaringClass == null) continue
                            if (observedPluginClasses.add(child.javaClass)) {
                                var attachedAny = false
                                for (method in matchedMethods) {
                                    if (observedPluginMethods.add(method)) {
                                        runCatching {
                                            MediaRuntime.observeMethod(method, pluginViewObserver, scope)
                                            attachedAny = true
                                        }.onFailure {
                                            observedPluginMethods.remove(method)
                                        }
                                    }
                                }
                                if (attachedAny) {
                                    MediaRuntime.log("lyricon: standalone plugin view observer attached class=${declaringClass.name}")
                                }
                            }
                            val doc = readDocumentField(child)
                            if (doc != null && child.visibility == android.view.View.VISIBLE) {
                                captureStandalone(doc, LyriconLyricSource.INSTALLED, origin = "standalone_plugin")
                                pluginOwnsDisplay = true
                            }
                        }
                        return pluginOwnsDisplay
                    }

                    val installMethods = lyricHostClass.declaredMethods.filter { method ->
                        method.name == "install" &&
                            method.parameterCount >= 4 &&
                            method.parameterTypes[0].name.endsWith("PreparedSong")
                    }
                    var attachedHost = false
                    for (method in installMethods) {
                        MediaRuntime.observeMethod(method, object : PluginMethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                if (param.throwable != null) return
                                val hostView = param.thisObject as? android.view.View
                                if (hostView != null) lastHostView.set(java.lang.ref.WeakReference(hostView))
                                val active = param.args.getOrNull(3) as? Boolean
                                if (active == false) return
                                val pluginOwnsDisplay = discoverAndObservePluginViews(hostView)
                                main.post { if (scope.isActive) discoverAndObservePluginViews(hostView) }
                                if (!pluginOwnsDisplay) {
                                    captureStandalone(
                                        preparedOrSong = param.args.getOrNull(0),
                                        source = LyriconLyricSource.UI_BUILD,
                                        playbackId = param.args.getOrNull(1),
                                        origin = "standalone_host",
                                    )
                                }
                            }
                        }, scope)
                        attachedHost = true
                    }
                    lyricHostClass.declaredMethods
                        .filter { it.name == "updateInput" }
                        .forEach { method ->
                            MediaRuntime.observeMethod(method, object : PluginMethodHook() {
                                override fun afterHookedMethod(param: MethodHookParam) {
                                    if (param.throwable == null) {
                                        discoverAndObservePluginViews(param.thisObject as? android.view.View)
                                    }
                                }
                            }, scope)
                        }
                    if (attachedHost) {
                        discoverStandalone = {
                            runCatching { discoverAndObservePluginViews(lastHostView.get()?.get()) }
                        }
                        MediaRuntime.log("lyricon: standalone LyricHost bridge attached")
                    }
                }
            }.onFailure { MediaRuntime.log("lyricon standalone bridge unavailable; keeping native lyrics", it) }
            // Tcrrry publishes late replacement lyrics through the host result
            // container, which does not re-run the install hook above. It
            // broadcasts (same process/package) so we can re-capture the
            // installed pointer and restart the bounded translation retry.
            var lastTcrrryNoticeKey: String? = null
            var lastTcrrryNoticeMs = 0L
            val tcrrryPublished = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val id = intent?.getLongExtra("song_id", -1L)?.takeIf { it > 0 }?.toString() ?: return
                    val translationsJson = intent.getStringExtra("translations")
                    // Tcrrry can broadcast the same notice twice in a burst;
                    // identical payloads inside the 350ms delay window are
                    // duplicates (a later enriched payload differs and passes).
                    val noticeKey = id + "|" + (translationsJson?.hashCode() ?: 0)
                    val nowMs = SystemClock.uptimeMillis()
                    if (noticeKey == lastTcrrryNoticeKey && nowMs - lastTcrrryNoticeMs < 350L) return
                    lastTcrrryNoticeKey = noticeKey
                    lastTcrrryNoticeMs = nowMs
                    main.postDelayed({
                        if (!scope.isActive || id != state.currentId || state.translationComplete) return@postDelayed
                        MediaRuntime.log("lyricon: tcrrry lyrics published notice song=$id, re-capturing installed")
                        val owner = installOwner.get()?.get()
                        val ptr = if (owner != null && installedPointer != null) {
                            runCatching { installedPointer.get(owner) }.getOrNull()
                        } else null
                        if (ptr != null) {
                            cancelRetry()
                            translationRetry.resetAttempts(id)
                            capture(ptr, LyriconLyricSource.INSTALLED)
                        } else {
                            // AM++ 1.7.6 独立播放器下无 installOwner，按防抖与上限复用 requestModel 重拉。
                            when (val gate = tcrrryNoticeGate.tryAcquire(id, SystemClock.uptimeMillis())) {
                                TcrrryNoticeGate.Result.ALLOWED -> {
                                    cancelRetry()
                                    translationRetry.resetAttempts(id)
                                    request(force = true, trigger = "tcrrry_notice")
                                }
                                TcrrryNoticeGate.Result.DEBOUNCED,
                                TcrrryNoticeGate.Result.EXHAUSTED ->
                                    MediaRuntime.log("lyricon: tcrrry notice request skipped reason=${gate.name.lowercase()} song=$id")
                            }
                        }
                        if (!translationsJson.isNullOrBlank()) runCatching {
                            val json = org.json.JSONObject(translationsJson)
                            val map = mutableMapOf<Int, String>()
                            json.keys().forEach { key -> key.toIntOrNull()?.let { map[it] = json.optString(key) } }
                            main.postDelayed({ if (scope.isActive) state.mergeTranslations(id, map) }, 600L)
                        }
                        maybeScheduleRetry()
                    }, 350L)
                }
            }
            val tcrrryFilter = IntentFilter("dev.kifranei.ampp.media.action.TCRRRY_LYRICS_PUBLISHED")
            registerInternalReceiver(tcrrryPublished, tcrrryFilter)
            scope.onClose { application.unregisterReceiver(tcrrryPublished) }
            hook(MediaSession::class.java.getDeclaredMethod("setMetadata", MediaMetadata::class.java), object : PluginMethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.throwable != null) return
                    val metadata = param.args.getOrNull(0) as? MediaMetadata
                    if (MediaNotificationLyricBridge.isPatchedMetadata(metadata)) return
                    val owner = param.thisObject
                    main.post {
                        if (!scope.isActive) return@post
                        session = owner
                        val id = metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.takeIf { it.isNotBlank() }
                        val song = id?.let { Song(id = it, name = metadata.getString(MediaMetadata.METADATA_KEY_TITLE),
                            artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST),
                            duration = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION)) }
                        if (state.metadata(song)) {
                            requestedId = null
                            cancelRetry()
                            translationRetry.onSongChanged(song?.id)
                            tcrrryNoticeGate.onSongChanged(song?.id)
                            if (song == null) { playback = null; main.removeCallbacks(tick); provider?.player?.setPlaybackState(false) }
                        }
                        request(trigger = "metadata")
                        maybeScheduleRetry()
                    }
                }
            })
            hook(MediaSession::class.java.getDeclaredMethod("setPlaybackState", PlaybackState::class.java), object : PluginMethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.throwable != null) return
                    val value = param.args.getOrNull(0) as? PlaybackState
                    val owner = param.thisObject
                    main.post {
                        if (!scope.isActive || (session != null && session !== owner)) return@post
                        playback = value
                        provider?.player?.setPlaybackState(value?.state == PlaybackState.STATE_PLAYING)
                        provider?.player?.seekTo(position())
                        main.removeCallbacks(tick)
                        if (value?.state == PlaybackState.STATE_PLAYING && screenOn()) main.post(tick)
                    }
                }
            })
            provider = LyriconFactory.createProvider(application,
                providerPackageName = MediaRuntime.modulePackageName, playerPackageName = application.packageName)
            scope.onClose {
                running = false
                main.post { provider?.destroy(); provider = null; playback = null; main.removeCallbacksAndMessages(null) }
            }
            var selection = LyriconAuxiliarySelection()
            fun updateSelection(transform: (LyriconAuxiliarySelection) -> LyriconAuxiliarySelection) {
                main.post {
                    if (!scope.isActive) return@post
                    val previous = selection
                    val next = transform(previous)
                    if (next == previous) return@post
                    selection = next
                    MediaRuntime.log("lyricon: auxiliary translation=${next.translation} pronunciation=${next.pronunciation}")
                    state.auxiliary(next)
                    if (!previous.translation && next.translation && !state.translationComplete) {
                        val currentId = state.currentId
                        if (currentId != null) {
                            cancelRetry()
                            translationRetry.resetAttempts(currentId)
                            request(force = true, trigger = "aux_toggle")
                        }
                    }
                    maybeScheduleRetry()
                }
            }
            val removeTranslation = observeLyriconSelection(requestModel, translationSelected, observerType) { value ->
                updateSelection { it.copy(translation = value) }
            }
            scope.onClose { main.post { removeTranslation() } }
            val removePronunciation = observeLyriconSelection(requestModel, pronunciationSelected, observerType) { value ->
                updateSelection { it.copy(pronunciation = value) }
            }
            scope.onClose { main.post { removePronunciation() } }
            provider?.service?.addConnectionListener {
                onConnected { MediaRuntime.log("lyricon: connected to system central service") }
                onReconnected { MediaRuntime.log("lyricon: reconnected to system central service") }
                onConnectTimeout { MediaRuntime.log("lyricon: central service unavailable; cached song retained") }
            }
            val screen = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    main.removeCallbacks(tick)
                    if (screenOn() && playback?.state == PlaybackState.STATE_PLAYING) main.post(tick)
                }
            }
            val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
            if (Build.VERSION.SDK_INT >= 33) application.registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED)
            else application.registerReceiver(screen, filter)
            scope.onClose { application.unregisterReceiver(screen) }
            val subscription = currentSong.addListener { main.post { if (scope.isActive) request(trigger = "current_song") } }
            scope.onClose(subscription::close)
            scope.activate()
            running = scope.isActive
            main.post {
                provider?.player?.setDisplayTranslation(false)
                provider?.player?.setDisplayRoma(false)
                provider?.register()
            }
            TargetCapabilityInstall.Active("词幕提供器已接入：原生/替换歌词、逐字、翻译、背景人声与系统播放进度")
                .also { result = it }
        } catch (error: Throwable) { scope.close(); throw error }
    }

    // API 33+ 已显式传递 RECEIVER_NOT_EXPORTED；API 32 及以下无三参重载，避免引入 AndroidX ContextCompat 依赖。
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerInternalReceiver(receiver: BroadcastReceiver, filter: IntentFilter) {
        if (Build.VERSION.SDK_INT >= 33) application.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else application.registerReceiver(receiver, filter)
    }

    private fun screenOn(): Boolean = (application.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    private fun position(): Long {
        val value = playback ?: return 0L
        val elapsed = if (value.state == PlaybackState.STATE_PLAYING && value.lastPositionUpdateTime > 0)
            (SystemClock.elapsedRealtime() - value.lastPositionUpdateTime).coerceAtLeast(0) else 0L
        return (value.position + elapsed * value.playbackSpeed).toLong().coerceAtLeast(0)
    }
}

/** 按系统语言与可用翻译轨匹配最佳翻译语言标签，统一归一化下划线并严格排除 `*-Latn` 等音译标签。 */
internal fun pickTranslationLanguage(systemLanguage: String, available: List<String>): String? {
    val candidates = available.map(String::trim).filter { tag ->
        val norm = tag.replace('_', '-')
        norm.isNotEmpty() && !norm.endsWith("-Latn", ignoreCase = true) && !norm.contains("-Latn-", ignoreCase = true)
    }
    if (candidates.isEmpty()) return null
    val wanted = systemLanguage.trim().replace('_', '-')
    if (wanted.isEmpty()) return null
    candidates.firstOrNull { it.replace('_', '-').equals(wanted, ignoreCase = true) }?.let { return it }

    val lower = wanted.lowercase()
    val wantsHans = lower.startsWith("zh-hans") || lower == "zh-cn" || lower == "zh-sg" || lower == "zh"
    val wantsHant = lower.startsWith("zh-hant") || lower == "zh-tw" || lower == "zh-hk" || lower == "zh-mo"
    if (wantsHans) {
        for (tag in listOf("zh-Hans", "zh-CN", "zh-SG", "zh-Hans-CN", "zh")) {
            candidates.firstOrNull { it.replace('_', '-').equals(tag, ignoreCase = true) }?.let { return it }
        }
        candidates.firstOrNull { it.replace('_', '-').lowercase().startsWith("zh-hans") }?.let { return it }
    }
    if (wantsHant) {
        for (tag in listOf("zh-Hant", "zh-TW", "zh-HK", "zh-MO", "zh-Hant-TW", "zh-Hant-HK")) {
            candidates.firstOrNull { it.replace('_', '-').equals(tag, ignoreCase = true) }?.let { return it }
        }
        candidates.firstOrNull { it.replace('_', '-').lowercase().startsWith("zh-hant") }?.let { return it }
    }
    val base = lower.substringBefore('-')
    if (base.isNotEmpty() && base != "zh") {
        candidates.firstOrNull { it.replace('_', '-').lowercase() == base }?.let { return it }
        candidates.firstOrNull { it.replace('_', '-').lowercase().startsWith("$base-") }?.let { return it }
    }
    return null
}

/** 宿主缺失 getTranslationLanguages 时使用的按字形兜底翻译语言列表。 */
internal fun fallbackTranslationCandidates(systemLanguage: String): List<String> {
    val lower = systemLanguage.trim().replace('_', '-').lowercase()
    return when {
        lower.startsWith("zh-hans") || lower == "zh-cn" || lower == "zh-sg" || lower == "zh" ->
            listOf("zh-Hans", "zh-CN", "zh-SG", "zh-Hans-CN", "zh")
        lower.startsWith("zh-hant") || lower == "zh-tw" || lower == "zh-hk" || lower == "zh-mo" ->
            listOf("zh-Hant", "zh-TW", "zh-HK", "zh-MO", "zh-Hant-TW", "zh-Hant-HK")
        else -> listOfNotNull(lower.substringBefore('-').takeIf { it.isNotEmpty() })
    }
}

/** 按曲目对 tcrrry 迟到广播触发的重拉进行防抖与上限限流。 */
internal class TcrrryNoticeGate(
    private val cooldownMs: Long = 1_500L,
    private val maxRequestsPerSong: Int = 3,
) {
    enum class Result { ALLOWED, DEBOUNCED, EXHAUSTED }

    private var songId: String? = null
    private var lastTriggerMs: Long = Long.MIN_VALUE
    private var triggerCount: Int = 0

    fun onSongChanged(id: String?) {
        if (id == songId) return
        songId = id
        lastTriggerMs = Long.MIN_VALUE
        triggerCount = 0
    }

    fun tryAcquire(id: String, nowMs: Long): Result {
        if (id != songId) onSongChanged(id)
        if (triggerCount >= maxRequestsPerSong) return Result.EXHAUSTED
        if (lastTriggerMs != Long.MIN_VALUE && nowMs - lastTriggerMs in 0 until cooldownMs) {
            return Result.DEBOUNCED
        }
        lastTriggerMs = nowMs
        triggerCount++
        return Result.ALLOWED
    }
}
