package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.tmdb.TmdbImageAsset

/**
 * §8.12 "What ready means": setup content is ready only when the fetch is done **and** the first
 * three frames of Now carry every detail they are shown with (textless backdrop decoded, original
 * logo that passed the §9.1 plate check or the decision for a text title, title, slate fields).
 *
 * Pure state machine; the repository feeds it, the setup overlay only reads the verdict.
 */
object SetupReadinessRules {
  /** Number of Now frames whose details count as the last steps of the progress counter. */
  const val FIRST_FRAME_COUNT = 3

  /** Target number of distinct intro reel images prepared as part of setup readiness (§8.12.1). */
  const val REEL_IMAGE_COUNT = 12

  /** §8.12 Finish: no progress for this long (network down, §8.13) → continue with what is ready. */
  const val STALL_LIMIT_MS = 20_000L
  const val LIST_WEIGHT = 0.30f
  const val REEL_WEIGHT = 0.10f
  const val FRAME_WEIGHT = 0.20f

  enum class LogoDecision {
    /** A clean logo is not decoded yet and the decision for a text title is not made. */
    PENDING,

    /** The original logo passed the plate check and is decoded in memory. */
    LOGO_READY,

    /** No logo exists or every candidate was rejected: the frame uses the §9.5 text title. */
    TEXT_TITLE,
  }

  data class FrameStatus(
    val itemId: String,
    val backdropReady: Boolean,
    val logo: LogoDecision,
    val titleReady: Boolean,
    val slateReady: Boolean,
  ) {
    val ready: Boolean
      get() = backdropReady && logo != LogoDecision.PENDING && titleReady && slateReady
  }

  data class Snapshot(
    val fetchCompleted: Int,
    val fetchTotal: Int,
    val fetchDone: Boolean,
    /** How many first frames are expected (min of [FIRST_FRAME_COUNT] and Now's size) once the fetch is done. */
    val expectedFrames: Int,
    val frames: List<FrameStatus>,
    /** How many intro reel images are expected (up to [REEL_IMAGE_COUNT]) once lists are fetched. */
    val expectedReelImages: Int = 0,
    /** How many intro reel images have completed preparation so far. */
    val reelImagesCompleted: Int = 0,
    /** True once the intro reel image stage is complete. */
    val reelDone: Boolean = expectedReelImages == 0,
  ) {
    private val reelSteps: Int get() = expectedReelImages.coerceIn(0, REEL_IMAGE_COUNT)
    private val frameSteps: Int get() = if (fetchDone) expectedFrames else FIRST_FRAME_COUNT

    val total: Int get() = (fetchTotal.coerceAtLeast(1) + reelSteps + frameSteps).coerceAtLeast(1)

    /** Fetch steps first, then reel images and prepared frames: `n / n` only when all are done. */
    val completed: Int
      get() {
        val fetchSteps = if (fetchDone) fetchTotal.coerceAtLeast(1) else fetchCompleted.coerceIn(0, (fetchTotal - 1).coerceAtLeast(0))
        val reelDoneSteps = when {
          !fetchDone -> 0
          reelDone -> reelSteps
          else -> reelImagesCompleted.coerceIn(0, (reelSteps - 1).coerceAtLeast(0))
        }
        val frameDone = if (fetchDone) frames.count { it.ready }.coerceAtMost(expectedFrames) else 0
        return (fetchSteps + reelDoneSteps + frameDone).coerceAtMost(total)
      }

    val ready: Boolean
      get() = fetchDone && reelDone && frames.size >= expectedFrames && frames.take(expectedFrames).all { it.ready }

    /**
     * §8.12 Weighted preparation fill: lists contribute 30 %, the intro reel's 12 images 10 %,
     * and Now 1–3 details 20 % each (scaled across fewer expected frames if Now has fewer than 3 items).
     */
    val weightedFraction: Float
      get() {
        if (ready) return 1f
        val listProgress = if (fetchDone) {
          1f
        } else {
          (fetchCompleted.toFloat() / fetchTotal.coerceAtLeast(1).toFloat()).coerceIn(0f, 0.99f)
        }
        val exp = expectedFrames.coerceIn(0, FIRST_FRAME_COUNT)
        val expReel = expectedReelImages.coerceIn(0, REEL_IMAGE_COUNT)
        val reelProgress = when {
          !fetchDone -> 0f
          reelDone || expReel == 0 -> 1f
          else -> (reelImagesCompleted.toFloat() / expReel.toFloat()).coerceIn(0f, 0.99f)
        }
        val framesFraction = if (fetchDone && exp > 0) {
          val readyCount = frames.take(exp).count { it.ready }
          (readyCount.toFloat() / exp.toFloat()).coerceIn(0f, 1f)
        } else {
          0f
        }
        if (exp == 0 && expReel == 0) {
          return listProgress
        }
        if (exp == 0) {
          val totalW = LIST_WEIGHT + REEL_WEIGHT
          return ((listProgress * LIST_WEIGHT + reelProgress * REEL_WEIGHT) / totalW).coerceIn(0f, 1f)
        }
        val framesTotalWeight = (1f - LIST_WEIGHT - REEL_WEIGHT).coerceAtLeast(0f)
        return (listProgress * LIST_WEIGHT + reelProgress * REEL_WEIGHT + framesFraction * framesTotalWeight)
          .coerceIn(0f, 1f)
      }
  }

