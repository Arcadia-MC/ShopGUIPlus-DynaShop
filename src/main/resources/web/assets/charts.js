/*
 * DynaShop dashboard charts: dependency-free SVG line, candlestick and column charts.
 *
 * Conventions: 2px lines with round joins, thin columns (<= 24px) with a 4px rounded data end, flat ~10% area
 * washes (no gradients), solid hairline grid, one y-axis per chart, a crosshair + tooltip listing every series,
 * keyboard navigation (arrow keys) and text that always uses text colours, never the series colour.
 * Colours are CSS custom properties defined in app.css, so light/dark themes switch without re-rendering logic.
 */

const NS = "http://www.w3.org/2000/svg";

function svgEl(tag, attrs = {}, parent) {
  const el = document.createElementNS(NS, tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v !== undefined && v !== null) el.setAttribute(k, String(v));
  }
  if (parent) parent.appendChild(el);
  return el;
}

function htmlEl(tag, cls, text) {
  const el = document.createElement(tag);
  if (cls) el.className = cls;
  if (text !== undefined && text !== null) el.textContent = text;
  return el;
}

/* ------------------------------------------------------------------ scales & ticks */

function niceStep(range, count) {
  const raw = range / Math.max(1, count);
  const mag = Math.pow(10, Math.floor(Math.log10(raw)));
  const norm = raw / mag;
  const step = norm >= 7.5 ? 10 : norm >= 3.5 ? 5 : norm >= 1.5 ? 2 : 1;
  return step * mag;
}

function niceTicks(min, max, count = 5) {
  if (!isFinite(min) || !isFinite(max)) return { min: 0, max: 1, ticks: [0, 1] };
  if (min === max) {
    const pad = Math.abs(min) * 0.05 || 1;
    min -= pad;
    max += pad;
  }
  const step = niceStep(max - min, count);
  const lo = Math.floor(min / step) * step;
  const hi = Math.ceil(max / step) * step;
  const ticks = [];
  for (let v = lo; v <= hi + step / 2; v += step) ticks.push(Number(v.toFixed(10)));
  return { min: lo, max: hi, ticks };
}

const TIME_STEPS = [
  60e3, 5 * 60e3, 15 * 60e3, 30 * 60e3, 3600e3, 3 * 3600e3, 6 * 3600e3, 12 * 3600e3,
  86400e3, 2 * 86400e3, 7 * 86400e3, 14 * 86400e3, 30 * 86400e3, 91 * 86400e3, 365 * 86400e3,
];

function timeTicks(min, max, maxCount) {
  const span = max - min;
  const step = TIME_STEPS.find((s) => span / s <= maxCount) || TIME_STEPS[TIME_STEPS.length - 1];
  const offset = new Date(min).getTimezoneOffset() * 60e3;
  const ticks = [];
  let t = Math.ceil((min - offset) / step) * step + offset;
  for (; t <= max; t += step) ticks.push(t);
  return { ticks, step };
}

function timeFormatter(locale, span) {
  if (span <= 2 * 86400e3) return new Intl.DateTimeFormat(locale, { hour: "2-digit", minute: "2-digit" });
  if (span <= 120 * 86400e3) return new Intl.DateTimeFormat(locale, { month: "short", day: "numeric" });
  return new Intl.DateTimeFormat(locale, { month: "short", year: "numeric" });
}

/** Axis tick labels: full numbers below 10,000, compact (10K, 2.5M) on axes that reach it. */
export function axisFormatter(locale, maxAbs) {
  const nf = maxAbs >= 10000
    ? new Intl.NumberFormat(locale, { notation: "compact", maximumFractionDigits: 1 })
    : new Intl.NumberFormat(locale, { maximumFractionDigits: maxAbs < 10 ? 2 : 0 });
  return (v) => nf.format(v);
}

function textWidth(s) {
  return String(s).length * 6.6 + 4;
}

/* ------------------------------------------------------------------ shared chart frame */

