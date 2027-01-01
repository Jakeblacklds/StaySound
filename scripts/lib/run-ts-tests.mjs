import { build } from 'esbuild';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';

/** Bundles a TypeScript test with esbuild and runs it with node:test. Only for modules free of React Native imports;
 * [stubs] replaces the ones that are not: the end of an import path → the module's source. */
export async function runTsTests(entry, label = 'tests', stubs = {}) {
    const directory = await mkdtemp(join(tmpdir(), `staysound-${label}-`));
    try {
        const outfile = join(directory, 'tests.cjs');
        await build({ entryPoints: [entry], bundle: true, platform: 'node', format: 'cjs', outfile, logLevel: 'warning',
            plugins: [{ name: 'stubs', setup(builder) {
                builder.onResolve({ filter: /.*/ }, ({ path }) => {
                    const key = Object.keys(stubs).find(end => path.endsWith(end));
                    return key ? { path: key, namespace: 'stub' } : undefined;
                });
                builder.onLoad({ filter: /.*/, namespace: 'stub' }, ({ path }) => ({ contents: stubs[path], loader: 'js' }));
            } }] });
        const result = spawnSync(process.execPath, ['--test', outfile], { stdio: 'inherit' });
        return result.status ?? 1;
    } finally {
        await rm(directory, { recursive: true, force: true });
    }
}
