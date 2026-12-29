@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.myemby

import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.datasource.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicLong
import java.util.Locale

private class Meter : TransferListener {
    val bytes = AtomicLong()
    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, count: Int) {
        if (isNetwork) bytes.addAndGet(count.toLong())
    }
}

private fun httpStatus(error: Throwable): Int {
    var e: Throwable? = error
    while (e != null) {
        if (e is HttpDataSource.InvalidResponseCodeException) return e.responseCode
        e = e.cause
    }
    return 0
}

private fun externalSubs(api: Emby, s: Source) = s.subtitles.mapNotNull { track ->
    val (ext, mime) = track.externalSubtitleFormat() ?: return@mapNotNull null
    val url = api.subtitle(s, track.getInt("Index"), ext)
    MediaItem.SubtitleConfiguration.Builder(Uri.parse(url)).setMimeType(mime)
        .setSelectionFlags(if (track.optBoolean("IsForced")) C.SELECTION_FLAG_FORCED else 0)
        .setLanguage(track.optString("Language")).setLabel(track.optString("DisplayTitle")).build()
}

private data class Track(val group: Tracks.Group, val index: Int) {
    val format = group.getTrackFormat(index)
    val language = Language(format.language.orEmpty(), format.label.orEmpty(),
        format.selectionFlags and C.SELECTION_FLAG_FORCED != 0)
}
private fun Tracks.all(type: Int) = groups.filter { it.type == type }.flatMap { group ->
    (0 until group.length).map { Track(group, it) }
}
private fun Tracks.available(type: Int) = all(type).filter { it.group.isTrackSupported(it.index) }

private enum class Picker { EPISODE, VERSION }

