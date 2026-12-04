// rin-secure agent: sends texts/media through SMS, Telegram, WhatsApp and Instagram.
// Uses the apps' own share screens; with the accessibility service on, RIN also taps the chat and Send.
package app.kaiwa.agent

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telephony.SmsManager
import kotlinx.coroutines.delay

object Messaging {
  private val TELEGRAM = listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.plus", "org.thunderdog.challegram")
  private val WHATSAPP = listOf("com.whatsapp", "com.whatsapp.w4b")
  private const val INSTAGRAM = "com.instagram.android"

  private val SAVED = listOf("Saved Messages", "Избранное", "Saqlangan xabarlar", "Saqlanganlar", "Сақланган хабарлар", "Сохранённые сообщения")
  private val SEND = listOf("Send", "Отправить", "Yuborish", "Юбориш", "Jo'natish", "Жўнатиш")
  private val SEARCH = listOf("Search", "Поиск", "Qidiruv", "Қидирув", "Qidirish")

  private fun installed(context: Context, pkgs: List<String>): String? =
    pkgs.firstOrNull { p ->
      try { context.packageManager.getPackageInfo(p, 0); true } catch (_: Exception) { false }
    }

  private fun starter(context: Context): Context = AgentAccessibilityService.instance ?: context

  private fun shareIntent(pkg: String, text: String, uris: List<Uri>): Intent {
    val i =
      if (uris.size > 1) {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
      } else {
        Intent(Intent.ACTION_SEND).apply { uris.firstOrNull()?.let { putExtra(Intent.EXTRA_STREAM, it) } }
      }
    i.type = if (uris.isEmpty()) "text/plain" else "*/*"
    if (text.isNotBlank()) i.putExtra(Intent.EXTRA_TEXT, text)
    if (uris.isNotEmpty()) {
      val clip = ClipData.newRawUri("media", uris[0])
      uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
      i.clipData = clip
      i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    i.setPackage(pkg)
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    return i
  }

  fun sendSms(context: Context, number: String, text: String): String =
    try {
      val sms = context.getSystemService(SmsManager::class.java)
      val parts = sms.divideMessage(text)
      sms.sendMultipartTextMessage(number, null, parts, null, null)
      "SMS юборилди: $number"
    } catch (e: Exception) {
      "SMS юборилмади: ${e.message}"
    }

  suspend fun sendToTelegramSaved(context: Context, text: String, uris: List<Uri>): String =
    telegram(context, chatLabels = SAVED, text = text, uris = uris, who = "Избранное")

  suspend fun telegramToContact(context: Context, name: String, text: String, uris: List<Uri> = emptyList()): String {
    if (uris.isEmpty() && isUsername(name)) {
      val pkg = installed(context, TELEGRAM) ?: return "Telegram ўрнатилмаган"
      return linkChat(context, pkg, "https://t.me/${name.trim().removePrefix("@")}", text, "Telegram ${name.trim()}")
    }
    return telegram(context, chatLabels = listOf(name), text = text, uris = uris, who = name)
  }

  private suspend fun telegram(context: Context, chatLabels: List<String>, text: String, uris: List<Uri>, who: String): String {
    val pkg = installed(context, TELEGRAM) ?: return "Telegram ўрнатилмаган"
    starter(context).startActivity(shareIntent(pkg, text, uris))
    if (!AgentAccessibilityService.isOn) {
      return "Telegram очилди: «$who»ни танлаб юборинг (автомат юбориш учун Махсус имкониятлардан «Cloud Agent»ни ёқинг)"
    }
    if (!AgentAccessibilityService.waitForApp(pkg.substringBeforeLast('.'), 8000)) return "Telegram очилмади"
    delay(900)
    var picked = AgentAccessibilityService.waitAndClick(chatLabels, 2500)
    if (!picked) {
      // Not in the recent list: open search and type the name.
      AgentAccessibilityService.clickText(SEARCH)
      delay(600)
      AgentAccessibilityService.typeText(if (chatLabels === SAVED) "Saved" else chatLabels.first())
      delay(1500)
      picked = AgentAccessibilityService.waitAndClick(chatLabels, 3000)
    }
    if (!picked) return "Telegram'да «$who» топилмади — ўзингиз танланг"
    delay(1200)
    val sent = pressSend(6000)
    return if (sent) "Telegram: «$who»га юборилди" else "Telegram'да «$who» очилди, «Юбориш»ни босинг"
  }

  /** Label first (exact, any language), then the button next to the input field. */
  private suspend fun pressSend(timeoutMs: Long): Boolean =
    AgentAccessibilityService.waitAndClick(SEND, timeoutMs / 2, exact = true) ||
      AgentAccessibilityService.waitAndClickSendNearInput(timeoutMs / 2) ||
      AgentAccessibilityService.waitAndClick(SEND, 1500)

  private fun isUsername(s: String) = s.trim().let { it.startsWith("@") || (it.isNotEmpty() && !it.contains(' ') && it.any { c -> c == '_' || c == '.' || c.isDigit() }) }

  /** Opens a chat by link (t.me / ig.me), types the text and sends: the most reliable path. */
  private suspend fun linkChat(context: Context, pkg: String, link: String, text: String, label: String): String {
    starter(context).startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    if (!AgentAccessibilityService.isOn) return "$label чат очилди: матнни ёзиб юборинг (автомат учун Махсус имкониятларни ёқинг)"
    if (!AgentAccessibilityService.waitForApp(pkg.substringBeforeLast('.'), 8000)) return "$label очилмади"
    delay(1800)
    if (!AgentAccessibilityService.typeText(text)) {
      delay(1200)
      if (!AgentAccessibilityService.typeText(text)) return "$label чат очилди, лекин матн майдони топилмади"
    }
    delay(500)
    return if (pressSend(5000)) "$label: юборилди" else "$label: матн ёзилди, «Юбориш»ни босинг"
  }

  suspend fun whatsapp(context: Context, contact: ContactMatch, text: String, uris: List<Uri> = emptyList()): String {
    val pkg = installed(context, WHATSAPP) ?: return "WhatsApp ўрнатилмаган"
    val digits = Contacts.intlDigits(contact.number)
    val intent =
      if (uris.isEmpty()) {
        Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=${Uri.encode(text)}"))
          .setPackage(pkg)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      } else {
        shareIntent(pkg, text, uris).putExtra("jid", "$digits@s.whatsapp.net")
      }
    starter(context).startActivity(intent)
    if (!AgentAccessibilityService.isOn) return "WhatsApp очилди: «Юбориш»ни босинг (автомат учун Махсус имкониятларни ёқинг)"
    if (!AgentAccessibilityService.waitForApp(pkg, 8000)) return "WhatsApp очилмади"
    delay(1200)
    val sent =
      AgentAccessibilityService.waitAndClickId(listOf("$pkg:id/send", "$pkg:id/send_btn"), 5000) ||
        pressSend(4000)
    return if (sent) "WhatsApp: ${contact.name}га юборилди" else "WhatsApp'да чат очилди, «Юбориш»ни босинг"
  }

  suspend fun instagram(context: Context, name: String, text: String): String {
    installed(context, listOf(INSTAGRAM)) ?: return "Instagram ўрнатилмаган"
    if (isUsername(name)) return linkChat(context, INSTAGRAM, "https://ig.me/m/${name.trim().removePrefix("@")}", text, "Instagram ${name.trim()}")
    starter(context).startActivity(shareIntent(INSTAGRAM, text, emptyList()))
    if (!AgentAccessibilityService.isOn) return "Instagram очилди: қабул қилувчини танланг (автомат учун Махсус имкониятларни ёқинг)"
    if (!AgentAccessibilityService.waitForApp(INSTAGRAM, 8000)) return "Instagram очилмади"
    delay(1500)
    AgentAccessibilityService.typeText(name)
    delay(2000)
    if (!AgentAccessibilityService.waitAndClick(listOf(name), 4000)) return "Instagram'да «$name» топилмади — ўзингиз танланг"
    delay(800)
    val sent = pressSend(6000)
    return if (sent) "Instagram: $name га юборилди" else "Instagram'да «Юбориш»ни босинг"
  }
}
