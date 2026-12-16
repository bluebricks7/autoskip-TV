package io.github.bluebricks7.autoskip

import android.content.Context
import io.github.bluebricks7.autoskip.lounge.LoungeAuth
import io.github.bluebricks7.autoskip.lounge.TvList
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

  fun removeTv(screenId: String) = update { list -> list.filterNot { it.screenId == screenId } }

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

  /** Ads skipped on all TVs. */
  var skipped: Int
    get() = prefs.getInt("skipped", 0)
    set(value) = prefs.edit().putInt("skipped", value).apply()

  /** Ads skipped in the YouTube app on this phone. */
  var phoneSkipped: Int
    get() = prefs.getInt("phoneSkipped", 0)
    set(value) = prefs.edit().putInt("phoneSkipped", value).apply()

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
    const val MAX_LINES = 200
    val LOCK = Any()
  }
}
