package tv.myemby

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import org.json.JSONObject

private fun JSONObject.trackTitle() = optString("DisplayTitle").ifBlank {
    optString("Language").ifBlank { optString("Codec") }
}

private fun JSONObject.language() = Language(optString("Language"), trackTitle(), optBoolean("IsForced"))

internal fun JSONObject.shortTrack(): String {
    val lang = language()
    val name = when {
        lang.chinese && optString("Type") == "Subtitle" -> when (lang.scriptRank) {
            0 -> "简体中文"
            2 -> "繁体中文"
            else -> "中文"
        }
        lang.chinese -> if (lang.code == "yue" || "粤" in lang.label) "粤语" else "中文"
        else -> when (lang.code.lowercase().substringBefore('-')) {
            "en", "eng" -> "英语"
            "ja", "jpn" -> "日语"
            "ko", "kor" -> "韩语"
            "fr", "fra", "fre" -> "法语"
            "de", "deu", "ger" -> "德语"
            "es", "spa" -> "西语"
            else -> lang.code.ifBlank { lang.label.substringBefore(" (") }
        }
    }
    val layout = when (optInt("Channels")) {
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        else -> ""
    }
    return "$name $layout".trim()
}

@Composable
fun Details(api: Emby, loader: ImageLoader, entry: Entry, back: () -> Unit,
            play: (Source, Long) -> Unit, changed: () -> Unit) {
    var item by remember { mutableStateOf(entry) }
    var sources by remember { mutableStateOf(emptyList<Source>()) }
    var version by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf("") }
    var favorite by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(retry) {
        error = ""
        try {
            item = api.detail(entry.id)
            favorite = item.raw.optJSONObject("UserData")?.optBoolean("IsFavorite") == true
            sources = api.sources(item)
        } catch (e: Exception) { error = e.hint() }
    }
    val source = sources.getOrNull(version)
    val restored = remember(source) { source?.let { api.watch?.restore(it) ?: it } }
    var audio by remember(source) { mutableStateOf(restored?.audio) }
    var subtitle by remember(source) { mutableStateOf(restored?.subtitle) }
    if (source != null && choosing.isNotEmpty()) {
        val choices = when (choosing) {
            "版本" -> sources.map { s ->
                s.label + if (api.videoSupported(s) && api.audioSupported(s)) "" else " · 设备可能不支持"
            }
            "音轨" -> listOf("自动") + source.audioTracks.map { it.trackTitle() }
            else -> listOf("自动 · 外语优先中文", "关闭") + source.subtitles.map { it.trackTitle() }
        }
        val current = when (choosing) {
            "版本" -> version
            "音轨" -> audio?.let { it + 1 } ?: 0
            else -> subtitle?.let { it + 2 } ?: 0
        }
        val initial = remember { FocusRequester() }
        AlertDialog(onDismissRequest = { choosing = "" }, title = { Text(choosing, color = Color.White) },
            text = {
                LazyColumn(Modifier.heightIn(max = 240.dp), state = rememberLazyListState(current),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    itemsIndexed(choices) { index, name ->
                        val modifier = if (current == index) Modifier.focusRequester(initial) else Modifier
                        TvButton(name, modifier.fillMaxWidth(), compact = true, active = current == index) {
                            when (choosing) {
                                "版本" -> version = index
                                "音轨" -> {
                                    audio = if (index == 0) null else index - 1
                                    api.watch?.audio(source, audio)
                                }
                                else -> {
                                    subtitle = if (index == 0) null else index - 2
                                    api.watch?.subtitle(source, subtitle)
                                }
                            }
                            choosing = ""
                        }
                        if (current == index) LaunchedEffect(Unit) { initial.requestFocus() }
                    }
                }
            }, confirmButton = { TvButton("返回") { choosing = "" } })
    }
    val actors = remember(item) { item.raw.optJSONArray("People").objects().filter {
        it.optString("Type") == "Actor" && it.has("Id")
    }.take(20) }
    Art(api, loader, item, full = true)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        BackBar(back)
        Column(Modifier.padding(start = 42.dp, end = 26.dp, bottom = 24.dp)) {
            Heading(item)
            Spacer(Modifier.height(14.dp))
            Text(item.raw.optString("Overview"), Modifier.fillMaxWidth(.58f).heightIn(min = 42.dp),
                color = Color.White, maxLines = 2, lineHeight = 22.sp, overflow = TextOverflow.Ellipsis, fontSize = 17.sp)
            Spacer(Modifier.height(16.dp))
            if (source != null) {
                val selected = remember(source, audio, subtitle) { source.copy(audio = audio, subtitle = subtitle) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvButton(if (item.resume > 0) "继续播放" else "播放", Modifier.focusRequester(focus),
                        icon = Icons.Default.PlayArrow, pill = true) { play(selected, item.resume) }
                    if (item.resume > 0) TvButton("从头播放") { play(selected, 0) }
                    TvButton("", icon = if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        active = favorite, description = if (favorite) "取消收藏" else "收藏") {
                        if (!saving) scope.launch {
                            saving = true
                            error = ""
                            try {
                                api.favorite(item, !favorite)
                                favorite = !favorite
                                changed()
                            } catch (e: Exception) { error = "收藏失败 · " + e.hint() }
                            finally { saving = false }
                        }
                    }
                }
                LaunchedEffect(Unit) { focus.requestFocus() }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(.65f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val track = audio?.let { source.audioTracks[it] } ?: source.audioTracks.singleOrNull()
                    val selectedAudio = track?.shortTrack() ?: "自动"
                    val selectedSub = when (val index = subtitle) {
                        null -> track?.let { chineseTrack(it.language(), source.subtitles.map { sub -> sub.language() }) }
                            ?.let { source.subtitles[it].shortTrack() } ?: "自动"
                        -1 -> "关闭"
                        else -> source.subtitles[index].shortTrack()
                    }
                    listOf("版本" to source.quality, "音轨" to selectedAudio, "字幕" to selectedSub).forEach { (title, value) ->
                        TvButton("$title  $value  ›", Modifier.weight(1f), compact = true) { choosing = title }
                    }
                }
                if (error.isNotBlank()) Text(error, color = Dim)
            } else if (error.isNotEmpty()) {
                TvButton("$error · 重试", Modifier.focusRequester(focus)) { retry++ }
                LaunchedEffect(Unit) { focus.requestFocus() }
            } else CircularProgressIndicator()
            if (actors.isNotEmpty()) {
                Spacer(Modifier.height(19.dp))
                Text("演职人员", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 21.sp)
                Spacer(Modifier.height(8.dp))
                LazyRow(Modifier.widthIn(max = 661.dp), horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                    items(actors) { actor ->
                        val name = actor.optString("Name")
                        var focused by remember { mutableStateOf(false) }
                        Column(Modifier.width(101.dp).onFocusChanged { focused = it.isFocused }.focusable(),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(82.dp).clip(CircleShape).background(Slate)
                                .border(if (focused) 3.dp else 1.dp, if (focused) Color.White else Glass, CircleShape),
                                contentAlignment = Alignment.Center) {
                                Text(name.take(1), color = Dim, fontSize = 26.sp)
                                AsyncImage(api.image(actor.getString("Id"), "Primary", 180), null, loader,
                                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                            Text(name, Modifier.padding(top = 4.dp), color = if (focused) Mint else Color.White,
                                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
