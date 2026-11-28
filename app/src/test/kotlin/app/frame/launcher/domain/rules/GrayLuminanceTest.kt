package app.frame.launcher.domain.rules

import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GrayLuminanceTest {
  @Test
  fun sizeRulesMatchDisplayResolutionSpecs() {
    assertEquals(1920 to 1080, GraySizeRules.backdropGraySize())
    assertEquals(1080 to 1080, GraySizeRules.ownImageGraySize(1080, 1080))
    assertEquals(1520 to 1240, GraySizeRules.ownImageGraySize(1920, 1400))
    assertEquals(298 to 167, GraySizeRules.drawerCardGraySize(isBanner = true))
    assertEquals(168 to 168, GraySizeRules.drawerCardGraySize(isBanner = false))
    assertEquals(240 to 120, GraySizeRules.drawerCardGraySize(isBanner = false, assetWidth = 240, assetHeight = 120))
    assertEquals(500 to 180, GraySizeRules.logoOrPortraitGraySize(500, 180))
    assertEquals(342 to 513, GraySizeRules.logoOrPortraitGraySize(342, 513))
  }

  @Test
  fun knownRgbConvertsToExpectedRec709LuminanceByte() {
    assertEquals(255, GrayLuminance.argbPixelToLuminanceByte(0xFFFFFFFF.toInt()).toInt() and 0xFF)
    assertEquals(0, GrayLuminance.argbPixelToLuminanceByte(0xFF000000.toInt()).toInt() and 0xFF)
    assertEquals(54, GrayLuminance.argbPixelToLuminanceByte(0xFFFF0000.toInt()).toInt() and 0xFF)
    assertEquals(182, GrayLuminance.argbPixelToLuminanceByte(0xFF00FF00.toInt()).toInt() and 0xFF)
    assertEquals(18, GrayLuminance.argbPixelToLuminanceByte(0xFF0000FF.toInt()).toInt() and 0xFF)

    // 0.2126*100 + 0.7152*150 + 0.0722*200 = 142.98 -> 143
    val sample = (0xFF shl 24) or (100 shl 16) or (150 shl 8) or 200
    assertEquals(143, GrayLuminance.argbPixelToLuminanceByte(sample).toInt() and 0xFF)
  }

  @Test
  fun brightnessContrastAndAlphaModulationProduceExpectedBytes() {
    val white = 0xFFFFFFFF.toInt()
    // Brightness 0.45: 255 * 0.45 = 114.75 -> 115
    assertEquals(115, GrayLuminance.argbPixelToLuminanceByte(white, brightness = 0.45f).toInt() and 0xFF)

    // Sample RGB(100,150,200) at brightness 0.45: 142.98 * 0.45 = 64.341 -> 64
    val sample = (0xFF shl 24) or (100 shl 16) or (150 shl 8) or 200
    assertEquals(64, GrayLuminance.argbPixelToLuminanceByte(sample, brightness = 0.45f).toInt() and 0xFF)

    // Cast portrait formula (brightness 0.72, contrast 1.08): ((255 * 1.08) - 0.08 * 127.5) * 0.72 = 190.944 -> 191
    assertEquals(
      191,
      GrayLuminance.argbPixelToLuminanceByte(white, brightness = 0.72f, contrast = 1.08f).toInt() and 0xFF,
    )

    // Transparent and semi-transparent pixels modulate luminance mask alpha
    assertEquals(0, GrayLuminance.argbPixelToLuminanceByte(0x00FFFFFF, preserveAlpha = true).toInt() and 0xFF)
    assertEquals(128, GrayLuminance.argbPixelToLuminanceByte(0x80FFFFFF.toInt(), preserveAlpha = true).toInt() and 0xFF)

    val batch = GrayLuminance.argbToLuminanceBytes(intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0x00FFFFFF))
    assertArrayEquals(byteArrayOf(54, 182.toByte(), 0), batch)
  }

  @Test
  fun l8ContainerRoundtripsAndRejectsInvalidData() {
    val pixels = byteArrayOf(0, 54, 143.toByte(), 182.toByte(), 255.toByte(), 18)
    val encoded = GrayLuminance.encodeL8(width = 3, height = 2, pixels = pixels)
    assertEquals(GrayLuminance.L8_HEADER_BYTES + 6, encoded.size)

    val decoded = GrayLuminance.decodeL8(encoded)
    assertNotNull(decoded)
    assertEquals(3, decoded!!.width)
    assertEquals(2, decoded.height)
    assertArrayEquals(pixels, decoded.pixels)

    // Disk roundtrip
    val tmpDir = Files.createTempDirectory("gray_l8_test").toFile()
    try {
      val file = tmpDir.resolve("sample.l8")
      GrayLuminance.writeL8Atomic(file, 3, 2, pixels)
      val fromDisk = GrayLuminance.readL8File(file)
      assertNotNull(fromDisk)
      assertEquals(3, fromDisk!!.width)
      assertEquals(2, fromDisk.height)
      assertArrayEquals(pixels, fromDisk.pixels)
    } finally {
      tmpDir.deleteRecursively()
    }

    // Corrupt / truncated inputs
    assertNull(GrayLuminance.decodeL8(encoded.copyOf(encoded.size - 1)))
    assertNull(GrayLuminance.decodeL8(byteArrayOf(0, 0, 0, 0)))
    val badMagic = encoded.copyOf().apply { this[0] = 'X'.code.toByte() }
    assertNull(GrayLuminance.decodeL8(badMagic))
  }
}
