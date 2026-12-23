#!/usr/bin/env sh
# Lightweight Gradle bootstrapper. It avoids bundling a binary wrapper JAR in this source archive.
set -eu
VERSION="9.6.0"
BASE="${GRADLE_USER_HOME:-$HOME/.gradle}/wrapper/dists/gradle-${VERSION}-bin/epg-completer"
GRADLE_BIN="$BASE/gradle-${VERSION}/bin/gradle"

if [ ! -x "$GRADLE_BIN" ]; then
  mkdir -p "$BASE"
  TMP="$BASE/gradle-${VERSION}.zip.tmp"
  ZIP="$BASE/gradle-${VERSION}.zip"
  URL="https://services.gradle.org/distributions/gradle-${VERSION}-bin.zip"
  echo "Gradle ${VERSION} was not found. Downloading the official Gradle distribution..."
  if command -v curl >/dev/null 2>&1; then
    curl -fL --retry 2 "$URL" -o "$TMP"
  elif command -v wget >/dev/null 2>&1; then
    wget -O "$TMP" "$URL"
  else
    echo "Install curl or wget, then run this command again." >&2
    exit 1
  fi
  mv "$TMP" "$ZIP"
  if ! command -v unzip >/dev/null 2>&1; then
    echo "Install unzip, then run this command again." >&2
    exit 1
  fi
  unzip -q "$ZIP" -d "$BASE"
  rm -f "$ZIP"
fi
exec "$GRADLE_BIN" "$@"
