# CLAUDE.md — Android Gallery (Local‑First, WebDAV‑backed)

## Project Overview
A native Android gallery app (Kotlin, Jetpack Compose, Material 3) for a personal Android phone and tablet.
- **Storage model:** Both devices hold **full local copies** of photos/videos in shared storage (`MediaStore`).
- **Source of Truth:** A home NAS (accessed via WebDAV over HTTP/HTTPS when on the home network) acts as the central hub and sync index.
- **Sync trigger:** Opening the app (or pull‑to‑refresh) checks NAS reachability and triggers a two‑way delta sync. Offline edits (deletes, moves) are queued locally in Room and flushed upon reconnection.

---

## Tech Stack & Libraries
- **Language / Min SDK / Target SDK:** Kotlin 2.x, `minSdk = 29`, `targetSdk = 35` (or latest installed SDK).
- **UI:** Jetpack Compose, Material 3, adaptive layouts (`WindowSizeClass`: bottom bar on Phone, navigation rail + wider grid on Tablet).
- **Async / State:** Kotlin Coroutines, `StateFlow` / `Flow`, ViewModel (`lifecycle-viewmodel-compose`).
- **Local DB:** Room (SQLite) with KSP.
- **Image/Video Loading:** Coil (`coil-compose`, `coil-video`).
- **Networking:** OkHttp implementing a custom lightweight WebDAV client (`GET`, `PUT`, `MOVE`, `DELETE`, `PROPFIND`).
- **Background Work:** WorkManager (`NetworkType.UNMETERED` constraint for finishing large transfers if the app is backgrounded).
- **Settings / Secrets:** Preferences DataStore + Android Keystore (for NAS URL, username, password).
- **DI:** Hilt (or manual `AppContainer` — keep it simple unless Hilt is already configured).

---

## Versioning
The version is `Major.Minor.Patch` and lives in `version.properties`; the build reads it and the Menu page shows it. Update it as part of the change itself:
- **Minor:** add 1 for every new feature or fix (each issue), and reset Patch to 0.
- **Patch:** add 1 for each later small change that smooths problems in the feature or fix being worked on.
- **Major:** change only when the owner says so.

---

## Architecture Rules (Strict)
1. **Clean separation of layers:** UI (`ui/`) never talks directly to `MediaStore`, Room, or OkHttp. All data flows through repositories (`data/`), and sync logic lives exclusively in `sync/`.
2. **Identity by Content Hash, NOT Path:**
   - Every media item is uniquely identified by `contentHash` (SHA‑256 of file content; fast‑path fallback allowed during scan using size + first/last 64 KB, verified with full SHA‑256 before upload/delete).
   - Moving a photo between folders updates its `relativePath` and `displayName` — it MUST NOT re‑upload or re‑download raw image bytes.
3. **Tombstones for Deletions:**
   - Never hard‑delete a row from Room when the user deletes a photo. Mark `syncState = PENDING_DELETE` and record `deletedAt` so the deletion propagates to the NAS and the peer device.
4. **Safety First (No Accidental Mass Deletes):**
   - On the NAS, "delete" means issuing a WebDAV `MOVE` to `.trash/{relativePath}` (soft‑delete), **NOT** HTTP `DELETE`.
   - **Safety Fuse:** Before executing remote‑to‑local or local‑to‑remote deletions, if a single sync run plans to delete **more than 10 files OR more than 10 % of the library**, abort the delete batch and emit a `SyncState.AwaitingDeleteConfirmation(items)` state for the UI.
5. **Scoped Storage Handling:**
   - Support standard `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO` / `ACCESS_MEDIA_LOCATION` permissions.
   - Because this is a personal sideloaded app, include `MANAGE_EXTERNAL_STORAGE` in `AndroidManifest.xml` (with an in‑app prompt to grant All Files Access in Settings) so propagated deletes and folder moves from the NAS execute silently without repetitive OS confirmation popups. Gracefully fall back to `MediaStore.createDeleteRequest()` if not granted.
6. **Swappable NAS Backend:**
   - Hide all WebDAV calls behind a `NasClient` interface so the protocol can be swapped later without touching `SyncEngine`.
7. **One Milestone at a Time:**
   - Do not implement future milestones ahead of schedule. After finishing a milestone, run the build and unit tests, summarize changes, and stop for review.

---

