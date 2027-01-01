# Cortex

Cortex is a personal Android workspace for Maps & GPS, Gateway, Automation, and connected devices. This first build contains the navigation shell, settings, persistent power profile, and in-app updater. The feature menus show the planned tools. See [DESIGN.md](DESIGN.md) for the feature requirements and build order.

## Build

Use JDK 17 and Android SDK Platform 35 with Build Tools 35.0.0. Set `ANDROID_HOME` to the SDK directory or configure `sdk.dir` in an untracked `local.properties` file.

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. Install it on an Android 9 or later test device. Debug uses `app.cortex.android.debug` so it can coexist with a release installation.

Use `dev` for ongoing development. [Android CI](.github/workflows/android-ci.yml) builds and lints changes pushed to `dev` or proposed in pull requests to `dev` and `main`. Signed APKs are published through the release process below.

## Prepare release files with GitHub Actions

Push a release-build tag from the commit to build. The last number is the Android version code and must be higher than the published update's code.

```powershell
git tag apk-v0.1.4-6
git push origin refs/tags/apk-v0.1.4-6
```

The [Android Release APK workflow](.github/workflows/android-release-apk.yml) builds and lints the release before asking for approval through the `android-release-signing` environment. After approving the signing job on GitHub, download and extract the `cortex-signed-0.1.4-6` artifact. It contains `cortex-0.1.4.apk` and `cortex-update.json`. The manifest records the final signed APK's version, size, checksum, and GitHub release download URL.

To deliver this build through **App Updates**, attach both files to a draft GitHub release tagged `v0.1.4` and publish it as latest after verifying the assets. Keep the APK filename from the artifact so it matches the manifest URL.

## Prepare and publish a release locally

1. Choose the production application ID and release signing key before the one-time initial install. The current release ID is `app.cortex.android`.
2. Build each release with a higher `versionCode`. For example, run `.\gradlew.bat :app:assembleRelease -PcortexVersionCode=3 -PcortexVersionName=0.1.2`. Sign the output with the same release key used for the initial install. The Windows signing helper accepts a local keystore and its Windows-protected password file. Keep both outside the repository and retain a secure recovery backup for the signing identity.

   ```powershell
   .\tools\Sign-ReleaseApk.ps1 -UnsignedApk .\app\build\outputs\apk\release\app-release-unsigned.apk `
       -OutputPath .\dist\0.1.2\cortex-0.1.2.apk `
       -Keystore ..\release-signing\cortex-release.p12 `
       -ProtectedPasswordFile ..\release-signing\cortex-release-password.dpapi
   ```
3. Generate `cortex-update.json` from the final signed APK and use its versioned HTTPS download URL. Pass the deployed APK as `-PreviousApk` to check the application ID, signing certificate, and increasing version code before publishing.

   ```powershell
   .\tools\New-UpdateManifest.ps1 -Apk .\dist\0.1.2\cortex-0.1.2.apk `
       -PreviousApk .\dist\0.1.1\cortex-0.1.1.apk `
       -OutputPath .\dist\0.1.2\cortex-update.json `
       -ApkUrl https://github.com/fredsm/cortex/releases/download/v0.1.2/cortex-0.1.2.apk `
       -Notes 'Cortex update'
   ```

4. Upload the signed APK and `cortex-update.json` to a draft GitHub release. Publish it as the latest release after checking both assets. Release builds default to `https://github.com/fredsm/cortex/releases/latest/download/cortex-update.json`. A reachable HTTPS CDN can be configured instead from Cortex. With a private repo, the current updater requires a reachable HTTPS mirror of the release assets.
5. On the phone, open **Settings → App Updates** and check for an update. Cortex also checks on eligible app launches. Download the update and install the verified APK through Android's installer. Android may ask for one-time permission to install APKs through Cortex and may prompt for confirmation.

The updater retries temporary server and connection failures. An interrupted APK transfer is retried from the beginning. A verified download stays available across app restarts and installer cancellation. Cortex checks it again immediately before handing it to Android. A failed check leaves the existing verified download available. Changing the source or finding a different release replaces the staged update.

Verify two successive updates on the target phone. Check that the version changes and that Cortex retains the selected Power Profile and update source. Also interrupt a download, restart the app after verification, and cancel then retry the installer. For a debug trial, use the debug application ID and build both APKs with the same Gradle debug signing key. To recover from a released regression, publish a corrected APK signed with the same key and a higher version code.
