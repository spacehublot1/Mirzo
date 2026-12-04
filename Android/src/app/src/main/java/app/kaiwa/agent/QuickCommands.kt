// rin-secure agent: offline commands (Uzbek Latin/Cyrillic + Russian) handled without any AI model.
package app.kaiwa.agent

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import com.google.gson.JsonObject

object QuickCommands {
  private val SAVED = listOf("izbrann", "saqlangan", "saved", "sohranenn", "saqlanganlar")
  private val SEND_VERBS = listOf("yubor", "jonat", "otprav", "poshli", "skin", "tashla", "send", "joyla")
  private val LOC = listOf("lokats", "lokac", "joylashuv", "geoloka", "geolok", "location", "manzilim", "qayerdaman", "koordinat")
  private val FRONT = listOf("old kamera", "oldingi kamera", "oldi kamera", "selfi", "frontal", "perednyuyu", "perednyaya")

  private val UZ_NUM =
    mapOf("bir" to 1.0, "ikki" to 2.0, "uch" to 3.0, "tort" to 4.0, "besh" to 5.0, "olti" to 6.0, "yetti" to 7.0,
      "sakkiz" to 8.0, "toqqiz" to 9.0, "on" to 10.0, "yigirma" to 20.0, "ottiz" to 30.0, "qirq" to 40.0,
      "ellik" to 50.0, "oltmish" to 60.0, "yarim" to 0.5,
      "odnu" to 1.0, "odna" to 1.0, "odin" to 1.0, "dve" to 2.0, "dva" to 2.0, "tri" to 3.0, "chetyre" to 4.0,
      "pyat" to 5.0, "shest" to 6.0, "sem" to 7.0, "vosem" to 8.0, "devyat" to 9.0, "desyat" to 10.0,
      "pyatnadtsat" to 15.0, "dvadtsat" to 20.0, "tridtsat" to 30.0, "sorok" to 40.0, "pol" to 0.5)

  private class Text(raw: String) {
    val n = Translit.norm(raw)
    val tokens = n.split(' ', ',', '.', '!', '?', ':').filter { it.isNotEmpty() }
    fun has(vararg parts: String) = parts.any { n.contains(it) }
    fun hasAny(parts: List<String>) = parts.any { n.contains(it) }
    fun tok(vararg prefixes: String) = tokens.any { t -> prefixes.any { t.startsWith(it) } }
    fun tokExact(vararg words: String) = tokens.any { it in words }
  }

  private fun args(vararg pairs: Pair<String, Any>) =
    JsonObject().apply {
      for ((k, v) in pairs) when (v) {
        is Boolean -> addProperty(k, v)
        is Number -> addProperty(k, v)
        else -> addProperty(k, v.toString())
      }
    }

