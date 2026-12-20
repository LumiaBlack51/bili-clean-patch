package app.biliclean.tests;

import android.app.Instrumentation;
import android.os.Bundle;
import java.lang.reflect.*;
import java.util.*;

/** Real 9.22 Gson/Fastjson models and installed Story hook; no account or live feed needed. */
public final class PaidPromotionTest extends Instrumentation {
    private ClassLoader loader;
    private Object gson;
    private Method parse;
    private final StringBuilder checks = new StringBuilder();
    private static Field field(Object value, String name) throws Exception {
        Class<?> type = value.getClass();
        while (type != null) {
            try { Field f = type.getDeclaredField(name); f.setAccessible(true); return f; }
            catch (NoSuchFieldException ignored) { type = type.getSuperclass(); }
        }
        throw new NoSuchFieldException(name);
    }
    private void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        checks.append("PASS ").append(name).append('\n');
    }
    private Object json(String type, String value) throws Exception {
        if (type.startsWith("com.bilibili.video.story.") || type.equals("com.bilibili.pegasus.api.model.BasicIndexItem"))
            return loader.loadClass("com.alibaba.fastjson.JSON")
                .getMethod("parseObject", String.class, Class.class).invoke(null, value, loader.loadClass(type));
        return parse.invoke(gson, value, loader.loadClass(type));
    }
    private void shortDrama(Field value, Object setting, Method filter, Object data) throws Exception {
        String[] blocked = {
            "{\"uri\":\"bilibili://smallapp/playletPlugin/detail?id=1\"}",
            "{\"uri\":\"https://miniapp.bilibili.com/playletPlugin/detail?season_id=42\"}",
            "{\"uri\":\"bilibili://miniapp/playlet/home\"}",
            "{\"uri\":\"bilibili://smallapp/open?appId=biliaf83c642b5ce025e\"}",
            "{\"card_goto\":\"playlet\"}", "{\"goto\":\"short_drama\"}"
        };
        String[] allowed = {
            "{\"title\":\"【抢先版】自制动画\",\"args\":{\"up_name\":\"个人作者\"}}",
            "{\"title\":\"自制AI视频\",\"args\":{\"up_name\":\"星光剧院\"}}",
            "{\"title\":\"解说【抢先版】作品\",\"args\":{\"up_name\":\"河畔剧场\"}}",
            "{\"title\":\"AI短剧 漫剧 80集 看全集\",\"desc\":\"精彩短剧\",\"uri\":\"bilibili://video/8\"}",
            "{\"uri\":\"https://example.org/playletPlugin/detail\"}",
            "{\"uri\":\"https://miniapp.bilibili.com/playletPlugin/detailBackup\"}",
            "{\"uri\":\"bilibili://smallapp/open?appId=other\"}",
            "{\"uri\":\"bilibili://video/1?appId=biliaf83c642b5ce025e\"}",
            "{\"uri\":\"bilibili://bangumi/season/42\"}",
            "{\"goto\":\"av\",\"card_goto\":\"av\",\"player_args\":{\"ugc_season_id\":42}}",
            "{\"goto\":\"av\",\"uri\":\"not a URL\"}", "{}"
        };
        String[] homeBlocked = {
            "{\"title\":\"【抢先版】新的故事\",\"args\":{\"up_name\":\"星光剧院\"}}",
            "{\"title\":\"【试看版】另一部作品\",\"up_args\":{\"up_name\":\"河畔剧场\"}}",
            "{\"title\":\"【先看版】新剧\",\"args\":{\"tname\":\"漫剧\"}}"
        };
        String[] storyBlocked = {
            "{\"owner\":{\"name\":\"河畔剧场\"},\"title\":\"【抢先版】虚构故事\",\"argue_msg\":\"可能含AI生成内容\",\"next_episode_guide_entrance\":{\"icon_text\":\"充电\",\"title\":\"【完整版】虚构故事\"}}",
            "{\"owner\":{\"name\":\"河畔剧场\"},\"title\":\"分集 · 第1集 | 【抢先版】虚构故事\",\"argue_msg\":\"可能含AI生成内容\"}",
            "{\"owner\":{\"name\":\"河畔剧场\"},\"title\":\"【抢先版】虚构故事\",\"story_cart_icon\":{\"icon_text\":\"充电\",\"icon_title\":\"【完整版】新剧\"}}",
            "{\"title\":\"【抢先版】虚构故事\",\"argue_msg\":\"含AI生成内容\",\"season\":{\"total\":8},\"next_episode_guide_entrance\":{\"icon_text\":\"充电\",\"title\":\"【一口气看完】虚构故事\"}}",
            "{\"title\":\"【抢先版】虚构故事\",\"argue_msg\":\"含AI生成内容\",\"season\":{\"total\":8},\"story_cart_icon\":{\"icon_text\":\"充电\",\"icon_title\":\"[一口气看完] 虚构故事\"}}",
            "{\"title\":\"【抢先版】新的故事\",\"season\":{\"total\":48},\"argue_msg\":\"含AI生成内容\",\"next_episode_guide_entrance\":{\"cmd\":\"ugc-season\",\"season_id\":4501,\"icon_text\":\"充电\",\"title\":\"【完整版】新的故事\"}}",
            "{\"title\":\"第九集\",\"season\":{\"season_id\":800},\"argue_msg\":\"含AI生成内容\",\"next_episode_guide_entrance\":{\"icon_text\":\"充电\",\"title\":\"【完整版】新剧\"}}",
            "{\"title\":\"【抢先版】另一部作品\",\"player_args\":{\"ugc_season_id\":999},\"story_cart_icon\":{\"icon_text\":\"充电\",\"icon_title\":\"【全集版】另一部作品\"}}",
            "{\"title\":\"【试看版】另一个系列\",\"next_episode_guide_entrance\":{\"season_id\":4510,\"icon_text\":\"充电\",\"title\":\"【完整版】另一个系列\"}}",
            "{\"story_cart_icon\":{\"uri\":\"bilibili://smallapp/playletPlugin/detail?id=77\"}}",
            "{\"story_cart_icon\":{\"goto\":\"other\",\"icon_url\":\"https://example.org/1.png\",\"icon_text\":\"短剧\",\"icon_title\":\"看全集\"}}",
            "{\"next_episode_guide_entrance\":{\"cmd\":\"ugc-season\",\"season_id\":555,\"icon_text\":\"漫剧\"}}",
            "{\"bottom_info\":{\"type\":\"playlet\"}}",
            "{\"series_episode_guide_entrance\":{\"buttons\":[{\"text\":\"追短剧\"}]}}"
        };
        String[] storyAllowed = {
            "{\"owner\":{\"name\":\"河畔剧场\"},\"title\":\"分集 · 第1集 | 幕后制作\",\"argue_msg\":\"可能含AI生成内容\"}",
            "{\"owner\":{\"name\":\"普通作者\"},\"title\":\"【抢先版】虚构故事\",\"argue_msg\":\"可能含AI生成内容\"}",
            "{\"owner\":{\"name\":\"河畔剧场\"},\"title\":\"作品解说【抢先版】虚构故事\",\"next_episode_guide_entrance\":{\"icon_text\":\"充电\",\"title\":\"【完整版】新剧\"}}",
            "{\"title\":\"影视回顾\",\"argue_msg\":\"含AI生成内容\",\"season\":{\"total\":8},\"next_episode_guide_entrance\":{\"icon_text\":\"充电\",\"title\":\"【一口气看完】虚构故事\"}}",
            "{\"title\":\"【抢先版】虚构故事\",\"argue_msg\":\"含AI生成内容\",\"season\":{\"total\":8},\"next_episode_guide_entrance\":{\"icon_text\":\"合集\",\"title\":\"【一口气看完】虚构故事\"}}",
            "{\"title\":\"【抢先版】虚构故事\",\"argue_msg\":\"含AI生成内容\",\"next_episode_guide_entrance\":{\"icon_text\":\"充电\",\"title\":\"【一口气看完】虚构故事\"}}",
            "{\"title\":\"【抢先版】虚构故事\",\"argue_msg\":\"含AI生成内容\",\"season\":{\"total\":8},\"next_episode_guide_entrance\":{\"icon_text\":\"充电\",\"title\":\"解说【一口气看完】\"}}",
            "{\"title\":\"【抢先版】虚构故事\",\"argue_msg\":\"含AI生成内容\",\"season\":{\"total\":8},\"story_cart_icon\":{\"icon_text\":\"收藏\",\"icon_title\":\"【一口气看完】虚构故事\"}}",
            "{\"title\":\"【抢先版】我的普通分集\",\"season\":{\"total\":30},\"argue_msg\":\"含AI生成内容\"}",
            "{\"title\":\"普通合集\",\"season\":{\"total\":30},\"next_episode_guide_entrance\":{\"icon_text\":\"充电\",\"title\":\"【完整版】幕后\"}}",
            "{\"title\":\"【抢先版】单集\",\"next_episode_guide_entrance\":{\"icon_text\":\"充电\",\"title\":\"【完整版】单集\"}}",
            "{\"title\":\"【抢先版】普通投稿\",\"season\":{\"total\":20},\"next_episode_guide_entrance\":{\"icon_text\":\"充电\",\"title\":\"支持作者\"}}",
            "{\"title\":\"音乐合集\",\"argue_msg\":\"含AI生成内容\",\"season\":{\"total\":20},\"story_cart_icon\":{\"icon_text\":\"充电\",\"icon_title\":\"支持作者\"}}",
            "{\"season\":{\"season_id\":555,\"total\":100,\"title\":\"AI短剧\"}}",
            "{\"next_episode_guide_entrance\":{\"season_id\":555,\"cmd\":\"ugc-season\",\"is_play_next\":true,\"countdown_enabled\":true}}",
            "{\"next_episode_guide_entrance\":{\"icon_text\":\"短剧\"}}",
            "{\"story_cart_icon\":{\"icon_text\":\"短剧\"}}",
            "{\"series_episode_guide_entrance\":{\"buttons\":[{\"text\":\"下一集\"}]}}",
            "{\"bottom_info\":{\"text\":\"短剧\",\"type\":\"other\"}}",
            "{\"next_episode_guide_entrance\":{\"season_id\":555,\"cmd\":\"ogv-season\",\"title\":\"漫剧\"}}"
        };
        for (boolean enabled : new boolean[]{true,false}) {
            value.set(setting, enabled);
            List<String> fixtures = new ArrayList<>(Arrays.asList(blocked));
            fixtures.addAll(Arrays.asList(allowed));
            fixtures.addAll(Arrays.asList(homeBlocked));
            for (int i=0; i<fixtures.size(); i++) {
                String body = fixtures.get(i);
                boolean remove = enabled && (i < blocked.length || i >= blocked.length+allowed.length);
                Object response = loader.loadClass("com.bilibili.pegasus.data.base.PegasusResponse").getConstructor().newInstance();
                field(response, "a").set(response, Collections.singletonList(json("h6j2", body)));
                filter.invoke(null, response);
                check(((List<?>)field(response, "a").get(response)).isEmpty()==remove, "modern drama "+i+" enabled="+enabled);
                Response wrapper = new Response(); wrapper.data = new FeedData();
                wrapper.data.items.add(json("com.bilibili.pegasus.api.model.BasicIndexItem", body));
                loader.loadClass("app.revanced.bilibili.clean.CleanFeed").getMethod("filter", Object.class).invoke(null, wrapper);
                check(wrapper.data.items.isEmpty()==remove, "legacy drama "+i+" enabled="+enabled);
            }
            fixtures.subList(blocked.length + allowed.length, fixtures.size()).clear();
            fixtures.addAll(Arrays.asList(storyBlocked));
            fixtures.addAll(Arrays.asList(storyAllowed));
            for (int i=0; i<fixtures.size(); i++) {
                List<?> source = Collections.singletonList(json("com.bilibili.video.story.StoryDetail", fixtures.get(i)));
                field(data,"items").set(data,source);
                boolean remove = enabled && (i < blocked.length ||
                    (i >= blocked.length + allowed.length && i < fixtures.size()-storyAllowed.length));
                check(((List<?>)data.getClass().getMethod("getItems").invoke(data)).isEmpty()==remove &&
                    field(data,"items").get(data)==source, "Story drama "+i+" enabled="+enabled);
            }
        }
    }
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        Object[] settings = new Object[6], previous = new Object[6];
        Field value = null;
        try {
            loader = getTargetContext().getClassLoader();
            Class<?> settingClass = loader.loadClass(GeneratedNames.SETTINGS);
            value = loader.loadClass(GeneratedNames.SETTING).getDeclaredField(GeneratedNames.VALUE);
            value.setAccessible(true);
            String[] keys = {GeneratedNames.ADS, GeneratedNames.PROMOTION, GeneratedNames.PAID,
                GeneratedNames.BANNER, GeneratedNames.MALL, GeneratedNames.DRAMA};
            for (int i = 0; i < keys.length; i++) {
                settings[i] = settingClass.getField(keys[i]).get(null); previous[i] = value.get(settings[i]);
            }
            check(Boolean.TRUE.equals(previous[2]), "paid promotion setting defaults enabled");
            value.set(settings[3], false); value.set(settings[4], false);
            Class<?> gsonType = loader.loadClass("com.google.gson.Gson");
            gson = gsonType.getConstructor().newInstance();
            parse = gsonType.getMethod("fromJson", String.class, Class.class);
            String image = "{\"type\":4,\"img_url\":\"https://example.org/rocket.png\",\"img_width\":18,\"img_height\":18}";
            String[] metadata = {
                "null",
                "{\"is_ad\":false,\"is_ad_loc\":true,\"cm_mark\":0,\"nature_ad\":0,\"extra\":{\"card\":{}}}",
                "{\"is_ad\":false,\"cm_mark\":1}",
                "{\"is_ad\":false,\"cm_mark\":3}",
                "{\"is_ad\":false,\"nature_ad\":1}",
                "{\"is_ad\":false,\"extra\":{\"card\":{\"ad_tag_style\":" + image + "}}}",
                "{\"is_ad\":false,\"extra\":{\"card\":{\"ad_tag_style_full_screen\":" + image + "}}}",
                "{\"is_ad\":false,\"extra\":{\"card\":{\"ad_tag_style\":{\"type\":4,\"img_url\":\"https://example.org/rocket.png\"}}}}",
                "{\"is_ad\":false,\"cm_mark\":99,\"nature_ad\":2}",
                "{\"is_ad\":false,\"extra\":{\"card\":{\"ad_tag_style\":{\"type\":0,\"text\":\"广告\"}}}}",
                "{\"is_ad\":true}",
                "{\"is_ad\":true,\"cm_mark\":1}",
                "{\"is_ad\":false,\"cm_mark\":5}",
                "{\"is_ad\":false,\"cm_mark\":6}",
                "{\"is_ad\":false,\"cm_mark\":7}",
                "{\"is_ad\":false,\"cm_mark\":8}"
            };
            boolean[] paid = {false,false,true,true,true,true,true,false,false,false,false,true,true,true,true,true};
            boolean[] ad = {false,false,false,false,false,false,false,false,false,false,true,true,false,false,false,false};
            List<Object> home = new ArrayList<>(), story = new ArrayList<>();
            for (String info : metadata) {
                String suffix = ",\"title\":\"小火箭 付费推广 创作推广\",\"ad_info\":" + info + "}";
                home.add(json("h6j2", "{\"card_goto\":\"av\"" + suffix));
                story.add(json("com.bilibili.video.story.StoryDetail", "{\"goto\":\"vertical_av\"" + suffix));
            }
            for (List<Object> models : Arrays.asList(home, story)) {
                Object info = models.get(2).getClass().getMethod("getAdInfo").invoke(models.get(2));
                check(Integer.valueOf(1).equals(info.getClass().getMethod("getCmMark").invoke(info)) &&
                    Boolean.FALSE.equals(info.getClass().getMethod("isAd").invoke(info)),
                    "real JSON promotion metadata parsed " + info.getClass().getName());
            }
            Method filter = loader.loadClass("app.revanced.bilibili.clean.CleanFeed").getMethod("filterModern", Object.class);
            Object data = loader.loadClass("com.bilibili.video.story.api.StoryFeedResponse$Data").getConstructor().newInstance();
            field(data, "items").set(data, Collections.unmodifiableList(story));
            for (int mask = 0; mask < 8; mask++) {
                boolean ads = (mask & 1) != 0, promotion = (mask & 2) != 0, enabled = (mask & 4) != 0;
                value.set(settings[0], ads); value.set(settings[1], promotion); value.set(settings[2], enabled);
                Object response = loader.loadClass("com.bilibili.pegasus.data.base.PegasusResponse").getConstructor().newInstance();
                field(response, "a").set(response, Collections.unmodifiableList(home));
                filter.invoke(null, response);
                List<Object> expectedHome = new ArrayList<>(), expectedStory = new ArrayList<>();
                for (int i = 0; i < metadata.length; i++) {
                    if (!(enabled && paid[i]) && !(ads && ad[i])) expectedHome.add(home.get(i));
                    if (!(enabled && paid[i]) && !(promotion && ad[i])) expectedStory.add(story.get(i));
                }
                check(expectedHome.equals(field(response, "a").get(response)), "home paid/general switches mask=" + mask);
                check(expectedStory.equals(data.getClass().getMethod("getItems").invoke(data)), "installed Story paid/general switches mask=" + mask);
                check(((List<?>)field(data, "items").get(data)).equals(story), "Story cached source retained mask=" + mask);
            }
            // Legacy homepage model uses FeedAdInfo rather than the modern AdInfo.
            value.set(settings[0], false); value.set(settings[1], false); value.set(settings[2], true);
            Object legacy = json("com.bilibili.pegasus.api.model.BasicIndexItem", "{}");
            field(legacy, "adInfo").set(legacy, json("com.bilibili.adcommon.data.model.FeedAdInfo", metadata[3]));
            field(legacy, "cardGoto").set(legacy, "av");
            FeedData feedData = new FeedData(); feedData.items.add(legacy);
            Response wrapper = new Response(); wrapper.data = feedData;
            loader.loadClass("app.revanced.bilibili.clean.CleanFeed").getMethod("filter", Object.class).invoke(null, wrapper);
            check(feedData.items.isEmpty(), "legacy homepage promotion metadata filtered");
            value.set(settings[2], false); feedData.items.add(legacy);
            loader.loadClass("app.revanced.bilibili.clean.CleanFeed").getMethod("filter", Object.class).invoke(null, wrapper);
            check(feedData.items.size() == 1, "legacy homepage switch restores promotion on fresh response");
            check(loader.loadClass("app.revanced.bilibili.clean.CleanContent").getMethod("filterStory", List.class)
                .invoke(null, new Object[]{null}) == null, "null Story response passes through");
            check(Boolean.TRUE.equals(previous[5]), "short drama filter defaults on");
            shortDrama(value, settings[5], filter, data);
            result.putString("stream", checks.toString());
        } catch (Throwable failure) {
            result.putString("stream", checks + "FAIL " + failure + " cause=" + failure.getCause() + "\n");
            result.putString("failure", failure.toString());
        } finally {
            try { if (value != null) for (int i = 0; i < settings.length; i++)
                if (settings[i] != null && previous[i] != null) value.set(settings[i], previous[i]); }
            catch (Exception failure) { result.putString("failure", "restore: " + failure); }
        }
        finish(result.containsKey("failure") ? 0 : -1, result);
    }
    public static final class FeedData { public List<Object> items = new ArrayList<>(); }
    public static final class Response { public FeedData data; }
}
