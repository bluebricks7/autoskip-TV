package io.github.bluebricks7.autoskip

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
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
  private lateinit var status: TextView
  private lateinit var count: TextView
  private lateinit var linkSection: LinearLayout
  private lateinit var linkedSection: LinearLayout
  private lateinit var code: EditText
  private lateinit var linkButton: Button
  private lateinit var message: TextView
  private lateinit var onOff: Switch
  private lateinit var batterySection: LinearLayout
  private lateinit var activity: TextView
  private lateinit var phoneStatus: TextView
  private lateinit var phoneButton: Button

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    store = Store(this)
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

  private fun refresh() {
    val linked = store.auth != null
    status.text = if (!linked) "No TV linked yet" else if (store.enabled) Status.text else "Off"
    count.text = "Ads skipped: ${store.skipped}"
    count.visibility = visibleIf(linked)
    linkSection.visibility = visibleIf(!linked)
    linkedSection.visibility = visibleIf(linked)
    if (onOff.isChecked != store.enabled) onOff.isChecked = store.enabled
    val power = getSystemService(PowerManager::class.java)
    batterySection.visibility = visibleIf(linked && !power.isIgnoringBatteryOptimizations(packageName))
    activity.text = store.activity.ifEmpty { "Nothing yet" }
    val phoneOn = YouTubeSkipService.isOn(this)
    phoneStatus.text =
        if (phoneOn) "On. Ads skipped in the YouTube app: ${store.phoneSkipped}"
        else "Off. Turn it on in Accessibility settings: tap the button, then Installed apps > autoskip-TV."
    phoneButton.text = if (phoneOn) "Turn off in Accessibility settings" else "Turn on in Accessibility settings"
  }

  private fun link() {
    val digits = code.text.filter { it in '0'..'9' }.toString()
    if (digits.length != CODE_LENGTH) {
      message.text = "The TV code has $CODE_LENGTH digits."
      return
    }
    getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(code.windowToken, 0)
    linkButton.isEnabled = false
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
        .setMessage("Ads won't be skipped until you link it again with a new code.")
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
    status = text("", 18f)
    count = text("", 16f)
    code =
        EditText(this).apply {
          hint = "TV code"
          inputType = InputType.TYPE_CLASS_PHONE // digits, and allows the spaces shown on the TV
          textSize = 20f
          setSingleLine()
        }
    linkButton = button("Link TV") { link() }
    message = text("", 14f)
    linkSection =
        column(
            text("On the TV, open YouTube > Settings > Link with TV code, then type the code here.", 16f),
            code,
            linkButton,
            message)
    onOff =
        Switch(this).apply {
          text = "Skip ads on the TV"
          textSize = 18f
          setPadding(0, dp(12), 0, dp(12))
          setOnClickListener {
            store.enabled = isChecked
            if (isChecked) SkipService.start(this@MainActivity) else SkipService.stop(this@MainActivity)
            refresh()
          }
        }
    batterySection =
        column(
            heading("One more step"),
            text("Let the app run in the background, or Android will stop it while your phone is locked.", 16f),
            button("Allow in background") { allowBackground() })
    linkedSection =
        column(
            onOff,
            batterySection,
            heading("If it keeps stopping"),
            text("Open the app's settings, tap Battery and choose Unrestricted.", 16f),
            button("Open app settings") { openAppSettings() },
            button("Unlink TV") { confirmUnlink() })
    activity = text("", 14f).apply { setTextIsSelectable(true) }
    phoneStatus = text("", 16f)
    phoneButton = button("") { openAccessibilitySettings() }
    val phoneSection =
        column(
            heading("YouTube on this phone"),
            phoneStatus,
            phoneButton,
            text(
                "If Android says the setting is restricted: open app settings, tap ⋮ (top right) > " +
                    "Allow restricted settings, then try again.",
                14f),
            button("Open app settings") { openAppSettings() })

    val content =
        column(
            text(getString(R.string.app_name), 28f).apply { typeface = Typeface.DEFAULT_BOLD },
            status,
            count,
            linkSection,
            linkedSection,
            phoneSection,
            heading("Recent activity"),
            activity)
    content.setPadding(dp(20), dp(20), dp(20), dp(20))
    return ScrollView(this).apply {
      addView(content)
      keepClearOfSystemBars(this)
    }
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
      val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
      val light =
          WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
              WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
      window.insetsController?.setSystemBarsAppearance(
          if (night == Configuration.UI_MODE_NIGHT_YES) 0 else light, light)
    }
  }

  private fun column(vararg views: View) =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        views.forEach {
          addView(it, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
      }

  private fun text(value: String, size: Float) =
      TextView(this).apply {
        text = value
        textSize = size
        setPadding(0, dp(6), 0, dp(6))
      }

  private fun heading(value: String) =
      text(value, 18f).apply {
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(20), 0, dp(4))
      }

  private fun button(label: String, onClick: () -> Unit) =
      Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
      }

  private fun visibleIf(condition: Boolean) = if (condition) View.VISIBLE else View.GONE

  private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

  private companion object {
    const val CODE_LENGTH = 12
  }
}
