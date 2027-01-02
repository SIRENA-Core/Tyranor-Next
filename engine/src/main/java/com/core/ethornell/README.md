# Ethornell Android host

`EthornellActivity` is a fullscreen native game host, not an app management page.
It consumes `LaunchContract.LAUNCH_MODE_ETHORNELL`, `ROOT_URI` (identity), `PATH`
(absolute readable resource directory), `ETHORNELL_USER_DATA_DIR` (fixed game-local
writable directory), `ETHORNELL_NLS` (`auto` by default, or `gbk`/`utf8`/`big5`/`sjis`),
`ETHORNELL_TEXT_HIDPI` (boolean, default false), optional `ETHORNELL_FONT_PATH`
(imported private `files/fonts` file), and `UI_LANGUAGE_TAG` (host UI only).
Same payload re-entry resumes the current session; changed payloads are rejected.
`EthornellPaths.gameUserDataDir(resourceRoot)` defines the active user root:
`<canonical game directory>/savedata`. `validateGameUserDataDir` requires exact
absolute spelling and canonical destination, rejecting symlinks and aliases.
The host validates the root on entry and again before native creation. The native
policy permits only this fixed child as a nested user root; it excludes that tree
from ordinary resource reads. `userDataDir(filesDir, ROOT_URI)` remains the legacy
migration source and identity hashing contract, not the active write destination.
App save operations migrate legacy data without replacing existing target files;
removing a library entry retains game-local saves.

Upstream runtime implements hosted virtual roots and user-data read aliases, including
Sys81 generic Header loading, integer graph-text arguments, and the
modern Graph90:58 mismatched-bitmap transition handling. Local patches 0001–0003 and
0007–0014 retain the game-local save policy, shared-storage writer lock, BP frame
reuse, numeric host failure diagnostics, draw-time font-id fallback,
cached descriptor-scoped directory lookups, BCS label/extension parsing, UTF-8
translated BCS string pools (kept through the legacy Sys81:21 conversion),
differing-extent mode-1 sprite transitions, loose patch resource overrides
(bounded audio probing, streaming uncompressed `LooseFile` movies, consistent
corrupt-DSC fallback, and cache invalidation on `Sys80:36`/`Sys80:37` changes),
and store BP API profile caches as reserved metadata. The upstream Graph91:00
implementation sets the forced presentation flag for the Amachoco ABI.
Commercial-game slot save/readback and format compatibility require separate
acceptance.

The current bundled arm64-v8a runtime uses source revision `1bb0673`.
The provenance manifest records the exact library bytes and the applied patch chain.
Patch 0013 changes scenario encoding to ABI v2 and keeps all 15 exports. The JNI bridge reuses the same
Application global reference and checks its identity on subsequent creates.
Only `ETHORNELL_CONFIG_HIDPI_TEXT` (bit 3) is controlled by the HiDPI extra.
When executable and resource profiles are inconclusive, the runtime validates
`[game].api-set` against BP scripts. If unset, it uses automatic detection.
Manual selections override `[game].nls` in game-root `config.toml`.
Auto mode keeps that setting unless at least eight distinct quoted lines in a script identify a different encoding and account for more than 80% of its valid quoted lines. Without a setting, the same vote selects a script default. Mixed dialogue can override it. `[game].system_nls`
sets the code page for archive names and system strings. See the [runtime provenance](../../../../jniLibs/arm64-v8a/libethornell.provenance.json).

On 2026-12-02, an earlier build of the same day was exercised on Pixel_Tablet AVD,
Android 15/API 36, `emulator-5554`, using isolated package
`com.tyranor.next.ethornelltest`.
`EthornellPrivateActivityTest#closeFixtureNormallyAndReenterAfterAcknowledgedExit`
passed one test in 7.139 s, including two real Closed/destroy-ACK/process-exit/new-PID
rounds without test kills on the successful path. An earlier attempt was obstructed
by the emulator's system/System UI ANR dialog retaining window focus and therefore
`PAUSE_FOCUS`; choosing Wait cleared that environmental dialog before the pass. This
is not evidence that a product close bug was fixed. SJIS and GBK
`EthornellDeviceTest` runs each reported `OK (10 tests)`, meaning five core cases
passed and five were assumption-skipped: the skipped cases were the optional real
sample without `game_path` and four shared-storage/Sys80/OFD cases restricted to
`com.tyranor.next.startuptest` with `startup_test=true`. Skips are not passes.
`EthornellPauseDeviceTest` passed 3/3 in 3.655 s, covering only direct-JNI pause
reasons, clock/CANCEL, Surface and pixels. Real MotionEvent/Handler integration,
real menu/focus interleaving, touch feel and commercial-game compatibility were not
accepted in this round.

The December 2 library was then exercised on a Lenovo TB375FC
(`HA2DY81R`, Android 16/API 36) with the same isolated package. A real commercial
sample that previously aborted in Graph92:9C on a restored Windows font id now opens
the load screen, and a 120 s private-Activity run reported `OK (1 test)` with the host
alive to `phase=end` and an unchanged game `BGIError.txt`. On the same source with
temporary diagnostics, a human tap on the game's own load-confirmation modal completed
the load without a crash; the clean rebuilt library repeated the load-screen smoke run
only. Injected adb taps are not delivered to that game-drawn modal, so the automated
pass stops at the modal.

