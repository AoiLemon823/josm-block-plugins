package org.openstreetmap.josm.plugins.blocklayout;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Verifies CN-2023 / OSM land-use style matching, realistic height/levels inference,
 * Cantonese urban-village ("握手楼") collision-free footprint expansion, and live Node.js bridge performance.
 */
public final class OfmpBridgeTest {
    public static void main(String[] args) {
        // 1. CN-2023 & OSM landuse auto-matching (including 0703/城中村 & 老街)
        if (OfmpStyleMatcher.resolve(Map.of("blockfill:class", "0902"), OfmpStyleMatcher.Style.CHINA, true)
                != OfmpStyleMatcher.Style.OFFICE) {
            throw new AssertionError("0902 business/finance must map to OFFICE");
        }
        if (OfmpStyleMatcher.resolve(Map.of("blockfill:class", "0901"), OfmpStyleMatcher.Style.JAPAN, true)
                != OfmpStyleMatcher.Style.COMMERCIAL) {
            throw new AssertionError("0901 commercial must map to COMMERCIAL");
        }
        if (OfmpStyleMatcher.resolve(Map.of("blockfill:class", "1001"), OfmpStyleMatcher.Style.CHINA, true)
                != OfmpStyleMatcher.Style.INDUSTRIAL) {
            throw new AssertionError("1001 industrial must map to INDUSTRIAL");
        }
        if (OfmpStyleMatcher.resolve(Map.of("blockfill:class", "0701"), OfmpStyleMatcher.Style.URBAN_VILLAGE, true)
                != OfmpStyleMatcher.Style.URBAN_VILLAGE) {
            throw new AssertionError("0701 residential must preserve user's selected URBAN_VILLAGE residential flavor");
        }
        if (OfmpStyleMatcher.resolve(Map.of("blockfill:class", "0703"), OfmpStyleMatcher.Style.CHINA, true)
                != OfmpStyleMatcher.Style.URBAN_VILLAGE) {
            throw new AssertionError("0703 rural homestead / urban-village code must auto-match URBAN_VILLAGE");
        }
        if (OfmpStyleMatcher.resolve(Map.of("landuse", "residential", "name", "棠下城中村片区"), OfmpStyleMatcher.Style.CHINA, true)
                != OfmpStyleMatcher.Style.URBAN_VILLAGE) {
            throw new AssertionError("Named 城中村 parcel must auto-match URBAN_VILLAGE");
        }
        if (OfmpStyleMatcher.resolve(Map.of("landuse", "commercial", "name", "南滨金融CBD中心"), OfmpStyleMatcher.Style.CHINA, true)
                != OfmpStyleMatcher.Style.OFFICE) {
            throw new AssertionError("CBD commercial parcel must map to OFFICE");
        }
        if (OfmpStyleMatcher.resolve(Map.of("blockfill:class", "1001"), OfmpStyleMatcher.Style.JAPAN, false)
                != OfmpStyleMatcher.Style.JAPAN) {
            throw new AssertionError("Disabling autoMatch must keep explicit style");
        }

        // 2. Live persistent daemon round-trip, obstacle avoidance & mandatory height/levels tags
        List<LayoutGeometry.Point> resParcel = List.of(
                new LayoutGeometry.Point(0, 0),
                new LayoutGeometry.Point(150, 5),
                new LayoutGeometry.Point(145, 110),
                new LayoutGeometry.Point(5, 105));
        List<LayoutGeometry.Point> obstacle = List.of(
                new LayoutGeometry.Point(20, 20),
                new LayoutGeometry.Point(60, 20),
                new LayoutGeometry.Point(60, 55),
                new LayoutGeometry.Point(20, 55));
        List<LayoutGeometry.Point> officeParcel = List.of(
                new LayoutGeometry.Point(200, 0),
                new LayoutGeometry.Point(330, 0),
                new LayoutGeometry.Point(330, 95),
                new LayoutGeometry.Point(200, 95));

        OfmpBridgeClient.Request req1 = new OfmpBridgeClient.Request(
                "china",
                2026L,
                1.5,
                1.5,
                true,
                "auto",
                List.of(
                        new OfmpBridgeClient.ParcelInput("china", resParcel, List.of(), List.of(obstacle)),
                        new OfmpBridgeClient.ParcelInput("global-office", officeParcel, List.of(), List.of())));

        OfmpBridgeClient client = OfmpBridgeClient.getInstance();
        OfmpBridgeClient.Result r1 = client.generate(req1);
        if (r1.buildings().isEmpty()) {
            throw new AssertionError("Expected OFMP bridge to generate buildings across mixed parcels");
        }
        for (OfmpBridgeClient.GeneratedBuilding gb : r1.buildings()) {
            if (gb.ring().size() < 3) throw new AssertionError("Generated building ring needs >=3 vertices");
            assertValidBuildingTags(gb);
        }

        // Warm second call determinism check
        long t0 = System.nanoTime();
        OfmpBridgeClient.Result r2 = client.generate(req1);
        long warmMs = (System.nanoTime() - t0) / 1_000_000L;
        if (r2.buildings().size() != r1.buildings().size()) {
            throw new AssertionError("Same seed must produce deterministic building count");
        }

        // 3. Guangzhou Urban Village ("华南城中村/握手楼") vs plain Japan pack comparison
        List<LayoutGeometry.Point> villageParcel = List.of(
                new LayoutGeometry.Point(0, 0),
                new LayoutGeometry.Point(125, 0),
                new LayoutGeometry.Point(125, 92),
                new LayoutGeometry.Point(0, 92));

        OfmpBridgeClient.Result jpRes = client.generate(new OfmpBridgeClient.Request(
                "japan", 8808L, 0.8, 0.8, true, "auto",
                "auto", 5, 8, 3.1, 0.0,
                List.of(new OfmpBridgeClient.ParcelInput("japan", villageParcel, List.of(), List.of()))));

        OfmpBridgeClient.Result uvRes = client.generate(new OfmpBridgeClient.Request(
                "china-urban-village", 8808L, 0.8, 0.8, true, "auto",
                "auto", 5, 8, 3.1, 0.25,
                List.of(new OfmpBridgeClient.ParcelInput("china-urban-village", villageParcel, List.of(), List.of()))));

        if (uvRes.buildings().size() < 6) {
            throw new AssertionError("Urban village parcel should generate dense multi-plot buildings, got " + uvRes.buildings().size());
        }

        double jpArea = totalFootprintArea(jpRes.buildings());
        double uvArea = totalFootprintArea(uvRes.buildings());
        if (!(uvArea > jpArea * 1.08)) {
            throw new AssertionError("Handshake footprint expansion should noticeably boost urban-village coverage: jp="
                    + jpArea + " vs uv=" + uvArea);
        }

        Set<Integer> distinctVillageLevels = new HashSet<>();
        int sumLevels = 0;
        List<Area> uvAreas = new java.util.ArrayList<>();
        for (OfmpBridgeClient.GeneratedBuilding gb : uvRes.buildings()) {
            assertValidBuildingTags(gb);
            if (!"flat".equals(gb.tags().get("roof:shape"))) {
                throw new AssertionError("Cantonese urban village buildings must normalize roof:shape=flat, got " + gb.tags());
            }
            int lv = Integer.parseInt(gb.tags().get("building:levels"));
            distinctVillageLevels.add(lv);
            sumLevels += lv;
            uvAreas.add(ringToArea(gb.ring()));
        }
        double avgLv = (double) sumLevels / uvRes.buildings().size();
        if (distinctVillageLevels.size() < 3 || avgLv < 4.5 || avgLv > 9.0) {
            throw new AssertionError("Urban village levels should exhibit realistic 5-8F skewed variety: distinct="
                    + distinctVillageLevels + ", avg=" + avgLv);
        }
        for (int i = 0; i < uvAreas.size(); i++) {
            for (int j = i + 1; j < uvAreas.size(); j++) {
                Area inter = new Area(uvAreas.get(i));
                inter.intersect(uvAreas.get(j));
                if (!inter.isEmpty()) {
                    throw new AssertionError("Handshake expansion must NEVER cause overlapping buildings (pair " + i + "," + j + ")");
                }
            }
        }

        // 4. Custom manual level range & floor height mode
        OfmpBridgeClient.Result customRes = client.generate(new OfmpBridgeClient.Request(
                "china-urban-village", 8808L, 0.8, 0.8, true, "auto",
                "custom", 6, 9, 3.2, 0.20,
                List.of(new OfmpBridgeClient.ParcelInput("china-urban-village", villageParcel, List.of(), List.of()))));
        for (OfmpBridgeClient.GeneratedBuilding gb : customRes.buildings()) {
            int lv = Integer.parseInt(gb.tags().get("building:levels"));
            double h = Double.parseDouble(gb.tags().get("height"));
            if (lv < 6 || lv > 9) {
                throw new AssertionError("Custom height mode must clamp levels within [6,9], got " + lv);
            }
            if (Math.abs(h - lv * 3.2) > 0.15) {
                throw new AssertionError("Custom height mode must match levels * floorHeightM: lv=" + lv + ", height=" + h);
            }
        }

        // 5. Companion courtyard greenery around OFMP-generated buildings
        List<LayoutGeometry.Footprint> ofmpObstacles = r1.buildings().stream()
                .map(gb -> new LayoutGeometry.Footprint(gb.ring()))
                .toList();
        GreeneryGeometry.Settings gs = new GreeneryGeometry.Settings(true, 9.0, true, 14.0, false, 5.0, 1.5, 1.2, 2026L);
        GreeneryGeometry.Result greenRes = GreeneryGeometry.layout(
                List.of(new LayoutGeometry.Parcel(resParcel), new LayoutGeometry.Parcel(officeParcel)),
                ofmpObstacles,
                List.of(),
                gs);
        if (greenRes.trees().isEmpty() && greenRes.gardenRings().isEmpty()) {
            throw new AssertionError("Companion courtyard greenery must place trees/gardens in OFMP block courtyards");
        }

        client.shutdown();
        System.out.println(String.format(java.util.Locale.ROOT,
                "PASS OfmpBridgeTest: %d mixed blds + %d urban-village handshake blds (coverage +%.1f%%, avg %.1fF, levels %s) (warm %d ms)",
                r1.buildings().size(),
                uvRes.buildings().size(),
                (uvArea / jpArea - 1.0) * 100.0,
                avgLv,
                distinctVillageLevels,
                warmMs));
    }

