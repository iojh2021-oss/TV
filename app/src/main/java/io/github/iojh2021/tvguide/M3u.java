package io.github.iojh2021.tvguide;

import java.util.*;
import java.util.regex.*;

/** M3U playlist parsing. Plain Java, so it can be tested without Android. */
final class M3u {
    static final class Entry {
        String name = "", group = "", url = "", agent = "", referrer = "", id = "";
        int height;
    }

    private static final Pattern ATTR = Pattern.compile("([A-Za-z0-9-]+)=\"([^\"]*)\"");
    private static final Pattern HEIGHT = Pattern.compile("\\((\\d{3,4})[pi]\\)");

    static List<Entry> parse(String data) {
        List<Entry> out = new ArrayList<>();
        Entry e = new Entry();
        for (String raw : data.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXTINF")) {
                e = new Entry();
                int comma = nameComma(line);
                if (comma >= 0) e.name = line.substring(comma + 1).trim();
                Matcher m = ATTR.matcher(comma >= 0 ? line.substring(0, comma) : line);
                while (m.find()) {
                    String key = m.group(1).toLowerCase(Locale.ROOT);
                    if (key.equals("group-title")) e.group = m.group(2);
                    else if (key.equals("tvg-id")) e.id = m.group(2).replaceAll("@.*", "");
                    else if (key.equals("http-user-agent") || key.equals("user-agent")) e.agent = m.group(2);
                    else if (key.equals("http-referrer")) e.referrer = m.group(2);
                }
            } else if (line.startsWith("#EXTVLCOPT:http-user-agent=")) {
                e.agent = line.substring(line.indexOf('=') + 1);
            } else if (line.startsWith("#EXTVLCOPT:http-referrer=")) {
                e.referrer = line.substring(line.indexOf('=') + 1);
            } else if (line.startsWith("http://") || line.startsWith("https://")) {
                // Kodi style: url|User-Agent=x&Referer=y
                int bar = line.indexOf('|');
                if (bar > 0) {
                    for (String pair : line.substring(bar + 1).split("&")) {
                        int eq = pair.indexOf('=');
                        if (eq < 0) continue;
                        String key = pair.substring(0, eq).toLowerCase(Locale.ROOT);
                        if (key.equals("user-agent")) e.agent = pair.substring(eq + 1);
                        else if (key.equals("referer")) e.referrer = pair.substring(eq + 1);
                    }
                    line = line.substring(0, bar);
                }
                e.url = line;
                Matcher h = HEIGHT.matcher(e.name);
                if (h.find()) e.height = Integer.parseInt(h.group(1));
                out.add(e);
                e = new Entry();
            }
        }
        return out;
    }

    /** The first comma outside quotes separates the attributes from the name. */
    private static int nameComma(String line) {
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') quoted = !quoted;
            else if (c == ',' && !quoted) return i;
        }
        return -1;
    }

    /** Drops "(720p)" and "[Geo-blocked]" so that mirrors of one channel merge. */
    static String cleanName(String name) {
        String s = name.replaceAll("\\s*\\[[^\\]]*\\]", "").replaceAll("\\s*\\(\\d{3,4}[pi]\\)", "").trim();
        return s.isEmpty() ? "بدون نام" : s;
    }
}
