// rin-secure agent: the same phone tools for the on-device model (Gemma), so it works offline too.
package app.kaiwa.agent

import android.content.Context
import android.os.Looper
import android.util.Log
import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Tool calls from the local model run right away (off the main thread) so the model sees the result.
 * [untrusted] is true once the turn has read web/MCP content: then outgoing actions are refused.
 */
class LocalAgentTools(private val context: Context, private val untrusted: () -> Boolean) : ToolSet {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val outgoing = setOf("call_contact", "send_sms", "send_message", "send_to_telegram_saved")

  private fun run(name: String, args: JsonObject): Map<String, String> {
    if (name in outgoing && untrusted()) {
      return mapOf("result" to "Blocked: web/tool content was read in this turn. Ask the user to repeat the command.")
    }
    // Never block the UI thread (dialogs and the camera need it): run in the background instead.
    if (Looper.myLooper() == Looper.getMainLooper()) {
      scope.launch { AgentTools.execute(context, name, args) }
      return mapOf("result" to "Started")
    }
    val res = runBlocking(Dispatchers.Default) { AgentTools.execute(context, name, args) }
    Log.d("LocalAgentTools", "$name -> ${res.take(100)}")
    return mapOf("result" to res)
  }

  private fun yes(v: String) = Translit.norm(v) in setOf("true", "yes", "ha", "1", "da", "on")

  private fun a(vararg kv: Pair<String, Any>) =
    JsonObject().apply {
      for ((k, v) in kv) when (v) {
        is Boolean -> addProperty(k, v)
        is Number -> addProperty(k, v)
        else -> addProperty(k, v.toString())
      }
    }

  @Tool(description = "Get the current time, date and weekday.")
  fun getTime(): Map<String, String> = run("get_time", JsonObject())

  @Tool(description = "Phone call to a contact (by name as the user said it) or a phone number.")
  fun callContact(@ToolParam(description = "Contact name or phone number") contact: String): Map<String, String> =
    run("call_contact", a("contact" to contact))

  @Tool(description = "Send an SMS text message.")
  fun sendSms(
    @ToolParam(description = "Contact name or phone number") contact: String,
    @ToolParam(description = "Message text") text: String,
  ): Map<String, String> = run("send_sms", a("contact" to contact, "text" to text))

  @Tool(description = "Send a chat message through Telegram, WhatsApp or Instagram.")
  fun sendMessage(
    @ToolParam(description = "telegram, whatsapp or instagram") app: String,
    @ToolParam(description = "Recipient name or @username") contact: String,
    @ToolParam(description = "Message text") text: String,
  ): Map<String, String> = run("send_message", a("app" to app.lowercase().trim(), "contact" to contact, "text" to text))

  @Tool(description = "Send a note, the last photo/video and/or the location to the user's own Telegram Saved Messages (Избранное).")
  fun sendToTelegramSaved(
    @ToolParam(description = "Text to send (may be empty)") text: String,
    @ToolParam(description = "\"true\" to attach the last photo or video") attachLastMedia: String,
    @ToolParam(description = "\"true\" to add the current location") withLocation: String,
  ): Map<String, String> =
    run("send_to_telegram_saved", a("text" to text, "attach_last_media" to yes(attachLastMedia), "with_location" to yes(withLocation)))

  @Tool(description = "Take a photo now.")
  fun takePhoto(@ToolParam(description = "\"front\" for selfie, otherwise \"back\"") camera: String): Map<String, String> =
    run("take_photo", a("camera" to if (camera.contains("front", true) || camera.contains("selfi", true)) "front" else "back"))

  @Tool(description = "Record a video for some minutes in the background; can send it to Telegram Saved Messages when done.")
  fun recordVideo(
    @ToolParam(description = "Duration in minutes, e.g. \"5\" or \"0.5\"") minutes: String,
    @ToolParam(description = "\"true\" to send it to Telegram Saved Messages when finished") sendToTelegramSaved: String,
    @ToolParam(description = "\"true\" to add the location to that message") withLocation: String,
  ): Map<String, String> =
    run(
      "record_video",
      a(
        "minutes" to (minutes.replace(',', '.').filter { it.isDigit() || it == '.' }.toDoubleOrNull() ?: 1.0),
        "send_to_telegram_saved" to yes(sendToTelegramSaved),
        "with_location" to yes(withLocation),
      ),
    )

  @Tool(description = "Get the current GPS location with a map link.")
  fun getLocation(): Map<String, String> = run("get_location", JsonObject())

  @Tool(description = "Open a website or search the web in the browser.")
  fun openUrl(@ToolParam(description = "URL or search words") url: String): Map<String, String> =
    run("open_url", a("url" to url))
}
