import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { webcrypto, randomUUID } from 'node:crypto';
import { runInNewContext } from 'node:vm';
import {
  createConvergentSyncStateFromPayload, validateConvergentSyncPayload, withConvergentSyncEnvelope,
} from '../../domain/convergentSync/payload.ts';
import { applyConvergentMutations, mergeConvergentSyncStates } from '../../domain/convergentSync/state.ts';

// Run the checked-in WebView asset in a separate realm with older JS builtins.
const window = {};
runInNewContext(`
  delete Object.fromEntries;
  delete Object.hasOwn;
  delete String.prototype.replaceAll;
  delete Array.prototype.flatMap;
  ${readFileSync('../app/src/main/assets/vault-sync/merge.js', 'utf8')}
`, { window, crypto: webcrypto });
const actor = randomUUID();
const profile = { host: 'server.example', port: 2222, user: 'alice', password: 'never-copy' };
const merge = (payload, profiles = [profile], id = actor) =>
  JSON.parse(window.netcattyMergeVault(JSON.stringify(payload), JSON.stringify(profiles), id));
const desktopHost = {
  id: 'legacy-id', label: 'Existing', hostname: 'example.com', username: 'admin',
  password: 'opaque', tags: ['prod'], os: 'linux',
};
const vault = {
  hosts: [desktopHost], keys: [{ id: 'key-1', privateKey: 'secret' }],
  snippets: [], customGroups: ['test'], settings: { 'a/b~': { theme: 'dark' } }, syncedAt: 1,
};
const sidecars = {
  pluginSidecars: { version: 1, entries: [{ opaque: 'keep' }] },
  aiSessions: [{ id: 'session' }], futureData: { nested: [true] },
  syncMeta: { schemaVersion: 1, deletions: [{ id: 'deleted', entityType: 'hosts' }] },
};
test('v1 preserves all legacy fields, treats an omitted SSH port as 22, and never copies a password', () => {
  const snapshot = { ...vault, ...sidecars };
  const duplicate = { host: 'EXAMPLE.com', port: 22, user: 'admin' };
  const result = merge(snapshot, [duplicate, profile, profile]);
  assert.equal(result.added, 1);
  const added = result.payload.hosts[1];
  assert.match(added.id, /^[0-9a-f]{8}-(?:[0-9a-f]{4}-)4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  assert.equal(added.username, profile.user);
  assert.equal(added.password, undefined);
  assert.equal(added.savePassword, false);
  assert.deepEqual(result.payload, { ...snapshot, hosts: [desktopHost, added], syncedAt: added.createdAt });
  assert.deepEqual(merge(result.payload), { payload: result.payload, added: 0 });
});

test('desktop v2 hydrates Android output, retains tombstones, and merges concurrent edits', () => {
  const state = createConvergentSyncStateFromPayload({
    ...vault, hosts: [{ ...desktopHost, id: 'deleted' }, desktopHost],
  }, 'desktop', 1);
  const base = applyConvergentMutations(state, 'desktop', [
    { kind: 'entity-delete', collection: 'hosts', entityId: 'deleted' },
  ], 2);
  const snapshot = { ...withConvergentSyncEnvelope(base, { syncedAt: 2 }), ...sidecars };
  const { payload, added } = merge(snapshot);
  assert.equal(added, 1);
  const after = validateConvergentSyncPayload({ syncSchemaVersion: 2 }, payload);
  assert.ok(after.vector[actor] > 0);
  assert.deepEqual(after.collections.hosts.entities.deleted, base.collections.hosts.entities.deleted);
  assert.deepEqual(payload.hosts[0], snapshot.hosts[0]);
  for (const [k,v] of Object.entries(sidecars)) assert.deepEqual(payload[k], v);
  const concurrent = applyConvergentMutations(base, 'desktop', [
    { kind: 'entity-field-set', collection: 'hosts', entityId: desktopHost.id, field: 'label', value: 'Renamed' },
  ], 3);
  const merged = withConvergentSyncEnvelope(mergeConvergentSyncStates(concurrent, after), { syncedAt: 4 });
  assert.deepEqual(merged.hosts, [{ ...desktopHost, label: 'Renamed' }, payload.hosts[1]]);
  assert.deepEqual(merge(payload), { payload, added: 0 });
});

test('rejects invalid input and unsupported future metadata', () => {
  assert.throws(() => merge(vault, [profile], 'invalid'));
  assert.throws(() => merge(vault, [{ ...profile, port: 70000 }]));
  assert.throws(() => merge({ ...vault, convergentSync: null }));
  assert.throws(() => merge({ ...vault, convergentSync: { schemaVersion: 3 } }));
  const v2 = withConvergentSyncEnvelope(createConvergentSyncStateFromPayload(vault, 'desktop', 1), { syncedAt: 1 });
  v2.convergentSync.futureExtension = true;
  assert.throws(() => merge(v2));
});

test('empty v2 accepts multiple endpoints for the same host and ignores exact duplicates', () => {
  const snapshot = withConvergentSyncEnvelope(
    createConvergentSyncStateFromPayload({ ...vault, hosts: [] }, 'desktop', 1), { syncedAt: 1 });
  const result = merge(snapshot, [profile, { ...profile, user: 'bob' }, { ...profile, port: 22 }, profile]);
  assert.equal(result.added, 3);
  assert.deepEqual(result.payload.hosts.map(h => [h.username, h.port]), [
    ['alice', 2222], ['bob', 2222], ['alice', 22],
  ]);
  validateConvergentSyncPayload({ syncSchemaVersion: 2 }, result.payload);
});
