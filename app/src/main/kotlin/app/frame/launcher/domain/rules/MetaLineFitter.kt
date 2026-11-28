package app.frame.launcher.domain.rules

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Constraints
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp

data class FittedMetaLine(
  val leading: List<String>,
  val genreText: String?,
  val trailing: String?,
  val needsEllipsisOnSingleGenre: Boolean,
)

/**
 * §9.4 Metadata line fitting: stays on a single line. If it overflows, genres are dropped from the end;
 * the first genre, year, and duration always remain. If even a single genre overflows, only that genre ellipsizes.
 */
object MetaLineFitter {
  fun fit(
    kind: String,
    yearOrChannel: String,
    rawGenre: String,
    dur: String,
    uiLanguageTag: String,
    maxWidthDp: Float = pxToDp(860f).value,
    textMeasurer: TextMeasurer,
    densityScale: Float,
  ): FittedMetaLine {
    val leading = buildList {
      if (kind.isNotBlank()) add(uppercaseUiText(kind, uiLanguageTag))
      if (yearOrChannel.isNotBlank()) add(uppercaseSpecialName(yearOrChannel))
    }
    val trailing = dur.takeIf { it.isNotBlank() && it != kind }?.let { uppercaseUiText(it, uiLanguageTag) }
    val genreParts = rawGenre.split("·")
      .map { it.trim() }
      .filter { it.isNotEmpty() && !it.equals(kind, ignoreCase = true) }
      .toMutableList()

    if (genreParts.isEmpty()) {
      return FittedMetaLine(
        leading = leading,
        genreText = null,
        trailing = trailing,
        needsEllipsisOnSingleGenre = false,
      )
    }

    val gapDp = pxToDp(30f).value

    fun measureTextDp(text: String): Float {
      return textMeasurer.measure(
        text = AnnotatedString(text),
        style = FrameTypography.meta,
        constraints = Constraints(),
        maxLines = 1,
      ).size.width / densityScale
    }

    val fixedItems = leading + listOfNotNull(trailing)
    val fixedWidthDp = fixedItems.sumOf { measureTextDp(it).toDouble() }.toFloat()
    val totalItemCountWithoutGenres = fixedItems.size
    val totalGapsDp = gapDp * totalItemCountWithoutGenres // spacing across leading + genre + trailing

    var currentGenre = uppercaseUiText(genreParts.joinToString(" · "), uiLanguageTag)
    while (genreParts.size > 1) {
      val genreWidthDp = measureTextDp(currentGenre)
      if (fixedWidthDp + totalGapsDp + genreWidthDp <= maxWidthDp + 0.5f) {
        break
      }
      genreParts.removeAt(genreParts.lastIndex)
      currentGenre = uppercaseUiText(genreParts.joinToString(" · "), uiLanguageTag)
    }

    val singleOverflow = fixedWidthDp + totalGapsDp + measureTextDp(currentGenre) > maxWidthDp + 0.5f
    return FittedMetaLine(
      leading = leading,
      genreText = currentGenre,
      trailing = trailing,
      needsEllipsisOnSingleGenre = singleOverflow,
    )
  }
}
