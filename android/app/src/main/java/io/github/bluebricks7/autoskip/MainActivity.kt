package io.github.bluebricks7.autoskip

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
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
import io.github.bluebricks7.autoskip.lounge.LoungeClient
import io.github.bluebricks7.autoskip.lounge.PairingRefused
import java.io.IOException
import kotlin.concurrent.thread

/** The only screen: link the TV, switch skipping on or off, set up the YouTube app, and see what happened. */
@SuppressLint("SetTextI18n", "UseSwitchCompatOrMaterialCode") // English only; no AndroidX needed
class MainActivity : Activity() {
  private lateinit var store: Store
  private lateinit var c: Palette

  private lateinit var tvCount: TextView
  private lateinit var phoneCount: TextView
  private lateinit var tvDot: View
  private lateinit var tvStatus: TextView
  private lateinit var linkSection: LinearLayout
  private lateinit var linkedSection: LinearLayout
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
  private lateinit var unlinkButton: Button
  private var showAllActivity = false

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
    if (store.enabled && store.auth != null) SkipService.start(this)
    refresh()
  }

  override fun onStop() {
    Status.onChange = null
    super.onStop()
  }

  // ---------------------------------------------------------------- state

  private fun refresh() {
    val auth = store.auth
    val linked = auth != null
    tvCount.text = store.skipped.toString()
    phoneCount.text = store.phoneSkipped.toString()

    linkSection.visibility = visibleIf(!linked)
    linkedSection.visibility = visibleIf(linked)
    unlinkButton.visibility = visibleIf(linked)
    if (tvSwitch.isChecked != store.enabled) tvSwitch.isChecked = store.enabled
    val (tvText, tvColor) =
        when {
          !linked -> "Not linked yet" to c.muted
          !store.enabled -> "Off" to c.muted
          Status.text.startsWith("Linked") -> Status.text to c.good
          else -> Status.text to c.warn
        }
    tvStatus.text = tvText
    dot(tvDot, tvColor)

    val phoneOn = YouTubeSkipService.isOn(this)
    phoneStatus.text = if (phoneOn) "On" else "Off"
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
            store.auth = LoungeClient(SkipService.DEVICE_NAME).pair(digits)
            store.enabled = true
            store.addActivity("TV linked")
            null
          } catch (_: PairingRefused) {
            "That code didn't work. It may be mistyped or expired: get a new one on the TV and try again."
          } catch (_: IOException) {
            "Can't reach YouTube. Check your internet connection and try again."
          }
      runOnUiThread { linkFinished(problem) }
    }
  }

  private fun linkFinished(problem: String?) {
    if (isDestroyed) return
    linkButton.isEnabled = true
    message.setTextColor(c.error)
    message.text = problem.orEmpty()
    if (problem != null) return
    code.text.clear()
    SkipService.start(this)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
    }
    refresh()
  }

  private fun confirmUnlink() {
    AlertDialog.Builder(this)
        .setTitle("Unlink this TV?")
        .setMessage("Ads on the TV won't be skipped until you link it again with a new code.")
        .setPositiveButton("Unlink") { _, _ ->
          store.enabled = false
          store.auth = null
          SkipService.stop(this)
          store.addActivity("TV unlinked")
          refresh()
        }
        .setNegativeButton("Cancel", null)
        .show()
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

    // Totals
    tvCount = text("0", 32f, c.onSurface, bold = true)
    phoneCount = text("0", 32f, c.onSurface, bold = true)
    content.addView(
        row(
            stat(tvCount, "skipped on the TV"),
            space(12),
            stat(phoneCount, "skipped on this phone")),
        margins(bottom = 16))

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
    linkedSection =
        column(
            tvSwitch,
            text("Works with the phone locked. You don't need a new code again.", 14f, c.muted)
                .withMargins(top = 4))
    content.addView(
        card(cardHeader("TV", tvDot, tvStatus), linkSection, linkedSection), margins(bottom = 12))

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
                button("App settings", Style.TEXT) { openAppSettings() })),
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
    unlinkButton =
        button("Unlink TV", Style.TEXT) { confirmUnlink() }.apply { setTextColor(c.error) }
    content.addView(
        row(button("App settings", Style.TEXT) { openAppSettings() }, View(this).weighted(), unlinkButton))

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
