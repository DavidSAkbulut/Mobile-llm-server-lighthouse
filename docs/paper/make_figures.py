"""Draws the paper's figures from data.json as SVG, one IEEE column (3.45 in) wide.

Run from this folder: python make_figures.py
"""
import json
from pathlib import Path

import matplotlib

matplotlib.use("svg")
import matplotlib.pyplot as plt  # noqa: E402
from matplotlib.patches import FancyBboxPatch  # noqa: E402

HERE = Path(__file__).parent
OUT = HERE / "figures"
DATA = json.loads((HERE / "data.json").read_text(encoding="utf-8"))

# Validated categorical slots 1-3 (light surface) and text inks.
BLUE, ORANGE, AQUA, YELLOW = "#257de0", "#f47230", "#00b894", "#f2a600"
TEXT, MUTED, GRID = "#191919", "#666666", "#e3e3e3"
COLUMN_IN = 3.45  # one IEEE column
FULL_IN = COLUMN_IN

plt.rcParams.update({
    "font.family": "serif",
    "font.serif": ["Times New Roman", "Times", "DejaVu Serif"],
    "font.size": 7.5,
    "axes.titlesize": 7.5,
    "axes.labelsize": 7.5,
    "xtick.labelsize": 7,
    "ytick.labelsize": 7,
    "legend.fontsize": 7,
    "axes.edgecolor": MUTED,
    "axes.labelcolor": TEXT,
    "xtick.color": MUTED,
    "ytick.color": MUTED,
    "text.color": TEXT,
    "axes.spines.top": False,
    "axes.spines.right": False,
    "axes.grid": True,
    "axes.grid.axis": "y",
    "grid.color": GRID,
    "grid.linewidth": 0.6,
    "axes.axisbelow": True,
    "svg.fonttype": "none",
    "legend.frameon": False,
})


def save(fig, name):
    fig.savefig(OUT / f"{name}.svg", bbox_inches="tight", pad_inches=0.02)
    plt.close(fig)


def bar_labels(ax, bars, fmt):
    for b in bars:
        h = b.get_height()
        if h > 0:
            ax.annotate(fmt(h), (b.get_x() + b.get_width() / 2, h), xytext=(0, 1.5),
                        textcoords="offset points", ha="center", va="bottom", fontsize=6.5, color=TEXT)


def fig_formats():
    """Prompt reading time per weight format, CPU against GPU."""
    rows = DATA["formats"]["rows"]
    formats = ["Q4_K_M", "Q4_0", "Q8_0"]
    cpu = [next(r for r in rows if r["backend"] == "CPU" and r["format"] == f)["prompt_ms"] / 1000 for f in formats]
    gpu = [next(r for r in rows if r["backend"] == "GPU" and r["format"] == f)["prompt_ms"] / 1000 for f in formats]
    fig, ax = plt.subplots(figsize=(COLUMN_IN, 1.75))
    x = range(len(formats))
    w = 0.36
    b1 = ax.bar([i - w / 2 - 0.01 for i in x], cpu, w, color=BLUE, label="CPU (4 threads)")
    b2 = ax.bar([i + w / 2 + 0.01 for i in x], gpu, w, color=ORANGE, label="GPU (OpenCL, 64-token slices)")
    bar_labels(ax, b1, lambda v: f"{v:.1f}")
    bar_labels(ax, b2, lambda v: f"{v:.1f}")
    ax.set_xticks(list(x), formats)
    ax.set_ylabel("Prompt reading time (s)")
    ax.set_ylim(0, 21)
    ax.legend(loc="upper left", ncol=1, bbox_to_anchor=(0, 1.02))
    save(fig, "fig_formats")


def fig_slices():
    """GPU slice size: total prompt time and the longest frame, same unit, grouped."""
    rows = DATA["slices"]["rows"]
    labels = [f"{r['slice']} tok\n{r['pause_ms']} ms pause" for r in rows]
    total = [r["prompt_ms"] / 1000 for r in rows]
    frame = [r["worst_frame_ms"] / 1000 for r in rows]
    fig, ax = plt.subplots(figsize=(COLUMN_IN, 1.75))
    x = range(len(rows))
    w = 0.36
    b1 = ax.bar([i - w / 2 - 0.01 for i in x], total, w, color=BLUE, label="Prompt reading time")
    b2 = ax.bar([i + w / 2 + 0.01 for i in x], frame, w, color=ORANGE, label="Longest screen frame")
    bar_labels(ax, b1, lambda v: f"{v:.1f}")
    bar_labels(ax, b2, lambda v: f"{v:.2f}")
    ax.set_xticks(list(x), labels)
    ax.set_ylabel("Seconds")
    ax.set_ylim(0, 22)
    ax.legend(loc="upper left", ncol=1, bbox_to_anchor=(0, 1.02))
    save(fig, "fig_slices")


