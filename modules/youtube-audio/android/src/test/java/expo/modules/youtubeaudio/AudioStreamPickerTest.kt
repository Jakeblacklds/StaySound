package expo.modules.youtubeaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioStreamPickerTest {
  private fun candidate(
    bitrate: Int,
    extension: String = "m4a",
    progressive: Boolean = true,
    original: Boolean = true,
  ) = AudioCandidate("https://rr1.googlevideo.com/$bitrate", extension, bitrate, progressive, original, "mp4a.40.2", -1)

  @Test
  fun normalTakesTheLargestAac() {
    val chosen = AudioStreamPicker.pick(listOf(candidate(48), candidate(129), candidate(160, "webm")), AudioQuality.NORMAL)
    assertEquals(129, chosen?.bitrate)
  }

  @Test
  fun lowTakesTheSmallestAacAboveTheFloor() {
    val chosen = AudioStreamPicker.pick(listOf(candidate(31), candidate(48), candidate(129)), AudioQuality.LOW)
    assertEquals(48, chosen?.bitrate)
  }

  @Test
  fun lowFallsBackToTheBestWhenNothingClearsTheFloor() {
    val chosen = AudioStreamPicker.pick(listOf(candidate(31), candidate(40)), AudioQuality.LOW)
    assertEquals(40, chosen?.bitrate)
  }

  @Test
  fun dubbedTracksAreSkippedWhileAnOriginalExists() {
    val chosen = AudioStreamPicker.pick(listOf(candidate(160, original = false), candidate(129)), AudioQuality.NORMAL)
    assertEquals(129, chosen?.bitrate)
  }

  @Test
  fun dashOnlyOrWebmOnlyGivesNothing() {
    assertNull(AudioStreamPicker.pick(listOf(candidate(129, progressive = false), candidate(160, "webm")), AudioQuality.NORMAL))
  }
}
