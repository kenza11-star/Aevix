# Build report

Verification date is 2026-11-28. The prior Aevix source release was extracted into a separate workspace for this pass. The C++20/GLES3 source tree, shader registry, MediaCodec exporter, package ID, Gradle wrapper and APK workflow were preserved. New layer styling is rasterized through the existing Kotlin scene renderer and the same native compositor serves preview and export.

## Commands and results

| Check | Command or fixture | Result |
|---|---|---|
| Prior source baseline | `./gradlew --offline --no-daemon :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest` | Passed before implementation |
| Integrated UI Android build | Same four Gradle tasks | Both APKs assembled and the JVM tests passed. The redundant lint process was stopped when the shared workspace hit its memory limit. |
| JVM regression suite | `:app:testDebugUnitTest` | 37 tests, 0 failures, 0 errors, 0 skipped |
| Host GL regression | `python3 scripts/test_shaders.py` | Four GLES3 programs linked and 56 shipped effect fixtures passed on Mesa llvmpipe |
| Android instrumentation | `adb shell am instrument -w -r com.aevix.editor.test/androidx.test.runner.AndroidJUnitRunner` | 11 passed on the API 28 x86-64 emulator |
| Workflow syntax | `actionlint -color=false .github/workflows/android-build.yml` | Passed locally |
| Fresh extraction | Same pinned Gradle tasks with an empty project build directory | Passed in 9m 33s, all 86 tasks executed. Lint reported 0 errors, 24 warnings and 1 hint. |
| Final source | `:app:testDebugUnitTest --tests '*TemplateWorkflowTest'`, then all four Gradle tasks | Both targeted tests passed. The final gate passed in 2m 40s with 37 JVM tests and both APKs assembled. The debug APK passed v2 signature verification. |

The emulator used software CPU and GLES emulation. The test runner reported 108.716 seconds for all 11 tests. These results exercise AVC/AAC encoding, ordered video sample timestamps and decoded video pixels, PNG alpha and cancelled export cleanup, premultiplied native readback, clips and all default effect passes, roundtrip persistence and keyed-position PNG positions, radial fill and rounded stroke pixels, package import and missing-media relink with a retained effect, and rendered Latin/Arabic text with animated sizing.

JVM coverage adds timing trims, clip key movement, grouping and link remapping, effect stack isolation, graph and vector model edits, project type and template slots, and text/media field preservation. A temporary Kotlin incremental snapshot conflict occurred while two local builds used the same tree. Gradle fell back to a successful full compilation. The separate extraction completed with the pinned tools and built the signed debug and instrumentation APKs.

## Editor screen regression

The default portrait creation sheet placed its Create action below the visible area at the 720 × 1640 viewport. The Create and Save actions now sit in the sheet header above the scrollable settings. On the same API 28 viewport, the final APK opened the editor from Create without a scroll gesture and opened the selected-layer tools after adding a rectangle. The test is `scripts/test_portrait_create.py` and its screenshots are `02-create.png` through `05-selected-layer.png`.

## Limits

The emulator establishes behavior for the listed checks. Physical-device benchmarks, hosted GitHub Actions execution, and reference XML/effect parity remain unverified. See `UI_PARITY_REPORT.md` for the recorded screens and `KNOWN_GAPS.md` for missing capabilities.
