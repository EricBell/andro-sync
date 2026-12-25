# Syncing-Gallery: handoff

Updated 2026-12-24, after PR #38 was merged. `master` is at `26d1e59`, app version **1.4.0**. All five milestones in `CLAUDE.md` are built, and no issues are open. Read `CLAUDE.md` first: it holds the architecture rules, the data contract, the versioning rules and the milestone plan. This file records what has happened since, what is verified, and what comes next.

## What the app is

A native Android gallery (Kotlin, Compose, Material 3) for one person's phone and tablet. Both devices keep full local copies in `MediaStore`. A home QNAP NAS, reached over WebDAV, is the hub. Sync is two-way, identifies photos by content hash, never hard-deletes, and soft-deletes on the NAS by moving files to `.trash/`. The app is called **Syncing-Gallery**; the application id is still `com.localgallery`.

## Working agreements (from the owner)

- **Issue first.** For any new feature or fix, write a GitHub issue from the requirements, wait for approval, and only then implement. Put open questions and a recommendation in the issue. Replies like "approved, use your recommendations" accept them.
- **One milestone at a time.** After a milestone: build, run unit tests, summarise, stop for review.
- **Commit, push, merge only when asked.** The usual flow is: "commit, push, open the PR" (often with "install it on the phone"), then "merge", then "switch to master and delete the branch" (local and remote). Commit messages end with `Co-Authored-By: Claude Sonnet 5.6 <noreply@anthropic.com>` (use whatever the session says is current); PR bodies end with `🤖 Generated with [Claude Code](https://claude.com/claude-code)`. Commits say `Fixes #N` (or `Refs #N`).
- **Versions.** `version.properties` holds Major.Minor.Patch, shown on the Menu page. Minor goes up for each issue, patch for follow-up smoothing, major only when the owner says (see `CLAUDE.md`).
- **Before installing**, check that no sync is running on that device (`dumpsys activity services com.localgallery`), or ask the owner to tap Stop.
- **Privacy.** Never put the owner's email, NAS credentials or certificate contact details in issues, logs or external requests. The owner types NAS credentials into the app's Settings screen; never ask for them.
- `.vscode/` is untracked and belongs to the owner: never commit it. `mockup/images/` and `mockup/images.js` are gitignored personal data. `local.properties` is gitignored.

## Status

