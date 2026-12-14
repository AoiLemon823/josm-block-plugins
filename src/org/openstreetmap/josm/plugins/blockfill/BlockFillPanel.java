package org.openstreetmap.josm.plugins.blockfill;

import java.awt.AWTEvent;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.awt.event.KeyEvent;
import java.awt.event.MouseWheelEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.dialogs.ToggleDialog;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.layer.LayerManager;
import org.openstreetmap.josm.gui.layer.MainLayerManager;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Logging;

/**
 * Modernized Regulatory Detailed Planning &amp; OFMP Road Craft Studio ({@code 控规路网与街区工作台}).
 */
public final class BlockFillPanel extends ToggleDialog {
    // ── Tab 0: Land-use Block Fill controls ──────────────────────────────────
    final JComboBox<LanduseCatalog.Entry> category;
    final JComboBox<String> output = new JComboBox<>(new String[]{"OSM 常用标签（推荐）", "本地研究（保存中国分类 CN-2023）"});
    final JSpinner inset = new JSpinner(new SpinnerNumberModel(5.0, 0.0, 100.0, 1.0));
    final JCheckBox chamferEnabled = new JCheckBox("路口（highway 交点）自动切角", false);
    final JSpinner chamfer = new JSpinner(new SpinnerNumberModel(6.0, 0.0, 50.0, 1.0));
    final JCheckBox minorRoads = new JCheckBox("纳入服务道路、步行街参与围合", false);
    final JCheckBox selectedOnly = new JCheckBox("仅使用当前选中的道路围合", false);
    private final Map<String, AccentCardButton> quickClassButtons = new LinkedHashMap<>();

    // ── Tab 1: OFMP Road Workshop controls (道路工坊) ────────────────────────
    final Map<RoadCraftEngine.Tool, AccentCardButton> roadToolButtons = new EnumMap<>(RoadCraftEngine.Tool.class);
    final JLabel roadToolHint = new JLabel();
    private RoadCraftEngine.Tool activeRoadTool = RoadCraftEngine.Tool.COMPOUND;
    private final CardLayout roadCardLayout = new CardLayout();
    private final JPanel roadToolParamDeck = new JPanel(roadCardLayout) {
        @Override
        public Dimension getPreferredSize() {
            for (Component comp : getComponents()) {
                if (comp.isVisible()) {
                    Dimension d = comp.getPreferredSize();
                    Insets ins = getInsets();
                    return new Dimension(d.width + ins.left + ins.right, d.height + ins.top + ins.bottom);
                }
            }
            return super.getPreferredSize();
        }
    };

    // 1a. Compound Road controls
    final JComboBox<String> compoundPreset = new JComboBox<>(new String[]{
            "主辅分离城市主干道",
            "双向分幅快速路",
            "林荫慢行景观大道",
            "自定义横断面"
    });
    final JCheckBox compDualMain = new JCheckBox("展开双幅对向主车行道", true);
    final JSpinner compMainOffset = new JSpinner(new SpinnerNumberModel(6.5, 1.5, 40.0, 0.5));
    final JCheckBox compRightFrontage = new JCheckBox("右侧单向辅路", true);
    final JCheckBox compLeftFrontage = new JCheckBox("左侧单向辅路", true);
    final JSpinner compFrontageOffset = new JSpinner(new SpinnerNumberModel(14.5, 3.0, 60.0, 0.5));
    final JComboBox<String> compFrontageHw = new JComboBox<>(new String[]{"service", "secondary", "tertiary", "residential"});
    final JCheckBox compRightSlow = new JCheckBox("右侧慢行道", false);
    final JCheckBox compLeftSlow = new JCheckBox("左侧慢行道", false);
    final JSpinner compSlowOffset = new JSpinner(new SpinnerNumberModel(19.5, 3.0, 80.0, 0.5));
    final JComboBox<String> compSlowHw = new JComboBox<>(new String[]{"cycleway", "footway"});
    final JCheckBox compDeleteCenter = new JCheckBox("生成后自动删除原单线中心线", true);
    final JCheckBox compRightHand = new JCheckBox("右侧通行车流方向（oneway）", true);

    // 1b. Slip-Lane controls
    final JSpinner slipSetback = new JSpinner(new SpinnerNumberModel(22.0, 8.0, 120.0, 1.0));
    final JCheckBox slipWithIsland = new JCheckBox("同步生成三角渠化导流安全岛", true);
    final JSpinner slipIslandClearance = new JSpinner(new SpinnerNumberModel(3.0, 1.5, 15.0, 0.5));
    final JCheckBox slipRightHand = new JCheckBox("右侧通行右转方向", true);

    // 1c. Roundabout controls
    final JSpinner rbtRadius = new JSpinner(new SpinnerNumberModel(20.0, 5.0, 120.0, 1.0));
    final JCheckBox rbtFlare = new JCheckBox("启用 Y 型进出分流喇叭口引道", true);
    final JSpinner rbtFlareLen = new JSpinner(new SpinnerNumberModel(26.0, 8.0, 100.0, 1.0));
    final JCheckBox rbtRightHand = new JCheckBox("右侧通行（逆时针环流）", true);

    // 1d. Subblock Grid controls
    final JSpinner subSpacingU = new JSpinner(new SpinnerNumberModel(120.0, 30.0, 500.0, 5.0));
    final JSpinner subSpacingV = new JSpinner(new SpinnerNumberModel(100.0, 30.0, 500.0, 5.0));
    final JComboBox<String> subHighway = new JComboBox<>(new String[]{"residential", "living_street", "service", "unclassified"});
    final JCheckBox subSnapOuter = new JCheckBox("自动延伸并打断连通外围既有道路", true);

    final JCheckBox roadAutoPreview = new JCheckBox("选要素/调参自动在地图显示道路预览", true);
    final JButton roadPreviewBtn = new JButton("预览道路方案");
    final JButton roadCommitBtn = new JButton("生成道路拓扑");

    // ── Tab 2: OGF Naming ────────────────────────────────────────────────────
    final NamingPanel naming = new NamingPanel();

    // ── Tab 3: POI Scattering controls ───────────────────────────────────────
    final JCheckBox poiSceneOldtown = new JCheckBox("老城区", false);
    final JCheckBox poiSceneVillage = new JCheckBox("城中村", false);
    final JCheckBox poiSceneStreet = new JCheckBox("沿街底商", true);
    final JCheckBox poiSceneMall = new JCheckBox("综合体", false);
    final JComboBox<HuaxiaChainPoiGenerator.HuaxiaRegion> poiRegionCombo =
            new JComboBox<>(HuaxiaChainPoiGenerator.HuaxiaRegion.values());
    final JComboBox<BlockPoiPlanner.PlacementStyle> poiPlacementStyle =
            new JComboBox<>(BlockPoiPlanner.PlacementStyle.values());
    final JCheckBox poiSmartFilter = new JCheckBox("智能避开纯住宅楼与非商业配套", true);
    final JSpinner poiCountPerType = new JSpinner(new SpinnerNumberModel(2, 1, 20, 1));
    final JSpinner poiSeed = new JSpinner(new SpinnerNumberModel(42, 0, 999999, 1));
    final JButton poiGenerate = new JButton("在选中地块或建筑智能生成 POI");
    final JList<String> poiTypeList = new JList<>(new DefaultListModel<>());

    // ── Tab 4: 华夏品牌 / 项目 / 运营商 ────────────────────────────────────────
    final JComboBox<Object> huaxiaScopeCombo = createHuaxiaScopeCombo();
    final JComboBox<HuaxiaChainPoiGenerator.HuaxiaRegion> huaxiaRegionCombo =
            new JComboBox<>(HuaxiaChainPoiGenerator.HuaxiaRegion.values());
    final JComboBox<Object> huaxiaCategoryCombo = createHuaxiaCategoryCombo();
    final JTextField huaxiaBrandSearch = new JTextField();
    final JLabel huaxiaBrandCount = new JLabel();
    final JList<HuaxiaChainPoiGenerator.Brand> huaxiaBrandList =
            new JList<>(new DefaultListModel<>());
    final JLabel huaxiaBrandSelectionInfo = new JLabel();
    final JLabel huaxiaBrandTagPreview = new JLabel();
    final JCheckBox huaxiaIncludePlayful = new JCheckBox("包含玩梗系列（拼好饭等，默认关闭）", false);
    final JCheckBox huaxiaOperatorAsOffice = new JCheckBox("运营商按办公点写入（office=company；默认仅写 operator=）", false);
    final JComboBox<BlockPoiPlanner.PlacementStyle> huaxiaPlacementStyle =
            new JComboBox<>(BlockPoiPlanner.PlacementStyle.values());
    final JSpinner huaxiaCountPerBuilding = new JSpinner(new SpinnerNumberModel(1, 1, 12, 1));
    final JButton huaxiaBrandGenerate = new JButton("按层级应用到选中要素（地块 / 建筑 / 站点）");

