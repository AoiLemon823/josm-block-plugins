package org.openstreetmap.josm.plugins.blockfill;

import java.awt.Color;
import java.util.*;

/**
 * 华夏国家高速公路与一般国道标签生成器
 * <p>
 * 包含华夏国家公路规划（2026）的高速公路和一般国道数据，
 * 支持按线型筛选与关键词搜索，可批量写入规范的 OSM 道路标签（{@code ref}、{@code name} 等）
 * 及可选的 {@code type=route; route=road} 路线关系标签。
 * <p>
 * 数据来源：华夏在线20261207.pdf 第26-39页
 */
public class RoadPoiGenerator {

    /**
     * 路线类型枚举
     */
    public enum RouteType {
        CAPITAL_RADIAL("高速 · 首都/陪都放射线", "从上京/央湖向外辐射的高速公路", "HX:expressway", new Color(0x15803D)),
        HORIZONTAL("高速 · 横线", "东西向跨区域高速公路", "HX:expressway", new Color(0x16A34A)),
        VERTICAL("高速 · 纵线", "南北向跨区域高速公路", "HX:expressway", new Color(0x0D9488)),
        RING("高速 · 绕城/都市圈环线", "绕城高速和都市圈环线", "HX:expressway", new Color(0x0284C7)),
        LINK("高速 · 联络线/支线", "短程联络和支线高速", "HX:expressway", new Color(0x2563EB)),
        NATIONAL_RADIAL("国道 · 首都放射线", "G100-G115系列", "HX:national", new Color(0xB91C1C)),
        NATIONAL_H("国道 · 横线", "G200系列", "HX:national", new Color(0xDC2626)),
        NATIONAL_V("国道 · 纵线", "G300系列", "HX:national", new Color(0xEA580C)),
        NATIONAL_LINK("国道 · 联络线", "G500系列", "HX:national", new Color(0xD97706)),
        SPECIAL("国道 · 特殊通道/离岛线", "滨海通道/区域环线/离岛", "HX:national", new Color(0x7C3AED));

        final String displayName;
        final String description;
        final String networkTag;
        final Color color;

        RouteType(String displayName, String description, String networkTag, Color color) {
            this.displayName = displayName;
            this.description = description;
            this.networkTag = networkTag;
            this.color = color;
        }

        public String displayName() { return displayName; }
        public String description() { return description; }
        public String networkTag() { return networkTag; }
        public Color color() { return color; }

        @Override
        public String toString() { return displayName; }
    }

    /**
     * 高速/国道记录
     */
    public static final class Expressway {
        final String ref;           // 编号（如 GJ0, G22）
        final String name;          // 命名（如 京央高速）
        final String startEnd;      // 起终控制点
        final String description;   // 通道说明
        final RouteType type;
        final boolean isExpressway; // true=高速, false=一般国道

        Expressway(String ref, String name, String startEnd, String description, RouteType type, boolean isExpressway) {
            this.ref = ref;
            this.name = name;
            this.startEnd = startEnd == null ? "" : startEnd;
            this.description = description == null ? "" : description;
            this.type = type;
            this.isExpressway = isExpressway;
        }

        public String ref() { return ref; }
        public String name() { return name; }
        public String startEnd() { return startEnd; }
        public String description() { return description; }
        public RouteType type() { return type; }
        public boolean isExpressway() { return isExpressway; }

        /**
         * 拆分起终点（支持 "—"、"——"、"-"、"、" 等分隔符）。
         */
        public String[] splitEndpoints() {
            if (startEnd.isEmpty()) return new String[0];
            String[] parts = startEnd.split("\\s*(?:——|—|-|–|~|至|、|，|,)\\s*");
            List<String> cleaned = new ArrayList<>();
            for (String p : parts) {
                if (!p.isBlank()) cleaned.add(p.trim());
            }
            return cleaned.toArray(new String[0]);
        }

        /**
         * 生成写入普通道路 Way 的标准 OSM 标签（不混入 route=* 关系标签）。
         */
        public Map<String, String> makeWayTags(boolean setHighway, boolean includeNote) {
            LinkedHashMap<String, String> tags = new LinkedHashMap<>();
            tags.put("ref", ref);
            tags.put("name", name);
            if (setHighway) {
                tags.put("highway", isExpressway ? "motorway" : "primary");
            }
            if (includeNote) {
                if (!description.isEmpty()) {
                    tags.put("description:zh", description);
                }
                tags.put("note:zh", (isExpressway ? "华夏国家高速公路" : "华夏国家一般国道")
                        + (startEnd.isEmpty() ? "" : "（" + startEnd + "）"));
            }
            return tags;
        }

        /**
         * 兼容默认调用：设置 highway 并附带说明。
         */
        public Map<String, String> makeTags() {
            return makeWayTags(true, true);
        }

