/*
 * ShopGUI+ DynaShop - Dynamic Economy Addon for Minecraft
 * Copyright (C) 2025 Tylwen
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package fr.tylwen.satyria.dynashop.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import fr.tylwen.satyria.dynashop.DynaShopPlugin;
import fr.tylwen.satyria.dynashop.system.DynamicPricingControl;
import fr.tylwen.satyria.dynashop.system.MarketTrendAnalyzer;
import fr.tylwen.satyria.dynashop.system.chart.PriceHistory.PriceDataPoint;
import net.brcdev.shopgui.ShopGuiPlusApi;
import net.brcdev.shopgui.shop.Shop;
import net.brcdev.shopgui.shop.item.ShopItem;
import net.brcdev.shopgui.shop.item.ShopItemType;

import org.bukkit.ChatColor;
import org.bukkit.configuration.ConfigurationSection;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

/**
 * DynaShop's REST API: the only way external tools (websites, dashboards, Discord bots, ...) talk to the plugin.
 * <p>
 * JSON only, versioned under {@code /api/v1}. Authenticated with a bearer token, CORS-aware, rate limited,
 * gzip-compressed and ETag-cached. See {@code docs/API.md} for the full reference.
 */
public class DynaShopApiServer {

    public static final String API_VERSION = "v1";
    private static final String PREFIX = "/api/" + API_VERSION;
    private static final String TOKEN_FILE = "api-token.txt";

    private final DynaShopPlugin plugin;
    private final Gson gson = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    private final long startedAt = System.currentTimeMillis();

    private HttpServer server;
    private ExecutorService executor;

    // configuration
    private String bindAddress;
    private int port;
    private boolean authEnabled;
    private byte[] readToken;
    private byte[] adminToken;
    private byte[] readTokenHash;
    private byte[] adminTokenHash;
    private Set<String> trustedProxies;
    private Set<String> allowedOrigins;
    private int requestsPerMinute;
    private long cacheMillis;
    private boolean publicRead;
    private boolean dashboardEnabled;
    private final Map<String, StaticAsset> assets = new HashMap<>();

    // runtime state
    private final Map<String, long[]> rateWindows = new ConcurrentHashMap<>();
    private final Map<String, CachedBody> responseCache = new ConcurrentHashMap<>();
    private final AtomicLong requestCount = new AtomicLong();

    /** Query parameters that change a cached response; anything else is ignored (and not part of the cache key). */
    private static final List<String> CACHE_PARAMS = List.of("shop", "mode", "dynamic", "managed", "lang", "period", "granularity", "maxPoints", "days");
    private static final int MAX_CACHE_ENTRIES = 500;
    private static final long MAX_CACHE_BYTES = 64L * 1024 * 1024;
    private static final int MAX_SHOPS_PER_REQUEST = 50;
    private static final int MAX_RATE_ENTRIES = 50_000;
    private static final java.util.regex.Pattern LANG = java.util.regex.Pattern.compile("[A-Za-z]{2,3}([_-][A-Za-z0-9]{2,8})?");

    private record CachedBody(long expiresAt, byte[] body, String etag) {}

    /** A dashboard file served from the jar, kept in memory with a precompressed copy. */
    private record StaticAsset(byte[] body, byte[] gzip, String contentType, String etag) {}

    /** Files of the bundled web dashboard: served path -> jar resource and content type. */
    private static final String[][] DASHBOARD_FILES = {
        {"/index.html", "web/index.html", "text/html; charset=utf-8"},
        {"/assets/app.css", "web/assets/app.css", "text/css; charset=utf-8"},
        {"/assets/app.js", "web/assets/app.js", "text/javascript; charset=utf-8"},
        {"/assets/charts.js", "web/assets/charts.js", "text/javascript; charset=utf-8"},
        {"/assets/i18n.js", "web/assets/i18n.js", "text/javascript; charset=utf-8"},
        {"/assets/icons.js", "web/assets/icons.js", "text/javascript; charset=utf-8"},
        {"/favicon.svg", "web/favicon.svg", "image/svg+xml"},
    };

    private static final String DASHBOARD_CSP = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
        + "connect-src 'self'; font-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

    /** Thrown by handlers to produce a JSON error response. */
    private static final class ApiException extends RuntimeException {
        final int status;
        final String code;

