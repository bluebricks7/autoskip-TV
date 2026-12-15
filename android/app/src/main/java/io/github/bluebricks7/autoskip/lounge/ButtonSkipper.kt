package io.github.bluebricks7.autoskip.lounge

/**
 * For the YouTube app on this phone, which reports a Skip button on screen rather than ad events.
 * Same rules as the TV: at most 3 presses per ad, 2 seconds apart. A button that has been gone
 * for [newAdAfterMillis] counts as the next ad.
 */
class ButtonSkipper(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val newAdAfterMillis: Long = 3_000,
) {
  private val decider = AdSkipDecider(clock = clock)
  private var lastSeen: Long? = null

  /** Presses sent for the current ad so far. */
  val attemptsForThisAd: Int
    get() = decider.attemptsForThisAd

  /** Call when a Skip button is on screen. Returns true if it should be pressed now. */
  fun skipShown(): Boolean {
    val now = clock()
    lastSeen?.let { if (now - it > newAdAfterMillis) decider.adEnded() }
    lastSeen = now
    return decider.shouldSkip(true)
  }

  companion object {
    private val LABEL = Regex("""skip( ads?)?""", RegexOption.IGNORE_CASE)

    /** Whether a button's id, text or description says it is YouTube's Skip button. */
    fun isSkipButton(viewId: String?, text: CharSequence?, description: CharSequence?): Boolean {
      if (viewId != null && viewId.substringAfter(":id/").contains("skip_ad")) return true
      return listOf(text, description).any { it != null && LABEL.matches(it.toString().trim()) }
    }
  }
}
