#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
NOTES="${1:-Bug fixes and audio improvements}"

node -e '
const fs = require("fs");
const path = require("path");
const dir = process.argv[1];
const notes = process.argv[2];

const vjPath = path.join(dir, "vercel-update/version.json");
const vj = JSON.parse(fs.readFileSync(vjPath, "utf8"));
const nextCode = Number(vj.versionCode || 3) + 1;
const parts = String(vj.versionName || "1.2.0").split(".").map(Number);
parts[2] = (parts[2] || 0) + 1;
const nextName = parts.join(".");

vj.versionCode = nextCode;
vj.versionName = nextName;
vj.notes = notes;
vj.apkUrl = "https://soundpulse-updates.vercel.app/SoundPulse.apk";
fs.writeFileSync(vjPath, JSON.stringify(vj, null, 2) + "\n");

const mfPath = path.join(dir, "AndroidManifest.xml");
let mf = fs.readFileSync(mfPath, "utf8");
mf = mf.replace(/android:versionCode="\d+"/, `android:versionCode="${nextCode}"`);
mf = mf.replace(/android:versionName="[^"]+"/, `android:versionName="${nextName}"`);
fs.writeFileSync(mfPath, mf);

const jsPath = path.join(dir, "assets/www/app.js");
let js = fs.readFileSync(jsPath, "utf8");
js = js.replace(/const APP_VERSION_CODE = \d+;/, `const APP_VERSION_CODE = ${nextCode};`);
js = js.replace(/const APP_VERSION_NAME = \x27[^\x27]+\x27;/, `const APP_VERSION_NAME = \x27${nextName}\x27;`);
fs.writeFileSync(jsPath, js);

console.log(`🚀 Releasing SoundPulse v${nextName} (build ${nextCode})...`);
' "$SCRIPT_DIR" "$NOTES"

"$SCRIPT_DIR/build-apk.sh"

cp "$SCRIPT_DIR/SoundPulse.apk" "$SCRIPT_DIR/vercel-update/SoundPulse.apk"
export PATH="$HOME/.local/bin:$PATH"
(cd "$SCRIPT_DIR/vercel-update" && vercel deploy --prod --yes)
echo "✅ SoundPulse OTA release ready!"
