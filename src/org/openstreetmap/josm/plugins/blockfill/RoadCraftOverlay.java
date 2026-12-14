package org.openstreetmap.josm.plugins.blockfill;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.util.List;
import javax.swing.Timer;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DataSelectionListener;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.event.SelectionEventManager;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.layer.MapViewPaintable;
import org.openstreetmap.josm.tools.Logging;

/**
 * Live map preview overlay for the OFMP-inspired Road Workshop ({@code 道路工坊}).
 * Works seamlessly while the user stays in JOSM's standard Select mode ({@code S}):
 * selecting a road centerline, junction node, or closed superblock immediately previews the generated topology.
 */
final class RoadCraftOverlay implements MapViewPaintable {
    private final BlockFillPanel panel;
    private final Timer debounce;
    private final DataSelectionListener selectionListener;
    private boolean attached;
    private boolean committing;
    private RoadCraftEngine.PreviewPlan currentPlan;

    RoadCraftOverlay(BlockFillPanel panel) {
        this.panel = panel;
        this.debounce = new Timer(120, e -> refreshPreview(true));
        this.debounce.setRepeats(false);
        this.selectionListener = event -> {
            if (!committing && panel.isRoadWorkshopActive() && panel.roadAutoPreview()) {
                debounce.restart();
            }
        };
    }

    void setOverlayActive(boolean active) {
        if (active == attached) {
            if (active && panel.roadAutoPreview()) debounce.restart();
            return;
        }
        attached = active;
        if (active) {
            if (MainApplication.getMap() != null) {
                MainApplication.getMap().mapView.addTemporaryLayer(this);
            }
            SelectionEventManager.getInstance().addSelectionListener(selectionListener);
            if (panel.roadAutoPreview()) debounce.restart();
        } else {
            debounce.stop();
            currentPlan = null;
            try {
                SelectionEventManager.getInstance().removeSelectionListener(selectionListener);
            } catch (RuntimeException ignored) {}
            if (MainApplication.getMap() != null) {
                MainApplication.getMap().mapView.removeTemporaryLayer(this);
                MainApplication.getMap().mapView.repaint();
            }
        }
    }

    void parametersChanged() {
        if (attached && panel.roadAutoPreview()) {
            debounce.restart();
        } else if (attached) {
            currentPlan = null;
            repaint();
        }
    }

    void refreshPreview(boolean silentWhenNothingSelected) {
        debounce.stop();
        if (MainApplication.getLayerManager() == null) return;
        DataSet ds = MainApplication.getLayerManager().getEditDataSet();
        if (ds == null) {
            currentPlan = null;
            panel.roadMessage("请先打开可编辑的 OSM 图层。");
            repaint();
            return;
        }
        if (silentWhenNothingSelected && ds.getSelected().isEmpty()) {
            currentPlan = null;
            panel.roadMessage(panel.selectedRoadTool().hint());
            repaint();
            return;
        }
        try {
            currentPlan = panel.computeRoadPlan(ds);
            panel.roadMessage(currentPlan.summary() + " · 点击“生成道路拓扑”应用（Ctrl+Z 撤销）");
        } catch (RuntimeException ex) {
            currentPlan = null;
            panel.roadMessage(ex.getMessage());
        }
        repaint();
    }

    void executeCommit() {
        if (MainApplication.getLayerManager() == null) return;
        DataSet ds = MainApplication.getLayerManager().getEditDataSet();
        if (ds == null || !BlockFillPanel.hasEditableLayer()) {
            panel.roadMessage("请先切换到可编辑的 OSM 数据图层。");
            return;
        }
        try {
            RoadCraftEngine.PreviewPlan plan = currentPlan != null ? currentPlan : panel.computeRoadPlan(ds);
            if (plan == null || plan.isEmpty()) {
                panel.roadMessage("当前无有效道路预览可生成，请先选择目标要素。");
                return;
            }
            SequenceCommand cmd = plan.committer().buildCommand();
            committing = true;
            try {
                UndoRedoHandler.getInstance().add(cmd);
            } finally {
                committing = false;
            }
            currentPlan = null;
            panel.roadMessage("已完成：" + cmd.getDescriptionText() + " · 按 Ctrl+Z 可一次撤销。");
            repaint();
        } catch (RuntimeException ex) {
            Logging.error(ex);
            panel.roadMessage("生成失败：" + ex.getMessage());
        }
    }

    void destroy() {
        setOverlayActive(false);
    }

    private static void repaint() {
        if (MainApplication.getMap() != null) {
            MainApplication.getMap().mapView.repaint();
        }
    }

