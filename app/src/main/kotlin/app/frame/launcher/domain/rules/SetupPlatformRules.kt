package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.ProviderMapEntry

data class SetupPlatformOption(
  val entry: ProviderMapEntry,
  val installed: Boolean,
  val displayPriority: Int,
)

data class SetupPlatformsPlan(
  val globalGroup: List<SetupPlatformOption>,
  val localGroup: List<SetupPlatformOption>,
  val preselectedIds: Set<String>,
  val columns: Int,
  val offlineOrKeylessFallback: Boolean,
) {
  val allOptions: List<SetupPlatformOption>
    get() = globalGroup + localGroup
}

/**
 * §8.12.2 Platforms step list:
 * - Online / snapshot: `regionPriorities` ∩ `provider_map` streaming entries with a `logoPath`
 *   (excluding `operator` entries unless installed), ordered by TMDB `display_priority`, capped at
 *   first [MAX_SETUP_PLATFORMS] (20), first [DEFAULT_PRESELECT_COUNT] (6) preselected, and grouped
 *   into Global/Local from the bundled region snapshot (present in at least half of bundled
 *   regions = Global).
 * - Keyless or offline outside the bundled snapshot (`regionPriorities.isEmpty()`): installed
 *   eligible streaming entries (excluding uninstalled operators), else all non-operator eligible
 *   streaming entries capped at [MAX_SETUP_PLATFORMS].
 */
object SetupPlatformRules {
  const val MAX_GRID_COLUMNS = 8
  const val MAX_SETUP_PLATFORMS = 20
  const val DEFAULT_PRESELECT_COUNT = 6

  fun buildPlan(
    entries: List<ProviderMapEntry>,
    regionPriorities: Map<Int, Int>,
    installedPackages: Set<String>,
    regionCode: String = LiveDataRules.DEFAULT_REGION,
    globalPlatformIds: Set<String> = emptySet(),
  ): SetupPlatformsPlan {
    val setupCandidates = entries.filter { entry ->
      if (!entry.isSetupPlatform || !entry.hasLogo) return@filter false
      val installed = entry.packageNameForRegion(regionCode) in installedPackages
      !entry.operator || installed
    }
    val online = regionPriorities.isNotEmpty()

    val eligible: List<SetupPlatformOption>
    val preselectAllInstalled: Boolean
    if (online) {
      val onlineMatched = setupCandidates.mapNotNull { entry ->
        val prio = entry.listingPriority(regionPriorities)
          ?: return@mapNotNull null
        SetupPlatformOption(
          entry = entry,
          installed = entry.packageNameForRegion(regionCode) in installedPackages,
          displayPriority = prio,
        )
      }.sortedBy { it.displayPriority }
        .take(MAX_SETUP_PLATFORMS)
      if (onlineMatched.isNotEmpty()) {
        eligible = onlineMatched
        preselectAllInstalled = false
      } else {
        eligible = setupCandidates.take(MAX_SETUP_PLATFORMS).mapIndexed { idx, entry ->
          SetupPlatformOption(
            entry = entry,
            installed = entry.packageNameForRegion(regionCode) in installedPackages,
            displayPriority = idx,
          )
        }
        preselectAllInstalled = false
      }
    } else {
      val installedEligible = setupCandidates
        .filter { it.packageNameForRegion(regionCode) in installedPackages }
        .take(MAX_SETUP_PLATFORMS)
        .mapIndexed { idx, entry ->
          SetupPlatformOption(
            entry = entry,
            installed = true,
            displayPriority = idx,
          )
        }
      if (installedEligible.isNotEmpty()) {
        eligible = installedEligible
        preselectAllInstalled = true
      } else {
        eligible = setupCandidates
          .filter { !it.operator }
          .take(MAX_SETUP_PLATFORMS)
          .mapIndexed { idx, entry ->
            SetupPlatformOption(
              entry = entry,
              installed = false,
              displayPriority = idx,
            )
          }
        preselectAllInstalled = false
      }
    }

    val (globalGroup, localGroup) = eligible.partition { it.entry.id in globalPlatformIds }

    val preselectedIds = if (preselectAllInstalled) {
      eligible.mapTo(LinkedHashSet()) { it.entry.id }
    } else {
      eligible.take(DEFAULT_PRESELECT_COUNT).mapTo(LinkedHashSet()) { it.entry.id }
    }

    val longestGroup = maxOf(globalGroup.size, localGroup.size)
    val columns = longestGroup.coerceIn(1, MAX_GRID_COLUMNS)

    return SetupPlatformsPlan(
      globalGroup = globalGroup,
      localGroup = localGroup,
      preselectedIds = preselectedIds,
      columns = columns,
      offlineOrKeylessFallback = !online,
    )
  }

  /**
   * Computes updated selection and whether content prep should start/restart when the platform
   * plan updates or prep is requested:
   * - Never starts prep before [planLoaded] is true or when selection would be empty.
   * - Starts from [storedSelection] whenever platforms are already persisted; [plan.preselectedIds]
   *   (`major` tier) applies only when nothing is stored (or when online and zero stored IDs exist
   *   in the region).
   * - Preserves [currentSelection] once [userTouchedSelection] is true.
   */
  fun reconcilePrepSelection(
    planLoaded: Boolean,
    plan: SetupPlatformsPlan,
    currentSelection: Set<String>,
    storedSelection: Set<String> = emptySet(),
    userTouchedSelection: Boolean,
    prepRequested: Boolean,
    activePrepIds: List<String>?,
  ): Pair<Set<String>, List<String>?> {
    if (!planLoaded) {
      return currentSelection to null
    }
    val nextSelection = when {
      userTouchedSelection -> currentSelection
      storedSelection.isNotEmpty() -> {
        if (plan.offlineOrKeylessFallback) {
          storedSelection
        } else {
          val availableIds = plan.allOptions.mapTo(HashSet()) { it.entry.id }
          val matchedStored = storedSelection.filterTo(LinkedHashSet()) { it in availableIds }
          matchedStored.ifEmpty {
            plan.preselectedIds.ifEmpty { storedSelection }
          }
        }
      }
      plan.preselectedIds.isNotEmpty() -> plan.preselectedIds
      else -> currentSelection
    }
    val ordered = plan.allOptions.map { it.entry.id }.filter { it in nextSelection }
    val shouldStartOrRestart = prepRequested && ordered.isNotEmpty() && ordered != activePrepIds
    return nextSelection to if (shouldStartOrRestart) ordered else null
  }
}
