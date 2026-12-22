@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@file:OptIn(ExperimentalFoundationApi::class)
package local.parda.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import android.view.KeyEvent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

const val ORIGINAL = "Original"
private enum class Layer { None, Bar, Audio, Subtitles, Quality, More, Speed, Picture, Sleep, Chapters, SubStyle }

/** One line in a menu. [apart] starts a new part of the list. */
private data class Option(
    val label: String,
    val detail: String? = null,
    val picked: Boolean = false,
    val apart: Boolean = false,
    val act: () -> Unit,
)

/** Owns the video engine and every choice that can change while a film is playing. */
private class Session(
    private val activity: Activity,
    val m: Movie,
    start: Long,
    private val store: Store,
    private val scope: CoroutineScope,
) {
    private val saved = store.place(m.key)
    var quality by mutableStateOf(ORIGINAL)

    var audio by mutableIntStateOf(
        saved?.audio?.takeIf { it in m.audio.indices }
            ?: m.audio
                .indexOfFirst { store.audioLanguage.isNotEmpty() && languageCode(it.language) == store.audioLanguage }
                .coerceAtLeast(0)
    )

    val subChoices: List<Triple<String, String, Boolean>> = run { // id, label, can be shown in lower qualities
        val inside = m.subs.map {
            val kind = when {
                it.forced -> ", signs only"
                it.title?.contains("SDH", true) == true -> ", with sound descriptions"
                else -> ""
            }
            Triple("in${it.index}", (languageName(it.language) ?: it.title ?: "Subtitles") + kind, it.text)
        }
        val side = m.side.map { Triple("side${it.n}", (languageName(it.language) ?: "From file"), true) }
        (inside + side).let { all -> numbered(all.map { it.second }).mapIndexed { i, l -> all[i].copy(second = l) } }
    }

    var sub by mutableStateOf(
        saved?.sub?.takeIf { s -> s == "off" || subChoices.any { it.first == s } } ?: defaultSub()
    )

    var speed by mutableFloatStateOf(1f)
    var picture by mutableStateOf("Fit")
    var sleep by mutableStateOf<String?>(null)
    private var sleepJob: Job? = null
    var playing by mutableStateOf(false)
    var wantsPlay by mutableStateOf(true)
    var waiting by mutableStateOf(true)
    var started by mutableStateOf(false)
    var ended by mutableStateOf(false)
    var position by mutableLongStateOf(start)
    var buffered by mutableLongStateOf(0L)
    var pending by mutableStateOf<Long?>(null)
    var problem by mutableStateOf<String?>(null)
    var canLower by mutableStateOf(false)
    var reconnecting by mutableStateOf(false)
    var hint by mutableStateOf<String?>(null)
    var decoder by mutableStateOf("")
    var dropped by mutableIntStateOf(0)
    val duration get() = m.durationMs
    private var retries = 0
    private val stalls = ArrayDeque<Long>()
    private var seekJob: Job? = null
    private var lastSeek = 0L

    val player: ExoPlayer = run {
        // Hold as much film ahead as this TV's memory safely allows, so Wi-Fi dips aren't visible.
        val room = (Runtime.getRuntime().maxMemory() * .42).toLong().coerceIn(48L shl 20, 240L shl 20).toInt()
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(180_000, 180_000, 1500, 4000)
            .setTargetBufferBytes(room)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        // The TV's own chips decode first; software takes over for sound the TV can't handle, such as DTS.
        val renderers = NextRenderersFactory(activity)
            .setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        ExoPlayer.Builder(activity, renderers)
            .setLoadControl(load)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setSeekParameters(SeekParameters(2_500_000, 2_500_000))
            .build()
    }

    private val media = MediaSession.Builder(activity, player).build()

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(v: Boolean) { playing = v }
            override fun onPlayWhenReadyChanged(v: Boolean, reason: Int) { wantsPlay = v }
            override fun onRenderedFirstFrame() { started = true }
            override fun onTracksChanged(t: Tracks) = pickTracks(t)

            override fun onPlaybackStateChanged(s: Int) {
                waiting = s == Player.STATE_BUFFERING
                if (s == Player.STATE_READY) {
                    retries = 0
                    reconnecting = false
                    problem = null
                }
                if (s == Player.STATE_ENDED) {
                    store.setWatched(m, true)
                    ended = true
                }
                // A pause right after a jump is normal, and a laptop that is off is not slow Wi-Fi.
                val settled = started && retries == 0 && System.currentTimeMillis() - lastSeek > 6000
                if (s == Player.STATE_BUFFERING && settled) struggled()
            }

            override fun onPlayerError(e: PlaybackException) = failed(e)
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, name: String, at: Long, took: Long) {
                decoder = name
            }

            override fun onDroppedVideoFrames(t: AnalyticsListener.EventTime, n: Int, ms: Long) { dropped += n }
        })
        if (android.util.Log.isLoggable("Parda", android.util.Log.DEBUG)) {
            player.addAnalyticsListener(androidx.media3.exoplayer.util.EventLogger())
        }
        load(start)
        player.playWhenReady = true
    }

    private fun defaultSub(): String {
        val want = store.subLanguage
        if (want.isEmpty()) return "off"
        return m.subs.find { languageCode(it.language) == want && !it.forced }?.let { "in${it.index}" }
            ?: m.side.find { languageCode(it.language) == want }?.let { "side${it.n}" }
            ?: "off"
    }

    /** Disc-style subtitles can't be shown in lower qualities, so use a text track in the same language there. */
    val shownSub: String
        get() {
            if (quality == ORIGINAL || subChoices.find { it.first == sub }?.third != false) return sub
            val lang = languageCode(m.subs.find { "in${it.index}" == sub }?.language)
            return m.subs.find { it.text && !it.forced && languageCode(it.language) == lang }?.let { "in${it.index}" }
                ?: "off"
        }

    private fun load(at: Long) {
        val lower = quality != ORIGINAL
        val files = m.side.map { s ->
            Triple("side${s.n}", "/subs/${m.id}/side/${s.n}", when (s.format) {
                "vtt" -> MimeTypes.TEXT_VTT
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                else -> MimeTypes.APPLICATION_SUBRIP
            })
        } + if (lower) {
            m.subs.filter { it.text }.map { Triple("in${it.index}", "/subs/${m.id}/${it.index}", MimeTypes.TEXT_VTT) }
        } else {
            emptyList()
        }
        val item = MediaItem.Builder()
            .setMediaMetadata(MediaMetadata.Builder().setTitle(m.title).build())
            .setSubtitleConfigurations(files.map { (id, path, mime) ->
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(m.host.url(path))).setId(id).setMimeType(mime).build()
            })
        if (lower) {
            item
                .setUri(m.host.url("/convert/${m.id}/$quality/${m.audio.getOrNull(audio)?.index ?: 0}/index.m3u8"))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
        } else {
            item.setUri(m.host.url("/stream/${m.id}"))
        }
        lastSeek = System.currentTimeMillis()
        player.setMediaItem(item.build(), at)
        player.prepare()
    }

    private fun pickTracks(t: Tracks) {
        if (t.isEmpty) return
        // Groups arrive sorted by decoder, not by their order in the file, so put them back in file order first.
        val loaded = { g: Tracks.Group -> g.getTrackFormat(0).id.orEmpty().substringAfterLast(':') }
        val ordered = t.groups.sortedBy { loaded(it).toIntOrNull() ?: Int.MAX_VALUE }
        val b = player.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (quality == ORIGINAL) {
            ordered.filter { it.type == C.TRACK_TYPE_AUDIO }.getOrNull(audio)?.let {
                b.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, 0))
            }
        }
        val text = ordered.filter { it.type == C.TRACK_TYPE_TEXT }
        val want = shownSub
        // Subtitles inside the file arrive under other names, so those are found by their place in the list.
        val unnamed = text.filter { !loaded(it).startsWith("side") && !loaded(it).startsWith("in") }
        val wanted = text.find { loaded(it) == want }
            ?: unnamed.getOrNull(m.subs.indexOfFirst { "in${it.index}" == want })
        b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, wanted == null)
        wanted?.let { b.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, 0)) }
        val p = b.build()
        if (p != player.trackSelectionParameters) player.trackSelectionParameters = p
    }

    fun chooseAudio(i: Int) {
        if (i == audio) return
        audio = i
        languageCode(m.audio[i].language)?.let { store.audioLanguage = it }
        store.saveTracks(m, audio, sub)
        if (quality == ORIGINAL) pickTracks(player.currentTracks) else load(player.currentPosition)
    }

    fun chooseSub(id: String) {
        sub = id
        val lang = m.subs.find { "in${it.index}" == id }?.language ?: m.side.find { "side${it.n}" == id }?.language
        store.subLanguage = if (id == "off") "" else languageCode(lang) ?: ""
        store.saveTracks(m, audio, sub)
        pickTracks(player.currentTracks)
    }

    fun chooseQuality(q: String) {
        if (q == quality) return
        val at = player.currentPosition
        quality = q
        problem = null
        hint = null
        load(at)
        player.play()
    }

    fun chooseSpeed(v: Float) {
        speed = v
        player.setPlaybackSpeed(v)
    }

    fun chooseSleep(minutes: Int?, label: String?) {
        sleepJob?.cancel()
        sleep = label
        if (minutes != null) {
            sleepJob = scope.launch {
                delay(minutes * 60_000L)
                player.pause()
                save()
                ended = true
            }
        }
    }

    fun toggle() { if (player.playWhenReady) player.pause() else player.play() }

    /** Each press moves 10 seconds; holding the button moves faster. The jump happens once you let go. */
    fun nudge(direction: Int, held: Int) {
        val step = when {
            held > 30 -> 120_000L
            held > 14 -> 60_000L
            held > 4 -> 30_000L
            else -> 10_000L
        }
        jump(
            ((pending ?: player.currentPosition) + direction * step).coerceIn(0, (duration - 3000).coerceAtLeast(0)),
            550,
        )
    }

    fun jump(to: Long, wait: Long = 0) {
        pending = to
        seekJob?.cancel()
        seekJob = scope.launch {
            delay(wait)
            lastSeek = System.currentTimeMillis()
            player.seekTo(to)
            position = to
            pending = null
        }
    }

    private fun struggled() {
        val now = System.currentTimeMillis()
        stalls += now
        while (stalls.isNotEmpty() && now - stalls.first() > 180_000) stalls.removeFirst()
        val next = nextLower() ?: return
        if (stalls.size >= 3) {
            hint = "The Wi-Fi can’t keep up. Try $next under Quality."
            stalls.clear()
            scope.launch {
                delay(9000)
                hint = null
            }
        }
    }

    /** The next quality below this one, if there is one. */
    fun nextLower(): String? = m.lower.getOrNull(if (quality == ORIGINAL) 0 else m.lower.indexOf(quality) + 1)

    private fun failed(e: PlaybackException) {
        val network = e.errorCode in 2000..2999 && e.errorCode != PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        if (network && retries < 12) {
            retries++
            reconnecting = true
            scope.launch {
                delay(if (retries == 1) 500 else 3000)
                player.prepare()
            }
            return
        }
        reconnecting = false
        canLower = !network && nextLower() != null
        problem = if (network) {
            "Lost the connection to ${m.host.name}. Check that it’s awake and Parda is open."
        } else {
            val reason = e.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')
            "This TV couldn’t play the film in this quality. ($reason)"
        }
    }

    fun tryAgain() {
        retries = 0
        problem = null
        load(position)
        player.play()
    }

    fun save() {
        val p = pending ?: player.currentPosition
        if (started && !ended && problem == null && p > 0) store.savePosition(m, p, duration)
    }

    fun tick() {
        if (player.playbackState == Player.STATE_READY) position = player.currentPosition
        buffered = player.bufferedPosition
    }

    // A 24 fps film moves unevenly on a 60 Hz screen, so ask the TV for a refresh rate that fits, if it has one.
    @Suppress("DEPRECATION")
    private val screen = activity.windowManager.defaultDisplay
    private val usual = screen.mode.refreshRate

    private fun fits(rate: Float): Boolean {
        val r = rate / m.fps
        return r > .99 && abs(r - r.roundToInt()) < .004 * r
    }

    private fun fitting() = if (m.fps <= 0) {
        null
    } else {
        screen.supportedModes
            .filter {
                it.physicalWidth == screen.mode.physicalWidth &&
                    it.physicalHeight == screen.mode.physicalHeight &&
                    fits(it.refreshRate)
            }
            .maxByOrNull { it.refreshRate }
    }

    /** Only worth offering when the usual rate doesn't fit this film and another one does. */
    fun frameModes(): Boolean = m.fps > 0 && !fits(usual) && fitting() != null

    fun applyFrames(on: Boolean) {
        activity.window.attributes = activity.window.attributes.apply {
            preferredDisplayModeId = (if (on && frameModes()) fitting() else null)?.modeId ?: 0
        }
    }

    fun release() {
        save()
        applyFrames(false)
        sleepJob?.cancel()
        seekJob?.cancel()
        media.release()
        player.release()
    }
}

