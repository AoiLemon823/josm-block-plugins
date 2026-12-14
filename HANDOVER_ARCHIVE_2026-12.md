# JOSM 控规与街区建筑生成插件套件 — 阶段性交接归档（2026-12）

> **主源码仓库**：`C:\Users\AoiLemon\Desktop\Workplace\josm-block-plugins-integration`  
> **本地 JOSM 插件部署目录**：`%APPDATA%\JOSM\plugins\`  
> **运行依赖**：JDK 21（目标 `--release 17`，严格 `-Xlint:all,-serial -Werror`；脚本位于 `build.ps1` 与 `build-layout.ps1`）、Node.js `v24.21.0`（驱动 `ofmp-engine/bridge-daemon.mjs`）、JOSM 19555 (`josm-custom.jar`)。

---

## 一、已完成的核心能力清单

### 1. `josm-block-layout.jar`（控规与建筑生成工作台，`Alt+Shift+B`）
1. **OFMP 真实街区肌理双引擎接入（十宫格 5×2 模板库）**
   - 底层常驻 Node.js JSON-RPC 守护进程：`ofmp-engine/bridge-daemon.mjs`（热调用 2–5 ms），复用 8 套 `.ogb.br` 真实街区模板包。
   - **全业态天际线高度与层数智能推断**：基于建筑基底面积、最小外接矩形长宽比（板/塔判定）与临街距离自动补全 `building:levels` 与 `height`（中式 6/7/11/18F 规范阶梯、日系 2–3F、欧式 4–7F、CBD 8–46F 错落塔楼、大跨度工业单层 7.5–9.5m），面板支持一键切为「自定义随机层数与层高」。
   - **「华南城中村/握手楼」(`china-urban-village`) 专属模式**：基于日系高密小宅基地骨架 + **四向立面独立贴线膨胀算法**（保持 100% 正交直角与最小 `0.75m` 一线天冷巷净距，零碰撞重叠；基底覆盖率提升约 +47%）；强制广式混凝土平顶 `roof:shape=flat`；5–8F 自建房主调 + 2–3F 老屋/祠堂 + 临街 8–11F 招租公寓；控规 `0703/0704` 或含“城中村/旧村”命名地块自动匹配。
   - 新增 **「传统老城街巷」(`china-old-town`)**（1–3F 坡顶民居/骑楼街坊），凑齐 5×2 对称样式卡片；2D 预览支持按层数深浅着色与放大显示 `6F/7F` 层数角标。

2. **沿街连续底商与商业裙房 (`PodiumShopGeometry.java`)**
   - 重写替代旧版碎孔裁切逻辑，提供 `连续商业裙房（推荐）`、`贴合补链底商（0.35m伸缩缝）`、`独立开间组团` 三种组织形态，路口转角自动退让、小区车行出入口垂直收头。

3. **园林级院落绿化与多层次绿地色彩体系 (`GreeneryGeometry.java`)**
   - **几何质量**：局部 150m 空间包围盒过滤 + 滚球形态学闭运算合并 + 开运算（`R=2.6m`）及 `<72°` 锐角倒角 + 单向射线破洞（杜绝自相交与反交叠）+ `service` 服务路/外围市政干道避让开关。
   - **景观乔木组织形态 (`TreePattern`)**：默认 **`树列 + 树丛组合（推荐）`**（沿道路与绿地长边生成 ≥3 棵成列林荫道 + 3–7 棵自然树丛组团 + 大草坪中心阳光留白），可选 `自然树丛`、`规整树列`、`均匀散植`。
   - **防杂乱多层次绿地色彩 (`GreenPalette`)**：默认 **`智能生态分层（推荐）`**——严格以树冠密度与空间规模定色（绝不随机跳色）：
     - `natural=wood`（疏林树阵）：仅在 ≥3–4 棵密树丛处生成（大草坪内仅在不破碎草坪前提下平滑切出 1–2 块树阵林地，带 0.32m 净缝零重叠）；
     - `landuse=grass`（阳光草坪）：中大型开敞宅间绿带统一色调；
     - `natural=grassland`（生态草甸）：水池滨水岸线或大型公园级草甸；
     - `leisure=garden`（宅间游园）：紧凑型宅间小游园。
     - 另提供 `现代极简双色`（grass+wood）、`自然野趣公园`（wood+grassland）、`经典统一游园`（全 garden）切换，2D 预览实时分色显示。

4. **一键「清空地块内点线」(`ParcelCleaner.java`)**
   - 常驻底栏右上角红色按钮，支持在普通选择工具（`S`）或排布模式下直接选中闭合地块一键恢复“净地”。
   - 清理内部建筑、绿地/林地/草坪/水池、乔木/POI/孤立点、内部 `service` 引道及 `multipolygon` 关系；基于对象身份引用计数严格保护地块自身红线、外围干道、相邻地块与所有共用角点/交叉口节点；支持 `Ctrl+Z` 一步完整还原。

---

### 2. `josm-blockfill.jar`（控规路网与街区工作台，`Alt+Shift+L`）
1. **OFMP 道路编辑工坊 (`RoadCraftGeometry.java` / `RoadCraftEngine.java` / `RoadCraftOverlay.java`)**
   - 支持 `复合断面`、`右转渠化+导流岛`、`智能环岛+Y型分流引道`、`控规大街区支路切分`，带实时地图虚影预览。
2. **地块级智能 POI 选址与重制四场景词库 (`BlockPoiPlanner.java` / `PoiNameGenerator.java` / `resources/poi-name-vocabulary.tsv`)**
   - 支持直接选中**整块闭合地块**（自动发现内部建筑与 `multipolygon` 底商裙房）或单选建筑。
   - **智能功能避让**：小区存在 `building=retail/commercial` 底商裙楼时 100% 路由至底商、0 误投至内院住宅塔楼；工业/学校/车库自动跳过；城中村自动用 `1.55m` 外法线探针过滤 `0.8m` 握手暗巷盲墙，优先沿外街与主巷道开口面落点。
   - 支持三种铺面落点位置（`沿临街立面内侧`、`沿建筑门口外侧`、`建筑轮廓内均匀散布`）。
   - 重写四场景词库（`oldtown_` / `village_` / `street_` / `mall_`），彻底消除旧词库叠字重复与现实连锁大牌商标，同批次自动去重、按街道业态频次加权。

---

## 二、部署与验证清单

- **本地已同步文件**（`%APPDATA%\JOSM\plugins\`）：
  - `josm-block-layout.jar`（由 `build-layout.ps1` 构建，8 项自动化测试全部通过）
  - `josm-blockfill.jar`（由 `build.ps1` 构建，9 项自动化测试全部通过）
  - `ofmp-engine\bridge-daemon.mjs`（与工作区 `ofmp-engine\bridge-daemon.mjs` SHA-256 完全一致）
- **重要提醒**：以后每次修改工作区的 `ofmp-engine\bridge-daemon.mjs`，都必须同步复制到 `%APPDATA%\JOSM\plugins\ofmp-engine\bridge-daemon.mjs`（因为 `OfmpBridgeClient` 优先读取 JOSM 插件目录中的脚本）。

---

## 三、下个对话可直接延续的方向建议
1. 在 JOSM 实测多层次绿地色彩（`wood / grass / grassland / garden`）在 OGF-Atlas / Carto 渲染器下的实际观感，微调阈值或增加灌木/花境点缀；
2. 在真实城中村与综合住区地块实测地块级 POI 生成密度与外侧/内侧落点效果，按需要扩充地方特色字号（如岭南/巴蜀/江南细分风味）；
3. 视需要继续扩展道路工坊（如立体交叉/匝道/高架桥辅助）或 OFMP 其他功能嫁接。