    // ── Tab 5: 华夏道路标签 ───────────────────────────────────────────────────
    final JComboBox<Object> huaxiaRoadTypeCombo = createHuaxiaRoadTypeCombo();
    final JTextField huaxiaRoadSearch = new JTextField();
    final JLabel huaxiaRoadCount = new JLabel();
    final JList<RoadPoiGenerator.Expressway> huaxiaRoadList =
            new JList<>(new DefaultListModel<>());
    final JLabel huaxiaRoadTagPreview = new JLabel();
    final JCheckBox huaxiaRoadSetHighway = new JCheckBox("同步设置道路等级（高速=motorway / 国道=primary）", true);
    final JCheckBox huaxiaRoadIncludeNote = new JCheckBox("写入规划备注（note:zh / description:zh）", true);
    final JCheckBox huaxiaRoadCreateRelation = new JCheckBox("同时创建标准路线关系（type=route, route=road）", false);
    final JButton huaxiaRoadGenerate = new JButton("应用到选中的所有道路线（Way）");

    // ── Tabs & Sticky Dock ───────────────────────────────────────────────────
    final JTabbedPane tabs = new JTabbedPane();
    final JLabel status = new StatusLabel("点击“进入街区填充模式”，再将鼠标移入绘图区");
    final JButton modeButton = new JButton("进入街区填充模式");

    private BlockFillMode mode;
    private final RoadCraftOverlay roadOverlay;
    private boolean modeActive;
    private boolean syncingQuickButtons;
    private boolean applyingCompoundPreset;
    private final AWTEventListener shortcutShield = this::shieldShortcuts;
    private final LayerManager.LayerChangeListener layerListener = new LayerManager.LayerChangeListener() {
        @Override public void layerAdded(LayerManager.LayerAddEvent e) { refreshLayerAvailability(); }
        @Override public void layerRemoving(LayerManager.LayerRemoveEvent e) { SwingUtilities.invokeLater(BlockFillPanel.this::refreshLayerAvailability); }
        @Override public void layerOrderChanged(LayerManager.LayerOrderChangeEvent e) { refreshLayerAvailability(); }
    };
    private final MainLayerManager.ActiveLayerChangeListener activeLayerListener = e -> refreshLayerAvailability();
    private boolean layerListenersAttached;
    private boolean layerHintShown;

    public BlockFillPanel() {
        super("控规路网与街区工作台", "edit", "融合 OFMP 道路断面/渠化/环岛工坊与 CN-2023 控规街区填充的工作台", null, 440);
        preferencePrefix = "blockfill";
        isShowing = Config.getPref().getBoolean(preferencePrefix + ".visible", false);
        isDocked = Config.getPref().getBoolean(preferencePrefix + ".docked", true);
        isCollapsed = Config.getPref().getBoolean(preferencePrefix + ".minimized", false);

        List<LanduseCatalog.Entry> entries;
        try {
            entries = LanduseCatalog.load();
        } catch (Exception ex) {
            Logging.error(ex);
            entries = List.of(new LanduseCatalog.Entry("居住用地", "0701", new Color(0xE8C547), Map.of("landuse", "residential")));
        }
        category = new JComboBox<>(entries.toArray(new LanduseCatalog.Entry[0]));
        category.setPrototypeDisplayValue(new LanduseCatalog.Entry("城镇住宅用地样例", "070101", Color.GRAY, Map.of()));
        category.setRenderer(new LanduseSwatchRenderer());
        output.setPrototypeDisplayValue("本地研究（保存中国分类）");

        this.roadOverlay = new RoadCraftOverlay(this);

        tabs.putClientProperty("JTabbedPane.tabType", "card");
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        tabs.setFont(tabs.getFont().deriveFont(Font.BOLD, 11.5f));

        tabs.addTab("地块填充", buildBlockFillTab(entries));
        tabs.addTab("道路工坊", buildRoadWorkshopTab());
        tabs.addTab("架空命名", naming);
        tabs.addTab("POI 撒点", buildPoiTab());
        tabs.addTab("华夏品牌", buildHuaxiaPoiTab());
        tabs.addTab("华夏道路", buildHuaxiaRoadTab());

        JPanel bottomDock = buildStickyDock();
        JPanel body = new JPanel(new BorderLayout(0, 0));
        body.add(tabs, BorderLayout.CENTER);
        body.add(bottomDock, BorderLayout.SOUTH);
        createLayout(body, false, null);

        wireBlockFillListeners();
        wireRoadWorkshopListeners();
        updateNameKind();
        syncQuickClassSelection();

        Toolkit.getDefaultToolkit().addAWTEventListener(shortcutShield, AWTEvent.KEY_EVENT_MASK);
        attachLayerListeners();
        refreshLayerAvailability();
    }

