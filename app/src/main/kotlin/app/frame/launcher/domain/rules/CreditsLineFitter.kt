package app.frame.launcher.domain.rules

import android.content.res.Resources
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import app.frame.launcher.R
import app.frame.launcher.data.model.MediaCreditPerson
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameTypography

data class FittedCreditsLine(
  val crewLabel: String?,
  val crewNames: String?,
  val castLabel: String?,
  val castNames: String?,
) {
  val isEmpty: Boolean
    get() = crewNames.isNullOrBlank() && castNames.isNullOrBlank()

  fun toPlainString(): String = buildString {
    if (!crewLabel.isNullOrBlank() && !crewNames.isNullOrBlank()) {
      append(crewLabel)
      append(" ")
      append(crewNames)
    }
    if (!castLabel.isNullOrBlank() && !castNames.isNullOrBlank()) {
      if (isNotEmpty()) append(" · ")
      append(castLabel)
      append(" ")
      append(castNames)
    }
  }

  fun toAnnotatedString(): AnnotatedString = buildAnnotatedString {
    if (!crewLabel.isNullOrBlank() && !crewNames.isNullOrBlank()) {
      withStyle(SpanStyle(color = FrameColors.Ink40)) {
        append(crewLabel)
        append(" ")
      }
      withStyle(SpanStyle(color = FrameColors.Ink60)) {
        append(crewNames)
      }
    }
    if (!castLabel.isNullOrBlank() && !castNames.isNullOrBlank()) {
      if (length > 0) {
        withStyle(SpanStyle(color = FrameColors.Ink30)) {
          append(" · ")
        }
      }
      withStyle(SpanStyle(color = FrameColors.Ink40)) {
        append(castLabel)
        append(" ")
      }
      withStyle(SpanStyle(color = FrameColors.Ink60)) {
        append(castNames)
      }
    }
  }
}

/**
 * §8.2 Credits line fitting:
 * - Always single line (max 740 px).
 * - Up to 3 cast members; if it does not fit, cast names drop whole from the end, then the cast section goes.
 * - Labels are uppercased by the Interface language; person names by the content's `original_language`.
 */
object CreditsLineFitter {
  const val MAX_WIDTH_DESIGN_PX = 740f
  const val MAX_CAST_IN_LINE = 3

  fun uppercasePersonName(
    name: String,
    originalLanguage: String?,
  ): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return ""
    val lang = originalLanguage?.trim().orEmpty()
    return if (lang.isNotEmpty()) {
      uppercaseForLanguage(trimmed, lang)
    } else {
      uppercaseSpecialName(trimmed)
    }
  }

  fun fit(
    directors: List<MediaCreditPerson>,
    cast: List<MediaCreditPerson>,
    isSeries: Boolean,
    originalLanguage: String?,
    uiLanguageTag: String,
    resources: Resources,
    textMeasurer: TextMeasurer,
    densityScale: Float,
  ): FittedCreditsLine? {
    val crewCount = directors.size
    val crewLabel = if (crewCount > 0) {
      val pluralRes = if (isSeries) R.plurals.credits_creator_label else R.plurals.credits_director_label
      uppercaseUiText(resources.getQuantityString(pluralRes, crewCount), uiLanguageTag)
    } else {
      null
    }
    val castLabel = uppercaseUiText(resources.getString(R.string.credits_cast_label), uiLanguageTag)
    val maxWidthComposePx = (MAX_WIDTH_DESIGN_PX * 0.5f) * densityScale

    return fitWithMeasurer(
      crewLabel = crewLabel,
      crewNames = directors.map { uppercasePersonName(it.name, originalLanguage) }.filter { it.isNotEmpty() },
      castLabel = castLabel,
      castNames = cast.take(MAX_CAST_IN_LINE).map { uppercasePersonName(it.name, originalLanguage) }.filter { it.isNotEmpty() },
      fits = { candidate ->
        val measured = textMeasurer.measure(
          text = candidate.toAnnotatedString(),
          style = FrameTypography.monoSlate,
          constraints = Constraints(),
          maxLines = 1,
        )
        measured.size.width <= maxWidthComposePx + 0.5f
      },
    )
  }

  fun fitWithMeasurer(
    crewLabel: String?,
    crewNames: List<String>,
    castLabel: String?,
    castNames: List<String>,
    fits: (FittedCreditsLine) -> Boolean,
  ): FittedCreditsLine? {
    val cleanCrew = crewNames.filter { it.isNotBlank() }
    val cleanCast = castNames.take(MAX_CAST_IN_LINE).filter { it.isNotBlank() }
    if (cleanCrew.isEmpty() && cleanCast.isEmpty()) return null

    val crewStr = if (cleanCrew.isNotEmpty() && !crewLabel.isNullOrBlank()) {
      cleanCrew.joinToString(", ")
    } else {
      null
    }

    if (cleanCast.isNotEmpty() && !castLabel.isNullOrBlank()) {
      for (n in cleanCast.size downTo 1) {
        val candidate = FittedCreditsLine(
          crewLabel = if (crewStr != null) crewLabel else null,
          crewNames = crewStr,
          castLabel = castLabel,
          castNames = cleanCast.take(n).joinToString(", "),
        )
        if (fits(candidate)) return candidate
      }
    }

    if (crewStr != null && !crewLabel.isNullOrBlank()) {
      return FittedCreditsLine(
        crewLabel = crewLabel,
        crewNames = crewStr,
        castLabel = null,
        castNames = null,
      )
    }

    // Fallback when a title has cast only and even 1 cast member exceeds width: keep 1 for ellipsis.
    return if (cleanCast.isNotEmpty() && !castLabel.isNullOrBlank()) {
      FittedCreditsLine(
        crewLabel = null,
        crewNames = null,
        castLabel = castLabel,
        castNames = cleanCast.first(),
      )
    } else {
      null
    }
  }
}
