package org.openstreetmap.josm.plugins.blocklayout;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.JosmBaseDirectories;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Verifies {@link ParcelCleaner} topological safety:
 * clears interior buildings, multipolygon shops, lawns, trees/POIs, orphan nodes, and internal driveways,
 * while strictly protecting the parcel itself, neighboring parcels, perimeter roads, shared boundary/junction nodes,
 * and external relations, with full single-step {@code Ctrl+Z} undo restoration.
 */
public final class ParcelCleanerTest {

    private static LatLon atMeters(double xMeters, double yMeters) {
        double lat0 = 23.1300;
        double lon0 = 113.3300;
        double r = 6371008.8;
        double lat = lat0 + Math.toDegrees(yMeters / r);
        double lon = lon0 + Math.toDegrees(xMeters / (r * Math.cos(Math.toRadians(lat0))));
        return new LatLon(lat, lon);
    }

    public static void main(String[] args) {
        File home = new File("build-layout/cleaner-home");
        home.mkdirs();
        System.setProperty("josm.home", home.getAbsolutePath());
        Config.setBaseDirectoriesProvider(JosmBaseDirectories.getInstance());
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);

        DataSet ds = new DataSet();
        List<Command> setup = new ArrayList<>();

        // 1. Target parcel P: [0..120] x [0..100]
        Node p0 = addNode(ds, setup, 0, 0);
        Node p1 = addNode(ds, setup, 120, 0);
        Node p2 = addNode(ds, setup, 120, 100);
        Node p3 = addNode(ds, setup, 0, 100);
        Way parcel = addClosedWay(ds, setup, List.of(p0, p1, p2, p3), Map.of("landuse", "residential", "blockfill:class", "0701"));

        // 2. Adjacent parcel P_adj sharing east edge (p1, p2): [120..220] x [0..100]
        Node q1 = addNode(ds, setup, 220, 0);
        Node q2 = addNode(ds, setup, 220, 100);
        Way adjParcel = addClosedWay(ds, setup, List.of(p1, q1, q2, p2), Map.of("landuse", "residential"));
        Way adjBuilding = addRectBuilding(ds, setup, 145, 25, 185, 55, Map.of("building", "apartments"));
        Node adjTree = addNode(ds, setup, 160, 75);
        adjTree.put("natural", "tree");

        // 3. Perimeter municipal road running south of P (y = -6m), with shared entrance node at (60, -6)
        Node rLeft = addNode(ds, setup, -20, -6);
        Node rJunction = addNode(ds, setup, 60, -6);
        Node rRight = addNode(ds, setup, 240, -6);
        Way outerRoad = addOpenWay(ds, setup, List.of(rLeft, rJunction, rRight), Map.of("highway", "secondary", "name", "振业路"));

        // 4. Internal service driveway connecting from rJunction into parcel interior
        Node s1 = addNode(ds, setup, 60, 25);
        Node s2 = addNode(ds, setup, 60, 75);
        Node s3 = addNode(ds, setup, 95, 75);
        Way internalService = addOpenWay(ds, setup, List.of(rJunction, s1, s2, s3), Map.of("highway", "service"));

        // 5. Interior building, garden, zero-setback building sharing p0 with parcel boundary, tree, POI & orphan node
        Way interiorBld = addRectBuilding(ds, setup, 18, 22, 48, 42, Map.of("building", "apartments", "building:levels", "7"));
        Way interiorGarden = addRectBuilding(ds, setup, 18, 52, 48, 78, Map.of("leisure", "garden"));

        Node zb1 = addNode(ds, setup, 14, 0);
        Node zb2 = addNode(ds, setup, 14, 10);
        Node zb3 = addNode(ds, setup, 0, 10);
        Way zeroSetbackBld = addClosedWay(ds, setup, List.of(p0, zb1, zb2, zb3), Map.of("building", "retail"));

        Node treeIn = addNode(ds, setup, 35, 65);
        treeIn.put("natural", "tree");
        Node poiIn = addNode(ds, setup, 25, 30);
        poiIn.put("shop", "convenience");
        Node orphanIn = addNode(ds, setup, 80, 40);

        // 6. Multipolygon podium shop inside parcel (outer + inner courtyard hole)
        Way shopOuter = addRectBuilding(ds, setup, 72, 12, 108, 46, Map.of());
        Way shopInner = addRectBuilding(ds, setup, 82, 20, 98, 36, Map.of());
        Relation shopRel = new Relation();
        shopRel.setMembers(List.of(
                new RelationMember("outer", shopOuter),
                new RelationMember("inner", shopInner)));
        shopRel.setKeys(Map.of("type", "multipolygon", "building", "retail", "height", "8"));
        setup.add(new AddCommand(ds, shopRel));

        // 7. External surviving relation referencing both adjBuilding and interiorBld
        Relation extSiteRel = new Relation();
        extSiteRel.setMembers(List.of(
                new RelationMember("", adjBuilding),
                new RelationMember("", interiorBld)));
        extSiteRel.setKeys(Map.of("type", "site", "name", "示范片区"));
        setup.add(new AddCommand(ds, extSiteRel));

