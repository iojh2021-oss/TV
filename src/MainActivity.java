package io.github.iojh2021.tvguide;

import android.app.Activity;
import android.content.*;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.text.*;
import android.view.*;
import android.webkit.WebView;
import android.text.util.Linkify;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class MainActivity extends Activity {
    static { System.loadLibrary("m3u"); }
    static native int[] parse(byte[] data);

    static class Ch {
        final String name, url, group; boolean fav;
        Ch(String n, String u, String g) { name = n; url = u; group = g; }
        @Override public String toString() {
            return (fav ? "★ " : "") + name + (group.isEmpty() ? "" : "\n" + group);
        }
    }

    final List<Ch> all = new ArrayList<>();
    ArrayAdapter<Ch> adapter;
    VideoView video;
    WebView web; // used only for the official YouTube player
    TextView info;
    EditText search;
    Button open;
    ListView list;
    TextView terms;
    Button mode;
    String current;
    SharedPreferences prefs;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        video = new VideoView(this);
        MediaController controls = new MediaController(this);
        controls.setAnchorView(video);
        video.setMediaController(controls);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setVisibility(View.GONE);
        info = new TextView(this);
        info.setPadding(24, 16, 24, 16);
        info.setText("کانال را انتخاب کنید. نگه‌داشتن: علاقه‌مندی");
        search = new EditText(this);
        search.setHint("جستجو");
        search.setSingleLine();
        mode = new Button(this);
        mode.setText("تغییر: زنده / ویدیوهای جدید");
        mode.setVisibility(View.GONE);
        mode.setOnClickListener(v -> {
            String id = "UC" + current.substring(current.length() - 22);
            current = current.contains("live_stream") ? uploadsUrl(id) : liveUrl(id);
            showYouTube(current);
        });
        open = new Button(this);
        open.setText("افزودن فهرست M3U");
        list = new ListView(this);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<Ch>());
        list.setAdapter(adapter);
        root.addView(video, new LinearLayout.LayoutParams(-1, dp(220)));
        root.addView(web, new LinearLayout.LayoutParams(-1, dp(220)));
        root.addView(info);
        root.addView(mode);
        root.addView(search);
        root.addView(open);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        terms = new TextView(this);
        terms.setText("YouTube: استفاده یعنی پذیرش https://www.youtube.com/t/terms");
        Linkify.addLinks(terms, Linkify.WEB_URLS);
        root.addView(terms);
        setContentView(root);

        open.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(i, 1);
        });
        list.setOnItemClickListener((p, v, pos, id) -> play(adapter.getItem(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            Ch c = adapter.getItem(pos);
            c.fav = !c.fav;
            Set<String> favs = new HashSet<>(prefs.getStringSet("fav", new HashSet<String>()));
            if (c.fav) favs.add(c.url); else favs.remove(c.url);
            prefs.edit().putStringSet("fav", favs).apply();
            filter();
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { filter(); }
            public void afterTextChanged(Editable s) {}
        });
        video.setOnErrorListener((mp, what, extra) -> {
            info.setText("پخش نشد: لینک خراب، محدودیت منطقه یا فرمت ناسازگار");
            return true;
        });
        load();
    }

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    void load() {
        all.clear();
        String[][] yt = { // name, channel ID, group, 1 = opens live
            {"ABC News", "UCBi2mrWuNuyYy4gbM6fU18Q", "خبر سراسری", "1"},
            {"NBC News", "UCeY0bbntWzzVIaj2z3QigXg", "خبر سراسری", "1"},
            {"CBS News", "UC8p1vwvWtl6T73JiExfWs1g", "خبر سراسری", "1"},
            {"LiveNOW from FOX", "UCJg9wBPyKMNA5sRDnvzmkdg", "خبر سراسری", "1"},
            {"ABC7 New York", "UCrlIS7z20CnVaCrMvdkig_g", "محلی NY", "0"},
            {"FOX 5 New York", "UCIjSUWHWp6KohfnR5OQTXnQ", "محلی NY", "0"},
            {"ABC7 Los Angeles", "UCVxBA3Cbu3pm8w8gEIoMEog", "محلی CA", "0"},
            {"ABC7 Bay Area", "UCYUbNjkuE4lsr2v1Id2O1oA", "محلی CA", "0"},
            {"KING 5 Seattle", "UCp1KrVaZDZ7BOI_QBuTWWmg", "محلی WA", "0"},
            {"WGN Chicago", "UCDrLGkZTcNCshOLiKi5NtEw", "محلی IL", "0"},
            {"WFLA Tampa Bay", "UCDvJcb8Adv-_bOrtnRLmiDw", "محلی FL", "0"},
            {"PBS", "UCgyeJxD05YnoDquRMNBfBqw", "فرهنگی", "0"},
            {"PBS KIDS", "UCrNnk0wFBnCS1awGjq_ijGQ", "کودک", "0"},
            {"NASA", "UCLA_DiR1FfKNvjuUpBHmylQ", "علمی", "0"},
            {"National Geographic", "UCpVm7bg6pXKo1Pr6k5kxG9A", "مستند", "0"},
            {"Discovery", "UCqOoboPm3uhY_YXhvhmL-WA", "مستند", "0"},
            {"Animal Planet", "UCkEBDbzLyH-LbB2FgMoSMaQ", "حیوانات", "0"}};
        for (String[] c : yt)
            all.add(new Ch(c[0], c[3].equals("1") ? liveUrl(c[1]) : uploadsUrl(c[1]), c[2]));
        try (InputStream in = openFileInput("list.m3u")) {
            byte[] data = read(in);
            int[] r = parse(data);
            for (int i = 0; r != null && i < r.length; i += 6) {
                String url = text(data, r[i + 2], r[i + 3]);
                String name = text(data, r[i], r[i + 1]);
                all.add(new Ch(name.isEmpty() ? url : name, url, text(data, r[i + 4], r[i + 5])));
            }
        } catch (IOException ignored) { /* no list added yet */ }
        Set<String> favs = prefs.getStringSet("fav", new HashSet<String>());
        for (Ch c : all) c.fav = favs.contains(c.url);
        filter();
    }

    static String liveUrl(String id) {
        return "https://www.youtube.com/embed/live_stream?channel=" + id;
    }

    /* A channel's uploads playlist: its ID with the UC prefix changed to UU. */
    static String uploadsUrl(String id) {
        return "https://www.youtube.com/embed/videoseries?list=UU" + id.substring(2);
    }

    static String text(byte[] d, int start, int len) {
        return new String(d, start, len, StandardCharsets.UTF_8).trim();
    }

    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            if (out.size() > 5_000_000) throw new IOException("too large");
        }
        return out.toByteArray();
    }

    void filter() {
        String q = search.getText().toString().toLowerCase(Locale.ROOT);
        List<Ch> found = new ArrayList<>();
        for (Ch c : all)
            if ((c.name + " " + c.group).toLowerCase(Locale.ROOT).contains(q)) found.add(c);
        Collections.sort(found, (a, b) -> Boolean.compare(b.fav, a.fav));
        adapter.clear();
        adapter.addAll(found);
    }

    void play(Ch c) {
        info.setText(c.name + "\n" + c.group + "\n" + Uri.parse(c.url).getHost());
        video.stopPlayback();
        stopWeb();
        mode.setVisibility(View.GONE);
        if ("www.youtube.com".equals(Uri.parse(c.url).getHost())) {
            // Only well formed embed links reach the WebView, including imported ones.
            if (!c.url.matches("https://www\\.youtube\\.com/embed/[A-Za-z0-9_?=&/-]+")) {
                info.setText("لینک یوتیوب باید از نوع embed باشد");
                return;
            }
            current = c.url;
            if (c.url.matches(".*(channel=UC|list=UU)[A-Za-z0-9_-]{22}")) mode.setVisibility(View.VISIBLE);
            showYouTube(c.url);
            return;
        }
        video.setVideoURI(Uri.parse(c.url));
        video.start();
    }

    /* The https app ID is sent as Referer, which the YouTube player requires. */
    void showYouTube(String url) {
        video.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
        String html = "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<body style='margin:0;background:#000'><iframe style='border:0;width:100%;height:100vh' "
            + "allow='autoplay; encrypted-media' referrerpolicy='strict-origin-when-cross-origin' "
            + "src='" + url + "&autoplay=1&playsinline=1&fs=0'></iframe>";
        web.loadDataWithBaseURL("https://" + getPackageName(), html, "text/html", "utf-8", null);
    }

    void stopWeb() {
        web.loadUrl("about:blank");
        web.setVisibility(View.GONE);
        video.setVisibility(View.VISIBLE);
    }

    /* No background playback. */
    @Override protected void onPause() { web.onPause(); super.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); }
    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (res != RESULT_OK || data == null) return;
        try (InputStream in = getContentResolver().openInputStream(data.getData())) {
            byte[] bytes = read(in);
            try (OutputStream out = openFileOutput("list.m3u", MODE_PRIVATE)) { out.write(bytes); }
            load();
        } catch (IOException e) { info.setText("خواندن فایل ناموفق بود"); }
    }

    /* Landscape shows the video only. */
    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        boolean wide = c.orientation == Configuration.ORIENTATION_LANDSCAPE;
        for (View v : new View[]{info, mode, search, open, list, terms}) v.setVisibility(wide ? View.GONE : View.VISIBLE);
        if (!wide && web.getVisibility() != View.VISIBLE) mode.setVisibility(View.GONE);
        for (View v : new View[]{video, web}) {
            v.getLayoutParams().height = wide ? -1 : dp(220);
            v.requestLayout();
        }
    }
}
