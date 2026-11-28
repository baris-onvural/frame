package app.frame.launcher.domain.rules

import android.content.Context
import android.os.Build
import android.os.Looper
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import android.view.textclassifier.TextLanguage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

// Turkish Latin-extended special characters requiring Turkish uppercasing rules (c-cedilla, g-breve, dotless-i, o-umlaut, s-cedilla, u-umlaut and uppercase counterparts).
private val TURKISH_SPECIAL_CHARS = Regex("[\u00e7\u011f\u0131\u00f6\u015f\u00fc\u00c7\u011e\u0130\u00d6\u015e\u00dc]")
private val TURKISH_LOCALE = Locale.forLanguageTag("tr")
private const val DETECT_CONFIDENCE_THRESHOLD = 0.5f

/**
 * §3.3 & §9.6 Value type pairing displayed text with the BCP-47 language tag it is actually
 * written in, so renderers uppercase with that exact language rather than a device-wide locale.
 */
@Serializable
data class LocalizedText(
  val text: String,
  val languageTag: String,
) {
  fun uppercase(): String = uppercaseForLanguage(text, languageTag)
}

/** Active UI language BCP-47 tag (e.g. `"en"`, `"tr"`), provided at the composition root. */
val LocalUiLanguage = compositionLocalOf { "en" }

private val NON_LATIN_LANGUAGE_CODES = setOf(
  "ko", "ja", "zh", "ar", "fa", "he", "iw", "ru", "uk", "be", "bg", "mk", "sr",
  "el", "hy", "ka", "hi", "bn", "pa", "gu", "ta", "te", "kn", "ml", "si", "th",
  "lo", "my", "km", "am", "ti", "ur", "ps", "sd", "ug", "kk", "ky", "tg", "mn",
  "yi", "dv", "bo", "dz", "ne", "mr", "sa", "or", "as", "chr", "iu", "oj", "cr",
)

/** Resolves a BCP-47 language tag into the Java [Locale] used for casing and formatting. */
fun localeForLanguageTag(languageTag: String?): Locale {
  val clean = languageTag?.trim().orEmpty()
  if (clean.isEmpty()) return Locale.ENGLISH
  val primary = clean.substringBefore('-').substringBefore('_').lowercase(Locale.US)
  return when (primary) {
    "tr" -> TURKISH_LOCALE
    "en" -> Locale.ENGLISH
    else -> Locale.forLanguageTag(clean.replace('_', '-'))
  }
}

/** Uppercases [text] strictly using [languageTag] (§3.3, §9.6). */
fun uppercaseForLanguage(text: String, languageTag: String?): String {
  return text.uppercase(localeForLanguageTag(languageTag))
}

/** Returns true when [text] is non-blank and all letter code points belong to the Latin script. */
fun isLatinScriptTitle(text: String?): Boolean {
  if (text.isNullOrBlank()) return false
  var i = 0
  while (i < text.length) {
    val cp = text.codePointAt(i)
    if (Character.isLetter(cp) && Character.UnicodeScript.of(cp) != Character.UnicodeScript.LATIN) {
      return false
    }
    i += Character.charCount(cp)
  }
  return true
}

/** Returns true when the primary subtag of [languageTag] uses the Latin script. */
fun isLatinScriptLanguage(languageTag: String?): Boolean {
  val lang = languageTag
    ?.substringBefore('-')
    ?.substringBefore('_')
    ?.trim()
    ?.lowercase(Locale.US)
  if (lang.isNullOrBlank()) return false
  if (lang in NON_LATIN_LANGUAGE_CODES) return false
  val loc = Locale.forLanguageTag(lang)
  val disp = loc.getDisplayLanguage(loc)
  return disp.isBlank() || isLatinScriptTitle(disp)
}

/**
 * §8.2 & §9.6 Original title rule: use the original title with [originalLanguage] if it is Latin-script;
 * otherwise English title (`en`); otherwise fallback title with [fallbackLanguageTag].
 */
fun resolveOriginalTitle(
  originalTitle: String?,
  originalLanguage: String?,
  englishTitle: String?,
  fallbackTitle: String,
  fallbackLanguageTag: String = "en",
): LocalizedText {
  val orig = originalTitle?.trim()
  if (!orig.isNullOrBlank() && isLatinScriptTitle(orig)) {
    val tag = originalLanguage?.trim()?.takeIf { it.isNotBlank() } ?: fallbackLanguageTag
    return LocalizedText(orig, tag)
  }
  val en = englishTitle?.trim()
  if (!en.isNullOrBlank() && isLatinScriptTitle(en)) {
    return LocalizedText(en, "en")
  }
  val fallback = fallbackTitle.trim()
  if (fallback.isNotBlank() && isLatinScriptTitle(fallback)) {
    return LocalizedText(fallback, fallbackLanguageTag)
  }
  return if (!en.isNullOrBlank()) {
    LocalizedText(en, "en")
  } else {
    LocalizedText(fallback, fallbackLanguageTag)
  }
}

/**
 * §8.2 Original title rule returning text only.
 */
fun displayOriginalTitle(
  originalTitle: String?,
  englishTitle: String?,
  fallbackTitle: String,
): String = resolveOriginalTitle(
  originalTitle = originalTitle,
  originalLanguage = null,
  englishTitle = englishTitle,
  fallbackTitle = fallbackTitle,
).text

// Maps cached title text -> detected BCP-47 language tag, or "" when confidence < threshold.
private val detectedTitleLangCache = ConcurrentHashMap<String, String>()
private val inFlightTitles = ConcurrentHashMap.newKeySet<String>()
private val detectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

@Volatile
private var textClassifier: TextClassifier? = null
private var titleLocaleRevision by mutableIntStateOf(0)

