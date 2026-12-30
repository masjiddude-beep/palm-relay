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