  /**
   * §8.12 Monotonic fill remap: when prep restarts on a setting change from [baseFill], the
   * remaining `1 - baseFill` track absorbs [workProgress] so the bar never jumps backward.
   */
  fun remapProgress(baseFill: Float, workProgress: Float): Float {
    val f0 = baseFill.coerceIn(0f, 1f)
    val p = workProgress.coerceIn(0f, 1f)
    return (f0 + (1f - f0) * p).coerceIn(f0, 1f)
  }

  enum class Verdict { WAITING, READY, STALLED }

  /**
   * [lastProgressAtMs] is the time the [Snapshot.completed] value last changed (see [progressStamp]).
   * A ready snapshot always wins; otherwise 20 s without progress means "continue with what is ready".
   */
  fun verdict(
    snapshot: Snapshot,
    lastProgressAtMs: Long,
    nowMs: Long,
    stallLimitMs: Long = STALL_LIMIT_MS,
  ): Verdict = when {
    snapshot.ready -> Verdict.READY
    nowMs - lastProgressAtMs >= stallLimitMs -> Verdict.STALLED
    else -> Verdict.WAITING
  }

  /** Returns the new "last progress" time: moves only when the completed count changed. */
  fun progressStamp(
    previousCompleted: Int,
    previousStampMs: Long,
    completed: Int,
    nowMs: Long,
  ): Long = if (completed != previousCompleted) nowMs else previousStampMs

  /** §8.12 slate fields: the title and the status exist (genre and providers come from the same detail fetch). */
  fun slateReady(item: MediaItem): Boolean =
    item.title.isNotBlank() && !item.homeReason.isNullOrBlank()

  /**
   * Textless horizontal backdrop of TMDB's `images` (`include_image_language=null` first, §11.1):
   * best vote, then widest. Null when the title has no textless backdrop at all.
   */
  fun pickTextlessBackdrop(backdrops: List<TmdbImageAsset>): String? =
    backdrops
      .filter {
        it.filePath.isNotBlank() &&
          it.aspectRatio > LiveDataRules.BACKDROP_MIN_ASPECT_RATIO &&
          it.iso6391.isNullOrBlank()
      }
      .maxWithOrNull(compareBy<TmdbImageAsset> { it.voteAverage }.thenBy { it.width })
      ?.filePath

  /**
   * Textless vertical poster of TMDB's `images` (`include_image_language=null` first, §8.10):
   * best vote, then widest. Null when the title has no textless poster.
   */
  fun pickTextlessPoster(posters: List<TmdbImageAsset>): String? =
    posters
      .filter {
        it.filePath.isNotBlank() &&
          (it.aspectRatio == 0.0 || it.aspectRatio < 1.0) &&
          it.iso6391.isNullOrBlank()
      }
      .maxWithOrNull(compareBy<TmdbImageAsset> { it.voteAverage }.thenBy { it.width })
      ?.filePath

  /** Retry pause (ms) for a frame step that failed transiently: 0.5 s, 1 s, then 2 s. */
  fun retryDelayMs(attempt: Int): Long = 500L * (1L shl attempt.coerceIn(0, 2))
}
