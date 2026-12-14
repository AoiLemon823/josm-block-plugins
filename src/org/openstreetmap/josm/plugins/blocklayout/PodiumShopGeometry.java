package org.openstreetmap.josm.plugins.blocklayout;

import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Architectural Chinese residential podium &amp; street-front retail generator ({@code 沿街连续底商与商业裙房引擎}).
 *
 * <p>Supports three authentic Chinese urban planning podium morphologies:
 * <ol>
 *   <li>{@link StyleMode#CONTINUOUS_PODIUM}: Continuous 1–2F commercial podium base along street frontages,
 *       split cleanly at 90° at community vehicle/pedestrian gates and set back at street corners
 *       (modern high-rise podium base style, e.g. 《中侨·柏宸纭栖》).</li>
 *   <li>{@link StyleMode#FLUSH_INFILL_LINK}: Zero-overlap flush front-apron &amp; gable-bridging podium that
 *       hugs front-row residential facades and links gaps between adjacent towers into a unified street wall
 *       (classic integrated residential retail style, e.g. 《德安家园》).</li>
 *   <li>{@link StyleMode#STANDALONE_BAYS}: Standalone rectangular/curved retail bars placed only in open
 *       street-front bays free of buildings.</li>
 * </ol>
 */
public final class PodiumShopGeometry {

    public enum StyleMode {
        CONTINUOUS_PODIUM("全沿街连续商业裙房（仅在路口与出入口断开）"),
        FLUSH_INFILL_LINK("嵌合连廊底商（贴合临街住宅前檐+串联山墙间隙）"),
        STANDALONE_BAYS("独立空档商铺（仅在无建筑空档分段生成）");

        private final String label;
        StyleMode(String label) { this.label = label; }
        public String label() { return label; }
        @Override public String toString() { return label; }
    }

    public record Settings(
            StyleMode styleMode,
            double streetSetbackM,
            double shopDepthM,
            double heightM,
            double cornerSetbackM,
            double roadClearanceM,
            double minSegmentLengthM,
            boolean skipServiceEdges) {

        public Settings(
                StyleMode styleMode,
                double streetSetbackM,
                double shopDepthM,
                double heightM,
                double cornerSetbackM,
                double roadClearanceM,
                double minSegmentLengthM) {
            this(styleMode, streetSetbackM, shopDepthM, heightM, cornerSetbackM, roadClearanceM, minSegmentLengthM, false);
        }

        public Settings {
            if (streetSetbackM < 0) throw new IllegalArgumentException("底商沿街后退不能为负。");
            if (shopDepthM < 2.5) throw new IllegalArgumentException("底商进深至少需要 2.5 米。");
            if (heightM <= 0) throw new IllegalArgumentException("底商高度必须大于 0。");
            if (cornerSetbackM < 0) throw new IllegalArgumentException("路口转角退让不能为负。");
            if (roadClearanceM < 0) throw new IllegalArgumentException("出入口退距不能为负。");
            if (minSegmentLengthM < 6.0) throw new IllegalArgumentException("单段底商最小面宽不能小于 6 米。");
        }
    }

    public record Result(List<LayoutGeometry.Footprint> shops, int skippedShort, String message) {}

    private static final double CORNER_BREAK_RAD = Math.toRadians(32.0);
    private static final double BUILDING_SIDE_GAP_M = 2.0;

    private PodiumShopGeometry() {}

    public static Result layout(
            List<LayoutGeometry.Parcel> parcels,
            List<LayoutGeometry.Footprint> existingBuildings,
            List<LayoutGeometry.Road> entranceAndServiceRoads,
            Settings settings) {
        return layout(parcels, existingBuildings, entranceAndServiceRoads, List.of(), settings);
    }

    public static Result layout(
            List<LayoutGeometry.Parcel> parcels,
            List<LayoutGeometry.Footprint> existingBuildings,
            List<LayoutGeometry.Road> entranceAndServiceRoads,
            List<LayoutGeometry.Road> parallelServiceAlleys,
            Settings settings) {
        if (parcels == null || parcels.isEmpty()) {
            throw new IllegalArgumentException("请先选择闭合小区地块。");
        }
        List<LayoutGeometry.Footprint> safeBuildings = existingBuildings == null ? List.of() : existingBuildings;
        List<LayoutGeometry.Road> safeRoads = entranceAndServiceRoads == null ? List.of() : entranceAndServiceRoads;
        List<LayoutGeometry.Road> serviceAlleys = parallelServiceAlleys == null ? List.of() : parallelServiceAlleys;

        List<LayoutGeometry.Footprint> placed = new ArrayList<>();
        int skippedShort = 0;

        for (LayoutGeometry.Parcel parcel : parcels) {
            List<LayoutGeometry.Point> raw = cleanRing(parcel.ring());
            if (raw.size() < 3) continue;
            List<LayoutGeometry.Point> ccw = signedArea(raw) >= 0 ? raw : reverse(raw);
            Area parcelArea = toArea(ccw);

            List<FrontageChain> chains = extractFrontageChains(ccw);
            if (chains.isEmpty()) continue;

            int numChains = chains.size();
            // In FLUSH_INFILL_LINK mode, pull front setback closer (<= 1.5m) if user kept a large setback so front aprons connect cleanly
            double effSetback = settings.styleMode() == StyleMode.FLUSH_INFILL_LINK
                    ? Math.min(settings.streetSetbackM(), 1.5)
                    : settings.streetSetbackM();
            double totalDepth = effSetback + settings.shopDepthM();

            Area localBuildingsUnion = null;
            if (settings.styleMode() == StyleMode.FLUSH_INFILL_LINK && !safeBuildings.isEmpty()) {
                localBuildingsUnion = new Area();
                BBox pb = bboxOf(ccw);
                for (LayoutGeometry.Footprint bld : safeBuildings) {
                    if (bld.ring() != null && bld.ring().size() >= 3 && pb.overlaps(bboxOf(bld.ring()), 5.0)) {
                        Path2D bp = toClosedPath(bld.ring());
                        Area ba = new Area(bp);
                        // 0.35m architectural expansion joint prevents JOSM "overlapping buildings" validator warnings
                        ba.add(new Area(new BasicStroke(0.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(bp)));
                        localBuildingsUnion.add(ba);
                    }
                }
            }

            for (int cIdx = 0; cIdx < numChains; cIdx++) {
                FrontageChain chain = chains.get(cIdx);
                if (chain.totalLength < settings.minSegmentLengthM()) {
                    skippedShort++;
                    continue;
                }
                if (settings.skipServiceEdges() && isPureServiceBackAlley(chain, serviceAlleys)) {
                    skippedShort++;
                    continue;
                }

                FrontageChain prevChain = chains.get((cIdx + numChains - 1) % numChains);
                FrontageChain nextChain = chains.get((cIdx + 1) % numChains);

                double startTrim = computeSafeCornerTrim(
                        prevChain.endTangent(), chain.startTangent(), totalDepth, settings.cornerSetbackM());
                double endTrim = computeSafeCornerTrim(
                        chain.endTangent(), nextChain.startTangent(), totalDepth, settings.cornerSetbackM());

                double sMin = startTrim;
                double sMax = chain.totalLength - endTrim;
                if (sMax - sMin < settings.minSegmentLengthM()) {
                    skippedShort++;
                    continue;
                }

                // Always cut crisp 90-degree gateway openings where entrance driveways cross the frontage!
                List<Interval> blocked = new ArrayList<>();
                for (LayoutGeometry.Road rd : safeRoads) {
                    collectRoadIntervalsOnChain(chain, rd, totalDepth, settings.roadClearanceM(), blocked);
                }

                if (settings.styleMode() == StyleMode.CONTINUOUS_PODIUM) {
                    List<Interval> spans = subtractIntervals(sMin, sMax, blocked);
                    for (Interval span : spans) {
                        if (span.length() < settings.minSegmentLengthM()) {
                            skippedShort++;
                            continue;
                        }
                        LayoutGeometry.Footprint ribbon = buildCleanRibbonSegment(
                                chain, span.start, span.end, effSetback, settings.shopDepthM());
                        if (ribbon != null && isInsideParcel(parcelArea, ribbon.ring())) {
                            placed.add(ribbon);
                        }
                    }
                } else if (settings.styleMode() == StyleMode.FLUSH_INFILL_LINK) {
                    List<Interval> spans = subtractIntervals(sMin, sMax, blocked);
                    for (Interval span : spans) {
                        if (span.length() < settings.minSegmentLengthM()) {
                            skippedShort++;
                            continue;
                        }
                        LayoutGeometry.Footprint baseRibbon = buildCleanRibbonSegment(
                                chain, span.start, span.end, effSetback, settings.shopDepthM());
                        if (baseRibbon == null) continue;

                        Area podiumArea = toArea(baseRibbon.ring());
                        podiumArea.intersect(parcelArea);
                        if (localBuildingsUnion != null && !localBuildingsUnion.isEmpty()) {
                            podiumArea.subtract(localBuildingsUnion);
                        }
                        // Prune razor-thin (< 2.0m) slivers while keeping flush front-aprons and gable-link bays intact!
                        List<LayoutGeometry.Footprint> flushPieces = extractCleanPodiumPolygons(
                                podiumArea, Math.max(24.0, settings.minSegmentLengthM() * 2.2));
                        placed.addAll(flushPieces);
                    }
                } else {
                    // STANDALONE_BAYS: place standalone bars only in empty bays free of buildings
                    for (LayoutGeometry.Footprint bld : safeBuildings) {
                        Interval hit = projectBuildingIntrusion(
                                chain, bld.ring(), effSetback - 1.0, totalDepth + 1.5, BUILDING_SIDE_GAP_M);
                        if (hit != null) blocked.add(hit);
                    }
                    List<Interval> spans = subtractIntervals(sMin, sMax, blocked);
                    for (Interval span : spans) {
                        if (span.length() < settings.minSegmentLengthM()) {
                            skippedShort++;
                            continue;
                        }
                        LayoutGeometry.Footprint ribbon = buildCleanRibbonSegment(
                                chain, span.start, span.end, effSetback, settings.shopDepthM());
                        if (ribbon != null && isInsideParcel(parcelArea, ribbon.ring()) && !overlapsAny(ribbon.ring(), safeBuildings)) {
                            placed.add(ribbon);
                        }
                    }
                }
            }
        }

        String msg = placed.isEmpty()
                ? "未找到可布置沿街底商的界面（可切换为“全沿街连续商业裙房”或调小后退/最小面宽）。"
                : "沿街底商预览 " + placed.size() + " 段（" + settings.styleMode().label() + "）· 左键确认落图，Ctrl+Z 撤销。";
        return new Result(List.copyOf(placed), skippedShort, msg);
    }

    /**
     * Extracts clean, sliver-free simple polygons from a flush-abutted podium Area.
     * Uses light morphological opening (R = 0.95m) on an auxiliary test to drop < 2m razor slivers
     * while preserving crisp straight walls against adjacent residential slabs!
     */
    private static List<LayoutGeometry.Footprint> extractCleanPodiumPolygons(Area rawPodium, double minAreaM2) {
        if (rawPodium.isEmpty()) return List.of();
        List<List<LayoutGeometry.Point>> contours = readOuterContours(rawPodium);
        List<LayoutGeometry.Footprint> out = new ArrayList<>();

        for (List<LayoutGeometry.Point> ring : contours) {
            double area = Math.abs(signedArea(ring));
            if (area < minAreaM2) continue;

            // Reject paper-thin slivers whose maximum width < 2.2m (e.g. a 1m crack along a facade)
            Area single = toArea(ring);
            if (!single.isSingular()) continue;
            Path2D boundary = new Path2D.Double();
            boundary.append(single.getPathIterator((AffineTransform) null, 0.2), false);
            Shape erodeTest = new BasicStroke(2.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(boundary);
            Area core = new Area(single);
            core.subtract(new Area(erodeTest));
            if (core.isEmpty()) continue; // Pure thin sliver < 2.1m wide -> discard!

            List<LayoutGeometry.Point> tidy = simplifyCollinear(ring, 0.18);
            if (tidy.size() >= 4 && !GreeneryGeometry.hasSelfIntersection(tidy)) {
                out.add(new LayoutGeometry.Footprint(tidy));
            }
        }
        return out;
    }

    private static List<List<LayoutGeometry.Point>> readOuterContours(Area area) {
        List<List<LayoutGeometry.Point>> all = new ArrayList<>();
        List<LayoutGeometry.Point> cur = null;
        double[] c = new double[6];
        PathIterator it = area.getPathIterator((AffineTransform) null, 0.15);
        while (!it.isDone()) {
            int t = it.currentSegment(c);
            if (t == PathIterator.SEG_MOVETO) {
                if (cur != null && cur.size() >= 3) all.add(cleanRing(cur));
                cur = new ArrayList<>();
                cur.add(new LayoutGeometry.Point(c[0], c[1]));
            } else if (t == PathIterator.SEG_LINETO && cur != null) {
                cur.add(new LayoutGeometry.Point(c[0], c[1]));
            } else if (t == PathIterator.SEG_CLOSE && cur != null) {
                if (cur.size() >= 3) all.add(cleanRing(cur));
                cur = null;
            }
            it.next();
        }
        if (cur != null && cur.size() >= 3) all.add(cleanRing(cur));

        // Keep only outer rings (positive/largest non-hole rings)
        List<List<LayoutGeometry.Point>> valid = new ArrayList<>();
        all.removeIf(r -> r.size() < 3 || Math.abs(signedArea(r)) < 2.0);
        all.sort(Comparator.comparingDouble((List<LayoutGeometry.Point> r) -> Math.abs(signedArea(r))).reversed());
        List<Area> areas = all.stream().map(PodiumShopGeometry::toArea).toList();
        for (int i = 0; i < all.size(); i++) {
            LayoutGeometry.Point pt = all.get(i).get(0);
            int depth = 0;
            for (int j = 0; j < i; j++) {
                if (areas.get(j).contains(pt.x(), pt.y())) depth++;
            }
            if ((depth & 1) == 0) valid.add(all.get(i));
        }
        return valid;
    }

    private static List<LayoutGeometry.Point> simplifyCollinear(List<LayoutGeometry.Point> ring, double tol) {
        List<LayoutGeometry.Point> cur = new ArrayList<>(ring);
        boolean changed = true;
        while (changed && cur.size() > 4) {
            changed = false;
            for (int i = 0; i < cur.size(); i++) {
                LayoutGeometry.Point prev = cur.get((i + cur.size() - 1) % cur.size());
                LayoutGeometry.Point p = cur.get(i);
                LayoutGeometry.Point next = cur.get((i + 1) % cur.size());
                if (dist(prev, p) < 0.45 || pointToSegmentDist(p, prev, next) <= tol) {
                    cur.remove(i);
                    changed = true;
                    break;
                }
            }
        }
        return cur;
    }

    private static boolean isPureServiceBackAlley(FrontageChain chain, List<LayoutGeometry.Road> serviceAlleys) {
        if (serviceAlleys.isEmpty()) return false;
        int samples = 5;
        int serviceHits = 0;
        for (int i = 1; i <= samples; i++) {
            LayoutGeometry.Point samplePt = chain.pointAt(chain.totalLength * i / (samples + 1.0));
            for (LayoutGeometry.Road srv : serviceAlleys) {
                if (polylineDist(samplePt, srv.centerline()) <= 12.0) {
                    serviceHits++;
                    break;
                }
            }
        }
        return serviceHits >= 4;
    }

    private static double polylineDist(LayoutGeometry.Point p, List<LayoutGeometry.Point> line) {
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < line.size() - 1; i++) {
            best = Math.min(best, pointToSegmentDist(p, line.get(i), line.get(i + 1)));
        }
        return best;
    }

    private static double pointToSegmentDist(LayoutGeometry.Point p, LayoutGeometry.Point a, LayoutGeometry.Point b) {
        double dx = b.x() - a.x(), dy = b.y() - a.y();
        double lenSq = dx * dx + dy * dy;
        double t = lenSq < 1e-12 ? 0.0 : Math.max(0.0, Math.min(1.0, ((p.x() - a.x()) * dx + (p.y() - a.y()) * dy) / lenSq));
        return Math.hypot(a.x() + t * dx - p.x(), a.y() + t * dy - p.y());
    }

    // ── Continuous Street-Frontage Chain Representation ──────────────────────

    private static final class FrontageChain {
        final List<LayoutGeometry.Point> pts;
        final double[] cumLen;
        final double totalLength;

        FrontageChain(List<LayoutGeometry.Point> pts) {
            this.pts = List.copyOf(pts);
            this.cumLen = new double[pts.size()];
            double acc = 0;
            for (int i = 1; i < pts.size(); i++) {
                acc += dist(pts.get(i - 1), pts.get(i));
                cumLen[i] = acc;
            }
            this.totalLength = acc;
        }

        LayoutGeometry.Point startTangent() { return unitTangent(0); }
        LayoutGeometry.Point endTangent() { return unitTangent(pts.size() - 2); }

        private LayoutGeometry.Point unitTangent(int segIdx) {
            LayoutGeometry.Point a = pts.get(segIdx), b = pts.get(segIdx + 1);
            double d = Math.max(1e-9, dist(a, b));
            return new LayoutGeometry.Point((b.x() - a.x()) / d, (b.y() - a.y()) / d);
        }

        List<LayoutGeometry.Point> subPolyline(double s0, double s1) {
            double a = Math.max(0, Math.min(totalLength, s0));
            double b = Math.max(0, Math.min(totalLength, s1));
            if (b - a < 0.2) return List.of();

            List<LayoutGeometry.Point> sub = new ArrayList<>();
            sub.add(pointAt(a));
            for (int i = 1; i < pts.size() - 1; i++) {
                if (cumLen[i] > a + 0.25 && cumLen[i] < b - 0.25) {
                    sub.add(pts.get(i));
                }
            }
            sub.add(pointAt(b));
            return sub;
        }

        LayoutGeometry.Point pointAt(double s) {
            double clamped = Math.max(0, Math.min(totalLength, s));
            for (int i = 0; i < pts.size() - 1; i++) {
                if (clamped <= cumLen[i + 1] || i == pts.size() - 2) {
                    double segLen = Math.max(1e-9, cumLen[i + 1] - cumLen[i]);
                    double t = Math.max(0, Math.min(1, (clamped - cumLen[i]) / segLen));
                    LayoutGeometry.Point p0 = pts.get(i), p1 = pts.get(i + 1);
                    return new LayoutGeometry.Point(p0.x() + (p1.x() - p0.x()) * t, p0.y() + (p1.y() - p0.y()) * t);
                }
            }
            return pts.get(pts.size() - 1);
        }

        Projection project(LayoutGeometry.Point p) {
            double bestDistSq = Double.POSITIVE_INFINITY;
            double bestS = 0;
            double bestInward = 0;
            for (int i = 0; i < pts.size() - 1; i++) {
                LayoutGeometry.Point a = pts.get(i), b = pts.get(i + 1);
                double dx = b.x() - a.x(), dy = b.y() - a.y();
                double len = Math.hypot(dx, dy);
                if (len < 1e-8) continue;
                double ux = dx / len, uy = dy / len;
                double nx = -uy, ny = ux;
                double relX = p.x() - a.x(), relY = p.y() - a.y();
                double along = Math.max(0.0, Math.min(len, relX * ux + relY * uy));
                double projX = a.x() + ux * along, projY = a.y() + uy * along;
                double dSq = (p.x() - projX) * (p.x() - projX) + (p.y() - projY) * (p.y() - projY);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    bestS = cumLen[i] + along;
                    bestInward = relX * nx + relY * ny;
                }
            }
            return new Projection(bestS, bestInward, Math.sqrt(bestDistSq));
        }
    }

    private record Projection(double s, double inwardDepth, double euclideanDist) {}

    private static List<FrontageChain> extractFrontageChains(List<LayoutGeometry.Point> ccwRing) {
        int n = ccwRing.size();
        boolean[] isCorner = new boolean[n];
        int cornerCount = 0;
        for (int i = 0; i < n; i++) {
            LayoutGeometry.Point prev = ccwRing.get((i + n - 1) % n);
            LayoutGeometry.Point cur = ccwRing.get(i);
            LayoutGeometry.Point next = ccwRing.get((i + 1) % n);
            double d1x = cur.x() - prev.x(), d1y = cur.y() - prev.y();
            double d2x = next.x() - cur.x(), d2y = next.y() - cur.y();
            double l1 = Math.hypot(d1x, d1y), l2 = Math.hypot(d2x, d2y);
            if (l1 < 1e-6 || l2 < 1e-6) continue;
            double cos = Math.max(-1.0, Math.min(1.0, (d1x * d2x + d1y * d2y) / (l1 * l2)));
            if (Math.acos(cos) >= CORNER_BREAK_RAD) {
                isCorner[i] = true;
                cornerCount++;
            }
        }
        if (cornerCount == 0) isCorner[0] = true;

        int firstCorner = 0;
        for (int i = 0; i < n; i++) {
            if (isCorner[i]) {
                firstCorner = i;
                break;
            }
        }

        List<FrontageChain> chains = new ArrayList<>();
        List<LayoutGeometry.Point> currentPts = new ArrayList<>();
        currentPts.add(ccwRing.get(firstCorner));
        for (int step = 1; step <= n; step++) {
            int idx = (firstCorner + step) % n;
            currentPts.add(ccwRing.get(idx));
            if (isCorner[idx]) {
                FrontageChain fc = new FrontageChain(currentPts);
                if (fc.totalLength > 1.0) chains.add(fc);
                currentPts = new ArrayList<>();
                currentPts.add(ccwRing.get(idx));
            }
        }
        return chains;
    }

    private static double computeSafeCornerTrim(
            LayoutGeometry.Point incomingTan,
            LayoutGeometry.Point outgoingTan,
            double totalInwardDepth,
            double userCornerSetback) {
        double cross = incomingTan.x() * outgoingTan.y() - incomingTan.y() * outgoingTan.x();
        double dot = Math.max(-1.0, Math.min(1.0, incomingTan.x() * outgoingTan.x() + incomingTan.y() * outgoingTan.y()));
        double turn = Math.atan2(cross, dot);
        if (turn <= Math.toRadians(12.0)) {
            return Math.max(1.5, userCornerSetback * 0.5);
        }
        double interiorAlpha = Math.max(Math.toRadians(22.0), Math.PI - turn);
        double halfTan = Math.tan(interiorAlpha * 0.5);
        double geomRequired = (totalInwardDepth / Math.max(0.2, halfTan)) + 1.5;
        return Math.max(geomRequired, userCornerSetback);
    }

    // ── 1D Interval Operations ───────────────────────────────────────────────

    private record Interval(double start, double end) {
        double length() { return end - start; }
    }

    private static void collectRoadIntervalsOnChain(
            FrontageChain chain,
            LayoutGeometry.Road road,
            double ribbonMaxDepth,
            double clearanceM,
            List<Interval> out) {
        List<LayoutGeometry.Point> cl = road.centerline();
        if (cl == null || cl.size() < 2) return;
        double halfGap = road.width() * 0.5 + Math.max(2.0, clearanceM);

        boolean touchesNearBoundary = false;
        boolean entersParcelSide = false;
        double minHitS = Double.POSITIVE_INFINITY;
        double maxHitS = Double.NEGATIVE_INFINITY;

        for (int i = 0; i < cl.size() - 1; i++) {
            LayoutGeometry.Point a = cl.get(i), b = cl.get(i + 1);
            double segLen = dist(a, b);
            int samples = Math.max(2, (int) Math.ceil(segLen / 2.5));
            for (int k = 0; k <= samples; k++) {
                double t = (double) k / samples;
                LayoutGeometry.Point pt = new LayoutGeometry.Point(a.x() + (b.x() - a.x()) * t, a.y() + (b.y() - a.y()) * t);
                Projection pr = chain.project(pt);
                if (pr.inwardDepth >= -5.0 && pr.inwardDepth <= ribbonMaxDepth + 5.0 && pr.euclideanDist <= ribbonMaxDepth + 6.0) {
                    if (pr.inwardDepth <= 3.5) touchesNearBoundary = true;
                    if (pr.inwardDepth >= 3.0) entersParcelSide = true;
                    if (pr.inwardDepth >= -2.0 && pr.inwardDepth <= ribbonMaxDepth + 2.0) {
                        minHitS = Math.min(minHitS, pr.s);
                        maxHitS = Math.max(maxHitS, pr.s);
                    }
                }
            }
        }

        if (touchesNearBoundary && entersParcelSide && minHitS <= maxHitS && (maxHitS - minHitS) < chain.totalLength * 0.40) {
            out.add(new Interval(minHitS - halfGap, maxHitS + halfGap));
        }
    }

    private static Interval projectBuildingIntrusion(
            FrontageChain chain,
            List<LayoutGeometry.Point> bRing,
            double minDepth,
            double maxDepth,
            double sidePadM) {
        if (bRing == null || bRing.size() < 3) return null;
        double sLo = Double.POSITIVE_INFINITY, sHi = Double.NEGATIVE_INFINITY;
        boolean intrudes = false;
        int n = bRing.size();
        for (int i = 0; i < n; i++) {
            LayoutGeometry.Point a = bRing.get(i), b = bRing.get((i + 1) % n);
            int steps = Math.max(1, (int) Math.ceil(dist(a, b) / 3.0));
            for (int k = 0; k <= steps; k++) {
                double t = (double) k / steps;
                LayoutGeometry.Point pt = new LayoutGeometry.Point(a.x() + (b.x() - a.x()) * t, a.y() + (b.y() - a.y()) * t);
                Projection pr = chain.project(pt);
                if (pr.inwardDepth >= minDepth && pr.inwardDepth <= maxDepth && pr.euclideanDist <= maxDepth + 4.0) {
                    intrudes = true;
                    sLo = Math.min(sLo, pr.s);
                    sHi = Math.max(sHi, pr.s);
                }
            }
        }
        return intrudes ? new Interval(sLo - sidePadM, sHi + sidePadM) : null;
    }

    private static List<Interval> subtractIntervals(double sMin, double sMax, List<Interval> rawBlocked) {
        if (sMax <= sMin) return List.of();
        List<Interval> clipped = new ArrayList<>();
        for (Interval iv : rawBlocked) {
            double a = Math.max(sMin, iv.start);
            double b = Math.min(sMax, iv.end);
            if (b > a + 1e-4) clipped.add(new Interval(a, b));
        }
        if (clipped.isEmpty()) return List.of(new Interval(sMin, sMax));

        clipped.sort(Comparator.comparingDouble(Interval::start));
        List<Interval> merged = new ArrayList<>();
        Interval cur = clipped.get(0);
        for (int i = 1; i < clipped.size(); i++) {
            Interval nxt = clipped.get(i);
            if (nxt.start <= cur.end + 2.0) {
                cur = new Interval(cur.start, Math.max(cur.end, nxt.end));
            } else {
                merged.add(cur);
                cur = nxt;
            }
        }
        merged.add(cur);

        List<Interval> free = new ArrayList<>();
        double cursor = sMin;
        for (Interval blk : merged) {
            if (blk.start > cursor + 1e-3) free.add(new Interval(cursor, blk.start));
            cursor = Math.max(cursor, blk.end);
        }
        if (sMax > cursor + 1e-3) free.add(new Interval(cursor, sMax));
        return free;
    }

    // ── Clean Constant-Depth Parallel Ribbon Construction ────────────────────

    private static LayoutGeometry.Footprint buildCleanRibbonSegment(
            FrontageChain chain, double s0, double s1, double streetSetbackM, double depthM) {
        List<LayoutGeometry.Point> baseLine = chain.subPolyline(s0, s1);
        if (baseLine.size() < 2) return null;

        List<LayoutGeometry.Point> frontEdge = offsetOpenPolylineInward(baseLine, streetSetbackM);
        List<LayoutGeometry.Point> rearEdge = offsetOpenPolylineInward(baseLine, streetSetbackM + depthM);
        if (frontEdge.size() < 2 || rearEdge.size() < 2) return null;

        List<LayoutGeometry.Point> ring = new ArrayList<>(frontEdge.size() + rearEdge.size());
        ring.addAll(frontEdge);
        for (int i = rearEdge.size() - 1; i >= 0; i--) {
            ring.add(rearEdge.get(i));
        }

        List<LayoutGeometry.Point> cleaned = cleanRing(ring);
        if (cleaned.size() < 4 || GreeneryGeometry.hasSelfIntersection(cleaned)) return null;
        return new LayoutGeometry.Footprint(cleaned);
    }

    private static List<LayoutGeometry.Point> offsetOpenPolylineInward(List<LayoutGeometry.Point> pts, double inwardOffset) {
        if (Math.abs(inwardOffset) < 1e-6) return List.copyOf(pts);
        int n = pts.size();
        List<LayoutGeometry.Point> normals = new ArrayList<>(n - 1);
        for (int i = 0; i < n - 1; i++) {
            double dx = pts.get(i + 1).x() - pts.get(i).x();
            double dy = pts.get(i + 1).y() - pts.get(i).y();
            double len = Math.max(1e-9, Math.hypot(dx, dy));
            normals.add(new LayoutGeometry.Point(-dy / len, dx / len));
        }

        List<LayoutGeometry.Point> out = new ArrayList<>(n);
        out.add(new LayoutGeometry.Point(
                pts.get(0).x() + normals.get(0).x() * inwardOffset,
                pts.get(0).y() + normals.get(0).y() * inwardOffset));

        for (int i = 1; i < n - 1; i++) {
            LayoutGeometry.Point p = pts.get(i);
            LayoutGeometry.Point n0 = normals.get(i - 1);
            LayoutGeometry.Point n1 = normals.get(i);
            double bx = n0.x() + n1.x(), by = n0.y() + n1.y();
            double bLen = Math.hypot(bx, by);
            if (bLen < 1e-5) {
                out.add(new LayoutGeometry.Point(p.x() + n0.x() * inwardOffset, p.y() + n0.y() * inwardOffset));
            } else {
                bx /= bLen;
                by /= bLen;
                double cosHalf = Math.max(0.45, bx * n0.x() + by * n0.y());
                double scale = inwardOffset / cosHalf;
                out.add(new LayoutGeometry.Point(p.x() + bx * scale, p.y() + by * scale));
            }
        }

        LayoutGeometry.Point nLast = normals.get(n - 2);
        out.add(new LayoutGeometry.Point(
                pts.get(n - 1).x() + nLast.x() * inwardOffset,
                pts.get(n - 1).y() + nLast.y() * inwardOffset));
        return out;
    }

    // ── Geometry Helpers ─────────────────────────────────────────────────────

    private record BBox(double minX, double minY, double maxX, double maxY) {
        boolean overlaps(BBox o, double m) {
            return o.maxX >= minX - m && o.minX <= maxX + m && o.maxY >= minY - m && o.minY <= maxY + m;
        }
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

    private static boolean isInsideParcel(Area parcelArea, List<LayoutGeometry.Point> ring) {
        if (Math.abs(signedArea(ring)) < 5.0) return false;
        Area cand = toArea(ring);
        cand.subtract(parcelArea);
        return cand.isEmpty();
    }

    private static boolean overlapsAny(List<LayoutGeometry.Point> ring, List<LayoutGeometry.Footprint> buildings) {
        if (buildings.isEmpty()) return false;
        BBox rb = bboxOf(ring);
        Area cand = null;
        for (LayoutGeometry.Footprint fp : buildings) {
            List<LayoutGeometry.Point> br = fp.ring();
            if (br == null || br.size() < 3 || !rb.overlaps(bboxOf(br), 0.1)) continue;
            if (cand == null) cand = toArea(ring);
            Area hit = new Area(cand);
            hit.intersect(toArea(br));
            if (!hit.isEmpty()) return true;
        }
        return false;
    }

    private static Area toArea(List<LayoutGeometry.Point> ring) {
        return new Area(toClosedPath(ring));
    }

    private static Path2D.Double toClosedPath(List<LayoutGeometry.Point> ring) {
        Path2D.Double p = new Path2D.Double();
        for (int i = 0; i < ring.size(); i++) {
            if (i == 0) p.moveTo(ring.get(i).x(), ring.get(i).y());
            else p.lineTo(ring.get(i).x(), ring.get(i).y());
        }
        p.closePath();
        return p;
    }

    private static List<LayoutGeometry.Point> cleanRing(List<LayoutGeometry.Point> ring) {
        List<LayoutGeometry.Point> out = new ArrayList<>(ring.size());
        for (LayoutGeometry.Point p : ring) {
            if (out.isEmpty() || dist(out.get(out.size() - 1), p) > 1e-5) out.add(p);
        }
        if (out.size() > 1 && dist(out.get(0), out.get(out.size() - 1)) <= 1e-5) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private static List<LayoutGeometry.Point> reverse(List<LayoutGeometry.Point> ring) {
        List<LayoutGeometry.Point> rev = new ArrayList<>(ring.size());
        for (int i = ring.size() - 1; i >= 0; i--) rev.add(ring.get(i));
        return rev;
    }

    private static double signedArea(List<LayoutGeometry.Point> ring) {
        double sum = 0;
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            LayoutGeometry.Point a = ring.get(i), b = ring.get((i + 1) % n);
            sum += a.x() * b.y() - b.x() * a.y();
        }
        return sum * 0.5;
    }

    private static double dist(LayoutGeometry.Point a, LayoutGeometry.Point b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }
}
