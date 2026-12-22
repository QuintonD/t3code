# Wristline

An unofficial Wear OS client for T3 Code, maintained by QuintonD. It is not affiliated with or
endorsed by T3 Tools, Inc.

So far it records: open **Dictate** and it is already listening. Stopping, leaving the screen,
losing the app, losing the microphone to a call or reaching the 5-minute limit keeps what was said,
as 16 kHz mono 16-bit PCM in the app's private storage. Nothing is sent yet.

On Wear OS 4 and later the words appear while you speak, if the watch has an on-device speech
recognizer with your language installed. It is asked to work offline. Without one the screen shows
the time instead.

**Dictate** is a launcher entry of its own, so any watch that can assign an app to a button can open
it that way. Look for the button settings of your watch.

On a watch that cannot, add the **Dictate** tile, or put the **Dictate** complication on a watch
face.

## Build

Needs JDK 21 and Android SDK 36.

    ./gradlew :app:installRelease   # fast start; measure this one
    ./gradlew :app:installDebug     # readable with `adb shell run-as`

Time from launch to the first captured audio is the `Fully drawn` line in
`adb logcat -s ActivityTaskManager`.