class BaseChart {
  constructor(container, opts) {
    this.container = container;
    this.opts = opts;
    this.index = -1;
    container.classList.add("chart");
    this.legend = htmlEl("div", "chart-legend");
    this.plot = htmlEl("div", "chart-plot");
    this.tooltip = htmlEl("div", "chart-tooltip");
    // Announced only while the chart is driven from the keyboard (see setKeyboard), never on mouse hover.
    this.tooltip.setAttribute("aria-live", "off");
    this.tooltip.setAttribute("aria-atomic", "true");
    this.tooltip.hidden = true;
    this.keyboard = false;
    this.wantFocus = false;
    container.replaceChildren(this.legend, this.plot);
    this.plot.appendChild(this.tooltip);
    this.ro = new ResizeObserver(() => this.schedule());
    this.ro.observe(this.plot);
    this.schedule();
  }

  schedule() {
    if (this.raf) return;
    this.raf = requestAnimationFrame(() => {
      this.raf = 0;
      this.render();
    });
  }

  update(opts) {
    this.opts = { ...this.opts, ...opts };
    this.index = -1;
    this.schedule();
  }

  destroy() {
    this.ro.disconnect();
    if (this.raf) cancelAnimationFrame(this.raf);
    this.raf = 0;
    this.container.replaceChildren();
  }

  /** Moves keyboard focus to the chart's hit area (now, or once it is drawn), optionally at a data index. */
  focus(index) {
    if (Number.isInteger(index) && index >= 0) this.index = index;
    const hit = this.plot.querySelector(".hit");
    if (hit && !this.raf) hit.focus({ preventScroll: true });
    else this.wantFocus = true;
  }

  setKeyboard(on) {
    this.keyboard = on;
    this.tooltip.setAttribute("aria-live", on ? "polite" : "off");
  }

  /** Creates the <svg> and an empty-state when there is nothing to draw. */
  frame(hasData) {
    const width = Math.max(240, this.plot.clientWidth);
    const height = this.opts.height || 260;
    // A re-render (resize, new data) replaces the focused hit area: remember to give focus back.
    const prevHit = this.plot.querySelector(".hit");
    if (prevHit && document.activeElement === prevHit) this.wantFocus = true;
    this.plot.querySelector("svg")?.remove();
    this.plot.querySelector(".chart-empty")?.remove();
    this.tooltip.hidden = true;
    if (!hasData) {
      const empty = htmlEl("div", "chart-empty", this.opts.emptyText || "No data for this period");
      empty.style.height = height + "px";
      this.plot.insertBefore(empty, this.tooltip);
      return null;
    }
    const svg = svgEl("svg", { width, height, viewBox: `0 0 ${width} ${height}`, class: "chart-svg", role: "img" });
    if (this.opts.label) svg.setAttribute("aria-label", this.opts.label);
    this.plot.insertBefore(svg, this.tooltip);
    return { svg, width, height };
  }

  drawYAxis(svg, box, y, ticks, fmt) {
    const g = svgEl("g", { class: "axis axis-y" }, svg);
    for (const v of ticks) {
      const py = y(v);
      svgEl("line", { x1: box.left, x2: box.right, y1: py, y2: py, class: "grid" }, g);
      const label = svgEl("text", { x: box.left - 8, y: py, class: "tick", "text-anchor": "end", "dominant-baseline": "middle" }, g);
      label.textContent = fmt(v);
    }
    svgEl("line", { x1: box.left, x2: box.right, y1: box.bottom, y2: box.bottom, class: "baseline" }, g);
  }

  drawTimeAxis(svg, box, x, min, max) {
    const g = svgEl("g", { class: "axis axis-x" }, svg);
    if (!isFinite(min) || !isFinite(max)) return;
    const maxCount = Math.max(2, Math.floor((box.right - box.left) / 96));
    const { ticks } = timeTicks(min, max, maxCount);
    const fmt = timeFormatter(this.opts.locale, max - min);
    for (const t of ticks) {
      const px = x(t);
      if (px < box.left + 16 || px > box.right - 16) continue;
      const label = svgEl("text", { x: px, y: box.bottom + 18, class: "tick", "text-anchor": "middle" }, g);
      label.textContent = fmt.format(new Date(t));
    }
  }

