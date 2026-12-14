package org.openstreetmap.josm.plugins.blocklayout;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/**
 * Courtyard &amp; residential group greenery generator ({@code 宅间与组团绿地生成引擎}).
 *
 * <p>Key geometric properties:
 * <ul>
 *   <li><b>Cohesive courtyard belts</b>: preserves continuous courtyard green belts as single unified polygons
 *       and coalesces nearby fragments via morphological closing</li>
 *   <li><b>Zero sharp acute wedges</b>: applies rolling-ball morphological opening ({@code R ≈ 2.6m}) plus
 *       explicit vertex angle beveling (&ge; 72°) so pointy triangular corners never form</li>
 *   <li><b>Zero building overlap &amp; zero self-intersection</b>: opens true 360° donuts cleanly into C-shapes
 *       and verifies every output ring segment-by-segment</li>
 * </ul>
 */
public final class GreeneryGeometry {

    private static final int MAX_TREES = 2000;
    private static final int MAX_PATCHES_PER_PARCEL = 24;
    private static final int POISSON_ATTEMPTS = 24;

    private GreeneryGeometry() {}

    public enum TreePattern {
        NATURAL_MIX("树列 + 树丛组合（推荐）"),
        GROVES_ONLY("自然树丛（疏林草地）"),
        ROWS_ONLY("规整树列（林荫夹道）"),
        UNIFORM_SCATTER("均匀散植（传统泊松）");

        private final String label;

