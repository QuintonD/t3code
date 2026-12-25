# Wristline for Apple Watch

An unofficial watchOS client for T3 Code, maintained by QuintonD. It is not affiliated with or
endorsed by T3 Tools, Inc. `apps/wear` is the same client for Wear OS.

**Dictate** listens as soon as it opens. After Stop it asks where to send the recording: pick an
environment and a project, and **Start thread** has the environment turn the recording into text and
starts a thread with it. The last choice is filled in the next time. The recording stays on the
watch until the thread is confirmed or you delete it. The environment needs a speech model.

**Wristline** lists the threads that wait for you. Open one to read what the agent asks, then
**Approve** or **Decline**, or tap or say an answer to its question. What is too long to read on a
watch can only be declined there.

Below them are the threads at work and a few that ended last. Open one to read what its agent said
last, and tap **Reply** to say or type an answer. A reply stays on the watch until the environment
has it.

**Dictate** is also a shortcut: say "Dictate in Wristline" to Siri, or choose it in the Shortcuts app.

The app has no notifications yet.

## Build

Needs Xcode 26 and runs on watchOS 10 or later. Open `Wristline.xcodeproj` and choose your team to
run it on a watch, or:

    xcodebuild test -project Wristline.xcodeproj -scheme Wristline \
      -destination 'platform=watchOS Simulator,name=Apple Watch SE 3 (40mm)'

## Pair

Choose **Pair a computer** and enter a pairing link from **Sharing & access** in T3 Code, or an
address and a code. The watch must reach that `https` address itself. For a computer in a private
network, such as Tailscale, turn on **T3 Connect** there and use its address.

watchOS lets ordinary apps open no WebSocket, except in the simulator. So this app uses HTTP alone,
and needs an environment that answers `POST /api/rpc` (the `httpRpc` capability).

The sign-in can read and start work, and approve or answer what an agent asks. It ends when you
remove it under **Sharing & access** in T3 Code, or after 30 days without use.
