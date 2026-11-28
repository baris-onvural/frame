package app.frame.launcher.ui.onboarding

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.domain.rules.LocalizedText
import app.frame.launcher.domain.rules.isLatinScriptTitle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.Locale

/**
 * §8.12.3 Live preview data for the Languages step:
 * Aki Kaurismäki's *Kuolleet lehdet* (TMDB movie 986280, verified).
 * Lacks a Finnish clearlogo, so Original displays the title as text (§9.5),
 * Global displays the English clearlogo, and Turkish displays the Turkish title as text.
 */
object SetupPreviewData {
  const val TMDB_MOVIE_ID = 986280
  const val BACKDROP_PATH = "/cru4rjGcdHGhnPyjNXvW82jOrif.jpg"
  const val YEAR = "2023"
  const val ORIGINAL_LANGUAGE = "fi"
  const val GLOBAL_LOGO_PATH = "/yDXYbxGOKZ2WnSwCy0y5Ustasmu.png"

  val SETUP_BACKGROUND_PATHS = listOf(
    "/cru4rjGcdHGhnPyjNXvW82jOrif.jpg",
    "/TU9NIjwzjoKPwQHoHshkFcQUCG.jpg",
    "/eZ239CUp1d6OryZEBPnO2n87gMG.jpg",
    "/gNdLJU9TxrpGx4dkZidjys3fyy0.jpg",
  )

  private val verifiedTitles = mapOf(
    LanguagePreferencesRules.LANG_ORIGINAL to LocalizedText("Kuolleet lehdet", "fi"),
    LanguagePreferencesRules.LANG_GLOBAL to LocalizedText("Fallen Leaves", "en"),
    "en" to LocalizedText("Fallen Leaves", "en"),
    "tr" to LocalizedText("Sararmış Yapraklar", "tr"),
  )

  private val verifiedOverviews = mapOf(
    LanguagePreferencesRules.LANG_GLOBAL to LocalizedText(
      "In modern-day Helsinki, two lonely souls in search of love meet by chance in a karaoke bar. However, their path to happiness is beset by obstacles – from lost phone numbers to mistaken addresses, alcoholism, and a charming stray dog.",
      "en",
    ),
    "en" to LocalizedText(
      "In modern-day Helsinki, two lonely souls in search of love meet by chance in a karaoke bar. However, their path to happiness is beset by obstacles – from lost phone numbers to mistaken addresses, alcoholism, and a charming stray dog.",
      "en",
    ),
    "tr" to LocalizedText(
      "Usta yönetmen Aki Kaurismäki'nin Cannes'da herkesin yüreğini ısıtan son filmi, dünyanın halini dert edinen tatlı ve hüzünlü bir romantik komedi. İki yabancı Helsinki'de bir gece tesadüfen karşılaşır.",
      "tr",
    ),
  )

  fun resolvePreviewTitle(
    titleSetting: String,
    liveDetail: TmdbDetailResponse?,
  ): LocalizedText {
    verifiedTitles[titleSetting.lowercase(Locale.US)]?.let { return it }
    val primary = titleSetting.substringBefore('-').lowercase(Locale.US)
    verifiedTitles[primary]?.let { return it }

    val fromLive = liveDetail?.translations?.translations.orEmpty()
      .firstOrNull { it.iso6391.equals(primary, ignoreCase = true) }
      ?.data?.title?.trim()
      ?.takeIf { it.isNotBlank() && isLatinScriptTitle(it) }
    if (fromLive != null) {
      return LocalizedText(fromLive, primary)
    }
    return verifiedTitles.getValue(LanguagePreferencesRules.LANG_GLOBAL)
  }

  fun resolvePreviewLogoPath(
    logoSetting: String,
    liveDetail: TmdbDetailResponse?,
  ): String? {
    val norm = logoSetting.lowercase(Locale.US)
    if (norm == LanguagePreferencesRules.LANG_GLOBAL || norm == "en") {
      return GLOBAL_LOGO_PATH
    }
    if (norm == LanguagePreferencesRules.LANG_ORIGINAL) {
      return null // Verified: movie 986280 has no Finnish clearlogo
    }
    val primary = logoSetting.substringBefore('-').lowercase(Locale.US)
    return liveDetail?.images?.logos.orEmpty()
      .firstOrNull {
        it.filePath.isNotBlank() &&
          !it.filePath.endsWith(".svg", ignoreCase = true) &&
          it.iso6391.equals(primary, ignoreCase = true)
      }
      ?.filePath
  }

  fun resolvePreviewOverview(
    summarySetting: String,
    liveDetail: TmdbDetailResponse?,
  ): LocalizedText {
    val norm = summarySetting.lowercase(Locale.US)
    verifiedOverviews[norm]?.let { return it }
    val primary = summarySetting.substringBefore('-').lowercase(Locale.US)
    verifiedOverviews[primary]?.let { return it }

    val fromLive = liveDetail?.translations?.translations.orEmpty()
      .firstOrNull { it.iso6391.equals(primary, ignoreCase = true) }
      ?.data?.overview?.trim()
      ?.takeIf { it.isNotBlank() }
    if (fromLive != null) {
      return LocalizedText(fromLive, primary)
    }
    return verifiedOverviews.getValue(LanguagePreferencesRules.LANG_GLOBAL)
  }
}

/**
 * Generates a crisp monochrome QR code [ImageBitmap] in [inkArgb] on a transparent background.
 */
fun generateQrImageBitmap(
  content: String,
  sizePx: Int = 256,
  inkArgb: Int = 0xFFF5F2EC.toInt(),
): ImageBitmap? {
  return runCatching {
    val hints = mapOf(
      EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
      EncodeHintType.MARGIN to 0,
    )
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val w = matrix.width
    val h = matrix.height
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
      val rowOffset = y * w
      for (x in 0 until w) {
        pixels[rowOffset + x] = if (matrix.get(x, y)) inkArgb else 0x00000000
      }
    }
    Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).apply { prepareToDraw() }.asImageBitmap()
  }.getOrNull()
}