  /** Handles [raw] if it is a simple phone command; returns the reply, or null to let the AI handle it. */
  suspend fun tryHandle(context: Context, raw: String): String? {
    val t = Text(raw)
    if (t.tokens.isEmpty()) return null
    val toSaved = t.hasAny(SAVED) || (t.tok("telegram", "telegramga", "tg") && t.tok(*SEND_VERBS.toTypedArray()))
    val withLoc = t.hasAny(LOC)
    val front = t.hasAny(FRONT)
    val exec: suspend (String, JsonObject) -> String = { name, a -> AgentTools.execute(context, name, a) }

    // Always-listening wake word on/off, and custom wake word ("uyg'otish so'zi: Salom").
    if (t.has("uygotish sozi", "uygotuvchi soz", "slovo aktivatsii", "wake word")) {
      val w = raw.substringAfter(':', "").trim()
      if (w.length < 3) return "Уйғотиш сўзини ':' дан кейин ёзинг, масалан: «Уйғотиш сўзи: Жарвис»"
      WakeWordService.setWakeWord(context, w)
      return "Уйғотиш сўзи: «$w»" + if (WakeWordService.running) " (кейинги тинглашдан бошлаб)" else ""
    }
    if (t.tok("jarvis", "djarvis", "dzharvis") || t.has("doim eshit", "doimiy eshit", "doim tingla", "doimiy tingla", "postoyanno slushay", "slushay vsegda")) {
      // Only when the sentence is about listening itself ("Жарвисни ёқ"), not "Жарвис, фонарни ёқ".
      val aboutListening = t.tokens.size <= 3 || t.tok("eshit", "tingla", "slush", "rejim")
      val off = aboutListening && (t.tok("ochir", "uchir", "vykl", "toxtat", "stop") || t.has("eshitma", "tinglama", "ne slushay"))
      if (off) return WakeWordService.stop(context)
      if (aboutListening && (t.tok("yoq", "yon", "vkl", "boshla", "faol") || t.has("doim eshit", "doimiy eshit", "doim tingla", "doimiy tingla", "slushay"))) {
        return WakeWordService.start(context)
      }
    }

    // Video
    if (t.tok("video", "vidos")) {
      if (t.tok("toxtat", "stop", "ostanov", "bas", "tugat")) return exec("stop_video", JsonObject())
      if (t.tokExact("ol", "olib", "olgin", "oling", "yoz", "yozib", "boshla", "zapishi", "snimi", "nachni") || t.tok("zapis", "snim", "videoga")) {
        val minutes = duration(t) ?: 1.0
        return exec(
          "record_video",
          args("minutes" to minutes, "camera" to (if (front) "front" else "back"), "send_to_telegram_saved" to toSaved, "with_location" to withLoc),
        )
      }
    }

    // Photo
    if (t.tok("rasm", "surat", "foto", "sfotograf", "selfi", "snimok") &&
        (t.tokExact("ol", "olib", "olgin", "oling", "tush", "tushir", "tushur", "qil", "sdelay", "snimi") || t.tok("sfotograf", "fotografir"))) {
      val r = exec("take_photo", args("camera" to (if (front || t.has("selfi")) "front" else "back")))
      if (!toSaved || r.startsWith("Расмга олиб")) return r
      return r + "\n" + exec("send_to_telegram_saved", args("attach_last_media" to true, "with_location" to withLoc))
    }

    // Camera on/off (no photo/video words)
    if (t.tok("kamera", "camera")) {
      if (t.tok("ochir", "uchir", "vykl", "zakroy", "yop")) {
        AgentAccessibilityService.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        return "Камера ёпилди"
      }
      if (t.tok("yoq", "och", "vkl", "otkroy", "zapusti", "yon")) {
        (AgentAccessibilityService.instance ?: context).startActivity(
          Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return "Камера очилди"
      }
    }

    // Location
    if (withLoc || t.has("gde ya", "qayerdaman")) {
      if (toSaved) return exec("send_to_telegram_saved", args("with_location" to true, "text" to ""))
      return exec("get_location", JsonObject())
    }

    // Time / date / battery
    if (t.has("soat necha", "soat nech", "vaqt necha", "soat qancha", "hozir soat", "kotoryy chas", "skolko vremeni", "skolko vremya",
        "bugun necha", "nechanchi sana", "qaysi kun", "kakoe chislo", "kakoy den", "bugun qanaqa kun")) return exec("get_time", JsonObject())
    if (t.tok("batareya", "zaryad", "akkumulyator", "battery") && !t.tok("zaryadla")) return exec("get_battery", JsonObject())

    // Flashlight
    if (t.tok("fonar", "chiroq", "fonarik", "flashlight")) {
      val off = t.tok("ochir", "uchir", "vykl", "potushi", "off")
      return exec("set_flashlight", args("on" to !off))
    }

    // Phone call
    if (t.tok("qongiroq", "qongroq", "zvoni", "pozvoni", "naberi", "nabrat", "zvonok") || t.has("telefon qil", "tel qil")) {
      val who = contactWords(t, listOf("qongiroq", "qongroq", "qil", "zvoni", "pozvoni", "naberi", "nabrat", "telefon", "tel", "ber", "iltimos", "pozhaluysta", "rin", "jarvis"))
      if (who.isBlank()) return "Кимга қўнғироқ қилай?"
      return exec("call_contact", args("contact" to who))
    }

    // SMS / messenger messages: need an explicit text (after ':' or before "deb").
    val isSms = t.tokExact("sms", "smsni", "smska", "eses") || t.tok("smsga", "smsni")
    val app =
      when {
        t.tok("whatsapp", "vatsap", "vatsapp", "watsap", "uatsap") -> "whatsapp"
        t.tok("instagram", "insta", "instagramm") -> "instagram"
        t.tok("telegram", "telegramm", "telegramdan") && !t.hasAny(SAVED) -> "telegram"
        else -> null
      }
    val wantsWrite = t.tok("yoz", "napishi", "napisat", "xabar", "soobsh") || t.tok(*SEND_VERBS.toTypedArray())
    if ((isSms || app != null || t.hasAny(SAVED)) && wantsWrite) {
      val body = messageText(raw) ?: return null
      if (t.hasAny(SAVED)) return exec("send_to_telegram_saved", args("text" to body, "with_location" to withLoc))
      val who = contactWordsBefore(raw) ?: return null
      return if (isSms) exec("send_sms", args("contact" to who, "text" to body))
      else exec("send_message", args("app" to app!!, "contact" to who, "text" to body))
    }

    // Open an app or a website
    if (t.tok("och", "ochib", "otkroy", "otkroi", "zapusti", "zapustit") && t.tokens.size <= 5) {
      val words = t.tokens.filterNot { it.startsWith("och") || it.startsWith("otkro") || it.startsWith("zapust") || it in setOf("ber", "iltimos", "rin", "jarvis", "menga") }
      val target = words.joinToString(" ") { it.removeSuffix("ni") }.trim()
      if (target.isEmpty()) return null
      if (target.contains('.') || t.tok("sayt", "sait")) return exec("open_url", args("url" to target.replace("sayt", "").replace("sait", "").trim()))
      return exec("open_app", args("name" to target))
    }
    return null
  }

  private fun duration(t: Text): Double? {
    val m = Regex("(\\d+(?:[.,]\\d+)?)\\s*(minut|daqiqa|min|sekund|soniya|sek|soat|chas)").find(t.n)
    if (m != null) {
      val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
      return toMinutes(v, m.groupValues[2])
    }
    val idx = t.tokens.indexOfFirst { it.startsWith("minut") || it.startsWith("daqiqa") || it.startsWith("sekund") || it.startsWith("soniya") || it.startsWith("soat") || it.startsWith("chas") }
    if (idx <= 0) return null
    var sum = 0.0
    var i = idx - 1
    while (i >= 0 && UZ_NUM.containsKey(t.tokens[i])) { sum += UZ_NUM.getValue(t.tokens[i]); i-- }
    return if (sum > 0) toMinutes(sum, t.tokens[idx]) else null
  }

  private fun toMinutes(v: Double, unit: String) =
    when {
      unit.startsWith("sek") || unit.startsWith("soniya") -> v / 60.0
      unit.startsWith("soat") || unit.startsWith("chas") -> v * 60.0
      else -> v
    }

  /** Name for a call: the remaining words, with the Uzbek dative suffix (-ga/-ka/-qa) removed. */
  private fun contactWords(t: Text, drop: List<String>): String =
    t.tokens.filterNot { tok -> drop.any { d -> if (d.length <= 4) tok == d else tok.startsWith(d) } }
      .joinToString(" ") { stripDative(it) }
      .trim()

  private fun stripDative(w: String): String =
    when {
      w.length > 4 && (w.endsWith("ga") || w.endsWith("ka") || w.endsWith("qa")) -> w.dropLast(2)
      else -> w
    }

  /** Message body: text after ':' or, Uzbek style, the words before "deb". Keeps the original script. */
  private fun messageText(raw: String): String? {
    val colon = raw.indexOf(':')
    if (colon >= 0 && colon < raw.length - 1) return raw.substring(colon + 1).trim().ifEmpty { null }
    val deb = Regex("(?i)\\s(деб|deb)(\\s|$)").find(raw)
    if (deb != null) {
      val before = raw.substring(0, deb.range.first).trim().split(Regex("\\s+"))
      // Drop leading recipient/command words ("Ҳасанга", "смс", "телеграмдан", "ёз").
      val body = before.dropWhile { w -> isCommandWord(w) || isDativeName(w) }
      return body.joinToString(" ").trim().ifEmpty { null }
    }
    // Free form: "Ҳасанга телеграмдан ёз салом қалайсан" → text after the verb;
    // "Ҳасанга телеграмдан салом қалайсан ёз" → text before a trailing verb.
    val words = raw.trim().split(Regex("\\s+"))
    val verbIdx = words.indexOfFirst { isVerb(it) }
    if (verbIdx < 0) return null
    val after = words.drop(verbIdx + 1).dropWhile { isCommandWord(it) || isDativeName(it) }
    if (after.isNotEmpty()) return after.joinToString(" ").trim().ifEmpty { null }
    val beforeVerb = words.take(verbIdx).dropWhile { isCommandWord(it) || isDativeName(it) }
    return beforeVerb.joinToString(" ").trim().ifEmpty { null }
  }

  private fun isVerb(w: String): Boolean {
    val n = Translit.norm(w).trimEnd(',', '.', '!')
    return n in setOf("yoz", "yozib", "yozgin", "yozing", "yubor", "yuborgin", "yuboring", "jonat", "jonatgin", "jonating",
      "napishi", "napisat", "otprav", "otpravi", "poshli", "skin", "tashla")
  }

  private fun isCommandWord(w: String): Boolean {
    val n = Translit.norm(w)
    return listOf("sms", "telegram", "whatsapp", "vatsap", "instagram", "insta", "yoz", "yubor", "jonat", "xabar", "izbrann", "saqlangan").any { n.startsWith(it) }
  }

  private fun isDativeName(w: String): Boolean {
    val n = Translit.norm(w)
    return n.length > 4 && (n.endsWith("ga") || n.endsWith("ka") || n.endsWith("qa")) && !isCommandWord(w)
  }

  /** Recipient: the first Uzbek dative word ("Ҳасанга"), or the word after the Russian verb ("напиши Маме: ..."). */
  private fun contactWordsBefore(raw: String): String? {
    val head = raw.substringBefore(':').trim().split(Regex("\\s+"))
    head.firstOrNull { isDativeName(it) }?.let { return stripDative(Translit.norm(it)) }
    val ruVerb = head.indexOfFirst { Translit.norm(it).let { n -> n.startsWith("napishi") || n.startsWith("otprav") || n.startsWith("poshli") } }
    if (ruVerb >= 0) {
      val rest = head.drop(ruVerb + 1).filterNot { isCommandWord(it) }
      if (rest.isNotEmpty()) return Translit.norm(rest.first())
    }
    return null
  }
}
