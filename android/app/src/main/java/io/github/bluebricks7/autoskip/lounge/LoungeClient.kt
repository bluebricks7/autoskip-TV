package io.github.bluebricks7.autoskip.lounge

import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The saved link to one TV. [loungeToken] lets its holder control YouTube on the TV: never log it. */
data class LoungeAuth(
    val screenId: String,
    val loungeToken: String?,
    val deviceId: String = UUID.randomUUID().toString(),
    val screenName: String? = null,
)

interface AdListener {
  /** A new ad began. [length] and [position] are in seconds, if the TV said. */
  fun adPlaying(adKey: String?, skippable: Boolean, skipEnabled: Boolean, length: Double?, position: Double?)

  /** The current ad changed, for example because Skip became available. */
  fun adState(skipped: Boolean, skipEnabled: Boolean, position: Double?)

  /** The video itself is playing. */
  fun contentPlaying()
}

/** YouTube refused the code: mistyped, expired or already used. */
class PairingRefused : IOException("YouTube refused the code")

/** YouTube no longer knows this TV, so it has to be linked again. */
class TvForgotten : IOException("This TV link is no longer valid. Link the TV again.")

/**
 * Small blocking client for the interface YouTube's TV app uses with linked devices
 * ("Link with TV code"). Ported from the parts of pyytlounge (MIT) that autoskip-TV uses.
 * It's an unofficial interface, so YouTube can change it at any time.
 *
 * Call it from one background thread. Only [cancel] and [close] may be called from other threads.
 */
