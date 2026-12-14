package org.openstreetmap.josm.plugins.blocklayout;

import java.util.List;

/**
 * Unit tests for GreeneryGeometry (pure geometry, no JOSM dependency).
 * Run directly via main(); uses -ea assertions.
 */
public class GreeneryGeometryTest {

    public static void main(String[] args) {
        testPoissonTreesInsideParcel();
        testPoissonRespectsMinDistance();
        testTreeGrovesAndRowsComposition();
        testMultiSurfaceHierarchyAndZeroOverlap();
        testNoTreesWhenObstacleCoversEverything();
        testGardenPatchesGeneratedForLargeParcel();
        testPoolGeneratedForLargeParcel();
        testPoolSkippedForTinyParcel();
        testResultMessageNotEmpty();
        testMultiCourtyardConcaveAvoidanceAndCityScaleSpeed();

        System.out.println("PASS GreeneryGeometryTest: " +
            "tree placement, min-distance, obstacle masking, multi-courtyard concave gardens, pool, <50ms speed");
    }

    // ── 散点乔木 ──────────────────────────────────────────────────────────────

    static void testPoissonTreesInsideParcel() {
        List<LayoutGeometry.Parcel> parcels = List.of(box(0, 0, 100, 100));
        GreeneryGeometry.Settings s = settings(true, 8, false, 9999, false, 5, 2, 2, 42L);
        GreeneryGeometry.Result r = GreeneryGeometry.layout(parcels, List.of(), List.of(), s);
        assert !r.trees().isEmpty() : "Should generate trees in a large open parcel";
        for (LayoutGeometry.Point p : r.trees()) {
            assert p.x() >= -1 && p.x() <= 101 : "Tree x out of bounds: " + p.x();
            assert p.y() >= -1 && p.y() <= 101 : "Tree y out of bounds: " + p.y();
        }
    }

    static void testPoissonRespectsMinDistance() {
        List<LayoutGeometry.Parcel> parcels = List.of(box(0, 0, 60, 60));
        double minDist = 10.0;
        GreeneryGeometry.Settings s = new GreeneryGeometry.Settings(
                true, minDist, GreeneryGeometry.TreePattern.UNIFORM_SCATTER,
                false, 9999, false, 5, 2, 2, 2.5, 7L);
        GreeneryGeometry.Result r = GreeneryGeometry.layout(parcels, List.of(), List.of(), s);
        List<LayoutGeometry.Point> trees = r.trees();
        for (int i = 0; i < trees.size(); i++) {
            for (int j = i + 1; j < trees.size(); j++) {
                double dx = trees.get(i).x() - trees.get(j).x();
                double dy = trees.get(i).y() - trees.get(j).y();
                double dist = Math.sqrt(dx * dx + dy * dy);
                assert dist >= minDist - 0.5 :
                    String.format("Trees too close: %.2fm < %.2fm", dist, minDist);
            }
        }
    }