| # | What | State |
|---|------|-------|
| 1 | Static HTML mockup | merged |
| 3 | Milestone 1: local gallery UI | merged |
| 5, 6 | Limited-access banner; rename to Syncing-Gallery | merged |
| 8 | Milestone 2: NAS settings and WebDAV client | merged, verified on the real phone and NAS |
| 10 | Milestone 3: sync engine, manifest, deletion safety fuse | merged |
| 11 | Sync only selected folders | merged, verified on the real phone and NAS |
| 14 | Keep syncing when the phone locks; resume interrupted syncs | merged; owner said "seems like it all works" after the `ef3a12c` build went on the phone (informal, before Milestone 4; no detailed test) |
| 16 | Check NAS (re-upload files missing from the NAS) | merged; same informal confirmation, not checked in detail on the real QNAP |
| 19 | Milestone 4: delete and move-to-folder, multi-select, offline edits (PR #20) | merged, installed on the phone; the owner deleted a photo and saw it was not in the NAS trash because its folder was not synced, which led to the not-synced warning in the delete dialog |
| 21 | Recently deleted: restore from the NAS trash (PR #22) | merged, installed on the phone; **not yet confirmed on the real NAS** |
| 24 | NAS out of space: recognise it and alert the user (PR #25) | merged, installed on the phone; **not confirmed against the real QNAP** (it may not answer HTTP 507 when full) |
| 26 | Milestone 5: sync status pill and sync log screen (PR #27) | merged, installed on the phone; not yet checked in use |
| 30 | Folders to sync also lists NAS folders (PR #33, 1.1.0) | merged; listing not yet seen with a non-empty NAS share |
| 31, 32 | Version numbers; Menu page scrolls (PR #33, 1.1.0) | merged; version seen on the tablet |
| 34 | Select all / Clear all in Folders to sync (PR #35, 1.2.0) | merged, installed on the tablet; no explicit confirmation |
| 36 | Stop button for a running sync (PR #37, 1.3.0) | merged; Stop from the app and Resume seen working on the tablet (sync log) |
| 29 | Three parallel uploads, fewer index saves (PR #38, 1.4.0) | merged, on the tablet; **no speed gain measured** (see below) |

No issues are open. What remains is the owner's acceptance checks and the follow-ups under "Suggested next steps".

## How to build and test

The current machine is Linux (Pop!_OS):

```bash
export JAVA_HOME=/usr/lib/jvm/zulu-21-amd64
export ANDROID_HOME=$HOME/Android/Sdk
./gradlew assembleDebug testDebugUnitTest   # 265 tests, all passing
./gradlew --stop
```

Earlier machines used `/usr/lib/jvm/java-21-openjdk-amd64` and `~/Android/sdk`. `local.properties` (gitignored) points at the SDK.

Stack: Gradle 9.9.4, AGP 9.5.3, Kotlin 2.5.0, compileSdk 37 (minor 2) and targetSdk 37, minSdk 29, Room 2.8.5. Tests are JUnit4 with `kotlinx-coroutines-test` and MockWebServer3. Test names cannot contain `:`. Room schema JSON lives in `app/schemas/` and must be committed with any entity change (database version is 2). `versionCode` is derived from `version.properties`, so an older version will not install over a newer one.

### Devices

| Device | Details | Version |
|---|---|---|
| Phone | Samsung SM_S911U1 | 1.1.0 |
| Tablet | Lenovo TB361FU, Android 16 | 1.4.0 |

- Use `~/Android/Sdk/platform-tools/adb` (the system `adb` is older). Both devices are paired with this machine over **wireless debugging**. `adb mdns services` shows each device's current address and connect port. Pairing again needs the port and 6-digit code from the pairing dialog.
- Install with `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk` and check `dumpsys package com.localgallery | grep versionName`.
- Both were installed from this machine's `~/.android/debug.keystore`; keep it. **Never uninstall without asking**: it wipes NAS settings, the pinned certificate and the database.
- The debug build allows `adb shell run-as com.localgallery cat files/sync-log.txt`. The log has the address and login already replaced with `[hidden]`.
- Screenshots of the NAS settings screen can capture the password if it is shown. Read screen text with `uiautomator dump` and filter it instead.

### NAS address

The WebDAV service is on **HTTPS port 5001**, and the address needs a shared folder: `https://<nas>:5001/<share>/`. Port 443 answers **HTTP 501**. The phone and tablet are currently set to **different shared folders**, so they are separate libraries and do not see each other's photos. The phone's share was emptied and re-filled during testing.

## How sync works now

All sync logic is in `sync/`. UI never touches Room, MediaStore or OkHttp.

- **`SyncScope`**: the folders the user ticked in Menu > Folders to sync. A folder includes its subfolders. Nothing selected means nothing syncs and no network call is made. Files outside the scope are never uploaded, moved or deleted; moving a file out of a synced folder is not treated as a delete. `countOutside` tells the delete dialog how many selected photos are outside it.
- **`Reconciler`** (pure): decides per content hash what to do: upload, download, mark synced, move either way, delete either way, tombstone. Last-write-wins on `updatedAtMillis`.
- **`DeleteFuse`**: more than 10 deletes, or more than 10% of the selected library, holds the whole delete batch and shows a confirmation dialog. The rest of the sync still runs. Deletes the user confirmed inside the app (`MediaEntity.userDeleted`) are treated as already approved and skip the fuse; deletes from the other device and files that vanish outside the app still go through it.
- **`SyncEngine`**: one run at a time. Steps: reachability, local scan, manifest, plan, fuse, execute (state saved after every action), commit manifest (re-read, merge, write, verify). The first sync against a NAS never deletes (`lastSyncMillis == null`). It also has `listDeleted` and `restore` (below).
- **Run order and parallelism**: moves, downloads and the other short steps run one at a time, then uploads **three at a time**, then deletes. The index is saved every 100 changes or 60 seconds (a timer covers long uploads) and at the end. A full NAS or a lost connection starts nothing new; running uploads finish. `Run`'s shared state is locked, and only one index write happens at a time: keep it that way when adding to it.
- **Stop** (`SyncController.stop`, `SyncState.Stopped`, `StopSyncReceiver`): on the status pill and the sync notification. Only uploads and downloads are interrupted (`WebDavNasClient.execute` closes the call). Finished work is indexed. The stopped flag is stored, so nothing restarts until pull-to-refresh, Resume, Check NAS or confirming held deletes (`userRequested`).
- **Cut-off uploads**: when an upload finds a shorter file at its path that is the exact start of the local file, it moves it to `.trash/` and uploads again. Any other name clash is skipped.
- **Folders to sync**: lists device folders plus folders with live files in the NAS index (`SyncEngine.listFolders`), with counts for each. Select all / Clear all covers every listed folder.
- **`SyncController`**: owns state; triggers are app start (throttled to once a minute), pull-to-refresh, an edit in the app, and `SyncWorker`. A connection lost mid-run is `Interrupted`, shown as "Sync paused after X of Y. It will continue when your phone is on Wi-Fi", and a Wi-Fi-only `SyncWorker` finishes it. If a sync is already running when the user edits, the edit waits for the next trigger.
- **NAS full** (`NasError.InsufficientStorage`, `SyncOutcome.NasFull`, `SyncState.NasFull`): HTTP 507 on an upload stops the run at the first refusal, saves the index for what finished, and leaves the rest `PENDING_UPLOAD`. A full NAS that also refuses the index write is reported as full too. The user sees the status pill, a "Your NAS is full" notification (channel "Sync problems"), and `SyncWorker` does not retry. Nothing is deleted.
- **Status pill and sync log** (`SyncPills`, `SyncLog`, `SyncLogScreen`): a one-line pill at the top of the Pictures tab maps every `SyncState` to text and colour; the last result (time, skipped count, not-backed-up count) is stored in DataStore (`NasSettingsStore.lastSync`) so it is right after a restart. Tapping it, or Menu > Sync log, opens a read-only log (newest first, "Problems only" filter, Copy). The log keeps the last 500 entries in `filesDir/sync-log.txt`. Before an entry is stored, `SyncController.hideSecrets` has told the log to replace the NAS URL, host, user name and password with `[hidden]`; values under 4 characters are not hidden.
- **Foreground service** (`SyncForegroundService`, `SyncNotifications`): a "Syncing photos" notification with progress plus CPU and Wi-Fi locks, so locking the screen does not stop a sync. The first sync asks for notification permission once.
- **Check NAS** (`verifyNas` in the engine, Menu card): lists the NAS (`NasClient.listFiles`, `NasListing` parser), re-uploads files that are gone from the NAS but still on the phone, reports files missing everywhere, and counts unknown NAS files. It never deletes or trashes anything.
- **Delete and move in the app** (`GalleryRepository.deleteItems`, `confirmDeleted`, `moveItems`; UI in the viewer's action pill and the gallery's selection bar; dialogs in `ui/gallery/EditDialogs.kt`): a delete removes the file from the phone (Android's own approval prompt when All Files access is not granted) and leaves a `PENDING_DELETE` row flagged `userDeleted`; the next sync moves the NAS copy to `.trash/`. A move changes the `MediaStore` location and queues `PENDING_MOVE`; sync sends a WebDAV `MOVE`, never re-uploading. A name clash on move gets a numeric suffix (`MoveTargets.uniqueName`). Allowed target roots (`MoveTargets.allowedRoots`): photos `DCIM/` and `Pictures/`, videos also `Movies/`. Each edit starts a sync straight away; offline it stays queued in Room.
- **Recently deleted** (Menu row; `RecentlyDeletedViewModel`/`Screen`, `SyncEngine.listDeleted` and `restore`, `SyncController.loadDeleted` and `restore`): lists items the NAS manifest marks deleted inside the synced folders, from the NAS (so it needs the NAS; text list, no thumbnails). Restore moves each file from `.trash/` back to its original place (WebDAV `MOVE`, no upload), marks the manifest entry live with a fresh `updatedAtMillis`, then syncs so the phone downloads it; the other device does the same on its next sync. A taken name gets a suffix. The trashed copy is found by name and size, because the NAS client renames the newer file `name (trashed N).ext` when an older same-name file is already in the trash.
- **NAS layout**: media at `{base}/{relativePath}{displayName}`; trash at `.trash/...`; index at `.gallery_index/manifest.json`. The app trusts the manifest, which is why files removed from the NAS by hand are not noticed by a normal sync; use Check NAS, or delete `.gallery_index` on the NAS to force a full re-upload. A QNAP may hide dot-folders such as `.trash`; turn on hidden files to see them.

## Things that will bite you

- **"changed while syncing" photos.** Five old photos on the tablet (under `oldDCIM/`) are skipped on every run because the hash taken before upload differs from the scanned one. They are **not backed up**. The behaviour predates 1.4.0; the cause is not known and there is no issue yet.
- **Upload speed is limited by the NAS or its link.** Measured 3.4 to 3.7 MB/s one at a time and 3.6 MB/s with three at once. The tablet's Wi-Fi was at 325 Mbps or more with data queued; during the upload the NAS answered ping in about 96 ms against 4 ms for the router. How the NAS is connected is not known. The 2 to 3 times target of #29 was not met.
- **The Pictures tab shows every photo on the phone**, not only the synced folders. Deleting a photo from an unsynced folder removes it from the phone only; the NAS is never told, so nothing lands in `.trash/` (the delete dialog now warns about this). Photos deleted from unsynced folders cannot be restored from the NAS.
- **Android 17 local-network permission.** Apps targeting 37 are silently blocked from local addresses without `ACCESS_LOCAL_NETWORK` (connections just hang and look like a timeout). It is declared and requested at runtime on the first Test connection.
- **Emulator networking.** The emulator app cannot reach the host at `10.0.2.2`. Use `adb -s emulator-5554 reverse tcp:8080 tcp:8080`, a `localhost` URL, and `adb shell pm grant com.localgallery android.permission.ACCESS_LOCAL_NETWORK`. Target devices explicitly (`adb -s ...`) when a phone and the emulator are both attached.
- **Emulator test setup (not in the repo).** Earlier sessions used a small file-backed Python WebDAV server and scripted taps. The server lived in a session scratchpad and is gone; recreate one if needed. Prefer `uiautomator dump` to find tap coordinates instead of guessing; blind taps landed on the wrong screens several times. Start the emulator and server with `setsid nohup ... & disown`, record the real pids (`ss -ltnp`, `pgrep`), and stop only those. No emulator is installed on this machine yet.
- **Full-library upload.** The tablet's first upload is over 5,000 items and takes hours.
- **Small libraries and the fuse.** With under about 100 selected items, a single delete can exceed 10%, so the fuse trips often for deletes that did not come from the app. This is intended.
- **Skipped items.** Downloads into folders Android does not allow for media, and same-name different-content clashes (including a restore whose name is taken on the phone), are skipped and logged, never overwritten.
- **Identity.** A photo's id is a fast hash (size plus first and last 64 KB). The full SHA-256 is stored in the manifest and verified on download and on re-adoption. `CLAUDE.md` asks for a full hash check before every upload or delete; uploads currently re-check the fast hash and record the full one, not compare against a stored one.
- **Moves of files other apps created** need All Files access; without it the app reports the failure and explains why. The allowed move roots for videos into `Pictures/` come from memory of Android's rules and have not been tried on a device.
- **Restore edge case.** If the NAS accepts the file move but the manifest write then fails, the file is back on the NAS while the index still says deleted, and a second restore reports "not in the trash". There is no repair yet.
- **Not built yet.** No undo snackbar right after a delete; no emptying or purging of the NAS trash (it only grows, by design, since that would really delete files); the move dialog does not warn when a move leaves the sync scope.

## What is verified, and where

- **Real phone and NAS:** NAS settings and certificate pinning, test connection, folder selection, upload (the log showed 1626 changes and no problems on 2026-12-24).
- **Real tablet and NAS (1.3.0 and 1.4.0):** install, NAS setup on port 5001, a large upload, Stop from the app and Resume, three simultaneous upload connections. That upload was still running when this was written.
- **Unit tests (265, all passing):** the sync rules in `CLAUDE.md`, scope, Check NAS, delete and move, restore, NAS full, status pill and log, NAS folder listing, Select all, Stop (including after a restart), cut-off upload repair, and parallel uploads.
- **Emulator against a stand-in WebDAV server (before Milestone 4):** first sync, downloads, moves, deletes through the fuse, screen lock and dropped connection, Check NAS.
- **Not yet checked on a device:** Stop from the notification; how the real NAS treats a cut-off upload; downloading a NAS-only folder to a second device; NAS-full alert (does the QNAP answer 507?); delete, move and Recently deleted restore on the real NAS; the worker resuming by itself; Check NAS in detail.

## Suggested next steps

1. Let the tablet's upload finish, then check the sync log for skipped files and run Menu > Check NAS.
2. Install 1.4.0 on the phone.
3. Issue for the "changed while syncing" photos, since they are not backed up.
4. Find out how the NAS is connected, and check its link speed, CPU and disk during an upload, before any more speed work.
5. Run the acceptance checks listed under "Not yet checked on a device".
6. Smaller follow-ups worth an issue when wanted: a clearer message for HTTP 501 (suggest checking the port), the out-of-date text on the NAS settings screen ("syncing arrives in a later update"), an Undo after deleting, a warning when a move leaves the sync scope, a repair for the restore index-write edge case, a full-hash check before upload.
