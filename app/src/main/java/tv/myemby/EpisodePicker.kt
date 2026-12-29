package tv.myemby

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Some servers ignore StartItemId. Locate the actual item in server order, including merged episodes.
internal class EpisodeList(
    val current: Entry,
    private val fetchSeasons: suspend () -> List<Entry>,
    private val fetchPage: suspend (String, Int) -> List<Entry>
) {
    private val lock = Mutex()
    private val cache = mutableMapOf<String, MutableList<Entry>>()
    private val complete = mutableSetOf<String>()
    private var seasons = emptyList<Entry>()

    suspend fun seasons() = lock.withLock {
        if (seasons.isEmpty()) seasons = fetchSeasons()
        if (seasons.isEmpty()) throw Problem("没有可选的季")
        seasons
    }

    fun currentSeason(all: List<Entry>): Entry {
        val id = current.raw.optString("SeasonId").ifBlank { current.raw.optString("ParentId") }
        return all.find { it.id == id } ?: all.find {
            it.raw.optInt("IndexNumber", -1) == current.raw.optInt("ParentIndexNumber", -2)
        } ?: throw Problem("未找到当前季")
    }

    suspend fun page(season: Entry, more: Boolean = false): Pair<List<Entry>, Boolean> = lock.withLock {
        val entries = cache.getOrPut(season.id) { mutableListOf() }
        if (season.id !in complete && (entries.isEmpty() || more)) {
            val batch = fetchPage(season.id, entries.size)
            val seen = entries.mapTo(mutableSetOf()) { it.id }
            val fresh = batch.filter { seen.add(it.id) }
            entries.addAll(fresh)
            if (batch.size < 30 || fresh.isEmpty()) complete.add(season.id)
        }
        entries.toList() to (season.id !in complete)
    }

    suspend fun around(season: Entry): Pair<List<Entry>, Boolean> {
        var result = page(season)
        while (result.second && result.first.none { it.id == current.id }) result = page(season, true)
        return result
    }

    suspend fun next(): Entry? {
        val all = seasons()
        val season = currentSeason(all)
        var (entries, more) = around(season)
        val index = entries.indexOfFirst { it.id == current.id }
        if (index < 0) throw Problem("未找到当前集")
        if (index == entries.lastIndex && more) entries = page(season, true).first
        entries.getOrNull(index + 1)?.let { return it }
        if (season.raw.optInt("IndexNumber", -1) == 0) return null
        for (later in all.drop(all.indexOf(season) + 1)) {
            if (later.raw.optInt("IndexNumber", -1) != 0)
                page(later).first.firstOrNull { it.id != current.id }?.let { return it }
        }
        return null
    }
}

@Composable
internal fun EpisodePicker(list: EpisodeList, choose: (Entry) -> Unit, dismiss: () -> Unit) {
    var seasons by remember { mutableStateOf(emptyList<Entry>()) }
    var currentSeason by remember { mutableStateOf<Entry?>(null) }
    var active by remember { mutableStateOf<Entry?>(null) }
    var entries by remember { mutableStateOf(emptyList<Entry>()) }
    var error by remember { mutableStateOf("") }
    var more by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var request by remember { mutableIntStateOf(0) }
    var append by remember { mutableStateOf(false) }
    val grid = rememberLazyGridState()
    val tabs = rememberLazyListState()
    val focus = remember { FocusRequester() }
    var target by remember { mutableIntStateOf(-1) }
    LaunchedEffect(request) {
        loading = true
        error = ""
        try {
            if (active == null) {
                seasons = list.seasons()
                currentSeason = runCatching { list.currentSeason(seasons) }.getOrNull()
                active = currentSeason ?: seasons.first()
                tabs.requestScrollToItem(seasons.indexOf(active).coerceAtLeast(0))
            }
            val season = active!!
            val result = if (!append && season == currentSeason) list.around(season) else list.page(season, append)
            target = if (append) entries.size.coerceAtMost(result.first.lastIndex)
                else result.first.indexOfFirst { it.id == list.current.id }.coerceAtLeast(0)
            entries = result.first
            more = result.second
            grid.requestScrollToItem(target.coerceAtLeast(0))
        } catch (e: Exception) { error = e.hint() }
        finally { loading = false }
    }

    AlertDialog(onDismissRequest = dismiss, title = { Text("选集", color = Color.White) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LazyRow(state = tabs, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(seasons, key = { it.id }) { season ->
                        TvButton(season.title, compact = true, active = season == active) {
                            if (!loading && active != season) {
                                active = season
                                entries = emptyList()
                                append = false
                                more = false
                                request++
                            }
                        }
                    }
                }
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    error.isNotEmpty() -> TvButton("$error · 重试", compact = true) { request++ }
                    entries.isEmpty() -> Text("本季暂无剧集", color = Dim)
                    else -> LazyVerticalGrid(GridCells.Fixed(4), state = grid, modifier = Modifier.heightIn(max = 180.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(entries, key = { _, item -> item.id }) { index, item ->
                            val current = item.id == list.current.id
                            TvButton("第${item.raw.optInt("IndexNumber")}集",
                                if (index == target) Modifier.focusRequester(focus) else Modifier,
                                compact = true, active = current) { if (current) dismiss() else choose(item) }
                            if (index == target) LaunchedEffect(request) { focus.requestFocus() }
                        }
                        if (more) item { TvButton("更多", compact = true) { append = true; request++ } }
                    }
                }
            }
        }, confirmButton = { TvButton("返回播放", compact = true, click = dismiss) })
}
