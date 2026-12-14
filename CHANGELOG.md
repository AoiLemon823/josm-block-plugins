# Changelog

All notable changes to the JOSM BlockFill and BlockLayout plugins.

## [2.0.0] — 2026-12-15

### BlockFill (控规路网与街区工作台) 2.0.0
- **OFMP 道路工坊**：新增复合道路断面、右转渠化 + 导流安全岛、智能环岛 + Y 型分流引道、控规大街区支路切分，支持实时地图虚影预览。
- **华夏连锁品牌与国家公路专题**：
  - 三层载体自动分流：`[项目]` 商业综合体直接命名选中地块/主楼，`[门店]` 按临街立面/门口/内部落点并写入标准 OSM 主标签，`[运营]` 默认写入 `operator=` 标签。
  - 华夏国家高速公路与一般国道全量数据，支持单选批量赋标及一键创建 `type=route; route=road` 路线关系。
  - 全面焕新面板 UI：彩色分类微标、全部筛选、实时搜索与 OSM 标签预览条。
- **通用 POI 4× 扩充词库与华夏 6 大地域风味**：
  - `poi-name-vocabulary.tsv` 扩充至 25,000+ 组合空间，彻底剔除现实中国地名穿帮词。
  - 新增 6 大华夏地域风味（京畿江渚 / 天南金沙 / 光东南陆 / 东原灼华 / 西百通堑 / 米诺西域）+ 全国通用。
- **解除地块内既有绿化/水体阻挡**：街区填充自动放行内部池塘、河道、草坪、树林、游园等嵌套自然/绿地面，同时保留防同级主用地重复叠画保护。

### BlockLayout (控规与建筑生成工作台) 2.0.0
- **OFMP 真实街区肌理双引擎（5×2 十宫格样式库）**：接入本地 Node.js 常驻守护进程，含「华南城中村/握手楼」四向贴线膨胀算法、「传统老城街巷」及全业态智能层数高度推断。
- **沿街连续底商与商业裙房 (`PodiumShopGeometry`)**：支持连续商业裙房、贴合补链底商、独立开间组团，路口与出入口自动退让收头。
- **园林级院落绿化与多层次色彩体系 (`GreeneryGeometry`)**：树列 + 树丛组合、智能生态分层（`wood` / `grass` / `grassland` / `garden`），并自动避让地块内既有水体与绿化面（绝不在水里种树）。
- **一键清空地块内点线 (`ParcelCleaner`)**：严格保护地块红线、外围干道与共用交叉口节点，支持 Ctrl+Z 一步完整还原。

## [1.1.0]

- BlockFill places fictional POIs inside selected buildings with scene, type, quantity and seed controls. One undo removes the batch.
- BlockLayout previews and adds trees, garden areas and a pond inside selected parcels, with obstacle clearance and one-step undo.
- The build scripts run POI and greenery regression tests and accept JAVA_HOME and JOSM_JAR overrides.

## [1.0.1] — 2026-11-16

### BlockFill (街区填充) 1.0.1

#### Bug fixes
  - Deleting the last layer no longer raises an error: plugin cleanup releases modes and listeners instead of removing dialogs from the already destroyed map frame.
  - The panel mode button now shows the shortcut actually assigned by JOSM, including reassigned shortcuts.
  - Typing in text fields or spinner editors no longer triggers JOSM global shortcuts (for example "a" entering draw mode); key presses without a local text binding are consumed while focus stays inside the panel.
  - Fixing the issue where the panel can not be collapsed.

#### New features
  - Optional highway-intersection corner chamfer with a configurable cut distance; only convex corners at highway junctions are cut, and the distance is clamped to the adjacent road length. Corner geometry references [Columbina](https://github.com/Daredemodaisuki/Columbina) (`chamfer/ChamferGenerator`).

#### UI and UX improvements
  - Improved wording, tooltips, wrapped status messages and panel layout for a cleaner interface.
  - Fictional names are filled in automatically for the next parcel: candidates refresh automatically and the first one is used by default, and editing the name box applies immediately without a separate confirmation step.

## [1.0.0] — 2026-11-09

### BlockFill (街区填充) 1.0.0

First public release.

- Road-enclosed block detection with hover preview and left-click generation.
- Chinese national land-use classification (29 categories, CN-2023 style codes).
- Configurable inset (0–100 m, default 5 m).
- Optional inclusion of service roads and pedestrian streets.
- OGF fictional naming: residential (5 styles), commercial (4 styles), business-office (4 styles).
- Editable name vocabulary (`name-vocabulary.tsv`).
- One-undo creation (Ctrl+Z removes the entire batch).
- Custom map paint style for land-use preview.

### BlockLayout (建筑排布) 1.0.0

First public release.

- **Residential housing**: rectangular layout, sample-footprint tiling, direction pick from parcel edge.
- **Three presets**: multi-storey (5–6F), mid-rise (9–11F), high-rise (18–24F), each with independent parameter memory.
- **Sun-spacing compliance**: configurable height × sun factor (default 1.5× per GB 50180).
- **Community shops**: inward storefront polygons with chamfered corners; multipolygon output with holes for building/road obstacles.
- **Industrial factories**: random-dimension rectangular footprints, grouped rows, optional service roads (developer mode).
- **Street trees** (developer mode): place trees along service roads or selected highways per CJJ/T 75-2023 spacing (min 4 m, default 6 m).
- One-undo batch creation; preview before commit.
- Fixed: duplicate closing node defect — generated ways no longer carry a redundant trailing node.
- Developer mode (`-Dblocklayout.dev=true`) hides road generation and street trees from normal users.

### Infrastructure

- Both plugins compiled against JOSM 19555, Java 17 target.
- Unit tests: geometry, undo integration, duplicate-node regression, UI startup.
- Custom programmatic icons for both plugins (no external image dependencies).
- BlockLayout no longer adds a duplicate *Tools* menu entry; entry points are the side panel and toolbar button only.
