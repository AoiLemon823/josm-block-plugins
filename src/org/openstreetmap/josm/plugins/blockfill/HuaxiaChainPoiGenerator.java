package org.openstreetmap.josm.plugins.blockfill;

import java.awt.Color;
import java.util.*;

/**
 * 华夏连锁品牌 / 地块项目 / 运营商 POI 生成器
 * <p>
 * 支持按「载体层级（{@link PlacementScope}）」自动分流：
 * <ul>
 *   <li>{@link PlacementScope#COMPLEX}：商业综合体/购物中心/百货项目，直接命名选中的闭合地块或商场主楼 Way/Relation；</li>
 *   <li>{@link PlacementScope#STOREFRONT}：沿街与楼内连锁门店，按临街立面/门口/内部撒点或单点赋标；</li>
 *   <li>{@link PlacementScope#OPERATOR}：铁路/地铁/航空/邮政/电信等运营商，支持直接写入 {@code operator=} 标签或作为办公点。</li>
 * </ul>
 * 同时内置华夏 6 大地域片区（{@link HuaxiaRegion}），可在对应省份优先筛选出全国+当地特色品牌。
 */
public class HuaxiaChainPoiGenerator {

    /**
     * 载体层级（决定写入方式：命名地块面 / 撒门店节点 / 写 operator 标签）
     */
    public enum PlacementScope {
        COMPLEX("地块 / 综合体项目", "直接命名选中的闭合商业地块或商场主楼", new Color(0xD97706)),
        STOREFRONT("沿街 / 楼内门店", "在选中节点或建筑临街/内部生成门店 POI", new Color(0x2563EB)),
        OPERATOR("交通 / 公用运营商", "给站点/线路/机场写入 operator= 标签（或作办公点）", new Color(0x0D9488));

        final String displayName;
        final String description;
        final Color color;

        PlacementScope(String displayName, String description, Color color) {
            this.displayName = displayName;
            this.description = description;
            this.color = color;
        }

        public String displayName() { return displayName; }
        public String description() { return description; }
        public Color color() { return color; }

        @Override
        public String toString() { return displayName; }
    }

    /**
     * 华夏 6 大架空地域片区（用于地方特色词库风味与地方品牌筛选）
     */
    public enum HuaxiaRegion {
        NATIONAL("全国通用（标准华夏）", "无地域偏置，适用于华夏各地", new Color(0x64748B),
                List.of()),
        JINGJI_JIANGZHU("京畿 · 江渚圈", "上京 / 江渚 / 慈阳 / 落花 / 镇海", new Color(0x2563EB),
                List.of("上京", "江渚", "慈阳", "落花", "镇海", "东部")),
        TIANNAN_JINSHA("天南 · 金沙圈", "央湖 / 天南道 / 金沙 / 高阳 / 海角 / 津川", new Color(0x0891B2),
                List.of("央湖", "天南", "金沙", "高阳", "南滨", "海角", "津川", "东原", "东部")),
        GUANGDONG_NANLU("光东 · 南陆圈", "光东 / 南陆沿海 / 南岸 / 櫾州 / 东南", new Color(0x059669),
                List.of("光东", "南陆", "东南", "南岸", "櫾州")),
        DONGYUAN_ZHUOHUA("东原 · 灼华圈", "东原 / 灼华 / 赤汤 / 墨渡 / 大华岭", new Color(0xD97706),
                List.of("东原", "灼华", "赤汤", "墨渡", "泠安", "津川")),
        XIBAI_TONGQIAN("西百 · 通堑圈", "西百 / 通堑 / 天门山 / 符港", new Color(0xDC2626),
                List.of("西百", "通堑", "天门", "符港")),
        MINUO_XIHAI("米诺 · 西域圈", "米诺草原 / 幻州 / 瓦嘉里贡 / 古嶝", new Color(0x7C3AED),
                List.of("米诺", "幻州", "瓦嘉", "古嶝", "西域"));

        final String displayName;
        final String description;
        final Color color;
        final List<String> regionKeywords;

        HuaxiaRegion(String displayName, String description, Color color, List<String> regionKeywords) {
            this.displayName = displayName;
            this.description = description;
            this.color = color;
            this.regionKeywords = regionKeywords;
        }

        public String displayName() { return displayName; }
        public String description() { return description; }
        public Color color() { return color; }

        /** 判断某品牌的地域归属是否适合在当前片区出现（全国品牌始终可见，地方品牌在对应片区可见） */
        public boolean acceptsBrandRegion(String brandRegion) {
            if (this == NATIONAL) return true;
            if (brandRegion == null || brandRegion.isBlank() || "全国".equals(brandRegion.trim())) {
                return true;
            }
            for (String kw : regionKeywords) {
                if (brandRegion.contains(kw)) return true;
            }
            return false;
        }

        @Override
        public String toString() { return displayName; }
    }

    /**
     * 行业分类枚举
     */
    public enum Category {
        BUSINESS("商业/综合体", "购物中心/商业街/百货项目", new Color(0xD97706)),
        RETAIL("零售", "便利店/超市/电器/服装/书店/药房", new Color(0x2563EB)),
        FOOD("餐饮", "餐厅/快餐/茶饮/咖啡/烘焙", new Color(0xDC2626)),
        SERVICE("公共服务", "邮政/快递/电信/交通运营商", new Color(0x0D9488)),
        FINANCE("金融", "银行/保险/卡组织", new Color(0x334155)),
        HOTEL("酒店", "连锁酒店/度假酒店", new Color(0x7C3AED)),
        ENTERTAINMENT("娱乐", "影院/游戏厅/KTV/健身", new Color(0xDB2777)),
        AUTO("汽车", "4S店/新能源/汽修轮胎", new Color(0x4B5563));

        final String displayName;
        final String description;
        final Color color;

