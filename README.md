# BumpMap

Crowdsourced map of road quality for Brazil. While you drive, the Android app measures how much the car shakes and builds a shared map where streets are colored from smooth (green) to very bad (red) because of potholes, speed bumps and rough pavement.

- Android app: Kotlin + Jetpack Compose, MapLibre + OpenStreetMap
- Languages: Brazilian Portuguese and English
- Backend and web map: Kotlin/Ktor, PostgreSQL with PostGIS, and MapLibre GL JS on Railway

See [docs/PLAN.md](docs/PLAN.md) for the full plan.
See [docs/monetizacao.md](docs/monetizacao.md) for future monetization options (in Brazilian Portuguese).

## Android app

The app lives in [`android/`](android). Requirements: JDK 17 and Android SDK platform 36.

```bash
cd android
./gradlew lintDebug testDebugUnitTest assembleDebug
# APK: android/app/build/outputs/apk/debug/app-debug.apk
```

Current features:
- Shared road map with a national overview of measured roads, obstacle filters and average speed
- Drive recording with GPS, motion sensors and automatic obstacle detection. See [docs/recording-format.md](docs/recording-format.md)
- During a drive, the phone queues measured segments and detections every five minutes and uploads them to the shared map. It removes confirmed blocks and still uploads legacy recordings left on the device.
- English and Brazilian Portuguese, with an in-app language picker

## Web map and Railway pilot

The [BumpMap website](https://bumpmap.coneglis.com) and the Android map load shared road measurements automatically from the same Railway PostgreSQL database. Android registers each installation in the background and uploads queued measurements when a permitted connection is available.

The website provides map filters, car routes in the pilot area, city/state/country statistics, and rankings by street, city, state and country.

See [backend/README.md](backend/README.md) for pilot setup, API configuration, and deployment.
See [docs/brazil-rollout.md](docs/brazil-rollout.md) for national geography, capacity verification, and rollout.
