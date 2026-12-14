package org.openstreetmap.josm.plugins.blocklayout;

import java.awt.AWTEvent;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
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
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.event.ChangeListener;
import org.openstreetmap.josm.gui.dialogs.ToggleDialog;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Modernized Planning & Building Layout Studio panel for JOSM.
 * Combines OFMP's 8 real-world block template generators with CN-2023 regulatory housing/shop/industrial/greenery tools.
 */
public final class BlockLayoutPanel extends ToggleDialog {

    public enum ActiveMode {
        OFMP_FABRIC,
        HOUSING,
        SHOPS,
        FACTORIES,
        GREENERY,
        STREET_TREES
    }

    private static final String PREFIX = System.getProperty("blocklayout.testPreferencePrefix", "blocklayout.");
    private static final Map<String, LayoutSettings> PRESETS = presets();

    // ── OFMP Urban Fabric controls (Tab 0: 肌理) ─────────────────────────────
    final Map<OfmpStyleMatcher.Style, StyleCardButton> styleButtons = new EnumMap<>(OfmpStyleMatcher.Style.class);
    final JLabel styleHintLabel = new JLabel();
    final JCheckBox ofmpAutoMatch = new JCheckBox("按控规/用地标签自动匹配肌理", true);
    final JCheckBox ofmpWithGreenery = new JCheckBox("自动在建筑院落配建乔木与草坪", false);
    final JCheckBox ofmpAllowSplit = new JCheckBox("允许大/异形街区多模板智能拼合", true);
    final JSpinner ofmpSetback = number(1.5, 0.0, 50.0, 0.5);
    final JSpinner ofmpRoadClearance = number(1.5, 0.0, 30.0, 0.5);
    final JComboBox<String> ofmpHeightMode = new JComboBox<>(new String[]{
            "智能按体量与业态推断",
            "自定义随机层数与层高"
    });
    final JSpinner ofmpMinLevels = number(5, 1, 80, 1);
    final JSpinner ofmpMaxLevels = number(8, 1, 80, 1);
    final JSpinner ofmpFloorHeight = number(3.1, 2.4, 12.0, 0.1);
    final JSpinner ofmpHandshakePct = number(22, 0, 38, 2);
    final JComboBox<String> ofmpTagPolicy = new JComboBox<>(new String[]{
            "自动（按肌理赋予真实分类）",
            "building=residential",
            "building=apartments",
            "building=commercial",
            "building=office",
            "building=industrial",
            "building=yes"
    });
    final JSpinner ofmpSeed = number(101, 0, 9999999, 1);
    private OfmpStyleMatcher.Style selectedOfmpStyle = OfmpStyleMatcher.Style.CHINA;

    // ── Regulatory Housing controls (Tab 1: 住宅) ────────────────────────────
    final JComboBox<String> preset = new JComboBox<>(new String[]{"自定义 / 上次参数", "多层住宅小区", "中高层住宅", "高层住宅"});
    final JSpinner width = number(12, 1, 500, 1), length = number(48, 1, 500, 1), height = number(18, 1, 1000, 1);
    final JSpinner endSetback = number(6, 0, 10000, 1), sideClearance = number(12, 0, 10000, 1), rowSpacing = number(24, 0, 10000, 1);
    final JCheckBox sunSpacing = new JCheckBox("按高度×日照距离系数增大排距", false);
    final JSpinner sunFactor = number(1.5, 0, 100, 0.1);
    final JCheckBox staggered = new JCheckBox("隔行错列", false);
    final JComboBox<String> buildingTag = new JComboBox<>(new String[]{"building=apartments", "building=residential", "building=yes"});
    final JCheckBox useSample = new JCheckBox("使用所选建筑作为样板轮廓", false);

    // ── Legacy / programmatic mode toggles (kept synced with tabs) ───────────
    final JCheckBox communityShops = new JCheckBox("生成社区底商围合", false);
    final JCheckBox factoryMode = new JCheckBox("生成工业厂房", false);
    final JCheckBox factoryRoads = new JCheckBox("同时生成工业 service 通道", false);
    final JSpinner factoryRoadWidth = number(6, 3, 20, 0.5), factoryRoadClearance = number(3, 0, 30, 0.5);
    final JTabbedPane tabs = new JTabbedPane();

    // ── Shops controls (Tab 2: 底商) ─────────────────────────────────────────
    final JComboBox<PodiumShopGeometry.StyleMode> shopStyleMode = new JComboBox<>(PodiumShopGeometry.StyleMode.values());
    final JSpinner shopSetback = number(2.5, 0, 100, 0.5), shopDepth = number(9.0, 2.5, 100, 0.5),
            shopHeight = number(8.0, 1, 100, 0.5), shopRoadClearance = number(3.0, 0, 100, 0.5);
    final JSpinner shopCornerSetback = number(8.0, 0, 120, 1.0), shopMinLength = number(14.0, 6.0, 200, 1.0);
    final JCheckBox shopSkipServiceEdges = new JCheckBox("跳过仅临 service 小巷的背街边", false);
    final JComboBox<String> chamfer = new JComboBox<>(new String[]{"30°端部倒角", "45°端部倒角"});

    // ── Factories controls (Tab 3: 工业) ─────────────────────────────────────
    final JSpinner factoryMinWidth = number(12, 5, 100, 1), factoryMaxWidth = number(24, 5, 150, 1),
            factoryMinLength = number(30, 10, 200, 1), factoryMaxLength = number(60, 10, 300, 1),
            factoryFloorHeight = number(6, 3, 20, 0.5), factoryMinLevels = number(1, 1, 12, 1),
            factoryMaxLevels = number(2, 1, 12, 1), factorySetback = number(8, 0, 100, 1),
            factoryGap = number(8, 0, 100, 1), factoryRowGap = number(15, 0, 100, 1),
            factorySeed = number(42, 0, 1000000, 1), factoryGroupSize = number(3, 0, 10, 1);

    // ── Greenery controls (Tab 4: 绿化) ──────────────────────────────────────
    final JCheckBox greeneryMode = new JCheckBox("生成居住区绿化", false);
    final JCheckBox greenTrees = new JCheckBox("配植景观乔木（树列与树丛组团）", true);
    final JComboBox<GreeneryGeometry.TreePattern> greenTreePattern = new JComboBox<>(GreeneryGeometry.TreePattern.values());
    final JSpinner greenTreeSpacing = number(8.5, 2.0, 40.0, 0.5);
    final JCheckBox greenGardens = new JCheckBox("绿地草坪面（自动合并与钝角圆滑）", true);
    final JComboBox<GreeneryGeometry.GreenPalette> greenPalette = new JComboBox<>(GreeneryGeometry.GreenPalette.values());
    final JSpinner greenMinPatchArea = number(25.0, 1.0, 2000.0, 5.0);
    final JCheckBox greenPool = new JCheckBox("景观水池", false);
    final JSpinner greenPoolRadius = number(5.0, 2.0, 30.0, 0.5);
    final JCheckBox greenAvoidService = new JCheckBox("避让内部及贴边 service 服务道路", true);
    final JCheckBox greenAvoidOuterRoads = new JCheckBox("避让外围市政干道（沿街退绿缓冲）", true);
    final JSpinner greenPerimeterSetback = number(2.5, 0.0, 30.0, 0.5);
    final JSpinner greenBuildingClearance = number(1.8, 0.0, 20.0, 0.5);
    final JSpinner greenRoadClearance = number(1.8, 0.0, 20.0, 0.5);
    final JSpinner greenSeed = number(42, 0, 1000000, 1);

    // ── Street tree controls (Developer tab) ─────────────────────────────────
    final JCheckBox streetTreeMode = new JCheckBox("生成行道树", false);
    final JComboBox<String> treeMode = new JComboBox<>(new String[]{"地块内service道路", "选中道路"});
    final JSpinner treeSpacing = number(6.0, 4.0, 20.0, 0.5), treeOffset = number(2.0, 0, 20.0, 0.5);
    final JCheckBox treeDoubleSide = new JCheckBox("道路双侧种植", true);

