package org.openstreetmap.josm.plugins.blocklayout;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Persistent stdio JSON-RPC client for {@code ofmp-engine/bridge-daemon.mjs}.
 * Keeps template packs pre-decoded in memory for ~50–80 ms interactive generation inside JOSM.
 */
public final class OfmpBridgeClient {

    public record RoadConstraint(List<LayoutGeometry.Point> points, double widthM, boolean deadEnd) {}

    public record ParcelInput(
            String style,
            List<LayoutGeometry.Point> ring,
            List<RoadConstraint> roads,
            List<List<LayoutGeometry.Point>> existingBuildings) {}

    public record Request(
            String defaultStyle,
            long seed,
            double setback,
            double roadClearance,
            boolean allowSplit,
            String buildingTag,
            String heightMode,
            int minLevels,
            int maxLevels,
            double floorHeightM,
            double handshakeExpand,
            List<ParcelInput> parcels) {

        public Request(
                String defaultStyle,
                long seed,
                double setback,
                double roadClearance,
                boolean allowSplit,
                String buildingTag,
                List<ParcelInput> parcels) {
            this(defaultStyle, seed, setback, roadClearance, allowSplit, buildingTag,
                    "auto", 5, 8, 3.1, 0.22, parcels);
        }
    }

    public record GeneratedBuilding(
            List<LayoutGeometry.Point> ring,
            Map<String, String> tags,
            String style) {}

    public record Result(
            List<GeneratedBuilding> buildings,
            List<String> styles,
            int skippedParcels) {}

    private static final OfmpBridgeClient INSTANCE = new OfmpBridgeClient();
    private static final long TIMEOUT_SECONDS = 20L;

