// The dot map of Europe: dots brighten and swell around the pointer, the country under it lights up with its capital.
(() => {
  const plate = document.querySelector('[data-atlas]');
  if (!plate) return;
  const canvas = plate.querySelector('canvas');
  const ctx = canvas.getContext('2d');
  const items = [...plate.querySelectorAll('.capital')];
  const still = matchMedia('(prefers-reduced-motion: reduce)').matches;
  const css = getComputedStyle(document.documentElement);
  const tone = (name) => css.getPropertyValue(name).trim();
  const ink = tone('--color-ink-2'), muted = tone('--color-muted'), accent = tone('--color-accent'), focus = tone('--color-focus');
  let data = null, size = { w: 0, h: 0, cell: 0 }, pointer = null, glow = 0, active = -1, frame = 0;

  const fit = () => {
    const r = canvas.getBoundingClientRect(), dpr = Math.min(devicePixelRatio || 1, 2);
    canvas.width = Math.round(r.width * dpr); canvas.height = Math.round(r.height * dpr);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    size = { w: r.width, h: r.height, cell: r.width / data.w };
    draw();
  };

  const draw = () => {
    frame = 0;
    const { w, h, cell } = size, d = data.dots, reach = cell * 14;
    ctx.clearRect(0, 0, w, h);
    for (let k = 0; k < d.length; k += 3) {
      const x = (d[k] + 0.5) * cell, y = (d[k + 1] + 0.5) * (h / data.h), c = d[k + 2];
      let near = 0;
      if (pointer && glow > 0) {
        const dist = Math.hypot(x - pointer.x, y - pointer.y);
        if (dist < reach) near = (1 - dist / reach) ** 2 * glow;
      }
      const lit = c >= 0 && c === active;
      ctx.globalAlpha = lit ? 1 : c >= 0 ? 0.5 + near * 0.5 : 0.18 + near * 0.3;
      ctx.fillStyle = lit || (c >= 0 && near > 0.3) ? accent : c >= 0 ? focus : muted;
      ctx.beginPath();
      ctx.arc(x, y, cell * ((lit ? 0.62 : 0.52) + near * (still ? 0 : 0.45)), 0, Math.PI * 2);
      ctx.fill();
    }
    ctx.globalAlpha = 1;
  };
  const queue = () => { if (!frame) frame = requestAnimationFrame(draw); };

  const setActive = (i) => {
    if (i === active) return;
    active = i;
    items.forEach((li) => li.classList.toggle('is-on', Number(li.dataset.i) === i));
    queue();
  };

  // the country under the pointer: the nearest dot that belongs to one
  const countryAt = (px, py) => {
    const d = data.dots, cell = size.cell, rowH = size.h / data.h;
    let best = -1, bestD = cell * 2.4;
    for (let k = 0; k < d.length; k += 3) {
      if (d[k + 2] < 0) continue;
      const dist = Math.hypot((d[k] + 0.5) * cell - px, (d[k + 1] + 0.5) * rowH - py);
      if (dist < bestD) { bestD = dist; best = d[k + 2]; }
    }
    return best;
  };

  plate.addEventListener('pointermove', (e) => {
    if (!data) return;
    const r = canvas.getBoundingClientRect();
    pointer = { x: e.clientX - r.left, y: e.clientY - r.top };
    glow = 1;
    const reach = Math.max(110, r.width * 0.12);
    items.forEach((li) => {
      const lr = li.getBoundingClientRect();
      li.classList.toggle('is-near', Math.hypot(lr.left - e.clientX, lr.top + lr.height / 2 - e.clientY) < reach);
    });
    const label = e.target.closest('.capital');
    setActive(label ? Number(label.dataset.i) : countryAt(pointer.x, pointer.y));
    if (!still) {
      const tx = (pointer.x / r.width - 0.5) * 2, ty = (pointer.y / r.height - 0.5) * 2;
      plate.style.setProperty('--tilt-x', `${(-ty * 5).toFixed(2)}deg`);
      plate.style.setProperty('--tilt-y', `${(tx * 6).toFixed(2)}deg`);
    }
    queue();
  });
  plate.addEventListener('pointerleave', () => {
    pointer = null; glow = 0; setActive(-1);
    items.forEach((li) => li.classList.remove('is-near'));
    plate.style.setProperty('--tilt-x', '0deg'); plate.style.setProperty('--tilt-y', '0deg');
    queue();
  });

  if (!window.EUROPE) return;
  data = window.EUROPE;
  plate.style.setProperty('--atlas-ratio', (data.w / 2 / data.h).toFixed(4));
  fit();
  new ResizeObserver(fit).observe(canvas);
})();
