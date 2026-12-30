package tv.myemby

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.*

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.painterResource
import java.util.Locale

val Glass = Color(0x99283545)
val Dim = Color(0xFFD0D6DE)
val Shade = Color(0xFF050D18)
val TileShape = RoundedCornerShape(10.dp)

@Composable
fun Clock() {
    var value by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (isActive) {
            value = android.text.format.DateFormat.format("HH:mm", System.currentTimeMillis()).toString()
            delay(60000 - System.currentTimeMillis() % 60000)
        }
    }
    Text(value, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
}

@Composable
fun TvButton(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
             active: Boolean = false, compact: Boolean = false, pill: Boolean = false,
             transparent: Boolean = false, description: String = label, click: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = if (pill) CircleShape else TileShape
    val ink = if (focused || active) Night else Color.White
    val fill = when {
        focused -> Color.White
        active -> Mint
        transparent -> Color.Transparent
        else -> Glass
    }
    Row(modifier.onFocusChanged { focused = it.isFocused }.clip(shape)
        .background(fill).border(1.dp, if (transparent || focused || active) Color.Transparent
            else Color.White.copy(alpha = .2f), shape).clickable(onClick = click)
        .height(if (compact) 36.dp else 44.dp)
        .padding(horizontal = if (label.isEmpty()) 9.dp else if (compact) 13.dp else 20.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, if (label.isEmpty()) description else null,
            Modifier.size(if (compact) 21.dp else 25.dp), tint = ink)
        if (label.isNotEmpty()) {
            if (icon != null) Spacer(Modifier.width(5.dp))
            Text(label, color = ink, fontWeight = FontWeight.Bold, fontSize = if (compact) 16.sp else 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ChoiceDialog(title: String, choices: List<String>, current: Int,
                         dismiss: () -> Unit, choose: (Int) -> Unit) {
    val focus = remember { FocusRequester() }
    val initial = current.takeIf { it in choices.indices } ?: 0
    var focusedOnce by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title, color = Color.White) },
        text = {
            LazyColumn(Modifier.heightIn(max = 240.dp), state = rememberLazyListState(initial),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                itemsIndexed(choices) { index, name ->
                    val modifier = if (initial == index) Modifier.focusRequester(focus) else Modifier
                    TvButton(name, modifier.fillMaxWidth(), compact = true, active = current == index) { choose(index) }
                    if (initial == index && !focusedOnce) LaunchedEffect(Unit) {
                        focus.requestFocus()
                        focusedOnce = true
                    }
                }
            }
        }, confirmButton = { TvButton("返回", click = dismiss) })
}

@Composable
fun TopBar(tab: String, select: (String) -> Unit, settings: () -> Unit, start: FocusRequester) {
    Box(Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 28.dp)) {
        Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.mark), null, Modifier.size(30.dp))
            Spacer(Modifier.width(7.dp))
            Text("MyEmby", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("首页", "媒体库", "收藏", "搜索").forEach { title ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    TvButton(title, if (tab == title) Modifier.focusRequester(start) else Modifier,
                        compact = true, transparent = true) { select(title) }
                    Box(Modifier.size(if (title == "媒体库") 52.dp else 35.dp, 3.dp)
                        .background(if (tab == title) Mint else Color.Transparent, CircleShape))
                }
            }
        }
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            TvButton("", icon = Icons.Default.Settings, transparent = true, pill = true, description = "设置", click = settings)
            Clock()
        }
    }
}

@Composable
fun BackBar(back: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 25.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        TvButton("返回", icon = Icons.AutoMirrored.Filled.ArrowBack, compact = true, transparent = true, click = back)
        Spacer(Modifier.weight(1f))
        Clock()
    }
}

@Composable
fun Art(api: Emby, loader: ImageLoader, item: Entry, full: Boolean = false) {
    val id = item.series.ifEmpty { item.id }
    val backdrop = api.image(id, "Backdrop/0", 1280)
    AsyncImage(backdrop, null, loader, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
        0f to Shade.copy(.98f), .37f to Shade.copy(.72f), .75f to Shade.copy(.04f)))
        .background(Brush.verticalGradient(0f to Shade.copy(.35f), .23f to Color.Transparent,
            .5f to Color.Transparent, (if (full) 1f else .76f) to Shade)))
}

fun minutes(ms: Long): String {
    val total = (ms + 59999) / 60000
    return if (total < 60) "$total 分钟" else "${total / 60} 小时 ${total % 60} 分钟"
}

