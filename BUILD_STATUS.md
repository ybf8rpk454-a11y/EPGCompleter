# Build and validation status

## Verified in this workspace

- `EpgEngine.kt` compiled successfully with the installed Kotlin/JVM compiler.
- `tools/test-core.sh` passed. It tests M3U parsing and metadata ordering, XMLTV parsing including a DOCTYPE without external fetching, gzip input, XMLTV metadata retention, fallback gap filling, overlap protection, M3U `tvg-id` repair, and ambiguous-name rejection.

## Not verified here

- The full Android application was not compiled and no APK was generated.
- This workspace has no Android SDK (`android.jar`) and no Gradle installation. The container also cannot resolve the external download host, so it cannot bootstrap the Android build tools.
- The Android UI, manifest, and Gradle project are included, but a successful Android Studio/Gradle build on a machine with JDK 17 and Android SDK 36 is still required before installing the APK.

This distinction is intentional: the project is not described as a tested APK when the Android build could not be run.

## Cloud build workflow added

- Added `.github/workflows/build-apk.yml` for GitHub Actions.
- The workflow installs JDK 17 and Android SDK Platform 36 / Build Tools 36.0.0, runs `assembleDebug`, and uploads the resulting debug APK as a 14-day artifact.
- The workflow has not yet been executed in GitHub, so no APK build result is claimed.


עדכון 2026-12-23: workflow הענן עודכן להשתמש ב־`gradle/actions/setup-gradle@v6` עם Gradle 9.6.0 ולהפעיל `gradle assembleDebug` ישירות. זאת כדי לא להסתמך על `gradle-wrapper.jar`, שאינו כלול בארכיון. הבנייה עצמה עדיין דורשת הרצה ב־GitHub Actions ולא אומתה בסביבה המקומית.
