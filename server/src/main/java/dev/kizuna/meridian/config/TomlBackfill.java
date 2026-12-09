package dev.kizuna.meridian.config;

import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 旧版导出的配置缺新版随包默认里的键时，按默认文件补上。只动文本、不重排：玩家写过的值、注释、
 * 不认识的键原样留着；补的键连同默认文件里紧挨着它的注释一起抄过来。
 *
 * <p>补三种缺口：顶层缺的键（插在第一个表头前）；已有表里缺的键（插在该表末尾，要求现有文件里这个表
 * 有自己的表头）；缺的表（接在文件末尾）。键名或表名带冒号的（实体、维度这类资源 ID）是玩家可增删的
 * 名单项，已有表里缺了不补，免得把玩家删掉的项又加回来；整个顶层表都没有时连名单一起照默认补。
 * 表数组、点号键、行内表不补。补完的文本若改动了任何原有值或解析不了，整次放弃，按原文本处理。
 */
public final class TomlBackfill {
    /** 每处补进去的键上方都加这一行，玩家打开文件能看出哪些是升级时补的。 */
    public static final String MARKER = "# 以下键是升级时按默认值补上的，可以照常修改。";

    private static final Pattern HEADER = Pattern.compile("^\\[[^\\[].*\\]\\s*(#.*)?$");
    private static final int MAX_ENTRY_LINES = 512;

    /** 补完以后的文本和补上的键路径（没补就是原文和空表）。 */
    public record Result(String text, List<String> added) {
        public Result {
            Objects.requireNonNull(text);
            added = List.copyOf(added);
        }

        public boolean changed() {
            return !added.isEmpty();
        }
    }

    private record Entry(String key, String text) { }

    private record Section(List<String> path, String header, List<Entry> entries) { }

    private record Insert(int offset, int order, String text) { }

    private TomlBackfill() {
    }

    /** 拿随包默认文本补现有文本。任何一边解析不了都原样返回。 */
    public static Result fill(String current, String defaults) {
        Objects.requireNonNull(current, "现有配置文本不能为空");
        Objects.requireNonNull(defaults, "默认配置文本不能为空");
        String bom = current.startsWith("﻿") ? "﻿" : "";
        String body = current.substring(bom.length());
        String defaultsBody = defaults.startsWith("﻿") ? defaults.substring(1) : defaults;
        TomlParseResult have = Toml.parse(body);
        if (have.hasErrors() || Toml.parse(defaultsBody).hasErrors()) {
            return new Result(current, List.of());
        }
        List<Section> sections = sections(defaultsBody);
        if (sections == null) {
            return new Result(current, List.of());
        }
        String newline = body.contains("\r\n") ? "\r\n" : "\n";
        Map<List<String>, int[]> ranges = headerRanges(body);
        int firstHeader = ranges.values().stream().mapToInt(range -> range[0]).min().orElse(-1);
        var inserts = new ArrayList<Insert>();
        var added = new ArrayList<String>();
        var appended = new StringBuilder();
        int order = 0;
        for (Section section : sections) {
            List<String> path = section.path();
            if (path.isEmpty()) {
                String block = missingEntries(section, have, added, newline);
                if (!block.isEmpty()) {
                    String text = MARKER + newline + block;
                    if (firstHeader < 0) {
                        appended.append(newline).append(text);
                    } else {
                        inserts.add(new Insert(firstHeader, order++, text + newline));
                    }
                }
                continue;
            }
            if (have.get(path) instanceof TomlTable) {
                int[] range = ranges.get(path);
                String block = range == null || isListed(path) ? "" : missingEntries(section, have, added, newline);
                if (!block.isEmpty()) {
                    inserts.add(new Insert(range[1], order++, MARKER + newline + block));
                }
                continue;
            }
            int existing = existingPrefix(have, path);
            if (existing < 0 || (existing > 0 && isListed(path.subList(existing, path.size())))) {
                continue;
            }
            appended.append(newline);
            if (appended.indexOf(MARKER) < 0) {
                appended.append(MARKER).append(newline);
            }
            appended.append(lines(section.header(), newline));
            for (Entry entry : section.entries()) {
                appended.append(lines(entry.text(), newline));
                added.add(Toml.joinKeyPath(append(path, entry.key())));
            }
            if (section.entries().isEmpty()) {
                added.add(Toml.joinKeyPath(path));
            }
        }
        if (added.isEmpty()) {
            return new Result(current, List.of());
        }
        String merged = apply(body, inserts, appended.toString(), newline);
        if (!preserves(have, merged, added)) {
            return new Result(current, List.of());
        }
        return new Result(bom + merged, added);
    }

