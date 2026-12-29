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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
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

private fun externalSubs(api: Emby, s: Source) = s.streams.mapNotNull { track ->
    if (!track.optBoolean("IsExternal") || track.optString("Type") != "Subtitle") return@mapNotNull null
    val (ext, mime) = when (track.optString("Codec").lowercase()) {
        "subrip", "srt" -> "srt" to MimeTypes.APPLICATION_SUBRIP
        "ssa", "ass" -> "ass" to MimeTypes.TEXT_SSA
        "webvtt", "vtt" -> "vtt" to MimeTypes.TEXT_VTT
        else -> return@mapNotNull null
    }
    val url = api.subtitle(s, track.getInt("Index"), ext)
    MediaItem.SubtitleConfiguration.Builder(Uri.parse(url)).setMimeType(mime)
        .setLanguage(track.optString("Language")).setLabel(track.optString("DisplayTitle")).build()
}

private data class Track(val group: Tracks.Group, val index: Int) {
    val format = group.getTrackFormat(index)
    val language = Language(format.language.orEmpty(), format.label.orEmpty(),
        format.selectionFlags and C.SELECTION_FLAG_FORCED != 0)
}
private fun Tracks.available(type: Int) = groups.filter { it.type == type }.flatMap { group ->
    (0 until group.length).filter { group.isTrackSupported(it) }.map { Track(group, it) }
}

private data class Progress(val event: String, val ms: Long, val paused: Boolean)

