package app.frame.launcher.domain.rules

import java.util.Locale

internal enum class SearchKeyKind {
  CHAR,
  SPACE,
  DELETE,
  MIC,
}

internal enum class SearchGridDirection {
  LEFT,
  RIGHT,
  UP,
  DOWN,
}

internal data class SearchKeyToken(
  val kind: SearchKeyKind,
  val value: String? = null,
  val label: String = "",
  val row: Int = 0,
  val col: Int = 0,
)

internal sealed interface SearchGridMoveResult {
  data class MoveToKey(val index: Int) : SearchGridMoveResult
  data object MoveToResults : SearchGridMoveResult
  data class Bump(val dxFactor: Float, val dyFactor: Float) : SearchGridMoveResult
}

/**
 * §8.10 Search keyboard grid geometry and 2D navigation rules.
 */
internal object SearchKeyboardRules {
  const val COLS = 7
  const val KEY_WIDTH_PX = 38f
  const val KEY_HEIGHT_PX = 62f
  const val KEY_GAP_X_PX = 10f
  const val KEY_GAP_Y_PX = 4f
  const val GRID_LEFT_PX = 120f
  const val GRID_TOP_PX = 252f
  const val RIGHT_GUTTER_PX = 80f

  fun gridWidthPx(cols: Int = COLS): Float =
    cols * KEY_WIDTH_PX + (cols - 1).coerceAtLeast(0) * KEY_GAP_X_PX

  fun gridHeightPx(rowCount: Int): Float =
    rowCount * KEY_HEIGHT_PX + (rowCount - 1).coerceAtLeast(0) * KEY_GAP_Y_PX

  fun rightAreaLeftPx(cols: Int = COLS): Float =
    GRID_LEFT_PX + gridWidthPx(cols) + RIGHT_GUTTER_PX

  fun buildGridTokens(
    alphabet: String,
    locale: Locale,
    micAvailable: Boolean,
  ): List<SearchKeyToken> {
    val letterRows = alphabet.toList().chunked(COLS).map { chars ->
      chars.map { c ->
        SearchKeyToken(
          kind = SearchKeyKind.CHAR,
          value = c.toString(),
          label = c.toString().uppercase(locale),
        )
      }
    }

    val bottomItems = buildList {
      if (micAvailable) {
        add(SearchKeyToken(kind = SearchKeyKind.MIC))
      }
      add(SearchKeyToken(kind = SearchKeyKind.SPACE, value = " "))
      add(SearchKeyToken(kind = SearchKeyKind.DELETE))
      for (c in "0123456789") {
        add(SearchKeyToken(kind = SearchKeyKind.CHAR, value = c.toString(), label = c.toString()))
      }
    }
    val bottomRows = bottomItems.chunked(COLS)

    val allRows = letterRows + bottomRows
    return buildList {
      allRows.forEachIndexed { r, rowTokens ->
        rowTokens.forEachIndexed { c, tok ->
          add(tok.copy(row = r, col = c))
        }
      }
    }
  }

  fun moveInGrid(
    tokens: List<SearchKeyToken>,
    currentIndex: Int,
    direction: SearchGridDirection,
    hasResults: Boolean,
  ): SearchGridMoveResult {
    val cur = tokens.getOrNull(currentIndex) ?: return SearchGridMoveResult.Bump(0f, 0f)
    val lastRow = tokens.maxOfOrNull { it.row } ?: 0

    return when (direction) {
      SearchGridDirection.LEFT -> {
        if (cur.col > 0) {
          SearchGridMoveResult.MoveToKey(currentIndex - 1)
        } else {
          SearchGridMoveResult.Bump(-1f, 0f)
        }
      }

      SearchGridDirection.RIGHT -> {
        val rowLastCol = tokens.lastOrNull { it.row == cur.row }?.col ?: 0
        if (cur.col < rowLastCol) {
          SearchGridMoveResult.MoveToKey(currentIndex + 1)
        } else if (hasResults) {
          SearchGridMoveResult.MoveToResults
        } else {
          SearchGridMoveResult.Bump(1f, 0f)
        }
      }

      SearchGridDirection.UP -> {
        if (cur.row > 0) {
          val targetRow = cur.row - 1
          val prevRowLastCol = tokens.lastOrNull { it.row == targetRow }?.col ?: 0
          val targetCol = cur.col.coerceAtMost(prevRowLastCol)
          val targetIdx = tokens.indexOfFirst { it.row == targetRow && it.col == targetCol }
          if (targetIdx >= 0) SearchGridMoveResult.MoveToKey(targetIdx) else SearchGridMoveResult.Bump(0f, -0.4f)
        } else {
          SearchGridMoveResult.Bump(0f, -0.4f)
        }
      }

      SearchGridDirection.DOWN -> {
        if (cur.row < lastRow) {
          val targetRow = cur.row + 1
          val nextRowLastCol = tokens.lastOrNull { it.row == targetRow }?.col ?: 0
          val targetCol = cur.col.coerceAtMost(nextRowLastCol)
          val targetIdx = tokens.indexOfFirst { it.row == targetRow && it.col == targetCol }
          if (targetIdx >= 0) SearchGridMoveResult.MoveToKey(targetIdx) else SearchGridMoveResult.Bump(0f, 0.4f)
        } else if (hasResults) {
          SearchGridMoveResult.MoveToResults
        } else {
          SearchGridMoveResult.Bump(0f, 0.4f)
        }
      }
    }
  }
}
