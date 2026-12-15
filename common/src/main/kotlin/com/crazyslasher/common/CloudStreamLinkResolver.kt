package com.crazyslasher.common

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Counts success only when CloudStream emits an actual playable link. The default timeout
 * allows slower third-party hosts to resolve without leaving a request unbounded.
 * loadExtractor's Boolean only reports that a matching extractor was invoked.
 */
object CloudStreamLinkResolver {
    suspend fun loadExtractorWithEmission(
        url: String,
        referer: String? = null,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        timeoutMs: Long = 25_000L
    ): Boolean {
        var emitted = false
        withTimeoutOrNull(timeoutMs) {
            loadExtractor(
                url = url,
                referer = referer,
                subtitleCallback = subtitleCallback
            ) { link ->
                emitted = true
                callback(link)
            }
        }
        return emitted
    }

    /**
     * Resolve independent mirror URLs concurrently, but collect each mirror's callbacks
     * locally and emit them in the original candidate order. This avoids callback races,
     * keeps subtitle/link ordering deterministic, and bounds pressure on extractor hosts.
     * Use only after site-specific/direct-player handling has been performed by the caller.
     */
    /**
     * Run provider-specific resolution for independent candidate URLs concurrently.
     * Callbacks are buffered per candidate and replayed in original candidate order.
     */
    suspend fun resolveCandidatesBounded(
        urls: List<String>,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        maxConcurrent: Int = 4,
        timeoutMs: Long = 30_000L,
        resolver: suspend (
            String,
            (SubtitleFile) -> Unit,
            (ExtractorLink) -> Unit
        ) -> Boolean
    ): Boolean {
        if (urls.isEmpty()) return false
        data class Resolution(
            val resolved: Boolean,
            val links: List<ExtractorLink>,
            val subtitles: List<SubtitleFile>
        )
        val semaphore = Semaphore(maxConcurrent.coerceIn(1, 6))
        val results = coroutineScope {
            urls.distinct().map { url ->
                async {
                    semaphore.withPermit {
                        val links = mutableListOf<ExtractorLink>()
                        val subtitles = mutableListOf<SubtitleFile>()
                        val resolved = try {
                            withTimeoutOrNull(timeoutMs) {
                                resolver(url, { subtitles.add(it) }, { links.add(it) })
                            } ?: false
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                        Resolution(resolved || links.isNotEmpty(), links, subtitles)
                    }
                }
            }.awaitAll()
        }
        results.forEach { result ->
            result.subtitles.forEach(subtitleCallback)
            result.links.forEach(callback)
        }
        return results.any { it.resolved }
    }

    suspend fun loadExtractorsBounded(
        urls: List<String>,
        referer: String? = null,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        maxConcurrent: Int = 4,
        timeoutMs: Long = 25_000L
    ): Boolean {
        if (urls.isEmpty()) return false
        data class Resolution(
            val links: List<ExtractorLink>,
            val subtitles: List<SubtitleFile>
        )
        val semaphore = Semaphore(maxConcurrent.coerceIn(1, 6))
        val results = coroutineScope {
            urls.distinct().map { url ->
                async {
                    semaphore.withPermit {
                        val links = mutableListOf<ExtractorLink>()
                        val subtitles = mutableListOf<SubtitleFile>()
                        withTimeoutOrNull(timeoutMs) {
                            loadExtractor(
                                url = url,
                                referer = referer,
                                subtitleCallback = { subtitles.add(it) }
                            ) { links.add(it) }
                        }
                        Resolution(links, subtitles)
                    }
                }
            }.awaitAll()
        }
        results.forEach { result ->
            result.subtitles.forEach(subtitleCallback)
            result.links.forEach(callback)
        }
        return results.any { it.links.isNotEmpty() }
    }
}
