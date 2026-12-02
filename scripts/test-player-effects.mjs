import { runTsTests } from './lib/run-ts-tests.mjs';

process.exitCode = await runTsTests('scripts/tests/player-effects.test.ts', 'player-effects-tests');
