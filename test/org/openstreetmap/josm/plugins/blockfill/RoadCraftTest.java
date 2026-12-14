package org.openstreetmap.josm.plugins.blockfill;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.JosmBaseDirectories;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * End-to-end geometry + JOSM topological connectivity + single-undo verification for {@link RoadCraftEngine}.
 */
public final class RoadCraftTest {
    public static void main(String[] args) {
        File home = new File("build/roadcraft-home");
        home.mkdirs();
        System.setProperty("josm.home", home.getAbsolutePath());
        Config.setBaseDirectoriesProvider(JosmBaseDirectories.getInstance());
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);

        testCompoundRoad();
        testChannelisedSlipLanes();
        testFlaredRoundabout();
        testSubblockGridConnectivity();

        System.out.println("PASS RoadCraftTest: compound roads, 4-quadrant slip lanes + islands, Y-flared roundabout, and connected subblock street grid");
    }

    private static void testCompoundRoad() {
        DataSet ds = new DataSet();
        Node n1 = new Node(new LatLon(30.0000, 104.0000));
        Node n2 = new Node(new LatLon(30.0000, 104.0020));
        Node n3 = new Node(new LatLon(30.0012, 104.0032));
        ds.addPrimitive(n1);
        ds.addPrimitive(n2);
        ds.addPrimitive(n3);
        Way center = new Way();
        center.setNodes(List.of(n1, n2, n3));
        center.put("highway", "primary");
        ds.addPrimitive(center);
        ds.setSelected(center);

        RoadCraftGeometry.CompoundSpec spec = new RoadCraftGeometry.CompoundSpec(
                true, 6.5, true, true, 14.5, false, false, 19.0, true, "auto", "service", "cycleway");
        RoadCraftEngine.PreviewPlan plan = RoadCraftEngine.planCompound(ds, spec, true);
        if (plan.ways().size() != 4) throw new AssertionError("Expected 2 main + 2 frontage ways");

        UndoRedoHandler undo = UndoRedoHandler.getInstance();
        undo.clean();
        SequenceCommand cmd = plan.committer().buildCommand();
        undo.add(cmd);

        long usableWays = ds.getWays().stream().filter(Way::isUsable).count();
        if (usableWays != 4) throw new AssertionError("Centerline should be replaced by 4 offset ways, got " + usableWays);
        for (Way w : ds.getWays()) {
            if (!w.isUsable()) continue;
            if (!"yes".equals(w.get("oneway"))) throw new AssertionError("Carriageway/frontage must have oneway=yes");
        }

        undo.undo();
        if (!center.isUsable() || ds.getWays().stream().filter(Way::isUsable).count() != 1) {
            throw new AssertionError("Single undo must restore original centerline");
        }
        undo.clean();
    }

    private static void testChannelisedSlipLanes() {
        DataSet ds = buildCrossroads("primary");
        Node junction = findCenterJunction(ds);
        ds.setSelected(junction);

        RoadCraftEngine.PreviewPlan plan = RoadCraftEngine.planSlipLanes(ds, 22.0, true, 3.0, true);
        if (plan.ways().size() != 4 || plan.areas().size() != 4) {
            throw new AssertionError("90-degree crossroads must produce 4 slip lanes and 4 traffic islands");
        }

        UndoRedoHandler undo = UndoRedoHandler.getInstance();
        undo.clean();
        undo.add(plan.committer().buildCommand());

        List<Way> mainWays = ds.getWays().stream()
                .filter(w -> w.isUsable() && "primary".equals(w.get("highway")))
                .toList();
        Set<Node> mainRoadNodes = new HashSet<>();
        for (Way mw : mainWays) mainRoadNodes.addAll(mw.getNodes());

        List<Way> slipWays = ds.getWays().stream()
                .filter(w -> w.isUsable() && "primary_link".equals(w.get("highway")))
                .toList();
        if (slipWays.size() != 4) throw new AssertionError("Expected 4 primary_link slip ways");
        for (Way sw : slipWays) {
            if (!mainRoadNodes.contains(sw.firstNode()) || !mainRoadNodes.contains(sw.lastNode())) {
                throw new AssertionError("Slip lane endpoints MUST be shared topological nodes on main roads");
            }
        }

        undo.undo();
        if (ds.getWays().stream().filter(Way::isUsable).count() != 2) {
            throw new AssertionError("Single undo must restore original 2 crossing roads");
        }
        undo.clean();
    }

    private static void testFlaredRoundabout() {
        DataSet ds = buildCrossroads("secondary");
        Node junction = findCenterJunction(ds);
        ds.setSelected(junction);

        RoadCraftEngine.PreviewPlan plan = RoadCraftEngine.planRoundabout(ds, 20.0, true, 25.0, true);
        UndoRedoHandler undo = UndoRedoHandler.getInstance();
        undo.clean();
        undo.add(plan.committer().buildCommand());

        Way ring = ds.getWays().stream()
                .filter(w -> w.isUsable() && "roundabout".equals(w.get("junction")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing roundabout ring way"));
        if (!ring.isClosed() || !"yes".equals(ring.get("oneway"))) {
            throw new AssertionError("Roundabout ring must be closed and oneway=yes");
        }
        Set<Node> ringNodes = new HashSet<>(ring.getNodes());

        List<Way> flares = ds.getWays().stream()
                .filter(w -> w.isUsable() && w != ring && "yes".equals(w.get("oneway")))
                .toList();
        if (flares.size() != 8) {
            throw new AssertionError("4 flared arms must create 8 entry/exit flare ways, got " + flares.size());
        }
        for (Way fl : flares) {
            if (!ringNodes.contains(fl.firstNode()) && !ringNodes.contains(fl.lastNode())) {
                throw new AssertionError("Flare leg must connect directly to a shared node on the roundabout ring");
            }
        }

        undo.undo();
        if (!junction.isUsable() || ds.getWays().stream().filter(Way::isUsable).count() != 2) {
            throw new AssertionError("Single undo must restore original crossroads before roundabout");
        }
        undo.clean();
    }

    private static void testSubblockGridConnectivity() {
        DataSet ds = new DataSet();
        // ~300m x 220m superblock bounded by 4 outer roads + 1 parcel polygon
        Node sw = new Node(new LatLon(30.0000, 104.0000));
        Node se = new Node(new LatLon(30.0000, 104.0032));
        Node ne = new Node(new LatLon(30.0022, 104.0032));
        Node nw = new Node(new LatLon(30.0022, 104.0000));
        for (Node n : List.of(sw, se, ne, nw)) ds.addPrimitive(n);

        Way south = roadWay(sw, se, "secondary");
        Way east = roadWay(se, ne, "secondary");
        Way north = roadWay(ne, nw, "secondary");
        Way west = roadWay(nw, sw, "secondary");
        for (Way w : List.of(south, east, north, west)) ds.addPrimitive(w);

        Way block = new Way();
        block.setNodes(List.of(sw, se, ne, nw, sw));
        block.put("landuse", "residential");
        ds.addPrimitive(block);
        ds.setSelected(block);

        RoadCraftEngine.PreviewPlan plan = RoadCraftEngine.planSubdivide(ds, 110.0, 100.0, "residential", true);
        if (plan.ways().size() < 2) throw new AssertionError("Expected orthogonal subdivision streets");

        UndoRedoHandler undo = UndoRedoHandler.getInstance();
        undo.clean();
        undo.add(plan.committer().buildCommand());

        Set<Node> outerRoadNodes = new HashSet<>();
        for (Way w : List.of(south, east, north, west)) outerRoadNodes.addAll(w.getNodes());

        List<Way> subStreets = ds.getWays().stream()
                .filter(w -> w.isUsable() && "residential".equals(w.get("highway")))
                .toList();
        for (Way st : subStreets) {
            if (!outerRoadNodes.contains(st.firstNode()) || !outerRoadNodes.contains(st.lastNode())) {
                throw new AssertionError("Subdivision street endpoints must snap and insert shared nodes onto outer perimeter highways");
            }
        }

        undo.undo();
        if (south.getNodesCount() != 2 || east.getNodesCount() != 2) {
            throw new AssertionError("Single undo must remove inserted perimeter nodes cleanly");
        }
        undo.clean();
    }

    private static DataSet buildCrossroads(String hw) {
        DataSet ds = new DataSet();
        Node c = new Node(new LatLon(30.0000, 104.0000));
        Node s = new Node(new LatLon(29.9985, 104.0000));
        Node n = new Node(new LatLon(30.0015, 104.0000));
        Node w = new Node(new LatLon(30.0000, 103.9982));
        Node e = new Node(new LatLon(30.0000, 104.0018));
        for (Node nd : List.of(c, s, n, w, e)) ds.addPrimitive(nd);

        Way ns = new Way();
        ns.setNodes(List.of(s, c, n));
        ns.put("highway", hw);
        Way we = new Way();
        we.setNodes(List.of(w, c, e));
        we.put("highway", hw);
        ds.addPrimitive(ns);
        ds.addPrimitive(we);
        return ds;
    }

    private static Node findCenterJunction(DataSet ds) {
        return ds.getNodes().stream()
                .filter(n -> n.getReferrers().size() >= 2)
                .findFirst()
                .orElseThrow();
    }

    private static Way roadWay(Node a, Node b, String hw) {
        Way w = new Way();
        w.setNodes(List.of(a, b));
        w.put("highway", hw);
        return w;
    }
}
