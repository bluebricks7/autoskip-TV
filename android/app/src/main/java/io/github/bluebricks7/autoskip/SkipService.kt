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
import android.text.format.DateUtils
import android.util.Log
import android.net.Uri
import io.github.bluebricks7.autoskip.lounge.LoungeAuth
import io.github.bluebricks7.autoskip.lounge.LoungeClient
import io.github.bluebricks7.autoskip.lounge.RunnerEvents
import io.github.bluebricks7.autoskip.lounge.Schedule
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
  /** When this service started watching each TV, so a long switch-off doesn't count as out of touch. */
  private val watchingSince = ConcurrentHashMap<String, Long>()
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
    notifications.createNotificationChannel(
        NotificationChannel(ALERTS, "Problems and updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
          description = "A TV that needs linking again or hasn't connected for a day, and new versions of the app"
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
    warnAboutQuietTvs(tvs)
    UpdateCheck.check(this) { found -> found?.let { notifyUpdate(it) } }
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
    val id = tv.screenId
    val created = SkipRunner(client, Events(id), allowed = { store.skipAllowed(id) })
    runners[id] = created
    watchingSince.putIfAbsent(id, System.currentTimeMillis())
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
    watchingSince.remove(screenId)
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
      store.markLinked(screenId)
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
      val note =
          when {
            store.pausedUntil(screenId) != null -> "ad started (paused, so it plays)"
            store.inQuietHours() -> "ad started (quiet hours, so it plays)"
            skippable -> "ad started"
            else -> "ad started (can't be skipped)"
          }
      store.addActivity("${nameOf(screenId)}: $note")
      Status.changed()
    }

    override fun skipSent(accepted: Boolean, firstForThisAd: Boolean, secondsSaved: Double?) {
      if (accepted && firstForThisAd) store.recordTvSkip(screenId, secondsSaved)
      val saved = if (accepted && firstForThisAd && secondsSaved != null) " (${secondsSaved.toInt()} s of ad left)" else ""
      store.addActivity("${nameOf(screenId)}: " + (if (accepted) "pressed Skip" else "Skip wasn't accepted") + saved)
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
          UNLINKED_ID,
          builder("$name was unlinked. Open the app to link it again.", ALERTS).setAutoCancel(true).build())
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

  /** Tells the user about a TV that hasn't had a working link for a day, once per stretch. */
  private fun warnAboutQuietTvs(tvs: List<LoungeAuth>) {
    val now = System.currentTimeMillis()
    for (tv in tvs) {
      val id = tv.screenId
      val since = maxOf(store.lastLinked(id), watchingSince[id] ?: now)
      if (!Schedule.shouldWarnOutOfTouch(since, store.warnedFor(id), now)) continue
      store.markWarned(id, since)
      val name = tv.screenName ?: "Your TV"
      val time = DateUtils.formatDateTime(this, since, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY)
      val text = "$name hasn't connected since $time. If it's been on, open the app: it may need linking again."
      store.addActivity("$name: hasn't connected since $time")
      notifications.notify(
          ALERT_BASE_ID + Math.floorMod(id.hashCode(), 1000),
          builder(text, ALERTS).setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true).build())
    }
  }

  private fun notifyUpdate(release: io.github.bluebricks7.autoskip.lounge.AppRelease) {
    if (store.notifiedVersion == release.version) return
    store.notifiedVersion = release.version
    val download =
        PendingIntent.getActivity(
            this, 2, Intent(Intent.ACTION_VIEW, Uri.parse(release.apkUrl)), PendingIntent.FLAG_IMMUTABLE)
    notifications.notify(
        UPDATE_ID,
        builder("Version ${release.version} is ready. Tap to download it.", ALERTS)
            .setContentIntent(download)
            .setAutoCancel(true)
            .build())
  }

  private fun builder(text: String, channel: String = CHANNEL): Notification.Builder =
      Notification.Builder(this, channel)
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
    private const val UPDATE_ID = 3
    private const val ALERT_BASE_ID = 1000
    private const val ALERTS = "alerts"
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
