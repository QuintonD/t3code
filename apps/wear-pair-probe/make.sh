#!/usr/bin/env bash
# make.sh <worktree> <new folder>: a copy of apps/wear with StartReceiver, and with the debug-only pairing in the
# main source set, so that the shrunk release build can be checked too. Never commit or ship it.
set -eu
here=$(cd "$(dirname "$0")" && pwd); from=$1/apps/wear; to=$2
[ ! -e "$to" ] || { echo "$to exists already"; exit 1; }
mkdir -p "$to"; rsync -a --exclude build --exclude .gradle "$from/" "$to/"
s=$to/app/src; cp -r "$s/debug/java" "$s/debug/res" "$s/main/"; rm -r "$s/debug"
cp "$here/StartReceiver.kt" "$s/main/java/io/github/quintond/wristline/"
# A throwaway certificate, so that the probe can speak TLS to slow.mjs; the key goes along with the APKs.
mkdir -p "$s/main/res/raw"; openssl req -x509 -newkey rsa:2048 -nodes -keyout "$to/key.pem" -out "$to/cert.pem" -days 2 -subj /CN=localhost -addext subjectAltName=DNS:localhost,IP:10.0.2.2 2>/dev/null
cp "$to/cert.pem" "$s/main/res/raw/probe_ca.pem"
cat > "$s/main/res/xml/network_security_config.xml" <<'X'
<network-security-config>
  <domain-config cleartextTrafficPermitted="true">
    <domain includeSubdomains="false">localhost</domain>
    <trust-anchors><certificates src="@raw/probe_ca" /></trust-anchors>
  </domain-config>
  <domain-config>
    <domain includeSubdomains="false">10.0.2.2</domain>
    <trust-anchors><certificates src="@raw/probe_ca" /></trust-anchors>
  </domain-config>
</network-security-config>
X
python3 - "$s/main/AndroidManifest.xml" <<'P'
import sys
p = sys.argv[1]; s = open(p).read(); a = '  <application\n'; b = '  </application>\n'
assert s.count(a) == 1 and s.count(b) == 1
s = s.replace(a, a + '      android:networkSecurityConfig="@xml/network_security_config"\n')
r = ''.join(f'    <receiver android:name=".{n}" android:exported="true" android:permission="android.permission.DUMP" />\n' for n in ('PairReceiver', 'StartReceiver'))
open(p, 'w').write(s.replace(b, r + b))
P
echo "made $to"
