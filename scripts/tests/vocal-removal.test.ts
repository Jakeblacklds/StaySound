import test from 'node:test';
import assert from 'node:assert/strict';
import { VocalRemoval, type VocalRemovalBackend } from '../../web/src/karaoke/vocalRemoval';

const wait = (ms: number) => new Promise(resolve => setTimeout(resolve, ms));

function fakeBackend(installed: boolean) {
  const calls: string[] = [];
  const listeners = new Set<(event: any) => void>();
  const finish = new Map<string, { resolve: (stems: any) => void; reject: (error: Error) => void }>();
  const backend: VocalRemovalBackend = {
    ready: async () => installed,
    install: async () => { calls.push('install'); },
    separate: path => {
      calls.push(path);
      return new Promise((resolve, reject) => finish.set(path, { resolve, reject }));
    },
    listen: async listener => { listeners.add(listener); return () => listeners.delete(listener); },
  };
  const emit = (stage: string, progress: number) => listeners.forEach(listener => listener({ stage, progress, detail: '' }));
  return { backend, calls, emit, finish };
}

test('separates one song at a time, reports its progress and keeps the result', async () => {
  const { backend, calls, emit, finish } = fakeBackend(true);
  const removal = new VocalRemoval(backend);
  removal.start('a');
  removal.start('a');
  removal.start('b');
  await wait(5);
  assert.deepEqual(calls, ['a']);
  emit('separation', 0.5);
  emit('transcription', 0.9);
  emit('separation', 0.3);
  assert.deepEqual(removal.get('a'), { status: 'running', progress: 0.5 });
  assert.deepEqual(removal.get('b'), { status: 'running', progress: 0 });
  finish.get('a')!.resolve({ model: 'x' });
  await wait(5);
  assert.equal(removal.get('a').status, 'ready');
  assert.deepEqual(calls, ['a', 'b']);
});

test('a failure does not block the next song and can be retried', async () => {
  const { backend, calls, finish } = fakeBackend(false);
  const removal = new VocalRemoval(backend);
  removal.start('a');
  await wait(5);
  assert.deepEqual(calls, ['install', 'a']);
  finish.get('a')!.reject(new Error('sin espacio'));
  await wait(5);
  assert.deepEqual(removal.get('a'), { status: 'failed', reason: 'sin espacio' });
  removal.start('a');
  await wait(5);
  finish.get('a')!.resolve({ model: 'x' });
  await wait(5);
  assert.equal(removal.get('a').status, 'ready');
});