        ApiException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    public DynaShopApiServer(DynaShopPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ lifecycle

    /** Reads {@code api.*} from config.yml. */
    private void loadConfig() {
        ConfigurationSection cfg = plugin.getConfig().getConfigurationSection("api");
        bindAddress = cfg != null ? cfg.getString("bind-address", "0.0.0.0") : "0.0.0.0";
        port = cfg != null ? cfg.getInt("port", 7070) : 7070;
        authEnabled = cfg == null || cfg.getBoolean("auth.enabled", true);
        requestsPerMinute = cfg != null ? cfg.getInt("rate-limit.requests-per-minute", 120) : 120;
        trustedProxies = ConcurrentHashMap.newKeySet();
        if (cfg != null) {
            for (String p : cfg.getStringList("rate-limit.trusted-proxies")) {
                if (p != null && !p.isBlank()) trustedProxies.add(p.trim());
            }
        }
        cacheMillis = Math.max(0, cfg != null ? cfg.getInt("cache-seconds", 5) : 5) * 1000L;
        publicRead = cfg != null && cfg.getBoolean("auth.public-read", false);
        dashboardEnabled = cfg == null || cfg.getBoolean("dashboard.enabled", true);

        allowedOrigins = ConcurrentHashMap.newKeySet();
        List<String> origins = cfg != null ? cfg.getStringList("cors.allowed-origins") : List.of();
        for (String o : origins) {
            if (o != null && !o.isBlank()) allowedOrigins.add(o.trim());
        }

        String token = cfg != null ? cfg.getString("auth.token", "") : "";
        if (authEnabled && (token == null || token.isBlank())) {
            token = loadOrCreateGeneratedToken();
        }
        readToken = token == null ? new byte[0] : token.trim().getBytes(StandardCharsets.UTF_8);
        String admin = cfg != null ? cfg.getString("auth.admin-token", "") : "";
        adminToken = admin == null ? new byte[0] : admin.trim().getBytes(StandardCharsets.UTF_8);
        readTokenHash = sha256(readToken);
        adminTokenHash = sha256(adminToken);
        if (authEnabled && readToken.length > 0 && readToken.length < 16) {
            plugin.getLogger().warning("api.auth.token is shorter than 16 characters; use a long random token.");
        }
        if (adminToken.length > 0 && adminToken.length < 16) {
            plugin.getLogger().warning("api.auth.admin-token is shorter than 16 characters; use a long random token.");
        }
        if (adminToken.length > 0 && Arrays.equals(adminToken, readToken)) {
            plugin.getLogger().warning("api.auth.admin-token equals the read token: anyone who can read can also write.");
        }
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** When no token is configured, one is generated once and kept in {@code api-token.txt}. */
    private String loadOrCreateGeneratedToken() {
        File file = new File(plugin.getDataFolder(), TOKEN_FILE);
        try {
            if (file.exists()) {
                String existing = Files.readString(file.toPath(), StandardCharsets.UTF_8).trim();
                if (!existing.isEmpty()) return existing;
            }
            byte[] random = new byte[24];
            new SecureRandom().nextBytes(random);
            String generated = HexFormat.of().formatHex(random);
            Files.writeString(file.toPath(), generated + System.lineSeparator(), StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(file.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException | IOException ignored) {
                // not a POSIX file system (Windows): rely on the folder's permissions
            }
            plugin.getLogger().info("No api.auth.token configured: generated one in " + file.getPath());
            return generated;
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not create " + TOKEN_FILE + "; API requests will be refused", e);
            return null;
        }
    }

    public synchronized boolean start() {
        loadConfig();
        if (authEnabled && readToken.length == 0) {
            plugin.getLogger().severe("API not started: authentication is enabled but no token is available.");
            return false;
        }
        if (dashboardEnabled) {
            loadDashboard();
        }
        limitSlowClients();
        try {
            server = HttpServer.create(new InetSocketAddress(bindAddress, port), 0);
            server.createContext("/", this::dispatch);
            int threads = Math.max(1, plugin.getConfig().getInt("api.threads", 4));
            AtomicInteger n = new AtomicInteger();
            executor = Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r, "DynaShop-API-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            });
            server.setExecutor(executor);
            server.start();
            plugin.getLogger().info("DynaShop API listening on http://" + bindAddress + ":" + port + PREFIX
                + (!authEnabled ? " (WARNING: authentication disabled)" : publicRead ? " (public read, token for writes)" : " (token required)"));
            if (dashboardEnabled && !assets.isEmpty()) {
                plugin.getLogger().info("DynaShop web dashboard: http://" + displayHost() + ":" + port + "/");
            }
            return true;
        } catch (IOException | IllegalArgumentException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not start the DynaShop API on " + bindAddress + ":" + port, e);
            stop();
            return false;
        }
    }

    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            // never block the server thread (this runs on /dynashop reload): in-flight requests are interrupted
            executor.shutdownNow();
            executor = null;
        }
        responseCache.clear();
        rateWindows.clear();
    }

    /**
     * The JDK HTTP server waits forever for slow clients by default. Bound request and response time so a few slow
     * connections cannot hold every worker thread. Only applies if the JDK server was not already used in this JVM,
     * and never overrides values set with -D on the command line.
     */
    private static void limitSlowClients() {
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) System.setProperty("sun.net.httpserver.maxReqTime", "20");
        if (System.getProperty("sun.net.httpserver.maxRspTime") == null) System.setProperty("sun.net.httpserver.maxRspTime", "60");
        if (System.getProperty("sun.net.httpserver.idleInterval") == null) System.setProperty("sun.net.httpserver.idleInterval", "30");
    }

    private String displayHost() {
        return "0.0.0.0".equals(bindAddress) || "::".equals(bindAddress) ? "<server-ip>" : bindAddress;
    }

    /** Loads the dashboard files from the jar into memory (they are never extracted to disk). */
    private void loadDashboard() {
        assets.clear();
        for (String[] f : DASHBOARD_FILES) {
            try (InputStream in = plugin.getResource(f[1])) {
                if (in == null) {
                    plugin.getLogger().warning("Dashboard file missing from the jar: " + f[1]);
                    continue;
                }
                byte[] body = in.readAllBytes();
                ByteArrayOutputStream bos = new ByteArrayOutputStream(body.length / 3 + 64);
                try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
                    gz.write(body);
                }
                assets.put(f[0], new StaticAsset(body, bos.toByteArray(), f[2], etag(body)));
            } catch (IOException e) {
                plugin.getLogger().log(Level.WARNING, "Could not load dashboard file " + f[1], e);
            }
        }
    }

    public boolean isDashboardEnabled() {
        return dashboardEnabled && !assets.isEmpty();
    }

    public boolean isRunning() {
        return server != null;
    }

    public int getPort() {
        return port;
    }

    /** Drops cached responses (called after prices or pricing controls change). */
    public void invalidateCache() {
        responseCache.clear();
    }

