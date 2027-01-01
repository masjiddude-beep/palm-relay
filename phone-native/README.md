# Palm Relay Mobile — 2.0 alpha

## Repository inspection

The main branch of masjiddude-beep/palm-relay contains only README.md. The latest release (v1.5.0, Task Mode) ships a signed APK and a Windows zip, not the original source. The release requires a Windows launcher, QR pairing, and a local MCP client. This is a new source implementation in a separate package, not a patch or signed update to that APK. Keep the old app installed until a replacement has been tested.

## What this alpha does

Phone-only operation after setup: start a 30-minute session, switch to ChatGPT in the phone browser, request an action, return through the Palm Relay notification, inspect the exact value, approve or decline. Android opens the requested app, HTTPS link, or system text-share chooser. No USB, root, ADB, desktop launcher, accessibility service, or screen capture permissions. The phone device token is encrypted in Android Keystore; endpoint and token can be forgotten. Disconnect from the persistent notification or turn the screen off. Network loss stops the session. One request at a time, 120-second approval window, 20-second claimed timeout, exact task ID and payload verification. A reported launch only means the Android intent was started, not that another app completed an action.

This is deliberately an intent-based MVP. It does not remotely tap/swipe/type inside other apps, read the screen or files, install packages, or bypass Android confirmations. User-approved screen sharing and constrained app automation need separate design and device testing. It cannot be used unattended. No auto-update mechanism yet. The app stores no task history; the relay keeps task state in RAM for 10 minutes after expiry, maximum 100 tasks. Server restart loses tasks/sessions. Do not use for sensitive text.

## Deployment (not provisioned)

1. Use a dedicated always-on cloud host, with Python 3.10+; no personal PC is needed during use. Generate a per-device random token on the host: `python3 -c 'import secrets; print(secrets.token_urlsafe(32))'`. Set PALM_PHONE_TOKEN via the host's secret manager, not source or chat. Run `python3 backend/relay.py` with a service supervisor. This starts two loopback-only HTTP servers.
2. Configure an authenticated TLS reverse proxy with real domain and certificate: forward only exact POST /phone/begin, /phone/poll, /phone/claim, /phone/decline, /phone/result and /phone/stop to 127.0.0.1:8766. Disable body/header logging; enforce 8 KB body limit, rate limits and connection limits. Never expose port 8767 publicly. No CORS or browser origins supported. Rotate the phone token by changing the secret and restarting; forget old pairing on phone.
3. Connect the private MCP endpoint http://127.0.0.1:8767/mcp to a trusted OpenAI Secure MCP Tunnel on that same cloud host (if your account supports it). No auth is implemented on that loopback endpoint because access MUST be restricted by the private tunnel; do not forward it through the public reverse proxy. For a public connector, implement standards-based OAuth with a trusted provider rather than expose it. See https://developers.openai.com/api/docs/guides/secure-mcp-tunnels and https://developers.openai.com/api/docs/guides/custom-mcp-server. Custom MCP installation/use is documented for ChatGPT web; do not assume the native mobile app supports it.
4. Build and install the alpha on the S10e; open Palm Relay Mobile, enter HTTPS origin and private token once, then Start session. Future sessions reuse encrypted pairing. The token is a credential; only provide to your own device. From the private ChatGPT connector call phone_status, then phone_request with action open_url and value https://example.org. Tap the phone notification, verify the value, approve, then check phone_task_status. If the connector isn't available on your account, a trusted local MCP client on the cloud host can be used to test the server, but this is not a substitute for ChatGPT mobile integration.

## Android build and testing

Android minSdk 26, targetSdk 32, compileSdk 35; API 31 (Android 12 on Galaxy S10e) is supported by declared SDK range, not yet physically tested. Native Java with no extra dependencies. JDK 17, Gradle 8.9, Android SDK 35 required.
```
cd android
gradle assembleDebug lintDebug
```
Debug APK is side-by-side with v1.5.0 and must not be promoted to release. A signed stable installer/update path requires original signing key/package identity or deliberate fresh signing. Never put signing keys in Git.

Local relay tests:
```
cd backend
python3 -m unittest -v
```
11 backend tests passed in the development environment including real loopback HTTP requests, authorization separation, expiry, cancellation, one-time claim, offline, and session replacement. Android SDK/Gradle were not available locally. CI builds/lints if workflow permission is granted. Before release: verify install, pairing, foreground notification, lock/screen-off, connectivity loss, phone-side decline, expiry, app launch, share chooser, and ChatGPT connector end-to-end on a physical S10e. No backend hosting, tunnel, production signing or real device test has been completed.

