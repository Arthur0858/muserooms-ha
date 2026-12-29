#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

./gradlew --no-daemon :app:testDebugUnitTest --tests "io.github.muserooms.ha.HaReadmeScreenshotTest"

src_dir="app/build/readme-screenshots"
dst_dir="docs/images/readme"
mkdir -p "$dst_dir"

for name in dashboard-en-dark.png dashboard-zh-high-contrast.png; do
  if [ ! -s "$src_dir/$name" ]; then
    echo "ERROR: Expected screenshot not generated: $src_dir/$name" >&2
    exit 1
  fi
  cp "$src_dir/$name" "$dst_dir/$name"
done

echo "Copied README screenshots to $dst_dir/"
