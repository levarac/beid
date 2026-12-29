#!/bin/bash
# Fill WORK once, with the network on. After that, check.sh needs no network.
#
# usage: setup.sh WORK
#
# WORK must already hold android-sdk and gradle; see check.sh.
# SKIP_DOCKER_ARGS adds arguments to docker run, for example for a proxy.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work=$(cd "$1" && pwd)
image=${SKIP_IMAGE:-beid-skip}
mkdir -p "$work"/{join,swiftpm,gradle-home,m2}

docker image inspect "$image" >/dev/null 2>&1 || docker build --tag "$image" "$here"
python3 -I "$here/prepare.py" "$work/join"
# shellcheck disable=SC2086
docker run --rm ${SKIP_DOCKER_ARGS:-} \
  -v "$work/join":/src -v "$work/swiftpm":/root/.cache \
  -v "$work/android-sdk":/sdk:ro -v "$work/gradle":/gradle:ro -e ANDROID_HOME=/sdk \
  -v "$work/gradle-home":/root/.gradle -v "$work/m2":/root/.m2 -w /src "$image" \
  bash -c "
    set -e
    swift package resolve
    swift package --disable-automatic-resolution --allow-writing-to-package-directory \
      skip-transpile --target BeidJoin --target BeidJoinTests
    cd .build/plugins/outputs/src/BeidJoinTests/destination/skipstone
    /gradle/bin/gradle --no-daemon --console=plain :BeidJoin:testDebugUnitTest
  "