## Package Structure
```
app/src/main/java/com/localgallery/
├── LocalGalleryApp.kt          # App entry, WorkManager init, AppContainer
├── di/
│   └── AppContainer.kt         # Manual dependency graph
├── data/
│   ├── local/
│   │   ├── GalleryDatabase.kt  # Room database
│   │   ├── MediaEntity.kt      # Room entity (hash PK, path, state, etc.)
│   │   ├── MediaDao.kt         # Queries & state updates
│   │   └── MediaStoreSource.kt # Scans, reads, writes, moves, deletes local media
│   ├── remote/
│   │   ├── NasClient.kt        # Interface for remote ops
│   │   ├── WebDavNasClient.kt  # OkHttp WebDAV implementation
│   │   └── ManifestDto.kt      # JSON model for .gallery_index/manifest.json
│   ├── prefs/
│   │   └── NasSettingsStore.kt # NAS URL, credentials (encrypted), last sync time
│   └── GalleryRepository.kt    # Single source of truth exposed to ViewModels
├── sync/
│   ├── Hasher.kt               # SHA‑256 streaming file hasher
│   ├── SyncEngine.kt           # Core delta‑sync algorithm + safety fuse
│   ├── SyncWorker.kt           # WorkManager wrapper
│   └── SyncState.kt            # Sealed class: Idle, Checking, Syncing, Error, etc.
└── ui/
    ├── theme/                  # Material 3 theme
    ├── navigation/             # Adaptive Nav (BottomBar / NavigationRail)
    ├── gallery/                # Main grid, pull‑to‑refresh, sync status banner
    ├── viewer/                 # Fullscreen pager, zoom, delete, move‑to‑folder
    ├── folders/                # Folder/album list view
    └── settings/               # NAS config, connection test, permissions, sync log
```

---

## Database & Manifest Contract

### Room `MediaEntity`

| Column | Type | Description |
|--------|------|-------------|
| `contentHash` | `TEXT` (PK) | SHA‑256 of file content (fallback allowed). |
| `displayName` | `TEXT` | File name (e.g., `IMG_20240715_1234.jpg`). |
| `relativePath` | `TEXT` | Path relative to NAS base (e.g., `DCIM/Camera/`). |
| `mimeType` | `TEXT` | MIME type detected from file. |
| `sizeBytes` | `INTEGER` | File size. |
| `dateTakenMillis` | `INTEGER` | EXIF capture time (or file system timestamp). |
| `lastModifiedMillis` | `INTEGER` | Last‑modified timestamp of the file on NAS. |
| `mediaStoreId` | `INTEGER?` | Android `MediaStore` row ID (null if only known from remote tombstone). |
| `syncState` | `INTEGER` | Enum: `SYNCED`, `PENDING_UPLOAD`, `PENDING_MOVE`, `PENDING_DELETE`, `DELETED_TOMBSTONE`. |
| `updatedAtMillis` | `INTEGER` | Timestamp of last sync update (used for last‑write‑wins). |

### NAS Layout

- Media files live at `{nasBaseUrl}/{relativePath}{displayName}`.
- Soft‑deleted files live at `{nasBaseUrl}/.trash/{relativePath}{displayName}`.
- Sync manifest lives at `{nasBaseUrl}/.gallery_index/manifest.json` containing:
  ```json
  {
    "revision": 42,
    "updatedAtMillis": 1726502400000,
    "items": {
      "abc12d…": {
        "relativePath": "DCIM/Vacation/",
        "displayName": "beach.jpg",
        "mimeType": "image/jpeg",
        "sizeBytes": 3245789,
        "dateTakenMillis": 1720000000000,
        "updatedAtMillis": 1726502300000,
        "isDeleted": false
      }
    }
  }
  ```

---

## Sync Algorithm Rules (`SyncEngine`)

