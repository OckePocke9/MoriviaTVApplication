package com.morivia.tv.data

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A sound or subtitle track as mpv lists it. */
data class MpvTrack(
    val id: Int,
    val type: String,
    val language: String?,
    val title: String?,
    val codec: String?,
    val channels: Int,
    val selected: Boolean,
    /** Added from outside the video, such as an add-on's subtitle file. */
    val external: Boolean,
    val forced: Boolean,
    /** The video marks it as the one to show when nothing else is asked for. */
    val default: Boolean = false,
)

/** Where playback is, read a couple of times a second. */
data class MpvState(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val paused: Boolean = false,
    val buffering: Boolean = true,
    val ended: Boolean = false,
    val frameRate: Float = 0f,
    val aspect: Float = 0f,
    val height: Int = 0,
    val hdr: Boolean = false,
)

/**
 * One reading of mpv. [garbledAv1] is AV1 decoded by the TV into a copy: some TVs hand that copy
 * over in a form mpv reads as 8-bit, which turns 10-bit pictures into green stripes.
 */
class MpvSnapshot(val state: MpvState, val tracks: List<MpvTrack>, val chapters: List<Chapter>, val video: String?, val garbledAv1: Boolean = false)

/** What the viewer's profile asks of the engine. */
class MpvOptions(
    val decoding: String = "auto",
    val headers: Map<String, String>,
    val startMs: Long,
    val audioLanguage: String?,
    val subtitleLanguages: List<String>,
    val subtitlesOff: Boolean,
    val downmix: Boolean,
    /**
     * The Dolby formats that go out undecoded: "ac3", "eac3" (Atmos too), both comma-separated, or empty.
     * Only those the TV's sound output takes are listed, since mpv waits for ever on one it turns down.
     */
    val passthrough: String = "",
    val maxChannels: Int,
    val subtitleScale: Float,
    val subtitleColor: String,
    val subtitleBold: Boolean,
    /** A system font's family name, or null for mpv's own. */
    val subtitleFont: String?,
    val subtitleOutlineColor: String,
    val subtitleOutlineSize: Int,
    val subtitleBackColor: String,
    val subtitleShadow: Boolean,
    val subtitleBackground: Boolean,
    val subtitleRaise: Int,
    val slowSource: Boolean,
    /** Seconds to keep ready ahead, and the most memory that may take in MB. */
    val bufferSeconds: Int,
    val bufferMb: Int,
    /** Where [subtitleFont] is when it is not one of the TV's own. */
    val subtitleFontDir: String? = null,
    /**
     * Dolby Vision profile 5 for a screen without Dolby Vision: decoded by mpv itself, which keeps the
     * Dolby Vision metadata, and drawn by libplacebo (gpu-next), which turns it into normal colours.
     */
    val reshapeDolbyVision: Boolean = false,
    /** ASS/SSA keep their own look; otherwise the settings above are forced on them. */
    val assStyles: Boolean = true,
    /** Styled subtitles are drawn into the picture at the video's size. */
    val assIntoVideo: Boolean = false,
    /** Leave out what is written for those who cannot hear, such as [door slams]. */
    val hideSoundDescriptions: Boolean = false,
)

/**
 * The mpv playback engine, for files the standard player cannot handle. Normally the TV's own decoder draws
 * the picture straight onto the surface ([embedded]), and the screen draws the subtitle lines from [subtitleText]:
 * drawing through the graphics chip instead managed only about 16 pictures a second on the Google TV Streamer.
 * Picture subtitles and styled ASS subtitles need mpv to draw them, so for those the graphics chip is used.
 */
class MpvEngine(context: Context, private val url: String, options: MpvOptions) {
    private val mpv: MPVLib = checkNotNull(MPVLib.create(context.applicationContext))
    @Volatile private var released = false
    /** Where the profile wants subtitles, in percent of the screen's height from the top. */
    private val subtitlePosition = (100 - options.subtitleRaise * 6).coerceIn(50, 100)
    private var opened = false

    /** The video has shown its first picture. */
    @Volatile var started = false
        private set

    /** The video could not be opened or stopped with an error. */
    @Volatile var failed = false
        private set

    /** The TV's decoder can draw the picture: not when the profile turned hardware decoding off. */
    private val canEmbed = options.decoding != "off" && !options.reshapeDolbyVision

    /** libplacebo's renderer, which applies Dolby Vision metadata; only for [MpvOptions.reshapeDolbyVision]. */
    private val drawOut = if (options.reshapeDolbyVision) "gpu-next" else "gpu"

