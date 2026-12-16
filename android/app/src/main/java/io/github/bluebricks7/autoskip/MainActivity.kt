package io.github.bluebricks7.autoskip

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.bluebricks7.autoskip.lounge.LoungeAuth
import io.github.bluebricks7.autoskip.lounge.LoungeClient
import io.github.bluebricks7.autoskip.lounge.PairingRefused
import io.github.bluebricks7.autoskip.lounge.Schedule
import io.github.bluebricks7.autoskip.lounge.SkipStats
import io.github.bluebricks7.autoskip.lounge.TvList
import java.io.IOException
import java.util.Calendar
import kotlin.concurrent.thread

/** The only screen: link TVs, switch skipping on or off, set up the YouTube app, and see what happened. */
@SuppressLint("SetTextI18n", "UseSwitchCompatOrMaterialCode") // English only; no AndroidX needed
class MainActivity : Activity() {
  private lateinit var store: Store
  private lateinit var c: Palette

  private lateinit var todayCount: TextView
  private lateinit var allCount: TextView
  private lateinit var statsNote: TextView
  private lateinit var updateCard: LinearLayout
  private lateinit var updateText: TextView
  private lateinit var quietCard: LinearLayout
  private lateinit var quietSwitch: Switch
  private lateinit var quietFrom: Button
  private lateinit var quietTo: Button
  private lateinit var tvDot: View
  private lateinit var tvStatus: TextView
  private lateinit var linkSection: LinearLayout
  private lateinit var linkedSection: LinearLayout
  private lateinit var tvList: LinearLayout
  private lateinit var addTvButton: Button
  private lateinit var cancelAddButton: Button
  private lateinit var code: EditText
  private lateinit var linkButton: Button
  private lateinit var message: TextView
  private lateinit var tvSwitch: Switch
  private lateinit var phoneDot: View
  private lateinit var phoneStatus: TextView
  private lateinit var phoneButton: Button
  private lateinit var batteryCard: LinearLayout
  private lateinit var activity: TextView
  private lateinit var moreActivity: Button
  private var showAllActivity = false
  private var addingTv = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    store = Store(this)
    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    c = if (night) Palette.DARK else Palette.LIGHT
    setContentView(buildScreen())
  }

  override fun onStart() {
    super.onStart()
    Status.onChange = { refresh() }
    // Android may have closed the service; opening the app always brings it back.
    if (store.enabled && store.tvs.isNotEmpty()) SkipService.start(this)
    UpdateCheck.check(this) { runOnUiThread { if (!isDestroyed) refresh() } }
    refresh()
  }

  override fun onStop() {
    Status.onChange = null
    super.onStop()
  }

  // ---------------------------------------------------------------- state

  private fun refresh() {
    val tvs = store.tvs
    val linked = tvs.isNotEmpty()
    if (!linked) addingTv = false
    val counts = store.counts
    val today = store.today()
    todayCount.text = counts.values.sumOf { it.on(today) }.toString()
    allCount.text = (store.skipped + store.phoneSkipped).toString()
    val seconds = counts.filterKeys { it != SkipStats.PHONE }.values.sumOf { it.seconds }
    statsNote.text =
        "On TVs ${store.skipped} · on this phone ${store.phoneSkipped}" +
            if (seconds > 0) "\nAd time not watched on TVs: about ${SkipStats.duration(seconds)}" else ""

    val update = UpdateCheck.pending(this)
    updateCard.visibility = visibleIf(update != null)
    update?.let {
      updateText.text = "Version ${it.version} is ready (you have ${UpdateCheck.currentVersion(this)}). Your TVs stay linked."
    }

    quietCard.visibility = visibleIf(linked)
    if (quietSwitch.isChecked != store.quietOn) quietSwitch.isChecked = store.quietOn
    quietFrom.text = "From ${Schedule.clock(store.quietStart)}"
    quietTo.text = "To ${Schedule.clock(store.quietEnd)}"
    for (b in listOf(quietFrom, quietTo)) {
      b.isEnabled = store.quietOn
      b.alpha = if (store.quietOn) 1f else 0.5f
    }

    linkSection.visibility = visibleIf(!linked || addingTv)
    cancelAddButton.visibility = visibleIf(linked && addingTv)
    linkedSection.visibility = visibleIf(linked)
    addTvButton.visibility = visibleIf(linked && !addingTv)
    if (tvSwitch.isChecked != store.enabled) tvSwitch.isChecked = store.enabled
    tvSwitch.text = if (tvs.size > 1) "Skip ads on the TVs" else "Skip ads on the TV"

    val states = tvs.map { Status.of(it.screenId)?.kind }
    val (tvText, tvColor) =
        when {
          !linked -> "Not linked yet" to c.muted
          !store.enabled -> "Off" to c.muted
          states.all { it == Status.Kind.LINKED } -> "Linked" to c.good
          states.any { it == Status.Kind.PROBLEM } -> "Not connected" to c.warn
          else -> "Connecting" to c.warn
        }
    tvStatus.text = tvText
    dot(tvDot, tvColor)
    tvList.removeAllViews()
    tvs.forEach { tvList.addView(tvRow(it), margins(bottom = 4)) }

    val phoneOn = YouTubeSkipService.isOn(this)
    val phoneToday = counts[SkipStats.PHONE]?.on(today) ?: 0
    phoneStatus.text = if (phoneOn) (if (phoneToday > 0) "On · $phoneToday today" else "On") else "Off"
    dot(phoneDot, if (phoneOn) c.good else c.muted)
    phoneButton.text = if (phoneOn) "Accessibility settings" else "Turn on"
    styleButton(phoneButton, if (phoneOn) Style.TONAL else Style.FILLED)

    val power = getSystemService(PowerManager::class.java)
    batteryCard.visibility =
        visibleIf(linked && store.enabled && !power.isIgnoringBatteryOptimizations(packageName))

    val lines = store.activity.lines().filter { it.isNotBlank() }
    activity.text =
        if (lines.isEmpty()) "Nothing yet. Skips will show up here."
        else lines.take(if (showAllActivity) lines.size else SHORT_ACTIVITY).joinToString("\n")
    moreActivity.visibility = visibleIf(lines.size > SHORT_ACTIVITY)
    moreActivity.text = if (showAllActivity) "Show less" else "Show all ${lines.size}"
  }

  private fun link() {
    val digits = code.text.filter { it in '0'..'9' }.toString()
    if (digits.length != CODE_LENGTH) {
      message.setTextColor(c.error)
      message.text = "The TV code has $CODE_LENGTH digits."
      return
    }
    getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(code.windowToken, 0)
    linkButton.isEnabled = false
    message.setTextColor(c.muted)
    message.text = "Linking…"
    thread(name = "pair") {
      val problem =
          try {
            val tv = LoungeClient(SkipService.DEVICE_NAME).pair(digits)
            val known = store.tvs.firstOrNull { it.screenId == tv.screenId }
            val name = known?.screenName ?: TvList.suggestName(store.tvs)
            store.saveTv(tv.copy(screenName = name))
            store.enabled = true
            store.addActivity("$name linked")
            linkedTv = tv.screenId
            null
          } catch (_: PairingRefused) {
            "That code didn't work. It may be mistyped or expired: get a new one on the TV and try again."
          } catch (_: IOException) {
            "Can't reach YouTube. Check your internet connection and try again."
          }
      runOnUiThread { linkFinished(problem) }
    }
  }

  @Volatile private var linkedTv: String? = null

  private fun linkFinished(problem: String?) {
    if (isDestroyed) return
    linkButton.isEnabled = true
    message.setTextColor(c.error)
    message.text = problem.orEmpty()
    if (problem != null) return
    code.text.clear()
    addingTv = false
    SkipService.start(this)
    // YouTube calls every TV "YouTube on TV", so ask what to call this one.
    store.tvs.firstOrNull { it.screenId == linkedTv }?.let { askName(it, title = "TV linked. What should it be called?") }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
    }
    refresh()
  }

  private fun askName(tv: LoungeAuth, title: String = "Rename TV") {
    val field =
        EditText(this).apply {
          setText(tv.screenName.orEmpty())
          hint = "For example: Living room"
          setSingleLine()
          setSelectAllOnFocus(true)
        }
    val frame = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field, matchWidth()) }
    AlertDialog.Builder(this)
        .setTitle(title)
        .setView(frame)
        .setPositiveButton("Save") { _, _ ->
          val name = field.text.toString().trim()
          if (name.isNotEmpty()) {
            store.renameTv(tv.screenId, name)
            refresh()
          }
        }
        .setNegativeButton("Cancel", null)
        .show()
    field.requestFocus()
  }

  private fun confirmUnlink(tv: LoungeAuth) {
    val name = tv.screenName ?: "this TV"
    AlertDialog.Builder(this)
        .setTitle("Unlink $name?")
        .setMessage("Ads on $name won't be skipped until you link it again with a new code.")
        .setPositiveButton("Unlink") { _, _ ->
          store.removeTv(tv.screenId)
          store.addActivity("$name unlinked")
          SkipService.start(this) // stops that TV's link, and the service if no TVs are left
          refresh()
        }
        .setNegativeButton("Cancel", null)
        .show()
  }

  /** One linked TV: its name, status and counts, with Pause, Rename and Unlink. */
  private fun tvRow(tv: LoungeAuth): View {
    val id = tv.screenId
    val state = Status.of(id)
    val pausedUntil = store.pausedUntil(id)
    val (status, color) =
        when {
          !store.enabled -> "Off" to c.muted
          pausedUntil != null -> "Paused " + untilText(pausedUntil) to c.muted
          state?.kind == Status.Kind.LINKED && store.inQuietHours() ->
              "Quiet hours until ${Schedule.clock(store.quietEnd)}" to c.muted
          state == null -> "Connecting" to c.warn
          state.kind == Status.Kind.LINKED -> state.text to c.good
          else -> state.text + lastLinkedText(id) to c.warn
        }
    val count = store.counts[SkipStats.tvKey(id)]
    val countText = count?.let { "${it.on(store.today())} skipped today · ${it.all} since 0.5.0" }
    val dotView = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)) }
    dot(dotView, color)
    val names =
        column(text(tv.screenName ?: "TV", 16f, c.onSurface, bold = true), text(status, 13f, c.muted)).apply {
          countText?.let { addView(text(it, 13f, c.muted)) }
          layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
    val top = row(dotView, space(12), names).apply { gravity = Gravity.CENTER_VERTICAL }
    val buttons =
        row(
                if (pausedUntil != null) smallButton("Resume", c.primary) { resume(tv) }
                else smallButton("Pause", c.primary) { askPause(tv) },
                smallButton("Rename", c.primary) { askName(tv) },
                smallButton("Unlink", c.error) { confirmUnlink(tv) })
            .apply { gravity = Gravity.END }
    return column(top, buttons).apply {
      background = rounded(c.background, 14)
      setPadding(dp(14), dp(10), dp(4), dp(2))
    }
  }

  /** "until 18:30", "until Tue 07:00", "until you resume". */
  private fun untilText(until: Long): String {
    if (until == Schedule.UNTIL_RESUMED) return "until you resume"
    val flags = DateUtils.FORMAT_SHOW_TIME or if (DateUtils.isToday(until)) 0 else DateUtils.FORMAT_SHOW_WEEKDAY
    return "until " + DateUtils.formatDateTime(this, until, flags)
  }

  /** ", last linked 2 hours ago", if it's been a while. */
  private fun lastLinkedText(screenId: String): String {
    val last = store.lastLinked(screenId)
    val now = System.currentTimeMillis()
    if (now - last < DateUtils.HOUR_IN_MILLIS) return ""
    return ", last linked " + DateUtils.getRelativeTimeSpanString(last, now, DateUtils.MINUTE_IN_MILLIS)
  }

  private fun askPause(tv: LoungeAuth) {
    val name = tv.screenName ?: "this TV"
    val morning =
        Calendar.getInstance().apply {
          add(Calendar.DAY_OF_YEAR, 1)
          set(Calendar.HOUR_OF_DAY, 7)
          set(Calendar.MINUTE, 0)
          set(Calendar.SECOND, 0)
        }.timeInMillis
    val now = System.currentTimeMillis()
    val choices =
        listOf(
            "For 1 hour" to now + DateUtils.HOUR_IN_MILLIS,
            "For 3 hours" to now + 3 * DateUtils.HOUR_IN_MILLIS,
            "Until tomorrow 07:00" to morning,
            "Until I resume" to Schedule.UNTIL_RESUMED)
    AlertDialog.Builder(this)
        .setTitle("Let ads play on $name")
        .setItems(choices.map { it.first }.toTypedArray()) { _, which ->
          store.pause(tv.screenId, choices[which].second)
          store.addActivity("$name: paused ${untilText(choices[which].second)}")
          refresh()
        }
        .setNegativeButton("Cancel", null)
        .show()
  }

  private fun resume(tv: LoungeAuth) {
    store.pause(tv.screenId, null)
    store.addActivity("${tv.screenName ?: "TV"}: skipping again")
    refresh()
  }

  private fun pickQuietTime(start: Boolean) {
    val minute = if (start) store.quietStart else store.quietEnd
    TimePickerDialog(
            this,
            { _, h, m ->
              if (start) store.quietStart = h * 60 + m else store.quietEnd = h * 60 + m
              refresh()
            },
            minute / 60,
            minute % 60,
            DateFormat.is24HourFormat(this))
        .show()
  }

  private fun checkForUpdates() {
    Toast.makeText(this, "Checking…", Toast.LENGTH_SHORT).show()
    UpdateCheck.check(
        this,
        force = true,
        failed = { runOnUiThread { toast("Couldn't reach GitHub. Try again later.") } },
    ) { found ->
      runOnUiThread {
        if (found == null) toast("You have the newest version (${UpdateCheck.currentVersion(this)}).")
        if (!isDestroyed) refresh()
      }
    }
  }

  private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

  private fun download() {
    UpdateCheck.pending(this)?.let { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it.apkUrl))) }
  }

  private fun smallButton(label: String, color: Int, onClick: () -> Unit) =
      button(label, Style.TEXT, onClick).apply {
        setTextColor(color)
        textSize = 14f
        minHeight = dp(40)
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(10), 0, dp(10), 0)
      }

  @SuppressLint("BatteryLife") // staying linked in the background is the app's whole purpose
  private fun allowBackground() {
    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
  }

  private fun openAccessibilitySettings() {
    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
  }

  private fun openAppSettings() {
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
  }

  // ---------------------------------------------------------------- layout

  private fun buildScreen(): View {
    val content = column().apply { setPadding(dp(16), dp(24), dp(16), dp(32)) }

    // Header
    content.addView(
        text("autoskip-TV", 30f, c.onSurface, bold = true).apply { letterSpacing = -0.01f })
    content.addView(text("Presses Skip on YouTube ads for you", 15f, c.muted), margins(bottom = 20))

    // A newer version
    updateText = text("", 14f, c.onPrimarySoft)
    updateCard =
        card(
            text("Update available", 17f, c.onPrimarySoft, bold = true),
            updateText.withMargins(top = 4, bottom = 12),
            button("Download", Style.FILLED) { download() },
            text(
                "Then open the downloaded file and tap Update. If Android asks, allow installs " +
                    "from your browser.",
                13f,
                c.onPrimarySoft)
                .withMargins(top = 8),
            fill = c.primarySoft)
    content.addView(updateCard, margins(bottom = 12))

    // Totals
    todayCount = text("0", 32f, c.onSurface, bold = true)
    allCount = text("0", 32f, c.onSurface, bold = true)
    statsNote = text("", 13f, c.muted)
    content.addView(
        row(
            stat(todayCount, "skipped today"),
            space(12),
            stat(allCount, "skipped in all")),
        margins(bottom = 6))
    content.addView(statsNote.withMargins(bottom = 16).apply { setPadding(dp(4), 0, dp(4), 0) })

    // TV
    tvDot = View(this)
    tvStatus = text("", 15f, c.muted)
    code =
        EditText(this).apply {
          hint = "123 456 789 012"
          inputType = InputType.TYPE_CLASS_PHONE // digits, and allows the spaces shown on the TV
          textSize = 22f
          letterSpacing = 0.08f
          gravity = Gravity.CENTER
          setSingleLine()
          setTextColor(c.onSurface)
          setHintTextColor(c.outlineStrong)
          background = rounded(c.background, 14, stroke = c.outline)
          setPadding(dp(16), dp(14), dp(16), dp(14))
        }
    linkButton = button("Link TV", Style.FILLED) { link() }
    message = text("", 14f, c.error)
    linkSection =
        column(
            steps(
                "On the TV, open YouTube",
                "Go to Settings > Link with TV code",
                "Type the code shown on the TV here"),
            code.withMargins(top = 12, bottom = 12),
            linkButton,
            message.withMargins(top = 8))
    cancelAddButton =
        button("Cancel", Style.TEXT) {
          addingTv = false
          message.text = ""
          refresh()
        }
    linkSection.addView(cancelAddButton, matchWidth())
    tvSwitch =
        Switch(this).apply {
          text = "Skip ads on the TV"
          textSize = 17f
          setTextColor(c.onSurface)
          thumbTintList = switchTint(c.primary, c.thumbOff)
          trackTintList = switchTint(c.primarySoft, c.outline)
          setPadding(0, dp(4), 0, dp(4))
          setOnClickListener {
            store.enabled = isChecked
            if (isChecked) SkipService.start(this@MainActivity) else SkipService.stop(this@MainActivity)
            refresh()
          }
        }
    tvList = column()
    addTvButton =
        button("Add another TV", Style.TONAL) {
          addingTv = true
          message.text = ""
          refresh()
          code.requestFocus()
        }
    linkedSection =
        column(
            tvList.withMargins(bottom = 8),
            tvSwitch,
            text("Works with the phone locked. You don't need a new code again.", 14f, c.muted)
                .withMargins(top = 4, bottom = 12),
            addTvButton)
    content.addView(
        card(cardHeader("TVs", tvDot, tvStatus), linkedSection, linkSection), margins(bottom = 12))

    // Quiet hours
    quietSwitch =
        Switch(this).apply {
          text = "Let ads play at set times"
          textSize = 17f
          setTextColor(c.onSurface)
          thumbTintList = switchTint(c.primary, c.thumbOff)
          trackTintList = switchTint(c.primarySoft, c.outline)
          setPadding(0, dp(4), 0, dp(4))
          setOnClickListener {
            store.quietOn = isChecked
            store.addActivity(if (isChecked) "Quiet hours on" else "Quiet hours off")
            refresh()
          }
        }
    quietFrom = button("", Style.TONAL) { pickQuietTime(start = true) }
    quietTo = button("", Style.TONAL) { pickQuietTime(start = false) }
    quietCard =
        card(
            text("Quiet hours", 19f, c.onSurface, bold = true).withMargins(bottom = 8),
            quietSwitch,
            text(
                "No skipping on any TV during these hours, every day. To stop on one TV for a " +
                    "while, use Pause on it instead. The YouTube app on this phone isn't affected.",
                14f,
                c.muted)
                .withMargins(top = 4, bottom = 12),
            row(quietFrom, space(8), quietTo))
    content.addView(quietCard, margins(bottom = 12))

    // Keep running in the background
    batteryCard =
        card(
            text("Let it run in the background", 17f, c.onWarnSoft, bold = true),
            text(
                "Otherwise Android stops it while your phone is locked. On Samsung, also set " +
                    "Battery to Unrestricted in the app's settings.",
                14f,
                c.onWarnSoft)
                .withMargins(top = 4, bottom = 12),
            row(
                button("Allow", Style.FILLED) { allowBackground() },
                space(8),
                button("App settings", Style.TEXT) { openAppSettings() }),
            fill = c.warnSoft)
    content.addView(batteryCard, margins(bottom = 12))

    // YouTube on this phone
    phoneDot = View(this)
    phoneStatus = text("", 15f, c.muted)
    phoneButton = button("", Style.FILLED) { openAccessibilitySettings() }
    content.addView(
        card(
            cardHeader("YouTube app on this phone", phoneDot, phoneStatus),
            text(
                "Turn on autoskip-TV in Accessibility settings, under Installed apps. It only " +
                    "looks at the YouTube app and only presses its Skip button.",
                14f,
                c.muted)
                .withMargins(bottom = 12),
            phoneButton,
            text(
                "If Android says the setting is restricted: in App settings, tap ⋮ at the top " +
                    "right > Allow restricted settings, then try again.",
                13f,
                c.muted)
                .withMargins(top = 10)),
        margins(bottom = 12))

    // Activity
    activity =
        text("", 13f, c.onSurface).apply {
          typeface = Typeface.MONOSPACE
          setLineSpacing(dp(3).toFloat(), 1f)
          setTextIsSelectable(true)
        }
    moreActivity =
        button("", Style.TEXT) {
          showAllActivity = !showAllActivity
          refresh()
        }
    content.addView(
        card(text("Recent activity", 17f, c.onSurface, bold = true).withMargins(bottom = 8), activity, moreActivity),
        margins(bottom = 20))

    // Footer
    content.addView(
        row(
            button("App settings", Style.TEXT) { openAppSettings() },
            button("Check for updates", Style.TEXT) { checkForUpdates() }))

    return ScrollView(this).apply {
      setBackgroundColor(c.background)
      isFillViewport = true
      addView(content)
      keepClearOfSystemBars(this)
    }
  }

  private fun cardHeader(title: String, dotView: View, status: TextView): View {
    dot(dotView, c.muted)
    return row(
            text(title, 19f, c.onSurface, bold = true),
            View(this).weighted(),
            dotView.apply { layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)) },
            space(8),
            status)
        .apply { gravity = Gravity.CENTER_VERTICAL }
        .withMargins(bottom = 12)
  }

  private fun stat(number: TextView, caption: String) =
      column(number, text(caption, 13f, c.muted)).apply {
        background = rounded(c.surface, 20)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        elevation = dp(1).toFloat()
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
      }

  private fun steps(vararg items: String) =
      column().apply {
        items.forEachIndexed { i, item ->
          val badge =
              text("${i + 1}", 13f, c.onPrimarySoft, bold = true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c.primarySoft) }
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
              }
          addView(
              row(badge, space(12), text(item, 15f, c.onSurface)).apply { gravity = Gravity.CENTER_VERTICAL },
              margins(bottom = 8))
        }
      }

  private fun card(vararg views: View, fill: Int = c.surface) =
      column(*views).apply {
        background = rounded(fill, 20)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        elevation = if (fill == c.surface) dp(1).toFloat() else 0f
      }

  // ---------------------------------------------------------------- building blocks

  private enum class Style { FILLED, TONAL, TEXT }

  private fun button(label: String, style: Style, onClick: () -> Unit) =
      Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        stateListAnimator = null
        minHeight = dp(48)
        setPadding(dp(20), 0, dp(20), 0)
        styleButton(this, style)
        setOnClickListener { onClick() }
      }

  private fun styleButton(button: Button, style: Style) {
    val (fill, textColor) =
        when (style) {
          Style.FILLED -> c.primary to Color.WHITE
          Style.TONAL -> c.primarySoft to c.onPrimarySoft
          Style.TEXT -> Color.TRANSPARENT to c.primary
        }
    button.setTextColor(textColor)
    button.background =
        RippleDrawable(ColorStateList.valueOf(c.ripple), rounded(fill, 24), rounded(Color.WHITE, 24))
  }

  private fun switchTint(on: Int, off: Int) =
      ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(on, off))

  private fun dot(view: View, color: Int) {
    view.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
  }

  private fun rounded(color: Int, radiusDp: Int, stroke: Int? = null) =
      GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        stroke?.let { setStroke(dp(1), it) }
      }

  private fun column(vararg views: View) =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        views.forEach { addView(it, it.layoutParams ?: matchWidth()) }
      }

  private fun row(vararg views: View) =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach {
          addView(it, it.layoutParams ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
      }

  private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
      TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
      }

  private fun space(widthDp: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(widthDp), 1) }

  private fun View.weighted() = apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

  private fun <T : View> T.withMargins(top: Int = 0, bottom: Int = 0): T = apply {
    layoutParams = margins(top = top, bottom = bottom)
  }

  private fun matchWidth() =
      LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

  private fun margins(top: Int = 0, bottom: Int = 0) =
      matchWidth().apply {
        topMargin = dp(top)
        bottomMargin = dp(bottom)
      }

  /** Android 15 and later draw apps behind the system bars. */
  private fun keepClearOfSystemBars(root: View) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    root.setOnApplyWindowInsetsListener { view, insets ->
      val bars =
          insets.getInsets(
              WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
      view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
      WindowInsets.CONSUMED
    }
    root.post {
      val light =
          WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
              WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
      window.insetsController?.setSystemBarsAppearance(if (c == Palette.DARK) 0 else light, light)
    }
  }

  private fun visibleIf(condition: Boolean) = if (condition) View.VISIBLE else View.GONE

  private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

  /** Colours for light and dark mode. */
  private class Palette(
      val background: Int,
      val surface: Int,
      val onSurface: Int,
      val muted: Int,
      val outline: Int,
      val outlineStrong: Int,
      val primary: Int,
      val primarySoft: Int,
      val onPrimarySoft: Int,
      val thumbOff: Int,
      val good: Int,
      val warn: Int,
      val warnSoft: Int,
      val onWarnSoft: Int,
      val error: Int,
      val ripple: Int,
  ) {
    companion object {
      val LIGHT =
          Palette(
              background = 0xFFF3F4F7.toInt(),
              surface = 0xFFFFFFFF.toInt(),
              onSurface = 0xFF1A1C22.toInt(),
              muted = 0xFF5E6470.toInt(),
              outline = 0xFFDCDFE6.toInt(),
              outlineStrong = 0xFFA4A9B3.toInt(),
              primary = 0xFFD32F2F.toInt(),
              primarySoft = 0xFFFDE3E1.toInt(),
              onPrimarySoft = 0xFF8C1D18.toInt(),
              thumbOff = 0xFFFFFFFF.toInt(),
              good = 0xFF2E9D4F.toInt(),
              warn = 0xFFE09B10.toInt(),
              warnSoft = 0xFFFFF2D9.toInt(),
              onWarnSoft = 0xFF5C3D00.toInt(),
              error = 0xFFC62828.toInt(),
              ripple = 0x33000000,
          )
      val DARK =
          Palette(
              background = 0xFF111317.toInt(),
              surface = 0xFF1D2026.toInt(),
              onSurface = 0xFFE7E9EE.toInt(),
              muted = 0xFFA2A8B4.toInt(),
              outline = 0xFF343842.toInt(),
              outlineStrong = 0xFF6B717D.toInt(),
              primary = 0xFFFF6B63.toInt(),
              primarySoft = 0xFF4A2522.toInt(),
              onPrimarySoft = 0xFFFFDAD6.toInt(),
              thumbOff = 0xFFB7BCC6.toInt(),
              good = 0xFF5BD178.toInt(),
              warn = 0xFFF2B544.toInt(),
              warnSoft = 0xFF3A2F17.toInt(),
              onWarnSoft = 0xFFFFE3B0.toInt(),
              error = 0xFFFF8A80.toInt(),
              ripple = 0x33FFFFFF,
          )
    }
  }

  private companion object {
    const val CODE_LENGTH = 12
    const val SHORT_ACTIVITY = 8
  }
}
