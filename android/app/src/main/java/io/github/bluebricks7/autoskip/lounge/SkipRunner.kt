package io.github.bluebricks7.autoskip.lounge

import java.io.IOException
import org.json.JSONException

/** What the runner tells the app. Called on the runner's thread. */
interface RunnerEvents {
  fun linked(tvName: String?)

  fun waiting(reason: String)

  fun adStarted(skippable: Boolean)

  /** Skip was pressed. [firstForThisAd] is false for a retry. */
  fun skipSent(accepted: Boolean, firstForThisAd: Boolean)

  /** The link tokens changed and should be saved. */
  fun authChanged(auth: LoungeAuth)

  /** The TV has to be linked again. The runner has stopped. */
  fun unlinked()
}

/** Stays linked to the TV and presses Skip until [stop]. Reconnects on its own. */
class SkipRunner(
    private val client: LoungeClient,
    private val events: RunnerEvents,
    private val decider: AdSkipDecider = AdSkipDecider(),
    private val maxBackoffMillis: Long = 60_000,
    private val shortSessionMillis: Long = 5_000,
) : AdListener {
  private val lock = Object()
  @Volatile private var stopped = false
  private var kicked = false
  private var lastAdKey: String? = null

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

  override fun adPlaying(adKey: String?, skippable: Boolean, skipEnabled: Boolean) {
    decider.adStarted(adKey)
    if (adKey == null || adKey != lastAdKey) events.adStarted(skippable) // the TV repeats this event
    lastAdKey = adKey
    skipIfReady(skipEnabled)
  }

  override fun adState(skipped: Boolean, skipEnabled: Boolean) {
    if (skipped) adOver() else skipIfReady(skipEnabled)
  }

  override fun contentPlaying() = adOver()

  private fun adOver() {
    decider.adEnded()
    lastAdKey = null
  }

  private fun skipIfReady(skipEnabled: Boolean) {
    if (!decider.shouldSkip(skipEnabled)) return
    val first = decider.attemptsForThisAd == 1
    val accepted =
        try {
          client.skipAd()
        } catch (_: IOException) {
          false // keep listening: the TV's next event triggers a retry
        }
    events.skipSent(accepted, first)
  }
}
