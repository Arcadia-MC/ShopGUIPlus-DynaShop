# REST API

DynaShop exposes its data through a JSON REST API. It is the **only** integration point for external tools: websites, dashboards, Discord bots, spreadsheets, monitoring.

The same port also serves the **built-in web dashboard** (`http://<server-ip>:<port>/`). The dashboard is itself an API client: everything it shows comes from the endpoints below. See [section 8](#8-web-dashboard).

- Base URL: `http://<server-ip>:<port>/api/v1`
- Format: JSON (UTF-8), gzip when the client sends `Accept-Encoding: gzip`
- Authentication: bearer token
- Versioned: breaking changes will go to `/api/v2`; `/api/v1` keeps its shape

---

## 1. Setup

In `plugins/ShopGUIPlus-DynaShop/config.yml`:

```yaml
api:
  enabled: true
  bind-address: "0.0.0.0"   # "127.0.0.1" if a reverse proxy on the same machine forwards to it
  port: 7070
  threads: 4
  cache-seconds: 5
  auth:
    enabled: true
    token: ""               # empty = generated into api-token.txt on first start
    admin-token: ""         # empty = write endpoints disabled
    public-read: false      # true = GET endpoints need no token (public market page)
  dashboard:
    enabled: true           # serve the web dashboard at http://<server-ip>:7070/
  cors:
    allowed-origins: []     # e.g. ["https://shop.example.com"]
  rate-limit:
    requests-per-minute: 120
```

Then run `/dynashop reload` (or restart). The console shows:

```
[DynaShop] DynaShop API listening on http://0.0.0.0:7070/api/v1 (token required)
[DynaShop] DynaShop web dashboard: http://<server-ip>:7070/
```

### Getting a token

- **Recommended:** leave `auth.token` empty. On first start DynaShop generates a random token and writes it to `plugins/ShopGUIPlus-DynaShop/api-token.txt`. The token is never printed in the console.
- Or set your own: `token: "a-long-random-string"`.

Use a different, secret `admin-token` only if a tool needs to **change** dynamic-pricing settings (section 5). With an empty `admin-token`, write endpoints answer `403 admin_disabled`.

### Configuration reference

| Key | Default | Meaning |
|---|---|---|
| `api.enabled` | `false` | Start the HTTP server. |
| `api.bind-address` | `0.0.0.0` | Interface to listen on. `127.0.0.1` = local only. |
| `api.port` | `7070` | TCP port. On shared hosting, use a port your host has allocated to you. |
| `api.threads` | `4` | Worker threads for requests. |
| `api.cache-seconds` | `5` | GET responses are cached this long. `0` = always recompute. |
| `api.auth.enabled` | `true` | Require a token. Turning this off exposes your economy data publicly. |
| `api.auth.token` | `""` | Read token. Empty = auto-generated in `api-token.txt`. |
| `api.auth.admin-token` | `""` | Token allowed to call write endpoints. Empty = writes disabled. |
| `api.auth.public-read` | `false` | `true` = `GET` requests work without a token (read-only public access). Writes still need the admin token. A wrong token is still refused. |
| `api.dashboard.enabled` | `true` | Serve the web dashboard on the same port (needs `api.enabled`). |
| `api.cors.allowed-origins` | `[]` | Origins allowed to call the API from a browser. `"*"` = any. |
| `api.rate-limit.requests-per-minute` | `120` | Per client IP (IPv6: per /64). `0` = unlimited. |
| `api.rate-limit.trusted-proxies` | `[]` | IPs of your reverse proxies. Requests from them are counted against the client IP in `X-Forwarded-For`. Leave empty when clients connect directly: the header is then ignored, so it cannot be used to dodge the limit. |

### Production checklist

- Keep `auth.enabled: true` and keep the tokens out of public repositories and front-end code. A browser page that needs prices should call **your** backend, which calls DynaShop with the token, unless you deliberately make prices public with `public-read: true`.
- Prefer `bind-address: "127.0.0.1"` behind a reverse proxy (nginx, Caddy) that adds HTTPS. The API itself speaks plain HTTP, so tokens sent over the internet without a proxy can be read on the way.
- Behind a proxy, list its address in `api.rate-limit.trusted-proxies` (e.g. `["127.0.0.1"]`), otherwise every visitor shares the proxy's rate limit.
- Use long random tokens (the generated one is 48 hex characters; the console warns below 16) and a different admin token.
- The built-in server drops connections that take more than 20 s to send a request or 60 s to read a response. A reverse proxy also protects it from many slow connections.
- Open the port in your firewall only if a remote machine must reach it directly.

---

## 2. Authentication

Send the token in **one** of these headers:

```
Authorization: Bearer <token>
X-API-Key: <token>
```

`GET /api/v1/health` always works without a token (for uptime monitors). With `api.auth.public-read: true`, every `GET` works without a token; write endpoints still need the admin token.

---

## 3. Conventions

**Errors** always look like this:

```json
{ "error": { "code": "item_not_found", "message": "No item 'diamond' in shop 'ores'" } }
```

| Status | `code` | When |
|---|---|---|
| 400 | `bad_request`, `bad_period`, `bad_lang`, `bad_encoding`, `too_many_shops` | Invalid parameter, body or URL encoding; more than 50 shops in `shop=` |
| 401 | `unauthorized` | Missing or wrong token |
| 403 | `forbidden`, `admin_disabled` | Write endpoint without the admin token, or no admin token configured |
| 404 | `not_found`, `shop_not_found`, `item_not_found` | Unknown route, shop or item |
| 405 | `method_not_allowed` | Wrong HTTP method |
| 429 | `rate_limited` | Too many requests (see `Retry-After` header) |
| 503 | `shops_not_loaded` | ShopGUI+ is still loading |
| 500 | `internal_error` | Bug; details are in the server console |

**Caching.** Cacheable GET responses carry an `ETag`. Send it back as `If-None-Match` to get an empty `304 Not Modified` when nothing changed. This is the cheapest way to poll.

**Prices** are numbers rounded to 4 decimals, before the player's own ShopGUI+ price modifiers. `null` means "not available" (for example, an item that cannot be bought).

**Timestamps** are ISO-8601 with the server's UTC offset, e.g. `2026-12-03T14:15:00+01:00`.

**IDs** in paths are the ShopGUI+ shop and item IDs (the YAML keys). URL-encode them if they contain special characters.

---

## 4. Read endpoints

| Method & path | Returns |
|---|---|
| `GET /health` | `{"status":"ok","authRequired":true,"dashboard":true}`, no token needed. `authRequired` tells a client whether reads need a token |
| `GET /status` | Plugin version, uptime, feature switches, item counts |
| `GET /shops` | Every shop with item counts and currency |
| `GET /shops/{shop}` | One shop |
| `GET /shops/{shop}/items` | Every item of a shop, with live prices |
| `GET /items` | Every item of every shop, with live prices (bulk) |
| `GET /items/{shop}/{item}` | One item |
| `GET /items/{shop}/{item}/history` | Price history (OHLC points) |
| `GET /items/{shop}/{item}/stats` | Min/max/last price and volume over the stored history |
| `GET /items/{shop}/{item}/trend` | Trend analysis, support/resistance and forecast |
| `GET /pricing` | Dynamic-pricing switches |
| `GET /pricing/{shop}/{item}` | Dynamic-pricing state of one item |

All paths are relative to `/api/v1`.

### `GET /items` (bulk)

Use this instead of one request per item. A server with 1,800 items needs **one** request, and the response is gzip-compressed and cached.

Query parameters (all optional):

| Param | Example | Effect |
|---|---|---|
| `shop` | `ores,farm` | Only these shops (at most 50) |
| `dynamic` | `true` / `false` | Only items whose dynamic pricing is enabled / disabled |
| `managed` | `true` | Only items actively priced by DynaShop (enabled **and** with a DynaShop mode) |
| `mode` | `STOCK` | Only one mode: `DYNAMIC`, `STOCK`, `STATIC_STOCK`, `RECIPE`, `LINK`, `NONE`, `DISABLED` |
| `lang` | `fr` | Language for item names without a custom display name (`fr`, `en_us`...; matches a `translations_<lang>.yml` file) |

Response:

```json
{
  "count": 2,
  "generatedAt": "2026-12-03T14:15:02+01:00",
  "items": [
    {
      "shop": "ores",
      "item": "diamond",
      "name": "Diamond",
      "material": "DIAMOND",
      "dynamicPricing": { "enabled": true, "source": "default", "managed": true },
      "mode": "DYNAMIC",
      "buyMode": "DYNAMIC",
      "sellMode": "DYNAMIC",
      "buy":  { "price": 1012.5, "min": 800.0, "max": 1200.0, "available": true },
      "sell": { "price": 897.1,  "min": 700.0, "max": 1100.0, "available": true },
      "stock": { "unlimited": true, "current": null, "min": null, "max": null },
      "currency": { "prefix": "$", "suffix": "" }
    },
    {
      "shop": "ores",
      "item": "coal",
      "name": "Coal",
      "material": "COAL",
      "dynamicPricing": { "enabled": false, "source": "item_config", "managed": false },
      "mode": "DISABLED",
      "buyMode": "NONE",
      "sellMode": "NONE",
      "buy":  { "price": 5.0, "min": 5.0, "max": 5.0, "available": true },
      "sell": { "price": 1.0, "min": 1.0, "max": 1.0, "available": true },
      "stock": { "unlimited": true, "current": null, "min": null, "max": null },
      "currency": { "prefix": "$", "suffix": "" }
    }
  ]
}
```

Item fields:

| Field | Meaning |
|---|---|
| `dynamicPricing.enabled` | `false` = plain ShopGUI+ item (see [DYNAMIC_PRICING.md](DYNAMIC_PRICING.md#disabling-dynamic-pricing)) |
| `dynamicPricing.source` | Why: `override`, `item_config`, `disabled_items`, `disabled_shops`, `global`, `default` |
| `dynamicPricing.managed` | `true` when DynaShop actively prices the item |
| `mode` | `DISABLED`, `NONE` (no DynaShop config), or the DynaShop mode |
| `buy.price` / `sell.price` | Current unit price, `null` if not buyable/sellable |
| `buy.min` / `buy.max` (and `sell.*`) | Price band; equal to the price when the item does not move |
| `stock.unlimited` | `true` when DynaShop does not limit quantity (always for disabled items) |
| `stock.current/min/max` | Stock for STOCK, STATIC_STOCK, linked-stock and stocked RECIPE items |

### `GET /items/{shop}/{item}/history`

| Param | Default | Values |
|---|---|---|
| `period` | `1d` | `1h`, `6h`, `12h`, `1d`, `1w`, `1m`, `3m`, `all` |
| `granularity` | `auto` | `auto`, `raw`, `minute`, `hour`, `day` |
| `maxPoints` | `500` | 10–5000 |

```json
{
  "shop": "ores", "item": "diamond", "period": "1d", "granularity": "raw", "count": 96,
  "points": [
    { "t": "2026-12-02T14:15:00+01:00", "buy": [1000.0, 1015.0, 998.0, 1012.5], "sell": [890.0, 899.0, 888.0, 897.1], "volume": 64.0 }
  ]
}
```

`buy` and `sell` are `[open, high, low, close]`, ready for candlestick charts. History is only recorded for items DynaShop actively prices, and only while `history.enabled: true`.

### `GET /items/{shop}/{item}/trend?days=7`

Returns `trend` (`RISING`, `FALLING`, `STABLE`, `VOLATILE`, `SPREAD_CHANGING` or `UNKNOWN` when there is not enough data), `strength`, `volatility`, `buyPriceChange`, `sellPriceChange` (%), `volumeChange`, technical analysis (`buyAnalysis`, `sellAnalysis`), `buyForecast`/`sellForecast` and support/resistance levels. `days` is 1–365.

### `GET /status`

```json
{
  "plugin": "ShopGUIPlus-DynaShop", "version": "2.0.0", "apiVersion": "v1",
  "server": "Paper 1.21.4-R0.1-SNAPSHOT", "onlinePlayers": 12, "uptimeSeconds": 86400,
  "storage": "FLATFILE", "cacheMode": "full", "historyEnabled": true,
  "dynamicPricingEnabled": true, "taxEnabled": false, "inflationEnabled": false, "inflationFactor": 1.0,
  "counts": { "shops": 18, "items": 1800, "dynamicItems": 950, "disabledItems": 12 },
  "requestsServed": 4211
}
```

With `public-read`, requests without a token get the same answer minus `server` and `storage`.

---

## 5. Write endpoints (admin token)

These change an item's dynamic-pricing switch at runtime, exactly like `/dynashop pricing`. Changes are saved in `pricing-overrides.yml` and survive restarts.

| Method & path | Body | Effect |
|---|---|---|
| `PUT /pricing/{shop}/{item}` (or `POST`) | `{"enabled": false}` | Force dynamic pricing off (plain ShopGUI+ item) |
| `PUT /pricing/{shop}/{item}` (or `POST`) | `{"enabled": true}` | Force dynamic pricing on |
| `DELETE /pricing/{shop}/{item}` | none | Remove the override; config.yml / shop file decide again |

Response = the new state:

```json
{ "shop": "ores", "item": "coal", "enabled": false, "source": "override", "managed": false, "mode": "DISABLED" }
```

---

## 6. Examples

### curl

```bash
TOKEN=$(cat plugins/ShopGUIPlus-DynaShop/api-token.txt)

# Everything, compressed
curl -s --compressed -H "Authorization: Bearer $TOKEN" http://localhost:7070/api/v1/items

# Only items DynaShop prices, in two shops
curl -s --compressed -H "X-API-Key: $TOKEN" "http://localhost:7070/api/v1/items?shop=ores,farm&managed=true"

# One week of diamond prices, aggregated by hour
curl -s -H "Authorization: Bearer $TOKEN" "http://localhost:7070/api/v1/items/ores/diamond/history?period=1w&granularity=hour"

# Turn dynamic pricing off for coal (admin token)
curl -s -X PUT -H "Authorization: Bearer $ADMIN_TOKEN" -H "Content-Type: application/json" \
     -d '{"enabled": false}' http://localhost:7070/api/v1/pricing/ores/coal
```

### JavaScript (server side: Node 18+, Deno, Bun)

```js
const API = "http://127.0.0.1:7070/api/v1";
const headers = { Authorization: `Bearer ${process.env.DYNASHOP_TOKEN}` };

let etag = null;
let items = [];

// Poll every 30 s; a 304 costs almost nothing
async function refresh() {
  const res = await fetch(`${API}/items?managed=true`, {
    headers: etag ? { ...headers, "If-None-Match": etag } : headers,
  });
  if (res.status === 304) return items;
  if (!res.ok) throw new Error((await res.json()).error.message);
  etag = res.headers.get("ETag");
  items = (await res.json()).items;
  return items;
}

const top = (await refresh())
  .filter(i => i.buy.price !== null)
  .sort((a, b) => b.buy.price - a.buy.price)
  .slice(0, 10);
console.table(top.map(i => ({ item: i.name, buy: i.buy.price, sell: i.sell.price })));
```

### Python

```python
import os, requests

API = "http://127.0.0.1:7070/api/v1"
s = requests.Session()
s.headers["Authorization"] = f"Bearer {os.environ['DYNASHOP_TOKEN']}"

data = s.get(f"{API}/items", params={"dynamic": "true"}).json()
for item in data["items"]:
    if not item["stock"]["unlimited"] and item["stock"]["current"] < 10:
        print(f"Low stock: {item['shop']}:{item['item']} ({item['stock']['current']})")
```

### Browser front end

Do not put the token in browser code. Either:

1. call the API from your backend and serve your own JSON to the page, or
2. put a reverse proxy in front that adds the header, and allow your site's origin in `api.cors.allowed-origins`, or
3. if prices may be public, set `api.auth.public-read: true` and call the API from the page without a token.

---

## 7. Troubleshooting

| Symptom | Fix |
|---|---|
| Nothing in the console about the API | `api.enabled` is `false`, or the `api` section is missing (old config). Copy it from the default config.yml. |
| `Could not start the DynaShop API ... Address already in use` | Another program uses the port. Change `api.port`. |
| `401 unauthorized` | Wrong or missing header. The token is the content of `api-token.txt` (no spaces or newline). |
| `403 admin_disabled` | Set `api.auth.admin-token` and `/dynashop reload`. |
| Browser shows a CORS error | Add the page's origin (scheme + host + port) to `api.cors.allowed-origins`. |
| History is empty | `history.enabled` is `false`, the item is not priced by DynaShop, or the first snapshot runs 5 minutes after startup. |
| Changes take a few seconds to appear | Responses are cached for `api.cache-seconds`. |

---

## 8. Web dashboard

With `api.enabled: true`, open `http://<server-ip>:<port>/` in a browser.

- **Market**: every item with live buy and sell prices, mode, stock and pricing state; search, shop, mode and pricing filters; sortable columns.
- **Item page**: current prices with their change over the selected period, volume, stock gauge, a price chart (line or candlesticks, buy or sell), a volume chart, and a market analysis (trend, volatility, forecast with its error margin, RSI, support and resistance levels, signals). Every chart has a table view and can be read with the keyboard (focus it, then use the arrow keys).
- Light and dark themes (follows the system, or chosen in the header), English and French, refresh every 30 seconds (can be turned off).
- Items with dynamic pricing turned off show their fixed ShopGUI+ price.

**Access.** With `auth.public-read: false` (default), the dashboard asks for the API token once and keeps it in the browser. With `public-read: true`, anyone can open it without a token: use that for a public market page.

**Admin actions.** Enter the admin token in the dashboard's connection settings (gear icon) to get **Enable / Disable dynamic pricing** and **Reset to config** buttons on item pages. The admin token is kept only until the browser tab is closed.

**Hosting it elsewhere.** The dashboard is plain static files (`web/` inside the jar). To host them on another web server, copy them, open the page and set the API address in the connection settings (or add `?api=https://api.example.com` to the URL), and allow that site in `api.cors.allowed-origins`.

**Security.** The dashboard loads nothing from other sites (no CDN, fonts or trackers). It is served with a strict Content-Security-Policy and `X-Frame-Options: DENY`. To turn it off and keep only the JSON API, set `api.dashboard.enabled: false`.

Icons: [Lucide](https://lucide.dev) (ISC license), bundled.
