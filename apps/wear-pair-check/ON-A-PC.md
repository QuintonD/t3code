# The pairing form after Android ends the app, on an emulator

Branch `lead/wear-pair-keep-check` on github.com/QuintonD/t3code: `apps/wear` is that of `lead/wear-pair-screen` (`dce4153605`), plus this folder. Never merge it.
Needs what the last check needed (Android SDK 36, any Node from 22, python3, `ANDROID_HOME`), but no T3 Code server and no `vp i`: `server.mjs` stands in for the computer.

1. Build in the checkout: `cd apps/wear && ./gradlew --no-daemon :app:assembleDebug`.
2. Emulator as before: Wear OS 6, small round (384x384), port 5580. The script installs over Wristline there.
3. From the root of the checkout, about 5 minutes, all parts in this order:

       bash apps/wear-pair-check/check.sh apps/wear/app/build/outputs/apk/debug/app-debug.apk out setup moved reader kept link wrongfield long large > keep.log 2>&1; echo "exit $?"

4. The same with a build of `48751e1c63`, only `setup kept link`: these must FAIL at "the address is kept" and "a link leaves its address", both with `want 'studio.example', got ''`. If they pass, or say "no field", the check proves nothing.

Wanted: exit 0 and `ALL OK` in step 3, and the pictures in `out/shots`: `moved.png` and `reader.png` must show a control (a button; a field) without scrolling, `moved-long.png` and `moved-large.png` are for judging only.
**Not shown yet:** this script has never passed anywhere, so a failure can be the script or the app.
