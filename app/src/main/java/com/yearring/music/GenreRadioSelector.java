package com.yearring.music;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/** Conservative metadata matching. A missing or unrelated tag never means "any song". */
final class GenreRadioSelector {
    private static final Set<String> GENERIC = Compat.setOf(
            "pop", "rock", "folk", "jazz", "classical", "electronic", "hip hop", "r&b",
            "blues", "country", "metal", "dance", "soul", "reggae", "punk");
    private static final Set<String> UNKNOWN = Compat.setOf(
            "", "unknown", "other", "others", "none", "null", "n/a", "na", "unclassified",
            "未知", "未知风格", "其它", "其他", "未分类", "无", "音乐", "music",
            "华语", "国语", "粤语", "中文", "英文", "英语", "欧美", "日韩", "日语", "韩语",
            "chinese", "english", "mandarin", "cantonese", "japanese", "korean");
    private static final Pattern SEPARATORS = Pattern.compile("[;,，；、|/\\\\]+");
    private static final Pattern WORD_SPACING = Pattern.compile("[\\s_-]+");
    private static final Pattern NOT_AVAILABLE = Pattern.compile("(?<![\\p{L}\\p{N}])n\\s*/\\s*a(?![\\p{L}\\p{N}])");
    private static final Pattern RHYTHM_AND_BLUES = Pattern.compile("(?<![\\p{L}\\p{N}])r\\s*/\\s*b(?![\\p{L}\\p{N}])");
    private static final Pattern SINGER_SONGWRITER = Pattern.compile("(?<![\\p{L}\\p{N}])singer\\s*/\\s*songwriter(?![\\p{L}\\p{N}])");

    private GenreRadioSelector() { }

