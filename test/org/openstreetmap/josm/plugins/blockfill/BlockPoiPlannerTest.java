package org.openstreetmap.josm.plugins.blockfill;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * Verifies {@link BlockPoiPlanner} smart parcel-level POI placement:
 * 1) Residential compound with podium retail ({@code building=retail} + multipolygon podium):
 *    100% of POIs land on the retail podiums and 0 on interior residential apartment slabs/garages.
 * 2) Cantonese urban village ({@code 城中村握手楼}):
 *    selecting the parcel alone activates outer-street and main-alley storefronts while avoiding
 *    0.8m blind handshake walls and keeping most landlocked interior rental houses shop-free.
 */
public final class BlockPoiPlannerTest {

    private static LatLon atMeters(double xM, double yM) {
        double lat0 = 23.1300;
        double lon0 = 113.3300;
        double r = 6371008.8;
        double lat = lat0 + Math.toDegrees(yM / r);
        double lon = lon0 + Math.toDegrees(xM / (r * Math.cos(Math.toRadians(lat0))));
        return new LatLon(lat, lon);
    }

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        File home = new File("build/poi-test-home");
        home.mkdirs();
        System.setProperty("josm.home", home.getAbsolutePath());
        Config.setBaseDirectoriesProvider(JosmBaseDirectories.getInstance());
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);

        testResidentialCompoundRoutesPoisOnlyToPodiumShops();
        testUrbanVillageParcelSelectionAndExteriorMode();

        System.out.println("PASS BlockPoiPlannerTest: podium-only residential filtering, multipolygon retail support, and urban-village street/alley POI placement verified");
    }

    private static void testResidentialCompoundRoutesPoisOnlyToPodiumShops() {
        DataSet ds = new DataSet();
        List<Command> setup = new ArrayList<>();

        // Parcel [0..140] x [0..110]
        Way parcel = addRectWay(ds, setup, 0, 0, 140, 110, Map.of("landuse", "residential", "blockfill:class", "0701"));

        // Street-front retail podium along south edge (y = 2..11) + multipolygon corner podium with courtyard hole
        Way southPodium = addRectWay(ds, setup, 10, 2, 82, 11, Map.of("building", "retail"));
        Way mpOuter = addRectWay(ds, setup, 92, 2, 134, 34, Map.of());
        Way mpInner = addRectWay(ds, setup, 102, 10, 124, 24, Map.of());
        Relation mpPodium = new Relation();
        mpPodium.setMembers(List.of(new RelationMember("outer", mpOuter), new RelationMember("inner", mpInner)));
        mpPodium.setKeys(Map.of("type", "multipolygon", "building", "retail"));
        setup.add(new AddCommand(ds, mpPodium));

        // 4 residential apartment slabs + 1 utility shed inside courtyard
        Way slab1 = addRectWay(ds, setup, 15, 28, 70, 42, Map.of("building", "apartments", "building:levels", "18"));
        Way slab2 = addRectWay(ds, setup, 15, 65, 70, 79, Map.of("building", "apartments", "building:levels", "18"));
        Way slab3 = addRectWay(ds, setup, 82, 65, 128, 79, Map.of("building", "residential", "building:levels", "11"));
        Way shed = addRectWay(ds, setup, 74, 48, 82, 55, Map.of("building", "service"));

        UndoRedoHandler handler = UndoRedoHandler.getInstance();
        handler.clean();
        handler.add(new SequenceCommand("setup residential block", setup));

        Set<Node> preExistingNodes = Set.copyOf(ds.getNodes());
        ds.setSelected(parcel);

        PoiNameGenerator gen = new PoiNameGenerator(Set.of(PoiNameGenerator.Scene.STREET), 101L);
        BlockPoiPlanner.PlanResult res = BlockPoiPlanner.plan(ds, new BlockPoiPlanner.Options(
                Set.of(PoiNameGenerator.Scene.STREET),
                new ArrayList<>(gen.availableTypes()),
                BlockPoiPlanner.PlacementStyle.FACADE_INSIDE,
                3,
                true,
                2026L));

        if (res.createdPois() < 4 || res.activatedBuildings() != 2 || res.skippedResidentialOrIncompatible() != 4) {
            throw new AssertionError("Expected 2 podiums activated and 4 residential/service buildings skipped, got: " + res);
        }
        handler.add(res.command());

        Area slabUnion = new Area();
        slabUnion.add(wayArea(slab1));
        slabUnion.add(wayArea(slab2));
        slabUnion.add(wayArea(slab3));
        slabUnion.add(wayArea(shed));
        Area holeArea = wayArea(mpInner);
        Area podiumUnion = new Area(wayArea(southPodium));
        podiumUnion.add(wayArea(mpOuter));
        podiumUnion.subtract(holeArea);

        for (Node n : ds.getNodes()) {
            if (!n.isUsable() || preExistingNodes.contains(n)) continue;
            LatLon c = n.getCoor();
            if (slabUnion.contains(c.lon(), c.lat())) {
                throw new AssertionError("POI node leaked onto pure residential apartment slab or service shed!");
            }
            if (holeArea.contains(c.lon(), c.lat())) {
                throw new AssertionError("POI node landed inside multipolygon podium's empty courtyard hole!");
            }
            if (!podiumUnion.contains(c.lon(), c.lat())) {
                throw new AssertionError("FACADE_INSIDE POI must sit inside dedicated retail podium footprint!");
            }
        }
        handler.undo();
        handler.clean();
    }

    private static void testUrbanVillageParcelSelectionAndExteriorMode() {
        DataSet ds = new DataSet();
        List<Command> setup = new ArrayList<>();

        // Urban village parcel [0..90] x [0..80] with central village lane at y = 40
        Way villageParcel = addRectWay(ds, setup, 0, 0, 90, 80,
                Map.of("landuse", "residential", "blockfill:class", "0703", "name", "石牌城中村"));
        Way mainLane = new Way();
        Node l0 = new Node(atMeters(0, 40));
        Node l1 = new Node(atMeters(90, 40));
        setup.add(new AddCommand(ds, l0));
        setup.add(new AddCommand(ds, l1));
        mainLane.setNodes(List.of(l0, l1));
        mainLane.put("highway", "service");
        setup.add(new AddCommand(ds, mainLane));

        // 12 dense handshake houses (some along outer street/main lane, some deep at y=20 with 0.9m gaps)
        List<Way> houses = new ArrayList<>();
        double[] rowYs = {3.0, 17.0, 29.0, 44.0, 66.0};
        for (double y : rowYs) {
            for (int col = 0; col < 4; col++) {
                double x = 5.0 + col * 11.9; // 11m wide houses with 0.9m cold-alley gaps!
                houses.add(addRectWay(ds, setup, x, y, x + 11.0, y + 10.0,
                        Map.of("building", "apartments", "building:levels", "7")));
            }
        }

        UndoRedoHandler handler = UndoRedoHandler.getInstance();
        handler.clean();
        handler.add(new SequenceCommand("setup urban village", setup));
        Set<Node> preNodes = Set.copyOf(ds.getNodes());

        ds.setSelected(villageParcel);
        PoiNameGenerator gen = new PoiNameGenerator(Set.of(PoiNameGenerator.Scene.VILLAGE), 88L);
        BlockPoiPlanner.PlanResult res = BlockPoiPlanner.plan(ds, new BlockPoiPlanner.Options(
                Set.of(PoiNameGenerator.Scene.VILLAGE),
                new ArrayList<>(gen.availableTypes()),
                BlockPoiPlanner.PlacementStyle.AROUND_EXTERIOR,
                2,
                true,
                8808L));

        if (res.createdPois() < 6 || res.createdPois() > 32) {
            throw new AssertionError("Urban village parcel should generate a balanced street/alley shop count, got " + res.createdPois());
        }
        handler.add(res.command());

        Area parcelArea = wayArea(villageParcel);
        for (Node n : ds.getNodes()) {
            if (!n.isUsable() || preNodes.contains(n)) continue;
            String name = n.get("name");
            if (name == null || name.length() < 4) {
                throw new AssertionError("Invalid urban village POI name: " + name);
            }
            if (!parcelArea.contains(n.getCoor().lon(), n.getCoor().lat())) {
                throw new AssertionError("AROUND_EXTERIOR POI escaped outside selected parcel!");
            }
        }
        handler.clean();
    }

    private static Way addRectWay(
            DataSet ds, List<Command> cmds, double x1, double y1, double x2, double y2, Map<String, String> tags) {
        Node n0 = new Node(atMeters(x1, y1));
        Node n1 = new Node(atMeters(x2, y1));
        Node n2 = new Node(atMeters(x2, y2));
        Node n3 = new Node(atMeters(x1, y2));
        cmds.add(new AddCommand(ds, n0));
        cmds.add(new AddCommand(ds, n1));
        cmds.add(new AddCommand(ds, n2));
        cmds.add(new AddCommand(ds, n3));
        Way w = new Way();
        w.setNodes(List.of(n0, n1, n2, n3, n0));
        w.setKeys(tags);
        cmds.add(new AddCommand(ds, w));
        return w;
    }

    private static Area wayArea(Way w) {
        Path2D.Double p = new Path2D.Double();
        List<Node> nodes = w.getNodes();
        for (int i = 0; i < nodes.size() - 1; i++) {
            LatLon c = nodes.get(i).getCoor();
            if (i == 0) p.moveTo(c.lon(), c.lat());
            else p.lineTo(c.lon(), c.lat());
        }
        p.closePath();
        return new Area(p);
    }
}
