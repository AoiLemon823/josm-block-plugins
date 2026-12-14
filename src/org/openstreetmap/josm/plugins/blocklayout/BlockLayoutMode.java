package org.openstreetmap.josm.plugins.blocklayout;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Graphics2D;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.text.JTextComponent;
import org.openstreetmap.josm.actions.mapmode.MapMode;
import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSelectionListener;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter;
import org.openstreetmap.josm.data.osm.event.SelectionEventManager;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.layer.MapViewPaintable;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Shortcut;

/**
 * JOSM map mode for regulatory housing/shop/industrial/greenery layout and OFMP urban fabric generation.
 */
public final class BlockLayoutMode extends MapMode implements MapViewPaintable {
    private final BlockLayoutPanel panel;
    private final Timer autoPreviewTimer;
    private DataSet data;
    private LocalProjection projection;
    private LayoutGeometry.Result preview;
    private List<LayoutGeometry.Footprint> footprintPreview = List.of();
    private List<LayoutGeometry.ShopPolygon> shopPreview = List.of();
    private List<LayoutGeometry.Road> roadPreview = List.of();
    private List<LayoutGeometry.Footprint> factoryPreview = List.of();
    private List<Integer> factoryPreviewLevels = List.of();
    private List<LayoutGeometry.Point> treePreview = List.of();
    private List<GreeneryGeometry.Ring> greeneryGardenPreview = List.of();
    private GreeneryGeometry.Ring greeneryPoolPreview = null;
    private List<LayoutGeometry.Point> greeneryTreePreview = List.of();
    private List<OfmpBridgeClient.GeneratedBuilding> ofmpPreview = List.of();

    private boolean active;
    private boolean ready;
    private boolean committing;
    private boolean directionPick;
    private Double directionAngle;
    private long previewRevision;
    private SwingWorker<OfmpAsyncResult, Void> ofmpWorker;
    private PreviewKind previewKind = PreviewKind.RECTANGLE;
    private Set<Long> previewParcelIds = Set.of();
    private Map<Long, String> previewGeometry = Map.of();

    private final KeyEventDispatcher keyDispatcher = this::dispatchKey;
    private final DataSetListenerAdapter dataListener;
    private final DataSelectionListener selectionListener;

    private record OfmpAsyncResult(
            OfmpBridgeClient.Result ofmpResult,
            List<String> matchedStyleLabels,
            GreeneryGeometry.Result greeneryResult) {}

    public BlockLayoutMode(BlockLayoutPanel panel) {
        super("建筑排布", null, "在选中闭合地块内预览并生成街区肌理或控规建筑布局",
                Shortcut.registerShortcut("mapmode:blocklayout", "建筑排布", KeyEvent.VK_B, Shortcut.ALT_SHIFT),
                Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        this.panel = panel;
        Double savedAngle = panel.savedDirectionDegrees();
        if (savedAngle != null) directionAngle = Math.toRadians(savedAngle);

        this.autoPreviewTimer = new Timer(150, e -> {
            if (active && !committing && !directionPick && hasCandidateSelection()) {
                startPreview();
            }
        });
        this.autoPreviewTimer.setRepeats(false);

        this.dataListener = new DataSetListenerAdapter(event -> {
            if (active && !committing) {
                clearPreviewState();
                if (panel.autoPreview() && hasCandidateSelection()) {
                    autoPreviewTimer.restart();
                } else {
                    panel.message("地图数据已变化，按空格或点击“刷新预览”更新。");
                }
                repaintMap();
            }
        });

        this.selectionListener = event -> {
            if (!active || committing || directionPick) return;
            clearPreviewState();
            repaintMap();
            if (panel.autoPreview() && hasCandidateSelection()) {
                autoPreviewTimer.restart();
            } else {
                panel.message("请选择一个或多个闭合地块 way（自动预览已就绪）。");
            }
        };

        putValue(SMALL_ICON, BlockLayoutIcons.icon());
        putValue(LARGE_ICON_KEY, BlockLayoutIcons.icon());
    }

    @Override
    public boolean layerIsSupported(Layer layer) {
        return layer instanceof OsmDataLayer;
    }

    @Override
    public void enterMode() {
        super.enterMode();
        active = true;
        ready = false;
        if (MainApplication.getMap() != null) {
            MainApplication.getMap().mapView.addMouseListener(this);
            MainApplication.getMap().mapView.addMouseMotionListener(this);
            MainApplication.getMap().mapView.addTemporaryLayer(this);
        }
        SelectionEventManager.getInstance().addSelectionListener(selectionListener);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyDispatcher);
        panel.unfurlDialog();

        if (panel.autoPreview() && hasCandidateSelection()) {
            autoPreviewTimer.restart();
        } else {
            panel.message("请选择闭合地块（支持多地块混排）；R 键换方案，左键或回车落图。");
        }
    }

    @Override
    public void exitMode() {
        dispose();
        if (MainApplication.getMap() != null) {
            MainApplication.getMap().mapView.removeMouseListener(this);
            MainApplication.getMap().mapView.removeMouseMotionListener(this);
            MainApplication.getMap().mapView.removeTemporaryLayer(this);
        }
        super.exitMode();
    }

