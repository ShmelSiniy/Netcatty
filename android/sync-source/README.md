# Android vault merge asset

Run these commands from the repository root with the desktop dependencies installed.
The build uses esbuild 0.27.2 from the root lockfile. Set `ESBUILD` to an absolute
binary path to use a standalone installation.

```sh
./android/sync-source/bundle.sh
./android/sync-source/check.sh
./android/sync-source/check-crypto.sh
```

Commit the generated `android/app/src/main/assets/vault-sync/merge.js` when
changing this source or the imported desktop sync routines. The tests execute
the bundled script in an isolated JavaScript context and verify the resulting
snapshots with the desktop TypeScript code.

The bundle script also exports the desktop terminal palettes to the Android
terminal assets. The crypto check round-trips both vault schemas through the
desktop WebCrypto code and the Java implementation, then exercises Drive's
conditional-write handling against a simulated HTTP service.

The offline asset exposes one synchronous function,
`window.netcattyMergeVault(payloadJson, profilesJson, actorId)`. Supply a decrypted
desktop snapshot, a JSON array of `{host, port, user}` profiles and the Android
installation's UUIDv4. It returns a JSON string containing the complete
`payload` object and integer `added`. Errors abort the merge. Leave the remote
file untouched on failure or when `added` is zero.

The native caller checks the outer file schema, handles encryption and controls
conditional writes. The script only appends missing endpoints. It preserves
opaque data and uses desktop mutations and envelope validation for v2. It
declines updates if a desktop envelope cannot round-trip or host order cannot
be preserved. Only load this page in an isolated WebView with network access
disabled. Keep decrypted snapshots and errors out of logs.
