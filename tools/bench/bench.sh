#!/usr/bin/env bash
# Measures one non-streaming request on a phone over adb: prompt-reading and generation time
# (from the app's "timing:" log line) and how responsive the screen stays meanwhile.
#
# Usage: tools/bench/bench.sh <model-id> <gpu true|false> <prompt-words> [opencl-slice] [opencl-pause-ms]
#   model-id   a model already on the phone, its file name without ".gguf"
#   gpu        loads the model on the GPU (true) or the CPU (false)
#
# Needs a debug build (it writes the app's settings with run-as), adb, curl and python.
# Environment: LH_PACKAGE (default io.github.davidsakbulut.lighthouse.debug),
#              LH_PORT (the app's server port, default 8090), ADB (path to adb).
#
# Screen responsiveness: screenshots are taken back to back while the request runs; the slowest
# one shows how long the screen could not draw (a frozen phone makes it take seconds).
set -u
export MSYS_NO_PATHCONV=1
ADB=${ADB:-adb}
P=${LH_PACKAGE:-io.github.davidsakbulut.lighthouse.debug}
PORT=${LH_PORT:-8090}
LOCAL_PORT=18090
MODEL=$1; GPU=$2; WORDS=$3; SLICE=${4:-}; PAUSE=${5:-}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

"$ADB" shell am force-stop "$P"
"$ADB" shell setprop debug.lighthouse.cl_slice "${SLICE:-\"\"}"
"$ADB" shell setprop debug.lighthouse.cl_pause_ms "${PAUSE:-\"\"}"

# The app loads its last model at start, on the GPU or not as its settings say.
printf '%s' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"last_loaded\">$MODEL</string><boolean name=\"gpu_enabled\" value=\"$GPU\" /></map>" > "$WORK/models.xml"
# On Windows (Git Bash) adb.exe needs a Windows path.
LOCAL_XML="$WORK/models.xml"; command -v cygpath >/dev/null && LOCAL_XML=$(cygpath -m "$LOCAL_XML")
"$ADB" push "$LOCAL_XML" /data/local/tmp/lh-models.xml >/dev/null
"$ADB" shell "chmod 644 /data/local/tmp/lh-models.xml; run-as $P sh -c 'cat /data/local/tmp/lh-models.xml > shared_prefs/models.xml'; rm /data/local/tmp/lh-models.xml"
"$ADB" logcat -c
"$ADB" shell monkey -p "$P" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
"$ADB" forward tcp:$LOCAL_PORT tcp:$PORT >/dev/null
URL=http://127.0.0.1:$LOCAL_PORT

models=""
for _ in $(seq 1 60); do
  models=$(curl -s -m 3 "$URL/v1/models")
  echo "$models" | grep -q "\"$MODEL\"" && break
  sleep 2
done
echo "$models" | grep -q "\"$MODEL\"" || { echo "model $MODEL did not load"; exit 1; }
"$ADB" logcat -d | grep -m1 "Model loaded" | sed 's/.*Model loaded/Model loaded/'

PROMPT=$(python -c "import sys; w='The lighthouse keeper wrote in the log about the storm, the ships and the long night watch. '.split(); n=int(sys.argv[1]); print(' '.join((w*(n//len(w)+1))[:n]))" "$WORDS")
BODY=$(python -c "import json,sys; print(json.dumps({'model':sys.argv[1],'messages':[{'role':'user','content':sys.argv[2]+'\n\nSummarize this in one sentence.'}],'max_tokens':64,'temperature':0}))" "$MODEL" "$PROMPT")

# A warm-up request, so one-time costs (GPU kernel compilation) do not count.
curl -s -m 300 "$URL/v1/chat/completions" -H 'Content-Type: application/json' \
  -d "{\"model\":\"$MODEL\",\"messages\":[{\"role\":\"user\",\"content\":\"Hi\"}],\"max_tokens\":8}" >/dev/null
"$ADB" logcat -c

( worst=0; n=0
  while [ ! -f "$WORK/done" ]; do
    t0=$(date +%s%3N); "$ADB" exec-out screencap -p > /dev/null; t=$(( $(date +%s%3N) - t0 ))
    n=$((n + 1)); [ $t -gt $worst ] && worst=$t
    echo "$worst ms over $n screenshots" > "$WORK/worst"
  done ) &
OUT=$(curl -s -m 900 "$URL/v1/chat/completions" -H 'Content-Type: application/json' -d "$BODY")
touch "$WORK/done"; wait

"$ADB" logcat -d | grep -m1 "timing:" | sed 's/.*timing: //'
echo "slowest screenshot during the request: $(cat "$WORK/worst" 2>/dev/null || echo none)"
echo "$OUT" | python -c "import json,sys; d=json.load(sys.stdin); print('answer:', d['choices'][0]['message']['content'][:160].replace('\n',' '))" 2>/dev/null \
  || echo "unexpected answer: ${OUT:0:300}"

"$ADB" shell setprop debug.lighthouse.cl_slice '""'
"$ADB" shell setprop debug.lighthouse.cl_pause_ms '""'