    private static String missingEntries(Section section, TomlTable have, List<String> added, String newline) {
        // 只挑现有文件里没有的设置键，按默认文件里的顺序抄；资源 ID 当键的是名单项，不补。
        var block = new StringBuilder();
        for (Entry entry : section.entries()) {
            List<String> path = append(section.path(), entry.key());
            if (!isListed(List.of(entry.key())) && !have.contains(path)) {
                block.append(lines(entry.text(), newline));
                added.add(Toml.joinKeyPath(path));
            }
        }
        return block.toString();
    }

    private static boolean isListed(List<String> segments) {
        // 带冒号的键名是实体、维度、物品这类资源 ID：所在的表是玩家可增删的名单，删掉的项不能补回去。
        return segments.stream().anyMatch(segment -> segment.indexOf(':') >= 0);
    }

    private static int existingPrefix(TomlTable have, List<String> path) {
        // 缺的表往上找最深的已有表；路径上撞到非表的值返回 -1（这种文件结构不补）。
        for (int length = 1; length < path.size(); length++) {
            Object value = have.get(path.subList(0, length));
            if (value == null) {
                return length - 1;
            }
            if (!(value instanceof TomlTable)) {
                return -1;
            }
        }
        return have.contains(path) ? -1 : path.size() - 1;
    }

