# Palm Relay — private AI connectors
Cloud-native and compatible with the existing alpha 4 APK. No new APK, PC, USB, local bridge or proxy for remote HTTP clients.

1. Pair the phone in the Palm Relay chat first.
2. Generate a separate key for each AI using local create-key.html (browser must support Web Crypto for local files) or python3 create_key.py. Keep the key private; send only the public fingerprint to your trusted Palm Relay chat with the name and desired scope.
3. Owner registers through the connected Supabase project: `select palm_private.plugin_register('AI name','<fingerprint>','basic',30);`. Set duration 1–90 days.
4. Add private Streamable HTTP MCP server named Palm Relay at https://vvdwroqnbooerydaffet.supabase.co/functions/v1/palm-mcp/mcp. Select Bearer/API key authentication and enter the secret only in the client's secure credentials field. Never use no-auth mode or publish the credential.
5. Discover tools; start phone session; request a benign HTTPS link, approve on phone, check task_status.

Scopes: basic (status, URL, installed-app launch, share chooser, own task status/cancel); control (basic plus app-scoped screenshot, tap, swipe, type); updates (basic plus verified APK update but no screen control). One request at a time, time-limited session, local approval per action. Screenshot requires separate preview approval; only requesting AI may access for 60 seconds.

ChatGPT: Plugins > + > Add custom MCP server. Use bearer/API-key authentication if your surface offers it. Your existing authenticated Supabase tool is an alternative for this chat. The portable manifest supports private bearer authentication, not public plugin submission. Actual ChatGPT plugin registration and individual third-party client compatibility are unverified; OAuth-only clients require a future OAuth integration.

Codex user-local settings:
```toml
[mcp_servers.palm_relay]
url = "https://vvdwroqnbooerydaffet.supabase.co/functions/v1/palm-mcp/mcp"
bearer_token_env_var = "PALM_RELAY_TOKEN"
```
Keep PALM_RELAY_TOKEN in a secure local environment. Other MCP-compatible clients may accept a custom Authorization: Bearer header; do not assume all Claude/Gemini/mobile surfaces support it.

Owner management: `select palm_private.plugin_list();` and `select palm_private.plugin_revoke('<plugin UUID>');`. Revocation cancels pending actions and removes retained screenshots, but cannot recall a previously approved in-flight Android action. Re-pairing a different device invalidates prior keys. Existing APK approval UI does not display the plugin's name; it does display exact action and payload. No sensitive apps, credentials, hidden actions, or background screen access.

Testing: 10 protocol tests, live database scope/ownership/approval/revocation transaction, and a complete live HTTPS synthetic phone cycle passed. Physical phone test pending.

### Alpha 6 phone assistance
Use `request_assistance` with `package` and `purpose` before using app-control tools. The owner receives a popup and can approve an app-specific five-minute local grant. Routine app-scoped screen/tap/scroll/type requests may then proceed without another popup. Sensitive/unclear taps and actions outside the grant require separate local approval. The app stays available while unlocked if the owner enabled availability; locking revokes the local grant. Android Accessibility must be enabled once. This connection requires the alpha 6 APK; physical device testing is pending.

### Alpha 7 phone-wide assistance
Prefer `request_phone_assistance({purpose})` for a multi-app task. The device grants the requesting AI a five-minute session after one approval. `open_app` and `open_url` can then switch permitted apps without another permission request. Use `request_current_screen({})` and `read_screen({id})` to identify the current eligible app; the image response includes its package. Keep exact package identifiers on tap, swipe and type requests. Pause at protected or sensitive windows and follow Android/user confirmations. Scope is control only; grant ends immediately on Stop, lock, disconnect, or expiry. The app-specific tool remains available for narrower tasks.

## End task
After the final action completes, call `finish_assistance({"id":"<original assistance task ID>"})`.
Call it on success, abandonment or failure. If the relay reports pending work,
settle or cancel it before finishing. This revokes the active grant and leaves the
phone paired for a new request; it is not a phone-wide permanent disconnect.

### Background jobs (MCP 1.4, Android 2.2.0)

The same MCP URL and existing control-scoped key work. Start a new AI chat if
tool discovery is cached. Do not send an installation/foreground task to the
background browser. Use `request_background_download` with the user-approved
purpose, public HTTPS URL, filename, and optional SHA-256. Wait for approval and
poll task_status; launched means the file has been saved, not installed.
The receipt provides the actual filename, length and digest.

Use `request_background_browser` for the experimental private static browser.
After the user's explicit approval, use `background_navigate`,
`background_scroll`, and `background_observe` / `read_screen` sequentially.
Wait for each action to complete; the first viewport may take a few seconds.
Only approved host GET requests are supported; no credentials, forms, scripts,
or foreground app controls. Call `finish_assistance` with the invitation ID
when done. If a page fails or the device does not support the isolated display,
report this rather than silently using foreground control. No changes to the AI
connector configuration are necessary.
