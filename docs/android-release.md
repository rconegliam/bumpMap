# BumpMap Android release

The nationwide build is **0.3.0 (23)**, package `com.rconegliam.bumpmap`, target
and compile API 36. Build with JDK 17 and install Android SDK platform 36 and
Build Tools 35.0.0. The default API is `https://bumpmap.coneglis.com`. For an
isolated backend, use `-Pbumpmap.apiBaseUrl=http://10.0.2.2:8765` with a debug APK.
Verify before release that the canonical HTTPS domain serves the production
pilot's existing installation registrations and data, not a parallel empty database.

## Build and signing

From `android/`:

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug bundleRelease assembleRelease
```

The Play artifact is `app/build/outputs/bundle/release/app-release.aab`.
Without signing settings, release bundles and APKs are unsigned and for local
verification only. Supply all four settings through a secure runner environment
or private user-level Gradle properties. Do not put keystores, passwords, or
tokens in the repo or on the command line.

| Environment variable | Gradle property |
| --- | --- |
| `BUMPMAP_SIGNING_STORE_FILE` (absolute path) | `bumpmap.signing.storeFile` |
| `BUMPMAP_SIGNING_STORE_PASSWORD` | `bumpmap.signing.storePassword` |
| `BUMPMAP_SIGNING_KEY_ALIAS` | `bumpmap.signing.keyAlias` |
| `BUMPMAP_SIGNING_KEY_PASSWORD` | `bumpmap.signing.keyPassword` |

- Use the **existing Play Console listing** and confirm the latest version
  code on every track is below the new version code. Use its registered upload
  key with Play App Signing. Compare the app-signing certificate used by Play
  with the certificate of any sideloaded pilot APK before promising an in-place
  update for those users. Resetting an upload key does not change the certificate
  required by an installed APK. Do not instruct users to uninstall while they
  have pending uploads.
- Verify the signed AAB (`jarsigner -verify`), the certificate against Play
  Console and 16 KB native library compatibility before uploading.

## Review and rollout

- Copy the bilingual listing, store fields and review notes from
  [Google Play listing](google-play-listing.md). Verify both
  [privacy](https://bumpmap.coneglis.com/privacidade) and
  [support](https://bumpmap.coneglis.com/suporte) pages on the deployed domain.
- Declare the **location foreground service** in Play Console. Supply a review
  video showing a visible, user-initiated trip, its ongoing notification and
  stop action, and continued measurement with the screen off. The app requests
  precise foreground location for recording and does not request
  `ACCESS_BACKGROUND_LOCATION`; the user starts the service while the app is
  visible. Explain that location capture continues only during an active trip.
- Confirm the privacy policy, in-app disclosures and Play Data safety form
  reflect actual handling of precise location, motion/road measurements,
  installation identifiers, offline storage, upload, public aggregation,
  retention and deletion. Explain that uploaded summaries omit the first and
  last 200 meters of a trip, not that capture itself starts 200 meters later.
- Direct contribution-management or deletion requests to support. In
  **Settings → Privacy and support**, drivers can copy their installation
  reference. It is the installation UUID, not a credential or proof of
  ownership. Never ask a driver for an installation token. Deletion is handled
  by operators; the app does not perform it.
- In an internal Play track, upgrade over a signed pilot install with queued
  data. Confirm the same installation identity and that pending uploads sync once
  the preferred network returns. Exercise an offline trip long enough to close
  a five-minute block, lock the screen, then stop and reconnect. Check with
  notifications denied, EN and pt-BR, and on API 36 hardware as well as API 35.
- Stage production rollout; monitor Android crashes/ANRs, installation
  enrollment, queue drain, upload failures, and map-read latency/errors.
  Check map and trip data outside São Paulo; pause rollout if thresholds
  regress. Remediation releases need a higher version code.
