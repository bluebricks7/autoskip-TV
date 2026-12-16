package io.github.bluebricks7.autoskip.lounge

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The linked TVs, saved as JSON. Each TV's name is the one the user chose (or "TV 2" and so
 * on), because YouTube calls every TV "YouTube on TV".
 */
object TvList {
  fun encode(tvs: List<LoungeAuth>): String =
      JSONArray()
          .apply {
            tvs.forEach {
              put(
                  JSONObject()
                      .put("screenId", it.screenId)
                      .put("loungeToken", it.loungeToken ?: JSONObject.NULL)
                      .put("deviceId", it.deviceId)
                      .put("name", it.screenName ?: JSONObject.NULL))
            }
          }
          .toString()

  fun decode(text: String?): List<LoungeAuth> {
    if (text.isNullOrBlank()) return emptyList()
    val array =
        try {
          JSONArray(text)
        } catch (_: JSONException) {
          return emptyList()
        }
    return (0 until array.length()).mapNotNull { i ->
      val o = array.optJSONObject(i) ?: return@mapNotNull null
      val screenId = o.optString("screenId").ifEmpty { return@mapNotNull null }
      val deviceId = o.optString("deviceId").ifEmpty { return@mapNotNull null }
      LoungeAuth(screenId, o.stringOrNull("loungeToken"), deviceId, o.stringOrNull("name"))
    }
  }

  /** Adds a TV, or replaces it if it was linked before. Keeps the order. */
  fun upsert(tvs: List<LoungeAuth>, tv: LoungeAuth): List<LoungeAuth> {
    val i = tvs.indexOfFirst { it.screenId == tv.screenId }
    return if (i < 0) tvs + tv else tvs.toMutableList().apply { this[i] = tv }
  }

  /**
   * New tokens for a TV that is still in the list, keeping the name the user chose.
   * Returns null if the TV was unlinked in the meantime.
   */
  fun withNewTokens(tvs: List<LoungeAuth>, fresh: LoungeAuth): List<LoungeAuth>? {
    val saved = tvs.firstOrNull { it.screenId == fresh.screenId } ?: return null
    return upsert(tvs, fresh.copy(screenName = saved.screenName ?: fresh.screenName))
  }

  /** A name for the next TV that isn't taken yet: "TV", then "TV 2", "TV 3"… */
  fun suggestName(tvs: List<LoungeAuth>): String {
    val taken = tvs.mapNotNull { it.screenName?.lowercase() }.toSet()
    if ("tv" !in taken) return "TV"
    return generateSequence(2) { it + 1 }.map { "TV $it" }.first { it.lowercase() !in taken }
  }

  private fun JSONObject.stringOrNull(name: String): String? =
      if (isNull(name)) null else optString(name).ifEmpty { null }
}
