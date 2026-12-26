# Fieldwork Home

An experimental Android HOME app based on [Lawnchair](https://github.com/LawnchairLauncher/lawnchair). Fieldwork lets you describe an arrangement, inspect the proposed changes, edit individual items and undo an approved edit. It manages its own workspace and leaves other launchers' layouts alone.

## Try it

In Home settings open **App drawer → Layout editor → Describe a layout**. Use the manual drawer. Try “Separate school and work, keep the dock, and leave Teams where it is” with those apps present. Inspect the named lock, select Edit or Exclude and confirm the remaining proposal. Reopen after restarting the app and try Undo on the same tab.

Offline rules use personal, eligible activities. Optional on-device proposals require a compatible model and explicit consent. A folder named Work does not give the editor access to a managed profile. File proposals require local confirmation. See the [exchange protocol](tools/layout/PROTOCOL.md).

Drawer groups, same-page Home icon moves and appearance settings have distinct approvals and histories. Home edits reserve the dock, widgets and shortcuts. Screenshot fitting estimates geometry. Nova import is conservative and appends supported content to new pages. It cannot restore every widget or Nova setting.

## Build a debug APK

Use JDK 21, Android SDK 37.2, Build Tools 37.0.0 and the pinned Gradle wrapper. On Linux with Git, Bash and sha256sum run these commands from the repository root.

```bash
git submodule update --init --recursive
tools/layout/prepare.sh
tools/layout/debug-key.sh
./gradlew assembleLawnWithQuickstepPlayDebug
./gradlew spotlessCheck testLawnWithQuickstepPlayDebugUnitTest
python3 tools/layout/check_defaults.py
```

The preparation script retrieves the pinned upstream build stubs and test assets and verifies every digest. To reuse an existing upstream checkout pass its path to the script. The generated local debug key uses Android's conventional debug password. Keep that key local and never use it for release. The debug package is `app.lawnchair.play.layout.debug`.

For a disposable AOSP emulator only, use the synthetic app catalog built by `tools/layout/fixture.sh`. Install it and the locally built launcher first. Open Home and wait for initialization. On an empty manual drawer run `tools/layout/android.sh run` and `tools/layout/home-benchmark.sh` with ANDROID_SERIAL set to emulator-5554 for Android 15 x86_64 or emulator-5556 for Android 8 x86. Check the screenshots and timings directly. The tests assume English UI and the reference catalog. They change launcher data. Keep personal devices and accounts out of these tests.

## Status and attribution

Development source only. System Home selection, launch speed, profile and widget transitions, on-device inference, translations, permissions and redistribution still require qualification. Use Android Settings → Apps → Default apps → Home app to return to your prior Home.

Based on Lawnchair revision `1ca9f981d8a37955118801e244d944262ae44274` and SystemUI `3a7369cfb450dae8f7a8e9b5c594a43cc29db4d0`. The [modified files](MODIFICATIONS.md) cover the layout editor, restore safeguards, search, Android integration and tests. Upstream automation, deployment configuration under .github and IDE files are excluded. See the [upstream documentation](UPSTREAM.md), [license](LICENSE.txt) and individual file notices. This is an independent project. Upstream links and releases refer to Lawnchair.
