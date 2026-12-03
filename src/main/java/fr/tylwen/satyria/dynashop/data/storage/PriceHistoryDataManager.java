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
package fr.tylwen.satyria.dynashop.data.storage;

import fr.tylwen.satyria.dynashop.system.chart.PriceHistory;
import fr.tylwen.satyria.dynashop.system.chart.PriceHistory.PriceDataPoint;

import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * Price history for the FLATFILE backend, stored in <b>one</b> compressed file: {@code data/history.json.gz}.
 * <p>
 * Earlier versions wrote one JSON file per shop item ({@code data/history/<shop>/<item>.json}): about 1,800 files
 * on a typical server, every one rewritten every two minutes and on every transaction. This manager:
 * <ul>
 *   <li>keeps everything in memory and writes a single gzip file;</li>
 *   <li>only writes when something changed (dirty flag);</li>
 *   <li>writes atomically (temp file + move), so a crash never leaves a half-written file;</li>
 *   <li>migrates the legacy per-item folder automatically on first load, then removes it.</li>
 * </ul>
 * File layout (version 2):
 * <pre>{"version":2,"items":{"shop:item":[[epochSec,openBuy,closeBuy,highBuy,lowBuy,openSell,closeSell,highSell,lowSell,volume],...]}}</pre>
 */
public class PriceHistoryDataManager {

    public static final String FILE_NAME = "history.json.gz";
    private static final String LEGACY_FOLDER = "history";
    private static final int FORMAT_VERSION = 2;
    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final File dataFolder;
    private final File file;
    private final Logger logger;
    private final Map<String, PriceHistory> historyCache = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean(false);
    private final Object writeLock = new Object();

    /**
     * @param dataFolder the plugin's {@code data/} folder
     */
    public PriceHistoryDataManager(File dataFolder, Logger logger) {
        this.dataFolder = dataFolder;
        this.file = new File(dataFolder, FILE_NAME);
        this.logger = logger;
        if (!dataFolder.exists()) {
            dataFolder.mkdirs();
        }
    }

    // ------------------------------------------------------------------ load / save

    /**
     * Loads the history file. If it exists but cannot be read (corrupt or truncated), it is renamed to
     * {@code history.json.gz.corrupt-<timestamp>} so it is never overwritten, and history starts empty.
     */
    public void load() {
        synchronized (writeLock) {
            historyCache.clear();
            if (file.exists()) {
                try {
                    historyCache.putAll(readFile(file));
                } catch (Exception e) {
                    File kept = quarantine(file);
                    logger.log(Level.SEVERE, "Could not read " + file.getName() + " (" + e + "). "
                        + (kept != null ? "It was renamed to " + kept.getName() + " and kept; " : "")
                        + "price history starts empty.");
                }
            }
            migrateLegacyFolder();
            dirty.set(false);
        }
    }

    /** Renames an unreadable file out of the way. Returns the new file, or null if it could not be renamed. */
    private File quarantine(File f) {
        File target = new File(f.getParentFile(), f.getName() + ".corrupt-" + LocalDateTime.now().format(STAMP));
        try {
            Files.move(f.toPath(), target.toPath());
            return target;
        } catch (IOException e) {
            return JsonStorage.backupCorrupt(f);
        }
    }

