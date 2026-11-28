package app.frame.launcher.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Text
import app.frame.launcher.R
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface NoticeData {
  val id: Long
  val message: String

  data class Info(
    override val id: Long,
    override val message: String,
  ) : NoticeData

  data class Undo(
    override val id: Long,
    override val message: String,
    val onUndo: () -> Unit,
  ) : NoticeData
}

/**
 * §8.15 Notice:
 * - Bottom center, 150 px from the bottom; black 85% plate, no border.
 * - Plex Mono 15 px .16 em.
 * - In: fade 300 ms + rise 10 px over 400 ms; out: fade 300 ms.
 * - Info notice: 2.4 s; Undo notice: 5 s with a 2 px emptying line and `[OK] undo`.
 */
@Composable
fun BoxScope.NoticeHost(
  notice: NoticeData?,
  onDismiss: (Long) -> Unit,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val density = LocalDensity.current
  val unitPx = with(density) { pxToDp(1f).toPx() }.coerceAtLeast(0.5f)

  var rendered by remember { mutableStateOf(notice) }
  if (notice != null) {
    rendered = notice
  }
  var mounted by remember { mutableStateOf(notice != null) }
  val alphaAnim = remember { Animatable(if (notice != null) 1f else 0f) }
  val riseAnim = remember { Animatable(if (notice != null) 0f else 10f) }
  val undoLineAnim = remember { Animatable(1f) }

  LaunchedEffect(notice?.id, reducedMotion) {
    if (notice != null) {
      mounted = true
      undoLineAnim.snapTo(1f)
      if (reducedMotion) {
        alphaAnim.snapTo(1f)
        riseAnim.snapTo(0f)
      } else {
        alphaAnim.snapTo(0f)
        riseAnim.snapTo(10f)
        coroutineScope {
          launch {
            alphaAnim.animateTo(1f, tween(FrameMotion.NOTICE_FADE_MS, easing = FrameMotion.Ease))
          }
          launch {
            riseAnim.animateTo(0f, tween(FrameMotion.NOTICE_RISE_MS, easing = FrameMotion.Ease))
          }
        }
      }
      if (notice is NoticeData.Undo) {
        if (reducedMotion) {
          delay(FrameMotion.NOTICE_UNDO_MS)
          undoLineAnim.snapTo(0f)
        } else {
          undoLineAnim.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = FrameMotion.NOTICE_UNDO_MS.toInt(), easing = LinearEasing),
          )
        }
      } else {
        delay(FrameMotion.NOTICE_INFO_MS)
      }
      onDismiss(notice.id)
    } else if (mounted) {
      if (reducedMotion) {
        alphaAnim.snapTo(0f)
      } else {
        alphaAnim.animateTo(0f, tween(FrameMotion.NOTICE_FADE_MS, easing = FrameMotion.Ease))
      }
      mounted = false
      rendered = null
    }
  }

  val active = rendered
  if (!mounted || active == null) return

  Box(
    modifier = modifier
      .align(Alignment.BottomCenter)
      .padding(bottom = pxToDp(150f))
      .width(IntrinsicSize.Max)
      .graphicsLayer {
        alpha = alphaAnim.value
        translationY = riseAnim.value * unitPx
        compositingStrategy = CompositingStrategy.ModulateAlpha
      }
      .background(FrameColors.NoticePlate),
  ) {
    Row(
      modifier = Modifier.padding(
        start = pxToDp(28f),
        end = pxToDp(28f),
        top = pxToDp(17f),
        bottom = pxToDp(19f),
      ),
      horizontalArrangement = Arrangement.spacedBy(pxToDp(16f)),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = uppercaseUiText(active.message),
        style = FrameTypography.notice,
        color = FrameColors.Ink75,
        maxLines = 1,
        softWrap = false,
      )
      if (active is NoticeData.Undo) {
        Text(
          text = "·",
          style = FrameTypography.notice,
          color = FrameColors.Ink30,
          maxLines = 1,
          softWrap = false,
        )
        KeyBox(
          label = stringResource(R.string.key_ok),
          textColor = FrameColors.Ink100,
          borderColor = FrameColors.Ink45,
        )
        Text(
          text = uppercaseUiText(stringResource(R.string.notice_undo)),
          style = FrameTypography.notice,
          color = FrameColors.Ink75,
          maxLines = 1,
          softWrap = false,
        )
      }
    }
    if (active is NoticeData.Undo) {
      ProgressLine(
        progress = undoLineAnim.value,
        showTrack = false,
        modifier = Modifier
          .align(Alignment.BottomStart)
          .fillMaxWidth(),
      )
    }
  }
}
