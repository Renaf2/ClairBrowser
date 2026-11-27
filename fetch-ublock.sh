#!/usr/bin/env bash
# Télécharge uBlock Origin (version officielle signée par Mozilla, publiée sur GitHub)
# et le décompresse dans app/src/main/assets/ublock/ pour l'embarquer dans Clair.
#
# Usage :  ./fetch-ublock.sh 1.74.0
# (numéro de version : https://github.com/gorhill/uBlock/releases, dernière version « Latest »)
set -euo pipefail

VERSION="${1:?Indiquez la version, par exemple : ./fetch-ublock.sh 1.74.0}"
DEST="$(cd "$(dirname "$0")" && pwd)/app/src/main/assets/ublock"
URL="https://github.com/gorhill/uBlock/releases/download/${VERSION}/uBlock0_${VERSION}.firefox.signed.xpi"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

echo "Téléchargement : $URL"
curl -fL --proto '=https' -o "$TMP/ublock.xpi" "$URL"
sha256sum "$TMP/ublock.xpi" 2>/dev/null || shasum -a 256 "$TMP/ublock.xpi"

rm -rf "$DEST"
mkdir -p "$DEST"
unzip -q "$TMP/ublock.xpi" -d "$DEST"

test -f "$DEST/manifest.json" || { echo "manifest.json introuvable : archive inattendue"; exit 1; }
# Gecko exige un identifiant pour une extension intégrée : on l'ajoute s'il manque.
if ! grep -qE 'browser_specific_settings|"applications"' "$DEST/manifest.json"; then
  sed -i.bak '0,/{/s//{\n  "browser_specific_settings": { "gecko": { "id": "uBlock0@raymondhill.net", "strict_min_version": "115.0" } },/' "$DEST/manifest.json"
  rm -f "$DEST/manifest.json.bak"
fi
echo "OK : uBlock Origin ${VERSION} placé dans $DEST"
grep -m1 '"version"' "$DEST/manifest.json" || true