        /**
         * 生成标准 OSM 路线关系标签（type=route, route=road）。
         */
        public Map<String, String> makeRouteRelationTags() {
            LinkedHashMap<String, String> tags = new LinkedHashMap<>();
            tags.put("type", "route");
            tags.put("route", "road");
            tags.put("network", type.networkTag);
            tags.put("ref", ref);
            tags.put("name", name);
            String[] endpoints = splitEndpoints();
            if (endpoints.length >= 2) {
                tags.put("from", endpoints[0]);
                tags.put("to", endpoints[endpoints.length - 1]);
            }
            if (!description.isEmpty()) {
                tags.put("description:zh", description);
            }
            return tags;
        }

        public String formatTagsPreview(boolean setHighway, boolean includeNote, boolean createRelation) {
            Map<String, String> tags = makeWayTags(setHighway, includeNote);
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : tags.entrySet()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            if (createRelation) {
                sb.append("  [+ route=road 关系]");
            }
            return sb.toString();
        }

        public boolean matches(String keyword) {
            if (keyword == null || keyword.isBlank()) return true;
            String q = keyword.trim().toLowerCase(Locale.ROOT);
            return ref.toLowerCase(Locale.ROOT).contains(q)
                    || name.toLowerCase(Locale.ROOT).contains(q)
                    || startEnd.toLowerCase(Locale.ROOT).contains(q)
                    || description.toLowerCase(Locale.ROOT).contains(q)
                    || type.displayName.toLowerCase(Locale.ROOT).contains(q);
        }

        @Override
        public String toString() {
            String text = ref + " " + name;
            if (!startEnd.isEmpty()) {
                text += " (" + startEnd + ")";
            }
            return text;
        }
    }

    // ── 高速公路与国道数据 ──────────────────────────────────────────────────────

    private static final List<Expressway> ALL_EXPRESSWAYS = new ArrayList<>();

