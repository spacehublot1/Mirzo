# Jarvis — ko'p-AI yordamchi (Android)

Jarvis bitta savolni bir vaqtda bir nechta AI'ga ("miya"ga) yuboradi, so'ng
tanlangan **bosh miya** ularning javoblarini tahlil qilib, xatolarini tuzatib,
yagona eng yaxshi javobni beradi. Ovoz bilan so'rash va javobni ovoz bilan
o'qish, o'qitish rejimi (shaxsiy bilim bazasi), internetdan qidirish va bulut
bilan sinxronlash bor.

## Imkoniyatlar

- **Ko'p miya, parallel so'rov.** Miyalar soni cheklanmagan: bir provayderdan
  bir nechta kalit ham qo'shish mumkin. Faqat bitta miya javob bersa, uning
  javobi to'g'ridan-to'g'ri ko'rsatiladi.
- **Qo'llab-quvvatlanadigan provayderlar** (`Providers.kt`):

  | Provayder | Standart model | Kalit qayerdan |
  |---|---|---|
  | ChatGPT (OpenAI) | `gpt-4o` | platform.openai.com |
  | Gemini (Google) | `gemini-3.6-flash` | aistudio.google.com |
  | DeepSeek | `deepseek-chat` | platform.deepseek.com |
  | Claude (Anthropic) | `claude-3-5-sonnet-latest` | console.anthropic.com |
  | Groq | `llama-3.3-70b-versatile` | console.groq.com |
  | Mistral | `mistral-large-latest` | console.mistral.ai |
  | OpenRouter | `openai/gpt-4o-mini` | openrouter.ai |

  Har bir miya uchun modelni o'zingiz yozishingiz mumkin; bo'sh qolsa standart
  model ishlatiladi.
- **Barqarorlik.** 429/503 (limit yoki server band) bo'lsa so'rov biroz kutib
  qayta yuboriladi; Gemini limitga tushsa avtomatik `gemini-3.5-flash-lite`
  modeliga o'tadi.
- **Internetdan o'rganish.** Sozlamalarda yoqilsa, Gemini miyalari Google
  qidiruvi (grounding) orqali yangi ma'lumot topadi.
- **O'qitish rejimi (RAG).** "O'qitish" bo'limida Jarvisga matn va manba
  berasiz; savol berilganda unga tegishli bilimlar topilib, javobga qo'shiladi.
- **O'sib boruvchi xotira.** Har suhbat xotiraga yoziladi. Bosh miya har
  javobdan keyin bitta "SABOQ" (qoida) chiqaradi va u keyingi javoblarni
  yaxshilash uchun saqlanadi.
- **"Jarvis miyasi" ekrani.** Miyalar, suhbatlar, saboqlar va bilimlar soni
  hamda oxirgi o'rganilganlar ko'rinadi.
- **Ovoz.** Mikrofon orqali gapirib so'rash; javobni ovoz bilan o'qish
  (o'chirish/yoqish, tezlik 0.5×–2× sozlanadi; til: o'zbek → rus → tizim tili
  → ingliz tartibida tanlanadi).
- **Bulut sinxronlash** (ixtiyoriy) — pastga qarang.

## O'rnatish

1. GitHub → **Actions** → oxirgi muvaffaqiyatli "Build APK" → **Artifacts**
   bo'limidan `jarvis-app-debug` ni yuklab, APK'ni telefonga o'rnating
   (Android 8.0+ kerak).
2. **Sozlamalar**ga kirib, kamida bitta miya (provayder + API kalit) qo'shing.
3. Bir nechta miya bo'lsa, **bosh miya**ni tanlang (javoblarni kim birlashtirsin).
4. Xohlasangiz: ovozli javob, ovoz tezligi, internet qidiruvi va bulut
   serverini sozlang.

## Bulut sinxronlash

Bilim bazasi va saboqlar o'z serveringizda saqlanishi mumkin — telefon xotirasi
to'lmaydi va ma'lumot bir nechta qurilmada bir xil bo'ladi. Sozlamalarda server
manzili va (ixtiyoriy) token kiritiladi. Har javobdan keyin va "Sinxronlash"
tugmasi bosilganda ilova quyidagilarni bajaradi:

- `POST {server}/push` — mahalliy ma'lumotni yuboradi:
  ```json
  {
    "knowledge": [{"id": "...", "text": "...", "source": "...", "ts": 1733300000}],
    "lessons": ["..."]
  }
  ```
- `GET {server}/pull` — serverdagi ma'lumotni xuddi shu formatda qaytarishi
  kerak; ilova uni mahalliy bazaga qo'shadi.

Token berilgan bo'lsa, u `X-Token` sarlavhasida yuboriladi. `ts` — soniyalarda
(Unix vaqti). Server kodi bu repoda yo'q — yuqoridagi API'ga mos istalgan
serverdan foydalanish mumkin.

## Manba koddan yig'ish

Talablar: JDK 17, Android SDK (compileSdk 34).

```bash
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

`main`/`master` branchiga har push'da GitHub Actions APK'ni avtomatik yig'adi.
Yig'ish xato bilan tugasa, xato logi `ci-logs` branchidagi `ci_error.log`
fayliga yoziladi.

## Loyiha tuzilishi

`app/src/main/java/uz/jarvis/app/`:

| Fayl | Vazifasi |
|---|---|
| `MainActivity.kt` | Asosiy chat ekrani, ovoz bilan kiritish va o'qish |
| `AiClient.kt` | Miyalarga parallel so'rov, sintez, qayta urinish, SABOQ ajratish |
| `Providers.kt` | Provayderlar ro'yxati va so'rov formatlari (OpenAI / Gemini / Claude) |
| `Prefs.kt` | Sozlamalar va miyalar ro'yxati |
| `Memory.kt` | Suhbat xotirasi va saboqlar |
| `Knowledge.kt` | Bilim bazasi va mos bilimni topish (RAG) |
| `Cloud.kt` | Server bilan push/pull sinxronlash |
| `SettingsActivity.kt` | Sozlamalar ekrani |
| `TeachActivity.kt` | O'qitish ekrani |
| `BrainActivity.kt` | "Jarvis miyasi" statistikasi |

## Maxfiylik

API kalitlar faqat telefonning o'zida saqlanadi va faqat tegishli provayderga
yuboriladi. Bulut sinxronlash yoqilgan bo'lsa, serverga faqat bilimlar va
saboqlar yuboriladi (kalitlar yuborilmaydi).