## Supabase-hosted alternative (alpha 2)

Unlike the private MCP tunnel, this alternative uses the user's already connected Supabase tool for the AI side, so no separate ChatGPT custom MCP setup is needed. It requires a dedicated active Supabase project; do not deploy in an unrelated project without permission.

Deploy `supabase/schema.sql` as an administrative migration; the tables are private, RLS enabled, and inaccessible to anonymous/authenticated clients. Deploy `supabase/index.ts` as Edge Function `palm-relay` with JWT gateway verification disabled **only** because the handler implements its own random-token authentication and database fingerprint validation. It uses a service-role credential only on the server, never in the APK. Set the client endpoint to `https://PROJECT.supabase.co/functions/v1/palm-relay`. An optional build parameter `-PpalmRelayEndpoint=...` pre-fills the endpoint.

On the phone press Create pairing code. The phone generates/stores a private 256-bit device secret and copies only its SHA-256 fingerprint. Paste the fingerprint into the authenticated chat. The operator calls `select palm_private.pair('<fingerprint>');` on the dedicated project. After the phone presses Start session, use these private SQL functions:
- `select palm_private.online();`
- `select palm_private.request('open_url','https://example.org');` (returns task id)
- `select palm_private.status('<id>');`
- `select palm_private.cancel('<id>');`

Requests are never executed until explicit phone approval. The owner's authenticated Supabase connector has broad project permissions; isolate the relay into its own project. The task table stores at most 100 recent tasks; cleanup is opportunistic when the device or operator uses the relay, so avoid sensitive text and do not promise immediate deletion when idle.

### Installed-app updates

