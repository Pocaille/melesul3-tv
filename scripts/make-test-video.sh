#!/usr/bin/env bash
# Test video: 1920x1080 30 fps H.264 + AAC, 10 s, with a counter to spot the loop seam.
# Output: media/videos/loop.mp4 (the default background.video.file). Push it: scripts/push-media.sh
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p media/videos logs
ffmpeg -y -f lavfi -i "testsrc2=size=1920x1080:rate=30:duration=10" \
  -f lavfi -i "sine=frequency=440:duration=10" \
  -c:v libx264 -profile:v main -pix_fmt yuv420p -c:a aac -shortest media/videos/loop.mp4 > logs/make-test-video.log 2>&1
echo "media/videos/loop.mp4 created."
