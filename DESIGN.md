# Cortex architecture and initial requirements

Cortex is a personal Android workspace for maps and GPS, data intake and transformation, automation, and sharing data with nearby devices. Its first map workflows should build on the experience of using Callisto, with richer track processing and playback on the phone. Conflux and Master can connect through adapters as their use cases become clear. Cortex owns the phone-side workflows, including staging and delivering selected data to Callisto over BLE.

This is a working baseline. Feature requirements and implementation choices can evolve as workflows are tested. After a one-time installation, updating Cortex from the phone is the first release milestone and comes before the feature builds.

## App navigation

Build the home menu from the features available on the phone. Built-in features and enabled feature add-ons each have their own top-level entry and submenus. The following built-in menu names and groupings are proposed.

| Main menu | Submenus |
| --- | --- |
| Maps & GPS | Map, Offline Maps, Track Logger, Track Library & Playback, Saved Places & Waypoints, Find My Car |
| Gateway | Inputs, Parsers, Routes, TLS & Payload Security, Delivery Queue |
| Automation | Rules, Actions, Run History |
| Devices | Callisto, Other BLE Devices, Transfers |

Put app maintenance under **Settings → App Updates**, with the installed version, update source, and a check for updates action. Put the app-wide workload selector under **Settings → Power Profile**. Give independently released packages an **Add-ons** screen for browsing, installing, updating, disabling, and removing them.

The home screen should show active operations that continue when the user switches tools, such as track recording or an in-progress device transfer. Surface a stop or pause control where the operation supports it.

## Architecture

Start with one Android app and clear feature boundaries. Each feature owns its UI and business logic. Shared infrastructure handles location access, persistent storage, credentials, the Android lifecycle, and the effective power profile. Use explicit commands for actions such as recording a track or sending a package. Publish typed events for facts such as a track being saved, an input being parsed, or a device becoming ready. Keep queued transfers and their progress in persistent storage so the app can recover after interruption.

```mermaid
flowchart LR
    GPS[Android location] --> Maps[Maps and GPS]
    Inputs[Local files and remote sources] --> Gateway[Gateway and parsers]
    Maps --> Delivery[Package store and delivery queue]
    Gateway --> Delivery
    Delivery --> Devices[BLE device adapters]
    Devices <--> Callisto[Callisto and other devices]
    Maps --> Events[Feature events]
    Gateway --> Events
    Devices --> Events
    Events --> Rules[Automation rules]
    Rules --> Actions[Registered phone, app, and external actions]
```

The gateway owns network intake, parsing, and routing. Maps owns geospatial records and exports. Delivery owns staged payloads and per-device transfer state. Device adapters own the protocol details for each supported device. Automation invokes registered actions through the same feature interfaces that the UI uses. The first shell uses Java and Android platform views. Room for structured records and jobs and MapLibre Android for rendering are candidates to validate on the target phone.

## Power profiles

Let the user choose how much work Cortex does on the phone. Persist the selection across restarts and updates. Start with **Normal** as the proposed default. The profile controls Cortex's workload through a shared policy for sampling, rendering, scanning, concurrency, and background scheduling.

| Workload | Performance | Normal | Power Saving |
| --- | --- | --- | --- |
| Maps and playback | Smoother playback, more detail while moving, and bounded prefetch during active use | Adaptive detail and rendering based on the current view | Simplify geometry while moving, redraw less often, and skip speculative prefetch |
| GPS recording | Request more frequent fixes for finer track detail | Adapt sampling to movement and recording needs | Request fixes less often, with the expected loss of detail shown before or during recording |
| BLE | Discover devices more promptly while discovery or a transfer is active | Use discovery and reconnect intervals suited to the current operation | Scan less often, back off reconnects, and hold optional sync in the queue until a suitable opportunity |
| Gateway, automation, and update checks | Process more queued work concurrently within a safe limit | Bound concurrency and batch periodic work where possible | Reduce concurrency and defer eligible batch jobs and scheduled checks. Keep manual checks and interactive actions available. |

