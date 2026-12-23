# Ghost Caffee 7.7.6 — Android build configuration

## Toolchain pinned for the Android build

- Android Gradle Plugin: `9.6.0`
- Gradle distribution: `9.9.4` (binary distribution, SHA-256 pinned)
- JDK required by AGP: `17`
- Kotlin: AGP built-in Kotlin; AGP 9.6 defaults to Kotlin Gradle Plugin `2.5.0`
- `compileSdk`: `35`
- `targetSdk`: `35`
- `minSdk`: `24`
- Java/Kotlin bytecode target: `11` (Kotlin follows `compileOptions` through built-in Kotlin)
- `applicationId`: `com.ghostcaffee.app`

## Why the build is deliberately simple

The native Android screen is a WebView host. The Compose wrapper in the earlier 7.7.6 packages only placed that same WebView inside an `AndroidView`; it did not implement the app's visible screens. That wrapper and its Compose dependencies/plugins have therefore been removed to avoid an unnecessary plugin chain. The HTML, CSS, JavaScript, Firebase configuration/assets, Android permissions, notification logic, file handling, and no-haptics behavior are retained.

AGP 9.6 provides built-in Kotlin support. Consequently this project intentionally does **not** apply `org.jetbrains.kotlin.android` or `org.jetbrains.kotlin.plugin.compose`; doing so would add redundant plugin resolution and can conflict with built-in Kotlin.

## ZipToApk notes

The ZIP keeps the Android project at the archive root (`settings.gradle`, `build.gradle`, `app/`, and `gradle/wrapper/gradle-wrapper.properties`). The wrapper properties pin Gradle `9.9.4` and its official SHA-256 checksum. No custom `.github/workflows` directory is included, so it does not introduce a second build workflow that could conflict with ZipToApk's own pipeline.

The archive follows the same direct-root project layout as the known-good 7.7.5 reference. The wrapper scripts/JAR are not included because they were also absent from that successful reference package and ZipToApk supplies its own build runner.

## Expected output

`app/build/outputs/apk/debug/app-debug.apk`

## Verification boundary

The archive, project layout, XML, JSON, JavaScript syntax, Gradle configuration consistency, resource references, and preserved Firebase rules were checked. This environment has no Gradle executable, Android SDK, or network access to retrieve them, so an actual `assembleDebug` build could not be run here. A successful APK build must be confirmed by ZipToApk's build result.
