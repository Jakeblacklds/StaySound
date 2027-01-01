/**
 * Trades sharpness for smoothness on machines that cannot keep up.
 *
 * It lowers the world's resolution one step at a time and checks that the step
 * helped. When it did not, something else sets the pace (low power mode, a
 * 30 Hz screen), so the detail comes back instead of being thrown away.
 */
const WINDOW_MS = 1_500;
/** Slower than this per frame is worth acting on. */
const SLOW_FRAME_MS = 21;
/** A pause, not a slow frame. */
const HITCH_MS = 120;
const STEP = 0.8;
const LOWEST = 0.5;
/** Windows to leave it alone after a step that did nothing. */
const REST_WINDOWS = 20;

export class DetailGovernor {
  detail = 1;

  private total = 0;

  private frames = 0;

  private rest = 0;

  private trial: { from: number; frameMs: number } | null = null;

  /** Start over: another window size is another amount of work. */
  reset(): void {
    this.detail = 1;
    this.total = 0;
    this.frames = 0;
    this.rest = 0;
    this.trial = null;
  }

  step(frameMs: number): number {
    if (frameMs > HITCH_MS) return this.detail;
    this.total += frameMs;
    this.frames += 1;
    if (this.total < WINDOW_MS) return this.detail;
    const average = this.total / this.frames;
    this.total = 0;
    this.frames = 0;

    if (this.trial) {
      const helped = average < this.trial.frameMs * 0.93;
      if (!helped) {
        this.detail = this.trial.from;
        this.rest = REST_WINDOWS;
      }
      this.trial = null;
      if (!helped) return this.detail;
    }
    if (this.rest > 0) {
      this.rest -= 1;
    } else if (average > SLOW_FRAME_MS && this.detail > LOWEST) {
      this.trial = { from: this.detail, frameMs: average };
      this.detail = Math.max(LOWEST, this.detail * STEP);
    }
    return this.detail;
  }
}