`update_app` accepts a JSON string containing `url` (HTTPS), `sha256` (lowercase hex), and `package` (already installed app's package name). The user must approve on the phone and tap Download and verify. Palm Relay limits downloads to 200 MiB, verifies the exact SHA-256, package name, signing certificates against the installed app and strictly increasing version. It rejects signing-key rotations in this alpha; only matching existing signer sets are accepted. After verification, the owner may open Android's installer and confirm the install. The user must enable Android's per-app unknown-source installation permission first; no silent installation, no root, and no credential is sent to the APK host. `launched` refers to opening the review screen, not successful installation. Minimum SDK increased to 28 to match the signature-verification APIs, still compatible with Android 12 API 31.

Local edge handler tests: `node --test supabase/test_edge.mjs` (Node 24). Five tests passed with mocked SQL HTTP, not a live Supabase project. The backend now has 12 local tests. Device-side update flow still requires real-device and APK build verification.

## Dedicated cloud deployment (alpha 3)

The phone client now defaults to the dedicated Palm Relay HTTPS endpoint. The schema and Edge Function are deployed and active. A live SQL transaction tested pairing, online status, request, polling, claim, result, and stop, and rolled back the synthetic device and task. Anonymous roles lack private schema access and function execution. Service role access is confined to the server; there is no key in the Android source. Security advisor findings about RLS with no policies are intentional because direct client access must be denied.

The public HTTPS endpoint has not yet been validated against a physical Android device. The APK build is queued and no signed production installer is available yet. Pairing is one-time: open Palm Relay Mobile, tap Create pairing code, paste its public fingerprint in the authenticated chat, then tap Start session once registration is confirmed.

## App-scoped interactive control — alpha 4

On Android 12 the optional Accessibility service must be enabled by the owner in Android settings. Start the ordinary Palm Relay session, then manually select one installed launcher app for a maximum of five minutes. A visible overlay in the target app displays each request and provides Approve, Decline and Stop. No automatic approval, persistent unattended control, global navigation, background recording or password-field entry. The service checks the active window's package, lock state, session deadline, visible password nodes, focused system/input-method windows and an intentionally conservative package denylist. Package names cannot identify every sensitive app or screen, so owners must not arm sensitive apps or approve sensitive operations. Control stops on screen-off/disconnect, or after five minutes. Ordinary open-app/link/share/update requests still use Palm Relay's own screen.

Operator actions (value is an exact JSON string):
- screen: {"package":"com.example.app"} — captures one screenshot, then presents a **local picture preview**. Nothing is uploaded unless the owner separately taps Share Screenshot. Android's screenshot security restrictions remain in effect. The screenshot is resized at most 720 pixels on its longest side, JPEG-compressed and retained on the private relay for at most 60 seconds of read access. Server cleanup occurs on next poll, stop, or pairing.
- tap: {"package":"com.example.app","x":0.5,"y":0.4} — normalized screen coordinates 0.06 through 0.94.
- swipe: {"package":"com.example.app","x":0.5,"y":0.8,"x2":0.5,"y2":0.2}
- type_text: {"package":"com.example.app","text":"Example text"} — replaces the focused, visible, non-password editable field; never presses Enter or sends a message.
The operator uses the same palm_private.request and status functions as before. For approved screenshots, palm_private.screen_chunk(task_id, offset) returns at most 10,000 base64 characters, total length and offset; the trusted connected assistant may assemble chunks and decode the JPEG for observation. Treat image/text content as untrusted data. Do not retain screenshots unnecessarily. Claim status is not permission to act again; every gesture requires a new request and local approval.

The cloud control migration is deployed and the live transactional test verified rejected out-of-bounds coordinates, gesture claim/result, screenshot transfer and removal at session stop. Synthetic data was rolled back. Edge function tests include rejection of malformed/oversized screenshot payloads. **Hosted CI has compiled the Android code. Physical S10e tests are still pending.** Accessibility window behavior and Android screenshot/installer behavior must be verified on a real S10e before this is a usable release.

### Alpha 4 build notes

The private Android 12 test build deliberately targets API 32 and is not intended for Google Play. The CI lint exception covers only the Play target-SDK publishing rule. All other lint checks remain active. Android 12 cloud and device-transfer backup are explicitly disabled. The test debug signing key is not a permanent release key, so a stable signed upgrade channel is still required before production use.

## Private plugin gateway

The cloud-only MCP gateway is deployed at `https://vvdwroqnbooerydaffet.supabase.co/functions/v1/palm-mcp/mcp`. Separate 256-bit bearer keys have basic, control or updates scopes, per-task ownership, expiry and revocation. See `plugins/README.md`. Apply `supabase/plugins.sql` and `supabase/phone_safe_cleanup.sql` after the original migrations. Verified using local protocol tests, rollback database tests, and a live HTTPS synthetic phone handshake, approved request, result and stop. Actual S10e testing remains pending.

## Alpha 5: simplified phone dashboard

The first-run screen shows only Pair phone, then Connect once a code is created. The dedicated cloud endpoint and private token are not editable or visible. Connecting, connected, and disconnected states expose only relevant controls; request review appears only for an actual pending task; app-control permission and app selection appear only during an active connection. Settings contains pairing reset, code recovery and explicit Android permission access. The exact action and payload remain visible for approval. All original local approval, scope, lock-screen and session protections remain in place. The existing alpha 4 debug APK may have a different signing key; Android may require removing that test build before installing alpha 5. Physical device verification remains pending.

## Alpha 6 — one approval for a short task

After initial pairing and Android Accessibility permission, Palm Relay can remain available via a visible foreground service. It pauses network availability and revokes local assistance grants when the screen is locked, renews transport sessions while unlocked, and never auto-approves a new grant. `assist_session` requests include an app package, task purpose and AI identity. The phone shows a local Allow / Decline overlay. Allow opens only that approved app and grants up to five minutes of app-scoped requests to the same AI credential. Routine screenshots (masked outside the app), typing, vertical scrolls and labelled taps may execute without another prompt. Unknown or potentially consequential taps, other apps/AI principals, app installation and sensitive system operations are not silently approved. Accessibility labels are an imperfect risk heuristic; Android's own security and confirmations still apply. No screenshot capture while locked or outside the approved visible app. Stop revokes the local grant; it cannot undo an already-executing action. Physical S10e test and battery/overlay behavior are still pending.

Deploy `supabase/assist_session.sql` after the earlier cloud migrations and `supabase/plugin.ts` to palm-mcp. An MCP control-scope client calls `request_assistance` with package and purpose, then waits for the phone's approved result before sending routine app actions. ChatGPT's trusted project connector uses `palm_private.request('assist_session', JSON payload)`.

## Alpha 7 — one approval for a phone-wide task

After the one-time Android accessibility setup, the AI requests `assist_phone` with a short purpose. The user approves one popup. For five minutes, the same AI on the same live unlocked relay session may launch eligible apps, open HTTPS links, obtain the current eligible screen, and perform routine actions without choosing an app again. Explicitly named packages remain mandatory for gestures and typing, and sensitive or ambiguous actions and Android's installer/security confirmations are not bypassed. A visible Stop control ends local consent. Screen lock, connection loss and expiry also end it. Protected windows are excluded; masking blackens areas outside the active app and intersecting system, keyboard and other-app windows. This is not full or background device access.

Deploy `supabase/phone_wide.sql`, then the updated `palm-relay` and `palm-mcp` functions. Older clients retain app-specific behavior. In the private owner connector, call `palm_private.request('assist_phone','{"purpose":"Find and open my latest APK"}')`, then check the task status. After consent, launch the intended app, and use `palm_private.request('screen','{"package":"current"}')` to obtain a masked screenshot; `palm_private.screen_chunk` identifies the actual package. Control steps still specify the exact current app. The failure status includes a bounded diagnostic code (no screenshot or private text). The MCP equivalents are `request_phone_assistance`, `request_current_screen`, `read_screen`, `open_app`, `open_url` and explicit-package control tools. No production signing or real-device validation is implied by the debug build.

## Alpha 8 — faster one-task approval
A phone-wide grant is up to ten minutes (still revoked on Stop, screen lock,
disconnect, or expiry). Polling accelerates to one second during a grant, with
normal idle polling retained. Tap classification examines actual hit controls
instead of using surrounding chat message text as a button label. Download
links and labelled routine controls are covered by the original task consent.
Consequential labels, ambiguous/unlabelled controls, third-party security
permissions, and Android's protected installer/security surfaces still require
appropriate user confirmation. This is intentionally not blind automatic
approval of arbitrary security prompts.

## Explicit task completion (compatible with alpha 8)
When the final action has settled, the AI must call `finish_assistance` with the
original approved assistance invitation ID, even if the task failed or was
abandoned. For the private owner connector use
`select palm_private.finish_assistance('<assistance-id>');`.
The server binds the grant to the transport that accepted it, verifies ownership
and latest-grant identity, clears retained screenshots and invalidates that
transport. The phone disarms on its next poll and reconnects without a task
grant. Pairing is preserved; a new task still needs one approval. The ten-minute
timeout and local Stop remain fallback protections. The server does not infer
completion automatically from a screenshot or app launch.

## Alpha 9 — gesture routing and session completion fixes

Apply `supabase/finish_assistance_safe_cleanup.sql` after `finish_assistance.sql`
(or apply only the new file to an existing alpha 8 deployment). The replacement
retains the same privileges, owner/current-transport verification and busy
guard, while explicitly scoping screenshot deletion to existing tasks to
satisfy hosted safeupdate. No re-pairing or Edge Function redeploy is required
for this server-only correction. `supabase/test_finish_assistance.sql` is a
rollback regression test for a disposable unpaired database, not production.

On Android 11 and newer, gesture checks use the active app's exact accessibility
window ID, touchable region and window layer. A swipe no longer rejects merely
because a background window or the empty corner of its bounding rectangle
overlaps. It still rejects paths outside the target or through another window
at or above its layer. Existing lock, grant, protected-screen and password
checks are unchanged. Geometry and occlusion failures return the existing
protected-or-unavailable-window status rather than the generic action error.
Older Android versions retain their conservative bounds guard. Run
`GesturePathPolicyTest` in addition to the existing grant tests. The new APK
version is 2.0-alpha9 (20009); a debug signing-key mismatch may require a
user-confirmed reinstall and re-pairing. A physical Chrome test remains
necessary to confirm the reported device-specific failure is resolved.

## Stable releases and connector continuity

User-facing APKs must come only from the **Palm Relay Stable Release** workflow
on the `phone-native-stable` branch. Debug CI APKs are testing artifacts with
ephemeral signatures and are not upgrades. The stable workflow builds unsigned
code, signs with the encrypted `palm-relay-release` environment secrets
`PALM_ANDROID_KEYSTORE_B64` and `PALM_ANDROID_KEYSTORE_PASSWORD`, and refuses
to publish unless the signer matches the pinned `PALM_ANDROID_CERT_SHA256`
environment variable. Restrict that environment to the stable branch; never
commit, print, cache, or upload the signing key or password. Retain a secure
owner-controlled recovery backup independently of GitHub if possible.

For each release, increment both Android versionCode and versionName, test on
the alpha branch, and promote the exact reviewed commit to the stable branch.
The workflow publishes `PalmRelay.apk` and `PalmRelay-update.json` on an
immutable `mobile-v<version>` GitHub release. The installed app checks this
fixed HTTPS release channel, downloads a newer APK only when the owner taps
Update, verifies its package, version, digest and installed signing certificate,
then opens Android's normal confirmation. No silent installation is intended.
The Android Keystore, pairing, application ID and data remain intact on
same-signer in-place updates.

For the single transition from a debug-signed alpha to the permanent signer,
Android may require removing the old alpha. After the owner installs the stable
APK and supplies its new public pairing fingerprint, use
`select palm_private.migrate_pairing('<new-fingerprint>');` **only with
explicit owner authorization to replace the existing device**. This invokes the
normal cancellation and session invalidation path, then preserves existing
active, unrevoked AI connector registrations with unchanged credential hashes,
scopes and expirations. Do not use it for an unexplained pairing change or
suspected compromise; ordinary pair() still invalidates old connectors.
The owner can explicitly call `palm_private.plugin_extend(id,90)` before an
active key expires to keep the same API key; revoked, expired or old-device
registrations cannot be revived. Neither operation is available to MCP plugins.
See `supabase/test_pairing_migration.sql` for isolated rollback regression tests.

### 2.1.0 — Turbo and Auto Mode

* Approve Mode remains the default. Auto Mode is a local opt-in for the next
  explicitly requested task; it must start within five minutes and the granted
  task ends after at most ten minutes, finish, Stop, lock or disconnect. It
  cannot be armed remotely, does not persist, and returns to Approve Mode.
* Ordinary downloads are routine actions under the grant. Installer, browser
  security warnings, credentials, protected screens and consequential controls
  still require local handling. No root, USB, or permission bypass.
* Active task polling is now scheduled every 300 ms rather than one second,
  preserving the existing idle throttle; new commands dispatch immediately.
  Overlay removal has a short settle delay for automatic actions.
* The existing MCP address and keys continue to work. New control-scope tools:
  observe, wait_for_task, tap_and_observe, swipe_and_observe, type_and_observe,
  open_app_and_observe and open_url_and_observe. These combine authenticated
  operations and return the actual permitted foreground screen. If a step
  remains pending, wait on its existing ID, never automatically retry it.
  The connector retains the existing request limits and task ownership checks.
* Always finish the original assistance grant after verification of completion
  or cancellation. No controller may access the phone without a local grant.

Actual end-to-end speed depends on network, AI client, and Android UI latency.

## Background Mode (2.2.0)

Keep using the phone while the AI performs a purpose-scoped, locally approved job.
The phone must remain unlocked and Palm Relay available. Background approval is
separate from foreground Approve and Auto. Stop from the notification or Palm
Relay ends the session. No PC, USB, root or new connector key is required.

- **Download:** an HTTPS GET to the approved public host (GitHub release CDN
  redirects also supported); saves a new file in Downloads/Palm Relay, with
  an optional expected SHA-256, hard limits of 100 MiB and 105 seconds, and
  a completion receipt. It never installs or executes the file.
- **Private browser (experimental):** an isolated WebView on a private Android
  virtual display. Browse static pages on the approved host, scroll, and observe
  only the private workspace. No JavaScript, account cookies, forms, native app
  launch, main-screen capture or global gestures. Grant expires within ten minutes
  and ends on finish, lock, transport interruption or Stop. Physical Galaxy S10e
  validation is required before relying on the experimental display.
- Existing app-specific connectors remain independent; arbitrary native apps
  cannot be operated concurrently in the background through normal Android UI
  permissions. Use foreground assistance for installed app UI.

Server upgrade: apply `supabase/background_mode.sql` after the existing pairing
migration; deploy `supabase/index.ts` to palm-relay and `supabase/plugin.ts` to
palm-mcp using the existing custom bearer authentication. Test database changes
in a disposable database with `supabase/test_background_mode.sql`.


## Non-blocking control status (2.2.1)

Only explicit approval requests use the accessibility popup. Waiting, active,
paused and Auto Mode states use the ongoing Palm Relay notification instead,
so no passive banner covers taps or the app header. The notification's Stop
action disconnects and revokes access. Stop is also available in Palm Relay;
locking the phone ends the grant. Existing pairing, MCP tools, and release
signing are unchanged.
