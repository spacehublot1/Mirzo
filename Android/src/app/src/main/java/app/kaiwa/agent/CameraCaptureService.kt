// rin-secure agent: takes photos and timed videos on command, saved to the gallery (Pictures/RIN, Movies/RIN).
package app.kaiwa.agent

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.CancellationSignal
import android.provider.MediaStore
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "RinCamera"
private const val CHANNEL = "rin_agent_camera"
private const val NOTIF_ID = 7301

/** What to do automatically when a timed video finishes. */
data class VideoFollowUp(val sendToTelegramSaved: Boolean = false, val withLocation: Boolean = false, val caption: String = "")

class CameraCaptureService : LifecycleService() {
  private var recording: Recording? = null
  private var stopJob: Job? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    super.onStartCommand(intent, flags, startId)
    when (intent?.action) {
      ACTION_PHOTO -> startPhoto(intent.getIntExtra("id", 0), intent.getBooleanExtra("front", false))
      ACTION_VIDEO -> startVideo(intent)
      ACTION_STOP -> recording?.stop()
    }
    return START_NOT_STICKY
  }

  private fun goForeground(text: String, withMic: Boolean) {
    val nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel(CHANNEL, "Cloud Agent camera", NotificationManager.IMPORTANCE_LOW))
    val stop =
      PendingIntent.getService(
        this,
        1,
        Intent(this, CameraCaptureService::class.java).setAction(ACTION_STOP),
        PendingIntent.FLAG_IMMUTABLE,
      )
    val n =
      Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.presence_video_online)
        .setContentTitle("Cloud Agent")
        .setContentText(text)
        .setOngoing(true)
        .addAction(Notification.Action.Builder(null, "Тўхтатиш", stop).build())
        .build()
    var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
    if (withMic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
    startForeground(NOTIF_ID, n, type)
  }

  private fun notifyDone(text: String) {
    val nm = getSystemService(NotificationManager::class.java)
    nm.notify(
      NOTIF_ID + 1,
      Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.presence_video_online)
        .setContentTitle("Cloud Agent")
        .setContentText(text)
        .setAutoCancel(true)
        .build(),
    )
  }

  private fun selector(front: Boolean) =
    if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

  private fun withProvider(block: (ProcessCameraProvider) -> Unit) {
    val f = ProcessCameraProvider.getInstance(this)
    f.addListener({ block(f.get()) }, ContextCompat.getMainExecutor(this))
  }

  private fun startPhoto(id: Int, front: Boolean) {
    goForeground("Расмга олинмоқда…", withMic = false)
    withProvider { provider ->
      try {
        val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
        provider.unbindAll()
        provider.bindToLifecycle(this, selector(front), capture)
        lifecycleScope.launch {
          delay(900) // let auto-exposure settle
          val values = mediaValues("CloudAgent_${System.currentTimeMillis()}.jpg", "image/jpeg", "Pictures/CloudAgent")
          val opts =
            ImageCapture.OutputFileOptions.Builder(
                contentResolver,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values,
              )
              .build()
          capture.takePicture(
            opts,
            ContextCompat.getMainExecutor(this@CameraCaptureService),
            object : ImageCapture.OnImageSavedCallback {
              override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                lastMedia = output.savedUri
                finishRequest(id, output.savedUri)
              }

              override fun onError(exception: ImageCaptureException) {
                Log.w(TAG, "photo failed", exception)
                finishRequest(id, null)
              }
            },
          )
        }
      } catch (e: Exception) {
        Log.w(TAG, "camera bind failed", e)
        finishRequest(id, null)
      }
    }
  }

  private fun finishRequest(id: Int, uri: Uri?) {
    photoRequests.remove(id)?.complete(uri)
    withProvider { it.unbindAll() }
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  @SuppressLint("MissingPermission")
  private fun startVideo(intent: Intent) {
    if (recording != null) return
    val minutes = intent.getDoubleExtra("minutes", 1.0).coerceIn(0.1, 120.0)
    val front = intent.getBooleanExtra("front", false)
    val follow =
      VideoFollowUp(
        intent.getBooleanExtra("sendSaved", false),
        intent.getBooleanExtra("withLocation", false),
        intent.getStringExtra("caption").orEmpty(),
      )
    val audio = Perms.has(this, android.Manifest.permission.RECORD_AUDIO)
    goForeground("Видео ёзилмоқда (${fmtMinutes(minutes)})…", withMic = audio)
    withProvider { provider ->
      try {
        val recorder =
          Recorder.Builder()
            .setQualitySelector(
              QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))
            )
            .build()
        val videoCapture = VideoCapture.withOutput(recorder)
        provider.unbindAll()
        provider.bindToLifecycle(this, selector(front), videoCapture)
        val values = mediaValues("CloudAgent_${System.currentTimeMillis()}.mp4", "video/mp4", "Movies/CloudAgent")
        val out =
          MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values)
            .build()
        var pending = recorder.prepareRecording(this, out)
        if (audio) pending = pending.withAudioEnabled()
        isRecording = true
        recording =
          pending.start(ContextCompat.getMainExecutor(this)) { ev ->
            if (ev is VideoRecordEvent.Finalize) onVideoDone(ev, follow)
          }
        stopJob =
          lifecycleScope.launch {
            delay((minutes * 60_000).toLong())
            recording?.stop()
          }
      } catch (e: Exception) {
        Log.w(TAG, "video start failed", e)
        notifyDone("Видео бошланмади: ${e.message}")
        stopSelf()
      }
    }
  }

  private fun onVideoDone(ev: VideoRecordEvent.Finalize, follow: VideoFollowUp) {
    recording = null
    isRecording = false
    stopJob?.cancel()
    withProvider { it.unbindAll() }
    val uri = ev.outputResults.outputUri.takeIf { it != Uri.EMPTY }
    if (uri == null || (ev.hasError() && ev.error != VideoRecordEvent.Finalize.ERROR_NONE && uri == null)) {
      notifyDone("Видео сақланмади (хато ${ev.error})")
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return
    }
    lastMedia = uri
    if (!follow.sendToTelegramSaved) {
      notifyDone("Видео галереяга сақланди (Movies/CloudAgent)")
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return
    }
    lifecycleScope.launch {
      var caption = follow.caption
      if (follow.withLocation) {
        val loc = LocationHelper.current(this@CameraCaptureService)
        if (loc != null) caption = (caption + "\n" + LocationHelper.describe(loc)).trim()
      }
      val res = Messaging.sendToTelegramSaved(this@CameraCaptureService, caption, listOf(uri))
      notifyDone(res)
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
    }
  }

  private fun mediaValues(name: String, mime: String, path: String) =
    ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, name)
      put(MediaStore.MediaColumns.MIME_TYPE, mime)
      put(MediaStore.MediaColumns.RELATIVE_PATH, path)
    }

  companion object {
    const val ACTION_PHOTO = "app.kaiwa.agent.PHOTO"
    const val ACTION_VIDEO = "app.kaiwa.agent.VIDEO"
    const val ACTION_STOP = "app.kaiwa.agent.STOP"

    /** The last photo/video RIN captured (so "send it to Telegram" can attach it). */
    @Volatile var lastMedia: Uri? = null

    /** True while a timed video is being recorded (the wake-word listener frees the mic meanwhile). */
    @Volatile var isRecording = false
      private set

    private val photoRequests = ConcurrentHashMap<Int, CompletableDeferred<Uri?>>()
    private val ids = AtomicInteger(1)

    fun fmtMinutes(m: Double): String =
      if (m < 1.0) "${(m * 60).toInt()} сония" else if (m % 1.0 == 0.0) "${m.toInt()} минут" else "$m минут"

    suspend fun photo(context: Context, front: Boolean): Uri? {
      val id = ids.getAndIncrement()
      val d = CompletableDeferred<Uri?>()
      photoRequests[id] = d
      ContextCompat.startForegroundService(
        context,
        Intent(context, CameraCaptureService::class.java)
          .setAction(ACTION_PHOTO)
          .putExtra("id", id)
          .putExtra("front", front),
      )
      return withTimeoutOrNull(25_000) { d.await() }.also { photoRequests.remove(id) }
    }

    fun startVideo(context: Context, minutes: Double, front: Boolean, follow: VideoFollowUp) {
      ContextCompat.startForegroundService(
        context,
        Intent(context, CameraCaptureService::class.java)
          .setAction(ACTION_VIDEO)
          .putExtra("minutes", minutes)
          .putExtra("front", front)
          .putExtra("sendSaved", follow.sendToTelegramSaved)
          .putExtra("withLocation", follow.withLocation)
          .putExtra("caption", follow.caption),
      )
    }

    fun stopVideo(context: Context) {
      context.startService(Intent(context, CameraCaptureService::class.java).setAction(ACTION_STOP))
    }
  }
}

