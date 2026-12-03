/*
 * DynaShop web dashboard.
 * A client of the DynaShop REST API (/api/v1): it has no other data source, so it works the same whether the
 * plugin serves it (api.dashboard.enabled) or it is hosted on any static web host pointed at the API.
 * All server-provided text is inserted with textContent, never innerHTML.
 */
import { icon } from "./icons.js";
import { LineChart, CandleChart, ColumnChart, dataTable } from "./charts.js";
import { t, setLang, getLang, detectLang, LANGS } from "./i18n.js";

/* ------------------------------------------------------------------ storage & state */

const store = {
  get(key, def) {
    try {
      const v = localStorage.getItem("dynashop." + key);
      return v === null ? def : v;
    } catch {
      return def;
    }
  },
  set(key, value) {
    try {
      if (value === null || value === "") localStorage.removeItem("dynashop." + key);
      else localStorage.setItem("dynashop." + key, value);
    } catch {
      /* storage disabled */
    }
  },
};

function sessionGet(key) {
  try {
    return sessionStorage.getItem("dynashop." + key) || "";
  } catch {
    return "";
  }
}

function sessionSet(key, value) {
  try {
    if (value) sessionStorage.setItem("dynashop." + key, value);
    else sessionStorage.removeItem("dynashop." + key);
  } catch {
    /* storage disabled */
  }
}

const params = new URLSearchParams(location.search);

/**
 * Normalizes an API base address: http(s) only, without credentials, query or fragment, no trailing slash.
 * Returns "" for "same origin as the page" and null when the address is not acceptable.
 */
function normalizeApiBase(raw) {
  const s = String(raw ?? "").trim();
  if (!s) return "";
  let u;
  try {
    u = new URL(s, location.href);
  } catch {
    return null;
  }
  if (u.protocol !== "http:" && u.protocol !== "https:") return null;
  return (u.origin + u.pathname).replace(/\/+$/, "");
}

/** Origin the API requests (and therefore the tokens) go to. */
function apiOrigin(base) {
  if (!base) return location.origin;
  try {
    return new URL(base, location.href).origin;
  } catch {
    return location.origin;
  }
}

// Tokens are stored per API origin, so a token is only ever sent to the origin it was entered for.
const storedToken = (origin) => store.get("token:" + origin, "");
const storedAdminToken = (origin) => sessionGet("adminToken:" + origin);

/** Older versions kept one un-keyed token: it belongs to the page's own origin, never to a configured remote API. */
function migrateLegacyTokens() {
  const own = location.origin;
  const legacy = store.get("token", "");
  if (legacy) {
    if (!storedToken(own)) store.set("token:" + own, legacy);
    store.set("token", null);
  }
  const legacyAdmin = sessionGet("adminToken");
  if (legacyAdmin) {
    if (!storedAdminToken(own)) sessionSet("adminToken:" + own, legacyAdmin);
    sessionSet("adminToken", "");
  }
}

migrateLegacyTokens();
const urlApi = params.has("api") ? normalizeApiBase(params.get("api")) : null;
const initialApiBase = urlApi ?? normalizeApiBase(store.get("apiBase", "")) ?? "";
const initialOrigin = apiOrigin(initialApiBase);

const state = {
  apiBase: initialApiBase,
  token: storedToken(initialOrigin),
  adminToken: storedAdminToken(initialOrigin),
  theme: store.get("theme", "system"),
  autoRefresh: store.get("autoRefresh", "1") === "1",
  status: null,
  shops: [],
  shopById: new Map(),
  items: [],
  updatedAt: null,
  filters: { q: "", shop: "", mode: "", pricing: "" },
  sort: { key: "name", dir: 1 },
  limit: 100,
  period: store.get("period", "1d"),
  priceView: store.get("priceView", "line"),
  candleSide: "buy",
  show: { price: "chart", volume: "chart" },
  trendDays: 7,
  view: null,
};

/**
 * A link carrying ?api= for another site must not receive a token without the user's say-so: with no token stored
 * for that origin nothing is sent, and the settings dialog asks the user to confirm the address.
 */
const confirmForeignApi = urlApi !== null && initialOrigin !== location.origin && !state.token;

const PERIODS = ["1h", "6h", "12h", "1d", "1w", "1m", "3m", "all"];
const MODES = ["DYNAMIC", "STOCK", "STATIC_STOCK", "RECIPE", "LINK", "NONE", "DISABLED"];
const MODE_ICON = {
  DYNAMIC: "zap", STOCK: "boxes", STATIC_STOCK: "package", RECIPE: "package",
  LINK: "move-right", NONE: "lock", DISABLED: "power",
};
const TREND_ICON = {
  RISING: "trending-up", FALLING: "trending-down", STABLE: "move-right",
  VOLATILE: "activity", SPREAD_CHANGING: "arrow-up-down", UNKNOWN: "info",
};
const REFRESH_MS = 30000;
const RETRY_MIN_MS = 2000;
const RETRY_MAX_MS = 60000;
const RETRY_AFTER_MAX_MS = 3600e3;

/* ------------------------------------------------------------------ DOM helpers */

function h(tag, props, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v === null || v === undefined || v === false) continue;
    if (k === "class") el.className = v;
    else if (k.startsWith("on") && typeof v === "function") el.addEventListener(k.slice(2).toLowerCase(), v);
    else if (k === "value") el.value = v;
    else el.setAttribute(k, v === true ? "" : String(v));
  }
  for (const c of children.flat(Infinity)) {
    if (c === null || c === undefined || c === false) continue;
    el.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  return el;
}

const $ = (sel, root = document) => root.querySelector(sel);

function iconText(name, text, cls) {
  return h("span", { class: "icon-text " + (cls || "") }, icon(name), h("span", null, text));
}

/**
 * Segmented control (radio group with a roving tabindex: Tab reaches the checked option, arrow keys move and
 * select). options [{value, label, icon?, title?}]; key gives every option a stable data-key for focus restore.
 */
function segmented(label, options, current, onChange, key) {
  const group = h("div", { class: "segmented", role: "radiogroup", "aria-label": label });
  let selected = options.findIndex((o) => o.value === current);
  const buttons = [];
  const sync = () => buttons.forEach((b, i) => {
    b.setAttribute("aria-checked", String(i === selected));
    b.tabIndex = i === (selected < 0 ? 0 : selected) ? 0 : -1;
  });
  const select = (i, moveFocus) => {
    if (moveFocus) buttons[i].focus();
    if (i === selected) return;
    selected = i;
    sync();
    onChange(options[i].value);
  };
  options.forEach((o, i) => {
    const btn = h("button", {
      type: "button", class: "seg", role: "radio", title: o.title || null,
      "data-key": key ? key + ":" + o.value : null,
      onclick: () => select(i, false),
      onkeydown: (e) => {
        const n = options.length;
        let j;
        if (e.key === "ArrowRight" || e.key === "ArrowDown") j = (i + 1) % n;
        else if (e.key === "ArrowLeft" || e.key === "ArrowUp") j = (i - 1 + n) % n;
        else if (e.key === "Home") j = 0;
        else if (e.key === "End") j = n - 1;
        else return;
        e.preventDefault();
        select(j, true);
      },
    }, o.icon ? icon(o.icon) : null, o.label ? h("span", null, o.label) : null);
    if (o.icon && !o.label) btn.setAttribute("aria-label", o.title || String(o.value));
    buttons.push(btn);
    group.appendChild(btn);
  });
  sync();
  return group;
}

