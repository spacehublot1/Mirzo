// rin-secure agent: lets RIN read the screen and tap/type in other apps — only when the user asks.
package app.kaiwa.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

class AgentAccessibilityService : AccessibilityService() {

  override fun onServiceConnected() {
    super.onServiceConnected()
    instance = this
  }

  // RIN never acts on events by itself: it only reacts to explicit user commands.
  override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

  override fun onInterrupt() {}

  override fun onDestroy() {
    if (instance === this) instance = null
    super.onDestroy()
  }

  companion object {
    @Volatile var instance: AgentAccessibilityService? = null
      private set

    val isOn: Boolean
      get() = instance != null

    fun openSettings(context: Context) {
      context.startActivity(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      )
    }

    private fun root(): AccessibilityNodeInfo? = instance?.rootInActiveWindow

    fun currentPackage(): String = root()?.packageName?.toString().orEmpty()

    /** Visible text on screen, one element per line; clickable ones are marked with [*]. */
    fun readScreen(maxChars: Int = 3500): String {
      val r = root() ?: return ""
      val sb = StringBuilder("App: ${r.packageName}\n")
      fun walk(n: AccessibilityNodeInfo?, depth: Int) {
        if (n == null || sb.length > maxChars || depth > 40) return
        val t = n.text?.toString()?.trim().orEmpty()
        val d = n.contentDescription?.toString()?.trim().orEmpty()
        val label = if (t.isNotEmpty()) t else d
        if (label.isNotEmpty() && n.isVisibleToUser) {
          val mark = if (n.isClickable || n.isEditable) "[*] " else ""
          sb.append(mark).append(label.take(200)).append('\n')
        }
        for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
      }
      walk(r, 0)
      return sb.toString().take(maxChars)
    }

    private fun allNodes(): List<AccessibilityNodeInfo> {
      val out = mutableListOf<AccessibilityNodeInfo>()
      fun walk(n: AccessibilityNodeInfo?, depth: Int) {
        if (n == null || depth > 45 || out.size > 2500) return
        out.add(n)
        for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
      }
      walk(root(), 0)
      return out
    }

    private fun labelOf(n: AccessibilityNodeInfo): String =
      (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim()

    /** Finds a visible node whose text/description matches one of [labels] (any script). */
    fun findNode(labels: List<String>, exact: Boolean = false, skipEditable: Boolean = true): AccessibilityNodeInfo? {
      val wanted = labels.map { Translit.norm(it) }.filter { it.isNotEmpty() }
      val nodes = allNodes().filter { it.isVisibleToUser && !(skipEditable && it.isEditable) }
      for (w in wanted) {
        nodes.firstOrNull { Translit.norm(labelOf(it)) == w }?.let { return it }
      }
      if (exact) return null
      for (w in wanted) {
        nodes.firstOrNull { val l = Translit.norm(labelOf(it)); l.isNotEmpty() && l.contains(w) }?.let { return it }
      }
      return null
    }

    fun click(node: AccessibilityNodeInfo): Boolean {
      var n: AccessibilityNodeInfo? = node
      while (n != null) {
        if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        n = n.parent
      }
      val r = Rect()
      node.getBoundsInScreen(r)
      return tapAt(r.exactCenterX(), r.exactCenterY())
    }

    fun tapAt(x: Float, y: Float): Boolean {
      val s = instance ?: return false
      val p = Path().apply { moveTo(x, y) }
      val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build()
      return s.dispatchGesture(g, null, null)
    }

    fun clickText(labels: List<String>, exact: Boolean = false): Boolean =
      findNode(labels, exact)?.let { click(it) } ?: false

    fun clickViewId(ids: List<String>): Boolean {
      val r = root() ?: return false
      for (id in ids) {
        val found = r.findAccessibilityNodeInfosByViewId(id)
        val n = found.firstOrNull { it.isVisibleToUser } ?: continue
        if (click(n)) return true
      }
      return false
    }

    /** Types into the focused field, or the first editable field on screen. */
    fun typeText(text: String): Boolean {
      val r = root() ?: return false
      val target =
        r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
          ?: allNodes().firstOrNull { it.isEditable && it.isVisibleToUser }
          ?: return false
      target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
      val args = Bundle().apply {
        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
      }
      return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /**
     * Messenger-agnostic Send: the clickable element sitting to the right of the message input
     * (where Telegram, WhatsApp, Instagram and most chat apps put it), rightmost first.
     */
    fun clickSendNearInput(): Boolean {
      val nodes = allNodes().filter { it.isVisibleToUser }
      val input = nodes.lastOrNull { it.isEditable } ?: return false
      val ib = Rect().also { input.getBoundsInScreen(it) }
      val band = (ib.height() / 2).coerceAtLeast(60)
      val candidate =
        nodes
          .filter { (it.isClickable || it.isLongClickable) && !it.isEditable }
          .map { it to Rect().also { r -> it.getBoundsInScreen(r) } }
          .filter { (_, r) ->
            r.width() in 20..400 && r.left >= ib.right - 40 && r.centerY() in (ib.top - band)..(ib.bottom + band)
          }
          .maxByOrNull { (_, r) -> r.right }
          ?.first ?: return false
      return click(candidate)
    }

    suspend fun waitAndClickSendNearInput(timeoutMs: Long = 3000): Boolean {
      val end = System.currentTimeMillis() + timeoutMs
      while (System.currentTimeMillis() < end) {
        if (clickSendNearInput()) return true
        delay(300)
      }
      return false
    }

    fun scroll(down: Boolean): Boolean {
      val n = allNodes().firstOrNull { it.isScrollable && it.isVisibleToUser } ?: return false
      return n.performAction(
        if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
      )
    }

    fun global(action: Int): Boolean = instance?.performGlobalAction(action) ?: false

    /** Polls until [pkgPrefix] is on screen (true) or the timeout passes. */
    suspend fun waitForApp(pkgPrefix: String, timeoutMs: Long = 8000): Boolean {
      val end = System.currentTimeMillis() + timeoutMs
      while (System.currentTimeMillis() < end) {
        if (currentPackage().startsWith(pkgPrefix)) return true
        delay(250)
      }
      return false
    }

    /** Polls for a node matching [labels] and clicks it. */
    suspend fun waitAndClick(labels: List<String>, timeoutMs: Long = 6000, exact: Boolean = false): Boolean {
      val end = System.currentTimeMillis() + timeoutMs
      while (System.currentTimeMillis() < end) {
        if (clickText(labels, exact)) return true
        delay(300)
      }
      return false
    }

    suspend fun waitAndClickId(ids: List<String>, timeoutMs: Long = 6000): Boolean {
      val end = System.currentTimeMillis() + timeoutMs
      while (System.currentTimeMillis() < end) {
        if (clickViewId(ids)) return true
        delay(300)
      }
      return false
    }
  }
}
