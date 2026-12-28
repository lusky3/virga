#!/usr/bin/env bash
# Best-effort, retrying pre-download of the Robolectric android-all jars into
# ~/.m2/repository (where Robolectric looks), so a transient Maven Central error
# or 429 does not fail a test class at initialization. Never fails the build: if
# a jar can't be fetched here, Robolectric still tries itself at test time.
# Usage: prefetch-robolectric.sh <sdk-levels, space separated>
set -uo pipefail

base=https://repo1.maven.org/maven2/org/robolectric/android-all-instrumented
repo="$HOME/.m2/repository/org/robolectric/android-all-instrumented"

# SDK level -> Android release prefix used in the artifact version.
release_for() {
  case "$1" in
    26) echo 8.0.0 ;; 27) echo 8.1.0 ;; 28) echo 9 ;; 29) echo 10 ;; 30) echo 11 ;;
    31) echo 12 ;; 32) echo 12.1 ;; 33) echo 13 ;; 34) echo 14 ;; 35) echo 15 ;;
    36) echo 16 ;; *) echo "" ;;
  esac
}

fetch() { # url dest
  curl --proto '=https' --tlsv1.2 -fsSL --retry 5 --retry-delay 5 --retry-all-errors \
    --connect-timeout 20 --max-time 300 -o "$2.part" "$1" && mv "$2.part" "$2"
}

for sdk in "$@"; do
  rel=$(release_for "$sdk")
  [ -n "$rel" ] || { echo "skip unknown sdk $sdk"; continue; }
  meta=$(mktemp)
  if ! fetch "$base/maven-metadata.xml" "$meta"; then
    echo "::warning::could not list Robolectric jars (sdk $sdk); Robolectric will download at test time"
    continue
  fi
  # Highest artifact version for this release, e.g. 14-robolectric-10818077-i7.
  ver=$(grep -oE "<version>${rel//./\\.}-robolectric-[^<]+</version>" "$meta" \
        | sed -E 's/<[^>]+>//g' | sort -V | tail -1)
  rm -f "$meta"
  [ -n "$ver" ] || { echo "::warning::no jar found for sdk $sdk"; continue; }
  dir="$repo/$ver"
  jar="$dir/android-all-instrumented-$ver.jar"
  if [ -s "$jar" ]; then echo "cached: $ver"; continue; fi
  mkdir -p "$dir"
  if fetch "$base/$ver/android-all-instrumented-$ver.jar" "$jar"; then
    echo "downloaded: $ver"
  else
    echo "::warning::download failed for $ver; Robolectric will retry at test time"
  fi
done
exit 0
