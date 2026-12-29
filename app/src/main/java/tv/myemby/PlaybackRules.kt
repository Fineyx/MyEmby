package tv.myemby

import java.util.Locale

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
