# Third-party notices

Aevix source, launcher mark, vector recipes, easing and project recipes, shader code, and synthesized sound recipes are distributed under the Apache License 2.0 in `LICENSE`. No third-party artwork or audio is bundled. System fonts are resolved on the Android device and their files are absent from this archive. User-imported media and fonts retain their original licensing.

| Dependency | Role | License |
|---|---|---|
| Gradle 8.13 wrapper | Source distribution build bootstrap | Apache-2.0, see `docs/licenses/gradle-LICENSE.txt` |
| Android Gradle Plugin, AndroidX Activity, Compose, Material 3, Core, Lifecycle, AndroidX Test | Build, editor UI, and tests | Apache-2.0 |
| Kotlin, Kotlinx Serialization, and Kotlinx Coroutines | Kotlin runtime, file serialization, and worker scheduling | Apache-2.0 |
| Android NDK r27c C++ runtime | Linked into the native engine | See upstream NDK notices in `docs/licenses/android-ndk-r27c-NOTICE.txt` |
| JUnit 4 and Hamcrest Core | Test dependencies | EPL-1.0 and BSD-3-Clause respectively |
| Mesa EGL/GLES | Host shader test only | System-installed library with its own notices |
| Temurin 21, Android SDK, CMake | Build tools installed independently | Their upstream licenses and distribution terms apply |

Primary upstreams are Google Maven for AndroidX and AGP, Maven Central for Kotlin and test dependencies, Gradle's release repository for the wrapper, and Google's Android SDK repository for NDK, SDK, and CMake.
