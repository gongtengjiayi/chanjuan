package com.chanyuan.service;

import org.jaudiotagger.audio.AudioFile;
import org.jaudiotagger.audio.AudioFileIO;
import org.jaudiotagger.tag.FieldKey;
import org.jaudiotagger.tag.Tag;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 歌曲标题/歌手解析。
 *
 * <p>先读容器内的标题/歌手标签（MP3 的 ID3、FLAC 的 Vorbis Comment 等由 jaudiotagger 处理），
 * 修正常见的编码错误并去掉标签末尾多余的分隔符。缺失的字段才从文件名推断，
 * 且不同命名格式各自处理：带空格的 “歌手 - 标题”/“标题 - 歌手” 根据标签、
 * 同目录重复出现的一侧等证据判断方向；不带空格的连字符格式和外链曲库常见的
 * “标题-歌手-数字ID” 按标题在前处理，并还原下划线为空格。</p>
 */
final class SongMetadataResolver {
    static final String UNKNOWN_ARTIST = "本地曲库";

    /** 只去掉带点号/顿号的序号，或 01 这类补零编号；不能把 “7_Years”“11-队长” 的歌名吃掉。 */
    private static final Pattern TRACK_PREFIX = Pattern.compile(
            "^\\s*(?:\\d{1,3}\\s*[.、]\\s*|0\\d{1,2}\\s+)(?=\\S)");
    private static final Pattern SEPARATOR = Pattern.compile("\\s+[-–—－]\\s+");
    private static final Pattern TIGHT_SEPARATOR = Pattern.compile("[-–—－]");
    private static final Pattern TRAILING_DASHES = Pattern.compile("[-–—－]+\\s*$");
    private static final Pattern BRACKET_TITLE = Pattern.compile("^(.*?)\\s*《\\s*(.+?)\\s*》\\s*$");
    /** 播放器缓存留下的时间戳，不是歌名的一部分，也不能把其中的连字符当作歌手分隔符。 */
    private static final Pattern CACHE_TIMESTAMP = Pattern.compile("\\s*[_＿]\\d{2}-\\d{2}-\\d{2}\\s*$");
    private static final Pattern TRAILING_TAG_SEPARATOR = Pattern.compile("\\s*[/／|｜]\\s*$");
    private static final Pattern ARTIST_SEPARATOR = Pattern.compile("\\s*[/&,、;；|｜]\\s*");
    private static final Pattern CJK = Pattern.compile("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}]");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Charset GB18030 = Charset.forName("GB18030");

    private SongMetadataResolver() {}

    record Input(String baseName, String taggedTitle, String taggedArtist) {}

    record Resolved(String title, String artist) {}

    /** 读取可能存在的内嵌标题/歌手；文件损坏、容器不支持或没有标签都不是错误。 */
    static Input read(Path file) {
        String fileName = file.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String title = "";
        String artist = "";
        try {
            AudioFile audio = AudioFileIO.read(file.toFile());
            Tag tag = audio.getTag();
            if (tag != null) {
                title = clean(tag.getFirst(FieldKey.TITLE));
                artist = clean(tag.getFirst(FieldKey.ARTIST));
            }
        } catch (Exception | LinkageError ignored) {
            // 某些扩展名并不被标签库支持；保留文件名兜底，绝不影响整间房的扫描。
        }
        return new Input(base, title, artist);
    }

    static List<Resolved> resolve(List<Input> inputs) {
        List<String> tagTitles = inputs.stream().map(i -> normalizeTag(i.taggedTitle())).toList();
        List<String> tagArtists = inputs.stream().map(i -> normalizeTag(i.taggedArtist())).toList();
        List<Parsed> parsed = inputs.stream().map(i -> parse(i.baseName())).toList();

        // 同一文件夹里已经写对的歌手标签，是这个目录自己的“歌手词典”。
        // 它只用来判断同一目录下无标签歌曲的左右方向，不会改动任何标签。
        Set<String> knownArtists = new HashSet<>();
        for (String artist : tagArtists) {
            if (!artist.isBlank()) knownArtists.addAll(artistTokens(artist));
        }
        Map<String, Integer> leftArtistCounts = new HashMap<>();
        Map<String, Integer> rightArtistCounts = new HashMap<>();
        for (Parsed p : parsed) {
            if (!p.isSpaced()) continue;
            String left = artistKey(p.artistFirst().artist());
            String right = artistKey(p.titleFirst().artist());
            if (!left.isBlank()) leftArtistCounts.merge(left, 1, Integer::sum);
            if (!right.isBlank()) rightArtistCounts.merge(right, 1, Integer::sum);
        }

        List<Resolved> result = new ArrayList<>(inputs.size());
        for (int i = 0; i < inputs.size(); i++) {
            Parsed p = parsed.get(i);
            Candidate candidate = p.isSpaced()
                    ? chooseSpaced(p, tagTitles.get(i), tagArtists.get(i), knownArtists,
                            leftArtistCounts, rightArtistCounts)
                    : p.fixed();
            String title = !tagTitles.get(i).isBlank() ? tagTitles.get(i)
                    : (!candidate.title().isBlank() ? candidate.title() : clean(inputs.get(i).baseName()));
            String artist = !tagArtists.get(i).isBlank() ? tagArtists.get(i)
                    : (!candidate.artist().isBlank() ? candidate.artist() : UNKNOWN_ARTIST);
            result.add(new Resolved(title, artist));
        }
        return result;
    }