    private JComponent buildBlockFillTab(List<LanduseCatalog.Entry> entries) {
        JPanel stack = createStackPanel();

        // Card 1: Land-use classification + Quick-pick color grid
        JPanel classCard = createSectionCard("控规用地性质（数字键 1–9 快速切换）");
        classCard.setLayout(new BorderLayout(0, 6));

        String[][] quickTargets = {
                {"0701", "城镇住宅"},
                {"0901", "综合商业"},
                {"0902", "商务金融"},
                {"1001", "工业用地"},
                {"1401", "公园绿地"},
                {"0804", "教育学校"}
        };
        JPanel quickGrid = new JPanel(new GridLayout(2, 3, 5, 5));
        quickGrid.setOpaque(false);
        ButtonGroup qGroup = new ButtonGroup();
        for (String[] qt : quickTargets) {
            LanduseCatalog.Entry matched = entries.stream().filter(e -> qt[0].equals(e.code())).findFirst().orElse(null);
            if (matched != null) {
                AccentCardButton btn = new AccentCardButton(qt[1], matched.color(), matched.name() + " [" + matched.code() + "]");
                qGroup.add(btn);
                quickClassButtons.put(matched.code(), btn);
                btn.addActionListener(e -> {
                    syncingQuickButtons = true;
                    try {
                        category.setSelectedItem(matched);
                    } finally {
                        syncingQuickButtons = false;
                    }
                    syncQuickClassSelection();
                });
                quickGrid.add(btn);
            }
        }

        JPanel formRows = new JPanel(new GridBagLayout());
        formRows.setOpaque(false);
        int row = 0;
        addRow(formRows, row++, "全部 29 类用地", category);
        addRow(formRows, row++, "标签写入模式", output);

        classCard.add(quickGrid, BorderLayout.NORTH);
        classCard.add(formRows, BorderLayout.CENTER);
        stack.add(classCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 2: Setback & Intersection Chamfer
        JPanel geomCard = createSectionCard("红线退缩与街角切角");
        row = 0;
        addRow(geomCard, row++, "道路中心退界（米）", inset);
        addFullRow(geomCard, row++, chamferEnabled);
        addRow(geomCard, row++, "路口切角距离（米）", chamfer);
        stack.add(geomCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 3: Road filtering
        JPanel filterCard = createSectionCard("围合道路筛选与拓扑");
        row = 0;
        addFullRow(filterCard, row++, minorRoads);
        addFullRow(filterCard, row++, selectedOnly);
        JButton refreshBtn = new JButton("重算当前视口道路围合");
        refreshBtn.setFocusPainted(false);
        refreshBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        refreshBtn.addActionListener(e -> {
            if (mode != null) mode.invalidateGeometry();
        });
        addFullRow(filterCard, row++, refreshBtn);
        stack.add(filterCard);

        return wrapScroll(stack);
    }

    private JComponent buildRoadWorkshopTab() {
        JPanel stack = createStackPanel();

        // Card 1: 2x2 OFMP Road Tool Selector
        JPanel toolCard = createSectionCard("OFMP 道路编辑与生成工具");
        toolCard.setLayout(new BorderLayout(0, 6));
        JPanel grid = new JPanel(new GridLayout(2, 2, 6, 6));
        grid.setOpaque(false);
        ButtonGroup group = new ButtonGroup();

        Map<RoadCraftEngine.Tool, Color> toolColors = Map.of(
                RoadCraftEngine.Tool.COMPOUND, new Color(46, 122, 220),
                RoadCraftEngine.Tool.SLIP_LANE, new Color(224, 118, 42),
                RoadCraftEngine.Tool.ROUNDABOUT, new Color(42, 158, 108),
                RoadCraftEngine.Tool.SUBDIVIDE, new Color(142, 92, 208));

        for (RoadCraftEngine.Tool t : RoadCraftEngine.Tool.values()) {
            AccentCardButton btn = new AccentCardButton(t.label(), toolColors.get(t), t.hint());
            group.add(btn);
            roadToolButtons.put(t, btn);
            btn.addActionListener(e -> {
                activeRoadTool = t;
                updateRoadToolSelectionVisuals();
                roadOverlay.refreshPreview(true);
            });
            grid.add(btn);
        }
        roadToolHint.setFont(roadToolHint.getFont().deriveFont(11.5f));
        roadToolHint.setBorder(new EmptyBorder(2, 2, 0, 2));
        toolCard.add(grid, BorderLayout.CENTER);
        toolCard.add(roadToolHint, BorderLayout.SOUTH);
        stack.add(toolCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 2: Parameter Deck for the 4 Road Tools (sizes dynamically to visible card)
        roadToolParamDeck.setOpaque(false);
        roadToolParamDeck.add(buildCompoundParamCard(), RoadCraftEngine.Tool.COMPOUND.name());
        roadToolParamDeck.add(buildSlipLaneParamCard(), RoadCraftEngine.Tool.SLIP_LANE.name());
        roadToolParamDeck.add(buildRoundaboutParamCard(), RoadCraftEngine.Tool.ROUNDABOUT.name());
        roadToolParamDeck.add(buildSubdivideParamCard(), RoadCraftEngine.Tool.SUBDIVIDE.name());
        stack.add(roadToolParamDeck);

        updateRoadToolSelectionVisuals();
        return wrapScroll(stack);
    }

    private JPanel buildCompoundParamCard() {
        JPanel card = createSectionCard("复合道路断面参数（选中单条道路中心线）");
        int row = 0;
        addRow(card, row++, "标准断面预设", compoundPreset);
        addFullRow(card, row++, compDualMain);
        addRow(card, row++, "主路半幅偏移（米）", compMainOffset);

        JPanel frontChecks = new JPanel(new GridLayout(1, 2, 4, 0));
        frontChecks.setOpaque(false);
        frontChecks.add(compRightFrontage);
        frontChecks.add(compLeftFrontage);
        addFullRow(card, row++, frontChecks);
        addRow(card, row++, "辅路外偏距离（米）", compFrontageOffset);
        addRow(card, row++, "辅路道路等级", compFrontageHw);

        JPanel slowChecks = new JPanel(new GridLayout(1, 2, 4, 0));
        slowChecks.setOpaque(false);
        slowChecks.add(compRightSlow);
        slowChecks.add(compLeftSlow);
        addFullRow(card, row++, slowChecks);
        addRow(card, row++, "慢行道外偏（米）", compSlowOffset);
        addRow(card, row++, "慢行道类型", compSlowHw);

        addFullRow(card, row++, compDeleteCenter);
        addFullRow(card, row++, compRightHand);
        return card;
    }

    private JPanel buildSlipLaneParamCard() {
        JPanel card = createSectionCard("交叉口右转渠化（选中交点 Node 或两条相交路）");
        int row = 0;
        addRow(card, row++, "切点后退距离（米）", slipSetback);
        addFullRow(card, row++, slipWithIsland);
        addRow(card, row++, "导流岛缩进净距（米）", slipIslandClearance);
        addFullRow(card, row++, slipRightHand);
        JLabel tip = mutedTip("自动在既有主路上插入共享切点并生成相切 *_link 单向匝道，绝不悬空断连。");
        addFullRow(card, row++, tip);
        return card;
    }

    private JPanel buildRoundaboutParamCard() {
        JPanel card = createSectionCard("参数化智能环岛（选中交叉口中心 Node）");
        int row = 0;
        addRow(card, row++, "环岛外环半径（米）", rbtRadius);
        addFullRow(card, row++, rbtFlare);
        addRow(card, row++, "喇叭口引道长（米）", rbtFlareLen);
        addFullRow(card, row++, rbtRightHand);
        JLabel tip = mutedTip("自动裁除圆内多余旧交叉路段，并将各向道路精准绑定至环岛圆周共享节点。");
        addFullRow(card, row++, tip);
        return card;
    }

    private JPanel buildSubdivideParamCard() {
        JPanel card = createSectionCard("控规大街区支路切分（选中闭合街区面 Way）");
        int row = 0;
        addRow(card, row++, "主向街坊间距（米）", subSpacingU);
        addRow(card, row++, "次向街坊间距（米）", subSpacingV);
        addRow(card, row++, "内部支路等级", subHighway);
        addFullRow(card, row++, subSnapOuter);
        JLabel tip = mutedTip("沿街区主导边自动正交切分内部支路，交叉点自动连通并打断接入外围干道。");
        addFullRow(card, row++, tip);
        return card;
    }

    private JComponent buildPoiTab() {
        JPanel stack = createStackPanel();

        JPanel sceneCard = createSectionCard("商业业态场景与华夏地域风味");
        JPanel sceneGrid = new JPanel(new GridLayout(2, 2, 6, 4));
        sceneGrid.setOpaque(false);
        sceneGrid.add(poiSceneOldtown);
        sceneGrid.add(poiSceneVillage);
        sceneGrid.add(poiSceneStreet);
        sceneGrid.add(poiSceneMall);
        int row = 0;
        addFullRow(sceneCard, row++, sceneGrid);
        poiRegionCombo.setPrototypeDisplayValue(HuaxiaChainPoiGenerator.HuaxiaRegion.JINGJI_JIANGZHU);
        poiRegionCombo.setRenderer(createHuaxiaRegionRenderer());
        addRow(sceneCard, row++, "华夏地域风味", poiRegionCombo);
        stack.add(sceneCard);
        stack.add(Box.createVerticalStrut(6));

        JPanel typeCard = createSectionCard("POI 业态筛选与地块级选址（Ctrl/Shift 多选）");
        row = 0;
        poiTypeList.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        poiTypeList.setVisibleRowCount(6);
        poiTypeList.setFixedCellHeight(21);
        poiTypeList.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof String key) {
                    lbl.setText(PoiNameGenerator.displayLabel(key));
                }
                return lbl;
            }
        });
        JScrollPane poiListScroll = new JScrollPane(poiTypeList);
        poiListScroll.setPreferredSize(new Dimension(200, 124));
        poiListScroll.setMinimumSize(new Dimension(120, 124));
        addFullRow(typeCard, row++, poiListScroll);

        poiPlacementStyle.setPrototypeDisplayValue(BlockPoiPlanner.PlacementStyle.FACADE_INSIDE);
        poiSmartFilter.setToolTipText("小区存在底商裙房时自动跳过纯住宅塔楼；城中村自动识别临街/临巷开口面并避开0.8m暗巷墙面；工业/学校/车库自动排除");
        addRow(typeCard, row++, "铺面空间位置", poiPlacementStyle);
        addFullRow(typeCard, row++, poiSmartFilter);
        addRow(typeCard, row++, "商业密度档位", poiCountPerType);
        addRow(typeCard, row++, "随机分布种子", poiSeed);
        styleButton(poiGenerate, new Color(46, 150, 98), true);
        addFullRow(typeCard, row++, poiGenerate);

        JTextArea poiHelp = new JTextArea("用法：可直接选中整个「闭合地块」（城中村/小区/商业街）或单选多栋建筑；引擎自动识别底商裙楼与城中村沿街巷开口铺面，避开纯住宅内院塔楼（Ctrl+Z 一次撤销）。");
        poiHelp.setLineWrap(true);
        poiHelp.setWrapStyleWord(true);
        poiHelp.setEditable(false);
        poiHelp.setOpaque(false);
        poiHelp.setFont(poiHelp.getFont().deriveFont(11f));
        poiHelp.setBorder(new EmptyBorder(4, 2, 0, 2));
        addFullRow(typeCard, row++, poiHelp);
        stack.add(typeCard);

        java.awt.event.ActionListener sceneRefresh = e -> refreshPoiTypes();
        poiSceneOldtown.addActionListener(sceneRefresh);
        poiSceneVillage.addActionListener(sceneRefresh);
        poiSceneStreet.addActionListener(sceneRefresh);
        poiSceneMall.addActionListener(sceneRefresh);
        refreshPoiTypes();
        poiGenerate.addActionListener(e -> {
            if (mode != null) mode.generatePoi();
        });

