/**
 * A media element reports its time in uneven steps, and a light that follows
 * them literally trembles. This clock runs on the display's own time and only
 * leans towards the media, so the sweep moves evenly and stays in sync.
 */
const SNAP_MS = 90;
const LEAN_MS = 260;

export class SmoothClock {
  private value = 0;
  private readAt = -1;

  /** Forget the past: after a seek or a change of source. */
  reset(): void {
    this.readAt = -1;
  }

  read(mediaMs: number, running: boolean, now: number): number {
    const elapsed = now - this.readAt;
    const fresh = this.readAt < 0 || elapsed > 250;
    this.readAt = now;
    if (!running || fresh) {
      this.value = mediaMs;
      return mediaMs;
    }
    const predicted = this.value + elapsed;
    const error = mediaMs - predicted;
    this.value = Math.abs(error) > SNAP_MS
      ? mediaMs
      : Math.max(this.value, predicted + error * Math.min(1, elapsed / LEAN_MS));
    return this.value;
  }
}