  /**
   * Time axis for slot-based charts (candles, columns): one slot per data point regardless of the time gaps
   * between them, so labels name the time of the slot they sit under (times[i] at pos(i)).
   */
  drawSlotAxis(svg, box, times, pos) {
    const g = svgEl("g", { class: "axis axis-x" }, svg);
    const n = times.length;
    if (!n) return;
    const fmt = timeFormatter(this.opts.locale, times[n - 1] - times[0]);
    const slotW = n > 1 ? pos(1) - pos(0) : box.right - box.left;
    const step = Math.max(1, Math.ceil(96 / Math.max(slotW, 0.01)));
    for (let i = Math.floor(step / 2); i < n; i += step) {
      const px = pos(i);
      if (px < box.left + 16 || px > box.right - 16) continue;
      const label = svgEl("text", { x: px, y: box.bottom + 18, class: "tick", "text-anchor": "middle" }, g);
      label.textContent = fmt.format(new Date(times[i]));
    }
  }

  /** Transparent overlay that turns pointer/keyboard position into a data index. */
  interact(svg, box, count, positionOf, onIndex) {
    const hit = svgEl("rect", {
      x: box.left, y: box.top, width: Math.max(0, box.right - box.left), height: Math.max(0, box.bottom - box.top),
      class: "hit", tabindex: 0, focusable: "true",
    }, svg);
    hit.setAttribute("aria-label", (this.opts.label || "Chart") + ". " + (this.opts.keyHint || "Use the arrow keys to read values."));
    const byPointer = (i) => {
      this.setKeyboard(false);
      onIndex(i);
    };
    const byKey = (i) => {
      this.setKeyboard(true);
      onIndex(i);
    };
    let focusVisible = () => true;
    try {
      hit.matches(":focus-visible");
      focusVisible = () => hit.matches(":focus-visible");
    } catch {
      /* selector unsupported: treat every focus as keyboard focus */
    }
    const pick = (clientX) => {
      const rect = svg.getBoundingClientRect();
      const px = clientX - rect.left;
      let best = 0;
      let bestD = Infinity;
      for (let i = 0; i < count; i++) {
        const d = Math.abs(positionOf(i) - px);
        if (d < bestD) {
          bestD = d;
          best = i;
        }
      }
      return best;
    };
    hit.addEventListener("pointermove", (e) => byPointer(pick(e.clientX)));
    hit.addEventListener("pointerdown", (e) => byPointer(pick(e.clientX)));
    hit.addEventListener("pointerleave", () => {
      if (!this.keyboard) onIndex(-1);
    });
    hit.addEventListener("blur", () => {
      this.setKeyboard(false);
      onIndex(-1);
    });
    hit.addEventListener("focus", () => {
      // A mouse click also focuses the hit area: only keyboard focus (focus-visible) switches to announcing.
      if (!focusVisible()) return;
      byKey(this.index >= 0 ? Math.min(this.index, count - 1) : count - 1);
    });
    hit.addEventListener("keydown", (e) => {
      let i = this.index < 0 ? count - 1 : Math.min(this.index, count - 1);
      if (e.key === "ArrowLeft") i = Math.max(0, i - 1);
      else if (e.key === "ArrowRight") i = Math.min(count - 1, i + 1);
      else if (e.key === "Home") i = 0;
      else if (e.key === "End") i = count - 1;
      else if (e.key === "Escape") i = -1;
      else return;
      e.preventDefault();
      byKey(i);
    });
    if (this.wantFocus) {
      this.wantFocus = false;
      const active = document.activeElement;
      if (!active || active === document.body) hit.focus({ preventScroll: true });
    }
  }

  /** Tooltip: header line, then rows of {value, name, color, kind}. Values lead, names follow. */
  showTooltip(px, py, header, rows) {
    const t = this.tooltip;
    t.replaceChildren(htmlEl("div", "tt-head", header));
    for (const r of rows) {
      const row = htmlEl("div", "tt-row");
      const key = htmlEl("span", "tt-key tt-key--" + (r.kind || "line"));
      key.style.background = r.color;
      row.append(key, htmlEl("span", "tt-value", r.value), htmlEl("span", "tt-name", r.name));
      t.appendChild(row);
    }
    t.hidden = false;
    const pw = this.plot.clientWidth;
    const tw = t.offsetWidth;
    let left = px + 14;
    if (left + tw > pw - 4) left = px - tw - 14;
    t.style.left = Math.max(4, left) + "px";
    t.style.top = Math.max(0, py - t.offsetHeight / 2) + "px";
  }

