# WatchTalk Wear OS v0.3.0 Specification

Standalone Wear OS 3+ (`minSdk = 30`, `targetSdk = 35`) voice client speaking WatchTalk wire protocol v1 directly to the WatchTalk server without a companion phone app.

## Core Invariants

### 1. Wire Protocol v1 & Full-Duplex 20 ms Opus Audio
- Protocol constant `WireProtocol.VERSION = 1` with `MAX_TEXT_BYTE_COUNT = 16_384` UTF-8 bytes; oversized frames raise `DecodingException.TooLarge` (close code `1009`).
- Binary audio frames carry headerless mono audio:
  - Uplink (`WireAudioFormat.UPLINK`): `16_000` Hz, `1` channel, `20` ms default frame (`100` ms max frame).
  - Downlink (`WireAudioFormat.DOWNLINK`): `24_000` Hz, `1` channel, `20` ms default frame (`100` ms max frame).
- `session.start` offers `opus` in `options.audio_codecs` and falls back to `pcm_s16le` if the server negotiates PCM.
- Mid-call `playback.clear` flushes downlink `AudioTrack` immediately for barge-in.

### 2. Keystore Dual Credentials (`TAILNET` / `TUNNEL`)
- `KeystoreSecretStore` encrypts bearer tokens and Cloudflare Access service tokens using `AndroidKeyStore` alias `watchtalk_secrets_aes256`, `AES/GCM/NoPadding`, `256`-bit key, and `128`-bit GCM tag stored as `<ivB64>:<encB64>`.
- `ServerRoute` defines two isolated profiles:
  - `TAILNET` (`usesAccess = false`): Headscale/Tailscale route (`*.ts.net`, `*.mesh`, `*.local`, `100.64.0.0/10`).
  - `TUNNEL` (`usesAccess = true`): Cloudflare Tunnel route attaching `CF-Access-Client-Id` and `CF-Access-Client-Secret`.
- `ServerConfiguration.isAllowed` permits `wss://` unconditionally and restricts cleartext `ws://` strictly to loopback (`localhost`, `127.0.0.1`, `::1`, `[::1]`, `10.0.2.2`) and mesh hosts.
- `toString()` on `ServerConfiguration`, `RouteDetails`, and `AccessServiceToken` always returns `<redacted>`.

### 3. FIFO `StagedApproval` Queue & `NEVER_VOICE_KINDS` Escalation
- `SessionController` stores mid-call `approval.staged` messages in a FIFO queue (`_stagedApprovals`) with expiry pruning via ISO-8601 `expires_at` comparison.
- Items with `voiceApprovable = true` render one-tap Approve/Reject controls; rapid duplicate taps are locked in `decidingApprovalIds` for `APPROVAL_DECISION_TIMEOUT_MS = 12_000L` (12 seconds) before automatic unlock.
- `NEVER_VOICE_KINDS` (`voiceApprovable = false`) are refused client-side in `decideApproval`, never expose a notification Approve action in `CallForegroundService`, and expose only local `dismissPasskeyNotice` for phone Passkey escalation.

### 4. ProtoLayout Glance Tile & Complications
- `WatchTalkTileService` renders a pure `buildEluvixTileLayout` ProtoLayout card with `FRESHNESS_INTERVAL_MS = 300_000L` and `FETCH_TIMEOUT_MS = 2_500L`, showing `@user`, Cluster Shield status (`SHIELD OK`, `SHIELD WARN`, `SHIELD ALERT`), pending tap count, next commitment, and a primary `Talk` (paired) or `Pair Watch` (unpaired) chip.
- `WatchTalkComplicationService` refreshes `GET /complications` within `2_500` ms, falling back to `ComplicationSnapshotStore`, and serves:
  - `SHORT_TEXT`: `"Talk"` when unpaired; title `OK`/`WARN`/`ALRT` and `"<N> tap"` or `shortText` when paired.
  - `LONG_TEXT`: title `"Eluvix · <SHIELD>"` and `nextCommitment` (or `"All clear"` / `"Tap to talk to Eluvix"`).
  - `RANGED_VALUE`: `0..100` gauge mapped to `100` (green/ok), `50` (amber/warn), `15` (red/alert), `0` (unpaired).
  - `MONOCHROMATIC_IMAGE` and `SMALL_IMAGE`.

## Worked Input/Output Examples

### Example 1: Decode Valid `approval.staged` Frame & Decide Approval
**Command / Input:**
```json
{"type":"approval.staged","protocol_version":1,"approval_id":"appr-42","kind":"reminder-complete","title":"Mark dentist done","voice_approvable":true,"expires_at":"2026-12-28T12:00:00Z"}
```
**Expected Output:**
`ServerMessage.decode` returns `ApprovalStaged(approvalId = "appr-42", kind = "reminder-complete", voiceApprovable = true)`. Calling `decideApproval("appr-42", true)` locks `"appr-42"` in `decidingApprovalIds` for `12_000` ms and emits:
```json
{"type":"approval.decide","protocol_version":1,"approval_id":"appr-42","decision":"approved"}
```

### Example 2: Unit Test Verification
**Command:**
```bash
./gradlew testDebugUnitTest --tests "com.watchtalk.wear.WireProtocolTest" --tests "com.watchtalk.wear.TileAndNetworkConfigTest"
```
**Expected Output:**
Exit code `0`; `WireProtocolTest` validates Wire v1 decoding, `MAX_TEXT_BYTE_COUNT` rejection, and `NEVER_VOICE_KINDS` handling; `TileAndNetworkConfigTest` validates ProtoLayout tile generation and mesh/cleartext URL rules.

## Edge & Error Cases
- **Invalid URL / incomplete Access pair:** `ServerConfiguration.load` returns `LoadError.INVALID_URL` for non-mesh `ws://` or non-TLS schemes, and `LoadError.INCOMPLETE_ACCESS_TOKEN` when only one Cloudflare Access header field is set.
- **Duplicate approval tap within 12 s:** Ignored while `approvalId in _decidingApprovalIds.value`; no second `approval.decide` frame is transmitted.
- **Passkey-only approval:** Calling `decideApproval` on `voiceApprovable = false` returns immediately without sending a frame or locking the ID.
- **Network timeout on complication/tile fetch:** Returns cached `ComplicationSnapshotStore` entry after `2_500` ms; unpaired watches return `null` snapshot so zero tenant data leaks to the watch face.

## Anti-Erosion & Module Boundaries
- **Protocol & codec seam:** `protocol/` (`WireAudioFormat.kt`, `WireMessages.kt`) contains zero Android `Context` dependencies for fast JVM testing.
- **Tile layout seam:** `buildEluvixTileLayout` is a pure ProtoLayout function separated from `WatchTalkTileService` lifecycle I/O.
- **Session vs UI seam:** `SessionController` owns FIFO queue, lock timers, and socket state; Compose screens (`ui/`) and `CallForegroundService` observe `StateFlow` only.
- **Modularity threshold:** Keep functions cohesive and `<= 80 lines` (target new helpers `<= 60 lines`); isolate Android Keystore I/O inside `KeystoreSecretStore`.