    /** Styled ASS subtitles keep their look only when mpv draws them. */
    private val styledAss = options.assStyles

    /** The decoder could not take this video, so the picture is drawn by the graphics chip for good. */
    @Volatile private var fellBack = false

    /** The TV's decoder draws the picture itself, and the screen draws [subtitleText] over it. */
    var embedded by mutableStateOf(canEmbed)
        private set

    /** The subtitle lines showing now, for the screen to draw while [embedded]. */
    var subtitleText by mutableStateOf("")
        private set

    private var mainLine = ""
    private var secondLine = ""

    /** When mpv saw that the video is an MP4 file and began reading what is in it; 0 until then. */
    @Volatile private var mp4Since = 0L

    /** mpv has read what is in the file: its tracks are known. */
    @Volatile private var loaded = false

    /**
     * mpv is taking long over what is in an MP4 file. One with some forty subtitle tracks kept the Streamer busy
     * for half a minute, where the standard player starts the same file within seconds.
     */
    val slowToOpen: Boolean
        get() = !loaded && !failed && mp4Since.let { it > 0L && SystemClock.elapsedRealtime() - it > SLOW_OPEN_MS }

    private val logObserver = object : MPVLib.LogObserver {
        override fun logMessage(prefix: String, level: Int, text: String) {
            if (mp4Since == 0L && text.startsWith(MP4_FOUND)) mp4Since = SystemClock.elapsedRealtime()
        }
    }

