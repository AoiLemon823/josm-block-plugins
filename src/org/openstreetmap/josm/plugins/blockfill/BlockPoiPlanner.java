package org.openstreetmap.josm.plugins.blockfill;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

/**
 * Block-level &amp; building-level smart POI planner ({@code 地块级智能业态选址与沿街落点引擎}).
 *
 * <p>Capabilities:
 * <ul>
 *   <li>Supports selecting either closed <b>landuse/block parcels</b> (including dense urban villages and
 *       multipolygon podium retail compounds) OR individual <b>buildings</b>.</li>
 *   <li><b>Functional mismatch filtering</b>: when a residential block has dedicated {@code building=retail/commercial}
 *       podiums ({@code 底商裙楼}), 100% of commercial POIs are routed to the podiums and 0 to interior residential towers;
 *       industrial/school/garage/shed structures are automatically excluded.</li>
 *   <li><b>Urban-village &amp; street-frontage awareness</b>: detects open shopfront walls (excluding {@code 0.8m}
 *       blind handshake-building cold-alley walls!) and concentrates shops along outer streets and main village lanes.</li>
 * </ul>
 */
public final class BlockPoiPlanner {

    public enum PlacementStyle {
        FACADE_INSIDE("沿临街立面内侧（标准底商位）"),
        AROUND_EXTERIOR("沿建筑门口外侧（街巷周边位）"),
        INTERIOR_SCATTER("建筑轮廓内均匀散布");

        private final String label;

