package app.frame.launcher.data

import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class ResourceStringsTest {

  private fun resDir(): File {
    val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
    return candidates.firstOrNull { it.isDirectory }
      ?: error("Could not locate app/src/main/res from ${File(".").absolutePath}")
  }

  private fun parseStringResources(xmlFile: File): Pair<Map<String, String>, Map<String, Map<String, String>>> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
    doc.documentElement.normalize()
    val strings = linkedMapOf<String, String>()
    val plurals = linkedMapOf<String, Map<String, String>>()

    val stringNodes = doc.documentElement.getElementsByTagName("string")
    for (i in 0 until stringNodes.length) {
      val el = stringNodes.item(i) as Element
      strings[el.getAttribute("name")] = el.textContent
    }

    val pluralNodes = doc.documentElement.getElementsByTagName("plurals")
    for (i in 0 until pluralNodes.length) {
      val el = pluralNodes.item(i) as Element
      val items = linkedMapOf<String, String>()
      val itemNodes = el.getElementsByTagName("item")
      for (j in 0 until itemNodes.length) {
        val item = itemNodes.item(j) as Element
        items[item.getAttribute("quantity")] = item.textContent
      }
      plurals[el.getAttribute("name")] = items
    }
    return strings to plurals
  }

  private fun extractFormatSpecifiers(text: String): List<String> {
    return Regex("%(\\d+\\$)?([0-9.]*[sdf])").findAll(text).map { it.value }.toList()
  }

  @Test
  fun englishDefaultAndTurkishStringsMatchKeysAndFormatArguments() {
    val res = resDir()
    val (enStrings, enPlurals) = parseStringResources(File(res, "values/strings.xml"))
    val (trStrings, trPlurals) = parseStringResources(File(res, "values-tr/strings.xml"))

    assertEquals("String keys differ between EN and TR", enStrings.keys, trStrings.keys)
    assertEquals("Plural keys differ between EN and TR", enPlurals.keys, trPlurals.keys)
    assertTrue(enStrings.isNotEmpty())
    assertTrue(enPlurals.isNotEmpty())

    val turkishCharRegex = Regex("[\u00e7\u011f\u0131\u00f6\u015f\u00fc\u00c7\u011e\u0130\u00d6\u015e\u00dc]")
    for ((key, enValue) in enStrings) {
      assertTrue(
        "Default EN resource '$key' should not be empty",
        enValue.isNotBlank(),
      )
      assertTrue(
        "Default EN resource '$key' contains Turkish characters: $enValue",
        !turkishCharRegex.containsMatchIn(enValue),
      )
      val trValue = trStrings.getValue(key)
      assertEquals(
        "Format specifiers differ for string '$key'",
        extractFormatSpecifiers(enValue).sorted(),
        extractFormatSpecifiers(trValue).sorted(),
      )
    }

    for ((key, enQuantities) in enPlurals) {
      val trQuantities = trPlurals.getValue(key)
      assertEquals("Plural quantities differ for '$key'", setOf("one", "other"), enQuantities.keys)
      assertEquals("Plural quantities differ for '$key'", setOf("one", "other"), trQuantities.keys)
      assertEquals(
        "Plural format specifiers differ for '$key' (one)",
        extractFormatSpecifiers(enQuantities.getValue("one")).sorted(),
        extractFormatSpecifiers(trQuantities.getValue("one")).sorted(),
      )
      assertEquals(
        "Plural format specifiers differ for '$key' (other)",
        extractFormatSpecifiers(enQuantities.getValue("other")).sorted(),
        extractFormatSpecifiers(trQuantities.getValue("other")).sorted(),
      )
    }
  }

  @Test
  fun englishAndTurkishFormattedStringsRenderWithoutFormattingErrors() {
    val res = resDir()
    val (enStrings, enPlurals) = parseStringResources(File(res, "values/strings.xml"))
    val (trStrings, trPlurals) = parseStringResources(File(res, "values-tr/strings.xml"))

    assertEquals(
      "Netflix  ·  Preview  ·  01 / 05",
      String.format(Locale.US, enStrings.getValue("eyebrow_preview_counter"), "Netflix", 1, 5),
    )
    assertEquals(
      "Netflix  ·  Önizleme  ·  01 / 05",
      String.format(Locale.forLanguageTag("tr-TR"), trStrings.getValue("eyebrow_preview_counter"), "Netflix", 1, 5),
    )

    assertEquals(
      "1 season",
      String.format(Locale.US, enPlurals.getValue("season_count").getValue("one"), 1),
    )
    assertEquals(
      "3 seasons",
      String.format(Locale.US, enPlurals.getValue("season_count").getValue("other"), 3),
    )
    assertEquals(
      "3 sezon",
      String.format(Locale.forLanguageTag("tr-TR"), trPlurals.getValue("season_count").getValue("other"), 3),
    )
    assertEquals(
      "No results in your apps · 2 results elsewhere",
      String.format(
        Locale.US,
        enPlurals.getValue("search_summary_elsewhere_suffix").getValue("other"),
        enStrings.getValue("search_summary_none_in_apps"),
        2,
      ),
    )
  }
}
