package io.github.bluebricks7.autoskip

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts skipping again after the phone restarts or the app is updated. */
class StartReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
    val store = Store(context)
    if (store.enabled && store.tvs.isNotEmpty()) SkipService.start(context)
  }
}
