# Plan: Native Android app for Arkaine (`Android.Arkaine`)

> Revision 2: the app talks to the **Arkaine backend**, not B2 directly. (Revision 1 went direct to B2, which would have lost server-side thumbnails, favourites and tags.)

## 1. Goals / non-goals

**Goals**
- Native Kotlin app (not a WebView wrapper) using the same HTTP API as `Client.Arkaine`.
- Full read parity with the web client: login (incl. 2FA), folder browsing, thumbnails, image/video/audio viewing, favourites, tags.
- GitHub Actions job that builds a signed APK and attaches it to a GitHub Release for sideloaded testing.

**Non-goals (for now)**
- Play Store publishing (no AAB/store listing).
- Admin screens (thumbnail/conversion jobs, SignalR hubs) and uploads/ingest.
- Passkey login (v1 uses password + TOTP; see §10).
- iOS.

## 2. Why the backend, and what it gives us

The backend already does everything the app needs and keeps B2 credentials server-side (`B2_KEY_READ` never leaves the server). Endpoints (cookie auth, roles `User, Admin`, except login):

| Purpose | Endpoint | Notes |
|---|---|---|
| Login | `POST /login` `{username,password,remember}` → `true` if 2FA required, `false` if signed in; 401 on failure | `UserApis.cs` |
| 2FA | `POST /twofactorauth` `{code,remember}` → `{userName,isAdmin}` | Also warms the server's B2 token cache |
| Session check | `GET /loggedin` → `{userName,isAdmin}` (401 if not logged in) | Use on launch |
| Logout | `GET /logout` | |
| List folder | `POST /files` `{prefix, delimiter:"/", startFileName, maxFileCount}` → B2-style `{files[], nextFileName}`; each file: `fileName, contentType, contentLength, action ("folder"/"upload"), fileId, preview, previewWidth, previewHeight, favourite, tags[]` | `B2Apis.cs`; prefix starting `Favourites` is the favourites pseudo-folder |
| Thumbnail | `GET /preview/{path}` → JPEG with `ETag`/`Last-Modified`, `Cache-Control: private, max-age=7d` (404 = not generated yet) | Use `file.preview` |
| Original media | `GET /stream/{path}` → proxied B2 stream, **Range supported** | Video seeking works; folder cover is `{folder}/thumb.jpg` |
| Favourites | `PUT`/`DELETE /favourite` `{fileName}`; `GET /favourites` | `FavouriteApis.cs` |
| Tags | `POST /tags/add` `{name,fileName,timeStamp}`; `DELETE /tags/delete/{id}` | `TagApis.cs` |
| Profile / 2FA mgmt | `GET /profile`, `/profile/2fa/*` | Optional |

Mirror the DTOs from `Client.Arkaine/src/models/*.ts` and the calls in `Client.Arkaine/src/services/arkaine.service.ts` (the contract the web client already uses). Confirm the exact `/files` request field names against `FilesRequest.cs` when writing DTOs.

## 3. Authentication design

- The server uses ASP.NET cookie auth (`HttpOnly`, `Secure`, `SameSite=Strict` in prod, `MAX_COOKIE_LIFETIME` days). SameSite/CORS only constrain browsers, so a native OkHttp client works with a normal cookie jar: **no server changes needed for v1**.
- Implement a **persistent `CookieJar`** (stored encrypted; `remember=true` yields a persistent cookie) so the user stays signed in across restarts.
- Any 401 → clear cookies and route to login.
- Share one `OkHttpClient` (with the cookie jar) between Retrofit, Coil (thumbnails) and Media3 (`OkHttpDataSource`) so `/preview` and `/stream` are authenticated and Range requests work.
- Server base URL is entered on first run (HTTPS required). The password is never stored, only the session cookie.
- Optional app lock via `BiometricPrompt`.

**Verify early (milestone 1):**
- `UseIPFilter(ACCEPT_IP_RANGE)` – if production restricts client IPs, a phone on mobile data will be rejected. Widen the range, use a VPN, or adjust (`IPFilter.cs`).
- The app must reach the server via the same public HTTPS URL/proxy as the web client (`TRUSTED_PROXY`).
- Check `Program.cs` for any Origin/antiforgery checks on state-changing routes that a non-browser client would fail.

