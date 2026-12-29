#!/bin/bash
# Build the join screen of this checkout with Skip and run its tests.
#
# usage: check.sh WORK
#
# WORK holds the package, the build output and the caches. The README says how
# to fill it once with the network on. This script runs without a network.
#   WORK/join         the package that prepare.py writes
#   WORK/android-sdk  platforms;android-37.1, build-tools;36.0.0
#   WORK/gradle       Gradle 9.5.0
#   WORK/gradle-home  downloaded dependencies
#   WORK/m2           Robolectric's Android image
#   WORK/swiftpm      SwiftPM's cache
#
# exit 0: all tests passed. exit 1: a test failed. exit 3: it did not build.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work=$(cd "$1" && pwd)
image=${SKIP_IMAGE:-beid-skip}

python3 -I "$here/prepare.py" "$work/join"
project=.build/plugins/outputs/src/BeidJoinTests/destination/skipstone
rm -rf "$work/join/$project/BeidJoin/build/test-results"

status=0
docker run --rm --network none \
  -v "$work/join":/src -v "$work/swiftpm":/root/.cache \
  -v "$work/android-sdk":/sdk:ro -v "$work/gradle":/gradle:ro -e ANDROID_HOME=/sdk \
  -v "$work/gradle-home":/root/.gradle -v "$work/m2":/root/.m2 -w /src "$image" \
  bash -c "
    set -e
    begin=\$SECONDS
    swift package --disable-automatic-resolution --allow-writing-to-package-directory \
      skip-transpile --target BeidJoin --target BeidJoinTests
    echo \"SECONDS transpile \$((SECONDS - begin))\"
    begin=\$SECONDS
    cd $project
    /gradle/bin/gradle --offline --no-daemon --console=plain :BeidJoin:compileDebugUnitTestKotlin
    echo \"SECONDS compile \$((SECONDS - begin))\"
    begin=\$SECONDS
    /gradle/bin/gradle --offline --no-daemon --console=plain :BeidJoin:testDebugUnitTest || true
    echo \"SECONDS test \$((SECONDS - begin))\"
  " || status=$?
if [ "$status" -ne 0 ]; then
  echo "BUILD FAILED"
  exit 3
fi

python3 -I - "$work/join/$project/BeidJoin/build/test-results/testDebugUnitTest" <<'PY'
import pathlib, sys
import xml.etree.ElementTree as xml

cases = [c for f in pathlib.Path(sys.argv[1]).glob("*.xml") for c in xml.parse(f).getroot().iter("testcase")]
failed = sorted(c.get("name") for c in cases if c.find("failure") is not None or c.find("error") is not None)
print(f"{len(cases)} tests, {len(failed)} failed")
for name in failed:
    print(f"FAILED {name}")
if not cases:
    sys.exit(3)
sys.exit(1 if failed else 0)
PY
