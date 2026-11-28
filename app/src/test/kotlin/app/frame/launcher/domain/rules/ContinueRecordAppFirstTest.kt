package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** Design §8.3: on a continue frame the app holding the progress comes first and is the one launched. */
class ContinueRecordAppFirstTest {

  private val nuvioLink = "intent:#Intent;component=com.nuvio.app/com.nuvio.tv.MainActivity;i.episode=5;i.season=3;end"

  private fun app(id: String, aggregator: Boolean = false, priority: Int = 1) = AppEntry(
    id = id,
    name = id,
    role = if (aggregator) LiveDataRules.ROLE_AGGREGATOR else LiveDataRules.ROLE_CHANNEL,
    packageName = "pkg.$id",
    logoPath = null,
    aggregator = aggregator,
    installed = true,
    displayPriority = priority,
  )

  private fun item(reason: String) = MediaItem(
    id = "tv_84773",
    title = "The Rings of Power",
    kind = LiveDataRules.KIND_SERIES,
    year = "2022",
    genre = "Drama",
    dur = "3 seasons",
    backdropPath = "/b.jpg",
    line = "",
    logoPath = null,
    link = nuvioLink,
    progress = 0.4f,
    primaryAppId = "nuvio",
    alsoAppIds = listOf("nuvio", "prime"),
    homeReason = reason,
  )

  private val nuvio = app("nuvio", aggregator = true, priority = 2)
  private val prime = app("prime")
  private val apps = listOf(prime, nuvio)

  @Test
  fun continueFrameShowsRecordAggregatorFirstAndLaunchesIt() {
    val item = item(LiveDataRules.REASON_WATCH_NEXT)
    val primary = CinemaSlateRules.resolvePrimaryApp(item, apps)
    val row = CinemaSlateRules.resolveVisibleProviders(item, primary, apps)
    assertEquals("nuvio", primary?.id)
    assertEquals(listOf("nuvio", "prime"), row.map { it.id })
    assertEquals(primary?.id, row.first().id)
    assert(item.link.contains("com.nuvio.app"))
  }

  @Test
  fun otherFramesStillHideAnAggregatorThatIsNotSole() {
    val item = item(LiveDataRules.REASON_NEW)
    val primary = CinemaSlateRules.resolvePrimaryApp(item, apps)
    val row = CinemaSlateRules.resolveVisibleProviders(item, primary, apps)
    assertEquals(listOf("prime"), row.map { it.id })
  }
}
