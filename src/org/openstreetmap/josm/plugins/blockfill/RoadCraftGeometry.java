package org.openstreetmap.josm.plugins.blockfill;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure 2D local-meter geometry algorithms inspired by OFMP's road editing & engineering suite:
 * <ol>
 *   <li>Compound road cross-sections (dual carriageways, frontage roads, cycle/footways)</li>
 *   <li>Intersection right-turn channelised slip-lanes &amp; triangular traffic islands</li>
 *   <li>Parametric roundabouts with automatic approach trimming &amp; Y-splitter flares</li>
 *   <li>Superblock orthogonal street-grid subdivision with shared internal junctions</li>
 * </ol>
 * Zero JOSM runtime dependencies so all geometry can be unit-tested standalone.
 */
public final class RoadCraftGeometry {

    public record Point(double x, double y) {}

    public record GeneratedWay(List<Point> points, boolean closed, Map<String, String> tags, String role) {}

    public record GeneratedArea(List<Point> ring, Map<String, String> tags, String role) {}

    // ── 1. Compound Road (复合道路横断面) ─────────────────────────────────────

    public record CompoundSpec(
            boolean dualCarriageway,
            double carriagewayOffsetM,
            boolean leftFrontage,
            boolean rightFrontage,
            double frontageOffsetM,
            boolean leftSlow,
            boolean rightSlow,
            double slowOffsetM,
            boolean rightHandTraffic,
            String mainHighway,
            String frontageHighway,
            String slowHighway) {}

    public static List<GeneratedWay> buildCompoundRoad(List<Point> centerline, CompoundSpec spec) {
        if (centerline == null || centerline.size() < 2) {
            throw new IllegalArgumentException("中心线至少需要 2 个节点。");
        }
        List<Point> clean = dedupePolyline(centerline);
        if (clean.size() < 2) {
            throw new IllegalArgumentException("中心线有效长度不足。");
        }

        List<GeneratedWay> out = new ArrayList<>();
        String mainHw = blankDefault(spec.mainHighway(), "primary");
        String frontHw = blankDefault(spec.frontageHighway(), "service");
        String slowHw = blankDefault(spec.slowHighway(), "cycleway");

        // Positive offset = left of forward direction (-dy, dx); negative = right (+dy, -dx)
        if (spec.dualCarriageway() && spec.carriagewayOffsetM() > 0.2) {
            double off = spec.carriagewayOffsetM();
            List<Point> leftPts = offsetPolyline(clean, +off);
            List<Point> rightPts = offsetPolyline(clean, -off);
            // Right-hand traffic: right carriageway goes forward, left carriageway goes backward
            List<Point> rightDir = spec.rightHandTraffic() ? rightPts : reverse(rightPts);
            List<Point> leftDir = spec.rightHandTraffic() ? reverse(leftPts) : leftPts;
            out.add(new GeneratedWay(rightDir, false, Map.of("highway", mainHw, "oneway", "yes"), "main-right"));
            out.add(new GeneratedWay(leftDir, false, Map.of("highway", mainHw, "oneway", "yes"), "main-left"));
        }

        if (spec.rightFrontage() && spec.frontageOffsetM() > 0.5) {
            List<Point> pts = offsetPolyline(clean, -spec.frontageOffsetM());
            List<Point> dir = spec.rightHandTraffic() ? pts : reverse(pts);
            Map<String, String> tags = new LinkedHashMap<>();
            tags.put("highway", frontHw);
            tags.put("oneway", "yes");
            if ("service".equals(frontHw)) tags.put("service", "frontage");
            out.add(new GeneratedWay(dir, false, Map.copyOf(tags), "frontage-right"));
        }
        if (spec.leftFrontage() && spec.frontageOffsetM() > 0.5) {
            List<Point> pts = offsetPolyline(clean, +spec.frontageOffsetM());
            List<Point> dir = spec.rightHandTraffic() ? reverse(pts) : pts;
            Map<String, String> tags = new LinkedHashMap<>();
            tags.put("highway", frontHw);
            tags.put("oneway", "yes");
            if ("service".equals(frontHw)) tags.put("service", "frontage");
            out.add(new GeneratedWay(dir, false, Map.copyOf(tags), "frontage-left"));
        }

        if (spec.rightSlow() && spec.slowOffsetM() > 0.5) {
            List<Point> pts = offsetPolyline(clean, -spec.slowOffsetM());
            out.add(new GeneratedWay(pts, false, Map.of("highway", slowHw), "slow-right"));
        }
        if (spec.leftSlow() && spec.slowOffsetM() > 0.5) {
            List<Point> pts = offsetPolyline(clean, +spec.slowOffsetM());
            out.add(new GeneratedWay(pts, false, Map.of("highway", slowHw), "slow-left"));
        }
        return List.copyOf(out);
    }

