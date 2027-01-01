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

The hardened Android 15 emulator run recovered from transient HTTP failures, a truncated transfer, a force-stop, and installer cancellation. `:app:assembleRelease` and `:app:lintRelease` passed. Release application ID is `app.cortex.android`, with the public `fredsm/cortex` GitHub Releases feed preconfigured. Signed binary releases `v0.1.1` (starter, code 2) and `v0.1.2` (latest update, code 3) are public. Both APK downloads match the locally signed artifacts, and the stable manifest URL serves `0.1.2`. The release tags reference `4f4b2cc`, the GitHub baseline at publication. The original release keystore and Windows-protected password remain available outside the Git checkout.

An Android 15 emulator installed the exact signed `0.1.1` APK, discovered `0.1.2` from GitHub, and installed it using Cortex and Android's installer. A retry resolved the initial HTTP 404 shortly after publication. The power profile persisted, and a subsequent check reported up to date. The emulator used an ADB grant for install-source permission. No physical phone appeared in ADB.

## What to check next

The signed 0.1.3 APK is available for manual phone testing. Publish it with its update manifest separately when requested. To test the existing public update feed on a target phone, install the signed starter from `v0.1.1` once and use Settings → App Updates to install `v0.1.2`. Validate Android's install-source permission and confirm the installed version before Maps. Then prove independent add-on updates, introduce the power profile with Maps, and tune its workload on the phone. Review a Callisto add-on example before fixing Cortex's package interfaces. Map inputs, the first Callisto BLE payload and acknowledgment behavior, gateway deployment, parser rules, and automation permissions are still open.

## Repository references

- `DESIGN.md` for feature requirements, navigation, architecture, and proposed acceptance checks.
- `README.md` for development and signed release instructions.
- `.github/workflows/android-ci.yml` for continuous integration on `dev`.
- `.github/workflows/android-release-apk.yml` for approval-gated signing of APK build tags.

## Recent changes

- 38c363c Initial commit
- 4f4b2cc Document project context and Codex handover workflow
- f217652 Add Cortex Android baseline and dev CI
