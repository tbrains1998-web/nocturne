# Third-party notices

Nocturne itself is under the MIT License (see `LICENSE`).

The app uses the libraries below. Gradle downloads them at build time and they
are included in the built APK. Most are under the Apache License 2.0
(https://www.apache.org/licenses/LICENSE-2.0). One, Checker Framework
qualifiers, is under the MIT License; its notice is at the end of this file.

This list is the release runtime classpath
(`./gradlew :app:dependencies --configuration releaseRuntimeClasspath`).
The license of each library was taken from its published Maven POM file
(or from its parent POM, where the library's own POM names none).

## Libraries the app asks for directly

| Library | Version | License |
|---|---|---|
| `androidx.core:core-ktx` | 1.19.1 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-service` | 2.11.1 | Apache-2.0 |
| `androidx.camera:camera-camera2` | 1.7.0 | Apache-2.0 |
| `androidx.camera:camera-lifecycle` | 1.7.0 | Apache-2.0 |
| `androidx.camera:camera-view` | 1.7.0 | Apache-2.0 |

## Libraries those pull in

| Library | Version | License |
|---|---|---|
| `androidx.activity:activity` | 1.0.0 | Apache-2.0 |
| `androidx.annotation:annotation`, `annotation-jvm` | 1.10.0 | Apache-2.0 |
| `androidx.annotation:annotation-experimental` | 1.4.1 | Apache-2.0 |
| `androidx.appcompat:appcompat`, `appcompat-resources` | 1.1.0 | Apache-2.0 |
| `androidx.arch.core:core-common`, `core-runtime` | 2.2.0 | Apache-2.0 |
| `androidx.camera:camera-camera2-pipe`, `camera-common`, `camera-video` | 1.7.0 | Apache-2.0 |
| `androidx.camera:camera-core` | 1.7.0 | Apache-2.0 (its POM also lists BSD-3-Clause) |
| `androidx.camera.featurecombinationquery:featurecombinationquery` | 1.7.0 | Apache-2.0 |
| `androidx.camera.viewfinder:viewfinder-core` | 1.5.1 | Apache-2.0 |
| `androidx.collection:collection`, `collection-jvm` | 1.5.0 | Apache-2.0 |
| `androidx.concurrent:concurrent-futures`, `concurrent-futures-ktx` | 1.1.0 | Apache-2.0 |
| `androidx.core:core` | 1.19.1 | Apache-2.0 |
| `androidx.core:core-backported-fixes`, `core-viewtree` | 1.0.0 | Apache-2.0 |
| `androidx.cursoradapter:cursoradapter` | 1.0.0 | Apache-2.0 |
| `androidx.customview:customview` | 1.0.0 | Apache-2.0 |
| `androidx.drawerlayout:drawerlayout` | 1.0.0 | Apache-2.0 |
| `androidx.exifinterface:exifinterface` | 1.4.2 | Apache-2.0 |
| `androidx.fragment:fragment` | 1.1.0 | Apache-2.0 |
| `androidx.interpolator:interpolator` | 1.0.0 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-common`, `-common-jvm`, `-livedata`, `-livedata-core`, `-livedata-core-ktx`, `-runtime`, `-runtime-android`, `-viewmodel`, `-viewmodel-android` | 2.11.1 | Apache-2.0 |
| `androidx.loader:loader` | 1.0.0 | Apache-2.0 |
| `androidx.media3:media3-common`, `media3-container`, `media3-muxer` | 1.9.0 | Apache-2.0 |
| `androidx.profileinstaller:profileinstaller` | 1.4.0 | Apache-2.0 |
| `androidx.savedstate:savedstate` | 1.0.0 | Apache-2.0 |
| `androidx.startup:startup-runtime` | 1.1.1 | Apache-2.0 |
| `androidx.tracing:tracing`, `tracing-android`, `tracing-ktx` | 1.3.0 | Apache-2.0 |
| `androidx.vectordrawable:vectordrawable`, `vectordrawable-animated` | 1.1.0 | Apache-2.0 |
| `androidx.versionedparcelable:versionedparcelable` | 1.1.1 | Apache-2.0 |
| `androidx.viewpager:viewpager` | 1.0.0 | Apache-2.0 |
| `com.google.auto.value:auto-value-annotations` | 1.6.3 | Apache-2.0 |
| `com.google.code.findbugs:jsr305` | 3.0.2 | Apache-2.0 |
| `com.google.dagger:dagger` | 2.59 | Apache-2.0 |
| `com.google.errorprone:error_prone_annotations` | 2.28.0 | Apache-2.0 |
| `com.google.guava:guava` | 33.3.1-android | Apache-2.0 |
| `com.google.guava:failureaccess` | 1.0.2 | Apache-2.0 |
| `com.google.guava:listenablefuture` | 9999.0-empty-to-avoid-conflict-with-guava (empty) | Apache-2.0 |
| `com.google.j2objc:j2objc-annotations` | 3.0.0 | Apache-2.0 |
| `jakarta.inject:jakarta.inject-api` | 2.0.1 | Apache-2.0 |
| `javax.inject:javax.inject` | 1 | Apache-2.0 |
| `org.checkerframework:checker-qual` (Checker Framework qualifiers) | 3.43.0 | MIT (notice below) |
| `org.jetbrains:annotations` | 23.0.0 | Apache-2.0 |
| `org.jetbrains.kotlin:kotlin-stdlib` | 2.2.20 | Apache-2.0 |
| `org.jetbrains.kotlinx:atomicfu`, `atomicfu-jvm` | 0.28.0 | Apache-2.0 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core`, `-core-jvm`, `-android` | 1.9.0 | Apache-2.0 |
| `org.jspecify:jspecify` | 1.0.0 | Apache-2.0 |

The classpath also lists two version lists without code
(`org.jetbrains.kotlin:kotlin-bom` 1.8.0 and
`org.jetbrains.kotlinx:kotlinx-coroutines-bom` 1.9.0, both Apache-2.0).

Source code of the AndroidX libraries:
https://android.googlesource.com/platform/frameworks/support/

## Not in the APK

- For tests only: JUnit 4.13.2, Eclipse Public License 1.0
  (https://www.eclipse.org/legal/epl-v10.html).
- The Gradle wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/`) is from the
  Gradle project, Apache License 2.0.

## Checker Framework qualifiers (MIT License)

This is the license file shipped inside `checker-qual-3.43.0.jar`
(`META-INF/LICENSE.txt`):

```
Checker Framework qualifiers
Copyright 2004-present by the Checker Framework developers

MIT License:

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
```
