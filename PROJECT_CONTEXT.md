# Cortex | Project handover

## Product scope

Cortex is Fred's custom all-in-one Android app for remote integrations, device data, and standalone tools. The initial scope includes:

- Provide standalone map and GPS tools with PMTiles and satellite imagery, track logging and playback, waypoints, saved places, and a car finder.
- Provide a gateway with custom parsers, a TLS receiver option, and configurable payload encryption.
- Run automation rules for Android, Cortex features, and external integrations.
- Share supported data with Callisto and other devices over Bluetooth Low Energy (BLE). Cortex can stage, cache, and deliver packages locally. Conflux and Master are potential remote integrations with their own roles.

Each feature has its own top-level menu in Cortex. Feature-specific actions and settings belong in submenus within that feature.

Self-update is the first release milestone after the one-time APK install. Cortex checks for and installs newer releases from GitHub Releases or a local CDN directly from the phone. The design is a working baseline that can evolve as features are built.

Add-ons should install and update independently of the base APK. Feature add-ons can contribute their own top-level menu entry and submenus. Data packages can extend an existing feature. The draft uses versioned data and configuration packages first, with separately installed Android companion APKs as an option for executable extensions. Callisto is the reference for the user experience. Its add-on format and any reuse are unverified.

Cortex has an app-wide Performance, Normal, or Power Saving profile for Maps, GPS, BLE, Gateway, Automation, and eligible background work. Normal is the proposed default. The design uses one workload policy across built-in features and compatible add-ons, with Android battery and thermal state informing the effective behavior.

## Last verified repository state

On 2027-01-01, ongoing Android development moved to `dev`, tracking `origin/dev`, from the `4f4b2cc` baseline. The shell uses Java 17 and Android views, with SDK 35 and minimum Android 9. It includes the four feature menus, Settings, a persisted power profile, and Add-ons and App Updates screens. The updater verifies release metadata and APKs, retries transient failures, persists verified downloads, and reconciles install attempts against the installed version. Debug uses `app.cortex.android.debug`. The Android CI workflow builds and lints code pushes to `dev` and pull requests targeting `dev` or `main`.

