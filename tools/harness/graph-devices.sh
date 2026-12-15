#!/bin/sh
# Runs the app with a fake X4 in one tab and a fake XQ2 in another, and
# graphs the two together on the Graph tab. Linux only; needs Xvfb. Build
# first: mvn clean package (from the repo root).
#
#   tools/harness/graph-devices.sh
#
# A screenshot goes to tools/harness/out/graph-devices.png.
set -u
H=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$H/../.." && pwd)
D=$ROOT/distribution/target/xi-work
O=$H/out
mkdir -p "$O"

javac -d "$O" -cp "$D/xi-app.jar:$D/lib/*" "$H/Harness.java" "$H/TwoTabs.java" "$H/GraphDevices.java" || exit 1

python3 "$ROOT/tools/fake_x4.py" --link "$O/port-gx4" --j3-link "$O/j3-gx4" --set SRN=923812 \
    --set CJ8=3,102422,+9.47578430E-004,+2.80315304E-004,-1.89477301E-006,+2.11423993E-007,0 \
    --set CJ4=4,0x28,0 > "$O/fake-gx4.log" 2>&1 &
X4=$!
python3 "$ROOT/tools/fake_xq2.py" --link "$O/port-gxq2" > "$O/fake-gxq2.log" 2>&1 &
XQ2=$!
export FAKEPID=$XQ2
sleep 0.5

(cd "$D" && xvfb-run -a -s "-screen 0 1600x1000x24" java -cp "xi-app.jar:$O" GraphDevices \
    "$O/port-gx4" "$O/port-gxq2" "$O" < /dev/null > "$O/out-graph-devices.log" 2>&1)

kill $X4 $XQ2 2>/dev/null
grep -E "HARNESS|Exception|Error" "$O/out-graph-devices.log"