    /** Offsets an open polyline by {@code offsetM} (+left, -right) with miter limit & bevel fallback. */
    public static List<Point> offsetPolyline(List<Point> pts, double offsetM) {
        if (Math.abs(offsetM) < 1e-6) return List.copyOf(pts);
        int n = pts.size();
        List<Point> normals = new ArrayList<>(n - 1);
        for (int i = 0; i < n - 1; i++) {
            double dx = pts.get(i + 1).x() - pts.get(i).x();
            double dy = pts.get(i + 1).y() - pts.get(i).y();
            double len = Math.hypot(dx, dy);
            if (len < 1e-8) normals.add(new Point(0, 0));
            else normals.add(new Point(-dy / len, dx / len));
        }

        List<Point> result = new ArrayList<>(n + 4);
        result.add(new Point(
                pts.get(0).x() + normals.get(0).x() * offsetM,
                pts.get(0).y() + normals.get(0).y() * offsetM));

        for (int i = 1; i < n - 1; i++) {
            Point p = pts.get(i);
            Point n0 = normals.get(i - 1);
            Point n1 = normals.get(i);
            double bx = n0.x() + n1.x();
            double by = n0.y() + n1.y();
            double bLen = Math.hypot(bx, by);
            if (bLen < 1e-5) {
                result.add(new Point(p.x() + n0.x() * offsetM, p.y() + n0.y() * offsetM));
                continue;
            }
            bx /= bLen;
            by /= bLen;
            double cosHalf = bx * n0.x() + by * n0.y();
            if (cosHalf < 0.38) {
                // Sharp bend: insert clean two-point bevel to avoid miter spikes
                result.add(new Point(p.x() + n0.x() * offsetM, p.y() + n0.y() * offsetM));
                result.add(new Point(p.x() + n1.x() * offsetM, p.y() + n1.y() * offsetM));
            } else {
                double scale = offsetM / cosHalf;
                result.add(new Point(p.x() + bx * scale, p.y() + by * scale));
            }
        }

        Point nLast = normals.get(n - 2);
        result.add(new Point(
                pts.get(n - 1).x() + nLast.x() * offsetM,
                pts.get(n - 1).y() + nLast.y() * offsetM));
        return dedupePolyline(result);
    }

    // ── 2. Channelised Slip-Lanes & Traffic Islands (交叉口右转渠化) ─────────

    /**
     * Outgoing road arm starting at the intersection node {@code points.get(0)} and heading outward.
     * {@code onewayMode}: {@code "both"}, {@code "out"} (away from junction only), or {@code "in"} (towards junction only).
     */
    public record RoadArm(int armId, List<Point> points, String highway, String onewayMode) {
        public double initialAngle() {
            double lookAhead = Math.min(10.0, polylineLength(points) * 0.5);
            Point sample = pointAlong(points, Math.max(0.5, lookAhead)).point();
            return Math.atan2(sample.y() - points.get(0).y(), sample.x() - points.get(0).x());
        }
    }

    public record ArmSplit(int armId, double distanceAlongM, Point contactPoint) {}

    public record SlipLaneItem(
            ArmSplit entrySplit,
            ArmSplit exitSplit,
            GeneratedWay slipWay,
            GeneratedArea islandArea) {}

