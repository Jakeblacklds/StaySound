const { withAppBuildGradle } = require('expo/config-plugins');

/**
 * youtube-audio ships NewPipeExtractor, which uses Java 11+ library APIs; with minSdk 24 the app
 * module has to desugar them too (AGP refuses to build otherwise).
 */
const DESUGAR_DEPENDENCY = "coreLibraryDesugaring 'com.android.tools:desugar_jdk_libs_nio:2.1.5'";

function configureDesugaring(contents) {
  let next = contents;
  if (!next.includes('coreLibraryDesugaringEnabled')) {
    next = next.replace(/\nandroid\s*\{\n/, match => `${match}    compileOptions {\n        coreLibraryDesugaringEnabled true\n    }\n`);
  }
  if (!next.includes('desugar_jdk_libs')) {
    next = next.replace(/\ndependencies\s*\{\n/, match => `${match}    ${DESUGAR_DEPENDENCY}\n`);
  }
  return next;
}

module.exports = config => withAppBuildGradle(config, config => {
  if (config.modResults.language !== 'groovy') throw new Error('StaySound expects a Groovy app/build.gradle');
  config.modResults.contents = configureDesugaring(config.modResults.contents);
  return config;
});
module.exports.configureDesugaring = configureDesugaring;
