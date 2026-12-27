#!/usr/bin/env bash
# Checks what is about to ship: check_bundle.sh <app-release.aab>
# No personal paths, only the two permissions, no tracking code, no test switches, 16 KB pages.
set -euo pipefail
. "$(dirname "$0")/env.sh"
if [ "$1" = --drive-key ]; then
  # Only for what ships: the key is in the code, the client ID isn't.
  python3 -I - "$2" "$EPI_ROOT/drive.properties" <<'P'
import sys, zipfile
values = dict(l.strip().split('=', 1) for l in open(sys.argv[2]) if '=' in l and not l.startswith('#'))
z = zipfile.ZipFile(sys.argv[1]); data = [z.read(n) for n in z.namelist()]
there = lambda name: any(values[name].encode() in d for d in data)
bad = [] if there('DRIVE_API_KEY') else ['the Drive key is missing']
bad += [f'{n} is in the bundle' for n in ('OAUTH_ANDROID_CLIENT_ID',) if values.get(n) and there(n)]
for b in bad: print('check_bundle:', b)
sys.exit(1 if bad else print('check_bundle: Drive key OK'))
P
  exit
fi
bundle="$1"; dir="$(mktemp -d "${TMPDIR:-/tmp}/bundle.XXXXXX")"; trap 'rm -rf "$dir"' EXIT
unzip -q "$bundle" -d "$dir/aab"
python3 -I - "$dir/aab" "$(id -un)" "$EPI_ROOT/gradle.properties" <<'P'
import os, re, struct, sys, zipfile, io
root, user, props = sys.argv[1:]
bad = []
def fail(m): bad.append(m)
files = {}
for d, _, names in os.walk(root):
    for n in names: files[os.path.relpath(os.path.join(d, n), root)] = open(os.path.join(d, n), 'rb').read()

# 1. Paths and names from the computers this was built on, in every file (and inside nested archives).
def scan(name, data):
    for m in re.finditer(rb'/(?:Users|Volumes|home)/[\x20-\x7e]{1,80}', data): fail(f'path in {name}: {m[0].decode()}')
    if len(user) > 3 and user not in ('runner', 'root') and re.search(re.escape(user.encode()), data, re.I): fail(f'user name in {name}')
    if data[:2] == b'PK':
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            for i in z.namelist(): scan(f'{name}!{i}', z.read(i))
for n, d in files.items(): scan(n, d)

# 2. Permissions. The manifest is a protobuf, so its strings are readable as they are.
manifest = files['base/manifest/AndroidManifest.xml']
text = manifest.decode('latin-1')
app = re.search(r'^epistoli\.applicationId=(.+)$', open(props).read(), re.M)[1]
found = set(re.findall(r'android\.permission\.[A-Z_]+', text))
# FileProvider and the profile installer name DUMP: it guards who may call them, the app doesn't ask for it.
if found - {'android.permission.DUMP'} != {'android.permission.INTERNET', 'android.permission.CAMERA'}: fail(f'permissions: {sorted(found)}')
own = set(re.findall(r'com\.[\w.]+\.permission\.\w+|com\.[\w.]+\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION|[\w.]*AD_ID\b', text))
# Google's library names REVOCATION_NOTIFICATION to guard one of its services; the app doesn't ask for it.
if own - {app + '.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION', 'com.google.android.gms.auth.api.signin.permission.REVOCATION_NOTIFICATION'}: fail(f'other permissions: {sorted(own)}')
if app not in text: fail('application id missing')
if 'debuggable' in text: fail('debuggable is mentioned in the manifest')

# 3. Code that must not be there.
code = b''.join(d for n, d in files.items() if n.endswith('.dex'))
for name in (b'com/google/firebase', b'com/google/android/play', b'crashlytics', b'com/facebook', b'com/appsflyer', b'com/adjust', b'io/sentry', b'com/bugsnag',
             b'com/amplitude', b'com/mixpanel', b'com/segment', b'com/onesignal', b'com/posthog', b'google-analytics', b'com/unity3d', b'com/applovin', b'firebaseio.com'):
    if name.lower() in code.lower(): fail(f'tracking or service code: {name.decode()}')
# Of Google's own code, only what signing in needs. No measurement, ads, location or push.
allowed = ('auth', 'common', 'base', 'tasks', 'dynamic', 'dynamite', 'fido', 'internal', 'signin', 'security', 'actions', 'stable')
for part in sorted({m.decode() for m in re.findall(rb'com/google/android/gms/([a-z_]+)', code)}):
    if part not in allowed: fail(f'Google code that is not for signing in: {part}')
for name in (b'demo.data', b'DemoData', b'FakeDrive', b'FakeSignIn', b'LoopbackTransport', b'harbor velvet candle', b'StrictMode$ThreadPolicy$Builder;->penaltyDeath'):
    if name in code: fail(f'test or demo code: {name.decode()}')
urls = {u.decode() for u in re.findall(rb'https?://[\w./-]+', code)}
print('web addresses in the code:', ', '.join(sorted(urls)) or 'none')

# 4. Native libraries: known ones, 16 KB pages, no debug paths (checked above).
libs = [n for n in files if n.endswith('.so')]
names = {os.path.basename(n) for n in libs}
print('native libraries:', ', '.join(sorted(names)))
if not {'libgojni.so', 'libsqlcipher.so'} <= names: fail('a native library is missing')
for n in libs:
    d = files[n]
    if d[4] != 2: continue
    off, = struct.unpack_from('<Q', d, 32); size, count = struct.unpack_from('<HH', d, 54)
    for i in range(count):
        kind, = struct.unpack_from('<I', d, off + i * size); align, = struct.unpack_from('<Q', d, off + i * size + 48)
        if kind == 1 and align < 16384: fail(f'{n}: {align}-byte pages')

for m in dict.fromkeys(bad): print('check_bundle:', m)
if bad: sys.exit(1)
print(f'check_bundle: OK ({len(files)} files)')
P