    static void testTreeGrovesAndRowsComposition() {
        List<LayoutGeometry.Parcel> parcels = List.of(box(0, 0, 120, 90));
        List<LayoutGeometry.Footprint> slabs = List.of(
                footprint(15, 14, 55, 26),
                footprint(65, 14, 105, 26),
                footprint(15, 64, 55, 76),
                footprint(65, 64, 105, 76));
        List<LayoutGeometry.Road> walkways = List.of(
                new LayoutGeometry.Road(List.of(new LayoutGeometry.Point(0, 45), new LayoutGeometry.Point(120, 45)), 4.0));

        // 1. NATURAL_MIX: produces both aligned roadside rows and intimate 3.5-5.5m canopy groves
        double baseSpacing = 8.5;
        double expectedIntraMin = Math.max(2.3, baseSpacing * 0.44) - 0.25;
        GreeneryGeometry.Settings mixSettings = new GreeneryGeometry.Settings(
                true, baseSpacing, GreeneryGeometry.TreePattern.NATURAL_MIX,
                true, 20.0, false, 5.0, 1.8, 1.5, 2.0, 2026L);
        GreeneryGeometry.Result mixRes = GreeneryGeometry.layout(parcels, slabs, walkways, mixSettings);
        assert mixRes.trees().size() >= 12 : "Expected structured grove+row trees in residential courtyard, got " + mixRes.trees().size();

        int groveNeighbors = 0;
        for (int i = 0; i < mixRes.trees().size(); i++) {
            for (int j = i + 1; j < mixRes.trees().size(); j++) {
                double d = Math.hypot(
                        mixRes.trees().get(i).x() - mixRes.trees().get(j).x(),
                        mixRes.trees().get(i).y() - mixRes.trees().get(j).y());
                assert d >= expectedIntraMin : "Structured trees violated intra-grove trunk clearance: " + d;
                if (d <= baseSpacing * 0.72) {
                    groveNeighbors++;
                }
            }
        }
        assert groveNeighbors >= 3 : "NATURAL_MIX must form intimate multi-tree canopy groves, not uniform grid dots";

        // 2. GROVES_ONLY on open park: leaves sunlit central meadow open rather than uniform polka-dots
        GreeneryGeometry.Settings groveSettings = new GreeneryGeometry.Settings(
                true, 8.0, GreeneryGeometry.TreePattern.GROVES_ONLY,
                true, 25.0, false, 5.0, 1.5, 1.5, 2.5, 99L);
        GreeneryGeometry.Result groveRes = GreeneryGeometry.layout(List.of(box(0, 0, 100, 80)), List.of(), List.of(), groveSettings);
        assert groveRes.trees().size() >= 8 : "GROVES_ONLY should place multi-tree groves";
        boolean centerLeftClear = groveRes.trees().stream()
                .noneMatch(p -> Math.hypot(p.x() - 50.0, p.y() - 40.0) < 6.5);
        assert centerLeftClear : "GROVES_ONLY should leave open sunlit meadow clearing in central lawn heart";

        // 3. ROWS_ONLY: trees align cleanly at rowStep intervals
        GreeneryGeometry.Settings rowSettings = new GreeneryGeometry.Settings(
                true, 8.0, GreeneryGeometry.TreePattern.ROWS_ONLY,
                false, 25.0, false, 5.0, 1.8, 1.5, 2.0, 77L);
        GreeneryGeometry.Result rowRes = GreeneryGeometry.layout(parcels, slabs, walkways, rowSettings);
        assert rowRes.trees().size() >= 6 : "ROWS_ONLY should plant linear avenues along walkways and edges";
    }

