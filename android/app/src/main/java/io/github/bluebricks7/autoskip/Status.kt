package io.github.bluebricks7.autoskip

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap

/** Each TV's current status, for the screen and the notification. */
object Status {
  private val main = Handler(Looper.getMainLooper())
  private val byTv = ConcurrentHashMap<String, State>()

  enum class Kind { CONNECTING, LINKED, PROBLEM }

  data class State(val kind: Kind, val text: String)

  /** Called on the main thread whenever something changed. Set it from the main thread. */
  var onChange: (() -> Unit)? = null

  fun of(screenId: String): State? = byTv[screenId]

  fun set(screenId: String, state: State) {
    byTv[screenId] = state
    changed()
  }

  fun remove(screenId: String) {
    byTv.remove(screenId)
    changed()
  }

  fun clear() {
    byTv.clear()
    changed()
  }

  fun changed() {
    main.post { onChange?.invoke() }
  }
}
