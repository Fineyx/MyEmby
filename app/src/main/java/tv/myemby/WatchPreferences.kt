package tv.myemby

import android.content.Context
import org.json.JSONObject

private fun JSONObject.languageKey(): String {
    val lang = Language(optString("Language"), optString("DisplayTitle"))
    if (lang.chinese) return if (lang.code == "yue" || "粤" in lang.label) "yue" else "zh"
    return when (val code = lang.code.lowercase().substringBefore('-')) {
        "eng" -> "en"
        "jpn" -> "ja"
        "kor" -> "ko"
        "fre", "fra" -> "fr"
        "deu", "ger" -> "de"
        "spa" -> "es"
        else -> code
    }
}

// A track number is valid only for the current file.
internal fun JSONObject.trackKey() = listOf(languageKey(), optString("DisplayTitle").replace('|', ' '),
    optString("Codec"), optInt("Channels"), optBoolean("IsForced")).joinToString("|")

internal fun restoredSubtitle(saved: String?, auto: Boolean, tracks: List<JSONObject>): Int? = when {
    saved == "off" -> -1
    saved == null && !auto -> -1
    else -> tracks.matchTrack(saved)
}

internal fun List<JSONObject>.matchTrack(key: String?): Int? {
    if (key.isNullOrEmpty()) return null
    val saved = key.split('|')
    if (saved.size != 5) return null
    val language = saved.first()
    return indices.filter { i ->
        val t = get(i)
        t.languageKey() == language && (language !in setOf("", "und") ||
            saved[1].isNotBlank() && saved[1] == t.optString("DisplayTitle"))
    }.maxByOrNull { i ->
        val fields = get(i).trackKey().split('|')
        var score = 0
        if (fields[4] == saved[4]) score += 16
        if (language == "zh" && Language(language, saved[1]).scriptRank ==
            Language(language, fields[1]).scriptRank) score += 8
        if (fields[1] == saved[1]) score += 4
        if (fields[2] == saved[2]) score += 2
        if (fields[3] == saved[3]) score++
        score
    }
}

class WatchPreferences(context: Context, session: Session) {
    private val prefs = context.getSharedPreferences("watch", Context.MODE_PRIVATE)
    private val account = "${session.server}|${session.user}|"
    private fun key(item: Entry) = account + item.series.ifEmpty { item.id }
    var autoplay: Boolean
        get() = prefs.getBoolean(account + "autoplay", true)
        set(value) = prefs.edit().putBoolean(account + "autoplay", value).apply()

    // When off, foreign audio no longer enables Chinese subtitles automatically. Manual choices still win.
    var autoSubtitles: Boolean
        get() = prefs.getBoolean(account + "auto_subtitles", true)
        set(value) = prefs.edit().putBoolean(account + "auto_subtitles", value).apply()

    fun source(item: Entry): String? = prefs.getString(key(item) + ":source", null)
    fun source(item: Entry, value: String) = prefs.edit().putString(key(item) + ":source", value).apply()

    fun speed(item: Entry) = prefs.getFloat(key(item) + ":rate", 1f)
    fun speed(item: Entry, rate: Float) = prefs.edit().putFloat(key(item) + ":rate", rate).apply()

    fun restore(s: Source): Source {
        val prefix = key(s.item)
        return s.copy(audio = s.audioTracks.matchTrack(prefs.getString("$prefix:audio", null)),
            subtitle = restoredSubtitle(prefs.getString("$prefix:sub", null), autoSubtitles, s.subtitles))
    }

    fun audio(s: Source, index: Int?) = prefs.edit().putString(key(s.item) + ":audio",
        index?.let { s.audioTracks.getOrNull(it)?.trackKey() }).apply()

    fun subtitle(s: Source, index: Int?) = prefs.edit().putString(key(s.item) + ":sub",
        if (index == -1) "off" else index?.let { s.subtitles.getOrNull(it)?.trackKey() }).apply()
}