    // ── Shared direction & sticky dock controls ──────────────────────────────
    final JButton pickEdge = new JButton("拾取边方向"), resetEdge = new JButton("默认轴向");
    final JLabel directionStatus = new JLabel("排列方向：默认地图轴向");
    final JCheckBox autoPreview = new JCheckBox("选地块/调参自动实时预览", true);
    final JButton clearInteriorButton = new JButton("清空地块内点线");
    final JButton previewButton = new JButton("刷新预览");
    final JButton rerollButton = new JButton("换一批 (R)");
    final JButton commitButton = new JButton("确认落图");
    final JLabel status = new JLabel("选择闭合地块即可自动预览（R 键换方案，左键确认）。");
    final JLabel selectionHint = new JLabel("支持单选或多选闭合地块；控规模式下自动按用地类型混排。");

    private BlockLayoutMode mode;
    private boolean loading;
    private boolean syncingTabs;
    private final boolean devMode = Boolean.getBoolean("blocklayout.dev");
    private ActiveMode activeMode = ActiveMode.OFMP_FABRIC;
    private String activePreset = "自定义 / 上次参数";
    private final AWTEventListener shortcutShield = this::shieldShortcuts;

    public BlockLayoutPanel() {
        super("控规与建筑生成工作台", "edit", "融合 OFMP 八大真实街区肌理与控规日照排布的建筑生成工作台", null, 390);
        preferencePrefix = "blocklayout";
        isShowing = Config.getPref().getBoolean(preferencePrefix + ".visible", false);
        isDocked = Config.getPref().getBoolean(preferencePrefix + ".docked", true);
        isCollapsed = Config.getPref().getBoolean(preferencePrefix + ".minimized", false);

        tabs.putClientProperty("JTabbedPane.tabType", "card");
        tabs.setFont(tabs.getFont().deriveFont(Font.BOLD, 12f));

        // 1. Tab 0: ✨ 肌理 (OFMP Engine)
        JComponent ofmpTab = buildOfmpTab();

        // 2. Tab 1: 住宅 (Regulatory Sun-Spacing Housing)
        JComponent housingTab = buildHousingTab();

        // 3. Tab 2: 底商 (Perimeter Retail)
        JComponent shopsTab = buildShopsTab();

        // 4. Tab 3: 工业 (Industrial Park)
        JComponent factoriesTab = buildFactoriesTab();

        // 5. Tab 4: 绿化 (Courtyard Greenery)
        JComponent greeneryTab = buildGreeneryTab();

        tabs.addTab("肌理生成", ofmpTab);
        tabs.addTab("住宅", housingTab);
        tabs.addTab("底商", shopsTab);
        tabs.addTab("工业", factoriesTab);
        tabs.addTab("绿化", greeneryTab);

        if (devMode) {
            JPanel trees = createStackPanel();
            JPanel treeCard = createSectionCard("行道树批量种植");
            int row = 0;
            addFullRow(treeCard, row++, streetTreeMode);
            addRow(treeCard, row++, "目标道路", treeMode);
            addRow(treeCard, row++, "株距（米）", treeSpacing);
            addRow(treeCard, row++, "路缘偏移（米）", treeOffset);
            addFullRow(treeCard, row++, treeDoubleSide);
            trees.add(treeCard);
            tabs.addTab("行道树", wrapTabScroll(trees));
        }

        // Sticky Bottom Dock: always accessible without scrolling!
        JPanel bottomDock = buildStickyDock();

        JPanel body = new JPanel(new BorderLayout(0, 0));
        body.add(tabs, BorderLayout.CENTER);
        body.add(bottomDock, BorderLayout.SOUTH);
        createLayout(body, false, null);

        wireListeners();
        loadLastSettings();
        Toolkit.getDefaultToolkit().addAWTEventListener(shortcutShield, AWTEvent.KEY_EVENT_MASK);
    }

