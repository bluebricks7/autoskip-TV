package io.github.bluebricks7.autoskip.lounge

import org.json.JSONArray

/**
 * Splits the lounge stream into event lists. The stream is a length line followed by a JSON
 * array that may span lines. The end is found by matching brackets, not by the length, so
 * titles with emoji or accents can't put it out of step.
 */
class EventChunkParser {
  private val chunk = StringBuilder()
  private var depth = 0
  private var inString = false
  private var escaped = false

  /** Feeds one line (without its newline). Returns a complete event list, or null. */
  fun feed(line: String): JSONArray? {
    if (chunk.isEmpty() && !line.trimStart().startsWith("[")) return null // length line or blank
    for (c in line) {
      when {
        escaped -> escaped = false
        inString -> if (c == '\\') escaped = true else if (c == '"') inString = false
        c == '"' -> inString = true
        c == '[' || c == '{' -> depth++
        c == ']' || c == '}' -> depth--
      }
    }
    chunk.append(line)
    if (depth > 0 || inString) return null
    val text = chunk.toString()
    chunk.setLength(0)
    depth = 0
    return JSONArray(text)
  }
}