    // ------------------------------------------------------------------ dispatch

    private void dispatch(HttpExchange ex) throws IOException {
        requestCount.incrementAndGet();
        try {
            applyCors(ex);
            String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
            if ("OPTIONS".equals(method)) {
                ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, PUT, POST, DELETE, OPTIONS");
                ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Authorization, X-API-Key, Content-Type, If-None-Match");
                ex.getResponseHeaders().set("Access-Control-Max-Age", "600");
                ex.sendResponseHeaders(204, -1);
                return;
            }

            String path = ex.getRequestURI().getRawPath();
            if (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);

            if (path.equals(PREFIX + "/health")) {
                Map<String, Object> health = new LinkedHashMap<>();
                health.put("status", "ok");
                health.put("authRequired", authEnabled && !publicRead);
                health.put("dashboard", isDashboardEnabled());
                send(ex, 200, health, false);
                return;
            }
            if (!path.equals(PREFIX) && !path.startsWith(PREFIX + "/")) {
                if (dashboardEnabled && serveDashboard(ex, method, path)) return;
                throw new ApiException(404, "not_found", "Unknown endpoint. The API lives under " + PREFIX);
            }

            checkRateLimit(ex);
            boolean anonymous = presentedToken(ex) == null;
            boolean admin = authenticate(ex, method);

            List<String> seg = segments(path.substring(PREFIX.length()));
            Map<String, String> q = query(ex.getRequestURI().getRawQuery());
            route(ex, method, seg, q, admin, anonymous);
        } catch (ApiException e) {
            sendError(ex, e.status, e.code, e.getMessage());
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "API error on " + ex.getRequestURI(), e);
            sendError(ex, 500, "internal_error", "Internal server error");
        } finally {
            ex.close();
        }
    }

    private void route(HttpExchange ex, String method, List<String> s, Map<String, String> q, boolean admin, boolean anonymous) throws IOException {
        String ck = cacheKey(s, q);
        int n = s.size();
        if (n == 0) {
            requireGet(method);
            send(ex, 200, index(), true);
            return;
        }
        switch (s.get(0)) {
            case "status" -> {
                requireGet(method);
                if (n != 1) throw notFound();
                send(ex, 200, status(anonymous), false);
            }
            case "shops" -> {
                requireGet(method);
                if (n == 1) cached(ex, ck, this::shops);
                else if (n == 2) cached(ex, ck, () -> shop(s.get(1)));
                else if (n == 3 && s.get(2).equals("items")) cached(ex, ck, () -> items(List.of(s.get(1)), q));
                else throw notFound();
            }
            case "items" -> {
                requireGet(method);
                if (n == 1) {
                    List<String> shops = q.containsKey("shop") ? shopList(q.get("shop")) : null;
                    cached(ex, ck, () -> items(shops, q));
                } else if (n == 3) {
                    cached(ex, ck, () -> item(s.get(1), s.get(2), q));
                } else if (n == 4) {
                    String shopId = s.get(1);
                    String itemId = s.get(2);
                    requireItem(shopId, itemId);
                    switch (s.get(3)) {
                        case "history" -> cached(ex, ck, () -> history(shopId, itemId, q));
                        case "stats" -> cached(ex, ck, () -> stats(shopId, itemId));
                        case "trend" -> cached(ex, ck, () -> trend(shopId, itemId, q));
                        default -> throw notFound();
                    }
                } else {
                    throw notFound();
                }
            }
            case "pricing" -> {
                if (n == 1) {
                    requireGet(method);
                    send(ex, 200, pricing(), false);
                } else if (n == 3) {
                    ShopItem target = requireItem(s.get(1), s.get(2));
                    // canonical ids as ShopGUI+ knows them (case, encoding)
                    String shopId = requireShop(s.get(1)).getId();
                    String itemId = target.getId() != null ? target.getId() : s.get(2);
                    switch (method) {
                        case "GET" -> send(ex, 200, pricingState(shopId, itemId), false);
                        case "PUT", "POST" -> {
                            requireAdmin(admin);
                            boolean enabled = readEnabledFlag(ex);
                            plugin.getPricingControl().setOverride(shopId, itemId, enabled);
                            invalidateCache();
                            send(ex, 200, pricingState(shopId, itemId), false);
                        }
                        case "DELETE" -> {
                            requireAdmin(admin);
                            plugin.getPricingControl().clearOverride(shopId, itemId);
                            invalidateCache();
                            send(ex, 200, pricingState(shopId, itemId), false);
                        }
                        default -> throw new ApiException(405, "method_not_allowed", "Use GET, PUT, POST or DELETE");
                    }
                } else {
                    throw notFound();
                }
            }
            default -> throw notFound();
        }
    }

    // ------------------------------------------------------------------ endpoints

    private Map<String, Object> index() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", "DynaShop API");
        m.put("version", API_VERSION);
        m.put("endpoints", List.of(
            "GET " + PREFIX + "/health",
            "GET " + PREFIX + "/status",
            "GET " + PREFIX + "/shops",
            "GET " + PREFIX + "/shops/{shop}",
            "GET " + PREFIX + "/shops/{shop}/items",
            "GET " + PREFIX + "/items?shop=a,b&mode=&dynamic=true|false&managed=true",
            "GET " + PREFIX + "/items/{shop}/{item}",
            "GET " + PREFIX + "/items/{shop}/{item}/history?period=1d&granularity=auto&maxPoints=500",
            "GET " + PREFIX + "/items/{shop}/{item}/stats",
            "GET " + PREFIX + "/items/{shop}/{item}/trend?days=7",
            "GET " + PREFIX + "/pricing",
            "GET|PUT|DELETE " + PREFIX + "/pricing/{shop}/{item}"));
        return m;
    }

    private Map<String, Object> status(boolean anonymous) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("plugin", plugin.getDescription().getName());
        m.put("version", plugin.getDescription().getVersion());
        m.put("apiVersion", API_VERSION);
        if (!anonymous) {
            m.put("server", plugin.getServer().getName() + " " + plugin.getServer().getBukkitVersion());
        }
        m.put("onlinePlayers", plugin.getServer().getOnlinePlayers().size());
        m.put("uptimeSeconds", (System.currentTimeMillis() - startedAt) / 1000);
        if (!anonymous) {
            m.put("storage", plugin.getDataConfig().getDatabaseType().toUpperCase(Locale.ROOT));
        }
        m.put("cacheMode", plugin.isRealTimeMode() ? "realtime" : "full");
        m.put("historyEnabled", plugin.getConfigMain().getBoolean("history.enabled", true));
        m.put("dynamicPricingEnabled", plugin.getPricingControl().isGlobalEnabled());
        m.put("taxEnabled", plugin.getTaxService() != null && plugin.getTaxService().isEnabled());
        m.put("inflationEnabled", plugin.getInflationManager() != null && plugin.getInflationManager().isEnabled());
        m.put("inflationFactor", plugin.getInflationManager() != null ? plugin.getInflationManager().getInflationFactor() : 1.0);

        int shops = 0;
        int items = 0;
        int managed = 0;
        int disabled = 0;
        for (Shop shop : allShops()) {
            shops++;
            for (ShopItem item : tradeableItems(shop)) {
                items++;
                DynamicPricingControl.State st = plugin.getPricingControl().getState(shop.getId(), item.getId());
                if (!st.enabled()) disabled++;
                else if (plugin.getShopConfigManager().isDynaShopConfigured(shop.getId(), item.getId())) managed++;
            }
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("shops", shops);
        counts.put("items", items);
        counts.put("dynamicItems", managed);
        counts.put("disabledItems", disabled);
        m.put("counts", counts);
        m.put("requestsServed", requestCount.get());
        return m;
    }

    private List<Map<String, Object>> shops() {
        Map<String, String> menuNames = shopMenuNames();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Shop shop : allShops()) {
            out.add(shopSummary(shop, menuNames));
        }
        out.sort(Comparator.comparing(m -> String.valueOf(m.get("name")).toLowerCase(Locale.ROOT)));
        return out;
    }

    private Map<String, Object> shop(String shopId) {
        Shop shop = requireShop(shopId);
        return shopSummary(shop, shopMenuNames());
    }

    private Map<String, Object> shopSummary(Shop shop, Map<String, String> menuNames) {
        int items = 0;
        int managed = 0;
        int disabled = 0;
        for (ShopItem item : tradeableItems(shop)) {
            items++;
            DynamicPricingControl.State st = plugin.getPricingControl().getState(shop.getId(), item.getId());
            if (!st.enabled()) disabled++;
            else if (plugin.getShopConfigManager().isDynaShopConfigured(shop.getId(), item.getId())) managed++;
        }
        String name = menuNames.get(shop.getId());
        if (name == null || name.isBlank()) {
            name = ChatColor.stripColor(ChatColor.translateAlternateColorCodes('&', shop.getName().replace("%page%", ""))).trim();
        }
        if (name.isEmpty()) name = shop.getId();

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", shop.getId());
        m.put("name", name);
        m.put("items", items);
        m.put("dynamicItems", managed);
        m.put("disabledItems", disabled);
        Map<String, Object> cur = new LinkedHashMap<>();
        String[] c = fr.tylwen.satyria.dynashop.utils.CurrencyFormat.forShop(shop.getId());
        cur.put("prefix", c[0]);
        cur.put("suffix", c[1]);
        m.put("currency", cur);
        return m;
    }

    /**
     * Bulk item listing: one request returns every item (optionally filtered), so a web frontend never needs
     * one request per item.
     */
    private Map<String, Object> items(List<String> shopIds, Map<String, String> q) {
        String locale = lang(q);
        String modeFilter = q.containsKey("mode") ? q.get("mode").toUpperCase(Locale.ROOT) : null;
        Boolean dynamicFilter = q.containsKey("dynamic") ? Boolean.valueOf(q.get("dynamic")) : null;
        boolean managedOnly = Boolean.parseBoolean(q.getOrDefault("managed", "false"));

        List<Shop> shops;
        if (shopIds == null) {
            shops = allShops();
        } else {
            shops = new ArrayList<>();
            for (String id : shopIds) shops.add(requireShop(id.trim()));
        }

        List<Map<String, Object>> list = new ArrayList<>();
        for (Shop shop : shops) {
            for (ShopItem item : tradeableItems(shop)) {
                DynamicPricingControl.State st = plugin.getPricingControl().getState(shop.getId(), item.getId());
                boolean configured = plugin.getShopConfigManager().isDynaShopConfigured(shop.getId(), item.getId());
                if (dynamicFilter != null && dynamicFilter != st.enabled()) continue;
                if (managedOnly && !(st.enabled() && configured)) continue;
                if (modeFilter != null && !modeFilter.equals(ItemSnapshot.modeOf(plugin, shop.getId(), item.getId(), st.enabled(), configured))) continue;
                list.add(ItemSnapshot.build(plugin, item, locale));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", list.size());
        out.put("generatedAt", iso(LocalDateTime.now()));
        out.put("items", list);
        return out;
    }

    private Map<String, Object> item(String shopId, String itemId, Map<String, String> q) {
        ShopItem item = requireItem(shopId, itemId);
        return ItemSnapshot.build(plugin, item, lang(q));
    }

    private Map<String, Object> history(String shopId, String itemId, Map<String, String> q) {
        String period = q.getOrDefault("period", "1d");
        String granularity = q.getOrDefault("granularity", "auto");
        int maxPoints = clamp(parseInt(q.get("maxPoints"), 500), 10, 5000);

        LocalDateTime start = periodStart(period);
        List<PriceDataPoint> points = new ArrayList<>(plugin.getStorageManager().getPriceHistory(shopId, itemId).getDataPoints());
        if (start != null) points.removeIf(p -> !p.getTimestamp().isAfter(start));
        points.sort(Comparator.comparing(PriceDataPoint::getTimestamp));

        ChronoUnit unit = switch (granularity) {
            case "minute" -> ChronoUnit.MINUTES;
            case "hour" -> ChronoUnit.HOURS;
            case "day" -> ChronoUnit.DAYS;
            case "raw" -> null;
            default -> points.size() > maxPoints * 10 ? ChronoUnit.DAYS
                : points.size() > maxPoints * 3 ? ChronoUnit.HOURS
                : points.size() > maxPoints ? ChronoUnit.MINUTES : null;
        };
        List<Map<String, Object>> data = unit == null ? sample(points, maxPoints) : aggregate(points, unit);
        if (data.size() > maxPoints) data = data.subList(data.size() - maxPoints, data.size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("shop", shopId);
        out.put("item", itemId);
        out.put("period", period);
        out.put("granularity", unit == null ? "raw" : unit.name().toLowerCase(Locale.ROOT));
        out.put("count", data.size());
        out.put("points", data);
        return out;
    }

    private Map<String, Object> stats(String shopId, String itemId) {
        List<PriceDataPoint> points = plugin.getStorageManager().getPriceHistory(shopId, itemId).getDataPoints();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("shop", shopId);
        m.put("item", itemId);
        m.put("points", points.size());
        if (!points.isEmpty()) {
            PriceDataPoint first = points.get(0);
            PriceDataPoint last = points.get(points.size() - 1);
            m.put("from", iso(first.getTimestamp()));
            m.put("to", iso(last.getTimestamp()));
            m.put("buy", Map.of(
                "min", points.stream().mapToDouble(PriceDataPoint::getLowBuyPrice).filter(v -> v > 0).min().orElse(0),
                "max", points.stream().mapToDouble(PriceDataPoint::getHighBuyPrice).max().orElse(0),
                "last", last.getCloseBuyPrice()));
            m.put("sell", Map.of(
                "min", points.stream().mapToDouble(PriceDataPoint::getLowSellPrice).filter(v -> v > 0).min().orElse(0),
                "max", points.stream().mapToDouble(PriceDataPoint::getHighSellPrice).max().orElse(0),
                "last", last.getCloseSellPrice()));
            m.put("volume", points.stream().mapToDouble(PriceDataPoint::getVolume).sum());
        }
        return m;
    }

    private Map<String, Object> trend(String shopId, String itemId, Map<String, String> q) {
        int days = clamp(parseInt(q.get("days"), 7), 1, 365);
        MarketTrendAnalyzer.MarketTrend t = new MarketTrendAnalyzer(plugin).analyzeTrend(shopId, itemId, days);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("shop", shopId);
        m.put("item", itemId);
        m.put("days", days);
        m.put("trend", t.getTrendType().name());
        m.put("strength", t.getStrength());
        m.put("volatility", t.getVolatility());
        m.put("buyPriceChange", t.getBuyPriceChangePercent());
        m.put("sellPriceChange", t.getSellPriceChangePercent());
        m.put("volumeChange", t.getVolumeChangePercent());
        m.put("buyAnalysis", t.buyAnalysis != null ? t.buyAnalysis.toMap() : null);
        m.put("sellAnalysis", t.sellAnalysis != null ? t.sellAnalysis.toMap() : null);
        m.put("buyForecast", t.getBuyForecastData());
        m.put("sellForecast", t.getSellForecastData());
        m.put("buySupportLevels", t.getBuySupportLevels());
        m.put("buyResistanceLevels", t.getBuyResistanceLevels());
        m.put("sellSupportLevels", t.getSellSupportLevels());
        m.put("sellResistanceLevels", t.getSellResistanceLevels());
        return m;
    }

    private Map<String, Object> pricing() {
        DynamicPricingControl c = plugin.getPricingControl();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", c.isGlobalEnabled());
        m.put("disabledShops", c.getDisabledShops().stream().sorted().collect(Collectors.toList()));
        m.put("disabledItems", c.getDisabledItems().stream().sorted().collect(Collectors.toList()));
        m.put("overrides", c.getOverrides());
        return m;
    }

    private Map<String, Object> pricingState(String shopId, String itemId) {
        DynamicPricingControl.State st = plugin.getPricingControl().getState(shopId, itemId);
        boolean configured = plugin.getShopConfigManager().isDynaShopConfigured(shopId, itemId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("shop", shopId);
        m.put("item", itemId);
        m.put("enabled", st.enabled());
        m.put("source", st.source().id());
        m.put("managed", st.enabled() && configured);
        m.put("mode", ItemSnapshot.modeOf(plugin, shopId, itemId, st.enabled(), configured));
        return m;
    }

    // ------------------------------------------------------------------ helpers: data

    /** Validates the lang parameter: it reaches file names and logs, so only locale-shaped values are accepted. */
    private static String lang(Map<String, String> q) {
        String l = q.getOrDefault("lang", "en");
        if (!LANG.matcher(l).matches()) {
            throw new ApiException(400, "bad_lang", "lang must be a locale code such as en, fr or pt_br");
        }
        return l.toLowerCase(Locale.ROOT).replace('-', '_');
    }

    /** Distinct shop ids from a comma-separated list, capped so one request cannot repeat the work many times. */
    private static List<String> shopList(String raw) {
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        for (String id : raw.split(",")) {
            if (!id.isBlank()) ids.add(id.trim());
        }
        if (ids.size() > MAX_SHOPS_PER_REQUEST) {
            throw new ApiException(400, "too_many_shops", "At most " + MAX_SHOPS_PER_REQUEST + " shops per request");
        }
        return new ArrayList<>(ids);
    }

    /** Cache key: decoded path plus the parameters that matter, so junk query strings share one entry. */
    private static String cacheKey(List<String> segments, Map<String, String> q) {
        StringBuilder sb = new StringBuilder(String.join("/", segments));
        for (String p : CACHE_PARAMS) {
            String v = q.get(p);
            if (v != null) sb.append('&').append(p).append('=').append(v);
        }
        return sb.toString();
    }

    private List<Shop> allShops() {
        try {
            return new ArrayList<>(ShopGuiPlusApi.getPlugin().getShopManager().getShops());
        } catch (Exception e) {
            throw new ApiException(503, "shops_not_loaded", "ShopGUI+ shops are not loaded yet");
        }
    }

    private static List<ShopItem> tradeableItems(Shop shop) {
        List<ShopItem> out = new ArrayList<>();
        for (ShopItem item : shop.getShopItems()) {
            ShopItemType type = item.getType();
            if (type == ShopItemType.DUMMY || type == ShopItemType.SPECIAL) continue;
            out.add(item);
        }
        return out;
    }

    private Shop requireShop(String shopId) {
        Shop shop = null;
        try {
            shop = ShopGuiPlusApi.getPlugin().getShopManager().getShopById(shopId);
        } catch (Exception ignored) {
            // treated as not found
        }
        if (shop == null) throw new ApiException(404, "shop_not_found", "No shop with id '" + shopId + "'");
        return shop;
    }

    private ShopItem requireItem(String shopId, String itemId) {
        ShopItem item = requireShop(shopId).getShopItem(itemId);
        if (item == null) throw new ApiException(404, "item_not_found", "No item '" + itemId + "' in shop '" + shopId + "'");
        return item;
    }

    private Map<String, String> shopMenuNames() {
        Map<String, String> names = new HashMap<>();
        try {
            ConfigurationSection menu = ShopGuiPlusApi.getPlugin().getConfigMain().getConfig().getConfigurationSection("shopMenuItems");
            if (menu != null) {
                for (String key : menu.getKeys(false)) {
                    String id = menu.getString(key + ".shop");
                    String name = menu.getString(key + ".item.name");
                    if (id != null && name != null) {
                        names.put(id, ChatColor.stripColor(ChatColor.translateAlternateColorCodes('&', name)).trim());
                    }
                }
            }
        } catch (Exception ignored) {
            // names fall back to the shop title
        }
        return names;
    }

    private static LocalDateTime periodStart(String period) {
        LocalDateTime now = LocalDateTime.now();
        return switch (period) {
            case "1h" -> now.minusHours(1);
            case "6h" -> now.minusHours(6);
            case "12h" -> now.minusHours(12);
            case "1d" -> now.minusDays(1);
            case "1w" -> now.minusWeeks(1);
            case "1m" -> now.minusMonths(1);
            case "3m" -> now.minusMonths(3);
            case "all" -> null;
            default -> throw new ApiException(400, "bad_period", "period must be one of 1h, 6h, 12h, 1d, 1w, 1m, 3m, all");
        };
    }

    private static List<Map<String, Object>> sample(List<PriceDataPoint> points, int maxPoints) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (points.size() <= maxPoints) {
            for (PriceDataPoint p : points) out.add(point(p));
            return out;
        }
        double step = (double) (points.size() - 1) / (maxPoints - 1);
        for (int i = 0; i < maxPoints; i++) {
            out.add(point(points.get((int) Math.round(i * step))));
        }
        return out;
    }

    private static List<Map<String, Object>> aggregate(List<PriceDataPoint> points, ChronoUnit unit) {
        Map<LocalDateTime, List<PriceDataPoint>> groups = new java.util.TreeMap<>();
        for (PriceDataPoint p : points) {
            groups.computeIfAbsent(p.getTimestamp().truncatedTo(unit), k -> new ArrayList<>()).add(p);
        }
        List<Map<String, Object>> out = new ArrayList<>(groups.size());
        for (Map.Entry<LocalDateTime, List<PriceDataPoint>> e : groups.entrySet()) {
            List<PriceDataPoint> g = e.getValue();
            PriceDataPoint first = g.get(0);
            PriceDataPoint last = g.get(g.size() - 1);
            out.add(point(new PriceDataPoint(e.getKey(),
                first.getOpenBuyPrice(), last.getCloseBuyPrice(),
                g.stream().mapToDouble(PriceDataPoint::getHighBuyPrice).max().orElse(0),
                g.stream().mapToDouble(PriceDataPoint::getLowBuyPrice).filter(v -> v > 0).min().orElse(0),
                first.getOpenSellPrice(), last.getCloseSellPrice(),
                g.stream().mapToDouble(PriceDataPoint::getHighSellPrice).max().orElse(0),
                g.stream().mapToDouble(PriceDataPoint::getLowSellPrice).filter(v -> v > 0).min().orElse(0),
                g.stream().mapToDouble(PriceDataPoint::getVolume).sum())));
        }
        return out;
    }

    private static Map<String, Object> point(PriceDataPoint p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", iso(p.getTimestamp()));
        m.put("buy", List.of(p.getOpenBuyPrice(), p.getHighBuyPrice(), p.getLowBuyPrice(), p.getCloseBuyPrice()));
        m.put("sell", List.of(p.getOpenSellPrice(), p.getHighSellPrice(), p.getLowSellPrice(), p.getCloseSellPrice()));
        m.put("volume", p.getVolume());
        return m;
    }

    private static String iso(LocalDateTime t) {
        return t.truncatedTo(ChronoUnit.SECONDS).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString();
    }

    // ------------------------------------------------------------------ helpers: HTTP

    /** Serves a bundled dashboard file. Returns false when the path is not a dashboard file. */
    private boolean serveDashboard(HttpExchange ex, String method, String path) throws IOException {
        StaticAsset a = assets.get(path.equals("/") ? "/index.html" : path);
        if (a == null) return false;
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            throw new ApiException(405, "method_not_allowed", "Only GET is allowed here");
        }
        var h = ex.getResponseHeaders();
        h.set("Content-Type", a.contentType());
        h.set("Cache-Control", "no-cache");
        h.set("ETag", a.etag());
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Referrer-Policy", "no-referrer");
        h.set("X-Frame-Options", "DENY");
        h.set("Content-Security-Policy", DASHBOARD_CSP);
        if (a.etag() != null && a.etag().equals(ex.getRequestHeaders().getFirst("If-None-Match"))) {
            ex.sendResponseHeaders(304, -1);
            return true;
        }
        String ae = ex.getRequestHeaders().getFirst("Accept-Encoding");
        byte[] body = a.body();
        if (ae != null && ae.toLowerCase(Locale.ROOT).contains("gzip")) {
            body = a.gzip();
            h.set("Content-Encoding", "gzip");
            h.add("Vary", "Accept-Encoding");
        }
        if ("HEAD".equals(method)) {
            ex.sendResponseHeaders(200, -1);
            return true;
        }
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
        return true;
    }

    private boolean authenticate(HttpExchange ex, String method) {
        String presented = presentedToken(ex);
        boolean isAdmin = adminToken.length > 0 && presented != null
            && MessageDigest.isEqual(adminTokenHash, sha256(presented.getBytes(StandardCharsets.UTF_8)));
        if (!authEnabled || isAdmin) return isAdmin;
        if (presented == null && publicRead && ("GET".equals(method) || "HEAD".equals(method))) {
            return false; // api.auth.public-read: anonymous read-only access
        }
        if (presented == null) {
            ex.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"DynaShop\"");
            throw new ApiException(401, "unauthorized", "Missing token: send 'Authorization: Bearer <token>' or 'X-API-Key: <token>'");
        }
        if (!MessageDigest.isEqual(readTokenHash, sha256(presented.getBytes(StandardCharsets.UTF_8)))) {
            throw new ApiException(401, "unauthorized", "Invalid token");
        }
        return false;
    }

    private static String presentedToken(HttpExchange ex) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        String key = ex.getRequestHeaders().getFirst("X-API-Key");
        return key != null ? key.trim() : null;
    }

    private void requireAdmin(boolean admin) {
        if (adminToken.length == 0) {
            throw new ApiException(403, "admin_disabled", "Write endpoints are disabled: set api.auth.admin-token in config.yml");
        }
        if (!admin) {
            throw new ApiException(403, "forbidden", "This endpoint requires the admin token");
        }
    }

    private static void requireGet(String method) {
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            throw new ApiException(405, "method_not_allowed", "Only GET is allowed here");
        }
    }

    private static ApiException notFound() {
        return new ApiException(404, "not_found", "Unknown endpoint");
    }

    private void checkRateLimit(HttpExchange ex) {
        if (requestsPerMinute <= 0) return;
        String ip = clientKey(ex);
        long now = System.currentTimeMillis();
        long[] w = rateWindows.compute(ip, (k, v) -> {
            if (v == null || now - v[0] >= 60_000) return new long[] {now, 1};
            v[1]++;
            return v;
        });
        if (w[1] > requestsPerMinute) {
            long retry = Math.max(1, (60_000 - (now - w[0])) / 1000);
            ex.getResponseHeaders().set("Retry-After", String.valueOf(retry));
            throw new ApiException(429, "rate_limited", "Too many requests; retry in " + retry + "s");
        }
        if (rateWindows.size() > 10_000 && requestCount.get() % 500 == 0) {
            rateWindows.entrySet().removeIf(e -> now - e.getValue()[0] >= 60_000);
        }
        if (rateWindows.size() > MAX_RATE_ENTRIES) {
            rateWindows.clear(); // bounded memory under an address-rotation flood
        }
    }

    /**
     * Rate-limit key for the caller: the socket address, or the X-Forwarded-For client when the request comes from a
     * proxy listed in api.rate-limit.trusted-proxies. IPv6 addresses are grouped by /64 (one subscriber).
     */
    private String clientKey(HttpExchange ex) {
        String ip = ex.getRemoteAddress() != null && ex.getRemoteAddress().getAddress() != null
            ? ex.getRemoteAddress().getAddress().getHostAddress() : "unknown";
        if (trustedProxies.contains(ip)) {
            String xff = ex.getRequestHeaders().getFirst("X-Forwarded-For");
            if (xff != null) {
                String[] hops = xff.split(",");
                for (int i = hops.length - 1; i >= 0; i--) {
                    String hop = hops[i].trim();
                    if (!hop.isEmpty() && !trustedProxies.contains(hop)) {
                        ip = hop;
                        break;
                    }
                }
            }
        }
        if (ip.indexOf(':') >= 0) {
            String[] groups = ip.split(":", -1);
            if (groups.length >= 4) return String.join(":", groups[0], groups[1], groups[2], groups[3]) + "::/64";
        }
        return ip.length() > 64 ? ip.substring(0, 64) : ip;
    }

    private void applyCors(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin == null || allowedOrigins.isEmpty()) return;
        if (allowedOrigins.contains("*")) {
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        } else if (allowedOrigins.contains(origin)) {
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
            ex.getResponseHeaders().add("Vary", "Origin");
        }
        ex.getResponseHeaders().set("Access-Control-Expose-Headers", "ETag, Retry-After");
    }

    private interface BodySupplier {
        Object get();
    }

    /** Serves a GET response from a short-lived cache (api.cache-seconds), with ETag revalidation. */
    private void cached(HttpExchange ex, String key, BodySupplier supplier) throws IOException {
        long now = System.currentTimeMillis();
        CachedBody c = responseCache.get(key);
        if (c == null || c.expiresAt() < now) {
            byte[] body = gson.toJson(supplier.get()).getBytes(StandardCharsets.UTF_8);
            c = new CachedBody(now + cacheMillis, body, etag(body));
            if (cacheMillis > 0) {
                trimCache(now);
                responseCache.put(key, c);
            }
        }
        sendBytes(ex, 200, c.body(), c.etag(), true);
    }

    /** Drops expired responses and keeps the cache within MAX_CACHE_ENTRIES and MAX_CACHE_BYTES. */
    private void trimCache(long now) {
        if (responseCache.size() < 50) return;
        responseCache.values().removeIf(c -> c.expiresAt() < now);
        long bytes = 0;
        for (CachedBody c : responseCache.values()) bytes += c.body().length;
        if (responseCache.size() >= MAX_CACHE_ENTRIES || bytes > MAX_CACHE_BYTES) {
            responseCache.clear();
        }
    }

    private void send(HttpExchange ex, int status, Object body, boolean withEtag) throws IOException {
        byte[] bytes = gson.toJson(body).getBytes(StandardCharsets.UTF_8);
        sendBytes(ex, status, bytes, withEtag ? etag(bytes) : null, false);
    }

    private void sendError(HttpExchange ex, int status, String code, String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code);
        err.put("message", message);
        try {
            sendBytes(ex, status, gson.toJson(Map.of("error", err)).getBytes(StandardCharsets.UTF_8), null, false);
        } catch (IOException ignored) {
            // client went away
        }
    }

    private void sendBytes(HttpExchange ex, int status, byte[] body, String etag, boolean cacheable) throws IOException {
        var h = ex.getResponseHeaders();
        h.set("Content-Type", "application/json; charset=utf-8");
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Cache-Control", cacheable && cacheMillis > 0 ? "private, max-age=" + (cacheMillis / 1000) : "no-store");
        if (etag != null) {
            h.set("ETag", etag);
            String inm = ex.getRequestHeaders().getFirst("If-None-Match");
            if (status == 200 && etag.equals(inm)) {
                ex.sendResponseHeaders(304, -1);
                return;
            }
        }
        boolean head = "HEAD".equalsIgnoreCase(ex.getRequestMethod());
        String ae = ex.getRequestHeaders().getFirst("Accept-Encoding");
        if (!head && body.length > 1024 && ae != null && ae.toLowerCase(Locale.ROOT).contains("gzip")) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(body.length / 4);
            try (GZIPOutputStream gz = new GZIPOutputStream(bos)) {
                gz.write(body);
            }
            body = bos.toByteArray();
            h.set("Content-Encoding", "gzip");
            h.add("Vary", "Accept-Encoding");
        }
        if (head) {
            ex.sendResponseHeaders(status, -1);
            return;
        }
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }

    private static String etag(byte[] body) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(body);
            return "\"" + HexFormat.of().formatHex(d, 0, 12) + "\"";
        } catch (Exception e) {
            return null;
        }
    }

    private boolean readEnabledFlag(HttpExchange ex) throws IOException {
        byte[] raw;
        try (InputStream in = ex.getRequestBody()) {
            raw = in.readNBytes(4096);
        }
        try {
            JsonElement el = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (el.isJsonObject()) {
                JsonObject o = el.getAsJsonObject();
                if (o.has("enabled") && o.get("enabled").isJsonPrimitive() && o.get("enabled").getAsJsonPrimitive().isBoolean()) {
                    return o.get("enabled").getAsBoolean();
                }
            }
        } catch (Exception ignored) {
            // reported below
        }
        throw new ApiException(400, "bad_request", "Body must be JSON: {\"enabled\": true|false}");
    }

    private static List<String> segments(String path) {
        List<String> out = new ArrayList<>();
        for (String s : path.split("/")) {
            if (!s.isEmpty()) out.add(decode(s.replace("+", "%2B")));
        }
        return out;
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String pair : raw.split("&")) {
            int i = pair.indexOf('=');
            String k = decode(i < 0 ? pair : pair.substring(0, i));
            String v = i < 0 ? "" : decode(pair.substring(i + 1));
            out.putIfAbsent(k, v);
        }
        return out;
    }

    private static String decode(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "bad_encoding", "Malformed percent-encoding in the URL");
        }
    }

    private static int parseInt(String s, int def) {
        if (s == null) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new ApiException(400, "bad_request", "'" + s + "' is not a number");
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
