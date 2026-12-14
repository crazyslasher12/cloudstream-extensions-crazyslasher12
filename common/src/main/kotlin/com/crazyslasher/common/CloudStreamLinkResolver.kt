package com.crazyslasher.common

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Counts success only when CloudStream emits an actual playable link. The default timeout
 * allows slower third-party hosts time to resolve without leaving a request unbounded.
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
}
