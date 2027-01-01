import { runTsTests } from './lib/run-ts-tests.mjs';

process.exitCode = await runTsTests('scripts/tests/android-shell.test.ts', 'shell-tests', {
    // The Soulseek sheet drags in the download service and React Native; these tests never touch it.
    '/soulseekPromptStore': 'export const handleSoulseekPromptAction = async () => {};',
});
