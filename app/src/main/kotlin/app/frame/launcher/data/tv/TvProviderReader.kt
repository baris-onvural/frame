package app.frame.launcher.data.tv

import android.content.Context
import android.database.Cursor
import android.provider.BaseColumns
import android.util.Log
import androidx.tvprovider.media.tv.TvContractCompat
import app.frame.launcher.BuildConfig
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.domain.rules.LiveDataRules
import kotlin.math.max

data class TvProgramRecord(
  val rowId: Long,
  val packageName: String,
  val appId: String?,
  val title: String,
  val description: String,
  val imageUrl: String?,
  val imageAspectRatio: Float?,
  val intentUri: String,
  val programType: Int,
  val releaseDate: String?,
  val genre: String?,
  val durationMillis: Long,
  val lastPlaybackPositionMillis: Long,
  val lastEngagementTimeUtcMillis: Long,
  val live: Boolean,
  val isWatchNext: Boolean,
  val author: String? = null,
)

data class TvReadResult(
  val watchNext: List<TvProgramRecord> = emptyList(),
  val freshChannelProgramsByAppId: Map<String, List<TvProgramRecord>> = emptyMap(),
  val stalePackages: List<String> = emptyList(),
  val permissionDenied: Boolean = false,
)

/**
 * Reader for Android TV `TvProvider` (`WatchNextPrograms`, `Channels`, and `PreviewPrograms`).
 * Filters out non-content system promo/settings items (except YouTube and Twitch)
 * and applies the §11.5 freshness filter.
 */
