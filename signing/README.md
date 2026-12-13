# Signing key

Android only installs an update over an existing app when both are signed with the same key. So every build
of SMS Cleaner must be signed with the app's one permanent key (PKCS12, alias `smscleaner`).

The key is **never committed**. GitHub builds get it from two repository secrets
(Settings → Secrets and variables → Actions):

- `ANDROID_KEYSTORE_B64`: the key file, base64-encoded.
- `ANDROID_KEYSTORE_PASSWORD`: its password.

CI writes the key to `signing/sms-cleaner.p12` (git-ignored), signs the APK, and deletes it.
On a PC, put the file at `signing/sms-cleaner.p12` and set `ANDROID_KEYSTORE_PASSWORD` before `gradlew assembleDebug`.

Without both, the build falls back to Android's throwaway debug key, and that APK won't update over one signed
with the permanent key. Keep a private copy of the key and password: losing them means one more uninstall.
