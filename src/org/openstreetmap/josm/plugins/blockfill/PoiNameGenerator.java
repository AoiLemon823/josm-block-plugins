package org.openstreetmap.josm.plugins.blockfill;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * POI 名称生成器 — 四场景字号精修版
 * <p>
 * 读取 {@code poi-name-vocabulary.tsv}，按场景前缀过滤，使用 (seed XOR 坐标哈希) 稳定组合字号与业态后缀，
 * 自动消除首尾重字，并提供中文友好类别名与真实街道业态出现权重。
 */
public class PoiNameGenerator {

    public enum Scene {
        OLDTOWN("oldtown_", "老城区"),
        VILLAGE("village_", "城中村"),
        STREET("street_", "街边商业"),
        MALL("mall_", "综合体");

        final String prefix;
        final String displayName;

        Scene(String prefix, String displayName) {
            this.prefix = prefix;
            this.displayName = displayName;
        }
    }

    private static final Map<String, String> TYPE_LABELS = Map.ofEntries(
            Map.entry("restaurant", "餐饮馆子 (restaurant)"),
            Map.entry("noodle", "粉面汤粉 (noodle)"),
            Map.entry("breakfast", "早点包粥 (breakfast)"),
            Map.entry("snack", "夜宵烧烤 (snack)"),
            Map.entry("dessert", "糖水凉茶 (dessert)"),
            Map.entry("shop", "便利士多 (shop)"),
            Map.entry("grocery", "生鲜果蔬 (grocery)"),
            Map.entry("grain", "粮油干货 (grain)"),
            Map.entry("tobacco", "烟酒商行 (tobacco)"),
            Map.entry("hardware", "五金水电 (hardware)"),
            Map.entry("repair", "数码家电维修 (repair)"),
            Map.entry("courier", "快递驿站 (courier)"),
            Map.entry("pharmacy", "药房国药堂 (pharmacy)"),
            Map.entry("clinic", "社区诊所 (clinic)"),
            Map.entry("dental", "口腔齿科 (dental)"),
            Map.entry("barber", "理发美发 (barber)"),
            Map.entry("laundry", "干洗自助洗衣 (laundry)"),
            Map.entry("cafe", "咖啡鲜果茶 (cafe)"),
            Map.entry("tea", "传统茶馆 (tea)"),
            Map.entry("bakery", "手作烘焙 (bakery)"),
            Map.entry("bookstore", "书店书屋 (bookstore)"),
            Map.entry("stationery", "文具图文 (stationery)"),
            Map.entry("flower", "鲜花绿植 (flower)"),
            Map.entry("pet", "宠物洗护 (pet)"),
            Map.entry("fitness", "健身普拉提 (fitness)"),
            Map.entry("tutoring", "素质培训 (tutoring)"),
            Map.entry("childcare", "托育早教 (childcare)"),
            Map.entry("bank", "银行网点 (bank)"),
            Map.entry("property", "物业置业 (property)"),
            Map.entry("bath", "足道养生 (bath)"),
            Map.entry("photo", "照相摄影 (photo)"),
            Map.entry("gift", "文创好物 (gift)"),
            Map.entry("tailor", "裁缝改衣 (tailor)"),
            Map.entry("antique", "古玩旧货 (antique)"),
            Map.entry("handicraft", "传统手作 (handicraft)"),
            Map.entry("recycling", "环保回收 (recycling)"),
            Map.entry("market", "生鲜市集 (market)"),
            Map.entry("fashion", "服饰买手 (fashion)"),
            Map.entry("cosmetics", "美妆护肤 (cosmetics)"),
            Map.entry("jewelry", "珠宝首饰 (jewelry)"),
            Map.entry("electronics", "数码体验 (electronics)"),
            Map.entry("optician", "视光眼镜 (optician)"),
            Map.entry("sports", "运动户外 (sports)"),
            Map.entry("home", "家居生活 (home)"),
            Map.entry("baby", "母婴童装 (baby)"),
            Map.entry("toy", "潮玩益智 (toy)"),
            Map.entry("cinema", "电影影城 (cinema)"),
            Map.entry("spa", "水疗美容 (spa)"),
            Map.entry("escape", "沉浸密室 (escape)"),
            Map.entry("arcade", "电玩游艺 (arcade)"),
            Map.entry("karaoke", "量贩KTV (karaoke)"),
            Map.entry("exhibition", "艺术展厅 (exhibition)")
    );

