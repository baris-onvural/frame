package app.frame.launcher.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.em
import androidx.tv.material3.Text
import app.frame.launcher.R
import app.frame.launcher.FrameAppGraph
import app.frame.launcher.data.TmdbImages
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.CacheBudgetRules
import app.frame.launcher.domain.rules.CreditsLineFitter
import app.frame.launcher.domain.rules.GrayLuminance
import app.frame.launcher.domain.rules.GraySizeRules
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.domain.rules.uppercaseMediaTitle
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.theme.ArchivoW700Wdth118
import app.frame.launcher.ui.theme.ArchivoW800Wdth118
import app.frame.launcher.ui.theme.CapHeightTrimPlatformStyle
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.NaturalLineStyle
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.pxToSp
import app.frame.launcher.ui.theme.rememberReducedMotion
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.isSuccess
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class CastPanelPerson(
  val id: Int,
  val name: String,
  val roleLabel: String,
  val profilePath: String?,
)

internal data class PortraitPair(
  val gray: ImageBitmap,
  val color: ImageBitmap,
)

internal object PortraitCardTokens {
  const val WIDTH_PX = 176f
  const val HEIGHT_PX = 264f
  const val CORNER_OUTSET_PX = 12f
}

private const val PORTRAIT_WIDTH_PX = PortraitCardTokens.WIDTH_PX
private const val PORTRAIT_HEIGHT_PX = PortraitCardTokens.HEIGHT_PX

fun buildCastPanelPeople(
  item: MediaItem,
  directorRole: String,
  creatorRole: String,
  castRole: String,
): List<CastPanelPerson> {
  val isSeries = LiveDataRules.normalizeKind(item.kind) == LiveDataRules.KIND_SERIES
  val crewRole = if (isSeries) creatorRole else directorRole
  val crew = item.directors.map {
    CastPanelPerson(id = it.id, name = it.name, roleLabel = crewRole, profilePath = it.profilePath)
  }
  val cast = item.cast.take(5).map {
    CastPanelPerson(id = it.id, name = it.name, roleLabel = castRole, profilePath = it.profilePath)
  }
  return crew + cast
}

/**
 * §8.14 / §8.15 Cast and crew panel:
 * - Uses [Overlay] Sheet (`97 -> 55%` vertical gradient, 500 ms in / 350 ms out).
 * - Title always uppercase (by title's language).
 * - Director/creator first, then up to 6 cast, portraits `w342`, gray -> color on focus (450 ms).
 * - Focus: `Corners` M (`12 px`, outset `12 px`), `FocusScale.forCard(176f)`.
 * - No photo -> no image or placeholder, only name + role.
 */
