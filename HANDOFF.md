# Syncing-Gallery: handoff

Updated 2026-12-26, after PR #68. `master` is at `b90aba4` before this update, app version **1.17.0**. All five milestones in `CLAUDE.md` are built and **there are no open issues**. The repo is `EricBell/Syncing-Gallery`. Read `CLAUDE.md` first: it holds the architecture rules, the data contract, the versioning rules and the milestone plan. This file records what has happened since, what is verified, and what comes next.

## What the app is

A native Android gallery (Kotlin, Compose, Material 3) for one person's phone and tablet. Both devices keep full local copies in `MediaStore`. A home QNAP NAS, reached over WebDAV, is the hub. Sync is two-way, identifies photos by content hash, never hard-deletes, and soft-deletes on the NAS by moving files to `.trash/`. The app, repo and Gradle project are called **Syncing-Gallery**; the application id is still `com.localgallery`, and so are the internal code names.

## Working agreements (from the owner)

- **Issue first.** For any new feature or fix, write a GitHub issue from the requirements, wait for approval, and only then implement. Put open questions and a recommendation in the issue. Replies like "approved, use your recommendations" accept them.
- **One milestone at a time.** After a milestone: build, run unit tests, summarise, stop for review.
- **Commit, push, merge only when asked.** The usual flow is: "commit, push, open the PR" (often with "install it", currently meaning the tablet), then "merge", then "switch to master and delete the branch" (local and remote). Commit messages end with `Co-Authored-By: Claude Sonnet 5.6 <noreply@anthropic.com>` (use whatever the session says is current); PR bodies end with `🤖 Generated with [Claude Code](https://claude.com/claude-code)`. Commits say `Fixes #N` (or `Refs #N`).
- **Versions.** `version.properties` holds Major.Minor.Patch, shown on the Menu page. Minor goes up for each issue, patch for follow-up smoothing, major only when the owner says (see `CLAUDE.md`).
- **Ask before committing or installing.** Approving an issue approves the code change only. A plan asked for on its own is not approval to create an issue or code.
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
| 40 | Photos with an out-of-date record were never backed up (PR #41, 1.5.0) | merged, on the tablet; **confirmed**: the affected photos uploaded |
| 43 | Photo details from the grid selection, with file metadata (PR #47, 1.6.0) | merged; tried on the old phone with limited photo access, so the full library and the location line were **not covered** |
| 48 | Rainbow flower app icon (PR #49, 1.7.0) | merged, installed on the old phone; no comment from the owner on how it looks |
| 50 | Rename repo and project to Syncing-Gallery (PR #51, 1.8.0) | merged; repo and local folder renamed |
| 53 | Albums tab: sort by name or date created, jump to an album (PR #54, 1.9.0) | merged; no detailed check reported |
| 44 | Pictures tab mode drop-down: Manage, Share (PR #55, 1.10.0) | merged |
| 45 | Compare 2 to 4 items; remove identical copies (PR #57, 1.11.0) | merged; Compare zoom, video playback and exact removal **not confirmed** |
| 56 | Check duplicates on a selection; likely duplicates matched by picture (PR #58, 1.12.0) | merged, **confirmed** on the tablet |
| 59 | Sync bar says "image" or "video" (PR #60, 1.13.0) | merged; not yet watched during a long sync |
| 61 | Name conflicts between a device and the NAS (PR #62, 1.14.0) | merged; the screens have **not** been tried on a real conflict |
| 63 | Mismatched file type looked like a name conflict (PR #62, 1.14.1) | merged, **confirmed**: 21 videos then downloaded, 0 problems |
| 64 | Folder buttons on the mode drop-down's line (PR #65, 1.15.0) | merged; seen on the tablet, not on a phone |
| 66 | Preview and confirm before a sync moves many files (PR #67, 1.16.0) | merged, installed on the old phone; the dialog and pill have **not** been tried on a device |
| 46, 42 | Albums: create, rename, delete and move (PR #68, 1.17.0); #42 was the owner's original list | merged; **not installed or tried on any device** |

## Open issues

None.

## Current state (2026-12-26)

- **The new phone is the source of truth** for the new NAS share. It is still on 1.5.0, so it has none of the features from #44 onwards, including the move preview and album editing. It has not been recorded that Check NAS was run on the new share.
- **The tablet is set up again** and is the test device, on 1.15.0 (nothing newer installed): library 5,832, last logged sync 21 changes and 0 problems, no name conflicts open.
- **Updating the phones** installs over the old version and keeps data. The new phone records some `.MOV` and `.3gp` videos as `video/mp4`; that is now handled on download.
- **Duplicates:** three copies of one video were matched and two deleted (they are in the NAS `.trash/`). Remove duplicates no longer lists unrelated videos.
- **NAS cleanup, later:** the owner intends to remove the old share and rename the new one. First check the old share for files the new one lacks, rename it out of the way before deleting it, then change the address on each device. A rename has not been tested with the app.

## What happened setting up the new phone

1. **403 on every upload:** the NAS address had no share name (`https://<nas>:5001/`). Test connection and Check NAS still succeeded. The settings screen shows a warning but lets sync run, and the error text blames the user's permissions.
2. **Select all moved the phone's files** (since 1.16.0 this would be held for confirmation). Folders to sync lists NAS folders too, so both the phone's `SdCardBackUp/...` and the NAS's top-level copies (from the tablet) were ticked. A file that is new to a device but already on the NAS elsewhere is moved on the device (`Reconciler.decideLive`, `PENDING_UPLOAD` to `MoveLocal`); at the time there was no preview or warning. The owner stopped it part way.
3. **Restore:** 2,103 files were moved back over adb: 718 from the sync log, 1,385 identified by change time. Four older photos in `DCIM/Camera/` changed during the sync for unknown reasons and were left.
4. **Why a new share:** syncing the old one after the restore would have moved files again, or moved the NAS copies.

## How to build and test

The current machine is Linux (Pop!_OS):

```bash
export JAVA_HOME=/usr/lib/jvm/zulu-21-amd64
export ANDROID_HOME=$HOME/Android/Sdk
./gradlew assembleDebug testDebugUnitTest   # 333 tests, all passing
./gradlew --stop
```

Earlier machines used `/usr/lib/jvm/java-21-openjdk-amd64` and `~/Android/sdk`. `local.properties` (gitignored) points at the SDK.

Stack: Gradle 9.9.4, AGP 9.5.3, Kotlin 2.5.0, compileSdk 37 (minor 2) and targetSdk 37, minSdk 29, Room 2.8.5. Tests are JUnit4 with `kotlinx-coroutines-test` and MockWebServer3. Test names cannot contain `:`. Room schema JSON lives in `app/schemas/` and must be committed with any entity change (database version is 2). `versionCode` is derived from `version.properties`, so an older version will not install over a newer one.

### Devices

| Device | Details | Version |
|---|---|---|
| Phone (old) | Samsung SM_S911U1 | 1.16.0 |
| Phone (new, 2026-12-25) | Samsung SM_S911B, Android 17 | 1.5.0 |
| Tablet | Lenovo TB361FU, Android 16 | 1.15.0 |

- Use `~/Android/Sdk/platform-tools/adb` (the system `adb` is older). All three are paired with this machine over **wireless debugging**. `adb mdns services` shows each device's current address and connect port. Pairing again needs the port and 6-digit code from the pairing dialog.
- Install with `adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk` and check `dumpsys package com.localgallery | grep versionName`.
- The old phone has limited (selected photos) access and no photo-location access. Opening the app there syncs automatically if the NAS is reachable; which share it points to is not known.
- The wireless debugging port changes often, and a connection can drop during an install; check `adb mdns services` and retry. `adb -s` also accepts the mDNS name it lists, and a command aimed at a disconnected device waits for ever, so use `timeout`.
- All were installed with this machine's `~/.android/debug.keystore`; keep it. **Never uninstall without asking**: it wipes NAS settings, the pinned certificate and the database.
- The debug build allows `adb shell run-as com.localgallery cat files/sync-log.txt`. The log has the address and login already replaced with `[hidden]`.
- Screenshots of the NAS settings screen can capture the password if it is shown. Read screen text with `uiautomator dump` and filter it instead.

### NAS address

The WebDAV service is on **HTTPS port 5001**, and the address needs a shared folder: `https://<nas>:5001/<share>/`. Port 443 answers **HTTP 501**. Devices set to different shared folders are separate libraries. The new phone uses the new share; see "Current state".

`mockup/icon/` (untracked) holds the script and images used to design the app icon. The icon itself is `res/drawable/ic_launcher_foreground.xml` and `_background.xml`.

## Photo details

`ui/details/` holds the Details sheet shared by the viewer and the grid's selection bar. `MediaStoreSource.readMetadata` reads EXIF (AndroidX ExifInterface) or the video header; location needs `ACCESS_MEDIA_LOCATION`. `DetailsRows.kt` is the pure, tested formatting.

## Features added since 1.8.0

- **Albums tab:** sort by name (default) or date created (the oldest item's date), saved in the `view_settings` DataStore; "Jump to album" scrolls to a name prefix (`ui/folders/AlbumSorting.kt`).
- **Album editing** (`data/AlbumEdits.kt`: pure `AlbumEdits` and `AlbumEditor`; `ui/folders/AlbumDialogs.kt`): the Albums tab has New album and a menu on each album with Rename, Move and Delete, all including subfolders. New albums go under `Pictures/`: name it, then pick photos on the Pictures tab. Rename and move go through `GalleryRepository.moveItems`, so sync sends `MOVE` and the move limit does not hold them on this device. Delete uses the normal delete flow. Folders to sync follows the album, keeping the old entry while a delete or an unmoved file is still under it; a new album is ticked if any chosen photo was synced. `DCIM/`, `Pictures/` and `Movies/` cannot be changed, folders outside them can only be deleted, albums are never merged, and limited photo access sends the user to app settings instead.
- **Pictures toolbar:** one line with the mode drop-down, folder buttons and menu. Modes (`GalleryMode`): **Manage** (Move, Delete, Details, Check duplicates; the default every start), **Compare** (Compare, Details, Check duplicates) and **Share** (Share, Details).
- **Compare** (`ui/compare/CompareScreen`): 2 to 4 items, linked zoom for photos, muted video playback.
- **Remove duplicates** (menu in Compare mode): extra copies identical by full SHA-256 are removed permanently from the device after confirmation; records, the NAS and the other device are untouched. It refuses to run without All files or photo-location access.
- **Likely duplicates and Check duplicates** (`data/Fingerprint.kt`): a 32x32 grey picture per photo, five per video, mean difference at most 10. Videos must also be within 500 ms in length. Fingerprints are cached by content hash in `filesDir/fingerprints.txt`; delete it if the method changes. Trimmed copies are not found. No "identical" verdict exists, because identical files share one record.
- **Name conflicts** (`sync/NameConflict.kt`, `SyncEngine.resolveConflict`, `ui/conflicts/`): clashes found by a sync are stored in `filesDir/conflicts.txt` and opened from Menu or the sync log. Keep both renames the device's file. Keep this device's trashes the NAS file (the other device then removes its copy). Keep the NAS one first copies the device's file to NAS `.trash/`; that copy is not listed in Recently deleted.
- **Download types** (`data/local/MimeTypes.kt`): Android renames a new file whose type does not fit its extension, so the type matching the extension is used.

## How sync works now

All sync logic is in `sync/`. UI never touches Room, MediaStore or OkHttp.

- **`SyncScope`**: the folders the user ticked in Menu > Folders to sync. A folder includes its subfolders. Nothing selected means nothing syncs and no network call is made. Files outside the scope are never uploaded, moved or deleted; moving a file out of a synced folder is not treated as a delete. `countOutside` tells the delete dialog how many selected photos are outside it.
- **`Reconciler`** (pure): decides per content hash what to do: upload, download, mark synced, move either way, delete either way, tombstone. Last-write-wins on `updatedAtMillis`.
- **`DeleteFuse`**: more than 10 deletes, or more than 10% of the selected library, holds the whole delete batch and shows a confirmation dialog. The rest of the sync still runs. Deletes the user confirmed inside the app (`MediaEntity.userDeleted`) are treated as already approved and skip the fuse; deletes from the other device and files that vanish outside the app still go through it.
- **Move limit** (`MoveFuse` in `sync/Reconciler.kt`, `data/MoveApprovals.kt`, `ui/gallery/MovePreview.kt`): more than 10 unapproved moves in a run, on the device or the NAS, holds all of them, including on a first sync and Check NAS. No percentage rule. The rest of the sync runs. `SyncController.heldMoves` is separate from `SyncState`, so held deletes and held moves can both wait; the delete dialog shows first. **Move** saves approvals keyed by hash, side and destination in `filesDir/move-approvals.txt`, so a resumed run does not ask again. Moves and Keep both renames made in the app are approved as they happen. **Not now** changes nothing.
- **`SyncEngine`**: one run at a time. Steps: reachability, local scan, manifest, plan, fuse and move limit, execute (state saved after every action), commit manifest (re-read, merge, write, verify). The first sync against a NAS never deletes (`lastSyncMillis == null`). It also has `listDeleted` and `restore` (below).
- **Run order and parallelism**: moves, downloads and the other short steps run one at a time, then uploads **three at a time**, then deletes. The index is saved every 100 changes or 60 seconds (a timer covers long uploads) and at the end. A full NAS or a lost connection starts nothing new; running uploads finish. `Run`'s shared state is locked, and only one index write happens at a time: keep it that way when adding to it.
- **Stop** (`SyncController.stop`, `SyncState.Stopped`, `StopSyncReceiver`): on the status pill and the sync notification. Only uploads and downloads are interrupted (`WebDavNasClient.execute` closes the call). Finished work is indexed. The stopped flag is stored, so nothing restarts until pull-to-refresh, Resume, Check NAS or confirming held deletes (`userRequested`).
- **Cut-off uploads**: when an upload finds a shorter file at its path that is the exact start of the local file, it moves it to `.trash/` and uploads again. Any other name clash is skipped.
- **Folders to sync**: lists device folders plus folders with live files in the NAS index (`SyncEngine.listFolders`), with counts for each. Select all / Clear all covers every listed folder.
- **`SyncController`**: owns state; triggers are app start (throttled to once a minute), pull-to-refresh, an edit in the app, and `SyncWorker`. A connection lost mid-run is `Interrupted`, shown as "Sync paused after X of Y. It will continue when your phone is on Wi-Fi", and a Wi-Fi-only `SyncWorker` finishes it. If a sync is already running when the user edits, the edit waits for the next trigger.
- **NAS full** (`NasError.InsufficientStorage`, `SyncOutcome.NasFull`, `SyncState.NasFull`): HTTP 507 on an upload stops the run at the first refusal, saves the index for what finished, and leaves the rest `PENDING_UPLOAD`. A full NAS that also refuses the index write is reported as full too. The user sees the status pill, a "Your NAS is full" notification (channel "Sync problems"), and `SyncWorker` does not retry. Nothing is deleted.
- **Status pill and sync log** (`SyncPills`, `SyncLog`, `SyncLogScreen`): a one-line pill at the top of the Pictures tab maps every `SyncState` to text and colour; the last result (time, skipped count, not-backed-up count) is stored in DataStore (`NasSettingsStore.lastSync`) so it is right after a restart. Tapping it, or Menu > Sync log, opens a read-only log (newest first, "Problems only" filter, Copy). The screen keeps the last 500 entries; `filesDir/sync-log.txt` can hold up to 1,000 lines before it is cut back to 500. Before an entry is stored, `SyncController.hideSecrets` has told the log to replace the NAS URL, host, user name and password with `[hidden]`; values under 4 characters are not hidden.
- **Foreground service** (`SyncForegroundService`, `SyncNotifications`): a "Syncing photos" notification with progress plus CPU and Wi-Fi locks, so locking the screen does not stop a sync. The first sync asks for notification permission once.
- **Check NAS** (`verifyNas` in the engine, Menu card): lists the NAS (`NasClient.listFiles`, `NasListing` parser), re-uploads files that are gone from the NAS but still on the phone, reports files missing everywhere, and counts unknown NAS files. It never deletes or trashes anything.
- **Delete and move in the app** (`GalleryRepository.deleteItems`, `confirmDeleted`, `moveItems`; UI in the viewer's action pill and the gallery's selection bar; dialogs in `ui/gallery/EditDialogs.kt`): a delete removes the file from the phone (Android's own approval prompt when All Files access is not granted) and leaves a `PENDING_DELETE` row flagged `userDeleted`; the next sync moves the NAS copy to `.trash/`. A move changes the `MediaStore` location and queues `PENDING_MOVE`; sync sends a WebDAV `MOVE`, never re-uploading. A name clash on move gets a numeric suffix (`MoveTargets.uniqueName`). Allowed target roots (`MoveTargets.allowedRoots`): photos `DCIM/` and `Pictures/`, videos also `Movies/`. Each edit starts a sync straight away; offline it stays queued in Room.
- **Recently deleted** (Menu row; `RecentlyDeletedViewModel`/`Screen`, `SyncEngine.listDeleted` and `restore`, `SyncController.loadDeleted` and `restore`): lists items the NAS manifest marks deleted inside the synced folders, from the NAS (so it needs the NAS; text list, no thumbnails). Restore moves each file from `.trash/` back to its original place (WebDAV `MOVE`, no upload), marks the manifest entry live with a fresh `updatedAtMillis`, then syncs so the phone downloads it; the other device does the same on its next sync. A taken name gets a suffix. The trashed copy is found by name and size, because the NAS client renames the newer file `name (trashed N).ext` when an older same-name file is already in the trash.
- **NAS layout**: media at `{base}/{relativePath}{displayName}`; trash at `.trash/...`; index at `.gallery_index/manifest.json`. The app trusts the manifest, which is why files removed from the NAS by hand are not noticed by a normal sync; use Check NAS, or delete `.gallery_index` on the NAS to force a full re-upload. A QNAP may hide dot-folders such as `.trash`; turn on hidden files to see them.

## Things that will bite you

- **Joining a device to a NAS with a different folder layout moves its files** (see above). Since 1.16.0 more than 10 moves wait for confirmation, but 10 or fewer still run without asking. Check the layouts match before Select all.
- **An in-app move still waiting to sync when a device is updated to 1.16.0 has no saved approval**, so more than 10 of them will be asked about once.
- **The sync log is too short to undo a large run.** Older entries drop off, so a big run cannot be reconstructed from it. Pull the file early if you need the history.
- **Records can disagree with the file** although size and date match. On the tablet, seven photos had been hashed with their location fields blanked (how Android shows a file to an app without location access; most likely they were scanned before permissions were settled, not confirmed). Upload now re-reads such a record if the NAS has never seen it, and tombstones the old one (`SyncEngine.repair`). Records already on the NAS are not repaired; if one is stale, a delete from the other device would keep the local file and report a mismatch.
- **Location access on the phone.** The phone does not show `ACCESS_MEDIA_LOCATION` as granted, yet a sample of 80 photos (24 with coordinates) had all been read as the originals. Keep this in mind if backups ever lack location data.
- **Upload speed is limited by the NAS or its link.** Measured 3.4 to 3.7 MB/s one at a time and 3.6 MB/s with three at once. The tablet's Wi-Fi was at 325 Mbps or more with data queued; during the upload the NAS answered ping in about 96 ms against 4 ms for the router. How the NAS is connected is not known. The 2 to 3 times target of #29 was not met.
- **The Pictures tab shows every photo on the phone**, not only the synced folders. Deleting a photo from an unsynced folder removes it from the phone only; the NAS is never told, so nothing lands in `.trash/` (the delete dialog now warns about this). Photos deleted from unsynced folders cannot be restored from the NAS.
- **Android 17 local-network permission.** Apps targeting 37 are silently blocked from local addresses without `ACCESS_LOCAL_NETWORK` (connections just hang and look like a timeout). It is declared and requested at runtime on the first Test connection.
- **Emulator networking.** The emulator app cannot reach the host at `10.0.2.2`. Use `adb -s emulator-5554 reverse tcp:8080 tcp:8080`, a `localhost` URL, and `adb shell pm grant com.localgallery android.permission.ACCESS_LOCAL_NETWORK`. Target devices explicitly (`adb -s ...`) when a phone and the emulator are both attached.
- **Emulator test setup (not in the repo).** Earlier sessions used a small file-backed Python WebDAV server and scripted taps. The server lived in a session scratchpad and is gone; recreate one if needed. Prefer `uiautomator dump` to find tap coordinates instead of guessing; blind taps landed on the wrong screens several times. Start the emulator and server with `setsid nohup ... & disown`, record the real pids (`ss -ltnp`, `pgrep`), and stop only those. No emulator is installed on this machine yet.
- **Full-library upload.** The tablet's first upload is over 5,000 items and takes hours.
- **Small libraries and the fuse.** With under about 100 selected items, a single delete can exceed 10%, so the fuse trips often for deletes that did not come from the app. This is intended.
- **Skipped items.** Downloads into folders Android does not allow for media, and same-name different-content clashes (including a restore whose name is taken on the phone), are skipped and logged, never overwritten. Clashes can be settled under Name conflicts.
- **Identity.** A photo's id is a fast hash (size plus first and last 64 KB). The full SHA-256 is stored in the manifest and verified on download and on re-adoption. `CLAUDE.md` asks for a full hash check before every upload or delete; uploads currently re-check the fast hash and record the full one, not compare against a stored one.
- **Moves of files other apps created** need All Files access; without it the app reports the failure and explains why. The allowed move roots for videos into `Pictures/` come from memory of Android's rules and have not been tried on a device.
- **The other device follows an album rename or move only if the new folder is ticked there.** Otherwise it keeps its copy where it was and stops syncing it.
- **Identical copies share one record**, so an album rename, move or delete leaves a second copy in the folder behind, and after a delete it can reappear. Run Remove duplicates first.
- **Restore edge case.** If the NAS accepts the file move but the manifest write then fails, the file is back on the NAS while the index still says deleted, and a second restore reports "not in the trash". There is no repair yet.
- **Not built yet.** No undo snackbar right after a delete; no emptying or purging of the NAS trash (it only grows, by design, since that would really delete files); the move dialog does not warn when a move leaves the sync scope.

## What is verified, and where

- **Real phone and NAS:** NAS settings and certificate pinning, test connection, folder selection, upload (the log showed 1626 changes and no problems on 2026-12-24).
- **Real tablet and NAS (1.3.0 to 1.5.0):** install, NAS setup on port 5001, a large upload, Stop from the app and Resume, three simultaneous upload connections, repair of seven out-of-date records. About 4,200 actions of that upload were still to run when this was written.
- **Unit tests (333, all passing):** album editing, the move limit and preview, album sorting, gallery modes, duplicate removal and fingerprint matching, sync progress labels, name conflicts and download types, plus the sync rules in `CLAUDE.md`, scope, Check NAS, delete and move, restore, NAS full, status pill and log, NAS folder listing, Select all, Stop (including after a restart), cut-off upload repair, parallel uploads, out-of-date record repair, and the Details lines.
- **Emulator against a stand-in WebDAV server (before Milestone 4):** first sync, downloads, moves, deletes through the fuse, screen lock and dropped connection, Check NAS.
- **Since 1.8.0, confirmed on the tablet:** Check duplicates, delete reaching the NAS trash, the likely-duplicates list, the mismatched-type downloads, the one-line toolbar.
- **Not yet checked on a device:** Compare zoom and video playback; exact duplicate removal; the three name-conflict choices; the image/video sync label; albums sort and jump with the keyboard up; the move preview dialog and its pill; all the album screens (New album, Rename, Move, Delete); the toolbar on a phone; Stop from the notification; how the real NAS treats a cut-off upload; downloading a NAS-only folder to a second device; NAS-full alert (does the QNAP answer 507?); delete, move and Recently deleted restore on the real NAS; the worker resuming by itself; Check NAS in detail.

## Suggested next steps

1. Install 1.17.0 when the owner asks (the tablet first) and try New album, Rename, Move and Delete on a few photos. Then check the same change arrives on the NAS without re-uploading.
2. Try the move preview: move more than 10 files between synced folders outside the app, sync, and choose Not now.
3. Try the name-conflict choices on a real clash, starting with Keep both.
4. Run Menu > Check NAS on the new phone, then do the NAS cleanup.
5. Issues worth writing when the owner wants them (none written): block sync when the address has no share name and fix that 403 message; keep a full record of each run's moves.
6. Before any more upload speed work, find out how the NAS is connected and check its link speed, CPU and disk during an upload.
7. Smaller follow-ups: a clearer message for HTTP 501, the out-of-date text on the NAS settings screen ("syncing arrives in a later update"), an Undo after deleting, a warning when a move leaves the sync scope, a repair for the restore index-write edge case, a full-hash check before upload.
