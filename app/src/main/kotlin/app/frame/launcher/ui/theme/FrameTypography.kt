@file:Suppress("DEPRECATION")

package app.frame.launcher.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.frame.launcher.R

/**
 * §3.2 & §14 — Single scale multiplier for TV legibility verification
 * (default 1.0f; 1 dp = 2 px, 1 sp = 2 px).
 */
const val TYPE_SCALE_MULTIPLIER = 1.0f
const val SUB12_SCALE_MULTIPLIER = 1.15f

var runtimeTypeScaleMultiplier by mutableFloatStateOf(TYPE_SCALE_MULTIPLIER)
var runtimeSub12ScaleMultiplier by mutableFloatStateOf(SUB12_SCALE_MULTIPLIER)

fun pxToDp(px: Float): Dp = (px * 0.5f).dp

fun pxToSp(px: Float): TextUnit {
  val sub12Factor = if (px < 24f) runtimeSub12ScaleMultiplier else 1.0f
  return (px * 0.5f * runtimeTypeScaleMultiplier * sub12Factor).sp
}

@OptIn(ExperimentalTextApi::class)
private fun archivoFamily(weight: Int, width: Float): FontFamily = FontFamily(
  Font(
    resId = R.font.archivo_variable,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(
      FontVariation.weight(weight),
      FontVariation.width(width),
    ),
  ),
)

@OptIn(ExperimentalTextApi::class)
val InstrumentSansFamily: FontFamily = FontFamily(
  Font(
    resId = R.font.instrument_sans_variable,
    weight = FontWeight(400),
    variationSettings = FontVariation.Settings(
      FontVariation.weight(400),
      FontVariation.width(100f),
    ),
  ),
  Font(
    resId = R.font.instrument_sans_variable,
    weight = FontWeight(500),
    variationSettings = FontVariation.Settings(
      FontVariation.weight(500),
      FontVariation.width(100f),
    ),
  ),
  Font(
    resId = R.font.instrument_sans_variable,
    weight = FontWeight(600),
    variationSettings = FontVariation.Settings(
      FontVariation.weight(600),
      FontVariation.width(100f),
    ),
  ),
  Font(
    resId = R.font.instrument_sans_variable,
    weight = FontWeight(700),
    variationSettings = FontVariation.Settings(
      FontVariation.weight(700),
      FontVariation.width(100f),
    ),
  ),
)

val IBMPlexMonoFamily: FontFamily = FontFamily(
  Font(resId = R.font.ibm_plex_mono_regular, weight = FontWeight(400)),
  Font(resId = R.font.ibm_plex_mono_medium, weight = FontWeight(500)),
)

val ArchivoW600Wdth100: FontFamily = archivoFamily(weight = 600, width = 100f)
val ArchivoW600Wdth125: FontFamily = archivoFamily(weight = 600, width = 125f)
val ArchivoW700Wdth125: FontFamily = archivoFamily(weight = 700, width = 125f)
val ArchivoW800Wdth118: FontFamily = archivoFamily(weight = 800, width = 118f)
val ArchivoW700Wdth118: FontFamily = archivoFamily(weight = 700, width = 118f)
val ArchivoW400Wdth112: FontFamily = archivoFamily(weight = 400, width = 112f)
val ArchivoW400Wdth100: FontFamily = archivoFamily(weight = 400, width = 100f)

val CapHeightTrimPlatformStyle = PlatformTextStyle(includeFontPadding = false)
val CapHeightTrimLineStyle = LineHeightStyle(
  alignment = LineHeightStyle.Alignment.Center,
  trim = LineHeightStyle.Trim.Both,
)
val NaturalLineStyle = LineHeightStyle(
  alignment = LineHeightStyle.Alignment.Center,
  trim = LineHeightStyle.Trim.None,
)

