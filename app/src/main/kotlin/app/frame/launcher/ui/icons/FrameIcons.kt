package app.frame.launcher.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Compose ImageVector definitions matching §13 and the 13 SVG UI icons in `design/assets/icons/`.
 * Colors are applied via `Icon(tint = ...)`.
 */
object FrameIcons {
  private val Black = SolidColor(Color.Black)

  val AppsGrid: ImageVector by lazy {
    ImageVector.Builder(
      name = "AppsGrid",
      defaultWidth = 24.dp,
      defaultHeight = 24.dp,
      viewportWidth = 24f,
      viewportHeight = 24f,
    ).apply {
      fun roundedSquare(x: Float, y: Float, size: Float = 9.5f, r: Float = 2.8f) {
        path(fill = Black) {
          moveTo(x + r, y)
          lineTo(x + size - r, y)
          quadTo(x + size, y, x + size, y + r)
          lineTo(x + size, y + size - r)
          quadTo(x + size, y + size, x + size - r, y + size)
          lineTo(x + r, y + size)
          quadTo(x, y + size, x, y + size - r)
          lineTo(x, y + r)
          quadTo(x, y, x + r, y)
          close()
        }
      }
      roundedSquare(1f, 1f)
      roundedSquare(13.5f, 1f)
      roundedSquare(1f, 13.5f)
      roundedSquare(13.5f, 13.5f)
    }.build()
  }