    public static List<SlipLaneItem> buildSlipLanes(
            Point center,
            List<RoadArm> rawArms,
            double setbackM,
            boolean withIsland,
            double islandClearanceM,
            boolean rightHandTraffic) {
        if (rawArms == null || rawArms.size() < 2) {
            throw new IllegalArgumentException("交叉口至少需要 2 条相交道路分支。");
        }
        List<RoadArm> arms = new ArrayList<>(rawArms);
        arms.sort(Comparator.comparingDouble(RoadArm::initialAngle));

        List<SlipLaneItem> items = new ArrayList<>();
        int k = arms.size();
        for (int i = 0; i < k; i++) {
            RoadArm first = arms.get(i);
            RoadArm second = arms.get((i + 1) % k);
            if (k == 2 && i == 1) {
                // With exactly 2 selected arms, only pick the acute/right-angle quadrant (< 180 deg)
                double d0 = normalizePositiveAngle(arms.get(1).initialAngle() - arms.get(0).initialAngle());
                if (d0 <= Math.PI) continue;
            }
            double delta = normalizePositiveAngle(second.initialAngle() - first.initialAngle());
            double deg = Math.toDegrees(delta);
            if (deg < 42.0 || deg > 142.0) continue;

            // In right-hand traffic, moving CCW from arm[i] to arm[i+1] corresponds to entering along arm[i]
            // (towards center) and exiting along arm[i+1] (away from center).
            RoadArm entryArm = rightHandTraffic ? first : second;
            RoadArm exitArm = rightHandTraffic ? second : first;
            if ("out".equals(entryArm.onewayMode()) || "in".equals(exitArm.onewayMode())) {
                continue;
            }

            double lenEntry = polylineLength(entryArm.points());
            double lenExit = polylineLength(exitArm.points());
            double actualSetback = Math.min(setbackM, Math.min(lenEntry, lenExit) * 0.72);
            if (actualSetback < 6.0) continue;

            PathSample sEntry = pointAlong(entryArm.points(), actualSetback);
            PathSample sExit = pointAlong(exitArm.points(), actualSetback);

            // Tangent at entry points TOWARDS center (-outwardTangent); tangent at exit points AWAY (+outwardTangent)
            Point p0 = sEntry.point();
            Point p2 = sExit.point();
            Point control = lineIntersection(
                    p0, new Point(p0.x() - sEntry.tangent().x(), p0.y() - sEntry.tangent().y()),
                    p2, new Point(p2.x() + sExit.tangent().x(), p2.y() + sExit.tangent().y()));
            if (control == null) {
                control = center;
            }
            // Blend control slightly towards center if intersection angle is wide to keep curve smooth
            Point qControl = new Point(control.x() * 0.85 + center.x() * 0.15, control.y() * 0.85 + center.y() * 0.15);

            int steps = 8;
            List<Point> curve = new ArrayList<>(steps + 1);
            for (int s = 0; s <= steps; s++) {
                double t = (double) s / steps;
                curve.add(quadBezier(p0, qControl, p2, t));
            }

            String linkHw = toLinkHighway(entryArm.highway(), exitArm.highway());
            GeneratedWay slipWay = new GeneratedWay(
                    curve,
                    false,
                    Map.of("highway", linkHw, "oneway", "yes"),
                    "slip-lane");

            GeneratedArea island = null;
            if (withIsland && actualSetback >= 13.0) {
                island = buildTrafficIsland(center, p0, p2, curve, Math.max(1.5, islandClearanceM));
            }

            items.add(new SlipLaneItem(
                    new ArmSplit(entryArm.armId(), actualSetback, p0),
                    new ArmSplit(exitArm.armId(), actualSetback, p2),
                    slipWay,
                    island));
        }
        return List.copyOf(items);
    }

