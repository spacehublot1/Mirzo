// rin-secure agent: shared helpers (text normalisation, contacts, runtime permissions, confirmations).
package app.kaiwa.agent

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.ContactsContract
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Lower-cases, transliterates Cyrillic (Uzbek + Russian) to Latin and drops apostrophes. */
object Translit {
  private val map =
    mapOf(
      'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo",
      'ж' to "j", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m",
      'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
      'ф' to "f", 'х' to "x", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "sh", 'ъ' to "",
      'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya", 'ў' to "o", 'қ' to "q",
      'ғ' to "g", 'ҳ' to "h", 'і' to "i",
    )
  private val apostrophes = Regex("[\\u0027\\u2018\\u2019\\u02BB\\u02BC\\u0060\\u00B4]")

  fun norm(s: String): String {
    val sb = StringBuilder()
    for (ch in s.lowercase()) sb.append(map[ch] ?: ch.toString())
    return sb.toString().replace(apostrophes, "").replace(Regex("\\s+"), " ").trim()
  }
}

data class ContactMatch(val name: String, val number: String)

object Contacts {
  /** Best contact for a spoken name (any script), or the input itself when it is a phone number. */
  fun find(context: Context, query: String): ContactMatch? {
    val digits = query.filter { it.isDigit() || it == '+' }
    if (digits.count { it.isDigit() } >= 5 && digits.length >= query.replace(" ", "").length - 1) {
      return ContactMatch(query.trim(), digits)
    }
    if (!Perms.has(context, android.Manifest.permission.READ_CONTACTS)) return null
    val q = Translit.norm(query).removeSuffix(" ga").trim()
    if (q.isEmpty()) return null
    val candidates = mutableListOf<ContactMatch>()
    context.contentResolver
      .query(
        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        arrayOf(
          ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
          ContactsContract.CommonDataKinds.Phone.NUMBER,
        ),
        null,
        null,
        null,
      )
      ?.use { c ->
        while (c.moveToNext()) {
          val name = c.getString(0) ?: continue
          val num = c.getString(1) ?: continue
          candidates.add(ContactMatch(name, num))
        }
      }
    return candidates.minByOrNull { score(Translit.norm(it.name), q) }?.takeIf {
      score(Translit.norm(it.name), q) < 50
    }
  }

  private fun score(name: String, q: String): Int {
    if (name == q) return 0
    if (name.startsWith(q)) return 1
    val tokens = name.split(' ')
    if (tokens.any { it == q }) return 2
    if (tokens.any { it.startsWith(q) }) return 3
    if (tokens.any { it.length >= 3 && q.startsWith(it) }) return 5
    if (name.contains(q)) return 4
    // Spoken forms often carry a case suffix ("hasanga", "mame"): compare on a shared stem.
    val stem = q.take((q.length - 2).coerceAtLeast(3))
    if (tokens.any { it.startsWith(stem) }) return 10
    return 100
  }

  /** Digits for wa.me links; local Uzbek 9-digit numbers get the 998 country code. */
  fun intlDigits(number: String): String {
    var d = number.filter { it.isDigit() }
    if (d.length == 9) d = "998$d"
    if (d.startsWith("8") && d.length == 11) d = "7" + d.drop(1)
    return d
  }
}

object Perms {
  fun has(context: Context, perm: String): Boolean =
    ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

  private val pending = ConcurrentHashMap<Int, CompletableDeferred<Boolean>>()
  private val ids = AtomicInteger(1)

  /** Asks for any missing runtime permissions (shows the system dialog); true when all granted. */
  suspend fun ensure(context: Context, vararg perms: String): Boolean {
    val missing = perms.filterNot { has(context, it) }
    if (missing.isEmpty()) return true
    val id = ids.getAndIncrement()
    val d = CompletableDeferred<Boolean>()
    pending[id] = d
    context.startActivity(
      Intent(context, PermissionRequestActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        .putExtra("id", id)
        .putExtra("perms", missing.toTypedArray())
    )
    val result = withTimeoutOrNull(90_000) { d.await() } ?: false
    pending.remove(id)
    return result
  }

  internal fun complete(id: Int, granted: Boolean) {
    pending.remove(id)?.complete(granted)
  }
}

class PermissionRequestActivity : ComponentActivity() {
  private var id = 0
  private var done = false

  private val launcher =
    registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
      done = true
      Perms.complete(id, res.values.all { it })
      finish()
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    id = intent.getIntExtra("id", 0)
    val perms = intent.getStringArrayExtra("perms") ?: emptyArray()
    if (savedInstanceState == null) launcher.launch(perms)
  }

  override fun onDestroy() {
    if (!done && isFinishing) Perms.complete(id, false)
    super.onDestroy()
  }
}

/** Shows "Do this? Yes / No" over any app before calls and outgoing messages. */
object Confirm {
  private val pending = ConcurrentHashMap<Int, CompletableDeferred<Boolean>>()
  private val ids = AtomicInteger(1)

  suspend fun ask(context: Context, title: String, details: String): Boolean {
    val id = ids.getAndIncrement()
    val d = CompletableDeferred<Boolean>()
    pending[id] = d
    val ctx: Context = AgentAccessibilityService.instance ?: context
    ctx.startActivity(
      Intent(ctx, ConfirmActionActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        .putExtra("id", id)
        .putExtra("title", title)
        .putExtra("details", details)
    )
    val result = withTimeoutOrNull(60_000) { d.await() } ?: false
    pending.remove(id)
    return result
  }

  internal fun complete(id: Int, ok: Boolean) {
    pending.remove(id)?.complete(ok)
  }
}

class ConfirmActionActivity : Activity() {
  private var id = 0
  private var answered = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    id = intent.getIntExtra("id", 0)
    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
      .setTitle(intent.getStringExtra("title") ?: "Cloud Agent")
      .setMessage(intent.getStringExtra("details") ?: "")
      .setPositiveButton("Ҳа, бажар") { _, _ -> answer(true) }
      .setNegativeButton("Йўқ") { _, _ -> answer(false) }
      .setOnCancelListener { answer(false) }
      .setOnDismissListener { if (!answered) answer(false) }
      .show()
  }

  private fun answer(ok: Boolean) {
    if (answered) return
    answered = true
    Confirm.complete(id, ok)
    finish()
  }

  override fun onDestroy() {
    if (!answered) Confirm.complete(id, false)
    super.onDestroy()
  }
}

object Net {
  /** True when the phone has a validated internet connection. */
  fun online(context: Context): Boolean {
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
  }
}