    private JComponent buildOfmpTab() {
        JPanel stack = createStackPanel();

        // Card 1: 5x2 Visual Style Grid (10 localized & global fabric presets)
        JPanel styleCard = createSectionCard("街区肌理模板库（OFMP 真实街区引擎）");
        styleCard.setLayout(new BorderLayout(0, 6));
        JPanel grid = new JPanel(new GridLayout(5, 2, 6, 5));
        grid.setOpaque(false);
        ButtonGroup group = new ButtonGroup();
        for (OfmpStyleMatcher.Style st : OfmpStyleMatcher.allStyles()) {
            StyleCardButton btn = new StyleCardButton(st);
            group.add(btn);
            styleButtons.put(st, btn);
            btn.addActionListener(e -> {
                selectedOfmpStyle = st;
                updateStyleSelectionVisuals();
                settingsChanged();
            });
            grid.add(btn);
        }
        styleHintLabel.setFont(styleHintLabel.getFont().deriveFont(11.5f));
        styleHintLabel.setBorder(new EmptyBorder(2, 2, 0, 2));
        styleCard.add(grid, BorderLayout.CENTER);
        styleCard.add(styleHintLabel, BorderLayout.SOUTH);
        stack.add(styleCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 2: Smart Regulatory Planning Link
        JPanel smartCard = createSectionCard("控规联动与院落景观");
        int row = 0;
        ofmpAutoMatch.setToolTipText("自动识别 BlockFill 填充的 CN-2023 国标用地编码（如 0701住宅/0703宅基地/0901商业/0902商务/1001工业）及常规 landuse 标签");
        addFullRow(smartCard, row++, ofmpAutoMatch);
        addFullRow(smartCard, row++, ofmpWithGreenery);
        addFullRow(smartCard, row++, ofmpAllowSplit);
        stack.add(smartCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 3: Skyline Height & Cantonese Urban-Village Handshake Tuning
        JPanel heightCard = createSectionCard("天际线高度与握手楼微调");
        row = 0;
        ofmpHeightMode.setPrototypeDisplayValue("智能按体量与业态推断");
        ofmpHeightMode.setToolTipText("智能模式按风格×基底面积×长宽比自动生成真实层数与高度；切换自定义可锁定随机层数区间与层高");
        addRow(heightCard, row++, "高度生成策略", ofmpHeightMode);

        JPanel levelRangeBox = new JPanel(new GridBagLayout());
        levelRangeBox.setOpaque(false);
        GridBagConstraints lg = new GridBagConstraints();
        lg.gridy = 0;
        lg.fill = GridBagConstraints.HORIZONTAL;
        lg.gridx = 0;
        lg.weightx = 0.5;
        levelRangeBox.add(ofmpMinLevels, lg);
        lg.gridx = 1;
        lg.weightx = 0;
        lg.insets = new Insets(0, 4, 0, 4);
        levelRangeBox.add(new JLabel("~"), lg);
        lg.gridx = 2;
        lg.weightx = 0.5;
        lg.insets = new Insets(0, 0, 0, 0);
        levelRangeBox.add(ofmpMaxLevels, lg);
        addRow(heightCard, row++, "随机层数区间", levelRangeBox);
        addRow(heightCard, row++, "标准层高（米）", ofmpFloorHeight);

        ofmpHandshakePct.setToolTipText("针对「华南城中村/握手楼」：保持建筑直角与最小 0.85m 冷巷净距前提下，将宅基地向外贴线膨胀满铺");
        addRow(heightCard, row++, "握手楼膨胀（%）", ofmpHandshakePct);
        stack.add(heightCard);
        stack.add(Box.createVerticalStrut(6));

        // Card 4: Fine Parameters
        JPanel paramCard = createSectionCard("边界退让与标签策略");
        row = 0;
        ofmpTagPolicy.setPrototypeDisplayValue("自动（按肌理赋予真实分类）");
        addRow(paramCard, row++, "地块退界（米）", ofmpSetback);
        addRow(paramCard, row++, "内部支路退让（米）", ofmpRoadClearance);
        addRow(paramCard, row++, "建筑标签策略", ofmpTagPolicy);
        addRow(paramCard, row++, "方案随机种子", ofmpSeed);
        stack.add(paramCard);

        updateStyleSelectionVisuals();
        return wrapTabScroll(stack);
    }

    private JComponent buildHousingTab() {
        JPanel stack = createStackPanel();

        JPanel mainCard = createSectionCard("国标日照住宅排布");
        int row = 0;
        addRow(mainCard, row++, "住宅预设", preset);
        addRow(mainCard, row++, "短边进深（米）", width);
        addRow(mainCard, row++, "长边面宽（米）", length);
        addRow(mainCard, row++, "建筑高度（米）", height);
        addRow(mainCard, row++, "端部退界（米）", endSetback);
        addRow(mainCard, row++, "山墙间距（米）", sideClearance);
        addRow(mainCard, row++, "最小排距（米）", rowSpacing);
        addRow(mainCard, row++, "日照间距系数", sunFactor);
        addRow(mainCard, row++, "生成标签", buildingTag);
        addFullRow(mainCard, row++, sunSpacing);
        addFullRow(mainCard, row++, staggered);
        addFullRow(mainCard, row++, useSample);
        stack.add(mainCard);
        stack.add(Box.createVerticalStrut(6));

        JPanel dirCard = createSectionCard("阵列朝向控制");
        JPanel btnRow = new JPanel(new GridLayout(1, 2, 6, 0));
        btnRow.setOpaque(false);
        btnRow.add(pickEdge);
        btnRow.add(resetEdge);
        row = 0;
        addFullRow(dirCard, row++, btnRow);
        addFullRow(dirCard, row++, directionStatus);
        stack.add(dirCard);

        JTextArea note = new JTextArea("提示：三类住宅预设与自定义参数各自独立记忆。开启日照间距系数后将按高度自动放大南北排距。");
        note.setLineWrap(true);
        note.setWrapStyleWord(true);
        note.setEditable(false);
        note.setOpaque(false);
        note.setFont(note.getFont().deriveFont(11f));
        note.setBorder(new EmptyBorder(6, 4, 2, 4));
        stack.add(note);

        return wrapTabScroll(stack);
    }

    private JComponent buildShopsTab() {
        JPanel stack = createStackPanel();
        JPanel card = createSectionCard("沿街连续底商与商业裙房");
        int row = 0;
        addFullRow(card, row++, communityShops);
        addRow(card, row++, "裙房组织形态", shopStyleMode);
        addRow(card, row++, "沿街红线后退（米）", shopSetback);
        addRow(card, row++, "标准底商进深（米）", shopDepth);
        addRow(card, row++, "裙房建筑高度（米）", shopHeight);
        addRow(card, row++, "路口转角退让（米）", shopCornerSetback);
        addRow(card, row++, "出入口断开净距（米）", shopRoadClearance);
        addRow(card, row++, "单段最小面宽（米）", shopMinLength);
        addFullRow(card, row++, shopSkipServiceEdges);
        stack.add(card);

        JTextArea tip = new JTextArea("说明：连续链接平滑街面并在小区车行出入口垂直收头；路口自动按夹角计算视距退让，内侧建筑采用整段避让或阶梯裙房贴合，彻底消除锯齿碎边。");
        tip.setLineWrap(true);
        tip.setWrapStyleWord(true);
        tip.setEditable(false);
        tip.setOpaque(false);
        tip.setFont(tip.getFont().deriveFont(11f));
        tip.setBorder(new EmptyBorder(6, 4, 2, 4));
        stack.add(tip);
        return wrapTabScroll(stack);
    }

    private JComponent buildFactoriesTab() {
        JPanel stack = createStackPanel();
        JPanel card = createSectionCard("标准工业厂房阵列");
        int row = 0;
        addFullRow(card, row++, factoryMode);
        if (devMode) {
            addFullRow(card, row++, factoryRoads);
            addRow(card, row++, "园区路宽（米）", factoryRoadWidth);
            addRow(card, row++, "道路退距（米）", factoryRoadClearance);
        }
        addRow(card, row++, "最小跨度（米）", factoryMinWidth);
        addRow(card, row++, "最大跨度（米）", factoryMaxWidth);
        addRow(card, row++, "最小长边（米）", factoryMinLength);
        addRow(card, row++, "最大长边（米）", factoryMaxLength);
        addRow(card, row++, "标准层高（米）", factoryFloorHeight);
        addRow(card, row++, "最少层数", factoryMinLevels);
        addRow(card, row++, "最多层数", factoryMaxLevels);
        addRow(card, row++, "地块退界（米）", factorySetback);
        addRow(card, row++, "同排间距（米）", factoryGap);
        addRow(card, row++, "排间通道（米）", factoryRowGap);
        addRow(card, row++, "联排最大栋数", factoryGroupSize);
        addRow(card, row++, "随机种子", factorySeed);
        stack.add(card);
        return wrapTabScroll(stack);
    }

    private JComponent buildGreeneryTab() {
        JPanel stack = createStackPanel();
        JPanel card = createSectionCard("地块景观绿化配建");
        int row = 0;
        addFullRow(card, row++, greeneryMode);
        addFullRow(card, row++, greenTrees);
        greenTreePattern.setPrototypeDisplayValue(GreeneryGeometry.TreePattern.NATURAL_MIX);
        greenTreePattern.setToolTipText("树列沿道路与草坪长边礼仪排布（≥3棵成列），树丛按3–7棵自然围合并自动在草坪中心留出阳光留白");
        addRow(card, row++, "乔木组织形态", greenTreePattern);
        addRow(card, row++, "乔木基准株距（米）", greenTreeSpacing);
        addFullRow(card, row++, greenGardens);
        greenPalette.setPrototypeDisplayValue(GreeneryGeometry.GreenPalette.SMART_HIERARCHY);
        greenPalette.setToolTipText("<html>智能生态分层：密树丛→natural=wood，主草坪→landuse=grass，水畔/大草甸→natural=grassland，小游园→leisure=garden<br>"
                + "现代极简双色：仅 grass + wood<br>自然野趣公园：wood + grassland<br>经典统一游园：全部 leisure=garden</html>");
        addRow(card, row++, "绿地色彩层次", greenPalette);
        addRow(card, row++, "绿地最小面积（㎡）", greenMinPatchArea);
        addFullRow(card, row++, greenPool);
        addRow(card, row++, "水池近似半径（米）", greenPoolRadius);
        addFullRow(card, row++, greenAvoidService);
        addFullRow(card, row++, greenAvoidOuterRoads);
        addRow(card, row++, "地块红线退绿（米）", greenPerimeterSetback);
        addRow(card, row++, "建筑退绿距离（米）", greenBuildingClearance);
        addRow(card, row++, "道路退绿距离（米）", greenRoadClearance);
        addRow(card, row++, "随机种子", greenSeed);
        stack.add(card);
        return wrapTabScroll(stack);
    }

    private JPanel buildStickyDock() {
        JPanel dock = new JPanel();
        dock.setLayout(new BoxLayout(dock, BoxLayout.Y_AXIS));
        Color sep = UIManager.getColor("Component.borderColor");
        if (sep == null) sep = new Color(180, 185, 195);
        dock.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, sep),
                new EmptyBorder(6, 8, 6, 8)));

        Color panelBg = UIManager.getColor("Panel.background");
        boolean dark = panelBg != null && (panelBg.getRed() + panelBg.getGreen() + panelBg.getBlue()) < 360;

