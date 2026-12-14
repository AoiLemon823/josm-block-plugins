package org.openstreetmap.josm.plugins.blocklayout;

import java.awt.geom.Area;
import java.awt.geom.FlatteningPathIterator;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.DeleteCommand;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

/**
 * Safely clears all interior elements (buildings, multipolygon podium shops, courtyard lawns/water,
 * trees, POIs, internal driveways/footpaths, and orphan nodes) inside selected closed parcel ways,
 * while strictly preserving the parcel boundary ways, external/perimeter roads, and all shared nodes.
 * Produces a single atomic {@link SequenceCommand} supporting one-step {@code Ctrl+Z} undo.
 */
public final class ParcelCleaner {

    public record ClearResult(
            int parcelCount,
            int deletedWays,
            int deletedNodes,
            int deletedRelations,
            Command command) {

        public boolean hasChanges() {
            return command != null && (deletedWays > 0 || deletedNodes > 0 || deletedRelations > 0);
        }
    }

    private static final Set<String> PROTECTED_HIGHWAYS = Set.of(
            "motorway", "motorway_link",
            "trunk", "trunk_link",
            "primary", "primary_link",
            "secondary", "secondary_link",
            "tertiary", "tertiary_link");

    private static final Set<String> MINOR_INTERNAL_HIGHWAYS = Set.of(
            "service", "living_street", "footway", "path", "pedestrian", "steps", "cycleway", "corridor");

    private ParcelCleaner() {}

