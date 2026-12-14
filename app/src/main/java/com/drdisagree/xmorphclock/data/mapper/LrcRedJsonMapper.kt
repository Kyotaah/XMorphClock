package com.drdisagree.xmorphclock.data.mapper

import org.json.JSONObject

internal object LrcRedJsonMapper {

    fun hits(json: String): List<LrcRedHit> = runCatching {
        val hits = JSONObject(json).optJSONArray(HITS) ?: return emptyList()
        (0 until hits.length()).mapNotNull { index ->
            val hit = hits.optJSONObject(index) ?: return@mapNotNull null
            val isrc = hit.optString(ISRC).takeIf { ISRC_PATTERN.matches(it) } ?: return@mapNotNull null
            LrcRedHit(
                isrc = isrc,
                title = hit.optString(TITLE),
                artist = hit.optString(ARTIST).takeIf { it.isNotBlank() },
                seconds = hit.optDouble(DURATION).takeIf { !it.isNaN() && it > 0.0 }
            )
        }
    }.getOrDefault(emptyList())

    private val ISRC_PATTERN = Regex("""^[A-Z]{2}[A-Z0-9]{3}\d{7}$""")
    private const val HITS = "hits"
    private const val ISRC = "isrc"
    private const val TITLE = "title"
    private const val ARTIST = "artist"
    private const val DURATION = "duration"
}
