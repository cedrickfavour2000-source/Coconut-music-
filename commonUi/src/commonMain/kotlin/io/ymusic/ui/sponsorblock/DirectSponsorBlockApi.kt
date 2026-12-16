package io.ymusic.ui.sponsorblock

import kmpcommon.io.buffer
import kmphttp.HttpStatusException
import kmphttp.KmpHttpClient
import kmphttp.RequestBuilder
import kmphttp.asyncSource
import kmphttp.json.JsonReader
import kmphttp.toHttpUrlOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okio.use
import projectcommon.json.doubleOrNull
import projectcommon.json.stringOrNull

/**
 * The public SponsorBlock API (sponsor.ajay.app, data CC BY-NC-SA 4.0), for builds without a
 * YMusic service. Keeps only `skip` actions; a 404 means the video has no segments.
 */
class DirectSponsorBlockApi(
    private val client: KmpHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : SponsorBlockApi {

    override suspend fun getSkipSegments(videoId: String): GetSkipSegmentsResponse {
        val url = requireNotNull("$baseUrl/api/skipSegments".toHttpUrlOrNull()) { "not a url: $baseUrl" }
            .newBuilder()
            .addQueryParameter("videoID", videoId)
            .addQueryParameter("categories", CATEGORIES)
            .build()
        val request = RequestBuilder().url(url).get().build()
        return withContext(Dispatchers.IO) {
            client.execute(request).use { response ->
                if (response.code == 404) return@use GetSkipSegmentsResponse(emptyList())
                if (!response.isSuccessful) throw HttpStatusException(response.code)
                val array = JsonReader(response.body.asyncSource().buffer()).readArray()
                GetSkipSegmentsResponse(array.mapNotNull(::segment).sortedBy { it.startTime })
            }
        }
    }

    private fun segment(element: kotlinx.serialization.json.JsonElement): SponsorBlockSegment? {
        val obj = element as? JsonObject ?: return null
        if ((obj.stringOrNull("actionType") ?: "skip") != "skip") return null
        val span = obj["segment"] as? JsonArray ?: return null
        val start = (span.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return null
        val end = (span.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
        if (end <= start) return null
        return SponsorBlockSegment(
            startTime = start,
            endTime = end,
            category = obj.stringOrNull("category") ?: "sponsor",
            videoDuration = obj.doubleOrNull("videoDuration") ?: 0.0,
        )
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://sponsor.ajay.app"
        private const val CATEGORIES =
            "[\"sponsor\",\"selfpromo\",\"interaction\",\"intro\",\"outro\",\"preview\",\"music_offtopic\",\"filler\"]"
    }
}
