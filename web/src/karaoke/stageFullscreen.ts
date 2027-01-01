/**
 * The karaoke can take the whole display. Whoever opened it full screen gets
 * the window back the way it was when they leave.
 */
let takenByKaraoke = false;

async function stageWindow() {
  const { getCurrentWindow } = await import('@tauri-apps/api/window');
  return getCurrentWindow();
}

export async function isStageFullscreen(): Promise<boolean> {
  try {
    return await (await stageWindow()).isFullscreen();
  } catch {
    return false;
  }
}

export async function setStageFullscreen(on: boolean): Promise<void> {
  try {
    await (await stageWindow()).setFullscreen(on);
    takenByKaraoke = on;
  } catch {
    // The window keeps its size; nothing in the karaoke depends on it.
  }
}

/** Leaving the karaoke: only undoes what the karaoke did. */
export function releaseStageFullscreen(): void {
  if (takenByKaraoke) void setStageFullscreen(false);
}