  val AppsOutline: ImageVector by lazy {
    ImageVector.Builder(
      name = "AppsOutline",
      defaultWidth = 24.dp,
      defaultHeight = 24.dp,
      viewportWidth = 24f,
      viewportHeight = 24f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(3f, 3f); horizontalLineToRelative(7f); verticalLineToRelative(7f); horizontalLineToRelative(-7f); close()
        moveTo(14f, 3f); horizontalLineToRelative(7f); verticalLineToRelative(7f); horizontalLineToRelative(-7f); close()
        moveTo(3f, 14f); horizontalLineToRelative(7f); verticalLineToRelative(7f); horizontalLineToRelative(-7f); close()
        moveTo(14f, 14f); horizontalLineToRelative(7f); verticalLineToRelative(7f); horizontalLineToRelative(-7f); close()
      }
    }.build()
  }

  val ChevronUp: ImageVector by lazy {
    ImageVector.Builder(
      name = "ChevronUp",
      defaultWidth = 16.dp,
      defaultHeight = 10.dp,
      viewportWidth = 16f,
      viewportHeight = 10f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Butt,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(1f, 9f)
        lineToRelative(7f, -7f)
        lineToRelative(7f, 7f)
      }
    }.build()
  }

  val ChevronDown: ImageVector by lazy {
    ImageVector.Builder(
      name = "ChevronDown",
      defaultWidth = 16.dp,
      defaultHeight = 10.dp,
      viewportWidth = 16f,
      viewportHeight = 10f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Butt,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(1f, 1f)
        lineToRelative(7f, 7f)
        lineToRelative(7f, -7f)
      }
    }.build()
  }

  val Play: ImageVector by lazy {
    ImageVector.Builder(
      name = "Play",
      defaultWidth = 18.dp,
      defaultHeight = 18.dp,
      viewportWidth = 18f,
      viewportHeight = 18f,
    ).apply {
      path(fill = Black) {
        moveTo(3f, 1.5f)
        verticalLineToRelative(15f)
        lineToRelative(13f, -7.5f)
        close()
      }
    }.build()
  }

  val Open: ImageVector by lazy {
    ImageVector.Builder(
      name = "Open",
      defaultWidth = 18.dp,
      defaultHeight = 18.dp,
      viewportWidth = 18f,
      viewportHeight = 18f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 2.2f,
        strokeLineCap = StrokeCap.Butt,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(4f, 14f)
        lineTo(14f, 4f)
        moveTo(7f, 4f)
        horizontalLineToRelative(7f)
        verticalLineToRelative(7f)
      }
    }.build()
  }

  val SearchDock: ImageVector by lazy {
    ImageVector.Builder(
      name = "SearchDock",
      defaultWidth = 34.dp,
      defaultHeight = 34.dp,
      viewportWidth = 34f,
      viewportHeight = 34f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 2.2f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        // circle cx=14.5 cy=14.5 r=10
        moveTo(4.5f, 14.5f)
        arcTo(10f, 10f, 0f, isMoreThanHalf = true, isPositiveArc = true, 24.5f, 14.5f)
        arcTo(10f, 10f, 0f, isMoreThanHalf = true, isPositiveArc = true, 4.5f, 14.5f)
        moveTo(22f, 22f)
        lineToRelative(9f, 9f)
      }
    }.build()
  }

  val SearchButton: ImageVector by lazy {
    ImageVector.Builder(
      name = "SearchButton",
      defaultWidth = 18.dp,
      defaultHeight = 18.dp,
      viewportWidth = 18f,
      viewportHeight = 18f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Butt,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        // circle cx=7.5 cy=7.5 r=5.5
        moveTo(2f, 7.5f)
        arcTo(5.5f, 5.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 13f, 7.5f)
        arcTo(5.5f, 5.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 2f, 7.5f)
        moveTo(11.5f, 11.5f)
        lineToRelative(5f, 5f)
      }
    }.build()
  }

  val Settings: ImageVector by lazy {
    ImageVector.Builder(
      name = "Settings",
      defaultWidth = 24.dp,
      defaultHeight = 24.dp,
      viewportWidth = 24f,
      viewportHeight = 24f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(3f, 6f); horizontalLineToRelative(10f)
        moveTo(17f, 6f); horizontalLineToRelative(4f)
        moveTo(3f, 12f); horizontalLineToRelative(4f)
        moveTo(11f, 12f); horizontalLineToRelative(10f)
        moveTo(3f, 18f); horizontalLineToRelative(12f)
        moveTo(19f, 18f); horizontalLineToRelative(2f)
        moveTo(13f, 4f); verticalLineToRelative(4f)
        moveTo(7f, 10f); verticalLineToRelative(4f)
        moveTo(15f, 16f); verticalLineToRelative(4f)
      }
    }.build()
  }

  val Network: ImageVector by lazy {
    ImageVector.Builder(
      name = "Network",
      defaultWidth = 24.dp,
      defaultHeight = 24.dp,
      viewportWidth = 24f,
      viewportHeight = 24f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        // M2.5 9a14 14 0 0 1 19 0
        moveTo(2.5f, 9f)
        arcTo(14f, 14f, 0f, isMoreThanHalf = false, isPositiveArc = true, 21.5f, 9f)
        // M5.5 12.5a9.5 9.5 0 0 1 13 0
        moveTo(5.5f, 12.5f)
        arcTo(9.5f, 9.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 18.5f, 12.5f)
        // M8.5 16a5 5 0 0 1 7 0
        moveTo(8.5f, 16f)
        arcTo(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 15.5f, 16f)
      }
      // Square-capped center dot at (12, 19.5) equivalent to M12 19.5h.01 with strokeWidth=1.8, linecap=square
      path(fill = Black) {
        moveTo(11.1f, 18.6f)
        horizontalLineToRelative(1.8f)
        verticalLineToRelative(1.8f)
        horizontalLineToRelative(-1.8f)
        close()
      }
    }.build()
  }

  val Inputs: ImageVector by lazy {
    ImageVector.Builder(
      name = "Inputs",
      defaultWidth = 24.dp,
      defaultHeight = 24.dp,
      viewportWidth = 24f,
      viewportHeight = 24f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(3f, 5f); horizontalLineToRelative(18f); verticalLineToRelative(12f); horizontalLineToRelative(-18f); close()
        moveTo(8f, 21f); horizontalLineToRelative(8f)
        moveTo(12f, 8f); verticalLineToRelative(6f)
        moveTo(9f, 11f); lineToRelative(3f, 3f); lineToRelative(3f, -3f)
      }
    }.build()
  }

  val Files: ImageVector by lazy {
    ImageVector.Builder(
      name = "Files",
      defaultWidth = 24.dp,
      defaultHeight = 24.dp,
      viewportWidth = 24f,
      viewportHeight = 24f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(3f, 5f)
        horizontalLineToRelative(7f)
        lineToRelative(2f, 2f)
        horizontalLineToRelative(9f)
        verticalLineToRelative(12f)
        horizontalLineToRelative(-18f)
        close()
      }
    }.build()
  }

  val AppsDock: ImageVector by lazy {
    ImageVector.Builder(
      name = "AppsDock",
      defaultWidth = 34.dp,
      defaultHeight = 34.dp,
      viewportWidth = 34f,
      viewportHeight = 34f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 2.2f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(5f, 5f); horizontalLineToRelative(9.5f); verticalLineToRelative(9.5f); horizontalLineToRelative(-9.5f); close()
        moveTo(19.5f, 5f); horizontalLineToRelative(9.5f); verticalLineToRelative(9.5f); horizontalLineToRelative(-9.5f); close()
        moveTo(5f, 19.5f); horizontalLineToRelative(9.5f); verticalLineToRelative(9.5f); horizontalLineToRelative(-9.5f); close()
        moveTo(19.5f, 19.5f); horizontalLineToRelative(9.5f); verticalLineToRelative(9.5f); horizontalLineToRelative(-9.5f); close()
      }
    }.build()
  }

  val AppsButton: ImageVector by lazy {
    ImageVector.Builder(
      name = "AppsButton",
      defaultWidth = 18.dp,
      defaultHeight = 18.dp,
      viewportWidth = 18f,
      viewportHeight = 18f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Butt,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(2f, 2f); horizontalLineToRelative(5.5f); verticalLineToRelative(5.5f); horizontalLineToRelative(-5.5f); close()
        moveTo(10.5f, 2f); horizontalLineToRelative(5.5f); verticalLineToRelative(5.5f); horizontalLineToRelative(-5.5f); close()
        moveTo(2f, 10.5f); horizontalLineToRelative(5.5f); verticalLineToRelative(5.5f); horizontalLineToRelative(-5.5f); close()
        moveTo(10.5f, 10.5f); horizontalLineToRelative(5.5f); verticalLineToRelative(5.5f); horizontalLineToRelative(-5.5f); close()
      }
    }.build()
  }

  val Plus: ImageVector by lazy {
    ImageVector.Builder(
      name = "Plus",
      defaultWidth = 34.dp,
      defaultHeight = 34.dp,
      viewportWidth = 34f,
      viewportHeight = 34f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 2.2f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(17f, 5f); verticalLineToRelative(24f)
        moveTo(5f, 17f); horizontalLineToRelative(24f)
      }
    }.build()
  }

  val Mic: ImageVector by lazy {
    ImageVector.Builder(
      name = "Mic",
      defaultWidth = 24.dp,
      defaultHeight = 24.dp,
      viewportWidth = 24f,
      viewportHeight = 24f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        // Capsule mic head
        moveTo(9f, 5f)
        arcTo(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, 15f, 5f)
        verticalLineToRelative(6f)
        arcTo(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, 9f, 11f)
        close()
        // U-shaped cradle
        moveTo(6f, 11f)
        arcTo(6f, 6f, 0f, isMoreThanHalf = false, isPositiveArc = false, 18f, 11f)
        // Stem and base
        moveTo(12f, 17f); verticalLineToRelative(3.5f)
        moveTo(8.5f, 20.5f); horizontalLineToRelative(7f)
      }
    }.build()
  }

  val Backspace: ImageVector by lazy {
    ImageVector.Builder(
      name = "Backspace",
      defaultWidth = 24.dp,
      defaultHeight = 24.dp,
      viewportWidth = 24f,
      viewportHeight = 24f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(9f, 6f)
        horizontalLineToRelative(11f)
        verticalLineToRelative(12f)
        horizontalLineToRelative(-11f)
        lineTo(3.5f, 12f)
        close()
        moveTo(12.5f, 9.5f); lineTo(16.5f, 14.5f)
        moveTo(16.5f, 9.5f); lineTo(12.5f, 14.5f)
      }
    }.build()
  }

  val Spacebar: ImageVector by lazy {
    ImageVector.Builder(
      name = "Spacebar",
      defaultWidth = 24.dp,
      defaultHeight = 24.dp,
      viewportWidth = 24f,
      viewportHeight = 24f,
    ).apply {
      path(
        stroke = Black,
        strokeLineWidth = 1.8f,
        strokeLineCap = StrokeCap.Square,
        strokeLineJoin = StrokeJoin.Miter,
      ) {
        moveTo(4f, 12f)
        verticalLineToRelative(4.5f)
        horizontalLineToRelative(16f)
        verticalLineToRelative(-4.5f)
      }
    }.build()
  }
}