    private static void assertValidBuildingTags(OfmpBridgeClient.GeneratedBuilding gb) {
        String bTag = gb.tags().get("building");
        if (bTag == null || bTag.isBlank()) throw new AssertionError("Missing building=* tag");
        String lvTag = gb.tags().get("building:levels");
        if (lvTag == null || lvTag.isBlank()) throw new AssertionError("Missing building:levels tag on OFMP building");
        int lv = Integer.parseInt(lvTag);
        if (lv < 1 || lv > 100) throw new AssertionError("Unrealistic building:levels=" + lv);
        String hTag = gb.tags().get("height");
        if (hTag == null || hTag.isBlank()) throw new AssertionError("Missing height tag on OFMP building");
        double h = Double.parseDouble(hTag);
        if (h < 2.4 || h > 500.0) throw new AssertionError("Unrealistic building height=" + h);
    }

    private static double totalFootprintArea(List<OfmpBridgeClient.GeneratedBuilding> blds) {
        double total = 0.0;
        for (OfmpBridgeClient.GeneratedBuilding b : blds) {
            List<LayoutGeometry.Point> r = b.ring();
            double s = 0.0;
            for (int i = 0; i < r.size(); i++) {
                LayoutGeometry.Point p1 = r.get(i);
                LayoutGeometry.Point p2 = r.get((i + 1) % r.size());
                s += p1.x() * p2.y() - p2.x() * p1.y();
            }
            total += Math.abs(s) * 0.5;
        }
        return total;
    }

    private static Area ringToArea(List<LayoutGeometry.Point> ring) {
        Path2D.Double path = new Path2D.Double();
        for (int i = 0; i < ring.size(); i++) {
            LayoutGeometry.Point p = ring.get(i);
            if (i == 0) path.moveTo(p.x(), p.y());
            else path.lineTo(p.x(), p.y());
        }
        path.closePath();
        return new Area(path);
    }
}
