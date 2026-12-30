package tv.myemby

import androidx.media3.common.MimeTypes
import org.json.JSONObject
import java.util.Locale

internal fun JSONObject.externalSubtitleFormat(): Pair<String, String>? {
    if (!optBoolean("IsExternal") || optInt("Index", -1) < 0) return null
    return when (optString("Codec").lowercase()) {
        "subrip", "srt" -> "srt" to MimeTypes.APPLICATION_SUBRIP
        "ssa", "ass" -> "ass" to MimeTypes.TEXT_SSA
        "webvtt", "vtt" -> "vtt" to MimeTypes.TEXT_VTT
        else -> null
    }
}

internal fun importedSubtitleFormat(name: String, content: String): Pair<String, String> {
    val lower = name.lowercase()
    val head = content.trimStart('\uFEFF', ' ', '\t', '\r', '\n').take(64)
    return when {
        lower.endsWith(".ass") || lower.endsWith(".ssa") || head.startsWith("[Script Info]") ->
            "ass" to MimeTypes.TEXT_SSA
        lower.endsWith(".vtt") || head.startsWith("WEBVTT") -> "vtt" to MimeTypes.TEXT_VTT
        else -> "srt" to MimeTypes.APPLICATION_SUBRIP
    }
}

internal data class Playback(val source: Source, val start: Long, val attempt: Int = 0,
                             val playWhenReady: Boolean = true, val fallback: Int = 0) {
    fun switchVersion(selected: Source, position: Long, resume: Boolean): Playback? {
        if (selected.id == source.id) return null
        return Playback(selected, position.coerceAtLeast(0), playWhenReady = resume)
    }
}

internal fun List<Source>.closestVersion(previous: Source) =
    firstOrNull { it.quality == previous.quality &&
        it.video?.optString("Codec").equals(previous.video?.optString("Codec"), ignoreCase = true) } ?: first()

data class Language(val code: String, val label: String = "", val forced: Boolean = false) {
    private val tag = code.lowercase().replace('_', '-')
    private val name = label.lowercase()
    val chinese = tag.substringBefore('-') in setOf("zh", "chi", "zho", "cmn", "yue") ||
        listOf("中文", "简体", "繁体", "国语", "粤语", "普通话", "chinese", "中字").any(name::contains)
    val scriptRank = when {
        !chinese -> 100
        "hant" in tag || tag.endsWith("-tw") || tag.endsWith("-hk") ||
            "繁" in name || "traditional" in name -> 2
        "hans" in tag || tag.endsWith("-cn") || "简" in name || "simplified" in name -> 0
        else -> 1
    }
    val rank = scriptRank + if (forced) 3 else 0
}

fun chineseTrack(audio: Language, subtitles: List<Language>): Int? {
    if (audio.chinese) return null
    return subtitles.indices.filter { subtitles[it].chinese }.minByOrNull { subtitles[it].rank }
}

fun speedLabel(bytes: Long, ms: Long): String {
    val kb = bytes.toDouble() / ms.coerceAtLeast(1)
    return if (kb >= 1000) String.format(Locale.US, "↓ %.2f MB/s", kb / 1000)
        else String.format(Locale.US, "↓ %.0f KB/s", kb)
}

fun addRecent(list: List<String>, term: String, max: Int = 10): List<String> {
    val value = term.trim()
    if (value.isEmpty()) return list
    return (listOf(value) + list.filterNot { it.equals(value, ignoreCase = true) }).take(max)
}

fun bufferPlan(bitrate: Long): Pair<Int, Int> {
    val max = when {
        bitrate >= 20_000_000L -> 30_000
        bitrate >= 8_000_000L -> 45_000
        else -> 60_000
    }
    return (max / 2) to max
}

private val clearestOrder = compareByDescending<Source> {
    (it.video?.optInt("Width") ?: 0).toLong() * (it.video?.optInt("Height") ?: 0)
}.thenByDescending { it.bitrate }
    .thenByDescending { it.height }

fun clearestFirst(sources: List<Source>): List<Source> = sources.sortedWith(clearestOrder)

fun orderSources(sources: List<Source>, videoSupported: (Source) -> Boolean,
                 audioSupported: (Source) -> Boolean, hardwareVideo: (Source) -> Boolean): List<Source> {
    val playable = sources.filter { videoSupported(it) && audioSupported(it) }
    val rest = sources.filterNot { it in playable }
    return playable.sortedWith(compareByDescending<Source> { hardwareVideo(it) }.then(clearestOrder)) +
        rest.sortedWith(clearestOrder)
}

fun sourceKey(s: Source): String = s.quality + "|" + s.video?.optString("Codec").orEmpty().lowercase()

fun applySourcePreference(sources: List<Source>, pref: String?, playable: (Source) -> Boolean): List<Source> {
    if (pref.isNullOrEmpty()) return sources
    val match = sources.firstOrNull { sourceKey(it) == pref && playable(it) } ?: return sources
    return listOf(match) + sources.filterNot { it.id == match.id }
}

fun shouldAutoSwitch(current: Source, alt: Source): Boolean {
    if (alt.id == current.id) return false
    val currentRank = fallbackRank(current)
    val altRank = fallbackRank(alt)
    if (altRank > currentRank) return true
    if (altRank < currentRank) return false
    return current.bitrate > 0 && alt.bitrate > 0 && current.bitrate > alt.bitrate * 13 / 10
}

private fun fallbackRank(s: Source): Int {
    val codec = s.video?.optString("Codec").orEmpty().lowercase()
    var value = 0
    if (codec in setOf("h264", "avc", "avc1")) value += 4
    if (s.height in 720..1080) value += 2
    if (s.height in 1..1080) value += 1
    return value
}

fun recommendSource(sources: List<Source>, current: Source): Source? {
    fun score(s: Source): Int {
        val codec = s.video?.optString("Codec").orEmpty().lowercase()
        var value = 0
        if (codec in setOf("h264", "avc", "avc1")) value += 2000
        if (codec in setOf("hevc", "h265", "hvc1", "hev1")) value -= 1000
        if (s.quality == "4K" || s.height >= 2160) value -= 1500
        if (s.height in 720..1080) value += 500
        value += s.height.coerceAtMost(1080) / 10
        return value
    }
    return sources.filter { it.id != current.id }.maxByOrNull { score(it) }
}
