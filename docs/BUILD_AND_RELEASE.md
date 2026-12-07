# Build and Signing Guide

## Prerequisites

- JDK 25 (Android Studio JBR or compatible JDK 25 toolchain, matching `gradle/gradle-daemon-jvm.properties`)
- Android SDK Platform 37 and Build-Tools 36.0.0 (`compileSdk = 37`, `targetSdk = 37`, `minSdk = 26`)
- Internet access on first build to resolve Gradle wrapper (`9.6.0`) and Maven/JitPack dependencies

Copy `local.properties.example` to `local.properties` and set `sdk.dir` to your local Android SDK location (or set `ANDROID_HOME` / `ANDROID_SDK_ROOT`).

## Debug Build and Tests

On Windows PowerShell:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lint
```

On Linux / macOS:

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lint
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Release Signing

`app/build.gradle.kts` reads release signing configuration exclusively from environment variables so keystores and passwords never enter version control:

- `PCCC_RELEASE_STORE_FILE`
- `PCCC_RELEASE_STORE_PASSWORD`
- `PCCC_RELEASE_KEY_ALIAS`
- `PCCC_RELEASE_KEY_PASSWORD`

When all four variables are set, run:

```powershell
.\gradlew.bat :app:assembleRelease
```

If any variable is omitted, `:app:assembleRelease` intentionally produces an unsigned release APK. Keep keystores outside the repository directory.