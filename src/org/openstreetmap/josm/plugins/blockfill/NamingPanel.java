package org.openstreetmap.josm.plugins.blockfill;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.Scrollable;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;

/**
 * Modernized OGF fictional parcel naming studio panel.
 * Preview and candidate selection never mutate the OSM DataSet until parcel creation.
 */
public final class NamingPanel extends JPanel {
    final JCheckBox enabled = new JCheckBox("启用架空地图自动命名（OGF）", false);
    final JTextField city = new JTextField();
    final JTextField district = new JTextField();
    final JTextField road = new JTextField();
    final JTextField developer = new JTextField();
    final JComboBox<String> level = new JComboBox<>();
    String[] levelKeys = new String[0];
    final DefaultListModel<String> candidates = new DefaultListModel<>();
    final JList<String> list = new JList<>(candidates);
    final JTextField selectedName = new JTextField();
    final JButton refresh = new JButton("换一批候选名");
    final JLabel state = new JLabel("名称功能：未启用 · 生成地块时不附加 name");

    private final PlaceNameGenerator generator = new PlaceNameGenerator();
    private final List<JComponent> controls = new ArrayList<>();
    private PlaceNameGenerator.Kind kind = PlaceNameGenerator.Kind.OTHER;
    private boolean updating;
    private String armedName;
    private boolean nameSkipped;
    private Runnable changed = () -> {};

    public NamingPanel() {
        super(new BorderLayout(0, 0));

        FormPanel stack = new FormPanel();
        stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
        stack.setBorder(new EmptyBorder(8, 8, 8, 8));

        // Card 1: Context fields
        JPanel contextCard = createCard("行政区划与开发语境");
        int row = 0;
        enabled.setFont(enabled.getFont().deriveFont(Font.BOLD, 12f));
        addFullRow(contextCard, row++, enabled);
        JLabel intro = description(230);
        addFullRow(contextCard, row++, intro);
        addLabeledRow(contextCard, row++, "所属城市 *", city);
        addLabeledRow(contextCard, row++, "所属区县 *", district);
        addLabeledRow(contextCard, row++, "临街路名（可空）", road);
        addLabeledRow(contextCard, row++, "房企/品牌（可空）", developer);
        addLabeledRow(contextCard, row++, "业态档次风格", level);
        stack.add(contextCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 2: Candidate pool & active next name
        JPanel poolCard = createCard("候选名称池（点选切换 / 可直接编辑）");
        row = 0;
        refresh.setFocusPainted(false);
        refresh.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        addFullRow(poolCard, row++, refresh);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setVisibleRowCount(6);
        list.setFixedCellHeight(23);
        JScrollPane listScroll = new JScrollPane(list);
        listScroll.setPreferredSize(new Dimension(220, 142));
        addFullRow(poolCard, row++, listScroll);
        addLabeledRow(poolCard, row++, "下一块名称", selectedName);
        stack.add(poolCard);

        JPanel northWrap = new JPanel(new BorderLayout());
        northWrap.add(stack, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(
                northWrap,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.CENTER);

        // Clean status footer banner
        JPanel footer = new JPanel(new BorderLayout(4, 0));
        Color panelBg = UIManager.getColor("Panel.background");
        boolean dark = panelBg != null && (panelBg.getRed() + panelBg.getGreen() + panelBg.getBlue()) < 360;
        Color sep = UIManager.getColor("Component.borderColor");
        if (sep == null) sep = new Color(205, 212, 222);
        footer.setBackground(dark ? new Color(44, 49, 58) : new Color(244, 247, 252));
        footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, sep),
                new EmptyBorder(5, 8, 5, 8)));
        state.setFont(state.getFont().deriveFont(11.5f));
        footer.add(state, BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);

        Collections.addAll(controls, city, district, road, developer, level, refresh, list, selectedName);
        enabled.addActionListener(e -> {
            clearSelection();
            updateEnabled();
            refreshCandidatesIfReady();
        });

        enabled.setToolTipText("勾选后将在绘制时给新地块同步生成架空名称；默认关闭。");
        state.setToolTipText("填写城市和区县后自动生成候选并默认使用第一条；点选或编辑即可指定下一块名称。");
        developer.setToolTipText("开发商/品牌仅用于新建商品房、常规商业和商务办公；老社区和村寨风格不加品牌前缀。");
        refresh.setToolTipText("按当前城市、区县、道路、开发商和命名风格重新摇出一批候选名。");
        selectedName.setToolTipText("留空时每块自动随机取名；输入或选中的内容会立即作为下一块名称。");

