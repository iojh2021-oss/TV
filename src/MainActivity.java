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

    static final int BG = 0xff0b0f1f, CARD = 0xff161d36, ACCENT = 0xffffd60a, MUTED = 0xff9aa4c4;
    static final String ALL = "همه", FAV = "★ علاقه‌مندی";

    static class Ch {
        final String name, url, group; boolean fav;
        Ch(String n, String u, String g) { name = n; url = u; group = g.isEmpty() ? "لیست من" : g; }
    }

    final List<Ch> all = new ArrayList<>(), shown = new ArrayList<>();
    BaseAdapter adapter;
    VideoView video;
    WebView web; // only for the official YouTube player
    LinearLayout panel, chips;
    TextView info;
    EditText search;
    Button mode;
    Ch current;
    String currentUrl, category = ALL;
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
        info = text("یک کانال انتخاب کنید (نگه‌داشتن: علاقه‌مندی)", 16, Color.WHITE);
        panel.addView(info);
        LinearLayout bar = new LinearLayout(this);
        mode = button("زنده / ویدیوها", v -> {
            String id = "UC" + currentUrl.substring(currentUrl.length() - 22);
            showYouTube(currentUrl.contains("live_stream") ? uploadsUrl(id) : liveUrl(id));
        });
        mode.setVisibility(View.GONE);
        bar.addView(mode);
        bar.addView(button("افزودن M3U", v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(i, 1);
        }));
        bar.addView(button("عیب‌یابی", v -> report()));
        panel.addView(bar);
        search = new EditText(this);
        search.setHint("جستجوی کانال");
        search.setSingleLine();
        search.setTextColor(Color.WHITE);
        search.setHintTextColor(MUTED);
        panel.addView(search);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        chips = new LinearLayout(this);
        scroll.addView(chips);
        panel.addView(scroll);

        ListView list = new ListView(this);
        list.setDivider(null);
        adapter = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int p) { return shown.get(p); }
            public long getItemId(int p) { return p; }
            public View getView(int p, View old, ViewGroup parent) {
                TextView t = old != null ? (TextView) old : text("", 17, Color.WHITE);
                Ch c = shown.get(p);
                t.setText((c.fav ? "★ " : "▶ ") + c.name + "\n" + c.group);
                t.setBackground(shape(CARD));
                t.setTextColor(current == c ? ACCENT : Color.WHITE);
                return t;
            }
        };
        list.setAdapter(adapter);
        list.setDividerHeight(dp(6));
        list.setOnItemClickListener((a, v, p, id) -> play(shown.get(p)));
        list.setOnItemLongClickListener((a, v, p, id) -> { toggleFav(shown.get(p)); return true; });
        panel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(panel, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { filter(); }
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
                log("web " + r.getUrl().getHost() + " " + e.getErrorCode() + " " + e.getDescription());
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

    void fail(String reason) {
        String name = current == null ? "?" : current.name;
        log("FAIL " + name + " " + reason);
        info.setText(name + ": پخش نشد (" + reason + "). دکمه «زنده / ویدیوها» یا کانال دیگر را امتحان کنید.");
    }

    void report() {
        String body = "TV Guide 5.0 | Android " + Build.VERSION.RELEASE + " | " + Build.MODEL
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

    void load() {
        all.clear();
        String[][] yt = { // name, channel ID, group, 1 = opens live
            {"ABC News", "UCBi2mrWuNuyYy4gbM6fU18Q", "خبر", "1"},
            {"NBC News", "UCeY0bbntWzzVIaj2z3QigXg", "خبر", "1"},
            {"CBS News", "UC8p1vwvWtl6T73JiExfWs1g", "خبر", "1"},
            {"LiveNOW from FOX", "UCJg9wBPyKMNA5sRDnvzmkdg", "خبر", "1"},
            {"ABC7 New York", "UCrlIS7z20CnVaCrMvdkig_g", "محلی", "0"},
            {"FOX 5 New York", "UCIjSUWHWp6KohfnR5OQTXnQ", "محلی", "0"},
            {"ABC7 Los Angeles", "UCVxBA3Cbu3pm8w8gEIoMEog", "محلی", "0"},
            {"ABC7 Bay Area", "UCYUbNjkuE4lsr2v1Id2O1oA", "محلی", "0"},
            {"KING 5 Seattle", "UCp1KrVaZDZ7BOI_QBuTWWmg", "محلی", "0"},
            {"WGN Chicago", "UCDrLGkZTcNCshOLiKi5NtEw", "محلی", "0"},
            {"WFLA Tampa Bay", "UCDvJcb8Adv-_bOrtnRLmiDw", "محلی", "0"},
            {"PBS", "UCgyeJxD05YnoDquRMNBfBqw", "فرهنگی", "0"},
            {"PBS KIDS", "UCrNnk0wFBnCS1awGjq_ijGQ", "کودک", "0"},
            {"NASA", "UCLA_DiR1FfKNvjuUpBHmylQ", "علمی", "0"},
            {"National Geographic", "UCpVm7bg6pXKo1Pr6k5kxG9A", "مستند", "0"},
            {"Discovery", "UCqOoboPm3uhY_YXhvhmL-WA", "مستند", "0"},
            {"Animal Planet", "UCkEBDbzLyH-LbB2FgMoSMaQ", "مستند", "0"}};
        for (String[] c : yt)
            all.add(new Ch(c[0], c[3].equals("1") ? liveUrl(c[1]) : uploadsUrl(c[1]), c[2]));
        try (InputStream in = openFileInput("list.m3u")) {
            byte[] d = read(in);
            int[] r = parse(d);
            for (int i = 0; r != null && i < r.length; i += 6) {
                String url = str(d, r[i + 2], r[i + 3]), name = str(d, r[i], r[i + 1]);
                all.add(new Ch(name.isEmpty() ? "بدون نام" : name, url, str(d, r[i + 4], r[i + 5])));
            }
        } catch (FileNotFoundException ignored) {
        } catch (IOException e) { log("list " + e.getMessage()); }
        Set<String> favs = prefs.getStringSet("fav", new HashSet<String>());
        for (Ch c : all) c.fav = favs.contains(c.url);
        chips();
        filter();
    }

    void chips() {
        chips.removeAllViews();
        Set<String> names = new LinkedHashSet<>(Arrays.asList(ALL, FAV));
        for (Ch c : all) names.add(c.group);
        for (String n : names) {
            Button b = button(n, v -> { category = n; chips(); filter(); });
            b.setTextColor(n.equals(category) ? BG : Color.WHITE);
            b.setBackground(shape(n.equals(category) ? ACCENT : CARD));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.setMargins(dp(4), dp(4), dp(4), dp(8));
            chips.addView(b, p);
        }
    }

    void filter() {
        String q = search.getText().toString().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Ch c : all) {
            boolean in = category.equals(ALL) || (category.equals(FAV) ? c.fav : c.group.equals(category));
            if (in && (c.name + " " + c.group).toLowerCase(Locale.ROOT).contains(q)) shown.add(c);
        }
        adapter.notifyDataSetChanged();
    }

    void toggleFav(Ch c) {
        c.fav = !c.fav;
        Set<String> favs = new HashSet<>(prefs.getStringSet("fav", new HashSet<String>()));
        if (c.fav) favs.add(c.url); else favs.remove(c.url);
        prefs.edit().putStringSet("fav", favs).apply();
        filter();
    }

    static String liveUrl(String id) { return "https://www.youtube.com/embed/live_stream?channel=" + id; }
    static String uploadsUrl(String id) { return "https://www.youtube.com/embed/videoseries?list=UU" + id.substring(2); }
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
        info.setText(c.name + " • " + c.group);
        log("PLAY " + c.name + " " + Uri.parse(c.url).getHost());
        video.stopPlayback();
        web.loadUrl("about:blank");
        mode.setVisibility(View.GONE);
        adapter.notifyDataSetChanged();
        if ("www.youtube.com".equals(Uri.parse(c.url).getHost())) {
            showYouTube(c.url);
        } else {
            web.setVisibility(View.GONE);
            video.setVisibility(View.VISIBLE);
            video.setVideoURI(Uri.parse(c.url));
            video.start();
        }
    }

    void showYouTube(String url) {
        // Only well formed embed links reach the WebView, including imported ones.
        if (!url.matches("https://www\\.youtube\\.com/embed/[A-Za-z0-9_?=&/-]+")) { fail("bad link"); return; }
        currentUrl = url;
        if (url.matches(".*(channel=UC|list=UU)[A-Za-z0-9_-]{22}")) mode.setVisibility(View.VISIBLE);
        video.setVisibility(View.GONE);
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
