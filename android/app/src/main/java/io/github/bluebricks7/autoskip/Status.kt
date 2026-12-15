package io.github.bluebricks7.autoskip

import android.os.Handler
import android.os.Looper

/** The service's current status, for the screen to show. */
object Status {
  private val main = Handler(Looper.getMainLooper())

  @Volatile
  var text: String = "Off"
    private set

  /** Called on the main thread whenever something changed. Set it from the main thread. */
  var onChange: (() -> Unit)? = null

  fun set(value: String) {
    text = value
    changed()
  }

  fun changed() {
    main.post { onChange?.invoke() }
  }
}