        PlacementStyle(String label) {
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

    public record Options(
            Set<PoiNameGenerator.Scene> scenes,
            List<String> selectedTypes,
            PlacementStyle placementStyle,
            int densityLevel,
            boolean smartFunctionFilter,
            long seed,
            HuaxiaChainPoiGenerator.HuaxiaRegion region) {
        public Options(
                Set<PoiNameGenerator.Scene> scenes,
                List<String> selectedTypes,
                PlacementStyle placementStyle,
                int densityLevel,
                boolean smartFunctionFilter,
                long seed) {
            this(scenes, selectedTypes, placementStyle, densityLevel, smartFunctionFilter, seed,
                    HuaxiaChainPoiGenerator.HuaxiaRegion.NATIONAL);
        }
    }

    public record PlanResult(
            int createdPois,
            int activatedBuildings,
            int skippedResidentialOrIncompatible,
            Command command,
            String summary) {}

    private enum BuildingRole {
        COMMERCIAL_PODIUM,
        OFFICE_MIXED,
        RESIDENTIAL_GENERAL,
        NON_COMMERCIAL_EXCLUDED
    }

    private record BuildingTarget(
            OsmPrimitive source,
            List<PoiPlacementGeometry.Point> outerRing,
            List<List<PoiPlacementGeometry.Point>> holeRings,
            Area footprintArea,
            double areaM2,
            BuildingRole role,
            Map<String, String> tags) {}

    private static final Set<String> COMMERCIAL_BUILDING_VALUES = Set.of(
            "retail", "commercial", "supermarket", "kiosk", "mall", "department_store", "shop", "market");

    private static final Set<String> OFFICE_BUILDING_VALUES = Set.of(
            "office", "hotel");

    private static final Set<String> EXCLUDED_BUILDING_VALUES = Set.of(
            "industrial", "warehouse", "manufacture", "garages", "garage", "shed", "hut",
            "service", "transformer_tower", "toilets", "roof", "greenhouse",
            "school", "kindergarten", "university", "college", "hospital",
            "church", "temple", "mosque", "cathedral", "chapel",
            "civic", "government", "public", "train_station", "transportation", "hangar", "bunker");

    private BlockPoiPlanner() {}

    public static PlanResult plan(DataSet ds, Options opts) {
        if (ds == null) {
            throw new IllegalArgumentException("请先打开可编辑的 OSM 数据图层。");
        }
        if (opts.scenes() == null || opts.scenes().isEmpty()) {
            throw new IllegalArgumentException("请至少勾选一个商业业态场景（老城区/城中村/沿街底商/综合体）。");
        }
        if (opts.selectedTypes() == null || opts.selectedTypes().isEmpty()) {
            throw new IllegalArgumentException("请在类型列表中至少选择一种 POI 业态类型。");
        }

        List<Way> selectedClosedWays = ds.getSelectedWays().stream()
                .filter(w -> w.isUsable() && w.isClosed() && w.getNodesCount() >= 4)
                .toList();
        List<Relation> selectedBuildingRels = ds.getSelectedRelations().stream()
                .filter(r -> r.isUsable() && (r.hasKey("building") || r.hasKey("building:part")))
                .toList();

        List<Way> selectedParcels = selectedClosedWays.stream()
                .filter(w -> !w.hasKey("building") && !w.hasKey("building:part"))
                .toList();
        List<Way> selectedBuildingWays = selectedClosedWays.stream()
                .filter(w -> w.hasKey("building") || w.hasKey("building:part"))
                .toList();

        if (selectedParcels.isEmpty() && selectedBuildingWays.isEmpty() && selectedBuildingRels.isEmpty()) {
            throw new IllegalArgumentException("请先在地图上选择一个或多个「闭合地块」或「建筑」后再生成 POI。");
        }

        LatLon origin = findOrigin(selectedParcels, selectedBuildingWays, selectedBuildingRels);
        if (origin == null) {
            throw new IllegalArgumentException("所选对象包含未定位节点，无法生成 POI。");
        }
        BlockFillMode.LocalMeters proj = new BlockFillMode.LocalMeters(origin.lat(), origin.lon());

        // Pre-collect existing nearby POI names to avoid duplicate storefront names
        Set<String> usedNames = new HashSet<>();
        for (Node n : ds.getNodes()) {
            if (!n.isUsable()) continue;
            String existingName = n.get("name");
            if (existingName != null && !existingName.isBlank()) {
                usedNames.add(existingName.trim());
            }
        }

        List<String> weightedTypePool = buildWeightedTypePool(opts.selectedTypes());
        int density = Math.max(1, Math.min(20, opts.densityLevel()));
        PlacementStyle style = opts.placementStyle() == null ? PlacementStyle.FACADE_INSIDE : opts.placementStyle();

        List<Command> commands = new ArrayList<>();
        List<PoiPlacementGeometry.Point> allPlacedPts = new ArrayList<>();
        int totalPois = 0;
        int activatedBuildings = 0;
        int skippedIncompatible = 0;

        if (!selectedParcels.isEmpty()) {
            // ── Mode A: Parcel-Level Smart Context Discovery & Filtering ──────
            LatLonBox searchBox = computeSearchBox(selectedParcels, 0.0012);
            List<BuildingTarget> candidateBuildings = collectAllBuildingsInBox(ds, selectedParcels, searchBox, proj);
            List<List<PoiPlacementGeometry.Point>> nearbyRoads = collectRoadPolylinesInBox(ds, searchBox, proj);
            Area allBuildingsUnion = buildUnionArea(candidateBuildings);

            for (int pIdx = 0; pIdx < selectedParcels.size(); pIdx++) {
                Way parcelWay = selectedParcels.get(pIdx);
                List<PoiPlacementGeometry.Point> parcelRing = projectOpenRing(parcelWay, proj);
                if (parcelRing.size() < 3) continue;
                Area parcelArea = toArea(parcelRing);
                double parcelAreaM2 = Math.max(1.0, polygonArea(parcelRing));

                List<BuildingTarget> insideParcel = new ArrayList<>();
                for (BuildingTarget bt : candidateBuildings) {
                    PoiPlacementGeometry.Point c = centroid(bt.outerRing());
                    if (parcelArea.contains(c.x(), c.y()) || overlapsMajority(bt.footprintArea(), parcelArea)) {
                        insideParcel.add(bt);
                    }
                }
                if (insideParcel.isEmpty()) continue;

                // Auto-enrich scene generator for obvious urban-village / old-town / mall parcels
                Set<PoiNameGenerator.Scene> effectiveScenes = resolveParcelScenes(parcelWay, insideParcel, parcelAreaM2, opts.scenes());
                PoiNameGenerator nameGen = new PoiNameGenerator(effectiveScenes, opts.region(), opts.seed() ^ (pIdx * 1315423911L));
                List<String> availableWeighted = weightedTypePool.stream()
                        .filter(t -> nameGen.availableTypes().contains(t))
                        .toList();
                if (availableWeighted.isEmpty()) continue;

                boolean hasDedicatedCommercial = insideParcel.stream()
                        .anyMatch(b -> b.role() == BuildingRole.COMMERCIAL_PODIUM);
                boolean isIndustrialParcel = isNonCommercialParcel(parcelWay);
                boolean isVillageOrOldTown = detectVillageOrOldTownContext(
                        parcelWay, insideParcel, parcelAreaM2, effectiveScenes);

                Random parcelRng = new Random(opts.seed() ^ (parcelWay.getUniqueId() * 31L + pIdx * 997L));

                for (int bIdx = 0; bIdx < insideParcel.size(); bIdx++) {
                    BuildingTarget bld = insideParcel.get(bIdx);
                    double distToOuter = minEdgeDistanceToRing(bld.outerRing(), parcelRing);
                    double distToLane = minEdgeDistanceToPolylines(bld.outerRing(), nearbyRoads);

                    if (opts.smartFunctionFilter()) {
                        if (bld.role() == BuildingRole.NON_COMMERCIAL_EXCLUDED) {
                            skippedIncompatible++;
                            continue;
                        }
                        if (isIndustrialParcel && bld.role() != BuildingRole.COMMERCIAL_PODIUM
                                && bld.role() != BuildingRole.OFFICE_MIXED) {
                            skippedIncompatible++;
                            continue;
                        }
                        if (hasDedicatedCommercial && bld.role() == BuildingRole.RESIDENTIAL_GENERAL) {
                            // Residential compound with dedicated podium retail: 0 POIs on residential apartment slabs!
                            skippedIncompatible++;
                            continue;
                        }
                        if (!hasDedicatedCommercial && bld.role() == BuildingRole.RESIDENTIAL_GENERAL) {
                            if (isVillageOrOldTown) {
                                // Urban village / old town: activate outer-street & main-alley frontages;
                                // keep ~88% of landlocked 0.8m cold-alley interior rental houses shop-free!
                                boolean onOuterStreet = distToOuter <= 14.5;
                                boolean onMainAlley = distToLane <= 10.5;
                                double activationProb = onOuterStreet ? 0.80 : onMainAlley ? 0.66 : 0.12;
                                if (parcelRng.nextDouble() > activationProb) {
                                    continue;
                                }
                            } else {
                                // Modern planned residential xiaoqu without retail podiums:
                                // strictly exclude deep courtyard residential towers; sparse outer-street frontage only
                                if (distToOuter > 15.5) {
                                    skippedIncompatible++;
                                    continue;
                                }
                                if (parcelRng.nextDouble() > 0.45) {
                                    continue;
                                }
                            }
                        }
                    }

                    boolean restrictToOuterStreetOnly = opts.smartFunctionFilter()
                            && !hasDedicatedCommercial
                            && !isVillageOrOldTown
                            && bld.role() == BuildingRole.RESIDENTIAL_GENERAL;

                    List<PoiPlacementGeometry.Point> slots = placeBuildingPoiSlots(
                            bld,
                            parcelRing,
                            parcelArea,
                            nearbyRoads,
                            allBuildingsUnion,
                            allPlacedPts,
                            style,
                            density,
                            isVillageOrOldTown,
                            restrictToOuterStreetOnly,
                            opts.seed() ^ (bIdx * 7919L + pIdx * 104729L));

                    if (slots.isEmpty()) continue;
                    int createdOnThisBuilding = emitPoiNodes(
                            ds, slots, availableWeighted, nameGen, usedNames, proj,
                            opts.seed() ^ (bIdx * 65537L), commands, allPlacedPts);
                    if (createdOnThisBuilding > 0) {
                        activatedBuildings++;
                        totalPois += createdOnThisBuilding;
                    }
                }
            }
        } else {
            // ── Mode B: Direct Building Selection (Ways & Multipolygon Relations) ──
            List<BuildingTarget> directTargets = collectSelectedBuildingTargets(selectedBuildingWays, selectedBuildingRels, proj);
            LatLonBox searchBox = computeTargetsBox(selectedBuildingWays, selectedBuildingRels, 0.0008);
            List<List<PoiPlacementGeometry.Point>> nearbyRoads = collectRoadPolylinesInBox(ds, searchBox, proj);
            Area allBuildingsUnion = buildUnionArea(directTargets);

            PoiNameGenerator nameGen = new PoiNameGenerator(opts.scenes(), opts.region(), opts.seed());
            List<String> availableWeighted = weightedTypePool.stream()
                    .filter(t -> nameGen.availableTypes().contains(t))
                    .toList();
            if (availableWeighted.isEmpty()) {
                throw new IllegalStateException("所选场景与类型组合暂无可用词条，请检查勾选状态。");
            }

            for (int bIdx = 0; bIdx < directTargets.size(); bIdx++) {
                BuildingTarget bld = directTargets.get(bIdx);
                List<PoiPlacementGeometry.Point> slots = placeBuildingPoiSlots(
                        bld,
                        List.of(),
                        null,
                        nearbyRoads,
                        allBuildingsUnion,
                        allPlacedPts,
                        style,
                        density,
                        opts.scenes().contains(PoiNameGenerator.Scene.VILLAGE),
                        false,
                        opts.seed() ^ (bIdx * 7919L));

                int createdOnThisBuilding = emitPoiNodes(
                        ds, slots, availableWeighted, nameGen, usedNames, proj,
                        opts.seed() ^ (bIdx * 65537L), commands, allPlacedPts);
                if (createdOnThisBuilding > 0) {
                    activatedBuildings++;
                    totalPois += createdOnThisBuilding;
                }
            }
        }

        if (commands.isEmpty()) {
            throw new IllegalStateException(skippedIncompatible > 0
                    ? "所选地块内仅检测到纯住宅楼或工业/配套建筑（已按规则自动避开 " + skippedIncompatible + " 栋不匹配建筑）；如需强制落点可取消勾选“智能避开纯住宅与非商业建筑”。"
                    : "未在所选范围内找到可放置 POI 的有效建筑空间。");
        }

        String summary = "已在 " + activatedBuildings + " 栋沿街/适建建筑生成 " + totalPois + " 个 POI"
                + (skippedIncompatible > 0 ? "（自动避开纯住宅/非商业楼 " + skippedIncompatible + " 栋）" : "")
                + "；Ctrl+Z 一次撤销。";
        Command seq = new SequenceCommand("智能 POI 生成：" + totalPois + " 个", commands);
        return new PlanResult(totalPois, activatedBuildings, skippedIncompatible, seq, summary);
    }

    // ── Storefront Facade Detection & Slot Placement ─────────────────────────

    private record OpenFacade(
            PoiPlacementGeometry.Point a,
            PoiPlacementGeometry.Point b,
            double length,
            double outNx,
            double outNy,
            double streetScore) {}

    private static List<PoiPlacementGeometry.Point> placeBuildingPoiSlots(
            BuildingTarget bld,
            List<PoiPlacementGeometry.Point> parcelRing,
            Area parcelArea,
            List<List<PoiPlacementGeometry.Point>> nearbyRoads,
            Area allBuildingsUnion,
            List<PoiPlacementGeometry.Point> alreadyPlaced,
            PlacementStyle style,
            int density,
            boolean compactVillageGrain,
            boolean outerStreetEdgesOnly,
            long subSeed) {

        Random rng = new Random(subSeed);
        double area = bld.areaM2();
        if (area < 10.0) return List.of();

        // Compute realistic target storefront count from footprint scale & user density setting (default 2)
        double densityFactor = 0.55 + density * 0.25; // density=2 -> 1.05x; density=4 -> 1.55x
        int targetSlots;
        if (bld.role() == BuildingRole.COMMERCIAL_PODIUM) {
            double perim = ringPerimeter(bld.outerRing());
            int byFrontage = Math.max(1, (int) Math.round((perim * 0.38 / 11.0) * densityFactor));
            int byArea = area > 1400 ? (int) Math.round(Math.sqrt(area) * 0.28 * densityFactor) : byFrontage;
            targetSlots = Math.max(1, Math.min(28, Math.max(byFrontage, byArea)));
        } else if (compactVillageGrain || area < 180.0) {
            targetSlots = (area > 120.0 && density >= 3 && rng.nextDouble() < 0.45) ? 2 : 1;
            if (density >= 6 && area > 90.0) targetSlots = Math.min(3, 1 + density / 4);
        } else {
            targetSlots = Math.max(1, Math.min(12, (int) Math.round((Math.sqrt(area) / 9.5) * densityFactor)));
        }

        double minPoiDist = compactVillageGrain ? 4.2 : 6.0;

        if (style == PlacementStyle.INTERIOR_SCATTER) {
            List<PoiPlacementGeometry.Point> raw = PoiPlacementGeometry.scatter(bld.outerRing(), targetSlots * 2, subSeed);
            List<PoiPlacementGeometry.Point> accepted = new ArrayList<>();
            for (PoiPlacementGeometry.Point pt : raw) {
                if (accepted.size() >= targetSlots) break;
                if (!bld.footprintArea().contains(pt.x(), pt.y())) continue;
                if (isClear(pt, alreadyPlaced, minPoiDist) && isClear(pt, accepted, minPoiDist)) {
                    accepted.add(pt);
                }
            }
            return accepted;
        }

        // Detect open shopfront edges (filtering out 0.8m blind handshake walls blocked by neighbors!)
        List<OpenFacade> facades = detectOpenShopfrontFacades(
                bld, parcelRing, nearbyRoads, allBuildingsUnion, outerStreetEdgesOnly);

        List<PoiPlacementGeometry.Point> accepted = new ArrayList<>();
        if (!facades.isEmpty()) {
            double baySpacing = Math.max(minPoiDist + 0.8, 13.5 / Math.max(0.65, densityFactor));

            for (OpenFacade f : facades) {
                if (accepted.size() >= targetSlots) break;
                int baysOnEdge = Math.max(1, (int) Math.floor((f.length() - 1.5) / baySpacing) + 1);
                if (compactVillageGrain && f.length() < 14.0) {
                    baysOnEdge = Math.min(baysOnEdge, targetSlots);
                }
                double ux = (f.b().x() - f.a().x()) / f.length();
                double uy = (f.b().y() - f.a().y()) / f.length();

                for (int k = 0; k < baysOnEdge && accepted.size() < targetSlots; k++) {
                    double frac = (k + 0.5) / baysOnEdge;
                    double jitterAlong = (rng.nextDouble() - 0.5) * Math.min(1.6, f.length() / (baysOnEdge * 3.0));
                    double distAlong = Math.max(1.0, Math.min(f.length() - 1.0, frac * f.length() + jitterAlong));
                    double baseX = f.a().x() + ux * distAlong;
                    double baseY = f.a().y() + uy * distAlong;

                    PoiPlacementGeometry.Point placedPt = null;
                    if (style == PlacementStyle.AROUND_EXTERIOR) {
                        for (double outD : new double[]{1.15, 0.75, 1.65}) {
                            double px = baseX + f.outNx() * outD;
                            double py = baseY + f.outNy() * outD;
                            PoiPlacementGeometry.Point cand = new PoiPlacementGeometry.Point(px, py);
                            if (!allBuildingsUnion.contains(px, py)
                                    && (parcelArea == null || parcelArea.contains(px, py))
                                    && minPointDistanceToPolylines(cand, nearbyRoads) >= 1.1) {
                                placedPt = cand;
                                break;
                            }
                        }
                    }

                    // Standard indoor storefront threshold (or graceful fallback when flush on parcel red-line)
                    if (placedPt == null) {
                        for (double inD : new double[]{1.35, 0.85, 2.10}) {
                            double px = baseX - f.outNx() * inD;
                            double py = baseY - f.outNy() * inD;
                            if (bld.footprintArea().contains(px, py)) {
                                placedPt = new PoiPlacementGeometry.Point(px, py);
                                break;
                            }
                        }
                    }

                    if (placedPt != null
                            && isClear(placedPt, alreadyPlaced, minPoiDist)
                            && isClear(placedPt, accepted, minPoiDist)) {
                        accepted.add(placedPt);
                    }
                }
            }
        }

        // For large deep malls (>1400 m²) or unusual footprints where facade slots didn't reach capacity, fill atrium
        if (accepted.size() < targetSlots && (area > 1400.0 || accepted.isEmpty()) && !outerStreetEdgesOnly) {
            int remain = targetSlots - accepted.size();
            List<PoiPlacementGeometry.Point> fallback = PoiPlacementGeometry.scatter(bld.outerRing(), remain * 2, subSeed ^ 991L);
            for (PoiPlacementGeometry.Point pt : fallback) {
                if (accepted.size() >= targetSlots) break;
                if (!bld.footprintArea().contains(pt.x(), pt.y())) continue;
                if (isClear(pt, alreadyPlaced, minPoiDist) && isClear(pt, accepted, minPoiDist)) {
                    accepted.add(pt);
                }
            }
        }

        return accepted;
    }

    private static List<OpenFacade> detectOpenShopfrontFacades(
            BuildingTarget bld,
            List<PoiPlacementGeometry.Point> parcelRing,
            List<List<PoiPlacementGeometry.Point>> nearbyRoads,
            Area allBuildingsUnion,
            boolean outerStreetEdgesOnly) {
        List<PoiPlacementGeometry.Point> ring = bld.outerRing();
        int n = ring.size();
        List<OpenFacade> facades = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            PoiPlacementGeometry.Point a = ring.get(i);
            PoiPlacementGeometry.Point b = ring.get((i + 1) % n);
            double len = Math.hypot(b.x() - a.x(), b.y() - a.y());
            if (len < 3.2) continue;

            double ux = (b.x() - a.x()) / len;
            double uy = (b.y() - a.y()) / len;
            double nx = -uy;
            double ny = ux;
            double mx = 0.5 * (a.x() + b.x());
            double my = 0.5 * (a.y() + b.y());

            // Orient normal strictly OUTWARD from building interior
            if (bld.footprintArea().contains(mx + nx * 0.45, my + ny * 0.45)) {
                nx = -nx;
                ny = -ny;
            }

            // Blind handshake-wall test: if 1.55m outside this wall lands inside a neighbor building,
            // it's a 0.8m dark cold alley, NOT an open storefront!
            if (allBuildingsUnion.contains(mx + nx * 1.55, my + ny * 1.55)) {
                continue;
            }

            PoiPlacementGeometry.Point mid = new PoiPlacementGeometry.Point(mx, my);
            double dParcel = parcelRing.isEmpty() ? 999.0 : pointToRingDist(mid, parcelRing);
            double dRoad = nearbyRoads.isEmpty() ? 999.0 : minPointDistanceToPolylines(mid, nearbyRoads);

            if (outerStreetEdgesOnly && dParcel > 16.0) {
                continue;
            }

            // Higher score for walls facing outer streets or internal lanes
            double streetDist = Math.min(dParcel, dRoad);
            double score = (100.0 / (2.5 + streetDist)) + Math.min(len, 40.0) * 0.12;
            if (dParcel <= 14.0 || dRoad <= 12.0 || parcelRing.isEmpty()) {
                facades.add(new OpenFacade(a, b, len, nx, ny, score));
            }
        }

        facades.sort(Comparator.comparingDouble(OpenFacade::streetScore).reversed());
        return facades;
    }

