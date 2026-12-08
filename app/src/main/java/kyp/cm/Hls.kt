package kyp.cm

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.net.URL
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class HlsSegment(val url: String, val keyUrl: String?, val iv: ByteArray?, val seq: Long)
class HlsPlaylist(val segments: List<HlsSegment>, val initUrl: String?, val unsupported: String?)

object Hls {
    fun isMaster(text: String) = text.contains("#EXT-X-STREAM-INF")

    fun resolve(base: String, rel: String): String = URL(URL(base), rel).toString()

    fun variants(base: String, text: String): List<HlsVariant> {
        val lines = text.lines().map { it.trim() }
        val out = mutableListOf<HlsVariant>()
        for (i in lines.indices) {
            val l = lines[i]
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue
            val bw = Regex("""BANDWIDTH=(\d+)""").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val res = Regex("""RESOLUTION=(\d+x\d+)""").find(l)?.groupValues?.get(1) ?: ""
            var next: String? = null
            for (j in i + 1 until lines.size) {
                if (lines[j].isNotEmpty() && !lines[j].startsWith("#")) {
                    next = lines[j]; break
                }
            }
            if (next != null) out += HlsVariant(resolve(base, next), bw, res)
        }
        return out.distinctBy { it.url }.sortedByDescending { it.bandwidth }
    }

    fun media(base: String, text: String): HlsPlaylist {
        var seq = Regex("""#EXT-X-MEDIA-SEQUENCE:(\d+)""").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        var keyUrl: String? = null
        var iv: ByteArray? = null
        var init: String? = null
        var unsupported: String? = null
        val segs = mutableListOf<HlsSegment>()
        for (raw in text.lines()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXT-X-KEY") -> {
                    when (val method = attr(l, "METHOD")) {
                        null, "NONE" -> { keyUrl = null; iv = null }
                        "AES-128" -> {
                            keyUrl = attr(l, "URI")?.let { resolve(base, it) }
                            iv = attr(l, "IV")?.let { hex(it) }
                        }
                        else -> unsupported = tr("Video dilindungi DRM ($method), tidak bisa diunduh", "DRM-protected video ($method), cannot be downloaded")
                    }
                }
                l.startsWith("#EXT-X-MAP") -> init = attr(l, "URI")?.let { resolve(base, it) }
                l.isNotEmpty() && !l.startsWith("#") -> {
                    segs += HlsSegment(resolve(base, l), keyUrl, iv, seq)
                    seq++
                }
            }
        }
        return HlsPlaylist(segs, init, unsupported)
    }

    private fun attr(line: String, name: String): String? {
        val m = Regex("""[:,]$name=("([^"]*)"|[^,]*)""").find(line) ?: return null
        val g = m.groupValues
        return if (g[1].startsWith("\"")) g[2] else g[1]
    }

    private fun hex(s: String): ByteArray? {
        val h = s.removePrefix("0x").removePrefix("0X")
        if (h.length % 2 != 0) return null
        return try {
            ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        } catch (e: Exception) {
            null
        }
    }

    fun ivFor(s: HlsSegment): ByteArray =
        s.iv ?: ByteArray(16).also { for (i in 0..7) it[15 - i] = (s.seq shr (8 * i)).toByte() }

    fun decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return c.doFinal(data)
    }
}

/** Repackages an MPEG-TS file into MP4 without re-encoding (no FFmpeg needed). */
object Remux {
    fun tsToMp4(src: File, dst: File): Boolean {
        val ex = MediaExtractor()
        var mux: MediaMuxer? = null
        var ok = false
        try {
            ex.setDataSource(src.absolutePath)
            val m = MediaMuxer(dst.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            mux = m
            val map = HashMap<Int, Int>()
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    ex.selectTrack(i)
                    map[i] = m.addTrack(f)
                }
            }
            if (map.isEmpty()) return false
            m.start()
            val buf = ByteBuffer.allocate(8 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var first = -1L
            while (true) {
                val t = ex.sampleTrackIndex
                if (t < 0) break
                buf.clear()
                val size = ex.readSampleData(buf, 0)
                if (size < 0) break
                val pts = ex.sampleTime
                if (first < 0) first = pts
                val track = map[t]
                if (track != null) {
                    info.set(0, size, maxOf(0L, pts - first),
                        if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    m.writeSampleData(track, buf, info)
                }
                ex.advance()
            }
            m.stop()
            ok = true
        } catch (e: Exception) {
            ok = false
        } finally {
            try { mux?.release() } catch (_: Exception) { }
            ex.release()
            if (!ok) dst.delete()
        }
        return ok
    }
}
