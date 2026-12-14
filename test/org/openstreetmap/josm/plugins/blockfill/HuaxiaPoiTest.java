package org.openstreetmap.josm.plugins.blockfill;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.JosmBaseDirectories;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * 华夏连锁品牌与华夏国家公路标签生成与空间落点专项测试。
 */
public final class HuaxiaPoiTest {

    private static final Set<String> VALID_PRIMARY_KEYS = Set.of(
            "shop", "amenity", "tourism", "leisure", "office");

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        File home = new File("build/huaxia-test-home");
        home.mkdirs();
        System.setProperty("josm.home", home.getAbsolutePath());
        Config.setBaseDirectoriesProvider(JosmBaseDirectories.getInstance());
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);

        testAllBrandsHaveStandardOsmTags();
        testBrandSearchAndPlayfulFilter();
        testRoadTagsAndEndpoints();
        testHuaxiaPlacementOnNodesAndBuilding();
        testThreeTierComplexAndOperatorRouting();
        testRegionalFlavorAndNoRealChinaLeaks();
        System.out.println("PASS HuaxiaPoiTest: 3-tier scope routing, 6 Huaxia regional flavors, 4x vocabulary purity, and road tags verified");
    }

    private static void testAllBrandsHaveStandardOsmTags() {
        List<HuaxiaChainPoiGenerator.Brand> all = HuaxiaChainPoiGenerator.getAllBrands();
        assertTrue(all.size() >= 150, "Expected >=150 Huaxia brands, got " + all.size());
        for (HuaxiaChainPoiGenerator.Category cat : HuaxiaChainPoiGenerator.Category.values()) {
            assertTrue(!cat.toString().equals(cat.name()), "Category.toString() must be Chinese displayName: " + cat);
        }
        for (HuaxiaChainPoiGenerator.Brand b : all) {
            Map<String, String> tags = b.makeTags(null);
            assertTrue(tags.containsKey("name"), "Missing name for " + b.name());
            if (b.scope() != HuaxiaChainPoiGenerator.PlacementScope.OPERATOR) {
                assertTrue(tags.containsKey("brand"), "Missing brand for " + b.name());
            }
            assertTrue(!tags.containsKey("brand:wikidata"), "Must not pollute brand:wikidata with Chinese text: " + b.name());
            boolean hasPrimary = tags.keySet().stream().anyMatch(VALID_PRIMARY_KEYS::contains);
            assertTrue(hasPrimary, "Missing primary OSM POI tag (shop/amenity/tourism/leisure/office) for " + b.name());
        }
    }

    private static void testBrandSearchAndPlayfulFilter() {
        List<HuaxiaChainPoiGenerator.Brand> noPlayful = HuaxiaChainPoiGenerator.search(null, "炒饭", false);
        assertTrue(noPlayful.isEmpty(), "Playful brands should be hidden when includePlayful=false");

        List<HuaxiaChainPoiGenerator.Brand> withPlayful = HuaxiaChainPoiGenerator.search(null, "炒饭", true);
        assertTrue(withPlayful.size() >= 4, "Expected playful fried-rice brands when includePlayful=true");
        for (HuaxiaChainPoiGenerator.Brand b : withPlayful) {
            Map<String, String> tags = b.makeTags(null);
            assertTrue("fast_food".equals(tags.get("amenity")), "Playful food brand must have amenity=fast_food");
            assertTrue("huaxianese:pinhaofan".equals(tags.get("cuisine")), "Playful brand must keep cuisine=huaxianese:pinhaofan");
        }

        List<HuaxiaChainPoiGenerator.Brand> coffee = HuaxiaChainPoiGenerator.search(
                HuaxiaChainPoiGenerator.Category.FOOD, "瑞雪", false);
        assertTrue(coffee.size() == 1 && "瑞雪咖啡".equals(coffee.get(0).name()), "Search for 瑞雪 should match 瑞雪咖啡");
    }

    private static void testRoadTagsAndEndpoints() {
        RoadPoiGenerator.Expressway gj0 = RoadPoiGenerator.findByRef("GJ0").orElseThrow();
        Map<String, String> wayTags = gj0.makeWayTags(true, true);
        assertTrue("GJ0".equals(wayTags.get("ref")), "Expected ref=GJ0");
        assertTrue("京央高速".equals(wayTags.get("name")), "Expected name=京央高速");
        assertTrue("motorway".equals(wayTags.get("highway")), "Expected highway=motorway");
        assertTrue(!wayTags.containsKey("route"), "Way tags must not include relation-only route=* key");

        Map<String, String> relTags = gj0.makeRouteRelationTags();
        assertTrue("route".equals(relTags.get("type")), "Relation type=route");
        assertTrue("road".equals(relTags.get("route")), "Relation route=road");
        assertTrue("上京".equals(relTags.get("from")), "Expected from=上京, got " + relTags.get("from"));
        assertTrue("央湖".equals(relTags.get("to")), "Expected to=央湖, got " + relTags.get("to"));

        List<RoadPoiGenerator.Expressway> found = RoadPoiGenerator.search(null, "落虹");
        assertTrue(found.size() == 1 && "G22".equals(found.get(0).ref()), "Search for 落虹 should match G22");
    }

    private static void testHuaxiaPlacementOnNodesAndBuilding() {
        HuaxiaChainPoiGenerator.Brand brand = HuaxiaChainPoiGenerator.search(null, "瑞雪咖啡", false).get(0);

        // 1) Multiple nodes with single brand: all 3 nodes must be tagged (no premature break)
        DataSet dsNodes = new DataSet();
        Node n1 = new Node(new LatLon(25.2700, 110.2900));
        Node n2 = new Node(new LatLon(25.2701, 110.2901));
        Node n3 = new Node(new LatLon(25.2702, 110.2902));
        dsNodes.addPrimitive(n1);
        dsNodes.addPrimitive(n2);
        dsNodes.addPrimitive(n3);
        dsNodes.setSelected(List.of(n1, n2, n3));

        BlockPoiPlanner.PlanResult nodeRes = BlockPoiPlanner.planHuaxiaBrands(
                dsNodes, List.of(brand), BlockPoiPlanner.PlacementStyle.FACADE_INSIDE, 1, 42L);
        nodeRes.command().executeCommand();
        assertTrue(nodeRes.createdPois() == 3, "Expected all 3 nodes tagged, got " + nodeRes.createdPois());
        for (Node n : List.of(n1, n2, n3)) {
            assertTrue("瑞雪咖啡".equals(n.get("name")), "Node missing brand name");
            assertTrue("cafe".equals(n.get("amenity")), "Node missing amenity=cafe");
        }

        // 2) Closed building: POI must be placed cleanly inside/along facade, NOT on firstNode() corner
        DataSet dsBld = new DataSet();
        Node a = new Node(new LatLon(25.27000, 110.29000));
        Node b = new Node(new LatLon(25.27000, 110.29030));
        Node c = new Node(new LatLon(25.27020, 110.29030));
        Node d = new Node(new LatLon(25.27020, 110.29000));
        dsBld.addPrimitive(a);
        dsBld.addPrimitive(b);
        dsBld.addPrimitive(c);
        dsBld.addPrimitive(d);
        Way bld = new Way();
        bld.setNodes(List.of(a, b, c, d, a));
        bld.put("building", "retail");
        dsBld.addPrimitive(bld);
        dsBld.setSelected(bld);

        BlockPoiPlanner.PlanResult bldRes = BlockPoiPlanner.planHuaxiaBrands(
                dsBld, List.of(brand), BlockPoiPlanner.PlacementStyle.FACADE_INSIDE, 2, 42L);
        bldRes.command().executeCommand();
        List<Node> created = dsBld.getNodes().stream()
                .filter(n -> "瑞雪咖啡".equals(n.get("name")))
                .toList();
        assertTrue(created.size() == 2, "Expected 2 POIs inside building, got " + created.size());
        for (Node p : created) {
            assertTrue("cafe".equals(p.get("amenity")), "POI missing amenity=cafe");
            assertTrue(p.getCoor().greatCircleDistance(a.getCoor()) > 0.5,
                    "POI must not sit directly on building firstNode corner!");
        }
    }

    private static void testThreeTierComplexAndOperatorRouting() {
        // 1) COMPLEX: 亿象城 must directly tag selected mall parcel Way instead of scattering interior nodes
        HuaxiaChainPoiGenerator.Brand mall = HuaxiaChainPoiGenerator.search(
                HuaxiaChainPoiGenerator.PlacementScope.COMPLEX, null,
                HuaxiaChainPoiGenerator.HuaxiaRegion.NATIONAL, "亿象城", false).get(0);
        DataSet dsMall = new DataSet();
        Node a = new Node(new LatLon(25.27000, 110.29000));
        Node b = new Node(new LatLon(25.27000, 110.29050));
        Node c = new Node(new LatLon(25.27040, 110.29050));
        Node d = new Node(new LatLon(25.27040, 110.29000));
        dsMall.addPrimitive(a);
        dsMall.addPrimitive(b);
        dsMall.addPrimitive(c);
        dsMall.addPrimitive(d);
        Way parcel = new Way();
        parcel.setNodes(List.of(a, b, c, d, a));
        parcel.put("landuse", "retail");
        dsMall.addPrimitive(parcel);
        dsMall.setSelected(parcel);

        int nodesBefore = dsMall.getNodes().size();
        BlockPoiPlanner.PlanResult mallRes = BlockPoiPlanner.planHuaxiaBrands(
                dsMall, List.of(mall), BlockPoiPlanner.PlacementStyle.FACADE_INSIDE, 1, false, 42L);
        mallRes.command().executeCommand();
        assertTrue("亿象城".equals(parcel.get("name")), "Mall parcel must receive name=亿象城");
        assertTrue("mall".equals(parcel.get("shop")), "Mall parcel must receive shop=mall");
        assertTrue(dsMall.getNodes().size() == nodesBefore, "COMPLEX brand must not scatter extra point nodes");

        // 2) OPERATOR: 上京地铁 writes operator= onto station node without clobbering railway=station or name
        HuaxiaChainPoiGenerator.Brand metro = HuaxiaChainPoiGenerator.search(
                HuaxiaChainPoiGenerator.PlacementScope.OPERATOR, null,
                HuaxiaChainPoiGenerator.HuaxiaRegion.JINGJI_JIANGZHU, "上京地铁", false).get(0);
        DataSet dsStation = new DataSet();
        Node station = new Node(new LatLon(25.27100, 110.29100));
        station.put("railway", "station");
        station.put("name", "上京中心站");
        dsStation.addPrimitive(station);
        dsStation.setSelected(station);

        BlockPoiPlanner.PlanResult opRes = BlockPoiPlanner.planHuaxiaBrands(
                dsStation, List.of(metro), BlockPoiPlanner.PlacementStyle.FACADE_INSIDE, 1, false, 42L);
        opRes.command().executeCommand();
        assertTrue("上京地铁".equals(station.get("operator")), "Station must receive operator=上京地铁");
        assertTrue("station".equals(station.get("railway")), "Operator mode must preserve railway=station");
        assertTrue("上京中心站".equals(station.get("name")), "Operator mode must preserve existing station name");
    }

    private static void testRegionalFlavorAndNoRealChinaLeaks() {
        List<String> forbiddenRealChina = List.of(
                "广味", "粤香", "粤式", "蜀韵", "秦晋", "桂味", "柳香",
                "潮汕", "梅州", "沙县", "津味", "岭南", "湘赣", "川湘", "湛味", "苏绣");
        Set<PoiNameGenerator.Scene> allScenes = Set.of(PoiNameGenerator.Scene.values());

        // Verify high diversity & zero real-China leaks across all 6 Huaxia regions
        for (HuaxiaChainPoiGenerator.HuaxiaRegion region : HuaxiaChainPoiGenerator.HuaxiaRegion.values()) {
            PoiNameGenerator gen = new PoiNameGenerator(allScenes, region, 12345L);
            java.util.Set<String> uniqueNames = new java.util.HashSet<>();
            for (int i = 0; i < 60; i++) {
                Map<String, String> tags = gen.generate("restaurant", 25.0 + i * 0.0007, 110.0 + i * 0.0009);
                String name = tags.get("name");
                assertTrue(name != null && !name.isBlank(), "Generated name must not be blank");
                for (String bad : forbiddenRealChina) {
                    assertTrue(!name.contains(bad), "Leaked real-China term '" + bad + "' in name: " + name);
                }
                uniqueNames.add(name);
            }
            assertTrue(uniqueNames.size() >= 45,
                    "Expected high diversity (>=45/60 unique restaurant names) for " + region + ", got " + uniqueNames.size());
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