@Composable
fun Heading(item: Entry, quality: String = "", seasons: Int = 0) {
    val data = item.raw
    val name = data.optString("SeriesName").ifBlank { item.title }
    val original = data.optString("OriginalTitle")
    Text(name, Modifier.fillMaxWidth(.71f), color = Color.White, fontWeight = FontWeight.Black,
        fontSize = when { name.length > 18 -> 29.sp; name.length > 9 -> 39.sp; else -> 56.sp },
        maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (original.isNotEmpty() && !original.equals(name, true)) {
        Text(original.uppercase(), Modifier.fillMaxWidth(.62f), color = Color.White, maxLines = 1,
            overflow = TextOverflow.Ellipsis, fontSize = 16.sp, letterSpacing = 4.sp, fontWeight = FontWeight.Medium)
    }
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        val rating = data.optDouble("CommunityRating", 0.0)
        if (rating > 0) Text(String.format(Locale.US, "★ %.1f", rating), color = Color(0xFFFFCA47),
            fontWeight = FontWeight.Bold, fontSize = 17.sp)
        val meta = listOf(data.optString("ProductionYear"), data.optJSONArray("Genres")?.optString(0).orEmpty(),
            when {
                seasons > 0 -> "共 $seasons 季"
                item.type == "Episode" -> "第${data.optInt("ParentIndexNumber")}季 第${data.optInt("IndexNumber")}集"
                item.type == "Series" -> "剧集"
                item.duration > 0 -> minutes(item.duration)
                else -> ""
            }).filter { it.isNotBlank() }.joinToString("   ·   ")
        Text(meta, color = Color.White, fontSize = 16.sp, maxLines = 1)
        if (quality.isNotBlank()) Text(quality, Modifier.border(1.dp, Dim, RoundedCornerShape(4.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp), color = Color.White, fontSize = 13.sp)
    }
}

@Composable
fun Cover(api: Emby, loader: ImageLoader, item: Entry, modifier: Modifier,
          wide: Boolean = false, episode: Boolean = false, selected: () -> Unit, click: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val landscape = wide || episode
    val caption = if (episode) "第 ${item.raw.optInt("IndexNumber")} 集" else
        item.raw.optString("SeriesName").ifEmpty { item.title }
    Column(modifier.onFocusChanged {
        focused = it.isFocused
        if (focused) selected()
    }.clickable(onClick = click)) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (landscape) 16f/9 else .69f)
            .clip(TileShape).background(Slate).border(3.dp, if (focused) Color.White else Color.Transparent, TileShape)) {
            val hasBackdrop = item.raw.optJSONArray("BackdropImageTags")?.length() ?: 0
            val kind = if (wide && hasBackdrop > 0) "Backdrop/0" else "Primary"
            AsyncImage(api.image(item.id, kind, if (landscape) 480 else 320), null, loader,
                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (episode) {
                if (focused) Icon(Icons.Default.PlayArrow, "播放", Modifier.align(Alignment.Center).size(40.dp), Color.White)
                if (item.duration > 0) Text(String.format(Locale.US, "%d:%02d", item.duration / 60000, item.duration / 1000 % 60),
                    Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Color.Black.copy(.65f), RoundedCornerShape(3.dp))
                        .padding(horizontal = 4.dp), color = Color.White, fontSize = 13.sp)
            }
            if (item.duration > 0 && item.resume > 0) Box(Modifier.align(Alignment.BottomCenter)
                .padding(7.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(.32f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth((item.resume.toFloat() / item.duration).coerceIn(0f, 1f)).background(Mint))
            }
        }
        Text(caption, Modifier.fillMaxWidth().padding(top = 5.dp, start = 3.dp), color = Color.White,
            textAlign = if (landscape) TextAlign.Start else TextAlign.Center, fontWeight = FontWeight.Bold,
            fontSize = if (wide) 15.sp else 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (wide || (!episode && item.type == "Episode")) {
            val subtitle = when {
                item.type == "Episode" -> "第${item.raw.optInt("ParentIndexNumber")}季 第${item.raw.optInt("IndexNumber")}集"
                item.resume > 0 && item.duration > item.resume -> "剩余 " + minutes(item.duration - item.resume)
                else -> item.raw.optString("ProductionYear")
            }
            Text(subtitle, Modifier.fillMaxWidth().padding(start = 3.dp), color = Dim, fontSize = 13.sp,
                maxLines = 1, textAlign = if (wide) TextAlign.Start else TextAlign.Center)
        }
    }
}