@Composable
internal fun MoviePlayer(api: Emby, playback: Playback, change: (Playback) -> Unit, close: () -> Unit) {
    val (source, start, attempt) = playback
    val context = LocalContext.current
    val preferences = requireNotNull(api.watch)
    val item = source.item
    val episodes = remember {
        if (item.type == "Episode" && item.series.isNotBlank()) EpisodeList(item,
            { api.seasons(item.series) }, { season, offset -> api.episodes(item.series, season, offset) })
        else null
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val meter = remember { Meter() }
    val player = remember {
        val factory = OkHttpDataSource.Factory(api.http).setTransferListener(meter)
        val buffer = bufferPlan(source.bitrate)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(buffer.first, buffer.second, 2_000, 4_000).build()
        ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(factory))
            .setLoadControl(loadControl).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setPlaybackSpeed(preferences.speed(item))
            setMediaItem(MediaItem.Builder().setUri(api.stream(source))
                .setSubtitleConfigurations(externalSubs(api, source)).build(), start)
        }
    }
    var speed by remember { mutableStateOf("↓ — KB/s") }
    var waiting by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf("") }
    var view by remember { mutableStateOf<PlayerView?>(null) }
    var ended by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf<Picker?>(null) }
    var resumeAfter by remember { mutableStateOf(false) }
    var autoplay by remember { mutableStateOf(preferences.autoplay) }
    var countdown by remember { mutableIntStateOf(0) }
    var next by remember { mutableStateOf<Entry?>(null) }
    var switching by remember { mutableStateOf<Entry?>(null) }
    var switchError by remember { mutableStateOf("") }
    var cancelled by remember { mutableStateOf(false) }
    var nearEnd by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var retryCount by remember { mutableIntStateOf(attempt) }
    var retryTrigger by remember { mutableIntStateOf(0) }
    var retryCode by remember { mutableIntStateOf(0) }
    var retryStatus by remember { mutableIntStateOf(0) }
    var retryNote by remember { mutableStateOf("") }
    var failureCode by remember { mutableIntStateOf(0) }
    var alternative by remember { mutableStateOf<Source?>(null) }
    var altLoading by remember { mutableStateOf(false) }
    var videoDecoder by remember { mutableStateOf("") }
    var audioDecoder by remember { mutableStateOf("") }
    fun openPicker(kind: Picker) {
        resumeAfter = player.playWhenReady
        player.pause()
        picker = kind
    }
    fun resume() {
        picker = null
        switching = null
        switchError = ""
        if (ended) close()
        else if (resumeAfter && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) player.play()
    }
    fun choose(entry: Entry) {
        if (picker == null) resumeAfter = player.playWhenReady
        player.pause()
        picker = null
        switching = entry
    }
    LaunchedEffect(nearEnd, autoplay, cancelled, ended, switching, picker, retry) {
        if (switching != null || picker != null) return@LaunchedEffect
        if (episodes == null || !autoplay || cancelled) {
            if (ended) close()
            return@LaunchedEffect
        }
        if (nearEnd || ended) {
            try {
                next = episodes.next()
                if (ended) next?.let { choose(it) } ?: close()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (ended) switchError = e.hint() }
        }
    }
    LaunchedEffect(switching, retry) {
        val target = switching ?: return@LaunchedEffect
        try {
            val fresh = api.detail(target.id)
            val sources = api.sources(fresh)
            ensureActive()
            change(Playback(sources.closestVersion(source), fresh.resumeFrom(target)))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { switchError = e.hint() }
    }
    LaunchedEffect(retryTrigger, picker, switching) {
        if (retryTrigger == 0 || picker != null || switching != null) return@LaunchedEffect
        delay(1000L shl (retryCount - 1))
        try {
            if (retryStatus in setOf(401, 403, 404, 410) || retryCode == 2004) {
                val fresh = api.detail(item.id)
                val sources = api.sources(fresh)
                val next = sources.find { it.id == source.id } ?: sources.closestVersion(source)
                retryNote = ""
                change(Playback(next, player.currentPosition, retryCount, player.playWhenReady))
            } else {
                player.prepare()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            retryCount = 0
            retryTrigger = 0
            retryNote = ""
            failureCode = 0
            failure = "读取视频失败，请检查网络或重新进入详情页"
        }
    }
    LaunchedEffect(failureCode) {
        if (failureCode !in 4001..4999) return@LaunchedEffect
        altLoading = true
        try {
            val fresh = api.detail(item.id)
            val sources = api.sources(fresh)
            alternative = recommendSource(sources, source)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { alternative = null }
        finally { altLoading = false }
    }

    DisposableEffect(player) {
        val app = context.applicationContext
        var started = false
        var lastReport = 0L
        fun report(event: String = "/Progress", reason: String = "") {
            if (started) {
                lastReport = SystemClock.elapsedRealtime()
                val body = source.progress(player.currentPosition, !player.playWhenReady)
                    .put("PlaybackRate", player.playbackParameters.speed.toDouble())
                if (reason.isNotEmpty()) body.put("EventName", reason)
                api.progress.enqueue(event, body) {
                    android.os.Handler(app.mainLooper).post {
                        Toast.makeText(app, "同步失败，播放进度可能未保存", Toast.LENGTH_SHORT).show()
                    }
                }
                if (event == "/Stopped") started = false
            }
        }
        val listener = object : Player.Listener {
            var previousAudio: Format? = null
            var audioApplied = false
            var initialSubtitle = true
            override fun onTracksChanged(tracks: Tracks) {
                val audioTracks = tracks.available(C.TRACK_TYPE_AUDIO)
                if (!audioApplied && source.audio != null && audioTracks.isNotEmpty()) {
                    audioApplied = true
                    val preferred = tracks.all(C.TRACK_TYPE_AUDIO).getOrNull(source.audio)
                        ?.takeIf { it.group.isTrackSupported(it.index) }
                    if (preferred != null && !preferred.group.isTrackSelected(preferred.index)) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(preferred.group.mediaTrackGroup, preferred.index)).build()
                        return
                    }
                    if (preferred == null) Toast.makeText(context, "音轨不可用，使用默认音轨", Toast.LENGTH_SHORT).show()
                }
                val audio = audioTracks.firstOrNull { it.group.isTrackSelected(it.index) } ?: return
                if (audio.format == previousAudio) return
                previousAudio = audio.format
                val subs = tracks.available(C.TRACK_TYPE_TEXT)
                val setting = if (initialSubtitle) source.subtitle else preferences.restore(source).subtitle
                initialSubtitle = false
                val choice = when (val index = setting) {
                    null -> chineseTrack(audio.language, subs.map { it.language })?.let { subs[it] }
                    -1 -> null
                    else -> {
                        tracks.all(C.TRACK_TYPE_TEXT).getOrNull(index)
                            ?.takeIf { it.group.isTrackSupported(it.index) }
                    }
                }
                val params = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, choice == null)
                if (choice != null) params.setOverrideForType(TrackSelectionOverride(choice.group.mediaTrackGroup, choice.index))
                else if (setting != -1 && (setting != null || !audio.language.chinese))
                    Toast.makeText(context, "未找到匹配的可用字幕", Toast.LENGTH_SHORT).show()
                player.trackSelectionParameters = params.build()
            }
            override fun onPlaybackStateChanged(state: Int) {
                waiting = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    retryCount = 0
                    retryTrigger = 0
                    retryNote = ""
                }
                if (state == Player.STATE_READY && !started) {
                    started = true
                    report("")
                }
                if (state == Player.STATE_ENDED) {
                    report("/Stopped")
                    ended = true
                }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                report(reason = if (playWhenReady) "Unpause" else "Pause")
            }
            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                report(reason = "PlaybackRateChange")
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) report(reason = "TimeUpdate")
            }
            override fun onPlayerError(error: PlaybackException) {
                waiting = false
                if (error.errorCode in 2000..2999 && retryCount < 3) {
                    retryCount++
                    retryTrigger++
                    retryCode = error.errorCode
                    retryStatus = httpStatus(error)
                    retryNote = "网络异常，正在重连（$retryCount/3）…"
                    return
                }
                retryNote = ""
                failureCode = error.errorCode
                failure = when (error.errorCode) {
                    in 4001..4999 -> "设备无法解码这个版本，请尝试较低分辨率或 H.264 版本"
                    in 2000..2999 -> "读取视频失败，请检查网络或重新进入详情页"
                    else -> "无法直放，请尝试其他版本"
                } + " · ${error.errorCode}"
            }
        }
        val analytics = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
                                                   initializedTimestampMs: Long) {
                videoDecoder = decoderName
            }
            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String,
                                                   initializedTimestampMs: Long) {
                audioDecoder = decoderName
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player.pause()
        }
        lifecycle.addObserver(observer)
        player.addListener(listener)
        player.addAnalyticsListener(analytics)
        player.prepare()
        player.playWhenReady = playback.playWhenReady && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val timer = CoroutineScope(Dispatchers.Main).launch {
            var last = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(1000)
                val now = SystemClock.elapsedRealtime()
                speed = speedLabel(meter.bytes.getAndSet(0), now - last)
                last = now
                if (player.isPlaying && now - lastReport >= 10000) report(reason = "TimeUpdate")
                if (episodes != null && player.duration > 0) {
                    val remaining = player.duration - player.currentPosition
                    nearEnd = remaining in 1..60000
                    countdown = if (player.isPlaying && remaining in 1..10000)
                        ((remaining + 999) / 1000).toInt() else 0
                }
            }
        }
        onDispose {
            timer.cancel()
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.removeAnalyticsListener(analytics)
            report("/Stopped")
            view?.player = null
            player.release()
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { ctx ->
            PlayerView(ctx).apply {
                view = this
                useController = false
                this.player = player
                keepScreenOn = true
                setBackgroundColor(AndroidColor.BLACK)
                setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                isFocusable = false
            }
        }, modifier = Modifier.fillMaxSize())
        if (failure.isEmpty()) {
            Controls(player, view, source, speed, waiting, preferences, autoplay, api.helper.isNotEmpty(),
                videoDecoder, audioDecoder, {
                autoplay = it
                preferences.autoplay = it
                cancelled = false
            }, { openPicker(Picker.VERSION) },
                if (episodes == null) null else ({ openPicker(Picker.EPISODE) }), close)
        } else {
            BackHandler { close() }
            val focus = remember { FocusRequester() }
            Column(Modifier.align(Alignment.Center).background(Night, TileShape).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(failure, color = Color.White)
                if (altLoading) Text("正在查找兼容版本…", color = Dim, fontSize = 14.sp)
                alternative?.let { alt ->
                    TvButton("切换到 ${alt.label}", Modifier.focusRequester(focus), active = true) {
                        change(Playback(alt, player.currentPosition, playWhenReady = player.playWhenReady))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvButton("重试", if (alternative == null) Modifier.focusRequester(focus) else Modifier) {
                        failure = ""
                        failureCode = 0
                        retryCount = 0
                        retryTrigger = 0
                        retryNote = "正在重新连接…"
                        player.prepare()
                    }
                    TvButton("返回详情", click = close)
                }
            }
            LaunchedEffect(altLoading, alternative) {
                if (!altLoading) {
                    withFrameNanos { }
                    focus.requestFocus()
                }
            }
        }
        if (retryNote.isNotEmpty() && failure.isEmpty()) {
            BackHandler { close() }
            Box(Modifier.align(Alignment.Center).background(Night, TileShape).padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(22.dp), color = Mint, strokeWidth = 2.dp)
                    Text(retryNote, color = Color.White)
                }
            }
        }
        if (picker == Picker.EPISODE && episodes != null) EpisodePicker(episodes, ::choose, ::resume)
        if (picker == Picker.VERSION) VersionPicker(api, source, ::resume) { selected ->
            playback.switchVersion(selected, player.currentPosition, resumeAfter)?.let(change) ?: resume()
        }
        if (countdown > 0 && autoplay && !cancelled && next != null && picker == null && switching == null && !ended) {
            BackHandler { cancelled = true }
            Box(Modifier.align(Alignment.TopEnd).padding(top = 64.dp, end = 24.dp)
                .background(Night, TileShape).padding(14.dp)) {
                Text("$countdown 秒后播放  ${next?.label}   ·   返回取消", color = Mint, fontSize = 15.sp)
            }
        }
        if (switchError.isNotBlank()) {
            AlertDialog(onDismissRequest = ::resume, title = { Text("无法切换剧集", color = Color.White) },
                text = { Text(switchError, color = Dim) },
                confirmButton = { TvButton("重试") { switchError = ""; retry++ } },
                dismissButton = { TvButton("返回", click = ::resume) })
        } else if (switching != null || ended) {
            BackHandler { resume() }
            Box(Modifier.align(Alignment.Center).background(Night, TileShape).padding(18.dp)) {
                Text(switching?.label ?: "正在检查下一集…", color = Color.White)
            }
        }
    }
}

