package app.frame.launcher.data.live

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.frame.launcher.BuildConfig
import app.frame.launcher.FrameAppGraph
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.UpdateCheckRules
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * Daily background catalog sync worker (runs every 24 hours when network is connected).
 */
class CatalogSyncWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
  override suspend fun doWork(): Result {
    val graph = FrameAppGraph.get(applicationContext)
    val prefs = graph.framePreferences.stateFlow.first()
    if (!prefs.onboarded) return Result.success()
    val repo = graph.liveCatalogRepository
    if (repo.isSetupPipelineActive()) return Result.success()
    val result = repo.syncNow(force = false)
    repo.awaitIntroReelBuild()
    val nowMs = System.currentTimeMillis()
    if (UpdateCheckRules.shouldRunDailyCheck(BuildConfig.REPO_URL, prefs.lastUpdateCheckEpochMs, nowMs)) {
      val latestTag = graph.updateReleaseClient.fetchLatestStableTag()
      graph.framePreferences.saveUpdateCheckResult(latestTag, nowMs)
    }
    return if (result.items.isNotEmpty() || result.lastError == null) {
      Result.success()
    } else {
      Result.retry()
    }
  }
}

object CatalogSyncScheduler {
  fun scheduleDaily(context: Context) {
    val constraints = Constraints.Builder()
      .setRequiredNetworkType(NetworkType.CONNECTED)
      .build()
    val request = PeriodicWorkRequestBuilder<CatalogSyncWorker>(
      LiveDataRules.SYNC_INTERVAL_HOURS,
      TimeUnit.HOURS,
    )
      .setConstraints(constraints)
      .build()

    WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
      LiveDataRules.WORK_NAME_CATALOG_SYNC,
      ExistingPeriodicWorkPolicy.KEEP,
      request,
    )
  }
}