@Composable
fun MoviePlayer(api: Emby, source: Source, start: Long, close: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val meter = remember { Meter() }
    val player = remember {
        val factory = OkHttpDataSource.Factory(api.http).setTransferListener(meter)
        ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setMediaItem(MediaItem.Builder().setUri(api.stream(source))
                .setSubtitleConfigurations(externalSubs(api, source)).build(), start)
        }
    }
    var speed by remember { mutableStateOf("↓ — KB/s") }
    var waiting by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf("") }
    var view by remember { mutableStateOf<PlayerView?>(null) }

    DisposableEffect(player) {
        // Drain reports in order even when the player leaves composition.
        val queue = Channel<Progress>(Channel.UNLIMITED)
        CoroutineScope(Dispatchers.IO).launch {
            for (p in queue) runCatching { api.report(source, p.event, p.ms, p.paused) }
                .onFailure { withContext(Dispatchers.Main) {
                    if (p.event.isEmpty()) Toast.makeText(context, "同步失败，播放进度可能未保存", Toast.LENGTH_SHORT).show()
                } }
        }
        var started = false
        var lastReport = 0L
        fun report(event: String = "/Progress") {
            if (started) {
                lastReport = SystemClock.elapsedRealtime()
                queue.trySend(Progress(event, player.currentPosition, !player.playWhenReady))
            }
        }
        val listener = object : Player.Listener {
            var previousAudio: Format? = null
            override fun onTracksChanged(tracks: Tracks) {
                val audio = tracks.available(C.TRACK_TYPE_AUDIO).firstOrNull { it.group.isTrackSelected(it.index) } ?: return
                if (audio.format == previousAudio) return
                previousAudio = audio.format
                val subs = tracks.available(C.TRACK_TYPE_TEXT)
                val choice = chineseTrack(audio.language, subs.map { it.language })?.let { subs[it] }
                val params = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, choice == null)
                if (choice != null) params.setOverrideForType(TrackSelectionOverride(choice.group.mediaTrackGroup, choice.index))
                else if (!audio.language.chinese) Toast.makeText(context, "未找到可用中文字幕", Toast.LENGTH_SHORT).show()
                player.trackSelectionParameters = params.build()
            }
            override fun onPlaybackStateChanged(state: Int) {
                waiting = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY && !started) {
                    started = true
                    report("")
                }
                if (state == Player.STATE_ENDED) close()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { report() }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) report()
            }
            override fun onPlayerError(error: PlaybackException) {
                waiting = false
                failure = when (error.errorCode) {
                    in 4001..4999 -> "设备无法解码这个版本，请尝试较低分辨率或 H.264 版本"
                    in 2000..2999 -> "读取视频失败，请检查网络或重新进入详情页"
                    else -> "无法直放，请尝试其他版本"
                } + " · ${error.errorCode}"
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player.pause()
        }
        lifecycle.addObserver(observer)
        player.addListener(listener)
        player.prepare()
        player.play()
        val timer = CoroutineScope(Dispatchers.Main).launch {
            var last = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(1000)
                val now = SystemClock.elapsedRealtime()
                speed = speedLabel(meter.bytes.getAndSet(0), now - last)
                last = now
                if (player.isPlaying && now - lastReport >= 10000) report()
            }
        }
        onDispose {
            timer.cancel()
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            report("/Stopped")
            queue.close()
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
            Controls(player, source, speed, waiting, close)
        } else {
            BackHandler { close() }
            val focus = remember { FocusRequester() }
            Column(Modifier.align(Alignment.Center).background(Night).padding(20.dp)) {
                Text(failure, color = Color.White)
                Action("返回详情", Modifier.focusRequester(focus), click = close)
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}

private fun time(ms: Long): String {
    val sec = ms.coerceAtLeast(0) / 1000
    return String.format(Locale.US, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
}

private fun ExoPlayer.nextTrack(type: Int): String {
    val tracks = currentTracks.available(type)
    if (tracks.isEmpty()) return "没有可用轨道"
    val index = tracks.indexOfFirst { it.group.isTrackSelected(it.index) } + 1
    val choice = if (index == tracks.size && type == C.TRACK_TYPE_TEXT) null else tracks[index % tracks.size]
    val params = trackSelectionParameters.buildUpon().clearOverridesOfType(type)
        .setTrackTypeDisabled(type, choice == null)
    if (choice != null) params.setOverrideForType(TrackSelectionOverride(choice.group.mediaTrackGroup, choice.index))
    trackSelectionParameters = params.build()
    return if (choice == null) "字幕已关闭" else {
        val name = choice.format.label ?: choice.format.language ?: "未标注"
        "$name   ${index % tracks.size + 1}/${tracks.size}"
    }
}

@Composable
private fun Controls(player: ExoPlayer, source: Source, speed: String, waiting: Boolean, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    var visible by remember { mutableStateOf(true) }
    var selected by remember { mutableIntStateOf(1) }
    var tip by remember { mutableStateOf("") }
    var position by remember { mutableLongStateOf(0) }
    var duration by remember { mutableLongStateOf(source.item.duration) }
    var buffered by remember { mutableLongStateOf(0) }
    var playing by remember { mutableStateOf(true) }
    var lastKey by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        focus.requestFocus()
        while (isActive) {
            playing = player.playWhenReady
            if (visible) {
                position = player.currentPosition
                if (player.duration > 0) duration = player.duration
                buffered = player.bufferedPosition
                if (playing && SystemClock.elapsedRealtime() - lastKey > 4500) visible = false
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
            3 -> tip = "音轨  ·  " + player.nextTrack(C.TRACK_TYPE_AUDIO)
            4 -> tip = "字幕  ·  " + player.nextTrack(C.TRACK_TYPE_TEXT)
            5 -> {
                val rate = player.playbackParameters.speed
                player.setPlaybackSpeed(listOf(1f, 1.25f, 1.5f, 2f).firstOrNull { it > rate } ?: 1f)
                tip = "${player.playbackParameters.speed} ×"
            }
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
                else { selected = (selected + step).coerceIn(0, 5); show() }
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
        if (visible || waiting) Column(Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black, Color.Transparent))).padding(24.dp)) {
            Text(source.item.label, color = Color.White, fontSize = 20.sp, maxLines = 1)
            Text("${source.quality}  ·  直放  ·  $speed", color = Mint, fontSize = 15.sp)
        }
        if (visible) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black))).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tip.ifEmpty { if (selected == -1) "左右快进快退  ·  下键返回控制栏" else "" }, color = Mint)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(time(position), color = Color.White)
                Box(Modifier.weight(1f).height(if (selected == -1) 9.dp else 5.dp).background(Color.DarkGray)) {
                    fun fraction(ms: Long) = (ms.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxHeight().fillMaxWidth(fraction(buffered)).background(Color.LightGray))
                    Box(Modifier.fillMaxHeight().fillMaxWidth(fraction(position)).background(Mint))
                }
                Text(time(duration), color = Color.White)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf("−10 秒", if (playing) "暂停" else "播放", "+10 秒", "音轨", "字幕", "倍速")
                    .forEachIndexed { index, name ->
                        if (index == 3) Spacer(Modifier.weight(1f))
                        val active = index == selected
                        Text(name, Modifier.background(if (active) Color.White else Slate, RoundedCornerShape(18.dp))
                            .clickable { selected = index; activate(index) }.padding(14.dp, 9.dp),
                            color = if (active) Night else Color.White, fontSize = 15.sp)
                    }
            }
        }
    }
}