    public static String displayLabel(String baseType) {
        if (baseType == null) return "";
        return TYPE_LABELS.getOrDefault(baseType, baseType);
    }

    /** Realistic street-level frequency weight so everyday eateries/convenience stores outnumber clinics/banks. */
    public static int streetFrequencyWeight(String baseType) {
        if (baseType == null) return 2;
        return switch (baseType) {
            case "restaurant", "shop", "noodle" -> 7;
            case "breakfast", "snack", "grocery", "cafe", "bakery", "fashion" -> 5;
            case "pharmacy", "barber", "hardware", "dessert", "courier", "tobacco", "cosmetics" -> 4;
            case "repair", "laundry", "tea", "flower", "stationery", "pet", "electronics", "sports" -> 3;
            case "clinic", "dental", "tutoring", "fitness", "bookstore", "tailor", "grain", "gift", "optician", "baby", "toy", "home" -> 2;
            default -> 1;
        };
    }

    /** POI 类型定义（type 去掉场景前缀后的基础类型）*/
    public static class PoiEntry {
        final String type;
        final String osmTags;
        final String[] rootWords;
        final String[] suffixes;

        PoiEntry(String type, String osmTags, String rootWords, String suffixes) {
            this.type = type;
            this.osmTags = osmTags;
            this.rootWords = rootWords.split("\\|");
            this.suffixes = suffixes.split("\\|");
        }

        /** 生成名字：用 seed XOR 坐标哈希选词根和后缀，支持按华夏大区注入地域风味，并自动规避叠字重复 */
        String generateName(long seed, double lat, double lon, HuaxiaChainPoiGenerator.HuaxiaRegion region) {
            long hash = seed ^ coordHash(lat, lon);
            Random rng = new Random(hash);

            String[] regionRoots = regionalRootsFor(region);
            String[] regionSuffixes = regionalSuffixesFor(region, type);

            String root = (regionRoots.length > 0 && rng.nextDouble() < 0.38)
                    ? regionRoots[rng.nextInt(regionRoots.length)]
                    : rootWords[rng.nextInt(rootWords.length)].trim();

            String suffix = (regionSuffixes.length > 0 && rng.nextDouble() < 0.45)
                    ? regionSuffixes[rng.nextInt(regionSuffixes.length)]
                    : suffixes[rng.nextInt(suffixes.length)].trim();

            for (int retry = 0; retry < 6 && hasOverlap(root, suffix); retry++) {
                suffix = suffixes[rng.nextInt(suffixes.length)].trim();
            }
            if (!root.isEmpty() && !suffix.isEmpty()
                    && root.charAt(root.length() - 1) == suffix.charAt(0)
                    && (root.length() + suffix.length() - 1) >= 4) {
                return root + suffix.substring(1);
            }
            return root + suffix;
        }

        private static String[] regionalRootsFor(HuaxiaChainPoiGenerator.HuaxiaRegion region) {
            if (region == null || region == HuaxiaChainPoiGenerator.HuaxiaRegion.NATIONAL) return EMPTY_ARR;
            return switch (region) {
                case JINGJI_JIANGZHU -> new String[]{
                        "上京", "江渚", "花江", "慈阳", "落花", "镇海", "京承", "东虹",
                        "白鹭", "云渚", "青溪", "镜城", "镜海", "兰渚", "烟波", "锦江"};
                case TIANNAN_JINSHA -> new String[]{
                        "央湖", "天南", "金沙", "高阳", "南滨", "空岛", "海角", "津川",
                        "泠安", "秀水", "星港", "潮湾", "滨海", "蔚津", "汐沱", "阳东"};
                case GUANGDONG_NANLU -> new String[]{
                        "光东", "南陆", "南岸", "櫾州", "定海", "望海", "榕荫", "荔香",
                        "椰风", "海韵", "潮生", "阿添", "阿发", "明记", "添记", "兴记"};
                case DONGYUAN_ZHUOHUA -> new String[]{
                        "东原", "灼华", "赤汤", "墨渡", "华岭", "西山", "宽亭", "汤泉",
                        "石莲", "威州", "广海", "至夏", "麓原", "常营", "松岭", "清泉"};
                case XIBAI_TONGQIAN -> new String[]{
                        "西百", "通堑", "天门", "符港", "符韵", "会川", "高湖", "千岩",
                        "青崖", "云栈", "山城", "江峡", "赤壁", "竹海", "翠屏", "雾峰"};
                case MINUO_XIHAI -> new String[]{
                        "米诺", "幻州", "古嶝", "瓦嘉", "嘎拉", "肇诺", "戴州", "青原",
                        "金帐", "雪峰", "牧歌", "长风", "驼铃", "苍原", "天苍", "银鞍"};
                case NATIONAL -> EMPTY_ARR;
            };
        }