/** Initializes the platform text classifier used off-thread for non-TMDB media title language detection. */
fun initTitleLocaleDetector(context: Context) {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || textClassifier != null) return
  val manager = context.applicationContext.getSystemService(TextClassificationManager::class.java)
  textClassifier = manager?.textClassifier
}

private fun detectTitleLangTagSync(title: String): String {
  detectedTitleLangCache[title]?.let { return it }
  val detected = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
    val classifier = textClassifier
    if (classifier != null) {
      runCatching {
        val result = classifier.detectLanguage(TextLanguage.Request.Builder(title).build())
        if (result.localeHypothesisCount > 0) {
          val topLocale = result.getLocale(0)
          val confidence = result.getConfidenceScore(topLocale)
          if (confidence >= DETECT_CONFIDENCE_THRESHOLD && topLocale.language.isNotBlank()) {
            topLocale.language
          } else {
            ""
          }
        } else {
          ""
        }
      }.getOrDefault("")
    } else {
      ""
    }
  } else {
    ""
  }
  detectedTitleLangCache[title] = detected
  return detected
}

/** Pre-warms cached title language detection off the main thread for non-TMDB media items. */
fun warmMediaTitleLocales(titles: Iterable<String>) {
  val pending = titles
    .map { it.trim() }
    .filter { it.isNotEmpty() && !detectedTitleLangCache.containsKey(it) && inFlightTitles.add(it) }
  if (pending.isEmpty()) return
  detectorScope.launch {
    var updated = false
    for (key in pending) {
      try {
        detectTitleLangTagSync(key)
        updated = true
      } finally {
        inFlightTitles.remove(key)
      }
    }
    if (updated) {
      titleLocaleRevision++
    }
  }
}

/**
 * §9.6 Uppercase locale rule: proper names (apps, channels, brands) containing Turkish-specific letters
 * use Turkish casing rules; otherwise English rules.
 */
fun localeForSpecialName(text: String): Locale {
  return if (TURKISH_SPECIAL_CHARS.containsMatchIn(text)) {
    TURKISH_LOCALE
  } else {
    Locale.ENGLISH
  }
}

fun uppercaseSpecialName(text: String): String {
  return text.uppercase(localeForSpecialName(text))
}

/**
 * Formats an interface string containing an embedded proper name (such as an app name) so the
 * interface parts follow [uiLanguageTag] while the embedded proper name follows the proper-name
 * rule (`uppercaseSpecialName`).
 */
fun formatUppercaseWithProperName(
  templateWithSentinel: String,
  sentinel: String,
  properName: String,
  uiLanguageTag: String,
): String {
  val parts = templateWithSentinel.split(sentinel, limit = 2)
  val upperName = uppercaseSpecialName(properName)
  return if (parts.size == 2) {
    "${uppercaseUiText(parts[0], uiLanguageTag)}$upperName${uppercaseUiText(parts[1], uiLanguageTag)}"
  } else {
    uppercaseUiText(templateWithSentinel, uiLanguageTag)
  }
}

/**
 * §9.6 Definitive rule for movie, series, and non-TMDB titles:
 * - When [titleLanguageTag] is known (produced at TMDB resolution time), use that exact language.
 * - Else when [englishTitle] matches [title], use `en`.
 * - Else (non-TMDB titles such as YouTube/Twitch/app-channel items), detect with `TextClassifier`
 *   (confidence >= 0.5), falling back to [fallbackUiLanguageTag].
 */
fun localeForMediaTitle(
  title: String,
  titleLanguageTag: String? = null,
  englishTitle: String? = null,
  fallbackUiLanguageTag: String = "en",
): Locale {
  val explicitTag = titleLanguageTag?.trim()
  if (!explicitTag.isNullOrEmpty()) {
    return localeForLanguageTag(explicitTag)
  }
  if (!englishTitle.isNullOrBlank() && title.trim().equals(englishTitle.trim(), ignoreCase = true)) {
    return Locale.ENGLISH
  }
  val key = title.trim()
  if (key.isEmpty()) return localeForLanguageTag(fallbackUiLanguageTag)
  @Suppress("UNUSED_VARIABLE")
  val revisionSnapshot = titleLocaleRevision
  detectedTitleLangCache[key]?.let { cached ->
    return localeForLanguageTag(cached.ifEmpty { fallbackUiLanguageTag })
  }
  val isMainThread = runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)
  if (!isMainThread) {
    val detected = detectTitleLangTagSync(key)
    return localeForLanguageTag(detected.ifEmpty { fallbackUiLanguageTag })
  }
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && textClassifier != null && inFlightTitles.add(key)) {
    detectorScope.launch {
      try {
        detectTitleLangTagSync(key)
      } finally {
        inFlightTitles.remove(key)
        titleLocaleRevision++
      }
    }
  }
  return localeForLanguageTag(fallbackUiLanguageTag)
}

fun uppercaseMediaTitle(
  title: String,
  titleLanguageTag: String? = null,
  englishTitle: String? = null,
  fallbackUiLanguageTag: String = "en",
): String {
  return title.uppercase(
    localeForMediaTitle(
      title = title,
      titleLanguageTag = titleLanguageTag,
      englishTitle = englishTitle,
      fallbackUiLanguageTag = fallbackUiLanguageTag,
    ),
  )
}

/** Uppercases interface text using [uiLanguageTag] (§3.3, §9.6; never `Locale.getDefault()`). */
fun uppercaseUiText(text: String, uiLanguageTag: String): String {
  return text.uppercase(localeForLanguageTag(uiLanguageTag))
}

@Composable
fun uppercaseUiText(text: String): String {
  return uppercaseUiText(text, LocalUiLanguage.current)
}
