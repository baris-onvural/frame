package app.frame.launcher.domain.rules

import android.content.res.Resources
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.frame.launcher.R
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import kotlin.math.ceil

/**
 * §9.3 Button width measurement: measures all possible `[icon + label] + [sublabel]` pairs in the
 * catalog with `TextMeasurer` so the widest pair establishes the uniform `Modifier.widthIn(min = ...)` floor.
 */
object ButtonWidthMeasurer {

  fun kindLabelFor(resources: Resources, rawKind: String): String = when (LiveDataRules.normalizeKind(rawKind)) {
    LiveDataRules.KIND_MOVIE -> resources.getString(R.string.kind_movie)
    LiveDataRules.KIND_SERIES -> resources.getString(R.string.kind_series)
    LiveDataRules.KIND_LIVE -> resources.getString(R.string.kind_live)
    LiveDataRules.KIND_VIDEO -> resources.getString(R.string.kind_video)
    LiveDataRules.KIND_TRAILER -> resources.getString(R.string.kind_trailer)
    else -> rawKind
  }

  fun durationLabelFor(resources: Resources, item: MediaItem): String {
    val kind = LiveDataRules.normalizeKind(item.kind)
    val seasons = item.seasonCount
    val mins = item.durationMinutes
    return when {
      kind == LiveDataRules.KIND_SERIES && seasons != null && seasons > 0 ->
        resources.getQuantityString(R.plurals.season_count, seasons, seasons)
      mins != null && mins > 0 ->
        resources.getString(R.string.duration_minutes, mins)
      else -> item.dur
    }
  }

  fun episodeLabelFor(resources: Resources, item: MediaItem): String {
    val season = item.nextSeason
    val episode = item.nextEpisode
    return if (season != null && episode != null && season > 0 && episode > 0) {
      resources.getString(R.string.episode_code, season, episode)
    } else {
      ""
    }
  }

  fun remainingLabelFor(resources: Resources, item: MediaItem): String {
    val rem = item.remainingMinutes
    return when {
      rem != null && rem > 0 -> resources.getQuantityString(R.plurals.time_left_minutes, rem, rem)
      else -> item.leftText.orEmpty()
    }
  }

  fun actionLabelFor(
    resources: Resources,
    item: MediaItem,
    installedPrimaryApp: Boolean = true,
  ): String = when {
    !installedPrimaryApp -> resources.getString(R.string.action_watch)
    item.openAppOnly -> resources.getString(R.string.action_open_app)
    item.live -> resources.getString(R.string.action_join_live)
    item.progress != null ||
      (LiveDataRules.normalizeReason(item.homeReason) == LiveDataRules.REASON_WATCH_NEXT &&
        item.nextSeason != null && item.nextEpisode != null) ->
      resources.getString(R.string.action_resume)
    LiveDataRules.normalizeKind(item.kind) == LiveDataRules.KIND_TRAILER ->
      resources.getString(R.string.action_watch)
    else -> resources.getString(R.string.action_play)
  }

  fun actionSubFor(resources: Resources, item: MediaItem): String {
    if (item.openAppOnly) return ""
    val ep = episodeLabelFor(resources, item)
    val rem = remainingLabelFor(resources, item)
    return when {
      ep.isNotBlank() && item.progress != null && rem.isNotBlank() -> "$ep · $rem"
      ep.isNotBlank() -> ep
      item.progress != null -> rem
      else -> durationLabelFor(resources, item)
    }
  }

  fun measureMaxWidthDp(
    resources: Resources,
    items: Collection<MediaItem>,
    textMeasurer: TextMeasurer,
    densityScale: Float,
    uiLanguageTag: String,
    appsById: Map<String, AppEntry> = emptyMap(),
    includeStaticBaseline: Boolean = true,
    pairWidthCache: MutableMap<Pair<String, String>, Float>? = null,
  ): Dp {
    val pairs = LinkedHashSet<Pair<String, String>>().apply {
      if (includeStaticBaseline) {
        add(resources.getString(R.string.action_open_app) to "")
        add(resources.getString(R.string.action_install) to "")
        add(resources.getString(R.string.action_open_search) to "")
        add(resources.getString(R.string.action_open_drawer) to "")
        add(resources.getString(R.string.action_watch_trailer) to "YouTube")
        add(resources.getString(R.string.action_watch) to "")
      }
      for (item in items) {
        val installedPrimary = item.primaryAppId == null || (appsById[item.primaryAppId]?.installed ?: true)
        add(actionLabelFor(resources, item, installedPrimary) to actionSubFor(resources, item))
      }
    }

    var maxWidthPx = 0f
    // §4.2 & index.html #A .act: padding-left 30 + icon 15 + icon-gap 14 + padding-right 34 = 93 px (prototype px)
    // Compose px -> dp conversion: 1 dp = 2 px. Measured text width is real Compose px, so divide by densityScale to get dp;
    // summing every metric in Dp keeps sizing consistent across all screen densities.
    val chromeDp = pxToDp(30f + 15f + 14f + 34f).value
    val subGapDp = pxToDp(28f).value

    for (pair in pairs) {
      val cached = pairWidthCache?.get(pair)
      val totalDp = if (cached != null) {
        cached
      } else {
        val (rawLabel, rawSub) = pair
        val labelResult = textMeasurer.measure(
          text = AnnotatedString(uppercaseUiText(rawLabel, uiLanguageTag)),
          style = FrameTypography.actLb,
          constraints = Constraints(),
          maxLines = 1,
        )
        val labelDp = labelResult.size.width / densityScale

        val subDp = if (rawSub.isNotBlank()) {
          val subResult = textMeasurer.measure(
            text = AnnotatedString(uppercaseUiText(rawSub, uiLanguageTag)),
            style = FrameTypography.actSub,
            constraints = Constraints(),
            maxLines = 1,
          )
          subGapDp + (subResult.size.width / densityScale)
        } else {
          0f
        }

        (chromeDp + labelDp + subDp).also { computed ->
          pairWidthCache?.put(pair, computed)
        }
      }
      if (totalDp > maxWidthPx) {
        maxWidthPx = totalDp
      }
    }

    return ceil(maxWidthPx).dp
  }
}
