package io.github.bluebricks7.autoskip.lounge

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException

/** A published version of the app. */
data class AppRelease(val version: String, val apkUrl: String)

/** Looks for a newer version of the app among the repository's GitHub releases. */
object Updates {
  const val RELEASES = "https://api.github.com/repos/bluebricks7/autoskip-TV/releases?per_page=30"
  const val TAG_PREFIX = "v" // as the Release workflow requires: v + versionName
  const val APK_NAME = "autoskip-TV.apk"

  /** The newest app release in GitHub's answer, if it is newer than [current]. */
  fun newerThan(current: String, releasesJson: String): AppRelease? {
    val releases =
        try {
          JSONArray(releasesJson)
        } catch (_: JSONException) {
          return null
        }
    var best: AppRelease? = null
    for (i in 0 until releases.length()) {
      val r = releases.optJSONObject(i) ?: continue
      if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
      val tag = r.optString("tag_name")
      if (!tag.startsWith(TAG_PREFIX)) continue // other parts of the project may have releases too
      // The signed APK is attached a few minutes after the release is published: until then, skip it.
      val assets = r.optJSONArray("assets") ?: continue
      val apk =
          (0 until assets.length())
              .mapNotNull { assets.optJSONObject(it) }
              .firstOrNull { it.optString("name") == APK_NAME }
              ?.optString("browser_download_url")
              ?.takeIf { it.startsWith("https://github.com/") } ?: continue
      val version = tag.removePrefix(TAG_PREFIX)
      if (best == null || isNewer(version, best.version)) best = AppRelease(version, apk)
    }
    return best?.takeIf { isNewer(it.version, current) }
  }

  /** Compares versions like 0.10.0 and 0.9.2 number by number. */
  fun isNewer(version: String, than: String): Boolean {
    val a = version.split('.').map { it.toIntOrNull() ?: 0 }
    val b = than.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(a.size, b.size)) {
      val x = a.getOrElse(i) { 0 }
      val y = b.getOrElse(i) { 0 }
      if (x != y) return x > y
    }
    return false
  }

  /** Asks GitHub. Blocks; call it off the main thread. */
  @Throws(IOException::class)
  fun check(current: String, url: String = RELEASES): AppRelease? {
    val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
    val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json").build()
    http.newCall(request).execute().use { response ->
      if (!response.isSuccessful) throw IOException("GitHub answered ${response.code}")
      return newerThan(current, response.body?.string().orEmpty())
    }
  }
}