## 4. Tech stack

- Kotlin, Jetpack Compose (Material 3), single-activity MVVM.
- Retrofit/OkHttp + kotlinx.serialization (B2's `contentLength` may arrive as number or string; see `ContentLengthCoverter.cs`).
- Coil 3 for thumbnails (disk cache honours the server's `Cache-Control`/`ETag`).
- AndroidX Media3 ExoPlayer for video/audio.
- Paging 3 for listing (`nextFileName` → `startFileName`), Hilt, DataStore + Keystore-backed encrypted storage.
- Min SDK 26; compile/target latest stable; Gradle Kotlin DSL + version catalog.
- Tests: JUnit + MockWebServer.

Location: `Android.Arkaine/` at repo root (sibling of `Client.Arkaine`, `Chrome.Arkaine`).

## 5. Architecture

```
Android.Arkaine/app/src/main/java/.../
  data/api/    ArkaineApi (Retrofit), dto/, PersistentCookieJar, 401 handling
  data/repo/   AuthRepository, FilesRepository (PagingSource), FavouritesRepository, TagsRepository
  data/store/  ServerConfigStore (base URL), CookieStore
  domain/      ArkaineFile (port of arkaine-file.ts: isImage/isVideo/isAudio/isDirectory,
               url={base}/stream/{fileName}, preview={base}/preview/{encoded segments})
  ui/          setup, login (+2FA), browser (grid + breadcrumbs), image viewer, player,
               favourites, tags, settings
```

Port notes from the web client:
- URL-encode each path segment for `/preview/` (as `ArkaineFile` does).
- Folders have `action == "folder"`; cover is `{fileName}thumb.jpg`; Favourites folder is `prefix = "Favourites"`.
- Use `previewWidth`/`previewHeight` to reserve tile size (as `useMasonry.ts`).
- `/preview` 404 → placeholder, don't cache the failure.

## 5a. Caching

- **Thumbnails (`/preview`):** Coil disk cache in the app's `cacheDir`, persisted across launches. The server sends `Cache-Control: private, max-age=7d` plus `ETag`/`Last-Modified`, so for 7 days no request is made; afterwards the app revalidates and normally gets a cheap `304`. Cap at ~500 MB (configurable in Settings); least-recently-used files are evicted. Don't cache 404s (thumbnail not generated yet).
- **Full images (`/stream`):** cached per the server's `private, max-age=1h`. Optionally extend with a Coil/OkHttp network interceptor if a longer window is wanted.
- **Video/audio:** no cache in v1 (ExoPlayer streams with Range). Optional later: Media3 `SimpleCache` with an LRU evictor and a separate size cap.
- **Storage and privacy:** cache is app-private, so other apps can't read it, and is excluded from backups. Android may purge `cacheDir` under low storage; the app simply re-downloads.
- **Clearing:** Settings has a "Clear cache" button (image + HTTP cache), and logout clears the cache so a different user never sees previous content.
- **Listings:** `/files` responses are not persisted in v1 (they change with favourites/tags); folder state is kept in memory only.

## 6. Milestones

1. **Scaffold + CI** – empty Compose app, Gradle wrapper, Android workflow (§7) producing a downloadable APK; prove connectivity to the real server (IP filter, TLS).
2. **API client + auth** – DTOs, cookie jar, login/2FA, session restore, global 401 handling; MockWebServer tests.
3. **Browser** – paged listing, breadcrumbs, folder covers, Coil thumbnails with disk cache (§5a), grid/masonry.
4. **Viewers** – zoomable image pager, Media3 video/audio with seeking.
5. **Favourites + tags** – toggle, Favourites folder, add/delete tags (incl. video timestamps).
6. **Polish** – biometric lock, offline/error states, settings (server URL, log out, clear cache), icon from `Client.Arkaine/public/icon.png`, theme from `_tokens.scss`.
7. **Release hardening** – R8, signed release, version stamping, README.

## 7. GitHub Actions: Android build

New `.github/workflows/android.yaml`.

Triggers:
- `pull_request` / push to main touching `Android.Arkaine/**` → unit tests + debug APK as a workflow artifact.
- Tags `android-v*` and `workflow_dispatch` → signed **release** APK attached to a GitHub Release.

```yaml
name: Android
on:
  workflow_dispatch:
  pull_request: { paths: ['Android.Arkaine/**', '.github/workflows/android.yaml'] }
  push:
    branches: [main]
    paths: ['Android.Arkaine/**', '.github/workflows/android.yaml']
    tags: ['android-v*']

jobs:
  build:
    runs-on: ubuntu-latest
    permissions: { contents: write }
    defaults: { run: { working-directory: Android.Arkaine } }
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: 17 }
      - uses: gradle/actions/setup-gradle@v4
      - run: ./gradlew testDebugUnitTest
      - name: Decode keystore
        if: startsWith(github.ref, 'refs/tags/android-v')
        run: echo "${{ secrets.ANDROID_KEYSTORE_BASE64 }}" | base64 -d > "$RUNNER_TEMP/release.jks"
      - name: Build APK
        env:
          VERSION_NAME: ${{ github.ref_name }}
          VERSION_CODE: ${{ github.run_number }}
          KEYSTORE_PATH: ${{ runner.temp }}/release.jks
          KEYSTORE_PASSWORD: ${{ secrets.ANDROID_KEYSTORE_PASSWORD }}
          KEY_ALIAS: ${{ secrets.ANDROID_KEY_ALIAS }}
          KEY_PASSWORD: ${{ secrets.ANDROID_KEY_PASSWORD }}
        run: ./gradlew ${{ startsWith(github.ref, 'refs/tags/android-v') && 'assembleRelease' || 'assembleDebug' }}
      - uses: actions/upload-artifact@v4
        with: { name: arkaine-apk, path: Android.Arkaine/app/build/outputs/apk/**/*.apk }
      - name: Attach to GitHub Release
        if: startsWith(github.ref, 'refs/tags/android-v')
        uses: softprops/action-gh-release@v2
        with: { files: Android.Arkaine/app/build/outputs/apk/release/*.apk }
```

Notes:
- **Tag collision:** `docker.yaml` fires on every tag (`'*'`) and redeploys via Watchtower. Change its filter to `tags: ['*', '!android-v*']` so an APK release doesn't publish a Docker image.
- **Signing:** create one keystore (`keytool`), base64 it into secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. Reuse the same key so updates install in place. `build.gradle.kts` reads signing from env vars and falls back to the debug key when absent (PRs/forks).
- **Versioning:** `versionName` = tag minus `android-v` (default `0.0.0-dev`); `versionCode` = `GITHUB_RUN_NUMBER`.
- The APK contains no secrets (server URL and session are created on-device), so a public Release is safe; on a private repo testers need repo access.
- Commit `gradlew` + wrapper jar; `.gitignore` `Android.Arkaine/.gradle`, `build/`, `local.properties`, `*.jks`.

## 8. Security

- Session cookie stored encrypted (Keystore); no password stored; `allowBackup=false`.
- HTTPS only (`usesCleartextTraffic=false`).
- Never log cookies or request bodies in release builds.
- Signing secrets only in GitHub secrets.
- Server-side roles/IP filter remain authoritative.

## 9. Testing & verification

- Unit: DTO parsing from real `/files` JSON, cookie jar persistence, 401 → logout, path encoding, `ArkaineFile` parity with `arkaine-file.ts`.
- Manual: login with/without 2FA; browse nested folders and Favourites; thumbnails cached on relaunch; seek in a large video (Range via `/stream`); favourite/tag changes appear in the web client.
- CI: PR run green; tag run produces an installable signed APK (`apksigner verify`).

## 10. Open questions / later phases

- **Passkeys:** need Android Credential Manager, a Digital Asset Links file, and server WebAuthn origin config accepting the app; server changes required.
- **Token auth:** if cookies prove awkward (sliding expiry, IP filter), add a bearer/API-token scheme on the server.
- Uploads/ingest and admin views (SignalR client needed).
- Play Store release.
- Confirm: package name (default `dev.robdavis.arkaine`), whether `ACCEPT_IP_RANGE` blocks mobile networks in production, and the `android-v*` tag convention.
