package expo.modules.apkupdater

import androidx.core.content.FileProvider

/** Lets Android's installer read the downloaded update. Its own class so it never merges with another library's provider. */
class ApkUpdateFileProvider : FileProvider()
