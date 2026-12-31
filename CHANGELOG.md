# Changelog

All notable changes to the WatchTalk Wear OS app are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Security

- Wave 4.1 audit fix-all + wrist approvals: tile/Assist/voice intents only
  open the app (mic starts on an in-app tap only, `FLAG_SECURE`); cleartext
  mesh/CGNAT suffixes refused in URL validation and the debug network
  security config (loopback only, `wss://`/`https://` elsewhere; userinfo,
  query and fragment rejected, pairing URL strips credentials); prefill
  secrets are debug-build only and release `BuildConfig` is empty; release
  builds never debug-sign (unsigned without a keystore, tag builds already
  require one upstream).
- Voice-approvable approval kinds are allowlisted client-side and decisions
  require a queued, unexpired item; passkey-required approvals can be
  rejected from the wrist (Reject chip beside Dismiss), unknown ids send
  nothing, and a failed socket send unlocks the banner with feedback.
- Redirects disabled on both OkHttp clients; 16 MB response cap, approval
  queue cap 20, 64 KB binary-frame cap, WAV size/duration/sample-rate caps;
  re-pair clears an absent route's old credentials; notification visibility
  private and the tile no longer shows the paired user; `SecretStore` binds
  ciphertext to the key name (AAD, legacy values re-encrypted) and surfaces
  write failures; `CHANGE_NETWORK_STATE` removed; call wakelock 10 minutes.

## [0.3.0] - 2026-12-27

### Added

- Phase 8.1 Wear OS Complete Polish & Wrist Cockpit:
  - **Eluvix Glance Tile** (`WatchTalkTileService` with ProtoLayout `PrimaryLayout`): shows `@user`, Cluster Shield status, pending tap count, next commitment, and 1-tap `Talk` / `Pair Watch` chip with 5-minute freshness and automatic refresh on updates/unpair.
  - **`OngoingActivity` watch-face chip** and optional **Approve** notification action (strictly when `voiceApprovable == true`) inside `CallForegroundService`.
  - **`RANGED_VALUE` complication** support in `WatchTalkComplicationService` (`100` green / `50` amber / `15` red / `0` unpaired) backed by reactive `ComplicationSnapshotStore.snapshot`.
  - **Wrist haptics** (`WristHaptics` / `AndroidWristHaptics`) with API 30 `Vibrator` and API 31+ `VibratorManager` support for call connect, approval staging (double-tick vs triple-pulse), decision tap, and result.
  - **FIFO staged-approval queue** in `SessionController` with expiry pruning, duplicate-tap suppression (`decidingApprovalIds` + 12 s timeout unlock), 3 s result feedback pill, `"1 of N"` queue count badge, and local dismissal for phone-only Passkey notices.
  - **Round-bezel UX polish:** rotary-scrollable `ScalingLazyColumn` + `PositionIndicator` in `CallScreen`, idle Eluvix HUD card, 1-tap `Pair Pixel Watch` button when unconfigured, `ABC-DEF` pairing code formatting/normalization, and **Unpair Watch** confirmation `Alert` dialog in `SettingsScreen`.
  - **Network security policy** (`res/xml/network_security_config.xml`): HTTPS/WSS by default, trusts system + user-installed private CAs, allows cleartext strictly on loopback and mesh hosts (`localhost`, `127.0.0.1`, `10.0.2.2`, `*.ts.net`, `*.mesh`, `*.local`).
  - **GitHub Actions CI** (`.github/workflows/ci.yml`) running `lintDebug`, `testDebugUnitTest`, and `assembleDebug` on JDK 17 with test report and debug APK artifacts.
- Phase 8 Eluvix WatchTalk integration: `approval.staged` / `approval.result` / `complications.update` wire frames and `approval.decide` wrist decisions, with an in-call staged-approval banner (Approve/Reject pills for voice-approvable kinds, amber "Passkey tap on phone" badge with no approve button otherwise).
- `GET /complications` client (camelCase and snake_case tolerant) with a persisted complication snapshot; `SHORT_TEXT`/`LONG_TEXT` complications now render cluster shield, pending-approval count, and next commitment (300 s update period), refreshed on idle, from the status monitor, and mid-call. Unpairing, clearing, or switching tenants purges the cached snapshot.

### Fixed

- `ServerConfiguration.buildPairingUrl` now accepts `http://` / `ws://` URLs targeting mesh hosts (`*.ts.net`, `*.mesh`, `*.local`, `100.64.0.0/10`), matching `isAllowed(uri)`.

## [0.2.0] - 2026-12-07

### Added

- Eluvix Switchyard routing tier selector under **Settings > Agent > Routing Tier** (`auto`, `eluvix/fast-local`, `eluvix/code-specialist`, `eluvix/heavy-reasoning`, `eluvix/frontier-verified`), persisted locally and sent via `session.start` `options.tier`.
- Live active-call sovereign routing badge displaying `Local · $0.00` or `Cloud · <model>` from server `agent.route` control events, plus capability sync from `GET /voices`.
- 1-step VoxNexus Watch Pairing (`Settings > Pair Watch > Pair with Code`) redeeming a 6-character code (`POST /pair`) to provision both Headscale Mesh and Axonwall WAN Edge routes directly into Keystore.
- Headscale mesh socket routing (`100.64.0.0/10`, `*.ts.net`, `*.mesh`, `*.local`) preferring the paired phone's VPN proxy before direct Wi-Fi fallback.

## [0.1.0] - 2026-12-07

### Added

- Standalone Wear OS app for low-latency, interruptible voice conversations over WatchTalk wire protocol v1 (`pcm_s16le` and 20 ms `opus`).
- Full-duplex audio engine (`VOICE_COMMUNICATION` with hardware acoustic echo cancellation and instant `playback.clear` barge-in), foreground call service, and session auto-reconnect.
- On-watch Tailscale and Cloudflare Tunnel route settings backed by Android Keystore encryption, paired-phone keyboard `RemoteInput`, voice picker with WAV previews, cached acknowledgment and opening clips, voicemail playback/callbacks, and watch-face complication.

[Unreleased]: https://github.com/CollierKing/watchtalk/compare/wearos/v0.2.0...main
[0.2.0]: https://github.com/CollierKing/watchtalk/releases/tag/wearos/v0.2.0
