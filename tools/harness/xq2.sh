#!/bin/sh
# Runs the real app against tools/fake_xq2.py and prints what the XQ2's
# screens show. Linux only; needs Xvfb. Build first: mvn clean package
# (from the repo root).
#
#   tools/harness/xq2.sh [fake_xq2.py options...]
#
# Set UNPLUG=1 to kill the fake XQ2 mid-run, as a pulled cable.
#
# Screenshots go to tools/harness/out/: xq2-hardware.png, xq2-data.png.
set -u
H=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$H/../.." && pwd)
D=$ROOT/distribution/target/xi-work
O=$H/out
mkdir -p "$O"

javac -d "$O" -cp "$D/xi-app.jar" "$H/Harness.java" "$H/XQ2Tab.java" || exit 1

python3 "$ROOT/tools/fake_xq2.py" --link "$O/port-xq2" "$@" > "$O/fake-xq2.log" 2>&1 &
FAKE=$!
export FAKEPID=$FAKE   # for UNPLUG=1
sleep 0.5

(cd "$D" && xvfb-run -a java -cp "xi-app.jar:$O" XQ2Tab \
    "$O/port-xq2" "$O" < /dev/null > "$O/out-xq2.log" 2>&1)

kill $FAKE 2>/dev/null
grep -E "HARNESS|Exception|Error" "$O/out-xq2.log"
