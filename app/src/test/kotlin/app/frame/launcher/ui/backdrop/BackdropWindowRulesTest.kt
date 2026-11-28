package app.frame.launcher.ui.backdrop

import app.frame.launcher.data.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropWindowRulesTest {

  private fun item(id: String, backdrop: String = "/bd_$id.jpg") = MediaItem(
    id = id,
    title = id,
    kind = "movie",
    year = "2026",
    genre = "Drama",
    dur = "120 min",
    backdropPath = backdrop,
    line = "",
    logoPath = null,
    link = "",
  )

  @Test
  fun rowWindow_focusedPlusMinusOneAndRespectsCinemaWrap() {
    val items = (0..4).map { item("i$it") }

    // At start of row (non-wrapping): focused + next
    assertEquals(
      listOf("/bd_i0.jpg", "/bd_i1.jpg"),
      BackdropWindowRules.computeRowWindowPaths(items, focusedIndex = 0, wrap = false),
    )

    // Middle of row: focused, +1, -1
    assertEquals(
      listOf("/bd_i2.jpg", "/bd_i3.jpg", "/bd_i1.jpg"),
      BackdropWindowRules.computeRowWindowPaths(items, focusedIndex = 2, wrap = false),
    )

    // End of row (non-wrapping): focused, -1
    assertEquals(
      listOf("/bd_i4.jpg", "/bd_i3.jpg"),
      BackdropWindowRules.computeRowWindowPaths(items, focusedIndex = 4, wrap = false),
    )

    // Cinema wrapping at start and end: wraps around
    assertEquals(
      listOf("/bd_i0.jpg", "/bd_i1.jpg", "/bd_i4.jpg"),
      BackdropWindowRules.computeRowWindowPaths(items, focusedIndex = 0, wrap = true),
    )
    assertEquals(
      listOf("/bd_i4.jpg", "/bd_i0.jpg", "/bd_i3.jpg"),
      BackdropWindowRules.computeRowWindowPaths(items, focusedIndex = 4, wrap = true),
    )

    // Single-item row
    assertEquals(
      listOf("/bd_i0.jpg"),
      BackdropWindowRules.computeRowWindowPaths(listOf(items[0]), focusedIndex = 0, wrap = true),
    )
  }

  @Test
  fun dockWindow_returnsFocusedAppFirstThreeItems() {
    val itemsById = (1..5).associate { i -> "c$i" to item("c$i") }
    val appItemIds = (1..5).map { "c$it" }

    // Normal dock focus -> first 3
    assertEquals(
      listOf("/bd_c1.jpg", "/bd_c2.jpg", "/bd_c3.jpg"),
      BackdropWindowRules.computeDockWindowPaths(appItemIds, itemsById, previewSubIndex = 0),
    )

    // App with < 3 items
    assertEquals(
      listOf("/bd_c1.jpg", "/bd_c2.jpg"),
      BackdropWindowRules.computeDockWindowPaths(appItemIds.take(2), itemsById, previewSubIndex = 0),
    )

    // Dock opened from channel item >= 3 keeps displayed preview item within 3-slot budget
    assertEquals(
      listOf("/bd_c4.jpg", "/bd_c1.jpg", "/bd_c2.jpg"),
      BackdropWindowRules.computeDockWindowPaths(appItemIds, itemsById, previewSubIndex = 3),
    )
  }

  @Test
  fun dockWindow_includesNeighborsFirstItemWithinThreeSlotBudget() {
    val itemsById = (
      (1..4).map { "c$it" } +
        listOf("l1", "l2", "r1", "r2")
      ).associateWith { item(it) } + mapOf(
      "shared" to item("shared", backdrop = "/bd_c1.jpg"),
    )
    val appItemIds = (1..4).map { "c$it" }

    // Focused app with >= 2 items + both neighbors: keeps focused 1-2, then right neighbor's 1st item (budget = 3)
    val bothNeighbors = BackdropWindowRules.computeDockWindowPaths(
      appItemIds = appItemIds,
      itemsById = itemsById,
      previewSubIndex = 0,
      leftNeighborItemIds = listOf("l1", "l2"),
      rightNeighborItemIds = listOf("r1", "r2"),
    )
    assertEquals(listOf("/bd_c1.jpg", "/bd_c2.jpg", "/bd_r1.jpg"), bothNeighbors)
    assertTrue(bothNeighbors.size <= BackdropWindowRules.MAX_WINDOW_SLOTS)

    // Right neighbor empty (e.g. Spotify) -> focused 1-2 + left neighbor's 1st item
    assertEquals(
      listOf("/bd_c1.jpg", "/bd_c2.jpg", "/bd_l1.jpg"),
      BackdropWindowRules.computeDockWindowPaths(
        appItemIds = appItemIds,
        itemsById = itemsById,
        previewSubIndex = 0,
        leftNeighborItemIds = listOf("l1", "l2"),
        rightNeighborItemIds = emptyList(),
      ),
    )

    // Focused app with 1 item + both neighbors -> focused 1 + both neighbors' 1st items
    assertEquals(
      listOf("/bd_c1.jpg", "/bd_r1.jpg", "/bd_l1.jpg"),
      BackdropWindowRules.computeDockWindowPaths(
        appItemIds = listOf("c1"),
        itemsById = itemsById,
        previewSubIndex = 0,
        leftNeighborItemIds = listOf("l1", "l2"),
        rightNeighborItemIds = listOf("r1", "r2"),
      ),
    )

    // Content-less focused app (e.g. Spotify) -> both neighbors' 1st items
    assertEquals(
      listOf("/bd_r1.jpg", "/bd_l1.jpg"),
      BackdropWindowRules.computeDockWindowPaths(
        appItemIds = emptyList(),
        itemsById = itemsById,
        previewSubIndex = 0,
        leftNeighborItemIds = listOf("l1", "l2"),
        rightNeighborItemIds = listOf("r1", "r2"),
      ),
    )

    // Deduplication: if right neighbor's 1st item shares focused item's backdrop, left neighbor fills slot 3
    assertEquals(
      listOf("/bd_c1.jpg", "/bd_c2.jpg", "/bd_l1.jpg"),
      BackdropWindowRules.computeDockWindowPaths(
        appItemIds = appItemIds,
        itemsById = itemsById,
        previewSubIndex = 0,
        leftNeighborItemIds = listOf("l1"),
        rightNeighborItemIds = listOf("shared"),
      ),
    )

    // previewSubIndex >= 2 with neighbors keeps displayed preview + item 1 + neighbor's 1st item
    assertEquals(
      listOf("/bd_c4.jpg", "/bd_c1.jpg", "/bd_r1.jpg"),
      BackdropWindowRules.computeDockWindowPaths(
        appItemIds = appItemIds,
        itemsById = itemsById,
        previewSubIndex = 3,
        leftNeighborItemIds = listOf("l1"),
        rightNeighborItemIds = listOf("r1"),
      ),
    )
  }

  @Test
  fun boundedWindowSlots_evictsOnLeavingWindowAndEnforcesThreeSlotBudget() {
    val colorSlots = BoundedWindowSlots<String>(maxSlots = BackdropWindowRules.MAX_WINDOW_SLOTS)
    val graySlots = BoundedWindowSlots<String>(maxSlots = BackdropWindowRules.MAX_WINDOW_SLOTS)

    val win1 = listOf("/a.jpg", "/b.jpg", "/c.jpg")
    win1.forEach {
      colorSlots.put(it, "color:$it")
      graySlots.put(it, "gray:$it")
    }
    assertEquals(3, colorSlots.size())
    assertEquals(3, graySlots.size())

    // Move window to [/b.jpg, /c.jpg, /d.jpg]: /a.jpg must be evicted immediately
    val win2 = setOf("/b.jpg", "/c.jpg", "/d.jpg")
    val evictedColor = colorSlots.evictOutside(win2)
    val evictedGray = graySlots.evictOutside(win2)
    assertEquals(listOf("/a.jpg"), evictedColor)
    assertEquals(listOf("/a.jpg"), evictedGray)
    assertEquals(setOf("/b.jpg", "/c.jpg"), colorSlots.keys())

    colorSlots.put("/d.jpg", "color:/d.jpg")
    graySlots.put("/d.jpg", "gray:/d.jpg")
    assertTrue(colorSlots.size() <= 3)
    assertTrue(graySlots.size() <= 3)
    assertEquals(win2, colorSlots.keys())
    assertEquals(win2, graySlots.keys())

    // Shrinking window to single item evicts remaining old items immediately
    colorSlots.evictOutside(setOf("/d.jpg"))
    graySlots.evictOutside(setOf("/d.jpg"))
    assertEquals(setOf("/d.jpg"), colorSlots.keys())
    assertEquals(setOf("/d.jpg"), graySlots.keys())
  }
}
