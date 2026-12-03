# What the refactor improved

A one-page list of what the Navigation 3, Hilt and modularization refactor made better, for
the maintainer. Each item names the phase that did it. The reasoning, the alternatives and the
costs are in [`refactor-decisions.md`](refactor-decisions.md); this page lists only the gains,
with the costs summarized at the end so the picture stays honest.

Kept up to date at the end of every phase.

**In short:** 35 bugs users could hit are fixed, 12 more upstream bugs were found and are
listed for small upstream PRs, and one found here was fixed upstream since and is merged.

## Bugs users could hit, now fixed

These existed in upstream before the refactor.

| What a user saw before | Now | Phase |
|---|---|---|
| The password prompt for a password-protected channel never appeared, and the next Back press was swallowed. | The prompt shows. | 4 |
| The mesh head count on location channels did not update live. | It updates live. | 5 |
| A private chat's title kept the old name after a fingerprint's name changed. | The title follows the name. | 7b |
| The Debug settings mesh graph kept redrawing forever. | It stops once the layout settles. | 7.5 |
| The watch colored a peer differently from the phone and iOS, and renaming a peer changed its color. | One color per identity on every client. | 8 |
| First launch flashed the chat screen for about half a second before the permission explanation. Try again flipped to chat and back. | Onboarding stays up until the next step is known. Returning users still see chat at once. | 9 (F8) |
| Rotating the phone in the first 1.5 s of startup ended on "Failed to initialize the app". | Startup carries on across the rotation. | 9 (F2) |
| Phones without Bluetooth hit an error screen on every launch. | They get the existing "Bluetooth not supported → Continue" step. | 9 (F4) |
| Declining the system battery dialog still moved on, and the screen came back next launch. | You stay on the battery step. | 9 (F7) |
| An interrupted permission dialog could mark onboarding done, then fail with "permissions were revoked". | Onboarding is marked done only once the permissions are granted. | 9 (F5) |
| After Bluetooth or location went off while the app was away, DM notifications might not reach the background service. | The mesh callbacks hand over on every pause and resume. | 9 (F9) |
| Turning Bluetooth back on could start the mesh twice and reopen the notification the app was launched from. | Startup runs once; the launch intent is handled once, rotation included. | 9 (F1) |
| Rarely, a spinner with no buttons after a permission dialog. | The step is recomputed whenever onboarding opens. | 9 (F3) |
| A skipped battery step came back when a new optional permission was asked; the Bluetooth skip was ignored on the same path. | Both skips are honoured. | 9 (F6) |
| Turning Bluetooth off during first launch jumped away from the permission explanation mid-dialog. | Radio changes wait until the permission step ends. | 9 (F11) |
| Debug opened or replaced the mesh service; after a panic clear it kept showing the old one. | It shows the current mesh, or says there is none, and never creates one. | 10a (B1) |
| Debug's relay graph stopped when scrolled off-screen, its legend nicknames never refreshed and colours changed on rotation. | It samples the whole time Debug is shown; nicknames refresh; colours are stable. | 10a (B2) |
| Debug kept polling and sampling while the app was in the background. | It pauses when Debug is not on screen. The graph shows a gap. | 10a (B3) |
| About's Tor status card did not follow the Tor switch. | It follows the switch and changes made elsewhere. | 10a (R1) |
| A location note's draft was cleared even when sending failed, and lost on rotation. | The draft is kept until the send succeeds and survives rotation. | 10a (F3) |
| Swiping a conversation to mark it read or delete it left the row stuck off to the side, and the Undo snackbar was missing on most deletes. | The row slides back and Undo shows on every delete. | 10b |
| Undo after deleting a conversation was lost on rotation or when a chat was opened. | It survives both, for up to two minutes. | 10b (F2) |
| The channels screen's Tor row ignored a change made in About. | It follows the switch. | 10b (R2) |
| Swiping the app away during a panic could stop the wipe. | The wipe finishes, and the app opens on a clean chat. | 10c-2b |
| During a panic's wipe, old messages stayed on screen until the wipe ended. | The screen is blank before the slow stages start. Checked on the window's pixels and on a screen recording, on an emulator. | 10c-2b |
| Something only in memory stayed after a panic if nobody remembered to clear it (the bug class behind upstream PR #1022). | Panic ends the identity and then the process. What was only in memory goes with the process, without being listed. | 10c-2b, restart 2026-12-02 |
| A file, preference, database or key stayed on disk after a panic if nobody added it to the wipe list. | Panic wipes the whole sandbox except a short keep-list of settings, and deletes every Keystore key. Forgetting the wipe now fails closed. Settings and onboarding stay. | 10c-3 |
| A process kill in the middle of a panic left the wipe half done. | The next launch wipes before anything reads storage, then clears the notifications, conversation shortcuts and clip the panic had not reached. Every panic ends in such a launch now. | 10c-3 |
| Back handling registered a new callback on every recomposition. | One `BackHandler`. | Groundwork (#912) |
| A location notification tapped while a classic `#channel` was open left that channel on screen while messages went to the location channel. | Selecting a location channel steps out of the classic one. | Review fixes |
| `/block` by nickname left the blocked contact's private chat open. | The chat closes. | Review fixes |
| Text typed in a private chat was lost when the peer resolved to a contact mid-typing. | The text stays. | Review fixes |
| Reopening the app within five seconds of Quit left it running with no relays, no power management and Tor switched off while its setting said on. | The app restarts cleanly. | Review fixes |
| In release builds the OpenStreetMap geocoder's place names never parsed. | They parse; the classes Gson reads keep their field names. | Review fixes |
| On the watch, the DM thread of a peer with a favourite record was empty. | The thread shows. | Review fixes |

The Phase 9 rows link to their commits in "What Phase 9 fixed" in `refactor-decisions.md`.
Each real fix is one commit and can be reverted alone.

## Privacy

- After a completed panic, each mesh's notification manager is closed, so no sender names or message text stay in process-wide previews. 10c-2b
- Panic also clears the clipboard and the debug buffers of peer IDs and nicknames. A new kind of system-side effect has to register a panic cleanup. 10c-3
- Sending a file no longer leaves a persisted read grant for it with the system, where it outlived a panic. The picker's own grant covers the copy. Phase 11
- The peer list no longer logs peer IDs or favourites on every redraw, in release builds too. A unit test fails if a peer-list log call interpolates a peer ID, favourite or nickname. 10b (F1)
- A panic ends the process, and the next launch wipes a second time before it builds anything. So nothing of the wiped identity is left running: no thread that writes a preference or a received file back after the wipe, no message still being encrypted that reaches the relays later, no old keys in memory. Panic always restarts
- A mesh that was not running when it was dropped (Bluetooth off) is disposed, so its keys do not stay reachable in memory. Review fixes
- A relay socket begun before Tor was switched on is dropped instead of finishing outside Tor. Review fixes
- The watch's storage is excluded from device-to-device transfer. Review fixes
- The line that says a panic completed is shown only when the launch after it confirmed its own wipe and every system-side cleanup confirmed. Panic always restarts

## State that now survives rotation and process death

Before, these were lost when Android recreated the Activity or killed the process.

- The open screen or sheet, and the whole back stack beneath it.
- Unsent text in the composer, restored only into the conversation it was typed in.
- The selected tab on QR verification.
- A geohash pick made while the process was dead.

## Smaller user-facing improvements

- The peer list, private chat and location notes are full screens with a back arrow and
  predictive back, instead of bottom sheets (Phase 7.5).
- Peer list → private chat → Back returns to the list (Phase 7.5).
- Location notes opened from location channels go back to channels (Phase 7.5).
- The location notes "acquiring" state has a way back (Phase 7.5).
- Location channels no longer stops and restarts location sampling on rotation (Phase 5).

## Upstream bugs found along the way, not yet fixed

The refactor's tests and phone runs surfaced these. Each is a candidate for a small upstream PR,
kept out of the refactor so it changes no behaviour it did not have to. Details in
`refactor-decisions.md`, section 5.

- The first Nostr private message sent after Bluetooth is turned off can be lost with no error.
- A Nostr private message's sender can show as "anon" instead of the favourite's nickname.
- `BluetoothPacketBroadcaster` spins at about 100 failures a second while Bluetooth is off.
- The favourite star has no accessibility label.
- After a panic, a nearby peer syncs old public messages back to the new identity within seconds.
- Each panic leaves the other device holding about one more connection, up to its limit (seen on simulated Bluetooth).
- A small private file sometimes never arrives while the sender reports success (seen on simulated Bluetooth).
- Reverse geocoding bypasses Tor on devices with Google Play Services, sending exact coordinates (issue #1023).
- Turning live location off can leave a relay socket open when the globe already used that relay.
- The location channels notes card returns to "Loading notes…" every few seconds while a jittering GPS fix crosses building cells.
- A geohash channel shows two different "N people" counts: the channel list and the chat
  screen's top bar count everyone seen in five minutes, silent heartbeats included, while the
  people list counts only people with a known name, so the two can differ by an order of
  magnitude.

Found here and fixed upstream since, merged into this branch:
- A boot-time foreground-service start the system refused (`ForegroundServiceStartNotAllowedException`)
  crashed the process from `BootCompletedReceiver`. Upstream #1007 now catches the refusal in
  `MeshForegroundService.start`.

## For contributors and the codebase

| | Before | After |
|---|---|---|
| Modules | One phone module; the watch compiled 113 of its files through a copy task with 29 globs | 19 library modules; both clients depend on the shared ones; the copy task is gone |
| `ChatViewModel` | 1744 lines, built the whole chat session | 269 lines; the session lives in its own Hilt scope, inside the identity's |
| Onboarding | About 300 lines of private functions in `MainActivity`, five helpers holding the Activity | One MVI view model in `:feature:onboarding`, one pure `nextStep` function, one startup gate |
| Dependency injection | Hand-built objects and static `getInstance()` calls | Hilt, with the graph checked at compile time |
| Navigation | Visibility flags in view models | Typed, serializable Navigation 3 routes on one back stack |
| Device tests | None | 124: app 106, chat 6, settings 5, location 4, share 3. Back behaviour, every sheet opener, saved state, onboarding, screens, the panic on the real graph |
| Screens (10a) | About, Debug, Location Notes and the APK section ran logic in composables and called singletons; Hotspot and the APK section had their own shapes | All on one shape: `uiState`, `onAction`, `events`; three ViewModels added (`AboutViewModel`, `DebugSettingsViewModel`, `LocationNotesViewModel`), three reshaped |
| Screens (10b) | The peer list and the location channels sheet were composables of 1648 and 1202 lines that read singletons while composing | Both on the same shape, with row models and state builders as tested pure functions; the largest composable file is 769 and 419 lines; the row building runs off the main thread |
| `TransportDiagnostics` | 23 members | 13 |
| Unit tests (10a) | 891 | 1076 |
| Unit tests (10b) | 1200 | 1336 |
| Device tests (10b) | chat 1, location 2 | chat 6, location 4 |
| Tor and Nostr singletons (10c-1) | `getInstance()`, `.shared` and `object` holders; tests reset them by hand | Injected classes. Tests build fresh instances: the relay route-change and lifecycle smoke tests no longer call `NostrRelayManager.disconnect()` or `NostrNetwork.uninstallForTesting()` in teardown; the clients-binding, snapshot and location-notes send tests no longer reset global state; five PoW-dependent tests no longer share the process object |
| Mesh, app and Wear singletons (10c-2a-1) | About 30 `getInstance()`, `.shared` and `object` holders; tests reset them by hand, and a test could pass or fail depending on what ran before it | Injected classes. Tests build their own instances: `AppStateStore.clear()` calls in tests went from 33 to 3 (the three left test clearing itself or simulate a restart); `MeshGraphService.resetForTesting`, the conversation-repository and identity-manager test setters, and the Wi-Fi Aware and transport-diagnostics resets are gone; `GeohashParticipantTrackingTest`, which failed when run alone, builds its own spam filter and passes alone |
| Wear DI (10c-2a-1) | Hand-built objects and static holders | A Hilt app like the phone. Its mesh is still created only after permissions are granted, through `WearMeshHolder`, so identity keys are never generated early |
| Wear send helpers (10c-2a-2a) | Took the concrete watch mesh, so no test could run them | Generic over the mesh roles. `SendHelpersTest` and `WearPeerIdentityStateMeshRolesTest` run them with fakes for the first time |
| Mesh interface (10c-2a-2a) | One `MeshService` with 7 members nothing called through it, two with empty default bodies | Eight role interfaces. A client implements only the roles it supports, and `MeshRoleImplementationsTest` fails on a stub override |
| Identity lifetime (10c-2a-2b) | Identity data sat in process-wide singletons and one static router (`getInstance`) | A Hilt identity scope holds it, and the router is built only by its holder. There is no static router left |
| Identity lifetime (10c-2b) | Nothing could end an identity. Panic cleared each class by hand and swapped only the mesh | An identity can end. Its scope is cancelled and each class's teardown runs. The chat session has its own scope inside it. Since 2026-12-02 a panic ends the identity and then the process, and the next launch starts the new one |
| Unit and device tests (10c-2b) | JVM 1496; device app 79 | JVM 1626; device app 102 |
| Panic wipe (10c-3) | A hand-written list of clears; a wipe that could not confirm kept running on the old storage | The sandbox is wiped by location. Every panic restarts the process (since 2026-12-02), and the next launch wipes again before it builds anything |
| Unit and device tests (10c-3) | JVM 1626; device app 102 | JVM 1685; device app 104 (the full gate on the final code, after the 10c-3 follow-ups) |
| Encrypted storage after a panic (10c-3 follow-up) | A manager started while a panic held the storage lock built the master key outside it, so after the wipe two key generators could race and leave the new identity's encrypted storage unreadable on every launch (a bug of this branch only, seen on test emulators) | The master key is built inside the storage lock with its keyset, through one helper that `EncryptionService` uses too. `PanicContractTest` starts a manager inside a real wipe and fails if a key exists before the panic lets go |
| Unit and device tests (upstream sync and Phase 11 audit) | JVM 1685; device app 104 | JVM 1773 (3 skipped): upstream's new tests ported beside their subjects, and the audit's and the Codex fixes'; device app 108 |
| Unit and device tests (upstream #1096 sync) | JVM 1773; device app 108 | JVM 1807 (3 skipped): upstream's battery and CPU tests ported beside their subjects; device app 108, the panic contract now also checking the shared identity storage |
| Unit and device tests (review fixes and the panic restart) | JVM 1807; device app 108 | JVM 1877 (3 skipped); device app 106, chat 6, settings 5, location 4, share 3. Fewer than before the restart, because the tests of the in-process rebuild went with its code |
| Module rules | Unwritten | `FeatureDependencyRulesTest` fails when a feature depends on another feature, an `:api` module grows dependencies, or `:core:tor` gains one |
| Watch crypto | Tink 1.8.0 | Tink 1.23.0, the phone's version |
| Watch theme | Its own copy of the palette, peer-color hash and fonts | The shared `:core:designsystem` base |

Safety rails added on the way:
- The Nostr HTTP clients are a Hilt binding in `:app`, so the fail-closed port is checked at compile time:
  a build with no binding does not compile.
- `NoStaticTorNostrAccessTest` fails the build when code reaches a Tor or Nostr singleton statically
  instead of by injection.
- `NoStaticMeshAccessTest` does the same for the mesh, app and Wear singletons, and fails on any new
  static holder, on one of those classes turning back into an `object`, on hand-building a shared store, and on anything but
  `WearMeshHolder` taking the watch's mesh. It has no exemptions now: `MessageRouter` moved into the
  identity scope (10c-2a-2b).
- `IdentityScopeRulesTest` fails the build when a singleton is not on a short process-wide list
  with a reason, so a class that holds identity data must declare its lifetime. A reference to an
  identity class from a process-lived class has to go through a qualified `Provider`; an unqualified
  one does not compile (10c-2a-2b).
- `IdentityScopeRulesTest` also fails when a scoped class owns a scope, timer, executor or receiver with
  no teardown, and when anything but panic ends an identity (10c-2b).
- `KeepListRulesTest` and `PanicSystemSideRulesTest` fail the build when a kept key has no owner in
  the code, or when code uses a system-side API (notifications, shortcuts, clipboard, alarms,
  `MediaStore`, persisted URI grants and the like) with no panic cleanup or reason (10c-3, grants
  added in Phase 11).
- `PanicContractTest` (device) runs a real panic on the app's graph up to the restart it asks
  for, and fails if anything outside the keep-list is on disk when the wipe returns, if the
  marker is not set or an identity can still be built at that point, or if the identity of the
  launch that follows cannot read its own keys (10c-3; the restart itself is stood in for, and the
  launch is the app's own start-up followed by a new Activity).
- `PanicAroundTheScreenTest` (device) reads the window's pixels during a real wipe, so it fails if
  messages are on screen, which the earlier store-based check could not see (10c-2b).
- `MeshSingletonIdentityTest` (device) shows that the mesh and the panic wipe hold the same single
  instance of each shared store as the rest of the app, so a second `AppStateStore` or favourites
  store cannot silently drop messages or favourites (10c-2a-1).
- A Tor route change reaches the relays through a required member of that port, so a missing
  wiring cannot fail open.
- Onboarding's location and Bluetooth receivers register as not exported.
- Every persisted preference key stays byte-identical, pinned by a test, so upgrading users do
  not see first-launch onboarding again.

## Kept in step with upstream

The branch is merged with upstream `main` up to `884d951a` (2026-11-27, PR #1096 on top of the 30 commits to `f6bfceac`). Every
upstream behaviour fix is kept: foreground-service retries, Wi-Fi Aware and BLE scan recovery,
the Tor restart fixes, the private chat send fix, offline peers greyed, and Nostr relays
reconnecting after a panic only once the wipe has confirmed, and #1096's battery and CPU work,
its process-wide identity storage cache made safe for the sandbox wipe. Where the refactor had moved the
code, the fix was ported and upstream's tests came with it ("Upstream sync after Phase 10c-3"
and "Upstream sync after Phase 11" in the decision log).

## What it cost

- Hilt, KSP, Navigation 3 and the Kotlin serialization plugin were added. The Gradle daemon's
  metaspace went from 512m to 1g.
- Release APKs stayed byte-identical across two clean builds at Phases 2 and 6, and the
  container double build matched at the end of Phase 7.5. The final container build runs once,
  at the end of the refactor.
- Device tests need a device or emulator; CI does not run them.
- `/clear`, and switching to an empty conversation, lose the message list's fade (10c-2b).
- A panic restarts the app. On an emulator (API 37) the screen is blank after about 50 ms, the
  restart is asked for after about 80 ms and the new chat is drawn after about 1.1 s; not yet
  measured on a phone. The in-process design before it took 1.0 to 2.9 s on an emulator and
  0.79 s on a phone. The code that let the app go on under a second identity is removed:
  630 production lines out, 189 in ("Panic always restarts" in the decision log).
- Owed before handover: the real-device checks, which the developer runs at the end (Mesh Lab on
  two Android phones, the watch, voice notes and the rest of the Phase 9 checklist; a panic
  that restarts on a real phone; the first-launch checks passed on 2026-11-27) and the handover screenshots
  (section 5 of `refactor-decisions.md`). The container reproducible build passed in CI at the
  final code.