        DocumentListener contextListener = new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { invalidateContext(); }
            @Override public void removeUpdate(DocumentEvent e) { invalidateContext(); }
            @Override public void changedUpdate(DocumentEvent e) { invalidateContext(); }
        };
        city.getDocument().addDocumentListener(contextListener);
        district.getDocument().addDocumentListener(contextListener);
        road.getDocument().addDocumentListener(contextListener);
        developer.getDocument().addDocumentListener(contextListener);
        level.addActionListener(e -> { if (!updating) invalidateContext(); });
        selectedName.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { applyName(); }
            @Override public void removeUpdate(DocumentEvent e) { applyName(); }
            @Override public void changedUpdate(DocumentEvent e) { applyName(); }
        });
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && list.getSelectedValue() != null) {
                selectedName.setText(list.getSelectedValue());
            }
        });
        refresh.addActionListener(e -> generateCandidates());
        updateEnabled();
        clearSelection();
    }

    private static JPanel createCard(String title) {
        JPanel card = new JPanel(new GridBagLayout());
        Color borderCol = UIManager.getColor("Component.borderColor");
        if (borderCol == null) borderCol = new Color(205, 212, 222);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder(
                        BorderFactory.createLineBorder(borderCol, 1, true),
                        " " + title + " "),
                new EmptyBorder(4, 6, 6, 6)));
        return card;
    }

    private static void addLabeledRow(JPanel card, int row, String label, JComponent comp) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridy = row;
        g.gridx = 0;
        g.weightx = 0.40;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.anchor = GridBagConstraints.LINE_START;
        g.insets = new Insets(3, 2, 3, 6);
        JLabel lbl = new JLabel(label);
        card.add(lbl, g);

        g.gridx = 1;
        g.weightx = 0.60;
        g.insets = new Insets(3, 2, 3, 2);
        card.add(comp, g);
    }

    private static void addFullRow(JPanel card, int row, JComponent comp) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridy = row;
        g.gridx = 0;
        g.gridwidth = 2;
        g.weightx = 1.0;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.anchor = GridBagConstraints.LINE_START;
        g.insets = new Insets(3, 2, 3, 2);
        card.add(comp, g);
    }

    private static final class FormPanel extends JPanel implements Scrollable {
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) { return 16; }
        @Override public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) { return 64; }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private static JLabel description(int width) {
        JLabel label = new JLabel(descriptionHtml(width)) {
            @Override
            public void setBounds(int x, int y, int w, int h) {
                super.setBounds(x, y, w, h);
                if (w > 60) {
                    String text = descriptionHtml(w - 4);
                    if (!text.equals(getText())) super.setText(text);
                }
            }
        };
        label.setForeground(new Color(0x68, 0x72, 0x80));
        label.setFont(label.getFont().deriveFont(11f));
        return label;
    }

    private static String descriptionHtml(int width) {
        int css = Math.max(90, width * 3 / 4);
        return "<html><body style='width:" + css + "px'>填写必填的「城市」「区县」及可选路名/房企后自动生成 12 个架空地名候选；每次落图后自动轮换下一条，不会与图层现有名称重复。</body></html>";
    }

    void onChanged(Runnable action) { changed = action; }

    void setKind(PlaceNameGenerator.Kind value) {
        if (value == kind) return;
        kind = value;
        updating = true;
        level.removeAllItems();
        if (value == PlaceNameGenerator.Kind.RESIDENTIAL) {
            fillLevels(
                    new String[]{"城中村 / 村落", "老社区 / 单位家属院", "刚需住宅", "改善住宅", "高端住宅 / 豪宅"},
                    new String[]{"URBAN_VILLAGE", "OLD_HOUSING", "FIRST_HOME", "IMPROVEMENT", "LUXURY"});
            level.setSelectedIndex(3);
        } else if (value == PlaceNameGenerator.Kind.COMMERCIAL) {
            fillLevels(
                    new String[]{"社区商业", "中端购物中心", "高端商业", "奢侈品牌主导商场"},
                    new String[]{"COMMUNITY", "MIDRANGE", "PREMIUM", "LUXURY"});
            level.setSelectedIndex(1);
        } else if (value == PlaceNameGenerator.Kind.BUSINESS) {
            fillLevels(
                    new String[]{"商务办公楼", "商务中心 / 写字楼群", "高端商务楼宇", "企业总部 / 商务园区"},
                    new String[]{"OFFICE", "BUSINESS_CENTER", "PREMIUM_OFFICE", "HQ_CAMPUS"});
            level.setSelectedIndex(1);
        } else {
            level.addItem("仅住宅 / 商业 / 商务适用");
        }
        updating = false;
        invalidateContext();
        updateEnabled();
    }

    private void invalidateContext() {
        if (updating) return;
        clearSelection();
        changed.run();
        refreshCandidatesIfReady();
    }

    private void refreshCandidatesIfReady() {
        if (!active()) return;
        if (city.getText().isBlank() || district.getText().isBlank()) {
            state.setText("名称功能：已启用 · 填写城市和区县后自动生成候选");
            return;
        }
        generateCandidates();
    }

    private void clearSelection() {
        armedName = null;
        candidates.clear();
        selectedName.setText("");
        if (kind == PlaceNameGenerator.Kind.OTHER) state.setText("名称功能：不可用 · 当前用地类别不附加小区/广场名");
        else if (!enabled.isSelected()) state.setText("名称功能：未启用 · 生成地块时不附加 name");
        else state.setText("名称功能：已启用 · 将按城市、区县等信息自动生成候选");
    }

    private void updateEnabled() {
        for (JComponent c : controls) c.setEnabled(enabled.isSelected() && kind != PlaceNameGenerator.Kind.OTHER);
        enabled.setEnabled(kind != PlaceNameGenerator.Kind.OTHER);
    }

    boolean active() {
        return enabled.isSelected() && kind != PlaceNameGenerator.Kind.OTHER;
    }

    private void fillLevels(String[] labels, String[] keys) {
        levelKeys = keys;
        for (String label : labels) level.addItem(label);
    }

    private String levelKey() {
        int i = Math.max(0, level.getSelectedIndex());
        return levelKeys[i];
    }

    Collection<String> existingNames() {
        var data = MainApplication.getLayerManager().getEditDataSet();
        Set<String> result = new HashSet<>();
        if (data != null) {
            for (OsmPrimitive p : data.allPrimitives()) {
                if (!p.isDeleted()) {
                    if (p.get("name") != null) result.add(p.get("name"));
                    if (p.get("name:zh") != null) result.add(p.get("name:zh"));
                }
            }
        }
        return result;
    }

    boolean generateCandidates() {
        try {
            List<String> batch = generator.candidates(
                    kind, city.getText(), district.getText(), road.getText(), levelKey(), developer.getText(), 12, existingNames());
            clearSelection();
            for (String name : batch) candidates.addElement(name);
            if (!candidates.isEmpty()) list.setSelectedIndex(0);
            state.setText(candidates.isEmpty() ? "没有可用的候选名称，将自动随机命名" : "已生成 " + candidates.size() + " 个候选 · 下一块：" + candidates.get(0));
            return true;
        } catch (RuntimeException ex) {
            state.setText(ex.getMessage());
            return false;
        }
    }

    private void applyName() {
        String text = selectedName.getText().trim();
        armedName = text.isEmpty() ? null : text;
        if (armedName != null) state.setText("下一块将使用：" + armedName);
        else if (kind != PlaceNameGenerator.Kind.OTHER && enabled.isSelected()) state.setText("名称功能：已启用 · 下一块将自动随机命名");
        changed.run();
    }

    String nameForCreation(Collection<String> existing) {
        nameSkipped = false;
        if (!active()) return null;
        if (armedName != null) {
            String key = PlaceNameGenerator.normalize(armedName);
            for (String s : existing) {
                if (s != null && PlaceNameGenerator.normalize(s).equals(key)) {
                    throw new IllegalArgumentException("已存在同名对象，请选择或编辑另一个名称。");
                }
            }
            return armedName;
        }
        if (city.getText().isBlank() || district.getText().isBlank()) {
            nameSkipped = true;
            return null;
        }
        return generator.next(kind, city.getText(), district.getText(), road.getText(), levelKey(), developer.getText(), existing);
    }

    boolean consumeNameSkippedWarning() {
        boolean skipped = nameSkipped;
        nameSkipped = false;
        return skipped;
    }

    void creationSucceeded(String name) {
        if (name == null) return;
        generator.markUsed(name);
        if (generateCandidates() && !candidates.isEmpty()) state.setText("已使用：" + name + " · 下一块：" + candidates.get(0));
        else state.setText("已使用：" + name + " · 下一块将自动随机命名");
    }
}
