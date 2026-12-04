// rin-secure agent: optional always-listening mode. Says "Jarvis" (or your own wake word) → opens the
// assistant popup with the microphone on. Fully offline (Vosk). Runs only while you keep it switched on.
package app.kaiwa.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.kaiwa.assistant.AssistantOverlayActivity
import app.kaiwa.speech.VoskStt
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService

private const val TAG = "WakeWord"
private const val CHANNEL = "cloud_agent_wake"
private const val NOTIF_ID = 7401

@AndroidEntryPoint
class WakeWordService : LifecycleService() {
  @Inject lateinit var vosk: VoskStt

  private var speech: SpeechService? = null
  @Volatile private var lastTrigger = 0L

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    super.onStartCommand(intent, flags, startId)
    if (intent?.action == ACTION_STOP) {
      setEnabled(this, false)
      stopListening()
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return START_NOT_STICKY
    }
    goForeground()
    running = true
    lifecycleScope.launch {
      withContext(Dispatchers.IO) { vosk.prepare() }
      // Keep the mic free while the popup, a call-style recording or video capture uses it.
      while (isActive) {
        val mustPause = popupActive || CameraCaptureService.isRecording || System.currentTimeMillis() - lastTrigger < 4000
        if (mustPause && speech != null) stopListening()
        if (!mustPause && speech == null) startListening()
        delay(1000)
      }
    }
    return START_STICKY
  }

  private fun goForeground() {
    val nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel(CHANNEL, "Cloud Agent wake word", NotificationManager.IMPORTANCE_LOW))
    val stop =
      PendingIntent.getService(
        this, 2, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
      )
    val n =
      Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
        .setContentTitle("Cloud Agent тинглаяпти")
        .setContentText("«${wakeWord(this)}» денг — ёрдамчи очилади")
        .setOngoing(true)
        .addAction(Notification.Action.Builder(null, "Ўчириш", stop).build())
        .build()
    startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
  }

  private fun startListening() {
    if (!Perms.has(this, android.Manifest.permission.RECORD_AUDIO)) return
    val rec = vosk.newRecognizer() ?: return
    try {
      val svc = SpeechService(rec, vosk.sampleRate)
      svc.startListening(
        object : RecognitionListener {
          override fun onPartialResult(hypothesis: String?) = check(hypothesis, "partial")
          override fun onResult(hypothesis: String?) = check(hypothesis, "text")
          override fun onFinalResult(hypothesis: String?) = check(hypothesis, "text")
          override fun onError(exception: Exception?) {
            Log.w(TAG, "listen error", exception)
            stopListening()
          }
          override fun onTimeout() = stopListening()
        }
      )
      speech = svc
    } catch (e: Exception) {
      Log.w(TAG, "cannot start mic", e)
    }
  }

  private fun stopListening() {
    runCatching { speech?.stop() }
    runCatching { speech?.shutdown() }
    speech = null
  }

  private fun check(json: String?, key: String) {
    val heard = runCatching { JSONObject(json ?: "{}").optString(key) }.getOrDefault("")
    if (heard.isBlank()) return
    if (!matches(this, heard)) return
    if (System.currentTimeMillis() - lastTrigger < 4000) return
    lastTrigger = System.currentTimeMillis()
    stopListening()
    Log.i(TAG, "wake word heard: $heard")
    val ctx: Context = AgentAccessibilityService.instance ?: this
    ctx.startActivity(
      Intent(ctx, AssistantOverlayActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .putExtra(EXTRA_AUTO_VOICE, true)
    )
  }

  override fun onDestroy() {
    running = false
    stopListening()
    super.onDestroy()
  }

  companion object {
    const val ACTION_STOP = "app.kaiwa.agent.WAKE_STOP"
    const val EXTRA_AUTO_VOICE = "auto_voice"
    private const val PREFS = "cloud_agent"

    @Volatile var popupActive = false
    @Volatile var running = false
      private set

    private val DEFAULT_VARIANTS = listOf("jarvis", "jarbis", "jarviz", "djarvis", "dzharvis", "jervis", "jarvi", "charvis", "garvis")

    fun wakeWord(context: Context): String =
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("wake_word", null) ?: "Жарвис"

    fun setWakeWord(context: Context, word: String) {
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("wake_word", word.trim()).apply()
    }

    fun isEnabled(context: Context) =
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("wake_enabled", false)

    private fun setEnabled(context: Context, on: Boolean) {
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("wake_enabled", on).apply()
    }

    /** True when the heard phrase contains the wake word (spaces ignored, any script). */
    fun matches(context: Context, heard: String): Boolean {
      val h = Translit.norm(heard).replace(" ", "")
      val custom = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("wake_word", null)
      val words = if (custom != null) listOf(Translit.norm(custom).replace(" ", "")) else DEFAULT_VARIANTS
      return words.any { it.length >= 3 && h.contains(it) }
    }

    suspend fun start(context: Context): String {
      if (!Perms.ensure(context, android.Manifest.permission.RECORD_AUDIO)) return "Микрофон учун рухсат берилмади"
      setEnabled(context, true)
      ContextCompat.startForegroundService(context, Intent(context, WakeWordService::class.java))
      return "Доимий тинглаш ёқилди: «${wakeWord(context)}» десангиз ёрдамчи очилади. Биринчи марта овоз модели юклаб олиниши мумкин."
    }

    fun stop(context: Context): String {
      setEnabled(context, false)
      runCatching { context.startService(Intent(context, WakeWordService::class.java).setAction(ACTION_STOP)) }
      return "Доимий тинглаш ўчирилди"
    }
  }
}
