# Android / Windows feature parity

## Product goal

Every user-facing capability available in Trickster Windows should have an Android equivalent wherever the Android platform can support it. Android must be useful as a standalone application, not merely a remote control for a Windows computer.

Keep GeckoView as the Android browser engine. Do not replace it with Android WebView. Windows remains Chromium/Patchright. Feature parity means equivalent user workflows and profile configuration semantics, not pretending the two engines expose identical fingerprints.

## Non-negotiable data safety

- Never delete, reset, migrate destructively, or overwrite existing profile data as part of a feature rollout.
- Preserve existing Gecko profile directories, cookies, local storage, saved logins, bookmarks, history, and sessions.
- Make new storage additive and profile-scoped.
- Any import, restore, overwrite, or destructive action must be explicit, previewed, and confirmed.
- Keep Windows source and workflows unchanged unless a shared API contract requires a backward-compatible addition.

## Parity workstreams

### 1. Native browser foundation
- Multi-tab browsing with per-tab GeckoSession instances.
- Tab switcher, new tab, close tab, duplicate tab, and reopen recently closed tab.
- Persist tab URLs and selected tab per profile; restore after process death/relaunch.
- Downloads manager, download notifications, file chooser and upload support.
- Find in page, reader-friendly controls, desktop-site toggle, zoom, share, print/PDF where supported.
- Browser settings: homepage, search engine, default zoom, JavaScript/site permissions, pop-ups, cookies, tracking protection, clear site data.
- Better navigation controls, loading/error/retry states, and external-app handling.

### 2. Profile management
- Create one or many profiles on Android.
- Clone profile configuration without copying another profile's cookies or passwords by default.
- Rename, group, archive/recycle, restore and delete profiles with explicit confirmation.
- Edit start URL, locale, timezone, geolocation, device class, user agent and proxy.
- Bulk select, bulk group, bulk proxy assignment, and batch open/close.
- Profile import/export with validation and conflict-safe restore.

### 3. Fingerprint configuration
- Provide a mobile fingerprint editor using the same canonical profile fields as Windows.
- Port the profile-pool/device-template definitions into a shared, versioned data format.
- Validate internally consistent device bundles before saving.
- Expose fingerprint preview and diagnostic checks.
- Keep engine-specific capability indicators visible. GeckoView cannot be assumed to reproduce Chromium/Patchright behaviour; never claim identical fingerprints or undetectability without engine-level implementation and testing.

### 4. Proxy and network
- Full per-profile proxy editor including protocol, host, port, username and password.
- Proxy test, connection status and safe credential handling.
- Bulk proxy assignment and proxy validation.
- Show unsupported proxy modes rather than silently falling back.

### 5. Extensions and protection
- Extension catalogue and per-profile enable/disable controls.
- Install/update/remove supported Gecko WebExtensions.
- Extension permissions and compatibility reporting.
- Keep required safety/filter extensions protected and report load failures.
- Do not assume Chromium extensions can run unchanged on GeckoView.

### 6. Automation and scheduling
- Android-native automation builder for navigation, waits, scrolling, clicks, typing and sequences.
- Timed plans, recurring schedules, queues, pause/resume/cancel, logs and notifications.
- Android-local automation for phone profiles; remote Windows/cloud execution remains an additional target, not a prerequisite.
- Clearly disclose Android background-execution limits and require foreground service/notification where needed.

### 7. Health, backup and sync
- Profile health checks and actionable diagnostics.
- Backup one/all profiles, inspect backup contents, restore with conflict preview.
- Sync profile configuration and supported browser data with conflict resolution.
- Explicitly distinguish cookie transfer from continuous bidirectional browser-state sync.
- Never silently overwrite newer local data with older cloud data.

### 8. Team, clients and devices
- Maintain existing Android client/team/computer functionality.
- Add equivalent role-aware management and audit history where Windows has it.
- Keep remote device actions available, but make core profile/browser tasks native on Android where feasible.

## Delivery order

1. Browser tabs and crash-safe tab restoration.
2. Browser controls, downloads, find-in-page and settings.
3. Native profile create/clone/edit/group/archive workflows.
4. Full proxy editor, tests and bulk tools.
5. Fingerprint editor and validated device templates.
6. Extension management and compatibility reporting.
7. Native automation builder and timed scheduler.
8. Backup/restore, sync conflict handling, health diagnostics and remaining administration parity.


### 9. Cross-platform device and browser emulation catalogue
- Build a shared, versioned catalogue of realistic device profiles that both Android and Windows can browse and select.
- Include phone, tablet, desktop and laptop classes, with manufacturer/model families and coherent screen size, resolution, pixel ratio, touch, memory and CPU-core metadata where supported.
- Include Android OS release families and Windows release families, plus iOS/iPadOS and macOS profile presets only where the active browser engine can represent the relevant signals honestly.
- Include browser families and version presets (Chromium/Chrome, Edge, Firefox and GeckoView runtime versions) with explicit engine/version compatibility. Do not let a profile claim a browser version that the engine is not actually running.
- Offer searchable categories, favourites, filters, profile preview, random selection from a compatible pool, and bulk assignment with a review step.
- Keep linked signals coherent: OS, browser engine/version, user agent, platform, screen metrics, touch capability, locale, timezone, language and graphics capabilities. Flag combinations that cannot be represented or verified.
- Show per-signal support status: supported, approximated, unsupported, or runtime-controlled. Never label a preset as a full emulator when it only changes a subset of browser-exposed values.
- Add a compatibility matrix so a user can see which presets are usable on Android GeckoView versus Windows Chromium/Patchright before applying them.
- Keep templates separate from live profile data. Updating the catalogue must not silently rewrite existing profiles; users explicitly choose whether to apply a newer template.
- Add regression tests for template schema, consistency rules, engine capability mapping and version compatibility.

## Device emulation terminology and limits

“Device emulation” in Trickster means a browser profile that configures the device and browser characteristics exposed to websites. It does not mean that Android can run a full Windows/iOS operating system virtual machine, or that a browser can reproduce every physical device signal. Android GeckoView and Windows Chromium/Patchright have different capabilities and version lifecycles. The UI must disclose these differences and must not promise identical fingerprints across engines.

## Definition of done for each feature

- Implemented in Android UI and underlying logic; not just a remote command unless the capability inherently requires another device.
- Uses profile-scoped storage and preserves existing profile data.
- Has error, empty, loading and offline states.
- Includes tests for core logic and a successful Android CI build.
- Verified on an Android device/emulator before describing it as device-tested.
- Windows behaviour and Windows build remain unchanged.