    private static int emitPoiNodes(
            DataSet ds,
            List<PoiPlacementGeometry.Point> slots,
            List<String> weightedTypes,
            PoiNameGenerator nameGen,
            Set<String> usedNames,
            BlockFillMode.LocalMeters proj,
            long seed,
            List<Command> commands,
            List<PoiPlacementGeometry.Point> allPlacedPts) {
        Random rng = new Random(seed);
        int added = 0;
        for (int s = 0; s < slots.size(); s++) {
            PoiPlacementGeometry.Point pt = slots.get(s);
            LatLon ll = proj.inverse(new BlockGeometry.Point(pt.x(), pt.y()));

            Map<String, String> chosenTags = null;
            for (int attempt = 0; attempt < 14; attempt++) {
                String type = weightedTypes.get(rng.nextInt(weightedTypes.size()));
                double saltLat = ll.lat() + attempt * 0.000137;
                double saltLon = ll.lon() - attempt * 0.000173;
                Map<String, String> candidate = nameGen.generate(type, saltLat, saltLon);
                if (candidate.isEmpty()) continue;
                String name = candidate.get("name");
                if (name != null && !usedNames.contains(name)) {
                    usedNames.add(name);
                    chosenTags = candidate;
                    break;
                }
                if (attempt == 13) {
                    chosenTags = candidate;
                }
            }
            if (chosenTags == null || chosenTags.isEmpty()) continue;

            Node poiNode = new Node(ll);
            poiNode.setKeys(chosenTags);
            commands.add(new AddCommand(ds, poiNode));
            allPlacedPts.add(pt);
            added++;
        }
        return added;
    }

