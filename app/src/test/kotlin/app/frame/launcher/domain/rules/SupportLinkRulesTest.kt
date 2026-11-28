package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SupportLinkRulesTest {

  @Test
  fun singleUserBecomesSponsorsUrl() {
    assertEquals("github.com/sponsors/owner", SupportLinkRules.sponsorsDisplayUrl("owner"))
    assertEquals("github.com/sponsors/owner-2", SupportLinkRules.sponsorsDisplayUrl("  'owner-2' "))
  }

  @Test
  fun listUsesFirstUser() {
    assertEquals("github.com/sponsors/first", SupportLinkRules.sponsorsDisplayUrl("[first, second]"))
    assertEquals("github.com/sponsors/first", SupportLinkRules.sponsorsDisplayUrl("[\"first\", \"second\"]"))
  }

  @Test
  fun missingOrInvalidEntryShowsNoLine() {
    assertNull(SupportLinkRules.sponsorsDisplayUrl(null))
    assertNull(SupportLinkRules.sponsorsDisplayUrl(""))
    assertNull(SupportLinkRules.sponsorsDisplayUrl("[]"))
    assertNull(SupportLinkRules.sponsorsDisplayUrl("-bad"))
    assertNull(SupportLinkRules.sponsorsDisplayUrl("has space"))
  }
}