        Category(String displayName, String description, Color color) {
            this.displayName = displayName;
            this.description = description;
            this.color = color;
        }

        public String displayName() { return displayName; }
        public String description() { return description; }
        public Color color() { return color; }

        @Override
        public String toString() { return displayName; }
    }

    /**
     * 品牌 / 项目 / 运营商记录
     */
    public static final class Brand {
        final String name;
        final Category category;
        final PlacementScope scope;
        final String subCategory;
        final Map<String, String> osmTags;
        final boolean playful;
        final String reference;
        final String region;

        Brand(String name, Category category, PlacementScope scope, String subCategory,
              Map<String, String> osmTags, boolean playful, String reference, String region) {
            this.name = name;
            this.category = category;
            this.scope = scope;
            this.subCategory = subCategory == null ? "" : subCategory;
            this.osmTags = osmTags == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(osmTags));
            this.playful = playful;
            this.reference = reference == null ? "" : reference;
            this.region = region == null ? "全国" : region;
        }

        public String name() { return name; }
        public Category category() { return category; }
        public PlacementScope scope() { return scope; }
        public String subCategory() { return subCategory; }
        public Map<String, String> osmTags() { return osmTags; }
        public boolean playful() { return playful; }
        public String reference() { return reference; }
        public String region() { return region; }

        /**
         * 生成门店/办公点标准 OSM 标签（含主分类标签、name 与 brand）。
         */
        public Map<String, String> makeTags(Map<String, String> extraTags) {
            LinkedHashMap<String, String> tags = new LinkedHashMap<>();
            tags.putAll(osmTags);
            tags.put("name", name);
            if (scope != PlacementScope.OPERATOR) {
                tags.put("brand", name);
            }
            if (playful) {
                tags.put("note", "玩梗系列");
            }
            if (extraTags != null) {
                tags.putAll(extraTags);
            }
            return tags;
        }

        /**
         * 生成写入地块/商业综合体面的标签（不覆盖既有 building/landuse，仅补充商业项目属性）。
         */
        public Map<String, String> makeComplexAreaTags(boolean isBuilding) {
            LinkedHashMap<String, String> tags = new LinkedHashMap<>();
            tags.put("name", name);
            tags.put("brand", name);
            if (!osmTags.isEmpty()) {
                tags.putAll(osmTags);
            } else {
                tags.put("shop", "mall");
            }
            if (isBuilding && !tags.containsKey("building")) {
                tags.put("building", "mall");
            }
            return tags;
        }

        /**
         * 生成仅写入运营商的标签（适用于地铁站/火车站/机场/路线，不破坏原有主标签）。
         */
        public Map<String, String> makeOperatorTags() {
            LinkedHashMap<String, String> tags = new LinkedHashMap<>();
            tags.put("operator", name);
            return tags;
        }

        /**
         * 面板实时预览文本（按载体层级区分展示）。
         */
        public String formatTagsPreview(boolean operatorAsOffice) {
            Map<String, String> tags;
            String modeBadge;
            if (scope == PlacementScope.COMPLEX) {
                tags = makeComplexAreaTags(false);
                modeBadge = "[命名地块/主楼] ";
            } else if (scope == PlacementScope.OPERATOR && !operatorAsOffice) {
                tags = makeOperatorTags();
                modeBadge = "[写入运营商] ";
            } else {
                tags = makeTags(null);
                modeBadge = "[门店/节点] ";
            }
            StringBuilder sb = new StringBuilder(modeBadge);
            boolean first = true;
            for (Map.Entry<String, String> e : tags.entrySet()) {
                if (!first) sb.append(" · ");
                sb.append(e.getKey()).append('=').append(e.getValue());
                first = false;
            }
            return sb.toString();
        }

        public String formatTagsPreview() {
            return formatTagsPreview(false);
        }

