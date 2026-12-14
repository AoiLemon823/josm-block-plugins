package org.openstreetmap.josm.plugins.blocklayout;

import java.awt.Color;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Maps regulatory detailed planning (CN-2023 {@code blockfill:class}) and standard OSM land-use tags
 * onto OFMP real-world block template families and localized East Asian urban fabric presets.
 * Pure Java with zero JOSM runtime dependencies.
 */
public final class OfmpStyleMatcher {

    public enum Style {
        CHINA("china", "中式住区肌理", "国内住宅/大院（自动 6/11/18 层阶梯高度）", new Color(218, 128, 56)),
        URBAN_VILLAGE("china-urban-village", "华南城中村/握手楼", "高密窄巷、贴线握手楼与平顶（5–8层主调）", new Color(208, 86, 52)),
        OLD_TOWN("china-old-town", "传统老城街巷", "1–3层传统坡顶民居、历史街巷与低层铺面", new Color(168, 118, 76)),
        JAPAN("japan", "日系街坊/一户建", "高密街巷、2–3层独立一户建与中小公寓", new Color(214, 92, 122)),
        MIXED_RESIDENTIAL("global-mixed-residential", "现代混合公寓", "板塔结合、多层与中高层围合/行列住区", new Color(70, 136, 214)),
        COMMERCIAL("global-commercial", "传统商业街区", "高覆盖率沿街商业、骑楼与街坊零售裙房", new Color(224, 86, 86)),
        OFFICE("global-office", "商务办公/CBD", "商务写字楼、总部园区与错落高层天际线", new Color(156, 92, 204)),
        INDUSTRIAL("global-industrial", "现代产业/物流园", "大跨度高空间厂房、仓储物流与园区研发楼", new Color(122, 132, 156)),
        EUROPE("europe", "欧式围合街坊", "4–7层经典沿街连续檐口与内院围合肌理", new Color(92, 158, 126)),
        NORTH_AMERICA("north-america", "北美低密街区", "1–2层郊区独立住宅与规则街格商业混合", new Color(96, 156, 196));

        private final String id;
        private final String label;
        private final String hint;
        private final Color accent;

        Style(String id, String label, String hint, Color accent) {
            this.id = id;
            this.label = label;
            this.hint = hint;
            this.accent = accent;
        }

        public String id() { return id; }
        public String label() { return label; }
        public String hint() { return hint; }
        public Color accent() { return accent; }

        public boolean isResidentialFlavor() {
            return this == CHINA
                    || this == URBAN_VILLAGE
                    || this == OLD_TOWN
                    || this == JAPAN
                    || this == MIXED_RESIDENTIAL
                    || this == EUROPE
                    || this == NORTH_AMERICA;
        }

        public static Style fromId(String id) {
            if (id == null) return CHINA;
            for (Style s : values()) {
                if (s.id.equalsIgnoreCase(id.trim())) return s;
            }
            return CHINA;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private OfmpStyleMatcher() {}

    public static List<Style> allStyles() {
        return List.of(Style.values());
    }

    /**
     * Resolves the OFMP style for a parcel given its OSM / BlockFill tags.
     * When {@code autoMatch} is enabled, commercial/office/industrial parcels automatically switch
     * to their matching functional pack while residential parcels respect the user's chosen residential flavor.
     */
    public static Style resolve(Map<String, String> tags, Style preferred, boolean autoMatch) {
        Style base = preferred == null ? Style.CHINA : preferred;
        if (!autoMatch || tags == null || tags.isEmpty()) {
            return base;
        }

        Style residentialChoice = base.isResidentialFlavor() ? base : Style.CHINA;
        String name = clean(tags.get("name"));

        if (containsUrbanVillageKeyword(name)) {
            return Style.URBAN_VILLAGE;
        }
        if (containsOldTownKeyword(name)) {
            return Style.OLD_TOWN;
        }

        String cnCode = clean(tags.get("blockfill:class"));
        if (!cnCode.isEmpty()) {
            if (cnCode.startsWith("0902") || cnCode.startsWith("0801") || cnCode.startsWith("0802")) {
                return Style.OFFICE;
            }
            if (cnCode.startsWith("0901") || cnCode.startsWith("0903") || cnCode.startsWith("0904")) {
                return Style.COMMERCIAL;
            }
            if (cnCode.startsWith("10") || cnCode.startsWith("11") || cnCode.startsWith("12") || cnCode.startsWith("13")) {
                return Style.INDUSTRIAL;
            }
            if (cnCode.equals("0703") || cnCode.equals("0704")) {
                if (base == Style.JAPAN || base == Style.OLD_TOWN) return base;
                return Style.URBAN_VILLAGE;
            }
            if (cnCode.startsWith("07") || cnCode.startsWith("08")) {
                return residentialChoice;
            }
        }

        String landuse = clean(tags.get("landuse")).toLowerCase(Locale.ROOT);
        String commercialSub = clean(tags.get("commercial")).toLowerCase(Locale.ROOT);
        String amenity = clean(tags.get("amenity")).toLowerCase(Locale.ROOT);
        String historic = clean(tags.get("historic")).toLowerCase(Locale.ROOT);

        if (!historic.isEmpty()) {
            return Style.OLD_TOWN;
        }
        if ("industrial".equals(landuse) || "warehouse".equals(landuse) || "port".equals(landuse) || "quarry".equals(landuse)) {
            return Style.INDUSTRIAL;
        }
        if ("retail".equals(landuse)) {
            return Style.COMMERCIAL;
        }
        if ("commercial".equals(landuse)) {
            if ("office".equals(commercialSub) || "business".equals(commercialSub)
                    || containsOfficeKeyword(name)) {
                return Style.OFFICE;
            }
            return Style.COMMERCIAL;
        }
        if ("residential".equals(landuse)) {
            return residentialChoice;
        }
        if ("research_institute".equals(amenity) || "townhall".equals(amenity) || "courthouse".equals(amenity)) {
            return Style.OFFICE;
        }
        if ("marketplace".equals(amenity)) {
            return Style.COMMERCIAL;
        }

        return base;
    }

    private static boolean containsUrbanVillageKeyword(String text) {
        if (text.isEmpty()) return false;
        return text.contains("城中村")
                || text.contains("握手楼")
                || text.contains("旧村");
    }

    private static boolean containsOldTownKeyword(String text) {
        if (text.isEmpty()) return false;
        return text.contains("历史文化街区")
                || text.contains("老街")
                || text.contains("古镇")
                || text.contains("古城");
    }

    private static boolean containsOfficeKeyword(String text) {
        if (text.isEmpty()) return false;
        String upper = text.toUpperCase(Locale.ROOT);
        return upper.contains("CBD")
                || text.contains("商务")
                || text.contains("金融")
                || text.contains("写字楼")
                || text.contains("大厦")
                || text.contains("总部")
                || text.contains("科创");
    }

    private static String clean(String v) {
        return v == null ? "" : v.trim();
    }
}