    @Override
    public void paint(Graphics2D graphics, MapView mv, Bounds bounds) {
        RoadCraftEngine.PreviewPlan plan = currentPlan;
        if (!attached || plan == null || plan.projection() == null) return;

        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            BlockFillMode.LocalMeters m = plan.projection();

            // 1. Traffic islands / areas
            for (RoadCraftGeometry.GeneratedArea area : plan.areas()) {
                List<RoadCraftGeometry.Point> ring = area.ring();
                if (ring.size() < 3) continue;
                Path2D.Double p = new Path2D.Double();
                for (int i = 0; i < ring.size(); i++) {
                    Point px = mv.getPoint(m.inverse(new BlockGeometry.Point(ring.get(i).x(), ring.get(i).y())));
                    if (i == 0) p.moveTo(px.x, px.y);
                    else p.lineTo(px.x, px.y);
                }
                p.closePath();
                g.setColor(new Color(74, 178, 108, 90));
                g.fill(p);
                g.setStroke(new BasicStroke(1.8f));
                g.setColor(new Color(32, 134, 68, 220));
                g.draw(p);
            }

            // 2. Generated ways + directional oneway arrows
            for (RoadCraftGeometry.GeneratedWay gw : plan.ways()) {
                List<RoadCraftGeometry.Point> pts = gw.points();
                if (pts.size() < 2) continue;
                Path2D.Double path = new Path2D.Double();
                for (int i = 0; i < pts.size(); i++) {
                    Point px = mv.getPoint(m.inverse(new BlockGeometry.Point(pts.get(i).x(), pts.get(i).y())));
                    if (i == 0) path.moveTo(px.x, px.y);
                    else path.lineTo(px.x, px.y);
                }
                if (gw.closed()) path.closePath();

                Color lineColor = colorForRole(gw.role());
                // Soft outer halo for contrast over satellite/map styles
                g.setStroke(new BasicStroke(5.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(new Color(255, 255, 255, 135));
                g.draw(path);

                boolean dashed = gw.role().startsWith("slow");
                g.setStroke(dashed
                        ? new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[]{6f, 5f}, 0f)
                        : new BasicStroke(2.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(lineColor);
                g.draw(path);

                if ("yes".equals(gw.tags().get("oneway"))) {
                    paintDirectionArrows(g, mv, m, pts, gw.closed(), lineColor.darker());
                }
            }

            // 3. Shared topological contact / snap nodes
            for (RoadCraftGeometry.Point dot : plan.junctionDots()) {
                Point px = mv.getPoint(m.inverse(new BlockGeometry.Point(dot.x(), dot.y())));
                g.setColor(Color.WHITE);
                g.fillOval(px.x - 5, px.y - 5, 10, 10);
                g.setColor(new Color(224, 92, 42, 235));
                g.fillOval(px.x - 3, px.y - 3, 6, 6);
            }
        } finally {
            g.dispose();
        }
    }

    private static Color colorForRole(String role) {
        if (role == null) return new Color(45, 125, 220, 230);
        if (role.startsWith("main")) return new Color(42, 118, 224, 235);
        if (role.startsWith("frontage")) return new Color(226, 132, 38, 230);
        if (role.startsWith("slow")) return new Color(48, 168, 112, 225);
        if (role.startsWith("slip")) return new Color(228, 106, 44, 238);
        if (role.startsWith("roundabout")) return new Color(36, 154, 108, 240);
        if (role.startsWith("flare")) return new Color(56, 134, 218, 232);
        if (role.startsWith("subblock")) return new Color(138, 88, 206, 230);
        return new Color(45, 125, 220, 230);
    }

    private static void paintDirectionArrows(
            Graphics2D g, MapView mv, BlockFillMode.LocalMeters m,
            List<RoadCraftGeometry.Point> pts, boolean closed, Color color) {
        int totalSegs = closed ? pts.size() : pts.size() - 1;
        if (totalSegs <= 0) return;
        int step = Math.max(1, totalSegs / 3);
        g.setColor(color);
        g.setStroke(new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int i = step / 2; i < totalSegs; i += step) {
            RoadCraftGeometry.Point a = pts.get(i);
            RoadCraftGeometry.Point b = pts.get((i + 1) % pts.size());
            Point pa = mv.getPoint(m.inverse(new BlockGeometry.Point(a.x(), a.y())));
            Point pb = mv.getPoint(m.inverse(new BlockGeometry.Point(b.x(), b.y())));
            double dx = pb.x - pa.x, dy = pb.y - pa.y;
            double len = Math.hypot(dx, dy);
            if (len < 14) continue;
            double mx = (pa.x + pb.x) * 0.5, my = (pa.y + pb.y) * 0.5;
            double ux = dx / len, uy = dy / len;
            double wing = 6.0;
            int x1 = (int) Math.round(mx - ux * wing - uy * wing * 0.65);
            int y1 = (int) Math.round(my - uy * wing + ux * wing * 0.65);
            int x2 = (int) Math.round(mx - ux * wing + uy * wing * 0.65);
            int y2 = (int) Math.round(my - uy * wing - ux * wing * 0.65);
            int xm = (int) Math.round(mx + ux * 2);
            int ym = (int) Math.round(my + uy * 2);
            g.drawLine(x1, y1, xm, ym);
            g.drawLine(x2, y2, xm, ym);
        }
    }
}