    // ── Context Classification & Discovery Helpers ───────────────────────────

    private static BuildingRole classifyBuildingRole(Map<String, String> tags) {
        if (tags == null || tags.isEmpty()) return BuildingRole.RESIDENTIAL_GENERAL;
        String b = cleanLower(tags.get("building"));
        if (b.isEmpty()) b = cleanLower(tags.get("building:part"));
        if (tags.containsKey("shop") || "marketplace".equals(cleanLower(tags.get("amenity")))) {
            return BuildingRole.COMMERCIAL_PODIUM;
        }
        if (COMMERCIAL_BUILDING_VALUES.contains(b)) return BuildingRole.COMMERCIAL_PODIUM;
        if (OFFICE_BUILDING_VALUES.contains(b)) return BuildingRole.OFFICE_MIXED;
        if (EXCLUDED_BUILDING_VALUES.contains(b)) return BuildingRole.NON_COMMERCIAL_EXCLUDED;
        return BuildingRole.RESIDENTIAL_GENERAL;
    }

    private static boolean isNonCommercialParcel(Way parcelWay) {
        String cn = cleanLower(parcelWay.get("blockfill:class"));
        if (cn.startsWith("10") || cn.startsWith("11") || cn.startsWith("12")
                || cn.startsWith("13") || cn.startsWith("14")) {
            return true;
        }
        String lu = cleanLower(parcelWay.get("landuse"));
        return "industrial".equals(lu) || "quarry".equals(lu) || "military".equals(lu)
                || "cemetery".equals(lu) || "forest".equals(lu) || "farmland".equals(lu);
    }

    private static boolean detectVillageOrOldTownContext(
            Way parcelWay,
            List<BuildingTarget> buildings,
            double parcelAreaM2,
            Set<PoiNameGenerator.Scene> scenes) {
        String cn = cleanLower(parcelWay.get("blockfill:class"));
        if ("0703".equals(cn) || "0704".equals(cn)) return true;
        if (parcelWay.hasKey("historic")) return true;
        String name = parcelWay.get("name") == null ? "" : parcelWay.get("name");
        if (name.contains("城中村") || name.contains("村") || name.contains("老街")
                || name.contains("古镇") || name.contains("历史")) {
            return true;
        }

        List<Double> areas = buildings.stream().map(BuildingTarget::areaM2).sorted().toList();
        double medianArea = areas.get(areas.size() / 2);
        double sumArea = areas.stream().mapToDouble(Double::doubleValue).sum();
        double coverage = sumArea / Math.max(1.0, parcelAreaM2);

        if ((scenes.contains(PoiNameGenerator.Scene.VILLAGE) || scenes.contains(PoiNameGenerator.Scene.OLDTOWN))
                && medianArea < 265.0) {
            return true;
        }
        return buildings.size() >= 8 && medianArea < 215.0 && coverage >= 0.36;
    }

    private static Set<PoiNameGenerator.Scene> resolveParcelScenes(
            Way parcelWay,
            List<BuildingTarget> buildings,
            double parcelAreaM2,
            Set<PoiNameGenerator.Scene> userScenes) {
        // Always respect user's explicit scene selection; only auto-switch if user checked multiple or parcel strongly signals mall
        return new LinkedHashSet<>(userScenes);
    }

    private static List<String> buildWeightedTypePool(List<String> selectedTypes) {
        List<String> pool = new ArrayList<>();
        for (String t : selectedTypes) {
            int w = PoiNameGenerator.streetFrequencyWeight(t);
            for (int i = 0; i < w; i++) {
                pool.add(t);
            }
        }
        return pool.isEmpty() ? List.copyOf(selectedTypes) : pool;
    }