The Android baseline and workflow were pushed in `f217652`. The local debug build, lint, and actionlint checks passed. The Gradle wrapper matched the published checksum. The first [hosted CI run](https://github.com/fredsm/cortex/actions/runs/53204018338) was queued for a runner at verification.

On 2027-01-01, the owner chose GitHub-hosted release signing. The `android-release-signing` environment restricts access to `apk-v*` tags and requires owner approval. Both encrypted signing secrets were verified by name. The separate release workflow builds and lints an unsigned APK, signs it on an approved runner, and checks the Cortex certificate before uploading the signed artifact. Local release build, lint, and actionlint passed. The first run failed before signing because `sdkmanager` was missing from PATH. Both workflows now use the installed tool directly. The owner approved the [retry run](https://github.com/fredsm/cortex/actions/runs/53205417381) for `apk-v0.1.3-5` at `0438e12`, and the build and signing jobs succeeded. The [signed artifact](https://github.com/fredsm/cortex/actions/runs/53205417381/artifacts/18428676185) was downloaded and verified as the release `app.cortex.android` 0.1.3, code 5, with the same valid signing certificate as 0.1.2. An ignored local copy is at `dist/0.1.3/cortex-0.1.3.apk`.

The release workflow at `c2f1823` runs the shared manifest generator after signing and bundles the APK with `cortex-update.json`. The manifest points to the versioned GitHub Release asset, and the build rejects a release version name with an existing public tag. Actionlint passed. Locally, the manifest fields matched the published signed APK, and the generator rejected an unsigned APK before writing a manifest. The hosted [0.1.4 workflow](https://github.com/fredsm/cortex/actions/runs/53211006369) for `apk-v0.1.4-6` passed build, lint, and approval-gated signing.

The hardened Android 15 emulator run recovered from transient HTTP failures, a truncated transfer, a force-stop, and installer cancellation. `:app:assembleRelease` and `:app:lintRelease` passed. Release application ID is `app.cortex.android`, with the public `fredsm/cortex` GitHub Releases feed preconfigured. Signed binary releases `v0.1.1` (code 2) and `v0.1.2` (code 3) remain available. The [v0.1.3 release](https://github.com/fredsm/cortex/releases/tag/v0.1.3) is the GitHub-signed APK, code 5, tagged at its build commit `0438e12`. Its APK checksum and signature were verified. The original release keystore and Windows-protected password remain available outside the Git checkout.

An Android 15 emulator installed `0.1.1` → `0.1.2` and then `0.1.2` → `0.1.3` using Cortex and the live GitHub Releases feed. The power profile and update source persisted, and Cortex reported up to date after the final install. A fresh Android 15 emulator also installed and launched the exact public 0.1.2 APK.

On the physical Android 17 phone, the 0.1.2 APK in Downloads matched the public file by SHA-256. Play Protect rejected installation from the file picker with `INSTALL_FAILED_VERIFICATION_FAILURE`, and a standard ADB install succeeded. The physical in-app 0.1.3 update passed Android developer verification but reached the same installer rejection. The logs do not disclose the classification reason. On request, a standard ADB install of the exact published 0.1.3 APK succeeded over 0.1.2, and Android reported code 5 and launched Cortex. Installer verification settings were not changed.

## Maps & GPS implementation

On 2027-01-01 on dev at 4aae7f9, added the first Maps & GPS release. MapLibre opens an imported local raster or vector PMTiles v3 archive. One active map is stored privately, with a basic offline vector style and local SQLite waypoints and tracks. A foreground location service saves GPS fixes during screen-off recording. The chosen power profile sets the initial sampling interval. Recorded tracks can replay at 10× and be scrubbed. No map region is bundled.

Local debug and unsigned release builds and both lint variants passed for version 0.1.6 (code 8). Verified the 64-bit MapLibre binaries are 16 KB aligned. The offline Android 15 emulator rendered local PNG raster and vector PMTiles fixtures through a test document picker. A bad import preserved the previous map. The map, saved waypoint, and 14-fix GPS track persisted after restart. GPS fixes were delivered during screen-off recording, and playback rendered the track and moving position marker. Tag apk-v0.1.6-8 triggers the hosted build and approval-gated signing and publishing. Physical-phone testing with a real archive and GPS remains open.

## What to check next

The owner chose to keep the 0.1.3 Play Protect appeal as a draft. The [Google appeal form](https://support.google.com/googleplay/android-developer/contact/protectappeals) requires a VirusTotal report, and the published APK's hash had no report at verification. The form was prepared with the package, hash, and reproducer, and a local draft is available at `.build-tools/play-protect-appeal-0.1.3.md`. The APK upload and appeal submission were not performed. Google documents direct scanning when Play Protect offers a scan prompt. A [Play internal test track](https://support.google.com/googleplay/android-developer/answer/9845334) is an alternative delivery channel and would require a Play build that uses Play-managed updates under the [install-package permission policy](https://support.google.com/googleplay/android-developer/answer/12085295). On 2027-01-01 on dev at e8530b0, the owner reported installing 0.1.3 over wireless ADB. ADB independently confirmed the physical phone was connected over Wi-Fi and running 0.1.3 (code 5). The protected signing job subsequently passed. The [0.1.4 signed artifact](https://github.com/fredsm/cortex/actions/runs/53211006369/artifacts/18432617242) was downloaded to ignored dist/0.1.4, and the APK signature, package, version code 6, and manifest SHA-256 were verified. Wireless ADB installed the signed APK over 0.1.3 and confirmed 0.1.4 (code 6) on the phone. No phone verification settings were changed. The [public v0.1.4 release](https://github.com/fredsm/cortex/releases/tag/v0.1.4) was published from the approved artifact at the original build commit. The latest public manifest, APK checksum and size, and public tag commit all verified. The workflow now publishes the signed APK and manifest together after signing, with a version check before replacing latest. The new publish job passed actionlint. On 2027-01-01, dev commit dec3368 and tag apk-v0.1.5-7 were pushed. The [0.1.5 workflow](https://github.com/fredsm/cortex/actions/runs/53218623299) completed build, lint, signing, and automatic publishing. The [latest public release](https://github.com/fredsm/cortex/releases/tag/v0.1.5) serves 0.1.5 (code 7). Verified that the live manifest matches the public APK size and SHA-256, the APK uses the existing release certificate, and both tags point to dec3368. On 2027-01-01 the owner confirmed the physical 0.1.4 to 0.1.5 in-app update succeeded while Play Protect was paused, and reported re-enabling it before launching Cortex again. Wireless ADB independently verified installed version 0.1.5 (code 7), the Android package installer, an exact SHA-256 match to the published APK, and a successful launch into the resumed Cortex activity. ADB did not independently verify the Play Protect toggle. No ADB install or phone settings changes were made for 0.1.5. The in-app install with Play Protect continuously enabled remains unverified. Use a version code above 7 for the next update test on this phone. Then prove independent add-on updates, introduce the power profile with Maps, and tune its workload on the phone. Review a Callisto add-on example before fixing Cortex's package interfaces. Map inputs, the first Callisto BLE payload and acknowledgment behavior, gateway deployment, parser rules, and automation permissions are still open.

## Repository references

- `DESIGN.md` for feature requirements, navigation, architecture, and proposed acceptance checks.
- `README.md` for development and signed release instructions.
- `.github/workflows/android-ci.yml` for continuous integration on `dev`.
- `.github/workflows/android-release-apk.yml` for approval-gated signing of APK build tags.

## Recent changes

- 38c363c Initial commit
- 4f4b2cc Document project context and Codex handover workflow
- f217652 Add Cortex Android baseline and dev CI