def fig_kernels():
    """Where the GPU spends the prompt: one horizontal bar per part, largest first."""
    k = DATA["kernels"]
    parts = sorted(k["prompt"], key=lambda p: p["ms"])
    short = {"K and V projections (generic Q4_0 kernel)": "K, V projections\n(generic kernel)",
             "Attention KQ and KQV (generic F16 kernel)": "Attention\n(generic F16 kernel)",
             "Q and feed-forward (Adreno Q4_0 kernel)": "Q, output, FFN\n(tuned Adreno kernel)",
             "Other kernels": "Other kernels"}
    names = [short[p["part"]] for p in parts]
    secs = [p["ms"] / 1000 for p in parts]
    busy = k["gpu_busy_ms"] / 1000
    fig, ax = plt.subplots(figsize=(FULL_IN, 1.5))
    colors = [MUTED if "Other" in n else (AQUA if "Adreno" in n else BLUE) for n in names]
    bars = ax.barh(names, secs, height=0.6, color=colors)
    for b, s in zip(bars, secs):
        ax.annotate(f"{s:.2f} s ({100 * s / busy:.0f}%)", (s, b.get_y() + b.get_height() / 2), xytext=(2, 0),
                    textcoords="offset points", va="center", fontsize=6.5)
    ax.grid(axis="y", visible=False)
    ax.grid(axis="x", visible=True)
    ax.set_xlim(0, 6.2)
    ax.set_xlabel(f"GPU time, {k['prompt_tokens']}-token prompt (s)")
    save(fig, "fig_kernels")


def fig_prefix():
    """Prompt reading time per chat turn with the prefix cache."""
    turns = DATA["prefix_cache"]["turns"]
    fig, ax = plt.subplots(figsize=(COLUMN_IN, 1.6))
    x = [t["turn"] for t in turns]
    secs = [t["prompt_ms"] / 1000 for t in turns]
    bars = ax.bar(x, secs, 0.55, color=BLUE)
    for b, t in zip(bars, turns):
        ax.annotate(f"{t['prompt_ms'] / 1000:.2f} s\n{t['cached']}/{t['prompt_tokens']}",
                    (b.get_x() + b.get_width() / 2, b.get_height()), xytext=(0, 1.5),
                    textcoords="offset points", ha="center", va="bottom", fontsize=6.5)
    ax.set_xticks(x, [f"Turn {i}" for i in x])
    ax.set_xlim(0.4, 4.6)
    ax.set_ylabel("Prompt reading time (s)")
    ax.set_xlabel("Labels: time, and cached/total prompt tokens", fontsize=6.5, color=MUTED)
    ax.set_ylim(0, 3.7)
    save(fig, "fig_prefix")


def fig_speculative():
    """Answer time split into guessing and checking, per draft setting (and model when measured)."""
    groups = [("1.5B", DATA["speculative_1_5b"])]
    if "speculative_3b" in DATA:
        groups.append(("3B", DATA["speculative_3b"]))
    labels, guess, check, speed = [], [], [], []
    for name, g in groups:
        for r in g["rows"]:
            setting = "none" if r["max_guesses"] == 0 else f"g = {r['max_guesses']}"
            labels.append(f"{name}\n{setting}")
            guess.append(r["guess_ms"] / 1000)
            check.append(r["check_ms"] / 1000)
            speed.append(r["tok_s"])
    fig, ax = plt.subplots(figsize=(FULL_IN, 2.0))
    ax.axvline(2.5, color=GRID, linewidth=0.8)
    x = list(range(len(labels)))
    b1 = ax.bar(x, check, 0.55, color=BLUE, label="Main model checking")
    b2 = ax.bar(x, guess, 0.55, bottom=check, color=ORANGE, label="Draft model guessing",
                edgecolor="white", linewidth=1.0)
    for i, (c, gs, s) in enumerate(zip(check, guess, speed)):
        ax.annotate(f"{s:.1f}", (i, c + gs), xytext=(0, 1.5), textcoords="offset points",
                    ha="center", va="bottom", fontsize=6.5)
    ax.set_xticks(x, labels)
    ax.set_ylabel("Time for the answer (s)")
    ax.set_xlabel("Main model and guesses per round; labels give tokens/s", fontsize=6.5, color=MUTED)
    ax.set_ylim(0, max(c + gs for c, gs in zip(check, guess)) * 1.32)
    ax.legend(loc="upper left", ncol=1, bbox_to_anchor=(0, 1.04))
    save(fig, "fig_speculative")