        private static String[] regionalSuffixesFor(HuaxiaChainPoiGenerator.HuaxiaRegion region, String baseType) {
            if (region == null || region == HuaxiaChainPoiGenerator.HuaxiaRegion.NATIONAL || baseType == null) {
                return EMPTY_ARR;
            }
            return switch (region) {
                case JINGJI_JIANGZHU -> switch (baseType) {
                    case "restaurant" -> new String[]{"江渚菜馆", "花江鱼馆", "老京味菜馆", "水乡私房菜", "画舫食府"};
                    case "noodle" -> new String[]{"清汤面坊", "细面馆", "浇头面家", "片儿川面馆", "蟹粉汤面"};
                    case "tea", "cafe" -> new String[]{"评弹茶楼", "江畔茶社", "云渚茗茶", "古运咖啡馆"};
                    case "dessert" -> new String[]{"桂花糕铺", "酒酿圆子铺", "江渚糖水屋"};
                    default -> EMPTY_ARR;
                };
                case TIANNAN_JINSHA -> switch (baseType) {
                    case "restaurant" -> new String[]{"海港海鲜楼", "金沙小馆", "高阳大排档", "渔港风味馆", "滨海酒家"};
                    case "noodle" -> new String[]{"海鲜粉面", "沙茶面馆", "鱼丸汤粉", "高汤海味面"};
                    case "cafe", "tea" -> new String[]{"滨海咖啡屋", "港湾茶饮", "海风轻食咖"};
                    case "snack" -> new String[]{"海鲜烧烤档", "炭烤生蚝摊", "海港夜排档"};
                    default -> EMPTY_ARR;
                };
                case GUANGDONG_NANLU -> switch (baseType) {
                    case "restaurant" -> new String[]{"光东菜馆", "早茶酒楼", "明炉烧腊", "老火靓汤馆", "煲仔饭馆"};
                    case "noodle" -> new String[]{"竹升云吞面", "牛腩河粉", "猪脚粉面", "鲜虾云吞铺"};
                    case "breakfast" -> new String[]{"石磨肠粉档", "早茶点心铺", "艇仔粥档", "拉肠早点"};
                    case "dessert" -> new String[]{"老字号糖水", "草本凉茶铺", "姜撞奶甜品", "双皮奶铺"};
                    default -> EMPTY_ARR;
                };
                case DONGYUAN_ZHUOHUA -> switch (baseType) {
                    case "restaurant" -> new String[]{"华岭土菜馆", "汤泉私房菜", "地锅柴火鸡", "灼华老菜馆", "炖锅食府"};
                    case "noodle" -> new String[]{"牛肉汤面馆", "老派板面", "羊肉烩面馆", "手擀油泼面"};
                    case "tea", "cafe" -> new String[]{"灼华茗茶社", "山泉茶楼", "云雾茶庄"};
                    case "bath" -> new String[]{"赤汤温泉馆", "汤泉足道", "草本汤浴"};
                    default -> EMPTY_ARR;
                };
                case XIBAI_TONGQIAN -> switch (baseType) {
                    case "restaurant" -> new String[]{"江湖菜馆", "山城老火锅", "酸汤鱼馆", "豆花饭庄", "干锅鸡煲"};
                    case "noodle" -> new String[]{"红油抄手铺", "酸辣粉馆", "豌杂面馆", "鲜肉米线铺"};
                    case "snack" -> new String[]{"冰粉冷锅串", "铁板洋芋摊", "炭烤脑花档", "麻辣卤味铺"};
                    case "tea" -> new String[]{"盖碗老茶馆", "竹椅茶社", "山城坝坝茶"};
                    default -> EMPTY_ARR;
                };
                case MINUO_XIHAI -> switch (baseType) {
                    case "restaurant" -> new String[]{"手抓羊肉馆", "草原炙烤屋", "大盘鸡饭庄", "牛羊汤锅馆", "边城风味楼"};
                    case "noodle" -> new String[]{"草原拉条子", "牛肉拌面馆", "羊杂汤粉", "炒烤面铺"};
                    case "tea", "cafe" -> new String[]{"咸奶茶馆", "草原酥油茶", "牧场奶咖屋"};
                    case "snack" -> new String[]{"馕坑烤肉摊", "红柳烤串档", "烤包子铺", "风干牛肉行"};
                    default -> EMPTY_ARR;
                };
                case NATIONAL -> EMPTY_ARR;
            };
        }