On 2026-12-30, the rebuilt arm64-v8a library including patches 0001–0003 and
0007–0014 (`libethornell.so`, 27,747,680 bytes, SHA-256
`a07c72162c5ff6e09194b9e79c3cac6d68878cac7940971e606557a4bb7f34fe`) adds strict
DSC completeness validation across all loose-override entry points, keeps
empty-archive loose lookup past resource-root directory collisions on both
FilePolicy and desktop paths while retaining `bgi-user/`/`bgi-resource/`
isolation, clears `Graph92:14` preload markers when `Graph90:C6`/`Graph91:04`
successfully registers the same BG key, routes desktop and FilePolicy empty-archive loose resources
through the same strict DSC validation and fallback path while preserving
user-root directory collisions, injected resource-provider fallbacks,
container aliases, directory arguments, and stale bitmap/window-icon layer
identities across loose-override reloads, and invalidates only
file-preloaded DCCache entries while preserving script memory entries. `cargo test --locked
-p ethornell-vm --features mobile --lib` passed 1,275 tests (18 ignored), the
11-patch detached replay matched all 9 target source files, and
`verify_provenance.py --local-static` plus `--local-static --apk` passed for
the current `com.tyranor.next.debug` APK (`d7f4ee3e...`). The same APK was verified on the
Samsung `SM-S908B` (`284d692526047ece`, Android 16/API 36) with the
English-patched sample: disclaimer, title screen, and prologue dialogue
rendered with no crash or error logs.

On 2026-12-29, the rebuilt arm64-v8a library including patches 0001–0003 and
0006–0014 (`libethornell.so`, 27,866,152 bytes, SHA-256
`8c0b3396fd3e4cff21dcba74653c38df8ddb3dd72f62db97a0b23bfeccf8bab0`, covering
`bgi-`-prefixed loose-override existence/`cached_file_size` consistency,
`preloaded_graph_blob_keys` preservation of `Graph90:C6` registered BG blobs,
DSC validation in `read_loose_resource_override_raw`, unified existence checks
via `loose_resource_override_decoded_size`, and `warn_loose_override_too_large`
logging on oversized fallbacks) was verified statically with
`verify_provenance.py --local-static --apk` and exercised on a Samsung
`SM-S908B` (`284d692526047ece`, Android 16/API 36) using
`com.tyranor.next.debug` (APK SHA-256
`d13cf1686ede6f63ce2824847b09735872bbaaef4ab35665f439f764381cd150`, verified
on-device `base.apk` match; `run-as` is blocked by Samsung API 36
`setegid(AID_PACKAGE_INFO)`): launching `/sdcard/Download/yoink/krkr/素晴らしき日々15th/`
(English patch, `Script/CVTD/` + `Graphic/CVTD/`) rendered the title screen and
the English prologue dialogue with no crash or error in `logcat`. Earlier on
the same day, the earlier build
(`64a54475f806ceaa44087338ed3daef4a02ae17b44af2c3f72156fcebe53388c`, prior to
the `bgi-`, outside-diff, and oversized-warning tweaks) passed synthetic
instrumentation using isolated package `com.tyranor.next.ethornelltest`:
- `EthornellDeviceTest`: 6 passed, 5 assumption-skipped, 0 failed in 9.066 s
  (skipped: `suppliedGameDirectRuntime` without `game_path`, and the 4
  shared-storage/Sys80/OFD cases restricted to `com.tyranor.next.startuptest`).
- `EthornellPauseDeviceTest`: 3 passed, 0 skipped, 0 failed in 4.613 s.
- `EthornellPrivateActivityTest`: 1 passed
  (`closeFixtureNormallyAndReenterAfterAcknowledgedExit`), 1 assumption-skipped
  (`suppliedGamePrivateActivityLaunch` without `game_path`), 0 failed in 10.004 s.
Skips are not passes. `Sound/CVTD`, `Voice/CVTD`, `Stream/CVTD` real samples,
device-side runtime `Sys80:36`/`Sys80:37` toggle image reload, commercial saves,
full playthrough, and rerunning the synthetic suite on `8c0b3396...` remain
unverified. See
[Ethornell 测试验收记录](../../../../../../../docs/Ethornell测试验收记录.md).

`LaunchContract.ETHORNELL_DISPATCH_TOKEN` is a required one-shot random launch token.
`EthornellDispatchRegistry` persists ISSUED/CLAIMED/TERMINAL/REVOKED under the same JVM
and OS metadata lock with nofollow opens, forced file contents, atomic rename and
directory sync. Host claim happens before user-data/native initialization; cleanup
ACK writes TERMINAL before process exit. Missing/revoked/terminal token replays are
rejected, including Recents reconstruction after the original process ended.
The app can discover issuer-death leftovers through bounded `records(filesDir)`;
`revokeUnclaimed` atomically competes with claim, never timeout-releasing a claimed
session. `isOwnerAlive` uses exact /proc PID/starttime/UID/process-name evidence,
not ActivityManager list absence. `retireDeadClaim` transitions to TERMINAL under
the same lock only on confirmed missing PID or changed starttime; unknown evidence
throws IOException. `issue` reclaims only terminal/revoked records. Metadata scan
is capped at 4096 entries; corrupt/oversized/unconfirmed records fail closed and
are not silently deleted. This metadata lock is not the native writer flock.