def fig_nodes():
    """Answer speed of the four phones, mean and standard deviation over five runs."""
    rows = [r for r in DATA["repeated"]["rows"] if r["model"] in ("0.5B Q4_0", "1.5B Q4_0", "3B Q4_0")]
    names = [r["model"].replace(" Q4_0", "") for r in rows]
    fig, ax = plt.subplots(figsize=(COLUMN_IN, 1.9))
    w = 0.2
    phones = (("phone_a", BLUE, "A (7s Gen 2, 12 GB)"), ("phone_b", ORANGE, "B (750G, 6 GB)"),
              ("phone_c", AQUA, "C (Exynos 9611, 4 GB)"), ("phone_d", YELLOW, "D (865, 6 GB)"))
    for k, (key, color, label) in enumerate(phones):
        off = (k - 1.5) * (w + 0.01)
        xs = [i + off for i, r in enumerate(rows) if r.get(key)]
        mean = [r[key]["gen_tps"][0] for r in rows if r.get(key)]
        sd = [r[key]["gen_tps"][1] for r in rows if r.get(key)]
        bars = ax.bar(xs, mean, w, color=color, label=label,
                      yerr=sd, error_kw=dict(ecolor=TEXT, elinewidth=0.6, capsize=1.2, capthick=0.6))
        for b, m, e in zip(bars, mean, sd):
            ax.annotate(f"{m:.1f}", (b.get_x() + b.get_width() / 2, m + e), xytext=(0, 1.2),
                        textcoords="offset points", ha="center", va="bottom", fontsize=5.8)
    ax.set_xticks(range(len(rows)), [f"Qwen2.5 {n}" for n in names])
    ax.set_ylabel("Answer speed (tokens/s)")
    ax.set_ylim(0, 30)
    ax.legend(loc="upper right", ncol=2, fontsize=6.3, columnspacing=1.0, handlelength=1.2)
    save(fig, "fig_nodes")


def fig_split():
    """Measured cost of splitting a 3B model by layers across phones (llama.cpp RPC over Wi-Fi)."""
    rows = DATA["mesh"]["split_3b_cli"]
    names = [r["phones"] for r in rows]
    vals = [r["tps"] for r in rows]
    fig, ax = plt.subplots(figsize=(COLUMN_IN, 1.45))
    bars = ax.barh(names, vals, height=0.6, color=[BLUE] + [ORANGE] * (len(rows) - 1))
    for b, v in zip(bars, vals):
        ax.annotate(f"{v:.2f}", (v, b.get_y() + b.get_height() / 2), xytext=(2, 0),
                    textcoords="offset points", va="center", fontsize=6.5)
    ax.invert_yaxis()
    ax.grid(axis="y", visible=False)
    ax.grid(axis="x", visible=True)
    ax.set_xlim(0, 7.8)
    ax.set_xlabel("Qwen2.5 3B Q4_0 answer speed, one stream (tokens/s)", fontsize=6.5)
    save(fig, "fig_split")


def fig_compare():
    """3B answer speed and model memory: four phones, a laptop GPU and a projected desktop GPU."""
    c = DATA["compare"]["rows"]
    names = [r["device"] for r in c]
    fig, (a1, a2) = plt.subplots(2, 1, figsize=(COLUMN_IN, 3.0), gridspec_kw=dict(hspace=0.6))
    for ax, key, label, fmt, scale in ((a1, "tok_s", "Qwen2.5 3B Q4_0 answer speed, one stream (tokens/s, log scale)",
                                        lambda v: f"{v:.1f}" if v < 100 else f"{v:.0f}", "log"),
                                       (a2, "model_gb", "Memory available for model weights (GB)",
                                        lambda v: f"{v:.1f}", "linear")):
        vals = [r[key] for r in c]
        colors = [BLUE if r["kind"] == "phone" else ORANGE for r in c]
        bars = ax.barh(names, vals, height=0.6, color=colors)
        for b, r in zip(bars, c):
            if r.get("projected"):
                b.set_hatch("//////")
                b.set_facecolor("white")
                b.set_edgecolor(ORANGE)
                b.set_linewidth(0.8)
        for b, v in zip(bars, vals):
            ax.annotate(fmt(v), (v, b.get_y() + b.get_height() / 2), xytext=(2, 0),
                        textcoords="offset points", va="center", fontsize=6.5)
        ax.set_xscale(scale)
        ax.invert_yaxis()
        ax.grid(axis="y", visible=False)
        ax.grid(axis="x", visible=True)
        ax.set_xlabel(label, fontsize=6.5)
    a1.set_xlim(1, 3000)
    a1.set_xticks([1, 10, 100, 1000], ["1", "10", "100", "1000"])
    a1.minorticks_off()
    a2.set_xlim(0, 38)
    save(fig, "fig_compare")