class LoungeClient(
    private val deviceName: String,
    private val base: HttpUrl = "https://www.youtube.com/api/lounge".toHttpUrl(),
    http: OkHttpClient = OkHttpClient(),
    streamReadTimeoutSeconds: Long = STREAM_READ_TIMEOUT_SECONDS,
) {
  private val http = http.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()
  private val streamHttp =
      http.newBuilder()
          .callTimeout(0, TimeUnit.SECONDS)
          .readTimeout(streamReadTimeoutSeconds, TimeUnit.SECONDS)
          .build()

  var auth: LoungeAuth? = null

  private var sid: String? = null
  private var gsession: String? = null
  private var lastEventId = "0"
  private var commandOffset = 1

  @Volatile private var activeCall: Call? = null
  @Volatile private var closed = false

  val connected: Boolean
    get() = sid != null && gsession != null

  fun pair(code: String): LoungeAuth {
    val digits = code.filter { it in '0'..'9' }
    if (digits.isEmpty()) throw PairingRefused()
    val body = FormBody.Builder().add("pairing_code", digits).build()
    execute(Request.Builder().url(url("pairing/get_screen")).post(body).build()) { status, text ->
      if (status >= 500) throw IOException("YouTube answered with error $status")
      val screen = parseOrNull(text)?.optJSONObject("screen")
      val id = screen?.optString("screenId").orEmpty()
      val token = screen?.optString("loungeToken").orEmpty()
      if (id.isEmpty() || token.isEmpty()) throw PairingRefused()
      auth = LoungeAuth(id, token, screenName = screen?.optString("name")?.ifEmpty { null })
    }
    return auth!!
  }

  /** Gets a new token for the saved TV. */
  fun refresh(): LoungeAuth {
    val current = auth ?: throw TvForgotten()
    val body = FormBody.Builder().add("screen_ids", current.screenId).build()
    execute(Request.Builder().url(url("pairing/get_lounge_token_batch")).post(body).build()) { status, text ->
      if (status != 200) throw IOException("YouTube answered with error $status")
      val json = parseOrNull(text) ?: throw IOException("Unexpected answer from YouTube")
      val screen = json.optJSONArray("screens")?.optJSONObject(0)
      val token = screen?.optString("loungeToken").orEmpty()
      if (token.isEmpty()) throw TvForgotten()
      auth = current.copy(loungeToken = token)
    }
    return auth!!
  }

  /** Opens a session with the TV. Returns false if the token expired or the TV can't be reached. */
  fun connect(listener: AdListener): Boolean {
    val a = auth ?: throw TvForgotten()
    val token = a.loungeToken ?: return false
    connectionLost()
    val body =
        FormBody.Builder()
            .add("app", "web")
            .add("mdx-version", "3")
            .add("name", deviceName)
            .add("id", a.deviceId)
            .add("device", "REMOTE_CONTROL")
            .add("capabilities", "que,dsdtr,atp,vsp")
            .add("magnaKey", "cloudPairedDevice")
            .add("ui", "false")
            .add("deviceContext", "user_agent=dunno&window_width_points=&window_height_points=&os_name=android&ms=")
            .add("theme", "cl")
            .add("loungeIdToken", token)
            .build()
    val bind =
        url("bc/bind").newBuilder()
            .addQueryParameter("RID", "1")
            .addQueryParameter("VER", "8")
            .addQueryParameter("CVER", "1")
            .addQueryParameter("auth_failure_option", "send_error")
            .build()
    execute(Request.Builder().url(bind).post(body).build()) { status, text ->
      if (status == 401) tokenExpired()
      if (status == 200) {
        val parser = EventChunkParser()
        text.lineSequence().forEach { line -> parser.feed(line)?.let { process(it, listener) } }
      }
    }
    commandOffset = 1
    return connected
  }

  /** Delivers events to [listener] until the session ends. Throws [IOException] if the network drops. */
  fun subscribe(listener: AdListener) {
    check(connected) { "Not connected" }
    val stream =
        sessionUrl()
            .addQueryParameter("RID", "rpc")
            .addQueryParameter("CI", "0")
            .addQueryParameter("TYPE", "xmlhttp")
            .build()
    val call = streamHttp.newCall(Request.Builder().url(stream).build())
    activeCall = call
    if (closed) call.cancel()
    try {
      call.execute().use { response ->
        if (!response.isSuccessful) {
          connectionLost()
          if (response.code == 401) tokenExpired()
          if (response.code in SESSION_OVER) return
          throw IOException("YouTube answered with error ${response.code}")
        }
        val source = response.body!!.source()
        val parser = EventChunkParser()
        while (connected) {
          val line = source.readUtf8Line() ?: break
          parser.feed(line)?.let { process(it, listener) }
        }
      }
    } finally {
      activeCall = null
    }
  }

  /** Sends YouTube's own "skip ad" command. Returns false if it wasn't accepted. */
  fun skipAd(): Boolean {
    if (!connected) return false
    val body =
        FormBody.Builder()
            .add("count", "1")
            .add("ofs", commandOffset.toString())
            .add("req0__sc", "skipAd")
            .build()
    commandOffset++
    val command = sessionUrl().addQueryParameter("RID", commandOffset.toString()).build()
    var accepted = false
    execute(Request.Builder().url(command).post(body).build(), interruptible = false) { status, _ ->
      accepted = status in 200..299
    }
    return accepted
  }

  /** Ends whatever request is waiting, from any thread. */
  fun cancel() {
    activeCall?.cancel()
  }

  /** Like [cancel], and every later request fails too. */
  fun close() {
    closed = true
    cancel()
  }

  private fun process(events: JSONArray, listener: AdListener) {
    for (i in 0 until events.length()) {
      val event = events.getJSONArray(i)
      lastEventId = event.get(0).toString()
      val payload = event.getJSONArray(1)
      val data = payload.optJSONObject(1)
      when (payload.getString(0)) {
        "c" -> sid = payload.getString(1)
        "S" -> gsession = payload.getString(1)
        "adPlaying" ->
            if (data != null) {
              val key = data.optString("adVideoId").ifEmpty { data.optString("adTitle") }.ifEmpty { null }
              listener.adPlaying(
                  key, data.isTrue("isSkippable"), data.isTrue("isSkipEnabled"), data.seconds("duration"),
                  data.seconds("currentTime"))
            }
        "onAdStateChange" ->
            if (data != null) {
              listener.adState(
                  data.optString("adState") == AD_SKIPPED, data.isTrue("isSkipEnabled"), data.seconds("currentTime"))
            }
        "nowPlaying" -> if (data?.optString("state") == PLAYING) listener.contentPlaying()
        "loungeStatus" -> readScreenName(data)
        "loungeScreenDisconnected" -> {
          connectionLost()
          tokenExpired()
        }
      }
    }
  }

  private fun readScreenName(data: JSONObject?) {
    val devices =
        try {
          JSONArray(data?.optString("devices").orEmpty())
        } catch (_: JSONException) {
          return
        }
    for (i in 0 until devices.length()) {
      val device = devices.optJSONObject(i) ?: continue
      if (device.optString("type") == "LOUNGE_SCREEN") {
        val name = device.optString("name").ifEmpty { null } ?: return
        auth = auth?.copy(screenName = name)
        return
      }
    }
  }

  private fun execute(request: Request, interruptible: Boolean = true, handle: (Int, String) -> Unit) {
    val call = http.newCall(request)
    if (interruptible) activeCall = call
    if (closed) call.cancel()
    try {
      call.execute().use { handle(it.code, it.body?.string().orEmpty()) }
    } finally {
      if (interruptible) activeCall = null
    }
  }

  private fun sessionUrl(): HttpUrl.Builder =
      url("bc/bind").newBuilder()
          .addQueryParameter("name", deviceName)
          .addQueryParameter("loungeIdToken", auth?.loungeToken)
          .addQueryParameter("SID", sid)
          .addQueryParameter("AID", lastEventId)
          .addQueryParameter("gsessionid", gsession)
          .addQueryParameter("device", "REMOTE_CONTROL")
          .addQueryParameter("app", "youtube-desktop")
          .addQueryParameter("VER", "8")
          .addQueryParameter("v", "2")

  private fun url(path: String): HttpUrl = base.newBuilder().addPathSegments(path).build()

  private fun connectionLost() {
    sid = null
    gsession = null
    lastEventId = "0"
  }

  private fun tokenExpired() {
    auth = auth?.copy(loungeToken = null)
  }

  private fun parseOrNull(text: String): JSONObject? =
      try {
        JSONObject(text)
      } catch (_: JSONException) {
        null
      }

  private fun JSONObject.isTrue(name: String) = optString(name) == "true"

  private fun JSONObject.seconds(name: String) = optString(name).toDoubleOrNull()?.takeIf { it >= 0 }

  companion object {
    const val STREAM_READ_TIMEOUT_SECONDS = 90L
    private const val PLAYING = "1"
    private const val AD_SKIPPED = "1082"
    private val SESSION_OVER = setOf(400, 401, 404, 410)
  }
}