    /** 无空格连字符格式方向较固定；只有带空格的 “A - B” 才需要在每首歌上判断方向。 */
    private static Candidate chooseSpaced(Parsed p, String taggedTitle, String taggedArtist,
                                          Set<String> knownArtists,
                                          Map<String, Integer> leftArtistCounts,
                                          Map<String, Integer> rightArtistCounts) {
        Candidate titleFirst = p.titleFirst();
        Candidate artistFirst = p.artistFirst();
        int tfScore = spacedScore(titleFirst, true, taggedTitle, taggedArtist, knownArtists,
                leftArtistCounts, rightArtistCounts);
        int afScore = spacedScore(artistFirst, false, taggedTitle, taggedArtist, knownArtists,
                leftArtistCounts, rightArtistCounts);
        return afScore > tfScore ? artistFirst : titleFirst;
    }

    private static int spacedScore(Candidate c, boolean titleFirst,
                                   String taggedTitle, String taggedArtist,
                                   Set<String> knownArtists,
                                   Map<String, Integer> leftArtistCounts,
                                   Map<String, Integer> rightArtistCounts) {
        int score = 0;
        // 标签优先。标签可能比文件名更完整（例如带 “/” 的多歌手或带副标题），
        // 所以只有对得上的时候加分，不用对不上来扣分。
        if (!taggedTitle.isBlank() && !c.title().isBlank()
                && looseKey(c.title()).equals(looseKey(taggedTitle))) score += 8;
        if (!taggedArtist.isBlank() && !c.artist().isBlank()
                && matchesArtist(c.artist(), artistTokens(taggedArtist))) score += 5;

        if (!c.artist().isBlank() && matchesArtist(c.artist(), knownArtists)) score += 2;

        // 同一侧反复出现（如每首都以 RADWIMPS 结尾、每首都以周杰伦开头）是这一首歌的方向证据。
        String artistSide = artistKey(c.artist());
        int repeats = (titleFirst ? rightArtistCounts : leftArtistCounts).getOrDefault(artistSide, 0);
        if (repeats >= 2) score += 2;
        return score;
    }

    private static boolean matchesArtist(String candidateArtist, Set<String> artists) {
        for (String token : artistTokens(candidateArtist)) {
            if (artists.contains(token)) return true;
        }
        return false;
    }

    private static Set<String> artistTokens(String artist) {
        Set<String> tokens = new HashSet<>();
        String whole = artistKey(artist);
        if (!whole.isBlank()) tokens.add(whole);
        for (String part : ARTIST_SEPARATOR.split(artist)) {
            String key = artistKey(part);
            if (!key.isBlank()) tokens.add(key);
        }
        return tokens;
    }

    private static String artistKey(String value) {
        return looseKey(value);
    }

    private static Parsed parse(String rawName) {
        String original = clean(rawName);
        if (original.isBlank()) return Parsed.fixed(new Candidate("", ""));
        String name = CACHE_TIMESTAMP.matcher(original).replaceFirst("").trim();
        if (name.isBlank()) name = original;
        name = TRAILING_DASHES.matcher(name).replaceFirst("").trim();
        if (name.isBlank()) name = original;

        // 仅对真正的序号（01. / 01、 / 01 空格）去掉前缀；连字符紧贴标题时继续向后判断。
        String withoutPrefix = TRACK_PREFIX.matcher(name).replaceFirst("").trim();
        if (!withoutPrefix.isBlank()) name = withoutPrefix;

        // 明确的 “歌手《歌名》” 写法自带方向，不需要目录投票。
        var bracket = BRACKET_TITLE.matcher(name);
        if (bracket.matches() && !bracket.group(1).isBlank() && !bracket.group(2).isBlank()) {
            return Parsed.fixed(new Candidate(bracket.group(2).trim(), bracket.group(1).trim()));
        }

        if (SEPARATOR.matcher(name).find()) return parseSpaced(name);
        if (TIGHT_SEPARATOR.matcher(name).find()) return parseTight(name);

        return Parsed.fixed(new Candidate(humanize(name), ""));
    }

