@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.myemby

import android.app.Activity
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioCapabilities
import org.json.JSONObject
import kotlin.math.abs

class DeviceDecoders(context: Context) {
    private val app = context.applicationContext
    private val decoders: List<MediaCodecInfo> by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
    }
    private val videoCache = mutableMapOf<String, MediaCodecInfo?>()

    private fun isSoftware(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= 29) return info.isSoftwareOnly
        val name = info.name.lowercase()
        return name.startsWith("c2.android.") || name.startsWith("omx.google.") || name.contains(".sw.")
    }

    private fun videoMime(codec: String) = when (codec.lowercase()) {
        "h264", "avc", "avc1" -> MimeTypes.VIDEO_H264
        "hevc", "h265", "hvc1", "hev1" -> MimeTypes.VIDEO_H265
        "av1", "av01" -> MimeTypes.VIDEO_AV1
        "vp9" -> MimeTypes.VIDEO_VP9
        "vp8" -> MimeTypes.VIDEO_VP8
        "mpeg2video", "mpeg2" -> MimeTypes.VIDEO_MPEG2
        "vc1" -> MimeTypes.VIDEO_VC1
        else -> null
    }

    private fun audioMime(codec: String) = when (val c = codec.lowercase()) {
        "aac" -> MimeTypes.AUDIO_AAC
        "ac3" -> MimeTypes.AUDIO_AC3
        "eac3", "eac3_joc" -> MimeTypes.AUDIO_E_AC3
        "truehd" -> MimeTypes.AUDIO_TRUEHD
        "dts", "dca" -> MimeTypes.AUDIO_DTS
        "dtshd", "dts_hd", "dts-hd" -> MimeTypes.AUDIO_DTS_HD
        "flac" -> MimeTypes.AUDIO_FLAC
        "opus" -> MimeTypes.AUDIO_OPUS
        "mp3" -> "audio/mpeg"
        "mp2" -> "audio/mpeg-L2"
        "vorbis" -> MimeTypes.AUDIO_VORBIS
        "pcm", "lpcm", "wav" -> MimeTypes.AUDIO_RAW
        else -> if (c.startsWith("pcm_")) MimeTypes.AUDIO_RAW else null
    }

    private fun profileIds(mime: String, profile: String): Set<Int>? {
        val p = profile.lowercase().trim()
        if (p.isEmpty()) return null
        return when (mime) {
            MimeTypes.VIDEO_H264 -> when {
                p.contains("high 10") -> setOf(CodecProfileLevel.AVCProfileHigh10)
                p.contains("high 4:2:2") -> setOf(CodecProfileLevel.AVCProfileHigh422)
                p.contains("high 4:4:4") -> setOf(CodecProfileLevel.AVCProfileHigh444)
                p.contains("high") -> setOf(CodecProfileLevel.AVCProfileHigh)
                p.contains("main") -> setOf(CodecProfileLevel.AVCProfileMain)
                p.contains("baseline") -> setOf(CodecProfileLevel.AVCProfileBaseline, CodecProfileLevel.AVCProfileConstrainedBaseline)
                else -> null
            }
            MimeTypes.VIDEO_H265 -> when {
                p.contains("10") -> setOf(CodecProfileLevel.HEVCProfileMain10,
                    CodecProfileLevel.HEVCProfileMain10HDR10, CodecProfileLevel.HEVCProfileMain10HDR10Plus)
                p.contains("main") -> setOf(CodecProfileLevel.HEVCProfileMain, CodecProfileLevel.HEVCProfileMain10,
                    CodecProfileLevel.HEVCProfileMain10HDR10, CodecProfileLevel.HEVCProfileMain10HDR10Plus)
                else -> null
            }
            MimeTypes.VIDEO_AV1 -> when {
                p.contains("10") -> setOf(CodecProfileLevel.AV1ProfileMain10,
                    CodecProfileLevel.AV1ProfileMain10HDR10, CodecProfileLevel.AV1ProfileMain10HDR10Plus)
                p.contains("main") -> setOf(CodecProfileLevel.AV1ProfileMain8, CodecProfileLevel.AV1ProfileMain10,
                    CodecProfileLevel.AV1ProfileMain10HDR10, CodecProfileLevel.AV1ProfileMain10HDR10Plus)
                else -> null
            }
            else -> null
        }
    }

    private val hevcLevels = listOf(
        CodecProfileLevel.HEVCMainTierLevel1 to 30, CodecProfileLevel.HEVCMainTierLevel2 to 60,
        CodecProfileLevel.HEVCMainTierLevel21 to 63, CodecProfileLevel.HEVCMainTierLevel3 to 90,
        CodecProfileLevel.HEVCMainTierLevel31 to 93, CodecProfileLevel.HEVCMainTierLevel4 to 120,
        CodecProfileLevel.HEVCMainTierLevel41 to 123, CodecProfileLevel.HEVCMainTierLevel5 to 150,
        CodecProfileLevel.HEVCMainTierLevel51 to 153, CodecProfileLevel.HEVCMainTierLevel52 to 156,
        CodecProfileLevel.HEVCMainTierLevel6 to 180, CodecProfileLevel.HEVCMainTierLevel61 to 183,
        CodecProfileLevel.HEVCMainTierLevel62 to 186,
    )

    private val avcLevels = listOf(
        CodecProfileLevel.AVCLevel1b to 9, CodecProfileLevel.AVCLevel1 to 10,
        CodecProfileLevel.AVCLevel11 to 11, CodecProfileLevel.AVCLevel12 to 12,
        CodecProfileLevel.AVCLevel13 to 13, CodecProfileLevel.AVCLevel2 to 20,
        CodecProfileLevel.AVCLevel21 to 21, CodecProfileLevel.AVCLevel22 to 22,
        CodecProfileLevel.AVCLevel3 to 30, CodecProfileLevel.AVCLevel31 to 31,
        CodecProfileLevel.AVCLevel32 to 32, CodecProfileLevel.AVCLevel4 to 40,
        CodecProfileLevel.AVCLevel41 to 41, CodecProfileLevel.AVCLevel42 to 42,
        CodecProfileLevel.AVCLevel5 to 50, CodecProfileLevel.AVCLevel51 to 51,
        CodecProfileLevel.AVCLevel52 to 52,
    )

    private fun requiredLevel(mime: String, level: Int): Int? {
        if (level <= 0) return null
        val map = when (mime) {
            MimeTypes.VIDEO_H265 -> hevcLevels
            MimeTypes.VIDEO_H264 -> avcLevels
            else -> return null
        }
        return map.firstOrNull { it.second >= level }?.first
    }

    private fun supportsVideo(info: MediaCodecInfo, mime: String, width: Int, height: Int,
                              profiles: Set<Int>?, level: Int?, requireHdr10: Boolean): Boolean {
        val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull() ?: return false
        val video = caps.videoCapabilities ?: return false
        val sizeOk = runCatching { video.isSizeSupported(width, height) }.getOrDefault(false) ||
            (width <= (video.supportedWidths?.upper ?: 0) && height <= (video.supportedHeights?.upper ?: 0))
        if (!sizeOk) return false
        val levels = caps.profileLevels
        if (profiles != null && levels.none { it.profile in profiles }) return false
        if (requireHdr10 && levels.none {
                it.profile == CodecProfileLevel.HEVCProfileMain10HDR10 || it.profile == CodecProfileLevel.HEVCProfileMain10HDR10Plus
            }) return false
        if (level != null && profiles != null) {
            val need = requiredLevel(mime, level) ?: return true
            if (levels.none { it.profile in profiles && it.level >= need }) return false
        }
        return true
    }

    private fun decoderFor(s: Source): MediaCodecInfo? {
        val video = s.video ?: return null
        val key = listOf(video.optString("Codec"), video.optInt("Width"), video.optInt("Height"),
            video.optString("Profile"), video.optInt("Level"), video.optInt("BitDepth"),
            video.optString("VideoRange")).joinToString("|")
        if (videoCache.containsKey(key)) return videoCache[key]
        val found = findVideoDecoder(video)
        videoCache[key] = found
        return found
    }

    private fun findVideoDecoder(video: JSONObject): MediaCodecInfo? {
        val mime = videoMime(video.optString("Codec")) ?: return null
        val width = video.optInt("Width").takeIf { it > 0 } ?: 1920
        val height = video.optInt("Height").takeIf { it > 0 } ?: 1080
        val range = video.optString("VideoRange").lowercase()
        val dolbyVision = "dovi" in range || "dolby" in range || "dv" == range
        val bitDepth = video.optInt("BitDepth")
        val profiles = profileIds(mime, video.optString("Profile"))
        val level = video.optInt("Level")
        val hdr = "hdr" in range || "hlg" in range || range == "hdr10plus"
        if (dolbyVision) {
            val dv = decoders.filter { info ->
                info.supportedTypes.any { it.equals(MimeTypes.VIDEO_DOLBY_VISION, true) } &&
                    supportsVideo(info, MimeTypes.VIDEO_DOLBY_VISION, width, height, null, null, false)
            }
            if (dv.isNotEmpty()) return dv.firstOrNull { !isSoftware(it) } ?: dv.first()
        }
        val candidates = decoders.filter { info ->
            info.supportedTypes.any { it.equals(mime, true) } &&
                supportsVideo(info, mime, width, height, profiles, level, hdr && bitDepth >= 10 && mime == MimeTypes.VIDEO_H265)
        }
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull { !isSoftware(it) } ?: candidates.first()
    }

    fun videoSupported(s: Source): Boolean = s.video == null || decoderFor(s) != null

    fun hardwareVideo(s: Source): Boolean = decoderFor(s)?.let { !isSoftware(it) } == true

    private fun hasDecoder(mime: String): Boolean =
        decoders.any { info -> info.supportedTypes.any { it.equals(mime, true) } }

    private fun passthrough(mime: String, stream: JSONObject): Boolean = runCatching {
        val capabilities = AudioCapabilities.getCapabilities(app)
        val format = Format.Builder()
            .setSampleMimeType(mime)
            .setChannelCount(stream.optInt("Channels").takeIf { it > 0 } ?: 2)
            .setSampleRate(stream.optInt("SampleRate").takeIf { it > 0 } ?: 48000)
            .build()
        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
        capabilities.isPassthroughPlaybackSupported(format, attributes)
    }.getOrDefault(false)

    fun audioSupported(stream: JSONObject): Boolean {
        val mime = audioMime(stream.optString("Codec")) ?: return false
        if (hasDecoder(mime)) return true
        return passthrough(mime, stream)
    }
}

