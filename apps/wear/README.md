# Wristline

An unofficial Wear OS client for T3 Code, maintained by QuintonD. It is not affiliated with or
endorsed by T3 Tools, Inc.

Open **Dictate** and it is already listening. Stopping, leaving the screen,
losing the app, losing the microphone to a call or reaching the 5-minute limit keeps what was said,
as 16 kHz mono 16-bit PCM in the app's private storage.

After Stop it asks where to send the recording. Pick an environment and a project, and **Start
thread** has the environment turn the recording into text and starts a thread with it. The last
choice is filled in the next time. The recording stays on the watch until the thread is confirmed
or you delete it: open **Wristline** and choose **Send recording** to send it later. You can leave the
screen while it is sent. If that fails, a notification says so and opens the recording, unless you
refused notifications. The environment needs a speech model.

**Wristline** lists the threads that wait for you. Open one to read what the agent asks, then
**Approve** or **Decline**, or tap or say an answer to its question. A request that was answered
elsewhere is not answered again. What is too long to read on a watch can only be declined there. A
spoken answer that did not get that far waits in **Wristline** as **Send answer** and still goes to its
question while that is open. After that it becomes **Send reply**, for the thread itself.

Below them are the threads that work. Open one to read what its agent said last, and **Reply** to
say something to it: you see the words before they are sent. A reply that did not get that far waits
in **Wristline** as **Send reply** and still goes to its thread. The notification that an agent is done
opens the same.

Choose **Alert me** there, start a thread or reply to one, and it tells you when an agent needs you
or is done. A short request can be approved or declined from the notification; for a longer one it
opens the whole text. A password, a link or a sign-in is for T3 Code itself, and the watch only says
so. For all this it keeps a connection to each computer, which costs battery and ends by itself: once
no agent works or waits for you, and after five hours at the latest. A watch that lies still for long
may catch up only when you pick it up.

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
    ./gradlew :app:testDebugUnitTest

Time from launch to the first captured audio is the `Fully drawn` line in
`adb logcat -s ActivityTaskManager`.

The app has the languages of T3 Code. A new text goes into every `res/values*/strings.xml`, or
`:app:lintRelease` fails. Say it as `apps/mobile/src/i18n/translations` does.

## Pair

Open **Wristline**, choose **Pair a computer**, and type or paste a pairing link from
**Sharing & access** in T3 Code. An address and a code work too. The computer needs an `https`
address. The link that a server prints when it starts is refused, because its sign-in ends after an
hour.

The watch must reach that address itself, and one in a private network, such as Tailscale, may not
work from a watch. Then turn on **T3 Connect** under **Sharing & access** on that computer, copy the
**MCP URL** there and type it as the address. If that is missing, says `localhost` or is still the
private address, T3 Connect is not on yet.

A code that cannot start work is refused too. If it leaves a **Wristline** entry under
**Sharing & access**, remove that.

The sign-in can read and start work, and approve or answer what an agent asks. It ends when you
revoke it under **Sharing & access** in T3 Code, or after 30 days without use. **Remove a computer**
takes a computer off the watch, but leaves its entry there.

### A debug build, over adb

With the watch or an emulator on `adb`, create a pairing code in T3 Code and run:

    adb shell am broadcast --include-stopped-packages \
      -n io.github.quintond.wristline/.PairReceiver \
      -e address https://environment.example -e code CODE

The answer is in `data`. Plain HTTP works only for `http://localhost:PORT`, after
`adb reverse tcp:PORT tcp:PORT`.
