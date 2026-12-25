package io.github.iojh2021.tvguide;

import android.annotation.SuppressLint;
import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.util.Base64;
import android.util.Rational;
import android.view.*;
import android.webkit.*;
import android.widget.*;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.TrackSelectionDialogBuilder;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    static final int BG = 0xff0d111a, CARD = 0xff151b28, ACCENT = 0xffe2f500, MUTED = 0xff9aa4b8;
    static final long REFRESH_MS = 12 * 60 * 60 * 1000L, TIMEOUT_MS = 20000;
    static final String ALL = "همه", FAVS = "★ علاقه‌مندی", MINE = "لیست من", SITES = "سایت‌های پخش";

    /* Public playlists of the iptv-org project: {cache file, section, address}. */
    static final String BASE = "https://iptv-org.github.io/iptv/";
    static final String[][] SOURCES = {
        {"ir.m3u", "ایرانی و فارسی", BASE + "countries/ir.m3u"},
        {"fas.m3u", "ایرانی و فارسی", BASE + "languages/fas.m3u"},
        {"us.m3u", "آمریکا (سراسری و محلی)", BASE + "countries/us.m3u"},
        {"news.m3u", "خبر جهان", BASE + "categories/news.m3u"},
        {"cn.m3u", "چین", BASE + "countries/cn.m3u"},
        {"jp.m3u", "ژاپن", BASE + "countries/jp.m3u"},
        {"tr.m3u", "ترکیه", BASE + "countries/tr.m3u"},
        {"ru.m3u", "روسیه", BASE + "countries/ru.m3u"},
        /* A second, hand-picked public list; the category of each entry is its country. */
        {"freetv.m3u", "منبع دوم (Free-TV)", "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"},
    };

    static final class Ch {
        final String name, section, sub;
        final List<M3u.Entry> streams = new ArrayList<>();
        final boolean web;
        boolean fav;
        Ch(String name, String section, String sub, boolean web) {
            this.name = name; this.section = section; this.sub = sub; this.web = web;
        }
        String key() { return section + "|" + name; }
    }

    final List<Ch> all = new ArrayList<>(), shown = new ArrayList<>();
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService io = Executors.newSingleThreadExecutor();
    SharedPreferences prefs;

    LinearLayout root, panel, bar;
    FrameLayout stage;
    PlayerView screen;
    ExoPlayer player;
    WebView web;
    View webFull;
    WebChromeClient.CustomViewCallback webFullCallback;
    TextView status, info;
    EditText search;
    Spinner filter;
    BaseAdapter adapter;
    ArrayAdapter<String> sections;

    Ch current;
    M3u.Entry playing;
    int streamIndex, retries, aspect;
    boolean triedHls, fullscreen, resumeOnStart;
    /* Read by the WebView request thread. */
    volatile boolean sniffing;
    volatile int generation;
    volatile String pageUrl = "", webAgent = "";

    final Runnable timeout = () -> failStream("timeout");

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        buildUi();
        buildPlayer();
        buildWeb();
        setContentView(root);
        load(false);
    }

    /* ---------- layout ---------- */

    void buildUi() {
        root = column();
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            if (fullscreen) v.setPadding(0, 0, 0, 0);
            else if (Build.VERSION.SDK_INT >= 30) {
                Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime()
                        | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            } else {
                v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                        in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            }
            return in;
        });

        stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        root.addView(stage, new LinearLayout.LayoutParams(-1, dp(230)));

        bar = new LinearLayout(this);
        bar.setBackgroundColor(CARD);
        control("⛶ تمام‌صفحه", v -> setFullscreen(!fullscreen));
        control("کیفیت", v -> chooseQuality());
        control("اندازه", v -> nextAspect());
        control("پنجره", v -> enterPip());
        control("منبع بعدی", v -> nextSource());
        root.addView(bar);

        panel = column();
        panel.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        panel.setPadding(dp(8), 0, dp(8), 0);

        LinearLayout top = new LinearLayout(this);
        search = new EditText(this);
        search.setHint("جستجوی کانال");
        search.setSingleLine();
        top.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        TextView menu = text("⋮", 24, Color.WHITE);
        menu.setContentDescription("منو");
        menu.setOnClickListener(this::showMenu);
        top.addView(menu);
        panel.addView(top);

        filter = new Spinner(this);
        sections = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, new ArrayList<>());
        sections.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        filter.setAdapter(sections);
        filter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { render(); }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        panel.addView(filter);
        info = text("", 12, MUTED);
        panel.addView(info);

        adapter = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int i) { return shown.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) {
                LinearLayout row = (LinearLayout) old;
                if (row == null) {
                    row = column();
                    row.setPadding(dp(12), dp(10), dp(12), dp(10));
                    TextView a = new TextView(MainActivity.this);
                    a.setTextSize(16);
                    TextView b = new TextView(MainActivity.this);
                    b.setTextSize(12);
                    b.setTextColor(MUTED);
                    row.addView(a);
                    row.addView(b);
                }
                Ch c = shown.get(i);
                TextView a = (TextView) row.getChildAt(0);
                a.setText((c.fav ? "★ " : "") + c.name);
                a.setTextColor(c == current ? ACCENT : Color.WHITE);
                String more = c.streams.size() > 1 ? " • " + c.streams.size() + " منبع" : "";
                ((TextView) row.getChildAt(1)).setText(c.sub + (c.web ? " • سایت" : " • زنده") + more);
                return row;
            }
        };
        ListView list = new ListView(this);
        list.setAdapter(adapter);
        list.setFastScrollEnabled(true);
        list.setOnItemClickListener((p, v, i, id) -> play(shown.get(i)));
        list.setOnItemLongClickListener((p, v, i, id) -> { toggleFav(shown.get(i)); return true; });
        panel.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(panel, new LinearLayout.LayoutParams(-1, 0, 1));

        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { render(); }
            public void afterTextChanged(Editable s) {}
        });
    }

    void control(String label, View.OnClickListener l) {
        TextView t = text(label, 12, Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(l);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
    }

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
    LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    TextView text(String s, int size, int color) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        t.setPadding(dp(8), dp(8), dp(8), dp(8));
        return t;
    }

    void say(String s) {
        status.setText(s);
        status.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /* ---------- native player ---------- */

    void buildPlayer() {
        player = new ExoPlayer.Builder(this, new DefaultRenderersFactory(this).setEnableDecoderFallback(true)).build();
        screen = new PlayerView(this);
        screen.setPlayer(player);
        screen.setShowNextButton(false);
        screen.setShowPreviousButton(false);
        screen.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS);
        stage.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        status = text("یک کانال را از لیست انتخاب کنید", 13, Color.WHITE);
        status.setBackgroundColor(0x99000000);
        stage.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int s) {
                if (s == Player.STATE_READY) {
                    ui.removeCallbacks(timeout);
                    retries = 0;
                    say("");
                    if (current != null) log("OK " + current.name);
                } else if (s == Player.STATE_BUFFERING && playing != null) {
                    ui.removeCallbacks(timeout);
                    ui.postDelayed(timeout, TIMEOUT_MS);
                } else if (s == Player.STATE_ENDED && playing != null) {
                    failStream("ended");
                }
            }
            @Override public void onIsPlayingChanged(boolean on) { stage.setKeepScreenOn(on); }
            @Override public void onPlayerError(PlaybackException e) {
                if (playing == null) return;
                if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    player.seekToDefaultPosition();
                    player.prepare();
                } else if (!triedHls && (e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                        || e.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)) {
                    triedHls = true; // an HLS address without the .m3u8 ending
                    start(playing, MimeTypes.APPLICATION_M3U8);
                } else failStream(e.getErrorCodeName());
            }
        });
    }

    void play(Ch c) {
        current = c;
        streamIndex = 0;
        retries = 0;
        info.setText(c.name + " • " + c.sub);
        log("PLAY " + c.name);
        stopAll();
        adapter.notifyDataSetChanged();
        if (c.web) openPage(c.streams.get(0).url);
        else playStream(c.streams.get(0));
    }

    void stopAll() {
        generation++;
        ui.removeCallbacksAndMessages(null);
        sniffing = false;
        playing = null;
        player.stop();
        player.clearMediaItems();
        hideWebFull();
        web.loadUrl("about:blank");
        web.setVisibility(View.GONE);
        screen.setVisibility(View.VISIBLE);
        stage.setKeepScreenOn(false);
        say("");
    }

    void playStream(M3u.Entry s) {
        triedHls = false;
        String host = Uri.parse(s.url).getHost();
        if (host != null && (host.endsWith("youtube.com") || host.equals("youtu.be") || host.endsWith("twitch.tv"))) {
            ui.removeCallbacks(timeout);
            playing = null;
            player.stop();
            openPage(s.url);
            return;
        }
        say("در حال اتصال…");
        start(s, null);
    }

    void start(M3u.Entry s, String mime) {
        playing = s;
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(12000)
                .setReadTimeoutMs(15000)
                .setUserAgent(s.agent.isEmpty() ? "Mozilla/5.0 (Linux; Android) TVGuide/7.0" : s.agent);
        Map<String, String> headers = new HashMap<>();
        if (!s.referrer.isEmpty()) headers.put("Referer", s.referrer);
        String cookie = CookieManager.getInstance().getCookie(s.url);
        if (cookie != null) headers.put("Cookie", cookie);
        http.setDefaultRequestProperties(headers);
        MediaItem.Builder item = new MediaItem.Builder().setUri(s.url);
        if (mime != null) item.setMimeType(mime);
        player.setMediaSource(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http))
                .createMediaSource(item.build()));
        player.prepare();
        player.setPlayWhenReady(true);
        ui.removeCallbacks(timeout);
        ui.postDelayed(timeout, TIMEOUT_MS);
    }

    /* Next mirror, then one more round, then give up with a clear message. */
    void failStream(String reason) {
        ui.removeCallbacks(timeout);
        if (current == null || playing == null) return;
        log("FAIL " + current.name + " " + reason);
        if (current.web) { // the link found on the page did not work: go back to the page itself
            String page = pageUrl;
            stopAll();
            openPage(page);
            sniffing = false;
            return;
        }
        if (streamIndex + 1 < current.streams.size()) {
            streamIndex++;
            playStream(current.streams.get(streamIndex));
            say("منبع " + (streamIndex + 1) + " از " + current.streams.size() + "…");
        } else if (retries++ < 1) {
            streamIndex = 0;
            final int g = generation;
            say("تلاش دوباره…");
            player.stop();
            ui.postDelayed(() -> { if (g == generation) playStream(current.streams.get(0)); }, 3000);
        } else {
            playing = null;
            player.stop();
            say("الان پخش نشد (" + reason + "). ممکن است خاموش یا محدود به کشور دیگری باشد.");
        }
    }

    void nextSource() {
        if (current == null) return;
        if (current.web) { play(current); return; }
        streamIndex = (streamIndex + 1) % current.streams.size();
        retries = 0;
        M3u.Entry s = current.streams.get(streamIndex);
        stopAll();
        playStream(s);
    }

    void chooseQuality() {
        if (playing == null || !player.getCurrentTracks().containsType(C.TRACK_TYPE_VIDEO)) {
            toast("برای این پخش، انتخاب کیفیت در دسترس نیست");
            return;
        }
        new TrackSelectionDialogBuilder(this, "کیفیت تصویر", player, C.TRACK_TYPE_VIDEO).build().show();
    }

    void nextAspect() {
        int[] modes = {AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_FILL,
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM};
        String[] names = {"متناسب", "کشیده", "بزرگ‌نمایی"};
        aspect = (aspect + 1) % modes.length;
        screen.setResizeMode(modes[aspect]);
        toast(names[aspect]);
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    /* ---------- web stage: pages play inside the app, never in an outside browser ---------- */

    @SuppressLint("SetJavaScriptEnabled")
    void buildWeb() {
        web = new WebView(this);
        web.setVisibility(View.GONE);
        web.setBackgroundColor(Color.BLACK);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        // Pages get no access to files, other apps' data or the location.
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setGeolocationEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) s.setSafeBrowsingEnabled(true);
        webAgent = s.getUserAgentString();
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String scheme = r.getUrl().getScheme();
                // Links to other apps or stores are blocked; web links stay here.
                return !"http".equals(scheme) && !"https".equals(scheme);
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                if (sniffing && isStream(r.getUrl())) {
                    sniffing = false;
                    final int g = generation;
                    final M3u.Entry found = new M3u.Entry();
                    found.url = r.getUrl().toString();
                    found.agent = webAgent;
                    String ref = r.getRequestHeaders().get("Referer");
                    found.referrer = ref != null ? ref : pageUrl;
                    ui.post(() -> { if (g == generation) takeOver(found); });
                }
                return null;
            }
            @Override public void onPageFinished(WebView v, String url) {
                // Ask the page's own player to start.
                v.evaluateJavascript("document.querySelectorAll('video').forEach(function(x){x.play()})", null);
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) {
                    log("web " + r.getUrl().getHost() + " " + e.getDescription());
                    say("سایت باز نشد: " + e.getDescription());
                }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onReceivedTitle(WebView v, String title) {
                // The YouTube frame reports "embedding not allowed" here: open the live page in our screen.
                if (title != null && title.startsWith("err:") && current != null && playing == null) {
                    String id = Uri.parse(pageUrl).getQueryParameter("channel");
                    if (id != null) web.loadUrl("https://m.youtube.com/channel/" + id + "/live");
                }
            }
            @Override public void onPermissionRequest(PermissionRequest request) {
                // Only protected video playback. Camera and microphone stay refused.
                for (String res : request.getResources()) {
                    if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(res)) {
                        request.grant(new String[]{res});
                        return;
                    }
                }
                request.deny();
            }
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                if (webFull != null) { callback.onCustomViewHidden(); return; }
                webFull = view;
                webFullCallback = callback;
                stage.addView(view, new FrameLayout.LayoutParams(-1, -1));
                setFullscreen(true);
            }
            @Override public void onHideCustomView() {
                if (webFull == null) return;
                hideWebFull();
                setFullscreen(false);
            }
        });
        stage.addView(web, 1, new FrameLayout.LayoutParams(-1, -1));
    }

    void hideWebFull() {
        if (webFull == null) return;
        stage.removeView(webFull);
        webFull = null;
        webFullCallback.onCustomViewHidden();
    }

    void openPage(String url) {
        pageUrl = url;
        screen.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
        Uri u = Uri.parse(url);
        if (url.startsWith("https://www.youtube.com/embed/")) {
            if (!url.matches("https://www\\.youtube\\.com/embed/[A-Za-z0-9_?=&/-]+")) { say("لینک نامعتبر"); return; }
            sniffing = false;
            say("");
            String src = url + (url.contains("?") ? "&" : "?") + "enablejsapi=1&autoplay=1&playsinline=1";
            String html = "<meta name='viewport' content='width=device-width,initial-scale=1'><body style='margin:0;background:#000'>"
                    + "<iframe id='p' style='border:0;width:100%;height:100vh' allow='autoplay; encrypted-media; fullscreen' src='" + src + "'></iframe>"
                    + "<script>function onYouTubeIframeAPIReady(){new YT.Player('p',{events:{onError:function(e){document.title='err:'+e.data}}})}</script>"
                    + "<script src='https://www.youtube.com/iframe_api'></script>";
            web.loadDataWithBaseURL("https://" + getPackageName(), html, "text/html", "utf-8", null);
            return;
        }
        String host = u.getHost() == null ? "" : u.getHost();
        sniffing = !host.endsWith("youtube.com") && !host.equals("youtu.be");
        say(sniffing ? "در حال پیدا کردن پخش زنده… اگر لازم شد روی دکمه پخش سایت بزنید" : "");
        final int g = generation;
        ui.postDelayed(() -> { if (g == generation) say(""); }, 8000);
        web.loadUrl(url);
    }

    static boolean isStream(Uri u) {
        String path = u.getPath();
        if (path == null) return false;
        String p = path.toLowerCase(Locale.ROOT), whole = u.toString().toLowerCase(Locale.ROOT);
        if (whole.contains("doubleclick") || whole.contains("/ads/") || whole.contains("vast")) return false;
        return p.endsWith(".m3u8") || p.endsWith(".mpd");
    }

    /* A direct link was found on the page: move it to the native player. */
    void takeOver(M3u.Entry found) {
        log("FOUND " + Uri.parse(found.url).getHost());
        web.loadUrl("about:blank");
        web.setVisibility(View.GONE);
        screen.setVisibility(View.VISIBLE);
        playStream(found);
    }

    /* ---------- channel lists ---------- */

    static final class Source {
        final String section, data;
        Source(String section, String data) { this.section = section; this.data = data; }
    }

    void load(boolean force) {
        info.setText("در حال دریافت لیست کانال‌ها…");
        final String custom = custom();
        io.execute(() -> {
            build(cached(custom), custom); // show saved lists at once
            boolean changed = false;
            int failed = 0;
            List<String[]> remote = new ArrayList<>(Arrays.asList(SOURCES));
            for (String[] c : customLines(custom))
                if (c[0].equals("list")) remote.add(new String[]{cacheName(c[2]), MINE, c[2]});
            for (String[] s : remote) {
                File f = new File(getFilesDir(), s[0]);
                if (!force && f.exists() && System.currentTimeMillis() - f.lastModified() < REFRESH_MS) continue;
                try {
                    byte[] d = download(s[2]);
                    if (s[1].equals(MINE)) d = Vault.seal(d); // provider links can hold a password
                    try (OutputStream out = openFileOutput(s[0], MODE_PRIVATE)) { out.write(d); }
                    changed = true;
                } catch (IOException e) { failed++; log("get " + s[0] + " " + e.getMessage()); }
            }
            if (changed) build(cached(custom), custom);
            final int bad = failed;
            ui.post(() -> {
                info.setText(bad > 0 ? bad + " لیست دریافت نشد. اینترنت (یا VPN) را بررسی کنید." : "نگه‌داشتن روی کانال: علاقه‌مندی");
            });
        });
    }

    static String cacheName(String url) { return "u" + Integer.toHexString(url.hashCode()) + ".m3u"; }

    static List<String[]> customLines(String custom) {
        List<String[]> out = new ArrayList<>();
        for (String line : custom.split("\n")) {
            String[] p = line.split("\t");
            if (p.length == 3) out.add(p);
        }
        return out;
    }

    List<Source> cached(String custom) {
        List<Source> out = new ArrayList<>();
        for (String[] s : SOURCES) addFile(out, s[0], s[1]);
        for (String[] c : customLines(custom)) if (c[0].equals("list")) addFile(out, cacheName(c[2]), MINE);
        addFile(out, "list.m3u", MINE);
        return out;
    }

    void addFile(List<Source> out, String file, String section) {
        try (InputStream in = openFileInput(file)) {
            byte[] d = read(in);
            if (Vault.sealed(d)) d = Vault.open(d);
            else if (section.equals(MINE)) { // saved by an older version: encrypt it now
                try (OutputStream o = openFileOutput(file, MODE_PRIVATE)) { o.write(Vault.seal(d)); }
            }
            out.add(new Source(section, new String(d, StandardCharsets.UTF_8)));
        } catch (FileNotFoundException ignored) {
        } catch (IOException e) { log("read " + e.getMessage()); }
    }

    /* Runs on the background thread; only the finished list goes to the screen. */
    void build(List<Source> sources, String custom) {
        Map<String, Ch> map = new LinkedHashMap<>();
        String sites = SITES, us = "آمریکا (سراسری و محلی)";
        youtube(map, "ABC News", "UCBi2mrWuNuyYy4gbM6fU18Q", us);
        youtube(map, "NBC News", "UCeY0bbntWzzVIaj2z3QigXg", us);
        youtube(map, "CBS News", "UC8p1vwvWtl6T73JiExfWs1g", us);
        youtube(map, "LiveNOW from FOX", "UCJg9wBPyKMNA5sRDnvzmkdg", us);
        youtube(map, "NASA", "UCLA_DiR1FfKNvjuUpBHmylQ", "خبر جهان");
        youtube(map, "ایران اینترنشنال", "UCat6bC0Wrqq9Bcq7EkH_yQw", "ایرانی و فارسی");
        youtube(map, "BBC فارسی", "UCHZk9MrT3DGWmVqdsj5y0EA", "ایرانی و فارسی");
        youtube(map, "VOA فارسی", "UCttfDeGMwUxPjnlsKagcwKw", "ایرانی و فارسی");
        site(map, "تلوبیون (صداوسیما)", "https://telewebion.com/", sites);
        site(map, "Press TV", "https://www.presstv.ir/", sites);
        site(map, "Al Jazeera English", "https://www.aljazeera.com/live", sites);
        site(map, "ABC7 New York", "https://abc7ny.com/watch/live/", sites);
        site(map, "ABC7 Los Angeles", "https://abc7.com/watch/live/", sites);
        site(map, "ABC7 Bay Area", "https://abc7news.com/watch/live/", sites);
        site(map, "FOX 5 New York", "https://www.fox5ny.com/live", sites);
        site(map, "KING 5 Seattle", "https://www.king5.com/", sites);
        site(map, "WGN Chicago", "https://wgntv.com/", sites);
        site(map, "PBS", "https://www.pbs.org/livestream/", sites);
        for (String[] c : customLines(custom)) {
            if (c[0].equals("web")) site(map, c[1], c[2], MINE);
            else if (c[0].equals("stream")) {
                M3u.Entry e = new M3u.Entry();
                e.name = c[1]; e.url = c[2];
                put(map, e, MINE, "لینک من", false);
            }
        }
        for (Source s : sources)
            for (M3u.Entry e : M3u.parse(s.data)) {
                if (e.group.toUpperCase(Locale.ROOT).contains("XXX")) continue;
                put(map, e, s.section, e.group.isEmpty() || e.group.equals("Undefined") ? "سایر" : e.group, false);
            }
        final List<Ch> list = new ArrayList<>(map.values());
        for (Ch c : list) Collections.sort(c.streams, (a, b) -> b.height - a.height);
        ui.post(() -> publish(list));
    }

    static void youtube(Map<String, Ch> map, String name, String id, String section) {
        M3u.Entry e = new M3u.Entry();
        e.name = name + " (YouTube)";
        e.url = "https://www.youtube.com/embed/live_stream?channel=" + id;
        put(map, e, section, "یوتیوب رسمی", false);
    }

    static void site(Map<String, Ch> map, String name, String url, String section) {
        M3u.Entry e = new M3u.Entry();
        e.name = name; e.url = url;
        put(map, e, section, "پخش از سایت", true);
    }

    static void put(Map<String, Ch> map, M3u.Entry e, String section, String sub, boolean web) {
        String name = M3u.cleanName(e.name);
        String key = section + "|" + name.toLowerCase(Locale.ROOT);
        Ch c = map.get(key);
        if (c == null) map.put(key, c = new Ch(name, section, sub, web));
        for (M3u.Entry old : c.streams) if (old.url.equals(e.url)) return;
        c.streams.add(e);
    }

    void publish(List<Ch> list) {
        Set<String> favs = prefs.getStringSet("fav", new HashSet<>());
        all.clear();
        all.addAll(list);
        for (Ch c : all) {
            c.fav = favs.contains(c.key());
            for (M3u.Entry e : c.streams) if (favs.contains(e.url)) c.fav = true; // favourites of version 6
            if (current != null && c.key().equals(current.key()) && c.streams.size() > streamIndex) current = c;
        }
        LinkedHashSet<String> names = new LinkedHashSet<>(Arrays.asList(ALL, FAVS));
        for (Ch c : all) names.add(c.section);
        Object selected = filter.getSelectedItem();
        sections.clear();
        sections.addAll(names);
        filter.setSelection(Math.max(0, sections.getPosition(selected == null ? ALL : selected.toString())));
        render();
    }

    void render() {
        Object selected = filter.getSelectedItem();
        String section = selected == null ? ALL : selected.toString();
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Ch c : all) {
            if (section.equals(FAVS) ? !c.fav : !section.equals(ALL) && !section.equals(c.section)) continue;
            if (!(c.name + " " + c.sub).toLowerCase(Locale.ROOT).contains(q)) continue;
            shown.add(c);
        }
        adapter.notifyDataSetChanged();
    }

    void toggleFav(Ch c) {
        c.fav = !c.fav;
        Set<String> favs = new HashSet<>(prefs.getStringSet("fav", new HashSet<>()));
        if (c.fav) favs.add(c.key());
        else {
            favs.remove(c.key());
            for (M3u.Entry e : c.streams) favs.remove(e.url);
        }
        prefs.edit().putStringSet("fav", favs).apply();
        render();
    }

    static byte[] download(String url) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(20000);
        try {
            if (con.getResponseCode() != 200) throw new IOException("HTTP " + con.getResponseCode());
            try (InputStream in = con.getInputStream()) { return read(in); }
        } finally { con.disconnect(); }
    }

    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            if (out.size() > 15_000_000) throw new IOException("too large");
        }
        return out.toByteArray();
    }

    /* ---------- menu ---------- */

    void showMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        m.getMenu().add(0, 1, 0, "افزودن لینک (پخش، لیست یا سایت)");
        m.getMenu().add(0, 2, 1, "افزودن فایل M3U");
        m.getMenu().add(0, 3, 2, "به‌روزرسانی لیست کانال‌ها");
        m.getMenu().add(0, 4, 3, "حذف لینک‌های من");
        m.getMenu().add(0, 5, 4, "عیب‌یابی");
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: addLink(); break;
                case 2:
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*");
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(i, 1);
                    break;
                case 3: load(true); break;
                case 4:
                    new AlertDialog.Builder(this).setMessage("همه لینک‌ها و فایل‌هایی که اضافه کرده‌اید حذف شوند؟")
                            .setPositiveButton("حذف", (d, w) -> {
                                for (String[] c : customLines(custom()))
                                    if (c[0].equals("list")) deleteFile(cacheName(c[2]));
                                prefs.edit().remove("custom").remove("custom_enc").apply();
                                deleteFile("list.m3u");
                                load(false);
                            }).setNegativeButton("لغو", null).show();
                    break;
                case 5: report(); break;
            }
            return true;
        });
        m.show();
    }

    void addLink() {
        LinearLayout box = column();
        box.setPadding(dp(16), dp(8), dp(16), 0);
        EditText name = new EditText(this), url = new EditText(this);
        name.setHint("نام");
        url.setHint("https://…");
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(name);
        box.addView(url);
        new AlertDialog.Builder(this).setTitle("افزودن لینک").setView(box)
                .setPositiveButton("افزودن", (d, w) -> {
                    String u = url.getText().toString().trim();
                    String n = name.getText().toString().replace('\t', ' ').trim();
                    if (!u.matches("https?://\\S+")) { toast("لینک باید با http یا https شروع شود"); return; }
                    if (n.isEmpty()) n = String.valueOf(Uri.parse(u).getHost());
                    String path = String.valueOf(Uri.parse(u).getPath()).toLowerCase(Locale.ROOT);
                    // Providers often give subscribers a list address like get.php?...&type=m3u_plus
                    boolean providerList = path.endsWith("get.php") && u.contains("type=m3u");
                    String type = path.endsWith(".m3u") || providerList ? "list"
                            : path.matches(".*\\.(m3u8|mpd|mp4|ts)") ? "stream" : "web";
                    saveCustom(custom() + type + "\t" + n + "\t" + u + "\n");
                    load(false);
                }).setNegativeButton("لغو", null).show();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (res != RESULT_OK || data == null) return;
        final Uri uri = data.getData();
        io.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                byte[] bytes = read(in);
                try (OutputStream out = openFileOutput("list.m3u", MODE_PRIVATE)) { out.write(Vault.seal(bytes)); }
                ui.post(() -> load(false));
            } catch (IOException e) {
                log("import " + e.getMessage());
                ui.post(() -> toast("خواندن فایل ناموفق بود"));
            }
        });
    }

    /* Your own links are stored encrypted. */
    String custom() {
        String enc = prefs.getString("custom_enc", null);
        if (enc != null) {
            try { return new String(Vault.open(Base64.decode(enc, Base64.NO_WRAP)), StandardCharsets.UTF_8); }
            catch (IOException e) { log("vault " + e.getMessage()); return ""; }
        }
        String old = prefs.getString("custom", "");
        if (!old.isEmpty()) saveCustom(old);
        return old;
    }

    void saveCustom(String value) {
        try {
            String enc = Base64.encodeToString(Vault.seal(value.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
            prefs.edit().putString("custom_enc", enc).remove("custom").apply();
        } catch (IOException e) {
            log("vault " + e.getMessage());
            toast("ذخیره امن ناموفق بود");
        }
    }

    synchronized void log(String s) {
        String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + s + "\n";
        String text = prefs.getString("log", "") + line;
        prefs.edit().putString("log", text.substring(Math.max(0, text.length() - 6000))).apply();
    }

    void report() {
        String body = "TV Guide 7.1 | Android " + Build.VERSION.RELEASE + " | " + Build.MODEL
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

    /* ---------- full screen, small window, life cycle ---------- */

    void setFullscreen(boolean on) {
        fullscreen = on;
        setRequestedOrientation(on ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        applyLayout(on);
        getWindow().getDecorView().setSystemUiVisibility(on ? View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY : 0);
    }

    void applyLayout(boolean videoOnly) {
        panel.setVisibility(videoOnly ? View.GONE : View.VISIBLE);
        bar.setVisibility(videoOnly ? View.GONE : View.VISIBLE);
        stage.getLayoutParams().height = videoOnly ? -1 : dp(230);
        stage.requestLayout();
        root.requestApplyInsets();
    }

    void enterPip() {
        if (Build.VERSION.SDK_INT < 26) { toast("این گوشی پنجره شناور ندارد"); return; }
        try {
            enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(new Rational(16, 9)).build());
        } catch (IllegalStateException e) { toast("پنجره شناور در تنظیمات گوشی خاموش است"); }
    }

    @Override public void onPictureInPictureModeChanged(boolean in, Configuration c) {
        super.onPictureInPictureModeChanged(in, c);
        screen.setUseController(!in);
        applyLayout(in || fullscreen);
    }

    /* Back leaves full screen first. */
    @Override public void onBackPressed() {
        if (webFull != null) { hideWebFull(); setFullscreen(false); }
        else if (fullscreen) setFullscreen(false);
        else super.onBackPressed();
    }

    /* No background playback. The small window stays "started", so it keeps playing. */
    @Override protected void onStop() {
        resumeOnStart = player.getPlayWhenReady() && playing != null;
        ui.removeCallbacks(timeout);
        player.pause();
        web.onPause();
        super.onStop();
    }

    @Override protected void onStart() {
        super.onStart();
        web.onResume();
        if (resumeOnStart) {
            resumeOnStart = false;
            player.seekToDefaultPosition();
            player.play();
        }
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        io.shutdownNow();
        player.release();
        web.destroy();
        super.onDestroy();
    }
}
