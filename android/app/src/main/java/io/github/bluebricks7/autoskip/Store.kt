package io.github.bluebricks7.autoskip

import android.content.Context
import io.github.bluebricks7.autoskip.lounge.LoungeAuth
import io.github.bluebricks7.autoskip.lounge.Schedule
import io.github.bluebricks7.autoskip.lounge.SkipCount
import io.github.bluebricks7.autoskip.lounge.SkipStats
import io.github.bluebricks7.autoskip.lounge.TvList
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/** Saved state, in the app's private storage. */
class Store(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences("autoskip", Context.MODE_PRIVATE)

  /** The linked TVs. Their tokens work like passwords: never log them. */
  val tvs: List<LoungeAuth>
    get() =
        synchronized(LOCK) {
          migrateSingleTv()
          TvList.decode(prefs.getString(TVS, null))
        }

  fun saveTv(tv: LoungeAuth) = update { TvList.upsert(it, tv) }

  /** New tokens for a TV, unless it was unlinked meanwhile. Keeps the name the user chose. */
  fun saveNewTokens(tv: LoungeAuth) = update { TvList.withNewTokens(it, tv) ?: it }

  fun renameTv(screenId: String, name: String) = update { list ->
    list.map { if (it.screenId == screenId) it.copy(screenName = name) else it }
  }

  fun removeTv(screenId: String) {
    update { list -> list.filterNot { it.screenId == screenId } }
    for (key in listOf(PAUSED, LAST_LINKED, WARNED)) changeTimes(key) { it.remove(screenId) }
    synchronized(LOCK) {
      prefs.edit().putString(COUNTS, SkipStats.encode(counts - SkipStats.tvKey(screenId))).commit()
    }
  }

  private fun update(change: (List<LoungeAuth>) -> List<LoungeAuth>) {
    synchronized(LOCK) {
      migrateSingleTv()
      prefs.edit().putString(TVS, TvList.encode(change(TvList.decode(prefs.getString(TVS, null))))).commit()
    }
  }

  /** Versions before 0.4.0 kept one TV in separate keys. */
  private fun migrateSingleTv() {
    val screenId = prefs.getString("screenId", null)
    if (prefs.contains(TVS) || screenId == null) return
    val deviceId = prefs.getString("deviceId", null)
    val old =
        if (deviceId == null) emptyList()
        else listOf(LoungeAuth(screenId, prefs.getString("loungeToken", null), deviceId, "TV"))
    prefs.edit()
        .putString(TVS, TvList.encode(old))
        .remove("screenId")
        .remove("loungeToken")
        .remove("deviceId")
        .remove("screenName")
        .commit()
  }

  /** Whether the user wants TV skipping on. */
  var enabled: Boolean
    get() = prefs.getBoolean("enabled", false)
    set(value) = prefs.edit().putBoolean("enabled", value).apply()

  /** Ads skipped on all TVs, ever (including TVs since unlinked). */
  val skipped: Int
    get() = prefs.getInt("skipped", 0)

  /** Ads skipped in the YouTube app on this phone, ever. */
  val phoneSkipped: Int
    get() = prefs.getInt("phoneSkipped", 0)

  // ------------------------------------------------------------ stats

  /** Counts per TV ([SkipStats.tvKey]) and for the phone ([SkipStats.PHONE]). Kept from 0.5.0 on. */
  val counts: Map<String, SkipCount>
    get() = SkipStats.decode(prefs.getString(COUNTS, null))

  fun recordTvSkip(screenId: String, secondsSaved: Double?) =
      record(SkipStats.tvKey(screenId), "skipped", secondsSaved)

  fun recordPhoneSkip() = record(SkipStats.PHONE, "phoneSkipped", null)

  private fun record(key: String, total: String, secondsSaved: Double?) {
    synchronized(LOCK) {
      val all = counts
      val updated = all + (key to (all[key] ?: SkipCount()).plusSkip(today(), secondsSaved))
      prefs.edit().putString(COUNTS, SkipStats.encode(updated)).putInt(total, prefs.getInt(total, 0) + 1).commit()
    }
  }

  fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())

  // ------------------------------------------------------------ pauses and quiet hours

  /** When skipping on a TV starts again, if it's paused. [Schedule.UNTIL_RESUMED] for no end. */
  fun pausedUntil(screenId: String): Long? =
      times(PAUSED)[screenId]?.takeIf { Schedule.isPaused(it, System.currentTimeMillis()) }

  fun pause(screenId: String, until: Long?) = changeTimes(PAUSED) {
    if (until == null) it.remove(screenId) else it.put(screenId, until)
  }

  var quietOn: Boolean
    get() = prefs.getBoolean("quietOn", false)
    set(value) = prefs.edit().putBoolean("quietOn", value).apply()

  /** Minutes after midnight. */
  var quietStart: Int
    get() = prefs.getInt("quietStart", 22 * 60)
    set(value) = prefs.edit().putInt("quietStart", value).apply()

  var quietEnd: Int
    get() = prefs.getInt("quietEnd", 7 * 60)
    set(value) = prefs.edit().putInt("quietEnd", value).apply()

  fun inQuietHours(): Boolean {
    if (!quietOn) return false
    val now = Calendar.getInstance()
    return Schedule.inQuietHours(now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE), quietStart, quietEnd)
  }

  /** Whether to press Skip on this TV right now. */
  fun skipAllowed(screenId: String): Boolean = pausedUntil(screenId) == null && !inQuietHours()

  // ------------------------------------------------------------ out of touch

  /** When the TV last had a working link. Counts from now for a TV not seen before. */
  fun lastLinked(screenId: String): Long =
      times(LAST_LINKED)[screenId] ?: System.currentTimeMillis().also { now -> changeTimes(LAST_LINKED) { it.put(screenId, now) } }

  fun markLinked(screenId: String) = changeTimes(LAST_LINKED) { it.put(screenId, System.currentTimeMillis()) }

  /** The [lastLinked] value of the last "out of touch" warning for the TV. */
  fun warnedFor(screenId: String): Long? = times(WARNED)[screenId]

  fun markWarned(screenId: String, lastLinked: Long) = changeTimes(WARNED) { it.put(screenId, lastLinked) }

  private fun times(key: String): Map<String, Long> {
    val obj =
        try {
          JSONObject(prefs.getString(key, null) ?: return emptyMap())
        } catch (_: JSONException) {
          return emptyMap()
        }
    return obj.keys().asSequence().associateWith { obj.getLong(it) }
  }

  private fun changeTimes(key: String, change: (JSONObject) -> Unit) {
    synchronized(LOCK) {
      val obj = JSONObject(times(key))
      change(obj)
      prefs.edit().putString(key, obj.toString()).commit()
    }
  }

  // ------------------------------------------------------------ updates

  /** When the app last asked GitHub for a newer version. */
  var lastUpdateCheck: Long
    get() = prefs.getLong("lastUpdateCheck", 0)
    set(value) = prefs.edit().putLong("lastUpdateCheck", value).apply()

  /** A newer version and its download link, once found. */
  var updateVersion: String?
    get() = prefs.getString("updateVersion", null)
    set(value) = prefs.edit().putString("updateVersion", value).apply()

  var updateUrl: String?
    get() = prefs.getString("updateUrl", null)
    set(value) = prefs.edit().putString("updateUrl", value).apply()

  /** The version the phone was last notified about, so it's only once per version. */
  var notifiedVersion: String?
    get() = prefs.getString("notifiedVersion", null)
    set(value) = prefs.edit().putString("notifiedVersion", value).apply()

  /** Recent activity, newest first. Never contains link tokens. */
  val activity: String
    get() = prefs.getString("activity", "").orEmpty()

  fun addActivity(text: String) {
    synchronized(LOCK) {
      val time = SimpleDateFormat("d MMM HH:mm:ss", Locale.getDefault()).format(Date())
      val lines = (listOf("$time  $text") + activity.lines()).filter { it.isNotBlank() }
      prefs.edit().putString("activity", lines.take(MAX_LINES).joinToString("\n")).apply()
    }
  }

  private companion object {
    const val TVS = "tvs"
    const val COUNTS = "counts"
    const val PAUSED = "pausedUntil"
    const val LAST_LINKED = "lastLinked"
    const val WARNED = "warnedFor"
    const val MAX_LINES = 200
    val LOCK = Any()
  }
}