Apply profile changes at safe boundaries during active work. Keep recorded fixes and transfer progress intact. If Android limits location or connectivity, show any resulting gaps, pauses, or pending work. Keep an explicitly enabled gateway receiver available while its session is active and the platform permits it. Profile changes must preserve message validation, delivery acknowledgments, and package verification.

Use Android Battery Saver and thermal status as inputs where available. Reduce optional work when the phone is constrained, even if Performance is selected. Show the effective behavior and reason while the limit applies, then return to the user's selection when conditions recover. Cortex supplies the effective policy to add-ons through their host interface. A companion can use that policy for compatible work it performs in its own process. [Android PowerManager](https://developer.android.com/reference/android/os/PowerManager)

Validate the profiles on the target phone with repeatable map playback, GPS recording, and BLE sessions. Compare battery use, responsiveness, GPS sample counts, and transfer progress across modes. Set actual rates and concurrency limits from those measurements.

## Self-update and release distribution

Ship the initial APK with the updater built in. After that first install, Cortex checks its configured source for a newer release, shows the version and release notes, downloads the APK, and hands it to Android's package installer. Checks can start manually or on an eligible app launch after the source is configured. The user initiates download and installation. The phone may require permission for Cortex to install apps from this source or prompt the user to confirm installation. Treat the Android confirmation flow as part of the baseline and verify it on the target phone. [Android package installer](https://developer.android.com/reference/android/content/pm/PackageInstaller.SessionParams#setRequireUserAction(int)) · [Android install permission check](https://developer.android.com/reference/android/content/pm/PackageManager#canRequestPackageInstalls())