    /** Releases listeners without touching MainApplication.getMap(), which may already be null during shutdown. */
    void dispose() {
        active = false;
        autoPreviewTimer.stop();
        previewRevision++;
        if (ofmpWorker != null) {
            ofmpWorker.cancel(true);
            ofmpWorker = null;
        }
        clearPreviewState();
        projection = null;
        if (data != null) {
            data.removeDataSetListener(dataListener);
            data = null;
        }
        try {
            SelectionEventManager.getInstance().removeSelectionListener(selectionListener);
        } catch (RuntimeException ignored) {
        }
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyDispatcher);
    }

    private void clearPreviewState() {
        ready = false;
        preview = null;
        footprintPreview = List.of();
        shopPreview = List.of();
        roadPreview = List.of();
        factoryPreview = List.of();
        factoryPreviewLevels = List.of();
        treePreview = List.of();
        greeneryGardenPreview = List.of();
        greeneryPoolPreview = null;
        greeneryTreePreview = List.of();
        ofmpPreview = List.of();
        previewParcelIds = Set.of();
        previewGeometry = Map.of();
    }

    private boolean hasCandidateSelection() {
        if (MainApplication.getLayerManager() == null) return false;
        DataSet ds = MainApplication.getLayerManager().getEditDataSet();
        if (ds == null) return false;
        if (panel.streetTreeMode() && panel.treeUseSelectedRoad()) {
            return ds.getSelectedWays().stream().anyMatch(w -> w.isUsable() && !w.isClosed() && w.hasKey("highway"));
        }
        return ds.getSelectedWays().stream().anyMatch(w -> w.isUsable() && w.isClosed() && w.getNodesCount() >= 4);
    }

    void requestAutoPreview() {
        if (active && panel.autoPreview() && hasCandidateSelection()) {
            autoPreviewTimer.restart();
        }
    }

    void clearSelectedParcelsInterior() {
        autoPreviewTimer.stop();
        previewRevision++;
        if (ofmpWorker != null) {
            ofmpWorker.cancel(true);
            ofmpWorker = null;
        }
        DataSet targetDs = MainApplication.getLayerManager() != null
                ? MainApplication.getLayerManager().getEditDataSet()
                : data;
        if (targetDs == null) {
            throw new IllegalArgumentException("请先打开一个可编辑的 OSM 数据图层。");
        }
        ParcelCleaner.ClearResult res = ParcelCleaner.buildClearCommand(targetDs);
        clearPreviewState();
        if (!res.hasChanges()) {
            repaintMap();
            panel.message("所选地块内部已是净地，没有可清理的点线。");
            return;
        }
        committing = true;
        try {
            UndoRedoHandler.getInstance().add(res.command());
        } finally {
            committing = false;
        }
        repaintMap();
        panel.message("已清空 " + res.parcelCount() + " 个地块内 "
                + res.deletedWays() + " 条线、" + res.deletedNodes() + " 个点"
                + (res.deletedRelations() > 0 ? "、" + res.deletedRelations() + " 个关系" : "")
                + "（Ctrl+Z 撤销；按空格或 R 重新生成）。");
    }

    void startPreview() {
        if (!active) {
            if (MainApplication.getMap() != null) MainApplication.getMap().selectMapMode(this);
            return;
        }
        autoPreviewTimer.stop();
        previewRevision++;
        if (ofmpWorker != null) {
            ofmpWorker.cancel(true);
            ofmpWorker = null;
        }

        DataSet current = MainApplication.getLayerManager().getEditDataSet();
        if (data != current) {
            if (data != null) data.removeDataSetListener(dataListener);
            data = current;
            if (data != null) data.addDataSetListener(dataListener);
        }
        try {
            if (data == null) throw new IllegalArgumentException("请先打开一个可编辑的 OSM 数据图层。");
            List<Way> selected = new ArrayList<>(data.getSelectedWays());
            if (selected.isEmpty()) throw new IllegalArgumentException("请先在地图上选择至少一个闭合地块 way。");

            if (panel.streetTreeMode() && panel.treeUseSelectedRoad()) {
                LatLon origin = selected.get(0).firstNode().getCoor();
                if (origin == null) throw new IllegalArgumentException("所选道路包含未定位节点。");
                projection = new LocalProjection(origin);
                final LatLon projectionOrigin = origin;
                List<LayoutGeometry.Road> roads = selected.stream()
                        .filter(w -> w.isUsable() && !w.isClosed() && w.hasTag("highway") && !w.hasTag("highway", "service")
                                && w.getNodesCount() >= 2 && nearProjectionOrigin(w, projectionOrigin))
                        .map(w -> {
                            double roadWidth = 4;
                            try {
                                String value = w.get("width");
                                if (value != null) roadWidth = Double.parseDouble(value);
                            } catch (NumberFormatException ignored) {}
                            return new LayoutGeometry.Road(w.getNodes().stream().map(n -> projection.project(n.getCoor())).toList(), roadWidth);
                        }).toList();
                if (roads.isEmpty()) throw new IllegalArgumentException("请选择至少一条非 service 的 highway 道路。");
                StreetTreeGeometry.Settings treeSettings = new StreetTreeGeometry.Settings(panel.treeSpacing(), panel.treeOffset(), panel.treeDoubleSide());
                StreetTreeGeometry.Result result = StreetTreeGeometry.layoutRoadTrees(roads.get(0), treeSettings);
                clearPreviewState();
                treePreview = result.trees();
                previewKind = PreviewKind.STREET_TREES;
                capturePreview(selected);
                ready = true;
                panel.message(result.message() + " 间距" + panel.treeSpacing() + "米，偏移" + panel.treeOffset() + "米。");
                repaintMap();
                return;
            }

            List<Way> parcelWays = new ArrayList<>(), sampleWays = new ArrayList<>();
            List<LayoutGeometry.Parcel> parcels = new ArrayList<>();
            for (Way way : selected) {
                if (!way.isClosed() || way.getNodesCount() < 4) {
                    throw new IllegalArgumentException("选区中包含非闭合或节点不足 4 个的 way。");
                }
                if (panel.useSample() && way.hasKey("building")) sampleWays.add(way);
                else if (!way.hasKey("building") || selected.size() == 1) parcelWays.add(way);
            }
            if (parcelWays.isEmpty()) throw new IllegalArgumentException("请至少选择一个小区/街区地块 way。");
            if (panel.useSample() && sampleWays.size() != 1) {
                throw new IllegalArgumentException("样板模式要求同时选择一个闭合地块和一个带 building=* 的样板建筑。");
            }

            LatLon origin = null;
            double minLat = Double.POSITIVE_INFINITY, maxLat = Double.NEGATIVE_INFINITY;
            double minLon = Double.POSITIVE_INFINITY, maxLon = Double.NEGATIVE_INFINITY;
            for (Way way : parcelWays) {
                for (Node node : way.getNodes()) {
                    LatLon c = node.getCoor();
                    if (c == null) throw new IllegalArgumentException("地块包含未定位节点，无法生成。");
                    if (origin == null) origin = c;
                    minLat = Math.min(minLat, c.lat());
                    maxLat = Math.max(maxLat, c.lat());
                    minLon = Math.min(minLon, c.lon());
                    maxLon = Math.max(maxLon, c.lon());
                }
            }
            // Tight ~150m spatial search envelope around selected parcels (eliminates 28km city-wide scans!)
            LatLonBounds searchBox = new LatLonBounds(minLat - 0.0015, minLon - 0.0018, maxLat + 0.0015, maxLon + 0.0018);

            projection = new LocalProjection(origin);
            for (Way way : parcelWays) parcels.add(parcel(way));

            // ── Mode 0: OFMP 8-Style Urban Fabric Engine (Async SwingWorker) ──
            if (panel.ofmpMode()) {
                startOfmpPreviewAsync(selected, parcelWays, parcels, searchBox, previewRevision);
                return;
            }

            List<LayoutGeometry.Parcel> obstacles = new ArrayList<>();
            for (Way way : data.getWays()) {
                if (!way.isUsable() || !way.isClosed() || !way.hasKey("building") || way.getNodesCount() < 4
                        || sampleWays.contains(way) || parcelWays.contains(way) || !inSearchBox(way, searchBox)) {
                    continue;
                }
                obstacles.add(parcel(way));
            }

            LayoutSettings settings = panel.settings();
            clearPreviewState();

            if (panel.factoryMode()) {
                List<LayoutGeometry.Footprint> existing = existingBuildingFootprints(parcelWays, Set.of(), searchBox);
                double angle = directionAngle == null ? 0 : directionAngle;
                FactoryGeometry.Settings fs = new FactoryGeometry.Settings(
                        panel.factoryMinWidth(), panel.factoryMaxWidth(), panel.factoryMinLength(), panel.factoryMaxLength(),
                        panel.factoryFloorHeight(), panel.factoryMinLevels(), panel.factoryMaxLevels(),
                        panel.factorySetback(), panel.factoryGap(), panel.factoryRowGap(), panel.factorySeed(), 500, panel.factoryGroupSize());
                FactoryGeometry.Result result = FactoryGeometry.layout(parcels, existing, fs, angle);
                factoryPreview = result.buildings();
                factoryPreviewLevels = result.levels();
                if (panel.factoryRoads()) {
                    FactoryRoadGeometry.Result roadResult = FactoryRoadGeometry.layout(
                            parcels, result.buildings(), panel.factoryRoadWidth(), panel.factoryRoadClearance(), angle);
                    roadPreview = roadResult.roads();
                }
                previewKind = PreviewKind.FACTORIES;
                capturePreview(selected);
                ready = true;
                panel.message(result.message() + " · 左键确认 / R 换种子 / Ctrl+Z 撤销。");
            } else if (panel.communityShops()) {
                List<LayoutGeometry.Footprint> existing = existingBuildingFootprints(parcelWays, Set.of(), searchBox);
                List<LayoutGeometry.Road> roads = nearbyServiceRoads(searchBox);
                List<LayoutGeometry.Road> pureServiceAlleys = data.getWays().stream()
                        .filter(w -> w.isUsable() && !w.isClosed() && w.getNodesCount() >= 2 && inSearchBox(w, searchBox)
                                && (w.hasTag("highway", "service") || w.hasTag("highway", "living_street")))
                        .map(w -> new LayoutGeometry.Road(
                                w.getNodes().stream().filter(n -> n.getCoor() != null).map(n -> projection.project(n.getCoor())).toList(),
                                estimateRoadWidth(w)))
                        .filter(r -> r.centerline().size() >= 2)
                        .toList();
                PodiumShopGeometry.Settings ps = new PodiumShopGeometry.Settings(
                        panel.shopStyleMode(),
                        panel.shopSetback(),
                        panel.shopDepth(),
                        panel.shopHeight(),
                        panel.shopCornerSetback(),
                        panel.shopRoadClearance(),
                        panel.shopMinLength(),
                        panel.shopSkipServiceEdges());
                PodiumShopGeometry.Result result = PodiumShopGeometry.layout(parcels, existing, roads, pureServiceAlleys, ps);
                shopPreview = result.shops().stream()
                        .map(fp -> new LayoutGeometry.ShopPolygon(fp.ring(), List.of()))
                        .toList();
                previewKind = PreviewKind.SHOPS;
                capturePreview(selected);
                ready = !shopPreview.isEmpty();
                panel.message(result.message());
            } else if (panel.useSample()) {
                Way sample = sampleWays.get(0);
                LayoutGeometry.Footprint footprint = new LayoutGeometry.Footprint(projectRing(sample));
                List<LayoutGeometry.Footprint> existing = existingBuildingFootprints(parcelWays, Set.copyOf(sampleWays), searchBox);
                LayoutGeometry.FootprintResult result = LayoutGeometry.layoutFootprints(
                        parcels, existing, footprint, settings.sideClearance(), settings.geometry());
                footprintPreview = result.buildings();
                previewKind = PreviewKind.SAMPLE;
                capturePreview(selected);
                ready = true;
                panel.message(String.format(Locale.ROOT, "样板预览 %d 栋（排距 %.1fm）· 左键确认。",
                        footprintPreview.size(), result.effectiveRowSpacing()));
            } else if (panel.streetTreeMode()) {
                List<LayoutGeometry.Road> roads = nearbyServiceRoads(searchBox);
                StreetTreeGeometry.Settings treeSettings = new StreetTreeGeometry.Settings(
                        panel.treeSpacing(), panel.treeOffset(), panel.treeDoubleSide());
                StreetTreeGeometry.Result result = StreetTreeGeometry.layoutServiceRoadTrees(parcels, roads, treeSettings);
                treePreview = result.trees();
                previewKind = PreviewKind.STREET_TREES;
                capturePreview(selected);
                ready = true;
                panel.message(result.message() + " · 左键确认生成。");
            } else if (panel.greeneryMode()) {
                List<LayoutGeometry.Footprint> existingFp = new ArrayList<>(
                        existingBuildingFootprints(parcelWays, Set.of(), searchBox));
                existingFp.addAll(existingGreenAndWaterFootprints(parcelWays, parcels, searchBox));
                List<LayoutGeometry.Road> greenRoads = collectRoadsForGreenery(
                        parcels, searchBox, panel.greenAvoidService(), panel.greenAvoidOuterRoads());
                GreeneryGeometry.Settings gs = new GreeneryGeometry.Settings(
                        panel.greenTrees(), panel.greenTreeSpacing(), panel.greenTreePattern(),
                        panel.greenGardens(), panel.greenMinPatchArea(), panel.greenPalette(),
                        panel.greenPool(), panel.greenPoolRadius(), panel.greenBuildingClearance(), panel.greenRoadClearance(),
                        panel.greenPerimeterSetback(), panel.greenSeed());
                GreeneryGeometry.Result gr = GreeneryGeometry.layout(parcels, existingFp, greenRoads, gs);
                greeneryTreePreview = gr.trees();
                greeneryGardenPreview = gr.gardenRings();
                greeneryPoolPreview = gr.poolRing();
                previewKind = PreviewKind.GREENERY;
                capturePreview(selected);
                ready = !greeneryTreePreview.isEmpty() || !greeneryGardenPreview.isEmpty() || greeneryPoolPreview != null;
                panel.message(gr.message() + (ready ? " · 左键确认 / R 换种子。" : ""));
            } else if (directionAngle != null) {
                LayoutGeometry.FootprintResult result = LayoutGeometry.layoutOriented(parcels, obstacles, settings.geometry(), directionAngle);
                footprintPreview = result.buildings();
                previewKind = PreviewKind.ORIENTED;
                capturePreview(selected);
                ready = true;
                panel.message("定向住宅预览 " + footprintPreview.size() + " 栋 · 左键确认生成。");
            } else {
                preview = LayoutGeometry.layout(parcels, obstacles, settings.geometry());
                previewKind = PreviewKind.RECTANGLE;
                capturePreview(selected);
                ready = true;
                panel.message(String.format(Locale.ROOT, "控规住宅预览 %d 栋（有效排距 %.1fm）· 左键确认。",
                        preview.buildings().size(), preview.effectiveRowSpacing()));
            }
            repaintMap();
        } catch (RuntimeException ex) {
            clearPreviewState();
            projection = null;
            panel.message(ex.getMessage());
            repaintMap();
        }
    }

    private record LatLonBounds(double minLat, double minLon, double maxLat, double maxLon) {}

    private void startOfmpPreviewAsync(
            List<Way> selected,
            List<Way> parcelWays,
            List<LayoutGeometry.Parcel> parcels,
            LatLonBounds searchBox,
            long token) {

        List<LayoutGeometry.Footprint> existingBuildings = existingBuildingFootprints(parcelWays, Set.of(), searchBox);
        boolean withGreenery = panel.ofmpWithGreenery();
        List<LayoutGeometry.Footprint> existingGreenWater = withGreenery
                ? existingGreenAndWaterFootprints(parcelWays, parcels, searchBox)
                : List.of();
        List<LayoutGeometry.Road> interiorRoadsForGreen = collectRoadsForGreenery(
                parcels, searchBox, panel.greenAvoidService(), panel.greenAvoidOuterRoads());
        List<Way> candidateRoadWays = data.getWays().stream()
                .filter(w -> w.isUsable() && w.hasKey("highway") && !w.isClosed() && w.getNodesCount() >= 2
                        && inSearchBox(w, searchBox))
                .toList();

        OfmpStyleMatcher.Style preferredStyle = panel.ofmpStyle();
        boolean autoMatch = panel.ofmpAutoMatch();
        boolean allowSplit = panel.ofmpAllowSplit();
        double setback = panel.ofmpSetback();
        double roadClearance = panel.ofmpRoadClearance();
        String heightMode = panel.ofmpHeightMode();
        int minLevels = panel.ofmpMinLevels();
        int maxLevels = panel.ofmpMaxLevels();
        double floorHeightM = panel.ofmpFloorHeight();
        double handshakeExpand = panel.ofmpHandshakeExpand();
        long seed = panel.ofmpSeed();
        String tagOverride = panel.ofmpBuildingTagOverride();

        // Companion courtyard greenery uses compact courtyard-friendly clearances so dense OFMP blocks
        // (e.g. China / Japan / mixed-residential courtyards) reliably receive trees and pocket lawns.
        GreeneryGeometry.Settings greenSettings = new GreeneryGeometry.Settings(
                panel.greenTrees(),
                panel.greenTreeSpacing(),
                panel.greenTreePattern(),
                panel.greenGardens(),
                Math.max(12.0, Math.min(panel.greenMinPatchArea(), 25.0)),
                panel.greenPalette(),
                panel.greenPool(),
                panel.greenPoolRadius(),
                Math.min(panel.greenBuildingClearance(), 1.8),
                Math.min(panel.greenRoadClearance(), 1.5),
                Math.min(panel.greenPerimeterSetback(), 2.5),
                seed);

        List<OfmpBridgeClient.ParcelInput> parcelInputs = new ArrayList<>();
        Set<String> matchedLabels = new LinkedHashSet<>();

        for (int i = 0; i < parcelWays.size(); i++) {
            Way way = parcelWays.get(i);
            List<LayoutGeometry.Point> ring = parcels.get(i).ring();
            OfmpStyleMatcher.Style matched = OfmpStyleMatcher.resolve(way.getKeys(), preferredStyle, autoMatch);
            matchedLabels.add(matched.label());

            Area parcelArea = toArea(ring);
            List<OfmpBridgeClient.RoadConstraint> interiorRoads = extractInteriorRoads(ring, parcelArea, candidateRoadWays);
            List<List<LayoutGeometry.Point>> nearbyExisting = existingBuildings.stream()
                    .map(LayoutGeometry.Footprint::ring)
                    .filter(bRing -> intersectsArea(parcelArea, bRing))
                    .toList();

            parcelInputs.add(new OfmpBridgeClient.ParcelInput(
                    matched.id(),
                    ring,
                    interiorRoads,
                    nearbyExisting));
        }

        OfmpBridgeClient.Request request = new OfmpBridgeClient.Request(
                preferredStyle.id(),
                seed,
                setback,
                roadClearance,
                allowSplit,
                tagOverride,
                heightMode,
                minLevels,
                maxLevels,
                floorHeightM,
                handshakeExpand,
                parcelInputs);

        DataSet snapshotDs = data;
        List<Way> selectedSnapshot = List.copyOf(selected);
        panel.message("正在计算街区建筑肌理（" + String.join(" / ", matchedLabels) + "）…");

        ofmpWorker = new SwingWorker<>() {
            @Override
            protected OfmpAsyncResult doInBackground() {
                OfmpBridgeClient.Result res = OfmpBridgeClient.getInstance().generate(request);
                GreeneryGeometry.Result greenRes = null;
                if (withGreenery && !res.buildings().isEmpty()) {
                    List<LayoutGeometry.Footprint> combinedObstacles = new ArrayList<>(existingBuildings);
                    combinedObstacles.addAll(existingGreenWater);
                    for (OfmpBridgeClient.GeneratedBuilding gb : res.buildings()) {
                        combinedObstacles.add(new LayoutGeometry.Footprint(gb.ring()));
                    }
                    greenRes = GreeneryGeometry.layout(parcels, combinedObstacles, interiorRoadsForGreen, greenSettings);
                }
                return new OfmpAsyncResult(res, List.copyOf(matchedLabels), greenRes);
            }

            @Override
            protected void done() {
                if (!active || token != previewRevision || isCancelled() || snapshotDs != data) return;
                ofmpWorker = null;
                try {
                    OfmpAsyncResult out = get();
                    clearPreviewState();
                    ofmpPreview = out.ofmpResult().buildings();
                    if (out.greeneryResult() != null) {
                        greeneryTreePreview = out.greeneryResult().trees();
                        greeneryGardenPreview = out.greeneryResult().gardenRings();
                        greeneryPoolPreview = out.greeneryResult().poolRing();
                    }
                    previewKind = PreviewKind.OFMP_FABRIC;
                    capturePreview(selectedSnapshot);
                    ready = !ofmpPreview.isEmpty();

                    if (ofmpPreview.isEmpty()) {
                        panel.message("所选地块过小或形态受限，未生成建筑（可尝试调小退界或按 R 换方案）。");
                    } else {
                        String greenInfo = "";
                        if (out.greeneryResult() != null) {
                            int tCnt = greeneryTreePreview.size();
                            int gCnt = greeneryGardenPreview.size() + (greeneryPoolPreview != null ? 1 : 0);
                            if (tCnt + gCnt > 0) {
                                greenInfo = " + 乔木 " + tCnt + " 棵" + (gCnt > 0 ? "/绿地 " + gCnt + " 块" : "");
                            } else {
                                greenInfo = "（高密街区无富余院落空隙）";
                            }
                        }
                        int minLv = Integer.MAX_VALUE;
                        int maxLv = Integer.MIN_VALUE;
                        for (OfmpBridgeClient.GeneratedBuilding gb : ofmpPreview) {
                            String lvStr = gb.tags().get("building:levels");
                            if (lvStr != null) {
                                try {
                                    int lv = Integer.parseInt(lvStr.trim());
                                    minLv = Math.min(minLv, lv);
                                    maxLv = Math.max(maxLv, lv);
                                } catch (NumberFormatException ignored) {}
                            }
                        }
                        String levelSummary = minLv <= maxLv
                                ? " · " + (minLv == maxLv ? (minLv + "层") : (minLv + "–" + maxLv + "层"))
                                : "";
                        panel.message("肌理预览 " + ofmpPreview.size() + " 栋（"
                                + String.join(" + ", out.matchedStyleLabels()) + levelSummary + "）"
                                + greenInfo + " · 左键确认 / R 换一批");
                    }
                    repaintMap();
                } catch (Exception ex) {
                    clearPreviewState();
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    panel.message("肌理生成提示：" + cause.getMessage());
                    repaintMap();
                }
            }
        };
        ofmpWorker.execute();
    }

    private List<OfmpBridgeClient.RoadConstraint> extractInteriorRoads(
            List<LayoutGeometry.Point> parcelRing,
            Area parcelArea,
            List<Way> candidateWays) {
        List<OfmpBridgeClient.RoadConstraint> out = new ArrayList<>();
        for (Way w : candidateWays) {
            List<LayoutGeometry.Point> pts = w.getNodes().stream()
                    .filter(n -> n.getCoor() != null)
                    .map(n -> projection.project(n.getCoor()))
                    .toList();
            if (pts.size() < 2) continue;

            boolean hasStrictInteriorPoint = false;
            for (LayoutGeometry.Point pt : pts) {
                if (parcelArea.contains(pt.x(), pt.y()) && distanceToRingBoundary(pt, parcelRing) > 2.5) {
                    hasStrictInteriorPoint = true;
                    break;
                }
            }
            if (!hasStrictInteriorPoint) {
                for (int i = 1; i < pts.size(); i++) {
                    double mx = (pts.get(i - 1).x() + pts.get(i).x()) * 0.5;
                    double my = (pts.get(i - 1).y() + pts.get(i).y()) * 0.5;
                    LayoutGeometry.Point mid = new LayoutGeometry.Point(mx, my);
                    if (parcelArea.contains(mx, my) && distanceToRingBoundary(mid, parcelRing) > 2.5) {
                        hasStrictInteriorPoint = true;
                        break;
                    }
                }
            }
            if (!hasStrictInteriorPoint) continue;

            double widthM = 4.5;
            try {
                String wTag = w.get("width");
                if (wTag != null) widthM = Double.parseDouble(wTag);
            } catch (NumberFormatException ignored) {}

            Node first = w.firstNode(), last = w.lastNode();
            boolean deadEnd = isDeadEndInside(first, parcelArea) || isDeadEndInside(last, parcelArea);
            out.add(new OfmpBridgeClient.RoadConstraint(pts, widthM, deadEnd));
        }
        return out;
    }

    private boolean isDeadEndInside(Node node, Area parcelArea) {
        if (node == null || node.getCoor() == null) return false;
        LayoutGeometry.Point pt = projection.project(node.getCoor());
        if (!parcelArea.contains(pt.x(), pt.y())) return false;
        long highwayRefs = node.getReferrers().stream()
                .filter(r -> r instanceof Way rw && rw.isUsable() && rw.hasKey("highway"))
                .count();
        return highwayRefs <= 1;
    }

    private static double distanceToRingBoundary(LayoutGeometry.Point pt, List<LayoutGeometry.Point> ring) {
        double minSq = Double.POSITIVE_INFINITY;
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            LayoutGeometry.Point a = ring.get(i), b = ring.get((i + 1) % n);
            double dx = b.x() - a.x(), dy = b.y() - a.y();
            double lenSq = dx * dx + dy * dy;
            double t = lenSq < 1e-12 ? 0.0 : Math.max(0.0, Math.min(1.0, ((pt.x() - a.x()) * dx + (pt.y() - a.y()) * dy) / lenSq));
            double ex = a.x() + t * dx - pt.x(), ey = a.y() + t * dy - pt.y();
            minSq = Math.min(minSq, ex * ex + ey * ey);
        }
        return Math.sqrt(minSq);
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

    private static boolean intersectsArea(Area parcelArea, List<LayoutGeometry.Point> ring) {
        if (ring.size() < 3) return false;
        Area other = toArea(ring);
        other.intersect(parcelArea);
        return !other.isEmpty();
    }

    private List<LayoutGeometry.Footprint> existingBuildingFootprints(
            List<Way> parcelWays, Set<Way> excluded, LatLonBounds box) {
        List<LayoutGeometry.Footprint> result = new ArrayList<>();
        Set<Way> seen = new LinkedHashSet<>();

        for (Way w : data.getWays()) {
            if (!w.isUsable() || !w.isClosed() || w.getNodesCount() < 4) continue;
            if (!(w.hasKey("building") || w.hasKey("building:part"))) continue;
            if (parcelWays.contains(w) || excluded.contains(w) || !inSearchBox(w, box)) continue;
            seen.add(w);
            result.add(new LayoutGeometry.Footprint(projectRing(w)));
        }

        // Also include multipolygon building relations (e.g. podium retail or courtyard buildings)
        for (Relation rel : data.getRelations()) {
            if (!rel.isUsable() || !(rel.hasKey("building") || rel.hasKey("building:part"))) continue;
            for (RelationMember m : rel.getMembers()) {
                if (!m.isWay()) continue;
                String role = m.getRole();
                if (!role.isEmpty() && !"outer".equals(role)) continue;
                Way w = m.getWay();
                if (!w.isUsable() || !w.isClosed() || w.getNodesCount() < 4) continue;
                if (seen.contains(w) || parcelWays.contains(w) || excluded.contains(w) || !inSearchBox(w, box)) continue;
                seen.add(w);
                result.add(new LayoutGeometry.Footprint(projectRing(w)));
            }
        }
        return result;
    }

    private static final Set<String> GREEN_WATER_NATURAL = Set.of(
            "water", "wetland", "wood", "grassland", "scrub", "heath", "sand", "beach");
    private static final Set<String> GREEN_WATER_LEISURE = Set.of(
            "garden", "park", "playground", "pitch", "swimming_pool", "nature_reserve");
    private static final Set<String> GREEN_WATER_LANDUSE = Set.of(
            "grass", "meadow", "forest", "flowerbed", "village_green", "orchard", "basin", "reservoir");

    private static boolean isGreenOrWaterArea(OsmPrimitive p) {
        if (p == null) return false;
        if (p.hasKey("building") || p.hasKey("building:part")) return false;
        if (p.hasKey("water")) return true;
        String nat = p.get("natural");
        if (nat != null && GREEN_WATER_NATURAL.contains(nat.trim().toLowerCase(Locale.ROOT))) return true;
        String ww = p.get("waterway");
        if (ww != null && Set.of("riverbank", "dock", "boatyard").contains(ww.trim().toLowerCase(Locale.ROOT))) return true;
        String lei = p.get("leisure");
        if (lei != null && GREEN_WATER_LEISURE.contains(lei.trim().toLowerCase(Locale.ROOT))) return true;
        String lu = p.get("landuse");
        if (lu != null && GREEN_WATER_LANDUSE.contains(lu.trim().toLowerCase(Locale.ROOT))) return true;
        return false;
    }

    /**
     * Collects existing interior water/greenery polygons as soft obstacles for greenery generation,
     * so newly generated lawns and trees cleanly carve around existing ponds, streams, and gardens
     * without throwing errors or planting trees inside water.
     * Enclosing super-areas (e.g. a lake surrounding an island parcel) are skipped.
     */
    private static double ringAreaM2(List<LayoutGeometry.Point> ring) {
        if (ring == null || ring.size() < 3) return 0.0;
        double sum = 0.0;
        for (int i = 0; i < ring.size(); i++) {
            LayoutGeometry.Point a = ring.get(i);
            LayoutGeometry.Point b = ring.get((i + 1) % ring.size());
            sum += a.x() * b.y() - b.x() * a.y();
        }
        return Math.abs(sum) * 0.5;
    }

    private List<LayoutGeometry.Footprint> existingGreenAndWaterFootprints(
            List<Way> parcelWays, List<LayoutGeometry.Parcel> parcels, LatLonBounds box) {
        List<LayoutGeometry.Footprint> result = new ArrayList<>();
        if (parcels.isEmpty()) return result;

        List<Area> parcelAreas = parcels.stream().map(p -> toArea(p.ring())).toList();
        double maxParcelAreaM2 = parcels.stream()
                .mapToDouble(p -> ringAreaM2(p.ring()))
                .max().orElse(0.0);
        Set<Way> seen = new LinkedHashSet<>();

        for (Way w : data.getWays()) {
            if (!w.isUsable() || !w.isClosed() || w.getNodesCount() < 4) continue;
            if (parcelWays.contains(w) || !inSearchBox(w, box) || !isGreenOrWaterArea(w)) continue;
            List<LayoutGeometry.Point> ring = projectRing(w);
            if (ring.size() < 3) continue;
            double areaM2 = ringAreaM2(ring);
            // Skip enclosing super-polygons (e.g. an outer park/lake containing the selected parcel)
            if (areaM2 > maxParcelAreaM2 * 0.92) continue;
            if (parcelAreas.stream().anyMatch(pa -> intersectsArea(pa, ring))) {
                seen.add(w);
                result.add(new LayoutGeometry.Footprint(ring));
            }
        }

        for (Relation rel : data.getRelations()) {
            if (!rel.isUsable() || !rel.isMultipolygon() || !isGreenOrWaterArea(rel)) continue;
            for (RelationMember m : rel.getMembers()) {
                if (!m.isWay()) continue;
                String role = m.getRole();
                if (!role.isEmpty() && !"outer".equals(role)) continue;
                Way w = m.getWay();
                if (!w.isUsable() || !w.isClosed() || w.getNodesCount() < 4) continue;
                if (seen.contains(w) || parcelWays.contains(w) || !inSearchBox(w, box)) continue;
                List<LayoutGeometry.Point> ring = projectRing(w);
                if (ring.size() < 3) continue;
                double areaM2 = ringAreaM2(ring);
                if (areaM2 > maxParcelAreaM2 * 0.92) continue;
                if (parcelAreas.stream().anyMatch(pa -> intersectsArea(pa, ring))) {
                    seen.add(w);
                    result.add(new LayoutGeometry.Footprint(ring));
                }
            }
        }
        return result;
    }

    private List<LayoutGeometry.Road> nearbyServiceRoads(LatLonBounds box) {
        return data.getWays().stream()
                .filter(w -> w.isUsable() && w.hasKey("highway") && !w.isClosed() && w.getNodesCount() >= 2
                        && inSearchBox(w, box)
                        && (w.hasTag("highway", "service")
                                || w.hasTag("highway", "residential")
                                || w.hasTag("highway", "living_street")
                                || w.hasTag("highway", "pedestrian")))
                .map(w -> new LayoutGeometry.Road(
                        w.getNodes().stream().filter(n -> n.getCoor() != null).map(n -> projection.project(n.getCoor())).toList(),
                        estimateRoadWidth(w)))
                .filter(r -> r.centerline().size() >= 2)
                .toList();
    }

    private static final Set<String> MINOR_SERVICE_ROADS = Set.of(
            "service", "living_street", "footway", "path", "pedestrian", "cycleway", "steps", "track");

    /**
     * Collects road obstacles for greenery according to user preferences:
     * {@code avoidService} controls internal &amp; edge service/walkway ways;
     * {@code avoidOuter} controls external municipal perimeter streets.
     */
    private List<LayoutGeometry.Road> collectRoadsForGreenery(
            List<LayoutGeometry.Parcel> parcels,
            LatLonBounds box,
            boolean avoidService,
            boolean avoidOuter) {
        List<Area> parcelAreas = parcels.stream().map(p -> toArea(p.ring())).toList();
        List<LayoutGeometry.Road> out = new ArrayList<>();
        for (Way w : data.getWays()) {
            if (!w.isUsable() || !w.hasKey("highway") || w.isClosed() || w.getNodesCount() < 2 || !inSearchBox(w, box)) {
                continue;
            }
            String hw = w.get("highway");
            boolean isServiceLike = hw != null && MINOR_SERVICE_ROADS.contains(hw);
            if (isServiceLike && !avoidService) continue;

            List<LayoutGeometry.Point> pts = w.getNodes().stream()
                    .filter(n -> n.getCoor() != null)
                    .map(n -> projection.project(n.getCoor()))
                    .toList();
            if (pts.size() < 2) continue;

            boolean entersInterior = false;
            boolean nearBoundary = false;
            for (int pIdx = 0; pIdx < parcels.size() && !entersInterior; pIdx++) {
                Area area = parcelAreas.get(pIdx);
                List<LayoutGeometry.Point> ring = parcels.get(pIdx).ring();
                for (LayoutGeometry.Point pt : pts) {
                    double dBound = distanceToRingBoundary(pt, ring);
                    if (dBound <= 12.0) nearBoundary = true;
                    if (area.contains(pt.x(), pt.y()) && dBound > 1.5) {
                        entersInterior = true;
                        break;
                    }
                }
                for (int i = 1; i < pts.size() && !entersInterior; i++) {
                    LayoutGeometry.Point a = pts.get(i - 1), b = pts.get(i);
                    for (double frac : new double[]{0.2, 0.4, 0.6, 0.8}) {
                        double sx = a.x() + (b.x() - a.x()) * frac;
                        double sy = a.y() + (b.y() - a.y()) * frac;
                        LayoutGeometry.Point sp = new LayoutGeometry.Point(sx, sy);
                        double dBound = distanceToRingBoundary(sp, ring);
                        if (dBound <= 12.0) nearBoundary = true;
                        if (area.contains(sx, sy) && dBound > 1.5) {
                            entersInterior = true;
                            break;
                        }
                    }
                }
            }

            if (isServiceLike) {
                if (entersInterior || nearBoundary) {
                    out.add(new LayoutGeometry.Road(pts, estimateRoadWidth(w)));
                }
            } else {
                // Municipal collector/arterial road
                if (entersInterior) {
                    out.add(new LayoutGeometry.Road(pts, estimateRoadWidth(w)));
                } else if (avoidOuter && nearBoundary) {
                    // Cap outer road width so wide boulevards outside the red-line add a gentle edge buffer without eating the block
                    out.add(new LayoutGeometry.Road(pts, Math.min(estimateRoadWidth(w), 8.0)));
                }
            }
        }
        return out;
    }

    private static double estimateRoadWidth(Way w) {
        try {
            String v = w.get("width");
            if (v != null) return Math.max(1.5, Double.parseDouble(v));
        } catch (NumberFormatException ignored) {}
        String hw = w.get("highway");
        if (hw == null) return 4.5;
        return switch (hw) {
            case "footway", "path", "steps", "cycleway" -> 2.4;
            case "pedestrian", "living_street", "service" -> 4.5;
            case "residential", "unclassified" -> 6.0;
            case "tertiary", "tertiary_link" -> 8.0;
            default -> 10.0;
        };
    }

    private static boolean inSearchBox(Way way, LatLonBounds box) {
        for (Node node : way.getNodes()) {
            LatLon ll = node.getCoor();
            if (ll != null
                    && ll.lat() >= box.minLat() && ll.lat() <= box.maxLat()
                    && ll.lon() >= box.minLon() && ll.lon() <= box.maxLon()) {
                return true;
            }
        }
        return false;
    }

    private boolean nearProjectionOrigin(Way way, LatLon origin) {
        for (Node node : way.getNodes()) {
            LatLon ll = node.getCoor();
            if (ll != null && Math.abs(ll.lat() - origin.lat()) <= 0.25 && Math.abs(ll.lon() - origin.lon()) <= 0.25) {
                return true;
            }
        }
        return false;
    }

    /** Projects a way's nodes into a local-metre ring, dropping the duplicate node JOSM uses to mark closure. */
    private List<LayoutGeometry.Point> projectRing(Way way) {
        List<LayoutGeometry.Point> ring = new ArrayList<>();
        for (Node node : way.getNodes()) ring.add(projection.project(node.getCoor()));
        stripClosingDuplicate(ring);
        return ring;
    }

    private static void stripClosingDuplicate(List<LayoutGeometry.Point> ring) {
        if (ring.size() > 1) {
            LayoutGeometry.Point first = ring.get(0), last = ring.get(ring.size() - 1);
            if (Math.abs(first.x() - last.x()) <= 1e-9 && Math.abs(first.y() - last.y()) <= 1e-9) {
                ring.remove(ring.size() - 1);
            }
        }
    }

    private LayoutGeometry.Parcel parcel(Way way) {
        List<LayoutGeometry.Point> ring = new ArrayList<>();
        for (Node node : way.getNodes()) {
            LayoutGeometry.Point p = projection.project(node.getCoor());
            if (Math.abs(p.x()) > 100000 || Math.abs(p.y()) > 100000) {
                throw new IllegalArgumentException("所选地块距离过远或跨度超过100公里；请分批选择邻近地块。");
            }
            ring.add(p);
        }
        stripClosingDuplicate(ring);
        return new LayoutGeometry.Parcel(ring);
    }

    @Override
    public void mouseMoved(MouseEvent e) {
        if (active && ready && preview != null) {
            panel.message(String.format(Locale.ROOT, "控规住宅预览 %d 栋 · 左键确认生成，Ctrl+Z 撤销，Esc 退出。", preview.buildings().size()));
        }
    }

    @Override public void mouseDragged(MouseEvent e) {}
    @Override public void mouseExited(MouseEvent e) {}

    @Override
    public void mousePressed(MouseEvent e) {
        if (e.getButton() != MouseEvent.BUTTON1 || e.isControlDown() || e.isAltDown() || e.isShiftDown()) return;
        if (directionPick) {
            pickDirection(e);
            return;
        }
        if (!ready) return;
        commitCurrentPreview();
    }

    void commitCurrentPreview() {
        if (!ready) {
            panel.message("当前暂无可提交的预览，请先选择闭合地块并预览。");
            return;
        }
        if ((preview == null || preview.buildings().isEmpty())
                && ofmpPreview.isEmpty()
                && footprintPreview.isEmpty()
                && factoryPreview.isEmpty()
                && shopPreview.isEmpty()
                && roadPreview.isEmpty()
                && treePreview.isEmpty()
                && greeneryTreePreview.isEmpty()
                && greeneryGardenPreview.isEmpty()
                && greeneryPoolPreview == null) {
            panel.message("当前预览为空，请调整退界或按 R 换一版方案。");
            return;
        }
        createBuildings();
    }

    void beginDirectionPick() {
        if (!active) {
            if (MainApplication.getMap() != null) MainApplication.getMap().selectMapMode(this);
        }
        DataSet current = MainApplication.getLayerManager().getEditDataSet();
        if (data != current) {
            if (data != null) data.removeDataSetListener(dataListener);
            data = current;
            if (data != null) data.addDataSetListener(dataListener);
        }
        directionPick = true;
        clearPreviewState();
        panel.message("请点击所选地块的一条边，住宅/厂房排列方向将与该边平行。");
        repaintMap();
    }

    void resetDirection() {
        directionPick = false;
        directionAngle = null;
        panel.clearDirection();
        settingsChanged();
    }

    private void pickDirection(MouseEvent event) {
        List<Way> parcels = data == null ? List.of()
                : data.getSelectedWays().stream().filter(w -> w.isClosed() && (!panel.useSample() || !w.hasKey("building"))).toList();
        if (parcels.isEmpty()) {
            panel.message("请先选中闭合地块，再拾取其边方向。");
            return;
        }
        if (projection == null) {
            LatLon origin = parcels.get(0).firstNode().getCoor();
            projection = new LocalProjection(origin);
        }
        LatLon cursor = MainApplication.getMap().mapView.getLatLon(event.getX(), event.getY());
        LayoutGeometry.Point p = projection.project(cursor);
        double best = Double.POSITIVE_INFINITY, angle = 0;
        for (Way way : parcels) {
            List<Node> ns = way.getNodes();
            for (int i = 1; i < ns.size(); i++) {
                LayoutGeometry.Point a = projection.project(ns.get(i - 1).getCoor()), b = projection.project(ns.get(i).getCoor());
                double dx = b.x() - a.x(), dy = b.y() - a.y(), lengthSquared = dx * dx + dy * dy;
                if (lengthSquared < 1e-12) continue;
                double t = Math.max(0, Math.min(1, ((p.x() - a.x()) * dx + (p.y() - a.y()) * dy) / lengthSquared));
                double ex = a.x() + t * dx - p.x(), ey = a.y() + t * dy - p.y(), d = ex * ex + ey * ey;
                if (d < best) {
                    best = d;
                    angle = Math.atan2(dy, dx);
                }
            }
        }
        directionAngle = angle;
        directionPick = false;
        panel.saveDirection(Math.toDegrees(angle));
        panel.directionMessage(String.format(Locale.ROOT, "排列方向：与所选地块边平行（%.1f°）", Math.toDegrees(angle)));
        if (panel.autoPreview()) {
            autoPreviewTimer.restart();
        } else {
            panel.message("方向已设置；点击“刷新预览”更新阵列。");
        }
    }

    private void capturePreview(List<Way> ways) {
        previewParcelIds = ways.stream().map(Way::getUniqueId).collect(Collectors.toUnmodifiableSet());
        previewGeometry = captureGeometry(ways);
    }

    private static Map<Long, String> captureGeometry(Collection<Way> ways) {
        Map<Long, String> snapshot = new LinkedHashMap<>();
        for (Way way : ways) {
            StringBuilder b = new StringBuilder();
            for (Node node : way.getNodes()) b.append(node.getUniqueId()).append('@').append(node.getCoor()).append(';');
            snapshot.put(way.getUniqueId(), b.toString());
        }
        return Map.copyOf(snapshot);
    }

    void settingsChanged() {
        if (!active) return;
        clearPreviewState();
        repaintMap();
        if (panel.autoPreview() && hasCandidateSelection()) {
            autoPreviewTimer.restart();
        } else {
            panel.message("参数已更新，点击“刷新预览”或按空格查看效果。");
        }
    }

    private void createBuildings() {
        try {
            if (data == null || data != MainApplication.getLayerManager().getEditDataSet()) {
                throw new IllegalStateException("当前可编辑图层已变化，请重新预览。");
            }
            Set<Long> currentIds = data.getSelectedWays().stream().map(Way::getUniqueId).collect(Collectors.toSet());
            if (!currentIds.equals(previewParcelIds) || !captureGeometry(data.getSelectedWays()).equals(previewGeometry)) {
                throw new IllegalStateException("地块选择或边界几何已变化，请重新预览。");
            }

            if (previewKind == PreviewKind.OFMP_FABRIC) {
                List<Command> commands = new ArrayList<>();
                Map<String, Node> generatedNodes = new LinkedHashMap<>();
                for (OfmpBridgeClient.GeneratedBuilding gb : ofmpPreview) {
                    Way w = toTaggedBuildingWay(gb.ring(), gb.tags(), projection::inverse, data, commands, generatedNodes);
                    commands.add(new AddCommand(data, w));
                }
                int greenCount = appendGreeneryCommands(commands, generatedNodes);
                int bCount = ofmpPreview.size();
                committing = true;
                try {
                    UndoRedoHandler.getInstance().add(new SequenceCommand(
                            "街区肌理生成：" + bCount + "栋建筑" + (greenCount > 0 ? " + " + greenCount + "处绿化" : ""),
                            commands));
                } finally {
                    committing = false;
                }
                panel.message("已生成 " + bCount + " 栋肌理建筑"
                        + (greenCount > 0 ? "及 " + greenCount + " 处院落绿化" : "") + "；Ctrl+Z 可一次撤销。");
                clearPreviewState();
                repaintMap();
                return;
            }

            if (previewKind == PreviewKind.GREENERY) {
                List<Command> commands = new ArrayList<>();
                Map<String, Node> generatedNodes = new LinkedHashMap<>();
                int total = appendGreeneryCommands(commands, generatedNodes);
                committing = true;
                try {
                    UndoRedoHandler.getInstance().add(new SequenceCommand("绿化生成：" + total + "个元素", commands));
                } finally {
                    committing = false;
                }
                panel.message("已生成绿化元素 " + total + " 个；Ctrl+Z 一次撤销。");
                clearPreviewState();
                repaintMap();
                return;
            }

            if (previewKind == PreviewKind.STREET_TREES) {
                List<Command> commands = new ArrayList<>();
                for (LayoutGeometry.Point point : treePreview) {
                    Node node = new Node(projection.inverse(point));
                    node.put("natural", "tree");
                    commands.add(new AddCommand(data, node));
                }
                int treeCount = treePreview.size();
                committing = true;
                try {
                    UndoRedoHandler.getInstance().add(new SequenceCommand("行道树：" + treeCount + "棵", commands));
                } finally {
                    committing = false;
                }
                panel.message("已生成 " + treeCount + " 棵行道树；Ctrl+Z 可一次撤销。");
                clearPreviewState();
                repaintMap();
                return;
            }

            LayoutSettings settings = panel.settings();
            List<Command> commands = new ArrayList<>();
            Map<String, Node> generatedNodes = new LinkedHashMap<>();
            List<List<LayoutGeometry.Point>> outlines = previewKind == PreviewKind.RECTANGLE
                    ? preview.buildings().stream().map(LayoutGeometry.Rect::corners).toList()
                    : (previewKind == PreviewKind.FACTORIES ? factoryPreview : footprintPreview).stream().map(LayoutGeometry.Footprint::ring).toList();
            if (previewKind == PreviewKind.SHOPS) {
                long shopLevels = Math.max(1, Math.round(panel.shopHeight() / 4.2));
                Map<String, String> shopTags = Map.of(
                        "building", "retail",
                        "height", format(panel.shopHeight()),
                        "building:levels", Long.toString(shopLevels));
                for (LayoutGeometry.ShopPolygon polygon : shopPreview) {
                    if (polygon.holes().isEmpty()) {
                        Way w = toTaggedBuildingWay(polygon.outer(), shopTags, projection::inverse, data, commands, generatedNodes);
                        commands.add(new AddCommand(data, w));
                    } else {
                        Relation relation = toShopRelation(polygon, projection::inverse, data, panel.shopHeight(), commands, generatedNodes);
                        commands.add(new AddCommand(data, relation));
                    }
                }
            } else {
                if (previewKind == PreviewKind.FACTORIES) {
                    for (LayoutGeometry.Road road : roadPreview) {
                        Way way = toRoadWay(road, projection::inverse, data, commands, generatedNodes);
                        commands.add(new AddCommand(data, way));
                    }
                }
                for (int i = 0; i < outlines.size(); i++) {
                    Way building = toBuildingWay(outlines.get(i), projection::inverse, settings, data, commands, generatedNodes);
                    if (previewKind == PreviewKind.FACTORIES) {
                        int levels = factoryPreviewLevels.get(i);
                        building.put("building", "industrial");
                        building.put("building:levels", Integer.toString(levels));
                        building.put("height", format(panel.factoryFloorHeight() * levels));
                    }
                    commands.add(new AddCommand(data, building));
                }
            }
            int buildingCount = previewKind == PreviewKind.SHOPS ? shopPreview.size() : outlines.size();
            committing = true;
            try {
                UndoRedoHandler.getInstance().add(new SequenceCommand(
                        (previewKind == PreviewKind.FACTORIES ? "工业厂房：" : previewKind == PreviewKind.SHOPS ? "社区底商：" : "住宅楼排布：")
                                + buildingCount + "栋/段",
                        commands));
            } finally {
                committing = false;
            }
            panel.message("已生成 " + buildingCount
                    + (previewKind == PreviewKind.FACTORIES ? " 栋工业厂房" + (roadPreview.isEmpty() ? "" : "及 " + roadPreview.size() + " 条 service 通道")
                    : previewKind == PreviewKind.SHOPS ? " 段底商" : " 栋住宅楼") + "；Ctrl+Z 可一次撤销。");
            clearPreviewState();
            repaintMap();
        } catch (RuntimeException ex) {
            Logging.error(ex);
            panel.message("创建失败：" + ex.getMessage());
        }
    }

    private int appendGreeneryCommands(List<Command> commands, Map<String, Node> generatedNodes) {
        for (LayoutGeometry.Point pt : greeneryTreePreview) {
            Node n = new Node(projection.inverse(pt));
            n.put("natural", "tree");
            commands.add(new AddCommand(data, n));
        }
        for (GreeneryGeometry.Ring ring : greeneryGardenPreview) {
            Way w = addClosedRing(ring.points(), projection::inverse, data, commands, generatedNodes);
            w.put(ring.surface().osmKey(), ring.surface().osmValue());
        }
        if (greeneryPoolPreview != null) {
            Way w = addClosedRing(greeneryPoolPreview.points(), projection::inverse, data, commands, generatedNodes);
            w.put("natural", "water");
        }
        return greeneryTreePreview.size() + greeneryGardenPreview.size() + (greeneryPoolPreview != null ? 1 : 0);
    }

    static Way toRoadWay(LayoutGeometry.Road road, java.util.function.Function<LayoutGeometry.Point, LatLon> inverse, DataSet data, List<Command> commands) {
        return toRoadWay(road, inverse, data, commands, new LinkedHashMap<>());
    }

    static Way toRoadWay(LayoutGeometry.Road road, java.util.function.Function<LayoutGeometry.Point, LatLon> inverse, DataSet data, List<Command> commands, Map<String, Node> cache) {
        Way way = new Way();
        List<Node> nodes = new ArrayList<>();
        for (LayoutGeometry.Point p : road.centerline()) {
            Node n = sharedNode(p, inverse, data, commands, cache);
            nodes.add(n);
        }
        way.setNodes(nodes);
        way.put("highway", "service");
        way.put("service", "driveway");
        way.put("width", format(road.width()));
        return way;
    }

    static Relation toShopRelation(LayoutGeometry.ShopPolygon polygon, java.util.function.Function<LayoutGeometry.Point, LatLon> inverse, DataSet data, double height, List<Command> commands) {
        return toShopRelation(polygon, inverse, data, height, commands, new LinkedHashMap<>());
    }

    static Relation toShopRelation(LayoutGeometry.ShopPolygon polygon, java.util.function.Function<LayoutGeometry.Point, LatLon> inverse, DataSet data, double height, List<Command> commands, Map<String, Node> cache) {
        Way outer = addClosedRing(polygon.outer(), inverse, data, commands, cache);
        Relation relation = new Relation();
        List<RelationMember> members = new ArrayList<>();
        members.add(new RelationMember("outer", outer));
        for (List<LayoutGeometry.Point> hole : polygon.holes()) {
            members.add(new RelationMember("inner", addClosedRing(hole, inverse, data, commands, cache)));
        }
        relation.setMembers(members);
        relation.setKeys(Map.of("type", "multipolygon", "building", "retail", "height", format(height)));
        return relation;
    }

    private static Way addClosedRing(List<LayoutGeometry.Point> points, java.util.function.Function<LayoutGeometry.Point, LatLon> inverse, DataSet data, List<Command> commands, Map<String, Node> cache) {
        Way way = new Way();
        List<Node> nodes = new ArrayList<>();
        for (LayoutGeometry.Point p : points) nodes.add(sharedNode(p, inverse, data, commands, cache));
        closeRing(nodes);
        way.setNodes(nodes);
        commands.add(new AddCommand(data, way));
        return way;
    }

    private static void closeRing(List<Node> nodes) {
        if (nodes.isEmpty()) return;
        Node first = nodes.get(0);
        if (nodes.size() > 1) {
            Node last = nodes.get(nodes.size() - 1);
            if (samePosition(first, last)) nodes.remove(nodes.size() - 1);
        }
        nodes.add(first);
    }

    private static boolean samePosition(Node a, Node b) {
        if (a == b) return true;
        LatLon ca = a.getCoor(), cb = b.getCoor();
        if (ca == null || cb == null) return false;
        return Math.abs(ca.lat() - cb.lat()) <= 1e-9 && Math.abs(ca.lon() - cb.lon()) <= 1e-9;
    }

    private static String nodeKey(LayoutGeometry.Point point) {
        return Double.doubleToLongBits(point.x()) + ":" + Double.doubleToLongBits(point.y());
    }

    private static Node sharedNode(LayoutGeometry.Point point, java.util.function.Function<LayoutGeometry.Point, LatLon> inverse, DataSet data, List<Command> commands, Map<String, Node> cache) {
        String key = nodeKey(point);
        Node node = cache.get(key);
        if (node == null) {
            node = new Node(inverse.apply(point));
            cache.put(key, node);
            commands.add(new AddCommand(data, node));
        }
        return node;
    }

    static Way toShopWay(List<LayoutGeometry.Point> outline, java.util.function.Function<LayoutGeometry.Point, LatLon> inverse, double height) {
        List<Node> nodes = new ArrayList<>();
        for (LayoutGeometry.Point point : outline) nodes.add(new Node(inverse.apply(point)));
        closeRing(nodes);
        Way shop = new Way();
        shop.setNodes(nodes);
        shop.setKeys(Map.of("building", "retail", "height", format(height)));
        return shop;
    }

    static Way toBuildingWay(List<LayoutGeometry.Point> outline, java.util.function.Function<LayoutGeometry.Point, LatLon> inverse, LayoutSettings settings) {
        List<Node> nodes = new ArrayList<>();
        for (LayoutGeometry.Point point : outline) nodes.add(new Node(inverse.apply(point)));
        closeRing(nodes);
        Way building = new Way();
        building.setNodes(nodes);
        Map<String, String> tags = new LinkedHashMap<>();
        tags.put("building", settings.buildingTag());
        tags.put("height", format(settings.height()));
        tags.put("building:levels", Long.toString(Math.max(1, Math.round(settings.height() / 3.0))));
        building.setKeys(tags);
        return building;
    }

    static Way toBuildingWay(List<LayoutGeometry.Point> outline, java.util.function.Function<LayoutGeometry.Point, LatLon> inverse, LayoutSettings settings, DataSet data, List<Command> commands, Map<String, Node> cache) {
        List<Node> nodes = new ArrayList<>();
        for (LayoutGeometry.Point point : outline) nodes.add(sharedNode(point, inverse, data, commands, cache));
        closeRing(nodes);
        Way building = new Way();
        building.setNodes(nodes);
        Map<String, String> tags = new LinkedHashMap<>();
        tags.put("building", settings.buildingTag());
        tags.put("height", format(settings.height()));
        long levels = Math.max(1, Math.round(settings.height() / 3.0));
        tags.put("building:levels", Long.toString(levels));
        building.setKeys(tags);
        return building;
    }

    static Way toTaggedBuildingWay(
            List<LayoutGeometry.Point> outline,
            Map<String, String> rawTags,
            java.util.function.Function<LayoutGeometry.Point, LatLon> inverse,
            DataSet data,
            List<Command> commands,
            Map<String, Node> cache) {
        List<Node> nodes = new ArrayList<>();
        for (LayoutGeometry.Point point : outline) nodes.add(sharedNode(point, inverse, data, commands, cache));
        closeRing(nodes);
        Way building = new Way();
        building.setNodes(nodes);
        Map<String, String> tags = new LinkedHashMap<>();
        if (rawTags != null) tags.putAll(rawTags);
        tags.putIfAbsent("building", "yes");
        building.setKeys(tags);
        return building;
    }

    private static String format(double value) {
        return java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private boolean dispatchKey(KeyEvent event) {
        if (!active || event.getID() != KeyEvent.KEY_PRESSED || event.isControlDown() || event.isAltDown() || event.isMetaDown()) {
            return false;
        }
        Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        if (focus instanceof JTextComponent) return false;

        int code = event.getKeyCode();
        if (code == KeyEvent.VK_ESCAPE) {
            if (MainApplication.getMap() != null) MainApplication.getMap().selectSelectTool(false);
            return true;
        }
        if (code == KeyEvent.VK_R) {
            panel.rerollSeedAndPreview();
            return true;
        }
        if (code == KeyEvent.VK_SPACE) {
            startPreview();
            return true;
        }
        if (code == KeyEvent.VK_ENTER && ready) {
            commitCurrentPreview();
            return true;
        }
        return false;
    }

    private void repaintMap() {
        if (MainApplication.getMap() != null) MainApplication.getMap().mapView.repaint();
    }

    @Override
    public String getModeHelpText() {
        return "控规与建筑生成：选择闭合地块自动预览；R 键换一批方案，左键或回车确认落图，Ctrl+Z 撤销，Esc 退出。";
    }

    @Override
    public void paint(Graphics2D graphics, MapView mapView, Bounds bounds) {
        if (!active || !ready || projection == null) return;
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setStroke(new BasicStroke(2.0f));

            if (previewKind == PreviewKind.OFMP_FABRIC) {
                paintGreeneryOverlay(g, mapView);
                java.awt.Font badgeFont = g.getFont().deriveFont(java.awt.Font.BOLD, 10.5f);
                g.setFont(badgeFont);
                java.awt.FontMetrics fm = g.getFontMetrics();
                for (OfmpBridgeClient.GeneratedBuilding gb : ofmpPreview) {
                    Color accent = OfmpStyleMatcher.Style.fromId(gb.style()).accent();
                    int levels = 0;
                    String lvStr = gb.tags().get("building:levels");
                    if (lvStr != null) {
                        try { levels = Integer.parseInt(lvStr.trim()); } catch (NumberFormatException ignored) {}
                    }
                    int fillAlpha = levels > 0 ? Math.max(52, Math.min(138, 46 + levels * 5)) : 68;
                    paintOfmpBuildingPolygon(g, mapView, fm, gb.ring(), accent, fillAlpha, levels);
                }
                return;
            }

            if (previewKind == PreviewKind.STREET_TREES) {
                g.setColor(new Color(34, 139, 34, 210));
                for (LayoutGeometry.Point point : treePreview) {
                    Point p = mapView.getPoint(projection.inverse(point));
                    g.fillOval(p.x - 4, p.y - 4, 8, 8);
                }
                return;
            }

            if (previewKind == PreviewKind.GREENERY) {
                paintGreeneryOverlay(g, mapView);
                return;
            }

            if (previewKind == PreviewKind.SHOPS) {
                for (LayoutGeometry.ShopPolygon polygon : shopPreview) {
                    paintBuildingPolygon(g, mapView, polygon.outer(), new Color(224, 86, 86));
                    for (List<LayoutGeometry.Point> hole : polygon.holes()) {
                        paintBuildingPolygon(g, mapView, hole, new Color(224, 86, 86));
                    }
                }
                return;
            }

            List<List<LayoutGeometry.Point>> outlines = preview != null
                    ? preview.buildings().stream().map(LayoutGeometry.Rect::corners).toList()
                    : (previewKind == PreviewKind.FACTORIES ? factoryPreview : footprintPreview).stream().map(LayoutGeometry.Footprint::ring).toList();

            if (previewKind == PreviewKind.FACTORIES && !roadPreview.isEmpty()) {
                g.setColor(new Color(90, 90, 90, 190));
                g.setStroke(new BasicStroke(3.0f));
                for (LayoutGeometry.Road road : roadPreview) {
                    Path2D.Double rp = new Path2D.Double();
                    for (int i = 0; i < road.centerline().size(); i++) {
                        Point q = mapView.getPoint(projection.inverse(road.centerline().get(i)));
                        if (i == 0) rp.moveTo(q.x, q.y);
                        else rp.lineTo(q.x, q.y);
                    }
                    g.draw(rp);
                }
            }

            Color c = previewKind == PreviewKind.FACTORIES ? new Color(122, 132, 156) : new Color(56, 124, 214);
            for (List<LayoutGeometry.Point> points : outlines) {
                paintBuildingPolygon(g, mapView, points, c);
            }
        } finally {
            g.dispose();
        }
    }

    private void paintGreeneryOverlay(Graphics2D g, MapView mapView) {
        g.setStroke(new BasicStroke(1.5f));
        for (GreeneryGeometry.Ring ring : greeneryGardenPreview) {
            Path2D.Double path = new Path2D.Double();
            for (int i = 0; i < ring.points().size(); i++) {
                Point p = mapView.getPoint(projection.inverse(ring.points().get(i)));
                if (i == 0) path.moveTo(p.x, p.y);
                else path.lineTo(p.x, p.y);
            }
            path.closePath();
            GreeneryGeometry.GreenSurface surf = ring.surface();
            Color fill = surf.previewFill();
            Color stroke = surf.previewStroke();
            int fillAlpha = surf == GreeneryGeometry.GreenSurface.WOOD ? 88 : 62;
            g.setColor(new Color(fill.getRed(), fill.getGreen(), fill.getBlue(), fillAlpha));
            g.fill(path);
            g.setColor(new Color(stroke.getRed(), stroke.getGreen(), stroke.getBlue(), 210));
            g.draw(path);
        }
        if (greeneryPoolPreview != null) {
            Path2D.Double path = new Path2D.Double();
            for (int i = 0; i < greeneryPoolPreview.points().size(); i++) {
                Point p = mapView.getPoint(projection.inverse(greeneryPoolPreview.points().get(i)));
                if (i == 0) path.moveTo(p.x, p.y);
                else path.lineTo(p.x, p.y);
            }
            path.closePath();
            g.setColor(new Color(64, 164, 223, 85));
            g.fill(path);
            g.setColor(new Color(30, 100, 180, 220));
            g.setStroke(new BasicStroke(2.0f));
            g.draw(path);
        }
        for (LayoutGeometry.Point pt : greeneryTreePreview) {
            Point p = mapView.getPoint(projection.inverse(pt));
            g.setColor(new Color(46, 184, 72, 215));
            g.fillOval(p.x - 5, p.y - 5, 10, 10);
            g.setColor(new Color(20, 96, 36, 235));
            g.setStroke(new BasicStroke(1.3f));
            g.drawOval(p.x - 5, p.y - 5, 10, 10);
        }
    }

    private void paintOfmpBuildingPolygon(
            Graphics2D g,
            MapView mapView,
            java.awt.FontMetrics fm,
            List<LayoutGeometry.Point> points,
            Color accent,
            int fillAlpha,
            int levels) {
        if (points.size() < 3) return;
        Path2D.Double path = new Path2D.Double();
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        long sumX = 0, sumY = 0;
        for (int i = 0; i < points.size(); i++) {
            Point p = mapView.getPoint(projection.inverse(points.get(i)));
            if (i == 0) path.moveTo(p.x, p.y);
            else path.lineTo(p.x, p.y);
            minX = Math.min(minX, p.x);
            maxX = Math.max(maxX, p.x);
            minY = Math.min(minY, p.y);
            maxY = Math.max(maxY, p.y);
            sumX += p.x;
            sumY += p.y;
        }
        path.closePath();
        g.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), fillAlpha));
        g.fill(path);
        g.setStroke(new BasicStroke(1.8f));
        g.setColor(new Color(
                Math.max(0, accent.getRed() - 25),
                Math.max(0, accent.getGreen() - 25),
                Math.max(0, accent.getBlue() - 25),
                225));
        g.draw(path);

        if (levels > 0 && (maxX - minX) >= 26 && (maxY - minY) >= 18) {
            String badge = levels + "F";
            int cx = (int) (sumX / points.size());
            int cy = (int) (sumY / points.size());
            if (path.contains(cx, cy)) {
                int tw = fm.stringWidth(badge);
                int tx = cx - tw / 2;
                int ty = cy + (fm.getAscent() - fm.getDescent()) / 2;
                g.setColor(new Color(255, 255, 255, 195));
                g.fillRoundRect(tx - 3, cy - fm.getAscent() / 2 - 2, tw + 6, fm.getAscent() + 3, 5, 5);
                g.setColor(new Color(38, 42, 50, 235));
                g.drawString(badge, tx, ty);
            }
        }
    }

    private void paintBuildingPolygon(Graphics2D g, MapView mapView, List<LayoutGeometry.Point> points, Color accent) {
        if (points.size() < 3) return;
        Path2D.Double path = new Path2D.Double();
        for (int i = 0; i < points.size(); i++) {
            Point p = mapView.getPoint(projection.inverse(points.get(i)));
            if (i == 0) path.moveTo(p.x, p.y);
            else path.lineTo(p.x, p.y);
        }
        path.closePath();
        g.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 68));
        g.fill(path);
        g.setStroke(new BasicStroke(1.8f));
        g.setColor(new Color(
                Math.max(0, accent.getRed() - 25),
                Math.max(0, accent.getGreen() - 25),
                Math.max(0, accent.getBlue() - 25),
                225));
        g.draw(path);
    }

    private enum PreviewKind {
        OFMP_FABRIC, RECTANGLE, SAMPLE, ORIENTED, SHOPS, FACTORIES, STREET_TREES, GREENERY
    }

    private static final class LocalProjection {
        private static final double R = 6371008.8;
        private final double lat0, lon0, cos;

        LocalProjection(LatLon origin) {
            lat0 = origin.lat();
            lon0 = origin.lon();
            cos = Math.cos(Math.toRadians(lat0));
            if (Math.abs(cos) < 0.01) throw new IllegalArgumentException("当前版本不支持极地区域。");
        }

        LayoutGeometry.Point project(LatLon ll) {
            return new LayoutGeometry.Point(R * Math.toRadians(ll.lon() - lon0) * cos, R * Math.toRadians(ll.lat() - lat0));
        }

        LatLon inverse(LayoutGeometry.Point p) {
            return new LatLon(lat0 + Math.toDegrees(p.y() / R), lon0 + Math.toDegrees(p.x() / (R * cos)));
        }
    }
}
