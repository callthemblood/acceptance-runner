#!/bin/sh
# Builds Runner.app for macOS from this folder and puts it on the Desktop, or replaces the one that is there.
#
#   scripts/update-app.sh                 take new changes from GitHub, build, replace and open
#   scripts/update-app.sh --local         build what is in this folder now, without asking GitHub
#   scripts/update-app.sh --build-only    leave the result in build/desktop/Runner.app
#   scripts/update-app.sh --app PATH      another place than ~/Desktop/Runner.app
#
# The old version stays until the new one has been built and has answered.
set -eu
say() { printf '%s\n' "$*"; }
stop() { say "$*" >&2; exit 1; }

app=$HOME/Desktop/Runner.app; pull=yes; install=yes
while [ $# -gt 0 ]; do
  case $1 in
    --local) pull=no ;;
    --build-only) pull=no; install=no ;;
    --app) [ $# -ge 2 ] || stop "--app needs a path."; app=$2; shift ;;
    *) stop "Unknown option $1. See the start of $0." ;;
  esac
  shift
done
case $app in */*.app) ;; *) stop "The path must end with .app: $app" ;; esac
[ "$(uname)" = Darwin ] || stop "Runner.app can be built only on macOS. Elsewhere use ./gradlew run."
command -v swiftc >/dev/null || stop "Install Apple's command line tools first: xcode-select --install"
command -v npm >/dev/null || stop "Install Node.js 22 or newer first."
source=$(cd "$(dirname "$0")/.." && pwd)
cd "$source"

# The shell reads a script while it runs, and an update may change this very file. Go on from a copy.
if [ -z "${RUNNER_UPDATE_COPY:-}" ] && [ "$pull" = yes ]; then
  if git rev-parse --verify --quiet '@{upstream}' >/dev/null; then
    say "Taking new changes for $(git branch --show-current)…"
    git pull --ff-only --quiet || stop "The changes could not be taken. If you changed files here, commit them or run with --local."
  else
    say "This branch has no counterpart on GitHub, so the local files are used."
  fi
  RUNNER_UPDATE_COPY=yes exec sh "$source/scripts/update-app.sh" --app "$app"
fi

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/jlink" ]; then
  JAVA_HOME=$(/usr/libexec/java_home -v 21+ 2>/dev/null) || stop "Install JDK 21 or newer first."
fi
[ -x "$JAVA_HOME/bin/jlink" ] || stop "The JDK in $JAVA_HOME has no jlink. Install a full JDK 21 or newer."
export JAVA_HOME

say "Building the server and the page…"
./gradlew :server:installDist --quiet --console=plain

say "Putting Runner.app together…"
new=$source/build/desktop/Runner.app
rm -rf "$new"
mkdir -p "$new/Contents/MacOS" "$new/Contents/Resources/server"
cp desktop/macos/Info.plist "$new/Contents/Info.plist"
cp desktop/macos/Runner.icns "$new/Contents/Resources/"
cp server/build/install/server/lib/*.jar "$new/Contents/Resources/server/"
modules=java.base,java.desktop,java.instrument,java.management,java.net.http,java.sql,jdk.unsupported
# Older Java keeps the cryptography that most https sites need in a module of its own.
if "$JAVA_HOME/bin/java" --list-modules | grep -q '^jdk.crypto.ec@'; then modules=$modules,jdk.crypto.ec; fi
"$JAVA_HOME/bin/jlink" --add-modules "$modules" --strip-debug --no-header-files --no-man-pages --output "$new/Contents/Resources/runtime"
swiftc -O -swift-version 5 -target "$(uname -m)-apple-macos14.0" -o "$new/Contents/MacOS/Runner" desktop/macos/Runner.swift

set_info() { /usr/libexec/PlistBuddy -c "Set :$1 $2" "$new/Contents/Info.plist"; }
number=$(git rev-list --count HEAD)
set_info CFBundleShortVersionString "1.$number"
set_info CFBundleVersion "$number"
set_info RunnerCommit "$(git rev-parse HEAD)"
set_info RunnerSource "$source"

# Without a paid Apple certificate the signature is a local one, which is enough on the computer that built the app.
# The rule below names the app and not its content, so macOS keeps the permissions you gave it after an update.
identity=${RUNNER_SIGN_IDENTITY:--}
find "$new/Contents/Resources/runtime" -type f \( -name '*.dylib' -o -perm -u+x \) -exec codesign --force --sign "$identity" {} + 2>/dev/null
if [ "$identity" = - ]; then
  codesign --force --sign - --requirements '=designated => identifier "dev.runner.desktop"' "$new" 2>/dev/null
else
  codesign --force --sign "$identity" "$new"
fi
codesign --verify --deep --strict "$new" || stop "The signature of the new app is not valid."

say "Checking that the new version starts…"
trial=$(mktemp -d)
port=$((20000 + $$ % 20000))
RUNNER_HOME=$trial RUNNER_PORT=$port "$new/Contents/Resources/runtime/bin/java" -cp "$new/Contents/Resources/server/*" dev.runner.MainKt --no-open > "$trial/log" 2>&1 &
pid=$!
answered=no; tries=0
while [ "$tries" -lt 100 ] && kill -0 "$pid" 2>/dev/null; do
  if curl -fs -o /dev/null "http://127.0.0.1:$port/api/projects"; then answered=yes; break; fi
  tries=$((tries + 1)); sleep 0.2
done
kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true
[ "$answered" = yes ] || { cat "$trial/log" >&2; rm -rf "$trial"; stop "The new version does not start. The old one stays."; }
rm -rf "$trial"

if [ "$install" = no ]; then say "Ready: $new"; exit 0; fi

# With -a the search also sees the application that started this script to update itself.
running() { pgrep -a -f "^$app/Contents/MacOS/Runner" || true; }
if [ -n "$(running)" ]; then
  say "Closing the old version…"
  kill $(running) 2>/dev/null || true
  waited=0
  while [ -n "$(running)" ]; do
    waited=$((waited + 1))
    [ "$waited" -lt 180 ] || stop "Runner is still open, so it was not replaced. Quit it and run this again."
    sleep 1
  done
fi
if [ -e "$app" ]; then
  [ "$(/usr/libexec/PlistBuddy -c 'Print :CFBundleIdentifier' "$app/Contents/Info.plist" 2>/dev/null)" = dev.runner.desktop ] || stop "$app is another application. Give a different place with --app."
  rm -rf "$app"
fi
mv "$new" "$app"
open "$app"
say "Runner 1.$number is on its place: $app"