  setLegend(entries) {
    this.legend.replaceChildren();
    this.legend.hidden = entries.length === 0;
    for (const e of entries) {
      const item = htmlEl("span", "legend-item");
      const key = htmlEl("span", "legend-key legend-key--" + (e.kind || "line"));
      key.style.background = e.color;
      item.append(key, htmlEl("span", null, e.name));
      this.legend.appendChild(item);
    }
  }
}

/* ------------------------------------------------------------------ line chart */

/**
 * opts: {
 *   series: [{ name, color, points: [{ t, v }], dashed?, band?: [{ t, lo, hi }] }],   v = null leaves a gap
 *   keyHint                    keyboard hint appended to the chart's accessible name (all chart types)
 *   format(v) -> string        value formatter (tooltip and end labels)
 *   time: true                 x values are epoch millis (else plain numbers, see xFormat)
 *   xFormat(x) -> string       tooltip header for the x value
 *   yMin, yMax                 fixed y range (e.g. RSI 0..100)
 *   refLines: [{ v, label }]   horizontal reference lines
 *   area: false                ~10% wash under the first series
 *   height, locale, label, emptyText
 * }
 */
export class LineChart extends BaseChart {
  render() {
    const o = this.opts;
    // Points with an invalid x are dropped; a null/invalid value is kept as a gap in the line.
    const series = (o.series || []).map((s) => ({
      ...s,
      points: (s.points || [])
        .filter((p) => p && Number.isFinite(p.t))
        .map((p) => ({ t: p.t, v: Number.isFinite(p.v) ? p.v : null }))
        .sort((a, b) => a.t - b.t),
      band: (s.band || [])
        .filter((b) => b && Number.isFinite(b.t) && Number.isFinite(b.lo) && Number.isFinite(b.hi))
        .map((b) => {
          const lo = Math.max(0, b.lo);
          return { t: b.t, lo, hi: Math.max(lo, b.hi) };
        })
        .sort((a, b) => a.t - b.t),
    })).filter((s) => s.points.some((p) => p.v !== null));
    this.setLegend(series.length >= 2 ? series.map((s) => ({ name: s.name, color: s.color, kind: "line" })) : []);
    const f = this.frame(series.length > 0);
    if (!f) return;
    const { svg, width, height } = f;

    const lastOf = (s) => {
      for (let i = s.points.length - 1; i >= 0; i--) if (s.points[i].v !== null) return s.points[i];
      return null;
    };
    const xs = series.flatMap((s) => s.points.map((p) => p.t));
    const minX = Math.min(...xs);
    const maxX = Math.max(...xs);
    let lo = Infinity;
    let hi = -Infinity;
    for (const s of series) {
      for (const p of s.points) {
        if (p.v === null) continue;
        lo = Math.min(lo, p.v);
        hi = Math.max(hi, p.v);
      }
      for (const b of s.band || []) {
        lo = Math.min(lo, b.lo);
        hi = Math.max(hi, b.hi);
      }
    }
    for (const r of o.refLines || []) {
      lo = Math.min(lo, r.v);
      hi = Math.max(hi, r.v);
    }
    const yr = o.yMin != null && o.yMax != null ? { min: o.yMin, max: o.yMax, ticks: niceTicks(o.yMin, o.yMax, 4).ticks } : niceTicks(lo, hi, 4);
    const axisFmt = axisFormatter(o.locale, Math.max(Math.abs(yr.min), Math.abs(yr.max)));
    const labelW = Math.max(...yr.ticks.map((v) => textWidth(axisFmt(v))));
    const endW = series.length <= 4 ? Math.max(...series.map((s) => textWidth(o.format(lastOf(s).v)))) + 14 : 12;
    const box = { left: labelW + 10, right: width - endW, top: 10, bottom: height - (o.time === false ? 12 : 30) };
    const x = (t) => (maxX === minX ? (box.left + box.right) / 2 : box.left + ((t - minX) / (maxX - minX)) * (box.right - box.left));
    const y = (v) => box.bottom - ((v - yr.min) / (yr.max - yr.min || 1)) * (box.bottom - box.top);

    this.drawYAxis(svg, box, y, yr.ticks, axisFmt);
    if (o.time !== false) this.drawTimeAxis(svg, box, x, minX, maxX);

    for (const r of o.refLines || []) {
      svgEl("line", { x1: box.left, x2: box.right, y1: y(r.v), y2: y(r.v), class: "refline" }, svg);
      if (r.label) {
        const tx = svgEl("text", { x: box.left + 6, y: y(r.v) - 5, class: "tick ref-label" }, svg);
        tx.textContent = r.label;
      }
    }

    const marks = svgEl("g", { class: "marks" }, svg);
    series.forEach((s, si) => {
      if (s.band && s.band.length) {
        const top = s.band.map((b) => `${x(b.t)},${y(b.hi)}`);
        const bottom = s.band.slice().reverse().map((b) => `${x(b.t)},${y(b.lo)}`);
        const poly = svgEl("polygon", { points: top.concat(bottom).join(" "), class: "band" }, marks);
        poly.style.fill = s.color;
      }
      // Contiguous runs of non-null values; a null value breaks the line (and its area) into a gap.
      const runs = [];
      let run = [];
      for (const p of s.points) {
        if (p.v === null) {
          if (run.length) runs.push(run);
          run = [];
        } else run.push(p);
      }
      if (run.length) runs.push(run);
      const seg = (r) => r.map((p, i) => (i ? "L" : "M") + x(p.t).toFixed(1) + "," + y(p.v).toFixed(1)).join("");
      const d = runs.map(seg).join("");
      if (o.area && si === 0) {
        const ad = runs.filter((r) => r.length > 1)
          .map((r) => `${seg(r)}L${x(r[r.length - 1].t).toFixed(1)},${box.bottom}L${x(r[0].t).toFixed(1)},${box.bottom}Z`).join("");
        if (ad) {
          const area = svgEl("path", { d: ad, class: "area" }, marks);
          area.style.fill = s.color;
        }
      }
      const path = svgEl("path", { d, class: "line" + (s.dashed ? " line--dashed" : "") }, marks);
      path.style.stroke = s.color;
      // A value isolated between two gaps has no line segment: mark it with a small dot.
      for (const r of runs) {
        if (r.length !== 1) continue;
        const solo = svgEl("circle", { cx: x(r[0].t), cy: y(r[0].v), r: 2.5, class: "solo" }, marks);
        solo.style.fill = s.color;
      }
    });

    // End markers + direct end labels (<= 4 series), separated with leader lines when they collide.
    if (series.length <= 4) {
      const ends = series.map((s) => {
        const p = lastOf(s);
        return { s, px: x(p.t), py: y(p.v), ly: y(p.v), text: o.format(p.v) };
      }).sort((a, b) => a.py - b.py);
      for (let i = 1; i < ends.length; i++) {
        if (ends[i].ly - ends[i - 1].ly < 15) ends[i].ly = ends[i - 1].ly + 15;
      }
      for (const e of ends) {
        const dot = svgEl("circle", { cx: e.px, cy: e.py, r: 4, class: "dot" }, marks);
        dot.style.fill = e.s.color;
        if (Math.abs(e.ly - e.py) > 2) {
          svgEl("line", { x1: e.px + 5, y1: e.py, x2: e.px + 10, y2: e.ly, class: "leader" }, marks);
        }
        const label = svgEl("text", { x: e.px + 10, y: e.ly, class: "end-label", "dominant-baseline": "middle" }, marks);
        label.textContent = e.text;
      }
    }

    // Crosshair on the x positions of the longest series.
    const ref = series.reduce((a, b) => (b.points.length > a.points.length ? b : a));
    const cross = svgEl("g", { class: "cross" }, svg);
    cross.style.display = "none";
    const vline = svgEl("line", { y1: box.top, y2: box.bottom, class: "crossline" }, cross);
    const dots = series.map((s) => {
      const c = svgEl("circle", { r: 4, class: "dot" }, cross);
      c.style.fill = s.color;
      return c;
    });
    const nearest = (pts, t) => {
      let best = pts[0];
      for (const p of pts) if (Math.abs(p.t - t) < Math.abs(best.t - t)) best = p;
      return best;
    };
    const xFmt = o.xFormat || ((t) => new Intl.DateTimeFormat(o.locale, { dateStyle: "medium", timeStyle: "short" }).format(new Date(t)));
    this.interact(svg, box, ref.points.length, (i) => x(ref.points[i].t), (i) => {
      this.index = i;
      if (i < 0) {
        cross.style.display = "none";
        this.tooltip.hidden = true;
        return;
      }
      const t = ref.points[i].t;
      const px = x(t);
      cross.style.display = "";
      vline.setAttribute("x1", px);
      vline.setAttribute("x2", px);
      const rows = [];
      let minPy = box.bottom;
      series.forEach((s, si) => {
        const p = nearest(s.points, t);
        if (p.v == null) {
          dots[si].style.display = "none";
          return;
        }
        dots[si].style.display = "";
        dots[si].setAttribute("cx", x(p.t));
        dots[si].setAttribute("cy", y(p.v));
        minPy = Math.min(minPy, y(p.v));
        rows.push({ value: o.format(p.v), name: s.name, color: s.color });
      });
      this.showTooltip(px, Math.max(box.top + 30, minPy), xFmt(t), rows);
    });
  }
}