fun bestDisplayMode(activity: Activity, frameRate: Float, width: Int, height: Int): Display.Mode? {
    if (frameRate <= 0f || frameRate.isNaN() || frameRate.isInfinite()) return null
    val display = activity.windowManager.defaultDisplay
    val current = display.mode ?: return null
    val targets = doubleArrayOf(frameRate.toDouble(), frameRate * 2.0, frameRate * 2.5)
    var best: Display.Mode? = null
    var bestScore = Double.POSITIVE_INFINITY
    var bestError = Double.POSITIVE_INFINITY
    for (mode in display.supportedModes) {
        if (mode.physicalWidth < 1280 || mode.physicalHeight < 720) continue
        if (mode.physicalWidth < width || mode.physicalHeight < height) continue
        val native = mode.physicalWidth == current.physicalWidth && mode.physicalHeight == current.physicalHeight
        val resolutionDifference = if (native) -1 else mode.physicalWidth - width
        for (target in targets) {
            val error = abs(mode.refreshRate - target)
            if (error <= target * 0.01) {
                val score = (target - frameRate) * 100 + resolutionDifference
                if (score < bestScore || (score == bestScore && error < bestError)) {
                    bestScore = score
                    bestError = error
                    best = mode
                }
                break
            }
        }
    }
    return best
}
