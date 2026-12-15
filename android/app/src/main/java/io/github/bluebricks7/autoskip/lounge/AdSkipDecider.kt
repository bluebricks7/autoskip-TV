package io.github.bluebricks7.autoskip.lounge

/**
 * Decides when to press Skip, from the TV's ad events. Same rules as AdSkipDecider in
 * autoskip/lounge.py: only when the TV says Skip is enabled, at most [maxAttemptsPerAd]
 * times for one ad, at least [retryMillis] apart.
 */
class AdSkipDecider(
    private val retryMillis: Long = 2_000,
    private val maxAttemptsPerAd: Int = 3,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private var adKey: String? = null
  private var attempts = 0
  private var lastPress: Long? = null

  /** Presses sent for the current ad so far. */
  val attemptsForThisAd: Int
    get() = attempts

  fun adStarted(key: String?) {
    if (key == null || key != adKey) {
      adKey = key
      attempts = 0
    }
  }

  fun adEnded() {
    adKey = null
    attempts = 0
  }

  fun shouldSkip(skipEnabled: Boolean): Boolean {
    if (!skipEnabled || attempts >= maxAttemptsPerAd) return false
    val now = clock()
    lastPress?.let { if (now - it < retryMillis) return false }
    attempts++
    lastPress = now
    return true
  }
}