/* ------------------------------------------------------------------ candlestick chart */

/**
 * opts: { candles: [{ t, o, h, l, c }], format, upLabel, downLabel, height, locale, label, emptyText }
 */
export class CandleChart extends BaseChart {
  render() {
    const o = this.opts;
    // Candles need a valid time and positive open/close; high/low fall back to (and are widened to) the body.
    const candles = (o.candles || [])
      .filter((c) => c && Number.isFinite(c.t) && Number.isFinite(c.o) && Number.isFinite(c.c) && c.o > 0 && c.c > 0)
      .map((c) => {
        const top = Math.max(c.o, c.c);
        const bottom = Math.min(c.o, c.c);
        return {
          t: c.t, o: c.o, c: c.c,
          h: Number.isFinite(c.h) && c.h > 0 ? Math.max(c.h, top) : top,
          l: Number.isFinite(c.l) && c.l > 0 ? Math.min(c.l, bottom) : bottom,
        };
      });
    this.setLegend(candles.length ? [
      { name: o.upLabel || "Rising", color: "var(--up)", kind: "rect" },
      { name: o.downLabel || "Falling", color: "var(--down)", kind: "rect" },
    ] : []);
    const f = this.frame(candles.length > 0);
    if (!f) return;
    const { svg, width, height } = f;

    const lo = Math.min(...candles.map((c) => c.l));
    const hi = Math.max(...candles.map((c) => c.h));
    const yr = niceTicks(lo, hi, 4);
    const axisFmt = axisFormatter(o.locale, Math.max(Math.abs(yr.min), Math.abs(yr.max)));
    const labelW = Math.max(...yr.ticks.map((v) => textWidth(axisFmt(v))));
    const box = { left: labelW + 10, right: width - 12, top: 10, bottom: height - 30 };
    const slot = (box.right - box.left) / candles.length;
    const bodyW = Math.max(1, Math.min(12, slot - 2));
    const cx = (i) => box.left + slot * (i + 0.5);
    const y = (v) => box.bottom - ((v - yr.min) / (yr.max - yr.min || 1)) * (box.bottom - box.top);

    this.drawYAxis(svg, box, y, yr.ticks, axisFmt);
    this.drawSlotAxis(svg, box, candles.map((c) => c.t), cx);

    const marks = svgEl("g", { class: "marks" }, svg);
    const bodies = candles.map((c, i) => {
      const up = c.c >= c.o;
      const color = up ? "var(--up)" : "var(--down)";
      const wick = svgEl("line", { x1: cx(i), x2: cx(i), y1: y(c.h), y2: y(c.l), class: "wick" }, marks);
      wick.style.stroke = color;
      const top = y(Math.max(c.o, c.c));
      const h = Math.max(1, Math.abs(y(c.o) - y(c.c)));
      const body = svgEl("rect", { x: cx(i) - bodyW / 2, y: top, width: bodyW, height: h, rx: bodyW >= 6 ? 1.5 : 0, class: "candle" }, marks);
      body.style.fill = color;
      return body;
    });

    const cross = svgEl("line", { y1: box.top, y2: box.bottom, class: "crossline" }, svg);
    cross.style.display = "none";
    const dateFmt = new Intl.DateTimeFormat(o.locale, { dateStyle: "medium", timeStyle: "short" });
    this.interact(svg, box, candles.length, (i) => cx(i), (i) => {
      this.index = i;
      bodies.forEach((b, bi) => b.classList.toggle("is-active", bi === i));
      if (i < 0) {
        cross.style.display = "none";
        this.tooltip.hidden = true;
        return;
      }
      const c = candles[i];
      cross.style.display = "";
      cross.setAttribute("x1", cx(i));
      cross.setAttribute("x2", cx(i));
      const color = c.c >= c.o ? "var(--up)" : "var(--down)";
      this.showTooltip(cx(i), y(c.h) + 30, dateFmt.format(new Date(c.t)), [
        { value: o.format(c.o), name: o.labels?.open || "Open", color, kind: "rect" },
        { value: o.format(c.h), name: o.labels?.high || "High", color, kind: "rect" },
        { value: o.format(c.l), name: o.labels?.low || "Low", color, kind: "rect" },
        { value: o.format(c.c), name: o.labels?.close || "Close", color, kind: "rect" },
      ]);
    });
  }
}

