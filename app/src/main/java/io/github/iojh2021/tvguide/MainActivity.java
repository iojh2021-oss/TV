package io.github.iojh2021.tvguide;

import android.annotation.SuppressLint;
import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Insets;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.util.Base64;
import android.util.Rational;
import android.view.*;
import android.webkit.*;
import android.widget.*;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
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

public class MainActivity extends Activity implements PlaybackService.Controls {
    static final int BG = 0xff0d111a, CARD = 0xff161d2b, ACCENT = 0xffe2f500, MUTED = 0xff9aa4b8,
            OLIVE = 0xff2f361f, LINE = 0x26ffffff;
    static final long REFRESH_MS = 12 * 60 * 60 * 1000L, TIMEOUT_MS = 20000;
    static final String ALL = "همه", FAVS = "★ علاقه‌مندی", MINE = "لیست من", SITES = "سایت‌های پخش";
    static final String NEW = "✦ تازه‌ها", YOUTUBE_SUB = "یوتیوب رسمی", SITE_SUB = "پخش از سایت";
    static final long NEW_FOR_MS = 3 * 24 * 60 * 60 * 1000L;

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
        boolean fav, isNew;
        Ch(String name, String section, String sub, boolean web) {
            this.name = name; this.section = section; this.sub = sub; this.web = web;
        }
        String key() { return section + "|" + name; }
    }

    final List<Ch> all = new ArrayList<>(), shown = new ArrayList<>();
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService io = Executors.newSingleThreadExecutor();
    SharedPreferences prefs;

    LinearLayout root, panel, bar, stats;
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
    boolean triedHls, fullscreen, restored, pipClosing;
    /* Read by the WebView request thread. */
    volatile boolean sniffing;
    volatile int generation;
    volatile String pageUrl = "", webAgent = "";

    final Runnable timeout = () -> failStream("timeout");

    /* Recording button, its badge and the channel list. */
    ListView channelList;
    TextView recordIcon, recordLabel, recordBadge;
    final Handler clock = new Handler(Looper.getMainLooper());
    final Runnable tick = new Runnable() {
        public void run() {
            showRecording();
            clock.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        buildUi();
        buildPlayer();
        buildWeb();
        setContentView(root);
        PlaybackService.controls = this;
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
        clock.post(tick);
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
        bar.setBackground(shape(CARD, 28, LINE));
        bar.setPadding(dp(4), dp(6), dp(4), dp(4));
        control("⛶", "تمام‌صفحه", v -> setFullscreen(!fullscreen));
        control("HD", "کیفیت", v -> chooseQuality());
        control("⤢", "اندازه", v -> nextAspect());
        control("❐", "پنجره", v -> enterPip());
        control("»", "منبع بعدی", v -> nextSource());
        LinearLayout record = control("⏺", "ضبط", v -> toggleRecord());
        recordIcon = (TextView) record.getChildAt(0);
        recordLabel = (TextView) record.getChildAt(1);
        LinearLayout.LayoutParams barPlace = new LinearLayout.LayoutParams(-1, -2);
        barPlace.setMargins(dp(10), dp(8), dp(10), dp(2));
        root.addView(bar, barPlace);

        panel = column();
        panel.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        panel.setPadding(dp(8), 0, dp(8), 0);

        LinearLayout top = new LinearLayout(this);
        search = new EditText(this);
        search.setHint("جستجوی کانال");
        search.setSingleLine();
        search.setTextSize(15);
        search.setTextColor(Color.WHITE);
        search.setHintTextColor(MUTED);
        search.setBackground(shape(CARD, 22, LINE));
        search.setPadding(dp(18), dp(10), dp(18), dp(10));
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(0, dp(6), 0, dp(6));
        top.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
        TextView menu = text("⋮", 22, ACCENT);
        menu.setGravity(Gravity.CENTER);
        menu.setPadding(0, 0, 0, 0);
        menu.setBackground(shape(CARD, 22, LINE));
        LinearLayout.LayoutParams round = new LinearLayout.LayoutParams(dp(44), dp(44));
        round.setMarginStart(dp(8));
        menu.setContentDescription("منو");
        menu.setOnClickListener(this::showMenu);
        top.addView(menu, round);
        panel.addView(top);

        filter = new Spinner(this);
        sections = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, new ArrayList<>());
        sections.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        filter.setAdapter(sections);
        filter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { render(); }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        filter.setBackground(shape(CARD, 16, LINE));
        filter.setPadding(dp(10), dp(4), dp(10), dp(4));
        panel.addView(filter);
        info = text("", 12, MUTED);
        panel.addView(info);

        // Counts in one line; left to right so the total sits at the left edge.
        stats = new LinearLayout(this);
        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        strip.setHorizontalScrollBarEnabled(false);
        strip.addView(stats);
        LinearLayout.LayoutParams stripPlace = new LinearLayout.LayoutParams(-1, -2);
        stripPlace.setMargins(0, 0, 0, dp(6));
        panel.addView(strip, stripPlace);

        adapter = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int i) { return shown.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) {
                LinearLayout row = (LinearLayout) old;
                if (row == null) {
                    row = new LinearLayout(MainActivity.this);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(14), dp(8), dp(8), dp(8));
                    LinearLayout names = column();
                    TextView a = new TextView(MainActivity.this);
                    a.setTextSize(16);
                    TextView b = new TextView(MainActivity.this);
                    b.setTextSize(12);
                    b.setTextColor(MUTED);
                    names.addView(a);
                    names.addView(b);
                    row.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
                    row.addView(rowIcon("ⓘ", "اطلاعات کانال"));
                    row.addView(rowIcon("☆", "علاقه‌مندی"));
                }
                final Ch c = shown.get(i);
                LinearLayout names = (LinearLayout) row.getChildAt(0);
                TextView a = (TextView) names.getChildAt(0);
                a.setText(c.name);
                a.setTextColor(c == current ? ACCENT : Color.WHITE);
                String more = c.streams.size() > 1 ? " • " + c.streams.size() + " منبع" : "";
                ((TextView) names.getChildAt(1)).setText((c.isNew ? "✦ جدید • " : "") + c.sub + (c.web ? " • سایت" : " • زنده") + more);
                row.getChildAt(1).setOnClickListener(v -> showInfo(c));
                TextView star = (TextView) row.getChildAt(2);
                star.setText(c.fav ? "★" : "☆");
                star.setTextColor(c.fav ? ACCENT : MUTED);
                star.setContentDescription(c.fav ? "حذف از علاقه‌مندی" : "افزودن به علاقه‌مندی");
                star.setOnClickListener(v -> toggleFav(c));
                row.setBackground(c == current ? shape(OLIVE, 18, ACCENT) : shape(CARD, 18, LINE));
                return row;
            }
        };
        ListView list = channelList = new ListView(this);
        list.setAdapter(adapter);
        list.setDivider(null);
        list.setDividerHeight(dp(8));
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(10));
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

    LinearLayout control(String icon, String label, View.OnClickListener l) {
        LinearLayout item = column();
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setContentDescription(label);
        item.setOnClickListener(l);
        TextView i = text(icon, 15, ACCENT);
        i.setGravity(Gravity.CENTER);
        i.setPadding(0, 0, 0, 0);
        i.setBackground(shape(BG, 19, LINE));
        item.addView(i, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView t = text(label, 10, MUTED);
        t.setPadding(0, dp(2), 0, 0);
        item.addView(t);
        bar.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
        return item;
    }

    GradientDrawable shape(int color, int radius, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        g.setStroke(dp(1), stroke);
        return g;
    }

    TextView rowIcon(String icon, String label) {
        TextView t = text(icon, 22, MUTED);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, 0, 0, 0);
        t.setContentDescription(label);
        t.setFocusable(false); // the row itself must stay clickable
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        return t;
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
        player = new ExoPlayer.Builder(this, new DefaultRenderersFactory(this).setEnableDecoderFallback(true))
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build();
        // Pause for phone calls and other players.
        player.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
        applyQuality();
        screen = new PlayerView(this);
        screen.setPlayer(player);
        screen.setShowNextButton(false);
        screen.setShowPreviousButton(false);
        screen.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS);
        stage.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        status = text("یک کانال را از لیست انتخاب کنید", 13, Color.WHITE);
        status.setBackgroundColor(0x99000000);
        stage.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        recordBadge = text("", 12, Color.WHITE);
        recordBadge.setBackground(shape(0xcc9b1c1c, 12, LINE));
        recordBadge.setVisibility(View.GONE);
        stage.addView(recordBadge, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT));

        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int s) {
                if (s == Player.STATE_READY) {
                    ui.removeCallbacks(timeout);
                    retries = 0;
                    say("");
                    if (current != null) log("OK " + current.name);
                } else if (s == Player.STATE_BUFFERING && playing != null) {
                    ui.removeCallbacks(timeout);
                    ui.postDelayed(timeout, timeoutMs());
                } else if (s == Player.STATE_ENDED && playing != null) {
                    failStream("ended");
                }
            }
            @Override public void onIsPlayingChanged(boolean on) { stage.setKeepScreenOn(on); }
            @Override public void onPlayWhenReadyChanged(boolean on, int reason) {
                if (playing != null && current != null) PlaybackService.show(MainActivity.this, current.name, on);
            }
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
        restored = true;
        prefs.edit().putString("last", c.key()).apply();
        streamIndex = 0;
        retries = 0;
        info.setText(c.name + " • " + c.sub);
        log("PLAY " + c.name);
        stopAll();
        orderByQuality(c);
        adapter.notifyDataSetChanged();
        if (c.web) openPage(c.streams.get(0).url);
        else playStream(c.streams.get(0));
    }

    void stopAll() {
        generation++;
        ui.removeCallbacks(timeout);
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
        if (current != null) PlaybackService.show(this, current.name, true);
        ui.removeCallbacks(timeout);
        ui.postDelayed(timeout, timeoutMs());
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
            PlaybackService.hide();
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

    /* One quality limit for all channels, for weak internet or VPN. */
    static final String[] QUALITY_NAMES = {"خودکار (پیشنهادی)", "خیلی کم‌مصرف (پایین‌ترین)", "کم (تا 360p)",
            "متوسط (تا 480p)", "خوب (تا 720p)", "بالا (تا 1080p)"};
    static final int[] QUALITY_HEIGHT = {0, 144, 360, 480, 720, 1080};
    static final int[] QUALITY_BITRATE = {0, 400_000, 900_000, 1_600_000, 3_500_000, 8_000_000};

    int quality() {
        int q = prefs.getInt("quality", 0);
        return q >= 0 && q < QUALITY_HEIGHT.length ? q : 0;
    }

    long timeoutMs() { return quality() == 0 ? TIMEOUT_MS : TIMEOUT_MS + 15000; }

    /* If a stream has nothing within the limit, the player still plays what there is. */
    void applyQuality() {
        int q = quality();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setMaxVideoSize(Integer.MAX_VALUE, q == 0 ? Integer.MAX_VALUE : QUALITY_HEIGHT[q])
                .setMaxVideoBitrate(q == 0 ? Integer.MAX_VALUE : QUALITY_BITRATE[q])
                .setForceLowestBitrate(q == 1)
                .build());
    }

    /* Among several sources, try first the one that suits the limit. */
    void orderByQuality(Ch c) {
        final int q = quality(), max = QUALITY_HEIGHT[q];
        Collections.sort(c.streams, (a, b) -> {
            if (q == 0) return b.height - a.height;
            int ra = rank(a.height, max), rb = rank(b.height, max);
            if (ra != rb) return ra - rb;
            if (q == 1 || ra == 2) return a.height - b.height;
            return b.height - a.height;
        });
    }

    /* 0: within the limit, 1: unknown, 2: above it. */
    static int rank(int height, int max) { return height == 0 ? 1 : height <= max ? 0 : 2; }

    void chooseQuality() {
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("کیفیت پخش همه کانال‌ها")
                .setSingleChoiceItems(QUALITY_NAMES, quality(), (d, which) -> {
                    d.dismiss();
                    prefs.edit().putInt("quality", which).apply();
                    applyQuality();
                    toast(QUALITY_NAMES[which]);
                    if (current != null && !current.web) play(current);
                })
                .setNegativeButton("بستن", null);
        int choices = 0;
        for (androidx.media3.common.Tracks.Group g : player.getCurrentTracks().getGroups())
            if (g.getType() == C.TRACK_TYPE_VIDEO) choices += g.length;
        if (playing != null && choices > 1)
            b.setNeutralButton("کیفیت‌های همین پخش", (d, w) ->
                    new TrackSelectionDialogBuilder(this, "کیفیت تصویر", player, C.TRACK_TYPE_VIDEO).build().show());
        b.show();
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
        PlaybackService.hide(); // web players only run while on screen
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
        markNew(list);
        ui.post(() -> publish(list));
    }

    static void youtube(Map<String, Ch> map, String name, String id, String section) {
        M3u.Entry e = new M3u.Entry();
        e.name = name + " (YouTube)";
        e.url = "https://www.youtube.com/embed/live_stream?channel=" + id;
        put(map, e, section, YOUTUBE_SUB, false);
    }

    static void site(Map<String, Ch> map, String name, String url, String section) {
        M3u.Entry e = new M3u.Entry();
        e.name = name; e.url = url;
        put(map, e, section, SITE_SUB, true);
    }

    static void put(Map<String, Ch> map, M3u.Entry e, String section, String sub, boolean web) {
        String name = M3u.cleanName(e.name);
        String key = section + "|" + name.toLowerCase(Locale.ROOT);
        Ch c = map.get(key);
        if (c == null) map.put(key, c = new Ch(name, section, sub, web));
        for (M3u.Entry old : c.streams) if (old.url.equals(e.url)) return;
        c.streams.add(e);
    }

    /*
     * Remembers when each list channel was first seen ("time<TAB>section|name"). A section seen for the
     * first time is the starting point, not news. Runs on the background thread.
     */
    void markNew(List<Ch> list) {
        Map<String, Long> known = new HashMap<>();
        Set<String> oldSections = new HashSet<>();
        File file = new File(getFilesDir(), "known.txt");
        if (file.exists()) {
            try (InputStream in = new FileInputStream(file)) {
                for (String line : new String(read(in), StandardCharsets.UTF_8).split("\n")) {
                    int tab = line.indexOf('\t'), bar = line.indexOf('|');
                    if (tab < 0 || bar < tab) continue;
                    known.put(line.substring(tab + 1), Long.parseLong(line.substring(0, tab)));
                    oldSections.add(line.substring(tab + 1, bar));
                }
            } catch (IOException | NumberFormatException e) { log("known " + e.getMessage()); }
        }
        long now = System.currentTimeMillis();
        boolean changed = false;
        for (Ch c : list) {
            // Built-in entries and your own links are not "newly found".
            if (c.section.equals(MINE) || c.sub.equals(YOUTUBE_SUB) || c.sub.equals(SITE_SUB)) continue;
            Long first = known.get(c.key());
            if (first == null) {
                first = oldSections.contains(c.section) ? now : 0L;
                known.put(c.key(), first);
                changed = true;
            }
            c.isNew = first > 0 && now - first < NEW_FOR_MS;
        }
        if (!changed) return;
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Long> e : known.entrySet())
            out.append(e.getValue()).append('\t').append(e.getKey()).append('\n');
        try (OutputStream o = openFileOutput("known.txt", MODE_PRIVATE)) {
            o.write(out.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) { log("known " + e.getMessage()); }
    }

    void showCounts() {
        Map<String, Integer> perSection = new LinkedHashMap<>();
        int fresh = 0;
        for (Ch c : all) {
            Integer n = perSection.get(c.section);
            perSection.put(c.section, n == null ? 1 : n + 1);
            if (c.isNew) fresh++;
        }
        stats.removeAllViews();
        count("کل کانال‌ها: " + all.size(), ALL, true);
        count("✦ تازه (۳ روز): " + fresh, NEW, fresh > 0);
        for (Map.Entry<String, Integer> e : perSection.entrySet())
            count(e.getKey() + ": " + e.getValue(), e.getKey(), false);
    }

    /* A tap on a count shows that group. */
    void count(String label, String section, boolean strong) {
        TextView t = text(label, 12, strong ? ACCENT : Color.WHITE);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        t.setBackground(shape(strong ? OLIVE : CARD, 16, LINE));
        t.setOnClickListener(v -> filter.setSelection(Math.max(0, sections.getPosition(section))));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.setMarginEnd(dp(6));
        stats.addView(t, p);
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
        LinkedHashSet<String> names = new LinkedHashSet<>(Arrays.asList(ALL, FAVS, NEW));
        for (Ch c : all) names.add(c.section);
        Object selected = filter.getSelectedItem();
        sections.clear();
        sections.addAll(names);
        filter.setSelection(Math.max(0, sections.getPosition(selected == null ? ALL : selected.toString())));
        showCounts();
        render();
        restoreLast();
    }

    /* Opening the app again returns to the channel that was on. */
    void restoreLast() {
        if (restored) return;
        String last = prefs.getString("last", "");
        for (Ch c : all)
            if (c.key().equals(last)) {
                play(c);
                channelList.setSelection(Math.max(0, shown.indexOf(c)));
                return;
            }
    }

    @Override public void toggle() {
        if (playing == null) return;
        if (player.getPlayWhenReady()) player.pause();
        else {
            player.seekToDefaultPosition();
            player.play();
        }
    }

    @Override public void stopPlayback() {
        stopAll();
        PlaybackService.hide();
    }

    /* ---------- recording ---------- */

    void toggleRecord() {
        if (RecordService.active) {
            new AlertDialog.Builder(this).setMessage("ضبط تمام و ذخیره شود؟")
                    .setPositiveButton("پایان ضبط", (d, w) ->
                            startService(new Intent(this, RecordService.class).setAction(RecordService.STOP)))
                    .setNegativeButton("ادامه", null).show();
        } else if (playing == null || current == null) {
            toast("ضبط فقط برای پخش مستقیم است، نه پلیر سایت یا یوتیوب");
        } else if (prefs.getString("folder", "").isEmpty()) {
            toast("اول پوشه‌ی ذخیره را انتخاب کنید");
            pickFolder();
        } else chooseRecording();
    }

    void pickFolder() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 3);
    }

    void chooseRecording() {
        final M3u.Entry entry = playing;
        final String name = current.name;
        final String agent = entry.agent.isEmpty() ? "Mozilla/5.0 (Linux; Android) TVGuide" : entry.agent;
        final String cookie = CookieManager.getInstance().getCookie(entry.url);
        toast("در حال خواندن کیفیت‌ها…");
        new Thread(() -> {
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", agent);
            if (!entry.referrer.isEmpty()) headers.put("Referer", entry.referrer);
            if (cookie != null) headers.put("Cookie", cookie);
            try {
                List<Recorder.Variant> found = new Recorder(headers).variants(entry.url);
                ui.post(() -> {
                    String[] labels = new String[found.size()];
                    for (int i = 0; i < labels.length; i++) labels[i] = found.get(i).label;
                    new AlertDialog.Builder(this).setTitle("کیفیت ضبط")
                            .setItems(labels, (d, which) ->
                                    chooseLength(found.get(which), name, agent, entry.referrer, cookie))
                            .setNeutralButton("تغییر پوشه", (d, w) -> pickFolder())
                            .setNegativeButton("لغو", null).show();
                });
            } catch (IOException e) {
                log("record " + e.getMessage());
                ui.post(() -> toast("ضبط ممکن نیست: " + e.getMessage()));
            }
        }).start();
    }

    void chooseLength(Recorder.Variant v, String name, String agent, String referrer, String cookie) {
        int[] minutes = {180, 15, 30, 60, 120};
        String[] labels = {"تا وقتی متوقف کنم (حداکثر ۳ ساعت)", "۱۵ دقیقه", "۳۰ دقیقه", "۱ ساعت", "۲ ساعت"};
        new AlertDialog.Builder(this).setTitle("مدت ضبط").setItems(labels, (d, which) -> {
            Intent i = new Intent(this, RecordService.class)
                    .putExtra("url", v.url).putExtra("audio", v.audio).putExtra("name", name)
                    .putExtra("agent", agent).putExtra("referrer", referrer).putExtra("cookie", cookie)
                    .putExtra("minutes", minutes[which]).putExtra("folder", prefs.getString("folder", ""));
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        }).show();
    }

    void showRecording() {
        boolean on = RecordService.active;
        recordIcon.setText(on ? "⏹" : "⏺");
        recordIcon.setTextColor(on ? 0xffff5a5a : ACCENT);
        recordLabel.setText(on ? "پایان ضبط" : "ضبط");
        recordBadge.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) {
            long sec = (System.currentTimeMillis() - RecordService.startedAt) / 1000;
            recordBadge.setText(String.format(Locale.US, "● REC %02d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60));
        }
        String done = RecordService.result;
        if (done != null) {
            RecordService.result = null;
            log("record " + done);
            Toast.makeText(this, done, Toast.LENGTH_LONG).show();
        }
    }

    void render() {
        Object selected = filter.getSelectedItem();
        String section = selected == null ? ALL : selected.toString();
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Ch c : all) {
            if (section.equals(FAVS) ? !c.fav : section.equals(NEW) ? !c.isNew
                    : !section.equals(ALL) && !section.equals(c.section)) continue;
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

    /* ---------- channel information ---------- */

    void showInfo(Ch c) {
        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = column();
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        box.setPadding(dp(16), dp(12), dp(16), dp(16));
        TextView title = text(c.name, 20, ACCENT);
        box.addView(title);

        LinearLayout actions = new LinearLayout(this);
        chip(actions, "▶ پخش", v -> { d.dismiss(); play(c); });
        TextView fav = chip(actions, c.fav ? "★ حذف" : "☆ علاقه‌مندی", null);
        fav.setOnClickListener(v -> { toggleFav(c); fav.setText(c.fav ? "★ حذف" : "☆ علاقه‌مندی"); });
        chip(actions, "کپی لینک", v -> {
            android.content.ClipboardManager clip = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            clip.setPrimaryClip(ClipData.newPlainText(c.name, c.streams.get(0).url));
            toast("لینک کپی شد");
        });
        box.addView(actions);

        heading(box, "پخش اینترنتی");
        fact(box, "دسته", c.section + " / " + c.sub);
        fact(box, "نوع", c.web ? "صفحه‌ی پخش سایت" : "پخش مستقیم");
        int n = 1;
        for (M3u.Entry e : c.streams) {
            String quality = e.height > 0 ? " (" + e.height + "p)" : "";
            fact(box, "لینک " + n++ + quality, e.url);
            if (!e.referrer.isEmpty()) fact(box, "Referrer", e.referrer);
        }

        if (c == current && playing != null && player.getVideoFormat() != null) {
            heading(box, "اندازه‌گیری‌شده از پخش فعلی");
            Format v = player.getVideoFormat(), a = player.getAudioFormat();
            if (v.width > 0) fact(box, "تصویر", v.width + "×" + v.height);
            if (v.frameRate > 0) fact(box, "فریم در ثانیه", String.format(Locale.US, "%.2f", v.frameRate));
            if (v.codecs != null) fact(box, "کدک تصویر", v.codecs);
            if (v.bitrate > 0) fact(box, "بیت‌ریت اعلام‌شده", (v.bitrate / 1000) + " kb/s");
            if (a != null && a.sampleMimeType != null) fact(box, "صدا", a.sampleMimeType
                    + (a.sampleRate > 0 ? " • " + a.sampleRate + " Hz" : "")
                    + (a.channelCount > 0 ? " • " + a.channelCount + " ch" : ""));
        }

        heading(box, "مشخصات شبکه");
        LinearLayout details = column();
        TextView wait = text("در حال دریافت… (بار اول کمی طول می‌کشد)", 13, MUTED);
        details.addView(wait);
        box.addView(details);

        heading(box, "ماهواره");
        TextView note = text("لینک اینترنتی فرکانس ندارد. فرکانس، پلاریزاسیون و سیمبل‌ریت روز را "
                + "در جدول KingOfSat ببینید (ماهواره‌های قابل دریافت در اروپا و خاورمیانه). "
                + "اگر کانال پیدا نشد، روی ماهواره نیست یا نامش فرق دارد.", 12, MUTED);
        box.addView(note);
        LinearLayout sat = new LinearLayout(this);
        chip(sat, "📡 فرکانس و سیمبل‌ریت", v ->
                openSite("https://en.kingofsat.net/find.php?question=" + Uri.encode(searchName(c.name)) + "&Submit=Zap"));
        box.addView(sat);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        scroll.setBackground(shape(BG, 24, LINE));
        d.setContentView(scroll);
        d.show();
        Window w = d.getWindow();
        w.setBackgroundDrawableResource(android.R.color.transparent);
        w.setLayout(-1, (int) (getResources().getDisplayMetrics().heightPixels * 0.8));
        w.setGravity(Gravity.BOTTOM);

        String id = "";
        for (M3u.Entry e : c.streams) if (!e.id.isEmpty()) { id = e.id; break; }
        final String wanted = id, name = searchName(c.name);
        new Thread(() -> {
            ChannelInfo found = null;
            String error = null;
            try { found = ChannelInfo.find(getFilesDir(), wanted, name); }
            catch (IOException | IllegalStateException e) { error = e.getMessage(); log("info " + error); }
            final ChannelInfo f = found;
            final String problem = error;
            ui.post(() -> {
                if (!d.isShowing()) return;
                details.removeAllViews();
                if (f == null) {
                    details.addView(text(problem != null ? "دریافت نشد. اینترنت را بررسی کنید."
                            : "این کانال در پایگاه iptv-org ثبت نشده است.", 13, MUTED));
                    return;
                }
                fact(details, "نام رسمی", f.get("name"));
                fact(details, "نام‌های دیگر", f.get("alt_names"));
                fact(details, "کشور", f.get("country"));
                fact(details, "شبکه", f.get("network"));
                fact(details, "مالک", f.get("owners"));
                fact(details, "موضوع", f.get("categories"));
                fact(details, "تاریخ شروع", f.get("launched"));
                fact(details, "تاریخ تعطیلی", f.get("closed"));
                String site = f.get("website");
                fact(details, "وب‌سایت", site);
                if (site.startsWith("http")) {
                    LinearLayout row = new LinearLayout(this);
                    chip(row, "باز کردن وب‌سایت", v -> openSite(site));
                    details.addView(row);
                }
                details.addView(text("منبع: پایگاه عمومی iptv-org"
                        + (f.byName ? " (تطبیق فقط بر اساس نام؛ ممکن است دقیق نباشد)" : ""), 11, MUTED));
            });
        }).start();
    }

    static String searchName(String name) {
        if (name.startsWith("ایران اینترنشنال")) return "Iran International";
        if (name.startsWith("BBC فارسی")) return "BBC Persian";
        if (name.startsWith("VOA فارسی")) return "VOA Persian";
        return name.replaceAll("\\s*\\((YouTube|Russia|Turkiye|Iran|United States|Japan)\\)", "")
                .replaceAll("[ⓈⓉⒼⓎ]", "").trim();
    }

    void heading(LinearLayout box, String s) {
        TextView t = text(s, 15, ACCENT);
        t.setPadding(dp(8), dp(16), dp(8), dp(4));
        box.addView(t);
    }

    void fact(LinearLayout box, String label, String value) {
        if (value.isEmpty()) return;
        LinearLayout item = column();
        item.setBackground(shape(CARD, 12, LINE));
        item.setPadding(dp(12), dp(6), dp(12), dp(6));
        TextView a = new TextView(this), b = new TextView(this);
        a.setText(label);
        a.setTextSize(11);
        a.setTextColor(MUTED);
        b.setText(value);
        b.setTextSize(13);
        b.setTextColor(Color.WHITE);
        b.setTextIsSelectable(true);
        item.addView(a);
        item.addView(b);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(0, dp(3), 0, dp(3));
        box.addView(item, p);
    }

    TextView chip(LinearLayout row, String label, View.OnClickListener l) {
        TextView t = text(label, 13, ACCENT);
        t.setGravity(Gravity.CENTER);
        t.setBackground(shape(OLIVE, 20, LINE));
        t.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
        p.setMargins(dp(3), dp(6), dp(3), dp(6));
        row.addView(t, p);
        return t;
    }

    /* A reference page shown inside the app; the player keeps its state underneath. */
    @SuppressLint("SetJavaScriptEnabled")
    void openSite(String url) {
        Dialog d = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
        LinearLayout box = column();
        box.setBackgroundColor(BG);
        box.setFitsSystemWindows(true);
        TextView close = text("✕ بستن", 15, ACCENT);
        close.setOnClickListener(v -> d.dismiss());
        box.addView(close);
        WebView page = new WebView(this);
        WebSettings s = page.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        page.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String scheme = r.getUrl().getScheme();
                return !"http".equals(scheme) && !"https".equals(scheme);
            }
        });
        box.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        d.setContentView(box);
        d.setOnDismissListener(x -> { box.removeView(page); page.destroy(); });
        d.show();
        page.loadUrl(url);
    }

    /* ---------- menu ---------- */

    void showMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        m.getMenu().add(0, 1, 0, "افزودن لینک (پخش، لیست یا سایت)");
        m.getMenu().add(0, 2, 1, "افزودن فایل M3U");
        m.getMenu().add(0, 3, 2, "به‌روزرسانی لیست کانال‌ها");
        m.getMenu().add(0, 4, 3, "حذف لینک‌های من");
        m.getMenu().add(0, 6, 4, "پوشه‌ی ضبط");
        m.getMenu().add(0, 5, 5, "عیب‌یابی");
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
                case 6: pickFolder(); break;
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
        if (req == 3) { // the recording folder: keep access after restarts
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            prefs.edit().putString("folder", uri.toString()).apply();
            toast("پوشه‌ی ضبط ذخیره شد. دوباره «ضبط» را بزنید.");
            return;
        }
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
        String body = "TV Guide 7.5 | Android " + Build.VERSION.RELEASE + " | " + Build.MODEL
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
        pipClosing = !in; // cleared by onResume when the window was expanded
        applyLayout(in || fullscreen);
    }

    /* Back leaves full screen first, and keeps a running channel playing in the background. */
    @Override public void onBackPressed() {
        if (webFull != null) { hideWebFull(); setFullscreen(false); }
        else if (fullscreen) setFullscreen(false);
        else if (playing != null && player.getPlayWhenReady()) moveTaskToBack(true);
        else super.onBackPressed();
    }

    /* Switching apps or locking the screen keeps the channel playing; closing the small window pauses it. */
    @Override protected void onStop() {
        if (pipClosing) player.pause();
        web.onPause();
        super.onStop();
    }

    @Override protected void onStart() {
        super.onStart();
        web.onResume();
    }

    @Override protected void onResume() {
        super.onResume();
        pipClosing = false;
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        clock.removeCallbacksAndMessages(null);
        PlaybackService.hide();
        PlaybackService.controls = null;
        io.shutdownNow();
        player.release();
        web.destroy();
        super.onDestroy();
    }
}