        UndoRedoHandler handler = UndoRedoHandler.getInstance();
        handler.clean();
        handler.add(new SequenceCommand("setup test scene", setup));

        int initialWays = (int) ds.getWays().stream().filter(Way::isUsable).count();
        int initialNodes = (int) ds.getNodes().stream().filter(Node::isUsable).count();
        int initialRels = (int) ds.getRelations().stream().filter(Relation::isUsable).count();

        // Select target parcel P and execute clear
        ds.setSelected(parcel);
        ParcelCleaner.ClearResult res = ParcelCleaner.buildClearCommand(ds);
        if (!res.hasChanges()) {
            throw new AssertionError("Expected interior elements to be detected for clearing");
        }
        handler.add(res.command());

        // Verify interior primitives are deleted
        if (interiorBld.isUsable() || interiorGarden.isUsable() || zeroSetbackBld.isUsable()
                || internalService.isUsable() || shopOuter.isUsable() || shopInner.isUsable() || shopRel.isUsable()) {
            throw new AssertionError("All interior buildings, gardens, driveways, and multipolygon shops must be deleted");
        }
        if (treeIn.isUsable() || poiIn.isUsable() || orphanIn.isUsable() || s1.isUsable() || zb2.isUsable()) {
            throw new AssertionError("All interior trees, POIs, orphan nodes, and unshared way nodes must be deleted");
        }

        // Verify protected primitives & shared boundary/junction nodes remain 100% intact!
        if (!parcel.isUsable() || parcel.getNodesCount() != 5 || !p0.isUsable() || !p1.isUsable() || !p2.isUsable()) {
            throw new AssertionError("Target parcel boundary and its shared corner nodes must remain completely intact");
        }
        if (!adjParcel.isUsable() || !adjBuilding.isUsable() || !adjTree.isUsable()) {
            throw new AssertionError("Adjacent parcel and its buildings/trees must never be touched");
        }
        if (!outerRoad.isUsable() || !rJunction.isUsable() || outerRoad.getNodesCount() != 3) {
            throw new AssertionError("Perimeter municipal road and shared entrance junction node must remain intact");
        }
        if (!extSiteRel.isUsable() || extSiteRel.getMembersCount() != 1 || extSiteRel.getMember(0).getMember() != adjBuilding) {
            throw new AssertionError("Surviving external relation must cleanly detach deleted interior member without breaking");
        }

        // Second call on already-clean parcel must report zero changes
        ParcelCleaner.ClearResult secondPass = ParcelCleaner.buildClearCommand(ds);
        if (secondPass.hasChanges()) {
            throw new AssertionError("Already-cleared parcel must report zero changes on second pass");
        }

        // Single Ctrl+Z Undo must restore every single deleted node, way, multipolygon, and relation membership!
        handler.undo();
        int restoredWays = (int) ds.getWays().stream().filter(Way::isUsable).count();
        int restoredNodes = (int) ds.getNodes().stream().filter(Node::isUsable).count();
        int restoredRels = (int) ds.getRelations().stream().filter(Relation::isUsable).count();

        if (restoredWays != initialWays || restoredNodes != initialNodes || restoredRels != initialRels
                || extSiteRel.getMembersCount() != 2 || !shopRel.isUsable() || !internalService.isUsable()) {
            throw new AssertionError("One Ctrl+Z undo must restore 100% of cleared interior elements");
        }

        handler.clean();
        System.out.println("PASS ParcelCleanerTest: cleared " + res.deletedWays() + " ways, "
                + res.deletedNodes() + " nodes, " + res.deletedRelations()
                + " relations safely; boundary/road shared nodes preserved & 1-step undo verified");
    }

    private static Node addNode(DataSet ds, List<Command> cmds, double xM, double yM) {
        Node n = new Node(atMeters(xM, yM));
        cmds.add(new AddCommand(ds, n));
        return n;
    }

    private static Way addOpenWay(DataSet ds, List<Command> cmds, List<Node> nodes, Map<String, String> tags) {
        Way w = new Way();
        w.setNodes(new ArrayList<>(nodes));
        w.setKeys(tags);
        cmds.add(new AddCommand(ds, w));
        return w;
    }

    private static Way addClosedWay(DataSet ds, List<Command> cmds, List<Node> openNodes, Map<String, String> tags) {
        List<Node> closed = new ArrayList<>(openNodes);
        closed.add(openNodes.get(0));
        Way w = new Way();
        w.setNodes(closed);
        w.setKeys(tags);
        cmds.add(new AddCommand(ds, w));
        return w;
    }

    private static Way addRectBuilding(
            DataSet ds, List<Command> cmds, double x1, double y1, double x2, double y2, Map<String, String> tags) {
        Node n0 = addNode(ds, cmds, x1, y1);
        Node n1 = addNode(ds, cmds, x2, y1);
        Node n2 = addNode(ds, cmds, x2, y2);
        Node n3 = addNode(ds, cmds, x1, y2);
        return addClosedWay(ds, cmds, List.of(n0, n1, n2, n3), tags);
    }
}
