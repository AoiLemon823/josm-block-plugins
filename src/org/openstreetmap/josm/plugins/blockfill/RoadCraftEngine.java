package org.openstreetmap.josm.plugins.blockfill;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeNodesCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.DeleteCommand;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;

/**
 * Topological JOSM adapter for {@link RoadCraftGeometry}.
 * Produces live preview primitives and atomic {@link SequenceCommand} transactions with shared junction nodes.
 */
public final class RoadCraftEngine {

    public enum Tool {
        COMPOUND("复合断面", "由单条道路中心线展开双幅主路、两侧辅路与慢行道"),
        SLIP_LANE("右转渠化", "在交叉口自动生成相切右转专用匝道与三角导流安全岛"),
        ROUNDABOUT("智能环岛", "在交叉口裁剪原路并生成标准单向环岛与 Y 型分离引道"),
        SUBDIVIDE("支路切分", "按控规街坊尺度在闭合大街区内生成正交支路网并连通外围道路");

        private final String label;
        private final String hint;

        Tool(String label, String hint) {
            this.label = label;
            this.hint = hint;
        }

        public String label() { return label; }
        public String hint() { return hint; }
    }

    public record PreviewPlan(
            Tool tool,
            BlockFillMode.LocalMeters projection,
            List<RoadCraftGeometry.GeneratedWay> ways,
            List<RoadCraftGeometry.GeneratedArea> areas,
            List<RoadCraftGeometry.Point> junctionDots,
            String summary,
            RunnableExecutor committer) {

        public boolean isEmpty() {
            return ways.isEmpty() && areas.isEmpty();
        }
    }

    @FunctionalInterface
    public interface RunnableExecutor {
        SequenceCommand buildCommand();
    }

    private RoadCraftEngine() {}

    // ── 1. Compound Road Plan ────────────────────────────────────────────────

    public static PreviewPlan planCompound(
            DataSet ds,
             RoadCraftGeometry.CompoundSpec spec,
            boolean deleteCenterline) {
        if (ds == null) throw new IllegalArgumentException("请先打开可编辑的 OSM 图层。");
        List<Way> selected = ds.getSelectedWays().stream()
                .filter(w -> w.isUsable() && !w.isClosed() && w.getNodesCount() >= 2)
                .toList();
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("复合断面：请先在地图上选中至少一条未闭合的道路中心线 way。");
        }
        LatLon origin = firstCoord(selected.get(0));
        BlockFillMode.LocalMeters meters = new BlockFillMode.LocalMeters(origin.lat(), origin.lon());

        List<RoadCraftGeometry.GeneratedWay> allWays = new ArrayList<>();
        for (Way src : selected) {
            List<RoadCraftGeometry.Point> cl = projectWay(src, meters);
            String srcHw = src.get("highway");
            RoadCraftGeometry.CompoundSpec effective = (spec.mainHighway() == null || "auto".equals(spec.mainHighway()))
                    ? new RoadCraftGeometry.CompoundSpec(
                            spec.dualCarriageway(), spec.carriagewayOffsetM(),
                            spec.leftFrontage(), spec.rightFrontage(), spec.frontageOffsetM(),
                            spec.leftSlow(), spec.rightSlow(), spec.slowOffsetM(),
                            spec.rightHandTraffic(),
                            srcHw == null || srcHw.isBlank() ? "primary" : srcHw,
                            spec.frontageHighway(), spec.slowHighway())
                    : spec;
            allWays.addAll(RoadCraftGeometry.buildCompoundRoad(cl, effective));
        }
        if (allWays.isEmpty()) {
            throw new IllegalArgumentException("请至少勾选一项要展开的车行道、辅路或慢行道。");
        }

        String summary = String.format(Locale.ROOT, "复合断面预览：由 %d 条中心线展开 %d 条平行车行/慢行道",
                selected.size(), allWays.size());