1. **Reachability check:** Send a lightweight `HEAD` or `PROPFIND` to `{nasBaseUrl}` with a 3‑second timeout. If unreachable, return `SyncState.Offline` immediately without errors.
2. **Local scan:** Query `MediaStoreSource` for images/videos, hash new or modified files, insert/update Room rows. Detect locally moved files by matching `contentHash` against a new `relativePath` (mark `PENDING_MOVE`).
3. **Fetch remote manifest:** Download `.gallery_index/manifest.json` (if missing, initialize empty revision 0).
4. **Reconcile per `contentHash` (last‑write‑wins using `updatedAtMillis`):**
   - **Local only (`PENDING_UPLOAD`):** `PUT` file to NAS → update manifest → mark `SYNCED`.
   - **Remote only (`!isDeleted`):** `GET` file from NAS into `MediaStore` at `relativePath` → mark `SYNCED`.
   - **Exists on both, different `relativePath`:**
     * If local `updatedAtMillis > remote.updatedAtMillis`: WebDAV `MOVE` on NAS → update manifest.
     * If remote `updatedAtMillis > local.updatedAtMillis`: update local `MediaStore` `RELATIVE_PATH` → update Room.
   - **Marked deleted locally (`PENDING_DELETE`):** Soft‑delete on NAS (`MOVE` to `.trash/`) → set `isDeleted = true` in manifest → mark `DELETED_TOMBSTONE`.
   - **Marked deleted remotely (`isDeleted = true`):** Queue for deletion safety fuse → delete local `MediaStore` entry → mark `DELETED_TOMBSTONE`.
5. **Commit manifest:** Upload updated `manifest.json` with `revision + 1` back to the NAS only if changes occurred.

---

## Implementation Milestones (Execute Sequentially)

| Milestone | Goal |
|-----------|------|
| **1** | Project skeleton & local gallery UI. Configure Gradle dependencies (Compose, Material 3, Room, Coil, OkHttp, WorkManager, DataStore, kotlinx‑serialization). Build `MediaStoreSource`, `GalleryDatabase`, `Hasher`, `GalleryRepository`. Build adaptive `GalleryScreen` (grid + folder filter + pull‑to‑refresh stub), `ViewerScreen`, and permissions onboarding. |
| **2** | Settings & WebDAV client. Build `NasSettingsStore` and `SettingsScreen` (URL, username, password, “Test Connection” button, `MANAGE_EXTERNAL_STORAGE` status toggle). Implement `WebDavNasClient` supporting `checkConnection`, `getFile`, `putFile`, `moveFile`, `ensureDirectory`, and `trashFile`. |
| **3** | Core sync engine & manifest reconciliation. Implement `SyncEngine` with pure reconciliation logic separated from Android framework classes so it is unit‑testable. Implement the deletion safety fuse and confirmation dialog. Wire pull‑to‑refresh and app‑open (`Lifecycle.Event.ON_START`) triggers to `SyncEngine` + `SyncWorker`. |
| **4** | Move & delete actions in UI. Add Delete (to tombstone) and Move‑to‑Folder actions in `ViewerScreen` and multi‑select mode in `GalleryScreen`. Ensure offline edits queue cleanly and flush when the NAS becomes reachable. |
| **5** | Polish & edge cases. Add a visible Sync Status pill/banner (Offline, Syncing X/Y, Last synced timestamp, Error details). Add a read‑only Sync Log screen in Settings for easy debugging. |

---

## Build & Testing Instructions

### Commands
```bash
# Compile debug APK
./gradlew assembleDebug

# Run unit tests
./gradlew testDebugUnitTest

# Install on connected device
./gradlew installDebug
```

### Testing Rules (required for Milestone 3+)
All tests live in `app/src/test/` and use a fake `NasClient` and fake `MediaStoreSource`.

1. **New local photo uploads** to NAS → `PUT` → manifest updated → row marked `SYNCED`.
2. **New remote photo downloads** to device → `GET` → file appears in `MediaStore` → row marked `SYNCED`.
3. **Local move** propagates to NAS via `MOVE` without calling `putFile`.
4. **Remote move** propagates locally without calling `getFile`.
5. **Local delete** moves remote file to `.trash/` and writes tombstone.
6. **Remote delete** removes local copy.
7. **Conflict resolution** picks the newer `updatedAtMillis`.
8. **Safety fuse** pauses sync when >10 % or >10 files are queued for deletion.
9. **Offline mode** preserves pending states without crashing or losing data.

### Code quality
- Keep all files formatted (`ktfmt` or `clang-format`).
- Avoid deprecated Android APIs.
- Never swallow exceptions silently in the sync layer (log them to the sync log and surface a user‑readable error).

---

## Quick Tips Before Starting Claude Code
1. **Start by checking your NAS WebDAV URL** (e.g., `https://192.168.1.50:5006/Photos/`) so you can verify **Milestone 2's "Test Connection" button** against the real server before moving to Milestone 3.
2. **Tell Claude Code explicitly:** *"Read `CLAUDE.md` and implement Milestone 1 only. When done, run `./gradlew assembleDebug` and wait for my review."* That keeps the diffs clean and easy to inspect.