    static Set<String> tags(Song song) {
        Set<String> result = new LinkedHashSet<>();
        if (song == null) return result;
        for (String value : song.genres) {
            if (value == null) continue;
            String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC)
                    .trim().toLowerCase(Locale.ROOT);
            if (UNKNOWN.contains(normalized)) continue;
            // Preserve known names and placeholders before splitting multi-value fields.
            // Word boundaries prevent an ending such as "...r / Blues" becoming R&B.
            normalized = NOT_AVAILABLE.matcher(normalized).replaceAll("unknown");
            normalized = RHYTHM_AND_BLUES.matcher(normalized).replaceAll("r&b");
            normalized = SINGER_SONGWRITER.matcher(normalized).replaceAll("singer songwriter");
            for (String part : SEPARATORS.split(normalized)) {
                String tag = canonical(part);
                if (!UNKNOWN.contains(tag)) result.add(tag);
            }
        }
        return result;
    }

    private static String canonical(String value) {
        String key = WORD_SPACING.matcher(value.trim()).replaceAll(" ");
        return switch (key) {
            case "流行", "流行音乐", "pop music" -> "pop";
            case "摇滚", "摇滚乐", "rock music" -> "rock";
            case "民谣", "民谣音乐" -> "folk";
            case "爵士", "爵士乐" -> "jazz";
            case "古典", "古典音乐" -> "classical";
            case "电子", "电子音乐", "electronica" -> "electronic";
            case "hiphop", "rap", "说唱", "嘻哈", "hip hop/rap" -> "hip hop";
            case "rnb", "r & b", "rhythm & blues", "rhythm and blues", "节奏布鲁斯" -> "r&b";
            case "布鲁斯", "蓝调" -> "blues";
            case "乡村", "乡村音乐" -> "country";
            case "金属", "金属乐" -> "metal";
            case "舞曲" -> "dance";
            case "灵魂乐" -> "soul";
            case "雷鬼" -> "reggae";
            case "朋克" -> "punk";
            case "独立摇滚" -> "indie rock";
            case "独立流行" -> "indie pop";
            case "流行摇滚" -> "pop rock";
            case "另类摇滚" -> "alternative rock";
            case "重金属" -> "heavy metal";
            case "华语流行", "国语流行", "mandarin pop" -> "mandopop";
            case "粤语流行", "cantonese pop" -> "cantopop";
            case "jpop", "j pop", "日本流行" -> "j pop";
            case "kpop", "k pop", "韩国流行" -> "k pop";
            default -> key;
        };
    }

    static boolean hasGenre(Song song) { return !tags(song).isEmpty(); }

    /** Prefer a specific tag to broad tags when both were supplied by the server. */
    private static Set<String> definingTags(Set<String> all) {
        Set<String> specific = new LinkedHashSet<>(all);
        specific.removeAll(GENERIC);
        return specific.isEmpty() ? all : specific;
    }

    static String description(Song song) {
        List<String> labels = new ArrayList<>();
        for (String tag : definingTags(tags(song))) labels.add(displayName(tag));
        return String.join(" / ", labels);
    }

    private static String displayName(String tag) {
        return switch (tag) {
            case "pop" -> "流行";
            case "rock" -> "摇滚";
            case "folk" -> "民谣";
            case "jazz" -> "爵士";
            case "classical" -> "古典";
            case "electronic" -> "电子";
            case "hip hop" -> "嘻哈 / 说唱";
            case "r&b" -> "R&B";
            case "blues" -> "蓝调";
            case "country" -> "乡村";
            case "metal" -> "金属";
            case "dance" -> "舞曲";
            case "soul" -> "灵魂乐";
            case "reggae" -> "雷鬼";
            case "punk" -> "朋克";
            case "indie rock" -> "独立摇滚";
            case "indie pop" -> "独立流行";
            case "pop rock" -> "流行摇滚";
            case "alternative rock" -> "另类摇滚";
            case "heavy metal" -> "重金属";
            case "mandopop" -> "华语流行";
            case "cantopop" -> "粤语流行";
            case "j pop" -> "日系流行";
            case "k pop" -> "韩系流行";
            case "singer songwriter" -> "创作歌手";
            default -> tag;
        };
    }

    static List<Song> matchingSongs(Song anchor, List<Song> library) {
        return matchingSongs(definingTags(tags(anchor)), library, new IdentityHashMap<>());
    }

    private static List<Song> matchingSongs(Set<String> required, List<Song> library,
                                            Map<Song, Set<String>> cachedTags) {
        LinkedHashMap<String, Song> matches = new LinkedHashMap<>();
        if (required.isEmpty() || library == null) return new ArrayList<>();
        for (Song song : library) {
            if (song == null || song.id == null || Compat.isBlank(song.id)) continue;
            if (overlap(required, cachedTags.computeIfAbsent(song, GenreRadioSelector::tags)) > 0)
                matches.putIfAbsent(song.id, song);
        }
        return new ArrayList<>(matches.values());
    }

    static Song select(Song anchor, Song current, List<Song> pool,
                       Collection<String> history, Random random) {
        List<Song> eligible = new ArrayList<>();
        List<Song> fresh = new ArrayList<>();
        Map<Song, Set<String>> cachedTags = new IdentityHashMap<>();
        Set<String> anchorAll = tags(anchor);
        Set<String> currentAll = current == anchor ? anchorAll : tags(current);
        if (anchor != null) cachedTags.put(anchor, anchorAll);
        if (current != null) cachedTags.put(current, currentAll);
        Set<String> currentTags = definingTags(currentAll);
        for (Song song : matchingSongs(definingTags(anchorAll), pool, cachedTags)) {
            if (current != null && song.id.equals(current.id)) continue;
            if (currentTags.isEmpty() || overlap(currentTags, cachedTags.get(song)) == 0) continue;
            eligible.add(song);
            if (!history.contains(song.id)) fresh.add(song);
        }
        List<Song> choices = fresh.isEmpty() ? eligible : fresh;
        List<Song> best = new ArrayList<>();
        int highest = -1;
        for (Song song : choices) {
            // Maintain the station's original style and prefer overlap with the last song.
            int score = 2 * overlap(currentAll, cachedTags.get(song)) + overlap(anchorAll, cachedTags.get(song));
            if (score > highest) { highest = score; best.clear(); }
            if (score == highest) best.add(song);
        }
        return best.isEmpty() ? null : best.get(random.nextInt(best.size()));
    }

    private static int overlap(Set<String> left, Set<String> right) {
        int count = 0;
        for (String value : left) if (right.contains(value)) count++;
        return count;
    }
}