    /**
     * Computes the deletion command for all primitives strictly belonging to the interior of the
     * currently selected closed parcel way(s) in {@code ds}. Does not execute the command yet.
     */
    public static ClearResult buildClearCommand(DataSet ds) {
        if (ds == null) {
            throw new IllegalArgumentException("请先打开一个可编辑的 OSM 数据图层。");
        }

        List<Way> closedSelected = ds.getSelectedWays().stream()
                .filter(w -> w.isUsable() && w.isClosed() && w.getNodesCount() >= 4)
                .toList();
        if (closedSelected.isEmpty()) {
            throw new IllegalArgumentException("请先在地图上选择至少一个需要清空内部的闭合地块 way。");
        }

        // If user selected both parcel(s) and an interior building, treat non-building closed ways as parcels
        List<Way> nonBuildingSelected = closedSelected.stream()
                .filter(w -> !w.hasKey("building") && !w.hasKey("building:part"))
                .toList();
        List<Way> parcelWays = nonBuildingSelected.isEmpty() ? closedSelected : nonBuildingSelected;

        Set<Way> parcelSet = Collections.newSetFromMap(new IdentityHashMap<>());
        parcelSet.addAll(parcelWays);

        LatLon origin = null;
        double minLat = Double.POSITIVE_INFINITY, maxLat = Double.NEGATIVE_INFINITY;
        double minLon = Double.POSITIVE_INFINITY, maxLon = Double.NEGATIVE_INFINITY;
        for (Way pw : parcelWays) {
            for (Node n : pw.getNodes()) {
                LatLon c = n.getCoor();
                if (c == null) {
                    throw new IllegalArgumentException("所选地块包含未定位节点，无法计算内部范围。");
                }
                if (origin == null) origin = c;
                minLat = Math.min(minLat, c.lat());
                maxLat = Math.max(maxLat, c.lat());
                minLon = Math.min(minLon, c.lon());
                maxLon = Math.max(maxLon, c.lon());
            }
        }
        if (origin == null) {
            throw new IllegalArgumentException("所选地块无有效坐标。");
        }

        // ~60m search margin around selected parcels for fast rejection on large city maps
        double padLat = 0.0006;
        double padLon = 0.0008;
        double boxMinLat = minLat - padLat, boxMaxLat = maxLat + padLat;
        double boxMinLon = minLon - padLon, boxMaxLon = maxLon + padLon;

        LocalMeters proj = new LocalMeters(origin);
        Area parcelUnionArea = new Area();
        List<List<LayoutGeometry.Point>> parcelRings = new ArrayList<>();
        double minSingleParcelArea = Double.POSITIVE_INFINITY;
        double totalParcelArea = 0.0;

        for (Way pw : parcelWays) {
            List<LayoutGeometry.Point> ring = projectOpenRing(pw, proj);
            if (ring.size() < 3) continue;
            parcelRings.add(ring);
            double area = polygonArea(ring);
            minSingleParcelArea = Math.min(minSingleParcelArea, area);
            totalParcelArea += area;
            parcelUnionArea.add(toArea(ring));
        }

        if (parcelRings.isEmpty() || parcelUnionArea.isEmpty()) {
            throw new IllegalArgumentException("所选地块面积无效，无法执行清理。");
        }

        Set<Way> waysToDelete = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Way> waysToDeleteOrdered = new ArrayList<>();

        // 1. Identify interior closed ways and internal open line ways
        for (Way w : ds.getWays()) {
            if (!w.isUsable() || parcelSet.contains(w) || w.getNodesCount() < 2) continue;
            if (!touchesLatLonBox(w, boxMinLat, boxMinLon, boxMaxLat, boxMaxLon)) continue;

            if (w.isClosed() && w.getNodesCount() >= 4) {
                if (w.hasKey("boundary") || w.hasKey("place")) continue;
                List<LayoutGeometry.Point> wRing = projectOpenRing(w, proj);
                if (wRing.size() < 3) continue;
                double wAreaVal = polygonArea(wRing);

                String luVal = cleanLower(w.get("landuse"));
                boolean isGreenPatchLanduse = "grass".equals(luVal)
                        || "meadow".equals(luVal)
                        || "flowerbed".equals(luVal)
                        || "village_green".equals(luVal);
                if (w.hasKey("landuse") && !isGreenPatchLanduse && wAreaVal >= 0.85 * minSingleParcelArea) {
                    // Protect coincident/overlapping block-level landuse ways
                    continue;
                }
                if (w.hasKey("landuse") && isGreenPatchLanduse && wAreaVal >= 0.99 * minSingleParcelArea) {
                    continue;
                }
                if (wAreaVal > totalParcelArea * 1.05) {
                    // Larger enclosing polygon (e.g. district/campus) is never an interior child
                    continue;
                }

                if (wAreaVal < 1e-3) {
                    boolean allInside = wRing.stream().allMatch(
                            pt -> parcelUnionArea.contains(pt.x(), pt.y())
                                    && minDistanceToRings(pt, parcelRings) > 0.15);
                    if (allInside && waysToDelete.add(w)) {
                        waysToDeleteOrdered.add(w);
                    }
                    continue;
                }

                Area inter = new Area(toArea(wRing));
                inter.intersect(parcelUnionArea);
                if (!inter.isEmpty()) {
                    double interArea = computeArea(inter);
                    if (interArea >= 0.65 * wAreaVal && waysToDelete.add(w)) {
                        waysToDeleteOrdered.add(w);
                    }
                }
            } else {
                if (isProtectedLinearWay(w)) continue;
                List<LayoutGeometry.Point> pts = projectPolyline(w, proj);
                if (pts.size() < 2) continue;

                double totalLen = 0.0;
                double strictInteriorLen = 0.0;
                double outsideLen = 0.0;

                for (int i = 0; i < pts.size() - 1; i++) {
                    LayoutGeometry.Point a = pts.get(i);
                    LayoutGeometry.Point b = pts.get(i + 1);
                    double segLen = Math.hypot(b.x() - a.x(), b.y() - a.y());
                    if (segLen < 1e-6) continue;
                    totalLen += segLen;

                    int steps = Math.max(2, (int) Math.ceil(segLen / 1.5));
                    double sliceLen = segLen / steps;
                    for (int s = 0; s < steps; s++) {
                        double t = (s + 0.5) / steps;
                        LayoutGeometry.Point mid = new LayoutGeometry.Point(
                                a.x() + (b.x() - a.x()) * t,
                                a.y() + (b.y() - a.y()) * t);
                        boolean inUnion = parcelUnionArea.contains(mid.x(), mid.y());
                        double borderDist = minDistanceToRings(mid, parcelRings);
                        if (inUnion && borderDist > 0.35) {
                            strictInteriorLen += sliceLen;
                        } else if (!inUnion && borderDist > 0.50) {
                            outsideLen += sliceLen;
                        }
                    }
                }

                if (totalLen <= 0.05) continue;
                String hw = cleanLower(w.get("highway"));
                boolean isMinorOrNonRoad = hw.isEmpty() || MINOR_INTERNAL_HIGHWAYS.contains(hw);
                boolean shouldDelete;
                if (isMinorOrNonRoad) {
                    shouldDelete = (strictInteriorLen / totalLen) >= 0.50
                            || (strictInteriorLen >= 3.5 && outsideLen <= 10.0);
                } else {
                    // Internal residential/unclassified sub-streets require majority strict interior alignment
                    shouldDelete = (strictInteriorLen / totalLen) >= 0.72;
                }

                if (shouldDelete && waysToDelete.add(w)) {
                    waysToDeleteOrdered.add(w);
                }
            }
        }

        // 2. Cascade multipolygon & interior relations whose outer/all members are deleted
        Set<Relation> relationsToDelete = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Relation> relationsToDeleteOrdered = new ArrayList<>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Relation rel : ds.getRelations()) {
                if (!rel.isUsable() || relationsToDelete.contains(rel)) continue;

                List<Way> outerWays = new ArrayList<>();
                boolean hasUsableMember = false;
                boolean allUsableMembersDeleted = true;

                for (RelationMember m : rel.getMembers()) {
                    OsmPrimitive mp = m.getMember();
                    if (!mp.isUsable()) continue;
                    hasUsableMember = true;

                    String role = m.getRole() == null ? "" : m.getRole().trim();
                    if (mp instanceof Way mw && (role.isEmpty() || "outer".equals(role))) {
                        outerWays.add(mw);
                    }

                    boolean memberMarked = (mp instanceof Way mw2 && waysToDelete.contains(mw2))
                            || (mp instanceof Relation mr && relationsToDelete.contains(mr));
                    if (!memberMarked) {
                        allUsableMembersDeleted = false;
                    }
                }

                boolean isAreaFeatureRel = rel.isMultipolygon()
                        || rel.hasKey("building")
                        || rel.hasKey("building:part")
                        || rel.hasKey("leisure")
                        || rel.hasKey("natural");

                if (isAreaFeatureRel && !outerWays.isEmpty() && waysToDelete.containsAll(outerWays)) {
                    relationsToDelete.add(rel);
                    relationsToDeleteOrdered.add(rel);
                    changed = true;
                    // Also sweep inner hole ways belonging to this deleted multipolygon
                    for (RelationMember m : rel.getMembers()) {
                        if (m.isWay()) {
                            Way innerW = m.getWay();
                            if (innerW.isUsable() && !parcelSet.contains(innerW) && waysToDelete.add(innerW)) {
                                waysToDeleteOrdered.add(innerW);
                            }
                        }
                    }
                } else if (hasUsableMember && allUsableMembersDeleted) {
                    relationsToDelete.add(rel);
                    relationsToDeleteOrdered.add(rel);
                    changed = true;
                }
            }
        }

        // 3. Collect candidate interior & way-owned nodes, strictly protecting any node used by surviving primitives
        Set<Node> candidateNodes = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Node> candidateNodesOrdered = new ArrayList<>();

        for (Way dw : waysToDeleteOrdered) {
            for (Node n : dw.getNodes()) {
                if (n.isUsable() && candidateNodes.add(n)) {
                    candidateNodesOrdered.add(n);
                }
            }
        }

        for (Node n : ds.getNodes()) {
            if (!n.isUsable() || candidateNodes.contains(n)) continue;
            LatLon c = n.getCoor();
            if (c == null) continue;
            if (c.lat() < boxMinLat || c.lat() > boxMaxLat || c.lon() < boxMinLon || c.lon() > boxMaxLon) continue;
            LayoutGeometry.Point pt = proj.project(c);
            if (parcelUnionArea.contains(pt.x(), pt.y()) && minDistanceToRings(pt, parcelRings) > 0.15) {
                if (candidateNodes.add(n)) {
                    candidateNodesOrdered.add(n);
                }
            }
        }

        Set<Node> protectedNodes = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Way w : ds.getWays()) {
            if (!w.isUsable() || waysToDelete.contains(w)) continue;
            protectedNodes.addAll(w.getNodes());
        }
        for (Relation rel : ds.getRelations()) {
            if (!rel.isUsable() || relationsToDelete.contains(rel)) continue;
            for (RelationMember m : rel.getMembers()) {
                if (m.isNode() && m.getNode().isUsable()) {
                    protectedNodes.add(m.getNode());
                }
            }
        }

        List<Node> nodesToDeleteOrdered = new ArrayList<>();
        Set<Node> nodesToDelete = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Node n : candidateNodesOrdered) {
            if (!protectedNodes.contains(n) && nodesToDelete.add(n)) {
                nodesToDeleteOrdered.add(n);
            }
        }

        if (waysToDeleteOrdered.isEmpty() && nodesToDeleteOrdered.isEmpty() && relationsToDeleteOrdered.isEmpty()) {
            return new ClearResult(parcelWays.size(), 0, 0, 0, null);
        }

        // 4. Build safe atomic SequenceCommand:
        //    (a) Detach deleted members from any surviving external relations
        //    (b) Delete interior relations (parents before children)
        //    (c) Delete interior ways
        //    (d) Delete unshared interior/orphan nodes
        Set<OsmPrimitive> allDeletedPrimitives = Collections.newSetFromMap(new IdentityHashMap<>());
        allDeletedPrimitives.addAll(relationsToDelete);
        allDeletedPrimitives.addAll(waysToDelete);
        allDeletedPrimitives.addAll(nodesToDelete);

        List<Command> cmds = new ArrayList<>();
        for (Relation rel : ds.getRelations()) {
            if (!rel.isUsable() || relationsToDelete.contains(rel)) continue;
            boolean referencesDeleted = false;
            for (RelationMember m : rel.getMembers()) {
                if (allDeletedPrimitives.contains(m.getMember())) {
                    referencesDeleted = true;
                    break;
                }
            }
            if (referencesDeleted) {
                Relation updated = new Relation(rel);
                updated.removeMembersFor(allDeletedPrimitives);
                cmds.add(new ChangeCommand(ds, rel, updated));
            }
        }

        if (!relationsToDeleteOrdered.isEmpty()) {
            List<Relation> sortedRels = orderRelationsParentFirst(relationsToDeleteOrdered, relationsToDelete);
            for (Relation r : sortedRels) {
                cmds.add(new DeleteCommand(ds, r));
            }
        }
        if (!waysToDeleteOrdered.isEmpty()) {
            cmds.add(new DeleteCommand(ds, waysToDeleteOrdered));
        }
        if (!nodesToDeleteOrdered.isEmpty()) {
            cmds.add(new DeleteCommand(ds, nodesToDeleteOrdered));
        }

        Command seq = new SequenceCommand("清空选中地块内点线", cmds);
        return new ClearResult(
                parcelWays.size(),
                waysToDeleteOrdered.size(),
                nodesToDeleteOrdered.size(),
                relationsToDeleteOrdered.size(),
                seq);
    }

    private static List<Relation> orderRelationsParentFirst(List<Relation> list, Set<Relation> targetSet) {
        if (list.size() <= 1) return list;
        List<Relation> remaining = new ArrayList<>(list);
        List<Relation> ordered = new ArrayList<>(list.size());
        Set<Relation> placed = Collections.newSetFromMap(new IdentityHashMap<>());

        while (!remaining.isEmpty()) {
            boolean progress = false;
            for (int i = 0; i < remaining.size(); i++) {
                Relation candidate = remaining.get(i);
                boolean hasUnplacedParent = false;
                for (Relation other : remaining) {
                    if (other == candidate || placed.contains(other)) continue;
                    for (RelationMember m : other.getMembers()) {
                        if (m.getMember() == candidate && targetSet.contains(other)) {
                            hasUnplacedParent = true;
                            break;
                        }
                    }
                    if (hasUnplacedParent) break;
                }
                if (!hasUnplacedParent) {
                    ordered.add(candidate);
                    placed.add(candidate);
                    remaining.remove(i);
                    progress = true;
                    break;
                }
            }
            if (!progress) {
                ordered.addAll(remaining);
                break;
            }
        }
        return ordered;
    }

    private static boolean isProtectedLinearWay(Way w) {
        if (w.hasKey("railway") || w.hasKey("aerialway")) return true;
        String power = cleanLower(w.get("power"));
        if ("line".equals(power) || "minor_line".equals(power)) return true;
        String waterway = cleanLower(w.get("waterway"));
        if ("river".equals(waterway) || "canal".equals(waterway)) return true;
        String hw = cleanLower(w.get("highway"));
        return PROTECTED_HIGHWAYS.contains(hw);
    }

    private static boolean touchesLatLonBox(Way w, double minLat, double minLon, double maxLat, double maxLon) {
        for (Node n : w.getNodes()) {
            LatLon c = n.getCoor();
            if (c != null && c.lat() >= minLat && c.lat() <= maxLat && c.lon() >= minLon && c.lon() <= maxLon) {
                return true;
            }
        }
        return false;
    }

    private static List<LayoutGeometry.Point> projectOpenRing(Way way, LocalMeters proj) {
        List<Node> nodes = way.getNodes();
        int limit = way.isClosed() && nodes.size() > 1 ? nodes.size() - 1 : nodes.size();
        List<LayoutGeometry.Point> pts = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            LatLon c = nodes.get(i).getCoor();
            if (c != null) pts.add(proj.project(c));
        }
        return pts;
    }

    private static List<LayoutGeometry.Point> projectPolyline(Way way, LocalMeters proj) {
        List<LayoutGeometry.Point> pts = new ArrayList<>(way.getNodesCount());
        for (Node n : way.getNodes()) {
            LatLon c = n.getCoor();
            if (c != null) pts.add(proj.project(c));
        }
        return pts;
    }

    private static Area toArea(List<LayoutGeometry.Point> ring) {
        Path2D.Double path = new Path2D.Double();
        for (int i = 0; i < ring.size(); i++) {
            LayoutGeometry.Point p = ring.get(i);
            if (i == 0) path.moveTo(p.x(), p.y());
            else path.lineTo(p.x(), p.y());
        }
        path.closePath();
        return new Area(path);
    }

    private static double polygonArea(List<LayoutGeometry.Point> ring) {
        if (ring.size() < 3) return 0.0;
        double sum = 0.0;
        LayoutGeometry.Point o = ring.get(0);
        for (int i = 0; i < ring.size(); i++) {
            LayoutGeometry.Point a = ring.get(i);
            LayoutGeometry.Point b = ring.get((i + 1) % ring.size());
            sum += (a.x() - o.x()) * (b.y() - o.y()) - (b.x() - o.x()) * (a.y() - o.y());
        }
        return Math.abs(sum) * 0.5;
    }

    private static double computeArea(Area area) {
        if (area.isEmpty()) return 0.0;
        PathIterator it = new FlatteningPathIterator(area.getPathIterator(null), 0.15);
        double[] coords = new double[6];
        double totalSigned = 0.0;
        double startX = 0, startY = 0, prevX = 0, prevY = 0;
        boolean hasSubpath = false;
        while (!it.isDone()) {
            int seg = it.currentSegment(coords);
            switch (seg) {
                case PathIterator.SEG_MOVETO -> {
                    startX = prevX = coords[0];
                    startY = prevY = coords[1];
                    hasSubpath = true;
                }
                case PathIterator.SEG_LINETO -> {
                    if (hasSubpath) {
                        totalSigned += prevX * coords[1] - coords[0] * prevY;
                        prevX = coords[0];
                        prevY = coords[1];
                    }
                }
                case PathIterator.SEG_CLOSE -> {
                    if (hasSubpath) {
                        totalSigned += prevX * startY - startX * prevY;
                        hasSubpath = false;
                    }
                }
                default -> {}
            }
            it.next();
        }
        return Math.abs(totalSigned) * 0.5;
    }

    private static double minDistanceToRings(LayoutGeometry.Point pt, List<List<LayoutGeometry.Point>> rings) {
        double minSq = Double.POSITIVE_INFINITY;
        for (List<LayoutGeometry.Point> ring : rings) {
            int n = ring.size();
            for (int i = 0; i < n; i++) {
                LayoutGeometry.Point a = ring.get(i);
                LayoutGeometry.Point b = ring.get((i + 1) % n);
                double dx = b.x() - a.x();
                double dy = b.y() - a.y();
                double lenSq = dx * dx + dy * dy;
                double t = lenSq < 1e-12 ? 0.0
                        : Math.max(0.0, Math.min(1.0, ((pt.x() - a.x()) * dx + (pt.y() - a.y()) * dy) / lenSq));
                double ex = a.x() + t * dx - pt.x();
                double ey = a.y() + t * dy - pt.y();
                minSq = Math.min(minSq, ex * ex + ey * ey);
            }
        }
        return Math.sqrt(minSq);
    }

    private static String cleanLower(String val) {
        return val == null ? "" : val.trim().toLowerCase(Locale.ROOT);
    }

    private static final class LocalMeters {
        private static final double R = 6371008.8;
        private final double lat0;
        private final double lon0;
        private final double cos;

        LocalMeters(LatLon origin) {
            this.lat0 = origin.lat();
            this.lon0 = origin.lon();
            this.cos = Math.max(0.01, Math.cos(Math.toRadians(lat0)));
        }

        LayoutGeometry.Point project(LatLon ll) {
            return new LayoutGeometry.Point(
                    R * Math.toRadians(ll.lon() - lon0) * cos,
                    R * Math.toRadians(ll.lat() - lat0));
        }
    }
}
