package io.github.bluebricks7.autoskip

import android.content.Context
import android.util.Log
import io.github.bluebricks7.autoskip.lounge.AppRelease
import io.github.bluebricks7.autoskip.lounge.Updates
import java.io.IOException
import kotlin.concurrent.thread

/** Looks for a newer version of the app on GitHub now and then, and remembers what it found. */
object UpdateCheck {
  private const val EVERY_MILLIS = 12 * 60 * 60_000L

  fun currentVersion(context: Context): String =
      context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"

  /** The newer version found by an earlier check, if this one is still older. */
  fun pending(context: Context): AppRelease? {
    val store = Store(context)
    val version = store.updateVersion ?: return null
    val url = store.updateUrl ?: return null
    return AppRelease(version, url).takeIf { Updates.isNewer(version, currentVersion(context)) }
  }

  /**
   * Asks GitHub in the background, unless it asked recently and [force] is false. [done] runs on
   * the background thread with what it found (null for no update), or isn't called if GitHub
   * couldn't be reached or it didn't ask.
   */
  fun check(context: Context, force: Boolean = false, failed: () -> Unit = {}, done: (AppRelease?) -> Unit = {}) {
    val app = context.applicationContext
    val store = Store(app)
    val now = System.currentTimeMillis()
    if (!force && now - store.lastUpdateCheck < EVERY_MILLIS) return
    store.lastUpdateCheck = now
    thread(name = "update check") {
      val found =
          try {
            Updates.check(currentVersion(app))
          } catch (e: IOException) {
            Log.i("autoskip", "update check failed: ${e.message}")
            failed()
            return@thread
          }
      store.updateVersion = found?.version
      store.updateUrl = found?.apkUrl
      done(found)
    }
  }
}