        return wrapScroll(stack);
    }

    private static JComboBox<Object> createHuaxiaScopeCombo() {
        List<Object> items = new ArrayList<>();
        items.add("全部层级（项目 / 门店 / 运营商）");
        Collections.addAll(items, HuaxiaChainPoiGenerator.PlacementScope.values());
        return new JComboBox<>(items.toArray());
    }

    private static JComboBox<Object> createHuaxiaCategoryCombo() {
        List<Object> items = new ArrayList<>();
        items.add("全部行业（所有连锁品牌）");
        Collections.addAll(items, HuaxiaChainPoiGenerator.Category.values());
        return new JComboBox<>(items.toArray());
    }

    private static DefaultListCellRenderer createHuaxiaRegionRenderer() {
        return new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof HuaxiaChainPoiGenerator.HuaxiaRegion r) {
                    lbl.setText(r.displayName());
                    lbl.setIcon(new SwatchIcon(r.color()));
                    lbl.setIconTextGap(7);
                    lbl.setToolTipText(r.description());
                    lbl.setBorder(new EmptyBorder(3, 5, 3, 5));
                }
                return lbl;
            }
        };
    }

    private static JComboBox<Object> createHuaxiaRoadTypeCombo() {
        List<Object> items = new ArrayList<>();
        items.add("全部路线（高速与一般国道）");
        Collections.addAll(items, RoadPoiGenerator.RouteType.values());
        return new JComboBox<>(items.toArray());
    }

    private JComponent buildHuaxiaPoiTab() {
        JPanel stack = createStackPanel();

        // Card 1: 层级 / 片区 / 行业筛选与实时搜索
        JPanel filterCard = createSectionCard("载体层级、华夏片区与搜索");
        int row = 0;
        huaxiaScopeCombo.setPrototypeDisplayValue("全部层级（项目 / 门店 / 运营商）");
        huaxiaScopeCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof HuaxiaChainPoiGenerator.PlacementScope sc) {
                    lbl.setText(sc.displayName());
                    lbl.setIcon(new SwatchIcon(sc.color()));
                    lbl.setIconTextGap(7);
                    lbl.setToolTipText(sc.description());
                } else {
                    lbl.setText(value == null ? "全部层级" : value.toString());
                    lbl.setIcon(new SwatchIcon(new Color(0x64748B)));
                    lbl.setIconTextGap(7);
                }
                lbl.setBorder(new EmptyBorder(3, 5, 3, 5));
                return lbl;
            }
        });
        addRow(filterCard, row++, "载体层级", huaxiaScopeCombo);

        huaxiaRegionCombo.setPrototypeDisplayValue(HuaxiaChainPoiGenerator.HuaxiaRegion.JINGJI_JIANGZHU);
        huaxiaRegionCombo.setRenderer(createHuaxiaRegionRenderer());
        addRow(filterCard, row++, "华夏片区", huaxiaRegionCombo);

        huaxiaCategoryCombo.setPrototypeDisplayValue("全部行业（所有连锁品牌）");
        huaxiaCategoryCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof HuaxiaChainPoiGenerator.Category cat) {
                    lbl.setText(cat.displayName() + "  ·  " + cat.description());
                    lbl.setIcon(new SwatchIcon(cat.color()));
                    lbl.setIconTextGap(7);
                } else {
                    lbl.setText(value == null ? "全部行业" : value.toString());
                    lbl.setIcon(new SwatchIcon(new Color(0x64748B)));
                    lbl.setIconTextGap(7);
                }
                lbl.setBorder(new EmptyBorder(3, 5, 3, 5));
                return lbl;
            }
        });
        addRow(filterCard, row++, "行业分类", huaxiaCategoryCombo);

        JPanel searchBar = new JPanel(new BorderLayout(4, 0));
        searchBar.setOpaque(false);
        huaxiaBrandSearch.putClientProperty("JTextField.placeholderText", "搜索品牌 / 项目 / 运营商（如 亿象城、瑞雪、地铁）");
        huaxiaBrandSearch.setToolTipText("支持按名称、细分业态、层级、参考备注或地域实时过滤");
        JButton clearBrandSearch = new JButton("×");
        clearBrandSearch.setMargin(new Insets(1, 6, 1, 6));
        clearBrandSearch.setFocusPainted(false);
        clearBrandSearch.setToolTipText("清空搜索词");
        clearBrandSearch.addActionListener(e -> huaxiaBrandSearch.setText(""));
        searchBar.add(huaxiaBrandSearch, BorderLayout.CENTER);
        searchBar.add(clearBrandSearch, BorderLayout.EAST);
        addRow(filterCard, row++, "快速搜索", searchBar);

        JPanel playRow = new JPanel(new BorderLayout(4, 0));
        playRow.setOpaque(false);
        huaxiaIncludePlayful.setFont(huaxiaIncludePlayful.getFont().deriveFont(11.5f));
        huaxiaBrandCount.setFont(huaxiaBrandCount.getFont().deriveFont(11f));
        huaxiaBrandCount.setForeground(new Color(0x64748B));
        playRow.add(huaxiaIncludePlayful, BorderLayout.WEST);
        playRow.add(huaxiaBrandCount, BorderLayout.EAST);
        addFullRow(filterCard, row++, playRow);
        stack.add(filterCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 2: 品牌清单与实时标签预览
        JPanel brandCard = createSectionCard("华夏项目 / 门店 / 运营商清单（Ctrl/Shift 多选）");
        row = 0;

        JPanel listTools = new JPanel(new BorderLayout(6, 0));
        listTools.setOpaque(false);
        JPanel quickSelBtns = new JPanel(new GridLayout(1, 2, 4, 0));
        quickSelBtns.setOpaque(false);
        JButton selAllBtn = new JButton("全选当前");
        JButton selFirstBtn = new JButton("仅选首项");
        for (JButton b : new JButton[]{selAllBtn, selFirstBtn}) {
            b.setFont(b.getFont().deriveFont(11f));
            b.setMargin(new Insets(2, 6, 2, 6));
            b.setFocusPainted(false);
            b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }
        selAllBtn.addActionListener(e -> {
            int n = huaxiaBrandList.getModel().getSize();
            if (n > 0) huaxiaBrandList.setSelectionInterval(0, n - 1);
        });
        selFirstBtn.addActionListener(e -> {
            if (huaxiaBrandList.getModel().getSize() > 0) huaxiaBrandList.setSelectedIndex(0);
        });
        quickSelBtns.add(selAllBtn);
        quickSelBtns.add(selFirstBtn);
        huaxiaBrandSelectionInfo.setFont(huaxiaBrandSelectionInfo.getFont().deriveFont(11f));
        huaxiaBrandSelectionInfo.setForeground(new Color(0x475569));
        listTools.add(huaxiaBrandSelectionInfo, BorderLayout.WEST);
        listTools.add(quickSelBtns, BorderLayout.EAST);
        addFullRow(brandCard, row++, listTools);

        huaxiaBrandList.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        huaxiaBrandList.setVisibleRowCount(7);
        huaxiaBrandList.setFixedCellHeight(24);
        huaxiaBrandList.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof HuaxiaChainPoiGenerator.Brand brand) {
                    String scopeTag = switch (brand.scope()) {
                        case COMPLEX -> "[项目] ";
                        case OPERATOR -> "[运营] ";
                        case STOREFRONT -> "[门店] ";
                    };
                    StringBuilder text = new StringBuilder(scopeTag).append(brand.name());
                    if (!brand.subCategory().isEmpty()) {
                        text.append(" · ").append(brand.subCategory());
                    }
                    if (!"全国".equals(brand.region()) && !brand.region().isEmpty()) {
                        text.append(" (").append(brand.region()).append(')');
                    }
                    if (brand.playful()) {
                        text.append(" [玩梗]");
                        lbl.setFont(lbl.getFont().deriveFont(Font.ITALIC));
                    }
                    lbl.setText(text.toString());
                    lbl.setIcon(new SwatchIcon(brand.scope() == HuaxiaChainPoiGenerator.PlacementScope.STOREFRONT
                            ? brand.category().color() : brand.scope().color()));
                    lbl.setIconTextGap(7);
                    lbl.setBorder(new EmptyBorder(2, 5, 2, 5));
                    String tip = brand.scope().displayName() + " | " + brand.name()
                            + (brand.subCategory().isEmpty() ? "" : " / " + brand.subCategory())
                            + (brand.reference().isEmpty() ? "" : " | 参考：" + brand.reference())
                            + " | 范围：" + brand.region();
                    lbl.setToolTipText(tip);
                }
                return lbl;
            }
        });
        JScrollPane brandScroll = new JScrollPane(huaxiaBrandList);
        brandScroll.setPreferredSize(new Dimension(220, 162));
        brandScroll.setMinimumSize(new Dimension(120, 125));
        addFullRow(brandCard, row++, brandScroll);

        JPanel previewBox = createPreviewBox(huaxiaBrandTagPreview);
        addFullRow(brandCard, row++, previewBox);
        stack.add(brandCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 3: 空间落点与写入
        JPanel actionCard = createSectionCard("落点方式与三层写入");
        row = 0;
        huaxiaPlacementStyle.setPrototypeDisplayValue(BlockPoiPlanner.PlacementStyle.FACADE_INSIDE);
        addRow(actionCard, row++, "门店空间位置", huaxiaPlacementStyle);
        addRow(actionCard, row++, "每栋建筑数量", huaxiaCountPerBuilding);
        huaxiaOperatorAsOffice.setFont(huaxiaOperatorAsOffice.getFont().deriveFont(11.5f));
        addFullRow(actionCard, row++, huaxiaOperatorAsOffice);
        styleButton(huaxiaBrandGenerate, new Color(46, 150, 98), true);
        addFullRow(actionCard, row++, huaxiaBrandGenerate);
        addFullRow(actionCard, row++, mutedTip(
                "自动三层分流：[项目] 直接命名选中闭合商业地块/商场主楼；[门店] 按临街立面或节点撒点；[运营] 默认向选中车站/线路写入 operator=（不覆盖主标签）。"));
        stack.add(actionCard);

        // Listeners
        huaxiaScopeCombo.addActionListener(e -> refreshHuaxiaBrands());
        huaxiaRegionCombo.addActionListener(e -> refreshHuaxiaBrands());
        huaxiaCategoryCombo.addActionListener(e -> refreshHuaxiaBrands());
        huaxiaIncludePlayful.addActionListener(e -> refreshHuaxiaBrands());
        huaxiaOperatorAsOffice.addActionListener(e -> updateHuaxiaBrandPreview());
        attachSearchListener(huaxiaBrandSearch, this::refreshHuaxiaBrands);
        huaxiaBrandList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) updateHuaxiaBrandPreview();
        });
        huaxiaBrandGenerate.addActionListener(e -> {
            if (mode != null) mode.generateHuaxiaPoi();
        });

        refreshHuaxiaBrands();
        return wrapScroll(stack);
    }

    private JComponent buildHuaxiaRoadTab() {
        JPanel stack = createStackPanel();

        // Card 1: 线型筛选与实时搜索
        JPanel filterCard = createSectionCard("公路线型筛选与搜索");
        int row = 0;
        huaxiaRoadTypeCombo.setPrototypeDisplayValue("全部路线（高速与一般国道）");
        huaxiaRoadTypeCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof RoadPoiGenerator.RouteType rt) {
                    lbl.setText(rt.displayName());
                    lbl.setIcon(new SwatchIcon(rt.color()));
                    lbl.setIconTextGap(7);
                } else {
                    lbl.setText(value == null ? "全部路线" : value.toString());
                    lbl.setIcon(new SwatchIcon(new Color(0x64748B)));
                    lbl.setIconTextGap(7);
                }
                lbl.setBorder(new EmptyBorder(3, 5, 3, 5));
                return lbl;
            }
        });
        addRow(filterCard, row++, "公路线型", huaxiaRoadTypeCombo);

        JPanel searchBar = new JPanel(new BorderLayout(4, 0));
        searchBar.setOpaque(false);
        huaxiaRoadSearch.putClientProperty("JTextField.placeholderText", "搜索编号 / 路名 / 节点（如 GJ0、落虹、上京）");
        huaxiaRoadSearch.setToolTipText("支持按编号、路线名、起终点或通道说明实时搜索");
        JButton clearRoadSearch = new JButton("×");
        clearRoadSearch.setMargin(new Insets(1, 6, 1, 6));
        clearRoadSearch.setFocusPainted(false);
        clearRoadSearch.setToolTipText("清空搜索词");
        clearRoadSearch.addActionListener(e -> huaxiaRoadSearch.setText(""));
        searchBar.add(huaxiaRoadSearch, BorderLayout.CENTER);
        searchBar.add(clearRoadSearch, BorderLayout.EAST);
        addRow(filterCard, row++, "快速搜索", searchBar);

        huaxiaRoadCount.setFont(huaxiaRoadCount.getFont().deriveFont(11f));
        huaxiaRoadCount.setForeground(new Color(0x64748B));
        addFullRow(filterCard, row++, huaxiaRoadCount);
        stack.add(filterCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 2: 高速与国道清单（单选，批量赋给所有选中路段）
        JPanel roadCard = createSectionCard("华夏国家高速与一般国道清单（单选）");
        row = 0;
        huaxiaRoadList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        huaxiaRoadList.setVisibleRowCount(8);
        huaxiaRoadList.setFixedCellHeight(24);
        huaxiaRoadList.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof RoadPoiGenerator.Expressway rw) {
                    StringBuilder text = new StringBuilder(rw.ref()).append("  ").append(rw.name());
                    if (!rw.startEnd().isEmpty()) {
                        text.append("  ·  ").append(rw.startEnd());
                    }
                    lbl.setText(text.toString());
                    lbl.setIcon(new SwatchIcon(rw.type().color()));
                    lbl.setIconTextGap(7);
                    lbl.setBorder(new EmptyBorder(2, 5, 2, 5));
                    String tip = rw.ref() + " " + rw.name() + " [" + rw.type().displayName() + "]"
                            + (rw.startEnd().isEmpty() ? "" : " | 起止：" + rw.startEnd())
                            + (rw.description().isEmpty() ? "" : " | 通道：" + rw.description());
                    lbl.setToolTipText(tip);
                }
                return lbl;
            }
        });
        JScrollPane roadScroll = new JScrollPane(huaxiaRoadList);
        roadScroll.setPreferredSize(new Dimension(220, 176));
        roadScroll.setMinimumSize(new Dimension(120, 130));
        addFullRow(roadCard, row++, roadScroll);

        JPanel previewBox = createPreviewBox(huaxiaRoadTagPreview);
        addFullRow(roadCard, row++, previewBox);
        stack.add(roadCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 3: 写入选项与执行
        JPanel optionCard = createSectionCard("写入选项与批量应用");
        row = 0;
        addFullRow(optionCard, row++, huaxiaRoadSetHighway);
        addFullRow(optionCard, row++, huaxiaRoadIncludeNote);
        addFullRow(optionCard, row++, huaxiaRoadCreateRelation);
        styleButton(huaxiaRoadGenerate, new Color(46, 150, 98), true);
        addFullRow(optionCard, row++, huaxiaRoadGenerate);
        addFullRow(optionCard, row++, mutedTip(
                "用法：在地图上框选或点选组成该路线的一条或多条道路 Way，点击应用即可批量写入 ref 与 name；绿色色块为高速公路，红色色块为一般国道。数据来源：华夏国家公路规划（2026）。"));
        stack.add(optionCard);

        // Listeners
        huaxiaRoadTypeCombo.addActionListener(e -> refreshHuaxiaRoads());
        attachSearchListener(huaxiaRoadSearch, this::refreshHuaxiaRoads);
        huaxiaRoadList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) updateHuaxiaRoadPreview();
        });
        huaxiaRoadSetHighway.addActionListener(e -> updateHuaxiaRoadPreview());
        huaxiaRoadIncludeNote.addActionListener(e -> updateHuaxiaRoadPreview());
        huaxiaRoadCreateRelation.addActionListener(e -> updateHuaxiaRoadPreview());
        huaxiaRoadGenerate.addActionListener(e -> {
            if (mode != null) mode.generateHuaxiaRoad();
        });

        refreshHuaxiaRoads();
        return wrapScroll(stack);
    }

    private static JPanel createPreviewBox(JLabel previewLabel) {
        JPanel box = new JPanel(new BorderLayout());
        Color panelBg = UIManager.getColor("Panel.background");
        boolean dark = panelBg != null && (panelBg.getRed() + panelBg.getGreen() + panelBg.getBlue()) < 360;
        box.setBackground(dark ? new Color(40, 45, 54) : new Color(243, 246, 251));
        box.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(dark ? new Color(68, 76, 90) : new Color(216, 224, 236), 1, true),
                new EmptyBorder(4, 6, 4, 6)));
        previewLabel.setFont(previewLabel.getFont().deriveFont(11f));
        previewLabel.setForeground(dark ? new Color(208, 218, 232) : new Color(45, 58, 78));
        box.add(previewLabel, BorderLayout.CENTER);
        return box;
    }

    private static void attachSearchListener(JTextField field, Runnable onChange) {
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { onChange.run(); }
            @Override public void removeUpdate(DocumentEvent e) { onChange.run(); }
            @Override public void changedUpdate(DocumentEvent e) { onChange.run(); }
        });
    }

    private final JPanel roadDockControls = new JPanel();

    private JPanel buildStickyDock() {
        JPanel dock = new JPanel();
        dock.setLayout(new BoxLayout(dock, BoxLayout.Y_AXIS));
        Color sep = UIManager.getColor("Component.borderColor");
        if (sep == null) sep = new Color(185, 192, 204);
        dock.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, sep),
                new EmptyBorder(6, 8, 6, 8)));

        modeButton.setAlignmentX(Component.LEFT_ALIGNMENT);
        modeButton.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        styleButton(modeButton, new Color(48, 120, 214), true);
        modeButton.addActionListener(e -> toggleMode());
        dock.add(modeButton);

        roadDockControls.setLayout(new BoxLayout(roadDockControls, BoxLayout.Y_AXIS));
        roadDockControls.setOpaque(false);
        roadDockControls.setAlignmentX(Component.LEFT_ALIGNMENT);
        roadAutoPreview.setAlignmentX(Component.LEFT_ALIGNMENT);
        roadAutoPreview.setFont(roadAutoPreview.getFont().deriveFont(11.5f));
        roadDockControls.add(roadAutoPreview);
        roadDockControls.add(Box.createVerticalStrut(4));
        JPanel roadBtns = new JPanel(new GridLayout(1, 2, 6, 0));
        roadBtns.setOpaque(false);
        roadBtns.setAlignmentX(Component.LEFT_ALIGNMENT);
        roadBtns.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        styleButton(roadPreviewBtn, new Color(56, 124, 214), false);
        styleButton(roadCommitBtn, new Color(42, 150, 96), true);
        roadBtns.add(roadPreviewBtn);
        roadBtns.add(roadCommitBtn);
        roadDockControls.add(roadBtns);
        roadDockControls.setVisible(false);
        dock.add(roadDockControls);

        dock.add(Box.createVerticalStrut(5));

        JPanel statusBox = new JPanel(new BorderLayout(4, 2));
        statusBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        Color panelBg = UIManager.getColor("Panel.background");
        boolean dark = panelBg != null && (panelBg.getRed() + panelBg.getGreen() + panelBg.getBlue()) < 360;
        statusBox.setBackground(dark ? new Color(42, 47, 56) : new Color(241, 245, 251));
        statusBox.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(dark ? new Color(68, 76, 90) : new Color(214, 224, 238), 1, true),
                new EmptyBorder(5, 7, 5, 7)));
        status.setFont(status.getFont().deriveFont(11.5f));
        statusBox.add(status, BorderLayout.CENTER);
        dock.add(statusBox);
        return dock;
    }

    private void wireBlockFillListeners() {
        for (JSpinner sp : new JSpinner[]{
                inset, chamfer, poiCountPerType, poiSeed, huaxiaCountPerBuilding,
                compMainOffset, compFrontageOffset, compSlowOffset,
                slipSetback, slipIslandClearance,
                rbtRadius, rbtFlareLen,
                subSpacingU, subSpacingV
        }) {
            sp.addMouseWheelListener(e -> wheelAdjust(sp, e));
            sp.getEditor().addMouseWheelListener(e -> wheelAdjust(sp, e));
        }

        category.addActionListener(e -> {
            updateNameKind();
            syncQuickClassSelection();
            changed(false);
        });
        output.addActionListener(e -> changed(false));
        inset.addChangeListener(e -> changed(false));
        minorRoads.addActionListener(e -> changed(true));
        selectedOnly.addActionListener(e -> changed(true));
        naming.onChanged(() -> changed(false));

        chamfer.setEnabled(chamferEnabled.isSelected());
        chamferEnabled.addActionListener(e -> {
            chamfer.setEnabled(chamferEnabled.isSelected());
            changed(false);
        });
        chamfer.addChangeListener(e -> changed(false));

        tabs.addChangeListener(e -> {
            boolean roadTab = tabs.getSelectedIndex() == 1;
            roadOverlay.setOverlayActive(roadTab && isShowing);
            modeButton.setVisible(!roadTab);
            roadDockControls.setVisible(roadTab);
            if (roadTab) {
                roadOverlay.refreshPreview(true);
            } else {
                updateModeButton();
            }
            revalidate();
            repaint();
        });
    }

    private void wireRoadWorkshopListeners() {
        compoundPreset.addActionListener(e -> {
            if (applyingCompoundPreset) return;
            applyingCompoundPreset = true;
            try {
                switch (compoundPreset.getSelectedIndex()) {
                    case 0 -> { // 主辅分离城市主干道
                        compDualMain.setSelected(true);
                        compMainOffset.setValue(6.5);
                        compRightFrontage.setSelected(true);
                        compLeftFrontage.setSelected(true);
                        compFrontageOffset.setValue(14.5);
                        compFrontageHw.setSelectedItem("service");
                        compRightSlow.setSelected(false);
                        compLeftSlow.setSelected(false);
                    }
                    case 1 -> { // 双向分幅快速路
                        compDualMain.setSelected(true);
                        compMainOffset.setValue(7.5);
                        compRightFrontage.setSelected(false);
                        compLeftFrontage.setSelected(false);
                        compRightSlow.setSelected(false);
                        compLeftSlow.setSelected(false);
                    }
                    case 2 -> { // 林荫慢行景观大道
                        compDualMain.setSelected(true);
                        compMainOffset.setValue(6.0);
                        compRightFrontage.setSelected(false);
                        compLeftFrontage.setSelected(false);
                        compRightSlow.setSelected(true);
                        compLeftSlow.setSelected(true);
                        compSlowOffset.setValue(13.0);
                        compSlowHw.setSelectedItem("cycleway");
                    }
                    default -> {
                        // Keep current custom settings
                    }
                }
            } finally {
                applyingCompoundPreset = false;
            }
            roadOverlay.parametersChanged();
        });

        for (JComponent c : new JComponent[]{
                compDualMain, compRightFrontage, compLeftFrontage, compFrontageHw,
                compRightSlow, compLeftSlow, compSlowHw, compDeleteCenter, compRightHand,
                slipWithIsland, slipRightHand, rbtFlare, rbtRightHand, subHighway, subSnapOuter
        }) {
            if (c instanceof JCheckBox cb) cb.addActionListener(e -> roadOverlay.parametersChanged());
            else if (c instanceof JComboBox<?> combo) combo.addActionListener(e -> roadOverlay.parametersChanged());
        }
        for (JSpinner sp : new JSpinner[]{
                compMainOffset, compFrontageOffset, compSlowOffset,
                slipSetback, slipIslandClearance, rbtRadius, rbtFlareLen, subSpacingU, subSpacingV
        }) {
            sp.addChangeListener(e -> roadOverlay.parametersChanged());
        }
        roadAutoPreview.addActionListener(e -> roadOverlay.parametersChanged());
        roadPreviewBtn.addActionListener(e -> roadOverlay.refreshPreview(false));
        roadCommitBtn.addActionListener(e -> roadOverlay.executeCommit());
    }

    private void syncQuickClassSelection() {
        if (syncingQuickButtons) return;
        String currentCode = entry() == null ? "" : entry().code();
        for (Map.Entry<String, AccentCardButton> item : quickClassButtons.entrySet()) {
            item.getValue().setSelected(item.getKey().equals(currentCode));
            item.getValue().repaint();
        }
    }

    private void updateRoadToolSelectionVisuals() {
        for (Map.Entry<RoadCraftEngine.Tool, AccentCardButton> entry : roadToolButtons.entrySet()) {
            entry.getValue().setSelected(entry.getKey() == activeRoadTool);
            entry.getValue().repaint();
        }
        roadCardLayout.show(roadToolParamDeck, activeRoadTool.name());
        roadToolParamDeck.revalidate();
        roadToolHint.setText(activeRoadTool.label() + "：" + activeRoadTool.hint());
    }

    boolean isRoadWorkshopActive() {
        return tabs.getSelectedIndex() == 1;
    }

    boolean roadAutoPreview() {
        return roadAutoPreview.isSelected();
    }

    RoadCraftEngine.Tool selectedRoadTool() {
        return activeRoadTool;
    }

    RoadCraftEngine.PreviewPlan computeRoadPlan(DataSet ds) {
        return switch (activeRoadTool) {
            case COMPOUND -> RoadCraftEngine.planCompound(
                    ds,
                    new RoadCraftGeometry.CompoundSpec(
                            compDualMain.isSelected(),
                            val(compMainOffset),
                            compLeftFrontage.isSelected(),
                            compRightFrontage.isSelected(),
                            val(compFrontageOffset),
                            compLeftSlow.isSelected(),
                            compRightSlow.isSelected(),
                            val(compSlowOffset),
                            compRightHand.isSelected(),
                            "auto",
                            (String) compFrontageHw.getSelectedItem(),
                            (String) compSlowHw.getSelectedItem()),
                    compDeleteCenter.isSelected());
            case SLIP_LANE -> RoadCraftEngine.planSlipLanes(
                    ds,
                    val(slipSetback),
                    slipWithIsland.isSelected(),
                    val(slipIslandClearance),
                    slipRightHand.isSelected());
            case ROUNDABOUT -> RoadCraftEngine.planRoundabout(
                    ds,
                    val(rbtRadius),
                    rbtFlare.isSelected(),
                    val(rbtFlareLen),
                    rbtRightHand.isSelected());
            case SUBDIVIDE -> RoadCraftEngine.planSubdivide(
                    ds,
                    val(subSpacingU),
                    val(subSpacingV),
                    (String) subHighway.getSelectedItem(),
                    subSnapOuter.isSelected());
        };
    }

    void roadMessage(String text) {
        message(text);
    }

    private static double val(JSpinner sp) {
        return ((Number) sp.getValue()).doubleValue();
    }

    private void shieldShortcuts(AWTEvent event) {
        if (event.getID() != KeyEvent.KEY_PRESSED) return;
        KeyEvent key = (KeyEvent) event;
        Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        if (!(focus instanceof javax.swing.text.JTextComponent target) || !SwingUtilities.isDescendingFrom(target, this)) return;
        if (key.getKeyCode() == KeyEvent.VK_TAB) return;
        if (target.getInputMap(JComponent.WHEN_FOCUSED).get(KeyStroke.getKeyStrokeForEvent(key)) != null) return;
        key.consume();
    }

    @Override
    public void destroy() {
        roadOverlay.destroy();
        Toolkit.getDefaultToolkit().removeAWTEventListener(shortcutShield);
        MainLayerManager layers = MainApplication.getLayerManager();
        if (layers != null && layerListenersAttached) {
            layers.removeLayerChangeListener(layerListener);
            layers.removeActiveLayerChangeListener(activeLayerListener);
            layerListenersAttached = false;
        }
        super.destroy();
    }

    private void attachLayerListeners() {
        MainLayerManager layers = MainApplication.getLayerManager();
        if (layers == null || layerListenersAttached) return;
        layers.addLayerChangeListener(layerListener);
        layers.addActiveLayerChangeListener(activeLayerListener);
        layerListenersAttached = true;
    }

    static boolean hasEditableLayer() {
        MainLayerManager layers = MainApplication.getLayerManager();
        if (layers == null) return false;
        Layer active = layers.getActiveLayer();
        return active instanceof OsmDataLayer data && !data.isLocked() && !data.isUploadInProgress();
    }

    private void refreshLayerAvailability() {
        boolean editable = hasEditableLayer();
        modeButton.setEnabled(editable);
        poiGenerate.setEnabled(editable);
        huaxiaBrandGenerate.setEnabled(editable);
        huaxiaRoadGenerate.setEnabled(editable);
        roadCommitBtn.setEnabled(editable);
        // Restore readable contrast when modeButton is disabled in headless/no-layer state
        modeButton.setDisabledSelectedIcon(null);
        if (!editable) {
            status.setText("请新增或切换到可编辑的 OSM 数据图层后再操作。");
            layerHintShown = true;
        } else if (layerHintShown) {
            layerHintShown = false;
            if (!modeActive && !isRoadWorkshopActive()) {
                status.setText("点击“进入街区填充模式”，再将鼠标移入绘图区");
            }
        }
    }

    private void updateNameKind() {
        String code = entry() == null ? "" : entry().code();
        boolean residential = code.equals("0701") || code.equals("0703");
        boolean commercial = code.equals("0901") || code.equals("090101");
        boolean business = code.equals("0902") || code.equals("090201");
        naming.setKind(residential ? PlaceNameGenerator.Kind.RESIDENTIAL
                : commercial ? PlaceNameGenerator.Kind.COMMERCIAL
                : business ? PlaceNameGenerator.Kind.BUSINESS
                : PlaceNameGenerator.Kind.OTHER);
    }

    String generatedName( java.util.Collection<String> existing) { return naming.nameForCreation(existing); }
    void nameCreated(String name) { naming.creationSucceeded(name); }
    void attach(BlockFillMode mode) { this.mode = mode; updateModeButton(); refreshLayerAvailability(); }
    void modeActiveChanged(boolean active) { modeActive = active; updateModeButton(); }

    @Override
    public void showNotify() {
        updateModeButton();
        refreshLayerAvailability();
        roadOverlay.setOverlayActive(isRoadWorkshopActive());
    }

    @Override
    public void hideNotify() {
        roadOverlay.setOverlayActive(false);
        super.hideNotify();
    }

    private void toggleMode() {
        MapFrame map = MainApplication.getMap();
        if (map == null) return;
        if (modeActive) {
            map.selectSelectTool(false);
            return;
        }
        if (!hasEditableLayer()) {
            refreshLayerAvailability();
            return;
        }
        if (mode != null) map.selectMapMode(mode);
    }

    private void updateModeButton() {
        if (modeActive) {
            modeButton.setText("退出街区填充模式（Esc）");
            modeButton.setBackground(new Color(216, 112, 44));
            return;
        }
        modeButton.setBackground(new Color(48, 120, 214));
        String key = "";
        if (mode != null && mode.getShortcut() != null) {
            try { key = mode.getShortcut().getKeyText(); } catch (RuntimeException ignored) {}
        }
        modeButton.setText(key == null || key.isEmpty() ? "进入街区填充模式" : "进入街区填充模式（" + key + "）");
    }

    void changed(boolean rebuild) {
        if (mode != null) {
            if (rebuild) mode.invalidateGeometry();
            else mode.refreshPreview();
        }
    }

    LanduseCatalog.Entry entry() { return (LanduseCatalog.Entry) category.getSelectedItem(); }
    boolean localMode() { return output.getSelectedIndex() == 1; }
    double insetMeters() { return ((Number) inset.getValue()).doubleValue(); }
    double chamferMeters() { return chamferEnabled.isSelected() ? ((Number) chamfer.getValue()).doubleValue() : 0; }
    void message(String text) { status.setText(text); status.setToolTipText(text); }

    void refreshPoiTypes() {
        Set<PoiNameGenerator.Scene> scenes = poiScenes();
        DefaultListModel<String> model = (DefaultListModel<String>) poiTypeList.getModel();
        if (scenes.isEmpty()) {
            model.clear();
            return;
        }
        PoiNameGenerator gen = new PoiNameGenerator(scenes, 0L);
        List<String> types = new ArrayList<>(gen.availableTypes());
        Collections.sort(types);
        model.clear();
        for (String t : types) model.addElement(t);
        if (model.size() > 0) poiTypeList.setSelectionInterval(0, model.size() - 1);
        revalidate();
        repaint();
    }

    Set<PoiNameGenerator.Scene> poiScenes() {
        Set<PoiNameGenerator.Scene> s = new LinkedHashSet<>();
        if (poiSceneOldtown.isSelected()) s.add(PoiNameGenerator.Scene.OLDTOWN);
        if (poiSceneVillage.isSelected()) s.add(PoiNameGenerator.Scene.VILLAGE);
        if (poiSceneStreet.isSelected()) s.add(PoiNameGenerator.Scene.STREET);
        if (poiSceneMall.isSelected()) s.add(PoiNameGenerator.Scene.MALL);
        return s;
    }

    List<String> selectedPoiTypes() { return poiTypeList.getSelectedValuesList(); }
    BlockPoiPlanner.PlacementStyle poiPlacementStyle() {
        BlockPoiPlanner.PlacementStyle st = (BlockPoiPlanner.PlacementStyle) poiPlacementStyle.getSelectedItem();
        return st == null ? BlockPoiPlanner.PlacementStyle.FACADE_INSIDE : st;
    }
    boolean poiSmartFilter() { return poiSmartFilter.isSelected(); }
    int poiCountPerType() { return ((Number) poiCountPerType.getValue()).intValue(); }
    long poiSeed() { return ((Number) poiSeed.getValue()).longValue(); }
    HuaxiaChainPoiGenerator.HuaxiaRegion poiRegion() {
        HuaxiaChainPoiGenerator.HuaxiaRegion r =
                (HuaxiaChainPoiGenerator.HuaxiaRegion) poiRegionCombo.getSelectedItem();
        return r == null ? HuaxiaChainPoiGenerator.HuaxiaRegion.NATIONAL : r;
    }

    // ── 华夏品牌与道路辅助方法 ──────────────────────────────────────────────────

    void refreshHuaxiaBrands() {
        Object selScope = huaxiaScopeCombo.getSelectedItem();
        HuaxiaChainPoiGenerator.PlacementScope scope =
                selScope instanceof HuaxiaChainPoiGenerator.PlacementScope s ? s : null;
        HuaxiaChainPoiGenerator.HuaxiaRegion region =
                (HuaxiaChainPoiGenerator.HuaxiaRegion) huaxiaRegionCombo.getSelectedItem();
        Object selCat = huaxiaCategoryCombo.getSelectedItem();
        HuaxiaChainPoiGenerator.Category cat =
                selCat instanceof HuaxiaChainPoiGenerator.Category c ? c : null;
        String keyword = huaxiaBrandSearch.getText();
        boolean includePlayful = huaxiaIncludePlayful.isSelected();

        DefaultListModel<HuaxiaChainPoiGenerator.Brand> model =
                (DefaultListModel<HuaxiaChainPoiGenerator.Brand>) huaxiaBrandList.getModel();
        model.clear();
        List<HuaxiaChainPoiGenerator.Brand> brands =
                HuaxiaChainPoiGenerator.search(scope, cat, region, keyword, includePlayful);
        for (HuaxiaChainPoiGenerator.Brand brand : brands) {
            model.addElement(brand);
        }
        huaxiaBrandCount.setText("匹配 " + brands.size() + " 项");
        if (model.size() > 0) {
            huaxiaBrandList.setSelectedIndex(0);
        }
        updateHuaxiaBrandPreview();
        revalidate();
        repaint();
    }

    private void updateHuaxiaBrandPreview() {
        List<HuaxiaChainPoiGenerator.Brand> selected = huaxiaBrandList.getSelectedValuesList();
        huaxiaBrandSelectionInfo.setText("已选 " + selected.size() + " 项");
        if (selected.isEmpty()) {
            huaxiaBrandTagPreview.setText("<html><body style='width:240px'>标签预览：请在上方列表中点击选择项目或品牌</body></html>");
            return;
        }
        HuaxiaChainPoiGenerator.Brand first = selected.get(0);
        String preview = first.formatTagsPreview(huaxiaOperatorAsOffice.isSelected());
        String prefix = selected.size() > 1 ? "首项预览（共选 " + selected.size() + " 项）：" : "写入预览：";
        huaxiaBrandTagPreview.setText("<html><body style='width:240px'><b>" + prefix + "</b>" + escapeHtml(preview) + "</body></html>");
        huaxiaBrandTagPreview.setToolTipText(preview);
    }

    void refreshHuaxiaRoads() {
        Object selType = huaxiaRoadTypeCombo.getSelectedItem();
        RoadPoiGenerator.RouteType type =
                selType instanceof RoadPoiGenerator.RouteType rt ? rt : null;
        String keyword = huaxiaRoadSearch.getText();

        DefaultListModel<RoadPoiGenerator.Expressway> model =
                (DefaultListModel<RoadPoiGenerator.Expressway>) huaxiaRoadList.getModel();
        model.clear();
        List<RoadPoiGenerator.Expressway> roads = RoadPoiGenerator.search(type, keyword);
        for (RoadPoiGenerator.Expressway road : roads) {
            model.addElement(road);
        }
        huaxiaRoadCount.setText("匹配 " + roads.size() + " 条路线（绿色=高速 · 红色=国道）");
        if (model.size() > 0) {
            huaxiaRoadList.setSelectedIndex(0);
        }
        updateHuaxiaRoadPreview();
        revalidate();
        repaint();
    }

    private void updateHuaxiaRoadPreview() {
        RoadPoiGenerator.Expressway rw = huaxiaRoadList.getSelectedValue();
        if (rw == null) {
            huaxiaRoadTagPreview.setText("<html><body style='width:240px'>标签预览：请在上方列表中选择一条路线</body></html>");
            return;
        }
        String preview = rw.formatTagsPreview(
                huaxiaRoadSetHighway.isSelected(),
                huaxiaRoadIncludeNote.isSelected(),
                huaxiaRoadCreateRelation.isSelected());
        huaxiaRoadTagPreview.setText("<html><body style='width:240px'><b>将写入标签：</b>" + escapeHtml(preview) + "</body></html>");
        huaxiaRoadTagPreview.setToolTipText(preview);
    }

    private static String escapeHtml(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    List<HuaxiaChainPoiGenerator.Brand> selectedHuaxiaBrands() {
        return huaxiaBrandList.getSelectedValuesList();
    }

    RoadPoiGenerator.Expressway selectedHuaxiaRoad() {
        return huaxiaRoadList.getSelectedValue();
    }

    List<RoadPoiGenerator.Expressway> selectedHuaxiaRoads() {
        return huaxiaRoadList.getSelectedValuesList();
    }

    BlockPoiPlanner.PlacementStyle huaxiaPlacementStyle() {
        BlockPoiPlanner.PlacementStyle st = (BlockPoiPlanner.PlacementStyle) huaxiaPlacementStyle.getSelectedItem();
        return st == null ? BlockPoiPlanner.PlacementStyle.FACADE_INSIDE : st;
    }

    int huaxiaCountPerBuilding() {
        return ((Number) huaxiaCountPerBuilding.getValue()).intValue();
    }

    boolean huaxiaIncludePlayful() { return huaxiaIncludePlayful.isSelected(); }
    boolean huaxiaOperatorAsOffice() { return huaxiaOperatorAsOffice.isSelected(); }
    boolean huaxiaRoadSetHighway() { return huaxiaRoadSetHighway.isSelected(); }
    boolean huaxiaRoadIncludeNote() { return huaxiaRoadIncludeNote.isSelected(); }
    boolean huaxiaRoadCreateRelation() { return huaxiaRoadCreateRelation.isSelected(); }

    // ── Shared Modern UI Helpers ─────────────────────────────────────────────

    private static JPanel createStackPanel() {
        JPanel p = new JPanel() {
            @Override
            public Dimension getPreferredSize() {
                Dimension d = super.getPreferredSize();
                java.awt.Container parent = getParent();
                if (parent instanceof javax.swing.JViewport vp && vp.getWidth() > 0) d.width = vp.getWidth();
                return d;
            }
        };
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(new EmptyBorder(8, 8, 8, 8));
        return p;
    }

    private static JScrollPane wrapScroll(JPanel stack) {
        JPanel northWrap = new JPanel(new BorderLayout()) {
            @Override
            public Dimension getPreferredSize() {
                Dimension d = super.getPreferredSize();
                java.awt.Container parent = getParent();
                if (parent instanceof javax.swing.JViewport vp && vp.getWidth() > 0) d.width = vp.getWidth();
                return d;
            }
        };
        northWrap.add(stack, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(
                northWrap,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        return scroll;
    }

    private static JPanel createSectionCard(String title) {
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

    private static void addRow(JPanel p, int row, String label, Component c) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridy = row;
        g.insets = new Insets(3, 2, 3, 6);
        g.anchor = GridBagConstraints.LINE_START;
        g.gridx = 0;
        g.weightx = 0.44;
        g.fill = GridBagConstraints.HORIZONTAL;
        JLabel text = new JLabel("<html>" + label + "</html>");
        text.setMinimumSize(new Dimension(0, text.getPreferredSize().height));
        p.add(text, g);
        g.gridx = 1;
        g.weightx = 0.56;
        g.insets = new Insets(3, 2, 3, 2);
        p.add(c, g);
    }

    private static void addFullRow(JPanel p, int row, Component c) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridx = 0;
        g.gridy = row;
        g.gridwidth = 2;
        g.weightx = 1;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.anchor = GridBagConstraints.LINE_START;
        g.insets = new Insets(2, 2, 2, 2);
        p.add(c, g);
    }

    private static JLabel mutedTip(String text) {
        JLabel lbl = new JLabel("<html><body style='width:230px'>" + text + "</body></html>");
        lbl.setForeground(new Color(0x68, 0x72, 0x80));
        lbl.setFont(lbl.getFont().deriveFont(11f));
        lbl.setBorder(new EmptyBorder(3, 2, 1, 2));
        return lbl;
    }

    private static void styleButton(JButton btn, Color accent, boolean solid) {
        btn.setFocusPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setFont(btn.getFont().deriveFont(Font.BOLD, 12f));
        btn.setMargin(new Insets(5, 8, 5, 8));
        if (solid) {
            btn.setBackground(accent);
            btn.setForeground(Color.WHITE);
            btn.setOpaque(true);
        }
    }

    private static void wheelAdjust(JSpinner spinner, MouseWheelEvent event) {
        if (!spinner.isEnabled()) return;
        double value = ((Number) spinner.getValue()).doubleValue();
        double step = ((SpinnerNumberModel) spinner.getModel()).getStepSize().doubleValue();
        double next = value - event.getPreciseWheelRotation() * step;
        SpinnerNumberModel model = (SpinnerNumberModel) spinner.getModel();
        if (!(model.getMinimum() instanceof Number minValue) || !(model.getMaximum() instanceof Number maxValue)) return;
        double min = minValue.doubleValue(), max = maxValue.doubleValue();
        try {
            if (spinner.getValue() instanceof Integer) {
                spinner.setValue((int) Math.round(Math.max(min, Math.min(max, next))));
            } else {
                spinner.setValue(Math.max(min, Math.min(max, next)));
            }
            event.consume();
        } catch (IllegalArgumentException ignored) {}
    }

    /** Renders CN-2023 land-use entries with rounded color chips inside JComboBox. */
    private static final class LanduseSwatchRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
            JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
            if (value instanceof LanduseCatalog.Entry entry) {
                lbl.setText(entry.name() + "  [" + entry.code() + "]");
                lbl.setIcon(new SwatchIcon(entry.color()));
                lbl.setIconTextGap(7);
                lbl.setBorder(new EmptyBorder(3, 5, 3, 5));
            }
            return lbl;
        }
    }

    private record SwatchIcon(Color color) implements Icon {
        @Override public int getIconWidth() { return 14; }
        @Override public int getIconHeight() { return 14; }
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.fillRoundRect(x, y + 1, 13, 12, 4, 4);
                g2.setColor(color.darker());
                g2.drawRoundRect(x, y + 1, 13, 12, 4, 4);
            } finally {
                g2.dispose();
            }
        }
    }

    /** Rounded pill button with a colored left accent bar, matching BlockLayout v2.0 design language. */
    static final class AccentCardButton extends JToggleButton {
        private final Color accent;

        AccentCardButton(String title, Color accent, String tooltip) {
            super(title);
            this.accent = accent;
            setFocusPainted(false);
            setContentAreaFilled(false);
            setHorizontalAlignment(SwingConstants.LEFT);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setFont(getFont().deriveFont(Font.BOLD, 11.5f));
            setBorder(new EmptyBorder(5, 13, 5, 6));
            setToolTipText(tooltip);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth(), h = getHeight();
                Color baseBg = UIManager.getColor("Panel.background");
                boolean dark = baseBg != null && (baseBg.getRed() + baseBg.getGreen() + baseBg.getBlue()) < 360;
                if (isSelected()) {
                    g2.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), dark ? 72 : 42));
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 9, 9);
                    g2.setColor(accent);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, 9, 9);
                } else {
                    g2.setColor(dark ? new Color(52, 57, 66) : new Color(248, 250, 253));
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 9, 9);
                    g2.setColor(dark ? new Color(78, 86, 100) : new Color(214, 220, 230));
                    g2.drawRoundRect(0, 0, w - 1, h - 1, 9, 9);
                }
                g2.setColor(accent);
                g2.fillRoundRect(4, 5, 4, Math.max(8, h - 10), 4, 4);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /** Status label that wraps long messages cleanly to the current panel width. */
    private static final class StatusLabel extends JLabel {
        private String raw;
        private int wrapWidth;

        StatusLabel(String text) {
            super();
            setRaw(text);
        }

        @Override public void setText(String text) { setRaw(text); }

        private void setRaw(String text) {
            raw = text == null ? "" : text;
            setToolTipText(raw);
            applyWrap();
        }

        @Override
        public void setBounds(int x, int y, int w, int h) {
            if (w > 20 && w != wrapWidth) {
                wrapWidth = w;
                applyWrap();
            }
            super.setBounds(x, y, w, h);
        }

        private void applyWrap() {
            int css = Math.max(90, (wrapWidth > 0 ? wrapWidth : 240) * 3 / 4);
            super.setText("<html><body style='width:" + css + "px'>" + escape(raw) + "</body></html>");
        }

        private static String escape(String text) {
            return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>");
        }
    }
}