        return new PreviewPlan(Tool.COMPOUND, meters, List.copyOf(allWays), List.of(), List.of(), summary, () -> {
            List<Command> cmds = new ArrayList<>();
            Map<String, Node> nodeCache = new LinkedHashMap<>();
            for (RoadCraftGeometry.GeneratedWay gw : allWays) {
                Way w = createWay(ds, gw, meters, cmds, nodeCache, Map.of());
                cmds.add(new AddCommand(ds, w));
            }
            if (deleteCenterline) {
                Set<Node> candidateOrphans = new HashSet<>();
                for (Way src : selected) {
                    candidateOrphans.addAll(src.getNodes());
                    cmds.add(new DeleteCommand(ds, src));
                }
                for (Node n : candidateOrphans) {
                    long otherRefs = n.getReferrers().stream()
                            .filter(r -> !(r instanceof Way rw && selected.contains(rw)))
                            .count();
                    if (otherRefs == 0 && !n.isTagged()) {
                        cmds.add(new DeleteCommand(ds, n));
                    }
                }
            }
            return new SequenceCommand("复合道路断面：" + allWays.size() + "条道路", cmds);
        });
    }

    // ── 2. Channelised Slip-Lane Plan ────────────────────────────────────────

    private record ArmRef(
            int armId,
            Way way,
            boolean forwardFromJunction,
            int junctionNodeIndex,
            RoadCraftGeometry.RoadArm geomArm) {}

    public static PreviewPlan planSlipLanes(
            DataSet ds,
            double setbackM,
            boolean withIsland,
            double islandClearanceM,
            boolean rightHandTraffic) {
        if (ds == null) throw new IllegalArgumentException("请先打开可编辑的 OSM 图层。");

        Node junction = resolveSelectedJunctionNode(ds);
        if (junction == null || junction.getCoor() == null) {
            throw new IllegalArgumentException("右转渠化：请选中一个道路交叉口节点，或同时选中两条相交的 highway 道路。");
        }
        Set<Way> restrictWays = new HashSet<>(ds.getSelectedWays());
        BlockFillMode.LocalMeters meters = new BlockFillMode.LocalMeters(junction.getCoor().lat(), junction.getCoor().lon());
        RoadCraftGeometry.Point center = toGeom(meters.project(junction.getCoor()));

        List<ArmRef> armRefs = collectArmsAtJunction(junction, restrictWays, meters);
        if (armRefs.size() < 2) {
            throw new IllegalArgumentException("所选交叉口至少需要 2 条有效的道路分支。");
        }

        List<RoadCraftGeometry.RoadArm> geomArms = armRefs.stream().map(ArmRef::geomArm).toList();
        List<RoadCraftGeometry.SlipLaneItem> items = RoadCraftGeometry.buildSlipLanes(
                center, geomArms, setbackM, withIsland, islandClearanceM, rightHandTraffic);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("当前交叉口角度或道路长度不足以生成右转渠化匝道（可尝试调小切点距离）。");
        }

        List<RoadCraftGeometry.GeneratedWay> ways = new ArrayList<>();
        List<RoadCraftGeometry.GeneratedArea> areas = new ArrayList<>();
        List<RoadCraftGeometry.Point> contacts = new ArrayList<>();
        for (RoadCraftGeometry.SlipLaneItem item : items) {
            ways.add(item.slipWay());
            if (item.islandArea() != null) areas.add(item.islandArea());
            contacts.add(item.entrySplit().contactPoint());
            contacts.add(item.exitSplit().contactPoint());
        }

        Map<Integer, ArmRef> armById = new LinkedHashMap<>();
        for (ArmRef ar : armRefs) armById.put(ar.armId(), ar);

        String summary = String.format(Locale.ROOT, "右转渠化预览：%d 条专用匝道%s",
                ways.size(), areas.isEmpty() ? "" : " + " + areas.size() + " 座导流岛");

        return new PreviewPlan(Tool.SLIP_LANE, meters, List.copyOf(ways), List.copyOf(areas), List.copyOf(contacts), summary, () -> {
            List<Command> cmds = new ArrayList<>();
            Map<String, Node> nodeCache = new LinkedHashMap<>();
            Map<Way, List<PendingWayInsert>> insertsByWay = new LinkedHashMap<>();

            for (RoadCraftGeometry.SlipLaneItem item : items) {
                registerArmSplit(ds, armById.get(item.entrySplit().armId()), item.entrySplit(), meters, cmds, nodeCache, insertsByWay);
                registerArmSplit(ds, armById.get(item.exitSplit().armId()), item.exitSplit(), meters, cmds, nodeCache, insertsByWay);
            }

            // Apply all node insertions onto existing main roads cleanly (one ChangeNodesCommand per Way)
            applyPendingWayInserts(ds, insertsByWay, cmds);

            for (RoadCraftGeometry.GeneratedWay gw : ways) {
                Way slip = createWay(ds, gw, meters, cmds, nodeCache, Map.of());
                cmds.add(new AddCommand(ds, slip));
            }
            for (RoadCraftGeometry.GeneratedArea ga : areas) {
                Way island = createClosedAreaWay(ds, ga, meters, cmds, nodeCache);
                cmds.add(new AddCommand(ds, island));
            }
            return new SequenceCommand("交叉口右转渠化：" + ways.size() + "条匝道", cmds);
        });
    }

    // ── 3. Smart Roundabout Plan ─────────────────────────────────────────────

    public static PreviewPlan planRoundabout(
            DataSet ds,
            double radiusM,
            boolean flareApproaches,
            double flareLengthM,
            boolean rightHandTraffic) {
        if (ds == null) throw new IllegalArgumentException("请先打开可编辑的 OSM 图层。");
        Node junction = resolveSelectedJunctionNode(ds);
        if (junction == null || junction.getCoor() == null) {
            throw new IllegalArgumentException("智能环岛：请选中交叉口中心节点（或两条相交道路）。");
        }
        BlockFillMode.LocalMeters meters = new BlockFillMode.LocalMeters(junction.getCoor().lat(), junction.getCoor().lon());
        RoadCraftGeometry.Point center = toGeom(meters.project(junction.getCoor()));

        List<ArmRef> armRefs = collectArmsAtJunction(junction, Set.of(), meters);
        List<RoadCraftGeometry.RoadArm> geomArms = armRefs.stream().map(ArmRef::geomArm).toList();

        RoadCraftGeometry.RoundaboutPlan plan = RoadCraftGeometry.buildRoundabout(
                center, geomArms, radiusM, 28, flareApproaches, flareLengthM, rightHandTraffic);

        List<RoadCraftGeometry.GeneratedWay> previewWays = new ArrayList<>();
        previewWays.add(new RoadCraftGeometry.GeneratedWay(plan.ringPoints(), true, plan.ringTags(), "roundabout-ring"));
        List<RoadCraftGeometry.Point> contacts = new ArrayList<>();
        for (RoadCraftGeometry.RoundaboutConnection conn : plan.connections()) {
            contacts.add(conn.trimPoint());
            if (conn.flared()) {
                previewWays.add(conn.entryFlare());
                previewWays.add(conn.exitFlare());
            }
        }

        Map<Integer, RoadCraftGeometry.RoundaboutConnection> connByArm = new LinkedHashMap<>();
        for (RoadCraftGeometry.RoundaboutConnection c : plan.connections()) connByArm.put(c.armId(), c);

        String summary = String.format(Locale.ROOT, "智能环岛预览：半径 %.1fm，接入 %d 条道路%s",
                radiusM, plan.connections().size(), flareApproaches ? "（含 Y 型进出分流岛引道）" : "");

        return new PreviewPlan(Tool.ROUNDABOUT, meters, List.copyOf(previewWays), List.of(), List.copyOf(contacts), summary, () -> {
            List<Command> cmds = new ArrayList<>();
            Map<String, Node> nodeCache = new LinkedHashMap<>();

            // 1. Create roundabout ring Way first so all ring nodes are registered in nodeCache
            RoadCraftGeometry.GeneratedWay ringGw = new RoadCraftGeometry.GeneratedWay(
                    plan.ringPoints(), true, plan.ringTags(), "roundabout-ring");
            Way ringWay = createWay(ds, ringGw, meters, cmds, nodeCache, Map.of());
            cmds.add(new AddCommand(ds, ringWay));

            // 2. Group arms by their parent JOSM Way so through-ways and endpoint-ways trim cleanly
            Map<Way, List<ArmRef>> armsByWay = new LinkedHashMap<>();
            for (ArmRef ar : armRefs) {
                armsByWay.computeIfAbsent(ar.way(), k -> new ArrayList<>()).add(ar);
            }

            Set<Node> removedInteriorNodes = new HashSet<>();
            Set<Way> deletedWays = new HashSet<>();

            for (Map.Entry<Way, List<ArmRef>> entry : armsByWay.entrySet()) {
                Way w = entry.getKey();
                List<ArmRef> wArms = entry.getValue();
                List<Node> origNodes = w.getNodes();
                int jIdx = origNodes.indexOf(junction);
                if (jIdx < 0) continue;

                List<List<Node>> survivingChains = new ArrayList<>();
                for (ArmRef ar : wArms) {
                    RoadCraftGeometry.RoundaboutConnection conn = connByArm.get(ar.armId());
                    if (conn == null) continue;
                    Node trimNode = obtainSharedNode(ds, conn.trimPoint(), meters, cmds, nodeCache, Map.of());
                    List<Node> trimmed = trimArmNodes(origNodes, jIdx, ar.forwardFromJunction(), conn.trimDistanceM(), trimNode, meters, removedInteriorNodes);
                    if (trimmed.size() >= 2) {
                        survivingChains.add(trimmed);
                    }
                }

                if (survivingChains.isEmpty()) {
                    removedInteriorNodes.addAll(origNodes);
                    deletedWays.add(w);
                    cmds.add(new DeleteCommand(ds, w));
                } else {
                    cmds.add(new ChangeNodesCommand(ds, w, survivingChains.get(0)));
                    for (int extra = 1; extra < survivingChains.size(); extra++) {
                        Way splitClone = new Way();
                        splitClone.setKeys(w.getKeys());
                        splitClone.setNodes(survivingChains.get(extra));
                        cmds.add(new AddCommand(ds, splitClone));
                    }
                }
            }

            // 3. Add flare ways if enabled (they automatically share trimNode and ring nodes via nodeCache!)
            for (RoadCraftGeometry.RoundaboutConnection conn : plan.connections()) {
                if (conn.flared()) {
                    Way entryW = createWay(ds, conn.entryFlare(), meters, cmds, nodeCache, Map.of());
                    Way exitW = createWay(ds, conn.exitFlare(), meters, cmds, nodeCache, Map.of());
                    cmds.add(new AddCommand(ds, entryW));
                    cmds.add(new AddCommand(ds, exitW));
                }
            }

            // 4. Clean up center junction node if no other non-road way/relation holds it
            removedInteriorNodes.add(junction);
            Set<Node> usedInNewChains = new HashSet<>(nodeCache.values());
            for (Way w : armsByWay.keySet()) {
                if (deletedWays.contains(w)) continue;
                // Keep nodes that remain outside trim radius
                for (Node n : w.getNodes()) {
                    if (n.getCoor() != null) {
                        RoadCraftGeometry.Point gp = toGeom(meters.project(n.getCoor()));
                        if (Math.hypot(gp.x() - center.x(), gp.y() - center.y()) > radiusM + (flareApproaches ? flareLengthM * 0.95 : -0.2)) {
                            usedInNewChains.add(n);
                        }
                    }
                }
            }
            for (Node cand : removedInteriorNodes) {
                if (usedInNewChains.contains(cand) || cand.isTagged()) continue;
                boolean otherRef = cand.getReferrers().stream()
                        .anyMatch(r -> !(r instanceof Way rw && armsByWay.containsKey(rw)));
                if (!otherRef) {
                    cmds.add(new DeleteCommand(ds, cand));
                }
            }

            return new SequenceCommand("智能环岛生成（R=" + Math.round(radiusM) + "m）", cmds);
        });
    }

    // ── 4. Superblock Street Grid Subdivision Plan ───────────────────────────

    public static PreviewPlan planSubdivide(
            DataSet ds,
            double spacingU,
            double spacingV,
            String highwayTag,
            boolean snapPerimeterRoads) {
        if (ds == null) throw new IllegalArgumentException("请先打开可编辑的 OSM 图层。");
        List<Way> closedBlocks = ds.getSelectedWays().stream()
                .filter(w -> w.isUsable() && w.isClosed() && w.getNodesCount() >= 4)
                .toList();
        if (closedBlocks.isEmpty()) {
            throw new IllegalArgumentException("支路切分：请先选中一个闭合的大街区/地块 way。");
        }

        LatLon origin = firstCoord(closedBlocks.get(0));
        BlockFillMode.LocalMeters meters = new BlockFillMode.LocalMeters(origin.lat(), origin.lon());

        List<RoadCraftGeometry.GeneratedWay> gridWays = new ArrayList<>();
        for (Way blk : closedBlocks) {
            List<RoadCraftGeometry.Point> ring = projectWay(blk, meters);
            gridWays.addAll(RoadCraftGeometry.buildSubblockGrid(ring, spacingU, spacingV, highwayTag));
        }
        if (gridWays.isEmpty()) {
            throw new IllegalArgumentException("所选街区尺度已小于设定支路间距，无需继续切分（可调小目标间距）。");
        }

        List<Way> nearbyHighways = snapPerimeterRoads
                ? ds.getWays().stream()
                        .filter(w -> w.isUsable() && w.hasKey("highway") && !closedBlocks.contains(w) && w.getNodesCount() >= 2)
                        .filter(w -> nearOrigin(w, origin))
                        .toList()
                : List.of();

        // Snap endpoints within 10m of perimeter highway centerlines so new internal streets connect to outer roads!
        List<PerimeterSnap> snaps = new ArrayList<>();
        List<RoadCraftGeometry.GeneratedWay> adjustedWays = new ArrayList<>(gridWays.size());
        List<RoadCraftGeometry.Point> snapDots = new ArrayList<>();

        for (RoadCraftGeometry.GeneratedWay gw : gridWays) {
            List<RoadCraftGeometry.Point> pts = new ArrayList<>(gw.points());
            if (!nearbyHighways.isEmpty() && pts.size() >= 2) {
                PerimeterSnap s0 = findNearestHighwaySnap(pts.get(0), nearbyHighways, meters, 12.0);
                if (s0 != null) {
                    pts.set(0, s0.projectedPoint());
                    snaps.add(s0);
                    snapDots.add(s0.projectedPoint());
                }
                int lastIdx = pts.size() - 1;
                PerimeterSnap s1 = findNearestHighwaySnap(pts.get(lastIdx), nearbyHighways, meters, 12.0);
                if (s1 != null) {
                    pts.set(lastIdx, s1.projectedPoint());
                    snaps.add(s1);
                    snapDots.add(s1.projectedPoint());
                }
            }
            adjustedWays.add(new RoadCraftGeometry.GeneratedWay(List.copyOf(pts), false, gw.tags(), gw.role()));
        }

        String summary = String.format(Locale.ROOT, "支路网切分预览：生成 %d 条正交支路（交叉点与外围道路自动连通）",
                adjustedWays.size());

        return new PreviewPlan(Tool.SUBDIVIDE, meters, List.copyOf(adjustedWays), List.of(), List.copyOf(snapDots), summary, () -> {
            List<Command> cmds = new ArrayList<>();
            Map<String, Node> nodeCache = new LinkedHashMap<>();
            Map<Way, List<PendingWayInsert>> insertsByWay = new LinkedHashMap<>();

            for (PerimeterSnap snap : snaps) {
                if (snap.existingNode() != null) {
                    nodeCache.put(quantizedKey(snap.projectedPoint()), snap.existingNode());
                } else {
                    Node n = obtainSharedNode(ds, snap.projectedPoint(), meters, cmds, nodeCache, Map.of());
                    insertsByWay.computeIfAbsent(snap.way(), k -> new ArrayList<>())
                            .add(new PendingWayInsert(snap.segIndex(), snap.segT(), n));
                }
            }
            applyPendingWayInserts(ds, insertsByWay, cmds);

            for (RoadCraftGeometry.GeneratedWay gw : adjustedWays) {
                Way w = createWay(ds, gw, meters, cmds, nodeCache, Map.of());
                cmds.add(new AddCommand(ds, w));
            }
            return new SequenceCommand("街区支路切分：" + adjustedWays.size() + "条支路", cmds);
        });
    }

    // ── Internal Topological Helpers ─────────────────────────────────────────

    private record PendingWayInsert(int segIndex, double segT, Node node) {}

    private record PerimeterSnap(Way way, int segIndex, double segT, RoadCraftGeometry.Point projectedPoint, Node existingNode) {}

    private static Node resolveSelectedJunctionNode(DataSet ds) {
        List<Node> selNodes = ds.getSelectedNodes().stream()
                .filter(OsmPrimitive::isUsable)
                .toList();
        if (selNodes.size() == 1) {
            return selNodes.get(0);
        }
        List<Way> selWays = ds.getSelectedWays().stream()
                .filter(w -> w.isUsable() && w.hasKey("highway"))
                .toList();
        if (selWays.size() >= 2) {
            Set<Node> firstSet = new HashSet<>(selWays.get(0).getNodes());
            for (Node n : selWays.get(1).getNodes()) {
                if (firstSet.contains(n)) return n;
            }
        }
        return null;
    }

    private static List<ArmRef> collectArmsAtJunction(
            Node junction, Set<Way> restrictWays, BlockFillMode.LocalMeters meters) {
        List<ArmRef> out = new ArrayList<>();
        int nextArmId = 1;
        for (OsmPrimitive ref : junction.getReferrers()) {
            if (!(ref instanceof Way w) || !w.isUsable() || !w.hasKey("highway") || w.isClosed()) continue;
            if (w.hasTag("junction", "roundabout")) continue;
            if (!restrictWays.isEmpty() && restrictWays.size() >= 2 && !restrictWays.contains(w)) continue;

            List<Node> ns = w.getNodes();
            int idx = ns.indexOf(junction);
            if (idx < 0) continue;

            String hw = w.get("highway");
            boolean wayOnewayForward = w.hasTag("oneway", "yes") || w.hasTag("oneway", "1") || w.hasTag("oneway", "true");
            boolean wayOnewayReverse = w.hasTag("oneway", "-1");

            // Forward suffix: junction -> end
            if (idx < ns.size() - 1) {
                List<RoadCraftGeometry.Point> pts = new ArrayList<>();
                for (int i = idx; i < ns.size(); i++) {
                    if (ns.get(i).getCoor() != null) pts.add(toGeom(meters.project(ns.get(i).getCoor())));
                }
                if (pts.size() >= 2 && RoadCraftGeometry.polylineLength(pts) > 6.0) {
                    String mode = wayOnewayForward ? "out" : wayOnewayReverse ? "in" : "both";
                    out.add(new ArmRef(nextArmId++, w, true, idx, new RoadCraftGeometry.RoadArm(nextArmId - 1, pts, hw, mode)));
                }
            }

            // Backward prefix: junction -> start
            if (idx > 0) {
                List<RoadCraftGeometry.Point> pts = new ArrayList<>();
                for (int i = idx; i >= 0; i--) {
                    if (ns.get(i).getCoor() != null) pts.add(toGeom(meters.project(ns.get(i).getCoor())));
                }
                if (pts.size() >= 2 && RoadCraftGeometry.polylineLength(pts) > 6.0) {
                    String mode = wayOnewayForward ? "in" : wayOnewayReverse ? "out" : "both";
                    out.add(new ArmRef(nextArmId++, w, false, idx, new RoadCraftGeometry.RoadArm(nextArmId - 1, pts, hw, mode)));
                }
            }
        }
        return out;
    }

    private static void registerArmSplit(
            DataSet ds,
            ArmRef arm,
            RoadCraftGeometry.ArmSplit split,
            BlockFillMode.LocalMeters meters,
            List<Command> cmds,
            Map<String, Node> nodeCache,
            Map<Way, List<PendingWayInsert>> insertsByWay) {
        if (arm == null) return;
        Way w = arm.way();
        List<Node> ns = w.getNodes();
        int jIdx = arm.junctionNodeIndex();

        double acc = 0;
        if (arm.forwardFromJunction()) {
            for (int i = jIdx; i < ns.size() - 1; i++) {
                RoadCraftGeometry.Point a = toGeom(meters.project(ns.get(i).getCoor()));
                RoadCraftGeometry.Point b = toGeom(meters.project(ns.get(i + 1).getCoor()));
                double seg = Math.hypot(b.x() - a.x(), b.y() - a.y());
                if (acc + seg >= split.distanceAlongM() - 1e-4 || i == ns.size() - 2) {
                    bindOrQueueInsert(ds, w, i, ns.get(i), ns.get(i + 1), a, b, (split.distanceAlongM() - acc) / Math.max(1e-6, seg),
                            split.contactPoint(), meters, cmds, nodeCache, insertsByWay);
                    return;
                }
                acc += seg;
            }
        } else {
            for (int i = jIdx; i > 0; i--) {
                RoadCraftGeometry.Point a = toGeom(meters.project(ns.get(i).getCoor()));
                RoadCraftGeometry.Point b = toGeom(meters.project(ns.get(i - 1).getCoor()));
                double seg = Math.hypot(b.x() - a.x(), b.y() - a.y());
                if (acc + seg >= split.distanceAlongM() - 1e-4 || i == 1) {
                    double tFromBackward = Math.max(0, Math.min(1, (split.distanceAlongM() - acc) / Math.max(1e-6, seg)));
                    // Segment in Way order is (i - 1) -> i, so fraction in forward Way order is (1 - tFromBackward)
                    bindOrQueueInsert(ds, w, i - 1, ns.get(i - 1), ns.get(i), b, a, 1.0 - tFromBackward,
                            split.contactPoint(), meters, cmds, nodeCache, insertsByWay);
                    return;
                }
                acc += seg;
            }
        }
    }

    private static void bindOrQueueInsert(
            DataSet ds,
            Way w,
            int forwardSegIdx,
            Node segStartNode,
            Node segEndNode,
            RoadCraftGeometry.Point pStart,
            RoadCraftGeometry.Point pEnd,
            double forwardT,
            RoadCraftGeometry.Point contactPt,
            BlockFillMode.LocalMeters meters,
            List<Command> cmds,
            Map<String, Node> nodeCache,
            Map<Way, List<PendingWayInsert>> insertsByWay) {
        if (Math.hypot(contactPt.x() - pStart.x(), contactPt.y() - pStart.y()) <= 0.65) {
            nodeCache.put(quantizedKey(contactPt), segStartNode);
            return;
        }
        if (Math.hypot(contactPt.x() - pEnd.x(), contactPt.y() - pEnd.y()) <= 0.65) {
            nodeCache.put(quantizedKey(contactPt), segEndNode);
            return;
        }
        Node inserted = obtainSharedNode(ds, contactPt, meters, cmds, nodeCache, Map.of());
        insertsByWay.computeIfAbsent(w, k -> new ArrayList<>())
                .add(new PendingWayInsert(forwardSegIdx, Math.max(0.001, Math.min(0.999, forwardT)), inserted));
    }

    private static void applyPendingWayInserts(
            DataSet ds, Map<Way, List<PendingWayInsert>> insertsByWay, List<Command> cmds) {
        for (Map.Entry<Way, List<PendingWayInsert>> entry : insertsByWay.entrySet()) {
            Way w = entry.getKey();
            List<PendingWayInsert> inserts = new ArrayList<>(entry.getValue());
            inserts.sort(Comparator.comparingInt(PendingWayInsert::segIndex).thenComparingDouble(PendingWayInsert::segT));

            List<Node> orig = w.getNodes();
            List<Node> updated = new ArrayList<>(orig.size() + inserts.size());
            int cursor = 0;
            for (int seg = 0; seg < orig.size() - 1; seg++) {
                updated.add(orig.get(seg));
                Node prevInserted = null;
                while (cursor < inserts.size() && inserts.get(cursor).segIndex() == seg) {
                    Node cand = inserts.get(cursor).node();
                    if (cand != prevInserted && cand != orig.get(seg) && cand != orig.get(seg + 1)) {
                        updated.add(cand);
                        prevInserted = cand;
                    }
                    cursor++;
                }
            }
            updated.add(orig.get(orig.size() - 1));
            if (!updated.equals(orig)) {
                cmds.add(new ChangeNodesCommand(ds, w, updated));
            }
        }
    }

    private static List<Node> trimArmNodes(
            List<Node> origNodes,
            int junctionIdx,
            boolean forwardFromJunction,
            double trimDistM,
            Node trimNode,
            BlockFillMode.LocalMeters meters,
            Set<Node> removedInterior) {
        double acc = 0;
        if (forwardFromJunction) {
            for (int i = junctionIdx; i < origNodes.size() - 1; i++) {
                RoadCraftGeometry.Point a = toGeom(meters.project(origNodes.get(i).getCoor()));
                RoadCraftGeometry.Point b = toGeom(meters.project(origNodes.get(i + 1).getCoor()));
                double seg = Math.hypot(b.x() - a.x(), b.y() - a.y());
                if (acc + seg > trimDistM + 0.4) {
                    List<Node> kept = new ArrayList<>();
                    kept.add(trimNode);
                    for (int k = i + 1; k < origNodes.size(); k++) kept.add(origNodes.get(k));
                    return kept;
                }
                if (i > junctionIdx) removedInterior.add(origNodes.get(i));
                acc += seg;
            }
            return List.of();
        } else {
            for (int i = junctionIdx; i > 0; i--) {
                RoadCraftGeometry.Point a = toGeom(meters.project(origNodes.get(i).getCoor()));
                RoadCraftGeometry.Point b = toGeom(meters.project(origNodes.get(i - 1).getCoor()));
                double seg = Math.hypot(b.x() - a.x(), b.y() - a.y());
                if (acc + seg > trimDistM + 0.4) {
                    List<Node> kept = new ArrayList<>();
                    for (int k = 0; k <= i - 1; k++) kept.add(origNodes.get(k));
                    kept.add(trimNode);
                    return kept;
                }
                if (i < junctionIdx) removedInterior.add(origNodes.get(i));
                acc += seg;
            }
            return List.of();
        }
    }

    private static PerimeterSnap findNearestHighwaySnap(
            RoadCraftGeometry.Point pt,
            List<Way> highways,
            BlockFillMode.LocalMeters meters,
            double maxDistM) {
        PerimeterSnap best = null;
        double bestDist = maxDistM;
        for (Way w : highways) {
            List<Node> ns = w.getNodes();
            for (int i = 0; i < ns.size() - 1; i++) {
                Node na = ns.get(i), nb = ns.get(i + 1);
                if (na.getCoor() == null || nb.getCoor() == null) continue;
                RoadCraftGeometry.Point a = toGeom(meters.project(na.getCoor()));
                RoadCraftGeometry.Point b = toGeom(meters.project(nb.getCoor()));
                double dx = b.x() - a.x(), dy = b.y() - a.y();
                double lenSq = dx * dx + dy * dy;
                if (lenSq < 1e-9) continue;
                double t = Math.max(0.0, Math.min(1.0, ((pt.x() - a.x()) * dx + (pt.y() - a.y()) * dy) / lenSq));
                RoadCraftGeometry.Point proj = new RoadCraftGeometry.Point(a.x() + t * dx, a.y() + t * dy);
                double d = Math.hypot(proj.x() - pt.x(), proj.y() - pt.y());
                if (d < bestDist) {
                    bestDist = d;
                    Node existing = null;
                    if (Math.hypot(proj.x() - a.x(), proj.y() - a.y()) <= 0.75) {
                        existing = na;
                        proj = a;
                    } else if (Math.hypot(proj.x() - b.x(), proj.y() - b.y()) <= 0.75) {
                        existing = nb;
                        proj = b;
                    }
                    best = new PerimeterSnap(w, i, t, proj, existing);
                }
            }
        }
        return best;
    }

    private static Way createWay(
            DataSet ds,
            RoadCraftGeometry.GeneratedWay gw,
            BlockFillMode.LocalMeters meters,
            List<Command> cmds,
            Map<String, Node> nodeCache,
            Map<String, Node> prebound) {
        Way w = new Way();
        List<Node> nodes = new ArrayList<>();
        for (RoadCraftGeometry.Point pt : gw.points()) {
            Node n = obtainSharedNode(ds, pt, meters, cmds, nodeCache, prebound);
            if (nodes.isEmpty() || nodes.get(nodes.size() - 1) != n) {
                nodes.add(n);
            }
        }
        if (gw.closed() && nodes.size() >= 3 && nodes.get(0) != nodes.get(nodes.size() - 1)) {
            nodes.add(nodes.get(0));
        }
        w.setNodes(nodes);
        w.setKeys(gw.tags());
        return w;
    }

    private static Way createClosedAreaWay(
            DataSet ds,
            RoadCraftGeometry.GeneratedArea ga,
            BlockFillMode.LocalMeters meters,
            List<Command> cmds,
            Map<String, Node> nodeCache) {
        Way w = new Way();
        List<Node> nodes = new ArrayList<>();
        for (RoadCraftGeometry.Point pt : ga.ring()) {
            Node n = obtainSharedNode(ds, pt, meters, cmds, nodeCache, Map.of());
            if (nodes.isEmpty() || nodes.get(nodes.size() - 1) != n) {
                nodes.add(n);
            }
        }
        if (nodes.size() >= 3 && nodes.get(0) != nodes.get(nodes.size() - 1)) {
            nodes.add(nodes.get(0));
        }
        w.setNodes(nodes);
        w.setKeys(ga.tags());
        return w;
    }

    private static Node obtainSharedNode(
            DataSet ds,
            RoadCraftGeometry.Point pt,
            BlockFillMode.LocalMeters meters,
            List<Command> cmds,
            Map<String, Node> nodeCache,
            Map<String, Node> prebound) {
        String key = quantizedKey(pt);
        Node existing = prebound.get(key);
        if (existing != null) return existing;
        Node cached = nodeCache.get(key);
        if (cached != null) return cached;
        LatLon ll = meters.inverse(new BlockGeometry.Point(pt.x(), pt.y()));
        Node created = new Node(ll);
        nodeCache.put(key, created);
        cmds.add(new AddCommand(ds, created));
        return created;
    }

    private static String quantizedKey(RoadCraftGeometry.Point pt) {
        // 2 cm grid snapping ensures shared junction identity across intersecting generated ways
        long qx = Math.round(pt.x() * 50.0);
        long qy = Math.round(pt.y() * 50.0);
        return qx + ":" + qy;
    }

    private static List<RoadCraftGeometry.Point> projectWay(Way way, BlockFillMode.LocalMeters meters) {
        List<RoadCraftGeometry.Point> pts = new ArrayList<>(way.getNodesCount());
        for (Node n : way.getNodes()) {
            if (n.getCoor() != null) pts.add(toGeom(meters.project(n.getCoor())));
        }
        return pts;
    }

    private static RoadCraftGeometry.Point toGeom(BlockGeometry.Point p) {
        return new RoadCraftGeometry.Point(p.x(), p.y());
    }

    private static LatLon firstCoord(Way w) {
        for (Node n : w.getNodes()) {
            if (n.getCoor() != null) return n.getCoor();
        }
        throw new IllegalArgumentException("所选对象包含未定位节点。");
    }

    private static boolean nearOrigin(Way w, LatLon origin) {
        for (Node n : w.getNodes()) {
            LatLon c = n.getCoor();
            if (c != null && Math.abs(c.lat() - origin.lat()) <= 0.15 && Math.abs(c.lon() - origin.lon()) <= 0.15) {
                return true;
            }
        }
        return false;
    }
}