    private final AtomicLong nextId = new AtomicLong(1);
    private final ExecutorService ioPool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ofmp-bridge-io");
        t.setDaemon(true);
        return t;
    });

    private Process process;
    private BufferedWriter stdin;
    private BufferedReader stdout;

    private OfmpBridgeClient() {
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown, "ofmp-bridge-shutdown"));
    }

    public static OfmpBridgeClient getInstance() {
        return INSTANCE;
    }

    public synchronized Result generate(Request req) {
        if (req == null || req.parcels() == null || req.parcels().isEmpty()) {
            return new Result(List.of(), List.of(), 0);
        }
        long id = nextId.getAndIncrement();
        String payload = serializeRequest(id, req);

        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                ensureStarted();
                stdin.write(payload);
                stdin.write('\n');
                stdin.flush();

                BufferedReader readerRef = stdout;
                Future<String> lineFuture = ioPool.submit(readerRef::readLine);
                String line;
                try {
                    line = lineFuture.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (TimeoutException te) {
                    lineFuture.cancel(true);
                    killProcess();
                    throw new IllegalStateException("OFMP 建筑引擎计算超时（>" + TIMEOUT_SECONDS + "秒），请缩小所选地块范围后重试。");
                } catch (ExecutionException ee) {
                    killProcess();
                    throw new IOException(ee.getCause() == null ? ee.getMessage() : ee.getCause().getMessage(), ee);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    killProcess();
                    throw new IllegalStateException("建筑肌理生成已取消。");
                }

                if (line == null) {
                    killProcess();
                    if (attempt == 0) continue;
                    throw new IllegalStateException("OFMP 建筑引擎进程意外退出。");
                }
                return parseResult(line);
            } catch (IOException ex) {
                killProcess();
                if (attempt == 1) {
                    throw new IllegalStateException("无法调用本地 OFMP 建筑引擎：" + ex.getMessage(), ex);
                }
            }
        }
        throw new IllegalStateException("无法连接本地 OFMP 建筑引擎。");
    }

    public synchronized void shutdown() {
        killProcess();
    }

    private void ensureStarted() throws IOException {
        if (process != null && process.isAlive() && stdin != null && stdout != null) {
            return;
        }
        killProcess();
        Path script = locateBridgeScript();
        String nodeExe = locateNodeExecutable();
        ProcessBuilder pb = new ProcessBuilder(nodeExe, script.toAbsolutePath().toString());
        pb.directory(script.getParent().toFile());
        Process started = pb.start();
        stdin = new BufferedWriter(new OutputStreamWriter(started.getOutputStream(), StandardCharsets.UTF_8));
        stdout = new BufferedReader(new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8));
        process = started;

        Thread errDrain = new Thread(() -> {
            try (BufferedReader err = new BufferedReader(
                    new InputStreamReader(started.getErrorStream(), StandardCharsets.UTF_8))) {
                while (err.readLine() != null) {
                    // Drain stderr so the child pipe never blocks
                }
            } catch (IOException ignored) {
                // Stream closed on process exit
            }
        }, "ofmp-bridge-stderr");
        errDrain.setDaemon(true);
        errDrain.start();
    }

    private void killProcess() {
        if (stdin != null) {
            try { stdin.close(); } catch (IOException ignored) {}
            stdin = null;
        }
        if (stdout != null) {
            try { stdout.close(); } catch (IOException ignored) {}
            stdout = null;
        }
        if (process != null) {
            process.destroyForcibly();
            process = null;
        }
    }

    static Path locateBridgeScript() {
        List<Path> candidates = new ArrayList<>();
        String prop = System.getProperty("blocklayout.ofmpBridgeScript");
        if (prop != null && !prop.isBlank()) {
            candidates.add(Path.of(prop.trim()));
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            candidates.add(Path.of(appData, "JOSM", "plugins", "ofmp-engine", "bridge-daemon.mjs"));
        }
        String home = System.getProperty("user.home");
        if (home != null && !home.isBlank()) {
            candidates.add(Path.of(home, ".config", "JOSM", "plugins", "ofmp-engine", "bridge-daemon.mjs"));
            candidates.add(Path.of(home, "Library", "Application Support", "JOSM", "plugins", "ofmp-engine", "bridge-daemon.mjs"));
        }
        candidates.add(Path.of("ofmp-engine", "bridge-daemon.mjs"));
        try {
            File codeSource = new File(OfmpBridgeClient.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path jarDir = codeSource.isFile() ? codeSource.toPath().getParent() : codeSource.toPath();
            if (jarDir != null) {
                candidates.add(jarDir.resolve("ofmp-engine").resolve("bridge-daemon.mjs"));
                if (jarDir.getParent() != null) {
                    candidates.add(jarDir.getParent().resolve("ofmp-engine").resolve("bridge-daemon.mjs"));
                }
            }
        } catch (Exception ignored) {
            // Fall through to checked candidates
        }

        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("未找到 ofmp-engine/bridge-daemon.mjs；请确认插件目录中已包含 ofmp-engine 文件夹。");
    }

    private static String locateNodeExecutable() {
        String prop = System.getProperty("blocklayout.nodeExecutable");
        if (prop != null && !prop.isBlank() && Files.isRegularFile(Path.of(prop.trim()))) {
            return prop.trim();
        }
        List<Path> standard = List.of(
                Path.of("C:\\Program Files\\nodejs\\node.exe"),
                Path.of("/usr/local/bin/node"),
                Path.of("/opt/homebrew/bin/node"),
                Path.of("/usr/bin/node"));
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            for (String entry : pathEnv.split(File.pathSeparator)) {
                if (entry == null || entry.isBlank()) continue;
                Path candidate = Path.of(entry.trim(), win ? "node.exe" : "node");
                if (Files.isRegularFile(candidate)) {
                    return candidate.toAbsolutePath().toString();
                }
            }
        }
        for (Path p : standard) {
            if (Files.isRegularFile(p)) {
                return p.toAbsolutePath().toString();
            }
        }
        return "node";
    }

    static String serializeRequest(long id, Request req) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\"id\":").append(id)
          .append(",\"style\":").append(jsonString(req.defaultStyle()))
          .append(",\"seed\":").append(req.seed())
          .append(",\"setback\":").append(fmt(req.setback()))
          .append(",\"roadClearance\":").append(fmt(req.roadClearance()))
          .append(",\"allowSplit\":").append(req.allowSplit())
          .append(",\"buildingTag\":").append(jsonString(req.buildingTag()))
          .append(",\"heightMode\":").append(jsonString(req.heightMode() == null ? "auto" : req.heightMode()))
          .append(",\"minLevels\":").append(req.minLevels())
          .append(",\"maxLevels\":").append(req.maxLevels())
          .append(",\"floorHeightM\":").append(fmt(req.floorHeightM()))
          .append(",\"handshakeExpand\":").append(fmt(req.handshakeExpand()))
          .append(",\"parcels\":[");

        List<ParcelInput> parcels = req.parcels();
        for (int i = 0; i < parcels.size(); i++) {
            if (i > 0) sb.append(',');
            ParcelInput p = parcels.get(i);
            sb.append("{\"style\":").append(jsonString(p.style()))
              .append(",\"ring\":");
            appendPoints(sb, p.ring());
            sb.append(",\"roads\":[");
            List<RoadConstraint> roads = p.roads() == null ? List.of() : p.roads();
            for (int r = 0; r < roads.size(); r++) {
                if (r > 0) sb.append(',');
                RoadConstraint rc = roads.get(r);
                sb.append("{\"points\":");
                appendPoints(sb, rc.points());
                sb.append(",\"widthM\":").append(fmt(rc.widthM()))
                  .append(",\"deadEnd\":").append(rc.deadEnd()).append('}');
            }
            sb.append("],\"existingBuildings\":[");
            List<List<LayoutGeometry.Point>> obs = p.existingBuildings() == null ? List.of() : p.existingBuildings();
            for (int b = 0; b < obs.size(); b++) {
                if (b > 0) sb.append(',');
                appendPoints(sb, obs.get(b));
            }
            sb.append("]}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendPoints(StringBuilder sb, List<LayoutGeometry.Point> pts) {
        sb.append('[');
        if (pts != null) {
            for (int i = 0; i < pts.size(); i++) {
                if (i > 0) sb.append(',');
                LayoutGeometry.Point pt = pts.get(i);
                sb.append("{\"x\":").append(fmt(pt.x())).append(",\"y\":").append(fmt(pt.y())).append('}');
            }
        }
        sb.append(']');
    }

    private static String fmt(double v) {
        if (!Double.isFinite(v)) return "0";
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static String jsonString(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    static Result parseResult(String jsonLine) {
        Object parsed = new MiniJson(jsonLine).parseValue();
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IllegalStateException("OFMP 引擎返回格式无效。");
        }
        Object okObj = root.get("ok");
        if (!Boolean.TRUE.equals(okObj)) {
            Object err = root.get("error");
            throw new IllegalStateException(err == null ? "OFMP 建筑生成失败。" : String.valueOf(err));
        }

        List<GeneratedBuilding> buildings = new ArrayList<>();
        Object rawList = root.get("buildings");
        if (rawList instanceof List<?> bList) {
            for (Object item : bList) {
                if (!(item instanceof Map<?, ?> bm)) continue;
                List<LayoutGeometry.Point> ring = new ArrayList<>();
                Object ringObj = bm.get("ring");
                if (ringObj instanceof List<?> rList) {
                    for (Object ptObj : rList) {
                        if (ptObj instanceof Map<?, ?> pm) {
                            double x = asDouble(pm.get("x"));
                            double y = asDouble(pm.get("y"));
                            ring.add(new LayoutGeometry.Point(x, y));
                        }
                    }
                }
                if (ring.size() < 3) continue;
                Map<String, String> tags = new LinkedHashMap<>();
                Object tagsObj = bm.get("tags");
                if (tagsObj instanceof Map<?, ?> tm) {
                    for (Map.Entry<?, ?> entry : ((Map<Object, Object>) tm).entrySet()) {
                        if (entry.getKey() != null && entry.getValue() != null) {
                            tags.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                        }
                    }
                }
                String style = bm.get("style") == null ? "china" : String.valueOf(bm.get("style"));
                buildings.add(new GeneratedBuilding(List.copyOf(ring), Map.copyOf(tags), style));
            }
        }

        List<String> styles = new ArrayList<>();
        if (root.get("styles") instanceof List<?> sList) {
            for (Object s : sList) {
                if (s != null) styles.add(String.valueOf(s));
            }
        }
        int skipped = (int) Math.round(asDouble(root.get("skippedParcels")));
        return new Result(List.copyOf(buildings), List.copyOf(styles), skipped);
    }

    private static double asDouble(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        if (o != null) {
            try { return Double.parseDouble(String.valueOf(o)); } catch (NumberFormatException ignored) {}
        }
        return 0.0;
    }

    /** Minimal, zero-dependency RFC 8259 JSON parser for bridge responses. */
    private static final class MiniJson {
        private final String s;
        private int pos;

        MiniJson(String s) {
            this.s = s == null ? "" : s;
        }

        Object parseValue() {
            skipWs();
            if (pos >= s.length()) throw new IllegalStateException("Unexpected end of JSON");
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (pos < s.length()) {
                skipWs();
                String key = parseString();
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') throw new IllegalStateException("Expected ':'");
                pos++;
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ',') {
                    pos++;
                } else if (pos < s.length() && s.charAt(pos) == '}') {
                    pos++;
                    return map;
                } else {
                    throw new IllegalStateException("Expected ',' or '}'");
                }
            }
            throw new IllegalStateException("Unterminated JSON object");
        }

        private List<Object> parseArray() {
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (pos < s.length()) {
                list.add(parseValue());
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ',') {
                    pos++;
                } else if (pos < s.length() && s.charAt(pos) == ']') {
                    pos++;
                    return list;
                } else {
                    throw new IllegalStateException("Expected ',' or ']'");
                }
            }
            throw new IllegalStateException("Unterminated JSON array");
        }

        private String parseString() {
            if (s.charAt(pos) != '"') throw new IllegalStateException("Expected '\"'");
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\' && pos < s.length()) {
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 <= s.length()) {
                                sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                                pos += 4;
                            }
                        }
                        default -> sb.append(esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalStateException("Unterminated string");
        }

        private Boolean parseBoolean() {
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            throw new IllegalStateException("Invalid boolean");
        }

        private Object parseNull() {
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            throw new IllegalStateException("Invalid null");
        }

        private Double parseNumber() {
            int start = pos;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            return Double.parseDouble(s.substring(start, pos));
        }

        private void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }
    }
}
