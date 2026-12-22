#!/usr/bin/env bash
# shots.sh <job log> <folder>: the pictures that ui.sh printed
mkdir -p "$2"; for n in $(grep -oE "IMG [a-z0-9-]+ " "$1" | cut -d' ' -f2 | sort -u); do grep -oE "IMG $n .*" "$1" | cut -d' ' -f3 | tr -d '\r' | base64 -d > "$2/$n.png"; done; ls "$2"