def box(ax, x, y, w, h, title, lines, fill="#f4f7fc", edge=BLUE):
    ax.add_patch(FancyBboxPatch((x, y), w, h, boxstyle="round,pad=0.006,rounding_size=0.012",
                                linewidth=0.8, edgecolor=edge, facecolor=fill))
    ax.text(x + w / 2, y + h - 0.018, title, ha="center", va="top", fontsize=7, fontweight="bold")
    ax.text(x + w / 2, y + h - 0.052, "\n".join(lines), ha="center", va="top", fontsize=6.5,
            color=MUTED, linespacing=1.3)


def arrow(ax, x1, y1, x2, y2):
    ax.annotate("", (x2, y2), (x1, y1), arrowprops=dict(arrowstyle="-|>", color=MUTED, lw=0.8,
                                                        shrinkA=0, shrinkB=0, mutation_scale=7))


def fig_architecture():
    """System layers, top to bottom, one column wide."""
    fig = plt.figure(figsize=(COLUMN_IN, 3.0))
    ax = fig.add_axes([0, 0, 1, 1])
    ax.set_xlim(0, 1)
    ax.set_ylim(0, 1)
    ax.axis("off")
    ax.grid(False)
    box(ax, 0.02, 0.855, 0.47, 0.13, "In-app chat", ["React WebGUI in a WebView,", "chats in app storage"])
    box(ax, 0.51, 0.855, 0.47, 0.13, "Network clients", ["OpenAI-compatible", "tools and agents"])
    box(ax, 0.02, 0.655, 0.96, 0.14, "HTTP server (Ktor CIO)",
        ["chat, completion and embedding endpoints;", "keep-alive spaces notice a departed client"])
    box(ax, 0.02, 0.455, 0.96, 0.14, "Android app: scheduler and engine",
        ["one generation at a time, model lock, model manager,", "draft candidates chosen by size and memory"], fill="#fff6f0", edge=ORANGE)
    box(ax, 0.02, 0.015, 0.96, 0.38, "Native engine (C++, JNI)",
        ["prefix cache: last context kept per model,",
         "shared start of the prompt reused",
         "speculative loop: draft guesses, main model",
         "checks one batch and keeps its own picks",
         "prompt slices: 64 tokens + pause on OpenCL",
         "one timing line per request; kernel profiling build",
         "llama.cpp / ggml: CPU (repacked Q4_0)",
         "OpenCL (Adreno) | Vulkan"],
        fill="#effaf6", edge=AQUA)
    arrow(ax, 0.255, 0.855, 0.255, 0.795)
    arrow(ax, 0.745, 0.855, 0.745, 0.795)
    arrow(ax, 0.5, 0.655, 0.5, 0.595)
    arrow(ax, 0.5, 0.455, 0.5, 0.395)
    save(fig, "fig_architecture")


def fig_mesh():
    """The mesh as built: an entry phone, queue sharing and a layer split."""
    fig = plt.figure(figsize=(COLUMN_IN, 2.55))
    ax = fig.add_axes([0, 0, 1, 1])
    ax.set_xlim(0, 1)
    ax.set_ylim(0, 1)
    ax.axis("off")
    ax.grid(False)
    box(ax, 0.17, 0.78, 0.66, 0.19, "Entry phone (any phone)",
        ["OpenAI API; signed requests over TLS;", "sends a request to a free phone"])
    box(ax, 0.02, 0.05, 0.45, 0.58, "Queue sharing", ["each phone holds the", "whole model (1.5B);", "a free phone takes", "the next request"])
    box(ax, 0.53, 0.05, 0.45, 0.58, "Layer split", ["one model over phones:", "llama.cpp RPC through", "a TLS tunnel; roomiest", "lender takes the output"],
        fill="#fff6f0", edge=ORANGE)
    for x, t in ((0.06, "B"), (0.18, "C"), (0.30, "D")):
        ax.add_patch(plt.Rectangle((x, 0.09), 0.1, 0.13, facecolor="white", edgecolor=BLUE, linewidth=0.8))
        ax.text(x + 0.05, 0.155, t, ha="center", va="center", fontsize=6.5, color=MUTED)
    for x, t in ((0.60, "A: first"), (0.80, "C: last")):
        ax.add_patch(plt.Rectangle((x, 0.09), 0.13, 0.13, facecolor="white", edgecolor=ORANGE, linewidth=0.8))
        ax.text(x + 0.065, 0.155, t, ha="center", va="center", fontsize=6.2, color=MUTED)
    arrow(ax, 0.735, 0.155, 0.795, 0.155)
    arrow(ax, 0.40, 0.78, 0.25, 0.63)
    arrow(ax, 0.60, 0.78, 0.75, 0.63)
    save(fig, "fig_mesh")


if __name__ == "__main__":
    OUT.mkdir(exist_ok=True)
    for f in (fig_architecture, fig_formats, fig_slices, fig_kernels, fig_prefix, fig_speculative, fig_mesh,
              fig_nodes, fig_compare, fig_split):
        f()
    print("figures written to", OUT)
