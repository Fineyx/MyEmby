package tv.myemby

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.ImageLoader
import coil.disk.DiskCache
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
                        val api = remember(current) {
                            Emby(current, store.device, WatchPreferences(applicationContext, current), DeviceDecoders(applicationContext))
                                .also { it.helper = store.helper(current); it.helperEnabled = store.helperEnabled }
                        }
                        Browser(api, store) {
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
    var server by remember { mutableStateOf(store.lastServer) }
    var user by remember { mutableStateOf(store.lastUser) }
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
            val nextField = KeyboardActions(
                onNext = { manager.moveFocus(FocusDirection.Down) },
                onDone = { manager.moveFocus(FocusDirection.Down) })
            OutlinedTextField(server, { server = it }, field.focusRequester(focus), singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = nextField,
                label = { Text("服务器地址", color = Color.White) },
                placeholder = { Text("https://media.example.com", color = Dim) })
            OutlinedTextField(user, { user = it }, field,
                singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = nextField, label = { Text("用户名", color = Color.White) })
            OutlinedTextField(password, { password = it }, field, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = nextField,
                visualTransformation = PasswordVisualTransformation(),
                label = { Text("密码", color = Color.White) })
            if (error.isNotEmpty()) Text(error, color = Color(0xFFFFB4AA))
            Action(if (busy) "连接中…" else "登录", active = true) {
                if (!busy) scope.launch {
                    busy = true
                    error = ""
                    try {
                        if (user.isBlank()) throw Problem("请输入用户名")
                        val root = serverRoot(server)
                        store.lastServer = root
                        store.lastUser = user.trim()
                        val api = Emby(Session(root, "", ""), store.device)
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

private class Page(val mode: String, val parent: Entry? = null) {
    val entries = mutableStateListOf<Entry>()
    val grid = LazyGridState()
    val row = LazyListState()
    var selected by mutableStateOf<Entry?>(null)
    var restore: String? = null
    var term by mutableStateOf("")
    var category by mutableStateOf("全部")
    var view by mutableStateOf<Entry?>(null)
    var byName by mutableStateOf(false)
    var more by mutableStateOf(false)
    var continuing by mutableStateOf(false)
    var loaded by mutableStateOf(false)
    var season by mutableStateOf<Entry?>(null)
}

@Composable
private fun Browser(api: Emby, store: SessionStore, logout: () -> Unit) {
    val context = LocalContext.current
    val loader = remember {
        val disk = DiskCache.Builder().directory(context.cacheDir.resolve("images"))
            .maxSizeBytes(100L * 1024 * 1024).build()
        ImageLoader.Builder(context).okHttpClient(api.http).diskCache(disk).build()
    }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    val stack = remember { mutableStateListOf(Page("首页")) }
    val page = stack.last()
    var playback by remember { mutableStateOf<Playback?>(null) }
    var playToken by remember { mutableIntStateOf(0) }
    var settings by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var helperInput by remember { mutableStateOf("") }
    var helperMsg by remember { mutableStateOf("") }
    var helperBusy by remember { mutableStateOf(false) }
    var updateVersion by remember { mutableStateOf("") }
    var matchRate by remember { mutableStateOf(store.matchRate) }
    var seekStep by remember { mutableStateOf(store.seekStep) }
    var mediaCache by remember { mutableStateOf(store.mediaCache) }
    var autoSubtitles by remember { mutableStateOf(api.watch?.autoSubtitles ?: true) }
    var cacheSize by remember { mutableStateOf(0L) }
    var notice by remember { mutableStateOf("") }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun open(item: Entry) {
        stack.add(Page(if (item.type == "Series") "选集" else "详情", item))
    }
    fun play(source: Source, ms: Long, fallback: Int = 0) {
        playback = Playback(source, ms, fallback = fallback)
        playToken++
    }
    BackHandler(stack.size > 1 && playback == null) { back() }
    LaunchedEffect(settings) {
        if (settings) {
            confirm = false
            helperInput = api.helper
            helperMsg = ""
            helperBusy = false
            updateVersion = ""
            matchRate = store.matchRate
            seekStep = store.seekStep
            mediaCache = store.mediaCache
            autoSubtitles = api.watch?.autoSubtitles ?: true
            notice = ""
            cacheSize = withContext(Dispatchers.IO) { MediaCache.size(context.applicationContext) }
            updateVersion = runCatching { UpdateCheck.latest(BuildConfig.VERSION_NAME) }.getOrNull().orEmpty()
        }
    }
    val playing = playback
    if (playing != null) {
        key(playToken) {
            MoviePlayer(api, playing, { next ->
                if (page.mode == "详情" && page.parent?.id != next.source.item.id)
                    stack[stack.lastIndex] = Page("详情", next.source.item)
                playback = next
                playToken++
            }) {
                stack.first().loaded = false
                playback = null
            }
        }
        return
    }
    if (settings) AlertDialog(onDismissRequest = { settings = false },
        title = { Text(if (confirm) "退出当前账号？" else "设置", color = Color.White) },
        text = {
            if (confirm) Text("此设备将清除登录信息", color = Dim)
            else {
                val saveFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) { withFrameNanos { }; saveFocus.requestFocus() }
                Column(Modifier.width(520.dp).heightIn(max = 680.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val settingsScope = rememberCoroutineScope()
                Text("MyEmby TV   v${BuildConfig.VERSION_NAME}\n${api.session.server.removeSuffix("/emby")}\n原画直放  ·  外语自动选择中文字幕", color = Dim)
                if (updateVersion.isNotEmpty()) Text("发现新版本 v$updateVersion，请到 GitHub Releases 下载更新", color = Mint, fontSize = 14.sp)
                Spacer(Modifier.height(2.dp))
                Text("电脑 Helper（局域网缓存加速）", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("电脑运行 helper/start-helper.bat，可点「自动发现」或手动填入地址。Helper 只缓存和转发原画。",
                    color = Dim, fontSize = 14.sp)
                val manager = LocalFocusManager.current
                OutlinedTextField(helperInput, { helperInput = it }, Modifier.fillMaxWidth().onPreviewKeyEvent {
                    when (it.key) {
                        Key.DirectionDown, Key.DirectionUp -> {
                            if (it.type == KeyEventType.KeyDown)
                                manager.moveFocus(if (it.key == Key.DirectionDown) FocusDirection.Down else FocusDirection.Up)
                            true
                        }
                        else -> false
                    }
                }, singleLine = true, label = { Text("Helper 地址", color = Color.White) },
                    placeholder = { Text("http://192.168.1.20:8099", color = Dim) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { manager.moveFocus(FocusDirection.Down) }))
                val good = helperMsg == "已关闭 Helper" || helperMsg.startsWith("Helper 连接成功")
                Text(when {
                    helperBusy -> "测试中…"
                    helperMsg.isNotEmpty() -> helperMsg
                    api.helper.isNotEmpty() && api.helperEnabled -> "已启用：${api.helper}"
                    api.helper.isNotEmpty() -> "Helper 连接失败，当前直连：${api.helper}"
                    else -> "未启用，播放直连 Emby"
                }, color = if (helperMsg.isEmpty() || good) Dim else Color(0xFFFFB4AA), fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvButton(if (helperBusy) "测试中…" else "保存并测试", Modifier.focusRequester(saveFocus),
                        active = true, compact = true) {
                        if (!helperBusy) settingsScope.launch {
                            helperBusy = true
                            helperMsg = ""
                            try {
                                val value = helperInput.trim()
                                if (value.isEmpty()) {
                                    api.helper = ""
                                    api.helperEnabled = true
                                    store.setHelper(api.session, "")
                                    store.helperEnabled = true
                                    helperInput = ""
                                    helperMsg = "已关闭 Helper"
                                } else {
                                    val normalized = helperRoot(value)
                                    helperMsg = api.testHelper(normalized)
                                    api.helper = normalized
                                    api.helperEnabled = true
                                    store.setHelper(api.session, normalized)
                                    store.helperEnabled = true
                                    helperInput = normalized
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                helperMsg = "保存失败：${e.hint()}"
                            } finally { helperBusy = false }
                        }
                    }
                    TvButton("关闭 Helper", compact = true) {
                        if (!helperBusy) {
                            api.helper = ""
                            api.helperEnabled = true
                            store.setHelper(api.session, "")
                            store.helperEnabled = true
                            helperInput = ""
                            helperMsg = "已关闭 Helper"
                        }
                    }
                    TvButton("自动发现", compact = true) {
                        if (!helperBusy) settingsScope.launch {
                            helperBusy = true
                            helperMsg = "正在搜索局域网 Helper…"
                            try {
                                val found = HelperDiscovery.find()
                                if (found == null) {
                                    helperMsg = "未发现 Helper，请确认电脑已启动 0.1.2 或更新版本"
                                } else {
                                    val normalized = helperRoot(found)
                                    helperMsg = api.testHelper(normalized)
                                    if (helperMsg.startsWith("Helper 连接成功")) {
                                        api.helper = normalized
                                        api.helperEnabled = true
                                        helperInput = normalized
                                        store.setHelper(api.session, normalized)
                                        store.helperEnabled = true
                                    }
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { helperMsg = "自动发现失败：${e.hint()}" }
                            finally { helperBusy = false }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvButton("匹配视频帧率：${if (matchRate) "开" else "关"}", compact = true) {
                        matchRate = !matchRate
                        store.matchRate = matchRate
                    }
                    TvButton("快进步长：${seekStep} 秒", compact = true) {
                        seekStep = if (seekStep == 10) 30 else 10
                        store.seekStep = seekStep
                    }
                }
                Text("开启后播放 24 帧等影片会自动切换到匹配的显示刷新率，画面异常时可关闭。",
                    color = Dim, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvButton("硬盘预缓冲：${if (mediaCache) "开" else "关"}", compact = true) {
                        mediaCache = !mediaCache
                        store.mediaCache = mediaCache
                    }
                    TvButton("自动中文字幕：${if (autoSubtitles) "开" else "永久关闭"}", compact = true) {
                        autoSubtitles = !autoSubtitles
                        api.watch?.autoSubtitles = autoSubtitles
                    }
                }
                Text("硬盘预缓冲会把播放过的数据缓存到本地（最多 512 MB），回退和重试更快；关闭后不写入本地缓存。" +
                    "自动中文字幕永久关闭后，所有影片默认不自动开启字幕，仍可手动选择字幕。",
                    color = Dim, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvButton("清空搜索历史", compact = true) {
                        store.clearSearchHistory()
                        notice = "已清空搜索历史"
                    }
                    TvButton("清除图片缓存", compact = true) {
                        settingsScope.launch {
                            loader.memoryCache?.clear()
                            loader.diskCache?.clear()
                            notice = "已清除图片缓存"
                        }
                    }
                    TvButton("清除媒体缓存（${cacheSize / 1024 / 1024} MB）", compact = true) {
                        settingsScope.launch {
                            withContext(Dispatchers.IO) { MediaCache.clear(context.applicationContext) }
                            cacheSize = 0
                            notice = "已清除媒体缓存"
                        }
                    }
                }
                if (notice.isNotEmpty()) Text(notice, color = Mint, fontSize = 13.sp)
            }
            }
        },
        confirmButton = { TvButton(if (confirm) "确认退出" else "退出登录") {
            if (confirm) logout() else confirm = true
        } }, dismissButton = { TvButton(if (confirm) "取消" else "返回") {
            if (confirm) confirm = false else settings = false
        } })
    key(page) {
        when (page.mode) {
            "选集" -> Episodes(api, loader, page, ::back, ::open)
            "详情" -> Details(api, loader, page.parent!!, ::back, ::play) {
                stack.filter { it.mode == "收藏" }.forEach { it.loaded = false }
            }
            else -> Shelf(api, loader, page, ::open, ::play, { confirm = false; settings = true }) { name ->
                while (stack.size > 1) back()
                if (name != "首页") stack.add(Page(name))
            }
        }
    }
}

@Composable
private fun Shelf(api: Emby, loader: ImageLoader, page: Page, open: (Entry) -> Unit,
                  play: (Source, Long) -> Unit, settings: () -> Unit, select: (String) -> Unit) {
    val home = page.mode == "首页"
    val search = page.mode == "搜索"
    val scope = rememberCoroutineScope()
    val manager = LocalFocusManager.current
    val context = LocalContext.current
    val store = remember { SessionStore(context.applicationContext) }
    val start = remember { FocusRequester() }
    val inputFocus = remember { FocusRequester() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var input by remember { mutableStateOf(page.term) }
    var history by remember { mutableStateOf(emptyList<String>()) }
    var views by remember { mutableStateOf(emptyList<Entry>()) }
    var picking by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf<(() -> Unit)?>(null) }
    val lastView = page.view
    fun pickView() {
        if (busy) return
        busy = true
        error = ""
        retry = null
        scope.launch {
            try {
                if (views.isEmpty()) views = api.views()
                picking = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.hint(); retry = ::pickView }
            finally { busy = false }
        }
    }
    fun load(reset: Boolean) {
        if (busy) return
        busy = true
        error = ""
        retry = null
        if (reset && !home) {
            // The filter has already changed. Never append to results from the previous query.
            page.more = false
            page.loaded = false
            page.entries.clear()
        }
        scope.launch {
            try {
                val offset = if (reset) 0 else page.entries.size
                val recent = if (home) try { api.resume() } catch (e: Problem) {
                    if (e.reason.endsWith("404")) emptyList() else throw e
                } else emptyList()
                val items = recent.ifEmpty {
                    api.items(offset, page.category, page.view?.id.orEmpty(), page.term, page.mode == "收藏", page.byName)
                }
                if (reset) {
                    page.entries.clear()
                    page.more = false
                    if (!home) page.grid.requestScrollToItem(0)
                }
                page.continuing = recent.isNotEmpty()
                val ids = page.entries.mapTo(mutableSetOf()) { it.id }
                page.entries.addAll(items.filter { ids.add(it.id) })
                page.more = !home && items.size == 30 && page.entries.size > offset
                page.loaded = true
                if (reset) {
                    page.selected = page.entries.find { it.id == page.selected?.id } ?: page.entries.firstOrNull()
                    if (page.restore?.let { it !in ids } == true) page.restore = null
                    if (search) page.restore = page.entries.firstOrNull()?.id
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.hint(); retry = { load(reset) } }
            finally { busy = false }
        }
    }
    fun submitSearch() {
        val term = input.trim()
        if (busy || term.isEmpty()) return
        store.addSearch(term)
        history = store.searchHistory()
        page.term = term
        load(true)
    }
    LaunchedEffect(search) { if (search) history = store.searchHistory() }
    LaunchedEffect(search, input) {
        if (!search) return@LaunchedEffect
        val term = input.trim()
        if (term.isEmpty() || term == page.term) return@LaunchedEffect
        delay(700)
        submitSearch()
    }
    LaunchedEffect(Unit) {
        if (page.restore == null || !page.loaded) {
            if (search) inputFocus.requestFocus() else start.requestFocus()
        }
        if (!page.loaded && (!search || page.term.isNotEmpty())) load(true)
    }
    fun detail(item: Entry) {
        page.restore = item.id
        open(item)
    }
    if (picking) AlertDialog(onDismissRequest = { picking = false },
        title = { Text("选择媒体库", color = Color.White) },
        text = {
            LazyColumn(Modifier.heightIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(listOf<Entry?>(null) + views) { view ->
                    TvButton(view?.title ?: "全部媒体库", Modifier.fillMaxWidth(), compact = true,
                        active = lastView?.id == view?.id) {
                        page.view = view
                        page.category = "全部"
                        picking = false
                        load(true)
                    }
                }
            }
        }, confirmButton = { TvButton("返回") { picking = false } })
    Box(Modifier.fillMaxSize().background(Shade)) {
        val hero = page.selected
        if (home && hero != null) Art(api, loader, hero)
        Column {
            TopBar(page.mode, { if (it != page.mode) select(it) else if (!search) load(true) }, settings, start)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) TvButton("$error · 重试") { retry?.invoke() }
            if (home && hero != null) {
                Home(api, loader, page, hero, ::detail, play)
                return@Column
            }
            if (search) Column {
                Row(Modifier.fillMaxWidth().padding(horizontal = 26.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(input, { input = it }, Modifier.weight(1f).focusRequester(inputFocus).onPreviewKeyEvent {
                        when (it.key) {
                            Key.DirectionDown, Key.DirectionUp -> {
                                if (it.type == KeyEventType.KeyDown)
                                    manager.moveFocus(if (it.key == Key.DirectionDown) FocusDirection.Down else FocusDirection.Up)
                                true
                            }
                            else -> false
                        }
                    }, singleLine = true, placeholder = { Text("输入片名", color = Dim) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submitSearch() }, onDone = { submitSearch() }))
                    TvButton("搜索", icon = Icons.Default.Search) { submitSearch() }
                }
                if (input.isBlank() && history.isNotEmpty()) LazyRow(
                    Modifier.fillMaxWidth().padding(horizontal = 26.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(history) { term ->
                        TvButton(term, compact = true) {
                            input = term
                            submitSearch()
                        }
                    }
                    item {
                        TvButton("清空记录", compact = true, transparent = true) {
                            store.clearSearchHistory()
                            history = emptyList()
                        }
                    }
                }
            } else if (!home) Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf("全部", "电影", "剧集", "动漫", "纪录片").forEach { name ->
                    TvButton(name, active = page.category == name, compact = true) {
                        if (!busy && page.category != name) { page.category = name; load(true) }
                    }
                }
                Spacer(Modifier.weight(1f))
                if (page.mode == "媒体库") TvButton(lastView?.title ?: "分库", Modifier.widthIn(max = 128.dp),
                    compact = true, icon = Icons.Default.ArrowDropDown, click = ::pickView)
                TvButton(if (page.byName) "按名称" else "最新添加", icon = Icons.AutoMirrored.Filled.List,
                    compact = true, transparent = true) {
                    if (!busy) { page.byName = !page.byName; load(true) }
                }
            }
            if (!busy && error.isEmpty() && page.loaded && page.entries.isEmpty()) Text(
                if (page.mode == "收藏") "还没有收藏，进入影片详情按心形按钮即可收藏" else "暂无内容",
                Modifier.padding(28.dp), color = Dim)
            if (!home) LazyVerticalGrid(GridCells.Fixed(6), state = page.grid,
                contentPadding = PaddingValues(22.dp, 9.dp, 22.dp, 20.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(19.dp)) {
                items(page.entries, key = { it.id }) { item ->
                    val focus = remember { FocusRequester() }
                    Restore(page, item, focus)
                    Cover(api, loader, item, Modifier.focusRequester(focus), selected = { page.selected = item }) { detail(item) }
                }
                if (page.more) item { TvButton("加载更多", compact = true) { load(false) } }
            }
        }
    }
}

@Composable
private fun Restore(page: Page, entry: Entry, focus: FocusRequester) {
    LaunchedEffect(entry.id) {
        if (page.restore == entry.id) {
            withFrameNanos { }
            focus.requestFocus()
            page.restore = null
        }
    }
}

@Composable
private fun ColumnScope.Home(api: Emby, loader: ImageLoader, page: Page, hero: Entry,
                             detail: (Entry) -> Unit, play: (Source, Long) -> Unit) {
    val action = remember { FocusRequester() }
    var rich by remember(hero) { mutableStateOf(hero) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(hero) {
        delay(260)
        try { rich = api.detail(hero.id) } catch (_: java.io.IOException) { }
        catch (_: org.json.JSONException) { }
    }
    LaunchedEffect(Unit) { if (page.restore == null) action.requestFocus() }
    Column(Modifier.weight(1f).fillMaxWidth().padding(start = 46.dp), verticalArrangement = Arrangement.Center) {
        val video = rich.raw.optJSONArray("MediaStreams").objects().find { it.optString("Type") == "Video" }
        val width = video?.optInt("Width") ?: 0
        Heading(rich, when {
            width >= 3840 -> "4K"
            width >= 1920 -> "1080P"
            width >= 1280 -> "720P"
            else -> ""
        })
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val current = rich
            val resume = current.resumeFrom(hero)
            val text = when { loading -> "连接中…"; !hero.playable -> "选集"; resume > 0 -> "继续播放"; else -> "播放" }
            TvButton(text, Modifier.focusRequester(action), icon = Icons.Default.PlayArrow, pill = true) {
                if (!hero.playable) detail(hero)
                else if (!loading) {
                    loading = true
                    scope.launch {
                        try { play(api.sources(current).first(), resume) }
                        catch (e: Exception) {
                            if (isActive) android.widget.Toast.makeText(context, e.hint(), android.widget.Toast.LENGTH_LONG).show()
                        } finally { loading = false }
                    }
                }
            }
            TvButton("详情") { detail(hero) }
        }
    }
    Text(if (page.continuing) "继续观看" else "最近入库", Modifier.padding(start = 28.dp, bottom = 12.dp),
        color = Color.White, fontWeight = FontWeight.Bold, fontSize = 21.sp)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 22.dp)) {
        val width = (maxWidth - 84.dp) / 5
        LazyRow(Modifier.padding(horizontal = 22.dp), state = page.row,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(page.entries, key = { it.id }) { item ->
                val focus = remember { FocusRequester() }
                Restore(page, item, focus)
                Cover(api, loader, item, Modifier.width(width).focusRequester(focus), wide = true,
                    selected = { page.selected = item }) { detail(item) }
            }
        }
    }
}

@Composable
private fun Episodes(api: Emby, loader: ImageLoader, page: Page, back: () -> Unit, open: (Entry) -> Unit) {
    val series = page.parent!!
    var info by remember { mutableStateOf(series) }
    var seasons by remember { mutableStateOf(emptyList<Entry>()) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    suspend fun load(season: Entry, more: Boolean = false) {
        if (!more && page.season?.id != season.id) {
            page.selected = null
            page.entries.clear()
            page.season = season
            page.more = false
            page.row.requestScrollToItem(0)
        }
        busy = true
        error = ""
        try {
            val batch = api.episodes(series.id, season.id, page.entries.size)
            val ids = page.entries.mapTo(mutableSetOf()) { it.id }
            val fresh = batch.filter { ids.add(it.id) }
            page.entries.addAll(fresh)
            page.more = fresh.isNotEmpty() && batch.size == 30
            if (page.selected == null) page.selected = page.entries.firstOrNull()
        } catch (e: Exception) { error = e.hint() }
        finally { busy = false }
    }
    LaunchedEffect(retry) {
        try {
            info = api.detail(series.id)
            seasons = api.seasons(series.id)
            val season = page.season ?: seasons.firstOrNull { it.raw.optInt("IndexNumber") > 0 } ?: seasons.firstOrNull()
            if (season == null) throw Problem("未找到可用季")
            if (page.entries.isEmpty() || error.isNotBlank()) load(season) else busy = false
        } catch (e: Exception) { error = e.hint(); busy = false }
    }
    val selected = page.selected
    Art(api, loader, info)
    Column(Modifier.fillMaxSize()) {
        BackBar(back)
        Column(Modifier.weight(1f).fillMaxWidth().padding(start = 44.dp), verticalArrangement = Arrangement.Center) {
            Heading(info, seasons = seasons.size)
            if (selected != null) {
                Spacer(Modifier.height(12.dp))
                Text("第 ${selected.raw.optInt("IndexNumber")} 集   ${selected.title}", Modifier.fillMaxWidth(.68f),
                    color = Color.White, fontWeight = FontWeight.Bold, fontSize = 23.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(selected.raw.optString("Overview"), Modifier.fillMaxWidth(.61f), color = Color.White,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
            }
        }
        if (error.isNotBlank()) TvButton("$error · 重试") { retry++ }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyRow(contentPadding = PaddingValues(horizontal = 28.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(seasons, key = { it.id }) { season ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    TvButton(season.title, transparent = true, compact = true) {
                        if (!busy && season.id != page.season?.id) scope.launch { load(season) }
                    }
                    Box(Modifier.size(60.dp, 4.dp).background(if (page.season?.id == season.id) Mint else Color.Transparent, CircleShape))
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 20.dp)) {
            val width = (maxWidth - 80.dp) / 4
            if (page.entries.isEmpty() && !busy && error.isEmpty()) Text("本季暂无剧集", Modifier.padding(24.dp), color = Dim)
            LazyRow(Modifier.padding(horizontal = 22.dp), state = page.row,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(page.entries, key = { _, item -> item.id }) { index, item ->
                    val focus = remember { FocusRequester() }
                    Restore(page, item, focus)
                    if (index == 0) LaunchedEffect(item.id) { if (page.restore == null) focus.requestFocus() }
                    Cover(api, loader, item, Modifier.width(width).focusRequester(focus), episode = true,
                        selected = { page.selected = item }) { page.restore = item.id; open(item) }
                }
                if (page.more) item { TvButton("更多剧集") { if (!busy) scope.launch { load(page.season!!, true) } } }
            }
        }
    }
}
