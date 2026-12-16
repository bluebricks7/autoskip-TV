package io.github.bluebricks7.autoskip.lounge

import org.json.JSONException
import org.json.JSONObject

/** Skips counted for one TV, or for the phone: all time, on [day], and ad time not watched. */
data class SkipCount(val all: Int = 0, val day: String = "", val onDay: Int = 0, val seconds: Double = 0.0) {
  /** Skips on [today], a date like 2026-12-16. */
  fun on(today: String): Int = if (day == today) onDay else 0

  fun plusSkip(today: String, secondsSaved: Double?): SkipCount =
      SkipCount(all + 1, today, on(today) + 1, seconds + (secondsSaved ?: 0.0))
}

/** Saves the counts as JSON: {"key": {"all": 3, "day": "2026-12-16", "onDay": 1, "seconds": 41.5}}. */
object SkipStats {
  const val PHONE = "phone"

  fun tvKey(screenId: String) = "tv:$screenId"

  fun decode(json: String?): Map<String, SkipCount> {
    if (json.isNullOrEmpty()) return emptyMap()
    return try {
      val obj = JSONObject(json)
      obj.keys().asSequence().associateWith { key ->
        val c = obj.getJSONObject(key)
        SkipCount(c.optInt("all"), c.optString("day"), c.optInt("onDay"), c.optDouble("seconds", 0.0))
      }
    } catch (_: JSONException) {
      emptyMap()
    }
  }

  fun encode(counts: Map<String, SkipCount>): String {
    val obj = JSONObject()
    for ((key, c) in counts) {
      obj.put(key, JSONObject().put("all", c.all).put("day", c.day).put("onDay", c.onDay).put("seconds", c.seconds))
    }
    return obj.toString()
  }

  /** "under a minute", "12 min", "3 h 05 min". */
  fun duration(seconds: Double): String {
    val minutes = (seconds / 60).toInt()
    return when {
      minutes < 1 -> "under a minute"
      minutes < 60 -> "$minutes min"
      else -> "%d h %02d min".format(minutes / 60, minutes % 60)
    }
  }
}
