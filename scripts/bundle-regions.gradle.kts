// Bundles TMDB watch/providers/movie and watch/providers/tv for TR, US, GB, DE into
// app/src/main/assets/regions.json (DESIGN_SYSTEM.md §8.12.2 & §11.2).
//
//   ./gradlew bundleRegions
//
// Reads TMDB_API_KEY from local.properties (or TMDB_API_KEY env var). Never writes the key.
// The generated regions.json IS committed; the app uses it at once and refreshes weekly in the background.

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.net.URI
import java.util.Properties

tasks.register("bundleRegions") {
  group = "frame"
  description = "Fetches TMDB movie and TV watch providers for TR, US, GB, DE into assets/regions.json."
  notCompatibleWithConfigurationCache("manual generator: downloads at execution time")
  val outFile = rootProject.file("app/src/main/assets/regions.json")
  outputs.file(outFile)
  doLast {
    val propsFile = rootProject.file("local.properties")
    val props = Properties()
    if (propsFile.isFile) {
      propsFile.inputStream().use { props.load(it) }
    }
    val apiKey = (props.getProperty("TMDB_API_KEY") ?: System.getenv("TMDB_API_KEY") ?: "")
      .trim()
      .trim('"')
    require(apiKey.isNotEmpty()) { "TMDB_API_KEY is required in local.properties or environment to run bundleRegions." }

    val regions = listOf("TR", "US", "GB", "DE")
    val slurper = JsonSlurper()
    val regionsMap = linkedMapOf<String, List<Map<String, Any>>>()

    for (region in regions) {
      val merged = linkedMapOf<Int, Pair<Int, String>>()
      for (mediaType in listOf("movie", "tv")) {
        val url = "https://api.themoviedb.org/3/watch/providers/$mediaType?watch_region=$region&language=en-US&api_key=$apiKey"
        val raw = URI(url).toURL().openStream().use { it.readBytes().toString(Charsets.UTF_8) }
        @Suppress("UNCHECKED_CAST")
        val parsed = slurper.parseText(raw) as Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val results = (parsed["results"] as? List<Map<String, Any?>>).orEmpty()
        for (item in results) {
          val id = (item["provider_id"] as? Number)?.toInt() ?: continue
          val name = (item["provider_name"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
          @Suppress("UNCHECKED_CAST")
          val displayPriorities = item["display_priorities"] as? Map<String, Any?>
          val regionPrio = (displayPriorities?.get(region) as? Number)?.toInt()
          val fallbackPrio = (item["display_priority"] as? Number)?.toInt()
          val prio = regionPrio ?: fallbackPrio ?: Int.MAX_VALUE
          val prev = merged[id]
          if (prev == null || prio < prev.first) {
            merged[id] = prio to (prev?.second ?: name)
          }
        }
      }
      val rows = merged.entries
        .sortedWith(compareBy<Map.Entry<Int, Pair<Int, String>>> { it.value.first }.thenBy { it.key })
        .map { (id, pair) ->
          linkedMapOf<String, Any>(
            "id" to id,
            "priority" to pair.first,
            "name" to pair.second,
          )
        }
      regionsMap[region] = rows
      println("bundled region [$region]: providers=${rows.size}")
    }

    outFile.parentFile.mkdirs()
    outFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(regionsMap)) + "\n", Charsets.UTF_8)
  }
}