object LocationHelper {
  @SuppressLint("MissingPermission")
  suspend fun current(context: Context): Location? {
    if (!Perms.has(context, android.Manifest.permission.ACCESS_FINE_LOCATION) &&
        !Perms.has(context, android.Manifest.permission.ACCESS_COARSE_LOCATION)) return null
    val lm = context.getSystemService(LocationManager::class.java) ?: return null
    for (p in listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
      val enabled = try { lm.isProviderEnabled(p) } catch (_: Exception) { false }
      if (!enabled) continue
      val loc =
        withTimeoutOrNull(12_000) {
          suspendCancellableCoroutine<Location?> { cont ->
            val cs = CancellationSignal()
            try {
              lm.getCurrentLocation(p, cs, ContextCompat.getMainExecutor(context)) { cont.resume(it) }
            } catch (e: Exception) {
              cont.resume(null)
            }
            cont.invokeOnCancellation { cs.cancel() }
          }
        }
      if (loc != null) return loc
    }
    return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
      .mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: Exception) { null } }
      .maxByOrNull { it.time }
  }

  fun describe(loc: Location): String =
    "📍 %.6f, %.6f\nhttps://maps.google.com/?q=%.6f,%.6f".format(
      java.util.Locale.US, loc.latitude, loc.longitude, loc.latitude, loc.longitude,
    )
}
