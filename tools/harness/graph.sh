#!/bin/sh
# Runs the app's Graph tab on made-up devices and prints what it does.
# Linux only; needs Xvfb. Build first: mvn clean package (from the repo
# root).
#
#   tools/harness/graph.sh
#
# Screenshots go to tools/harness/out/graph-*.png, with a saved image and
# CSV beside them. The app is given little memory (-Xmx300m) so that the
# refusal of a buffer size too big for it can be seen.
set -u
H=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$H/../.." && pwd)
D=$ROOT/distribution/target/xi-work
O=$H/out
mkdir -p "$O"
rm -f "$O"/graph-*

javac -d "$O" -cp "$D/xi-app.jar:$D/lib/*" "$H/Harness.java" "$H/GraphHarness.java" || exit 1

(cd "$D" && xvfb-run -a -s "-screen 0 1600x1000x24" java -Xmx300m -cp "xi-app.jar:$O" GraphHarness \
    "$O" < /dev/null > "$O/out-graph.log" 2>&1)

grep -E "HARNESS|Exception|Error" "$O/out-graph.log"