@Composable
private fun VersionPicker(api: Emby, source: Source, dismiss: () -> Unit, choose: (Source) -> Unit) {
    var sources by remember { mutableStateOf(emptyList<Source>()) }
    var error by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(retry) {
        error = ""
        try { sources = api.sources(source.item) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.hint() }
    }
    if (sources.isNotEmpty()) {
        val current = sources.indexOfFirst { it.id == source.id }
        ChoiceDialog(if (sources.size == 1 && current == 0) "仅有当前版本" else "切换版本",
            sources.mapIndexed { i, s -> if (i == current) "当前 · ${s.label}" else s.label },
            current, dismiss) { choose(sources[it]) }
    } else {
        AlertDialog(onDismissRequest = dismiss, title = { Text("切换版本", color = Color.White) },
            text = { if (error.isEmpty()) CircularProgressIndicator() else Text(error, color = Dim) },
            confirmButton = { if (error.isNotEmpty()) TvButton("重试") { retry++ } },
            dismissButton = { TvButton("返回", click = dismiss) })
    }
}

private fun time(ms: Long): String {
    val sec = ms.coerceAtLeast(0) / 1000
    return String.format(Locale.US, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
}

private fun ExoPlayer.nextTrack(type: Int, source: Source, preferences: WatchPreferences): String {
    val tracks = currentTracks.available(type)
    if (tracks.isEmpty()) return "没有可用轨道"
    val index = tracks.indexOfFirst { it.group.isTrackSelected(it.index) } + 1
    val choice = if (index == tracks.size && type == C.TRACK_TYPE_TEXT) null else tracks[index % tracks.size]
    val params = trackSelectionParameters.buildUpon().clearOverridesOfType(type)
        .setTrackTypeDisabled(type, choice == null)
    if (choice != null) params.setOverrideForType(TrackSelectionOverride(choice.group.mediaTrackGroup, choice.index))
    val ordinal = currentTracks.all(type).indexOf(choice)
    if (type == C.TRACK_TYPE_AUDIO) {
        if (ordinal in source.audioTracks.indices) preferences.audio(source, ordinal)
    } else if (choice == null) preferences.subtitle(source, -1)
    else if (ordinal in source.subtitles.indices) preferences.subtitle(source, ordinal)
    trackSelectionParameters = params.build()
    return if (choice == null) "字幕已关闭" else {
        val name = choice.format.label ?: choice.format.language ?: "未标注"
        "$name   ${index % tracks.size + 1}/${tracks.size}"
    }
}

@Composable
private fun Controls(player: ExoPlayer, view: PlayerView?, source: Source, speed: String, waiting: Boolean,
                     preferences: WatchPreferences, autoplay: Boolean, viaHelper: Boolean,
                     videoDecoder: String, audioDecoder: String, setAutoplay: (Boolean) -> Unit,
                     pickVersion: () -> Unit, pickEpisode: (() -> Unit)?, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    var visible by remember { mutableStateOf(true) }
    var selected by remember { mutableIntStateOf(1) }
    var tip by remember { mutableStateOf("") }
    var position by remember { mutableLongStateOf(0) }
    var duration by remember { mutableLongStateOf(source.item.duration) }
    var buffered by remember { mutableLongStateOf(0) }
    var playing by remember { mutableStateOf(true) }
    var lastKey by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var settings by remember { mutableStateOf(false) }
    var subtitleSize by remember { mutableIntStateOf(100) }
    var diag by remember { mutableStateOf("") }
    LaunchedEffect(settings) {
        if (!settings) return@LaunchedEffect
        while (isActive) {
            val video = player.videoFormat
            val raw = source.video
            val width = video?.width?.takeIf { it > 0 } ?: raw?.optInt("Width") ?: 0
            val height = video?.height?.takeIf { it > 0 } ?: raw?.optInt("Height") ?: 0
            val codec = video?.codecs?.takeIf { it.isNotBlank() } ?: raw?.optString("Codec").orEmpty()
            val bitrate = video?.bitrate?.takeIf { it > 0 }?.toLong() ?: source.bitrate
            val fps = video?.frameRate?.takeIf { it > 0 } ?: raw?.optDouble("FrameRate", 0.0)?.toFloat() ?: 0f
            val spec = buildList {
                if (width > 0 && height > 0) add("${width}×$height")
                if (codec.isNotBlank()) add(codec.uppercase())
                if (bitrate > 0) add(String.format(Locale.US, "%.1f Mbps", bitrate / 1_000_000f))
                if (fps > 0) add(String.format(Locale.US, "%.0f fps", fps))
            }.joinToString(" · ").ifEmpty { "—" }
            val counters = player.videoDecoderCounters
            val decoded = counters?.renderedOutputBufferCount ?: 0
            val dropped = counters?.droppedBufferCount ?: 0
            val bufferedSec = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0) / 1000
            val decoders = listOf(videoDecoder, audioDecoder).filter { it.isNotBlank() }
                .joinToString(" / ").ifEmpty { "—" }
            diag = "视频  $spec\n解码  $decoders\n画面  已渲染 $decoded 帧 · 掉帧 $dropped · 缓冲 $bufferedSec 秒\n线路  " +
                (if (viaHelper) "Helper 缓存转发" else "直连 Emby")
            delay(1000)
        }
    }
    LaunchedEffect(view, visible) {
        view?.subtitleView?.setBottomPaddingFraction(if (visible) .27f else .08f)
    }
    LaunchedEffect(Unit) {
        focus.requestFocus()
        while (isActive) {
            playing = player.playWhenReady
            if (visible) {
                position = player.currentPosition
                if (player.duration > 0) duration = player.duration
                buffered = player.bufferedPosition
                if (playing && !settings && SystemClock.elapsedRealtime() - lastKey > 4500) visible = false
            }
            delay(300)
        }
    }
    fun show() {
        lastKey = SystemClock.elapsedRealtime()
        visible = true
        tip = ""
    }
    fun activate(index: Int) {
        show()
        when (index) {
            0, 2 -> player.seekTo((player.currentPosition + (index - 1) * 10000L)
                .coerceIn(0, duration.coerceAtLeast(0)))
            1 -> player.playWhenReady = !player.playWhenReady
            3 -> tip = "音轨  ·  " + player.nextTrack(C.TRACK_TYPE_AUDIO, source, preferences)
            4 -> tip = "字幕  ·  " + player.nextTrack(C.TRACK_TYPE_TEXT, source, preferences)
            5 -> {
                val rate = player.playbackParameters.speed
                player.setPlaybackSpeed(listOf(1f, 1.25f, 1.5f, 2f).firstOrNull { it > rate } ?: 1f)
                preferences.speed(source.item, player.playbackParameters.speed)
                tip = "${player.playbackParameters.speed} ×"
            }
            6 -> {
                val modes = listOf(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
                    AspectRatioFrameLayout.RESIZE_MODE_FILL)
                val next = (modes.indexOf(view?.resizeMode) + 1) % modes.size
                view?.resizeMode = modes[next]
                tip = listOf("适应屏幕", "裁剪填满", "拉伸填满")[next]
            }
            7 -> settings = true
            8 -> pickEpisode?.invoke()
        }
    }
    BackHandler { if (visible) visible = false else close() }
    Box(Modifier.fillMaxSize().focusRequester(focus).onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                if (event.nativeKeyEvent.repeatCount == 0) {
                    if (visible) activate(if (selected == -1) 1 else selected) else { selected = 1; show() }
                }
            }
            Key.DirectionLeft, Key.DirectionRight -> {
                val step = if (event.key == Key.DirectionLeft) -1 else 1
                if (!visible || selected == -1) { selected = -1; activate(1 + step) }
                else { selected = (selected + step).coerceIn(0, if (pickEpisode == null) 7 else 8); show() }
            }
            Key.DirectionUp -> { selected = -1; show() }
            Key.DirectionDown -> { selected = 1; show() }
            Key.MediaPlayPause -> activate(1)
            Key.MediaPlay -> { player.play(); show() }
            Key.MediaPause -> { player.pause(); show() }
            Key.MediaFastForward -> activate(2)
            Key.MediaRewind -> activate(0)
            else -> return@onPreviewKeyEvent false
        }
        true
    }.focusable()) {
        Box(Modifier.fillMaxSize().clickable { if (visible) visible = false else show() })
        if (visible || waiting) Row(Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(.78f), Color.Transparent))).padding(22.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", Modifier.size(26.dp).clickable { close() }, Color.White)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(source.item.label, color = Color.White, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    fontSize = 23.sp, maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${source.quality}   ·   " + (if (viaHelper) "直放 · Helper" else "直放") + "   ·   ", color = Color.White, fontSize = 15.sp)
                    Text(speed, color = Mint, fontSize = 15.sp)
                }
            }
            Clock()
        }
        if (visible) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.94f))))
            .padding(horizontal = 38.dp, vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(tip.ifEmpty { if (selected == -1) "左右快进快退  ·  下键返回控制栏" else "" }, color = Mint)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(time(position), color = Color.White, fontSize = 17.sp)
                Canvas(Modifier.weight(1f).height(20.dp)) {
                    fun x(ms: Long) = size.width * (ms.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
                    fun bar(end: Float, color: Color) = drawLine(color, Offset(0f, center.y),
                        Offset(end, center.y), 5.dp.toPx(), StrokeCap.Round)
                    bar(size.width, Color.White.copy(.28f))
                    bar(x(buffered), Color.White.copy(.4f))
                    bar(x(position), Mint)
                    drawCircle(Color.White, (if (selected == -1) 10.dp else 7.dp).toPx(), Offset(x(position), center.y))
                }
                Text(time(duration), color = Color.White, fontSize = 17.sp)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (pickEpisode == null) 16.dp else 10.dp)) {
                val labels = listOf("快退", if (playing) "暂停" else "播放", "快进", "音轨", "字幕", "倍速", "画面", "设置")
                (if (pickEpisode == null) labels else labels + "选集")
                    .forEachIndexed { index, name ->
                        if (index == 3) Spacer(Modifier.weight(1f))
                        val active = index == selected
                        val ink = if (active) Night else Color.White
                        Column(Modifier.width(56.dp).clickable { selected = index; activate(index) },
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(if (index < 3) 54.dp else 36.dp)
                                .background(if (active) Color.White else Color.Transparent, CircleShape),
                                contentAlignment = Alignment.Center) {
                                when {
                                    index == 1 && !playing -> Icon(Icons.Default.PlayArrow, name, Modifier.size(38.dp), ink)
                                    index == 7 -> Icon(Icons.Default.Settings, name, Modifier.size(28.dp), ink)
                                    index == 8 -> Icon(Icons.AutoMirrored.Filled.List, name, Modifier.size(28.dp), ink)
                                    else -> ControlIcon(index, ink, if (index < 3) 34.dp else 26.dp)
                                }
                                if (index == 0 || index == 2) Text("10", color = ink, fontSize = 12.sp)
                            }
                            if (index >= 3) Text(name, color = if (active) Mint else Color.White, fontSize = 15.sp)
                        }
                    }
            }
        }
        if (settings) {
            fun dismiss() { settings = false; show() }
            AlertDialog(onDismissRequest = { dismiss() },
                title = { Text("播放设置", color = Color.White) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(source.label, color = Dim, maxLines = 2)
                        TvButton("切换版本", compact = true) { dismiss(); pickVersion() }
                        Text("播放速度  ${player.playbackParameters.speed} ×", color = Dim)
                        if (pickEpisode != null) TvButton("自动连播   " + if (autoplay) "开启" else "关闭",
                            compact = true) { setAutoplay(!autoplay) }
                        TvButton("字幕大小   $subtitleSize%", compact = true) {
                            subtitleSize = when (subtitleSize) { 100 -> 125; 125 -> 150; 150 -> 75; else -> 100 }
                            view?.subtitleView?.setFractionalTextSize(.0533f * subtitleSize / 100)
                        }
                        if (diag.isNotEmpty()) Text(diag, color = Dim, fontSize = 13.sp, lineHeight = 19.sp)
                    }
                }, confirmButton = { TvButton("完成") { dismiss() } })
        }
    }
}