    private static Parsed parseSpaced(String name) {
        var m = SEPARATOR.matcher(name);
        List<Integer> starts = new ArrayList<>();
        List<Integer> ends = new ArrayList<>();
        while (m.find()) { starts.add(m.start()); ends.add(m.end()); }
        if (starts.isEmpty()) return Parsed.fixed(new Candidate(humanize(name), ""));

        // 两种约定留两个候选：标题优先按最后一个分隔符拆；歌手优先按第一个拆。
        // “Title - Remix - Artist” 和 “Artist - Title - Remix” 都能完整保留另一侧。
        Candidate titleFirst = new Candidate(
                humanize(name.substring(0, starts.get(starts.size() - 1))),
                humanize(name.substring(ends.get(ends.size() - 1))));
        Candidate artistFirst = new Candidate(
                humanize(name.substring(ends.get(0))),
                humanize(name.substring(0, starts.get(0))));
        return new Parsed(titleFirst, artistFirst, null);
    }

    /**
     * 处理无空格的连字符文件名。常见形式（按顺序识别）：
     * 标题_单词-歌手_单词-数字TrackId（多歌手再用连字符分隔）；
     * 标题-歌手-其他歌手。下划线按空格还原，多歌手片段用 “ / ” 显示。
     */
    private static Parsed parseTight(String name) {
        List<String> parts = new ArrayList<>();
        for (String part : TIGHT_SEPARATOR.split(name, -1)) {
            if (!part.isBlank()) parts.add(part.trim());
        }
        if (parts.size() < 2) return Parsed.fixed(new Candidate(humanize(name), ""));

        boolean hasTrackId = parts.size() >= 3 && parts.get(parts.size() - 1).matches("\\d{4,}");
        int artistEnd = hasTrackId ? parts.size() - 1 : parts.size();
        String title = humanize(parts.get(0));
        List<String> artists = new ArrayList<>();
        for (int i = 1; i < artistEnd; i++) artists.add(humanize(parts.get(i)));
        if (title.isBlank() || artists.isEmpty()) return Parsed.fixed(new Candidate(humanize(name), ""));
        return Parsed.fixed(new Candidate(title, String.join(" / ", artists)));
    }

    private static String humanize(String part) {
        return clean(part.replace('_', ' ').replace('＿', ' '));
    }

    /**
     * 清理标签：去掉尾部 “ / ” 之类的多余分隔符，并修复旧式 GBK 中文标签被
     * 当成 ISO-8859-1 解码后的乱码（例如 “ÍâÃæµÄÊÀ½ç” → “外面的世界”）。
     * 仅在高位字节较多、能严格按 GB18030 解出 CJK 且原文没有 CJK 时修复，
     * 不碰正常的法语、瑞典语等带重音字母的歌手名。
     */
    static String normalizeTag(String raw) {
        String value = clean(raw);
        value = TRAILING_TAG_SEPARATOR.matcher(value).replaceFirst("").trim();
        String repaired = repairLegacyChineseMojibake(value);
        return TRAILING_TAG_SEPARATOR.matcher(repaired).replaceFirst("").trim();
    }

    private static String repairLegacyChineseMojibake(String value) {
        if (value.isBlank() || CJK.matcher(value).find()) return value;
        int highBytes = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 0x80 && c <= 0xFF) highBytes++;
            else if (c > 0xFF) return value;
        }
        if (highBytes < 2) return value;
        try {
            byte[] bytes = value.getBytes(StandardCharsets.ISO_8859_1);
            String decoded = GB18030.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString().trim();
            if (CJK.matcher(decoded).find()) return decoded;
        } catch (CharacterCodingException | RuntimeException ignored) {
            // 不是旧式 GBK 乱码，保持标签原样。
        }
        return value;
    }

    static String clean(String value) {
        if (value == null) return "";
        return value.replace("\u0000", "").replace("\uFEFF", "").replace("\u200B", "")
                .replace('\u00A0', ' ')
                .replaceAll("\\s+", " ").trim();
    }

    /** 比较用：忽略大小写、全半角、空格和标点差异，但保留文字的字母/数字顺序。 */
    private static String looseKey(String value) {
        if (value == null) return "";
        String normalized = Normalizer.normalize(clean(value), Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT);
        return NON_WORD.matcher(normalized).replaceAll("");
    }

    private record Candidate(String title, String artist) {
        Candidate {
            title = title == null ? "" : title;
            artist = artist == null ? "" : artist;
        }
    }

    private record Parsed(Candidate titleFirst, Candidate artistFirst, Candidate fixed) {
        static Parsed fixed(Candidate candidate) { return new Parsed(null, null, candidate); }
        boolean isSpaced() { return fixed == null; }
    }
}