    private static GeneratedArea buildTrafficIsland(
            Point center, Point pEntry, Point pExit, List<Point> slipCurve, double clearanceM) {
        // Construct raw corner wedge bounded by center->pEntry, slipCurve, pExit->center, then erode by clearanceM
        List<Point> wedge = new ArrayList<>();
        wedge.add(center);
        wedge.add(pEntry);
        for (int i = 1; i < slipCurve.size() - 1; i++) {
            wedge.add(slipCurve.get(i));
        }
        wedge.add(pExit);

        Point c = centroid(wedge);
        double area = polygonArea(wedge);
        if (area < 25.0) return null;

        // Inset towards interior centroid proportionally to clearanceM
        double avgRadius = Math.sqrt(area / Math.PI);
        if (avgRadius <= clearanceM * 1.45) return null;
        double factor = Math.max(0.25, (avgRadius - clearanceM) / avgRadius);

        List<Point> islandRing = new ArrayList<>(wedge.size());
        for (Point pt : wedge) {
            islandRing.add(new Point(
                    c.x() + (pt.x() - c.x()) * factor,
                    c.y() + (pt.y() - c.y()) * factor));
        }
        if (polygonArea(islandRing) < 8.0) return null;
        return new GeneratedArea(
                islandRing,
                Map.of("highway", "traffic_island", "area:highway", "traffic_island", "area", "yes"),
                "traffic-island");
    }

    // ── 3. Smart Roundabout (参数化智能环岛 + 进出分离引道) ──────────────────

    public record RoundaboutConnection(
            int armId,
            double trimDistanceM,
            Point trimPoint,
            boolean flared,
            GeneratedWay entryFlare,
            GeneratedWay exitFlare,
            Point directRingContact) {}

    public record RoundaboutPlan(
            List<Point> ringPoints,
            Map<String, String> ringTags,
            List<RoundaboutConnection> connections) {}

