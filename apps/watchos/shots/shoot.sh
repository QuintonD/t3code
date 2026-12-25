# On the runner, in apps/watchos: builds for the simulator, opens every screen, and prints the pictures into the log (nothing is uploaded).
set -euo pipefail
xcodebuild build -quiet -project Wristline.xcodeproj -scheme Wristline -configuration Debug -derivedDataPath build -destination 'generic/platform=watchOS Simulator'
python3 shots/replay.py shots/recorded.json & server=$!; trap 'kill $server' EXIT
export SIMCTL_CHILD_SHOT_ID
SIMCTL_CHILD_SHOT_ID=$(python3 -c 'import json; print(json.load(open("shots/recorded.json"))["GET /.well-known/t3/environment"]["environmentId"])')
for size in "SE 3 (40mm)" "Ultra 3 (49mm)"; do
  device="Apple Watch $size"; xcrun simctl boot "$device"; xcrun simctl bootstatus "$device" -b > /dev/null
  xcrun simctl install "$device" build/Build/Products/Debug-watchsimulator/Wristline.app
  shots="home empty dictate send send-end approve approve-end question pair"; [ "$size" = "SE 3 (40mm)" ] || shots="home dictate send approve"
  for shot in $shots; do
    SIMCTL_CHILD_SHOT=$shot xcrun simctl launch --terminate-running-process "$device" io.github.quintond.wristline > /dev/null; sleep 6
    file="${size%% *}-$shot.png"; xcrun simctl io "$device" screenshot "$file" 2> /dev/null
    echo "PICTURE $file"; base64 -b 4000 -i "$file"; echo "END $file"
  done
  xcrun simctl shutdown "$device"
done
