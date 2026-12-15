package io.github.bluebricks7.autoskip

import android.content.Context
import io.github.bluebricks7.autoskip.lounge.LoungeAuth
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saved state, in the app's private storage. */
class Store(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences("autoskip", Context.MODE_PRIVATE)

  var auth: LoungeAuth?
    get() {
      val screenId = prefs.getString("screenId", null) ?: return null
      val deviceId = prefs.getString("deviceId", null) ?: return null
      return LoungeAuth(screenId, prefs.getString("loungeToken", null), deviceId, prefs.getString("screenName", null))
    }
    set(value) {
      prefs.edit()
          .putString("screenId", value?.screenId)
          .putString("loungeToken", value?.loungeToken)
          .putString("deviceId", value?.deviceId)
          .putString("screenName", value?.screenName)
          .apply()
    }

  /** Whether the user wants skipping on. */
  var enabled: Boolean
    get() = prefs.getBoolean("enabled", false)
    set(value) = prefs.edit().putBoolean("enabled", value).apply()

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
    const val MAX_LINES = 200
    val LOCK = Any()
  }
}
