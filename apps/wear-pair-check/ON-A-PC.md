# The pairing form after Android ends the app, on an emulator

**Take the newest commit of the branch.** In `a7006a6ea5` the script starts itself without end at its first use of Python and can fill the memory of the PC. Repaired in `32cb4a1ff0`.

Branch `lead/wear-pair-keep-check` on github.com/QuintonD/t3code: `apps/wear` is that of `lead/wear-pair-screen` (`11bc2da14d`), plus this folder. Never merge it.
Needs what the last check needed (Android SDK 36, any Node from 22, python3, `ANDROID_HOME`), but no T3 Code server and no `vp i`: `server.mjs` stands in for the computer.
If Python is not called `python3` there, set `PYTHON` to its path.

1. From the root of a clone: `git fetch origin lead/wear-pair-keep-check && git worktree add --detach ../t3code-keep FETCH_HEAD && cd ../t3code-keep`.
   Check: `git rev-parse HEAD:apps/wear` says `e47543b79a65c46446849d1e31631b59a9542383`. Build: `(cd apps/wear && ./gradlew --no-daemon :app:assembleDebug)`.
2. Emulator as before: Wear OS 6, small round (384x384), port 5580. The script installs over Wristline there.
3. From the root of that checkout, about 5 minutes, all parts in this order:

       bash apps/wear-pair-check/check.sh apps/wear/app/build/outputs/apk/debug/app-debug.apk out setup moved reader kept link wrongfield long large > keep.log 2>&1; echo "exit $?"

4. The control, with the app before the fix. The script stays the one of step 1:

       git worktree add --detach ../t3code-old 48751e1c63 && (cd ../t3code-old/apps/wear && ./gradlew --no-daemon :app:assembleDebug)
       bash apps/wear-pair-check/check.sh ../t3code-old/apps/wear/app/build/outputs/apk/debug/app-debug.apk out-old setup kept link > old.log 2>&1; echo "exit $?"

   It must FAIL at "the address is kept" and "a link leaves its address", both with `want 'studio.example', got ''`. If they pass, or say "no field", the check proves nothing.
   (The script prints the `apps/wear` of its own checkout, not of this older app.)

Wanted: exit 0 and `ALL OK` in step 3, and the pictures in `out/shots`. Look at `moved.png` and `reader.png`: each must show a control (a button; a field) without scrolling. `moved-long.png` and `moved-large.png` are for judging only.
**Not shown yet:** this script has never passed anywhere, so a failure can be the script or the app. The same behaviour passes on the JVM without an emulator.
