const { withMainActivity, withAndroidManifest } = require('expo/config-plugins');

const marker = '// StaySound large screens: phones stay portrait, foldables and tablets rotate freely.';
const orientationLock = `  ${marker}
  private fun applyOrientationPolicy() {
    val large = resources.configuration.smallestScreenWidthDp >= 600
    val wanted = if (large) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    if (requestedOrientation != wanted) requestedOrientation = wanted
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    applyOrientationPolicy()
  }
`;
// Unfolding changes the window's size class; without these the activity (and React) would restart.
const resizeChanges = ['orientation', 'screenSize', 'smallestScreenSize', 'screenLayout'];

function configureActivity(contents) {
  if (contents.includes(marker)) return contents;
  const declaration = 'class MainActivity : ReactActivity() {';
  // withAndroidNavigation may run before or after this mod and rewrites the null bundle.
  const create = /super\.onCreate\((null|savedInstanceState)\)/;
  if (!contents.includes(declaration) || !create.test(contents)) {
    throw new Error('StaySound large screens requires a Kotlin ReactActivity MainActivity with onCreate.');
  }
  let result = contents.replace(declaration, `${declaration}\n${orientationLock}`);
  result = result.replace(create, match => `applyOrientationPolicy()\n    ${match}`);
  for (const name of ['android.content.pm.ActivityInfo', 'android.content.res.Configuration']) {
    if (!result.includes(`import ${name}\n`)) result = result.replace('import android.os.Bundle', `import android.os.Bundle\nimport ${name}`);
  }
  return result;
}
function configureManifest(manifest) {
  const activity = manifest.manifest.application[0].activity?.find(item => item.$['android:name'] === '.MainActivity');
  if (!activity) throw new Error('StaySound large screens requires .MainActivity in the manifest.');
  // The activity decides at runtime; a manifest lock would also pin the unfolded screen.
  delete activity.$['android:screenOrientation'];
  activity.$['android:resizeableActivity'] = 'true';
  const changes = new Set((activity.$['android:configChanges'] ?? '').split('|').filter(Boolean));
  resizeChanges.forEach(change => changes.add(change));
  activity.$['android:configChanges'] = [...changes].join('|');
  return manifest;
}

/** The Fold's inner screen is a ~square tablet; the cover screen is a phone. */
module.exports = function withAndroidLargeScreens(config) {
  config = withMainActivity(config, config => {
    config.modResults.contents = configureActivity(config.modResults.contents);
    return config;
  });
  return withAndroidManifest(config, config => {
    config.modResults = configureManifest(config.modResults);
    return config;
  });
};
module.exports.configureActivity = configureActivity;
module.exports.configureManifest = configureManifest;