/**
 * §3.2 & §9.7 Typography styles.
 * `CapHeightTrimLineStyle` (`Trim.Both`) is applied only to §9.7 elements (`fmark`, `shint`, `offlineBadge`,
 * `reelCounter`, `reelHint`, `edge`, `searchScope`, `appsName`, `cinemaHud`); all other styles keep natural line height (`Trim.None`).
 */
object FrameTypography {
  val fmark: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW600Wdth125,
      fontWeight = FontWeight(600),
      fontSize = pxToSp(19f),
      lineHeight = pxToSp(19f),
      letterSpacing = 0.42.em,
      color = FrameColors.Ink75,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = CapHeightTrimLineStyle,
    )

  val clock: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW600Wdth125,
      fontWeight = FontWeight(600),
      fontSize = pxToSp(30f),
      lineHeight = pxToSp(30f),
      letterSpacing = 0.08.em,
      fontFeatureSettings = "tnum",
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val shint: TextStyle
    get() = TextStyle(
      fontFamily = InstrumentSansFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(19f),
      lineHeight = pxToSp(19f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink55,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = CapHeightTrimLineStyle,
    )

  // §8.15 Canonical mono text roles (Status, Slate, Label, Hint) + Notice & KeyBox
  val monoStatus: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(17f),
      lineHeight = pxToSp(17f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink60,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = CapHeightTrimLineStyle,
    )

  val monoSlate: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(14f),
      lineHeight = pxToSp(14f),
      letterSpacing = 0.16.em,
      color = FrameColors.Ink55,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = CapHeightTrimLineStyle,
    )

  val monoLabel: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(12f),
      lineHeight = pxToSp(12f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink40,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val monoHint: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(14f),
      lineHeight = pxToSp(14f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink45,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val notice: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(15f),
      lineHeight = pxToSp(15f),
      letterSpacing = 0.16.em,
      color = FrameColors.Ink75,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val keyBox: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(12f),
      lineHeight = pxToSp(12f),
      letterSpacing = 0.06.em,
      color = FrameColors.Ink100,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val offlineBadge: TextStyle get() = monoSlate

  val emptyHeading: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW600Wdth100,
      fontWeight = FontWeight(600),
      fontSize = pxToSp(34f),
      lineHeight = pxToSp(34f * 1.2f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val emptyBody: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth100,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(22f),
      lineHeight = pxToSp(22f * 1.4f),
      color = FrameColors.Ink60,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val emptyAppName: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW700Wdth125,
      fontWeight = FontWeight(700),
      fontSize = pxToSp(48f),
      lineHeight = pxToSp(48f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val edge: TextStyle get() = monoStatus

  fun logoTxt(pxSize: Float): TextStyle = TextStyle(
    fontFamily = ArchivoW800Wdth118,
    fontWeight = FontWeight(800),
    fontSize = pxToSp(pxSize),
    lineHeight = pxToSp(pxSize * 0.95f),
    color = FrameColors.Ink,
    platformStyle = CapHeightTrimPlatformStyle,
    lineHeightStyle = NaturalLineStyle,
  )

  val meta: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth112,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(19f),
      lineHeight = pxToSp(19f * 1.2f),
      letterSpacing = 0.12.em,
      color = FrameColors.Ink72,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val line: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth100,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(25f),
      lineHeight = pxToSp(36.5f),
      color = FrameColors.Ink86,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val actLb: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW700Wdth118,
      fontWeight = FontWeight(700),
      fontSize = pxToSp(19f),
      lineHeight = pxToSp(19f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val actSub: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(15f),
      lineHeight = pxToSp(15f),
      letterSpacing = 0.14.em,
      color = FrameColors.Ink60,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val pvText: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW700Wdth125,
      fontWeight = FontWeight(700),
      fontSize = pxToSp(24f),
      lineHeight = pxToSp(24f),
      letterSpacing = 0.03.em,
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val trl: TextStyle get() = monoSlate

  val trlKey: TextStyle get() = keyBox

  val reelCounter: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(18.6f),
      lineHeight = pxToSp(18.6f),
      letterSpacing = 0.18.em,
      fontFeatureSettings = "tnum",
      color = FrameColors.Ink85,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = CapHeightTrimLineStyle,
    )

  val reelHint: TextStyle get() = shint

  val dockLbl: TextStyle
    get() = TextStyle(
      fontFamily = InstrumentSansFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(14f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink42,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val dockHint: TextStyle get() = monoHint

  val dockItemTx: TextStyle
    get() = TextStyle(
      fontFamily = InstrumentSansFamily,
      fontWeight = FontWeight(500),
      fontSize = pxToSp(31f),
      lineHeight = pxToSp(31f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val menuTitle: TextStyle get() = monoLabel

  val menuRow: TextStyle
    get() = TextStyle(
      fontFamily = InstrumentSansFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(18f),
      letterSpacing = 0.16.em,
      color = FrameColors.Ink45,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val cinemaTxt: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW800Wdth118,
      fontWeight = FontWeight(800),
      fontSize = pxToSp(58f),
      lineHeight = pxToSp(58f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val cinemaHud: TextStyle get() = monoSlate

  val sysTitle: TextStyle
    get() = TextStyle(
      fontFamily = InstrumentSansFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(19f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink55,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val sysHint: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(13f),
      letterSpacing = 0.16.em,
      color = FrameColors.Ink32,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val sysItem: TextStyle
    get() = TextStyle(
      fontFamily = InstrumentSansFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(19f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink55,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val sysClock: TextStyle get() = clock

  val sysDate: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(13f),
      letterSpacing = 0.16.em,
      color = FrameColors.Ink45,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val searchQuery: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW800Wdth118,
      fontWeight = FontWeight(800),
      fontSize = pxToSp(64f),
      lineHeight = pxToSp(64f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val searchPlaceholder: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth100,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(64f),
      lineHeight = pxToSp(64f),
      color = FrameColors.Ink35,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val searchKey: TextStyle
    get() = TextStyle(
      fontFamily = InstrumentSansFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(28f),
      color = FrameColors.Ink45,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val searchSpaceKey: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(13f),
      letterSpacing = 0.16.em,
      color = FrameColors.Ink45,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val searchEmptyTitle: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth100,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(30f),
      color = FrameColors.Ink86,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val searchEmptySub: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth100,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(22f),
      lineHeight = pxToSp(22f * 1.5f),
      color = FrameColors.Ink55,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val searchCardTitle: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW700Wdth118,
      fontWeight = FontWeight(700),
      fontSize = pxToSp(15f),
      letterSpacing = 0.06.em,
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val appsTitle: TextStyle get() = searchQuery

  val appsSub: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth100,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(22f),
      lineHeight = pxToSp(22f * 1.5f),
      color = FrameColors.Ink60,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val appsCounter: TextStyle get() = monoSlate

  val appsName: TextStyle
    get() = TextStyle(
      fontFamily = InstrumentSansFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(19f),
      lineHeight = pxToSp(19f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink75,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = CapHeightTrimLineStyle,
    )

  /** §8.11 App drawer card title when no banner exists (Instrument Sans 500 · 21 px). */
  val drawerCardTitle: TextStyle
    get() = TextStyle(
      fontFamily = InstrumentSansFamily,
      fontWeight = FontWeight(500),
      fontSize = pxToSp(21f),
      lineHeight = pxToSp(21f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = CapHeightTrimLineStyle,
    )

  /** §8.11 Add-app (+) card label at the end of the drawer (Instrument Sans · 15 px · .20 em). */
  val drawerAddTitle: TextStyle
    get() = TextStyle(
      fontFamily = InstrumentSansFamily,
      fontWeight = FontWeight(500),
      fontSize = pxToSp(15f),
      lineHeight = pxToSp(15f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink75,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = CapHeightTrimLineStyle,
    )

  val searchScope: TextStyle get() = shint

  val zoneDebug: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(500),
      fontSize = pxToSp(15f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )
}
