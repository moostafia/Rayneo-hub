# Third-party notices

| Component | Where | Source | Licence | Shipped in this repository |
| --- | --- | --- | --- | --- |
| Khronos OpenXR API headers 1.1.63 | `third_party/openxr/include/openxr/` | <https://github.com/KhronosGroup/OpenXR-SDK>, tag `release-1.1.63` (`f2448a8797c85814aa892efc1ab8707900fbcc78`) | Apache-2.0 OR MIT (`third_party/openxr/LICENSE`) | Yes, unmodified |
| Gradle Wrapper 8.11.1 | `gradlew`, `gradlew.bat`, `gradle/wrapper/` | <https://gradle.org> | Apache-2.0 | Yes |
| RayNeo OpenXR ARDK 1.1.2: `RayNeoSDK-client.aar`, `RayNeoOpenXRLoader.aar` | `vendor/rayneo-sdk-1.1.2/` (user-provided) | <https://rayneo-en.gitbook.io/rayneo-devdoc/x-series/unity-sdk/ardk-download> | RayNeo's terms (package licence string "OpenXR RAYNEO"; no redistribution grant found) | **No.** Never committed; the `xrspatial` library only compiles against the client classes, apps package both files themselves |
| Vosk small US English speech model (`vosk-model-small-en-us`, Alpha Cephei) | `phone-app/src/main/assets/model-en-us/` | <https://github.com/alphacep/vosk-android-demo>, `models/src/main/assets/model-en-us` at `a5e58ec399135f78325bd3e289849fc3fb57ce96` (also <https://alphacephei.com/vosk/models>) | Apache-2.0 | Yes, unmodified |

| EfficientNet-Lite2 image classification model (Google, via MediaPipe) | `phone-app/src/main/assets/efficientnet_lite2.tflite` (fetched by the build) | <https://storage.googleapis.com/mediapipe-models/image_classifier/efficientnet_lite2/float32/latest/efficientnet_lite2.tflite>, listed at <https://ai.google.dev/edge/mediapipe/solutions/vision/image_classifier> | Apache-2.0 | No: downloaded on the first build of the Phone App |

Build-time dependencies resolved by Gradle (Android Gradle Plugin, Kotlin, JUnit, for the Phone App's voice tapping Vosk 0.3.75 and JNA 5.18.1, and for A Eye and
pinch to tap Google MediaPipe Tasks Vision) are under their own licences and are not part of this repository.

A Eye's lookups ("product info", "prices", "random info") send the locked picture to Anthropic's Claude API with the wearer's own API key; that service has its own
terms and is not part of this repository.
