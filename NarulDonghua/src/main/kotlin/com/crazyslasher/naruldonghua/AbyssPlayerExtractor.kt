package com.crazyslasher.naruldonghua

import android.util.Base64
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException

/**
 * Local AbyssPlayer resolver based on the public player payload format:
 * datas -> Base64 JSON -> AES-CTR media manifest -> signed /sora stream URLs.
 * No third-party decrypt service is involved.
 */
class AbyssPlayerExtractor : ExtractorApi() {
    override val name = "AbyssPlayer"
    override val mainUrl = "https://player.abyssplayer.com"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val embedUrl = url.trim()
        if (embedUrl.isBlank()) return

        val page = try {
            app.get(
                embedUrl,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "en-US,en;q=0.9"
                ),
                referer = referer,
                timeout = 15
            ).text
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        if (page.isBlank()) return

        val encoded = Regex("""datas\s*=\s*"([^"]+)"""").find(page)?.groupValues?.getOrNull(1)
            ?: return
        val root = try {
            JSONObject(String(Base64.decode(encoded, Base64.DEFAULT), Charsets.ISO_8859_1))
        } catch (_: Exception) {
            return
        }

        val slug = root.optString("slug")
        val userId = root.optString("user_id")
        val md5Id = root.optString("md5_id")
        val media = root.optString("media")
        if (slug.isBlank() || md5Id.isBlank() || media.isBlank()) return

        val manifestText = decryptMedia(userId, slug, md5Id, media) ?: return
        val manifest = try {
            JSONObject(manifestText)
        } catch (_: Exception) {
            return
        }

        val embedHost = embedUrl.substringAfter("://").substringBefore("/")
        val linkReferer = "https://$embedHost/"
        val keys = manifest.keys()
        val emitted = mutableSetOf<String>()

        while (keys.hasNext()) {
            val container = manifest.optJSONObject(keys.next()) ?: continue
            val sources = container.optJSONArray("sources") ?: continue
            val domainsArray = container.optJSONArray("domains") ?: continue
            val domains = (0 until domainsArray.length())
                .mapNotNull { domainsArray.optString(it).takeIf(String::isNotBlank) }
            if (domains.isEmpty()) continue

            for (index in 0 until sources.length()) {
                val source = sources.optJSONObject(index) ?: continue
                val label = source.optString("label")
                val size = source.optLong("size", 0L)
                val resourceId = source.optLong("res_id", 0L)
                if (size <= 0L || resourceId <= 0L) continue

                val sizeText = size.toString()
                val sub = source.optString("sub")
                val domain = domains.firstOrNull { sub.isNotBlank() && it.contains(sub, true) }
                    ?: domains[(size % domains.size).toInt()]
                val token = buildToken(md5Id, resourceId.toString(), sizeText) ?: continue
                val host = domain.removePrefix("https://").removePrefix("http://").trimEnd('/')
                val streamUrl = "https://$host/sora/$sizeText/$token"
                if (!emitted.add(streamUrl)) continue

                val displayLabel = label.ifBlank { "Video" }
                callback(
                    newExtractorLink(
                        source = name,
                        name = "$name $displayLabel",
                        url = streamUrl,
                        type = ExtractorLinkType.VIDEO
                    ) {
                        this.referer = linkReferer
                        this.quality = qualityFromLabel(label)
                        this.headers = mapOf("User-Agent" to USER_AGENT, "Referer" to linkReferer)
                    }
                )
            }
        }
    }

    private fun decryptMedia(userId: String, slug: String, md5Id: String, media: String): String? {
        return try {
            val key = md5Hex("$userId:$slug:$md5Id".toByteArray(Charsets.UTF_8))
                .toByteArray(Charsets.US_ASCII)
            val counter = key.copyOfRange(0, 16)
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(counter))
            val encrypted = ByteArray(media.length) { media[it].code.toByte() }
            cipher.doFinal(encrypted).toString(Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun buildToken(md5Id: String, resourceId: String, size: String): String? {
        return try {
            val key = md5Hex(digitBytes(size)).toByteArray(Charsets.US_ASCII)
            val counter = key.copyOfRange(0, 16)
            val plain = "/mp4/$md5Id/$resourceId/$size/$size/0"
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(counter))
            val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val inner = Base64.encodeToString(encrypted, Base64.NO_WRAP or Base64.NO_PADDING)
            Base64.encodeToString(inner.toByteArray(Charsets.US_ASCII), Base64.NO_WRAP or Base64.NO_PADDING)
        } catch (_: Exception) {
            null
        }
    }

    private fun digitBytes(size: String): ByteArray = ByteArray(size.length) { index ->
        val char = size[index]
        if (char in '0'..'9') (char - '0').toByte() else 0
    }

    private fun md5Hex(input: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(input)
        return buildString(digest.size * 2) {
            digest.forEach { byte ->
                val value = byte.toInt() and 0xff
                append(HEX[value ushr 4])
                append(HEX[value and 0x0f])
            }
        }
    }

    private fun qualityFromLabel(label: String): Int {
        val digits = Regex("""(\d{3,4})""").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return when {
            digits == null -> Qualities.Unknown.value
            digits >= 2160 -> Qualities.P2160.value
            digits >= 1440 -> Qualities.P1440.value
            digits >= 1080 -> Qualities.P1080.value
            digits >= 720 -> Qualities.P720.value
            digits >= 480 -> Qualities.P480.value
            digits >= 360 -> Qualities.P360.value
            digits >= 240 -> Qualities.P240.value
            else -> Qualities.P144.value
        }
    }

    private companion object {
        const val HEX = "0123456789abcdef"
    }
}