        public boolean matches(String keyword) {
            if (keyword == null || keyword.isBlank()) return true;
            String q = keyword.trim().toLowerCase(Locale.ROOT);
            return name.toLowerCase(Locale.ROOT).contains(q)
                    || subCategory.toLowerCase(Locale.ROOT).contains(q)
                    || category.displayName.toLowerCase(Locale.ROOT).contains(q)
                    || scope.displayName.toLowerCase(Locale.ROOT).contains(q)
                    || reference.toLowerCase(Locale.ROOT).contains(q)
                    || region.toLowerCase(Locale.ROOT).contains(q);
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder(name);
            if (!subCategory.isEmpty()) {
                sb.append(" [").append(subCategory).append(']');
            }
            if (playful) {
                sb.append(" (玩梗)");
            }
            return sb.toString();
        }
    }

    // ── 常用 OSM 标签快捷表 ────────────────────────────────────────────────────

    private static Map<String, String> tag(String k, String v) {
        return Map.of(k, v);
    }

    private static Map<String, String> tags(String k1, String v1, String k2, String v2) {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        m.put(k1, v1);
        m.put(k2, v2);
        return m;
    }

    private static final Map<String, String> T_MALL        = tag("shop", "mall");
    private static final Map<String, String> T_DEPT_STORE  = tag("shop", "department_store");
    private static final Map<String, String> T_CONVENIENCE = tag("shop", "convenience");
    private static final Map<String, String> T_SUPERMARKET = tag("shop", "supermarket");
    private static final Map<String, String> T_SNACKS      = tag("shop", "confectionery");
    private static final Map<String, String> T_ELECTRONICS = tag("shop", "electronics");
    private static final Map<String, String> T_MOBILE      = tag("shop", "mobile_phone");
    private static final Map<String, String> T_ECIG        = tag("shop", "e-cigarette");
    private static final Map<String, String> T_PHARMACY    = tag("amenity", "pharmacy");
    private static final Map<String, String> T_CLOTHES     = tag("shop", "clothes");
    private static final Map<String, String> T_SPORTS      = tag("shop", "sports");
    private static final Map<String, String> T_ANIME       = tag("shop", "anime");
    private static final Map<String, String> T_TOYS        = tag("shop", "toys");
    private static final Map<String, String> T_JEWELRY     = tag("shop", "jewelry");
    private static final Map<String, String> T_BOOKS       = tag("shop", "books");
    private static final Map<String, String> T_RESTAURANT  = tag("amenity", "restaurant");
    private static final Map<String, String> T_FAST_FOOD   = tag("amenity", "fast_food");
    private static final Map<String, String> T_BAKERY      = tag("shop", "bakery");
    private static final Map<String, String> T_PINHAOFAN   = tags("amenity", "fast_food", "cuisine", "huaxianese:pinhaofan");
    private static final Map<String, String> T_TEA         = tags("amenity", "cafe", "cuisine", "bubble_tea");
    private static final Map<String, String> T_COFFEE      = tags("amenity", "cafe", "cuisine", "coffee_shop");
    private static final Map<String, String> T_POST        = tag("amenity", "post_office");
    private static final Map<String, String> T_LOGISTICS   = tag("office", "logistics");
    private static final Map<String, String> T_TELECOM     = tag("office", "telecommunication");
    private static final Map<String, String> T_TRANSIT_OFF = tag("office", "company");
    private static final Map<String, String> T_BANK        = tag("amenity", "bank");
    private static final Map<String, String> T_INSURANCE   = tag("office", "insurance");
    private static final Map<String, String> T_HOTEL       = tag("tourism", "hotel");
    private static final Map<String, String> T_CINEMA      = tag("amenity", "cinema");
    private static final Map<String, String> T_THEATRE     = tag("amenity", "theatre");
    private static final Map<String, String> T_FITNESS     = tag("leisure", "fitness_centre");
    private static final Map<String, String> T_ARCADE      = tag("leisure", "amusement_arcade");
    private static final Map<String, String> T_KTV         = tag("amenity", "nightclub");
    private static final Map<String, String> T_CAR_SHOP    = tag("shop", "car");
    private static final Map<String, String> T_CAR_REPAIR  = tag("shop", "car_repair");

    // ── 品牌数据 ────────────────────────────────────────────────────────────────

    private static final List<Brand> ALL_BRANDS = new ArrayList<>();

    private static void add(String name, Category cat, PlacementScope scope, String sub,
                            Map<String, String> osm, boolean playful, String ref, String region) {
        ALL_BRANDS.add(new Brand(name, cat, scope, sub, osm, playful, ref, region));
    }

    static {
        // ── 1. 商业/综合体（地块与大型商场主楼项目级：PlacementScope.COMPLEX） ──
        add("星穹·云霄街", Category.BUSINESS, PlacementScope.COMPLEX, "商业街区", T_MALL, false, "商业街", "全国");
        add("五月广场", Category.BUSINESS, PlacementScope.COMPLEX, "购物中心", T_MALL, false, "新城集团", "全国");
        add("亿象城", Category.BUSINESS, PlacementScope.COMPLEX, "购物中心", T_MALL, false, "亿象集团", "全国");
        add("亿象天地", Category.BUSINESS, PlacementScope.COMPLEX, "街区综合体", T_MALL, false, "亿象集团", "全国");
        add("亿象汇", Category.BUSINESS, PlacementScope.COMPLEX, "区域商场", T_MALL, false, "亿象集团", "全国");
        add("中侨城", Category.BUSINESS, PlacementScope.COMPLEX, "城市综合体", T_MALL, false, "中侨集团", "全国");
        add("金泰城", Category.BUSINESS, PlacementScope.COMPLEX, "购物中心", T_MALL, false, "总部", "东部地区");
        add("千达广场", Category.BUSINESS, PlacementScope.COMPLEX, "购物中心", T_MALL, false, "待认领", "全国");
        add("西铁 CITY", Category.BUSINESS, PlacementScope.COMPLEX, "站城综合体", T_MALL, false, "铁道系", "全国");
        add("miniCITY", Category.BUSINESS, PlacementScope.COMPLEX, "站城商业", T_MALL, false, "铁道系", "全国");
        add("东铁百货", Category.BUSINESS, PlacementScope.COMPLEX, "百货大楼", T_DEPT_STORE, false, "铁道系", "金沙省");
        add("yoko", Category.BUSINESS, PlacementScope.COMPLEX, "购物中心", T_MALL, false, "慈阳总部", "全国");
        add("原座", Category.BUSINESS, PlacementScope.COMPLEX, "购物中心", T_MALL, false, "", "全国");
        add("太锦里", Category.BUSINESS, PlacementScope.COMPLEX, "开放商业街", T_MALL, false, "太锦地产", "全国");
        add("南铁 MALL", Category.BUSINESS, PlacementScope.COMPLEX, "站城商业", T_MALL, false, "南江铁路", "通堑省");
        add("八佰广场", Category.BUSINESS, PlacementScope.COMPLEX, "百货商场", T_DEPT_STORE, false, "对标八佰伴", "全国");
        add("紫宸·曜境荟", Category.BUSINESS, PlacementScope.COMPLEX, "高奢商场", T_MALL, false, "高奢商场", "全国");
        add("紫宸·星悦荟", Category.BUSINESS, PlacementScope.COMPLEX, "中型商场", T_MALL, false, "中型商场", "全国");
        add("紫宸·邻里荟", Category.BUSINESS, PlacementScope.COMPLEX, "社区商场", T_MALL, false, "社区商场", "全国");
        add("四季广场", Category.BUSINESS, PlacementScope.COMPLEX, "购物中心", T_MALL, false, "万元集团", "全国");
        add("四季天地", Category.BUSINESS, PlacementScope.COMPLEX, "购物中心", T_MALL, false, "万元集团", "全国");
        add("四季源", Category.BUSINESS, PlacementScope.COMPLEX, "商业街区", T_MALL, false, "万元集团", "全国");
        add("世天直销场", Category.BUSINESS, PlacementScope.COMPLEX, "奥特莱斯", T_MALL, false, "奥特莱斯模式", "全国");
        add("T11", Category.BUSINESS, PlacementScope.COMPLEX, "艺术商场", T_MALL, false, "对标K11", "全国");
        add("柏联", Category.BUSINESS, PlacementScope.COMPLEX, "购物中心", T_MALL, false, "", "全国");

        // ── 2. 零售门店（PlacementScope.STOREFRONT） ──
        add("9-Eleven", Category.RETAIL, PlacementScope.STOREFRONT, "便利店", T_CONVENIENCE, false, "对标7-11", "全国");
        add("LOWSON", Category.RETAIL, PlacementScope.STOREFRONT, "便利店", T_CONVENIENCE, false, "对标罗森", "全国");
        add("冚家便利", Category.RETAIL, PlacementScope.STOREFRONT, "便利店", T_CONVENIENCE, false, "对标全家", "全国");
        add("邻西", Category.RETAIL, PlacementScope.STOREFRONT, "便利店", T_CONVENIENCE, false, "", "全国");
        add("ToDays", Category.RETAIL, PlacementScope.STOREFRONT, "站内便利店", T_CONVENIENCE, false, "对标NewDays", "天南道");
        add("苏里亚商品馆", Category.RETAIL, PlacementScope.STOREFRONT, "便利店", T_CONVENIENCE, false, "对标O ROS", "全国");

        add("里德玛", Category.RETAIL, PlacementScope.STOREFRONT, "超市", T_SUPERMARKET, false, "", "全国");
        add("零食不闲", Category.RETAIL, PlacementScope.STOREFRONT, "零食店", T_SNACKS, false, "零食店", "全国");
        add("找零食", Category.RETAIL, PlacementScope.STOREFRONT, "零食店", T_SNACKS, false, "零食店", "全国");
        add("大特卖", Category.RETAIL, PlacementScope.STOREFRONT, "折扣超市", T_SUPERMARKET, false, "临期食品折扣", "天南道");
        add("汤姆会员超市", Category.RETAIL, PlacementScope.STOREFRONT, "会员超市", T_SUPERMARKET, false, "对标山姆", "全国");
        add("华润发", Category.RETAIL, PlacementScope.STOREFRONT, "大型超市", T_SUPERMARKET, false, "对标大润发", "全国");
        add("倍赤特", Category.RETAIL, PlacementScope.STOREFRONT, "超市", T_SUPERMARKET, false, "", "赤汤及周边");
        add("好再来", Category.RETAIL, PlacementScope.STOREFRONT, "零食超市", T_SNACKS, false, "廉价零食超市", "全国");
        add("盒屯鲜生", Category.RETAIL, PlacementScope.STOREFRONT, "生鲜超市", T_SUPERMARKET, false, "对标盒马", "全国");

        add("AGT电器", Category.RETAIL, PlacementScope.STOREFRONT, "家电卖场", T_ELECTRONICS, false, "家电", "全国");
        add("vivi", Category.RETAIL, PlacementScope.STOREFRONT, "手机数码", T_MOBILE, false, "手机", "全国");
        add("oqqo", Category.RETAIL, PlacementScope.STOREFRONT, "手机数码", T_MOBILE, false, "手机", "全国");
        add("荣誉GLORY", Category.RETAIL, PlacementScope.STOREFRONT, "手机数码", T_MOBILE, false, "手机", "全国");
        add("兴华", Category.RETAIL, PlacementScope.STOREFRONT, "手机数码", T_MOBILE, false, "手机", "全国");
        add("阿米诺", Category.RETAIL, PlacementScope.STOREFRONT, "手机数码", T_MOBILE, false, "手机", "全国");
        add("车欠", Category.RETAIL, PlacementScope.STOREFRONT, "手机数码", T_MOBILE, false, "手机", "全国");
        add("大米dami", Category.RETAIL, PlacementScope.STOREFRONT, "3C数码", T_ELECTRONICS, false, "互联网3C", "全国");
        add("林檎", Category.RETAIL, PlacementScope.STOREFRONT, "手机数码", T_MOBILE, false, "手机", "全国");
        add("Pineapple", Category.RETAIL, PlacementScope.STOREFRONT, "手机数码", T_MOBILE, false, "手机", "全国");
        add("极悦RALEX", Category.RETAIL, PlacementScope.STOREFRONT, "电子烟", T_ECIG, false, "电子烟", "全国");
        add("伯虎", Category.RETAIL, PlacementScope.STOREFRONT, "手机数码", T_MOBILE, false, "手机", "全国");
        add("吾爱吾家", Category.RETAIL, PlacementScope.STOREFRONT, "家电数码", T_ELECTRONICS, false, "", "江渚地区");
        add("EVO", Category.RETAIL, PlacementScope.STOREFRONT, "手机数码", T_MOBILE, false, "手机", "全国");
        add("六明", Category.RETAIL, PlacementScope.STOREFRONT, "3C数码", T_ELECTRONICS, false, "手机电脑汽车", "全国");

        add("桐康堂大药房", Category.RETAIL, PlacementScope.STOREFRONT, "药房", T_PHARMACY, false, "", "全国");
        add("正康大药房", Category.RETAIL, PlacementScope.STOREFRONT, "药房", T_PHARMACY, false, "", "全国");

        add("冲刺体育", Category.RETAIL, PlacementScope.STOREFRONT, "运动服饰", T_SPORTS, false, "", "全国");
        add("澜海之家", Category.RETAIL, PlacementScope.STOREFRONT, "男装服饰", T_CLOTHES, false, "澜海集团", "全国");
        add("波斯特", Category.RETAIL, PlacementScope.STOREFRONT, "羽绒服饰", T_CLOTHES, false, "对标波司登", "全国");

        add("阿氏德", Category.RETAIL, PlacementScope.STOREFRONT, "二次元/谷子", T_ANIME, false, "Acceed", "全国");
        add("aniM", Category.RETAIL, PlacementScope.STOREFRONT, "二次元/谷子", T_ANIME, false, "对标骏河屋", "全国");
        add("又丸屋", Category.RETAIL, PlacementScope.STOREFRONT, "二次元/谷子", T_ANIME, false, "", "全国");
        add("乐玩", Category.RETAIL, PlacementScope.STOREFRONT, "潮玩手办", T_TOYS, false, "对标潮玩", "全国");
        add("次元天地", Category.RETAIL, PlacementScope.STOREFRONT, "二次元/谷子", T_ANIME, false, "", "全国");
        add("二刺螈", Category.RETAIL, PlacementScope.STOREFRONT, "二次元/谷子", T_ANIME, false, "", "全国");

        add("金生生", Category.RETAIL, PlacementScope.STOREFRONT, "珠宝首饰", T_JEWELRY, false, "对标周生生", "全国");
        add("八福珠宝", Category.RETAIL, PlacementScope.STOREFRONT, "珠宝首饰", T_JEWELRY, false, "对标六福", "全国");
        add("金聚福", Category.RETAIL, PlacementScope.STOREFRONT, "珠宝首饰", T_JEWELRY, false, "对标周大福", "全国");
        add("JR求婚钻戒", Category.RETAIL, PlacementScope.STOREFRONT, "钻戒珠宝", T_JEWELRY, false, "Jerry Ring", "全国");

        add("华夏书店", Category.RETAIL, PlacementScope.STOREFRONT, "书店", T_BOOKS, false, "对标新华", "全国");
        add("仰圣书局", Category.RETAIL, PlacementScope.STOREFRONT, "书店", T_BOOKS, false, "", "全国");
        add("鸢屋书店", Category.RETAIL, PlacementScope.STOREFRONT, "书店", T_BOOKS, false, "对标茑屋", "全国");

        // ── 3. 餐饮门店（PlacementScope.STOREFRONT） ──
        add("诶！珍地道老铜锅", Category.FOOD, PlacementScope.STOREFRONT, "火锅", tags("amenity", "restaurant", "cuisine", "hotpot"), false, "会员制", "全国");
        add("陈白麻辣烫", Category.FOOD, PlacementScope.STOREFRONT, "麻辣烫", T_FAST_FOOD, false, "", "全国");
        add("开峰菜", Category.FOOD, PlacementScope.STOREFRONT, "中餐", T_RESTAURANT, false, "", "全国");
        add("乡池光东菜", Category.FOOD, PlacementScope.STOREFRONT, "光东菜", T_RESTAURANT, false, "光东特色", "光东/全国");
        add("旺财", Category.FOOD, PlacementScope.STOREFRONT, "光东家常", T_RESTAURANT, false, "光东家常", "全国");
        add("今日油条", Category.FOOD, PlacementScope.STOREFRONT, "早餐快餐", T_FAST_FOOD, false, "", "全国");
        add("欢乐小食", Category.FOOD, PlacementScope.STOREFRONT, "西式快餐", T_FAST_FOOD, false, "西式快餐", "全国");
        add("修夫基", Category.FOOD, PlacementScope.STOREFRONT, "西式快餐", tags("amenity", "fast_food", "cuisine", "chicken"), false, "西式快餐", "全国");
        add("麦安当", Category.FOOD, PlacementScope.STOREFRONT, "西式快餐", tags("amenity", "fast_food", "cuisine", "burger"), false, "西式快餐", "全国");
        add("塔克士", Category.FOOD, PlacementScope.STOREFRONT, "西式快餐", tags("amenity", "fast_food", "cuisine", "burger"), false, "Taco", "全国");
        add("叮咚炸鸡", Category.FOOD, PlacementScope.STOREFRONT, "炸鸡快餐", tags("amenity", "fast_food", "cuisine", "chicken"), false, "", "东部地区");
        add("高阳大排档", Category.FOOD, PlacementScope.STOREFRONT, "大排档", T_RESTAURANT, false, "", "高阳及周边");
        add("西北风", Category.FOOD, PlacementScope.STOREFRONT, "西北菜", T_RESTAURANT, false, "", "东南地区");
        add("汀泈基", Category.FOOD, PlacementScope.STOREFRONT, "炸鸡汉堡", tags("amenity", "fast_food", "cuisine", "burger"), false, "华夏炸鸡汉堡", "全国");
        add("梓里鸡", Category.FOOD, PlacementScope.STOREFRONT, "中式快餐", T_FAST_FOOD, false, "对标老乡鸡", "全国");
        add("慈阳牛肉汤", Category.FOOD, PlacementScope.STOREFRONT, "汤面快餐", T_FAST_FOOD, false, "", "全国");
        add("金关老面馆", Category.FOOD, PlacementScope.STOREFRONT, "面馆", tags("amenity", "restaurant", "cuisine", "noodle"), false, "板面拉面", "全国");
        add("西山拉面", Category.FOOD, PlacementScope.STOREFRONT, "面馆", tags("amenity", "restaurant", "cuisine", "noodle"), false, "西山风味", "全国");
        add("津寿司", Category.FOOD, PlacementScope.STOREFRONT, "寿司料理", tags("amenity", "restaurant", "cuisine", "sushi"), false, "对标滨寿司", "全国");
        add("素世娘", Category.FOOD, PlacementScope.STOREFRONT, "寿司料理", tags("amenity", "restaurant", "cuisine", "sushi"), false, "对标寿司郎", "全国");
        add("方大爷云吞", Category.FOOD, PlacementScope.STOREFRONT, "饺子云吞", T_FAST_FOOD, false, "对标大娘水饺", "全国");
        add("烤肉SUKI", Category.FOOD, PlacementScope.STOREFRONT, "烤肉", tags("amenity", "restaurant", "cuisine", "bbq"), false, "对标烧肉LIKE", "全国");
        add("溪梦里", Category.FOOD, PlacementScope.STOREFRONT, "便捷餐厅", T_RESTAURANT, false, "连锁便捷餐厅", "全国");
        add("麦穗时光", Category.FOOD, PlacementScope.STOREFRONT, "烘焙面包", T_BAKERY, false, "烘焙面包", "海角及周边");
        add("沙利亚", Category.FOOD, PlacementScope.STOREFRONT, "意式简餐", tags("amenity", "restaurant", "cuisine", "italian"), false, "意式", "全国");
        add("宜江景", Category.FOOD, PlacementScope.STOREFRONT, "高端餐饮", T_RESTAURANT, false, "高端餐饮", "全国");
        add("慷乐坡猪蹄饭", Category.FOOD, PlacementScope.STOREFRONT, "中式快餐", T_FAST_FOOD, false, "", "全国");

        // 拼好饭玩梗系列
        add("奔跑吧饭炒蛋", Category.FOOD, PlacementScope.STOREFRONT, "拼好饭", T_PINHAOFAN, true, "拼好饭玩梗", "全国");
        add("____很会炒饭", Category.FOOD, PlacementScope.STOREFRONT, "拼好饭", T_PINHAOFAN, true, "拼好饭玩梗", "全国");
        add("一家被炒面耽误之炒饭店", Category.FOOD, PlacementScope.STOREFRONT, "拼好饭", T_PINHAOFAN, true, "拼好饭玩梗", "全国");
        add("这家炒饭真的很ao吃", Category.FOOD, PlacementScope.STOREFRONT, "拼好饭", T_PINHAOFAN, true, "拼好饭玩梗", "全国");
        add("妾身____五套房就靠炒饭冒菜麻辣烫", Category.FOOD, PlacementScope.STOREFRONT, "拼好饭", T_PINHAOFAN, true, "拼好饭玩梗", "全国");
        add("重生之我在____做炒饭", Category.FOOD, PlacementScope.STOREFRONT, "拼好饭", T_PINHAOFAN, true, "拼好饭玩梗", "全国");

        // 茶饮咖啡
        add("此上此下", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "主营奶茶", "全国");
        add("冰雪果城", Category.FOOD, PlacementScope.STOREFRONT, "果茶奶茶", T_TEA, false, "果茶奶茶", "全国");
        add("一口茶", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "茶饮", "全国");
        add("吾曹冰室", Category.FOOD, PlacementScope.STOREFRONT, "茶餐厅冰室", T_RESTAURANT, false, "", "全国");
        add("暗藏玄鸡", Category.FOOD, PlacementScope.STOREFRONT, "主题咖啡", T_COFFEE, false, "鸟咖", "上京、央湖");
        add("杯茗Badme", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "对标古茗", "全国");
        add("杯茶Baytea", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "对标喜茶", "全国");
        add("奈茶的雪", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "对标奈雪", "全国");
        add("书迹烧仙草", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "满杯都是料", "全国");
        add("茶颜观色", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "网红城市", "某网红城市");
        add("爷爷萨德袅", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "", "全国");
        add("黑熊旦", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "对标甜啦啦", "全国");
        add("卡芙卡", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "对标卡旺卡", "灼华省");
        add("鹿肯", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "鹿头", "全国");
        add("雪茶", Category.FOOD, PlacementScope.STOREFRONT, "奶茶茶饮", T_TEA, false, "", "全国");
        add("夕照临河", Category.FOOD, PlacementScope.STOREFRONT, "茶饮咖啡", T_TEA, false, "", "海角及周边");
        add("一品豆香", Category.FOOD, PlacementScope.STOREFRONT, "甜品豆花", T_TEA, false, "一品豆花", "全国");
        add("瑞雪咖啡", Category.FOOD, PlacementScope.STOREFRONT, "连锁咖啡", T_COFFEE, false, "对标瑞幸", "全国");
        add("star coffee", Category.FOOD, PlacementScope.STOREFRONT, "连锁咖啡", T_COFFEE, false, "对标星巴克", "全国");
        add("科迪咖啡", Category.FOOD, PlacementScope.STOREFRONT, "连锁咖啡", T_COFFEE, false, "对标库迪", "全国");

        // ── 4. 公共服务：邮政物流网点（STOREFRONT）+ 交通/通信运营商（OPERATOR） ──
        add("华夏邮政", Category.SERVICE, PlacementScope.STOREFRONT, "邮政局", T_POST, false, "国有", "全国");
        add("速达邮", Category.SERVICE, PlacementScope.STOREFRONT, "快递网点", T_POST, false, "国家控股", "全国");
        add("华铁快运", Category.SERVICE, PlacementScope.STOREFRONT, "物流快运", T_LOGISTICS, false, "国有", "全国");
        add("闪顺", Category.SERVICE, PlacementScope.STOREFRONT, "快递网点", T_LOGISTICS, false, "私有", "全国");
        add("高全达通", Category.SERVICE, PlacementScope.STOREFRONT, "航空快递", T_LOGISTICS, false, "私有航空", "全国");
        add("华通快递", Category.SERVICE, PlacementScope.STOREFRONT, "快递网点", T_LOGISTICS, false, "对标中通", "全国");
        add("元驿", Category.SERVICE, PlacementScope.STOREFRONT, "快递驿站", T_POST, false, "对标丰巢", "全国");
        add("跑兔", Category.SERVICE, PlacementScope.STOREFRONT, "快递网点", T_LOGISTICS, false, "对标极兔", "全国");

        add("华夏电信", Category.SERVICE, PlacementScope.STOREFRONT, "电信营业厅", T_TELECOM, false, "", "全国");
        add("华联通信", Category.SERVICE, PlacementScope.STOREFRONT, "电信营业厅", T_TELECOM, false, "", "全国");
        add("大符大哥大", Category.SERVICE, PlacementScope.STOREFRONT, "电信营业厅", T_TELECOM, false, "", "全国");
        add("申通电信STe", Category.SERVICE, PlacementScope.STOREFRONT, "电信营业厅", T_TELECOM, false, "", "全国");

        // 交通与轨道运营商（PlacementScope.OPERATOR）
        add("华夏铁路HR", Category.SERVICE, PlacementScope.OPERATOR, "国铁运营商", T_TRANSIT_OFF, false, "国铁", "全国");
        add("京月电铁", Category.SERVICE, PlacementScope.OPERATOR, "城际电铁", T_TRANSIT_OFF, false, "Laoshu", "江渚局/上京");
        add("奇安捷交通", Category.SERVICE, PlacementScope.OPERATOR, "私铁运营商", T_TRANSIT_OFF, false, "对标小田急", "江渚局/上京");
        add("雨都高速电车", Category.SERVICE, PlacementScope.OPERATOR, "私铁运营商", T_TRANSIT_OFF, false, "对标相铁", "江渚局/上京");
        add("申铁", Category.SERVICE, PlacementScope.OPERATOR, "城际铁路", T_TRANSIT_OFF, false, "", "天南局/金沙");
        add("南江铁路", Category.SERVICE, PlacementScope.OPERATOR, "地方铁路", T_TRANSIT_OFF, false, "", "西百局/通堑");
        add("上京地铁", Category.SERVICE, PlacementScope.OPERATOR, "轨道交通", T_TRANSIT_OFF, false, "国有", "江渚局/上京");
        add("央湖轨道交通", Category.SERVICE, PlacementScope.OPERATOR, "轨道交通", T_TRANSIT_OFF, false, "", "天南局/央湖");
        add("南滨地铁", Category.SERVICE, PlacementScope.OPERATOR, "轨道交通", T_TRANSIT_OFF, false, "", "天南局/南滨");
        add("慈阳地铁", Category.SERVICE, PlacementScope.OPERATOR, "轨道交通", T_TRANSIT_OFF, false, "", "江渚局/慈阳");
        add("泠安轨道交通", Category.SERVICE, PlacementScope.OPERATOR, "轨道交通", T_TRANSIT_OFF, false, "", "东原局/泠安");
        add("津川轨道交通", Category.SERVICE, PlacementScope.OPERATOR, "轨道交通", T_TRANSIT_OFF, false, "", "东原局/津川");
        add("花江航空Air Floriant", Category.SERVICE, PlacementScope.OPERATOR, "载旗航司", T_TRANSIT_OFF, false, "载旗航空", "全国");
        add("金沙航空", Category.SERVICE, PlacementScope.OPERATOR, "航空公司", T_TRANSIT_OFF, false, "金沙省", "金沙省");
        add("灼华航空Air Zhuohua", Category.SERVICE, PlacementScope.OPERATOR, "航空公司", T_TRANSIT_OFF, false, "灼华省", "灼华省");
        add("高全达航GQ Airlines", Category.SERVICE, PlacementScope.OPERATOR, "货运航司", T_LOGISTICS, false, "货航", "全国");
        add("神州游龙联合交通", Category.SERVICE, PlacementScope.OPERATOR, "联合交通卡", T_TRANSIT_OFF, false, "对标交联", "全国");
        add("赤城通", Category.SERVICE, PlacementScope.OPERATOR, "区域交通卡", T_TRANSIT_OFF, false, "赤汤省", "赤汤省");
        add("TINACA", Category.SERVICE, PlacementScope.OPERATOR, "区域交通卡", T_TRANSIT_OFF, false, "HR天南", "天南管内");
        add("高阳通GPASS", Category.SERVICE, PlacementScope.OPERATOR, "都市圈交通卡", T_TRANSIT_OFF, false, "高阳都市圈", "高阳都市圈");

        // ── 5. 金融 ──
        add("华夏联合储蓄银行", Category.FINANCE, PlacementScope.STOREFRONT, "中央银行", T_BANK, false, "央行", "全国");
        add("乾元QYAN", Category.FINANCE, PlacementScope.OPERATOR, "银行卡组织", T_TRANSIT_OFF, false, "银行卡组织", "全国");
        add("华夏建设银行", Category.FINANCE, PlacementScope.STOREFRONT, "商业银行", T_BANK, false, "", "全国");
        add("华夏国家银行", Category.FINANCE, PlacementScope.STOREFRONT, "商业银行", T_BANK, false, "", "全国");
        add("华夏邮政银行", Category.FINANCE, PlacementScope.STOREFRONT, "商业银行", T_BANK, false, "", "全国");
        add("华夏工商银行", Category.FINANCE, PlacementScope.STOREFRONT, "商业银行", T_BANK, false, "", "全国");
        add("山河银行", Category.FINANCE, PlacementScope.STOREFRONT, "地方银行", T_BANK, false, "", "天南");
        add("江渚银行", Category.FINANCE, PlacementScope.STOREFRONT, "地方银行", T_BANK, false, "", "江渚");
        add("上京银行", Category.FINANCE, PlacementScope.STOREFRONT, "地方银行", T_BANK, false, "", "上京");
        add("高阳银行", Category.FINANCE, PlacementScope.STOREFRONT, "地方银行", T_BANK, false, "", "金沙高阳");
        add("慈阳银行", Category.FINANCE, PlacementScope.STOREFRONT, "地方银行", T_BANK, false, "", "灼华慈阳");
        add("津川银行", Category.FINANCE, PlacementScope.STOREFRONT, "地方银行", T_BANK, false, "", "海角津川");
        add("冚家人寿", Category.FINANCE, PlacementScope.STOREFRONT, "保险公司", T_INSURANCE, false, "", "全国");
        add("和平保险", Category.FINANCE, PlacementScope.STOREFRONT, "保险公司", T_INSURANCE, false, "", "全国");

        // ── 6. 酒店 ──
        add("万联酒店", Category.HOTEL, PlacementScope.STOREFRONT, "连锁酒店", T_HOTEL, false, "运营商+万联+酒店", "全国");
        add("宝丽斯", Category.HOTEL, PlacementScope.STOREFRONT, "连锁酒店", T_HOTEL, false, "酒店集团", "全国");
        add("碧玺", Category.HOTEL, PlacementScope.STOREFRONT, "高端酒店", T_HOTEL, false, "中侨旗下", "全国");
        add("东方快捷", Category.HOTEL, PlacementScope.STOREFRONT, "快捷酒店", T_HOTEL, false, "", "全国");
        add("华居会", Category.HOTEL, PlacementScope.STOREFRONT, "酒店集团", T_HOTEL, false, "酒店集团", "全国");
        add("勤化海润", Category.HOTEL, PlacementScope.STOREFRONT, "连锁酒店", T_HOTEL, false, "新城集团", "全国");
        add("西铁酒店", Category.HOTEL, PlacementScope.STOREFRONT, "站城酒店", T_HOTEL, false, "金铁西铁商业", "全国");
        add("如佳", Category.HOTEL, PlacementScope.STOREFRONT, "快捷酒店", T_HOTEL, false, "对标如家", "全国");
        add("宿益奇", Category.HOTEL, PlacementScope.STOREFRONT, "快捷酒店", T_HOTEL, false, "对标速八", "全国");
        add("浦江之星", Category.HOTEL, PlacementScope.STOREFRONT, "快捷酒店", T_HOTEL, false, "对标锦江之星", "全国");
        add("华荣大酒店", Category.HOTEL, PlacementScope.STOREFRONT, "星级酒店", T_HOTEL, false, "华荣集团", "全国");
        add("颐满", Category.HOTEL, PlacementScope.STOREFRONT, "高端酒店", T_HOTEL, false, "高端酒店", "全国");

        // ── 7. 娱乐 ──
        add("万邦影院", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "电影院", T_CINEMA, false, "", "全国");
        add("千达影城", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "电影院", T_CINEMA, false, "对标万达", "全国");
        add("极光剧院", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "剧院", T_THEATRE, false, "", "全国");
        add("Sig Club", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "夜店酒吧", T_KTV, false, "", "上京及周边");
        add("让·健身", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "健身房", T_FITNESS, false, "便捷健身房", "全国");
        add("风云又起", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "电玩游戏厅", T_ARCADE, false, "游戏厅", "全国");
        add("银河传奇", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "电玩游戏厅", T_ARCADE, false, "游戏厅", "全国");
        add("山姆熊欢乐世界", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "电玩游戏厅", T_ARCADE, false, "游戏厅", "全国");
        add("MYGOO麦歌", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "KTV", T_KTV, false, "", "全国");
        add("钱箱", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "KTV", T_KTV, false, "KTV", "全国");
        add("hi歌", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "KTV", T_KTV, false, "KTV", "全国");
        add("hey KTV", Category.ENTERTAINMENT, PlacementScope.STOREFRONT, "KTV", T_KTV, false, "", "全国");

        // ── 8. 汽车 ──
        add("过去", Category.AUTO, PlacementScope.STOREFRONT, "新能源4S店", T_CAR_SHOP, false, "新能源", "全国");
        add("越途", Category.AUTO, PlacementScope.STOREFRONT, "汽车4S店", T_CAR_SHOP, false, "高阳汽车", "全国");
        add("极速", Category.AUTO, PlacementScope.STOREFRONT, "新能源4S店", T_CAR_SHOP, false, "新能源", "全国");
        add("大米", Category.AUTO, PlacementScope.STOREFRONT, "新能源4S店", T_CAR_SHOP, false, "新能源", "全国");
        add("哈基林", Category.AUTO, PlacementScope.STOREFRONT, "轮胎汽修", T_CAR_REPAIR, false, "轮胎连锁维修", "全国");
    }

    // ── 查询方法 ────────────────────────────────────────────────────────────────

    public static List<Brand> getAllBrands() {
        return new ArrayList<>(ALL_BRANDS);
    }

    public static List<Brand> getBrandsByCategory(Category category) {
        if (category == null) return getAllBrands();
        return ALL_BRANDS.stream()
                .filter(b -> b.category == category)
                .toList();
    }

    public static List<Brand> search(Category category, String keyword, boolean includePlayful) {
        return search(null, category, HuaxiaRegion.NATIONAL, keyword, includePlayful);
    }

    public static List<Brand> search(PlacementScope scope, Category category, HuaxiaRegion region,
                                     String keyword, boolean includePlayful) {
        HuaxiaRegion reg = region == null ? HuaxiaRegion.NATIONAL : region;
        return ALL_BRANDS.stream()
                .filter(b -> scope == null || b.scope == scope)
                .filter(b -> category == null || b.category == category)
                .filter(b -> reg.acceptsBrandRegion(b.region))
                .filter(b -> includePlayful || !b.playful)
                .filter(b -> b.matches(keyword))
                .toList();
    }

    public static List<Category> getCategories() {
        return Arrays.asList(Category.values());
    }
}