/* ------------------------------------------------------------------ column chart */

/** opts: { points: [{ t, v }], color, name, format, height, locale, label, emptyText } */
export class ColumnChart extends BaseChart {
  render() {
    const o = this.opts;
    const pts = (o.points || [])
      .filter((p) => p && Number.isFinite(p.t))
      .map((p) => ({ t: p.t, v: Number.isFinite(p.v) && p.v > 0 ? p.v : 0 }));
    this.setLegend([]);
    const f = this.frame(pts.some((p) => p.v > 0));
    if (!f) return;
    const { svg, width, height } = f;

    const yr = niceTicks(0, Math.max(...pts.map((p) => p.v)), 3);
    const axisFmt = axisFormatter(o.locale, yr.max);
    const labelW = Math.max(...yr.ticks.map((v) => textWidth(axisFmt(v))));
    const box = { left: labelW + 10, right: width - 12, top: 10, bottom: height - 30 };
    const slot = (box.right - box.left) / pts.length;
    const barW = Math.max(1, Math.min(24, slot - 2));
    const cx = (i) => box.left + slot * (i + 0.5);
    const y = (v) => box.bottom - (v / (yr.max || 1)) * (box.bottom - box.top);

    this.drawYAxis(svg, box, y, yr.ticks, axisFmt);
    this.drawSlotAxis(svg, box, pts.map((p) => p.t), cx);

    const marks = svgEl("g", { class: "marks" }, svg);
    const bars = pts.map((p, i) => {
      if (!(p.v > 0)) return null;
      const x0 = cx(i) - barW / 2;
      const top = y(p.v);
      const r = Math.min(4, barW / 2, box.bottom - top);
      const d = `M${x0},${box.bottom}V${top + r}Q${x0},${top} ${x0 + r},${top}H${x0 + barW - r}Q${x0 + barW},${top} ${x0 + barW},${top + r}V${box.bottom}Z`;
      const bar = svgEl("path", { d, class: "bar" }, marks);
      bar.style.fill = o.color;
      return bar;
    });

    const dateFmt = new Intl.DateTimeFormat(o.locale, { dateStyle: "medium", timeStyle: "short" });
    this.interact(svg, box, pts.length, (i) => cx(i), (i) => {
      this.index = i;
      bars.forEach((b, bi) => b && b.classList.toggle("is-active", bi === i));
      if (i < 0) {
        this.tooltip.hidden = true;
        return;
      }
      const p = pts[i];
      this.showTooltip(cx(i), Math.max(box.top + 30, y(p.v)), dateFmt.format(new Date(p.t)), [
        { value: o.format(p.v), name: o.name || "", color: o.color, kind: "rect" },
      ]);
    });
  }
}

/* ------------------------------------------------------------------ table view */

/** Accessible table twin of a chart. columns: [{ label, value(row) -> string, num? }] */
export function dataTable(rows, columns, caption) {
  const wrap = htmlEl("div", "table-scroll");
  const table = htmlEl("table", "data-table");
  if (caption) table.appendChild(htmlEl("caption", "sr-only", caption));
  const head = table.createTHead().insertRow();
  for (const c of columns) {
    const th = htmlEl("th", c.num ? "num" : null, c.label);
    th.scope = "col";
    head.appendChild(th);
  }
  const body = table.createTBody();
  for (const r of rows) {
    const tr = body.insertRow();
    for (const c of columns) {
      const td = tr.insertCell();
      td.textContent = c.value(r);
      if (c.num) td.className = "num";
    }
  }
  wrap.appendChild(table);
  return wrap;
}
