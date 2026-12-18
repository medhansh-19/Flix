# Build from source

On macOS 14 or newer install Xcode or Command Line Tools with Swift 6, Git, Python 3.11+, JDK 17 and Android Studio. In SDK Manager install Android SDK Platform 36, Build Tools 36 and Platform Tools. Use an account with repository access.

```sh
git clone https://github.com/medhansh-19/Flix.git
cd Flix
./scripts/install-app.sh
open ~/Applications/Flix.app
```

Set the paths below to your JDK and Android SDK. Enable Developer options and USB debugging on the phone, connect a data cable and approve the computer. USB is only needed for this installation method.

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
android/gradlew -p android :app:assembleDebug
adb devices -l
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Follow the pairing steps above. A locally generated debug key produces a different signing identity from GitHub builds. Keep the original key private and backed up for future updates.

## Test and package

Run these commands from the repository root. The receiver test uses isolated storage. For the Android integration test, start a disposable emulator in Android Studio and substitute its serial from `adb devices`.

```sh
python3 scripts/tests/verify-receiver.py
android/gradlew -p android :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
python3 scripts/tests/verify-android.py --serial emulator-5554
```

If a synced folder creates duplicate Gradle resources, use a local cache for generated files. Pass the same build directory to the publisher.

```sh
cache="$HOME/Library/Caches/FlixBuild"
android/gradlew -p android --project-cache-dir "$cache/project-cache" -PflixBuildDirectory="$cache/app" :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
python3 scripts/tests/verify-android.py --serial emulator-5554 --build-directory "$cache/app"
```

Build the universal ZIP and publish an APK to this Mac’s local updater after building the debug app once. The publisher reuses the development signing key and increments the version code. Both artifacts appear in `.build/releases/`.

```sh
./scripts/package-app.sh
python3 scripts/publish-android.py --build-directory "$HOME/Library/Caches/FlixBuild/app" --notes "Describe the changes"
```

See [device validation](device-validation.md), [receiver protocol](receiver-protocol.md) and [Android updates](android-updates.md).