    private val observer = object : MPVLib.EventObserver {
        override fun event(eventId: Int) {
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> loaded = true
                MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                    started = true
                    failed = false
                }
            }
        }

        override fun eventEndFile(reason: Int, error: Int) {
            if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR) failed = true
        }

        override fun eventProperty(property: String, value: String) {
            when (property) {
                "sub-text" -> mainLine = value
                "secondary-sub-text" -> secondLine = value
                else -> return
            }
            subtitleText = listOf(secondLine, mainLine).map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        }
    }

    private fun videoOut() = if (embedded) EMBEDDED_OUT else drawOut

    /**
     * Whether mpv looks through the TV's fonts. It does so each time a subtitle track opens, which held the Streamer
     * up for over a second, long enough to break up the sound. So it looks only while it draws the subtitles itself;
     * the lines the screen draws need no fonts from it.
     */
    private fun fontSource() = if (embedded) "none" else "auto"

    init {
        val home = File(context.filesDir, "mpv").apply { mkdirs() }
        prepareFont(home)
        // What mpv's font search learns about the TV's fonts is kept here, so it reads them once and not every time.
        runCatching { android.system.Os.setenv("XDG_CACHE_HOME", context.cacheDir.path, true) }
        fun set(name: String, value: String) { mpv.setOptionString(name, value) }
        set("config", "yes")
        set("config-dir", home.path)
        set("gpu-shader-cache-dir", context.cacheDir.path)
        set("icc-cache-dir", context.cacheDir.path)
        set("profile", "fast")
        set("vo", videoOut())
        set("gpu-context", "android")
        set("opengl-es", "yes")
        // MPV falls back to software on its own for what the TV cannot decode, such as 10-bit H.264. The TV's decoder
        // hands its pictures straight on, never copied: copying every 4K picture cost the Streamer half its frames.
        set("hwdec", if (canEmbed) "mediacodec" else "no")
        set("ao", "audiotrack,opensles")
        set("audio-buffer", "0.5")
        set("force-window", "no")
        set("idle", "yes")
        set("keep-open", "yes")
        set("demuxer-max-bytes", "${options.bufferMb * 1024 * 1024}")
        set("cache-secs", options.bufferSeconds.toString())
        set("demuxer-max-back-bytes", "${32 * 1024 * 1024}")
        set("user-agent", MoriviaHttp.USER_AGENT)
        set("network-timeout", if (options.slowSource) "90" else "30")
        // Check servers' certificates against the ones the TV trusts.
        certificates(home)?.let { set("tls-ca-file", it.path) }
        set("tls-verify", "yes")
        options.audioLanguage?.let { set("alang", it) }
        if (options.subtitlesOff) {
            set("sid", "no")
        } else if (options.subtitleLanguages.isNotEmpty()) {
            set("slang", options.subtitleLanguages.joinToString(","))
            // Only the profile's languages turn on by themselves, never the video's own choice in some other language.
            set("subs-fallback", "no")
        }
        when {
            options.downmix || options.maxChannels == 2 -> set("audio-channels", "stereo")
            options.maxChannels >= 8 -> set("audio-channels", "7.1,5.1,stereo")
            options.maxChannels >= 6 -> set("audio-channels", "5.1,stereo")
            else -> set("audio-channels", "auto-safe")
        }
        // Only formats the sound output takes go out undecoded; mpv decodes the rest itself.
        if (options.passthrough.isNotEmpty() && !options.downmix) set("audio-spdif", options.passthrough)
        set("sub-font-provider", fontSource())
        // The TV's fonts are found by that search; only the profile's own font needs pointing out.
        options.subtitleFontDir?.let { set("sub-fonts-dir", it) }
        set("sub-scale", options.subtitleScale.toString())
        set("sub-color", options.subtitleColor)
        set("sub-bold", if (options.subtitleBold) "yes" else "no")
        options.subtitleFont?.let { set("sub-font", it) }
        set("sub-border-color", options.subtitleOutlineColor)
        set("sub-border-size", options.subtitleOutlineSize.toString())
        set("sub-shadow-offset", if (options.subtitleShadow) "1" else "0")
        if (options.subtitleBackground) {
            set("sub-border-style", "background-box")
            set("sub-back-color", options.subtitleBackColor)
        }
        set("sub-pos", subtitlePosition.toString())
        set("sub-ass-override", if (options.assStyles) "scale" else "force")
        set("blend-subtitles", if (options.assIntoVideo) "video" else "no")
        set("sub-filter-sdh", if (options.hideSoundDescriptions) "yes" else "no")
        if (options.startMs > 0) set("start", (options.startMs / 1000.0).toString())
        mpv.init()
        // Headers a source asks for, one at a time so commas in a value stay whole.
        options.headers.forEach { (name, value) ->
            mpv.command(arrayOf("change-list", "http-header-fields", "append", "$name: $value"))
        }
        mpv.addObserver(observer)
        // mpv says what kind of file it found only in its log.
        mpv.requestLogMessages("v")
        mpv.addLogObserver(logObserver)
        mpv.observeProperty("sub-text", MPVLib.MpvFormat.MPV_FORMAT_STRING)
        mpv.observeProperty("secondary-sub-text", MPVLib.MpvFormat.MPV_FORMAT_STRING)
    }

    // Every call into mpv runs on this thread: while mpv is busy with a decoder or a server it can
    // keep a caller waiting for seconds, which must never happen to the screen's own thread.
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "morivia-mpv") }

    private fun post(block: () -> Unit) {
        // A call that comes in just as the engine closes is dropped, never an error.
        if (!released) runCatching { thread.execute { runCatching(block) } }
    }

    /** Runs [block] and waits for it, but never so long that the TV calls the app unresponsive. */
    private fun postAndWait(block: () -> Unit) {
        val task = runCatching { thread.submit { runCatching(block) } }.getOrNull() ?: return
        runCatching { task.get(WAIT_MS, TimeUnit.MILLISECONDS) }
    }

    // The surface the video is drawn on comes and goes with the screen.

    fun attach(surface: Surface) = post {
        mpv.attachSurface(surface)
        mpv.setOptionString("force-window", "yes")
        mpv.setPropertyString("vo", videoOut())
        if (!opened) {
            opened = true
            mpv.command(arrayOf("loadfile", url))
        }
    }

    fun resize(width: Int, height: Int) = post { mpv.setPropertyString("android-surface-size", "${width}x$height") }

    /** The TV's refresh rate, which MPV cannot read on Android: it times the pictures it draws itself by it. */
    fun displayRate(hz: Float) {
        if (hz > 0f) post { mpv.setPropertyString("display-fps-override", String.format(java.util.Locale.US, "%.3f", hz)) }
    }

    fun detach() {
        if (released) return
        // The surface goes away when this returns, so mpv has to have let go of it.
        postAndWait {
            mpv.setPropertyString("vo", "null")
            mpv.setOptionString("force-window", "no")
            mpv.detachSurface()
        }
    }

    fun release() {
        if (released) return
        released = true
        postAndWait {
            mpv.removeObserver(observer)
            mpv.removeLogObserver(logObserver)
            mpv.command(arrayOf("stop"))
            mpv.setPropertyString("vo", "null")
            mpv.detachSurface()
        }
        thread.execute { runCatching { mpv.destroy() } }
        thread.shutdown()
    }

    // Playing.

    /** What mpv is doing now, or null when it has stopped answering. */
    suspend fun snapshot(): MpvSnapshot? {
        if (released) return null
        val task = runCatching { thread.submit(Callable { MpvSnapshot(state(), tracks(), chapters(), videoDescription(), garbledAv1()) }) }
            .getOrNull() ?: return null
        return withTimeoutOrNull(STUCK_MS) {
            while (!task.isDone) delay(20)
            runCatching { task.get() }.getOrNull()
        }
    }

    /** Switches between the TV's decoder drawing the picture and the graphics chip drawing it. Runs on mpv's thread. */
    private fun drawEmbedded(on: Boolean) {
        val wanted = on && canEmbed && !fellBack
        if (wanted == embedded) return
        embedded = wanted
        mpv.setPropertyString("vo", videoOut())
        // mpv opens the subtitle track again by itself when this changes, so the fonts are there once it draws.
        mpv.setPropertyString("sub-font-provider", fontSource())
    }

    /**
     * The graphics chip draws when mpv has to: for picture subtitles and styled ASS subtitles, and for good when
     * the TV's decoder could not take the video, which then has no picture at all on the decoder's surface.
     */
    private fun checkPicture() {
        if (!started) return
        if (embedded && mpv.getPropertyString("hwdec-current").let { it.isNullOrBlank() || it == "no" } &&
            (mpv.getPropertyInt("track-list/count") ?: 0).let { n -> (0 until n).any { mpv.getPropertyString("track-list/$it/type") == "video" } }
        ) {
            fellBack = true
            drawEmbedded(false)
            // The failed try made mpv let go of the video track, which left a black picture with sound: it is
            // chosen again, now for the graphics chip.
            val video = (0 until (mpv.getPropertyInt("track-list/count") ?: 0)).firstOrNull {
                mpv.getPropertyString("track-list/$it/type") == "video" && mpv.getPropertyBoolean("track-list/$it/image") != true
            }?.let { mpv.getPropertyInt("track-list/$it/id") }
            if (mpv.getPropertyString("vid") == "no" && video != null) mpv.setPropertyString("vid", video.toString())
            else mpv.command(arrayOf("video-reload"))
            return
        }
        // Asked only while a subtitle is on: without one mpv logs an error for the question twice a second.
        val codec = mpv.getPropertyString("sid").takeIf { it != null && it != "no" }
            ?.let { mpv.getPropertyString("current-tracks/sub/codec")?.lowercase() }
        val mpvDraws = codec != null && (isPicture(codec) || (styledAss && (codec == "ass" || codec == "ssa")))
        drawEmbedded(!mpvDraws)
        watchDrawing(mpvDraws && !embedded)
    }

    /** The graphics chip draws the picture for the subtitles' sake and keeps skipping pictures: it is too weak for it. */
    @Volatile var tooSlowToDraw = false
        private set

    private var drawingSince = 0L
    private var countedSince = 0L
    private var skippedBefore = 0

    /** Counts the pictures mpv skips while it draws for the subtitles, a few seconds at a time. Runs on mpv's thread. */
    private fun watchDrawing(drawing: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val playing = drawing && mpv.getPropertyBoolean("pause") != true && mpv.getPropertyBoolean("paused-for-cache") != true &&
            mpv.getPropertyBoolean("seeking") != true
        if (!playing) {
            drawingSince = 0L
            return
        }
        val skipped = mpv.getPropertyInt("frame-drop-count") ?: return
        if (drawingSince == 0L) drawingSince = now
        // The switch itself costs a few pictures, so counting starts once it has settled.
        if (now - drawingSince < SETTLE_MS) {
            countedSince = now
            skippedBefore = skipped
            return
        }
        if (now - countedSince < COUNT_MS) return
        if (skipped - skippedBefore > SKIP_LIMIT) tooSlowToDraw = true
        countedSince = now
        skippedBefore = skipped
    }

    private fun state(): MpvState {
        // Nothing else can be read before the first picture, and mpv logs an error for each try.
        if (!started) return MpvState(paused = mpv.getPropertyBoolean("pause") == true)
        checkPicture()
        val seconds = mpv.getPropertyDouble("time-pos")
        return MpvState(
            positionMs = ((seconds ?: 0.0) * 1000).toLong().coerceAtLeast(0L),
            durationMs = ((mpv.getPropertyDouble("duration") ?: 0.0) * 1000).toLong().coerceAtLeast(0L),
            paused = mpv.getPropertyBoolean("pause") == true,
            buffering = mpv.getPropertyBoolean("paused-for-cache") == true || mpv.getPropertyBoolean("seeking") == true,
            ended = mpv.getPropertyBoolean("eof-reached") == true,
            frameRate = (mpv.getPropertyDouble("container-fps") ?: 0.0).toFloat(),
            aspect = (mpv.getPropertyDouble("video-params/aspect") ?: 0.0).toFloat(),
            height = mpv.getPropertyInt("video-params/h") ?: 0,
            hdr = mpv.getPropertyString("video-params/gamma").let { it == "pq" || it == "hlg" },
        )
    }

    fun setPaused(paused: Boolean) = post { mpv.setPropertyBoolean("pause", paused) }

    fun seekTo(ms: Long) = post { mpv.command(arrayOf("seek", (ms.coerceAtLeast(0L) / 1000.0).toString(), "absolute+exact")) }

    fun setSpeed(speed: Float) = post { mpv.setPropertyDouble("speed", speed.toDouble()) }

    // Tracks.

    // The list is read again only when it changes, not twice a second: each reading is many calls,
    // and mpv logs an error for every property a track lacks (such as a video track's language).
    private var trackCache: List<MpvTrack> = emptyList()
    private var trackCount = -1
    /** Readings left that read the list again, after a track was chosen or added. */
    private var trackRereads = TRACK_REREADS

    private fun tracksChanged() { trackRereads = TRACK_REREADS }

    private fun tracks(): List<MpvTrack> {
        if (!started) return emptyList()
        val count = mpv.getPropertyInt("track-list/count") ?: 0
        if (count == trackCount && trackRereads == 0) return trackCache
        trackCount = count
        if (trackRereads > 0) trackRereads--
        trackCache = (0 until count).mapNotNull { i ->
            val at = "track-list/$i"
            MpvTrack(
                id = mpv.getPropertyInt("$at/id") ?: return@mapNotNull null,
                type = mpv.getPropertyString("$at/type") ?: return@mapNotNull null,
                language = mpv.getPropertyString("$at/lang"),
                title = mpv.getPropertyString("$at/title"),
                codec = mpv.getPropertyString("$at/codec"),
                channels = if (mpv.getPropertyString("$at/type") == "audio") mpv.getPropertyInt("$at/demux-channel-count") ?: 0 else 0,
                selected = mpv.getPropertyBoolean("$at/selected") == true,
                external = mpv.getPropertyBoolean("$at/external") == true,
                forced = mpv.getPropertyBoolean("$at/forced") == true,
                default = mpv.getPropertyBoolean("$at/default") == true,
            )
        }
        return trackCache
    }

    fun selectAudio(id: Int) = post { mpv.setPropertyString("aid", id.toString()); tracksChanged() }

    /** Null turns subtitles off. */
    fun selectSubtitle(id: Int?) = post { mpv.setPropertyString("sid", id?.toString() ?: "no"); tracksChanged() }

    fun addSubtitle(address: String, title: String, language: String) =
        post { mpv.command(arrayOf("sub-add", address, "select", title, language)); tracksChanged() }

    fun setSubtitleLifted(lifted: Boolean) =
        post { mpv.setPropertyInt("sub-pos", if (lifted) minOf(subtitlePosition, LIFTED_POSITION) else subtitlePosition) }

    fun setSubtitleDelay(ms: Long) = post { mpv.setPropertyDouble("sub-delay", ms / 1000.0) }

    fun setAudioDelay(ms: Long) = post { mpv.setPropertyDouble("audio-delay", ms / 1000.0) }

    /** Extra loudness in decibels. */
    fun setBoost(decibels: Int) = post {
        // Replaced rather than added again, so changing the level does not stack one boost on another.
        if (boosted) mpv.command(arrayOf("af", "remove", "@boost"))
        boosted = decibels > 0
        if (boosted) mpv.command(arrayOf("af", "add", "@boost:lavfi=[volume=${decibels}dB]"))
    }

    private var boosted = false

    private var night = false

    /** Evens out loud and quiet parts; 0 is off, 3 the strongest. */
    fun setNightLevel(level: Int) = post {
        if (night) mpv.command(arrayOf("af", "remove", "@night"))
        night = level > 0
        if (night) {
            val (threshold, ratio, makeup) = when (level) {
                1 -> Triple("-24dB", 3, 2)
                2 -> Triple("-28dB", 4, 3)
                else -> Triple("-32dB", 6, 4)
            }
            mpv.command(arrayOf("af", "add", "@night:lavfi=[acompressor=threshold=$threshold:ratio=$ratio:makeup=$makeup]"))
        }
    }

    // Picture.

    fun setPicture(stretch: Boolean, fill: Boolean, zoom: Double) = post {
        mpv.setPropertyString("keepaspect", if (stretch) "no" else "yes")
        mpv.setPropertyDouble("panscan", if (fill) 1.0 else 0.0)
        mpv.setPropertyDouble("video-zoom", zoom)
    }

    private fun chapters(): List<Chapter> {
        if (!started) return emptyList()
        val count = mpv.getPropertyInt("chapter-list/count") ?: 0
        val found = (0 until count).mapNotNull { i ->
            val time = mpv.getPropertyDouble("chapter-list/$i/time") ?: return@mapNotNull null
            Chapter((time * 1000).toLong(), mpv.getPropertyString("chapter-list/$i/title")?.ifBlank { null })
        }
        return found.takeIf { it.size > 1 }.orEmpty()
    }

    private fun garbledAv1(): Boolean = started &&
        mpv.getPropertyString("current-tracks/video/codec")?.contains("av1", ignoreCase = true) == true &&
        mpv.getPropertyString("hwdec-current") == "mediacodec-copy"

    private fun videoDescription(): String? = if (!started) null else listOfNotNull(
        mpv.getPropertyInt("video-params/w")?.let { w -> mpv.getPropertyInt("video-params/h")?.let { h -> "$w × $h" } },
        mpv.getPropertyString("video-format")?.uppercase(),
        mpv.getPropertyString("hwdec-current")?.takeIf { it.isNotBlank() && it != "no" },
    ).joinToString(" · ").ifBlank { null }

    /** The subtitle font for plain text subtitles: one of the TV's own. */
    private fun prepareFont(home: File) {
        val font = File(home, "subfont.ttf")
        if (font.length() > 0) return
        val system = listOf("Roboto-Regular.ttf", "NotoSans-Regular.ttf", "DroidSans.ttf")
            .map { File("/system/fonts", it) }
            .firstOrNull { it.canRead() } ?: return
        runCatching { system.copyTo(font, overwrite = true) }
    }

    /** The TV's trusted certificate authorities, written out in the form mpv reads. */
    private fun certificates(home: File): File? = runCatching {
        val file = File(home, "cacert.pem")
        // Written again once a week, so changes to what the TV trusts follow.
        if (file.length() > 0 && System.currentTimeMillis() - file.lastModified() < 7 * 24 * 3_600_000L) return@runCatching file
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val text = buildString {
            for (alias in store.aliases()) {
                val certificate = store.getCertificate(alias) as? X509Certificate ?: continue
                append("-----BEGIN CERTIFICATE-----\n")
                append(Base64.encodeToString(certificate.encoded, Base64.DEFAULT))
                append("-----END CERTIFICATE-----\n")
            }
        }
        if (text.isEmpty()) return@runCatching null
        file.writeText(text)
        file
    }.getOrNull()

    companion object {
        private const val EMBEDDED_OUT = "mediacodec_embed"

        /** Subtitles that are pictures, which only mpv can draw. */
        private val PICTURE_SUBTITLES = setOf("hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "xsub")

        /** The subtitle track is made of pictures, as on discs, not of text. */
        fun isPicture(codec: String?): Boolean = codec?.lowercase() in PICTURE_SUBTITLES

        /** How long a switch to the graphics chip gets to settle, and how long pictures are then counted. */
        private const val SETTLE_MS = 2_500L
        private const val COUNT_MS = 4_000L
        /** More skipped pictures than this in one count, about one in six of a film's, and the drawing is too slow. */
        private const val SKIP_LIMIT = 15
        private const val LIFTED_POSITION = 70

        /** The longest the screen's thread waits for mpv. */
        private const val WAIT_MS = 1_500L
        /** Silent this long, mpv is taken to have hung. */
        private const val STUCK_MS = 10_000L
        /** About two seconds of readings, for mpv to settle on the new track. */
        private const val TRACK_REREADS = 4

        /** How mpv's log line begins when it has found an MP4 file. */
        private const val MP4_FOUND = "Found 'mov,mp4"
        /** An MP4 file's contents are normally read in a second or two. */
        private const val SLOW_OPEN_MS = 6_000L

        /** Sources mpv was slow to open, which go to the standard player at once until the app is closed. */
        val slowSources: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

        /** mpv needs Android 8 or newer. */
        val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
    }
}