/* ------------------------------------------------------------------ focus across re-renders */

/** Remembers what has keyboard focus inside the page: an element with a data-key, or a chart. */
function captureFocus() {
  const a = document.activeElement;
  if (!a || !main || !main.contains(a)) return null;
  const keyed = a.closest?.("[data-key]");
  if (keyed) return { key: keyed.getAttribute("data-key") };
  for (const [k, c] of charts) {
    if (c.container.contains(a)) return { chart: k, index: c.index };
  }
  return null;
}

/** Gives focus back to the element with the same key (or the same chart) once a re-render dropped it. */
function restoreFocus(f) {
  if (!f || !main) return;
  const a = document.activeElement;
  if (a && a !== document.body && main.contains(a)) return; // focus survived (or the user moved it)
  if (f.key) {
    const el = main.querySelector(`[data-key="${CSS.escape(f.key)}"]`);
    el?.focus({ preventScroll: true });
  } else if (f.chart) {
    charts.get(f.chart)?.focus(f.index);
  }
}

let focusDepth = 0;
function preservingFocus(fn) {
  if (focusDepth) return fn();
  const f = captureFocus();
  focusDepth++;
  try {
    return fn();
  } finally {
    focusDepth--;
    restoreFocus(f);
  }
}

/* ------------------------------------------------------------------ formatting */

const nfCache = new Map();
function nf(opts) {
  const key = getLang() + JSON.stringify(opts);
  if (!nfCache.has(key)) nfCache.set(key, new Intl.NumberFormat(getLang(), opts));
  return nfCache.get(key);
}

function num(v, digits = 2) {
  if (v === null || v === undefined || !isFinite(v)) return "—";
  const abs = Math.abs(v);
  const max = abs !== 0 && abs < 1 ? 4 : digits;
  return nf({ maximumFractionDigits: max }).format(v);
}

function money(v, cur) {
  if (v === null || v === undefined || !isFinite(v)) return "—";
  return (cur?.prefix || "") + num(v) + (cur?.suffix || "");
}

function compact(v) {
  if (v === null || v === undefined || !isFinite(v)) return "—";
  return Math.abs(v) >= 10000 ? nf({ notation: "compact", maximumFractionDigits: 1 }).format(v) : nf({ maximumFractionDigits: 0 }).format(v);
}

function pct(v, signed = true) {
  if (v === null || v === undefined || !isFinite(v)) return "—";
  const s = nf({ maximumFractionDigits: 1, signDisplay: signed ? "exceptZero" : "auto" }).format(v);
  return s + "%";
}

function timeShort(d) {
  if (!Number.isFinite(+d)) return "—";
  return new Intl.DateTimeFormat(getLang(), { hour: "2-digit", minute: "2-digit", second: "2-digit" }).format(d);
}

function dateTime(ms) {
  if (!Number.isFinite(ms)) return "—";
  return new Intl.DateTimeFormat(getLang(), { dateStyle: "medium", timeStyle: "short" }).format(new Date(ms));
}

function dateOnly(ms) {
  if (!Number.isFinite(ms)) return "—";
  return new Intl.DateTimeFormat(getLang(), { dateStyle: "medium" }).format(new Date(ms));
}

/**
 * Parses a server timestamp to epoch millis, NaN when invalid. Accepts epoch numbers and ISO-8601 with or without
 * an offset (no offset = local time, as Date.parse does), a space instead of "T", more than 3 fraction digits and a
 * trailing "[Zone/Id]" (Java ZonedDateTime).
 */
function parseTime(v) {
  if (typeof v === "number") return Number.isFinite(v) ? v : NaN;
  if (typeof v !== "string" || !v.trim()) return NaN;
  let ms = Date.parse(v);
  if (Number.isFinite(ms)) return ms;
  const s = v.trim()
    .replace(/\[[^\]]*\]$/, "")
    .replace(/^(\d{4}-\d{2}-\d{2}) (\d)/, "$1T$2")
    .replace(/(\.\d{3})\d+/, "$1");
  ms = Date.parse(s);
  return Number.isFinite(ms) ? ms : NaN;
}

/** [open, high, low, close] as finite numbers (0 when missing). */
function ohlc(a) {
  if (!Array.isArray(a)) return [0, 0, 0, 0];
  return [0, 1, 2, 3].map((i) => {
    const n = Number(a[i]);
    return Number.isFinite(n) ? n : 0;
  });
}

let collator = null;
let collatorLang = "";
/** Locale-aware text comparison ("Item 2" before "Item 10", case and accents ignored). */
function compareText(a, b) {
  if (collatorLang !== getLang()) {
    collator = new Intl.Collator(getLang(), { numeric: true, sensitivity: "base" });
    collatorLang = getLang();
  }
  return collator.compare(a, b);
}

/* ------------------------------------------------------------------ API */

class ApiError extends Error {
  constructor(status, code, message, retryAfterMs = 0) {
    super(message);
    this.status = status;
    this.code = code;
    this.retryAfterMs = retryAfterMs;
  }
}

/** Retry-After header: delay in seconds (or an HTTP date) -> millis, 0 when absent or unusable. */
function retryAfterMs(res) {
  const v = res.headers.get("Retry-After");
  if (!v) return 0;
  const secs = Number(v.trim());
  if (Number.isFinite(secs)) return secs > 0 ? secs * 1000 : 0;
  const at = Date.parse(v);
  return Number.isFinite(at) ? Math.max(0, at - Date.now()) : 0;
}

async function api(path, { method = "GET", body, admin = false } = {}) {
  const headers = { Accept: "application/json" };
  const token = admin ? state.adminToken : state.token;
  if (token) headers.Authorization = "Bearer " + token;
  if (body !== undefined) headers["Content-Type"] = "application/json";
  let res;
  try {
    res = await fetch(state.apiBase + "/api/v1" + path, {
      method, headers, body: body === undefined ? undefined : JSON.stringify(body), cache: "no-cache",
    });
  } catch {
    throw new ApiError(0, "network", t("error.network"));
  }
  let data = null;
  try {
    data = await res.json();
  } catch {
    /* empty body */
  }
  if (!res.ok) {
    throw new ApiError(res.status, data?.error?.code || "http_" + res.status, data?.error?.message || "HTTP " + res.status, retryAfterMs(res));
  }
  return data;
}

/* ------------------------------------------------------------------ retry with backoff */

let retryTimer = null;
let backoffMs = 0;

/** Network errors, 429 and 503 are worth retrying; everything else needs the user. */
function isRetryable(e) {
  return e instanceof ApiError && (e.status === 0 || e.status === 429 || e.status === 503);
}

/** Next delay: exponential 2 s -> 60 s, or the server's Retry-After when it sent one. */
function nextRetryDelay(e) {
  backoffMs = backoffMs ? Math.min(RETRY_MAX_MS, backoffMs * 2) : RETRY_MIN_MS;
  const ra = e?.retryAfterMs || 0;
  return ra > 0 ? Math.min(RETRY_AFTER_MAX_MS, Math.max(1000, ra)) : backoffMs;
}

function resetBackoff() {
  backoffMs = 0;
}

function cancelRetry() {
  clearTimeout(retryTimer);
  retryTimer = null;
}

/** One retry timer at most: scheduling replaces any pending retry. Returns the delay. */
function scheduleRetry(e) {
  const delay = nextRetryDelay(e);
  cancelRetry();
  retryTimer = setTimeout(() => {
    retryTimer = null;
    loadAll();
  }, delay);
  return delay;
}

const enc = encodeURIComponent;

