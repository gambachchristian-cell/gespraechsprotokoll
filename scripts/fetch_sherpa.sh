#!/usr/bin/env bash
# Holt die sherpa-onnx Android-Bibliothek (JNI-Libs + Kotlin-API) in das Projekt.
# Aufruf:  ./scripts/fetch_sherpa.sh [version]     z. B.  ./scripts/fetch_sherpa.sh 1.12.9
set -euo pipefail
cd "$(dirname "$0")/.."

REPO=k2-fsa/sherpa-onnx
VER="${1:-}"
if [ -z "$VER" ]; then
  VER=$(git ls-remote --tags --refs "https://github.com/$REPO" 'refs/tags/v[0-9]*' \
        | sed -E 's|.*refs/tags/v||' | grep -E '^[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -1)
fi
echo "sherpa-onnx Version: $VER"
BASE="https://github.com/$REPO/releases/download/v$VER"
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT

# Variante A: fertige AAR (enthält Kotlin-Klassen + .so-Dateien)
if curl -fsSL -o app/libs/sherpa-onnx.aar "$BASE/sherpa-onnx-$VER.aar" 2>/dev/null; then
  echo "AAR installiert: app/libs/sherpa-onnx.aar"; exit 0
fi
rm -f app/libs/sherpa-onnx.aar

# Variante B: JNI-Libs aus dem Android-Release + Kotlin-Quellen aus dem Repo
echo "Keine AAR gefunden – nutze jniLibs + Kotlin-Quellen"
curl -fsSL -o "$TMP/android.tar.bz2" "$BASE/sherpa-onnx-v$VER-android.tar.bz2"
tar -xjf "$TMP/android.tar.bz2" -C "$TMP"
mkdir -p app/src/main/jniLibs
cp -r "$TMP"/jniLibs/* app/src/main/jniLibs/
curl -fsSL -o "$TMP/src.tar.gz" "https://github.com/$REPO/archive/refs/tags/v$VER.tar.gz"
tar -xzf "$TMP/src.tar.gz" -C "$TMP"
mkdir -p app/src/main/java/com/k2fsa/sherpa/onnx
cp "$TMP"/sherpa-onnx-*/sherpa-onnx/kotlin-api/*.kt app/src/main/java/com/k2fsa/sherpa/onnx/
echo "Fertig."