        TreePattern(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public enum GreenSurface {
        WOOD("natural", "wood", "疏林树阵", new Color(36, 126, 54), new Color(22, 92, 36)),
        GRASS("landuse", "grass", "阳光草坪", new Color(118, 210, 96), new Color(62, 148, 52)),
        GRASSLAND("natural", "grassland", "生态草甸", new Color(158, 204, 100), new Color(102, 150, 56)),
        GARDEN("leisure", "garden", "宅间游园", new Color(72, 178, 96), new Color(36, 130, 56));

        private final String osmKey;
        private final String osmValue;
        private final String label;
        private final Color previewFill;
        private final Color previewStroke;

        GreenSurface(String osmKey, String osmValue, String label, Color previewFill, Color previewStroke) {
            this.osmKey = osmKey;
            this.osmValue = osmValue;
            this.label = label;
            this.previewFill = previewFill;
            this.previewStroke = previewStroke;
        }

        public String osmKey() { return osmKey; }
        public String osmValue() { return osmValue; }
        public String label() { return label; }
        public Color previewFill() { return previewFill; }
        public Color previewStroke() { return previewStroke; }
    }

    public enum GreenPalette {
        SMART_HIERARCHY("智能生态分层（推荐）"),
        MODERN_DUOTONE("现代极简双色"),
        NATURAL_ECOLOGY("自然野趣公园"),
        UNIFORM_GARDEN("经典统一游园");

        private final String label;

        GreenPalette(String label) {
            this.label = label;
        }

        public String label() { return label; }

        @Override
        public String toString() { return label; }
    }

    public record Settings(
            boolean placeTrees,
            double treeSpacing,
            TreePattern treePattern,
            boolean placeGardens,
            double minPatchArea,
            GreenPalette greenPalette,
            boolean placePool,
            double poolRadius,
            double buildingClearance,
            double roadClearance,
            double perimeterSetback,
            long seed) {

        /** Backward-compatible 11-arg constructor defaulting to SMART_HIERARCHY palette. */
        public Settings(
                boolean placeTrees,
                double treeSpacing,
                TreePattern treePattern,
                boolean placeGardens,
                double minPatchArea,
                boolean placePool,
                double poolRadius,
                double buildingClearance,
                double roadClearance,
                double perimeterSetback,
                long seed) {
            this(placeTrees, treeSpacing, treePattern, placeGardens, minPatchArea, GreenPalette.SMART_HIERARCHY,
                    placePool, poolRadius, buildingClearance, roadClearance, perimeterSetback, seed);
        }

        /** Backward-compatible 10-arg constructor defaulting to NATURAL_MIX + SMART_HIERARCHY. */
        public Settings(
                boolean placeTrees,
                double treeSpacing,
                boolean placeGardens,
                double minPatchArea,
                boolean placePool,
                double poolRadius,
                double buildingClearance,
                double roadClearance,
                double perimeterSetback,
                long seed) {
            this(placeTrees, treeSpacing, TreePattern.NATURAL_MIX, placeGardens, minPatchArea, GreenPalette.SMART_HIERARCHY,
                    placePool, poolRadius, buildingClearance, roadClearance, perimeterSetback, seed);
        }

        /** Backward-compatible 9-arg constructor with sensible default 2.5m perimeter setback. */
        public Settings(
                boolean placeTrees,
                double treeSpacing,
                boolean placeGardens,
                double minPatchArea,
                boolean placePool,
                double poolRadius,
                double buildingClearance,
                double roadClearance,
                long seed) {
            this(placeTrees, treeSpacing, TreePattern.NATURAL_MIX, placeGardens, minPatchArea, GreenPalette.SMART_HIERARCHY,
                    placePool, poolRadius, buildingClearance, roadClearance, 2.5, seed);
        }

        public Settings {
            if (treePattern == null) treePattern = TreePattern.NATURAL_MIX;
            if (greenPalette == null) greenPalette = GreenPalette.SMART_HIERARCHY;
            if (treeSpacing < 2) throw new IllegalArgumentException("绿化树间距不能小于 2 米。");
            if (poolRadius < 2) throw new IllegalArgumentException("水池半径不能小于 2 米。");
            if (buildingClearance < 0) throw new IllegalArgumentException("建筑退距不能为负。");
            if (roadClearance < 0) throw new IllegalArgumentException("道路退距不能为负。");
            if (perimeterSetback < 0) throw new IllegalArgumentException("地块红线退绿不能为负。");
            if (minPatchArea < 1) throw new IllegalArgumentException("绿地最小面积不能小于 1 平方米。");
        }
    }

    /** A closed simple polygon ring (open vertex list – last point != first) with its semantic landscape surface. */
    public record Ring(List<LayoutGeometry.Point> points, GreenSurface surface) {
        public Ring(List<LayoutGeometry.Point> points) {
            this(points, GreenSurface.GARDEN);
        }

        public Ring {
            points = List.copyOf(points);
            if (surface == null) surface = GreenSurface.GARDEN;
        }
    }

    public record Result(
            List<LayoutGeometry.Point> trees,
            List<Ring> gardenRings,
            Ring poolRing,
            int rejectedTrees,
            String message) {}

    public static Result layout(
            List<LayoutGeometry.Parcel> parcels,
            List<LayoutGeometry.Footprint> buildings,
            List<LayoutGeometry.Road> roads,
            Settings settings) {
        if (parcels == null || parcels.isEmpty()) {
            throw new IllegalArgumentException("请先选择至少一个闭合地块。");
        }
        List<LayoutGeometry.Footprint> safeBuildings = buildings == null ? List.of() : buildings;
        List<LayoutGeometry.Road> safeRoads = roads == null ? List.of() : roads;

        Random rng = new Random(settings.seed());
        List<LayoutGeometry.Point> allTrees = new ArrayList<>();
        List<Ring> allGardens = new ArrayList<>();
        Ring bestPool = null;
        double bestPoolClearance = -1.0;
        int totalRejected = 0;

        for (LayoutGeometry.Parcel parcel : parcels) {
            if (parcel.ring() == null || parcel.ring().size() < 3) continue;
            List<LayoutGeometry.Point> pRing = cleanOpenRing(parcel.ring());
            if (pRing.size() < 3) continue;

            BBox pb = bboxOf(pRing);
            double minSpan = Math.min(pb.width(), pb.height());
            if (minSpan < 3.0) continue;

            double filterMargin = Math.max(settings.buildingClearance(), settings.roadClearance()) + 25.0;
            List<List<LayoutGeometry.Point>> localBuildings = new ArrayList<>();
            for (LayoutGeometry.Footprint fp : safeBuildings) {
                if (fp.ring() == null || fp.ring().size() < 3) continue;
                BBox bb = bboxOf(fp.ring());
                if (pb.overlaps(bb, filterMargin)) {
                    List<LayoutGeometry.Point> cleanB = cleanOpenRing(fp.ring());
                    if (cleanB.size() >= 3) localBuildings.add(cleanB);
                }
            }

            List<LayoutGeometry.Road> localRoads = new ArrayList<>();
            for (LayoutGeometry.Road rd : safeRoads) {
                if (rd.centerline() == null || rd.centerline().size() < 2) continue;
                BBox rb = bboxOf(rd.centerline());
                if (pb.overlaps(rb, rd.width() * 0.5 + settings.roadClearance() + 10.0)) {
                    localRoads.add(rd);
                }
            }

            double dominantAngle = computeDominantAngle(localBuildings, pRing);
            double effectivePerim = Math.min(settings.perimeterSetback(), minSpan * 0.12);

            Area rawFreeArea = buildExactFreeArea(
                    pRing, effectivePerim, localBuildings, settings.buildingClearance(), localRoads, settings.roadClearance());
            if (rawFreeArea.isEmpty()) continue;

            // Erode sharp acute tips slightly for trees too so trees don't jam into pointy road wedges
            Area treeFreeArea = rollingBallOpen(rawFreeArea, Math.min(1.4, minSpan * 0.04));
            if (treeFreeArea.isEmpty()) treeFreeArea = new Area(rawFreeArea);

            // 1. Central pond at Pole of Inaccessibility
            Ring parcelPool = null;
            if (settings.placePool()) {
                PoleSpot pole = findPoleOfInaccessibility(treeFreeArea, pb);
                if (pole != null && pole.radius() >= Math.max(2.2, settings.poolRadius() * 0.65)) {
                    Ring candidatePool = buildPoolAtSpot(treeFreeArea, pole, settings.poolRadius(), rng);
                    if (candidatePool != null) {
                        parcelPool = candidatePool;
                        Area poolBuffer = strokeRingAndFill(candidatePool.points(), 2.0);
                        treeFreeArea.subtract(poolBuffer);
                        rawFreeArea.subtract(poolBuffer);
                        if (pole.radius() > bestPoolClearance) {
                            bestPoolClearance = pole.radius();
                            bestPool = candidatePool;
                        }
                    }
                }
            }

            // 2. Cohesive, rounded, acute-free courtyard garden lawns
            List<Ring> rawGardens = List.of();
            Area lawnAllowed = null;
            if (settings.placeGardens()) {
                double lawnBldClear = Math.max(settings.buildingClearance(), 2.2);
                double lawnRdClear = Math.max(settings.roadClearance(), 1.8);
                double lawnPerim = Math.max(effectivePerim, Math.min(2.6, minSpan * 0.08));
                lawnAllowed = buildExactFreeArea(
                        pRing, lawnPerim, localBuildings, lawnBldClear, localRoads, lawnRdClear);
                if (parcelPool != null) {
                    lawnAllowed.subtract(strokeRingAndFill(parcelPool.points(), 2.2));
                }
                if (!lawnAllowed.isEmpty()) {
                    rawGardens = extractCohesiveGardenPatches(lawnAllowed, dominantAngle, settings.minPatchArea());
                }
            }

            // 3. Landscape tree composition: Tree Rows (列植) + Naturalistic Groves (丛植) + Sunlit Clearings (疏林留白)
            List<LayoutGeometry.Point> parcelTrees = List.of();
            if (settings.placeTrees() && allTrees.size() < MAX_TREES && !treeFreeArea.isEmpty()) {
                int remaining = MAX_TREES - allTrees.size();
                PoissonResult pr = settings.treePattern() == TreePattern.UNIFORM_SCATTER
                        ? poissonTreesInArea(treeFreeArea, settings.treeSpacing(), remaining, rng)
                        : plantStructuredTrees(
                                treeFreeArea,
                                pRing,
                                effectivePerim,
                                localRoads,
                                rawGardens,
                                parcelPool,
                                dominantAngle,
                                settings,
                                remaining,
                                rng);
                parcelTrees = pr.placed();
                allTrees.addAll(parcelTrees);
                totalRejected += pr.rejected();
            }

            // 4. Anti-chaos canopy-linked surface classification (wood / grass / grassland / garden)
            if (!rawGardens.isEmpty()) {
                allGardens.addAll(classifyAndCarveGreenPatches(
                        rawGardens, parcelTrees, parcelPool, lawnAllowed, settings));
            }
        }

        String msg = buildMessage(allTrees.size(), allGardens, bestPool != null);
        return new Result(List.copyOf(allTrees), List.copyOf(allGardens), bestPool, totalRejected, msg);
    }

    // ── Exact Local Vector Free-Space & Rolling-Ball Morphology ──────────────

    private static Area buildExactFreeArea(
            List<LayoutGeometry.Point> parcelRing,
            double perimeterInset,
            List<List<LayoutGeometry.Point>> localBuildings,
            double buildingClearance,
            List<LayoutGeometry.Road> localRoads,
            double roadClearance) {
        Area free = ringToArea(parcelRing);
        if (perimeterInset > 0.05) {
            Shape borderStroke = new BasicStroke(
                    (float) (perimeterInset * 2.0), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    .createStrokedShape(closedPath(parcelRing));
            free.subtract(new Area(borderStroke));
        }
        if (free.isEmpty()) return free;

        List<Area> obsList = new ArrayList<>(localBuildings.size() + localRoads.size());
        for (List<LayoutGeometry.Point> bRing : localBuildings) {
            obsList.add(strokeRingAndFill(bRing, buildingClearance));
        }
        for (LayoutGeometry.Road rd : localRoads) {
            double totalWidth = Math.max(1.0, rd.width() + roadClearance * 2.0);
            Shape stroke = new BasicStroke((float) totalWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    .createStrokedShape(openPath(rd.centerline()));
            obsList.add(new Area(stroke));
        }
        if (!obsList.isEmpty()) {
            free.subtract(balancedUnion(obsList));
        }
        return free;
    }

    /**
     * Rolling-ball morphological closing (dilate by {@code r} then erode by {@code r}, clipped to {@code maxBounds}):
     * smoothly merges adjacent green strips separated by narrow gaps without crossing real roads/buildings!
     */
    private static Area rollingBallClose(Area src, double radius, Area maxBounds) {
        if (src.isEmpty() || radius <= 0.1) return new Area(src);
        Path2D allPaths = areaBoundaryPath(src);
        Shape expand = new BasicStroke((float) (radius * 2.0), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                .createStrokedShape(allPaths);
        Area dilated = new Area(src);
        dilated.add(new Area(expand));

        Path2D dilatedPaths = areaBoundaryPath(dilated);
        Shape shrink = new BasicStroke((float) (radius * 2.0), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                .createStrokedShape(dilatedPaths);
        dilated.subtract(new Area(shrink));
        dilated.intersect(maxBounds);
        return dilated;
    }

    /**
     * Rolling-ball morphological opening (erode by {@code r} then dilate by {@code r}):
     * deletes thin slivers/necks (&lt; 2r) and rounds every sharp acute wedge corner into a smooth arc!
     */
    private static Area rollingBallOpen(Area src, double radius) {
        if (src.isEmpty() || radius <= 0.1) return new Area(src);
        Path2D allPaths = areaBoundaryPath(src);
        Shape shrink = new BasicStroke((float) (radius * 2.0), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                .createStrokedShape(allPaths);
        Area eroded = new Area(src);
        eroded.subtract(new Area(shrink));
        if (eroded.isEmpty()) return eroded;

        Path2D erodedPaths = areaBoundaryPath(eroded);
        Shape regrow = new BasicStroke((float) (radius * 2.0), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                .createStrokedShape(erodedPaths);
        Area opened = new Area(eroded);
        opened.add(new Area(regrow));
        opened.intersect(src);
        return opened;
    }

    private static Path2D.Double areaBoundaryPath(Area area) {
        Path2D.Double p = new Path2D.Double();
        for (PolygonWithHoles part : decomposeArea(area)) {
            List<LayoutGeometry.Point> outerSimp = simplifyClosedRdp(part.outer(), 0.55);
            appendClosedLoop(p, outerSimp);
            for (List<LayoutGeometry.Point> h : part.holes()) {
                appendClosedLoop(p, simplifyClosedRdp(h, 0.55));
            }
        }
        return p;
    }

    private static void appendClosedLoop(Path2D.Double p, List<LayoutGeometry.Point> ring) {
        if (ring.size() < 3) return;
        for (int i = 0; i < ring.size(); i++) {
            if (i == 0) p.moveTo(ring.get(i).x(), ring.get(i).y());
            else p.lineTo(ring.get(i).x(), ring.get(i).y());
        }
        p.closePath();
    }

    private static Area strokeRingAndFill(List<LayoutGeometry.Point> ring, double bufferM) {
        Path2D.Double closed = closedPath(ring);
        Area interior = new Area(closed);
        if (bufferM > 0.05) {
            Shape expand = new BasicStroke(
                    (float) (bufferM * 2.0), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    .createStrokedShape(closed);
            interior.add(new Area(expand));
        }
        return interior;
    }

    private static Area balancedUnion(List<Area> areas) {
        if (areas.isEmpty()) return new Area();
        if (areas.size() == 1) return areas.get(0);
        List<Area> current = new ArrayList<>(areas);
        while (current.size() > 1) {
            List<Area> next = new ArrayList<>((current.size() + 1) / 2);
            for (int i = 0; i < current.size(); i += 2) {
                if (i + 1 < current.size()) {
                    Area a = current.get(i);
                    a.add(current.get(i + 1));
                    next.add(a);
                } else {
                    next.add(current.get(i));
                }
            }
            current = next;
        }
        return current.get(0);
    }

    // ── Cohesive, Hole-Free, Acute-Free Garden Patch Extraction ──────────────

    private record PolygonWithHoles(List<LayoutGeometry.Point> outer, List<List<LayoutGeometry.Point>> holes) {}

    private static List<Ring> extractCohesiveGardenPatches(
            Area lawnAllowed, double dominantAngle, double minPatchArea) {
        // 1. Coalesce adjacent touching strips within the same road-bounded courtyard
        Area coalesced = rollingBallClose(lawnAllowed, 1.4, lawnAllowed);

        // 2. Apply rolling-ball opening (R = 2.6m, fallback 1.4m on compact parcels) to erase sharp acute corners!
        Area working = rollingBallOpen(coalesced, 2.6);
        if (working.isEmpty()) {
            working = rollingBallOpen(coalesced, 1.3);
        }
        if (working.isEmpty()) {
            working = coalesced;
        }

        // 3. ONLY cut when an actual inner building hole exists (turns O-donut into a single C-shaped lawn,
        //    NEVER artificially chopping already hole-free courtyard green belts!)
        for (int pass = 0; pass < 8; pass++) {
            List<PolygonWithHoles> parts = decomposeArea(working);
            List<Area> holeCuts = new ArrayList<>();
            for (PolygonWithHoles part : parts) {
                if (part.holes().isEmpty() || polygonArea(part.outer()) < minPatchArea) continue;
                for (List<LayoutGeometry.Point> hole : part.holes()) {
                    // Single ray cut from hole centroid outward along the shortest direction opens the ring into 1 piece!
                    holeCuts.add(buildSingleSideRayCut(part.outer(), centroid(hole), dominantAngle, 2.6));
                }
            }
            if (holeCuts.isEmpty()) break;
            working.subtract(balancedUnion(holeCuts));
            // Smooth the newly cut corners lightly so the C-opening has no sharp corners either
            Area smoothedAfterCut = rollingBallOpen(working, 1.2);
            if (!smoothedAfterCut.isEmpty()) working = smoothedAfterCut;
        }

        List<PolygonWithHoles> finalParts = decomposeArea(working);
        finalParts.sort(Comparator.comparingDouble((PolygonWithHoles p) -> polygonArea(p.outer())).reversed());

        List<Ring> validRings = new ArrayList<>();
        for (PolygonWithHoles part : finalParts) {
            if (validRings.size() >= MAX_PATCHES_PER_PARCEL) break;
            if (!part.holes().isEmpty()) continue;
            if (polygonArea(part.outer()) < minPatchArea) continue;

            List<LayoutGeometry.Point> tidy = simplifyBevelAndValidate(part.outer(), lawnAllowed, minPatchArea);
            if (tidy != null) {
                validRings.add(new Ring(tidy));
            }
        }
        return List.copyOf(validRings);
    }

    /**
     * Cuts a one-sided walkway ray from {@code holeCenter} outward in one direction (rather than slicing all the way
     * across both sides), turning a closed O-ring around a single building into ONE unified C-shaped lawn!
     */
    private static Area buildSingleSideRayCut(
            List<LayoutGeometry.Point> outer,
            LayoutGeometry.Point holeCenter,
            double baseAngle,
            double width) {
        BBox b = bboxOf(outer);
        double reach = Math.hypot(b.width(), b.height()) + 20.0;
        // Pick among the 4 cardinal directions along dominantAngle whichever exits outer with shortest ray!
        double bestAng = baseAngle;
        double bestDist = Double.POSITIVE_INFINITY;
        Area outerArea = ringToArea(outer);
        for (int k = 0; k < 4; k++) {
            double ang = baseAngle + k * Math.PI * 0.5;
            double d = 0;
            while (d < reach && outerArea.contains(holeCenter.x() + d * Math.cos(ang), holeCenter.y() + d * Math.sin(ang))) {
                d += 1.5;
            }
            if (d < bestDist) {
                bestDist = d;
                bestAng = ang;
            }
        }
        Path2D.Double ray = new Path2D.Double();
        ray.moveTo(holeCenter.x(), holeCenter.y());
        ray.lineTo(holeCenter.x() + Math.cos(bestAng) * (bestDist + 6.0), holeCenter.y() + Math.sin(bestAng) * (bestDist + 6.0));
        return new Area(new BasicStroke((float) width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(ray));
    }

    private static List<LayoutGeometry.Point> simplifyBevelAndValidate(
            List<LayoutGeometry.Point> rawOuter, Area allowedFreeArea, double minPatchArea) {
        for (double tol : new double[]{0.50, 0.25, 0.10}) {
            List<LayoutGeometry.Point> simp = simplifyClosedRdp(rawOuter, tol);
            simp = bevelAcuteVertices(simp, 72.0, 2.5);
            simp = removeTinyEdges(simp, 0.6);
            if (simp.size() < 3) continue;
            if (polygonArea(simp) < minPatchArea * 0.85) continue;
            if (hasSelfIntersection(simp)) continue;
            if (!ringStaysInsideArea(simp, allowedFreeArea)) continue;
            return simp;
        }
        return null;
    }

    /**
     * Replaces any interior angle sharper than {@code minAngleDeg} with a smooth 2-point chamfer bevel
     * so acute triangular tips never survive into the output OSM way.
     */
    private static List<LayoutGeometry.Point> bevelAcuteVertices(
            List<LayoutGeometry.Point> ring, double minAngleDeg, double bevelDepthM) {
        double cosThreshold = Math.cos(Math.toRadians(minAngleDeg));
        List<LayoutGeometry.Point> cur = new ArrayList<>(ring);

        for (int pass = 0; pass < 3; pass++) {
            if (cur.size() < 3) break;
            List<LayoutGeometry.Point> next = new ArrayList<>(cur.size() + 6);
            boolean modified = false;
            int n = cur.size();
            for (int i = 0; i < n; i++) {
                LayoutGeometry.Point prev = cur.get((i + n - 1) % n);
                LayoutGeometry.Point v = cur.get(i);
                LayoutGeometry.Point nxt = cur.get((i + 1) % n);
                double ux = prev.x() - v.x(), uy = prev.y() - v.y();
                double vx = nxt.x() - v.x(), vy = nxt.y() - v.y();
                double lu = Math.hypot(ux, uy), lv = Math.hypot(vx, vy);
                if (lu < 0.8 || lv < 0.8) {
                    next.add(v);
                    continue;
                }
                double cos = (ux * vx + uy * vy) / (lu * lv);
                // cos > cosThreshold means angle between (v->prev) and (v->nxt) is sharper than minAngleDeg!
                if (cos > cosThreshold) {
                    double cutU = Math.min(bevelDepthM, lu * 0.35);
                    double cutV = Math.min(bevelDepthM, lv * 0.35);
                    next.add(new LayoutGeometry.Point(v.x() + ux / lu * cutU, v.y() + uy / lu * cutU));
                    next.add(new LayoutGeometry.Point(v.x() + vx / lv * cutV, v.y() + vy / lv * cutV));
                    modified = true;
                } else {
                    next.add(v);
                }
            }
            cur = next;
            if (!modified) break;
        }
        return cur;
    }

    private static List<LayoutGeometry.Point> removeTinyEdges(List<LayoutGeometry.Point> ring, double minEdgeM) {
        List<LayoutGeometry.Point> cur = new ArrayList<>(ring);
        boolean changed = true;
        while (changed && cur.size() > 3) {
            changed = false;
            for (int i = 0; i < cur.size(); i++) {
                LayoutGeometry.Point prev = cur.get((i + cur.size() - 1) % cur.size());
                LayoutGeometry.Point pt = cur.get(i);
                if (dist(prev, pt) < minEdgeM) {
                    cur.remove(i);
                    changed = true;
                    break;
                }
            }
        }
        return cur;
    }

    private static boolean ringStaysInsideArea(List<LayoutGeometry.Point> ring, Area allowed) {
        Path2D.Double p = closedPath(ring);
        Area candidate = new Area(p);
        if (!candidate.isSingular()) return false;
        candidate.subtract(allowed);
        if (candidate.isEmpty()) return true;
        double outsideArea = 0.0;
        for (PolygonWithHoles part : decomposeArea(candidate)) {
            outsideArea += polygonArea(part.outer());
            if (outsideArea > 2.0) return false;
        }
        return true;
    }

    /** Exact O(V^2) non-adjacent segment intersection detector. */
    static boolean hasSelfIntersection(List<LayoutGeometry.Point> ring) {
        int n = ring.size();
        if (n < 4) return false;
        for (int i = 0; i < n; i++) {
            LayoutGeometry.Point a1 = ring.get(i);
            LayoutGeometry.Point a2 = ring.get((i + 1) % n);
            for (int j = i + 2; j < n; j++) {
                if (i == 0 && j == n - 1) continue;
                LayoutGeometry.Point b1 = ring.get(j);
                LayoutGeometry.Point b2 = ring.get((j + 1) % n);
                if (segmentsProperlyOrTouchIntersect(a1, a2, b1, b2)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean segmentsProperlyOrTouchIntersect(
            LayoutGeometry.Point a, LayoutGeometry.Point b,
            LayoutGeometry.Point c, LayoutGeometry.Point d) {
        double d1 = cross(a, b, c);
        double d2 = cross(a, b, d);
        double d3 = cross(c, d, a);
        double d4 = cross(c, d, b);
        if (((d1 > 1e-7 && d2 < -1e-7) || (d1 < -1e-7 && d2 > 1e-7))
                && ((d3 > 1e-7 && d4 < -1e-7) || (d3 < -1e-7 && d4 > 1e-7))) {
            return true;
        }
        if (Math.abs(d1) <= 1e-7 && onSegment(a, b, c)) return true;
        if (Math.abs(d2) <= 1e-7 && onSegment(a, b, d)) return true;
        if (Math.abs(d3) <= 1e-7 && onSegment(c, d, a)) return true;
        if (Math.abs(d4) <= 1e-7 && onSegment(c, d, b)) return true;
        return false;
    }

    private static boolean onSegment(LayoutGeometry.Point a, LayoutGeometry.Point b, LayoutGeometry.Point p) {
        return p.x() >= Math.min(a.x(), b.x()) - 1e-7 && p.x() <= Math.max(a.x(), b.x()) + 1e-7
                && p.y() >= Math.min(a.y(), b.y()) - 1e-7 && p.y() <= Math.max(a.y(), b.y()) + 1e-7;
    }

    private static double cross(LayoutGeometry.Point o, LayoutGeometry.Point a, LayoutGeometry.Point b) {
        return (a.x() - o.x()) * (b.y() - o.y()) - (a.y() - o.y()) * (b.x() - o.x());
    }

    // ── Decompose java.awt.geom.Area into Outer Rings + Inner Holes ──────────

    private static List<PolygonWithHoles> decomposeArea(Area area) {
        List<List<LayoutGeometry.Point>> contours = new ArrayList<>();
        List<LayoutGeometry.Point> cur = null;
        double[] coords = new double[6];
        PathIterator it = area.getPathIterator((AffineTransform) null, 0.45);
        while (!it.isDone()) {
            int type = it.currentSegment(coords);
            if (type == PathIterator.SEG_MOVETO) {
                if (cur != null) addCleanContour(contours, cur);
                cur = new ArrayList<>();
                cur.add(new LayoutGeometry.Point(coords[0], coords[1]));
            } else if (type == PathIterator.SEG_LINETO && cur != null) {
                cur.add(new LayoutGeometry.Point(coords[0], coords[1]));
            } else if (type == PathIterator.SEG_CLOSE && cur != null) {
                addCleanContour(contours, cur);
                cur = null;
            }
            it.next();
        }
        if (cur != null) addCleanContour(contours, cur);
        if (contours.isEmpty()) return List.of();

        contours.sort(Comparator.comparingDouble((List<LayoutGeometry.Point> c) -> polygonArea(c)).reversed());
        int n = contours.size();
        List<Area> singleAreas = contours.stream().map(GreeneryGeometry::ringToArea).toList();
        int[] parent = new int[n];
        int[] depth = new int[n];
        Arrays.fill(parent, -1);

        for (int i = 0; i < n; i++) {
            LayoutGeometry.Point probe = interiorProbePoint(contours.get(i), singleAreas.get(i));
            double smallestParentArea = Double.POSITIVE_INFINITY;
            for (int j = 0; j < i; j++) {
                if (singleAreas.get(j).contains(probe.x(), probe.y())) {
                    double ja = polygonArea(contours.get(j));
                    if (ja < smallestParentArea) {
                        smallestParentArea = ja;
                        parent[i] = j;
                    }
                }
            }
            if (parent[i] >= 0) depth[i] = depth[parent[i]] + 1;
        }

        List<PolygonWithHoles> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if ((depth[i] & 1) == 0) {
                List<List<LayoutGeometry.Point>> holes = new ArrayList<>();
                for (int j = 0; j < n; j++) {
                    if (parent[j] == i && (depth[j] & 1) == 1) {
                        holes.add(contours.get(j));
                    }
                }
                out.add(new PolygonWithHoles(contours.get(i), holes));
            }
        }
        return out;
    }

    private static void addCleanContour(List<List<LayoutGeometry.Point>> list, List<LayoutGeometry.Point> raw) {
        List<LayoutGeometry.Point> cleaned = cleanOpenRing(raw);
        if (cleaned.size() >= 3 && polygonArea(cleaned) >= 0.5) {
            list.add(cleaned);
        }
    }

    private static LayoutGeometry.Point interiorProbePoint(List<LayoutGeometry.Point> ring, Area ringArea) {
        LayoutGeometry.Point c = centroid(ring);
        if (ringArea.contains(c.x(), c.y())) return c;
        Rectangle2D b = ringArea.getBounds2D();
        for (int ry = 1; ry < 12; ry++) {
            for (int rx = 1; rx < 12; rx++) {
                double px = b.getMinX() + b.getWidth() * rx / 12.0;
                double py = b.getMinY() + b.getHeight() * ry / 12.0;
                if (ringArea.contains(px, py)) return new LayoutGeometry.Point(px, py);
            }
        }
        return ring.get(0);
    }

    // ── Pond & Multi-Pocket Poisson Tree Sampling ────────────────────────────

    private record PoleSpot(double x, double y, double radius) {}

    private static PoleSpot findPoleOfInaccessibilityFast(Area freeArea, BBox pb) {
        double step = Math.max(4.5, Math.min(pb.width(), pb.height()) / 12.0);
        double bestX = 0, bestY = 0, bestR = -1;
        for (double y = pb.minY() + step * 0.5; y < pb.maxY(); y += step) {
            for (double x = pb.minX() + step * 0.5; x < pb.maxX(); x += step) {
                if (!freeArea.contains(x, y)) continue;
                double r = rayClearance8(freeArea, x, y, 18.0);
                if (r > bestR) {
                    bestR = r;
                    bestX = x;
                    bestY = y;
                }
            }
        }
        return bestR > 0 ? new PoleSpot(bestX, bestY, bestR) : null;
    }

    private static double rayClearance8(Area free, double cx, double cy, double maxDist) {
        double minD = maxDist;
        for (int i = 0; i < 8; i++) {
            double ang = (2.0 * Math.PI * i) / 8.0;
            double cos = Math.cos(ang), sin = Math.sin(ang);
            double d = 0;
            while (d < minD) {
                d += 1.6;
                if (!free.contains(cx + d * cos, cy + d * sin)) break;
            }
            minD = Math.min(minD, d - 1.6);
        }
        return Math.max(0, minD);
    }

    private static PoleSpot findPoleOfInaccessibility(Area freeArea, BBox pb) {
        double step = Math.max(2.0, Math.min(pb.width(), pb.height()) / 28.0);
        double bestX = 0, bestY = 0, bestR = -1;
        for (double y = pb.minY() + step * 0.5; y < pb.maxY(); y += step) {
            for (double x = pb.minX() + step * 0.5; x < pb.maxX(); x += step) {
                if (!freeArea.contains(x, y)) continue;
                double r = rayClearance(freeArea, x, y, 25.0);
                if (r > bestR) {
                    bestR = r;
                    bestX = x;
                    bestY = y;
                }
            }
        }
        return bestR > 0 ? new PoleSpot(bestX, bestY, bestR) : null;
    }

    private static double rayClearance(Area free, double cx, double cy, double maxDist) {
        double minD = maxDist;
        for (int i = 0; i < 12; i++) {
            double ang = (2.0 * Math.PI * i) / 12.0;
            double d = 0;
            while (d < minD) {
                d += 0.8;
                if (!free.contains(cx + d * Math.cos(ang), cy + d * Math.sin(ang))) break;
            }
            minD = Math.min(minD, d - 0.8);
        }
        return Math.max(0, minD);
    }

    private static Ring buildPoolAtSpot(Area freeArea, PoleSpot spot, double targetRadius, Random rng) {
        double r = Math.min(targetRadius, spot.radius() * 0.72);
        if (r < 2.0) return null;
        int nPts = 20;
        double rot = rng.nextDouble() * Math.PI;
        List<LayoutGeometry.Point> base = new ArrayList<>(nPts);
        for (int i = 0; i < nPts; i++) {
            double t = 2.0 * Math.PI * i / nPts;
            double bx = r * (1.0 + 0.12 * Math.cos(2 * t)) * Math.cos(t);
            double by = r * 0.82 * Math.sin(t);
            base.add(new LayoutGeometry.Point(
                    spot.x() + bx * Math.cos(rot) - by * Math.sin(rot),
                    spot.y() + bx * Math.sin(rot) + by * Math.cos(rot)));
        }
        for (double s : new double[]{1.0, 0.75, 0.55}) {
            if (r * s < 2.0) return null;
            List<LayoutGeometry.Point> cand = new ArrayList<>(nPts);
            boolean inside = true;
            for (LayoutGeometry.Point p : base) {
                double px = spot.x() + (p.x() - spot.x()) * s;
                double py = spot.y() + (p.y() - spot.y()) * s;
                if (!freeArea.contains(px, py)) {
                    inside = false;
                    break;
                }
                cand.add(new LayoutGeometry.Point(px, py));
            }
            if (inside && !hasSelfIntersection(cand)) return new Ring(cand);
        }
        return null;
    }

    private record PoissonResult(List<LayoutGeometry.Point> placed, int rejected) {}

    private record GuideLine(LayoutGeometry.Point a, LayoutGeometry.Point b, double nx, double ny) {
        double length() {
            return dist(a, b);
        }
    }

    private record ClearDisk(double x, double y, double r) {
        boolean contains(double px, double py) {
            double dx = px - x, dy = py - y;
            return dx * dx + dy * dy < r * r;
        }
    }

    /**
     * Landscape-architecture planting engine combining rhythmic linear tree rows ({@code 列植/夹道树列})
     * and asymmetric 3–6 tree canopy groves ({@code 丛植/三五成丛}) while preserving open sunlit lawn clearings.
     */
    private static PoissonResult plantStructuredTrees(
            Area treeFreeArea,
            List<LayoutGeometry.Point> parcelRing,
            double effectivePerim,
            List<LayoutGeometry.Road> localRoads,
            List<Ring> parcelGardens,
            Ring parcelPool,
            double dominantAngle,
            Settings settings,
            int limit,
            Random rng) {
        Rectangle2D bounds = treeFreeArea.getBounds2D();
        if (bounds.isEmpty() || limit <= 0) return new PoissonResult(List.of(), 0);

        TreePattern pattern = settings.treePattern();
        double baseSpacing = settings.treeSpacing();
        double rowStep = Math.max(3.8, baseSpacing * 0.90);
        double groveIntraDist = Math.max(2.3, baseSpacing * 0.44);
        double groveInterDist = Math.max(9.5, baseSpacing * 1.95);

        List<LayoutGeometry.Point> placed = new ArrayList<>();
        List<LayoutGeometry.Point> rowTrees = new ArrayList<>();
        int rejected = 0;

        // ── Phase 1: Rhythmic Linear Tree Rows (列植) ─────────────────────────
        if (pattern == TreePattern.NATURAL_MIX || pattern == TreePattern.ROWS_ONLY) {
            List<GuideLine> guides = collectTreeRowGuides(
                    treeFreeArea, parcelRing, effectivePerim, localRoads, parcelGardens, dominantAngle, settings, pattern);
            int maxRowBudget = pattern == TreePattern.ROWS_ONLY
                    ? limit
                    : Math.max(6, Math.min(limit, (int) Math.round(
                            (bounds.getWidth() * bounds.getHeight()) / (baseSpacing * baseSpacing * 2.4))));

            for (GuideLine g : guides) {
                if (placed.size() >= maxRowBudget || placed.size() >= limit) break;
                double len = g.length();
                if (len < rowStep * 1.9) continue;

                double ux = (g.b().x() - g.a().x()) / len;
                double uy = (g.b().y() - g.a().y()) / len;
                int count = (int) Math.floor((len - 2.0) / rowStep) + 1;
                if (count < 3) continue;
                double startPad = 0.5 * (len - (count - 1) * rowStep);

                List<LayoutGeometry.Point> currentRun = new ArrayList<>();
                for (int k = 0; k < count; k++) {
                    double s = startPad + k * rowStep;
                    double jitter = (rng.nextDouble() - 0.5) * 0.18;
                    double px = g.a().x() + ux * s + g.nx() * jitter;
                    double py = g.a().y() + uy * s + g.ny() * jitter;
                    LayoutGeometry.Point cand = new LayoutGeometry.Point(px, py);

                    if (treeFreeArea.contains(px, py) && isClearOfList(cand, placed, rowStep * 0.84)) {
                        currentRun.add(cand);
                    } else {
                        rejected++;
                        if (currentRun.size() >= 3) {
                            for (LayoutGeometry.Point rp : currentRun) {
                                if (placed.size() >= maxRowBudget || placed.size() >= limit) break;
                                placed.add(rp);
                                rowTrees.add(rp);
                            }
                        }
                        currentRun.clear();
                    }
                }
                if (currentRun.size() >= 3) {
                    for (LayoutGeometry.Point rp : currentRun) {
                        if (placed.size() >= maxRowBudget || placed.size() >= limit) break;
                        placed.add(rp);
                        rowTrees.add(rp);
                    }
                }
            }
        }

        // ── Phase 2: Waterside Willow/Canopy Clump (水畔丛植) ─────────────────
        if (parcelPool != null && pattern != TreePattern.ROWS_ONLY && placed.size() < limit) {
            LayoutGeometry.Point pc = centroid(parcelPool.points());
            double baseAng = rng.nextDouble() * 2.0 * Math.PI;
            int nPts = parcelPool.points().size();
            List<LayoutGeometry.Point> waterClump = new ArrayList<>();
            for (int k = 0; k < nPts && waterClump.size() < 4; k++) {
                LayoutGeometry.Point wp = parcelPool.points().get(k);
                double ang = Math.atan2(wp.y() - pc.y(), wp.x() - pc.x());
                double diff = Math.abs(normalizeAngleDiff(ang - baseAng));
                if (diff > 1.05) continue;
                double d = Math.hypot(wp.x() - pc.x(), wp.y() - pc.y());
                if (d < 0.5) continue;
                double px = wp.x() + (wp.x() - pc.x()) / d * 2.2;
                double py = wp.y() + (wp.y() - pc.y()) / d * 2.2;
                LayoutGeometry.Point cand = new LayoutGeometry.Point(px, py);
                if (treeFreeArea.contains(px, py)
                        && isClearOfList(cand, placed, groveIntraDist * 1.25)
                        && isClearOfList(cand, waterClump, groveIntraDist)) {
                    waterClump.add(cand);
                }
            }
            if (waterClump.size() >= 2) {
                for (LayoutGeometry.Point pt : waterClump) {
                    if (placed.size() >= limit) break;
                    placed.add(pt);
                }
            }
        }

        // ── Phase 3: Naturalistic Multi-Tree Groves (三五成丛 + 阳光草坪留白) ──
        if ((pattern == TreePattern.NATURAL_MIX || pattern == TreePattern.GROVES_ONLY) && placed.size() < limit) {
            List<ClearDisk> sunlitClearings = new ArrayList<>();
            if (!parcelGardens.isEmpty()) {
                int checkedGardens = 0;
                for (Ring g : parcelGardens) {
                    if (checkedGardens >= 3) break;
                    if (polygonArea(g.points()) < 220.0) continue;
                    checkedGardens++;
                    Area ga = ringToArea(g.points());
                    PoleSpot heart = findPoleOfInaccessibilityFast(ga, bboxOf(g.points()));
                    if (heart != null && heart.radius() >= 5.0) {
                        sunlitClearings.add(new ClearDisk(
                                heart.x(), heart.y(), Math.min(heart.radius() * 0.58, 10.5)));
                    }
                }
            } else if (bounds.getWidth() * bounds.getHeight() >= 750.0) {
                PoleSpot heart = findPoleOfInaccessibilityFast(
                        treeFreeArea,
                        new BBox(bounds.getMinX(), bounds.getMinY(), bounds.getMaxX(), bounds.getMaxY()));
                if (heart != null && heart.radius() >= 7.5) {
                    sunlitClearings.add(new ClearDisk(
                            heart.x(), heart.y(), Math.min(heart.radius() * 0.45, 11.0)));
                }
            }

            double sampleStep = Math.max(4.8, groveIntraDist * 1.25);
            record ScoredAnchor(LayoutGeometry.Point pt, double score) {}
            List<ScoredAnchor> anchors = new ArrayList<>();
            for (double y = bounds.getMinY() + sampleStep * 0.5; y < bounds.getMaxY(); y += sampleStep) {
                for (double x = bounds.getMinX() + sampleStep * 0.5; x < bounds.getMaxX(); x += sampleStep) {
                    double jx = x + (rng.nextDouble() - 0.5) * sampleStep * 0.55;
                    double jy = y + (rng.nextDouble() - 0.5) * sampleStep * 0.55;
                    if (!treeFreeArea.contains(jx, jy)) continue;
                    boolean inClearing = false;
                    for (ClearDisk cd : sunlitClearings) {
                        if (cd.contains(jx, jy)) {
                            inClearing = true;
                            break;
                        }
                    }
                    if (inClearing) continue;

                    // Fast 4-point probe: favor lawn edges/corners (within ~4.8m of boundary) over deep interior
                    boolean nearEdge = !treeFreeArea.contains(jx + 4.8, jy)
                            || !treeFreeArea.contains(jx - 4.8, jy)
                            || !treeFreeArea.contains(jx, jy + 4.8)
                            || !treeFreeArea.contains(jx, jy - 4.8);
                    double edgeBonus = nearEdge ? 1.35 : 0.75;
                    anchors.add(new ScoredAnchor(new LayoutGeometry.Point(jx, jy), edgeBonus + rng.nextDouble()));
                }
            }
            anchors.sort(Comparator.comparingDouble(ScoredAnchor::score).reversed());

            List<LayoutGeometry.Point> groveCenters = new ArrayList<>();
            for (ScoredAnchor sa : anchors) {
                if (placed.size() >= limit) break;
                LayoutGeometry.Point anchor = sa.pt();
                if (!isClearOfList(anchor, groveCenters, groveInterDist)) continue;
                if (!isClearOfList(anchor, rowTrees, baseSpacing * 1.12)) continue;
                if (!isClearOfList(anchor, placed, groveIntraDist * 1.45)) continue;

                int targetGroveSize = pattern == TreePattern.GROVES_ONLY
                        ? (3 + rng.nextInt(5))   // 3..7 trees
                        : (3 + rng.nextInt(4));  // 3..6 trees
                double driftAxis = dominantAngle + (rng.nextDouble() - 0.5) * 1.4;

                List<LayoutGeometry.Point> grove = new ArrayList<>(targetGroveSize);
                grove.add(anchor);

                for (int member = 1; member < targetGroveSize; member++) {
                    boolean addedMember = false;
                    for (int att = 0; att < 18; att++) {
                        LayoutGeometry.Point parent = grove.get(rng.nextInt(grove.size()));
                        double sideSign = (att % 2 == 0) ? 1.0 : -1.0;
                        double ang = driftAxis + sideSign * (rng.nextDouble() * 1.15) + (rng.nextDouble() - 0.5) * 0.5;
                        double rad = groveIntraDist * (1.0 + 0.44 * rng.nextDouble());
                        double cx = parent.x() + rad * Math.cos(ang);
                        double cy = parent.y() + rad * Math.sin(ang);
                        if (!treeFreeArea.contains(cx, cy)) {
                            rejected++;
                            continue;
                        }
                        LayoutGeometry.Point cand = new LayoutGeometry.Point(cx, cy);
                        if (!isClearOfList(cand, grove, groveIntraDist)
                                || !isClearOfList(cand, rowTrees, baseSpacing * 0.92)
                                || !isClearOfList(cand, placed, groveIntraDist * 1.35)) {
                            rejected++;
                            continue;
                        }
                        grove.add(cand);
                        addedMember = true;
                        break;
                    }
                    if (!addedMember && grove.size() >= 3) break;
                }

                if (grove.size() >= 3) {
                    groveCenters.add(anchor);
                    for (LayoutGeometry.Point gp : grove) {
                        if (placed.size() >= limit) break;
                        placed.add(gp);
                    }
                }
            }
        }

        // ── Phase 4: Disconnected Courtyard Pocket Guarantee ─────────────────
        // Ensures isolated smaller courtyards (too compact for a 3-tree row or full grove) still receive
        // a tasteful 2-tree pair or 1 specimen focal tree rather than being left completely empty.
        if (placed.size() < limit) {
            for (PolygonWithHoles pocket : decomposeArea(treeFreeArea)) {
                if (placed.size() >= limit) break;
                BBox pocketBox = bboxOf(pocket.outer());
                if (pocketBox.width() * pocketBox.height() < 20.0) continue;
                boolean maybeHasTree = false;
                for (LayoutGeometry.Point tp : placed) {
                    if (tp.x() >= pocketBox.minX() && tp.x() <= pocketBox.maxX()
                            && tp.y() >= pocketBox.minY() && tp.y() <= pocketBox.maxY()) {
                        maybeHasTree = true;
                        break;
                    }
                }
                if (maybeHasTree && polygonArea(pocket.outer()) < 180.0) continue;
                if (polygonArea(pocket.outer()) < 20.0) continue;

                Area pocketArea = ringToArea(pocket.outer());
                for (List<LayoutGeometry.Point> hole : pocket.holes()) {
                    pocketArea.subtract(ringToArea(hole));
                }
                boolean hasTree = false;
                for (LayoutGeometry.Point tp : placed) {
                    if (tp.x() >= pocketBox.minX() && tp.x() <= pocketBox.maxX()
                            && tp.y() >= pocketBox.minY() && tp.y() <= pocketBox.maxY()
                            && pocketArea.contains(tp.x(), tp.y())) {
                        hasTree = true;
                        break;
                    }
                }
                if (hasTree) continue;

                LayoutGeometry.Point focal = interiorProbePoint(pocket.outer(), pocketArea);
                double minClear = pattern == TreePattern.ROWS_ONLY ? rowStep * 0.85 : groveIntraDist;
                if (pocketArea.contains(focal.x(), focal.y()) && isClearOfList(focal, placed, minClear)) {
                    placed.add(focal);
                    if (pattern != TreePattern.ROWS_ONLY && placed.size() < limit) {
                        for (int k = 0; k < 8; k++) {
                            double ang = dominantAngle + k * (Math.PI / 4.0);
                            LayoutGeometry.Point mate = new LayoutGeometry.Point(
                                    focal.x() + groveIntraDist * 1.08 * Math.cos(ang),
                                    focal.y() + groveIntraDist * 1.08 * Math.sin(ang));
                            if (pocketArea.contains(mate.x(), mate.y()) && isClearOfList(mate, placed, groveIntraDist)) {
                                placed.add(mate);
                                break;
                            }
                        }
                    }
                }
            }
        }

        return new PoissonResult(List.copyOf(placed), rejected);
    }

    private static List<GuideLine> collectTreeRowGuides(
            Area treeFreeArea,
            List<LayoutGeometry.Point> parcelRing,
            double effectivePerim,
            List<LayoutGeometry.Road> localRoads,
            List<Ring> parcelGardens,
            double dominantAngle,
            Settings settings,
            TreePattern pattern) {
        List<GuideLine> guides = new ArrayList<>();
        double minGuideLen = Math.max(11.0, settings.treeSpacing() * 1.85);

        // 1. Roadside double-sided boulevard alignments
        for (LayoutGeometry.Road rd : localRoads) {
            List<GuideLine> chains = extractStraightChains(rd.centerline(), false, minGuideLen);
            double offset = rd.width() * 0.5 + settings.roadClearance() + 1.05;
            for (GuideLine ch : chains) {
                guides.add(offsetGuide(ch, offset));
                guides.add(offsetGuide(ch, -offset));
            }
        }

        // 2. Straight promenade edges along courtyard gardens
        for (Ring garden : parcelGardens) {
            Area gArea = ringToArea(garden.points());
            List<GuideLine> chains = extractStraightChains(garden.points(), true, minGuideLen);
            chains.sort(Comparator.comparingDouble(GuideLine::length).reversed());
            int maxEdgesForGarden = pattern == TreePattern.ROWS_ONLY ? chains.size() : Math.min(2, chains.size());
            int taken = 0;
            for (GuideLine ch : chains) {
                if (taken >= maxEdgesForGarden) break;
                double mx = 0.5 * (ch.a().x() + ch.b().x());
                double my = 0.5 * (ch.a().y() + ch.b().y());
                double sign = gArea.contains(mx + ch.nx() * 1.2, my + ch.ny() * 1.2) ? 1.0 : -1.0;
                guides.add(offsetGuide(ch, sign * 1.25));
                taken++;
            }
        }

        // 3. Parcel perimeter / formal avenue guides when no roads or gardens already provided guides
        if (guides.isEmpty() || pattern == TreePattern.ROWS_ONLY) {
            Area pArea = ringToArea(parcelRing);
            double inset = Math.max(1.8, effectivePerim + 1.4);
            List<GuideLine> pChains = extractStraightChains(parcelRing, true, minGuideLen);
            pChains.sort(Comparator.comparingDouble(GuideLine::length).reversed());
            int cap = pattern == TreePattern.ROWS_ONLY ? pChains.size() : Math.min(2, pChains.size());
            for (int i = 0; i < cap; i++) {
                GuideLine ch = pChains.get(i);
                double mx = 0.5 * (ch.a().x() + ch.b().x());
                double my = 0.5 * (ch.a().y() + ch.b().y());
                double sign = pArea.contains(mx + ch.nx() * 1.5, my + ch.ny() * 1.5) ? 1.0 : -1.0;
                guides.add(offsetGuide(ch, sign * inset));
            }

            if (pattern == TreePattern.ROWS_ONLY) {
                Rectangle2D b = treeFreeArea.getBounds2D();
                double cx = b.getCenterX(), cy = b.getCenterY();
                double diag = Math.hypot(b.getWidth(), b.getHeight());
                double ux = Math.cos(dominantAngle), uy = Math.sin(dominantAngle);
                double nx = -uy, ny = ux;
                double rowGap = Math.max(10.0, settings.treeSpacing() * 2.2);
                int bands = (int) Math.floor(diag / (2.0 * rowGap));
                for (int k = -bands; k <= bands; k++) {
                    double bx = cx + nx * (k * rowGap);
                    double by = cy + ny * (k * rowGap);
                    LayoutGeometry.Point p0 = new LayoutGeometry.Point(bx - ux * diag * 0.5, by - uy * diag * 0.5);
                    LayoutGeometry.Point p1 = new LayoutGeometry.Point(bx + ux * diag * 0.5, by + uy * diag * 0.5);
                    guides.add(new GuideLine(p0, p1, nx, ny));
                }
            }
        }

        return guides;
    }

    private static GuideLine offsetGuide(GuideLine g, double offset) {
        return new GuideLine(
                new LayoutGeometry.Point(g.a().x() + g.nx() * offset, g.a().y() + g.ny() * offset),
                new LayoutGeometry.Point(g.b().x() + g.nx() * offset, g.b().y() + g.ny() * offset),
                g.nx(),
                g.ny());
    }

    private static List<GuideLine> extractStraightChains(
            List<LayoutGeometry.Point> pts, boolean closed, double minLen) {
        int n = pts.size();
        if (n < 2) return List.of();
        int segCount = closed ? n : n - 1;
        List<GuideLine> out = new ArrayList<>();

        LayoutGeometry.Point chainStart = pts.get(0);
        LayoutGeometry.Point chainEnd = pts.get(1 % n);
        double refAng = Math.atan2(chainEnd.y() - chainStart.y(), chainEnd.x() - chainStart.x());

        for (int i = 1; i < segCount; i++) {
            LayoutGeometry.Point a = pts.get(i);
            LayoutGeometry.Point b = pts.get((i + 1) % n);
            if (dist(a, b) < 0.5) continue;
            double ang = Math.atan2(b.y() - a.y(), b.x() - a.x());
            if (Math.abs(normalizeAngleDiff(ang - refAng)) <= Math.toRadians(14.0)) {
                chainEnd = b;
            } else {
                addGuideIfLong(out, chainStart, chainEnd, minLen);
                chainStart = a;
                chainEnd = b;
                refAng = ang;
            }
        }
        addGuideIfLong(out, chainStart, chainEnd, minLen);
        return out;
    }

    private static void addGuideIfLong(
            List<GuideLine> out, LayoutGeometry.Point a, LayoutGeometry.Point b, double minLen) {
        double len = dist(a, b);
        if (len >= minLen) {
            double ux = (b.x() - a.x()) / len;
            double uy = (b.y() - a.y()) / len;
            out.add(new GuideLine(a, b, -uy, ux));
        }
    }

    private static double normalizeAngleDiff(double d) {
        while (d > Math.PI) d -= 2.0 * Math.PI;
        while (d < -Math.PI) d += 2.0 * Math.PI;
        return d;
    }

    private static boolean isClearOfList(
            LayoutGeometry.Point pt, List<LayoutGeometry.Point> existing, double minDist) {
        double minSq = minDist * minDist;
        for (LayoutGeometry.Point q : existing) {
            double dx = pt.x() - q.x();
            double dy = pt.y() - q.y();
            if (dx * dx + dy * dy < minSq) return false;
        }
        return true;
    }

    private static PoissonResult poissonTreesInArea(Area free, double minDist, int limit, Random rng) {
        Rectangle2D b = free.getBounds2D();
        if (b.isEmpty()) return new PoissonResult(List.of(), 0);

        double cell = Math.max(0.5, minDist / Math.sqrt(2.0));
        int cols = Math.max(1, (int) Math.ceil(b.getWidth() / cell));
        int rows = Math.max(1, (int) Math.ceil(b.getHeight() / cell));
        if ((long) cols * rows > 300_000L) {
            double scale = Math.sqrt((double) cols * rows / 300_000.0);
            cols = Math.max(1, (int) Math.ceil(cols / scale));
            rows = Math.max(1, (int) Math.ceil(rows / scale));
            cell = Math.max(b.getWidth() / cols, b.getHeight() / rows);
        }

        LayoutGeometry.Point[] grid = new LayoutGeometry.Point[cols * rows];
        List<LayoutGeometry.Point> active = new ArrayList<>();
        List<LayoutGeometry.Point> placed = new ArrayList<>();
        int rejected = 0;

        List<LayoutGeometry.Point> seeds = new ArrayList<>();
        double seedStep = Math.max(3.0, minDist * 0.9);
        for (double y = b.getMinY() + seedStep * 0.5; y < b.getMaxY(); y += seedStep) {
            for (double x = b.getMinX() + seedStep * 0.5; x < b.getMaxX(); x += seedStep) {
                if (free.contains(x, y)) seeds.add(new LayoutGeometry.Point(x, y));
            }
        }
        Collections.shuffle(seeds, rng);

        for (LayoutGeometry.Point seed : seeds) {
            if (placed.size() >= limit) break;
            if (tooClose(seed, grid, b.getMinX(), b.getMinY(), cell, cols, rows, minDist)) continue;
            insertPoint(seed, grid, b.getMinX(), b.getMinY(), cell, cols, rows, active, placed);

            while (!active.isEmpty() && placed.size() < limit) {
                int idx = rng.nextInt(active.size());
                LayoutGeometry.Point origin = active.get(idx);
                boolean found = false;
                for (int att = 0; att < POISSON_ATTEMPTS; att++) {
                    double ang = rng.nextDouble() * 2.0 * Math.PI;
                    double rad = minDist * (1.0 + rng.nextDouble());
                    double cx = origin.x() + rad * Math.cos(ang);
                    double cy = origin.y() + rad * Math.sin(ang);
                    if (!free.contains(cx, cy)) {
                        rejected++;
                        continue;
                    }
                    LayoutGeometry.Point cand = new LayoutGeometry.Point(cx, cy);
                    if (tooClose(cand, grid, b.getMinX(), b.getMinY(), cell, cols, rows, minDist)) {
                        rejected++;
                        continue;
                    }
                    insertPoint(cand, grid, b.getMinX(), b.getMinY(), cell, cols, rows, active, placed);
                    found = true;
                    break;
                }
                if (!found) active.remove(idx);
            }
        }
        return new PoissonResult(List.copyOf(placed), rejected);
    }

    private static void insertPoint(
            LayoutGeometry.Point p, LayoutGeometry.Point[] grid,
            double minX, double minY, double cell, int cols, int rows,
            List<LayoutGeometry.Point> active, List<LayoutGeometry.Point> placed) {
        int col = Math.max(0, Math.min(cols - 1, (int) Math.floor((p.x() - minX) / cell)));
        int row = Math.max(0, Math.min(rows - 1, (int) Math.floor((p.y() - minY) / cell)));
        grid[row * cols + col] = p;
        active.add(p);
        placed.add(p);
    }

    private static boolean tooClose(
            LayoutGeometry.Point p, LayoutGeometry.Point[] grid,
            double minX, double minY, double cell, int cols, int rows, double minDist) {
        int col = Math.max(0, Math.min(cols - 1, (int) Math.floor((p.x() - minX) / cell)));
        int row = Math.max(0, Math.min(rows - 1, (int) Math.floor((p.y() - minY) / cell)));
        double minSq = minDist * minDist;
        for (int dr = -2; dr <= 2; dr++) {
            for (int dc = -2; dc <= 2; dc++) {
                int r2 = row + dr, c2 = col + dc;
                if (r2 < 0 || r2 >= rows || c2 < 0 || c2 >= cols) continue;
                LayoutGeometry.Point q = grid[r2 * cols + c2];
                if (q != null) {
                    double dx = p.x() - q.x(), dy = p.y() - q.y();
                    if (dx * dx + dy * dy < minSq) return true;
                }
            }
        }
        return false;
    }

    // ── Pure Geometric Utilities ─────────────────────────────────────────────

    private record BBox(double minX, double minY, double maxX, double maxY) {
        double width() { return maxX - minX; }
        double height() { return maxY - minY; }
        boolean overlaps(BBox o, double margin) {
            return o.maxX >= minX - margin && o.minX <= maxX + margin
                    && o.maxY >= minY - margin && o.minY <= maxY + margin;
        }
    }

    private static double computeDominantAngle(
            List<List<LayoutGeometry.Point>> buildings, List<LayoutGeometry.Point> parcelRing) {
        List<List<LayoutGeometry.Point>> source = buildings.isEmpty() ? List.of(parcelRing) : buildings;
        double bestLen = -1;
        double bestAng = 0;
        for (List<LayoutGeometry.Point> ring : source) {
            for (int i = 0; i < ring.size(); i++) {
                LayoutGeometry.Point a = ring.get(i), b = ring.get((i + 1) % ring.size());
                double len = dist(a, b);
                if (len > bestLen) {
                    bestLen = len;
                    bestAng = Math.atan2(b.y() - a.y(), b.x() - a.x());
                }
            }
        }
        return bestAng;
    }

    private static List<LayoutGeometry.Point> simplifyClosedRdp(List<LayoutGeometry.Point> ring, double eps) {
        if (ring.size() <= 4) return ring;
        int iA = 0, iB = ring.size() / 2;
        double maxD = -1;
        for (int i = 0; i < ring.size(); i++) {
            double d = dist(ring.get(0), ring.get(i));
            if (d > maxD) {
                maxD = d;
                iB = i;
            }
        }
        for (int i = 0; i < ring.size(); i++) {
            double d = dist(ring.get(iB), ring.get(i));
            if (d > maxD) {
                maxD = d;
                iA = i;
            }
        }
        int start = Math.min(iA, iB), mid = Math.max(iA, iB);
        if (start == mid) return ring;

        List<LayoutGeometry.Point> arc1 = new ArrayList<>(ring.subList(start, mid + 1));
        List<LayoutGeometry.Point> arc2 = new ArrayList<>(ring.subList(mid, ring.size()));
        arc2.addAll(ring.subList(0, start + 1));

        List<LayoutGeometry.Point> s1 = rdpOpen(arc1, eps);
        List<LayoutGeometry.Point> s2 = rdpOpen(arc2, eps);
        List<LayoutGeometry.Point> out = new ArrayList<>(s1.size() + s2.size() - 2);
        out.addAll(s1.subList(0, s1.size() - 1));
        out.addAll(s2.subList(0, s2.size() - 1));
        return out;
    }

    private static List<LayoutGeometry.Point> rdpOpen(List<LayoutGeometry.Point> pts, double eps) {
        if (pts.size() <= 2) return pts;
        LayoutGeometry.Point a = pts.get(0), b = pts.get(pts.size() - 1);
        double maxD = -1;
        int idx = 0;
        for (int i = 1; i < pts.size() - 1; i++) {
            double d = pointSegmentDistance(pts.get(i), a, b);
            if (d > maxD) {
                maxD = d;
                idx = i;
            }
        }
        if (maxD > eps) {
            List<LayoutGeometry.Point> l = rdpOpen(pts.subList(0, idx + 1), eps);
            List<LayoutGeometry.Point> r = rdpOpen(pts.subList(idx, pts.size()), eps);
            List<LayoutGeometry.Point> res = new ArrayList<>(l.size() + r.size() - 1);
            res.addAll(l.subList(0, l.size() - 1));
            res.addAll(r);
            return res;
        }
        return List.of(a, b);
    }

    private static double pointSegmentDistance(LayoutGeometry.Point p, LayoutGeometry.Point a, LayoutGeometry.Point b) {
        double dx = b.x() - a.x(), dy = b.y() - a.y();
        double lenSq = dx * dx + dy * dy;
        double t = lenSq < 1e-12 ? 0.0 : Math.max(0.0, Math.min(1.0, ((p.x() - a.x()) * dx + (p.y() - a.y()) * dy) / lenSq));
        return Math.hypot(a.x() + t * dx - p.x(), a.y() + t * dy - p.y());
    }

    private static List<LayoutGeometry.Point> cleanOpenRing(List<LayoutGeometry.Point> ring) {
        List<LayoutGeometry.Point> out = new ArrayList<>(ring.size());
        for (LayoutGeometry.Point p : ring) {
            if (out.isEmpty() || dist(out.get(out.size() - 1), p) > 1e-5) {
                out.add(p);
            }
        }
        if (out.size() > 1 && dist(out.get(0), out.get(out.size() - 1)) <= 1e-5) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private static Area ringToArea(List<LayoutGeometry.Point> ring) {
        return new Area(closedPath(ring));
    }

    private static Path2D.Double closedPath(List<LayoutGeometry.Point> ring) {
        Path2D.Double p = new Path2D.Double();
        for (int i = 0; i < ring.size(); i++) {
            if (i == 0) p.moveTo(ring.get(i).x(), ring.get(i).y());
            else p.lineTo(ring.get(i).x(), ring.get(i).y());
        }
        p.closePath();
        return p;
    }

    private static Path2D.Double openPath(List<LayoutGeometry.Point> pts) {
        Path2D.Double p = new Path2D.Double();
        for (int i = 0; i < pts.size(); i++) {
            if (i == 0) p.moveTo(pts.get(i).x(), pts.get(i).y());
            else p.lineTo(pts.get(i).x(), pts.get(i).y());
        }
        return p;
    }

    private static BBox bboxOf(List<LayoutGeometry.Point> pts) {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (LayoutGeometry.Point p : pts) {
            minX = Math.min(minX, p.x());
            minY = Math.min(minY, p.y());
            maxX = Math.max(maxX, p.x());
            maxY = Math.max(maxY, p.y());
        }
        return new BBox(minX, minY, maxX, maxY);
    }

    private static LayoutGeometry.Point centroid(List<LayoutGeometry.Point> ring) {
        double sx = 0, sy = 0;
        for (LayoutGeometry.Point p : ring) {
            sx += p.x();
            sy += p.y();
        }
        return new LayoutGeometry.Point(sx / ring.size(), sy / ring.size());
    }

    private static double polygonArea(List<LayoutGeometry.Point> ring) {
        double sum = 0;
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            LayoutGeometry.Point a = ring.get(i), b = ring.get((i + 1) % n);
            sum += a.x() * b.y() - b.x() * a.y();
        }
        return Math.abs(sum) * 0.5;
    }

    private static double dist(LayoutGeometry.Point a, LayoutGeometry.Point b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }

    // ── Canopy-Linked Multi-Surface Hierarchy (Wood / Grass / Grassland / Garden) ──

    private static List<Ring> classifyAndCarveGreenPatches(
            List<Ring> rawGardens,
            List<LayoutGeometry.Point> parcelTrees,
            Ring parcelPool,
            Area lawnAllowed,
            Settings settings) {
        GreenPalette palette = settings.greenPalette();
        if (palette == GreenPalette.UNIFORM_GARDEN) {
            return rawGardens.stream()
                    .map(r -> new Ring(r.points(), GreenSurface.GARDEN))
                    .toList();
        }

        double canopyR = Math.max(3.2, settings.treeSpacing() * 0.48);
        double groveLinkDist = Math.max(5.4, settings.treeSpacing() * 0.78);
        List<Ring> out = new ArrayList<>(rawGardens.size() + 3);

        for (Ring base : rawGardens) {
            List<LayoutGeometry.Point> pts = base.points();
            double patchArea = polygonArea(pts);
            BBox box = bboxOf(pts);
            Area patchGeom = ringToArea(pts);

            List<LayoutGeometry.Point> treesInPatch = new ArrayList<>();
            for (LayoutGeometry.Point tp : parcelTrees) {
                if (tp.x() >= box.minX() && tp.x() <= box.maxX()
                        && tp.y() >= box.minY() && tp.y() <= box.maxY()
                        && patchGeom.contains(tp.x(), tp.y())) {
                    treesInPatch.add(tp);
                }
            }

            List<List<LayoutGeometry.Point>> clusters = clusterNearbyTrees(treesInPatch, groveLinkDist);
            int largestCluster = clusters.isEmpty() ? 0 : clusters.get(0).size();
            double estCanopyRatio = (treesInPatch.size() * Math.PI * canopyR * canopyR * 0.70) / Math.max(1.0, patchArea);

            // 1. Whole patch is canopy-dominated -> crisp natural=wood patch
            if (treesInPatch.size() >= 3 && (estCanopyRatio >= 0.48 || (largestCluster >= 4 && patchArea < 250.0))) {
                out.add(new Ring(pts, GreenSurface.WOOD));
                continue;
            }

            // 2. Large meadow (>= 300 m²) containing a dense 4+ tree grove + open sunlit clearing:
            //    carve a smooth corner/edge WOOD grove island ONLY if the remaining lawn stays 1 cohesive polygon!
            if (patchArea >= 300.0 && largestCluster >= 4) {
                List<Ring> carved = tryCarveWoodGrovesFromMeadow(
                        pts, patchGeom, patchArea, clusters, canopyR, parcelPool, lawnAllowed, settings);
                if (!carved.isEmpty()) {
                    out.addAll(carved);
                    continue;
                }
            }

            // 3. Cohesive unsplit open patch: deterministic functional tier (sibling strips always match!)
            GreenSurface role = assignOpenSurfaceRole(pts, patchArea, estCanopyRatio, parcelPool, palette);
            out.add(new Ring(pts, role));
        }

        return List.copyOf(out);
    }

    private static List<Ring> tryCarveWoodGrovesFromMeadow(
            List<LayoutGeometry.Point> meadowRing,
            Area meadowGeom,
            double meadowArea,
            List<List<LayoutGeometry.Point>> sortedClusters,
            double canopyR,
            Ring parcelPool,
            Area lawnAllowed,
            Settings settings) {
        int maxGrovesToCarve = meadowArea >= 900.0 ? 2 : 1;
        List<Area> diskAreas = new ArrayList<>();
        int carvedTrees = 0;
        int takenGroves = 0;

        for (List<LayoutGeometry.Point> cluster : sortedClusters) {
            if (takenGroves >= maxGrovesToCarve || cluster.size() < 4) break;
            for (LayoutGeometry.Point tp : cluster) {
                diskAreas.add(ringToArea(circlePolygon(tp.x(), tp.y(), canopyR * 1.15, 14)));
            }
            carvedTrees += cluster.size();
            takenGroves++;
        }
        if (diskAreas.isEmpty()) return List.of();

        Area rawWood = balancedUnion(diskAreas);
        rawWood = rollingBallClose(rawWood, canopyR * 0.72, meadowGeom);
        rawWood.intersect(meadowGeom);
        Area smoothWood = rollingBallOpen(rawWood, 1.8);
        if (smoothWood.isEmpty()) return List.of();

        double minWoodArea = Math.max(38.0, settings.minPatchArea());
        List<List<LayoutGeometry.Point>> validWoodRings = new ArrayList<>();
        List<Area> validWoodAreas = new ArrayList<>();
        for (PolygonWithHoles wp : decomposeArea(smoothWood)) {
            if (!wp.holes().isEmpty() || polygonArea(wp.outer()) < minWoodArea) continue;
            List<LayoutGeometry.Point> tidyW = simplifyBevelAndValidate(wp.outer(), meadowGeom, minWoodArea);
            if (tidyW != null) {
                validWoodRings.add(tidyW);
                validWoodAreas.add(strokeRingAndFill(tidyW, 0.32));
            }
        }
        if (validWoodRings.isEmpty()) return List.of();

        // Subtract carved wood islands (with a clean 0.32m seam) from the meadow
        Area remainingLawn = new Area(meadowGeom);
        remainingLawn.subtract(balancedUnion(validWoodAreas));
        Area smoothedLawn = rollingBallOpen(remainingLawn, 1.5);
        if (!smoothedLawn.isEmpty()) remainingLawn = smoothedLawn;

        List<PolygonWithHoles> lawnParts = new ArrayList<>();
        for (PolygonWithHoles lp : decomposeArea(remainingLawn)) {
            if (lp.holes().isEmpty() && polygonArea(lp.outer()) >= 110.0) {
                lawnParts.add(lp);
            }
        }
        // Anti-chaos invariant: NEVER split an open lawn into multiple fragmented pieces!
        if (lawnParts.size() != 1) {
            return List.of();
        }

        Area allowedRef = lawnAllowed != null ? lawnAllowed : meadowGeom;
        List<LayoutGeometry.Point> tidyLawn = simplifyBevelAndValidate(lawnParts.get(0).outer(), allowedRef, 100.0);
        if (tidyLawn == null) return List.of();

        Area finalLawnArea = ringToArea(tidyLawn);
        for (List<LayoutGeometry.Point> wr : validWoodRings) {
            Area inter = new Area(finalLawnArea);
            inter.intersect(ringToArea(wr));
            if (!inter.isEmpty()) {
                return List.of();
            }
        }

        double remArea = polygonArea(tidyLawn);
        double remCanopy = Math.max(0, carvedTrees > 0 ? 0.10 : 0.0);
        GreenSurface openRole = assignOpenSurfaceRole(
                tidyLawn, remArea, remCanopy, parcelPool, settings.greenPalette());

        List<Ring> result = new ArrayList<>(validWoodRings.size() + 1);
        result.add(new Ring(tidyLawn, openRole));
        for (List<LayoutGeometry.Point> wr : validWoodRings) {
            result.add(new Ring(wr, GreenSurface.WOOD));
        }
        return result;
    }

    private static GreenSurface assignOpenSurfaceRole(
            List<LayoutGeometry.Point> pts,
            double patchArea,
            double estCanopyRatio,
            Ring parcelPool,
            GreenPalette palette) {
        return switch (palette) {
            case UNIFORM_GARDEN -> GreenSurface.GARDEN;
            case MODERN_DUOTONE -> GreenSurface.GRASS;
            case NATURAL_ECOLOGY -> GreenSurface.GRASSLAND;
            case SMART_HIERARCHY -> {
                if (parcelPool != null && minRingDistance(pts, parcelPool.points()) <= 7.5) {
                    yield GreenSurface.GRASSLAND;
                }
                if (patchArea >= 620.0 && estCanopyRatio < 0.28) {
                    yield GreenSurface.GRASSLAND;
                }
                if (patchArea >= 135.0) {
                    yield GreenSurface.GRASS;
                }
                yield GreenSurface.GARDEN;
            }
        };
    }

    private static List<List<LayoutGeometry.Point>> clusterNearbyTrees(
            List<LayoutGeometry.Point> trees, double maxLinkDist) {
        int n = trees.size();
        if (n == 0) return List.of();
        boolean[] visited = new boolean[n];
        double linkSq = maxLinkDist * maxLinkDist;
        List<List<LayoutGeometry.Point>> clusters = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            if (visited[i]) continue;
            List<LayoutGeometry.Point> comp = new ArrayList<>();
            int[] queue = new int[n];
            int head = 0, tail = 0;
            visited[i] = true;
            queue[tail++] = i;
            while (head < tail) {
                int cur = queue[head++];
                LayoutGeometry.Point cp = trees.get(cur);
                comp.add(cp);
                for (int j = 0; j < n; j++) {
                    if (visited[j]) continue;
                    LayoutGeometry.Point np = trees.get(j);
                    double dx = cp.x() - np.x(), dy = cp.y() - np.y();
                    if (dx * dx + dy * dy <= linkSq) {
                        visited[j] = true;
                        queue[tail++] = j;
                    }
                }
            }
            clusters.add(comp);
        }
        clusters.sort(Comparator.comparingInt((List<LayoutGeometry.Point> c) -> c.size()).reversed());
        return clusters;
    }

    private static List<LayoutGeometry.Point> circlePolygon(double cx, double cy, double r, int sides) {
        List<LayoutGeometry.Point> pts = new ArrayList<>(sides);
        for (int i = 0; i < sides; i++) {
            double ang = (2.0 * Math.PI * i) / sides;
            pts.add(new LayoutGeometry.Point(cx + r * Math.cos(ang), cy + r * Math.sin(ang)));
        }
        return pts;
    }

    private static double minRingDistance(List<LayoutGeometry.Point> a, List<LayoutGeometry.Point> b) {
        double best = Double.POSITIVE_INFINITY;
        for (LayoutGeometry.Point pa : a) {
            for (int j = 0; j < b.size(); j++) {
                best = Math.min(best, pointSegmentDistance(pa, b.get(j), b.get((j + 1) % b.size())));
            }
        }
        return best;
    }

    private static String buildMessage(int trees, List<Ring> gardens, boolean hasPool) {
        StringBuilder sb = new StringBuilder("绿化预览：");
        if (trees > 0) sb.append(trees).append(" 棵乔木；");
        if (!gardens.isEmpty()) {
            int wood = 0, grass = 0, grassland = 0, garden = 0;
            for (Ring r : gardens) {
                switch (r.surface()) {
                    case WOOD -> wood++;
                    case GRASS -> grass++;
                    case GRASSLAND -> grassland++;
                    case GARDEN -> garden++;
                }
            }
            List<String> parts = new ArrayList<>(4);
            if (grass > 0) parts.add("阳光草坪 " + grass);
            if (wood > 0) parts.add("疏林树阵 " + wood);
            if (grassland > 0) parts.add("生态草甸 " + grassland);
            if (garden > 0) parts.add("宅间游园 " + garden);
            sb.append(gardens.size()).append(" 块绿地（").append(String.join(" / ", parts)).append("）；");
        }
        if (hasPool) sb.append("1 处中心水景；");
        if (trees == 0 && gardens.isEmpty() && !hasPool) {
            sb.append("当前地块建筑密度较高或退距过大，暂无可配绿空间（可调小退绿距离）。");
        }
        return sb.toString();
    }
}