function friendlyError(e) {
  if (!(e instanceof ApiError)) return t("error.network");
  if (e.status === 0) return t("error.network");
  if (e.status === 404) return t("error.notFound");
  if (e.status === 429) return t("error.rate");
  return e.message;
}

/* ------------------------------------------------------------------ app shell */

const root = document.getElementById("root");
let main;
let metaEl;
let refreshBtn;
let themeBtn;
let timer = null;

function applyTheme() {
  const html = document.documentElement;
  if (state.theme === "system") html.removeAttribute("data-theme");
  else html.setAttribute("data-theme", state.theme);
  if (themeBtn) {
    const name = state.theme === "light" ? "sun" : state.theme === "dark" ? "moon" : "monitor";
    themeBtn.replaceChildren(icon(name, 18));
    themeBtn.title = t("action.theme." + state.theme);
    themeBtn.setAttribute("aria-label", themeBtn.title);
  }
}

function renderShell() {
  metaEl = h("div", { class: "topbar-meta", "aria-live": "polite" });
  refreshBtn = h("button", { type: "button", class: "toggle-btn", onclick: toggleAutoRefresh });
  themeBtn = h("button", {
    type: "button", class: "icon-btn",
    onclick: () => {
      state.theme = state.theme === "system" ? "light" : state.theme === "light" ? "dark" : "system";
      store.set("theme", state.theme);
      applyTheme();
    },
  });
  const langSel = h("select", {
    class: "lang-select", "aria-label": t("action.language"),
    onchange: (e) => {
      store.set("lang", e.target.value);
      setLang(e.target.value);
      nfCache.clear();
      renderShell();
      loadAll();
    },
  }, LANGS.map((l) => h("option", { value: l.code }, l.name)));
  langSel.value = getLang();

  const header = h("header", { class: "topbar" },
    h("a", { class: "brand", href: "#/" },
      h("span", { class: "brand-mark" }, icon("chart-candlestick", 18)),
      h("span", { class: "brand-name" }, "DynaShop"),
      h("span", { class: "brand-sub" }, t("brand.sub"))),
    metaEl,
    h("div", { class: "topbar-actions" },
      h("button", { type: "button", class: "icon-btn", title: t("action.refresh"), "aria-label": t("action.refresh"), onclick: () => refresh() }, icon("refresh-cw", 18)),
      refreshBtn,
      langSel,
      themeBtn,
      h("button", { type: "button", class: "icon-btn", title: t("action.settings"), "aria-label": t("action.settings"), onclick: () => openSettings() }, icon("settings", 18))));
  main = h("main", { class: "page", id: "main" });
  state.view = null;
  destroyCharts();
  root.replaceChildren(header, main);
  applyTheme();
  updateAutoRefreshButton();
  renderMeta();
}

function renderMeta() {
  if (!metaEl) return;
  metaEl.replaceChildren();
  if (state.status) {
    metaEl.append(h("span", { class: "pill" }, icon("users", 14), t("meta.players", { n: state.status.onlinePlayers })));
  }
  if (state.updatedAt) {
    metaEl.append(h("span", { class: "pill pill--quiet" }, icon("clock", 14), t("meta.updated", { time: timeShort(state.updatedAt) })));
  }
}

function updateAutoRefreshButton() {
  if (!refreshBtn) return;
  refreshBtn.replaceChildren(icon("clock", 16), h("span", null, "30s"));
  refreshBtn.classList.toggle("is-on", state.autoRefresh);
  refreshBtn.setAttribute("aria-pressed", String(state.autoRefresh));
  refreshBtn.title = state.autoRefresh ? t("action.autoOn") : t("action.autoOff");
  refreshBtn.setAttribute("aria-label", refreshBtn.title);
}

function toggleAutoRefresh() {
  state.autoRefresh = !state.autoRefresh;
  store.set("autoRefresh", state.autoRefresh ? "1" : "0");
  updateAutoRefreshButton();
  scheduleRefresh();
}

/** Delay before the next auto-refresh: REFRESH_MS, longer while the server asks us to back off. */
let nextRefreshMs = REFRESH_MS;

function scheduleRefresh() {
  clearTimeout(timer);
  timer = null;
  if (!state.autoRefresh) return;
  const delay = nextRefreshMs;
  nextRefreshMs = REFRESH_MS;
  timer = setTimeout(async () => {
    timer = null;
    if (!document.hidden) await refresh(true);
    if (!timer && !retryTimer) scheduleRefresh();
  }, delay);
}

function stopAutoRefresh() {
  clearTimeout(timer);
  timer = null;
}

document.addEventListener("visibilitychange", () => {
  if (!document.hidden && state.autoRefresh && state.updatedAt && Date.now() - state.updatedAt > REFRESH_MS) refresh(true);
});

/* ------------------------------------------------------------------ settings dialog */

function openSettings(reason) {
  $("#settings-dialog")?.remove();
  // Token fields show the tokens stored for the API origin in the URL field; once typed into, they are kept as typed.
  let tokenTyped = false;
  let adminTyped = false;
  const tokenIn = h("input", { type: "password", id: "set-token", autocomplete: "off", spellcheck: "false", value: state.token, oninput: () => { tokenTyped = true; } });
  const adminIn = h("input", { type: "password", id: "set-admin", autocomplete: "off", spellcheck: "false", value: state.adminToken, oninput: () => { adminTyped = true; } });
  const urlIn = h("input", { type: "url", id: "set-url", placeholder: location.origin, spellcheck: "false", value: state.apiBase, oninput: () => syncOrigin() });
  const notice = reason === "need" || reason === "bad"
    ? h("p", { class: "callout callout--warn" }, icon("lock"), h("span", null, t(reason === "bad" ? "settings.badToken" : "settings.needToken"))) : null;
  const originText = h("span");
  const originNotice = h("p", { class: "callout callout--warn", hidden: true }, icon("triangle-alert"), originText);

  function syncOrigin() {
    const base = normalizeApiBase(urlIn.value);
    urlIn.setCustomValidity(base === null ? t("settings.badUrl") : "");
    if (base === null) return;
    const origin = apiOrigin(base);
    originNotice.hidden = origin === location.origin;
    originText.textContent = t("settings.foreignApi", { origin });
    if (!tokenTyped) tokenIn.value = storedToken(origin);
    if (!adminTyped) adminIn.value = storedAdminToken(origin);
  }
  syncOrigin();

  const dialog = h("dialog", { id: "settings-dialog", class: "dialog", "aria-labelledby": "settings-title" },
    h("form", {
      method: "dialog", class: "dialog-body",
      onsubmit: (e) => {
        e.preventDefault();
        const base = normalizeApiBase(urlIn.value);
        if (base === null) {
          urlIn.setCustomValidity(t("settings.badUrl"));
          urlIn.reportValidity();
          return;
        }
        const origin = apiOrigin(base);
        state.apiBase = base;
        state.token = tokenIn.value.trim();
        state.adminToken = adminIn.value.trim();
        store.set("token:" + origin, state.token);
        store.set("apiBase", state.apiBase);
        sessionSet("adminToken:" + origin, state.adminToken);
        dialog.close();
        dialog.remove();
        loadAll();
      },
    },
      h("div", { class: "dialog-head" },
        h("h2", { id: "settings-title" }, iconText("key-round", t("settings.title"))),
        h("button", { type: "button", class: "icon-btn", "aria-label": t("action.cancel"), onclick: () => { dialog.close(); dialog.remove(); } }, icon("x", 18))),
      h("p", { class: "muted" }, t("settings.intro")),
      notice,
      originNotice,
      h("label", { class: "field", for: "set-token" }, h("span", { class: "field-label" }, t("settings.token")), tokenIn),
      h("label", { class: "field", for: "set-admin" }, h("span", { class: "field-label" }, t("settings.adminToken")), adminIn,
        h("span", { class: "field-hint" }, t("settings.adminHint"))),
      h("label", { class: "field", for: "set-url" }, h("span", { class: "field-label" }, t("settings.apiUrl")), urlIn,
        h("span", { class: "field-hint" }, t("settings.apiUrlHint"))),
      h("div", { class: "dialog-actions" },
        h("button", { type: "button", class: "btn", onclick: () => { dialog.close(); dialog.remove(); } }, t("action.cancel")),
        h("button", { type: "submit", class: "btn btn--primary" }, icon("check"), t("action.save")))));
  document.body.appendChild(dialog);
  dialog.showModal();
  tokenIn.focus();
}