        JPanel topRow = new JPanel(new BorderLayout(4, 0));
        topRow.setOpaque(false);
        autoPreview.setFont(autoPreview.getFont().deriveFont(11.5f));
        clearInteriorButton.setFocusPainted(false);
        clearInteriorButton.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        clearInteriorButton.setFont(clearInteriorButton.getFont().deriveFont(Font.BOLD, 11.5f));
        clearInteriorButton.setForeground(dark ? new Color(246, 128, 128) : new Color(188, 48, 48));
        clearInteriorButton.setMargin(new Insets(2, 8, 2, 8));
        clearInteriorButton.setToolTipText("删除当前选中闭合地块内部的所有建筑、绿化、内部支路、树点/POI与多边形关系（保留地块本身与外围道路共用节点，Ctrl+Z 撤销）");
        topRow.add(autoPreview, BorderLayout.WEST);
        topRow.add(clearInteriorButton, BorderLayout.EAST);
        dock.add(topRow);
        dock.add(Box.createVerticalStrut(5));

        JPanel actions = new JPanel(new GridLayout(1, 3, 6, 0));
        actions.setOpaque(false);
        styleActionButton(previewButton, new Color(56, 124, 214), false);
        styleActionButton(rerollButton, new Color(214, 122, 46), false);
        styleActionButton(commitButton, new Color(46, 152, 98), true);

        previewButton.setToolTipText("对当前选中的闭合地块计算并显示预览（快捷键 Space）");
        rerollButton.setToolTipText("更换随机种子并立即生成新一版方案（快捷键 R）");
        commitButton.setToolTipText("将当前预览写入地图图层（也可直接在地图上左键点击确认，Ctrl+Z 撤销）");

        actions.add(previewButton);
        actions.add(rerollButton);
        actions.add(commitButton);
        dock.add(actions);
        dock.add(Box.createVerticalStrut(5));

