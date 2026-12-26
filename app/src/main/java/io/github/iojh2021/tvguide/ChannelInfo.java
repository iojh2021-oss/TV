package io.github.iojh2021.tvguide;

import android.util.JsonReader;
import android.util.JsonToken;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Facts about one channel from the public iptv-org database. */
final class ChannelInfo {
    private static final String ADDRESS = "https://iptv-org.github.io/api/channels.json";
    private static final long MAX_AGE = 7 * 24 * 60 * 60 * 1000L;

    final Map<String, String> fields = new HashMap<>();
    boolean byName; // matched by name only, not by the channel id

    String get(String key) {
        String v = fields.get(key);
        return v == null ? "" : v;
    }

    /** Returns null when the channel is not in the database. Call from a background thread. */
    static synchronized ChannelInfo find(File dir, String id, String name) throws IOException {
        File file = new File(dir, "channels.json");
        if (!file.exists() || System.currentTimeMillis() - file.lastModified() > MAX_AGE) {
            try { download(file); }
            catch (IOException e) { if (!file.exists()) throw e; } // an old copy is still useful
        }
        ChannelInfo named = null;
        int sameName = 0;
        try (JsonReader r = new JsonReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            r.beginArray();
            while (r.hasNext()) {
                ChannelInfo c = one(r);
                if (!id.isEmpty() && c.get("id").equalsIgnoreCase(id)) return c;
                if (c.get("name").equalsIgnoreCase(name)) { named = c; sameName++; }
            }
        }
        if (sameName != 1) return null; // two channels with one name: better to show nothing
        named.byName = true;
        return named;
    }

    private static ChannelInfo one(JsonReader r) throws IOException {
        ChannelInfo c = new ChannelInfo();
        r.beginObject();
        while (r.hasNext()) {
            String key = r.nextName();
            JsonToken t = r.peek();
            if (t == JsonToken.STRING) c.fields.put(key, r.nextString());
            else if (t == JsonToken.BEGIN_ARRAY) {
                StringBuilder all = new StringBuilder();
                r.beginArray();
                while (r.hasNext()) {
                    if (r.peek() != JsonToken.STRING) { r.skipValue(); continue; }
                    if (all.length() > 0) all.append("، ");
                    all.append(r.nextString());
                }
                r.endArray();
                c.fields.put(key, all.toString());
            } else r.skipValue();
        }
        r.endObject();
        return c;
    }

    private static void download(File file) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(ADDRESS).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(20000);
        File part = new File(file.getPath() + ".part");
        try {
            if (con.getResponseCode() != 200) throw new IOException("HTTP " + con.getResponseCode());
            try (InputStream in = con.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[16384];
                long total = 0;
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    if ((total += n) > 60_000_000) throw new IOException("too large");
                }
            }
            if (!part.renameTo(file)) throw new IOException("cannot save");
        } finally {
            con.disconnect();
            part.delete();
        }
    }
}
