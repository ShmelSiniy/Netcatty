import { execFileSync } from 'node:child_process';
import assert from 'node:assert/strict';
import test from 'node:test';
import { encryptPayload, decryptPayload } from '../../infrastructure/services/EncryptionService.ts';
import { createConvergentSyncStateFromPayload, withConvergentSyncEnvelope } from '../../domain/convergentSync/payload.ts';

const password = 'P\u00e4ss\u{1f98a}';
const snapshot = {
  hosts: [
    { id: 'one', hostname: 'example.org', username: 'alice', password: 'hidden', port: 2200 },
    { id: 'two', protocol: 'serial', hostname: 'skipped' },
  ],
  snippets: [], keys: [], customGroups: [], syncedAt: 123,
  settings: { terminalFontSize: 14, terminalSettings: { cursorShape: 'bar' } },
};
const state = createConvergentSyncStateFromPayload(snapshot, 'desktop', 123);
for (const payload of [snapshot, withConvergentSyncEnvelope(state, { syncedAt: 123 })]) {
  test('desktop to Java and back, schema ' + (payload.convergentSync?.schemaVersion ?? 1), async () => {
    const file = await encryptPayload(payload, password, 'pc', 'pc', 'v1', 3);
    const result = JSON.parse(execFileSync('java', ['io.github.shmelsiniy.netcatty.android.DesktopVaultCheck'], {
      input: JSON.stringify(file), encoding: 'utf8',
    }));
    assert.deepEqual(await decryptPayload(result, password), payload);
    assert.equal(result.meta.version, 5);
    assert.notEqual(result.meta.iv, file.meta.iv);
    assert.notEqual(result.meta.salt, file.meta.salt);
  });
}