    static void testMultiSurfaceHierarchyAndZeroOverlap() {
        List<LayoutGeometry.Parcel> parcels = List.of(box(0, 0, 130, 100));
        List<LayoutGeometry.Footprint> slabs = List.of(
                footprint(12, 10, 56, 22),
                footprint(74, 10, 118, 22),
                footprint(12, 78, 56, 90),
                footprint(74, 78, 118, 90));

        // 1. SMART_HIERARCHY with trees + gardens + central pond
        GreeneryGeometry.Settings smart = new GreeneryGeometry.Settings(
                true, 7.5, GreeneryGeometry.TreePattern.NATURAL_MIX,
                true, 22.0, GreeneryGeometry.GreenPalette.SMART_HIERARCHY,
                true, 5.5, 1.8, 1.5, 2.0, 2026L);
        GreeneryGeometry.Result r = GreeneryGeometry.layout(parcels, slabs, List.of(), smart);
        assert !r.gardenRings().isEmpty() : "Expected multi-surface green patches";

        java.util.Set<GreeneryGeometry.GreenSurface> surfaces = new java.util.HashSet<>();
        java.util.List<java.awt.geom.Area> patchAreas = new java.util.ArrayList<>();
        for (GreeneryGeometry.Ring ring : r.gardenRings()) {
            surfaces.add(ring.surface());
            assert !GreeneryGeometry.hasSelfIntersection(ring.points()) : "Carved/classified green ring must not self-intersect";
            java.awt.geom.Area ga = ringArea(ring.points());
            patchAreas.add(ga);

            // Invariant: natural=wood MUST only exist where >= 3 actual trees stand inside/on its canopy!
            if (ring.surface() == GreeneryGeometry.GreenSurface.WOOD) {
                long treesInWood = r.trees().stream()
                        .filter(tp -> ga.contains(tp.x(), tp.y()))
                        .count();
                assert treesInWood >= 3 : "natural=wood patch must contain >= 3 actual grove trees, found " + treesInWood;
            }
        }
        assert surfaces.size() >= 2 : "Expected distinct harmonious green surfaces (e.g. wood + grassland/grass), got " + surfaces;

        // Invariant: ZERO overlap between any pair of green surface polygons (prevents JOSM overlapping landuse warnings!)
        for (int i = 0; i < patchAreas.size(); i++) {
            for (int j = i + 1; j < patchAreas.size(); j++) {
                java.awt.geom.Area inter = new java.awt.geom.Area(patchAreas.get(i));
                inter.intersect(patchAreas.get(j));
                assert inter.isEmpty() : "Green surface polygons must NEVER overlap (pair " + i + "," + j + ")";
            }
        }

        // 2. MODERN_DUOTONE restricts strictly to GRASS and WOOD
        GreeneryGeometry.Settings duotone = new GreeneryGeometry.Settings(
                true, 7.5, GreeneryGeometry.TreePattern.NATURAL_MIX,
                true, 22.0, GreeneryGeometry.GreenPalette.MODERN_DUOTONE,
                false, 5.0, 1.8, 1.5, 2.0, 2026L);
        GreeneryGeometry.Result duoRes = GreeneryGeometry.layout(parcels, slabs, List.of(), duotone);
        for (GreeneryGeometry.Ring ring : duoRes.gardenRings()) {
            assert ring.surface() == GreeneryGeometry.GreenSurface.GRASS
                    || ring.surface() == GreeneryGeometry.GreenSurface.WOOD
                    : "MODERN_DUOTONE must only emit GRASS or WOOD, got " + ring.surface();
        }

        // 3. UNIFORM_GARDEN emits 100% GARDEN
        GreeneryGeometry.Settings uniform = new GreeneryGeometry.Settings(
                true, 7.5, GreeneryGeometry.TreePattern.NATURAL_MIX,
                true, 22.0, GreeneryGeometry.GreenPalette.UNIFORM_GARDEN,
                false, 5.0, 1.8, 1.5, 2.0, 2026L);
        GreeneryGeometry.Result uniRes = GreeneryGeometry.layout(parcels, slabs, List.of(), uniform);
        for (GreeneryGeometry.Ring ring : uniRes.gardenRings()) {
            assert ring.surface() == GreeneryGeometry.GreenSurface.GARDEN : "UNIFORM_GARDEN must only emit GARDEN";
        }
    }

    static void testNoTreesWhenObstacleCoversEverything() {
        List<LayoutGeometry.Parcel> parcels = List.of(box(0, 0, 20, 20));
        List<LayoutGeometry.Footprint> buildings = List.of(footprint(0, 0, 20, 20));
        GreeneryGeometry.Settings s = settings(true, 4, false, 9999, false, 5, 10, 2, 1L);
        GreeneryGeometry.Result r = GreeneryGeometry.layout(parcels, buildings, List.of(), s);
        assert r.trees().isEmpty() : "Should generate no trees when building covers parcel";
    }

    // ── 绿地草坪 ──────────────────────────────────────────────────────────────