/* ------------------------------------------------------------------ data loading */

/*
 * Every loadAll/refresh takes a number from dataSeq; a response is applied only while its number is still the
 * latest (and, for refresh, while the same view is shown), so a slow old response never overwrites a newer one.
 */
let dataSeq = 0;

async function loadAll() {
  const seq = ++dataSeq;
  const current = () => seq === dataSeq;
  cancelRetry();
  try {
    let health = null;
    try {
      health = await api("/health");
    } catch {
      /* older servers: continue */
    }
    if (!current()) return;
    if (health?.authRequired && !state.token) {
      stopAutoRefresh();
      showError(t("settings.needToken"), "token");
      openSettings("need");
      return;
    }
    const [status, shops, items] = await Promise.all([
      api("/status"), api("/shops"), api("/items?lang=" + enc(getLang())),
    ]);
    if (!current()) return;
    state.status = status;
    state.shops = Array.isArray(shops) ? shops : [];
    state.shopById = new Map(state.shops.map((s) => [s.id, s]));
    state.items = Array.isArray(items?.items) ? items.items : [];
    state.updatedAt = Date.now();
    resetBackoff();
    renderMeta();
    route(true);
    scheduleRefresh();
  } catch (e) {
    if (!current()) return;
    stopAutoRefresh();
    if (!(e instanceof ApiError)) console.error(e);
    if (e instanceof ApiError && e.status === 401) {
      showError(t("settings.badToken"), "token");
      openSettings(state.token ? "bad" : "need");
    } else {
      const retryMs = isRetryable(e) ? scheduleRetry(e) : 0;
      showError(friendlyError(e), null, retryMs);
    }
  } finally {
    if (current()) main.classList.remove("is-refreshing");
  }
}

async function refresh(silent) {
  if (!state.status) return loadAll();
  const seq = ++dataSeq;
  const view = state.view;
  const page = main;
  const current = () => seq === dataSeq && state.view === view;
  page.classList.add("is-refreshing");
  try {
    const [status, items] = await Promise.all([api("/status"), api("/items?lang=" + enc(getLang()))]);
    if (!current()) return;
    state.status = status;
    state.items = Array.isArray(items?.items) ? items.items : [];
    state.updatedAt = Date.now();
    resetBackoff();
    cancelRetry();
    if (!timer) scheduleRefresh();
    renderMeta();
    if (!view) route(true); // an error page was shown: data is back, show the page again
    else if (view.type === "market") updateMarket();
    else if (view.type === "item") await loadItem(true);
  } catch (e) {
    if (!current()) return;
    if (!(e instanceof ApiError)) console.error(e);
    if (isRetryable(e)) nextRefreshMs = Math.max(REFRESH_MS, nextRetryDelay(e));
    if (silent) return;
    if (e instanceof ApiError && e.status === 401) {
      showError(t("settings.badToken"), "token");
      openSettings(state.token ? "bad" : "need");
    } else {
      showError(friendlyError(e));
    }
  } finally {
    if (seq === dataSeq) page.classList.remove("is-refreshing");
  }
}

function showError(message, kind, retryMs) {
  state.view = null;
  destroyCharts();
  main.replaceChildren(h("section", { class: "card error-state" },
    icon(kind === "token" ? "lock" : "circle-alert", 28),
    h("h2", null, t("error.title")),
    h("p", { class: "muted" }, message),
    retryMs ? h("p", { class: "muted small" }, t("error.retryIn", { s: Math.max(1, Math.round(retryMs / 1000)) })) : null,
    h("div", { class: "row" },
      kind === "token" ? h("button", { type: "button", class: "btn btn--primary", onclick: () => openSettings("need") }, icon("key-round"), t("action.settings")) : null,
      h("button", { type: "button", class: "btn", onclick: () => loadAll() }, icon("refresh-cw"), t("action.retry")))));
}

/* ------------------------------------------------------------------ routing */

/** A shop or item id taken from the URL: not empty and not a path segment like "." or "..". */
function validId(s) {
  return typeof s === "string" && s.trim() !== "" && s !== "." && s !== "..";
}

