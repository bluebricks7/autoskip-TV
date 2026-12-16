package io.github.bluebricks7.autoskip.lounge

import java.io.IOException
import org.json.JSONException

/** What the runner tells the app. Called on the runner's thread. */
interface RunnerEvents {
  fun linked(tvName: String?)

  fun waiting(reason: String)

  fun adStarted(skippable: Boolean)

  /**
   * Skip was pressed. [firstForThisAd] is false for a retry. [secondsSaved] is how much of the ad
   * was left, if the TV said how long it was.
   */
  fun skipSent(accepted: Boolean, firstForThisAd: Boolean, secondsSaved: Double?)

  /** The link tokens changed and should be saved. */
  fun authChanged(auth: LoungeAuth)

  /** The TV has to be linked again. The runner has stopped. */
  fun unlinked()
}

/**
 * Stays linked to the TV and presses Skip until [stop]. Reconnects on its own.
 * While [allowed] says no (paused, or quiet hours), ads play as usual.
 */
class SkipRunner(
    private val client: LoungeClient,
    private val events: RunnerEvents,
    private val decider: AdSkipDecider = AdSkipDecider(),
    private val maxBackoffMillis: Long = 60_000,
    private val shortSessionMillis: Long = 5_000,
    private val allowed: () -> Boolean = { true },
) : AdListener {
  private val lock = Object()
  @Volatile private var stopped = false
  private var kicked = false
  private var lastAdKey: String? = null
  private var adLength: Double? = null
  private var adPosition: Double? = null

  fun stop() {
    stopped = true
    client.close()
    kick()
  }

  /** Reconnect now: the network changed, or the phone woke up while we were waiting. */
  fun kick() {
    synchronized(lock) {
      kicked = true
      lock.notifyAll()
    }
    client.cancel()
  }

  /** Cuts a retry wait short, but leaves a working link alone. */
  fun nudge() {
    synchronized(lock) { lock.notifyAll() }
  }

  fun run() {
    var backoff = 1_000L
    while (!stopped) {
      synchronized(lock) { kicked = false }
      var problem: String? = null
      try {
        val before = client.auth
        if (!client.connect(this)) {
          client.refresh()
          if (!client.connect(this)) throw IOException("TV not reachable")
        }
        client.auth?.let { if (it != before) events.authChanged(it) }
        events.linked(client.auth?.screenName)
        val start = System.nanoTime()
        client.subscribe(this) // returns when YouTube ends the session, about every 5 minutes
        if ((System.nanoTime() - start) / 1_000_000 >= shortSessionMillis) backoff = 1_000L
        else problem = "The TV closed the link"
      } catch (e: TvForgotten) {
        events.unlinked()
        return
      } catch (e: IOException) {
        problem = e.message ?: "No connection"
      } catch (e: JSONException) {
        problem = "Unexpected answer from YouTube"
      }
      if (stopped) return
      if (problem != null) backoff = waitBeforeRetry(problem, backoff)
    }
  }

  private fun waitBeforeRetry(problem: String, backoff: Long): Long {
    synchronized(lock) {
      if (kicked) return 1_000L
      events.waiting(problem)
      lock.wait(backoff)
      return if (kicked) 1_000L else minOf(backoff * 2, maxBackoffMillis)
    }
  }

  override fun adPlaying(adKey: String?, skippable: Boolean, skipEnabled: Boolean, length: Double?, position: Double?) {
    decider.adStarted(adKey)
    if (adKey == null || adKey != lastAdKey) {
      adLength = null
      adPosition = null
    }
    length?.let { adLength = it }
    position?.let { adPosition = it }
    if (adKey == null || adKey != lastAdKey) events.adStarted(skippable) // the TV repeats this event
    lastAdKey = adKey
    skipIfReady(skipEnabled)
  }

  override fun adState(skipped: Boolean, skipEnabled: Boolean, position: Double?) {
    position?.let { adPosition = it }
    if (skipped) adOver() else skipIfReady(skipEnabled)
  }

  override fun contentPlaying() = adOver()

  private fun adOver() {
    decider.adEnded()
    lastAdKey = null
    adLength = null
    adPosition = null
  }

  private fun skipIfReady(skipEnabled: Boolean) {
    if (!allowed() || !decider.shouldSkip(skipEnabled)) return
    val first = decider.attemptsForThisAd == 1
    val accepted =
        try {
          client.skipAd()
        } catch (_: IOException) {
          false // keep listening: the TV's next event triggers a retry
        }
    val left = adLength?.let { length -> (length - (adPosition ?: 0.0)).takeIf { it > 0 } }
    events.skipSent(accepted, first, left)
  }
}
