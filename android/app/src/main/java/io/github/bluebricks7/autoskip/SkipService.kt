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
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Stays linked to every linked TV in the background and presses Skip. One link per TV.
 * Runs until skipping is switched off or the last TV is unlinked.
 */
class SkipService : Service() {
  private lateinit var store: Store
  private lateinit var notifications: NotificationManager
  private lateinit var connectivity: ConnectivityManager
  private lateinit var wakeLock: PowerManager.WakeLock

  /** Screen id to its link. Only changed on the main thread. */
  private val runners = ConcurrentHashMap<String, SkipRunner>()
  @Volatile private var network: Network? = null
  private var watchingNetwork = false

  private val networkCallback =
      object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(available: Network) {
          // Moving between Wi-Fi and mobile data leaves the old connections open but dead.
          val previous = network
          network = available
          runners.values.forEach { if (previous != null && previous != available) it.kick() else it.nudge() }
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
          description = "Shown while autoskip-TV is linked to your TVs"
          setShowBadge(false)
        })
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val notification = notification(if (runners.isEmpty()) "Connecting to your TV" else summary())
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
    val tvs = store.tvs
    if (!store.enabled || tvs.isEmpty()) {
      stopSelf()
      return START_NOT_STICKY
    }
    sync(tvs)
    scheduleCheck()
    return START_STICKY
  }

  override fun onDestroy() {
    getSystemService(AlarmManager::class.java).cancel(checkIntent())
    if (watchingNetwork) connectivity.unregisterNetworkCallback(networkCallback)
    watchingNetwork = false
    runners.keys.toList().forEach { stopRunner(it) }
    if (wakeLock.isHeld) wakeLock.release()
    Status.clear()
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  /** Starts a link for each new TV, stops the links of unlinked ones, and nudges the rest. */
  private fun sync(tvs: List<LoungeAuth>) {
    val wanted = tvs.associateBy { it.screenId }
    runners.keys.filter { it !in wanted }.forEach { stopRunner(it) }
    for (tv in tvs) runners[tv.screenId]?.nudge() ?: startRunner(tv)
    if (!watchingNetwork) {
      connectivity.registerDefaultNetworkCallback(networkCallback)
      watchingNetwork = true
    }
    showSummary()
  }

  private fun startRunner(tv: LoungeAuth) {
    val client = LoungeClient(DEVICE_NAME).apply { auth = tv }
    val created = SkipRunner(client, Events(tv.screenId))
    runners[tv.screenId] = created
    Status.set(tv.screenId, Status.State(Status.Kind.CONNECTING, "Connecting"))
    thread(name = "autoskip ${runners.size}") {
      try {
        created.run()
      } catch (e: RuntimeException) {
        Log.e("autoskip", "stopped unexpectedly", e)
        store.addActivity("${nameOf(tv.screenId)}: stopped unexpectedly (${e.javaClass.simpleName}). Open the app to start again.")
        Status.set(tv.screenId, Status.State(Status.Kind.PROBLEM, "Stopped. Open the app to restart"))
      }
    }
  }

  private fun stopRunner(screenId: String) {
    runners.remove(screenId)?.stop()
    Status.remove(screenId)
  }

  private fun nameOf(screenId: String) = store.tvs.firstOrNull { it.screenId == screenId }?.screenName ?: "TV"

  private inner class Events(private val screenId: String) : RunnerEvents {
    private var lastProblem: String? = null
    private var everLinked = false

    private fun active() = runners.containsKey(screenId)

    override fun linked(tvName: String?) {
      if (!active()) return
      if (lastProblem != null || !everLinked) store.addActivity("${nameOf(screenId)}: linked")
      everLinked = true
      lastProblem = null
      Status.set(screenId, Status.State(Status.Kind.LINKED, "Linked"))
      showSummary()
    }

    override fun waiting(reason: String) {
      if (!active()) return
      if (reason != lastProblem) store.addActivity("${nameOf(screenId)}: not connected ($reason)")
      lastProblem = reason
      Status.set(screenId, Status.State(Status.Kind.PROBLEM, "Not connected, trying again"))
      showSummary()
    }

    override fun adStarted(skippable: Boolean) {
      // Keep the processor awake until Skip appears, even with the phone locked.
      wakeLock.acquire(AD_WAKE_MILLIS)
      store.addActivity("${nameOf(screenId)}: " + if (skippable) "ad started" else "ad started (can't be skipped)")
      Status.changed()
    }

    override fun skipSent(accepted: Boolean, firstForThisAd: Boolean) {
      if (accepted && firstForThisAd) store.skipped++
      store.addActivity("${nameOf(screenId)}: " + if (accepted) "pressed Skip" else "Skip wasn't accepted")
      Status.changed()
    }

    override fun authChanged(auth: LoungeAuth) {
      // Doesn't bring back a TV that was unlinked meanwhile, and keeps the name the user chose.
      store.saveNewTokens(auth)
    }

    override fun unlinked() {
      val name = nameOf(screenId)
      store.removeTv(screenId)
      store.addActivity("$name was unlinked. Link it again to keep skipping its ads.")
      notifications.notify(
          UNLINKED_ID, builder("$name was unlinked. Open the app to link it again.").setAutoCancel(true).build())
      // Runner threads may not change the list of links; the main thread does that.
      android.os.Handler(mainLooper).post {
        stopRunner(screenId)
        if (runners.isEmpty()) stopSelf() else showSummary()
      }
    }
  }

  /** "Linked to Living room", "Linked to 2 TVs", "1 of 2 TVs not connected"… */
  private fun summary(): String {
    val tvs = store.tvs.filter { runners.containsKey(it.screenId) }
    if (tvs.isEmpty()) return "Connecting to your TV"
    val states = tvs.map { Status.of(it.screenId)?.kind ?: Status.Kind.CONNECTING }
    val linked = states.count { it == Status.Kind.LINKED }
    return when {
      linked == tvs.size && tvs.size == 1 -> "Linked to ${tvs[0].screenName ?: "your TV"}"
      linked == tvs.size -> "Linked to ${tvs.size} TVs"
      tvs.size == 1 -> if (states[0] == Status.Kind.PROBLEM) "Not connected, trying again" else "Connecting"
      else -> "${tvs.size - linked} of ${tvs.size} TVs not connected yet"
    }
  }

  private fun showSummary() {
    if (runners.isEmpty()) return
    notifications.notify(NOTIFICATION_ID, notification(summary()))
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

    /** Starts the service, or tells it the list of TVs changed. */
    fun start(context: Context) {
      context.startForegroundService(Intent(context, SkipService::class.java))
    }

    fun stop(context: Context) {
      context.stopService(Intent(context, SkipService::class.java))
    }
  }
}