    /** Reads a history file into a new map. Throws if the file is unreadable, so nothing is half-loaded. */
    private static Map<String, PriceHistory> readFile(File source) throws IOException {
        Map<String, PriceHistory> result = new HashMap<>();
        try (Reader reader = new InputStreamReader(new GZIPInputStream(new BufferedInputStream(Files.newInputStream(source.toPath())), 1 << 16), StandardCharsets.UTF_8);
             JsonReader in = new JsonReader(reader)) {
            in.beginObject();
            while (in.hasNext()) {
                String name = in.nextName();
                if (!"items".equals(name)) {
                    in.skipValue();
                    continue;
                }
                in.beginObject();
                while (in.hasNext()) {
                    String key = in.nextName();
                    int sep = key.indexOf(':');
                    if (sep <= 0) {
                        in.skipValue();
                        continue;
                    }
                    List<PriceDataPoint> points = new ArrayList<>();
                    in.beginArray();
                    while (in.hasNext()) {
                        double[] v = new double[10];
                        in.beginArray();
                        int i = 0;
                        while (in.hasNext()) {
                            double d = in.peek() == JsonToken.NULL ? skipNull(in) : in.nextDouble();
                            if (i < v.length) v[i] = d;
                            i++;
                        }
                        in.endArray();
                        points.add(new PriceDataPoint(
                            LocalDateTime.ofEpochSecond((long) v[0], 0, offsetAt((long) v[0])),
                            v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9]));
                    }
                    in.endArray();
                    PriceHistory history = new PriceHistory(key.substring(0, sep), key.substring(sep + 1));
                    history.setDataPoints(points);
                    result.put(key, history);
                }
                in.endObject();
            }
            in.endObject();
            if (in.peek() != JsonToken.END_DOCUMENT) {
                throw new IOException("Unexpected data after the end of " + source.getName());
            }
        }
        return result;
    }

    private static double skipNull(JsonReader in) throws IOException {
        in.nextNull();
        return 0;
    }

    private static ZoneOffset offsetAt(long epochSecond) {
        return ZONE.getRules().getOffset(java.time.Instant.ofEpochSecond(epochSecond));
    }

    private static long toEpoch(LocalDateTime time) {
        return time.atZone(ZONE).toEpochSecond();
    }

    /**
     * Imports {@code data/history/<shop>/<item>.json} (pre-2.0 layout) into the single file, writes it, reads it
     * back and compares every item's point count, and only then deletes the legacy folder. If any legacy file could
     * not be read, or the check fails, the legacy folder is kept untouched.
     */
    private void migrateLegacyFolder() {
        File legacy = new File(dataFolder, LEGACY_FOLDER);
        if (!legacy.isDirectory()) {
            return;
        }
        File[] shopFolders = legacy.listFiles(File::isDirectory);
        if (shopFolders == null) {
            logger.warning("Could not list legacy history folder " + legacy.getPath() + "; it was left untouched.");
            return;
        }
        int imported = 0;
        int files = 0;
        int failed = 0;
        Type type = new TypeToken<List<PriceDataPoint>>(){}.getType();
        for (File shopFolder : shopFolders) {
            File[] itemFiles = shopFolder.listFiles(f -> f.isFile() && f.getName().endsWith(".json"));
            if (itemFiles == null) {
                failed++;
                continue;
            }
            for (File itemFile : itemFiles) {
                files++;
                String shopId = shopFolder.getName();
                String itemId = itemFile.getName().substring(0, itemFile.getName().length() - 5);
                String key = shopId + ":" + itemId;
                if (historyCache.containsKey(key)) continue; // already imported earlier: the new file wins
                try {
                    List<PriceDataPoint> points = JsonStorage.loadFromFile(itemFile, type, new ArrayList<>());
                    points.removeIf(p -> p == null || p.getTimestamp() == null);
                    points.sort(Comparator.comparing(PriceDataPoint::getTimestamp));
                    if (points.isEmpty()) continue;
                    PriceHistory history = new PriceHistory(shopId, itemId);
                    history.setDataPoints(points);
                    historyCache.put(key, history);
                    imported++;
                } catch (Exception e) {
                    failed++;
                    logger.warning("Could not read legacy history file " + itemFile.getPath() + ": " + e.getMessage());
                }
            }
        }

        logger.info("Migrating price history: " + files + " legacy file(s) -> " + FILE_NAME
            + " (" + imported + " imported, " + failed + " unreadable)");
        try {
            if (imported > 0 || !file.exists()) {
                writeFile();
            }
            Map<String, PriceHistory> readBack = readFile(file);
            for (Map.Entry<String, PriceHistory> e : historyCache.entrySet()) {
                int expected = countValid(e.getValue().getDataPoints());
                if (expected == 0) continue;
                PriceHistory got = readBack.get(e.getKey());
                if (got == null || got.getDataPoints().size() != expected) {
                    logger.warning("History verification failed for " + e.getKey() + "; legacy folder kept at " + legacy.getPath());
                    return;
                }
            }
            if (failed > 0) {
                logger.warning(failed + " legacy history file(s) could not be read. The legacy folder was kept at "
                    + legacy.getPath() + "; fix or delete those files, then restart to finish the migration.");
                return;
            }
            deleteRecursively(legacy.toPath());
            logger.info("Legacy history folder removed. Price history now lives in data/" + FILE_NAME);
        } catch (IOException e) {
            logger.log(Level.SEVERE, "History migration failed; legacy folder kept at " + legacy.getPath(), e);
        }
    }

    private static int countValid(List<PriceDataPoint> points) {
        int n = 0;
        for (PriceDataPoint p : points) {
            if (p != null && p.getTimestamp() != null) n++;
        }
        return n;
    }

    private static void deleteRecursively(Path root) throws IOException {
        try (var walk = Files.walk(root)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        }
    }

    /**
     * Writes the history file if anything changed since the last save. Safe to call from any thread: a call made
     * while another save is running waits for it, then writes whatever changed meanwhile.
     */
    public void save() {
        synchronized (writeLock) {
            if (!dirty.getAndSet(false)) {
                return;
            }
            try {
                writeFile();
            } catch (IOException | RuntimeException e) {
                dirty.set(true); // retry on the next save
                logger.log(Level.SEVERE, "Could not save " + FILE_NAME, e);
            }
        }
    }

    private void writeFile() throws IOException {
        synchronized (writeLock) {
            JsonStorage.writeAtomically(file, raw -> {
                FastGzip gzip = new FastGzip(raw);
                Writer w = new OutputStreamWriter(gzip, StandardCharsets.UTF_8);
                JsonWriter out = new JsonWriter(w);
                out.beginObject();
                out.name("version").value(FORMAT_VERSION);
                out.name("items").beginObject();
                for (Map.Entry<String, PriceHistory> entry : historyCache.entrySet()) {
                    List<PriceDataPoint> points = entry.getValue().getDataPoints(); // synchronized copy
                    if (points.isEmpty()) continue;
                    out.name(entry.getKey()).beginArray();
                    for (PriceDataPoint p : points) {
                        if (p == null || p.getTimestamp() == null) continue;
                        out.beginArray();
                        out.value(toEpoch(p.getTimestamp()));
                        out.value(round(p.getOpenBuyPrice()));
                        out.value(round(p.getCloseBuyPrice()));
                        out.value(round(p.getHighBuyPrice()));
                        out.value(round(p.getLowBuyPrice()));
                        out.value(round(p.getOpenSellPrice()));
                        out.value(round(p.getCloseSellPrice()));
                        out.value(round(p.getHighSellPrice()));
                        out.value(round(p.getLowSellPrice()));
                        out.value(round(p.getVolume()));
                        out.endArray();
                    }
                    out.endArray();
                }
                out.endObject();
                out.endObject();
                out.flush();
                gzip.finishAndRelease(); // writes the gzip trailer without closing the file stream
            });
        }
    }

    /** Gzip at the fastest level (the file is rewritten often; size difference is small for this data). */
    private static final class FastGzip extends GZIPOutputStream {
        FastGzip(java.io.OutputStream out) throws IOException {
            super(out, 1 << 16);
            def.setLevel(Deflater.BEST_SPEED);
        }

        void finishAndRelease() throws IOException {
            try {
                finish();
            } finally {
                def.end();
            }
        }
    }

    /** Keeps 6 significant digits for small prices and 4 decimals otherwise, which keeps the file small. */
    private static double round(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return 0;
        double abs = Math.abs(value);
        if (abs != 0 && abs < 1) {
            return new java.math.BigDecimal(value).round(new java.math.MathContext(6)).doubleValue();
        }
        return Math.round(value * 10_000d) / 10_000d;
    }

    // ------------------------------------------------------------------ access

    /** Returns (creating if needed) the in-memory history of an item. Use only to record data. */
    public PriceHistory getPriceHistory(String shopId, String itemId) {
        return historyCache.computeIfAbsent(getHistoryKey(shopId, itemId), k -> new PriceHistory(shopId, itemId));
    }

    /** Returns the history only if it exists, without creating an empty one. */
    public PriceHistory findPriceHistory(String shopId, String itemId) {
        return historyCache.get(getHistoryKey(shopId, itemId));
    }

    public Map<String, PriceHistory> getAll() {
        return new HashMap<>(historyCache);
    }

    /** Must be called after any change to a {@link PriceHistory} obtained from this manager. */
    public void markDirty() {
        dirty.set(true);
    }

    public void purgeOldHistory(int daysToKeep) {
        purgeOldData(LocalDateTime.now().minusDays(daysToKeep));
    }

    public void purgeOldData(LocalDateTime cutoff) {
        boolean changed = false;
        for (Map.Entry<String, PriceHistory> entry : historyCache.entrySet()) {
            PriceHistory history = entry.getValue();
            synchronized (history) { // same lock as the writers (savePriceDataPoint)
                List<PriceDataPoint> points = history.getDataPoints();
                List<PriceDataPoint> kept = new ArrayList<>(points.size());
                for (PriceDataPoint p : points) {
                    if (p != null && p.getTimestamp() != null && p.getTimestamp().isAfter(cutoff)) kept.add(p);
                }
                if (kept.size() < points.size()) {
                    history.setDataPoints(kept);
                    changed = true;
                }
                if (kept.isEmpty()) {
                    historyCache.remove(entry.getKey(), history);
                }
            }
        }
        if (changed) {
            markDirty();
        }
    }

    /** Drops the history of one item (e.g. when its dynamic pricing is disabled). */
    public void remove(String shopId, String itemId) {
        if (historyCache.remove(getHistoryKey(shopId, itemId)) != null) {
            markDirty();
        }
    }

    private static String getHistoryKey(String shopId, String itemId) {
        return shopId + ":" + itemId;
    }
}
