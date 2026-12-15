package io.github.bluebricks7.autoskip

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import io.github.bluebricks7.autoskip.lounge.LoungeAuth
import io.github.bluebricks7.autoskip.lounge.LoungeClient
import io.github.bluebricks7.autoskip.lounge.RunnerEvents
import io.github.bluebricks7.autoskip.lounge.SkipRunner
import kotlin.concurrent.thread

/** Stays linked to the TV in the background and presses Skip. Runs until it's switched off. */
class SkipService : Service() {
  private lateinit var store: Store
  private lateinit var notifications: NotificationManager
  private lateinit var connectivity: ConnectivityManager
  private lateinit var wakeLock: PowerManager.WakeLock

  @Volatile private var runner: SkipRunner? = null
  @Volatile private var network: Network? = null
  private var everLinked = false

  private val networkCallback =
      object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(available: Network) {
          // Moving between Wi-Fi and mobile data leaves the old connection open but dead.
          val previous = network
          network = available
          if (previous != null && previous != available) runner?.kick() else runner?.nudge()
        }

        override fun onLost(lost: Network) {
          if (network == lost) network = null
        }
      }

  override fun onCreate() {
    super.onCreate()
    store = Store(this)
    notifications = getSystemService(NotificationManager::class.java)
    connectivity = getSystemService(ConnectivityManager::class.java)
    wakeLock =
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "autoskip:ad")
            .apply { setReferenceCounted(false) }
    notifications.createNotificationChannel(
        NotificationChannel(CHANNEL, "TV link", NotificationManager.IMPORTANCE_LOW).apply {
          description = "Shown while autoskip-TV is linked to your TV"
          setShowBadge(false)
        })
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val notification = notification(if (runner != null) Status.text else "Connecting to your TV")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
    val auth = store.auth
    if (!store.enabled || auth == null) {
      stopSelf()
      return START_NOT_STICKY
    }
    val current = runner
    if (current == null) startRunner(auth) else current.nudge()
    scheduleCheck()
    return START_STICKY
  }

  override fun onDestroy() {
    getSystemService(AlarmManager::class.java).cancel(checkIntent())
    runner?.let {
      runner = null
      connectivity.unregisterNetworkCallback(networkCallback)
      it.stop()
    }
    if (wakeLock.isHeld) wakeLock.release()
    Status.set("Off")
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun startRunner(auth: LoungeAuth) {
    val client = LoungeClient(DEVICE_NAME).apply { this.auth = auth }
    val created = SkipRunner(client, Events())
    runner = created
    show("Connecting to your TV")
    connectivity.registerDefaultNetworkCallback(networkCallback)
    thread(name = "autoskip") {
      try {
        created.run()
      } catch (e: RuntimeException) {
        Log.e("autoskip", "stopped unexpectedly", e)
        store.addActivity("Stopped unexpectedly (${e.javaClass.simpleName}). Open the app to start again.")
        if (runner === created) stopSelf()
      }
    }
  }

  private inner class Events : RunnerEvents {
    private var lastProblem: String? = null

    override fun linked(tvName: String?) {
      val name = tvName ?: "your TV"
      if (lastProblem != null || !everLinked) store.addActivity("Linked to $name")
      everLinked = true
      lastProblem = null
      show("Linked to $name")
    }

    override fun waiting(reason: String) {
      if (runner == null) return // switched off
      if (reason != lastProblem) store.addActivity("Not connected: $reason")
      lastProblem = reason
      show("Not connected, trying again")
    }

    override fun adStarted(skippable: Boolean) {
      // Keep the processor awake until Skip appears, even with the phone locked.
      wakeLock.acquire(AD_WAKE_MILLIS)
      store.addActivity(if (skippable) "Ad started" else "Ad started (can't be skipped)")
      Status.changed()
    }

    override fun skipSent(accepted: Boolean, firstForThisAd: Boolean) {
      if (accepted && firstForThisAd) store.skipped++
      store.addActivity(if (accepted) "Pressed Skip" else "Skip wasn't accepted")
      Status.changed()
    }

    override fun authChanged(auth: LoungeAuth) {
      // Don't bring back a TV that was unlinked or replaced while this was running.
      if (store.auth?.screenId == auth.screenId) store.auth = auth
    }

    override fun unlinked() {
      store.auth = null
      store.enabled = false
      store.addActivity("The TV was unlinked. Link it again to keep skipping.")
      notifications.notify(
          UNLINKED_ID, builder("Open the app and link your TV again").setAutoCancel(true).build())
      stopSelf()
    }
  }

  private fun show(text: String) {
    if (runner == null) return
    Status.set(text)
    notifications.notify(NOTIFICATION_ID, notification(text))
  }

  private fun notification(text: String): Notification = builder(text).setOngoing(true).build()

  private fun builder(text: String): Notification.Builder =
      Notification.Builder(this, CHANNEL)
          .setSmallIcon(R.drawable.ic_stat_skip)
          .setContentTitle(getString(R.string.app_name))
          .setContentText(text)
          .setContentIntent(
              PendingIntent.getActivity(
                  this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))

  /** Retry waits pause while the phone sleeps, so an alarm looks in on them now and then. */
  private fun scheduleCheck() {
    getSystemService(AlarmManager::class.java)
        .setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + CHECK_MILLIS, checkIntent())
  }

  private fun checkIntent(): PendingIntent =
      PendingIntent.getForegroundService(
          this, 1, Intent(this, SkipService::class.java), PendingIntent.FLAG_IMMUTABLE)

  companion object {
    const val DEVICE_NAME = "autoskip-TV (phone)"
    private const val CHANNEL = "link"
    private const val NOTIFICATION_ID = 1
    private const val UNLINKED_ID = 2
    private const val AD_WAKE_MILLIS = 60_000L
    private const val CHECK_MILLIS = 15 * 60_000L

    fun start(context: Context) {
      context.startForegroundService(Intent(context, SkipService::class.java))
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, SkipService::class.java))
    }
  }
}