    private static List<Section> sections(String defaults) {
        // 按表头切默认文件；每个键带上它上方连着的注释。多行值一直读到能单独解析为止。
        String[] lines = defaults.split("\n", -1);
        var sections = new ArrayList<Section>();
        List<String> path = List.of();
        String header = "";
        var entries = new ArrayList<Entry>();
        var comments = new StringBuilder();
        boolean skipping = false;
        for (int index = 0; index < lines.length; index++) {
            String line = stripCarriageReturn(lines[index]);
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                comments.setLength(0);
                continue;
            }
            if (trimmed.startsWith("#")) {
                comments.append(line).append('\n');
                continue;
            }
            if (trimmed.startsWith("[[")) {
                sections.add(new Section(path, header, List.copyOf(entries)));
                entries.clear();
                skipping = true;
                comments.setLength(0);
                continue;
            }
            if (HEADER.matcher(trimmed).matches()) {
                List<String> next = headerPath(trimmed);
                if (next == null) {
                    return null;
                }
                if (!skipping) {
                    sections.add(new Section(path, header, List.copyOf(entries)));
                }
                entries.clear();
                path = next;
                header = comments + line + "\n";
                skipping = false;
                comments.setLength(0);
                continue;
            }
            var value = new StringBuilder(line).append('\n');
            int end = index;
            TomlParseResult parsed = Toml.parse(value.toString());
            while (parsed.hasErrors() && end + 1 < lines.length && end - index < MAX_ENTRY_LINES) {
                end++;
                value.append(stripCarriageReturn(lines[end])).append('\n');
                parsed = Toml.parse(value.toString());
            }
            if (parsed.hasErrors()) {
                return null;
            }
            index = end;
            if (!skipping && parsed.keySet().size() == 1) {
                String key = parsed.keySet().iterator().next();
                if (!(parsed.get(List.of(key)) instanceof TomlTable)) {
                    entries.add(new Entry(key, comments + value.toString()));
                }
            }
            comments.setLength(0);
        }
        if (!skipping) {
            sections.add(new Section(path, header, List.copyOf(entries)));
        }
        return sections;
    }

    private static Map<List<String>, int[]> headerRanges(String body) {
        // 每个标准表头到下一个表头之间，记下表头位置和最后一个非空行的行尾，补键就插在那里。
        var ranges = new LinkedHashMap<List<String>, int[]>();
        String[] lines = body.split("\n", -1);
        int offset = 0;
        List<String> open = null;
        int lastContentEnd = 0;
        for (String raw : lines) {
            String trimmed = raw.strip();
            int lineEnd = offset + raw.length() + 1;
            List<String> path = HEADER.matcher(trimmed).matches() ? headerPath(trimmed) : null;
            if (trimmed.startsWith("[[") || path != null) {
                // 多行数组里以 [ 开头的元素行不算表头；认不准的交给最后的整体核对兜底。
                if (open != null) {
                    ranges.get(open)[1] = lastContentEnd;
                }
                open = null;
                if (path != null && !ranges.containsKey(path)) {
                    open = path;
                    ranges.put(path, new int[] {offset, Math.min(lineEnd, body.length())});
                }
                lastContentEnd = Math.min(lineEnd, body.length());
            } else if (!trimmed.isEmpty()) {
                lastContentEnd = Math.min(lineEnd, body.length());
            }
            offset = lineEnd;
        }
        if (open != null) {
            ranges.get(open)[1] = lastContentEnd;
        }
        return ranges;
    }

    private static List<String> headerPath(String header) {
        // 借解析器认引号和点号：单独一行表头解析成一串嵌套空表。
        TomlParseResult parsed = Toml.parse(header);
        if (parsed.hasErrors()) {
            return null;
        }
        var path = new ArrayList<String>();
        TomlTable table = parsed;
        while (table.size() == 1) {
            String key = table.keySet().iterator().next();
            if (!(table.get(List.of(key)) instanceof TomlTable child)) {
                return null;
            }
            path.add(key);
            table = child;
        }
        return path.isEmpty() ? null : List.copyOf(path);
    }

    private static String apply(String body, List<Insert> inserts, String appended, String newline) {
        // 从后往前插，前面的偏移不受影响；插点前缺换行的先补一个。
        var text = new StringBuilder(body);
        inserts.sort(Comparator.comparingInt(Insert::offset).thenComparingInt(Insert::order).reversed());
        for (Insert insert : inserts) {
            String piece = insert.text();
            if (insert.offset() > 0 && text.charAt(insert.offset() - 1) != '\n') {
                piece = newline + piece;
            }
            text.insert(insert.offset(), piece);
        }
        if (!appended.isEmpty()) {
            if (text.length() > 0 && text.charAt(text.length() - 1) != '\n') {
                text.append(newline);
            }
            text.append(appended);
        }
        return text.toString();
    }

    private static boolean preserves(TomlTable have, String merged, List<String> added) {
        // 补完必须能解析、原有每个值不变、多出来的只能是补上的键。
        TomlParseResult after = Toml.parse(merged);
        if (after.hasErrors()) {
            return false;
        }
        for (List<String> path : have.keyPathSet(false)) {
            if (!Objects.equals(plain(have.get(path)), plain(after.get(path)))) {
                return false;
            }
        }
        for (List<String> path : after.keyPathSet(false)) {
            if (!have.contains(path) && added.stream().noneMatch(prefix -> startsWith(path, prefix))) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWith(List<String> path, String joinedPrefix) {
        List<String> prefix = Toml.parseDottedKey(joinedPrefix);
        return path.size() >= prefix.size() && path.subList(0, prefix.size()).equals(prefix);
    }

    private static Object plain(Object value) {
        // 数组和表换成普通集合再比，不依赖解析器实现类的 equals。
        if (value instanceof TomlArray array) {
            var list = new ArrayList<Object>();
            for (int index = 0; index < array.size(); index++) {
                list.add(plain(array.get(index)));
            }
            return list;
        }
        if (value instanceof TomlTable table) {
            var map = new HashMap<String, Object>();
            for (String key : table.keySet()) {
                map.put(key, plain(table.get(List.of(key))));
            }
            return map;
        }
        return value;
    }

    private static List<String> append(List<String> path, String key) {
        var full = new ArrayList<>(path);
        full.add(key);
        return full;
    }

    private static String lines(String text, String newline) {
        return newline.equals("\n") ? text : text.replace("\n", newline);
    }

    private static String stripCarriageReturn(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }
}