    private static List<BuildingTarget> collectAllBuildingsInBox(
            DataSet ds, List<Way> selectedParcels, LatLonBox box, BlockFillMode.LocalMeters proj) {
        Set<Way> parcelSet = Collections.newSetFromMap(new IdentityHashMap<>());
        parcelSet.addAll(selectedParcels);

        Set<Way> relationMemberWays = Collections.newSetFromMap(new IdentityHashMap<>());
        List<BuildingTarget> targets = new ArrayList<>();

        // 1. Multipolygon building relations (e.g. podium retail with courtyard holes)
        for (Relation rel : ds.getRelations()) {
            if (!rel.isUsable() || !(rel.hasKey("building") || rel.hasKey("building:part"))) continue;
            BuildingTarget bt = buildRelationTarget(rel, box, proj, relationMemberWays);
            if (bt != null) targets.add(bt);
        }

        // 2. Standalone closed building ways
        for (Way w : ds.getWays()) {
            if (!w.isUsable() || !w.isClosed() || w.getNodesCount() < 4) continue;
            if (parcelSet.contains(w) || relationMemberWays.contains(w)) continue;
            if (!(w.hasKey("building") || w.hasKey("building:part"))) continue;
            if (!touchesBox(w, box)) continue;

            List<PoiPlacementGeometry.Point> ring = projectOpenRing(w, proj);
            if (ring.size() < 3) continue;
            Area area = toArea(ring);
            targets.add(new BuildingTarget(
                    w, ring, List.of(), area, polygonArea(ring), classifyBuildingRole(w.getKeys()), w.getKeys()));
        }

        return targets;
    }

    private static List<BuildingTarget> collectSelectedBuildingTargets(
            List<Way> ways, List<Relation> rels, BlockFillMode.LocalMeters proj) {
        Set<Way> relWays = Collections.newSetFromMap(new IdentityHashMap<>());
        List<BuildingTarget> out = new ArrayList<>();
        LatLonBox allBox = new LatLonBox(-90, -180, 90, 180);
        for (Relation r : rels) {
            BuildingTarget bt = buildRelationTarget(r, allBox, proj, relWays);
            if (bt != null) out.add(bt);
        }
        for (Way w : ways) {
            if (relWays.contains(w)) continue;
            List<PoiPlacementGeometry.Point> ring = projectOpenRing(w, proj);
            if (ring.size() < 3) continue;
            out.add(new BuildingTarget(
                    w, ring, List.of(), toArea(ring), polygonArea(ring), classifyBuildingRole(w.getKeys()), w.getKeys()));
        }
        return out;
    }

    private static BuildingTarget buildRelationTarget(
            Relation rel, LatLonBox box, BlockFillMode.LocalMeters proj, Set<Way> recordedMemberWays) {
        List<Way> outers = new ArrayList<>();
        List<Way> inners = new ArrayList<>();
        for (RelationMember m : rel.getMembers()) {
            if (!m.isWay()) continue;
            Way mw = m.getWay();
            if (!mw.isUsable() || !mw.isClosed() || mw.getNodesCount() < 4) continue;
            String role = m.getRole() == null ? "" : m.getRole().trim();
            if ("inner".equals(role)) {
                inners.add(mw);
            } else if (role.isEmpty() || "outer".equals(role)) {
                outers.add(mw);
            }
        }
        if (outers.isEmpty()) return null;
        boolean anyTouches = outers.stream().anyMatch(w -> touchesBox(w, box));
        if (!anyTouches) return null;

        recordedMemberWays.addAll(outers);
        recordedMemberWays.addAll(inners);

        Way primaryOuter = outers.get(0);
        List<PoiPlacementGeometry.Point> outerRing = projectOpenRing(primaryOuter, proj);
        if (outerRing.size() < 3) return null;

        Area netArea = new Area();
        double netAreaM2 = 0.0;
        for (Way ow : outers) {
            List<PoiPlacementGeometry.Point> r = projectOpenRing(ow, proj);
            if (r.size() >= 3) {
                netArea.add(toArea(r));
                netAreaM2 += polygonArea(r);
            }
        }
        List<List<PoiPlacementGeometry.Point>> holeRings = new ArrayList<>();
        for (Way iw : inners) {
            List<PoiPlacementGeometry.Point> hr = projectOpenRing(iw, proj);
            if (hr.size() >= 3) {
                holeRings.add(hr);
                netArea.subtract(toArea(hr));
                netAreaM2 = Math.max(5.0, netAreaM2 - polygonArea(hr));
            }
        }
        return new BuildingTarget(
                rel, outerRing, holeRings, netArea, netAreaM2, classifyBuildingRole(rel.getKeys()), rel.getKeys());
    }

    private static List<List<PoiPlacementGeometry.Point>> collectRoadPolylinesInBox(
            DataSet ds, LatLonBox box, BlockFillMode.LocalMeters proj) {
        List<List<PoiPlacementGeometry.Point>> roads = new ArrayList<>();
        for (Way w : ds.getWays()) {
            if (!w.isUsable() || !w.hasKey("highway") || w.getNodesCount() < 2) continue;
            if (!touchesBox(w, box)) continue;
            List<PoiPlacementGeometry.Point> pts = new ArrayList<>(w.getNodesCount());
            for (Node n : w.getNodes()) {
                if (n.getCoor() != null) {
                    BlockGeometry.Point mp = proj.project(n.getCoor());
                    pts.add(new PoiPlacementGeometry.Point(mp.x(), mp.y()));
                }
            }
            if (pts.size() >= 2) roads.add(pts);
        }
        return roads;
    }

    // ── Pure 2D Geometry Helpers ─────────────────────────────────────────────

    private record LatLonBox(double minLat, double minLon, double maxLat, double maxLon) {}

    private static LatLon findOrigin(List<Way> parcels, List<Way> buildings, List<Relation> rels) {
        for (Way w : parcels) {
            for (Node n : w.getNodes()) if (n.getCoor() != null) return n.getCoor();
        }
        for (Way w : buildings) {
            for (Node n : w.getNodes()) if (n.getCoor() != null) return n.getCoor();
        }
        for (Relation r : rels) {
            for (RelationMember m : r.getMembers()) {
                if (m.isWay()) {
                    for (Node n : m.getWay().getNodes()) if (n.getCoor() != null) return n.getCoor();
                }
            }
        }
        return null;
    }

    private static LatLonBox computeSearchBox(List<Way> ways, double pad) {
        double minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
        for (Way w : ways) {
            for (Node n : w.getNodes()) {
                LatLon c = n.getCoor();
                if (c == null) continue;
                minLat = Math.min(minLat, c.lat());
                maxLat = Math.max(maxLat, c.lat());
                minLon = Math.min(minLon, c.lon());
                maxLon = Math.max(maxLon, c.lon());
            }
        }
        return new LatLonBox(minLat - pad, minLon - pad, maxLat + pad, maxLon + pad);
    }

    private static LatLonBox computeTargetsBox(List<Way> ways, List<Relation> rels, double pad) {
        List<Way> all = new ArrayList<>(ways);
        for (Relation r : rels) {
            for (RelationMember m : r.getMembers()) {
                if (m.isWay()) all.add(m.getWay());
            }
        }
        return computeSearchBox(all, pad);
    }

    private static boolean touchesBox(Way w, LatLonBox box) {
        for (Node n : w.getNodes()) {
            LatLon c = n.getCoor();
            if (c != null && c.lat() >= box.minLat() && c.lat() <= box.maxLat()
                    && c.lon() >= box.minLon() && c.lon() <= box.maxLon()) {
                return true;
            }
        }
        return false;
    }

