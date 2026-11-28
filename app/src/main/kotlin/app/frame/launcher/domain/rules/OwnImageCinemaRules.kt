package app.frame.launcher.domain.rules

/** Rect in design pixels (1920x1080 space). */
data class DesignRect(val left: Float, val top: Float, val width: Float, val height: Float) {
  val right: Float get() = left + width
  val bottom: Float get() = top + height
}

/**
 * §10.3 "Entering cinema from a small frame": an own image shown on home as a smaller framed image
 * grows from its home frame rect to the cinema frame rect (and back on exit). Both rects are computed
 * from the same inputs the home layout and the cinema scene use; nothing here is a fixed size.
 */
object OwnImageCinemaRules {
  const val DESIGN_W = 1920f
  const val DESIGN_H = 1080f
  /** §8.13 C: right-side box, outer margin from the right edge, vertical center fraction. */
  const val HOME_BOX_W = 760f
  const val HOME_BOX_H = 620f
  const val HOME_END_MARGIN = 120f
  const val HOME_CENTER_Y_FRACTION = 0.46f
  /** §10.3 the cinema scene scale. */
  const val CINEMA_SCALE = 0.78f

  /** Home frame rect: the image fitted into the §8.13 C box. */
  fun homeRect(naturalW: Float, naturalH: Float): DesignRect {
    val natW = naturalW.coerceAtLeast(1f)
    val natH = naturalH.coerceAtLeast(1f)
    val fit = minOf(HOME_BOX_W / natW, HOME_BOX_H / natH)
    val w = natW * fit
    val h = natH * fit
    val top = (HOME_CENTER_Y_FRACTION * DESIGN_H - h * 0.5f).coerceAtLeast(0f)
    return DesignRect(DESIGN_W - HOME_END_MARGIN - w, top, w, h)
  }

  /** Cinema frame rect: the whole screen scaled by the cinema scale about its center. */
  fun cinemaRect(scale: Float = CINEMA_SCALE): DesignRect {
    val w = DESIGN_W * scale
    val h = DESIGN_H * scale
    return DesignRect((DESIGN_W - w) / 2f, (DESIGN_H - h) / 2f, w, h)
  }

  /** Linear interpolation; [t] is the eased cinema progress (0 = home frame, 1 = cinema frame). */
  fun lerp(from: DesignRect, to: DesignRect, t: Float): DesignRect {
    val p = t.coerceIn(0f, 1f)
    return DesignRect(
      left = from.left + (to.left - from.left) * p,
      top = from.top + (to.top - from.top) * p,
      width = from.width + (to.width - from.width) * p,
      height = from.height + (to.height - from.height) * p,
    )
  }

  fun rectAt(naturalW: Float, naturalH: Float, t: Float): DesignRect =
    lerp(homeRect(naturalW, naturalH), cinemaRect(), t)

  // --- Item 24: the framed own image gets the same cinema develop bath and zoom as full-bleed frames ---

  /** §10.1 in cinema: grey -> color ends together with the content logo: settle 0.45 + delay 1.6 + opacity 1.4. */
  const val CINEMA_DEVELOP_MS = 3450

  /** §10.3 zoom of a frame that arrives inside cinema: 1.00 -> 1.08 over 11.3 s, linear. */
  const val CINEMA_ZOOM_MS = 11_300

  /** §10.3 the frame at the moment cinema is entered: its +0.08 is spread over the time until the frame change. */
  const val CINEMA_ENTRY_ZOOM_MS = 10_000

  const val CINEMA_ZOOM_FROM = 1.00f
  const val CINEMA_ZOOM_DELTA = 0.08f

  fun zoomDurationMs(frameAlreadyShownOnEntry: Boolean): Int =
    if (frameAlreadyShownOnEntry) CINEMA_ENTRY_ZOOM_MS else CINEMA_ZOOM_MS

  /** Linear zoom: [startScale] + 0.08 x [progress] (0..1). */
  fun zoomScale(startScale: Float, progress: Float): Float =
    startScale + CINEMA_ZOOM_DELTA * progress.coerceIn(0f, 1f)

  /**
   * Zoom center as fractions of the framed image: the center of that frame's content-logo region
   * (§9.2), so the calm area under the logo stays in place. Falls back to the image center.
   */
  fun zoomPivot(region: DesignRect?): Pair<Float, Float> {
    if (region == null || region.width <= 0f || region.height <= 0f) return 0.5f to 0.5f
    return (region.left + region.width * 0.5f).coerceIn(0f, 1f) to (region.top + region.height * 0.5f).coerceIn(0f, 1f)
  }

  /** True when [rect] covers the whole screen (must never happen in between). */
  fun isFullScreen(rect: DesignRect): Boolean =
    rect.width >= DESIGN_W - 0.5f && rect.height >= DESIGN_H - 0.5f
}