@Composable
fun Player(m: Movie, from: Long, store: Store, onCovered: () -> Unit, exit: () -> Unit) {
    val activity = LocalContext.current as Activity
    val scope = rememberCoroutineScope()
    val s = remember { Session(activity, m, from, store, scope) }
    val sheets = remember { Sheets(activity.applicationContext, m, scope) }
    var layer by remember { mutableStateOf(Layer.None) }
    var cameFrom by remember { mutableStateOf(Layer.None) }
    var info by remember { mutableStateOf(false) }
    var touched by remember { mutableIntStateOf(0) }
    var subSize by remember { mutableStateOf(store.subSize) }
    var subLook by remember { mutableStateOf(store.subLook) }
    var matchFrames by remember { mutableStateOf(store.matchFrames) }
    val root = remember { FocusRequester() }
    val open = remember { Animatable(0f) }
    val dark = remember { Animatable(0f) }
    var covered by remember { mutableStateOf(false) }

    // The room goes dark first. The film is only put on screen behind the closed curtain, so nothing flashes.
    LaunchedEffect(Unit) {
        dark.animateTo(1f, tween(300, easing = LinearOutSlowInEasing))
        covered = true
        onCovered()
    }
    LaunchedEffect(Unit) {
        s.applyFrames(matchFrames)
        while (true) {
            s.tick()
            delay(250)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            if (s.playing) s.save()
        }
    }
    LaunchedEffect(s.started && covered) {
        if (s.started && covered) open.animateTo(1f, tween(1500, easing = CubicBezierEasing(.45f, 0f, .2f, 1f)))
    }
    LaunchedEffect(s.ended) { if (s.ended) exit() }
    // While you move along the film, the old subtitle makes way for the preview.
    var moving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        snapshotFlow { s.pending != null }.collectLatest {
            if (it) {
                moving = true
            } else {
                delay(300)
                moving = false
            }
        }
    }
    LaunchedEffect(layer, touched, s.playing) {
        if (layer == Layer.Bar && s.playing && s.pending == null) {
            delay(5000)
            layer = Layer.None
        }
    }
    LaunchedEffect(layer, s.problem) {
        if (layer == Layer.None) {
            cameFrom = Layer.None
            if (s.problem == null) runCatching { root.requestFocus() }
        }
    }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) {
                s.save()
                s.player.pause()
                if (layer == Layer.None) layer = Layer.Bar
            }
        }
        owner.lifecycle.addObserver(o)
        onDispose {
            owner.lifecycle.removeObserver(o)
            s.release()
        }
    }
    val back = {
        when (layer) {
            Layer.None -> {
                s.save()
                exit()
            }
            Layer.Bar -> layer = Layer.None
            Layer.Speed, Layer.Picture, Layer.Sleep, Layer.Chapters -> layer = Layer.More
            Layer.SubStyle -> layer = Layer.Subtitles
            else -> {
                cameFrom = layer
                layer = Layer.Bar
            }
        }
    }
    androidx.activity.compose.BackHandler { back() }

    Box(
        Modifier.fillMaxSize().focusRequester(root).onPreviewKeyEvent { e ->
            val k = e.nativeKeyEvent
            val down = k.action == KeyEvent.ACTION_DOWN
            touched++
            when (k.keyCode) {
                // Handled here because Compose would spend the first press on moving the focus outwards.
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    if (down && k.repeatCount == 0) back()
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                    if (down && k.repeatCount == 0) {
                        s.toggle()
                        if (layer == Layer.None) layer = Layer.Bar
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    if (down) s.player.play()
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (down) {
                        s.player.pause()
                        if (layer == Layer.None) layer = Layer.Bar
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_STOP -> {
                    if (down) {
                        s.save()
                        exit()
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    if (down) {
                        if (layer == Layer.None) layer = Layer.Bar
                        s.nudge(if (k.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) -1 else 1, k.repeatCount)
                    }
                    true
                }
                KeyEvent.KEYCODE_CAPTIONS -> {
                    if (down) layer = Layer.Subtitles
                    true
                }
                KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> {
                    if (down) layer = Layer.Audio
                    true
                }
                KeyEvent.KEYCODE_INFO -> {
                    if (down) info = !info
                    true
                }
                else -> if (layer != Layer.None || s.problem != null) false else when (k.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (down && k.repeatCount == 0) {
                            s.toggle()
                            cameFrom = Layer.None
                            layer = Layer.Bar
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (down) {
                            cameFrom = Layer.None
                            layer = Layer.Bar
                            s.nudge(if (k.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1, k.repeatCount)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (down) {
                            cameFrom = Layer.None
                            layer = Layer.Bar
                        }
                        true
                    }
                    else -> false
                }
            }
        }.focusable()
    ) {
        if (covered) {
            AndroidView(
                { c ->
                    PlayerView(c).apply {
                        useController = false
                        player = s.player
                        keepScreenOn = true
                        isFocusable = false
                        descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                    }
                },
                Modifier.fillMaxSize().background(Color.Black),
            ) { v ->
                v.resizeMode = when (s.picture) {
                    "Fill" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    "Stretch" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
                v.subtitleView?.apply {
                    visibility = if (moving) android.view.View.INVISIBLE else android.view.View.VISIBLE
                    setApplyEmbeddedFontSizes(false)
                    setApplyEmbeddedStyles(subLook == "As made")
                    setFractionalTextSize(when (subSize) {
                        "Small" -> .042f
                        "Large" -> .068f
                        "Extra large" -> .084f
                        else -> .054f
                    })
                    val face = ResourcesCompat.getFont(activity, R.font.mukta_medium) ?: Typeface.DEFAULT
                    val white = android.graphics.Color.WHITE
                    val clear = android.graphics.Color.TRANSPARENT
                    setStyle(when (subLook) {
                        "Dark box" -> CaptionStyleCompat(
                            white, 0xC0000000.toInt(), clear, CaptionStyleCompat.EDGE_TYPE_NONE, white, face
                        )
                        "Yellow" -> CaptionStyleCompat(
                            0xFFFFE066.toInt(),
                            clear,
                            clear,
                            CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                            0xFF000000.toInt(),
                            face,
                        )
                        else -> CaptionStyleCompat(
                            white, clear, clear, CaptionStyleCompat.EDGE_TYPE_OUTLINE, 0xFF000000.toInt(), face
                        )
                    })
                    setBottomPaddingFraction(if (layer == Layer.Bar) .3f else .07f)
                    // Subtitles move beside an open panel, and a sample stands in when nobody is speaking.
                    val aside = if (layer == Layer.None || layer == Layer.Bar) 0f else resources.displayMetrics.density
                    setPadding((28 * aside).toInt(), 0, (422 * aside).toInt(), 0)
                    val now = s.player.currentCues.cues
                    setCues(
                        if (layer == Layer.SubStyle && now.isEmpty()) {
                            listOf(
                                androidx.media3.common.text.Cue.Builder().setText("Subtitles look like this").build()
                            )
                        } else {
                            now
                        }
                    )
                }
            }
        }
        if (open.value < 1f) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                alpha = dark.value
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }) {
                Curtain({ open.value })
                if (s.problem == null) {
                    Column(
                        Modifier.align(Alignment.Center).graphicsLayer {
                            alpha = (1 - open.value * 7).coerceAtLeast(0f)
                        },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Title(m.title, listOf(60f, 50f, 42f), 800.dp, align = TextAlign.Center)
                        Spacer(Modifier.height(30.dp))
                        Waiting()
                    }
                }
            }
        }
        // the curtain has its own loader until it is fully open
        var slow by remember { mutableStateOf(false) }
        val drawn by remember { derivedStateOf { open.value >= 1f } }
        val busy = s.waiting || s.reconnecting
        LaunchedEffect(busy) {
            slow = false
            if (busy) {
                delay(500)
                slow = true
            }
        }
        Fade(slow && drawn && s.problem == null, Modifier.align(Alignment.Center)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Waiting()
                if (s.reconnecting) T("Reconnecting to ${m.host.name}…", 17f, modifier = Modifier.padding(top = 16.dp))
            }
        }

        val bar = layer == Layer.Bar && s.problem == null
        Fade(bar) {
            Bar(s, sheets, bar, cameFrom) {
                cameFrom = it
                layer = it
            }
        }
        val pick: (Layer) -> Unit = { layer = it }
        Panel(layer) { l ->
            when (l) {
                Layer.Audio -> {
                    val names = numbered(m.audio.map { languageName(it.language) ?: it.title ?: "Audio" })
                    "Audio" to m.audio.mapIndexed { i, a ->
                        Option(names[i], soundName(a), i == s.audio) { s.chooseAudio(i) }
                    }
                }
                Layer.Subtitles -> "Subtitles" to listOf(
                    Option("Off", picked = s.shownSub == "off") { s.chooseSub("off") }
                ) + s.subChoices.map { (id, label, text) ->
                    Option(
                        label,
                        if (text) {
                            null
                        } else if (s.quality != ORIGINAL) {
                            "Only in original quality"
                        } else {
                            "From the disc, so size and style can’t change"
                        },
                        s.shownSub == id,
                    ) { s.chooseSub(id) }
                } + Option("Size and style", "$subSize, ${subLook.lowercase()}", apart = true) { pick(Layer.SubStyle) }
                Layer.SubStyle -> "Size and style" to listOf("Small", "Medium", "Large", "Extra large").map { n ->
                    Option(n, picked = n == subSize) {
                        subSize = n
                        store.subSize = n
                    }
                } + listOf("Outline", "Dark box", "Yellow", "As made").map { n ->
                    Option(n, picked = n == subLook, apart = n == "Outline") {
                        subLook = n
                        store.subLook = n
                    }
                }
                Layer.Quality -> "Quality" to listOf(Option(
                    "$ORIGINAL, ${m.quality}",
                    "Best picture. Needs about ${(m.bitrate / 1e6).roundToInt().coerceAtLeast(1)} Mbps",
                    s.quality == ORIGINAL,
                ) { s.chooseQuality(ORIGINAL) }) + m.lower.map { q ->
                    Option(q, "Needs about ${mapOf("1080p" to 10, "720p" to 5, "480p" to 2)[q]} Mbps", s.quality == q) {
                        s.chooseQuality(q)
                    }
                }
                Layer.More -> "More" to buildList {
                    add(Option("Speed", if (s.speed == 1f) "Normal" else "${s.speed}×") { pick(Layer.Speed) })
                    add(Option("Picture size", s.picture) { pick(Layer.Picture) })
                    add(Option("Sleep timer", s.sleep ?: "Off") { pick(Layer.Sleep) })
                    if (m.chapters.size > 1) {
                        add(Option("Chapters", "${m.chapters.size} chapters") { pick(Layer.Chapters) })
                    }
                    if (s.frameModes()) {
                        add(Option(
                            "Match film motion",
                            if (matchFrames) {
                                "On. The screen may blink when a film starts."
                            } else {
                                "Off. Try this if camera moves look uneven."
                            },
                            matchFrames,
                        ) {
                            matchFrames = !matchFrames
                            store.matchFrames = matchFrames
                            s.applyFrames(matchFrames)
                        })
                    }
                    add(Option("Playback details", if (info) "Showing" else "Hidden", info) { info = !info })
                }
                Layer.Speed -> "Speed" to listOf(.75f, 1f, 1.25f, 1.5f, 2f).map { v ->
                    Option(if (v == 1f) "Normal" else "$v×", picked = v == s.speed) { s.chooseSpeed(v) }
                }
                Layer.Picture -> "Picture size" to listOf(
                    "Fit" to "Shows the whole picture",
                    "Fill" to "Removes black bars by cropping the edges",
                    "Stretch" to "Fills the screen, shapes may look wide",
                ).map { (n, d) -> Option(n, d, n == s.picture) { s.picture = n } }
                Layer.Sleep -> "Sleep timer" to listOf(
                    Option("Off", picked = s.sleep == null) { s.chooseSleep(null, null) }
                ) + listOf(15, 30, 45, 60, 90).map { n ->
                    Option("$n minutes", picked = s.sleep == "$n minutes") { s.chooseSleep(n, "$n minutes") }
                }
                Layer.Chapters -> "Chapters" to m.chapters.mapIndexed { i, c ->
                    Option(
                        c.title ?: "Chapter ${i + 1}",
                        clock(c.startMs),
                        s.position >= c.startMs &&
                            s.position < (m.chapters.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE),
                    ) { s.jump(c.startMs) }
                }
                else -> null
            }
        }
        Fade(info, Modifier.align(Alignment.TopStart).padding(start = EdgeX, top = 104.dp)) { Details(s) }
        Fade(
            s.hint != null && (layer == Layer.None || bar),
            Modifier.align(Alignment.TopCenter).padding(top = if (bar) 92.dp else 28.dp),
        ) {
            val last = remember { arrayOf("") }
            s.hint?.let { last[0] = it }
            Box(Modifier.sheet(23.dp).padding(horizontal = 22.dp, vertical = 11.dp)) { T(last[0], 16f) }
        }
        s.problem?.let { p ->
            val f = remember { FocusRequester() }
            LaunchedEffect(p) {
                delay(60)
                runCatching { f.requestFocus() }
            }
            Box(Modifier.fillMaxSize().background(Night.copy(alpha = .93f)), contentAlignment = Alignment.CenterStart) {
                Column(Modifier.padding(start = EdgeX).width(660.dp)) {
                    T("The film stopped", 56f, font = Wide)
                    T(p, 18f, Haze, modifier = Modifier.padding(top = 12.dp, bottom = 28.dp))
                    Lit {
                        Row(horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                            val low = s.nextLower().takeIf { s.canLower }
                            if (low != null) {
                                Press("Watch in $low", Modifier.focusRequester(f), Icons.screen) {
                                    s.chooseQuality(low)
                                }
                            }
                            Press("Try again", if (low == null) Modifier.focusRequester(f) else Modifier, Icons.again) {
                                s.tryAgain()
                            }
                            Press("Go back", icon = Icons.back) { exit() }
                        }
                    }
                }
            }
        }
    }
}

/** A dark sheet that floats over the film, with a thin line of light along its top edge. */
private fun Modifier.sheet(corner: androidx.compose.ui.unit.Dp) = drawBehind {
    val r = CornerRadius(corner.toPx())
    val line = 1.dp.toPx()
    drawRoundRect(Color(0xF50C1427), cornerRadius = r)
    drawRoundRect(
        Brush.verticalGradient(
            listOf(Color(0x40D6E4FF), Color(0x0FD6E4FF)), 0f, 160.dp.toPx().coerceAtMost(size.height)
        ),
        Offset(line / 2, line / 2),
        Size(size.width - line, size.height - line),
        r,
        style = Stroke(line),
    )
}

@Composable
private fun Bar(s: Session, sheets: Sheets, active: Boolean, cameFrom: Layer, go: (Layer) -> Unit) {
    val m = s.m
    val seek = remember { FocusRequester() }
    val buttons = remember {
        mapOf(
            Layer.Audio to FocusRequester(),
            Layer.Subtitles to FocusRequester(),
            Layer.Quality to FocusRequester(),
            Layer.More to FocusRequester(),
        )
    }
    LaunchedEffect(active) {
        if (active) {
            delay(30)
            runCatching { (buttons[cameFrom] ?: seek).requestFocus() }
        }
    }
    Box(Modifier.fillMaxSize()) {
        // Night only where words sit, so most of the film stays clear.
        Box(
            Modifier.fillMaxWidth().height(130.dp).background(
                Brush.verticalGradient(
                    0f to Night.copy(alpha = .82f), .55f to Night.copy(alpha = .36f), 1f to Color.Transparent
                )
            )
        )
        Box(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().height(300.dp).background(
                Brush.verticalGradient(
                    0f to Color.Transparent, .5f to Night.copy(alpha = .6f), 1f to Night.copy(alpha = .97f)
                )
            )
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = EdgeX, vertical = 26.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T(m.title, 30f, font = Wide, lines = 1, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(30.dp))
            Column(horizontalAlignment = Alignment.End) {
                Clock()
                Clock(((m.durationMs - s.position) / s.speed).toLong(), "Ends at ", 14f, Haze)
            }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(bottom = 26.dp).fillMaxWidth()) {
            Box(Modifier.padding(horizontal = EdgeX)) { SeekBar(s, sheets, seek) }
            // Pulled out a little, so icons and words line up with the bar above.
            Lit(Modifier.padding(start = EdgeX - 17.dp, end = EdgeX - 21.dp, top = 14.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Press(
                        if (s.wantsPlay) "Pause" else "Play",
                        icon = if (s.wantsPlay) Icons.pause else Icons.play,
                        bare = true,
                    ) { s.toggle() }
                    Press("Start over", icon = Icons.again, bare = true) { s.jump(0) }
                    Spacer(Modifier.weight(1f))
                    if (m.audio.isNotEmpty()) {
                        Press(
                            "Audio",
                            Modifier.focusRequester(buttons[Layer.Audio]!!),
                            Icons.sound,
                            languageName(m.audio[s.audio].language) ?: "Track ${s.audio + 1}",
                            bare = true,
                        ) { go(Layer.Audio) }
                    }
                    Press(
                        "Subtitles",
                        Modifier.focusRequester(buttons[Layer.Subtitles]!!),
                        Icons.words,
                        s.subChoices.find { it.first == s.shownSub }?.second
                            ?: if (s.subChoices.isEmpty()) "None" else "Off",
                        bare = true,
                    ) { go(Layer.Subtitles) }
                    Press(
                        "Quality",
                        Modifier.focusRequester(buttons[Layer.Quality]!!),
                        Icons.screen,
                        if (s.quality == ORIGINAL) m.quality else s.quality,
                        bare = true,
                    ) { go(Layer.Quality) }
                    Press("More", Modifier.focusRequester(buttons[Layer.More]!!), Icons.more, bare = true) {
                        go(Layer.More)
                    }
                }
            }
        }
    }
}

@Composable
private fun SeekBar(s: Session, sheets: Sheets, focus: FocusRequester) {
    // ready before you start moving
    LaunchedEffect(Unit) {
        delay(450)
        sheets.want(sheets.index(s.pending ?: s.position) / sheets.per)
    }
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val mover = LocalMover.current
    val lit = remember { Glide(0f, 22f) }
    LaunchedEffect(focused) { mover.send(lit, if (focused) 1f else 0f) }
    val total = s.duration.coerceAtLeast(1)
    // whole seconds, so words are only redrawn when they change
    val at by remember { derivedStateOf { (s.pending ?: s.position) / 1000 * 1000 } }
    val breaks = remember {
        s.m.chapters.map { it.startMs.toFloat() / total }.filter { it > .002f && it < .998f }.let {
            if (it.size > 40) emptyList() else it
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val full = maxWidth
        Column {
            Box(Modifier.fillMaxWidth().height(156.dp)) {
                Fade(
                    s.pending != null,
                    Modifier
                        .align(Alignment.BottomStart)
                        .offset {
                            IntOffset(
                                within((full * (at.toFloat() / total) - 112.dp).toPx(), 0f, (full - 224.dp).toPx())
                                    .roundToInt(),
                                0,
                            )
                        }
                        .padding(bottom = 6.dp),
                ) { Preview(s.m, sheets, at) }
            }
            Canvas(Modifier.fillMaxWidth().height(24.dp).focusRequester(focus).onPreviewKeyEvent { e ->
                val k = e.nativeKeyEvent
                when (k.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (k.action == KeyEvent.ACTION_DOWN) {
                            s.nudge(if (k.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1, k.repeatCount)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> true
                    else -> false
                }
            }.clickable(source, null) { s.toggle() }) {
                val on = lit.value
                val h = (3f + 2f * on).dp.toPx()
                val y = (size.height - h) / 2
                val r = CornerRadius(h / 2)
                val cut = 1.5.dp.toPx()
                val here = size.width * ((s.pending ?: s.position).toFloat() / total).coerceIn(0f, 1f)
                val ready = size.width * (s.buffered.toFloat() / total).coerceIn(0f, 1f)
                // One piece per chapter, with a small gap between them.
                var a = 0f
                for (i in 0..breaks.size) {
                    val end = breaks.getOrNull(i)?.let { it * size.width } ?: size.width
                    val x0 = a + if (i == 0) 0f else cut
                    val x1 = end - if (i == breaks.size) 0f else cut
                    fun piece(to: Float, alpha: Float) {
                        val e = min(x1, to)
                        if (e > x0) drawRoundRect(Moon, Offset(x0, y), Size(e - x0, h), r, alpha = alpha)
                    }
                    piece(x1, .22f)
                    piece(ready, .24f)
                    piece(here, 1f)
                    a = end
                }
                // Your place: a small upright bar of light.
                val kh = h + 17.dp.toPx() * on
                val kw = 4.dp.toPx()
                if (on > .02f) {
                    drawRoundRect(
                        Color.White,
                        Offset(within(here - kw / 2, 0f, size.width - kw), (size.height - kh) / 2),
                        Size(kw, kh),
                        CornerRadius(kw / 2),
                        alpha = on,
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                T(clock(at), 15f, weight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                T(clock(total - at) + " left", 15f, Haze)
            }
        }
    }
}

/** The little pictures for the seek bar. They come in sheets of 100, one picture every 10 seconds. */
private class Sheets(
    private val context: android.content.Context,
    private val m: Movie,
    private val scope: CoroutineScope,
) {
    private var sheet by mutableStateOf<Pair<Int, Bitmap>?>(null)
    private var asked = -1
    private var job: Job? = null
    val ready get() = sheet?.first
    val per = m.thumbs?.let { it.columns * it.rows } ?: 100
    fun index(at: Long) = m.thumbs?.let { (at / 1000 / it.every).toInt() } ?: 0

    /** Cuts out one picture. The whole sheet is too big to hand to the graphics chip without a stutter. */
    fun picture(i: Int): Bitmap? {
        val t = m.thumbs ?: return null
        val b = sheet?.takeIf { it.first == i / per }?.second ?: return null
        val x = i % per % t.columns * t.width
        val y = i % per / t.columns * t.height
        return if (x + t.width <= b.width && y + t.height <= b.height) Bitmap
            .createBitmap(b, x, y, t.width, t.height) else null
    }

    /** Loads one sheet at a time, in the background. */
    fun want(n: Int) {
        if (m.thumbs == null || n == asked) return
        asked = n
        job?.cancel()
        job = scope.launch {
            val r = SingletonImageLoader.get(context).execute(
                ImageRequest.Builder(context)
                    .data(m.host.url("/image/${m.id}/thumbs-$n"))
                    .size(coil3.size.Size.ORIGINAL)
                    .allowHardware(false)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build()
            )
            if (r is SuccessResult) sheet = n to r.image.toBitmap() else asked = -1
        }
    }
}

@Composable
private fun Preview(m: Movie, sheets: Sheets, at: Long) {
    val t = m.thumbs
    val chapter = m.chapters.lastOrNull { it.startMs <= at }?.title
    val i = sheets.index(at)
    val n = i / sheets.per
    LaunchedEffect(n) { sheets.want(n) }
    Column(Modifier.width(224.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val b = remember(i, sheets.ready) { sheets.picture(i) }
        if (t != null) {
            Canvas(
                Modifier.size(224.dp, (224f * t.height / t.width).coerceAtMost(126f).dp).clip(RoundedCornerShape(9.dp))
            ) {
                if (b != null) {
                    drawImage(b.asImageBitmap(), dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                } else {
                    drawRect(Dusk)
                }
            }
        }
        T(
            chapter?.let { "$it, ${clock(at)}" } ?: clock(at),
            15f,
            weight = FontWeight.Medium,
            lines = 1,
            modifier = Modifier.padding(top = 5.dp),
        )
    }
}

/** The sheet of choices on the right. It stays in place while you move between its pages. */
@Composable
private fun Panel(layer: Layer, page: @Composable (Layer) -> Pair<String, List<Option>>?) {
    val show = layer != Layer.None && layer != Layer.Bar
    val last = remember { arrayOf(Layer.None) }
    if (show) last[0] = layer
    // the line to return to when you come back from a page further in
    val spots = remember { HashMap<Layer, Int>() }
    if (!show) spots.clear()
    val a = remember { Animatable(0f) }
    var alive by remember { mutableStateOf(false) }
    LaunchedEffect(show) {
        if (show) {
            alive = true
            a.animateTo(1f, tween(280, easing = CubicBezierEasing(.2f, .8f, .2f, 1f)))
        } else {
            a.animateTo(0f, tween(170))
            alive = false
        }
    }
    if (!show && !alive) return
    Box(
        Modifier.fillMaxSize().focusProperties { canFocus = show }.graphicsLayer {
            alpha = a.value
            translationX = (1 - a.value) * 44.dp.toPx()
            compositingStrategy = CompositingStrategy.ModulateAlpha
        },
        contentAlignment = Alignment.BottomEnd,
    ) {
        Box(
            Modifier
                .padding(22.dp)
                .width(372.dp)
                .sheet(18.dp)
                .animateContentSize(spring(1f, 500f), Alignment.BottomStart)
        ) {
            key(last[0]) {
                page(last[0])?.let { (title, options) ->
                    Choices(title, options, spots[last[0]]) { spots[last[0]] = it }
                }
            }
        }
    }
}

@Composable
private fun Choices(title: String, options: List<Option>, from: Int?, chose: (Int) -> Unit) {
    val focus = remember { FocusRequester() }
    val start = remember { (from ?: options.indexOfFirst { it.picked }).coerceIn(0, options.lastIndex) }
    val mover = LocalMover.current
    val a = remember { Glide(0f, 15f).also { mover.send(it, 1f) } }
    LaunchedEffect(Unit) {
        withFrameNanos {}
        runCatching { focus.requestFocus() }
    }
    Column(Modifier.fillMaxWidth().heightIn(max = 496.dp).graphicsLayer {
        alpha = a.value
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }) {
        T(title, 32f, font = Wide, modifier = Modifier.padding(start = 28.dp, top = 24.dp, bottom = 12.dp))
        val scroll = rememberScrollState()
        val near = with(LocalDensity.current) { 58.dp.toPx() }
        val calm = remember {
            object : BringIntoViewSpec { // keeps the line you are on away from the faded ends
                override fun calculateScrollDistance(
                    offset: Float,
                    size: Float,
                    containerSize: Float,
                ) = if (offset < near) offset - near else (offset + size - (containerSize - near)).coerceAtLeast(0f)
            }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides calm) {
            Box(Modifier.fillMaxWidth().clipToBounds().drawWithContent {
                // Long lists fade out where there is more to see. Kept inside the sheet's edge and round corners.
                drawContent()
                val h = 46.dp.toPx()
                val sheet = Color(0xFF0C1427)
                val gone = sheet.copy(alpha = 0f)
                val edge = 1.5.dp.toPx()
                val r = 16.5.dp.toPx()
                val w = size.width - 2 * edge
                if (scroll.canScrollForward) {
                    drawRoundRect(
                        Brush.verticalGradient(listOf(gone, sheet), size.height - h, size.height - 6.dp.toPx()),
                        Offset(edge, size.height - h - r),
                        Size(w, h + r - edge),
                        CornerRadius(r),
                    )
                }
                if (scroll.canScrollBackward) {
                    drawRect(
                        Brush.verticalGradient(listOf(sheet, gone), 0f, h * .6f), Offset(edge, 0f), Size(w, h * .6f)
                    )
                }
            }.verticalScroll(scroll).padding(start = 10.dp, end = 10.dp, bottom = 14.dp)) {
                Lit(corner = 12.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        options.forEachIndexed { i, o ->
                            if (o.apart) Spacer(Modifier.height(12.dp))
                            Pick(
                                o.label,
                                if (i == start) Modifier.focusRequester(focus) else Modifier,
                                o.detail,
                                o.picked,
                            ) {
                                chose(i)
                                o.act()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Details(s: Session) {
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            tick++
        }
    }
    tick
    val v = s.player.videoFormat
    val a = s.player.audioFormat
    val by = if (s.decoder.startsWith("ff", true)) "software" else "TV hardware"
    val language = languageName(a?.language)?.let { "$it, " } ?: ""
    Column(Modifier.sheet(14.dp).padding(20.dp, 14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        listOf(
            "Picture" to "${v?.width ?: "?"} × ${v?.height ?: "?"}, ${s.m.fps} fps${s.m.hdr?.let { ", $it" } ?: ""}",
            "Video" to "${v?.sampleMimeType?.substringAfter('/') ?: "?"}, $by (${s.decoder})",
            "Audio" to "$language${a?.sampleMimeType?.substringAfter('/') ?: "?"}, ${a?.channelCount ?: "?"} channels",
            "Loaded ahead" to "${((s.buffered - s.position) / 1000).coerceAtLeast(0)} seconds",
            "Dropped frames" to "${s.dropped}",
        ).forEach { (k, x) ->
            Row {
                T(k, 14f, Haze, modifier = Modifier.width(126.dp))
                T(x, 14f)
            }
        }
    }
}
