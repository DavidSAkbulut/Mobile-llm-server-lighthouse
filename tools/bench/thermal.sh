#!/usr/bin/env bash
# Sustained load: waits until the phone has cooled, then sends one request after another and
# records answer speed with the battery and hottest sensor temperature for each.
#
# Usage: tools/bench/thermal.sh <model-id> <requests> [start-below-celsius=33] [wait-max-min=25]
# Prints one line per request; LH_JSON=<file> also writes them.
# Environment as for repeat.sh: ADB, LH_SERIAL, LH_PORT, LH_LOCAL_PORT, LH_PACKAGE.
set -u
export MSYS_NO_PATHCONV=1
HERE=$(cd "$(dirname "$0")" && pwd)
A=("${ADB:-adb}")
[ -n "${LH_SERIAL:-}" ] && A+=(-s "$LH_SERIAL")
MODEL=$1; N=$2; BELOW=${3:-33}; WAIT=${4:-25}
URL=http://127.0.0.1:${LH_LOCAL_PORT:-18090}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

temps() {  # battery and hottest sensor, in tenths of a degree
  "${A[@]}" shell 'b=$(dumpsys battery | grep -m1 temperature | tr -dc 0-9); m=0; for z in /sys/class/thermal/thermal_zone*/temp; do t=$(cat $z 2>/dev/null); [ -n "$t" ] && [ "$t" -gt "$m" ] 2>/dev/null && [ "$t" -lt 150000 ] && m=$t; done; echo "$b $((m / 100))"' | tr -d '\r'
}

bash "$HERE/repeat.sh" "$MODEL" false 1 | grep -m1 "Model loaded"
end=$(( $(date +%s) + WAIT * 60 ))
while :; do
  read -r bat hot <<< "$(temps)"
  [ "$bat" -lt $((BELOW * 10)) ] && break
  [ "$(date +%s)" -ge "$end" ] && { echo "still at $((bat / 10)) C after $WAIT min, starting anyway"; break; }
  sleep 30
done

body() {
  python -c "import json,sys; w='The lighthouse keeper wrote in the log about the storm, the ships and the long night watch. '.split(); p=' '.join((w*40)[:400]); print(json.dumps({'model':sys.argv[1],'messages':[{'role':'user','content':'Note '+sys.argv[2]+'. '+p+'\n\nSummarize this in one sentence, then list three details.'}],'max_tokens':128,'temperature':0}))" "$MODEL" "$1"
}

: > "$WORK/lines"
t0=$(date +%s)
for i in $(seq 1 "$N"); do
  read -r bat hot <<< "$(temps)"
  "${A[@]}" logcat -c
  curl -s -m 900 "$URL/v1/chat/completions" -H 'Content-Type: application/json' -d "$(body $((200 + i)))" >/dev/null
  line=$("${A[@]}" logcat -d -s LlamaJNI:* | grep -m1 "timing:" | sed 's/.*timing: //')
  echo "$i t=$(( $(date +%s) - t0 ))s battery=${bat} hottest=${hot} | $line" | tee -a "$WORK/lines"
done

LINES=$(cygpath -m "$WORK/lines" 2>/dev/null || echo "$WORK/lines")
python - "$LINES" "${LH_JSON:-}" "$MODEL" <<'EOF'
import json, re, sys
rows = []
for line in open(sys.argv[1], encoding="utf-8"):
    m = re.search(r"^(\d+) t=(\d+)s battery=(\d+) hottest=(\d+) .*prompt (\d+) tok \((\d+) cached\) in (\d+) ms \| gen (\d+) tok in (\d+) ms", line)
    if not m:
        continue
    i, t, bat, hot, n, c, pt, g, gt = map(int, m.groups())
    rows.append({"request": i, "t_s": t, "battery_c": bat / 10, "hottest_c": hot / 10,
                 "prompt_tps": (n - c) * 1000 / pt, "gen_tps": g * 1000 / gt})
if rows:
    a, b = rows[0], rows[-1]
    print(f"first: {a['gen_tps']:.2f} tok/s at {a['battery_c']:.1f} C | last: {b['gen_tps']:.2f} tok/s at {b['battery_c']:.1f} C"
          f" (hottest {b['hottest_c']:.1f} C) | {100 * (b['gen_tps'] / a['gen_tps'] - 1):+.0f}%")
if sys.argv[2]:
    json.dump({"model": sys.argv[3], "rows": rows}, open(sys.argv[2], "w"), indent=1)
EOF