@Composable
private fun ControlIcon(index: Int, ink: Color, side: Dp) {
    Canvas(Modifier.size(side)) {
        val u = size.width / 24f
        val stroke = Stroke(width = 1.8f * u, cap = StrokeCap.Round)
        fun point(x: Int, y: Int) = Offset(x * u, y * u)
        fun line(x: Int, y: Int, a: Int, b: Int) = drawLine(ink, point(x, y), point(a, b), stroke.width, StrokeCap.Round)
        when (index) {
            0, 2 -> {
                val direction = if (index == 0) -1 else 1
                drawArc(ink, -90f, direction * -302f, false, point(2, 2), Size(20*u, 20*u), style = stroke)
                line(12, 2, 12 - direction*3, 0)
                line(12, 2, 12 - direction*3, 5)
            }
            1 -> for (x in listOf(5, 14)) drawRoundRect(ink, point(x, 4), Size(5*u, 16*u), androidx.compose.ui.geometry.CornerRadius(u))
            3 -> {
                drawArc(ink, 180f, 180f, false, point(2, 2), Size(20*u, 20*u), style = stroke)
                for (x in listOf(2, 17)) drawRoundRect(ink, point(x, 12), Size(5*u, 9*u),
                    androidx.compose.ui.geometry.CornerRadius(u), style = stroke)
            }
            4 -> {
                val outline = Path().apply {
                    moveTo(2*u, 3*u); lineTo(22*u, 3*u); lineTo(22*u, 18*u); lineTo(10*u, 18*u)
                    lineTo(5*u, 22*u); lineTo(5*u, 18*u); lineTo(2*u, 18*u); close()
                }
                drawPath(outline, ink, style = stroke)
                line(6, 8, 18, 8); line(6, 13, 15, 13)
            }
            5 -> {
                drawCircle(ink, 10*u, style = stroke)
                line(12, 12, 17, 7)
                drawCircle(ink, 2*u)
            }
            6 -> {
                drawRoundRect(ink, point(2, 3), Size(20*u, 15*u), androidx.compose.ui.geometry.CornerRadius(2*u), style = stroke)
                line(7, 22, 17, 22)
            }
        }
    }
}
