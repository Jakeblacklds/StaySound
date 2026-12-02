const { test } = require('node:test');
const assert = require('node:assert/strict');
const { configureDesugaring } = require('../../plugins/withCoreLibraryDesugaring');

test('app build.gradle desugars once, idempotently across prebuilds', () => {
  const gradle = "apply plugin: 'com.android.application'\n\nandroid {\n    namespace 'app'\n}\n\ndependencies {\n    implementation 'x:y:1'\n}\n";
  const once = configureDesugaring(gradle);
  assert.equal(configureDesugaring(once), once);
  assert.equal(once.match(/coreLibraryDesugaringEnabled true/g).length, 1);
  assert.equal(once.match(/desugar_jdk_libs_nio/g).length, 1);
  assert.ok(once.includes("implementation 'x:y:1'"));
});
