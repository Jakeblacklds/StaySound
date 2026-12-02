const { test } = require('node:test');
const assert = require('node:assert/strict');
const { configureActivity, configureManifest } = require('../../plugins/withAndroidLargeScreens');
const navigation = require('../../plugins/withAndroidNavigation');

const activity = `import android.os.Build
import android.os.Bundle
class MainActivity : ReactActivity() {
  override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(null) }
  override fun getMainComponentName(): String = "main"
}`;

test('phones lock portrait before the first frame and large screens unlock, in either mod order', () => {
  for (const output of [configureActivity(navigation.configureActivity(activity)), navigation.configureActivity(configureActivity(activity))]) {
    assert.match(output, /import android\.content\.pm\.ActivityInfo/);
    assert.match(output, /import android\.content\.res\.Configuration/);
    assert.match(output, /smallestScreenWidthDp >= 600/);
    assert.match(output, /applyOrientationPolicy\(\)\n\s+super\.onCreate\(savedInstanceState\)/);
    assert.match(output, /override fun onConfigurationChanged\(newConfig: Configuration\)/);
    assert.equal(configureActivity(output), output);
  }
});

test('manifest drops the portrait lock and keeps the activity alive across fold changes', () => {
  const manifest = { manifest: { application: [{ $: {}, activity: [{ $: {
    'android:name': '.MainActivity', 'android:screenOrientation': 'portrait',
    'android:configChanges': 'keyboard|keyboardHidden|orientation|screenSize|screenLayout|uiMode',
  } }] }] } };
  const output = configureManifest(manifest).manifest.application[0].activity[0].$;
  assert.equal(output['android:screenOrientation'], undefined);
  assert.equal(output['android:resizeableActivity'], 'true');
  assert.equal(output['android:configChanges'], 'keyboard|keyboardHidden|orientation|screenSize|screenLayout|uiMode|smallestScreenSize');
  assert.deepEqual(configureManifest(manifest), manifest);
});

test('unexpected templates fail explicitly', () => {
  assert.throws(() => configureActivity('class CustomActivity {}'), /requires a Kotlin ReactActivity/);
  assert.throws(() => configureManifest({ manifest: { application: [{ activity: [] }] } }), /requires \.MainActivity/);
});
