#!/usr/bin/env bash
# Compares draft settings fairly: the model stays loaded with its draft, and the settings take
# turns request by request (none, switch on, switch off, none, ...), so a phone that heats up or
# charges during the test slows every setting alike instead of the one measured last.
#
# Usage: tools/bench/interleave.sh <model-id> <cycles> [summary|code]
#   none     the draft is loaded but never asked (debug.lighthouse.spec_max 0)
#   switch   the draft with the automatic switch-off (the default)
#   always   the draft without the switch (debug.lighthouse.spec_probe 0)
# Prints one line per request and a summary per setting; LH_JSON=<file> also writes the requests.
# Environment as for repeat.sh: ADB, LH_SERIAL, LH_PORT, LH_LOCAL_PORT, LH_PACKAGE.
set -u
export MSYS_NO_PATHCONV=1
HERE=$(cd "$(dirname "$0")" && pwd)
A=("${ADB:-adb}")
[ -n "${LH_SERIAL:-}" ] && A+=(-s "$LH_SERIAL")
MODEL=$1; CYCLES=$2; KIND=${3:-summary}
URL=http://127.0.0.1:${LH_LOCAL_PORT:-18090}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"; "${A[@]}" shell "setprop debug.lighthouse.spec_max x; setprop debug.lighthouse.spec_probe x"' EXIT

if [ "$KIND" = code ]; then
  export LH_PROMPT='Write a Python function that returns all prime numbers below n, with comments.'
  ANSWER=160
else
  unset LH_PROMPT
  ANSWER=128
fi
# Loads the model with its draft and sends the warm-up.
bash "$HERE/repeat.sh" "$MODEL" true 1 400 "$ANSWER" | grep -m1 "Model loaded"

body() {
  python -c "import json,os,sys; w='The lighthouse keeper wrote in the log about the storm, the ships and the long night watch. '.split(); p=' '.join((w*40)[:400]); print(json.dumps({'model':sys.argv[1],'messages':[{'role':'user','content':'Note '+sys.argv[2]+'. '+(os.environ.get('LH_PROMPT') or p+'\n\nSummarize this in one sentence, then list three details.')}],'max_tokens':int(sys.argv[3]),'temperature':0}))" "$MODEL" "$1" "$ANSWER"
}

: > "$WORK/lines"
n=100
for c in $(seq 1 "$CYCLES"); do
  for setting in none switch always; do
    case $setting in
      none) "${A[@]}" shell "setprop debug.lighthouse.spec_max 0; setprop debug.lighthouse.spec_probe x" ;;
      switch) "${A[@]}" shell "setprop debug.lighthouse.spec_max x; setprop debug.lighthouse.spec_probe x" ;;
      always) "${A[@]}" shell "setprop debug.lighthouse.spec_max x; setprop debug.lighthouse.spec_probe 0" ;;
    esac
    n=$((n + 1))
    "${A[@]}" logcat -c
    curl -s -m 900 "$URL/v1/chat/completions" -H 'Content-Type: application/json' -d "$(body $n)" >/dev/null
    line=$("${A[@]}" logcat -d -s LlamaJNI:* | grep -E "timing:|draft:" | sed 's/.*LlamaJNI: //' | tr '\n' ' ')
    echo "$c $setting: $line"
    echo "$setting $line" >> "$WORK/lines"
  done
done

LINES=$(cygpath -m "$WORK/lines" 2>/dev/null || echo "$WORK/lines")
python - "$LINES" "${LH_JSON:-}" "$MODEL" "$KIND" <<'EOF'
import json, re, statistics as st, sys
rows = []
for line in open(sys.argv[1], encoding="utf-8"):
    m = re.search(r"^(\w+) .*gen (\d+) tok in (\d+) ms \| draft (\d+)/(\d+) kept", line)
    if not m:
        continue
    off = re.search(r"off at (-?\d+)", line)
    s, g, ms, kept, guessed = m.group(1), *map(int, m.groups()[1:])
    rows.append({"setting": s, "gen_tokens": g, "gen_ms": ms, "gen_tps": g * 1000 / ms, "kept": kept,
                 "guessed": guessed, "off_at": int(off.group(1)) if off else None})
base = None
for s in ("none", "switch", "always"):
    v = [r["gen_tps"] for r in rows if r["setting"] == s]
    if not v:
        continue
    mean = st.mean(v)
    base = base or mean
    sd = st.stdev(v) if len(v) > 1 else 0.0
    print(f"{s:7s} {len(v)} runs | answer {mean:.2f} +- {sd:.2f} tok/s | {100 * (mean / base - 1):+.0f}% against none")
if sys.argv[2]:
    json.dump({"model": sys.argv[3], "prompt": sys.argv[4], "rows": rows}, open(sys.argv[2], "w"), indent=1)
EOF
