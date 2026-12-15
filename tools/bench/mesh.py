"""Measures what several Lighthouse phones serve together.

A small coordinator holds one queue of chat requests. Every phone has a worker that takes the
next request as soon as it is free, so a fast phone simply takes more of them: this is the
"independent inference" mesh, where each phone holds a whole model.

Usage:
  python tools/bench/mesh.py --model qwen2.5-3b-instruct-q4_0 --requests 32 \
      --node A=http://127.0.0.1:18090 --node B=http://127.0.0.1:18091 [--json out.json]

Each node is a name and the base URL of its OpenAI-compatible server (for example an adb
forward). The model must already be loaded on every node. The run prints one line per request,
then the combined answer speed against each phone's own speed in the same run.
"""

import argparse
import json
import queue
import sys
import threading
import time
import urllib.error
import urllib.request

TASKS = [
    "Summarize the following log in one sentence, then list three details.\n\n{text}",
    "Write a Python function that returns all prime numbers below n, with comments.",
    "Translate into German: The lighthouse keeper watched the ships through the long night.",
    "Explain in three short paragraphs why the sky is blue.",
    "List five things to check before a sailing trip, one line each.",
    "Write a short email asking a colleague to move a meeting to Thursday.",
]
LOG = ("The lighthouse keeper wrote in the log about the storm, the ships and the long "
       "night watch. ") * 25


def parse_node(text):
    name, sep, url = text.partition("=")
    if not sep or not name or not url.startswith("http"):
        raise argparse.ArgumentTypeError(f"expected NAME=http://host:port, got {text!r}")
    return name, url.rstrip("/")


def build_requests(count, model, answer):
    for i in range(count):
        task = TASKS[i % len(TASKS)].format(text=LOG)
        yield i, {
            "model": model,
            "messages": [{"role": "user", "content": f"Request {i}. {task}"}],
            "max_tokens": answer,
            "temperature": 0,
        }


def send(url, body, timeout):
    data = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(url + "/v1/chat/completions", data=data,
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        # A mesh names the phone that answered when it was not the one asked.
        return json.loads(resp.read().decode("utf-8")), resp.headers.get("X-Lighthouse-Mesh-Node")


def worker(name, url, jobs, results, lock, timeout, t0):
    while True:
        try:
            i, body = jobs.get_nowait()
        except queue.Empty:
            return
        start = time.monotonic()
        try:
            reply, served_by = send(url, body, timeout)
            usage = reply.get("usage", {})
            row = {"request": i, "node": name, "ok": True, "served_by": served_by or "entry",
                   "prompt_tokens": usage.get("prompt_tokens", 0),
                   "completion_tokens": usage.get("completion_tokens", 0)}
        except (urllib.error.URLError, TimeoutError, OSError, ValueError) as err:
            row = {"request": i, "node": name, "ok": False, "error": str(err),
                   "prompt_tokens": 0, "completion_tokens": 0}
        end = time.monotonic()
        row.update(start_s=round(start - t0, 3), end_s=round(end - t0, 3),
                   seconds=round(end - start, 3))
        with lock:
            results.append(row)
            state = f"{row['completion_tokens']} tok in {row['seconds']:.1f} s by {row['served_by']}" if row["ok"] \
                else f"FAILED: {row['error']}"
            print(f"{row['end_s']:7.1f}s  {name}: request {i} {state}", flush=True)
        if not row["ok"]:
            # A phone that failed once leaves the mesh; its request goes back to the queue.
            jobs.put((i, body))
            return


def summarize(nodes, results, wall):
    ok = [r for r in results if r["ok"]]
    total = sum(r["completion_tokens"] for r in ok)
    print(f"\n{len(ok)} of {len(results)} requests answered in {wall:.1f} s | "
          f"{total} answer tokens | combined {total / wall:.2f} tok/s")
    per_node = {}
    for name, _ in nodes:
        mine = [r for r in ok if r["node"] == name]
        busy = sum(r["seconds"] for r in mine)
        tokens = sum(r["completion_tokens"] for r in mine)
        own = tokens / busy if busy else 0.0
        per_node[name] = {"requests": len(mine), "tokens": tokens, "busy_s": round(busy, 1),
                          "own_tps": round(own, 3), "share_tps": round(tokens / wall, 3)}
        print(f"  {name}: {len(mine):3d} requests | {tokens:5d} tokens | "
              f"{own:.2f} tok/s while busy | {tokens / wall:.2f} tok/s of the whole run")
    served = {}
    for r in ok:
        served.setdefault(r["served_by"], []).append(r)
    if len(served) > 1 or "entry" not in served:
        print("  answered by:")
    for phone, rows in sorted(served.items()):
        tokens = sum(r["completion_tokens"] for r in rows)
        busy = sum(r["seconds"] for r in rows)
        print(f"    {phone}: {len(rows)} requests | {tokens} tokens | {tokens / busy:.2f} tok/s per request")
    return {"wall_s": round(wall, 2), "served_by": {k: len(v) for k, v in served.items()}, "answer_tokens": total,
            "combined_tps": round(total / wall, 3), "nodes": per_node}


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--node", action="append", type=parse_node, required=True)
    ap.add_argument("--model", required=True)
    ap.add_argument("--requests", type=int, default=24)
    ap.add_argument("--answer", type=int, default=128)
    ap.add_argument("--timeout", type=float, default=900)
    ap.add_argument("--json")
    args = ap.parse_args()
    if args.requests < 1 or args.answer < 1:
        ap.error("--requests and --answer must be positive")

    jobs = queue.Queue()
    for item in build_requests(args.requests, args.model, args.answer):
        jobs.put(item)
    results, lock = [], threading.Lock()
    t0 = time.monotonic()
    threads = [threading.Thread(target=worker, args=(name, url, jobs, results, lock,
                                                     args.timeout, t0))
               for name, url in args.node]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    wall = time.monotonic() - t0
    if not jobs.empty():
        print(f"{jobs.qsize()} requests left unanswered: every phone failed", file=sys.stderr)
    summary = summarize(args.node, results, wall)
    if args.json:
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump({"model": args.model, "answer": args.answer, "summary": summary,
                       "requests": sorted(results, key=lambda r: r["request"])}, f, indent=1)
    return 0 if summary["answer_tokens"] else 1


if __name__ == "__main__":
    sys.exit(main())