    private static List<PoiPlacementGeometry.Point> projectOpenRing(Way w, BlockFillMode.LocalMeters proj) {
        List<Node> nodes = w.getNodes();
        int limit = w.isClosed() && nodes.size() > 1 ? nodes.size() - 1 : nodes.size();
        List<PoiPlacementGeometry.Point> pts = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            LatLon c = nodes.get(i).getCoor();
            if (c != null) {
                BlockGeometry.Point mp = proj.project(c);
                pts.add(new PoiPlacementGeometry.Point(mp.x(), mp.y()));
            }
        }
        return pts;
    }

    private static Area buildUnionArea(List<BuildingTarget> targets) {
        if (targets.isEmpty()) return new Area();
        List<Area> list = new ArrayList<>(targets.size());
        for (BuildingTarget t : targets) {
            list.add(new Area(t.footprintArea()));
        }
        while (list.size() > 1) {
            List<Area> next = new ArrayList<>((list.size() + 1) / 2);
            for (int i = 0; i < list.size(); i += 2) {
                if (i + 1 < list.size()) {
                    Area a = list.get(i);
                    a.add(list.get(i + 1));
                    next.add(a);
                } else {
                    next.add(list.get(i));
                }
            }
            list = next;
        }
        return list.get(0);
    }

    private static boolean overlapsMajority(Area buildingArea, Area parcelArea) {
        Rectangle2D bb = buildingArea.getBounds2D();
        if (!parcelArea.intersects(bb)) return false;
        Area inter = new Area(buildingArea);
        inter.intersect(parcelArea);
        if (inter.isEmpty()) return false;
        Rectangle2D ib = inter.getBounds2D();
        return (ib.getWidth() * ib.getHeight()) >= 0.45 * (bb.getWidth() * bb.getHeight());
    }

    private static Area toArea(List<PoiPlacementGeometry.Point> ring) {
        Path2D.Double p = new Path2D.Double();
        for (int i = 0; i < ring.size(); i++) {
            if (i == 0) p.moveTo(ring.get(i).x(), ring.get(i).y());
            else p.lineTo(ring.get(i).x(), ring.get(i).y());
        }
        p.closePath();
        return new Area(p);
    }

    private static double polygonArea(List<PoiPlacementGeometry.Point> ring) {
        double s = 0.0;
        for (int i = 0; i < ring.size(); i++) {
            PoiPlacementGeometry.Point a = ring.get(i);
            PoiPlacementGeometry.Point b = ring.get((i + 1) % ring.size());
            s += a.x() * b.y() - b.x() * a.y();
        }
        return Math.abs(s) * 0.5;
    }

    private static double ringPerimeter(List<PoiPlacementGeometry.Point> ring) {
        double p = 0.0;
        for (int i = 0; i < ring.size(); i++) {
            PoiPlacementGeometry.Point a = ring.get(i);
            PoiPlacementGeometry.Point b = ring.get((i + 1) % ring.size());
            p += Math.hypot(b.x() - a.x(), b.y() - a.y());
        }
        return p;
    }

    private static PoiPlacementGeometry.Point centroid(List<PoiPlacementGeometry.Point> ring) {
        double sx = 0, sy = 0;
        for (PoiPlacementGeometry.Point p : ring) {
            sx += p.x();
            sy += p.y();
        }
        return new PoiPlacementGeometry.Point(sx / ring.size(), sy / ring.size());
    }

