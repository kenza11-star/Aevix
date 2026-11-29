# Aevix
This release updates the existing app with a light local library, a persistent preview and timeline, and selected-layer tools. See [the UI report](docs/UI_PARITY_REPORT.md) for the reference map, device observations, and remaining gaps.

A clean-slate offline Android motion editor. This source is a **partial implementation** of the Aevix specification. [Coverage](docs/coverage.csv), [remaining work](docs/KNOWN_GAPS.md), and [verification](docs/BUILD_REPORT.md) describe the supported paths and limits.

## Build an APK from Android

1. Extract the source ZIP and upload the **contents** to the root of a new GitHub repository. Include the hidden `.github` directory and the binary `gradle/wrapper/gradle-wrapper.jar`.
2. Open **Actions → Build Aevix Android** and select the run triggered by the upload. Use **Run workflow** if you need to start a run manually.
3. When it succeeds, download **Aevix-Debug-APK** under Artifacts. Extract the artifact ZIP and open `app-debug.apk` on your phone. If Android asks, allow app installation from your file manager.
4. Export your local projects as Aevix packages with media before reinstalling or switching signing keys. Hosted debug signatures can differ across runs. Uninstalling erases app-private projects.

Builds target Android 8.0 and later with GLES 3.0. The universal debug APK includes ARM64, ARMv7, and x86-64. Export capabilities depend on the installed device codecs. No special GitHub secrets are required.

## Local build

Install JDK 21 and a compatible SDK. With the Android SDK in `ANDROID_HOME`:

```sh
sdkmanager "platforms;android-36" "build-tools;36.0.0" "ndk;27.2.12479018" "cmake;3.22.1"
chmod +x gradlew
./gradlew --no-daemon :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

The APK is in `app/build/outputs/apk/debug/app-debug.apk`. With a connected device, run `./gradlew :app:connectedDebugAndroidTest`. On Linux with Mesa EGL and Python 3, run `python3 scripts/test_shaders.py`. Rebuild the source handoff with `python3 scripts/package_source.py /path/Aevix-Source.zip`.

## Edit and export

Open a template or make a project. Add shapes, text, local media, generated sounds, or an editable vector path. Select layers in **Timeline**, scrub or step, then use **Inspect** to edit values and set keyframes. **Effects** provides the GPU effect browser and stack. **Export** renders to a temporary file and opens Android's document picker after validation. An Aevix package with its media option enabled is the portable backup format.

Aevix XML carries the versioned Aevix scene. Foreign project XML is reported as unsupported. SVG exchanges a vector subset and reports significant unsupported features. See [formats](docs/FORMATS.md). The editor works with local files and has no network permission, account, ads, subscriptions, or watermark.