    public static RoundaboutPlan buildRoundabout(
            Point center,
            List<RoadArm> arms,
            double radiusM,
            int baseSegments,
            boolean flareApproaches,
            double flareLengthM,
            boolean rightHandTraffic) {
        if (radiusM < 4.0) throw new IllegalArgumentException("环岛半径至少需要 4 米。");
        int segs = Math.max(16, baseSegments);

        // Collect all mandatory angles on the ring so arm/flare endpoints share exact ring vertices
        List<Double> ringAngles = new ArrayList<>();
        for (int i = 0; i < segs; i++) {
            ringAngles.add(-Math.PI + (2.0 * Math.PI * i) / segs);
        }

        List<RoundaboutConnection> conns = new ArrayList<>();
        String dominantHw = "secondary";
        int bestRank = 99;

        if (arms != null) {
            for (RoadArm arm : arms) {
                int r = highwayRank(arm.highway());
                if (r < bestRank) {
                    bestRank = r;
                    dominantHw = arm.highway();
                }

                double len = polylineLength(arm.points());
                if (len <= radiusM + 2.0) continue;

                boolean canFlare = flareApproaches
                        && "both".equals(arm.onewayMode())
                        && len >= radiusM + flareLengthM + 5.0
                        && flareLengthM >= 8.0;

                if (canFlare) {
                    double trimDist = radiusM + flareLengthM;
                    PathSample splitSample = pointAlong(arm.points(), trimDist);
                    Point splitPt = splitSample.point();
                    double baseAngle = Math.atan2(splitPt.y() - center.y(), splitPt.x() - center.x());
                    double spreadRad = Math.toRadians(13.0);

                    // Right-hand traffic: approaching from splitPt towards center, entry shifts right (-spreadRad CCW),
                    // exit shifts left (+spreadRad CCW)
                    double entryAngle = normalizeSignedAngle(baseAngle + (rightHandTraffic ? -spreadRad : +spreadRad));
                    double exitAngle = normalizeSignedAngle(baseAngle + (rightHandTraffic ? +spreadRad : -spreadRad));
                    ringAngles.add(entryAngle);
                    ringAngles.add(exitAngle);

                    Point pEntryRing = onCircle(center, radiusM, entryAngle);
                    Point pExitRing = onCircle(center, radiusM, exitAngle);

                    String legHw = blankDefault(arm.highway(), "residential");
                    List<Point> entryPts = smoothFlareCurve(splitPt, pEntryRing, center, rightHandTraffic ? +1 : -1);
                    List<Point> exitPts = smoothFlareCurve(pExitRing, splitPt, center, rightHandTraffic ? +1 : -1);

                    conns.add(new RoundaboutConnection(
                            arm.armId(),
                            trimDist,
                            splitPt,
                            true,
                            new GeneratedWay(entryPts, false, Map.of("highway", legHw, "oneway", "yes"), "flare-entry"),
                            new GeneratedWay(exitPts, false, Map.of("highway", legHw, "oneway", "yes"), "flare-exit"),
                            null));
                } else {
                    PathSample ringSample = pointAlong(arm.points(), radiusM);
                    Point rawPt = ringSample.point();
                    double ang = normalizeSignedAngle(Math.atan2(rawPt.y() - center.y(), rawPt.x() - center.x()));
                    ringAngles.add(ang);
                    Point exactRingPt = onCircle(center, radiusM, ang);
                    conns.add(new RoundaboutConnection(
                            arm.armId(), radiusM, exactRingPt, false, null, null, exactRingPt));
                }
            }
        }

        // Sort unique angles ascending (CCW) and merge angles closer than ~2.5 degrees unless mandatory
        ringAngles.sort(Double::compare);
        List<Point> ccwRing = new ArrayList<>();
        for (double a : ringAngles) {
            Point candidate = onCircle(center, radiusM, a);
            if (ccwRing.isEmpty() || dist(ccwRing.get(ccwRing.size() - 1), candidate) > 0.35) {
                ccwRing.add(candidate);
            }
        }
        if (ccwRing.size() > 2 && dist(ccwRing.get(0), ccwRing.get(ccwRing.size() - 1)) <= 0.35) {
            ccwRing.remove(ccwRing.size() - 1);
        }
        // Ensure exact mandatory contact points exist in ring
        for (RoundaboutConnection conn : conns) {
            if (conn.flared()) {
                snapNearestRingVertex(ccwRing, conn.entryFlare().points().get(conn.entryFlare().points().size() - 1));
                snapNearestRingVertex(ccwRing, conn.exitFlare().points().get(0));
            } else if (conn.directRingContact() != null) {
                snapNearestRingVertex(ccwRing, conn.directRingContact());
            }
        }

        List<Point> orderedRing = rightHandTraffic ? ccwRing : reverse(ccwRing);
        Map<String, String> ringTags = Map.of(
                "highway", blankDefault(dominantHw, "secondary"),
                "junction", "roundabout",
                "oneway", "yes");

        return new RoundaboutPlan(List.copyOf(orderedRing), ringTags, List.copyOf(conns));
    }