    private static double minEdgeDistanceToRing(
            List<PoiPlacementGeometry.Point> bldRing, List<PoiPlacementGeometry.Point> targetRing) {
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < bldRing.size(); i++) {
            PoiPlacementGeometry.Point a = bldRing.get(i);
            PoiPlacementGeometry.Point b = bldRing.get((i + 1) % bldRing.size());
            PoiPlacementGeometry.Point mid = new PoiPlacementGeometry.Point(0.5 * (a.x() + b.x()), 0.5 * (a.y() + b.y()));
            best = Math.min(best, pointToRingDist(a, targetRing));
            best = Math.min(best, pointToRingDist(mid, targetRing));
        }
        return best;
    }

    private static double minEdgeDistanceToPolylines(
            List<PoiPlacementGeometry.Point> bldRing, List<List<PoiPlacementGeometry.Point>> lines) {
        if (lines.isEmpty()) return Double.POSITIVE_INFINITY;
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < bldRing.size(); i++) {
            PoiPlacementGeometry.Point a = bldRing.get(i);
            PoiPlacementGeometry.Point b = bldRing.get((i + 1) % bldRing.size());
            PoiPlacementGeometry.Point mid = new PoiPlacementGeometry.Point(0.5 * (a.x() + b.x()), 0.5 * (a.y() + b.y()));
            best = Math.min(best, minPointDistanceToPolylines(a, lines));
            best = Math.min(best, minPointDistanceToPolylines(mid, lines));
        }
        return best;
    }

    private static double pointToRingDist(PoiPlacementGeometry.Point pt, List<PoiPlacementGeometry.Point> ring) {
        double minSq = Double.POSITIVE_INFINITY;
        for (int i = 0; i < ring.size(); i++) {
            minSq = Math.min(minSq, pointSegDistSq(pt, ring.get(i), ring.get((i + 1) % ring.size())));
        }
        return Math.sqrt(minSq);
    }

    private static double minPointDistanceToPolylines(
            PoiPlacementGeometry.Point pt, List<List<PoiPlacementGeometry.Point>> lines) {
        double minSq = Double.POSITIVE_INFINITY;
        for (List<PoiPlacementGeometry.Point> line : lines) {
            for (int i = 0; i < line.size() - 1; i++) {
                minSq = Math.min(minSq, pointSegDistSq(pt, line.get(i), line.get(i + 1)));
            }
        }
        return Math.sqrt(minSq);
    }

    private static double pointSegDistSq(
            PoiPlacementGeometry.Point p, PoiPlacementGeometry.Point a, PoiPlacementGeometry.Point b) {
        double dx = b.x() - a.x();
        double dy = b.y() - a.y();
        double lenSq = dx * dx + dy * dy;
        double t = lenSq < 1e-12 ? 0.0
                : Math.max(0.0, Math.min(1.0, ((p.x() - a.x()) * dx + (p.y() - a.y()) * dy) / lenSq));
        double ex = a.x() + t * dx - p.x();
        double ey = a.y() + t * dy - p.y();
        return ex * ex + ey * ey;
    }

    private static boolean isClear(
            PoiPlacementGeometry.Point cand, List<PoiPlacementGeometry.Point> existing, double minDist) {
        double minSq = minDist * minDist;
        for (PoiPlacementGeometry.Point q : existing) {
            double dx = cand.x() - q.x();
            double dy = cand.y() - q.y();
            if (dx * dx + dy * dy < minSq) return false;
        }
        return true;
    }

    private static String cleanLower(String v) {
        return v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
    }

    // ── Huaxia Chain Brand Placement (reuses block/facade geometry engine) ───

    /**
     * Plans placement of Huaxia chain brand POIs with automatic 3-tier scope routing:
     * <ul>
     *   <li>{@code COMPLEX}: directly tags selected closed parcel/mall polygons (Way / Relation);</li>
     *   <li>{@code OPERATOR}: writes {@code operator=} onto selected stations/lines/areas (or places office POIs when {@code operatorAsOffice=true});</li>
     *   <li>{@code STOREFRONT}: places storefront POIs on selected nodes, building facades, or retail parcels.</li>
     * </ul>
     */
    public static PlanResult planHuaxiaBrands(
            DataSet ds,
            List<HuaxiaChainPoiGenerator.Brand> brands,
            PlacementStyle style,
            int countPerBuilding,
            long seed) {
        return planHuaxiaBrands(ds, brands, style, countPerBuilding, false, seed);
    }

    public static PlanResult planHuaxiaBrands(
            DataSet ds,
            List<HuaxiaChainPoiGenerator.Brand> brands,
            PlacementStyle style,
            int countPerBuilding,
            boolean operatorAsOffice,
            long seed) {
        if (ds == null) {
            throw new IllegalArgumentException("请先打开可编辑的 OSM 数据图层。");
        }
        if (brands == null || brands.isEmpty()) {
            throw new IllegalArgumentException("请先在列表中选择至少一个华夏品牌/项目/运营商。");
        }

        List<OsmPrimitive> allSelected = ds.getSelected().stream()
                .filter(OsmPrimitive::isUsable)
                .toList();
        if (allSelected.isEmpty()) {
            throw new IllegalArgumentException("请先在地图上选中目标要素（节点、闭合建筑、商业地块或交通线路/站点）。");
        }

        List<HuaxiaChainPoiGenerator.Brand> complexBrands = new ArrayList<>();
        List<HuaxiaChainPoiGenerator.Brand> operatorBrands = new ArrayList<>();
        List<HuaxiaChainPoiGenerator.Brand> storefrontBrands = new ArrayList<>();
        for (HuaxiaChainPoiGenerator.Brand b : brands) {
            if (b.scope() == HuaxiaChainPoiGenerator.PlacementScope.COMPLEX) {
                complexBrands.add(b);
            } else if (b.scope() == HuaxiaChainPoiGenerator.PlacementScope.OPERATOR && !operatorAsOffice) {
                operatorBrands.add(b);
            } else {
                storefrontBrands.add(b);
            }
        }

        List<Command> commands = new ArrayList<>();
        int operatorTagged = 0;
        int complexTagged = 0;
        int taggedNodes = 0;
        int createdPois = 0;
        int activatedBuildings = 0;
        int skippedIncompatible = 0;

        // ── Tier 1: OPERATOR (writes operator= onto any selected station/way/relation without clobbering primary tags)
        if (!operatorBrands.isEmpty()) {
            HuaxiaChainPoiGenerator.Brand op = operatorBrands.get(0);
            commands.add(new ChangePropertyCommand(allSelected, op.makeOperatorTags()));
            operatorTagged = allSelected.size();
        }

        // ── Tier 2: COMPLEX (directly names selected closed parcels / mall buildings / multipolygons)
        if (!complexBrands.isEmpty()) {
            List<OsmPrimitive> areaTargets = new ArrayList<>();
            for (Way w : ds.getSelectedWays()) {
                if (w.isUsable() && w.isClosed() && w.getNodesCount() >= 4) {
                    areaTargets.add(w);
                }
            }
            for (Relation r : ds.getSelectedRelations()) {
                if (r.isUsable() && r.isMultipolygon()) {
                    areaTargets.add(r);
                }
            }
            if (!areaTargets.isEmpty()) {
                int idx = 0;
                for (OsmPrimitive area : areaTargets) {
                    HuaxiaChainPoiGenerator.Brand cx = complexBrands.get(idx % complexBrands.size());
                    idx++;
                    boolean isBuilding = area.hasKey("building") || area.hasKey("building:part");
                    commands.add(new ChangePropertyCommand(List.of(area), cx.makeComplexAreaTags(isBuilding)));
                    complexTagged++;
                }
            } else {
                // Fallback: if user explicitly selected standalone nodes, tag those nodes
                List<Node> selNodes = ds.getSelectedNodes().stream()
                        .filter(n -> n.isUsable() && n.getCoor() != null)
                        .toList();
                int idx = 0;
                for (Node n : selNodes) {
                    HuaxiaChainPoiGenerator.Brand cx = complexBrands.get(idx % complexBrands.size());
                    idx++;
                    commands.add(new ChangePropertyCommand(List.of(n), cx.makeTags(null)));
                    complexTagged++;
                }
            }
        }

        // ── Tier 3: STOREFRONT (or OPERATOR with operatorAsOffice=true)
        if (!storefrontBrands.isEmpty()) {
            List<Node> selectedNodes = ds.getSelectedNodes().stream()
                    .filter(n -> n.isUsable() && n.getCoor() != null)
                    .toList();
            List<Way> selectedClosedWays = ds.getSelectedWays().stream()
                    .filter(w -> w.isUsable() && w.isClosed() && w.getNodesCount() >= 4)
                    .toList();
            List<Relation> selectedBuildingRels = ds.getSelectedRelations().stream()
                    .filter(r -> r.isUsable() && (r.hasKey("building") || r.hasKey("building:part")))
                    .toList();

            List<Way> selectedParcels = selectedClosedWays.stream()
                    .filter(w -> !w.hasKey("building") && !w.hasKey("building:part"))
                    .toList();
            List<Way> selectedBuildingWays = selectedClosedWays.stream()
                    .filter(w -> w.hasKey("building") || w.hasKey("building:part"))
                    .toList();

            PlacementStyle effectiveStyle = style == null ? PlacementStyle.FACADE_INSIDE : style;
            int perBuilding = Math.max(1, Math.min(20, countPerBuilding));
            List<HuaxiaChainPoiGenerator.Brand> pool = new ArrayList<>(storefrontBrands);
            if (pool.size() > 1) {
                Collections.shuffle(pool, new Random(seed));
            }

            int brandCursor = 0;

            for (Node node : selectedNodes) {
                HuaxiaChainPoiGenerator.Brand brand = pool.get(brandCursor % pool.size());
                brandCursor++;
                commands.add(new ChangePropertyCommand(List.of(node), brand.makeTags(null)));
                taggedNodes++;
            }

            if (!selectedParcels.isEmpty() || !selectedBuildingWays.isEmpty() || !selectedBuildingRels.isEmpty()) {
                LatLon origin = findOrigin(selectedParcels, selectedBuildingWays, selectedBuildingRels);
                if (origin == null) {
                    throw new IllegalArgumentException("所选对象包含未定位节点，无法生成品牌 POI。");
                }
                BlockFillMode.LocalMeters proj = new BlockFillMode.LocalMeters(origin.lat(), origin.lon());
                List<PoiPlacementGeometry.Point> allPlacedPts = new ArrayList<>();

                if (!selectedParcels.isEmpty()) {
                    LatLonBox searchBox = computeSearchBox(selectedParcels, 0.0012);
                    List<BuildingTarget> candidateBuildings = collectAllBuildingsInBox(ds, selectedParcels, searchBox, proj);
                    List<List<PoiPlacementGeometry.Point>> nearbyRoads = collectRoadPolylinesInBox(ds, searchBox, proj);
                    Area allBuildingsUnion = buildUnionArea(candidateBuildings);

                    for (int pIdx = 0; pIdx < selectedParcels.size(); pIdx++) {
                        Way parcelWay = selectedParcels.get(pIdx);
                        List<PoiPlacementGeometry.Point> parcelRing = projectOpenRing(parcelWay, proj);
                        if (parcelRing.size() < 3) continue;
                        Area parcelArea = toArea(parcelRing);

                        List<BuildingTarget> insideParcel = new ArrayList<>();
                        for (BuildingTarget bt : candidateBuildings) {
                            PoiPlacementGeometry.Point c = centroid(bt.outerRing());
                            if (parcelArea.contains(c.x(), c.y()) || overlapsMajority(bt.footprintArea(), parcelArea)) {
                                insideParcel.add(bt);
                            }
                        }

                        if (insideParcel.isEmpty()) {
                            int want = Math.max(perBuilding, Math.min(pool.size(), 6));
                            List<PoiPlacementGeometry.Point> pts = PoiPlacementGeometry.scatter(
                                    parcelRing, want, seed ^ (pIdx * 7919L));
                            if (pts.isEmpty()) {
                                pts = List.of(centroid(parcelRing));
                            }
                            for (PoiPlacementGeometry.Point pt : pts) {
                                HuaxiaChainPoiGenerator.Brand brand = pool.get(brandCursor % pool.size());
                                brandCursor++;
                                Node poi = new Node(proj.inverse(new BlockGeometry.Point(pt.x(), pt.y())));
                                poi.putAll(brand.makeTags(null));
                                commands.add(new AddCommand(ds, poi));
                                allPlacedPts.add(pt);
                                createdPois++;
                            }
                            activatedBuildings++;
                            continue;
                        }

                        boolean hasDedicatedCommercial = insideParcel.stream()
                                .anyMatch(b -> b.role() == BuildingRole.COMMERCIAL_PODIUM);
                        for (int bIdx = 0; bIdx < insideParcel.size(); bIdx++) {
                            BuildingTarget bld = insideParcel.get(bIdx);
                            if (bld.role() == BuildingRole.NON_COMMERCIAL_EXCLUDED) {
                                skippedIncompatible++;
                                continue;
                            }
                            if (hasDedicatedCommercial && bld.role() == BuildingRole.RESIDENTIAL_GENERAL) {
                                skippedIncompatible++;
                                continue;
                            }
                            List<PoiPlacementGeometry.Point> slots = placeHuaxiaBuildingSlots(
                                    bld, parcelRing, parcelArea, nearbyRoads, allBuildingsUnion,
                                    allPlacedPts, effectiveStyle, perBuilding,
                                    seed ^ (bIdx * 7919L + pIdx * 104729L));
                            if (slots.isEmpty()) continue;
                            for (PoiPlacementGeometry.Point pt : slots) {
                                HuaxiaChainPoiGenerator.Brand brand = pool.get(brandCursor % pool.size());
                                brandCursor++;
                                Node poi = new Node(proj.inverse(new BlockGeometry.Point(pt.x(), pt.y())));
                                poi.putAll(brand.makeTags(null));
                                commands.add(new AddCommand(ds, poi));
                                allPlacedPts.add(pt);
                                createdPois++;
                            }
                            activatedBuildings++;
                        }
                    }
                }

                if (!selectedBuildingWays.isEmpty() || !selectedBuildingRels.isEmpty()) {
                    List<BuildingTarget> directTargets = collectSelectedBuildingTargets(
                            selectedBuildingWays, selectedBuildingRels, proj);
                    LatLonBox searchBox = computeTargetsBox(selectedBuildingWays, selectedBuildingRels, 0.0008);
                    List<List<PoiPlacementGeometry.Point>> nearbyRoads = collectRoadPolylinesInBox(ds, searchBox, proj);
                    Area allBuildingsUnion = buildUnionArea(directTargets);

                    int targetCount = (directTargets.size() == 1 && pool.size() > 1)
                            ? Math.max(perBuilding, Math.min(pool.size(), 12))
                            : perBuilding;

                    for (int bIdx = 0; bIdx < directTargets.size(); bIdx++) {
                        BuildingTarget bld = directTargets.get(bIdx);
                        List<PoiPlacementGeometry.Point> slots = placeHuaxiaBuildingSlots(
                                bld, List.of(), null, nearbyRoads, allBuildingsUnion,
                                allPlacedPts, effectiveStyle, targetCount,
                                seed ^ (bIdx * 7919L));
                        if (slots.isEmpty()) continue;
                        for (PoiPlacementGeometry.Point pt : slots) {
                            HuaxiaChainPoiGenerator.Brand brand = pool.get(brandCursor % pool.size());
                            brandCursor++;
                            Node poi = new Node(proj.inverse(new BlockGeometry.Point(pt.x(), pt.y())));
                            poi.putAll(brand.makeTags(null));
                            commands.add(new AddCommand(ds, poi));
                            allPlacedPts.add(pt);
                            createdPois++;
                        }
                        activatedBuildings++;
                    }
                }
            }
        }

        if (commands.isEmpty()) {
            throw new IllegalStateException("未在所选范围内找到适合的目标对象，请检查选中要素是否与当前项目层级匹配。");
        }

        int total = operatorTagged + complexTagged + taggedNodes + createdPois;
        List<String> parts = new ArrayList<>();
        if (complexTagged > 0) parts.add("命名 " + complexTagged + " 处商业综合体/地块");
        if (operatorTagged > 0) parts.add("为 " + operatorTagged + " 个对象写入 operator");
        if (taggedNodes > 0) parts.add("为 " + taggedNodes + " 个节点写入门店标签");
        if (createdPois > 0) parts.add("在 " + activatedBuildings + " 处建筑/地块生成 " + createdPois + " 个连锁门店");
        String summary = "已" + String.join("，", parts)
                + (skippedIncompatible > 0 ? "（避开非商业楼 " + skippedIncompatible + " 栋）" : "")
                + "；Ctrl+Z 一次撤销。";

        Command seq = new SequenceCommand("应用华夏品牌/项目：" + total + " 处", commands);
        return new PlanResult(total, activatedBuildings, skippedIncompatible, seq, summary);
    }

    private static List<PoiPlacementGeometry.Point> placeHuaxiaBuildingSlots(
            BuildingTarget bld,
            List<PoiPlacementGeometry.Point> parcelRing,
            Area parcelArea,
            List<List<PoiPlacementGeometry.Point>> nearbyRoads,
            Area allBuildingsUnion,
            List<PoiPlacementGeometry.Point> alreadyPlaced,
            PlacementStyle style,
            int desiredCount,
            long subSeed) {
        int want = Math.max(1, desiredCount);
        List<PoiPlacementGeometry.Point> slots = placeBuildingPoiSlots(
                bld, parcelRing, parcelArea, nearbyRoads, allBuildingsUnion,
                alreadyPlaced, style, Math.min(20, Math.max(2, want * 2)),
                false, false, subSeed);
        if (slots.size() > want) {
            return new ArrayList<>(slots.subList(0, want));
        }
        if (!slots.isEmpty()) {
            return slots;
        }
        // Fallback for very small footprints: interior scatter or centroid (never building corner node!)
        List<PoiPlacementGeometry.Point> fallback = PoiPlacementGeometry.scatter(bld.outerRing(), want, subSeed);
        if (!fallback.isEmpty()) {
            return new ArrayList<>(fallback.subList(0, Math.min(want, fallback.size())));
        }
        PoiPlacementGeometry.Point c = centroid(bld.outerRing());
        return List.of(c);
    }
}
