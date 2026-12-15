package com.crazyslasher.common

import com.lagradost.cloudstream3.newSubtitleFile
import org.jsoup.Jsoup
import java.net.URI

/**
 * Finds subtitle files explicitly exposed by a provider's own episode/player HTML.
 *
 * This never guesses a subtitle URL or translates a video. It only emits real
 * SRT/VTT/ASS/SSA/SUB/TTML assets found in track elements, data attributes, or
 * script payloads, preserving a page Referer for hosts that require it.
 */
object SiteSubtitleDiscovery {
    private val subtitleExtension = Regex("""(?i)\.(?:vtt|srt|ass|ssa|sub|ttml)(?:$|[?#])""")
    private val urlPattern = Regex("""(?i)(?:https?:)?//[^\s"'<>]+?\.(?:vtt|srt|ass|ssa|sub|ttml)(?:\?[^\s"'<>]*)?""")

    suspend fun emitFromHtml(
        html: String,
        pageUrl: String,
        subtitleCallback: (com.lagradost.cloudstream3.SubtitleFile) -> Unit
    ) {
        if (html.isBlank() || pageUrl.isBlank()) return
        val document = runCatching { Jsoup.parse(html, pageUrl) }.getOrNull() ?: return
        val discovered = linkedMapOf<String, String>()

        fun add(raw: String?, label: String?) {
            val value = raw?.trim()?.replace("\\/", "/")?.replace("&amp;", "&") ?: return
            if (value.isBlank() || value.startsWith("data:", true)) return
            val absolute = runCatching { URI(pageUrl).resolve(value).toString() }.getOrNull() ?: return
            val uri = runCatching { URI(absolute) }.getOrNull() ?: return
            if (uri.scheme !in setOf("http", "https") || !subtitleExtension.containsMatchIn(uri.rawPath.orEmpty())) return
            val rawLabel = label?.trim().orEmpty().ifBlank { uri.rawPath.substringAfterLast('/') }
            val normalized = normalizeLabel(rawLabel)
            discovered.putIfAbsent(absolute, normalized)
        }

        document.select("track[src], a[href], source[src], [data-subtitle], [data-caption], [data-file]").forEach { element ->
            val rawValues = listOf("src", "href", "data-subtitle", "data-caption", "data-file", "data-src")
                .mapNotNull { key -> element.attr(key).takeIf { it.isNotBlank() } }
            if (rawValues.isNotEmpty()) {
                val label = element.attr("srclang").ifBlank {
                    element.attr("label").ifBlank {
                        element.attr("data-language").ifBlank {
                            element.attr("data-lang").ifBlank { element.text() }
                        }
                    }
                }
                rawValues.forEach { raw -> add(raw, label) }
            }
        }

        val scriptText = document.select("script").joinToString("\n") { it.data().ifBlank { it.html() } }
            .replace("\\/", "/").replace("&amp;", "&")
        for (match in urlPattern.findAll(scriptText)) {
            val raw = match.value.trimEnd(')', ']', '}', ',', ';', '\\')
            val label = when {
                raw.contains("english", true) || Regex("""(?i)(?:^|[/_.-])en(?:g)?(?:[/_.-]|$)""").containsMatchIn(raw) -> "English"
                raw.contains("multi", true) -> "Multi Sub"
                else -> null
            }
            add(raw, label)
        }

        for ((url, label) in discovered) {
            runCatching {
                subtitleCallback(newSubtitleFile(label, url) {
                    headers = mapOf("Referer" to pageUrl)
                })
            }
        }
    }

    private fun normalizeLabel(value: String): String {
        val label = value.trim().replace(Regex("""\s+"""), " ")
        val lower = label.lowercase()
        val languageToken = label.substringBefore('?').substringBefore('#').substringAfterLast('/').substringBeforeLast('.').lowercase()
        return when {
            languageToken == "en" || languageToken == "eng" || languageToken.startsWith("en-") || languageToken.startsWith("en_") || languageToken.contains("english") -> "English"
                lower.startsWith("en_") || lower.contains("english") -> "English"
            lower.contains("multi") -> "Multi Sub"
            languageToken == "zh" || languageToken == "zho" || languageToken == "chi" || languageToken.startsWith("zh-") || languageToken.contains("chinese") -> "Chinese"
                lower.startsWith("zh-") || lower.contains("chinese") -> "Chinese"
            label.isBlank() -> "Subtitles"
            else -> label
        }
    }
}
