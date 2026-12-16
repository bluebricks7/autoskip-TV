package io.github.bluebricks7.autoskip

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.bluebricks7.autoskip.lounge.ButtonSkipper
import io.github.bluebricks7.autoskip.lounge.SkipLabels
import java.util.Locale

/**
 * Presses Skip in the YouTube app on this phone. It only receives events from YouTube
 * (see res/xml/youtube_skip_service.xml) and only ever presses YouTube's Skip button.
 */
class YouTubeSkipService : AccessibilityService() {
  private lateinit var store: Store
  private val skipper = ButtonSkipper()

  override fun onServiceConnected() {
    store = Store(this)
    Status.changed()
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent) {
    if (event.packageName != YOUTUBE) return
    val root = rootInActiveWindow ?: return
    if (root.packageName != YOUTUBE) return
    val button = findSkip(root) ?: return
    if (!skipper.skipShown()) return
    val pressed = button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    if (pressed && skipper.attemptsForThisAd == 1) store.recordPhoneSkip()
    store.addActivity(if (pressed) "Pressed Skip in the YouTube app" else "Couldn't press Skip in the YouTube app")
    Status.changed()
  }

  override fun onInterrupt() {}

  override fun onUnbind(intent: android.content.Intent?): Boolean {
    Status.changed()
    return super.onUnbind(intent)
  }

  /** The clickable Skip button, if one is on screen. */
  private fun findSkip(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    // By id first: that works whatever language YouTube is in. Then by the label, in the phone's
    // language and English.
    val byId = ButtonSkipper.VIEW_IDS.flatMap { root.findAccessibilityNodeInfosByViewId("$YOUTUBE:id/$it") }
    val candidates =
        byId.ifEmpty {
          SkipLabels.searchWords(Locale.getDefault().language).flatMap { root.findAccessibilityNodeInfosByText(it) }
        }
    for (node in candidates) {
      if (!node.isVisibleToUser) continue
      if (!ButtonSkipper.isSkipButton(node.viewIdResourceName, node.text, node.contentDescription)) continue
      // The label is often inside the clickable button rather than the button itself.
      var target: AccessibilityNodeInfo? = node
      repeat(3) { if (target != null && !target!!.isClickable) target = target!!.parent }
      target?.takeIf { it.isClickable && it.isEnabled }?.let { return it }
    }
    return null
  }

  companion object {
    private const val YOUTUBE = "com.google.android.youtube"

    /** Whether the user has switched this on in Accessibility settings. */
    fun isOn(context: Context): Boolean {
      val enabled =
          Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
              ?: return false
      val me = ComponentName(context, YouTubeSkipService::class.java)
      return enabled.split(':').any {
        it.equals(me.flattenToString(), ignoreCase = true) || it.equals(me.flattenToShortString(), ignoreCase = true)
      }
    }
  }
}
