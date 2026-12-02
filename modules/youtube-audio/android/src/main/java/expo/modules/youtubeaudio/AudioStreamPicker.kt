package expo.modules.youtubeaudio

/** What the picker needs from a NewPipe AudioStream, so the choice is testable without the network. */
data class AudioCandidate(
  val url: String,
  /** "m4a" or "webm". */
  val extension: String,
  /** kbit/s, as NewPipe reports it. */
  val bitrate: Int,
  val progressive: Boolean,
  /** False for dubbed or descriptive tracks. */
  val original: Boolean,
  val codec: String?,
  val contentLength: Long,
)

enum class AudioQuality { LOW, NORMAL }

/**
 * Picks the file StaySound keeps or plays.
 *
 * Only progressive M4A (AAC) is accepted: the library, tagger and SAF writer all understand .m4a,
 * and progressive files can be fetched with plain range requests. Dubbed tracks are never chosen.
 * LOW takes the smallest AAC file of at least 48 kbps; NORMAL takes the largest.
 */
object AudioStreamPicker {
  private const val LOW_FLOOR_KBPS = 48

  fun pick(candidates: List<AudioCandidate>, quality: AudioQuality): AudioCandidate? {
    val usable = candidates.filter { it.progressive && it.extension == "m4a" && it.url.isNotBlank() }
    val pool = usable.filter { it.original }.ifEmpty { usable }
    if (pool.isEmpty()) return null
    return when (quality) {
      AudioQuality.NORMAL -> pool.maxByOrNull { it.bitrate }
      AudioQuality.LOW -> pool.filter { it.bitrate >= LOW_FLOOR_KBPS }.minByOrNull { it.bitrate }
        ?: pool.maxByOrNull { it.bitrate }
    }
  }
}
