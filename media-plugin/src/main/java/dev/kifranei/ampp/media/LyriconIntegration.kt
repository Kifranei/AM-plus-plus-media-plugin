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
    private val state: LyriconSongState = LyriconSongState { song ->
        provider?.player?.setDisplayTranslation(song?.lyrics.orEmpty().any { !it.translation.isNullOrBlank() })
        provider?.player?.setDisplayRoma(false)
        provider?.player?.setSong(song)
        val lines = song?.lyrics.orEmpty()
        val mismatches = lines.count { line -> !line.words.isNullOrEmpty() &&
            line.words!!.joinToString("") { word -> word.text.orEmpty() } != line.text }
        MediaRuntime.log("lyricon: song=${song?.id} src=${state.currentSource?.tag ?: "none"} lines=${lines.size} " +
            "translated=${lines.count { !it.translation.isNullOrBlank() }} " +
            "wordLines=${lines.count { !it.words.isNullOrEmpty() }} " +
            "multiWordLines=${lines.count { (it.words?.size ?: 0) > 1 }} " +
            "spacingMismatch=$mismatches")
    }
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
            val installLyrics = PluginProfiles.method("lyrics-install-method")
            val installedPointer = installLyrics.declaringClass.getDeclaredField(names.getString("installedPointerField"))
                .apply { check(type == pointer); isAccessible = true }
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
            fun request(force: Boolean = false) {
                val current = currentSong.current() ?: return
                val id = current.details.appleMusicId.toString()
                if (id != state.currentId || !item.isInstance(current.item)) return
                if (!force && (state.hasLyrics || requestedId == id)) return
                requestedId = id
                runCatching {
                    loadLyrics.invoke(requestModel, current.item)
                }.onFailure {
                    requestedId = null
                    MediaRuntime.log("lyricon lyric request failed", it)
                    main.post { if (scope.isActive) maybeScheduleRetry() }
                }
            }
            maybeScheduleRetry = {
                if (scope.isActive) {
                    // Translation+pronunciation both selected and the subtitle
                    // slot is already filled with roma: retrying for
                    // translation text the user may never see is wasted work.
                    val subtitleSatisfied = state.translationComplete ||
                        (state.pronunciationSelected && state.subtitleComplete)
                    if (subtitleSatisfied || !state.translationSelected) {
                        cancelRetry()
                    } else {
                        val delay = translationRetry.onLyrics(state.currentId, state.hasLyrics,
                            subtitleSatisfied, state.translationSelected)
                        if (delay != null) {
                            val runnable = object : Runnable {
                                override fun run() {
                                    if (!scope.isActive) return
                                    val satisfiedNow = state.translationComplete ||
                                        (state.pronunciationSelected && state.subtitleComplete)
                                    if (translationRetry.onRetryFired(state.currentId, state.hasLyrics,
                                            satisfiedNow, state.translationSelected)) {
                                        MediaRuntime.log("lyricon: translation retry " +
                                            "${translationRetry.attemptsUsed}/${LyriconTranslationRetry.MAX_ATTEMPTS} " +
                                            "song=${state.currentId}")
                                        request(force = true)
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
            fun capture(pointer: Any?, source: LyriconLyricSource) {
                if (pointer == null) return
                runCatching {
                    // Installed/UI snapshots may not have translation language
                    // selected yet (partial translation, e.g. 37/100 lines);
                    // select it before parsing like the request model does.
                    runCatching {
                        val language = systemLanguage.invoke(requestModel) as String
                        val native = unwrap.invoke(pointer)
                        if (native != null) selectTranslation.invoke(native, language)
                    }
                    val song = parser.parse(pointer) ?: return@runCatching
                    main.post {
                        if (!scope.isActive) return@post
                        state.lyrics(song, source)
                        if (song.id == state.currentId) maybeScheduleRetry()
                    }
                }.onFailure { MediaRuntime.log("lyricon native lyric snapshot failed", it) }
            }
            hook(buildLyrics, object : PluginMethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val fromRequestModel = param.thisObject === requestModel
                    // The dedicated request model does not run the UI fragment's F2 language
                    // setup. Select its translation language before snapshotting its lyrics.
                    if (param.throwable == null && fromRequestModel) runCatching {
                        val ptr = param.args.getOrNull(0) ?: return@runCatching
                        val language = systemLanguage.invoke(param.thisObject) as String
                        val native = unwrap.invoke(ptr) ?: return@runCatching
                        selectTranslation.invoke(native, language)
                        val pronunciation = matchPronunciation.invoke(null, pronunciationLanguages.invoke(native)) as? String
                        if (pronunciation != null) selectPronunciation.invoke(native, pronunciation)
                    }.onFailure { MediaRuntime.log("lyricon translation selection failed", it) }
                    if (param.throwable == null) {
                        val source = if (fromRequestModel) LyriconLyricSource.REQUEST_MODEL else LyriconLyricSource.UI_BUILD
                        capture(param.args.getOrNull(0), source)
                    }
                }
            })
            // This also receives the final manual/automatic replacement supplied by AM++.
            val installOwner = java.util.concurrent.atomic.AtomicReference<java.lang.ref.WeakReference<Any>?>(null)
            hook(installLyrics, object : PluginMethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    param.thisObject?.let { installOwner.set(java.lang.ref.WeakReference(it)) }
                    if (param.throwable == null) runCatching {
                        val ptr = installedPointer.get(param.thisObject) ?: param.args.getOrNull(0)
                        capture(ptr, LyriconLyricSource.INSTALLED)
                    }.onFailure { MediaRuntime.log("lyricon installed lyric snapshot failed", it) }
                }
            })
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
                        cancelRetry()
                        translationRetry.resetAttempts(id)
                        val owner = installOwner.get()?.get()
                        val ptr = owner?.let { runCatching { installedPointer.get(it) }.getOrNull() }
                        if (ptr != null) capture(ptr, LyriconLyricSource.INSTALLED)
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
            if (Build.VERSION.SDK_INT >= 33) application.registerReceiver(tcrrryPublished, tcrrryFilter, Context.RECEIVER_NOT_EXPORTED)
            else application.registerReceiver(tcrrryPublished, tcrrryFilter)
            scope.onClose { application.unregisterReceiver(tcrrryPublished) }
            hook(MediaSession::class.java.getDeclaredMethod("setMetadata", MediaMetadata::class.java), object : PluginMethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.throwable != null) return
                    val metadata = param.args.getOrNull(0) as? MediaMetadata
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
                            if (song == null) { playback = null; main.removeCallbacks(tick); provider?.player?.setPlaybackState(false) }
                        }
                        request()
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
            fun updateSelection(next: LyriconAuxiliarySelection) {
                selection = next
                main.post {
                    if (!scope.isActive) return@post
                    state.auxiliary(next)
                    MediaRuntime.log("lyricon: auxiliary translation=${next.translation} pronunciation=${next.pronunciation}")
                    maybeScheduleRetry()
                }
            }
            val removeTranslation = observeLyriconSelection(requestModel, translationSelected, observerType) {
                updateSelection(selection.copy(translation = it))
            }
            scope.onClose { main.post { removeTranslation() } }
            val removePronunciation = observeLyriconSelection(requestModel, pronunciationSelected, observerType) {
                updateSelection(selection.copy(pronunciation = it))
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
            val subscription = currentSong.addListener { main.post { if (scope.isActive) request() } }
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

    private fun screenOn(): Boolean = (application.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    private fun position(): Long {
        val value = playback ?: return 0L
        val elapsed = if (value.state == PlaybackState.STATE_PLAYING && value.lastPositionUpdateTime > 0)
            (SystemClock.elapsedRealtime() - value.lastPositionUpdateTime).coerceAtLeast(0) else 0L
        return (value.position + elapsed * value.playbackSpeed).toLong().coerceAtLeast(0)
    }
}
