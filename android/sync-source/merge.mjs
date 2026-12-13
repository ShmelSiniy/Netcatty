import { createConvergentSyncEnvelope, hydrateConvergentSyncEnvelope } from '../../domain/convergentSync/payload.ts';
import { applyConvergentMutations } from '../../domain/convergentSync/state.ts';
import { selectRegisterWinner } from '../../domain/convergentSync/register.ts';
import { jsonValuesEqual } from '../../domain/convergentSync/json.ts';

// Older Android WebViews lack these operations used by desktop serialization.
if (!Object.hasOwn) Object.hasOwn = (object, key) => Object.prototype.hasOwnProperty.call(object, key);
if (!Array.prototype.flatMap) {
  Object.defineProperty(Array.prototype, 'flatMap', {
    value(fn) { return [].concat(...this.map(fn)); },
  });
}
if (!Object.fromEntries) Object.fromEntries = entries => {
  const result = {};
  for (const [key, value] of entries) {
    Object.defineProperty(result, key, { value, enumerable: true, writable: true, configurable: true });
  }
  return result;
};
if (!String.prototype.replaceAll) {
  // Desktop uses literal strings for JSON pointer escaping.
  Object.defineProperty(String.prototype, 'replaceAll', {
    value(search, replacement) { return this.split(search).join(replacement); },
  });
}

function newHostId() {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  const hex = Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('');
  return hex.replace(/^(........)(....)(....)(....)(............)$/, '$1-$2-$3-$4-$5');
}

function endpoint(host, port, user) {
  return JSON.stringify([host.trim().toLowerCase().replace(/^\[(.*)\]$/, '$1'), port, user]);
}

function parsePayload(json) {
  const payload = JSON.parse(json, (_, value) => {
    if (typeof value === 'number' && (!Number.isFinite(value) ||
        (Number.isInteger(value) && !Number.isSafeInteger(value)))) {
      throw new Error('Vault number cannot be safely preserved');
    }
    return value;
  });
  if (!Array.isArray(payload?.hosts)) throw new Error('Missing vault hosts');
  return payload;
}

window.netcattyMergeVault = function (payloadJson, profilesJson, actorId) {
  if (typeof actorId !== 'string' ||
      !/^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/i.test(actorId)) {
    throw new Error('Invalid Android actor UUID');
  }
  const payload = parsePayload(payloadJson);
  const profiles = JSON.parse(profilesJson);
  if (!Array.isArray(profiles)) throw new Error('Invalid profile list');
  const ids = new Set();
  const endpoints = new Set();
  for (const host of payload.hosts) {
    if (typeof host?.id !== 'string' || !host.id || ids.has(host.id)) {
      throw new Error('Invalid desktop host ID');
    }
    ids.add(host.id);
    if (typeof host.hostname === 'string') {
      endpoints.add(endpoint(host.hostname, host.port ?? 22, host.username));
    }
  }

  const original = payload.convergentSync;
  const state = original === undefined ? null : hydrateConvergentSyncEnvelope(original, payload);
  // Reject future envelope extensions that the current desktop encoder would drop.
  if (state && !jsonValuesEqual(original, createConvergentSyncEnvelope(state, payload))) {
    throw new Error('Unsupported vault metadata');
  }

  const now = Date.now();
  const additions = [];
  for (const { host, port, user } of profiles) {
    if (typeof host !== 'string' || !/^[A-Za-z0-9._:%-]+$/.test(host) ||
        !Number.isInteger(port) || port < 1 || port > 65535 ||
        typeof user !== 'string' || !user.trim() || /[\x00-\x1f\x7f]/.test(user)) {
      throw new Error('Invalid SSH profile');
    }
    const key = endpoint(host, port, user);
    if (endpoints.has(key)) continue;
    endpoints.add(key);
    const id = newHostId();
    if (ids.has(id) || state?.collections.hosts?.entities[id]) throw new Error('Host ID collision');
    ids.add(id);
    additions.push({
      id, label: host, hostname: host, port, username: user, tags: [], os: 'linux',
      protocol: 'ssh', savePassword: false, createdAt: now,
    });
  }

  if (additions.length) {
    const last = payload.hosts[payload.hosts.length - 1];
    payload.syncedAt = now;
    payload.hosts.push(...additions);
    if (state) {
      // Deleted hosts can leave gaps, so an array index is not a safe position.
      const previous = last ? selectRegisterWinner(state.collections.hosts.entities[last.id].position)?.value : -1;
      if (typeof previous !== 'number' && typeof previous !== 'string') {
        throw new Error('Cannot append after an unordered desktop host');
      }
      const mutations = additions.map((value, i) => ({
        kind: 'entity-upsert', collection: 'hosts', entityId: value.id, value,
        position: typeof previous === 'string' ? previous + '~' + String(i).padStart(10, '0') : previous + i + 1,
      }));
      const updated = applyConvergentMutations(state, actorId, mutations, now);
      // The desktop encoder also checks the entire snapshot against the new state.
      payload.convergentSync = createConvergentSyncEnvelope(updated, payload);
    }
  }
  return JSON.stringify({ payload, added: additions.length });
};