@Composable
fun CastCrewOverlay(
  open: Boolean,
  item: MediaItem?,
  people: List<CastPanelPerson>,
  selectedIndex: Int,
  bumpOffsetX: Float,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val uiLanguage = LocalUiLanguage.current
  val reducedMotion = rememberReducedMotion()
  val portraits = remember { mutableStateMapOf<String, PortraitPair>() }
  val httpClient = remember(context) { FrameAppGraph.get(context).httpClient }

  LaunchedEffect(open, people) {
    if (!open) {
      portraits.clear()
      return@LaunchedEffect
    }
    if (people.isEmpty()) return@LaunchedEffect
    people.forEach { person ->
      val path = person.profilePath ?: return@forEach
      if (!portraits.containsKey(path)) {
        val loaded = loadPortraitPair(context.cacheDir, httpClient, path)
        if (loaded != null) {
          portraits[path] = loaded
        }
      }
    }
  }

  val listState = rememberLazyListState()
  LaunchedEffect(open, selectedIndex, people.size) {
    if (open && people.isNotEmpty()) {
      listState.animateScrollToItem(selectedIndex.coerceIn(0, people.lastIndex))
    }
  }

  Overlay(
    open = open && item != null,
    kind = OverlayKind.SHEET,
    modifier = modifier,
  ) {
    val activeItem = item ?: return@Overlay
    Box(modifier = Modifier.fillMaxSize()) {
      // Header (left 120, top 190)
      Column(
        modifier = Modifier
          .align(Alignment.TopStart)
          .padding(start = pxToDp(120f), top = pxToDp(190f), end = pxToDp(120f)),
      ) {
        Text(
          text = uppercaseUiText(stringResource(R.string.cast_panel_eyebrow)),
          style = FrameTypography.monoStatus,
          color = FrameColors.Ink60,
          maxLines = 1,
        )
        Spacer(modifier = Modifier.height(pxToDp(22f)))
        Text(
          text = uppercaseMediaTitle(
            title = activeItem.title,
            titleLanguageTag = activeItem.titleLanguageTag,
            englishTitle = activeItem.englishTitle,
            fallbackUiLanguageTag = uiLanguage,
          ),
          style = CastTypography.title,
          color = FrameColors.Ink100,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.widthIn(max = pxToDp(1400f)),
        )
      }

      // Portraits row (left 120, right 120, bottom 190, gap 44 px)
      LazyRow(
        state = listState,
        modifier = Modifier
          .align(Alignment.BottomStart)
          .fillMaxWidth()
          .padding(bottom = pxToDp(190f)),
        contentPadding = PaddingValues(horizontal = pxToDp(120f), vertical = pxToDp(16f)),
        horizontalArrangement = Arrangement.spacedBy(pxToDp(44f)),
        verticalAlignment = Alignment.Top,
      ) {
        itemsIndexed(people, key = { idx, p -> "${p.id}_${p.roleLabel}_$idx" }) { idx, person ->
          val focused = idx == selectedIndex
          val scaleState by animateFloatAsState(
            targetValue = if (focused) FocusScale.forCard(PORTRAIT_WIDTH_PX) else 1f,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 450, easing = FrameMotion.Ease),
            label = "castScale_$idx",
          )
          val colorAlphaState by animateFloatAsState(
            targetValue = if (focused) 1f else 0f,
            animationSpec = tween(
              durationMillis = if (reducedMotion) 0 else FrameMotion.DEVELOP_FOCUS_MS,
              easing = FrameMotion.Develop,
            ),
            label = "castDevelop_$idx",
          )

          val pair = person.profilePath?.let { portraits[it] }
          val hasPhoto = !person.profilePath.isNullOrBlank()

          Column(
            modifier = Modifier
              .width(pxToDp(PORTRAIT_WIDTH_PX))
              .graphicsLayer {
                translationX = if (focused) bumpOffsetX else 0f
              },
          ) {
            Box(
              modifier = Modifier.size(
                width = pxToDp(PORTRAIT_WIDTH_PX),
                height = pxToDp(PORTRAIT_HEIGHT_PX),
              ),
            ) {
              if (hasPhoto && pair != null) {
                Box(
                  modifier = Modifier
                    .fillMaxSize()
                    .background(FrameColors.Bg)
                    .graphicsLayer {
                      scaleX = scaleState
                      scaleY = scaleState
                    },
                ) {
                  Image(
                    bitmap = pair.gray,
                    contentDescription = person.name,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    filterQuality = FilterQuality.High,
                    colorFilter = FrameColors.GrayInkTint,
                    modifier = Modifier.fillMaxSize(),
                  )
                  Image(
                    bitmap = pair.color,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier
                      .fillMaxSize()
                      .graphicsLayer {
                        alpha = colorAlphaState
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                      },
                  )
                }
              }

              Corners(
                visible = focused,
                size = CornerSize.M,
                outsetHorizontal = pxToDp(12f),
                delayMs = 0,
                modifier = Modifier.matchParentSize(),
              )
            }

            Spacer(modifier = Modifier.height(pxToDp(26f)))
            Text(
              text = CreditsLineFitter.uppercasePersonName(person.name, activeItem.originalLanguage),
              style = CastTypography.personName,
              color = if (focused) FrameColors.Ink100 else FrameColors.Ink.copy(alpha = 0.50f),
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(pxToDp(10f)))
            Text(
              text = uppercaseUiText(person.roleLabel),
              style = FrameTypography.monoLabel,
              color = FrameColors.Ink40,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }

      // Bottom-left screen hint (54 px from bottom, §8.15)
      ScreenHint(
        items = listOf(
          stringResource(R.string.key_arrows_lr) to stringResource(R.string.hint_select),
          stringResource(R.string.key_ok) to stringResource(R.string.hint_other_titles),
          stringResource(R.string.key_back) to stringResource(R.string.hint_close),
        ),
      )
    }
  }
}

internal suspend fun loadPortraitPair(
  cacheDir: File,
  httpClient: HttpClient,
  profilePath: String,
): PortraitPair? = withContext(Dispatchers.IO) {
  val dir = File(cacheDir, CacheBudgetRules.DIR_CAST_PORTRAITS).apply { mkdirs() }
  val safeName = profilePath.trimStart('/').replace(Regex("[^a-zA-Z0-9._-]"), "_")
  val file = File(dir, "$safeName.jpg")

  val bytes = if (file.isFile && file.length() > 0L) {
    val now = System.currentTimeMillis()
    if (CacheBudgetRules.shouldTouchFile(file.lastModified(), now)) {
      runCatching { file.setLastModified(now) }
    }
    runCatching { file.readBytes() }.getOrNull()
  } else {
    val fetched = runCatching {
      val response = httpClient.get(TmdbImages.url(profilePath, "w342"))
      if (response.status.isSuccess()) response.readRawBytes() else null
    }.getOrNull()
    if (fetched != null && fetched.isNotEmpty()) {
      runCatching {
        val tmp = File(dir, "$safeName.jpg.tmp")
        FileOutputStream(tmp).use { it.write(fetched) }
        if (!tmp.renameTo(file)) tmp.delete()
      }
    }
    fetched
  } ?: return@withContext null

  withContext(Dispatchers.Default) {
    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return@withContext null
    val (grayW, grayH) = GraySizeRules.logoOrPortraitGraySize(decoded.width, decoded.height)
    // §10.1 grayscale + 72% brightness + 108% contrast (8-bit ALPHA_8)
    val l8 = GrayLuminance.bitmapToLuminanceBytes(
      src = decoded,
      brightness = 0.72f,
      contrast = 1.08f,
      preserveAlpha = true,
    )
    val grayBitmap = GrayLuminance.l8PixelsToAlpha8Bitmap(grayW, grayH, l8)
    decoded.prepareToDraw()
    PortraitPair(
      gray = grayBitmap.asImageBitmap(),
      color = decoded.asImageBitmap(),
    )
  }
}

private object CastTypography {
  val title: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW800Wdth118,
      fontWeight = FontWeight(800),
      fontSize = pxToSp(52f),
      lineHeight = pxToSp(52f * 1.05f),
      color = FrameColors.Ink100,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val personName: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW700Wdth118,
      fontWeight = FontWeight(700),
      fontSize = pxToSp(17f),
      lineHeight = pxToSp(17f * 1.25f),
      letterSpacing = 0.06.em,
      color = FrameColors.Ink100,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )
}