        private static final String[] EMPTY_ARR = new String[0];

        private static boolean hasOverlap(String root, String suffix) {
            if (root.isEmpty() || suffix.isEmpty()) return false;
            if (root.charAt(root.length() - 1) == suffix.charAt(0)) return true;
            return suffix.contains(root) || root.contains(suffix);
        }

        /** 坐标哈希：微小偏移也产生不同哈希，同一位置稳定 */
        private static long coordHash(double lat, double lon) {
            long latBits = Double.doubleToLongBits(lat);
            long lonBits = Double.doubleToLongBits(lon);
            return latBits * 31L + lonBits;
        }

        Map<String, String> parseTags() {
            Map<String, String> tags = new LinkedHashMap<>();
            for (String pair : osmTags.split(";")) {
                String[] kv = pair.split("=", 2);
                if (kv.length == 2) tags.put(kv[0].trim(), kv[1].trim());
            }
            return tags;
        }
    }

    private final Map<String, List<PoiEntry>> entriesByType = new LinkedHashMap<>();
    private final HuaxiaChainPoiGenerator.HuaxiaRegion region;
    private final long seed;

    public PoiNameGenerator(Set<Scene> scenes, long seed) {
        this(scenes, HuaxiaChainPoiGenerator.HuaxiaRegion.NATIONAL, seed);
    }

    public PoiNameGenerator(Set<Scene> scenes, HuaxiaChainPoiGenerator.HuaxiaRegion region, long seed) {
        this.region = region == null ? HuaxiaChainPoiGenerator.HuaxiaRegion.NATIONAL : region;
        this.seed = seed;
        loadEntries(scenes);
    }

    private void loadEntries(Set<Scene> scenes) {
        if (scenes == null || scenes.isEmpty()) return;
        InputStream is = getClass().getResourceAsStream("/poi-name-vocabulary.tsv");
        if (is == null) return;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split("\t");
                if (parts.length != 4) continue;

                String fullType = parts[0].trim();
                String osmTags = parts[1].trim();
                String rootWords = parts[2].trim();
                String suffixes = parts[3].trim();

                boolean match = false;
                String baseType = fullType;
                for (Scene scene : scenes) {
                    if (fullType.startsWith(scene.prefix)) {
                        match = true;
                        baseType = fullType.substring(scene.prefix.length());
                        break;
                    }
                }
                if (!match) continue;

                PoiEntry entry = new PoiEntry(baseType, osmTags, rootWords, suffixes);
                entriesByType.computeIfAbsent(baseType, k -> new ArrayList<>()).add(entry);
            }
        } catch (IOException ignored) {
            // Keep loaded subset on stream close failure
        }
    }

    public Set<String> availableTypes() {
        return entriesByType.keySet();
    }

    public Map<String, String> generate(String type, double lat, double lon) {
        List<PoiEntry> candidates = entriesByType.get(type);
        if (candidates == null || candidates.isEmpty()) return Map.of();

        long hash = seed ^ PoiEntry.coordHash(lat, lon);
        Random rng = new Random(hash);
        PoiEntry entry = candidates.get(rng.nextInt(candidates.size()));

        Map<String, String> result = new LinkedHashMap<>(entry.parseTags());
        result.put("name", entry.generateName(seed, lat, lon, region));
        return result;
    }

    public List<Map<String, String>> generateBatch(String type, List<double[]> coords) {
        List<Map<String, String>> results = new ArrayList<>();
        for (double[] coord : coords) {
            results.add(generate(type, coord[0], coord[1]));
        }
        return results;
    }
}
