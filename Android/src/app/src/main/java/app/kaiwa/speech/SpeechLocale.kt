// SPDX-License-Identifier: MIT

package app.kaiwa.speech

import android.content.Context
import app.kaiwa.chat.ChatPrefs
import java.util.Locale

/**
 * Locale for speech (recognition + read-aloud): the app language picked in Settings, or the device
 * language when "System default" is selected. Uzbek maps to uz-UZ.
 */
fun speechLocale(context: Context): Locale {
  val code = runCatching { ChatPrefs(context).appLanguage }.getOrNull()
  return when (code) {
    null, "" -> Locale.getDefault()
    "uz" -> Locale.forLanguageTag("uz-UZ")
    else -> Locale.forLanguageTag(code)
  }
}