class TvProviderReader(
  private val context: Context,
  private val providerMapRepository: ProviderMapRepository,
  private val freshnessTracker: TvFreshnessTracker,
) {
  fun read(
    nowMs: Long = System.currentTimeMillis(),
    dockPackages: Set<String> = emptySet(),
    dockAppIdByPackage: Map<String, String> = emptyMap(),
  ): TvReadResult {
    return try {
      val watchNextResult = readWatchNextPrograms(dockAppIdByPackage)
      val channelsResult = readChannelsById()
      val preview = readPreviewPrograms(channelsResult, dockAppIdByPackage)

      val validByPackage = preview.records
        .filter { isValidContentProgram(it.appId, it.programType, it.title) }
        .groupBy { it.packageName }

      val evaluated = freshnessTracker.evaluate(
        programsByPackage = validByPackage,
        allTableRowIds = preview.allRowIds,
        nowMs = nowMs,
      )
      val stalePackages = mutableListOf<String>()
      val freshByAppId = linkedMapOf<String, MutableList<TvProgramRecord>>()

      evaluated.forEach { (packageName, eval) ->
        if (eval.isStale) {
          stalePackages += packageName
          return@forEach
        }
        val appId = providerMapRepository.byPackage[packageName]?.id
          ?: dockAppIdByPackage[packageName]
          ?: return@forEach
        if (eval.freshPrograms.isNotEmpty()) {
          freshByAppId.getOrPut(appId) { mutableListOf() }.addAll(eval.freshPrograms)
        }
      }

      freshByAppId.values.forEach { list ->
        list.sortByDescending { it.rowId }
      }

      if (BuildConfig.DEBUG) {
        val logPkgs = dockPackages.ifEmpty {
          providerMapRepository.entries.mapTo(linkedSetOf()) { it.packageName }
        }
        logPkgs.forEach { pkg ->
          val chTotal = channelsResult.totalCountByPkg[pkg] ?: 0
          val chBrowsable = channelsResult.browsableCountByPkg[pkg] ?: 0
          val progTotal = preview.totalCountByPkg[pkg] ?: 0
          val progBrowsable = preview.browsableCountByPkg[pkg] ?: 0
          val wnCount = watchNextResult.totalCountByPkg[pkg] ?: 0
          val extra = buildString {
            if (chBrowsable != chTotal || progBrowsable != progTotal) {
              append(" browsableCh=$chBrowsable browsableProg=$progBrowsable")
            }
            if (pkg in stalePackages) {
              append(" stale=true")
            }
          }
          Log.d(
            LiveDataRules.LOG_TAG_LIVE,
            "tvChannel pkg=$pkg channels=$chTotal programs=$progTotal watchNext=$wnCount$extra",
          )
        }
      }

      TvReadResult(
        watchNext = watchNextResult.records,
        freshChannelProgramsByAppId = freshByAppId,
        stalePackages = stalePackages.distinct(),
        permissionDenied = false,
      )
    } catch (se: SecurityException) {
      if (BuildConfig.DEBUG) {
        Log.w(LiveDataRules.LOG_TAG_LIVE, "READ_TV_LISTINGS permission missing; skipped TV data: ${se.message}")
      }
      TvReadResult(permissionDenied = true)
    } catch (t: Throwable) {
      if (BuildConfig.DEBUG) {
        Log.w(LiveDataRules.LOG_TAG_LIVE, "Failed to read TvProvider: ${t.message}")
      }
      TvReadResult()
    }
  }

  private data class WatchNextQueryResult(
    val records: List<TvProgramRecord>,
    val totalCountByPkg: Map<String, Int>,
  )

  private fun readWatchNextPrograms(
    dockAppIdByPackage: Map<String, String>,
  ): WatchNextQueryResult {
    val projection = arrayOf(
      BaseColumns._ID,
      TvContractCompat.BaseTvColumns.COLUMN_PACKAGE_NAME,
      TvContractCompat.WatchNextPrograms.COLUMN_TITLE,
      TvContractCompat.WatchNextPrograms.COLUMN_SHORT_DESCRIPTION,
      TvContractCompat.WatchNextPrograms.COLUMN_LONG_DESCRIPTION,
      TvContractCompat.WatchNextPrograms.COLUMN_POSTER_ART_URI,
      TvContractCompat.WatchNextPrograms.COLUMN_THUMBNAIL_URI,
      TvContractCompat.WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
      TvContractCompat.WatchNextPrograms.COLUMN_THUMBNAIL_ASPECT_RATIO,
      TvContractCompat.WatchNextPrograms.COLUMN_INTENT_URI,
      TvContractCompat.WatchNextPrograms.COLUMN_TYPE,
      TvContractCompat.WatchNextPrograms.COLUMN_RELEASE_DATE,
      TvContractCompat.WatchNextPrograms.COLUMN_GENRE,
      TvContractCompat.WatchNextPrograms.COLUMN_DURATION_MILLIS,
      TvContractCompat.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS,
      TvContractCompat.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS,
      TvContractCompat.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE,
      TvContractCompat.WatchNextPrograms.COLUMN_LIVE,
      TvContractCompat.WatchNextPrograms.COLUMN_BROWSABLE,
      TvContractCompat.WatchNextPrograms.COLUMN_AUTHOR,
    )

    val list = mutableListOf<TvProgramRecord>()
    val totalCountByPkg = linkedMapOf<String, Int>()
    context.contentResolver.query(
      TvContractCompat.WatchNextPrograms.CONTENT_URI,
      projection,
      null,
      null,
      "${TvContractCompat.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS} DESC",
    )?.use { c ->
      while (c.moveToNext()) {
        val packageName = c.stringOrNull(TvContractCompat.BaseTvColumns.COLUMN_PACKAGE_NAME) ?: continue
        totalCountByPkg[packageName] = (totalCountByPkg[packageName] ?: 0) + 1

        val browsable = c.intOrDefault(TvContractCompat.WatchNextPrograms.COLUMN_BROWSABLE, 1)
        if (browsable == 0) continue

        val watchNextType = c.intOrDefault(TvContractCompat.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, -1)
        if (watchNextType != TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE &&
          watchNextType != TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT
        ) {
          continue
        }

        val title = c.stringOrNull(TvContractCompat.WatchNextPrograms.COLUMN_TITLE)?.trim().orEmpty()
        if (title.isBlank()) continue
        val appId = providerMapRepository.byPackage[packageName]?.id ?: dockAppIdByPackage[packageName]
        val programType = c.intOrDefault(TvContractCompat.WatchNextPrograms.COLUMN_TYPE, -1)
        if (!isValidContentProgram(appId, programType, title)) continue

        val duration = max(0L, c.longOrDefault(TvContractCompat.WatchNextPrograms.COLUMN_DURATION_MILLIS, 0L))
        val pos = max(0L, c.longOrDefault(TvContractCompat.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, 0L))
        if (duration > 0L && pos.toFloat() / duration.toFloat() >= LiveDataRules.WATCH_NEXT_COMPLETE_THRESHOLD) {
          continue
        }

        val intentUri = c.stringOrNull(TvContractCompat.WatchNextPrograms.COLUMN_INTENT_URI).orEmpty()
        val (imgUrl, imgAspect) = pickBestImage(
          posterUri = c.stringOrNull(TvContractCompat.WatchNextPrograms.COLUMN_POSTER_ART_URI),
          posterAspect = c.intOrDefault(TvContractCompat.WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, -1),
          thumbUri = c.stringOrNull(TvContractCompat.WatchNextPrograms.COLUMN_THUMBNAIL_URI),
          thumbAspect = c.intOrDefault(TvContractCompat.WatchNextPrograms.COLUMN_THUMBNAIL_ASPECT_RATIO, -1),
        )

        list += TvProgramRecord(
          rowId = c.longOrDefault(BaseColumns._ID, 0L),
          packageName = packageName,
          appId = appId,
          title = title,
          description = c.stringOrNull(TvContractCompat.WatchNextPrograms.COLUMN_SHORT_DESCRIPTION)
            ?: c.stringOrNull(TvContractCompat.WatchNextPrograms.COLUMN_LONG_DESCRIPTION).orEmpty(),
          imageUrl = imgUrl,
          imageAspectRatio = imgAspect,
          intentUri = intentUri,
          programType = programType,
          releaseDate = c.stringOrNull(TvContractCompat.WatchNextPrograms.COLUMN_RELEASE_DATE),
          genre = c.stringOrNull(TvContractCompat.WatchNextPrograms.COLUMN_GENRE),
          durationMillis = duration,
          lastPlaybackPositionMillis = pos,
          lastEngagementTimeUtcMillis = c.longOrDefault(
            TvContractCompat.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS,
            0L,
          ),
          live = c.intOrDefault(TvContractCompat.WatchNextPrograms.COLUMN_LIVE, 0) == 1,
          isWatchNext = true,
          author = c.stringOrNull(TvContractCompat.WatchNextPrograms.COLUMN_AUTHOR)?.trim()?.takeIf { it.isNotEmpty() },
        )
      }
    }
    return WatchNextQueryResult(
      records = list.sortedByDescending { it.lastEngagementTimeUtcMillis },
      totalCountByPkg = totalCountByPkg,
    )
  }

  private data class ChannelsQueryResult(
    val browsableById: Map<Long, String>,
    val allById: Map<Long, String>,
    val totalCountByPkg: Map<String, Int>,
    val browsableCountByPkg: Map<String, Int>,
  )

  private fun readChannelsById(): ChannelsQueryResult {
    val projection = arrayOf(
      BaseColumns._ID,
      TvContractCompat.Channels.COLUMN_PACKAGE_NAME,
      TvContractCompat.Channels.COLUMN_BROWSABLE,
    )
    val browsableById = linkedMapOf<Long, String>()
    val allById = linkedMapOf<Long, String>()
    val totalCountByPkg = linkedMapOf<String, Int>()
    val browsableCountByPkg = linkedMapOf<String, Int>()
    context.contentResolver.query(
      TvContractCompat.Channels.CONTENT_URI,
      projection,
      null,
      null,
      null,
    )?.use { c ->
      while (c.moveToNext()) {
        val id = c.longOrDefault(BaseColumns._ID, -1L)
        val pkg = c.stringOrNull(TvContractCompat.Channels.COLUMN_PACKAGE_NAME) ?: continue
        if (id >= 0L) allById[id] = pkg
        totalCountByPkg[pkg] = (totalCountByPkg[pkg] ?: 0) + 1
        val browsable = c.intOrDefault(TvContractCompat.Channels.COLUMN_BROWSABLE, 1)
        if (browsable == 0) continue
        if (id >= 0L) browsableById[id] = pkg
        browsableCountByPkg[pkg] = (browsableCountByPkg[pkg] ?: 0) + 1
      }
    }
    return ChannelsQueryResult(
      browsableById = browsableById,
      allById = allById,
      totalCountByPkg = totalCountByPkg,
      browsableCountByPkg = browsableCountByPkg,
    )
  }

  private data class PreviewProgramsQueryResult(
    val records: List<TvProgramRecord>,
    val allRowIds: List<Long>,
    val totalCountByPkg: Map<String, Int>,
    val browsableCountByPkg: Map<String, Int>,
  )

  private fun readPreviewPrograms(
    channelsResult: ChannelsQueryResult,
    dockAppIdByPackage: Map<String, String>,
  ): PreviewProgramsQueryResult {
    val projection = arrayOf(
      BaseColumns._ID,
      TvContractCompat.PreviewPrograms.COLUMN_CHANNEL_ID,
      TvContractCompat.BaseTvColumns.COLUMN_PACKAGE_NAME,
      TvContractCompat.PreviewPrograms.COLUMN_TITLE,
      TvContractCompat.PreviewPrograms.COLUMN_SHORT_DESCRIPTION,
      TvContractCompat.PreviewPrograms.COLUMN_LONG_DESCRIPTION,
      TvContractCompat.PreviewPrograms.COLUMN_POSTER_ART_URI,
      TvContractCompat.PreviewPrograms.COLUMN_THUMBNAIL_URI,
      TvContractCompat.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
      TvContractCompat.PreviewPrograms.COLUMN_THUMBNAIL_ASPECT_RATIO,
      TvContractCompat.PreviewPrograms.COLUMN_INTENT_URI,
      TvContractCompat.PreviewPrograms.COLUMN_TYPE,
      TvContractCompat.PreviewPrograms.COLUMN_RELEASE_DATE,
      TvContractCompat.PreviewPrograms.COLUMN_GENRE,
      TvContractCompat.PreviewPrograms.COLUMN_DURATION_MILLIS,
      TvContractCompat.PreviewPrograms.COLUMN_LIVE,
      TvContractCompat.PreviewPrograms.COLUMN_BROWSABLE,
      TvContractCompat.PreviewPrograms.COLUMN_AUTHOR,
    )

    val out = mutableListOf<TvProgramRecord>()
    val allRowIds = mutableListOf<Long>()
    val totalCountByPkg = linkedMapOf<String, Int>()
    val browsableCountByPkg = linkedMapOf<String, Int>()
    context.contentResolver.query(
      TvContractCompat.PreviewPrograms.CONTENT_URI,
      projection,
      null,
      null,
      "${BaseColumns._ID} DESC",
    )?.use { c ->
      while (c.moveToNext()) {
        val rowId = c.longOrDefault(BaseColumns._ID, 0L)
        if (rowId > 0L) allRowIds += rowId
        val channelId = c.longOrDefault(TvContractCompat.PreviewPrograms.COLUMN_CHANNEL_ID, -1L)
        val explicitPkg = c.stringOrNull(TvContractCompat.BaseTvColumns.COLUMN_PACKAGE_NAME)
        val rawPkg = explicitPkg ?: channelsResult.allById[channelId]
        if (rawPkg != null) {
          totalCountByPkg[rawPkg] = (totalCountByPkg[rawPkg] ?: 0) + 1
        }
        val browsable = c.intOrDefault(TvContractCompat.PreviewPrograms.COLUMN_BROWSABLE, 1)
        if (browsable == 0) continue
        val pkg = explicitPkg
          ?: channelsResult.browsableById[channelId]
          ?: continue
        browsableCountByPkg[pkg] = (browsableCountByPkg[pkg] ?: 0) + 1
        val title = c.stringOrNull(TvContractCompat.PreviewPrograms.COLUMN_TITLE)?.trim().orEmpty()
        if (title.isBlank()) continue
        val appId = providerMapRepository.byPackage[pkg]?.id ?: dockAppIdByPackage[pkg]
        val programType = c.intOrDefault(TvContractCompat.PreviewPrograms.COLUMN_TYPE, -1)

        val (imgUrl, imgAspect) = pickBestImage(
          posterUri = c.stringOrNull(TvContractCompat.PreviewPrograms.COLUMN_POSTER_ART_URI),
          posterAspect = c.intOrDefault(TvContractCompat.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, -1),
          thumbUri = c.stringOrNull(TvContractCompat.PreviewPrograms.COLUMN_THUMBNAIL_URI),
          thumbAspect = c.intOrDefault(TvContractCompat.PreviewPrograms.COLUMN_THUMBNAIL_ASPECT_RATIO, -1),
        )

        out += TvProgramRecord(
          rowId = rowId,
          packageName = pkg,
          appId = appId,
          title = title,
          description = c.stringOrNull(TvContractCompat.PreviewPrograms.COLUMN_SHORT_DESCRIPTION)
            ?: c.stringOrNull(TvContractCompat.PreviewPrograms.COLUMN_LONG_DESCRIPTION).orEmpty(),
          imageUrl = imgUrl,
          imageAspectRatio = imgAspect,
          intentUri = c.stringOrNull(TvContractCompat.PreviewPrograms.COLUMN_INTENT_URI).orEmpty(),
          programType = programType,
          releaseDate = c.stringOrNull(TvContractCompat.PreviewPrograms.COLUMN_RELEASE_DATE),
          genre = c.stringOrNull(TvContractCompat.PreviewPrograms.COLUMN_GENRE),
          durationMillis = max(0L, c.longOrDefault(TvContractCompat.PreviewPrograms.COLUMN_DURATION_MILLIS, 0L)),
          lastPlaybackPositionMillis = 0L,
          lastEngagementTimeUtcMillis = 0L,
          live = c.intOrDefault(TvContractCompat.PreviewPrograms.COLUMN_LIVE, 0) == 1,
          isWatchNext = false,
          author = c.stringOrNull(TvContractCompat.PreviewPrograms.COLUMN_AUTHOR)?.trim()?.takeIf { it.isNotEmpty() },
        )
      }
    }
    return PreviewProgramsQueryResult(
      records = out,
      allRowIds = allRowIds,
      totalCountByPkg = totalCountByPkg,
      browsableCountByPkg = browsableCountByPkg,
    )
  }

  private fun isValidContentProgram(appId: String?, programType: Int, title: String): Boolean {
    if (LiveDataRules.isNonContentExempt(appId)) {
      return true
    }
    val lower = title.lowercase()
    if (LiveDataRules.NON_CONTENT_TITLE_KEYWORDS.any { it in lower }) {
      return false
    }
    return when (programType) {
      TvContractCompat.PreviewPrograms.TYPE_MOVIE,
      TvContractCompat.PreviewPrograms.TYPE_TV_SERIES,
      TvContractCompat.PreviewPrograms.TYPE_TV_SEASON,
      TvContractCompat.PreviewPrograms.TYPE_TV_EPISODE,
      TvContractCompat.PreviewPrograms.TYPE_EVENT,
      TvContractCompat.PreviewPrograms.TYPE_CLIP,
      -1,
      -> true
      else -> false
    }
  }

  private fun pickBestImage(
    posterUri: String?,
    posterAspect: Int,
    thumbUri: String?,
    thumbAspect: Int,
  ): Pair<String?, Float?> {
    val thumbRatio = aspectCodeToFloat(thumbAspect)
    val posterRatio = aspectCodeToFloat(posterAspect)
    return when {
      !thumbUri.isNullOrBlank() && (thumbRatio == null || thumbRatio >= 1.2f) -> thumbUri to thumbRatio
      !posterUri.isNullOrBlank() && (posterRatio != null && posterRatio >= 1.2f) -> posterUri to posterRatio
      !thumbUri.isNullOrBlank() -> thumbUri to thumbRatio
      !posterUri.isNullOrBlank() -> posterUri to posterRatio
      else -> null to null
    }
  }

  private fun aspectCodeToFloat(code: Int): Float? = when (code) {
    TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9 -> 16f / 9f
    TvContractCompat.PreviewPrograms.ASPECT_RATIO_3_2 -> 3f / 2f
    TvContractCompat.PreviewPrograms.ASPECT_RATIO_4_3 -> 4f / 3f
    TvContractCompat.PreviewPrograms.ASPECT_RATIO_1_1 -> 1f
    TvContractCompat.PreviewPrograms.ASPECT_RATIO_2_3 -> 2f / 3f
    TvContractCompat.PreviewPrograms.ASPECT_RATIO_MOVIE_POSTER -> 0.691f
    else -> null
  }

  private fun Cursor.stringOrNull(column: String): String? {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getString(idx) else null
  }

  private fun Cursor.intOrDefault(column: String, default: Int): Int {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getInt(idx) else default
  }

  private fun Cursor.longOrDefault(column: String, default: Long): Long {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getLong(idx) else default
  }
}
