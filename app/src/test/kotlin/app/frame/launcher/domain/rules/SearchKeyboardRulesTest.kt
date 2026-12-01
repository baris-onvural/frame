package app.frame.launcher.domain.rules

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchKeyboardRulesTest {

  private val trAlphabet = "abcçdefgğhıijklmnoöprsştuüvyz"
  private val trLocale = Locale.forLanguageTag("tr")

  @Test
  fun `turkish grid wraps 29 letters into 5 rows and places mic first in bottom section`() {
    val tokens = SearchKeyboardRules.buildGridTokens(trAlphabet, trLocale, micAvailable = true)
    val rows = tokens.groupBy { it.row }
    assertEquals(7, rows.size)
    // 5 letter rows: 7, 7, 7, 7, 1
    assertEquals(7, rows[0]?.size)
    assertEquals(7, rows[1]?.size)
    assertEquals(7, rows[2]?.size)
    assertEquals(7, rows[3]?.size)
    assertEquals(1, rows[4]?.size)
    assertEquals("Z", rows[4]?.first()?.label)

    // Bottom section: [MIC, SPACE, DELETE, 0, 1, 2, 3] and [4, 5, 6, 7, 8, 9]
    val bottomRow0 = rows[5]!!
    assertEquals(SearchKeyKind.MIC, bottomRow0[0].kind)
    assertEquals(SearchKeyKind.SPACE, bottomRow0[1].kind)
    assertEquals(SearchKeyKind.DELETE, bottomRow0[2].kind)
    assertEquals("0", bottomRow0[3].label)
    assertEquals("3", bottomRow0[6].label)

    val bottomRow1 = rows[6]!!
    assertEquals(6, bottomRow1.size)
    assertEquals("4", bottomRow1[0].label)
    assertEquals("9", bottomRow1[5].label)
  }

  @Test
  fun `hides mic key when speech recognizer is unavailable`() {
    val tokens = SearchKeyboardRules.buildGridTokens(trAlphabet, trLocale, micAvailable = false)
    assertFalse(tokens.any { it.kind == SearchKeyKind.MIC })
    val rows = tokens.groupBy { it.row }
    assertEquals(7, rows.size)
    val bottomRow0 = rows[5]!!
    assertEquals(SearchKeyKind.SPACE, bottomRow0[0].kind)
    assertEquals(SearchKeyKind.DELETE, bottomRow0[1].kind)
    assertEquals("4", bottomRow0[6].label)
    val bottomRow1 = rows[6]!!
    assertEquals(5, bottomRow1.size)
    assertEquals("5", bottomRow1[0].label)
    assertEquals("9", bottomRow1[4].label)
  }

  @Test
  fun `grid navigation moves 2d and leaves to results on right edge or bottom`() {
    val tokens = SearchKeyboardRules.buildGridTokens(trAlphabet, trLocale, micAvailable = true)

    // Left at col 0 bumps
    assertEquals(
      SearchGridMoveResult.Bump(-1f, 0f),
      SearchKeyboardRules.moveInGrid(tokens, 0, SearchGridDirection.LEFT, hasResults = true),
    )

    // Up at row 0 bumps
    assertEquals(
      SearchGridMoveResult.Bump(0f, -0.4f),
      SearchKeyboardRules.moveInGrid(tokens, 3, SearchGridDirection.UP, hasResults = true),
    )

    // Right at col 6 (row 0 last col) goes to results when results exist
    assertEquals(
      SearchGridMoveResult.MoveToResults,
      SearchKeyboardRules.moveInGrid(tokens, 6, SearchGridDirection.RIGHT, hasResults = true),
    )
    // Right at col 6 bumps when no results
    assertEquals(
      SearchGridMoveResult.Bump(1f, 0f),
      SearchKeyboardRules.moveInGrid(tokens, 6, SearchGridDirection.RIGHT, hasResults = false),
    )

    // Down from row 3 col 5 clamps to row 4 col 0 ('Z' at index 28)
    val row3Col5 = tokens.indexOfFirst { it.row == 3 && it.col == 5 }
    val row4Col0 = tokens.indexOfFirst { it.row == 4 && it.col == 0 }
    assertEquals(
      SearchGridMoveResult.MoveToKey(row4Col0),
      SearchKeyboardRules.moveInGrid(tokens, row3Col5, SearchGridDirection.DOWN, hasResults = true),
    )

    // Down from bottom row goes to results when results exist
    val lastIdx = tokens.lastIndex
    assertEquals(
      SearchGridMoveResult.MoveToResults,
      SearchKeyboardRules.moveInGrid(tokens, lastIdx, SearchGridDirection.DOWN, hasResults = true),
    )
  }

  @Test
  fun `button hold hint is suppressed when search is open`() {
    assertFalse(SearchRules.shouldShowButtonHoldHint(searchOpen = true))
    assertTrue(SearchRules.shouldShowButtonHoldHint(searchOpen = false))
  }
}
