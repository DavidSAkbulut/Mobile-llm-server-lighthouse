#!/usr/bin/env bash
# Repeats one measurement on a phone and prints mean and standard deviation.
#
# Usage: tools/bench/repeat.sh <model-id> <draft true|false> <runs> [prompt-words] [answer-tokens]
#   model-id   a model already on the phone, its file name without ".gguf" (always on the CPU)
#   draft      lets the app use a draft model for speculative decoding
#
# Every run starts its prompt with a different number, so the prefix cache only holds the chat
# template's first tokens; prompt speed is counted over the tokens that were actually read.
# Prints one line per run, then a summary line; with LH_JSON=<file> also writes the runs as JSON.
# Needs a debug build, adb, curl and python. Environment: LH_PACKAGE, LH_PORT (8080), LH_LOCAL_PORT,
# ADB, LH_SERIAL, LH_JSON, and LH_PROMPT to replace the summary task with another prompt.
set -u
export MSYS_NO_PATHCONV=1
A=("${ADB:-adb}")
[ -n "${LH_SERIAL:-}" ] && A+=(-s "$LH_SERIAL")
P=${LH_PACKAGE:-io.github.davidsakbulut.lighthouse.debug}
PORT=${LH_PORT:-8080}
LOCAL_PORT=${LH_LOCAL_PORT:-18090}
MODEL=$1; DRAFT=$2; RUNS=$3; WORDS=${4:-400}; ANSWER=${5:-128}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

"${A[@]}" shell am force-stop "$P"
printf '%s' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"last_loaded\">$MODEL</string><boolean name=\"gpu_enabled\" value=\"false\" /><boolean name=\"draft_enabled\" value=\"$DRAFT\" /></map>" > "$WORK/models.xml"
LOCAL_XML="$WORK/models.xml"; command -v cygpath >/dev/null && LOCAL_XML=$(cygpath -m "$LOCAL_XML")
"${A[@]}" push "$LOCAL_XML" /data/local/tmp/lh-models.xml >/dev/null
"${A[@]}" shell "chmod 644 /data/local/tmp/lh-models.xml; run-as $P sh -c 'cat /data/local/tmp/lh-models.xml > shared_prefs/models.xml'; rm /data/local/tmp/lh-models.xml"
"${A[@]}" logcat -c
"${A[@]}" shell monkey -p "$P" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
"${A[@]}" forward tcp:$LOCAL_PORT tcp:$PORT >/dev/null
URL=http://127.0.0.1:$LOCAL_PORT

for _ in $(seq 1 90); do
  curl -s -m 3 "$URL/v1/models" | grep -q "\"$MODEL\"" && break
  sleep 2
done
curl -s -m 3 "$URL/v1/models" | grep -q "\"$MODEL\"" || { echo "model $MODEL did not load"; exit 1; }
sleep 4
"${A[@]}" logcat -d | grep -m1 "Model loaded" | sed 's/.*Model loaded/Model loaded/'

body() {
  python -c "import json,os,sys; w='The lighthouse keeper wrote in the log about the storm, the ships and the long night watch. '.split(); n=int(sys.argv[2]); p=' '.join((w*(n//len(w)+1))[:n]); print(json.dumps({'model':sys.argv[1],'messages':[{'role':'user','content':'Note '+sys.argv[3]+'. '+(os.environ.get('LH_PROMPT') or p+'\n\nSummarize this in one sentence, then list three details.')}],'max_tokens':int(sys.argv[4]),'temperature':0}))" "$MODEL" "$WORDS" "$1" "$ANSWER"
}

curl -s -m 600 "$URL/v1/chat/completions" -H 'Content-Type: application/json' -d "$(body 0)" >/dev/null
: > "$WORK/lines"
for i in $(seq 1 "$RUNS"); do
  "${A[@]}" logcat -c
  curl -s -m 900 "$URL/v1/chat/completions" -H 'Content-Type: application/json' -d "$(body "$i")" >/dev/null
  line=$("${A[@]}" logcat -d -s LlamaJNI:* | grep -m1 "timing:" | sed 's/.*timing: //')
  echo "run $i: $line"
  echo "$line" >> "$WORK/lines"
done

LINES=$(cygpath -m "$WORK/lines" 2>/dev/null || echo "$WORK/lines")
python - "$LINES" "${LH_JSON:-}" "$MODEL" "$DRAFT" <<'EOF'
import json, re, statistics as st, sys
runs = []
for line in open(sys.argv[1], encoding="utf-8"):
    m = re.search(r"prompt (\d+) tok \((\d+) cached\) in (\d+) ms \| gen (\d+) tok in (\d+) ms", line)
    if not m:
        continue
    n, c, pt, g, gt = map(int, m.groups())
    runs.append({"prompt_tokens": n, "cached": c, "prompt_ms": pt, "gen_tokens": g, "gen_ms": gt,
                 "prompt_tps": (n - c) * 1000 / pt, "gen_tps": g * 1000 / gt})
def ms(k):
    v = [r[k] for r in runs]
    return st.mean(v), (st.stdev(v) if len(v) > 1 else 0.0)
if runs:
    p, ps = ms("prompt_tps"); g, gs = ms("gen_tps")
    print(f"summary: {len(runs)} runs | prompt {p:.1f} +- {ps:.1f} tok/s | answer {g:.2f} +- {gs:.2f} tok/s")
if sys.argv[2]:
    json.dump({"model": sys.argv[3], "draft": sys.argv[4] == "true", "runs": runs}, open(sys.argv[2], "w"), indent=1)
EOF
