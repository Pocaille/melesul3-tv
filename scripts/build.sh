#!/usr/bin/env bash
# Builds the debug APKs (auto-signed, enough for our own box).
# Usage: scripts/build.sh            -> app + hwtest
#        scripts/build.sh hwtest     -> hwtest only
#        scripts/build.sh app        -> app only
#        scripts/build.sh test       -> JVM unit tests of the app (report: app/build/reports/tests/)
# OFFLINE=1 uses only the existing Gradle dependency cache.
# Tool detection (first match wins): JAVA_HOME / ANDROID_HOME already set,
# then $MP_TOOLS (default: ~/Claude/tools: jdk17/, android-sdk/, gradle-*/),
# then the system JDK 17 / Android Studio's default SDK (~/Library/Android/sdk).
set -euo pipefail
cd "$(dirname "$0")/.."

TOOLS="${MP_TOOLS:-$HOME/Claude/tools}"

if [[ -z "${JAVA_HOME:-}" ]]; then
  for j in "$TOOLS/jdk17/Contents/Home" "$TOOLS/jdk17"; do
    [[ -x "$j/bin/java" ]] && { export JAVA_HOME="$j"; break; }
  done
fi
if [[ -z "${JAVA_HOME:-}" ]] && /usr/libexec/java_home -v 17 >/dev/null 2>&1; then
  export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
fi
[[ -n "${JAVA_HOME:-}" ]] || { echo "JDK 17 not found (set JAVA_HOME or unpack it in $TOOLS/jdk17)."; exit 1; }

if [[ -z "${ANDROID_HOME:-}" ]]; then
  for s in "$TOOLS/android-sdk" "$HOME/Library/Android/sdk"; do
    [[ -d "$s/platforms" ]] && { export ANDROID_HOME="$s"; break; }
  done
fi
[[ -n "${ANDROID_HOME:-}" ]] || { echo "Android SDK not found (set ANDROID_HOME or install it in $TOOLS/android-sdk)."; exit 1; }
echo "sdk.dir=$ANDROID_HOME" > local.properties

if [[ ! -x ./gradlew ]]; then
  G="$(command -v gradle || ls -d "$TOOLS"/gradle-*/bin/gradle 2>/dev/null | tail -1 || true)"
  [[ -n "$G" ]] || { echo "Gradle not found: unpack a distribution in $TOOLS/gradle-x.y."; exit 1; }
  "$G" wrapper --gradle-version 8.5
fi

case "${1:-all}" in
  app)    TASKS=(:app:assembleDebug) ;;
  hwtest) TASKS=(:hwtest:assembleDebug) ;;
  test)   TASKS=(:app:testDebugUnitTest) ;;
  *)      TASKS=(:app:assembleDebug :hwtest:assembleDebug) ;;
esac
FLAGS=(--no-daemon -Pkotlin.compiler.execution.strategy=in-process)
[[ "${OFFLINE:-0}" == 1 ]] && FLAGS+=(--offline)
./gradlew --console=plain ${FLAGS[@]+"${FLAGS[@]}"} "${TASKS[@]}"
for a in app/build/outputs/apk/debug/app-debug.apk hwtest/build/outputs/apk/debug/hwtest-debug.apk; do
  if [[ -f "$a" ]]; then echo "APK: $a"; fi
done