| Update source | Proposed release contract |
| --- | --- |
| GitHub Releases | Publish a signed APK and release manifest as assets on a versioned release. Use the Releases API for discovery. For a private repo, decide between authenticated access and mirroring artifacts to the local CDN. Keep publishing credentials off the phone. [GitHub Releases API](https://docs.github.com/en/rest/releases/releases#get-the-latest-release) · [Release assets API](https://docs.github.com/en/rest/releases/assets#get-a-release-asset) |
| Local CDN | Serve the same release manifest and signed APK over HTTPS. Keep APK URLs versioned and publish the manifest for the latest release only after the APK is available. |

- **Release identity.** Use a stable application ID and signing identity from the initial install. Publish the same signed APK to either source with a strictly increasing Android `versionCode`. Compare the numeric code with the installed version and use `versionName` for display. Keep the release signing key in the release environment. [Android app update rules](https://developer.android.com/google/play/app-updates)
- **Shared updater.** Both sources feed one update flow. The manifest supplies the application ID, version code and name, minimum Android version, APK location, file size, checksum, and release notes. Check compatibility before downloading. Stage the download in app-private storage, verify its size, checksum and expected package metadata, then submit it to Android, which enforces signing compatibility. Keep this flow available from Settings independently of Gateway, Maps, and BLE.
- **Interruption and recovery.** Show download, verification, and installation status. Retry transient network failures with bounded backoff. Save the release metadata and verified APK in app-private storage so they remain available after a restart or installer cancellation. Keep incomplete files out of the installation path and verify the stored APK again before handoff. Reconcile an attempted installation with Android's installed version on return or relaunch. Preserve settings and stored data through in-place updates and test schema migrations as features add data. Keep a release download path accessible from the phone's browser for recovery, with a higher-version corrective build if an installed release breaks the updater.

## Independently updated add-ons

Cortex should be able to install or update a compatible add-on without replacing the base APK. Keep the core app updater as the release path for changes to the host itself. Use a GitHub Releases or local CDN catalog for add-ons, with their own IDs, versions, and compatibility requirements. The catalog can share hosting with app releases, while each artifact follows its own install flow. Callisto is the product reference for the add-on experience. Confirm its expected behavior and package format before deciding whether any existing packages can be reused.

| Add-on type | Examples | Install and update |
| --- | --- | --- |
| Data and configuration packages | Regional PMTiles and map styles, declarative gateway parser profiles, automation recipes using registered actions, BLE device profiles using supported protocol operations | Cortex downloads and verifies the package, validates its schema and required capabilities, and activates it in-app. A failed update leaves the previous package active. |
| Executable extensions | A new parser algorithm, integration, or device protocol that requires custom code | Distribute a separately signed Android companion APK with its own package ID and release version. Cortex can expose it through the same Add-ons screen. Android handles package installation and any required confirmation. Cortex talks to the installed companion through a narrow, versioned API such as a bound service. [Android bound services](https://developer.android.com/develop/background-work/services/bound-services) |

### Top-level feature contributions

A feature add-on can declare a top-level menu entry alongside Maps & GPS, Gateway, Automation, and Devices. Its manifest defines a stable entry ID scoped to the add-on, label, icon, default screen, and submenus. For example, installing **Trip Review** could add **Trip Review → Summary, Recent Tracks, Settings**. A regional imagery package can register with Offline Maps and omit a home entry.

Cortex owns navigation and builds routes from installed, enabled, compatible add-ons. Declarative add-ons use screen templates and actions supported by the host. A companion APK can open its registered screen for custom UI or provide data and actions to Cortex screens through its versioned interface. New entries appear when an add-on is enabled. Updates preserve the entry's identity, and disabling or removing the add-on removes its routes and returns any open route to the Cortex home screen. Settings and the add-on manager remain accessible throughout.

The catalog records each add-on's ID, version, supported host API or schema versions, requested capabilities, and artifact identity. Verify package provenance and integrity before activation. Restrict declarative packages to supported fields and operations. Verify companion identity and restrict service calls to approved peers and capabilities. Existing installs should stay usable when the catalog is offline, and a missing or incompatible add-on should affect only its own entry.

Play Feature Delivery can download app bundle modules on demand and uses the base app's version. For independently versioned releases distributed through GitHub or the local CDN, use the package and companion approaches above. Prefer Android's package installation and process boundaries for executable add-ons. [Play Feature Delivery](https://developer.android.com/guide/playcore/feature-delivery) · [Android dynamic code loading guidance](https://developer.android.com/privacy-and-security/risks/dynamic-code-loading)

## Maps and GPS

| Feature | Initial requirements |
| --- | --- |
| Map and offline archives | Switch between vector basemap and satellite imagery. Manage named regional archives with coverage, zoom range, size, source, and attribution. Installed maps render offline, including any style assets needed for labels. |
| Track logger | Start, pause, resume, and stop a track. Persist timestamped fixes with accuracy and available altitude or speed. Support a user-started, visible recording session with the screen off. Mark gaps when fixes are unavailable or recording is interrupted. |
| Track library and playback | Save and reopen tracks. Show route, duration, distance, pace or speed, and elevation where available. Provide a seekable timeline, adjustable speed, and a map position tied to the playback time. Skip or show gaps explicitly. |
| Waypoints and saved places | Drop a named marker on the map or save the current position. Allow a waypoint to reference a track and its timestamp. Saved places can be opened independently of any track. |
| Find My Car | Save a parking position manually with its time and accuracy. Show current position, the parking marker, distance, and bearing offline when location and heading are available. An automatic parking trigger can be added through Automation. |

Keep recorded fixes intact. Derive display geometry and statistics separately so filters and simplification can improve without rewriting the original track. Start with accuracy-aware filtering, gap-aware statistics, and zoom-dependent simplification. Build regional tile archives from permitted sources outside the app. Let Cortex install or update versioned archives, load the layers it needs, and perform interactive track processing on-device.

PMTiles can hold vector basemaps or raster imagery. MapLibre Android documents support for both remote archives and local files. Its PMTiles sources have no offline pack download support, so Cortex should manage archive download or import explicitly and verify offline rendering with the required style assets. [PMTiles concepts](https://docs.protomaps.com/pmtiles/) · [MapLibre Android PMTiles example](https://maplibre.org/maplibre-native/android/examples/data/PMTiles/)

## Gateway and Callisto delivery

- **Inputs and parsers.** Start with a file or sample payload and one versioned parser built around a real input. Validate its format and size, preview the structured result, and surface parsing errors. Add network input adapters and routes as sources are identified.
- **TLS destination.** Support a user-started authenticated receiver on the phone as a proposed LAN deployment. Define sender identity, endpoint configuration, certificate provisioning, and how to accept or reject incoming messages. If senders need an internet-reachable, always-on address, deploy a separate ingress endpoint and have Cortex connect to it as a client. Confirm which deployment is needed before building the listener.
- **Payload encryption.** Make payload format and encryption policy configurable by route. Use established authenticated encryption through a vetted library and protect Cortex-owned keys with Android Keystore where applicable. Decide which endpoint must decrypt before defining key provisioning. Cortex needs authorized plaintext access for any data it parses, and can re-encrypt the output for its recipient where supported. [Android Keystore](https://developer.android.com/privacy-and-security/keystore)
- **Local distribution.** Implement the CDN-like role as a package store on the phone. Stage versioned payloads, reuse cached copies, check expiration before sending, and queue delivery to a specific device. A map export and a parsed gateway result can use the same delivery queue. Define the first supported payload with Callisto and measure size and transfer time on hardware before choosing larger datasets for BLE.
- **BLE transfers.** Show device connection and transfer progress. Use the Callisto adapter to encode data and handle protocol limits. Record a confirmed delivery only when Callisto acknowledges receipt at the required level. If the protocol lacks that acknowledgment, show transmission status separately. Persist pending jobs across disconnects and retry or resume according to the device protocol. Accept inbound data where the adapter supports it.

## Automation

Use trigger, condition, and action rules. Begin with manual runs and Cortex events such as a track being saved or a BLE device becoming ready. Add phone triggers and actions individually based on the target Android version and permissions. Example rule: when Callisto is ready, send the latest queued package for that device. Later adapters can invoke a supported Conflux or Master action or another configured external service. Each rule needs an enabled state and a run history with its outcome. Use a cooldown or duplicate suppression for repeated events.

Prototype screen-off recording and BLE delivery on the target phone. Android foreground service types and start restrictions affect location and connected-device work, so confirm each background behavior before committing to automatic starts or persistent connections. [Android foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types) · [Android BLE background guidance](https://developer.android.com/develop/connectivity/bluetooth/ble/background)

## Proposed build order and acceptance checks

0. **App shell and self-update.** Install an initial signed build once. Publish two successive higher-version builds and install each from Cortex on the target phone. Verify the installed version and a persisted setting after each update. Exercise no update available, interrupted download, corrupt or mismatched APK, and installer cancellation. Prove the first configured source, then run the same in-place update check for the second source when configured.
1. **Offline map and tracks.** Install one vector and one satellite archive for a sample region. Use the regional map package to prove the first independent add-on update. Upgrade the package with the same base app version and verify an incompatible package leaves the active one usable. In airplane mode, open both layers, save a place and a parking pin, and play back a recorded track. Separately verify screen-off recording where GPS reception is available.
2. **One Callisto delivery.** Choose one small payload that Callisto already supports. Stage it on the phone, send it over BLE, and verify receipt on Callisto. Disconnect mid-transfer and verify the app reports the correct outcome and handles the pending job on reconnect.
3. **One gateway route.** Parse a real sample into the chosen payload and deliver it through the same queue. Verify malformed input fails without creating a delivery. Add authenticated TLS intake and payload encryption once the sender, deployment, and key ownership are defined.
4. **One automation.** Enable a rule that sends a queued package when Callisto is ready. Verify it runs once for that package and records the outcome. Expand phone actions and external integrations as concrete workflows are defined.

The app shell and updater need a target phone and Android version, application ID, release signing setup, and an initial update source. The Maps build needs sample map coverage and imagery, and a representative track for playback. The first device integration needs Callisto's BLE interface, supported payloads, and delivery acknowledgment behavior. The first gateway route needs a representative input, expected parser output, and a decision on LAN or internet ingress. These interfaces and hardware behaviors are still unverified.

After the core updater is stable, verify top-level extensibility with a small feature add-on. Install it and open its home entry and submenus. Update it and check that the entry appears once with the same ID. Disable and re-enable it, then remove it and verify that its routes are gone. Run the full check with the same Cortex APK version and verify that unrelated tools remain accessible.

Introduce the shared power profile with the first Maps workloads. Verify the selector persists and profile changes apply during playback and recording without losing data. Apply and measure the same policy as BLE and background features are added.
