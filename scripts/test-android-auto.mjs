import { build } from 'esbuild';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { spawnSync } from 'node:child_process';
const directory = await mkdtemp(join(tmpdir(), 'staysound-auto-tests-'));
try {
    const outfile = join(directory, 'tests.cjs');
    await build({
        entryPoints: ['scripts/tests/android-auto.test.ts'], bundle: true, platform: 'node', format: 'cjs', outfile,
        plugins: [{ name: 'android-auto-runtime', setup(builder) {
            builder.onResolve({ filter: /^(react-native|.*\/(libraryStore|playerStore|metadataService|trackPlayerService))$/ }, () =>
                ({ path: resolve('scripts/tests/fixtures/android-auto-mocks.ts') }));
        } }],
    });
    process.exitCode = spawnSync(process.execPath, ['--test', outfile], { stdio: 'inherit' }).status ?? 1;
} finally { await rm(directory, { recursive: true, force: true }); }
