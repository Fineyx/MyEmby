package tv.myemby

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.CachePolicy
import kotlinx.coroutines.*

val Night = Color(0xFF07111F)
val Mint = Color(0xFF82F5CA)
val Slate = Color(0xFF1C2B3B)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent {
            val store = remember { SessionStore(applicationContext) }
            var session by remember { mutableStateOf<Session?>(null) }
            var ready by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                session = withContext(Dispatchers.IO) { store.read() }
                ready = true
            }
            MaterialTheme(colorScheme = darkColorScheme(primary = Mint, background = Night)) {
                Box(Modifier.fillMaxSize().background(Night)) {
                    val current = session
                    if (ready && current == null) Login(store) { session = it }
                    if (current != null) {
                        val api = remember(current) { Emby(current, store.device) }
                        Browser(api) {
                            store.clear()
                            session = null
                            CoroutineScope(Dispatchers.IO).launch { runCatching { api.logout() } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Action(label: String, modifier: Modifier = Modifier, active: Boolean = false, click: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val background = when { focused -> Color.White; active -> Mint; else -> Slate }
    Box(modifier.onFocusChanged { focused = it.isFocused }.clip(RoundedCornerShape(12.dp))
        .background(background).clickable(onClick = click).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(label, color = if (focused || active) Night else Color.White,
            fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Login(store: SessionStore, onLogin: (Session) -> Unit) {
    var server by remember { mutableStateOf("https://yuchu.tv") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val field = Modifier.fillMaxWidth().onPreviewKeyEvent {
        when (it.key) {
            Key.DirectionDown, Key.DirectionUp -> {
                if (it.type == KeyEventType.KeyDown)
                    manager.moveFocus(if (it.key == Key.DirectionDown) FocusDirection.Down else FocusDirection.Up)
                true
            }
            else -> false
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xFF103342), Night)))
        .padding(horizontal = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("▶  MyEmby", color = Mint, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            Text("连接你的媒体库", color = Color.White, fontSize = 19.sp)
        }
        Column(Modifier.weight(1.25f).verticalScroll(rememberScrollState()).padding(vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(server, { server = it }, field, singleLine = true,
                label = { Text("服务器地址", color = Color.White) })
            OutlinedTextField(user, { user = it }, field.focusRequester(focus),
                singleLine = true, label = { Text("用户名", color = Color.White) })
            OutlinedTextField(password, { password = it }, field, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
                label = { Text("密码", color = Color.White) })
            if (error.isNotEmpty()) Text(error, color = Color(0xFFFFB4AA))
            Action(if (busy) "连接中…" else "登录", active = true) {
                if (!busy) scope.launch {
                    busy = true
                    error = ""
                    try {
                        if (user.isBlank()) throw Problem("请输入用户名")
                        val api = Emby(Session(serverRoot(server), "", ""), store.device)
                        val result = api.login(user.trim(), password)
                        withContext(Dispatchers.IO) { store.save(result) }
                        password = ""
                        onLogin(result)
                    } catch (e: Exception) { error = e.hint() }
                    finally { busy = false }
                }
            }
        }
    }
}

private class Page(val parent: Entry? = null, val mode: String = "首页") {
    val entries = mutableStateListOf<Entry>()
    var selected by mutableStateOf<Entry?>(null)
    var term by mutableStateOf("")
    var more by mutableStateOf(false)
    var loaded by mutableStateOf(false)
    val scroll = LazyGridState()
    var restore: String? = null
}

@Composable
private fun Browser(api: Emby, logout: () -> Unit) {
    val context = LocalContext.current
    val loader = remember { ImageLoader.Builder(context).okHttpClient(api.http)
        .diskCachePolicy(CachePolicy.DISABLED).build() }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    val stack = remember { mutableStateListOf(Page()) }
    val page = stack.last()
    var playback by remember { mutableStateOf<Pair<Source, Long>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    BackHandler(stack.size > 1 && playback == null) { back() }
    val playing = playback
    if (playing != null) {
        MoviePlayer(api, playing.first, playing.second) {
            stack.forEach { if (it.mode == "继续观看") it.loaded = false }
            playback = null
        }
        return
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("退出当前账号？", color = Color.White) },
        confirmButton = { Action("退出登录") { confirm = false; logout() } },
        dismissButton = { Action("取消") { confirm = false } })
    key(page) {
        if (page.parent?.playable == true) {
            Details(api, loader, page.parent, ::back) { s, position -> playback = s to position }
        } else {
            Shelf(api, loader, page, ::back, { confirm = true }) { next ->
                if (next.mode == "首页") { while (stack.size > 1) back() }
                else {
                    if (next.parent == null) while (stack.size > 1) back()
                    stack.add(next)
                }
            }
        }
    }
}

@Composable
private fun Shelf(api: Emby, loader: ImageLoader, page: Page, back: () -> Unit,
                  logout: () -> Unit, open: (Page) -> Unit) {
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val search = page.mode == "搜索"
    val home = page.mode == "首页"
    var input by remember { mutableStateOf(page.term) }
    val first = remember { FocusRequester() }
    fun load(reset: Boolean) {
        if (busy) return
        scope.launch {
            busy = true
            error = ""
            try {
                val offset = if (reset) 0 else page.entries.size
                val result = when (page.mode) {
                    "媒体库" -> api.views()
                    "继续观看" -> api.resume()
                    else -> api.items(page.parent, page.term, offset)
                }
                if (reset) page.entries.clear()
                page.entries.addAll(result.filter { next -> page.entries.none { it.id == next.id } })
                page.more = result.size == 30 && page.entries.size > offset && page.mode != "媒体库"
                page.loaded = true
                if (reset) page.selected = page.entries.firstOrNull()
            } catch (e: Exception) { error = e.hint() }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) {
        first.requestFocus()
        if (!page.loaded && (!search || page.term.isNotEmpty())) load(true)
    }
    val hero = page.selected
    Box(Modifier.fillMaxSize()) {
        if (home && hero != null) Art(api, loader, hero)
        Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("▶ MyEmby", color = Mint, fontWeight = FontWeight.Bold, fontSize = 21.sp,
                    modifier = Modifier.weight(1f))
                if (page.parent == null) {
                    listOf("首页", "媒体库", "继续观看", "搜索").forEach { name ->
                        val active = page.mode == name
                        Action(name, if (active && !search) Modifier.focusRequester(first) else Modifier, active) {
                            if (!active) open(Page(mode = name)) else if (!search) load(true)
                        }
                    }
                    Action("退出", click = logout)
                } else Action("‹ 返回", Modifier.focusRequester(first), click = back)
            }
            if (search) Row(horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, { input = it }, Modifier.weight(1f).focusRequester(first),
                    singleLine = true, placeholder = { Text("输入片名", color = Color.LightGray) })
                Action("搜索影片") {
                    if (!busy && input.isNotBlank()) {
                        page.term = input.trim()
                        scope.launch { page.scroll.scrollToItem(0) }
                        load(true)
                    }
                }
            }
            if (home && hero != null) {
                Spacer(Modifier.height(14.dp))
                Text(hero.label, color = Color.White, fontSize = 31.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(hero.raw.optString("Overview").ifBlank {
                    listOf(if (hero.type == "Series") "剧集" else "电影",
                        hero.raw.optString("ProductionYear"), hero.raw.optString("OfficialRating"))
                        .filter { it.isNotBlank() }.joinToString("   ·   ")
                }, color = Mint,
                    modifier = Modifier.fillMaxWidth(.64f), fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(page.parent?.title ?: if (home) "最近入库" else page.mode, color = Color.White,
                fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            if (error.isNotEmpty()) Action("$error · 重试") { load(!page.loaded) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!busy && page.loaded && page.entries.isEmpty()) Text("暂无内容", color = Color.LightGray)
            LazyVerticalGrid(GridCells.Adaptive(124.dp), state = page.scroll,
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(page.entries, key = { it.id }) { item ->
                    var focus by remember { mutableStateOf(false) }
                    val card = remember { FocusRequester() }
                    LaunchedEffect(Unit) {
                        if (page.restore == item.id) {
                            withFrameNanos { }
                            card.requestFocus()
                            page.restore = null
                        }
                    }
                    val shape = RoundedCornerShape(10.dp)
                    Column(Modifier.focusRequester(card).onFocusChanged { focus = it.isFocused; if (focus) page.selected = item }
                        .clip(shape).background(if (focus) Color.White else Slate)
                        .border(3.dp, if (focus) Color.White else Color.Transparent, shape)
                        .clickable { page.restore = item.id; open(Page(item, "浏览")) }) {
                        AsyncImage(api.image(item, false), null, loader, Modifier.fillMaxWidth()
                            .aspectRatio(if (home || item.type == "Episode") 1.45f else .69f), contentScale = ContentScale.Crop)
                        if (item.duration > 0 && item.resume > 0) LinearProgressIndicator(
                            progress = { (item.resume.toFloat() / item.duration).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        Text(item.label, Modifier.padding(8.dp), color = if (focus) Night else Color.White,
                            fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (page.more && !busy) item { Action("加载更多") { load(false) } }
            }
        }
    }
}

@Composable
private fun Art(api: Emby, loader: ImageLoader, item: Entry) {
    AsyncImage(api.image(item, true), null, loader, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Night, Night.copy(alpha = .22f))))
        .background(Brush.verticalGradient(listOf(Color.Transparent, Night))))
}

@Composable
private fun Details(api: Emby, loader: ImageLoader, entry: Entry, back: () -> Unit,
                    play: (Source, Long) -> Unit) {
    var sources by remember { mutableStateOf(emptyList<Source>()) }
    var version by remember { mutableIntStateOf(0) }
    var item by remember { mutableStateOf(entry) }
    var error by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    val first = remember { FocusRequester() }
    LaunchedEffect(retry) {
        error = ""
        try {
            item = api.detail(entry.id)
            sources = api.sources(item)
        } catch (e: Exception) { error = e.hint() }
    }
    Art(api, loader, item)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(36.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Action("‹ 返回", click = back)
        Text(item.label, fontSize = 34.sp, color = Color.White, fontWeight = FontWeight.Bold)
        Text(listOf(item.raw.optString("ProductionYear"), item.title.takeIf { item.type == "Episode" }.orEmpty(),
            "${item.duration / 60000} 分钟").filter { it.isNotEmpty() }.joinToString("   ·   "), color = Mint)
        Text(item.raw.optString("Overview"), color = Color.White, maxLines = 4, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(.7f))
        val source = sources.getOrNull(version)
        when {
            source != null -> {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Action(if (item.resume > 0) "▶ 继续播放" else "▶ 播放", Modifier.focusRequester(first)) {
                        play(source, item.resume)
                    }
                    if (item.resume > 0) Action("从头播放") { play(source, 0) }
                }
                Action("版本  ·  ${source.label}   ${version + 1}/${sources.size}") {
                    version = (version + 1) % sources.size
                }
                Text("原画直放   ·   外语自动选择中文字幕", color = Mint)
                LaunchedEffect(Unit) { first.requestFocus() }
            }
            error.isNotBlank() -> {
                Action("$error · 重试", Modifier.focusRequester(first)) { retry++ }
                LaunchedEffect(Unit) { first.requestFocus() }
            }
            else -> CircularProgressIndicator()
        }
    }
}
