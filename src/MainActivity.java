package io.github.iojh2021.tvguide;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

public class MainActivity extends Activity {
    static { System.loadLibrary("m3u"); }
    static native int[] parse(byte[] data);

    static final int BG = 0xff0d111a, CARD = 0xff151b28, ACCENT = 0xffe2f500, OLIVE = 0xff2f361f, MUTED = 0xff9aa4b8;

    static class Ch {
        final String name, url, region, sub; boolean fav;
        Ch(String n, String u, String r, String s) { name = n; url = u; region = r; sub = s.isEmpty() ? "سایر" : s; }
    }

    final List<Ch> all = new ArrayList<>();
    final Set<String> closed = new HashSet<>();
    VideoView video;
    WebView web; // only for the official YouTube player
    LinearLayout panel, list;
    TextView info;
    EditText search;
    Ch current;
    boolean favOnly;
    SharedPreferences prefs;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            log("CRASH " + android.util.Log.getStackTraceString(e));
            prefs.edit().commit();
            if (old != null) old.uncaughtException(t, e);
        });

        LinearLayout root = column();
        root.setBackgroundColor(BG);
        video = new VideoView(this);
        MediaController controls = new MediaController(this);
        controls.setAnchorView(video);
        video.setMediaController(controls);
        video.setOnErrorListener((mp, what, extra) -> { fail("video " + what + "/" + extra); return true; });
        video.setOnPreparedListener(mp -> log("OK " + current.name));
        makeWeb();
        root.addView(video, new LinearLayout.LayoutParams(-1, dp(220)));
        root.addView(web, new LinearLayout.LayoutParams(-1, dp(220)));

        panel = column();
        panel.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        panel.setPadding(dp(12), dp(8), dp(12), 0);
        TextView head = text("📺  TV Guide\nپخش زنده", 22, Color.WHITE);
        head.setBackground(shape(CARD));
        panel.addView(head);
        search = new EditText(this);
        search.setHint("جستجوی کانال");
        search.setSingleLine();
        search.setTextColor(Color.WHITE);
        search.setHintTextColor(MUTED);
        panel.addView(search);
        info = text("کارت را لمس کنید. نگه‌داشتن: علاقه‌مندی", 13, MUTED);
        panel.addView(info);
        list = column();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout nav = new LinearLayout(this);
        nav.setBackground(shape(CARD));
        nav(nav, "⌂\nخانه", v -> { favOnly = false; render(); });
        nav(nav, "★\nعلاقه‌مندی", v -> { favOnly = true; render(); });
        nav(nav, "＋\nM3U", v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(i, 1);
        });
        nav(nav, "⚙\nعیب‌یابی", v -> report());
        panel.addView(nav);
        root.addView(panel, new LinearLayout.LayoutParams(-1, 0, 1));
        video.setVisibility(View.GONE);
        setContentView(root);

        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { render(); }
            public void afterTextChanged(Editable s) {}
        });
        load();
    }

    void makeWeb() {
        web = new WebView(this);
        web.setVisibility(View.GONE);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (!r.isForMainFrame()) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl())); }
                catch (ActivityNotFoundException e) { log("no browser"); }
                return true;
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) log("web " + r.getUrl().getHost() + " " + e.getErrorCode() + " " + e.getDescription());
            }
        });
        // The player page reports YouTube error codes through its title.
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onReceivedTitle(WebView v, String title) {
                if (title != null && title.startsWith("err:")) fail("youtube " + title.substring(4));
            }
        });
    }

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
    LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    GradientDrawable shape(int color) {
        GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(12)); return g;
    }
    TextView text(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        return t;
    }
    Button button(String s, View.OnClickListener l) {
        Button b = new Button(this); b.setText(s); b.setAllCaps(false); b.setOnClickListener(l); return b;
    }

    void log(String s) {
        String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + s + "\n";
        String all = prefs.getString("log", "") + line;
        prefs.edit().putString("log", all.substring(Math.max(0, all.length() - 6000))).apply();
    }

    void nav(LinearLayout bar, String label, View.OnClickListener l) {
        TextView t = text(label, 12, Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(l);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
    }

    void fail(String reason) {
        String name = current == null ? "?" : current.name;
        log("FAIL " + name + " " + reason);
        // 101 and 150: the owner does not allow embedding. Remember and open YouTube instead.
        if (current != null && (reason.equals("youtube 101") || reason.equals("youtube 150"))) {
            prefs.edit().putBoolean("ext:" + current.url, true).apply();
            play(current);
        } else info.setText(name + ": الان پخش نشد (" + reason + ")");
    }

    void report() {
        String body = "TV Guide 6.0 | Android " + Build.VERSION.RELEASE + " | " + Build.MODEL
            + "\nchannels " + all.size() + "\n\n" + prefs.getString("log", "");
        TextView t = text(body, 12, Color.WHITE);
        t.setTextIsSelectable(true);
        ScrollView s = new ScrollView(this);
        s.addView(t);
        new AlertDialog.Builder(this).setTitle("گزارش عیب‌یابی").setView(s)
            .setPositiveButton("ارسال", (d, w) -> startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body), "ارسال گزارش")))
            .setNeutralButton("پاک کردن", (d, w) -> prefs.edit().remove("log").apply())
            .setNegativeButton("بستن", null).show();
    }

    static String liveUrl(String id) { return "https://www.youtube.com/embed/live_stream?channel=" + id; }

    void add(String name, String url, String region, String sub) { all.add(new Ch(name, url, region, sub)); }

    void load() {
        all.clear();
        String us = "شبکه‌های آمریکایی", ir = "شبکه‌های ایرانی";
        add("ABC News", liveUrl("UCBi2mrWuNuyYy4gbM6fU18Q"), us, "خبر");
        add("NBC News", liveUrl("UCeY0bbntWzzVIaj2z3QigXg"), us, "خبر");
        add("CBS News", liveUrl("UC8p1vwvWtl6T73JiExfWs1g"), us, "خبر");
        add("LiveNOW from FOX", liveUrl("UCJg9wBPyKMNA5sRDnvzmkdg"), us, "خبر");
        add("ABC7 New York", "https://abc7ny.com/watch/live/", us, "محلی");
        add("ABC7 Los Angeles", "https://abc7.com/watch/live/", us, "محلی");
        add("ABC7 Bay Area", "https://abc7news.com/watch/live/", us, "محلی");
        add("FOX 5 New York", "https://www.fox5ny.com/live", us, "محلی");
        add("KING 5 Seattle", "https://www.king5.com/", us, "محلی");
        add("WGN Chicago", "https://wgntv.com/", us, "محلی");
        add("PBS", "https://www.pbs.org/livestream/", us, "فرهنگی");
        add("NASA", liveUrl("UCLA_DiR1FfKNvjuUpBHmylQ"), us, "علمی");
        add("ایران اینترنشنال", liveUrl("UCat6bC0Wrqq9Bcq7EkH_yQw"), ir, "خارج از ایران");
        add("BBC فارسی", liveUrl("UCHZk9MrT3DGWmVqdsj5y0EA"), ir, "خارج از ایران");
        add("VOA فارسی", liveUrl("UCttfDeGMwUxPjnlsKagcwKw"), ir, "خارج از ایران");
        add("صداوسیما (تلوبیون)", "https://telewebion.com/", ir, "داخل ایران");
        add("Press TV", "https://www.presstv.ir/", ir, "داخل ایران");
        try (InputStream in = openFileInput("list.m3u")) {
            byte[] d = read(in);
            int[] r = parse(d);
            for (int i = 0; r != null && i < r.length && i < 6 * 300; i += 6) {
                String url = str(d, r[i + 2], r[i + 3]), name = str(d, r[i], r[i + 1]);
                add(name.isEmpty() ? "بدون نام" : name, url, "لیست من", str(d, r[i + 4], r[i + 5]));
            }
        } catch (FileNotFoundException ignored) {
        } catch (IOException e) { log("list " + e.getMessage()); }
        Set<String> favs = prefs.getStringSet("fav", new HashSet<String>());
        for (Ch c : all) c.fav = favs.contains(c.url);
        render();
    }

    /* Region header, then sub-group header, then a two column card grid. */
    void render() {
        list.removeAllViews();
        String q = search.getText().toString().toLowerCase(Locale.ROOT);
        Map<String, Map<String, List<Ch>>> tree = new LinkedHashMap<>();
        for (Ch c : all) {
            if (favOnly && !c.fav) continue;
            if (!(c.name + " " + c.region + " " + c.sub).toLowerCase(Locale.ROOT).contains(q)) continue;
            if (!tree.containsKey(c.region)) tree.put(c.region, new LinkedHashMap<String, List<Ch>>());
            Map<String, List<Ch>> subs = tree.get(c.region);
            if (!subs.containsKey(c.sub)) subs.put(c.sub, new ArrayList<Ch>());
            subs.get(c.sub).add(c);
        }
        for (Map.Entry<String, Map<String, List<Ch>>> region : tree.entrySet()) {
            final String key = region.getKey();
            boolean shut = closed.contains(key);
            TextView h = text((shut ? "◂  " : "▾  ") + key, 19, Color.WHITE);
            h.setOnClickListener(v -> { if (!closed.remove(key)) closed.add(key); render(); });
            list.addView(h);
            if (shut) continue;
            for (Map.Entry<String, List<Ch>> sub : region.getValue().entrySet()) {
                list.addView(text(sub.getKey(), 14, ACCENT));
                LinearLayout row = null;
                for (final Ch c : sub.getValue()) {
                    if (row == null || row.getChildCount() == 2) {
                        row = new LinearLayout(this);
                        list.addView(row);
                    }
                    String where = external(c) ? "↗ باز در بیرون" : "● زنده در اپ";
                    TextView card = text((c.fav ? "★ " : "") + c.name + "\n" + where, 14, c == current ? ACCENT : Color.WHITE);
                    card.setBackground(shape(c == current ? OLIVE : CARD));
                    card.setMinHeight(dp(84));
                    card.setOnClickListener(v -> play(c));
                    card.setOnLongClickListener(v -> { toggleFav(c); return true; });
                    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
                    p.setMargins(dp(4), dp(4), dp(4), dp(4));
                    row.addView(card, p);
                }
                if (row.getChildCount() == 1) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
            }
        }
    }

    boolean external(Ch c) {
        if (c.region.equals("لیست من")) return false;
        return !c.url.startsWith("https://www.youtube.com/embed/") || prefs.getBoolean("ext:" + c.url, false);
    }

    void toggleFav(Ch c) {
        c.fav = !c.fav;
        Set<String> favs = new HashSet<>(prefs.getStringSet("fav", new HashSet<String>()));
        if (c.fav) favs.add(c.url); else favs.remove(c.url);
        prefs.edit().putStringSet("fav", favs).apply();
        render();
    }

    static String str(byte[] d, int s, int n) { return new String(d, s, n, StandardCharsets.UTF_8).trim(); }

    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            if (out.size() > 5_000_000) throw new IOException("too large");
        }
        return out.toByteArray();
    }

    void play(Ch c) {
        current = c;
        info.setText(c.name + " • " + c.sub);
        log("PLAY " + c.name);
        video.stopPlayback();
        video.setVisibility(View.GONE);
        web.loadUrl("about:blank");
        web.setVisibility(View.GONE);
        render();
        if (external(c)) {
            String url = c.url.contains("live_stream")
                ? "https://www.youtube.com/channel/" + c.url.substring(c.url.indexOf("=") + 1) + "/live" : c.url;
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
            catch (ActivityNotFoundException e) { info.setText("مرورگر پیدا نشد"); }
        } else if ("www.youtube.com".equals(Uri.parse(c.url).getHost())) {
            showYouTube(c.url);
        } else {
            video.setVisibility(View.VISIBLE);
            video.setVideoURI(Uri.parse(c.url));
            video.start();
        }
    }

    void showYouTube(String url) {
        // Only well formed embed links reach the WebView, including imported ones.
        if (!url.matches("https://www\\.youtube\\.com/embed/[A-Za-z0-9_?=&/-]+")) { fail("bad link"); return; }
        web.setVisibility(View.VISIBLE);
        String src = url + (url.contains("?") ? "&" : "?") + "enablejsapi=1&autoplay=1&playsinline=1&fs=0";
        String html = "<meta name='viewport' content='width=device-width,initial-scale=1'><body style='margin:0;background:#000'>"
            + "<iframe id='p' style='border:0;width:100%;height:100vh' allow='autoplay; encrypted-media' src='" + src + "'></iframe>"
            + "<script>function onYouTubeIframeAPIReady(){new YT.Player('p',{events:{onError:function(e){document.title='err:'+e.data}}})}</script>"
            + "<script src='https://www.youtube.com/iframe_api'></script>";
        web.loadDataWithBaseURL("https://" + getPackageName(), html, "text/html", "utf-8", null);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (res != RESULT_OK || data == null) return;
        try (InputStream in = getContentResolver().openInputStream(data.getData())) {
            byte[] bytes = read(in);
            try (OutputStream out = openFileOutput("list.m3u", MODE_PRIVATE)) { out.write(bytes); }
            load();
        } catch (IOException e) { log("import " + e.getMessage()); info.setText("خواندن فایل ناموفق بود"); }
    }

    /* Landscape shows the player only. No background playback. */
    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        boolean wide = c.orientation == Configuration.ORIENTATION_LANDSCAPE;
        panel.setVisibility(wide ? View.GONE : View.VISIBLE);
        for (View v : new View[]{video, web}) {
            v.getLayoutParams().height = wide ? -1 : dp(220);
            v.requestLayout();
        }
    }
    @Override protected void onPause() { web.onPause(); super.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); }
    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }
}
