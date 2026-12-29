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

internal data class Playback(val source: Source, val start: Long, val attempt: Int = 0, val playWhenReady: Boolean = true) {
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

fun bufferPlan(bitrate: Long): Pair<Int, Int> {
    val max = when {
        bitrate >= 20_000_000L -> 30_000
        bitrate >= 8_000_000L -> 45_000
        else -> 60_000
    }
    return (max / 2) to max
}

fun clearestFirst(sources: List<Source>): List<Source> = sources.sortedWith(
    compareByDescending<Source> { (it.video?.optInt("Width") ?: 0).toLong() * (it.video?.optInt("Height") ?: 0) }
        .thenByDescending { it.bitrate }
        .thenByDescending { it.height }
)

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