        JPanel statusBox = new JPanel(new BorderLayout(4, 2));
        statusBox.setBackground(dark ? new Color(42, 47, 56) : new Color(241, 245, 251));
        statusBox.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(dark ? new Color(68, 76, 90) : new Color(214, 224, 238), 1, true),
                new EmptyBorder(5, 7, 5, 7)));
        status.setFont(status.getFont().deriveFont(11.5f));
        statusBox.add(status, BorderLayout.CENTER);
        dock.add(statusBox);

        return dock;
    }

    private static void styleActionButton(JButton btn, Color accent, boolean primary) {
        btn.setFocusPainted(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.setFont(btn.getFont().deriveFont(Font.BOLD, 12f));
        btn.setMargin(new Insets(5, 6, 5, 6));
        if (primary) {
            btn.setBackground(accent);
            btn.setForeground(Color.WHITE);
            btn.setOpaque(true);
        }
    }

    private void wireListeners() {
        clearInteriorButton.addActionListener(e -> {
            try {
                if (mode != null) {
                    mode.clearSelectedParcelsInterior();
                } else if (org.openstreetmap.josm.gui.MainApplication.getLayerManager() != null) {
                    org.openstreetmap.josm.data.osm.DataSet ds =
                            org.openstreetmap.josm.gui.MainApplication.getLayerManager().getEditDataSet();
                    ParcelCleaner.ClearResult res = ParcelCleaner.buildClearCommand(ds);
                    if (!res.hasChanges()) {
                        message("所选地块内部已是净地，没有可清理的点线。");
                    } else {
                        org.openstreetmap.josm.data.UndoRedoHandler.getInstance().add(res.command());
                        message("已清空 " + res.parcelCount() + " 个地块内 "
                                + res.deletedWays() + " 条线、" + res.deletedNodes() + " 个点"
                                + (res.deletedRelations() > 0 ? "、" + res.deletedRelations() + " 个关系" : "")
                                + "（Ctrl+Z 可撤销）。");
                    }
                }
            } catch (RuntimeException ex) {
                message(ex.getMessage());
            }
        });
        previewButton.addActionListener(e -> {
            try {
                if (mode != null) mode.startPreview();
            } catch (RuntimeException ex) {
                message(ex.getMessage());
            }
        });
        rerollButton.addActionListener(e -> rerollSeedAndPreview());
        commitButton.addActionListener(e -> {
            if (mode != null) mode.commitCurrentPreview();
        });

        tabs.addChangeListener(e -> {
            if (loading || syncingTabs) return;
            syncingTabs = true;
            try {
                int idx = tabs.getSelectedIndex();
                switch (idx) {
                    case 0 -> setActiveModeInternal(ActiveMode.OFMP_FABRIC);
                    case 1 -> setActiveModeInternal(ActiveMode.HOUSING);
                    case 2 -> setActiveModeInternal(ActiveMode.SHOPS);
                    case 3 -> setActiveModeInternal(ActiveMode.FACTORIES);
                    case 4 -> setActiveModeInternal(ActiveMode.GREENERY);
                    case 5 -> setActiveModeInternal(ActiveMode.STREET_TREES);
                    default -> setActiveModeInternal(ActiveMode.OFMP_FABRIC);
                }
            } finally {
                syncingTabs = false;
            }
            settingsChanged();
        });

        ChangeListener changed = e -> {
            if (!loading) settingsChanged();
        };
        for (JSpinner spinner : new JSpinner[]{
                ofmpSetback, ofmpRoadClearance, ofmpMinLevels, ofmpMaxLevels, ofmpFloorHeight, ofmpHandshakePct, ofmpSeed,
                width, length, height, endSetback, sideClearance, rowSpacing, sunFactor,
                shopSetback, shopDepth, shopHeight, shopRoadClearance, shopCornerSetback, shopMinLength,
                factoryRoadWidth, factoryRoadClearance, factoryMinWidth, factoryMaxWidth,
                factoryMinLength, factoryMaxLength, factoryFloorHeight, factoryMinLevels,
                factoryMaxLevels, factorySetback, factoryGap, factoryRowGap, factorySeed, factoryGroupSize,
                greenTreeSpacing, greenMinPatchArea, greenPoolRadius, greenPerimeterSetback, greenBuildingClearance, greenRoadClearance, greenSeed,
                treeSpacing, treeOffset
        }) {
            spinner.addChangeListener(changed);
            spinner.addMouseWheelListener(e -> wheelAdjust(spinner, e));
            spinner.getEditor().addMouseWheelListener(e -> wheelAdjust(spinner, e));
        }

        ofmpAutoMatch.addActionListener(e -> {
            updateOfmpSubcontrolsState();
            settingsChanged();
        });
        ofmpWithGreenery.addActionListener(e -> settingsChanged());
        ofmpAllowSplit.addActionListener(e -> settingsChanged());
        ofmpHeightMode.addActionListener(e -> {
            updateOfmpSubcontrolsState();
            settingsChanged();
        });
        ofmpTagPolicy.addActionListener(e -> settingsChanged());
        autoPreview.addActionListener(e -> {
            saveSettings();
            if (autoPreview.isSelected() && mode != null) mode.requestAutoPreview();
        });

        sunSpacing.addActionListener(e -> settingsChanged());
        staggered.addActionListener(e -> settingsChanged());
        buildingTag.addActionListener(e -> settingsChanged());
        preset.addActionListener(e -> {
            if (!loading) applyPreset((String) preset.getSelectedItem());
        });

        useSample.addActionListener(e -> {
            if (useSample.isSelected()) {
                syncingTabs = true;
                try {
                    setActiveModeInternal(ActiveMode.HOUSING);
                    tabs.setSelectedIndex(1);
                } finally {
                    syncingTabs = false;
                }
            }
            communityShops.setEnabled(!useSample.isSelected());
            selectionHint.setText(useSample.isSelected()
                    ? "地块输入：选择闭合地块 way，并额外选择一个闭合 building way 作为样板。"
                    : "地块输入：只选择闭合地块 way。样板模式再额外选择一个 building way。");
            settingsChanged();
        });

        communityShops.addActionListener(e -> {
            syncingTabs = true;
            try {
                if (communityShops.isSelected()) {
                    useSample.setSelected(false);
                    setActiveModeInternal(ActiveMode.SHOPS);
                    tabs.setSelectedIndex(2);
                } else if (activeMode == ActiveMode.SHOPS) {
                    setActiveModeInternal(ActiveMode.HOUSING);
                }
                useSample.setEnabled(!communityShops.isSelected());
            } finally {
                syncingTabs = false;
            }
            settingsChanged();
        });

        factoryMode.addActionListener(e -> {
            syncingTabs = true;
            try {
                if (factoryMode.isSelected()) {
                    useSample.setSelected(false);
                    setActiveModeInternal(ActiveMode.FACTORIES);
                    tabs.setSelectedIndex(3);
                } else if (activeMode == ActiveMode.FACTORIES) {
                    setActiveModeInternal(ActiveMode.HOUSING);
                }
            } finally {
                syncingTabs = false;
            }
            settingsChanged();
        });
        factoryRoads.addActionListener(e -> settingsChanged());
        shopStyleMode.addActionListener(e -> settingsChanged());
        shopSkipServiceEdges.addActionListener(e -> settingsChanged());
        chamfer.addActionListener(e -> settingsChanged());

        greeneryMode.addActionListener(e -> {
            syncingTabs = true;
            try {
                if (greeneryMode.isSelected()) {
                    useSample.setSelected(false);
                    setActiveModeInternal(ActiveMode.GREENERY);
                    tabs.setSelectedIndex(4);
                } else if (activeMode == ActiveMode.GREENERY) {
                    setActiveModeInternal(ActiveMode.HOUSING);
                }
            } finally {
                syncingTabs = false;
            }
            settingsChanged();
        });
        greenTrees.addActionListener(e -> settingsChanged());
        greenTreePattern.addActionListener(e -> settingsChanged());
        greenGardens.addActionListener(e -> settingsChanged());
        greenPalette.addActionListener(e -> settingsChanged());
        greenPool.addActionListener(e -> settingsChanged());
        greenAvoidService.addActionListener(e -> settingsChanged());
        greenAvoidOuterRoads.addActionListener(e -> settingsChanged());

        streetTreeMode.addActionListener(e -> {
            syncingTabs = true;
            try {
                if (streetTreeMode.isSelected()) {
                    setActiveModeInternal(ActiveMode.STREET_TREES);
                    if (devMode && tabs.getTabCount() > 5) tabs.setSelectedIndex(5);
                } else if (activeMode == ActiveMode.STREET_TREES) {
                    setActiveModeInternal(ActiveMode.HOUSING);
                }
            } finally {
                syncingTabs = false;
            }
            settingsChanged();
        });
        treeMode.addActionListener(e -> settingsChanged());
        treeDoubleSide.addActionListener(e -> settingsChanged());

        pickEdge.addActionListener(e -> {
            if (mode != null) mode.beginDirectionPick();
        });
        resetEdge.addActionListener(e -> {
            if (mode != null) mode.resetDirection();
        });
    }

    private void setActiveModeInternal(ActiveMode next) {
        this.activeMode = next;
        communityShops.setSelected(next == ActiveMode.SHOPS);
        factoryMode.setSelected(next == ActiveMode.FACTORIES);
        greeneryMode.setSelected(next == ActiveMode.GREENERY);
        streetTreeMode.setSelected(next == ActiveMode.STREET_TREES);
        useSample.setEnabled(next != ActiveMode.SHOPS);
    }

    void rerollSeedAndPreview() {
        long next = ThreadLocalRandom.current().nextLong(1, 999999);
        loading = true;
        try {
            switch (activeMode) {
                case OFMP_FABRIC -> ofmpSeed.setValue((double) next);
                case FACTORIES -> factorySeed.setValue((double) next);
                case GREENERY -> greenSeed.setValue((double) next);
                default -> {
                    ofmpSeed.setValue((double) next);
                    greenSeed.setValue((double) next);
                }
            }
        } finally {
            loading = false;
        }
        saveSettings();
        if (mode != null) {
            mode.startPreview();
        }
    }

    private void updateStyleSelectionVisuals() {
        for (Map.Entry<OfmpStyleMatcher.Style, StyleCardButton> entry : styleButtons.entrySet()) {
            boolean sel = entry.getKey() == selectedOfmpStyle;
            entry.getValue().setSelected(sel);
            entry.getValue().repaint();
        }
        styleHintLabel.setText("<html>" + selectedOfmpStyle.label() + "：" + selectedOfmpStyle.hint() + "</html>");
        updateOfmpSubcontrolsState();
    }

    private void updateOfmpSubcontrolsState() {
        boolean customHeight = ofmpHeightMode.getSelectedIndex() == 1;
        ofmpMinLevels.setEnabled(customHeight);
        ofmpMaxLevels.setEnabled(customHeight);
        ofmpFloorHeight.setEnabled(customHeight);
        boolean handshakeApplicable = selectedOfmpStyle == OfmpStyleMatcher.Style.URBAN_VILLAGE || ofmpAutoMatch.isSelected();
        ofmpHandshakePct.setEnabled(handshakeApplicable);
    }

    private static JPanel createStackPanel() {
        JPanel p = new JPanel() {
            @Override
            public Dimension getPreferredSize() {
                Dimension d = super.getPreferredSize();
                java.awt.Container parent = getParent();
                if (parent instanceof javax.swing.JViewport vp && vp.getWidth() > 0) {
                    d.width = vp.getWidth();
                }
                return d;
            }
        };
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(new EmptyBorder(8, 8, 8, 8));
        return p;
    }

    private static JScrollPane wrapTabScroll(JPanel content) {
        JPanel northWrap = new JPanel(new BorderLayout()) {
            @Override
            public Dimension getPreferredSize() {
                Dimension d = super.getPreferredSize();
                java.awt.Container parent = getParent();
                if (parent instanceof javax.swing.JViewport vp && vp.getWidth() > 0) {
                    d.width = vp.getWidth();
                }
                return d;
            }
        };
        northWrap.add(content, BorderLayout.NORTH);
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
        Toolkit.getDefaultToolkit().removeAWTEventListener(shortcutShield);
        super.destroy();
    }

    private static Map<String, LayoutSettings> presets() {
        Map<String, LayoutSettings> m = new LinkedHashMap<>();
        m.put("多层住宅小区", new LayoutSettings(12, 48, 18, 6, 12, 24, false, 1.5, false, "apartments"));
        m.put("中高层住宅", new LayoutSettings(14, 52, 36, 8, 14, 36, true, 1.5, true, "apartments"));
        m.put("高层住宅", new LayoutSettings(16, 60, 72, 10, 18, 48, true, 1.5, true, "apartments"));
        return Map.copyOf(m);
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
            spinner.setValue(Math.max(min, Math.min(max, next)));
            event.consume();
        } catch (IllegalArgumentException ignored) {
        }
    }

    private static JSpinner number(double v, double min, double max, double step) {
        return new JSpinner(new SpinnerNumberModel(v, min, max, step));
    }

    private static void addRow(JPanel p, int row, String label, Component c) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridy = row;
        g.insets = new Insets(3, 2, 3, 6);
        g.anchor = GridBagConstraints.LINE_START;
        g.gridx = 0;
        g.weightx = 0.48;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.gridwidth = 1;
        JLabel text = new JLabel("<html>" + label + "</html>");
        text.setMinimumSize(new Dimension(0, text.getPreferredSize().height));
        p.add(text, g);
        g.gridx = 1;
        g.weightx = 0.52;
        g.fill = GridBagConstraints.HORIZONTAL;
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

    void attach(BlockLayoutMode m) {
        mode = m;
    }

    private void applyPreset(String name) {
        if (name == null) return;
        LayoutSettings fallback = PRESETS.getOrDefault(name, new LayoutSettings(12, 48, 18, 6, 12, 24, false, 1.5, false, "apartments"));
        LayoutSettings s = readPreset(name, fallback);
        activePreset = name;
        loading = true;
        try {
            set(width, s.width());
            set(length, s.length());
            set(height, s.height());
            set(endSetback, s.endSetback());
            set(sideClearance, s.sideClearance());
            set(rowSpacing, s.rowSpacing());
            set(sunFactor, s.sunFactor());
            sunSpacing.setSelected(s.sunSpacing());
            staggered.setSelected(s.staggered());
            buildingTag.setSelectedIndex(switch (s.buildingTag()) {
                case "residential" -> 1;
                case "yes" -> 2;
                default -> 0;
            });
        } finally {
            loading = false;
        }
        if (mode != null) mode.settingsChanged();
        Config.getPref().put(PREFIX + "activePreset", activePreset);
    }

    private void loadLastSettings() {
        try {
            loading = true;
            selectedOfmpStyle = OfmpStyleMatcher.Style.fromId(Config.getPref().get(PREFIX + "ofmpStyle", "china"));
            ofmpAutoMatch.setSelected(Boolean.parseBoolean(Config.getPref().get(PREFIX + "ofmpAutoMatch", "true")));
            ofmpWithGreenery.setSelected(Boolean.parseBoolean(Config.getPref().get(PREFIX + "ofmpWithGreenery", "false")));
            ofmpAllowSplit.setSelected(Boolean.parseBoolean(Config.getPref().get(PREFIX + "ofmpAllowSplit", "true")));
            set(ofmpSetback, get("ofmpSetback", 1.5));
            set(ofmpRoadClearance, get("ofmpRoadClearance", 1.5));
            int hModeIdx = Math.max(0, Math.min(ofmpHeightMode.getItemCount() - 1,
                    Integer.parseInt(Config.getPref().get(PREFIX + "ofmpHeightMode", "0"))));
            ofmpHeightMode.setSelectedIndex(hModeIdx);
            set(ofmpMinLevels, get("ofmpMinLevels", 5));
            set(ofmpMaxLevels, get("ofmpMaxLevels", 8));
            set(ofmpFloorHeight, get("ofmpFloorHeight", 3.1));
            set(ofmpHandshakePct, get("ofmpHandshakePct", 22));
            set(ofmpSeed, get("ofmpSeed", 101));
            int tagPolIdx = Math.max(0, Math.min(ofmpTagPolicy.getItemCount() - 1,
                    Integer.parseInt(Config.getPref().get(PREFIX + "ofmpTagPolicy", "0"))));
            ofmpTagPolicy.setSelectedIndex(tagPolIdx);
            int treePatIdx = Math.max(0, Math.min(greenTreePattern.getItemCount() - 1,
                    Integer.parseInt(Config.getPref().get(PREFIX + "greenTreePattern", "0"))));
            greenTreePattern.setSelectedIndex(treePatIdx);
            int greenPalIdx = Math.max(0, Math.min(greenPalette.getItemCount() - 1,
                    Integer.parseInt(Config.getPref().get(PREFIX + "greenPalette", "0"))));
            greenPalette.setSelectedIndex(greenPalIdx);
            autoPreview.setSelected(Boolean.parseBoolean(Config.getPref().get(PREFIX + "autoPreview", "true")));
            updateStyleSelectionVisuals();

            set(width, get("width", 12));
            set(length, get("length", 48));
            set(height, get("height", 18));
            set(endSetback, get("endSetback", 6));
            set(sideClearance, get("sideClearance", 12));
            set(rowSpacing, get("rowSpacing", 24));
            set(sunFactor, get("sunFactor", 1.5));
            sunSpacing.setSelected(Boolean.parseBoolean(Config.getPref().get(PREFIX + "sunSpacing", "false")));
            staggered.setSelected(Boolean.parseBoolean(Config.getPref().get(PREFIX + "staggered", "false")));
            useSample.setSelected(Boolean.parseBoolean(Config.getPref().get(PREFIX + "useSample", "false")));
            communityShops.setSelected(Boolean.parseBoolean(Config.getPref().get(PREFIX + "communityShops", "false")));
            factoryMode.setSelected(false);
            set(shopSetback, Double.parseDouble(Config.getPref().get(PREFIX + "shopSetback", "6")));
            set(shopDepth, Double.parseDouble(Config.getPref().get(PREFIX + "shopDepth", "8")));
            set(shopHeight, Double.parseDouble(Config.getPref().get(PREFIX + "shopHeight", "4")));
            set(shopRoadClearance, Double.parseDouble(Config.getPref().get(PREFIX + "shopRoadClearance", "2")));
            chamfer.setSelectedIndex(Math.max(0, Math.min(1, Integer.parseInt(Config.getPref().get(PREFIX + "chamfer", "0")))));
            buildingTag.setSelectedIndex(Math.max(0, Math.min(2, Integer.parseInt(Config.getPref().get(PREFIX + "buildingTag", "0")))));

            String savedMode = Config.getPref().get(PREFIX + "activeMode", "OFMP_FABRIC");
            try {
                activeMode = ActiveMode.valueOf(savedMode);
            } catch (IllegalArgumentException ignored) {
                activeMode = ActiveMode.OFMP_FABRIC;
            }
            if (communityShops.isSelected()) activeMode = ActiveMode.SHOPS;
            setActiveModeInternal(activeMode);
            tabs.setSelectedIndex(switch (activeMode) {
                case OFMP_FABRIC -> 0;
                case HOUSING -> 1;
                case SHOPS -> 2;
                case FACTORIES -> 3;
                case GREENERY -> 4;
                case STREET_TREES -> devMode && tabs.getTabCount() > 5 ? 5 : 0;
            });
        } catch (RuntimeException ignored) {
        } finally {
            loading = false;
        }

        LayoutSettings legacy = settings();
        if (Config.getPref().get(presetKey("自定义 / 上次参数"), "").isEmpty()) {
            writePreset("自定义 / 上次参数", legacy);
        }
        String saved = Config.getPref().get(PREFIX + "activePreset", "自定义 / 上次参数");
        if (!PRESETS.containsKey(saved) && !"自定义 / 上次参数".equals(saved)) {
            saved = "自定义 / 上次参数";
        }
        loading = true;
        try {
            preset.setSelectedItem(saved);
        } finally {
            loading = false;
        }
        applyPreset(saved);

        loading = true;
        try {
            set(factoryRoadWidth, get("factoryRoadWidth", 6));
            set(factoryRoadClearance, get("factoryRoadClearance", 3));
            set(factoryMinWidth, get("factoryMinWidth", 12));
            set(factoryMaxWidth, get("factoryMaxWidth", 24));
            set(factoryMinLength, get("factoryMinLength", 30));
            set(factoryMaxLength, get("factoryMaxLength", 60));
            set(factoryFloorHeight, get("factoryFloorHeight", 6));
            set(factoryMinLevels, get("factoryMinLevels", 1));
            set(factoryMaxLevels, get("factoryMaxLevels", 2));
            set(factorySetback, get("factorySetback", 8));
            set(factoryGap, get("factoryGap", 8));
            set(factoryRowGap, get("factoryRowGap", 15));
            set(factorySeed, get("factorySeed", 42));
            set(factoryGroupSize, get("factoryGroupSize", 3));
        } finally {
            loading = false;
        }

        Double degrees = savedDirectionDegrees();
        if (degrees != null) {
            directionStatus.setText(String.format(Locale.ROOT, "排列方向：与所选地块边平行（%.1f°）", degrees));
        }
    }

    private double get(String name, double fallback) {
        return Double.parseDouble(Config.getPref().get(PREFIX + name, Double.toString(fallback)));
    }

    private static void set(JSpinner spinner, double value) {
        spinner.setValue(Math.max(
                ((Number) ((SpinnerNumberModel) spinner.getModel()).getMinimum()).doubleValue(),
                Math.min(((Number) ((SpinnerNumberModel) spinner.getModel()).getMaximum()).doubleValue(), value)));
    }

    private void saveSettings() {
        try {
            Config.getPref().put(PREFIX + "activeMode", activeMode.name());
            Config.getPref().put(PREFIX + "ofmpStyle", selectedOfmpStyle.id());
            Config.getPref().put(PREFIX + "ofmpAutoMatch", Boolean.toString(ofmpAutoMatch.isSelected()));
            Config.getPref().put(PREFIX + "ofmpWithGreenery", Boolean.toString(ofmpWithGreenery.isSelected()));
            Config.getPref().put(PREFIX + "ofmpAllowSplit", Boolean.toString(ofmpAllowSplit.isSelected()));
            Config.getPref().put(PREFIX + "ofmpSetback", Double.toString(value(ofmpSetback)));
            Config.getPref().put(PREFIX + "ofmpRoadClearance", Double.toString(value(ofmpRoadClearance)));
            Config.getPref().put(PREFIX + "ofmpHeightMode", Integer.toString(ofmpHeightMode.getSelectedIndex()));
            Config.getPref().put(PREFIX + "ofmpMinLevels", Double.toString(value(ofmpMinLevels)));
            Config.getPref().put(PREFIX + "ofmpMaxLevels", Double.toString(value(ofmpMaxLevels)));
            Config.getPref().put(PREFIX + "ofmpFloorHeight", Double.toString(value(ofmpFloorHeight)));
            Config.getPref().put(PREFIX + "ofmpHandshakePct", Double.toString(value(ofmpHandshakePct)));
            Config.getPref().put(PREFIX + "ofmpSeed", Long.toString(ofmpSeed()));
            Config.getPref().put(PREFIX + "ofmpTagPolicy", Integer.toString(ofmpTagPolicy.getSelectedIndex()));
            Config.getPref().put(PREFIX + "greenTreePattern", Integer.toString(greenTreePattern.getSelectedIndex()));
            Config.getPref().put(PREFIX + "greenPalette", Integer.toString(greenPalette.getSelectedIndex()));
            Config.getPref().put(PREFIX + "autoPreview", Boolean.toString(autoPreview.isSelected()));

            LayoutSettings s = settings();
            Config.getPref().put(PREFIX + "width", Double.toString(s.width()));
            Config.getPref().put(PREFIX + "length", Double.toString(s.length()));
            Config.getPref().put(PREFIX + "height", Double.toString(s.height()));
            Config.getPref().put(PREFIX + "endSetback", Double.toString(s.endSetback()));
            Config.getPref().put(PREFIX + "sideClearance", Double.toString(s.sideClearance()));
            Config.getPref().put(PREFIX + "rowSpacing", Double.toString(s.rowSpacing()));
            Config.getPref().put(PREFIX + "sunFactor", Double.toString(s.sunFactor()));
            Config.getPref().put(PREFIX + "sunSpacing", Boolean.toString(s.sunSpacing()));
            Config.getPref().put(PREFIX + "staggered", Boolean.toString(s.staggered()));
            Config.getPref().put(PREFIX + "useSample", Boolean.toString(useSample.isSelected()));
            Config.getPref().put(PREFIX + "communityShops", Boolean.toString(communityShops.isSelected()));
            Config.getPref().put(PREFIX + "factoryRoadWidth", Double.toString(value(factoryRoadWidth)));
            Config.getPref().put(PREFIX + "factoryRoadClearance", Double.toString(value(factoryRoadClearance)));
            Config.getPref().put(PREFIX + "factoryMinWidth", Double.toString(value(factoryMinWidth)));
            Config.getPref().put(PREFIX + "factoryMaxWidth", Double.toString(value(factoryMaxWidth)));
            Config.getPref().put(PREFIX + "factoryMinLength", Double.toString(value(factoryMinLength)));
            Config.getPref().put(PREFIX + "factoryMaxLength", Double.toString(value(factoryMaxLength)));
            Config.getPref().put(PREFIX + "factoryFloorHeight", Double.toString(value(factoryFloorHeight)));
            Config.getPref().put(PREFIX + "factoryMinLevels", Double.toString(value(factoryMinLevels)));
            Config.getPref().put(PREFIX + "factoryMaxLevels", Double.toString(value(factoryMaxLevels)));
            Config.getPref().put(PREFIX + "factorySetback", Double.toString(value(factorySetback)));
            Config.getPref().put(PREFIX + "factoryGap", Double.toString(value(factoryGap)));
            Config.getPref().put(PREFIX + "factoryRowGap", Double.toString(value(factoryRowGap)));
            Config.getPref().put(PREFIX + "factorySeed", Long.toString(factorySeed()));
            Config.getPref().put(PREFIX + "factoryGroupSize", Integer.toString(factoryGroupSize()));
            Config.getPref().put(PREFIX + "shopRoadClearance", Double.toString(value(shopRoadClearance)));
            Config.getPref().put(PREFIX + "shopSetback", Double.toString(value(shopSetback)));
            Config.getPref().put(PREFIX + "shopDepth", Double.toString(value(shopDepth)));
            Config.getPref().put(PREFIX + "shopHeight", Double.toString(value(shopHeight)));
            Config.getPref().put(PREFIX + "chamfer", Integer.toString(chamfer.getSelectedIndex()));
            Config.getPref().put(PREFIX + "buildingTag", Integer.toString(buildingTag.getSelectedIndex()));
        } catch (RuntimeException ignored) {
        }
    }

    private void settingsChanged() {
        if (loading) return;
        saveSettings();
        if (activeMode == ActiveMode.HOUSING) {
            try {
                writePreset(activePreset, settings());
            } catch (IllegalArgumentException ignored) {
            }
        }
        Config.getPref().put(PREFIX + "activePreset", activePreset);
        if (mode != null) mode.settingsChanged();
    }

    private static String presetKey(String name) {
        return PREFIX + "savedPreset." + name;
    }

    private static void writePreset(String name, LayoutSettings s) {
        Config.getPref().put(presetKey(name),
                s.width() + "," + s.length() + "," + s.height() + "," + s.endSetback() + "," + s.sideClearance()
                        + "," + s.rowSpacing() + "," + s.sunSpacing() + "," + s.sunFactor() + "," + s.staggered() + "," + s.buildingTag());
    }

    private static LayoutSettings readPreset(String name, LayoutSettings fallback) {
        try {
            String[] p = Config.getPref().get(presetKey(name), "").split(",");
            if (p.length != 10) return fallback;
            LayoutSettings s = new LayoutSettings(
                    Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]),
                    Double.parseDouble(p[3]), Double.parseDouble(p[4]), Double.parseDouble(p[5]),
                    Boolean.parseBoolean(p[6]), Double.parseDouble(p[7]), Boolean.parseBoolean(p[8]), p[9]);
            s.validate();
            return s;
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    LayoutSettings settings() {
        LayoutSettings s = new LayoutSettings(
                value(width), value(length), value(height), value(endSetback), value(sideClearance), value(rowSpacing),
                sunSpacing.isSelected(), value(sunFactor), staggered.isSelected(),
                new String[]{"apartments", "residential", "yes"}[buildingTag.getSelectedIndex()]);
        s.validate();
        return s;
    }

    private static double value(JSpinner s) {
        return ((Number) s.getValue()).doubleValue();
    }

    ActiveMode activeMode() { return activeMode; }
    boolean ofmpMode() { return activeMode == ActiveMode.OFMP_FABRIC; }
    OfmpStyleMatcher.Style ofmpStyle() { return selectedOfmpStyle; }
    boolean ofmpAutoMatch() { return ofmpAutoMatch.isSelected(); }
    boolean ofmpWithGreenery() { return ofmpWithGreenery.isSelected(); }
    boolean ofmpAllowSplit() { return ofmpAllowSplit.isSelected(); }
    double ofmpSetback() { return value(ofmpSetback); }
    double ofmpRoadClearance() { return value(ofmpRoadClearance); }
    String ofmpHeightMode() { return ofmpHeightMode.getSelectedIndex() == 1 ? "custom" : "auto"; }
    int ofmpMinLevels() { return (int) Math.round(value(ofmpMinLevels)); }
    int ofmpMaxLevels() { return (int) Math.round(value(ofmpMaxLevels)); }
    double ofmpFloorHeight() { return value(ofmpFloorHeight); }
    double ofmpHandshakeExpand() { return value(ofmpHandshakePct) / 100.0; }
    long ofmpSeed() { return Math.round(value(ofmpSeed)); }
    String ofmpBuildingTagOverride() {
        int idx = ofmpTagPolicy.getSelectedIndex();
        return switch (idx) {
            case 1 -> "residential";
            case 2 -> "apartments";
            case 3 -> "commercial";
            case 4 -> "office";
            case 5 -> "industrial";
            case 6 -> "yes";
            default -> "auto";
        };
    }
    boolean autoPreview() { return autoPreview.isSelected(); }

    boolean useSample() { return activeMode == ActiveMode.HOUSING && useSample.isSelected(); }
    boolean communityShops() { return activeMode == ActiveMode.SHOPS || communityShops.isSelected(); }
    boolean factoryMode() { return activeMode == ActiveMode.FACTORIES || factoryMode.isSelected(); }
    boolean factoryRoads() { return factoryMode() && factoryRoads.isSelected(); }
    double factoryRoadWidth() { return value(factoryRoadWidth); }
    double factoryRoadClearance() { return value(factoryRoadClearance); }
    double factoryMinWidth() { return value(factoryMinWidth); }
    double factoryMaxWidth() { return value(factoryMaxWidth); }
    double factoryMinLength() { return value(factoryMinLength); }
    double factoryMaxLength() { return value(factoryMaxLength); }
    double factoryFloorHeight() { return value(factoryFloorHeight); }
    int factoryMinLevels() { return (int) value(factoryMinLevels); }
    int factoryMaxLevels() { return (int) value(factoryMaxLevels); }
    double factorySetback() { return value(factorySetback); }
    double factoryGap() { return value(factoryGap); }
    double factoryRowGap() { return value(factoryRowGap); }
    int factoryGroupSize() { return ((Number) factoryGroupSize.getValue()).intValue(); }
    long factorySeed() { return Math.round(value(factorySeed)); }
    PodiumShopGeometry.StyleMode shopStyleMode() {
        PodiumShopGeometry.StyleMode m = (PodiumShopGeometry.StyleMode) shopStyleMode.getSelectedItem();
        return m == null ? PodiumShopGeometry.StyleMode.CONTINUOUS_PODIUM : m;
    }
    double shopCornerSetback() { return value(shopCornerSetback); }
    double shopMinLength() { return value(shopMinLength); }
    boolean shopSkipServiceEdges() { return shopSkipServiceEdges.isSelected(); }
    boolean greenAvoidService() { return greenAvoidService.isSelected(); }
    boolean greenAvoidOuterRoads() { return greenAvoidOuterRoads.isSelected(); }
    double greenPerimeterSetback() { return value(greenPerimeterSetback); }
    double shopRoadClearance() { return value(shopRoadClearance); }
    double shopSetback() { return value(shopSetback); }
    double shopDepth() { return value(shopDepth); }
    double shopHeight() { return value(shopHeight); }
    double chamferDegrees() { return chamfer.getSelectedIndex() == 0 ? 30 : 45; }
    boolean streetTreeMode() { return activeMode == ActiveMode.STREET_TREES || streetTreeMode.isSelected(); }
    boolean greeneryMode() { return activeMode == ActiveMode.GREENERY || greeneryMode.isSelected(); }
    boolean greenTrees() { return greenTrees.isSelected(); }
    GreeneryGeometry.TreePattern greenTreePattern() {
        GreeneryGeometry.TreePattern p = (GreeneryGeometry.TreePattern) greenTreePattern.getSelectedItem();
        return p == null ? GreeneryGeometry.TreePattern.NATURAL_MIX : p;
    }
    double greenTreeSpacing() { return value(greenTreeSpacing); }
    boolean greenGardens() { return greenGardens.isSelected(); }
    GreeneryGeometry.GreenPalette greenPalette() {
        GreeneryGeometry.GreenPalette pal = (GreeneryGeometry.GreenPalette) greenPalette.getSelectedItem();
        return pal == null ? GreeneryGeometry.GreenPalette.SMART_HIERARCHY : pal;
    }
    double greenMinPatchArea() { return value(greenMinPatchArea); }
    boolean greenPool() { return greenPool.isSelected(); }
    double greenPoolRadius() { return value(greenPoolRadius); }
    double greenBuildingClearance() { return value(greenBuildingClearance); }
    double greenRoadClearance() { return value(greenRoadClearance); }
    long greenSeed() { return Math.round(value(greenSeed)); }
    boolean treeUseSelectedRoad() { return treeMode.getSelectedIndex() == 1; }
    double treeSpacing() { return value(treeSpacing); }
    double treeOffset() { return value(treeOffset); }
    boolean treeDoubleSide() { return treeDoubleSide.isSelected(); }

    void directionMessage(String text) { directionStatus.setText(text); }
    void saveDirection(double degrees) {
        try { Config.getPref().put(PREFIX + "directionDegrees", Double.toString(degrees)); } catch (RuntimeException ignored) {}
    }
    void clearDirection() {
        directionStatus.setText("排列方向：默认地图轴向");
        try { Config.getPref().put(PREFIX + "directionDegrees", null); } catch (RuntimeException ignored) {}
    }
    Double savedDirectionDegrees() {
        try { return Double.parseDouble(Config.getPref().get(PREFIX + "directionDegrees")); } catch (RuntimeException ex) { return null; }
    }
    void message(String text) {
        String msg = text == null ? "操作失败。" : text;
        status.setText("<html>" + msg + "</html>");
        status.setToolTipText(msg);
    }

    /** Clean rounded card button with left color accent strip for OFMP style selection. */
    static final class StyleCardButton extends JToggleButton {
        private final OfmpStyleMatcher.Style style;

        StyleCardButton(OfmpStyleMatcher.Style style) {
            super(style.label());
            this.style = style;
            setFocusPainted(false);
            setContentAreaFilled(false);
            setHorizontalAlignment(SwingConstants.LEFT);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setFont(getFont().deriveFont(Font.BOLD, 12f));
            setBorder(new EmptyBorder(6, 14, 6, 8));
            setToolTipText(style.hint());
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth(), h = getHeight();
                Color baseBg = UIManager.getColor("Panel.background");
                boolean dark = baseBg != null && (baseBg.getRed() + baseBg.getGreen() + baseBg.getBlue()) < 360;
                Color accent = style.accent();

                if (isSelected()) {
                    g2.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), dark ? 68 : 38));
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 10, 10);
                    g2.setColor(accent);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, 10, 10);
                } else {
                    g2.setColor(dark ? new Color(52, 57, 66) : new Color(248, 250, 253));
                    g2.fillRoundRect(0, 0, w - 1, h - 1, 10, 10);
                    g2.setColor(dark ? new Color(78, 86, 100) : new Color(214, 220, 230));
                    g2.drawRoundRect(0, 0, w - 1, h - 1, 10, 10);
                }
                g2.setColor(accent);
                g2.fillRoundRect(4, 5, 4, Math.max(8, h - 10), 4, 4);
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }
}