/** Hash parts, decoded; null when the hash is not valid percent-encoding. */
function hashParts() {
  const raw = location.hash.replace(/^#\/?/, "").split("/").filter(Boolean);
  try {
    return raw.map(decodeURIComponent);
  } catch {
    return null;
  }
}

function route(fromLoad) {
  const parts = hashParts() || [];
  if (parts[0] === "item" && parts.length >= 3 && validId(parts[1]) && validId(parts[2])) {
    const same = state.view?.type === "item" && state.view.shop === parts[1] && state.view.item === parts[2];
    if (same && fromLoad) return loadItem(true);
    renderItemPage(parts[1], parts[2]);
  } else {
    if (state.view?.type === "market" && fromLoad) return updateMarket();
    renderMarket();
  }
}

window.addEventListener("hashchange", () => {
  if (state.status) route(false);
});

/* ------------------------------------------------------------------ market view */

function modeChip(mode) {
  return h("span", { class: "chip chip--" + mode.toLowerCase() }, icon(MODE_ICON[mode] || "info", 14), t("mode." + mode));
}

function stockCell(item) {
  if (item.stock.unlimited) return h("span", { class: "muted icon-only", title: t("tile.unlimited") }, icon("infinity"), h("span", { class: "sr-only" }, t("tile.unlimited")));
  return h("span", null, compact(item.stock.current), h("span", { class: "muted" }, " / " + compact(item.stock.max)));
}

function tile(label, value, sub, iconName) {
  return h("div", { class: "tile" },
    h("div", { class: "tile-label" }, iconName ? icon(iconName, 14) : null, label),
    h("div", { class: "tile-value" }, value),
    sub ? h("div", { class: "tile-sub" }, sub) : null);
}

function filteredItems() {
  const { q, shop, mode, pricing } = state.filters;
  const needle = q.trim().toLowerCase();
  let list = state.items.filter((it) => {
    if (shop && it.shop !== shop) return false;
    if (mode && it.mode !== mode) return false;
    if (pricing === "on" && !it.dynamicPricing.managed) return false;
    if (pricing === "off" && it.dynamicPricing.managed) return false;
    if (needle && !(it.name || "").toLowerCase().includes(needle) && !it.item.toLowerCase().includes(needle)
      && !(it.material || "").toLowerCase().includes(needle)) return false;
    return true;
  });
  const { key, dir } = state.sort;
  const price = (side) => (side?.available && Number.isFinite(side.price) ? side.price : -Infinity);
  const val = (it) => {
    switch (key) {
      case "shop": return shopName(it.shop);
      case "mode": return t("mode." + it.mode);
      case "buy": return price(it.buy);
      case "sell": return price(it.sell);
      case "stock": return it.stock.unlimited ? Infinity : Number.isFinite(it.stock.current) ? it.stock.current : -Infinity;
      default: return it.name || it.item;
    }
  };
  const cmp = (va, vb) => {
    if (typeof va === "string" || typeof vb === "string") return compareText(String(va), String(vb));
    return va < vb ? -1 : va > vb ? 1 : 0;
  };
  list = list.slice().sort((a, b) => cmp(val(a), val(b)) * dir
    || compareText(a.name || a.item, b.name || b.item)
    || compareText(a.shop + ":" + a.item, b.shop + ":" + b.item));
  return list;
}

function shopName(id) {
  return state.shopById.get(id)?.name || id;
}

function itemHref(it) {
  return "#/item/" + enc(it.shop) + "/" + enc(it.item);
}

function renderMarket() {
  destroyCharts();
  state.view = { type: "market" };
  state.limit = 100;
  document.title = "DynaShop · " + t("market.title");

  const search = h("label", { class: "search" },
    icon("search"),
    h("input", {
      type: "search", placeholder: t("filter.search"), "aria-label": t("filter.search"), value: state.filters.q,
      oninput: (e) => {
        state.filters.q = e.target.value;
        state.limit = 100;
        updateMarketTable();
      },
    }));
  const select = (key, label, options) => h("label", { class: "select" },
    h("span", { class: "sr-only" }, label),
    h("select", {
      "aria-label": label,
      onchange: (e) => {
        state.filters[key] = e.target.value;
        state.limit = 100;
        updateMarketTable();
      },
    }, options.map(([v, l]) => {
      const o = h("option", { value: v }, l);
      if (v === state.filters[key]) o.selected = true;
      return o;
    })),
    icon("chevron-down"));

  main.replaceChildren(
    h("div", { class: "page-head" },
      h("div", null,
        h("h1", null, t("market.title")),
        h("p", { class: "muted", id: "market-subtitle" }))),
    h("section", { class: "tiles", id: "market-tiles", "aria-label": t("market.title") }),
    h("div", { class: "filters" },
      search,
      select("shop", t("filter.label.shop"), [["", t("filter.allShops")], ...state.shops.map((s) => [s.id, s.name])]),
      select("mode", t("filter.label.mode"), [["", t("filter.allModes")], ...MODES.map((m) => [m, t("mode." + m)])]),
      select("pricing", t("filter.label.pricing"), [["", t("filter.allPricing")], ["on", t("filter.dynamicOn")], ["off", t("filter.dynamicOff")]])),
    h("section", { class: "card card--flush" },
      h("div", { class: "table-scroll" }, h("table", { class: "data-table market-table", id: "market-table" })),
      h("div", { class: "table-foot", id: "market-foot" })));
  updateMarket();
}

function updateMarket() {
  preservingFocus(drawMarket);
}

function drawMarket() {
  const c = state.status.counts;
  $("#market-subtitle").textContent = t("market.subtitle", { items: nf({}).format(c.items), shops: nf({}).format(c.shops) });
  const fixed = Math.max(0, c.items - c.dynamicItems - c.disabledItems);
  const tiles = [
    tile(t("tile.items"), compact(c.items), null, "package"),
    tile(t("tile.dynamic"), compact(c.dynamicItems), null, "zap"),
    tile(t("tile.fixed"), compact(fixed), null, "lock"),
    tile(t("tile.disabled"), compact(c.disabledItems), null, "power"),
  ];
  if (state.status.inflationEnabled) tiles.push(tile(t("tile.inflation"), "×" + num(state.status.inflationFactor, 3), null, "trending-up"));
  $("#market-tiles").replaceChildren(...tiles);
  updateMarketTable();
}

function updateMarketTable() {
  preservingFocus(drawMarketTable);
}

function drawMarketTable() {
  const table = $("#market-table");
  if (!table) return;
  const list = filteredItems();
  const cols = [
    ["name", t("col.item"), false],
    ["shop", t("col.shop"), false],
    ["mode", t("col.mode"), false],
    ["buy", t("col.buy"), true],
    ["sell", t("col.sell"), true],
    ["stock", t("col.stock"), true],
  ];
  const head = h("tr", null, cols.map(([key, label, isNum]) => {
    const active = state.sort.key === key;
    const th = h("th", { scope: "col", class: isNum ? "num" : null, "aria-sort": active ? (state.sort.dir > 0 ? "ascending" : "descending") : "none" },
      h("button", {
        type: "button", class: "sort" + (active ? " is-active" : ""), "data-key": "sort:" + key,
        onclick: () => {
          state.sort = { key, dir: active ? -state.sort.dir : isNum ? -1 : 1 };
          updateMarketTable();
        },
      }, label, icon(active ? (state.sort.dir > 0 ? "arrow-up" : "arrow-down") : "arrow-up-down", 14)));
    return th;
  }));
  const rows = list.slice(0, state.limit).map((it) => {
    const tr = h("tr", { class: "row-link", onclick: (e) => { if (!e.target.closest("a")) location.hash = itemHref(it); } },
      h("td", null,
        h("a", { href: itemHref(it), class: "item-link", "data-key": "item:" + it.shop + "/" + it.item }, it.name || it.item),
        h("div", { class: "muted small" }, it.material || it.item)),
      h("td", null, shopName(it.shop)),
      h("td", null, modeChip(it.mode)),
      h("td", { class: "num" }, it.buy.available ? money(it.buy.price, it.currency) : h("span", { class: "muted" }, "—")),
      h("td", { class: "num" }, it.sell.available ? money(it.sell.price, it.currency) : h("span", { class: "muted" }, "—")),
      h("td", { class: "num" }, stockCell(it)));
    return tr;
  });
  table.replaceChildren(h("thead", null, head), h("tbody", null, rows.length ? rows : h("tr", null, h("td", { colspan: cols.length, class: "empty" }, t("market.empty")))));

  const foot = $("#market-foot");
  foot.replaceChildren(h("span", { class: "muted" }, t("market.count", { shown: nf({}).format(Math.min(state.limit, list.length)), total: nf({}).format(list.length) })));
  if (list.length > state.limit) {
    const more = Math.min(100, list.length - state.limit);
    foot.append(h("button", { type: "button", class: "btn", "data-key": "show-more", onclick: () => { state.limit += 100; updateMarketTable(); } }, t("action.showMore", { n: more })));
  }
}

/* ------------------------------------------------------------------ item view */

const charts = new Map();

/** Keeps one live chart per slot; replacing a slot destroys the previous chart (and its ResizeObserver). */
function mount(key, chart) {
  charts.get(key)?.destroy();
  charts.set(key, chart);
}

function destroyCharts() {
  for (const c of charts.values()) c.destroy();
  charts.clear();
}

function renderItemPage(shopId, itemId) {
  destroyCharts();
  state.view = { type: "item", shop: shopId, item: itemId, data: null, adminBusy: false, adminMsg: "" };
  main.replaceChildren(
    h("a", { class: "back", href: "#/" }, icon("arrow-left"), t("action.back")),
    h("div", { id: "item-head", class: "page-head" }, h("h1", null, h("span", { class: "muted" }, t("loading")))),
    h("div", { id: "item-body" }));
  loadItem(false);
}

/* Each loadItem takes a number from itemSeq: only the latest request for the still-shown view may render. */
let itemSeq = 0;

async function loadItem(isRefresh) {
  const v = state.view;
  if (!v || v.type !== "item") return;
  const seq = ++itemSeq;
  const current = () => seq === itemSeq && state.view === v;
  const base = "/items/" + enc(v.shop) + "/" + enc(v.item);
  $("#item-body")?.classList.add("is-refreshing");
  try {
    const item = await api(base + "?lang=" + enc(getLang()));
    let history = { points: [] };
    let trend = null;
    if (item.dynamicPricing.managed) {
      [history, trend] = await Promise.all([
        api(base + "/history?period=" + enc(state.period) + "&maxPoints=240"),
        api(base + "/trend?days=" + state.trendDays).catch(() => null),
      ]);
    }
    if (!current()) return; // a newer request started, or the user navigated away
    v.data = { item, history: history || { points: [] }, trend };
    if (!isRefresh || !$("#price-card")) renderItemBody();
    else updateItemBody();
  } catch (e) {
    if (!current()) return;
    if (!(e instanceof ApiError)) console.error(e);
    if (e instanceof ApiError && e.status === 401) {
      openSettings(state.token ? "bad" : "need");
    }
    if (!v.data) $("#item-head")?.replaceChildren(h("h1", null, v.item));
    $("#item-body")?.replaceChildren(h("section", { class: "card error-state" }, icon("circle-alert", 28), h("p", null, friendlyError(e))));
  } finally {
    if (current()) $("#item-body")?.classList.remove("is-refreshing");
  }
}

function renderItemHead() {
  const v = state.view;
  const { item } = v.data;
  document.title = "DynaShop · " + (item.name || item.item);
  const dp = item.dynamicPricing;
  const pricingChip = h("span", { class: "chip chip--" + (dp.managed ? "on" : "off"), title: t("source." + dp.source) },
    icon(dp.managed ? "zap" : "lock", 14), dp.managed ? t("pricing.on") : t("pricing.off"));

  const actions = h("div", { class: "row" });
  if (state.adminToken) {
    actions.append(h("button", {
      type: "button", class: "btn admin-btn", "data-key": "admin:toggle",
      onclick: () => setPricing(dp.enabled ? false : true),
    }, icon("power"), dp.enabled ? t("action.disablePricing") : t("action.enablePricing")));
    if (dp.source === "override") {
      actions.append(h("button", { type: "button", class: "btn btn--ghost admin-btn", "data-key": "admin:reset", onclick: () => setPricing(null) },
        icon("refresh-cw"), t("action.resetPricing")));
    }
  }
  // One message element for admin actions: its text is replaced, messages never pile up.
  const msg = h("p", { class: "callout callout--warn admin-msg", id: "admin-msg", role: "alert", hidden: !v.adminMsg },
    icon("triangle-alert"), h("span", { class: "admin-msg-text" }, v.adminMsg || ""));

  $("#item-head").replaceChildren(
    h("div", null,
      h("h1", null, item.name || item.item),
      h("div", { class: "row meta-row" },
        h("span", { class: "muted" }, iconText("store", shopName(item.shop))),
        h("span", { class: "muted small mono" }, item.shop + ":" + item.item),
        modeChip(item.mode),
        pricingChip)),
    actions,
    msg);
  syncAdminControls();
}

/** Reflects the in-flight state and the last admin message of the current item view in the page head. */
function syncAdminControls() {
  const v = state.view;
  if (!v || v.type !== "item") return;
  for (const b of document.querySelectorAll("#item-head .admin-btn")) {
    b.disabled = v.adminBusy;
    if (v.adminBusy) b.setAttribute("aria-busy", "true");
    else b.removeAttribute("aria-busy");
  }
  const msg = $("#admin-msg");
  if (msg) {
    msg.querySelector(".admin-msg-text").textContent = v.adminMsg || "";
    msg.hidden = !v.adminMsg;
  }
}

async function setPricing(enabled) {
  const v = state.view;
  if (!v || v.type !== "item" || v.adminBusy) return;
  const path = "/pricing/" + enc(v.shop) + "/" + enc(v.item);
  // Disabled (and re-rendered) buttons drop focus: hand it back to the same button once the request is done.
  const focusKey = document.activeElement?.closest?.("#item-head [data-key]")?.getAttribute("data-key");
  v.adminBusy = true;
  v.adminMsg = "";
  syncAdminControls();
  try {
    if (enabled === null) await api(path, { method: "DELETE", admin: true });
    else await api(path, { method: "PUT", body: { enabled }, admin: true });
    if (state.view === v) await refresh(false);
  } catch (e) {
    v.adminMsg = e instanceof ApiError && e.code === "admin_disabled" ? t("error.adminDisabled")
      : e instanceof ApiError && (e.status === 401 || e.status === 403) ? t("error.admin") : friendlyError(e);
  } finally {
    v.adminBusy = false;
    if (state.view === v) {
      syncAdminControls();
      const a = document.activeElement;
      if (focusKey && (!a || a === document.body || a.disabled)) {
        $(`#item-head [data-key="${CSS.escape(focusKey)}"]`)?.focus({ preventScroll: true });
      }
    }
  }
}

function renderItemBody() {
  preservingFocus(drawItemBody);
}

function drawItemBody() {
  destroyCharts();
  renderItemHead();
  const { item } = state.view.data;
  const body = $("#item-body");
  body.replaceChildren();

  if (item.dynamicPricing.managed) {
    body.append(h("div", { class: "filters" },
      h("span", { class: "filter-label" }, t("period.label")),
      segmented(t("period.label"), PERIODS.map((p) => ({ value: p, label: t("period." + p) })), state.period, (p) => {
        state.period = p;
        store.set("period", p);
        loadItem(false);
      }, "period")));
  }
  body.append(h("section", { class: "tiles", id: "item-tiles" }));

  if (!item.dynamicPricing.managed) {
    body.append(h("section", { class: "card callout-card" },
      icon("lock", 20),
      h("div", null,
        h("h2", null, t("fixed.title")),
        h("p", { class: "muted" }, t(item.mode === "DISABLED" ? "fixed.disabled" : "fixed.none")))));
    updateItemTiles();
    return;
  }

  body.append(
    h("section", { class: "card", id: "price-card" },
      h("div", { class: "card-head" }, h("h2", null, t("card.price")), h("div", { class: "card-tools", id: "price-tools" })),
      h("div", { id: "price-body" })),
    h("section", { class: "card", id: "volume-card" },
      h("div", { class: "card-head" }, h("h2", null, t("card.volume")), h("div", { class: "card-tools", id: "volume-tools" })),
      h("div", { id: "volume-body" })),
    h("section", { class: "card", id: "analysis-card" },
      h("div", { class: "card-head" },
        h("h2", null, t("card.analysis")),
        h("div", { class: "card-tools" },
          segmented(t("card.analysis"), [7, 14, 30].map((d) => ({ value: d, label: t("analysis.days", { n: d }) })), state.trendDays, (d) => {
            state.trendDays = d;
            loadItem(false);
          }, "days"))),
      h("div", { id: "analysis-body" })));
  updateItemBody();
}

/** Refresh of an already rendered item page: replaces head, tiles and charts, keeps an unchanged analysis. */
function updateItemBody() {
  preservingFocus(() => {
    if (!state.view.data.item.dynamicPricing.managed) return drawItemBody();
    renderItemHead();
    updateItemTiles();
    renderPriceCard();
    renderVolumeCard();
    renderAnalysis();
  });
}

function historyPoints() {
  const raw = state.view.data.history?.points;
  return (Array.isArray(raw) ? raw : []).filter(Boolean).map((p) => ({
    t: parseTime(p.t),
    buy: ohlc(p.buy),
    sell: ohlc(p.sell),
    volume: Number.isFinite(p.volume) && p.volume > 0 ? p.volume : 0,
  })).filter((p) => Number.isFinite(p.t)); // invalid timestamps are skipped, never drawn
}

function deltaText(points, side, cur) {
  const closes = points.map((p) => p[side]?.[3]).filter((v) => v > 0);
  if (closes.length < 2) return null;
  const first = closes[0];
  const last = closes[closes.length - 1];
  const d = ((last - first) / first) * 100;
  const dir = d > 0.05 ? "arrow-up" : d < -0.05 ? "arrow-down" : "move-right";
  return h("span", { class: "delta" }, icon(dir, 14), t("tile.vsStart", { delta: pct(d), period: t("period.long." + state.period) }));
}

function updateItemTiles() {
  const { item } = state.view.data;
  const cur = item.currency;
  const pts = item.dynamicPricing.managed ? historyPoints() : [];
  const range = (side) => {
    const s = item[side];
    if (!item.dynamicPricing.managed || s.min == null || s.max == null || s.min === s.max) return null;
    return t("tile.range", { min: money(s.min, cur), max: money(s.max, cur) });
  };
  const priceTile = (side, label, unavailable) => {
    const s = item[side];
    if (!s.available) return tile(label, h("span", { class: "muted" }, "—"), unavailable, side === "buy" ? "trending-up" : "trending-down");
    const sub = h("div", { class: "tile-subs" }, deltaText(pts, side, cur), range(side) ? h("span", { class: "muted" }, range(side)) : null);
    return tile(label, money(s.price, cur), sub, side === "buy" ? "trending-up" : "trending-down");
  };
  const tiles = [priceTile("buy", t("tile.buy"), t("tile.notBuyable")), priceTile("sell", t("tile.sell"), t("tile.notSellable"))];
  if (item.dynamicPricing.managed) {
    const vol = pts.reduce((a, p) => a + (p.volume || 0), 0);
    tiles.push(tile(t("tile.volume"), compact(vol), h("span", { class: "muted" }, t("period.long." + state.period)), "chart-column"));
  }
  if (item.stock.unlimited) {
    tiles.push(tile(t("tile.stock"), iconText("infinity", t("tile.unlimited")), null, "boxes"));
  } else {
    const ratio = item.stock.max > 0 ? item.stock.current / item.stock.max : 0;
    const low = ratio < 0.1;
    const meter = h("div", { class: "meter" + (low ? " meter--warn" : ""), role: "meter", "aria-valuemin": "0", "aria-valuemax": String(item.stock.max), "aria-valuenow": String(item.stock.current) },
      h("div", { class: "meter-fill" }));
    meter.firstChild.style.width = Math.max(0, Math.min(100, ratio * 100)) + "%";
    tiles.push(tile(t("tile.stock"), compact(item.stock.current), h("div", { class: "tile-subs" },
      meter,
      h("span", { class: "muted" }, t("tile.ofMax", { max: compact(item.stock.max) })),
      low ? h("span", { class: "status status--warn" }, icon("triangle-alert", 14), t("tile.lowStock")) : null), "boxes"));
  }
  $("#item-tiles").replaceChildren(...tiles);
}

function viewToggle(key, onChange) {
  return segmented(t("action.chart"), [
    { value: "chart", icon: "chart-line", title: t("action.chart") },
    { value: "table", icon: "table", title: t("action.table") },
  ], state.show[key], (v) => {
    state.show[key] = v;
    onChange();
  }, "show-" + key);
}

function renderPriceCard() {
  preservingFocus(drawPriceCard);
}

function drawPriceCard() {
  const { item } = state.view.data;
  const cur = item.currency;
  const pts = historyPoints();
  const fmt = (v) => money(v, cur);
  const tools = $("#price-tools");
  const bothSides = item.buy.available && item.sell.available;
  tools.replaceChildren(...[
    state.show.price === "chart" ? segmented(t("card.price"), [
      { value: "line", icon: "chart-line", label: t("view.line") },
      { value: "candles", icon: "chart-candlestick", label: t("view.candles") },
    ], state.priceView, (v) => { state.priceView = v; store.set("priceView", v); renderPriceCard(); }, "price-view") : null,
    state.priceView === "candles" && bothSides ? segmented(t("view.candles"), [
      { value: "buy", label: t("side.buy") }, { value: "sell", label: t("side.sell") },
    ], state.candleSide, (v) => { state.candleSide = v; renderPriceCard(); }, "candle-side") : null,
    viewToggle("price", renderPriceCard)].filter(Boolean));

  const box = $("#price-body");
  const side = !item.buy.available ? "sell" : !item.sell.available ? "buy" : state.candleSide;
  if (state.show.price === "table") {
    charts.get("price")?.destroy();
    charts.delete("price");
    const rows = pts.slice().reverse();
    box.replaceChildren(state.priceView === "candles"
      ? dataTable(rows, [
        { label: t("col.time"), value: (p) => dateTime(p.t) },
        { label: t("col.open"), value: (p) => fmt(p[side][0]), num: true },
        { label: t("col.high"), value: (p) => fmt(p[side][1]), num: true },
        { label: t("col.low"), value: (p) => fmt(p[side][2]), num: true },
        { label: t("col.close"), value: (p) => fmt(p[side][3]), num: true },
      ], t("card.price"))
      : dataTable(rows, [
        { label: t("col.time"), value: (p) => dateTime(p.t) },
        item.buy.available ? { label: t("col.buy"), value: (p) => fmt(p.buy[3]), num: true } : null,
        item.sell.available ? { label: t("col.sell"), value: (p) => fmt(p.sell[3]), num: true } : null,
      ].filter(Boolean), t("card.price")));
    if (!rows.length) box.replaceChildren(h("div", { class: "chart-empty" }, t("chart.empty")));
    return;
  }

  const holder = h("div");
  box.replaceChildren(holder);
  const common = {
    locale: getLang(), height: 300, format: fmt, emptyText: t("chart.empty"), keyHint: t("chart.keyHint"),
    label: t("chart.priceLabel", { period: t("period.long." + state.period) }),
  };
  if (state.priceView === "candles") {
    mount("price", new CandleChart(holder, {
      ...common,
      candles: pts.map((p) => ({ t: p.t, o: p[side][0], h: p[side][1], l: p[side][2], c: p[side][3] })),
      upLabel: t("chart.up"), downLabel: t("chart.down"),
      labels: { open: t("col.open"), high: t("col.high"), low: t("col.low"), close: t("col.close") },
    }));
  } else {
    const series = [];
    // A missing price (0) stays a null point: the chart shows it as a gap instead of joining across it.
    if (item.buy.available) series.push({ name: t("series.buy"), color: "var(--series-1)", points: pts.map((p) => ({ t: p.t, v: p.buy[3] > 0 ? p.buy[3] : null })) });
    if (item.sell.available) series.push({ name: t("series.sell"), color: "var(--series-2)", points: pts.map((p) => ({ t: p.t, v: p.sell[3] > 0 ? p.sell[3] : null })) });
    mount("price", new LineChart(holder, { ...common, series, area: series.length === 1 }));
  }
}

function renderVolumeCard() {
  preservingFocus(drawVolumeCard);
}

function drawVolumeCard() {
  const pts = historyPoints();
  $("#volume-tools").replaceChildren(viewToggle("volume", renderVolumeCard));
  const box = $("#volume-body");
  if (state.show.volume === "table") {
    charts.get("volume")?.destroy();
    charts.delete("volume");
    const rows = pts.filter((p) => p.volume > 0).reverse();
    box.replaceChildren(rows.length
      ? dataTable(rows, [
        { label: t("col.time"), value: (p) => dateTime(p.t) },
        { label: t("col.volume"), value: (p) => nf({ maximumFractionDigits: 0 }).format(p.volume), num: true },
      ], t("card.volume"))
      : h("div", { class: "chart-empty" }, t("chart.empty")));
    return;
  }
  const holder = h("div");
  box.replaceChildren(holder);
  mount("volume", new ColumnChart(holder, {
    locale: getLang(), height: 180, color: "var(--series-3)", name: t("col.volume"),
    points: pts.map((p) => ({ t: p.t, v: p.volume || 0 })),
    format: (v) => nf({ maximumFractionDigits: 0 }).format(v),
    emptyText: t("chart.empty"), keyHint: t("chart.keyHint"),
    label: t("chart.volumeLabel", { period: t("period.long." + state.period) }),
  }));
}

/** JSON of the data the analysis section was last built from, per #analysis-body element. */
const analysisKeys = new WeakMap();

function renderAnalysis() {
  const box = $("#analysis-body");
  const { item, trend } = state.view.data;
  const cur = item.currency;
  // Auto-refresh usually brings the same analysis: rebuilding it would reset its charts (and their focus).
  const key = JSON.stringify([getLang(), cur, item.buy.available, item.sell.available, trend]);
  if (analysisKeys.get(box) === key && box.childElementCount) return;
  analysisKeys.set(box, key);
  for (const k of ["forecast", "rsi"]) {
    charts.get(k)?.destroy();
    charts.delete(k);
  }
  if (!trend || trend.trend === "UNKNOWN") {
    box.replaceChildren(h("p", { class: "muted empty-inline" }, icon("info"), h("span", null, t("analysis.notEnough"))));
    return;
  }
  const tiles = h("div", { class: "tiles tiles--compact" },
    tile(t("analysis.trend"), iconText(TREND_ICON[trend.trend] || "info", t("trend." + trend.trend))),
    tile(t("analysis.strength"), pct(trend.strength * 100, false)),
    tile(t("analysis.volatility"), pct(trend.volatility * 100, false)),
    item.buy.available ? tile(t("analysis.buyChange"), pct(trend.buyPriceChange)) : null,
    item.sell.available ? tile(t("analysis.sellChange"), pct(trend.sellPriceChange)) : null,
    tile(t("analysis.volumeChange"), pct(trend.volumeChange)));

  const grid = h("div", { class: "analysis-grid" });

  // Forecast: dashed projection with its error band.
  const fc = (list) => (Array.isArray(list) ? list : []).filter(Boolean)
    .map((f) => ({ t: parseTime(f.date), v: f.price, lo: f.lowEstimate, hi: f.highEstimate }))
    .filter((f) => Number.isFinite(f.t));
  const buyF = item.buy.available ? fc(trend.buyForecast) : [];
  const sellF = item.sell.available ? fc(trend.sellForecast) : [];
  if (buyF.length || sellF.length) {
    const fHolder = h("div");
    grid.append(h("div", { class: "sub-card" },
      h("h3", null, t("analysis.forecast")), h("p", { class: "muted small" }, t("analysis.forecastHint")), fHolder));
    const series = [];
    if (buyF.length) series.push({ name: t("series.buyForecast"), color: "var(--series-1)", dashed: true, points: buyF, band: buyF.map((f) => ({ t: f.t, lo: f.lo, hi: f.hi })) });
    if (sellF.length) series.push({ name: t("series.sellForecast"), color: "var(--series-2)", dashed: true, points: sellF, band: sellF.map((f) => ({ t: f.t, lo: f.lo, hi: f.hi })) });
    mount("forecast", new LineChart(fHolder, {
      series, locale: getLang(), height: 200, format: (v) => money(v, cur), xFormat: dateOnly, label: t("analysis.forecast"),
      keyHint: t("chart.keyHint"),
    }));
  }

  // RSI of the buy price (last values, oldest first).
  const rsi = item.buy.available ? trend.buyAnalysis?.rsi : trend.sellAnalysis?.rsi;
  const rsiVals = (Array.isArray(rsi) ? rsi : []).filter((v) => Number.isFinite(v));
  if (rsiVals.length > 1) {
    const rHolder = h("div");
    grid.append(h("div", { class: "sub-card" },
      h("h3", null, t("analysis.rsi")), h("p", { class: "muted small" }, t("analysis.rsiHint")), rHolder));
    mount("rsi", new LineChart(rHolder, {
      series: [{ name: t("series.rsi"), color: item.buy.available ? "var(--series-1)" : "var(--series-2)", points: rsiVals.map((v, i) => ({ t: i, v })) }],
      time: false, yMin: 0, yMax: 100, height: 200, locale: getLang(),
      refLines: [{ v: 70, label: t("analysis.overbought") }, { v: 30, label: t("analysis.oversold") }],
      format: (v) => num(v, 1), xFormat: (i) => t("analysis.step", { n: i + 1 }), label: t("analysis.rsi"),
      keyHint: t("chart.keyHint"),
    }));
  }

  // Support & resistance levels.
  const levels = (label, values) => (values && values.length
    ? h("div", { class: "levels" }, h("span", { class: "muted small" }, label), h("div", { class: "level-list" }, values.slice(0, 4).map((v) => h("span", { class: "level" }, money(v, cur)))))
    : null);
  const lv = h("div", { class: "sub-card" }, h("h3", null, t("analysis.levels")),
    item.buy.available ? levels(t("side.buy") + " · " + t("analysis.support"), trend.buySupportLevels) : null,
    item.buy.available ? levels(t("side.buy") + " · " + t("analysis.resistance"), trend.buyResistanceLevels) : null,
    item.sell.available ? levels(t("side.sell") + " · " + t("analysis.support"), trend.sellSupportLevels) : null,
    item.sell.available ? levels(t("side.sell") + " · " + t("analysis.resistance"), trend.sellResistanceLevels) : null);
  grid.append(lv);

  // Signals.
  const signals = [...(trend.buyAnalysis?.signals || []).map((s) => ({ ...s, side: t("side.buy") })), ...(trend.sellAnalysis?.signals || []).map((s) => ({ ...s, side: t("side.sell") }))];
  grid.append(h("div", { class: "sub-card" }, h("h3", null, t("analysis.signals")),
    signals.length
      ? h("ul", { class: "signal-list" }, signals.map((s) => h("li", null,
        icon(/GOLDEN|BULLISH|OVERSOLD|BELOW/.test(s.type) ? "trending-up" : "trending-down"),
        h("div", null, h("div", null, t("signal." + s.type)), h("div", { class: "muted small" }, Number.isFinite(parseTime(s.timestamp)) ? s.side + " · " + dateTime(parseTime(s.timestamp)) : s.side)))))
      : h("p", { class: "muted" }, t("analysis.noSignals"))));

  box.replaceChildren(tiles, grid);
}

/* ------------------------------------------------------------------ boot */

setLang(detectLang(params.get("lang") || store.get("lang", "")));
renderShell();
main.replaceChildren(h("p", { class: "muted loading" }, t("loading")));
loadAll();
if (confirmForeignApi) openSettings("confirm");