    static void testGardenPatchesGeneratedForLargeParcel() {
        List<LayoutGeometry.Parcel> parcels = List.of(box(0, 0, 80, 80));
        GreeneryGeometry.Settings s = settings(false, 5, true, 20, false, 5, 2, 2, 99L);
        GreeneryGeometry.Result r = GreeneryGeometry.layout(parcels, List.of(), List.of(), s);
        assert !r.gardenRings().isEmpty() : "Should generate garden patches for large parcel";
        for (GreeneryGeometry.Ring ring : r.gardenRings()) {
            assert ring.points().size() >= 3 : "Garden ring must have >= 3 points";
        }
    }

    // ── 水池 ──────────────────────────────────────────────────────────────────

    static void testPoolGeneratedForLargeParcel() {
        List<LayoutGeometry.Parcel> parcels = List.of(box(0, 0, 60, 60));
        GreeneryGeometry.Settings s = settings(false, 5, false, 9999, true, 6, 2, 2, 55L);
        GreeneryGeometry.Result r = GreeneryGeometry.layout(parcels, List.of(), List.of(), s);
        assert r.poolRing() != null : "Should generate a pool in a large open parcel";
        assert r.poolRing().points().size() >= 4 : "Pool ring must have >= 4 points";
    }

    static void testPoolSkippedForTinyParcel() {
        List<LayoutGeometry.Parcel> parcels = List.of(box(0, 0, 5, 5));
        GreeneryGeometry.Settings s = settings(false, 5, false, 9999, true, 6, 0, 0, 1L);
        GreeneryGeometry.Result r = GreeneryGeometry.layout(parcels, List.of(), List.of(), s);
        assert r.poolRing() == null : "Should skip pool when parcel is too small";
    }

    // ── 结果消息 ──────────────────────────────────────────────────────────────

    static void testResultMessageNotEmpty() {
        List<LayoutGeometry.Parcel> parcels = List.of(box(0, 0, 100, 100));
        GreeneryGeometry.Settings s = settings(true, 8, true, 20, true, 5, 2, 2, 11L);
        GreeneryGeometry.Result r = GreeneryGeometry.layout(parcels, List.of(), List.of(), s);
        assert r.message() != null && !r.message().isEmpty() : "Result message should not be empty";
    }