All native calls and library loading run on `Ethornell-engine`. Choreographer submits
one replaceable monotonic timestamp. The Java session gates steps at 16 ms without catch-up passes. Direct JNI calls bypass this gate. The native scheduler accumulates fractional milliseconds and accepts shorter high-refresh intervals.
Input edges are FIFO; only adjacent moves coalesce. Ordinary gameplay input received
while paused is dropped and is not replayed on resume. Android/canonical keycodes are
explicitly mapped to Windows descriptors. Back opens a host menu with reachable
right-click, backlog, and a separate exit confirmation; exit then requests the
runtime's game-close semantics rather than killing it.
The same menu toggles an optional virtual mouse layer (default hidden; prefs
`ethornell_virtual_mouse`): single-finger drag moves the cursor relatively, tap is
left click, a 350 ms long press or a two-finger quick tap is right click, and a
two-finger vertical drag scrolls (40 dp per notch, remainder kept). Real mouse
input always passes through; closing the layer restores direct touch outside the
floating handle.
Only once Closed and native destroy ACK have completed (or initialization failed
and cleanup completed without a runtime), the host clears its registry, finishes
the task and terminates its pre-verified own process. This prevents an Android-cached
empty `:ethornell` process from leaving the launcher's conservative guard permanently BUSY.
This terminal policy is never triggered directly by request_close/WM_CLOSE.

The menu's game-menu/right-click and backlog/wheel actions are explicit one-shot
pulses. Each waits until the Activity is resumed, the window has focus, and a valid
Surface is attached; host destruction drops a pending pulse. Before injection, only
`PAUSE_FOCUS` is cleared in `EthornellSession` FIFO order, while the ACTIVITY, AUDIO
and DIALOG bits remain unchanged. The pointer moves to the current attached Surface
center, never a stale pointer or letterbox coordinate.

Touch retains single-finger left-click and the separate physical-mouse route. A
two-finger tap emits right-click, and vertical two-finger movement emits wheel events
through `com.core.games.MultiTouchWheelTracker`, shared with the Framebuffer host;
its existing 48 px step, direction and gesture-state rules are reused. The second
finger cancels a pending primary left press or releases an already pressed one. Any
emitted wheel step suppresses the final right-click. CANCEL, out-of-bounds handling
and lifecycle cleanup must not leave a button stuck.

Activity, focus, audio and dialog suspension are independent mask bits. Runtime
Surface/request suspension remains independent. The audio focus request opts in
to pause callbacks when the system requests ducking. Unplug/noisy suspends until
focus is requested on foreground resume. The runtime owns audio output route recovery.
There is no background audio service, IME implementation, file picker or shell intent.

`surfaceDestroyed` closes its generation and blocks until native detach/destroy ACK.
A daemon supervisor independent of the worker terminates **only this pre-verified
`:ethornell` process** if ACK does not arrive. The provisional bring-up fault budgets
are 1.5 s for detach and 15 s for other native commands. They are not measured
performance guarantees: slow-init/present injection tests and real-device measurements
must tune/validate them before release. Fault termination does not promise saved progress.

JNI uses RegisterNatives, bounded standard UTF-8 conversion, shim registry handles,
RTLD_NOW/LOCAL fixed SONAME loading, ABI v2 with the original V1 structure layouts, and explicit borrowed window
ownership. `engine/src/main/cpp/ethornell_android.h` is copied byte-for-byte from
`ethornell-rs/platform/android/include/ethornell_android.h`; compare hashes whenever
updating the runtime. ABI v2 retains ndk-context for the isolated process lifetime;
the shim retains one Application GlobalRef across session destroy/create failures,
and releases it only on safe library unload or VM/process teardown.

This implementation and JVM/native builds do **not** establish game compatibility,
16KB-device compliance, API26 runtime loading, release R8 loading, or licensing.
Game-local save import/export is enabled through the fixed `<game>/savedata` user-root
capability; this management scope does not establish commercial-game slot save/readback
or PC-format compatibility. Those runtime behaviors require separate acceptance.

## Opt-in private Debug input-route diagnostics

Native Debug builds alone may enable ABI flags bit1 using an owner-created empty
`files/ethornell_debug/.ethornell-input-trace` file (metadata directory 0700, file
0600; no symlinks). It is checked only at session creation; remove it and start a
new session to disable. Release builds ignore it. No Intent or exported entry
enables this option. The matching Rust host uses bit1 only for targeted input
routing, not full VM/debug_graph traces. `EthornellInputTrace` logs only negotiated
kind1/codes1001,1002/request0 `input_route` and `input_gate` fixed numeric fields,
at most 384 bytes and a shared 64-event session budget; other positive diagnostics
are not printed. Code1002 reads profile-approved guest state after the real 90BC
write without altering guest data.
