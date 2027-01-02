# Cortex

Cortex is a personal Android workspace for Maps & GPS, Gateway, Automation, and connected devices. It includes offline Maps & GPS, a persistent power profile, and an in-app updater. Gateway, Automation, and Devices show the planned tools. See [DESIGN.md](DESIGN.md) for the feature requirements and build order.

## Offline Maps & GPS

- Open **Maps & GPS → Maps → Menu → Import PMTiles** and choose a PMTiles v3 archive. Cortex keeps a private copy for offline use. Import world, country, and regional packs to use them together. At each tile, Cortex checks included archives of the selected type for geographic coverage, zoom, and actual tile availability. Smaller regions take precedence when they contain the requested tile. **Data** switches between vector and satellite/raster. **Map library** shows each pack's type and zoom range, lets you center on it, and lets you include or hide it.
- Use PNG, JPEG, or WebP raster tiles for imagery, or a vector archive with `vector_layers` metadata. **Layers → Vector features** controls water, land, buildings, boundaries, roads, trails, street names, places, and POIs. Cortex renders compatible vector schema labels using the phone's fonts.
- Use **Layers** to show live tracks, saved tracks, waypoint groups, saved places, car pins, and GPS positions. **Data** picks the saved tracks and waypoint groups shown. Use the map-edge controls to zoom, reset north, or recenter. Long-press the map to save a waypoint, place, or car pin.
- Open **Maps & GPS → Track Logger → Start recording**, grant precise location, and wait for a fresh fix. Cortex filters fixes within 3 m of the last stored point, prompts after 15 stationary minutes, and auto-stops after an hour within 10 m. Pause, resume, and stop are available in Track Logger, on the map during a recording, and from the recording notification. A pause or fix gap starts a new segment. **Interval** lets you follow the power profile or choose 1, 5, 15, or 30 seconds for a new recording.
- Choose a recording in **Track Logger → History** for distance, elapsed time, segment breaks, and playback on Maps. Use **Play layers** to replay the dated points from visible saved tracks, waypoint groups, and car history together. Cortex first samples the displayed track paths, then samples those points for playback. Controls include pause, stop, replay, scrubbing, and speeds from 0.5× to 25×.
- **Maps & GPS → Live GPS** shows fix age, coordinates, accuracy, altitude, speed, course, and satellites when Android reports them. **Car Finder** saves a fresh parking fix, keeps previous pins, and gives the distance and bearing back to your car.
- Open **Menu → Track & waypoint files** for GPX and Callisto TRK exchange. GPX exports use all stored fixes and preserve segment breaks, elevation, and timestamps where available. Cortex reads GPX 1.0 and 1.1 and writes GPX 1.1. GPX imports support up to 32 MiB and 200,000 points. Callisto CTRK1/2 imports preserve the wire metadata. Cortex writes CTRK2 with UTC seconds and a maximum of 65,536 wire records per exported file. Use GPX for longer tracks.
- Use **Waypoints → Manage groups** to create and rename groups, or move waypoints between them. Deleting a group moves its waypoints to **Default**. **Saved places** has searchable categories, tags, addresses, notes and favorites, plus map and direct guidance actions.
- Open **Search** to find a saved place or waypoint by name or details, or enter decimal `latitude, longitude`. Use **Data sources → Import GSI2 index** to add offline streets, addresses, trails, and points of interest. Search matches word prefixes across the installed indexes. Use **Show on map** or **Guide directly** from a result. Direct guidance uses the phone's GPS and shows straight-line distance and true-north bearing.
- Open **Track Logger → History**, select a saved track, and tap **Guide track** on Maps to follow it forward or in reverse. Import a GPX route under **Track & waypoint files** to follow it the same way. Guidance shows remaining distance, warns about gaps and leaving the route, and points toward the path for rejoining. Guidance requests location while Maps is visible.
- For automatic routing, import a regional **Callisto RG2** pack from **Maps → Menu → Map library → Routing packs**. Then open **Search**, select a destination, and choose **Plan route**. Use **Offline RG2**, choose walking, hiking, cycling, or driving, and tap **Calculate from GPS**. Review the route and both snap distances, then tap **Start route guidance**. If the route ends away from the pin, Cortex reports that distance and offers **Guide to pin** for the straight-line final approach.
- RG2 packs provide the connected road and trail graph. PMTiles provide the map display. You can reuse a Callisto pack or generate one from a regional OSM extract with [Callisto’s RG2 builder](https://github.com/fredsm/LILYGO-T-WATCH-ULTRA-X-CALLISTO/blob/main/docs/rg2.md). One pack must cover the entire route. Routing uses the pack’s one-way and access flags. The Callisto OSM builder omits turn restrictions and conditional access, so review the route before following it.
- Build GSI2 on the desktop with [Callisto’s search-index builder](https://github.com/fredsm/LILYGO-T-WATCH-ULTRA-X-CALLISTO/blob/main/docs/gsi2.md). Cortex reads the finished files.
- In **Data sources**, set full, platform-trusted HTTPS URLs for **Callisto search**, **Callisto routing**, or **Valhalla routing**. For example, Conflux can expose a Callisto JSON endpoint or proxy native Valhalla route responses. **Search remote** sends the entered query when tapped. On **Plan route**, choose **Callisto JSON** or **Valhalla** and tap **Send GPS and calculate** to send the origin, destination, and routing preferences. The route can be followed locally after download. Endpoint configuration uses HTTPS without app-level credentials. [Callisto provider contracts](https://github.com/fredsm/LILYGO-T-WATCH-ULTRA-X-CALLISTO/blob/main/docs/map-providers.md)
- Cortex stores its own files under the private `Cortex/` root. `Maps/Archives` holds imported maps, `Maps/Data` holds the database, `Maps/Tracks` holds completed native TRK parts, and `Updates` holds APK downloads. Use the Android document picker to exchange private track data. Opening Maps after upgrading from 0.1.6 migrates the existing map, waypoints, and track fixes.

## Actions

Open **Actions → Choose actions** to select shortcuts from the features that register them. Use **Reorder actions** and the up and down arrows to set their order. Cortex saves both your selection and order. The initial shortcuts cover Track Logger, Track History, Car Finder, grouped waypoints, and saving the current GPS position as a Saved Place.

## Build

Use JDK 17 and Android SDK Platform 35 with Build Tools 35.0.0. Set `ANDROID_HOME` to the SDK directory or configure `sdk.dir` in an untracked `local.properties` file.

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. Install it on an Android 9 or later test device. Debug uses `app.cortex.android.debug` so it can coexist with a release installation.

Use `dev` for ongoing development. [Android CI](.github/workflows/android-ci.yml) builds and lints changes pushed to `dev` or proposed in pull requests to `dev` and `main`. Signed APKs are published through the release process below.

## Prepare release files with GitHub Actions

Continue development on `dev`. Open **Actions → Android Release APK → Run workflow**, select **dev**, and enter the release version and Android version code. For example, use `0.1.8` and `10`. The code must exceed the published update's code.

The [Android Release APK workflow](.github/workflows/android-release-apk.yml) builds and lints the selected commit, uses the `android-release-signing` environment to sign the APK, and verifies `cortex-update.json` against the signed file. Signing currently runs without a reviewer step. The workflow creates both tags itself (for example, `apk-v0.1.8-10` and `v0.1.8`) at the commit that was built, then publishes the APK and manifest as the latest GitHub release.

**App Updates** reads the latest published manifest. For an ADB install, download the signed APK from the release page. The workflow also keeps both files in the signed Actions artifact for 14 days.

## Prepare and publish a release locally

1. Choose the production application ID and release signing key before the one-time initial install. The current release ID is `app.cortex.android`.
2. Build each release with a higher `versionCode`. For example, run `.\gradlew.bat :app:assembleRelease -PcortexVersionCode=6 -PcortexVersionName=0.1.4`. Sign the output with the same release key used for the initial install. The Windows signing helper accepts a local keystore and its Windows-protected password file. Keep both outside the repository and retain a secure recovery backup for the signing identity.

   ```powershell
   .\tools\Sign-ReleaseApk.ps1 -UnsignedApk .\app\build\outputs\apk\release\app-release-unsigned.apk `
       -OutputPath .\dist\0.1.4\cortex-0.1.4.apk `
       -Keystore ..\release-signing\cortex-release.p12 `
       -ProtectedPasswordFile ..\release-signing\cortex-release-password.dpapi
   ```
3. Generate `cortex-update.json` from the final signed APK and use its versioned HTTPS download URL. Pass the deployed APK as `-PreviousApk` to check the application ID, signing certificate, and increasing version code before publishing.

   ```powershell
   .\tools\New-UpdateManifest.ps1 -Apk .\dist\0.1.4\cortex-0.1.4.apk `
       -PreviousApk .\dist\0.1.3\cortex-0.1.3.apk `
       -OutputPath .\dist\0.1.4\cortex-update.json `
       -ApkUrl https://github.com/fredsm/cortex/releases/download/v0.1.4/cortex-0.1.4.apk `
       -Notes 'Cortex update'
   ```

4. Upload the signed APK and `cortex-update.json` to a draft GitHub release. Publish it as the latest release after checking both assets. Release builds default to `https://github.com/fredsm/cortex/releases/latest/download/cortex-update.json`. A reachable HTTPS CDN can be configured instead from Cortex. With a private repo, the current updater requires a reachable HTTPS mirror of the release assets.
5. On the phone, open **Settings → App Updates** and check for an update. Cortex also checks on eligible app launches. Download the update and install the verified APK through Android's installer. Android may ask for one-time permission to install APKs through Cortex and may prompt for confirmation.

The updater retries temporary server and connection failures. An interrupted APK transfer is retried from the beginning. A verified download stays available across app restarts and installer cancellation. Cortex checks it again immediately before handing it to Android. A failed check leaves the existing verified download available. Changing the source or finding a different release replaces the staged update.

Verify two successive updates on the target phone. Check that the version changes and that Cortex retains the selected Power Profile and update source. Also interrupt a download, restart the app after verification, and cancel then retry the installer. For a debug trial, use the debug application ID and build both APKs with the same Gradle debug signing key. To recover from a released regression, publish a corrected APK signed with the same key and a higher version code.