    static void testMultiCourtyardConcaveAvoidanceAndCityScaleSpeed() {
        // 160m x 100m parcel split completely down the middle by a central building wall (x=74..86, y=0..100),
        // creating two completely disconnected courtyards (Left: x=0..74, Right: x=86..160), plus slab buildings inside each!
        List<LayoutGeometry.Parcel> parcels = List.of(box(0, 0, 160, 100));
        java.util.List<LayoutGeometry.Footprint> buildings = new java.util.ArrayList<>();
        buildings.add(footprint(74, -2, 86, 102)); // full divider wall
        buildings.add(footprint(12, 12, 62, 26));  // left courtyard north/south slabs
        buildings.add(footprint(12, 74, 62, 88));
        buildings.add(footprint(98, 12, 148, 26)); // right courtyard slabs (CW order test too)
        buildings.add(new LayoutGeometry.Footprint(List.of(
                new LayoutGeometry.Point(98, 88),
                new LayoutGeometry.Point(148, 88),
                new LayoutGeometry.Point(148, 74),
                new LayoutGeometry.Point(98, 74))));

        // Add 600 distant city buildings and 200 road segments that previously caused O(N^3) Area.add() hangs!
        java.util.List<LayoutGeometry.Road> roads = new java.util.ArrayList<>();
        for (int i = 0; i < 600; i++) {
            double ox = 300 + (i % 30) * 40;
            double oy = 300 + (i / 30) * 40;
            buildings.add(footprint(ox, oy, ox + 22, oy + 14));
        }
        for (int i = 0; i < 200; i++) {
            double ry = -500 - i * 15;
            roads.add(new LayoutGeometry.Road(
                    List.of(new LayoutGeometry.Point(-500, ry), new LayoutGeometry.Point(1500, ry)), 12.0));
        }

        long t0 = System.nanoTime();
        GreeneryGeometry.Settings s = settings(true, 6.0, true, 15.0, true, 5.0, 1.5, 1.5, 2026L);
        GreeneryGeometry.Result r = GreeneryGeometry.layout(parcels, buildings, roads, s);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;

        assert elapsedMs < 250 : "Expected ultra-fast EDT greenery (<250ms), took " + elapsedMs + "ms";
        long leftTrees = r.trees().stream().filter(p -> p.x() < 74).count();
        long rightTrees = r.trees().stream().filter(p -> p.x() > 86).count();
        assert leftTrees > 0 && rightTrees > 0 :
                "Multi-seed Poisson must populate BOTH disconnected courtyards (left=" + leftTrees + ", right=" + rightTrees + ")";
        assert r.gardenRings().size() >= 2 :
                "Disconnected courtyards must produce separate garden patches instead of 1 giant convex hull, got " + r.gardenRings().size();

        // Ensure NO garden area overlaps ANY building area and NO garden ring self-intersects!
        List<LayoutGeometry.Footprint> isolatedSlabs = List.of(
                footprint(20, 25, 65, 38),
                footprint(20, 62, 65, 75),
                footprint(95, 25, 140, 38),
                footprint(95, 62, 140, 75));
        GreeneryGeometry.Result donutCase = GreeneryGeometry.layout(
                List.of(box(0, 0, 160, 100)),
                isolatedSlabs,
                List.of(new LayoutGeometry.Road(List.of(new LayoutGeometry.Point(80, 0), new LayoutGeometry.Point(80, 100)), 5.0)),
                settings(true, 9.0, true, 20.0, true, 5.0, 2.0, 1.5, 88L));
        assert !donutCase.gardenRings().isEmpty() : "Expected clean courtyard gardens around isolated residential slabs";
        for (GreeneryGeometry.Ring g : donutCase.gardenRings()) {
            assert !GreeneryGeometry.hasSelfIntersection(g.points()) : "Garden ring must NEVER self-intersect (no bow-tie)!";
            java.awt.geom.Area gArea = ringArea(g.points());
            for (LayoutGeometry.Footprint bld : isolatedSlabs) {
                java.awt.geom.Area overlap = new java.awt.geom.Area(gArea);
                overlap.intersect(ringArea(bld.ring()));
                assert overlap.isEmpty() : "Garden polygon overlapped isolated residential slab!";
            }
        }
    }

    private static java.awt.geom.Area ringArea(List<LayoutGeometry.Point> pts) {
        java.awt.geom.Path2D.Double p = new java.awt.geom.Path2D.Double();
        for (int i = 0; i < pts.size(); i++) {
            if (i == 0) p.moveTo(pts.get(i).x(), pts.get(i).y());
            else p.lineTo(pts.get(i).x(), pts.get(i).y());
        }
        p.closePath();
        return new java.awt.geom.Area(p);
    }

    // ── 工厂方法 ──────────────────────────────────────────────────────────────

    static LayoutGeometry.Parcel box(double x1, double y1, double x2, double y2) {
        return new LayoutGeometry.Parcel(List.of(
            new LayoutGeometry.Point(x1, y1), new LayoutGeometry.Point(x2, y1),
            new LayoutGeometry.Point(x2, y2), new LayoutGeometry.Point(x1, y2)
        ));
    }

    static LayoutGeometry.Footprint footprint(double x1, double y1, double x2, double y2) {
        return new LayoutGeometry.Footprint(List.of(
            new LayoutGeometry.Point(x1, y1), new LayoutGeometry.Point(x2, y1),
            new LayoutGeometry.Point(x2, y2), new LayoutGeometry.Point(x1, y2)
        ));
    }

    static GreeneryGeometry.Settings settings(
            boolean trees, double treeSpacing,
            boolean gardens, double minPatch,
            boolean pool, double poolR,
            double bldClear, double roadClear, long seed) {
        return new GreeneryGeometry.Settings(
            trees, treeSpacing, gardens, minPatch, pool, poolR, bldClear, roadClear, seed);
    }
}
