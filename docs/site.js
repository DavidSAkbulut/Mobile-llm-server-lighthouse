// Scroll-driven phone, bar chart and mesh toggles, copy button, reveals and film pausing. No libraries.
(() => {
  const still = matchMedia('(prefers-reduced-motion: reduce)').matches;

  // ---------- the phone that changes with each step ----------
  const steps = [...document.querySelectorAll('[data-step]')];
  const layers = [...document.querySelectorAll('[data-layer]')];
  const pills = [...document.querySelectorAll('[data-goto]')];
  const label = document.querySelector('[data-stage-label]');
  const percent = document.querySelector('[data-stage-percent]');
  const fill = document.querySelector('[data-stage-fill]');
  let current = -1;

  const show = (i) => {
    if (i === current) return;
    current = i;
    steps.forEach((s, k) => s.classList.toggle('is-active', k === i));
    layers.forEach((l, k) => l.classList.toggle('is-on', k === i));
    pills.forEach((p, k) => (k === i ? p.setAttribute('aria-current', 'step') : p.removeAttribute('aria-current')));
    const share = Math.round(((i + 1) / steps.length) * 100);
    if (label) label.textContent = `Stage 0${i + 1} / 0${steps.length} · ${steps[i].dataset.label}`;
    if (percent) percent.textContent = `${share}%`;
    if (fill) fill.style.width = `${share}%`;
  };

  const holder = document.querySelector('.assembly__phone');
  // on narrow screens the phone rides on top, so the reading line sits in the space below it
  const readingLine = () => {
    if (!holder || !matchMedia('(max-width: 56rem)').matches) return innerHeight * 0.55;
    const bottom = Math.max(0, holder.getBoundingClientRect().bottom);
    return bottom + (innerHeight - bottom) * 0.35;
  };

  if (steps.length) {
    // the step whose middle is nearest the reading line wins
    const pick = () => {
      const line = readingLine();
      let best = 0;
      if (holder && matchMedia('(max-width: 56rem)').matches) {
        // narrow: the last step whose top has passed the line, so its heading sits just under the phone
        steps.forEach((s, k) => { if (s.getBoundingClientRect().top <= line) best = k; });
      } else {
        let bestD = Infinity;
        steps.forEach((s, k) => {
          const r = s.getBoundingClientRect();
          const d = Math.abs(r.top + r.height / 2 - line);
          if (d < bestD) { bestD = d; best = k; }
        });
      }
      show(best);
    };
    let ticking = false;
    addEventListener('scroll', () => {
      if (ticking) return;
      ticking = true;
      requestAnimationFrame(() => { ticking = false; pick(); });
    }, { passive: true });
    addEventListener('resize', pick);
    pick();
    pills.forEach((p) => p.addEventListener('click', () => {
      const target = steps[Number(p.dataset.goto)];
      const narrow = holder && matchMedia('(max-width: 56rem)').matches;
      const top = narrow
        ? target.getBoundingClientRect().top + scrollY - holder.offsetHeight - 76
        : target.getBoundingClientRect().top + scrollY - readingLine() + target.offsetHeight / 2;
      scrollTo({ top, behavior: still ? 'auto' : 'smooth' });
    }));
  }

  // ---------- answer-speed bars: 1.5B or 3B ----------
  const bars = [...document.querySelectorAll('[data-bars] .bar')];
  const modelButtons = [...document.querySelectorAll('[data-model]')];
  const drawBars = (model) => {
    const key = model === '15' ? 'v15' : 'v3';
    const max = Math.max(...bars.map((b) => Number(b.dataset[key])));
    bars.forEach((b) => {
      const v = Number(b.dataset[key]);
      b.querySelector('.bar__fill').style.setProperty('--v', `${(v / max) * 100}%`);
      b.querySelector('.bar__value').textContent = v.toFixed(1);
    });
    modelButtons.forEach((m) => m.setAttribute('aria-pressed', String(m.dataset.model === model)));
  };
  if (bars.length) {
    modelButtons.forEach((m) => m.addEventListener('click', () => drawBars(m.dataset.model)));
    drawBars('3');
  }

  // ---------- mesh: queue sharing or layer split ----------
  const map = document.querySelector('[data-meshmap]');
  if (map) {
    const caption = map.querySelector('[data-mesh-caption]');
    const captions = {
      queue: 'Each phone holds the whole model; a free phone takes the next request. Requests went 9, 8, 4 and 3 times to phones D, A, B and C, about in order of their speed.',
      split: 'One model, cut by layers: the phones pool their memory, so a model too big for any one of them still runs. The roomiest phone goes last and takes the output layer.',
    };
    map.querySelectorAll('[data-mode]').forEach((b) => b.addEventListener('click', () => {
      const mode = b.dataset.mode;
      map.dataset.mode = mode;
      map.querySelectorAll('[data-mode]').forEach((o) => o.setAttribute('aria-pressed', String(o === b)));
      caption.textContent = captions[mode];
    }));
  }

  // ---------- copy the curl example ----------
  document.querySelectorAll('[data-copy]').forEach((btn) => btn.addEventListener('click', async () => {
    const text = document.getElementById(btn.dataset.copy).innerText;
    try {
      await navigator.clipboard.writeText(text);
      btn.textContent = 'Copied';
    } catch {
      btn.textContent = 'Select and copy';
    }
    setTimeout(() => { btn.textContent = 'Copy'; }, 1800);
  }));

  // ---------- reveal once ----------
  const reveals = document.querySelectorAll('[data-reveal]');
  if ('IntersectionObserver' in window && !still) {
    const io = new IntersectionObserver((entries) => entries.forEach((e) => {
      if (e.isIntersecting) { e.target.classList.add('is-seen'); io.unobserve(e.target); }
    }), { rootMargin: '0px 0px -10%' });
    reveals.forEach((el) => io.observe(el));
  } else {
    reveals.forEach((el) => el.classList.add('is-seen'));
  }

  // ---------- films off screen pause, to spare the visitor's battery ----------
  const films = document.querySelectorAll('video');
  if (still) films.forEach((v) => { v.removeAttribute('autoplay'); v.pause(); });
  else if ('IntersectionObserver' in window) {
    const vo = new IntersectionObserver((entries) => entries.forEach((e) => {
      if (e.isIntersecting) e.target.play().catch(() => {}); else e.target.pause();
    }), { threshold: 0.05 });
    films.forEach((v) => vo.observe(v));
  }
})();