    private static void snapNearestRingVertex(List<Point> ring, Point exact) {
        int bestIdx = -1;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int i = 0; i < ring.size(); i++) {
            double d = dist(ring.get(i), exact);
            if (d < bestDist) {
                bestDist = d;
                bestIdx = i;
            }
        }
        if (bestIdx >= 0 && bestDist < 2.0) {
            ring.set(bestIdx, exact);
        }
    }

    private static List<Point> smoothFlareCurve(Point start, Point end, Point circleCenter, int sign) {
        double mx = (start.x() + end.x()) * 0.5;
        double my = (start.y() + end.y()) * 0.5;
        double dx = end.x() - start.x(), dy = end.y() - start.y();
        double len = Math.hypot(dx, dy);
        if (len < 1e-6) return List.of(start, end);
        // Gentle lateral bow (~6% of chord) for natural splitter island curvature
        double nx = -dy / len * sign * (len * 0.06);
        double ny = dx / len * sign * (len * 0.06);
        Point ctrl = new Point(mx + nx, my + ny);
        // Keep control outside circle
        double dc = Math.hypot(ctrl.x() - circleCenter.x(), ctrl.y() - circleCenter.y());
        if (dc < 1e-6) ctrl = new Point(mx, my);
        List<Point> pts = new ArrayList<>(5);
        for (int i = 0; i <= 4; i++) {
            pts.add(quadBezier(start, ctrl, end, i / 4.0));
        }
        return pts;
    }

    // ── 4. Superblock Street Grid Subdivision (控规大地块支路切分) ──────────

    public static List<GeneratedWay> buildSubblockGrid(
            List<Point> blockRingInput,
            double spacingU,
            double spacingV,
            String highwayTag) {
        if (blockRingInput == null || blockRingInput.size() < 3) {
            throw new IllegalArgumentException("请选择闭合的大街区或多边形轮廓。");
        }
        List<Point> ring = stripDuplicateClose(blockRingInput);
        if (ring.size() < 3) throw new IllegalArgumentException("街区多边形顶点不足。");

        double angle = dominantEdgeAngle(ring);
        double cos = Math.cos(-angle), sin = Math.sin(-angle);
        double invCos = Math.cos(angle), invSin = Math.sin(angle);

        double minU = Double.POSITIVE_INFINITY, maxU = Double.NEGATIVE_INFINITY;
        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        List<Point> rotRing = new ArrayList<>(ring.size());
        for (Point p : ring) {
            double u = p.x() * cos - p.y() * sin;
            double v = p.x() * sin + p.y() * cos;
            rotRing.add(new Point(u, v));
            minU = Math.min(minU, u);
            maxU = Math.max(maxU, u);
            minV = Math.min(minV, v);
            maxV = Math.max(maxV, v);
        }

        double spanU = maxU - minU;
        double spanV = maxV - minV;
        int divisionsU = Math.max(1, (int) Math.round(spanU / Math.max(25.0, spacingU)));
        int divisionsV = Math.max(1, (int) Math.round(spanV / Math.max(25.0, spacingV)));
        if (divisionsU <= 1 && divisionsV <= 1) {
            return List.of();
        }

        List<Double> uCuts = new ArrayList<>();
        for (int i = 1; i < divisionsU; i++) uCuts.add(minU + (spanU * i) / divisionsU);
        List<Double> vCuts = new ArrayList<>();
        for (int j = 1; j < divisionsV; j++) vCuts.add(minV + (spanV * j) / divisionsV);

        Area blockArea = toArea(rotRing);
        String hw = blankDefault(highwayTag, "residential");
        List<GeneratedWay> ways = new ArrayList<>();

        // Vertical lines in rotated space (constant u)
        for (double u : uCuts) {
            List<double[]> intervals = clipVerticalLine(rotRing, blockArea, u, minV - 10, maxV + 10);
            for (double[] iv : intervals) {
                if (iv[1] - iv[0] < 12.0) continue;
                List<Double> vStops = new ArrayList<>();
                vStops.add(iv[0]);
                for (double vc : vCuts) {
                    if (vc > iv[0] + 2.0 && vc < iv[1] - 2.0) vStops.add(vc);
                }
                vStops.add(iv[1]);
                List<Point> worldPts = vStops.stream()
                        .map(v -> new Point(u * invCos - v * invSin, u * invSin + v * invCos))
                        .toList();
                ways.add(new GeneratedWay(worldPts, false, Map.of("highway", hw), "subblock-grid-u"));
            }
        }

        // Horizontal lines in rotated space (constant v)
        for (double v : vCuts) {
            List<double[]> intervals = clipHorizontalLine(rotRing, blockArea, v, minU - 10, maxU + 10);
            for (double[] iv : intervals) {
                if (iv[1] - iv[0] < 12.0) continue;
                List<Double> uStops = new ArrayList<>();
                uStops.add(iv[0]);
                for (double uc : uCuts) {
                    if (uc > iv[0] + 2.0 && uc < iv[1] - 2.0) uStops.add(uc);
                }
                uStops.add(iv[1]);
                List<Point> worldPts = uStops.stream()
                        .map(u -> new Point(u * invCos - v * invSin, u * invSin + v * invCos))
                        .toList();
                ways.add(new GeneratedWay(worldPts, false, Map.of("highway", hw), "subblock-grid-v"));
            }
        }
        return List.copyOf(ways);
    }

    private static List<double[]> clipVerticalLine(List<Point> ring, Area area, double u, double minV, double maxV) {
        List<Double> hits = new ArrayList<>();
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            Point a = ring.get(i), b = ring.get((i + 1) % n);
            if ((a.x() <= u && b.x() > u) || (b.x() <= u && a.x() > u)) {
                double t = (u - a.x()) / (b.x() - a.x());
                hits.add(a.y() + t * (b.y() - a.y()));
            }
        }
        hits.sort(Double::compare);
        List<double[]> intervals = new ArrayList<>();
        for (int i = 0; i + 1 < hits.size(); i++) {
            double v0 = hits.get(i), v1 = hits.get(i + 1);
            if (v1 - v0 < 1e-3 || v0 < minV || v1 > maxV) continue;
            if (area.contains(u, (v0 + v1) * 0.5)) {
                intervals.add(new double[]{v0, v1});
            }
        }
        return intervals;
    }

    private static List<double[]> clipHorizontalLine(List<Point> ring, Area area, double v, double minU, double maxU) {
        List<Double> hits = new ArrayList<>();
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            Point a = ring.get(i), b = ring.get((i + 1) % n);
            if ((a.y() <= v && b.y() > v) || (b.y() <= v && a.y() > v)) {
                double t = (v - a.y()) / (b.y() - a.y());
                hits.add(a.x() + t * (b.x() - a.x()));
            }
        }
        hits.sort(Double::compare);
        List<double[]> intervals = new ArrayList<>();
        for (int i = 0; i + 1 < hits.size(); i++) {
            double u0 = hits.get(i), u1 = hits.get(i + 1);
            if (u1 - u0 < 1e-3 || u0 < minU || u1 > maxU) continue;
            if (area.contains((u0 + u1) * 0.5, v)) {
                intervals.add(new double[]{u0, u1});
            }
        }
        return intervals;
    }

    // ── Shared Math Utilities ────────────────────────────────────────────────

    public record PathSample(Point point, Point tangent, int segmentIndex, double segmentFraction) {}

    public static PathSample pointAlong(List<Point> pts, double targetDist) {
        double acc = 0;
        for (int i = 0; i < pts.size() - 1; i++) {
            Point a = pts.get(i), b = pts.get(i + 1);
            double seg = dist(a, b);
            if (seg < 1e-9) continue;
            if (acc + seg >= targetDist || i == pts.size() - 2) {
                double t = Math.max(0.0, Math.min(1.0, (targetDist - acc) / seg));
                Point p = new Point(a.x() + (b.x() - a.x()) * t, a.y() + (b.y() - a.y()) * t);
                Point tan = new Point((b.x() - a.x()) / seg, (b.y() - a.y()) / seg);
                return new PathSample(p, tan, i, t);
            }
            acc += seg;
        }
        Point last = pts.get(pts.size() - 1);
        return new PathSample(last, new Point(1, 0), Math.max(0, pts.size() - 2), 1.0);
    }

    public static double polylineLength(List<Point> pts) {
        double sum = 0;
        for (int i = 0; i < pts.size() - 1; i++) sum += dist(pts.get(i), pts.get(i + 1));
        return sum;
    }

    public static String toLinkHighway(String hwA, String hwB) {
        String dominant = highwayRank(hwA) <= highwayRank(hwB) ? hwA : hwB;
        if (dominant == null) return "tertiary_link";
        if (dominant.endsWith("_link")) return dominant;
        return switch (dominant) {
            case "motorway" -> "motorway_link";
            case "trunk" -> "trunk_link";
            case "primary" -> "primary_link";
            case "secondary" -> "secondary_link";
            case "tertiary" -> "tertiary_link";
            default -> dominant;
        };
    }

    private static int highwayRank(String hw) {
        if (hw == null) return 50;
        return switch (hw) {
            case "motorway", "motorway_link" -> 1;
            case "trunk", "trunk_link" -> 2;
            case "primary", "primary_link" -> 3;
            case "secondary", "secondary_link" -> 4;
            case "tertiary", "tertiary_link" -> 5;
            case "unclassified" -> 6;
            case "residential" -> 7;
            case "living_street" -> 8;
            case "service" -> 9;
            default -> 20;
        };
    }

    private static double dominantEdgeAngle(List<Point> ring) {
        double bestLen = -1;
        double bestAngle = 0;
        for (int i = 0; i < ring.size(); i++) {
            Point a = ring.get(i), b = ring.get((i + 1) % ring.size());
            double len = dist(a, b);
            if (len > bestLen) {
                bestLen = len;
                bestAngle = Math.atan2(b.y() - a.y(), b.x() - a.x());
            }
        }
        return bestAngle;
    }

    private static List<Point> dedupePolyline(List<Point> pts) {
        List<Point> out = new ArrayList<>(pts.size());
        for (Point p : pts) {
            if (out.isEmpty() || dist(out.get(out.size() - 1), p) > 1e-6) {
                out.add(p);
            }
        }
        return out;
    }

    private static List<Point> stripDuplicateClose(List<Point> ring) {
        List<Point> out = new ArrayList<>(ring);
        if (out.size() > 1 && dist(out.get(0), out.get(out.size() - 1)) < 1e-6) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private static List<Point> reverse(List<Point> pts) {
        List<Point> rev = new ArrayList<>(pts.size());
        for (int i = pts.size() - 1; i >= 0; i--) rev.add(pts.get(i));
        return rev;
    }

    private static Point quadBezier(Point p0, Point p1, Point p2, double t) {
        double u = 1.0 - t;
        return new Point(
                u * u * p0.x() + 2 * u * t * p1.x() + t * t * p2.x(),
                u * u * p0.y() + 2 * u * t * p1.y() + t * t * p2.y());
    }

    private static Point onCircle(Point c, double r, double angle) {
        return new Point(c.x() + r * Math.cos(angle), c.y() + r * Math.sin(angle));
    }

    private static Point lineIntersection(Point a1, Point a2, Point b1, Point b2) {
        double dax = a2.x() - a1.x(), day = a2.y() - a1.y();
        double dbx = b2.x() - b1.x(), dby = b2.y() - b1.y();
        double denom = dax * dby - day * dbx;
        if (Math.abs(denom) < 1e-8) return null;
        double t = ((b1.x() - a1.x()) * dby - (b1.y() - a1.y()) * dbx) / denom;
        return new Point(a1.x() + t * dax, a1.y() + t * day);
    }

    private static double normalizePositiveAngle(double a) {
        double twoPi = Math.PI * 2.0;
        double r = a % twoPi;
        return r < 0 ? r + twoPi : r;
    }

    private static double normalizeSignedAngle(double a) {
        double r = normalizePositiveAngle(a + Math.PI) - Math.PI;
        return r;
    }

    private static double dist(Point a, Point b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }

    private static Point centroid(List<Point> pts) {
        double sx = 0, sy = 0;
        for (Point p : pts) {
            sx += p.x();
            sy += p.y();
        }
        return new Point(sx / pts.size(), sy / pts.size());
    }

    private static double polygonArea(List<Point> ring) {
        double sum = 0;
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            Point a = ring.get(i), b = ring.get((i + 1) % n);
            sum += a.x() * b.y() - b.x() * a.y();
        }
        return Math.abs(sum) * 0.5;
    }

    private static Area toArea(List<Point> ring) {
        Path2D.Double path = new Path2D.Double();
        for (int i = 0; i < ring.size(); i++) {
            if (i == 0) path.moveTo(ring.get(i).x(), ring.get(i).y());
            else path.lineTo(ring.get(i).x(), ring.get(i).y());
        }
        path.closePath();
        return new Area(path);
    }

    private static String blankDefault(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.trim();
    }

    private RoadCraftGeometry() {}
}
