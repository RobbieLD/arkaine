# Android.Arkaine

Native Android client for the Arkaine backend (same HTTP API as `Client.Arkaine`). See `../ANDROID-APP-PLAN.md`.

## Build

Requires JDK 17, Android SDK 35 and Gradle 8.10+ (CI uses `gradle/actions/setup-gradle`; no wrapper is committed).

```
gradle assembleDebug
```

## Release (APK on GitHub)

Push a tag `android-v1.0.0`. The `Android` workflow builds a signed APK and attaches it to the release.
Required repo secrets: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.
Without them (PRs/pushes) a debug APK is uploaded as a workflow artifact.

## Behaviour

- Enter the server URL (https) and sign in; password + TOTP supported. Passkeys are not yet supported.
- The server URL, username and session cookie are stored in encrypted preferences. Passwords are not saved. A valid saved session is reused between app launches; expired sessions require password + TOTP again. Connection failures show a retry screen without discarding the saved session.
- Enable "Unlock saved login with fingerprint / device lock" when signing in, or toggle "Lock" in the browser header. Android offers an enrolled fingerprint/other supported biometric or the device screen lock. The app locks on launch and when backgrounded; this protects the saved session rather than replacing server authentication. If device authentication becomes unavailable, the lock remains in place; sign out to log in again.
- Thumbnails are cached on disk (500 MB, cleared on logout).
