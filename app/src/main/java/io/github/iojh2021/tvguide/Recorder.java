package io.github.iojh2021.tvguide;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/**
 * Saves a live stream to a file (HLS segments, or a plain HTTP stream). Encrypted and DRM
 * streams are refused. Plain Java, so it can be tested without Android.
 */
final class Recorder {
    static final class Variant {
        String label = "کیفیت اصلی", url = "", audio = "";
        int height, bandwidth;
    }

    private static final Pattern ATTR = Pattern.compile("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)");
    private static final long MIN_FREE = 500L * 1024 * 1024;
    private final Map<String, String> headers;
    private volatile boolean stopped;

    Recorder(Map<String, String> headers) { this.headers = headers; }

    void stop() { stopped = true; }

    /** The qualities this address offers, best first. */
    List<Variant> variants(String url) throws IOException {
        HttpURLConnection con = open(url);
        List<Variant> out = new ArrayList<>();
        try (InputStream in = new BufferedInputStream(con.getInputStream())) {
            String kind = sniff(in);
            if (kind.equals("dash")) throw new IOException("ضبط پخش DASH پشتیبانی نمی‌شود");
            if (!kind.equals("hls")) {
                Variant v = new Variant();
                v.url = url;
                out.add(v);
                return out;
            }
            String base = con.getURL().toString(), text = text(in);
            checkOpen(text);
            if (!text.contains("#EXT-X-STREAM-INF")) {
                Variant v = new Variant();
                v.url = base;
                out.add(v);
                return out;
            }
            Map<String, String> audio = new HashMap<>();
            String[] lines = text.split("\n");
            for (String line : lines) {
                if (!line.startsWith("#EXT-X-MEDIA:")) continue;
                Map<String, String> a = attributes(line);
                if (!"AUDIO".equals(a.get("TYPE")) || a.get("URI") == null) continue;
                String group = a.get("GROUP-ID");
                if (!audio.containsKey(group) || "YES".equals(a.get("DEFAULT")))
                    audio.put(group, resolve(base, a.get("URI")));
            }
            Variant pending = null;
            for (String raw : lines) {
                String line = raw.trim();
                if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    Map<String, String> a = attributes(line);
                    pending = new Variant();
                    pending.bandwidth = number(a.get("BANDWIDTH"));
                    String size = a.get("RESOLUTION");
                    if (size != null && size.contains("x")) pending.height = number(size.substring(size.indexOf('x') + 1));
                    String group = a.get("AUDIO");
                    if (group != null && audio.containsKey(group)) pending.audio = audio.get(group);
                } else if (pending != null && !line.isEmpty() && !line.startsWith("#")) {
                    pending.url = resolve(base, line);
                    String rate = pending.bandwidth > 0 ? (pending.bandwidth / 1000) + " kb/s" : "";
                    pending.label = pending.height > 0 ? pending.height + "p  •  " + rate : rate;
                    out.add(pending);
                    pending = null;
                }
            }
        } finally { con.disconnect(); }
        if (out.isEmpty()) throw new IOException("کیفیتی در این پخش پیدا نشد");
        Collections.sort(out, (a, b) -> a.height != b.height ? b.height - a.height : b.bandwidth - a.bandwidth);
        return out;
    }

    /** Records until stop(), the time limit or the end. Returns true when the file is fragmented MP4. */
    boolean record(String url, File out, long maxMillis) throws IOException {
        long end = System.currentTimeMillis() + maxMillis, last = -1;
        boolean fmp4 = false;
        String map = null;
        int failures = 0;
        try (OutputStream file = new FileOutputStream(out)) {
            while (!done(end, out)) {
                String base, text;
                try {
                    HttpURLConnection con = open(url);
                    try (InputStream in = new BufferedInputStream(con.getInputStream())) {
                        if (!sniff(in).equals("hls")) {
                            copy(in, file, end, out);
                            return false;
                        }
                        base = con.getURL().toString();
                        text = text(in);
                    } finally { con.disconnect(); }
                } catch (IOException e) {
                    if (++failures > 10) break;
                    pause(2000);
                    continue;
                }
                checkOpen(text);
                long sequence = 0, target = 6;
                List<String> segments = new ArrayList<>();
                boolean segmentNext = false, finished = false;
                String init = null;
                for (String raw : text.split("\n")) {
                    String line = raw.trim();
                    if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) sequence = number(line.substring(22));
                    else if (line.startsWith("#EXT-X-TARGETDURATION:")) target = Math.max(1, number(line.substring(22)));
                    else if (line.startsWith("#EXT-X-MAP:")) init = attributes(line).get("URI");
                    else if (line.startsWith("#EXT-X-BYTERANGE")) throw new IOException("ضبط این نوع پخش پشتیبانی نمی‌شود");
                    else if (line.startsWith("#EXT-X-ENDLIST")) finished = true;
                    else if (line.startsWith("#EXTINF")) segmentNext = true;
                    else if (segmentNext && !line.isEmpty() && !line.startsWith("#")) {
                        segments.add(resolve(base, line));
                        segmentNext = false;
                    }
                }
                if (last < 0 && !finished) last = sequence + Math.max(0, segments.size() - 3) - 1; // start near live
                if (last > sequence + segments.size() + 10) last = sequence - 1; // the server restarted counting
                if (init != null) {
                    String address = resolve(base, init);
                    if (map == null) {
                        try { file.write(fetch(address)); }
                        catch (IOException e) {
                            if (++failures > 10) break;
                            pause(2000);
                            continue;
                        }
                        map = address;
                        fmp4 = true;
                    }
                }
                for (int i = 0; i < segments.size() && !done(end, out); i++) {
                    long number = sequence + i;
                    if (number <= last) continue;
                    for (int attempt = 0; attempt < 3; attempt++) {
                        try {
                            byte[] data = fetch(segments.get(i));
                            int skip = id3(data);
                            file.write(data, skip, data.length - skip);
                            failures = 0;
                            break;
                        } catch (IOException e) {
                            failures++;
                            pause(1000);
                        }
                    }
                    last = number;
                }
                if (finished || failures > 10) break;
                pause(target * 500);
            }
        }
        if (out.length() == 0) throw new IOException("چیزی دریافت نشد. اینترنت را بررسی کنید.");
        return fmp4;
    }

    private boolean done(long end, File out) {
        File dir = out.getAbsoluteFile().getParentFile();
        return stopped || System.currentTimeMillis() >= end || dir.getUsableSpace() < MIN_FREE;
    }

    private void copy(InputStream in, OutputStream file, long end, File out) throws IOException {
        byte[] buf = new byte[32768];
        try {
            for (int n; !done(end, out) && (n = in.read(buf)) > 0; ) file.write(buf, 0, n);
        } catch (IOException e) {
            if (out.length() == 0) throw e; // keep what was already saved
        }
    }

    private void pause(long millis) {
        long end = System.currentTimeMillis() + millis;
        try {
            while (!stopped && System.currentTimeMillis() < end) Thread.sleep(100);
        } catch (InterruptedException e) { stopped = true; }
    }

    private HttpURLConnection open(String url) throws IOException {
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(12000);
            con.setReadTimeout(15000);
            con.setInstanceFollowRedirects(false);
            for (Map.Entry<String, String> h : headers.entrySet()) con.setRequestProperty(h.getKey(), h.getValue());
            int code = con.getResponseCode();
            if (code >= 300 && code < 400 && con.getHeaderField("Location") != null) {
                url = resolve(url, con.getHeaderField("Location"));
                con.disconnect();
                continue;
            }
            if (code != 200) {
                con.disconnect();
                throw new IOException("HTTP " + code);
            }
            return con;
        }
        throw new IOException("too many redirects");
    }

    private byte[] fetch(String url) throws IOException {
        HttpURLConnection con = open(url);
        try (InputStream in = con.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[32768];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                if (out.size() > 60_000_000) throw new IOException("segment too large");
            }
            return out.toByteArray();
        } finally { con.disconnect(); }
    }

    private static String sniff(InputStream in) throws IOException {
        in.mark(512);
        byte[] head = new byte[256];
        int n = 0;
        for (int r; n < 7 && (r = in.read(head, n, head.length - n)) > 0; ) n += r;
        in.reset();
        String s = new String(head, 0, n, StandardCharsets.UTF_8).replace("\uFEFF", "").trim();
        if (s.startsWith("#EXTM3U")) return "hls";
        return s.startsWith("<?xml") || s.startsWith("<MPD") ? "dash" : "data";
    }

    private static String text(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            if (out.size() > 3_000_000) throw new IOException("playlist too large");
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void checkOpen(String playlist) throws IOException {
        for (String line : playlist.split("\n"))
            if ((line.startsWith("#EXT-X-KEY:") || line.startsWith("#EXT-X-SESSION-KEY:")) && !line.contains("METHOD=NONE"))
                throw new IOException("این پخش رمزگذاری شده و ضبط نمی‌شود");
    }

    private static Map<String, String> attributes(String line) {
        Map<String, String> out = new HashMap<>();
        Matcher m = ATTR.matcher(line.substring(line.indexOf(':') + 1));
        while (m.find()) out.put(m.group(1), m.group(2).replace("\"", ""));
        return out;
    }

    private static int number(String s) {
        try { return s == null ? 0 : (int) Math.ceil(Double.parseDouble(s.trim())); }
        catch (NumberFormatException e) { return 0; }
    }

    private static String resolve(String base, String ref) throws IOException {
        return new URL(new URL(base), ref).toString();
    }

    /* Length of an ID3 tag at the start of an audio segment. */
    private static int id3(byte[] d) {
        if (d.length < 10 || d[0] != 'I' || d[1] != 'D' || d[2] != '3') return 0;
        int size = 10 + ((d[6] & 127) << 21 | (d[7] & 127) << 14 | (d[8] & 127) << 7 | (d[9] & 127));
        return Math.min(size, d.length);
    }
}
