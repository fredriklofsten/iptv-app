package se.fredriklofsten.iptv;

import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import android.view.WindowManager;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Format;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.ui.PlayerView;
import androidx.media3.cast.CastPlayer;
import androidx.media3.cast.SessionAvailabilityListener;
import androidx.mediarouter.app.MediaRouteButton;
import com.google.android.gms.cast.framework.CastButtonFactory;
import com.google.android.gms.cast.framework.CastContext;

// Inbyggd videospelare (ExoPlayer): klarar HLS, MPEG-TS, MP4 och MKV,
// med val av ljudspår och undertexter via kugghjulet/CC-knappen.
public class PlayerActivity extends AppCompatActivity {
    private ExoPlayer player;
    private PlayerView view;
    private boolean ended = false, finished = false, skipIntro = false;
    private String error = null;
    // Kanallista för live-TV (byt med CH+/−, upp/ned eller knapparna)
    private ArrayList<String> urls, titles;
    private int index = 0;
    private TextView channelLabel;
    private Button skipBtn;
    private LinearLayout zapBox;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private DefaultMediaSourceFactory sources;
    // Många IPTV-leverantörer släpper bara igenom kända spelare. Vi provar dessa i tur och ordning.
    private static final String[] USER_AGENTS = {
        "VLC/3.0.20 LibVLC/3.0.20",
        "IPTVSmartersPlayer",
        "Lavf/60.16.100"
    };
    private int uaIndex = 0;
    private String errorDetail = null;
    private String castError = null;
    private boolean castViaProxy = false;
    private String mediaFormat = "";
    private String describeFormats() {
        if (player == null) return "";
        androidx.media3.common.Format v = player.getVideoFormat(), a = player.getAudioFormat();
        return (v != null ? "video=" + v.sampleMimeType + (v.codecs != null ? "(" + v.codecs + ")" : "") + " " + v.width + "x" + v.height : "")
            + (a != null ? " ljud=" + a.sampleMimeType : "");
    }
    private String unsupportedReason() {
        String f = mediaFormat.toLowerCase();
        if (f.contains("hevc") || f.contains("hvc1") || f.contains("hev1")) return "videoformatet H.265 (HEVC)";
        if (f.contains("ac3") || f.contains("eac3") || f.contains("dts")) return "ljudformatet (Dolby/DTS)";
        if (mimeFor(curUrl).contains("matroska")) return "filformatet MKV";
        return null;
    }
    private int castStartReq = 0;
    // Vakt: om Chromecast inte kommit igång efter 15 s – prova direktadress, och spara orsaken till felrapporten
    private final Runnable castWatch = new Runnable() { @Override public void run() {
        if (castPlayer == null || active != castPlayer) return;
        int st = castPlayer.getPlaybackState();
        if (st == Player.STATE_READY || castPlayer.isPlaying()) return;
        CastProxy px = CastProxy.get();
        int hits = px.requests - castStartReq;
        castError = (castError != null ? castError + " || " : "") + "fastnade state=" + st + " via=" + (castViaProxy ? "telefon" : "direkt") + " proxy=" + px.base() + " anrop=" + hits
            + (px.lastError != null ? " fel=" + px.lastError : "") + " svar=" + px.lastInfo + " typ=" + mimeFor(curUrl) + " " + mediaFormat;
        if (!castViaProxy) {
            castViaProxy = true;
            showLabel("Provar via telefonen…");
            castStartReq = px.requests;
            long pos = isLive ? 0 : Math.max(0, castPlayer.getCurrentPosition());
            if (pos > 0) castPlayer.setMediaItem(itemFor(curUrl, curTitle), pos); else castPlayer.setMediaItem(itemFor(curUrl, curTitle));
            castPlayer.prepare(); castPlayer.setPlayWhenReady(true);
            ui.postDelayed(this, 20000);
        } else {
            String why = unsupportedReason();
            Toast.makeText(PlayerActivity.this, why != null ? "Din Chromecast kan inte spela " + why + ". Den här går bara att se i telefonen eller på en TV med appen." : "Chromecast kunde inte starta strömmen", Toast.LENGTH_LONG).show();
        }
    } };
    // Google Cast
    private CastPlayer castPlayer;
    private Player active;
    private MediaRouteButton castBtn;
    private Button tracksBtn;
    private String curUrl, curTitle;
    private boolean isLive = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        bars.hide(WindowInsetsCompat.Type.systemBars());
        bars.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);

        FrameLayout root = new FrameLayout(this);
        view = new PlayerView(this);
        view.setBackgroundColor(Color.BLACK);
        view.setShowSubtitleButton(true);
        view.setKeepScreenOn(true);
        root.addView(view, new FrameLayout.LayoutParams(-1, -1));

        channelLabel = new TextView(this);
        channelLabel.setTextColor(Color.WHITE);
        channelLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        channelLabel.setBackgroundColor(0xAA000000);
        channelLabel.setPadding(dp(16), dp(10), dp(16), dp(10));
        channelLabel.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        lp.setMargins(dp(24), dp(24), 0, 0);
        root.addView(channelLabel, lp);

        skipBtn = new Button(this);
        skipBtn.setText("Hoppa över intro ⏭");
        skipBtn.setVisibility(View.GONE);
        skipBtn.setOnClickListener(v -> { if (player != null) player.seekTo(player.getCurrentPosition() + 85000); introSkipped = true; skipBtn.setVisibility(View.GONE); view.requestFocus(); });
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        sp.setMargins(0, 0, dp(32), dp(110));
        root.addView(skipBtn, sp);
        setContentView(root);

        Intent in = getIntent();
        String url = in.getStringExtra("url");
        String title = in.getStringExtra("title");
        long startMs = in.getLongExtra("startMs", 0);
        skipIntro = in.getBooleanExtra("skipIntro", false);
        urls = in.getStringArrayListExtra("urls");
        titles = in.getStringArrayListExtra("titles");
        index = in.getIntExtra("index", 0);
        if (urls != null && !urls.isEmpty() && index >= 0 && index < urls.size()) { url = urls.get(index); title = titles.get(index); }
        if (url == null) { error = "Länk saknas"; done(); return; }
        curUrl = url; curTitle = title;
        isLive = in.getBooleanExtra("live", false) || (urls != null && urls.size() > 1);

        if (urls != null && urls.size() > 1) {
            // Knappar för kanalbyte (för pekskärm)
            zapBox = new LinearLayout(this);
            zapBox.setOrientation(LinearLayout.VERTICAL);
            Button up = new Button(this); up.setText("▲"); up.setOnClickListener(v -> zap(-1));
            Button down = new Button(this); down.setText("▼"); down.setOnClickListener(v -> zap(1));
            zapBox.addView(up); zapBox.addView(down);
            FrameLayout.LayoutParams zp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL | Gravity.END);
            zp.setMargins(0, 0, dp(16), 0);
            root.addView(zapBox, zp);
            view.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) vis -> zapBox.setVisibility(vis));
        }

        sources = sourcesFor(USER_AGENTS[0]);
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        DefaultTrackSelector tracks = new DefaultTrackSelector(this);
        tracks.setParameters(tracks.buildUponParameters()
            .setPreferredAudioLanguages("sv", "en")
            .setPreferredTextLanguages("sv"));

        player = new ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(sources)
            .setTrackSelector(tracks)
            .setLoadControl(new DefaultLoadControl.Builder()
                .setBufferDurationsMs(90000, 90000, 2500, 5000) // större marginal mot korta avbrott
                .setTargetBufferBytes(64 * 1024 * 1024)          // men skonsamt mot TV:ns minne
                .build())
            .build();
        view.setPlayer(player);
        active = player;

        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (active != player) return;
                note(state == Player.STATE_READY ? "spelar" : state == Player.STATE_BUFFERING ? "buffrar" : state == Player.STATE_ENDED ? "slut" : "stoppad");
                ui.removeCallbacks(stallWatch); ui.removeCallbacks(stableReset);
                if (state == Player.STATE_READY) { hasPlayed = true; ui.postDelayed(stableReset, 30000); }
                // Buffrar det länge utan fel är anslutningen död (gäller även film och serier)
                if (state == Player.STATE_BUFFERING) ui.postDelayed(stallWatch, hasPlayed ? STALL_MS : START_MS);
                if (state == Player.STATE_ENDED) {
                    // En livekanal tar aldrig slut: servern stängde anslutningen, så anslut igen
                    if (isLive) { if (!scheduleRetry()) giveUpLive("STREAM_ENDED", null); }
                    else { ended = true; done(); }
                }
            }
            @Override public void onPlayerError(PlaybackException e) {
                if (active != player) return;
                ui.removeCallbacks(stallWatch); ui.removeCallbacks(stableReset);
                if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && scheduleRetry()) return;
                int http = httpCode(e);
                trouble = true;
                note("fel " + e.getErrorCodeName() + (http > 0 ? " http=" + http : "") + (e.getCause() != null ? " " + e.getCause().getClass().getSimpleName() : ""));
                // 458 = för många samtidiga strömmar. Händer ofta när vår egen gamla anslutning inte hunnit
                // släppas: vänta och försök igen i stället för att genast öppna fler.
                if (http == 458 && scheduleRetry()) return;
                // Har det redan spelat är identiteten godkänd: vänta lite och fortsätt där vi var
                if (hasPlayed && (isNetworkError(e) || isLive) && scheduleRetry()) return;
                // Aldrig kommit igång: prova nästa spelaridentitet innan vi ger upp
                if (!hasPlayed && http != 458 && isNetworkError(e) && uaIndex < USER_AGENTS.length - 1) { retryWithNextAgent(); return; }
                Throwable c = e.getCause();
                String det = "försök=" + (retryCount + uaIndex + 1) + " spelat=" + hasPlayed + " ua=" + USER_AGENTS[uaIndex] + (c != null ? " orsak=" + c.getClass().getSimpleName() + ": " + c.getMessage() : "");
                // Live: en kanal som inte fungerar ska inte stänga spelaren – visa felet och låt användaren byta
                if (urls != null && urls.size() > 1) { giveUpLive(e.getErrorCodeName(), det); return; }
                error = e.getErrorCodeName();
                errorDetail = det;
                done();
            }
        });

        // Varje anslutning loggas: med 1 tillåten ström är det antalet och ordningen som avgör
        player.addAnalyticsListener(new AnalyticsListener() {
            @Override public void onLoadStarted(EventTime t, LoadEventInfo l, MediaLoadData m) { if (!isLive) note("ansluter byte " + l.dataSpec.position); }
            @Override public void onLoadError(EventTime t, LoadEventInfo l, MediaLoadData m, java.io.IOException e, boolean canceled) {
                int http = httpCode(e);
                trouble = true;
                note("anslutning nekad/bruten " + (http > 0 ? "http=" + http : e.getClass().getSimpleName()));
                if (active != player) return;
                if (http == 458) showLabel("Kontot används redan på en annan skärm – väntar på ledig plats…");
                // Spelaren försöker själv igen från samma ställe: ge den tid
                if (player.getPlaybackState() == Player.STATE_BUFFERING) { ui.removeCallbacks(stallWatch); ui.postDelayed(stallWatch, START_MS); }
            }
        });
        player.setMediaSource(sources.createMediaSource(itemFor(url, title)), Math.max(0, startMs));
        player.setPlayWhenReady(true);
        player.prepare();

        ui.postDelayed(frozenCheck, 3000);
        setupCast(root, in.getBooleanExtra("castOnStart", false));
        if (urls != null && urls.size() > 1) showLabel(title);
        else if (title != null && !title.isEmpty()) Toast.makeText(this, title, Toast.LENGTH_SHORT).show();
        view.requestFocus();
        if (skipIntro) ui.postDelayed(introCheck, 1000);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { done(); }
        });
    }

    private DefaultMediaSourceFactory sourcesFor(String userAgent) {
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent(userAgent)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
            .setKeepPostFor302Redirects(true);
        return new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http))
            .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy() {
                // 458 (för många strömmar): vänta och fortsätt från samma byte. En hel omstart öppnar flera nya
                // anslutningar (början, index, hoppet till rätt tid) och nekas då lätt igen.
                @Override public long getRetryDelayMsFor(LoadErrorInfo info) {
                    int http = httpCode(info.exception);
                    if (http == 458) return Math.min(6000, 1500L * info.errorCount);
                    if (http >= 400 && http < 500) return C.TIME_UNSET; // andra nej ändras inte av att fråga igen
                    return super.getRetryDelayMsFor(info);
                }
                @Override public int getMinimumLoadableRetryCount(int dataType) { return 8; }
            });
    }

    private boolean isNetworkError(PlaybackException e) {
        int c = e.errorCode;
        return c == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            || c == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            || c == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            || c == PlaybackException.ERROR_CODE_IO_UNSPECIFIED;
    }

    // ===== Återanslutning =====
    private static final long STALL_MS = 20000, START_MS = 40000, FROZEN_MS = 15000;
    private static final long[] RETRY_MS = { 2000, 5000, 10000, 15000, 20000 };
    private int retryCount = 0;
    private boolean hasPlayed = false, resumeOnStart = false;
    private String liveError = null;
    private final Runnable stableReset = () -> retryCount = 0; // stabil bild i 30 s: börja om räkningen
    private final Runnable stallWatch = () -> {
        if (player != null && active == player && player.getPlayWhenReady()) stalled("hängde i buffring");
    };
    private void stalled(String why) {
        trouble = true; note(why);
        if (scheduleRetry()) return;
        if (isLive) { giveUpLive("STALLED", why); return; }
        error = "STALLED"; errorDetail = why + " efter " + retryCount + " försök"; done();
    }
    // Spelaren säger att den spelar men bilden står still: starta om strömmen
    private long lastPos = -1, lastMove = 0;
    private final Runnable frozenCheck = new Runnable() { @Override public void run() {
        if (player == null || finished) return;
        long now = SystemClock.elapsedRealtime(), p = player.getCurrentPosition();
        if (active != player || !player.isPlaying() || p != lastPos) { lastPos = p; lastMove = now; }
        else if (now - lastMove > FROZEN_MS) { lastMove = now; stalled("bilden stod still"); }
        ui.postDelayed(this, 3000);
    } };
    // Händelselogg: sparas direkt, så att den finns kvar även om appen stängs. Skickas bara om något krånglat.
    private boolean trouble = false;
    private final StringBuilder log = new StringBuilder();
    private void note(String t) {
        if (log.length() > 1500) log.delete(0, log.length() - 1500);
        log.append(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date())).append(" @").append(player != null ? player.getCurrentPosition() / 1000 : 0).append("s ").append(t).append(" | ");
        if (trouble) getSharedPreferences("spelare", MODE_PRIVATE).edit().putString("logg", curTitle + ": " + log).apply();
    }
    private final Runnable retryNow = () -> {
        // Har användaren redan tryckt play eller bytt kanal är spelaren inte längre stoppad
        if (player == null || finished || active != player || player.getPlaybackState() != Player.STATE_IDLE) return;
        reload();
    };
    private int httpCode(Throwable e) {
        for (Throwable c = e; c != null; c = c.getCause())
            if (c instanceof HttpDataSource.InvalidResponseCodeException) return ((HttpDataSource.InvalidResponseCodeException) c).responseCode;
        return 0;
    }
    // Släpp anslutningen, vänta och anslut igen. Falskt när försöken är slut.
    private boolean scheduleRetry() {
        if (retryCount >= RETRY_MS.length) return false;
        long wait = RETRY_MS[retryCount++];
        note("försök " + retryCount + " om " + wait / 1000 + " s");
        player.stop();
        ui.removeCallbacks(retryNow); ui.postDelayed(retryNow, wait);
        showLabel("Återansluter… (" + retryCount + "/" + RETRY_MS.length + ")");
        return true;
    }
    private void reload() {
        long pos = isLive ? 0 : Math.max(0, player.getCurrentPosition());
        player.setMediaSource(sources.createMediaSource(itemFor(curUrl, curTitle)), pos);
        player.prepare();
    }
    private void giveUpLive(String code, String detail) {
        liveError = code + " " + curTitle + (detail != null ? " " + detail : "");
        player.stop();
        retryCount = 0; uaIndex = 0;
        showLabel(urls != null && urls.size() > 1 ? "Kanalen fungerar inte just nu – byt med ▲▼ eller tryck play" : "Kanalen fungerar inte just nu – tryck play för nytt försök");
    }
    private void resetRetry() {
        ui.removeCallbacks(retryNow); ui.removeCallbacks(stallWatch); ui.removeCallbacks(stableReset);
        retryCount = 0; hasPlayed = false;
    }

    // Starta om samma video med nästa spelaridentitet och fortsätt där vi var
    private void retryWithNextAgent() {
        uaIndex++;
        long pos = isLive ? C.TIME_UNSET : Math.max(0, player.getCurrentPosition());
        sources = sourcesFor(USER_AGENTS[uaIndex]);
        player.setMediaSource(sources.createMediaSource(itemFor(curUrl, curTitle)), pos == C.TIME_UNSET ? 0 : pos);
        player.prepare();
        player.setPlayWhenReady(true);
        showLabel("Ansluter igen… (" + (uaIndex + 1) + "/" + USER_AGENTS.length + ")");
    }

    private String mimeFor(String url) {
        String u = url.toLowerCase();
        int q = u.indexOf('?'); if (q > 0) u = u.substring(0, q);
        if (u.contains(".m3u8")) return MimeTypes.APPLICATION_M3U8;
        if (u.endsWith(".mkv")) return MimeTypes.VIDEO_MATROSKA;
        if (u.endsWith(".ts")) return MimeTypes.VIDEO_MP2T;
        if (u.endsWith(".webm")) return MimeTypes.VIDEO_WEBM;
        return MimeTypes.VIDEO_MP4;
    }

    private MediaItem itemFor(String url, String title) {
        // Till Chromecast går strömmen via telefonen (CastProxy) – löser CORS, blockerad identitet och omdirigeringar
        String uri = (castPlayer != null && active == castPlayer && castViaProxy) ? CastProxy.get().wrap(url) : url;
        MediaItem.Builder item = new MediaItem.Builder()
            .setUri(Uri.parse(uri))
            .setMediaMetadata(new MediaMetadata.Builder().setTitle(title).build());
        String mime = mimeFor(url);
        // Lokalt får ExoPlayer själv avgöra formatet utom för HLS; Chromecast behöver alltid typen
        if (MimeTypes.APPLICATION_M3U8.equals(mime) || active == castPlayer) item.setMimeType(mime);
        return item.build();
    }

    // ===== Google Cast (samma cast-ikon som i andra streamingappar) =====
    private void setupCast(FrameLayout root, boolean openChooser) {
        try {
            CastContext ctx = CastContext.getSharedInstance(this);
            IptvCastConverter.live = isLive;
            castPlayer = new CastPlayer(ctx, new IptvCastConverter());
            castPlayer.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_ENDED && active == castPlayer && !isLive) { ended = true; done(); }
                }
                @Override public void onPlayerError(PlaybackException e) {
                    String pe = CastProxy.get().lastError;
                    castError = e.getErrorCodeName() + (e.getMessage() != null ? " " + e.getMessage() : "") + (pe != null ? " | proxy: " + pe : "") + " | typ=" + mimeFor(curUrl) + " " + mediaFormat;
                    if (!castViaProxy) { ui.removeCallbacks(castWatch); ui.post(castWatch); return; } // prova via telefonen
                    String why = unsupportedReason();
                    Toast.makeText(PlayerActivity.this, why != null ? "Din Chromecast kan inte spela " + why + "." : "Chromecast kunde inte spela den här strömmen", Toast.LENGTH_LONG).show();
                    switchTo(player);
                }
            });
            castPlayer.setSessionAvailabilityListener(new SessionAvailabilityListener() {
                @Override public void onCastSessionAvailable() { switchTo(castPlayer); }
                @Override public void onCastSessionUnavailable() { switchTo(player); }
            });
            castBtn = new MediaRouteButton(this);
            CastButtonFactory.setUpMediaRouteButton(getApplicationContext(), castBtn);
            castBtn.setBackgroundColor(0x99000000);
            castBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP | Gravity.END);
            cp.setMargins(0, dp(16), dp(16), 0);
            root.addView(castBtn, cp);
            // Val av ljudspår och text på Chromecasten (syns bara medan TV:n spelar)
            tracksBtn = new Button(this);
            tracksBtn.setText("🎧 Ljud/Text");
            tracksBtn.setVisibility(View.GONE);
            tracksBtn.setOnClickListener(v -> showCastTracks());
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(-2, dp(52), Gravity.TOP | Gravity.END);
            tp.setMargins(0, dp(16), dp(76), 0);
            root.addView(tracksBtn, tp);
            view.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) vis -> {
                castBtn.setVisibility(active == castPlayer ? View.VISIBLE : vis);
                tracksBtn.setVisibility(active == castPlayer ? vis : View.GONE);
                if (zapBox != null) zapBox.setVisibility(vis);
            });
            if (castPlayer.isCastSessionAvailable()) switchTo(castPlayer);
            else if (openChooser) ui.postDelayed(() -> { if (castBtn != null) castBtn.performClick(); }, 700);
        } catch (Exception e) {
            // Ingen Google Play-tjänst (t.ex. Fire TV): spela lokalt utan cast-ikon
            castPlayer = null;
            if (openChooser) Toast.makeText(this, "Chromecast stöds inte på den här enheten", Toast.LENGTH_LONG).show();
        }
    }

    // Flytta uppspelningen mellan telefonen och Chromecast och fortsätt på samma ställe
    private void switchTo(Player target) {
        if (target == null || target == active) return;
        Player prev = active;
        resetRetry();
        if (target == castPlayer) { castViaProxy = false; mediaFormat = describeFormats(); }
        long pos = isLive ? C.TIME_UNSET : prev.getCurrentPosition();
        active = target;
        MediaItem item = itemFor(curUrl, curTitle);
        if (target == player) player.setMediaSource(sources.createMediaSource(item), pos != C.TIME_UNSET && pos > 0 ? pos : 0);
        else if (pos != C.TIME_UNSET && pos > 0) target.setMediaItem(item, pos); else target.setMediaItem(item);
        target.setPlayWhenReady(true);
        target.prepare();
        prev.stop();
        view.setPlayer(target);
        if (target == castPlayer) {
            showLabel("📺 Spelas på TV – " + curTitle); view.showController();
            castStartReq = CastProxy.get().requests;
            ui.removeCallbacks(castWatch); ui.postDelayed(castWatch, 15000);
        }
        else { showLabel("Spelas på telefonen"); if (tracksBtn != null) tracksBtn.setVisibility(View.GONE); }
    }

    // Lista ljudspår och undertexter som Chromecasten rapporterar och låt användaren välja
    private void showCastTracks() {
        if (castPlayer == null || active != castPlayer) return;
        ArrayList<Tracks.Group> groups = new ArrayList<>();
        ArrayList<Integer> idx = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        boolean textOn = false, hasText = false;
        for (int pass = 0; pass < 2; pass++) {
            int type = pass == 0 ? C.TRACK_TYPE_AUDIO : C.TRACK_TYPE_TEXT;
            for (Tracks.Group g : castPlayer.getCurrentTracks().getGroups()) {
                if (g.getType() != type) continue;
                for (int i = 0; i < g.length; i++) {
                    boolean sel = g.isTrackSelected(i);
                    if (type == C.TRACK_TYPE_TEXT) { hasText = true; if (sel) textOn = true; }
                    groups.add(g); idx.add(i);
                    names.add((type == C.TRACK_TYPE_AUDIO ? "🔊 " : "💬 ") + trackName(g.getTrackFormat(i), i) + (sel ? "  ✓" : ""));
                }
            }
        }
        if (groups.isEmpty()) {
            Toast.makeText(this, "Chromecasten visar inga valbara ljud- eller textspår i den här strömmen", Toast.LENGTH_LONG).show();
            return;
        }
        final int textOffIndex = hasText ? names.size() : -1;
        if (hasText) { groups.add(null); idx.add(-1); names.add("💬 Text av" + (textOn ? "" : "  ✓")); }
        new AlertDialog.Builder(this)
            .setTitle("Ljud och text på TV:n")
            .setItems(names.toArray(new String[0]), (d, which) -> {
                if (castPlayer == null) return;
                TrackSelectionParameters.Builder b = castPlayer.getTrackSelectionParameters().buildUpon();
                if (which == textOffIndex) {
                    b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true);
                } else {
                    Tracks.Group g = groups.get(which);
                    b.setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), idx.get(which)));
                    if (g.getType() == C.TRACK_TYPE_TEXT) b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false);
                }
                castPlayer.setTrackSelectionParameters(b.build());
            })
            .setNegativeButton("Stäng", null)
            .show();
    }

    private String trackName(Format f, int i) {
        if (f.label != null && !f.label.isEmpty()) return f.label;
        if (f.language != null && !f.language.isEmpty() && !"und".equals(f.language)) {
            String n = Locale.forLanguageTag(f.language).getDisplayLanguage(new Locale("sv"));
            if (n != null && !n.isEmpty()) return n.substring(0, 1).toUpperCase(new Locale("sv")) + n.substring(1);
            return f.language;
        }
        return "Spår " + (i + 1);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void showLabel(String text) {
        if (text == null) return;
        String nr = urls != null && urls.size() > 1 ? (index + 1) + "  " : "";
        channelLabel.setText(nr + text);
        channelLabel.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideLabel);
        ui.postDelayed(hideLabel, 4000);
    }
    private final Runnable hideLabel = () -> channelLabel.setVisibility(View.GONE);

    // Byt kanal i live-listan
    private void zap(int d) {
        if (urls == null || urls.size() < 2 || player == null) return;
        index = (index + d + urls.size()) % urls.size();
        curUrl = urls.get(index); curTitle = titles.get(index);
        uaIndex = 0;
        resetRetry();
        if (active == player) { sources = sourcesFor(USER_AGENTS[0]); player.setMediaSource(sources.createMediaSource(itemFor(curUrl, curTitle))); }
        else active.setMediaItem(itemFor(curUrl, curTitle));
        active.prepare();
        active.setPlayWhenReady(true);
        showLabel(titles.get(index));
    }

    // Visa "Hoppa över intro" bara medan introt pågår (ca 5–90 s in i avsnittet)
    private static final long INTRO_START_MS = 5000, INTRO_END_MS = 90000;
    private boolean introSkipped = false;
    private void hideSkipBtn() {
        if (skipBtn.getVisibility() != View.VISIBLE) return;
        boolean hadFocus = skipBtn.hasFocus();
        skipBtn.setVisibility(View.GONE);
        if (hadFocus) view.requestFocus(); // TV: fjärrkontrollen ska inte tappa fokus
    }
    private final Runnable introCheck = new Runnable() {
        @Override public void run() {
            if (player == null || finished) return;
            long p = player.getCurrentPosition();
            boolean show = !introSkipped && p > INTRO_START_MS && p < INTRO_END_MS;
            if (show) skipBtn.setVisibility(View.VISIBLE); else hideSkipBtn();
            if (!introSkipped) ui.postDelayed(this, 500);
        }
    };

    // Fjärrkontroll: play/paus, CH+/−, och upp/ned när menyn är dold byter kanal
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (player == null) return super.onKeyDown(keyCode, event);
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || keyCode == KeyEvent.KEYCODE_SPACE) {
            active.setPlayWhenReady(!active.getPlayWhenReady());
            return true;
        }
        boolean live = urls != null && urls.size() > 1;
        if (live && (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_PAGE_UP)) { zap(-1); return true; }
        if (live && (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_PAGE_DOWN)) { zap(1); return true; }
        if (live && !view.isControllerFullyVisible()) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { zap(-1); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) { zap(1); return true; }
        }
        if (skipBtn.getVisibility() == View.VISIBLE && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !view.isControllerFullyVisible()) {
            skipBtn.requestFocus(); return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void done() {
        if (finished) return;
        // Användaren backade ut medan det stod och laddade: det räknas också som ett stopp
        if (player != null && active == player && !ended && error == null && player.getPlaybackState() != Player.STATE_READY) trouble = true;
        note("stängd");
        finished = true;
        Intent result = new Intent();
        Player p = active != null ? active : player;
        if (p != null) {
            long dur = p.getDuration();
            result.putExtra("positionMs", p.getCurrentPosition());
            result.putExtra("durationMs", dur == C.TIME_UNSET ? 0 : dur);
        }
        // Släpp anslutningen direkt. Androids onDestroy kan dröja flera sekunder, och då nekas nästa avsnitt.
        if (player != null && active == player) player.stop();
        result.putExtra("ended", ended);
        result.putExtra("index", index);
        if (error != null) result.putExtra("error", error);
        if (errorDetail != null) result.putExtra("errorDetail", errorDetail);
        if (liveError != null) result.putExtra("liveError", liveError);
        if (castError != null) result.putExtra("castError", castError);
        setResult(RESULT_OK, result);
        finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (player != null && !isFinishing() && active == player) {
            resumeOnStart = player.getPlayWhenReady();
            player.pause(); // castning fortsätter i bakgrunden
        }
    }

    // I bakgrunden: släpp anslutningen, annars tar appen upp en av leverantörens platser
    @Override
    protected void onStop() {
        super.onStop();
        if (player != null && !isFinishing() && active == player) {
            ui.removeCallbacks(retryNow); ui.removeCallbacks(stallWatch); ui.removeCallbacks(stableReset);
            player.stop();
        }
    }

    // Tillbaka igen: fortsätt spela (förut blev bilden stående på paus)
    @Override
    protected void onResume() {
        super.onResume();
        if (player == null || finished || active != player || !resumeOnStart) return;
        resumeOnStart = false;
        if (player.getPlaybackState() == Player.STATE_IDLE) reload();
        player.setPlayWhenReady(true);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        if (castPlayer != null) {
            castPlayer.setSessionAvailabilityListener(null);
            // CastPlayer.release() avslutar castningen – gör det bara om TV:n inte spelar något från oss
            if (active != castPlayer || !castPlayer.isCastSessionAvailable()) castPlayer.release();
            castPlayer = null;
        }
        if (player != null) { player.release(); player = null; }
    }
}