    static {
        // 首都/陪都放射线
        ALL_EXPRESSWAYS.add(new Expressway("GJ0", "京央高速", "上京—央湖",
                "大华岭宽亭—治子北线通道；京承—薇山滨海咽喉区山线", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GJ1", "京西高速", "上京—瓦嘉里贡",
                "中央山脉高卅北部通道", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GJ2", "京符高速", "上京—符港",
                "中央山脉通明关通道；堆离原东通道", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GJ3", "京北高速", "上京—上玉",
                "镜城——阳东路段沿中海岸北段西部", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GJ4", "京慧高速", "上京—慧峰",
                "花江右岸通道；落花—慧峰路段沿中海岸北段东部", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GJ5", "京墨高速", "上京—墨渡",
                "大华岭中线通道", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GJ7", "京广高速", "上京—广海",
                "大华岭南线通道；高湖通道西段", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GJ8", "京幻高速", "上京—幻州",
                "米诺草原纵通道", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GJ9", "京会高速", "上京—会川",
                "大华岭沫州通道", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GY1", "中东沿海高速", "央湖—慧峰",
                "空岛海峡年岛列岛通道；沿中海岸东段", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GY2", "央威高速", "央湖—威州",
                "京承—薇山滨海咽喉区近海线；大华岭北线通道", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GY4", "央邱高速", "央湖—邱家庄",
                "天门山高湖横向通道；米诺草原横通道", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GY5", "央南高速", "央湖—南岸",
                "", RouteType.CAPITAL_RADIAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("GY6", "央櫾高速", "筑湾—櫾州",
                "央湖—高阳沿中海岸南段", RouteType.CAPITAL_RADIAL, true));

        // 横线
        ALL_EXPRESSWAYS.add(new Expressway("G10", "北海高速", "古嶝—治化",
                "沿北海岸", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G12", "甘治高速", "甘露—治化",
                "", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G18", "阳贡北线高速", "阳东—杜拉多拉",
                "阳东—三江路段沿同胞江；中央山脉陌那山通道", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G20", "阳贡南线高速", "阳东—贡港",
                "中央山脉通明关通道", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G22", "落虹高速", "落花—东虹",
                "落花—东马河路段沿中海岸北段中部", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G24", "墨慈高速", "墨渡—慈阳",
                "镇海—落花路段沿中海岸北段东部", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G26", "韵营高速", "符韵—常营",
                "大华岭北线通道", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G28", "莲安高速", "石莲—安房山",
                "大华岭中线通道", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G30", "夏麓高速", "至夏—麓原",
                "花江左岸通道", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G34", "亭奎高速", "宽亭—奎博",
                "中央山脉终日峰通道", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G40", "逐岩高速", "日落岛—千岩关",
                "", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G42", "高稽高速", "高阳—稽山",
                "", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G46", "国仙高速", "太岬—问仙",
                "太岬—裁雨山沿南海岸北段", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G48", "长林高速", "长海—南岸",
                "", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G50", "遐櫾高速", "遐东—櫾州",
                "", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G52", "月灵高速", "月湖—灵水",
                "", RouteType.HORIZONTAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G54", "汴吉高速", "下京—海嵊",
                "", RouteType.HORIZONTAL, true));

        // 纵线
        ALL_EXPRESSWAYS.add(new Expressway("G11", "南陆沿海高速", "太岬—幻州",
                "南陆沿海通道", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G13", "泾海高速", "泾海—广海",
                "", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G15", "溪武高速", "子母岛—武港",
                "", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G17", "海灵高速", "芒岩—灵水",
                "天门山高轮通道", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G19", "湖茂高速", "折东—茂桑",
                "", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G23", "秀蔚高速", "秀水—蔚津",
                "天门山天门湖通道", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G25", "东纵高速", "泠安—滨海",
                "天门山西猿门通道", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G33", "华岭东线高速", "镜海—治子",
                "", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G37", "华岭西线高速", "花阳—绵下波勒",
                "米诺草原东北通道", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G39", "明戴高速", "明月—未命名县",
                "", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G41", "叁吉高速", "叁栈—吉港",
                "天门山西外通道", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G43", "马畿高速", "东马河—近畿山",
                "", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G47", "三米高速", "三江—和歌",
                "米诺草原西北通道", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G51", "肇戴高速", "肇诺—戴州",
                "中央山脉东部通道", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G57", "肇邱高速", "肇诺—邱家庄",
                "中央山脉东部通道；南部通道", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G61", "方泉高速", "淑台—安泉",
                "", RouteType.VERTICAL, true));
        ALL_EXPRESSWAYS.add(new Expressway("G65", "古嘎高速", "古嶝—嘎拉戈穆山口",
                "堆离原西通道", RouteType.VERTICAL, true));

        // 城市绕城/都市圈环线
        ALL_EXPRESSWAYS.add(new Expressway("G70", "首都五环高速", "上京环线",
                "", RouteType.RING, true));
        ALL_EXPRESSWAYS.add(new Expressway("G71", "慈阳绕城高速", "慈阳环线",
                "", RouteType.RING, true));
        ALL_EXPRESSWAYS.add(new Expressway("G72", "墨渡绕城高速", "墨渡环线",
                "非闭环", RouteType.RING, true));
        ALL_EXPRESSWAYS.add(new Expressway("G75", "西山绕城高速", "西山环线",
                "", RouteType.RING, true));
        ALL_EXPRESSWAYS.add(new Expressway("G80", "空岛南环高速", "央湖环线",
                "", RouteType.RING, true));
        ALL_EXPRESSWAYS.add(new Expressway("G81", "高阳都市圈环线高速", "高阳都市圈",
                "", RouteType.RING, true));
        ALL_EXPRESSWAYS.add(new Expressway("G82", "落花都市圈环线高速", "落花都市圈",
                "", RouteType.RING, true));
        ALL_EXPRESSWAYS.add(new Expressway("G84", "薇山都市圈环线高速", "薇山都市圈",
                "", RouteType.RING, true));

        // 联络线/支线
        ALL_EXPRESSWAYS.add(new Expressway("GJ3E", "阳东联络高速", "练白—阳东",
                "沿中海岸北段西部", RouteType.LINK, true));
        ALL_EXPRESSWAYS.add(new Expressway("GY1S", "喇叭湾东高速", "喇叭口—央湖",
                "", RouteType.LINK, true));
        ALL_EXPRESSWAYS.add(new Expressway("GY5N", "凌武高速", "枫居—万壑关",
                "", RouteType.LINK, true));
        ALL_EXPRESSWAYS.add(new Expressway("GY6E", "中南沿海高速", "央湖—高阳",
                "沿中海岸南段", RouteType.LINK, true));
        ALL_EXPRESSWAYS.add(new Expressway("G15E", "油江高速", "希岭—竹江",
                "", RouteType.LINK, true));
        ALL_EXPRESSWAYS.add(new Expressway("G19E", "云荆高速", "清文—荆川",
                "", RouteType.LINK, true));
        ALL_EXPRESSWAYS.add(new Expressway("G20N", "阳友高速", "河坪—友谊城",
                "", RouteType.LINK, true));
        ALL_EXPRESSWAYS.add(new Expressway("G20S", "阳慈高速", "阳东—慈阳",
                "", RouteType.LINK, true));
        ALL_EXPRESSWAYS.add(new Expressway("G42S", "高灵高速", "高阳—灵昌",
                "", RouteType.LINK, true));
        ALL_EXPRESSWAYS.add(new Expressway("G95", "集浦高速", "肇诺—集浦",
                "", RouteType.LINK, true));
        ALL_EXPRESSWAYS.add(new Expressway("G98", "绣球机场高速", "东岛—绣球机场",
                "", RouteType.LINK, true));

        // 一般国道 - 首都放射线
        ALL_EXPRESSWAYS.add(new Expressway("G100", "京央线", "上京—央湖",
                "", RouteType.NATIONAL_RADIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G101", "京符线", "上京—符图",
                "", RouteType.NATIONAL_RADIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G104", "京花线", "上京—落花",
                "", RouteType.NATIONAL_RADIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G105", "京慧线", "上京—慧峰",
                "经津川、泠安、秀水", RouteType.NATIONAL_RADIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G106", "京墨线", "上京—墨渡",
                "", RouteType.NATIONAL_RADIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G108", "京高线", "上京—高阳",
                "", RouteType.NATIONAL_RADIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G109", "京海线", "上京—裁雨山",
                "", RouteType.NATIONAL_RADIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G110", "京广线", "上京—广海",
                "", RouteType.NATIONAL_RADIAL, false));

        // 一般国道 - 横线
        ALL_EXPRESSWAYS.add(new Expressway("G217", "瓦慈线", "瓦加里贡—慈阳",
                "", RouteType.NATIONAL_H, false));
        ALL_EXPRESSWAYS.add(new Expressway("G220", "西通线", "西山—通明关",
                "", RouteType.NATIONAL_H, false));
        ALL_EXPRESSWAYS.add(new Expressway("G221", "马幻线", "马打—幻州",
                "", RouteType.NATIONAL_H, false));
        ALL_EXPRESSWAYS.add(new Expressway("G223", "漛治线", "漛—治化",
                "", RouteType.NATIONAL_H, false));
        ALL_EXPRESSWAYS.add(new Expressway("G225", "落慧线", "落花—慧峰",
                "经津川", RouteType.NATIONAL_H, false));

        // 一般国道 - 纵线
        ALL_EXPRESSWAYS.add(new Expressway("G301", "长广线", "长海—广海",
                "", RouteType.NATIONAL_V, false));
        ALL_EXPRESSWAYS.add(new Expressway("G304", "溪武线", "溪角—武港",
                "", RouteType.NATIONAL_V, false));
        ALL_EXPRESSWAYS.add(new Expressway("G308", "汐吉线", "汐沱—吉港",
                "", RouteType.NATIONAL_V, false));
        ALL_EXPRESSWAYS.add(new Expressway("G309", "承瀚线", "京承—瀚浦",
                "", RouteType.NATIONAL_V, false));
        ALL_EXPRESSWAYS.add(new Expressway("G315", "镇屿线", "镇海—屿中",
                "", RouteType.NATIONAL_V, false));
        ALL_EXPRESSWAYS.add(new Expressway("G316", "定南线", "定海—南滨",
                "", RouteType.NATIONAL_V, false));

        // 特殊通道线
        ALL_EXPRESSWAYS.add(new Expressway("G901", "东海线", "阳东—万民",
                "东海滨海通道", RouteType.SPECIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G902", "南海线", "万民—幻州",
                "南海滨海通道", RouteType.SPECIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G903", "北海线", "古嶝—辉承",
                "北海滨海通道", RouteType.SPECIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G910", "山边线", "嘎拉戈穆—幻州",
                "西南延边线", RouteType.SPECIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G911", "米诺环线", "左甪々环线",
                "米诺草原区域环线", RouteType.SPECIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G912", "高湖环线", "天门湖环线",
                "天门湖区域环线", RouteType.SPECIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G991", "空岛线", "空岛",
                "离岛线", RouteType.SPECIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G993", "留虹岛线", "留虹岛",
                "离岛线", RouteType.SPECIAL, false));
        ALL_EXPRESSWAYS.add(new Expressway("G998", "绣球线", "绣球",
                "离岛线", RouteType.SPECIAL, false));
    }

    // ── 查询方法 ────────────────────────────────────────────────────────────────

    public static List<Expressway> getAllExpressways() {
        return new ArrayList<>(ALL_EXPRESSWAYS);
    }

    public static List<Expressway> getExpresswaysByType(RouteType type) {
        if (type == null) return getAllExpressways();
        return ALL_EXPRESSWAYS.stream()
                .filter(e -> e.type == type)
                .toList();
    }

    public static List<Expressway> search(RouteType type, String keyword) {
        return ALL_EXPRESSWAYS.stream()
                .filter(e -> type == null || e.type == type)
                .filter(e -> e.matches(keyword))
                .toList();
    }

    public static List<RouteType> getRouteTypes() {
        return Arrays.asList(RouteType.values());
    }

    public static Optional<Expressway> findByRef(String ref) {
        if (ref == null) return Optional.empty();
        return ALL_EXPRESSWAYS.stream()
                .filter(e -> e.ref.equalsIgnoreCase(ref.trim()))
                .findFirst();
    }
}
