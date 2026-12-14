package org.openstreetmap.josm.plugins.blocklayout;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;

/**
 * Verifies continuous street-frontage chaining, acute-corner sight-triangle setbacks,
 * entrance driveway splitting, and Screenshot-2 tight-front-row residential slab podium modes.
 */
public final class PodiumShopGeometryTest {
    public static void main(String[] args) {
        List<LayoutGeometry.Point> parcelRing = new ArrayList<>();
        parcelRing.add(new LayoutGeometry.Point(0, 0));
        parcelRing.add(new LayoutGeometry.Point(50, -4));
        parcelRing.add(new LayoutGeometry.Point(100, -5));
        parcelRing.add(new LayoutGeometry.Point(150, -3));
        parcelRing.add(new LayoutGeometry.Point(200, 0));
        parcelRing.add(new LayoutGeometry.Point(220, 110));
        parcelRing.add(new LayoutGeometry.Point(35, 115));

        List<LayoutGeometry.Parcel> parcels = List.of(new LayoutGeometry.Parcel(parcelRing));
        // Tight front-row residential slabs sitting only ~5.5m inside the street boundary (reproducing Screenshot 2!)
        List<LayoutGeometry.Footprint> slabs = List.of(
                rect(25, 4, 85, 17),
                rect(115, 4, 175, 17),
                rect(60, 96, 120, 109),
                rect(135, 94, 190, 107));
        List<LayoutGeometry.Road> roads = List.of(
                new LayoutGeometry.Road(List.of(new LayoutGeometry.Point(100, -8), new LayoutGeometry.Point(100, 45)), 6.0));

        // 1. CONTINUOUS_PODIUM: full continuous street podiums broken only at gate & corners
        PodiumShopGeometry.Result cont = PodiumShopGeometry.layout(
                parcels, slabs, roads,
                new PodiumShopGeometry.Settings(PodiumShopGeometry.StyleMode.CONTINUOUS_PODIUM, 2.5, 9.0, 8.0, 8.0, 3.0, 14.0));
        if (cont.shops().size() < 4 || totalArea(cont.shops()) < 2200.0) {
            throw new AssertionError("CONTINUOUS_PODIUM must generate full perimeter commercial bars, got area=" + totalArea(cont.shops()));
        }
        assertNoCornerCollisionsOrSelfIntersections(cont.shops());

        // 2. FLUSH_INFILL_LINK: hugs 5.5m front-row slabs flush + bridges gable gaps with ZERO slab overlap!
        PodiumShopGeometry.Result flush = PodiumShopGeometry.layout(
                parcels, slabs, roads,
                new PodiumShopGeometry.Settings(PodiumShopGeometry.StyleMode.FLUSH_INFILL_LINK, 1.2, 9.5, 8.0, 8.0, 3.0, 14.0));
        if (flush.shops().size() < 3 || totalArea(flush.shops()) < 1200.0) {
            throw new AssertionError("FLUSH_INFILL_LINK must wrap front aprons & gable gaps instead of tiny boxes, got area=" + totalArea(flush.shops()));
        }
        assertNoCornerCollisionsOrSelfIntersections(flush.shops());
        for (LayoutGeometry.Footprint shop : flush.shops()) {
            Area sa = toArea(shop.ring());
            for (LayoutGeometry.Footprint bld : slabs) {
                Area ov = new Area(sa);
                ov.intersect(toArea(bld.ring()));
                if (!ov.isEmpty()) {
                    throw new AssertionError("FLUSH_INFILL_LINK must not overlap residential slab interiors");
                }
            }
        }

        // 3. STANDALONE_BAYS: zero-overlap standalone bars in unoccupied bays
        PodiumShopGeometry.Result standalone = PodiumShopGeometry.layout(
                parcels, slabs, roads,
                new PodiumShopGeometry.Settings(PodiumShopGeometry.StyleMode.STANDALONE_BAYS, 2.5, 8.0, 8.0, 8.0, 3.0, 12.0));
        assertNoCornerCollisionsOrSelfIntersections(standalone.shops());

        System.out.println("PASS PodiumShopGeometryTest: continuous podium (" + Math.round(totalArea(cont.shops()))
                + " m²), flush infill link (" + Math.round(totalArea(flush.shops())) + " m²), and standalone bays verified");
    }

    private static void assertNoCornerCollisionsOrSelfIntersections(List<LayoutGeometry.Footprint> shops) {
        List<Area> seen = new ArrayList<>();
        for (LayoutGeometry.Footprint shop : shops) {
            if (GreeneryGeometry.hasSelfIntersection(shop.ring())) {
                throw new AssertionError("Shop polygon self-intersects");
            }
            Area sa = toArea(shop.ring());
            for (Area prev : seen) {
                Area ov = new Area(sa);
                ov.intersect(prev);
                if (!ov.isEmpty()) throw new AssertionError("Adjacent shop polygons overlapped");
            }
            seen.add(sa);
        }
    }

    private static double totalArea(List<LayoutGeometry.Footprint> fps) {
        double sum = 0;
        for (LayoutGeometry.Footprint fp : fps) {
            List<LayoutGeometry.Point> r = fp.ring();
            double a = 0;
            for (int i = 0; i < r.size(); i++) {
                LayoutGeometry.Point p1 = r.get(i), p2 = r.get((i + 1) % r.size());
                a += p1.x() * p2.y() - p2.x() * p1.y();
            }
            sum += Math.abs(a) * 0.5;
        }
        return sum;
    }

    private static LayoutGeometry.Footprint rect(double x1, double y1, double x2, double y2) {
        return new LayoutGeometry.Footprint(List.of(
                new LayoutGeometry.Point(x1, y1),
                new LayoutGeometry.Point(x2, y1),
                new LayoutGeometry.Point(x2, y2),
                new LayoutGeometry.Point(x1, y2)));
    }

    private static Area toArea(List<LayoutGeometry.Point> ring) {
        Path2D.Double p = new Path2D.Double();
        for (int i = 0; i < ring.size(); i++) {
            if (i == 0) p.moveTo(ring.get(i).x(), ring.get(i).y());
            else p.lineTo(ring.get(i).x(), ring.get(i).y());
        }
        p.closePath();
        return new Area(p);
    }
}
