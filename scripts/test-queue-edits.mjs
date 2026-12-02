// node scripts/test-queue-edits.mjs
import assert from 'node:assert/strict';
import { build } from 'esbuild';

const out = await build({ entryPoints: ['web/src/audio/queueEdits.ts'], bundle: true, format: 'esm', write: false });
const { queueInsert } = await import(`data:text/javascript,${encodeURIComponent(out.outputFiles[0].text)}`);

const t = id => ({ id });
const ids = state => [state.queue.map(item => item.id).join(''), state.queueIndex];
const base = { queue: [t('a'), t('b'), t('c')], queueIndex: 1 };

assert.deepEqual(ids(queueInsert(base, t('d'), 'next')), ['abdc', 1]);
assert.deepEqual(ids(queueInsert(base, t('d'), 'last')), ['abcd', 1]);
assert.deepEqual(ids(queueInsert(base, t('c'), 'next')), ['abc', 1]);
// Moving a song from before the playing one keeps the playing one current.
assert.deepEqual(ids(queueInsert(base, t('a'), 'next')), ['bac', 0]);
assert.deepEqual(ids(queueInsert(base, t('a'), 'last')), ['bca', 0]);
assert.deepEqual(ids(queueInsert(base, t('b'), 'next')), ['abc', 1]);
assert.deepEqual(ids(queueInsert({ queue: [], queueIndex: -1 }, t('a'), 'next')), ['a', -1]);
console.log('queue edits ok');
