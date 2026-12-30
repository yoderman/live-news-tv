package app.livenews.test;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.net.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.annotation.OptIn;
import androidx.media3.common.*;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Plays every link in turn, one at a time, and records which ones show moving video. */
@OptIn(markerClass = UnstableApi.class)
public class MainActivity extends Activity {
  static final long TIMEOUT = 12000, MUST_ADVANCE = 1500;
  static final String UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36";
  static class Link { String channel, url, kind, label; int n, of; Map<String, String> headers = new HashMap<>(); }

  final List<Link> links = new ArrayList<>();
  final Handler ui = new Handler(Looper.getMainLooper());
  JSONObject results = new JSONObject();
  String mode = "off";
  int at = -1;
  boolean testing, watching, frame;
  long started, firstPos;
  ExoPlayer player;
  PlayerView video;
  TextView title, detail;
  LinearLayout buttons;
  ListView list;
  Button offBtn, onBtn, resBtn;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    try { load(); } catch (Exception e) { throw new RuntimeException(e); }
    FrameLayout root = new FrameLayout(this);
    root.setBackgroundColor(Color.rgb(16, 26, 33));
    video = new PlayerView(this);
    video.setUseController(false);
    video.setFocusable(false);
    root.addView(video, new FrameLayout.LayoutParams(-1, -1));
    LinearLayout panel = new LinearLayout(this);
    panel.setOrientation(LinearLayout.VERTICAL);
    panel.setPadding(dp(36), dp(20), dp(36), dp(24));
    panel.setBackgroundColor(Color.argb(235, 16, 26, 33));
    title = text(26, Color.WHITE);
    detail = text(17, Color.rgb(213, 222, 228));
    buttons = new LinearLayout(this);
    buttons.setPadding(0, dp(12), 0, 0);
    offBtn = button("Test with VPN off", v -> start("off"));
    onBtn = button("Test with VPN on", v -> start("on"));
    resBtn = button("See results", v -> showResults());
    panel.addView(title); panel.addView(detail); panel.addView(buttons);
    root.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
    list = new ListView(this);
    list.setBackgroundColor(Color.rgb(16, 26, 33));
    list.setPadding(dp(36), dp(24), dp(36), dp(24));
    list.setClipToPadding(false);
    list.setVisibility(View.GONE);
    root.addView(list, new FrameLayout.LayoutParams(-1, -1));
    setContentView(root);
    home();
  }

  int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
  TextView text(int sp, int color) { TextView t = new TextView(this); t.setTextSize(sp); t.setTextColor(color); return t; }
  Button button(String s, View.OnClickListener l) {
    Button x = new Button(this); x.setText(s); x.setAllCaps(false); x.setTextSize(17); x.setOnClickListener(l);
    buttons.addView(x); return x;
  }

  void load() throws Exception {
    JSONArray a = new JSONArray(read(getAssets().open("channels.json")));
    for (int i = 0; i < a.length(); i++) {
      JSONObject c = a.getJSONObject(i);
      JSONArray ls = c.getJSONArray("links");
      for (int j = 0; j < ls.length(); j++) {
        JSONObject o = ls.getJSONObject(j);
        Link l = new Link();
        l.channel = c.getString("name"); l.url = o.getString("url"); l.kind = o.getString("kind");
        l.label = o.optString("source"); l.n = j + 1; l.of = ls.length();
        JSONObject h = o.optJSONObject("headers");
        if (h != null) for (Iterator<String> k = h.keys(); k.hasNext(); ) { String s = k.next(); l.headers.put(s, h.getString(s)); }
        links.add(l);
      }
    }
    if (file().exists()) try { results = new JSONObject(read(new FileInputStream(file()))); } catch (JSONException e) { results = new JSONObject(); }
  }
  static String read(InputStream in) throws IOException {
    ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
    while ((n = in.read(b)) > 0) o.write(b, 0, n);
    in.close(); return new String(o.toByteArray(), StandardCharsets.UTF_8);
  }
  File file() { return new File(getExternalFilesDir(null), "results.json"); }
  void save() {
    try (FileOutputStream o = new FileOutputStream(file())) { o.write(results.toString(1).getBytes(StandardCharsets.UTF_8)); }
    catch (Exception e) { detail.setText("Could not save results: " + e.getMessage()); }
  }

  boolean vpn() {
    ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
    NetworkCapabilities c = cm.getNetworkCapabilities(cm.getActiveNetwork());
    return c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
  }
  JSONObject result(Link l, String m) { JSONObject r = results.optJSONObject(l.url); return r == null ? null : r.optJSONObject(m); }
  int[] count(String m) {
    int done = 0, ok = 0;
    for (Link l : links) { JSONObject r = result(l, m); if (r != null) { done++; if (r.optBoolean("ok")) ok++; } }
    return new int[] {done, ok};
  }

  void home() {
    testing = false; watching = false; stopPlayer();
    list.setVisibility(View.GONE);
    buttons.setVisibility(View.VISIBLE);
    title.setText("News link test");
    int[] a = count("off"), b = count("on");
    detail.setText("VPN is " + (vpn() ? "ON" : "OFF") + " right now. Links: " + links.size()
        + "\nVPN off: " + a[0] + " tested, " + a[1] + " play.   VPN on: " + b[0] + " tested, " + b[1] + " play."
        + "\nA test can take up to an hour. Back pauses it, and starting again carries on.");
    (vpn() ? onBtn : offBtn).requestFocus();
  }

  void start(String m) {
    if (vpn() != m.equals("on")) { detail.setText("The VPN is " + (vpn() ? "on" : "off") + ". Turn it " + m + " first, then choose this again."); return; }
    int[] c = count(m);
    if (c[0] == links.size()) for (Link l : links) { JSONObject r = results.optJSONObject(l.url); if (r != null) r.remove(m); }
    mode = m; testing = true; at = -1;
    buttons.setVisibility(View.GONE);
    next();
  }
  void next() {
    stopPlayer();
    if (!testing) return;
    if (vpn() != mode.equals("on")) { home(); detail.setText("Paused because the VPN changed. Turn it " + mode + " and start again to carry on."); return; }
    do at++; while (at < links.size() && result(links.get(at), mode) != null);
    if (at >= links.size()) { save(); showResults(); return; }
    Link l = links.get(at);
    title.setText(l.channel + "  (link " + l.n + " of " + l.of + ")");
    int[] c = count(mode);
    detail.setText("Testing " + (at + 1) + " of " + links.size() + " with VPN " + mode + ".  " + c[1] + " play so far.\n" + l.kind + ", " + l.label);
    play(l);
    ui.postDelayed(tick, 250);
  }

  final Runnable tick = new Runnable() { @Override public void run() {
    if (!testing || player == null) return;
    long pos = player.getCurrentPosition();
    if (frame && player.isPlaying()) {
      if (firstPos < 0) firstPos = pos;
      if (pos - firstPos >= MUST_ADVANCE) { finish(true, ""); return; }
    }
    if (SystemClock.elapsedRealtime() - started > TIMEOUT) { finish(false, frame ? "stalled" : "timed out"); return; }
    ui.postDelayed(this, 250);
  } };

  void finish(boolean ok, String why) {
    if (!testing) return;
    ui.removeCallbacks(tick);
    Link l = links.get(at);
    try {
      JSONObject r = results.optJSONObject(l.url);
      if (r == null) { r = new JSONObject().put("channel", l.channel).put("kind", l.kind); results.put(l.url, r); }
      VideoSize v = player.getVideoSize();
      r.put(mode, new JSONObject().put("ok", ok).put("why", why).put("height", v.height)
          .put("ms", SystemClock.elapsedRealtime() - started).put("at", System.currentTimeMillis()));
    } catch (JSONException e) { throw new RuntimeException(e); }
    save();
    ui.post(this::next);
  }

  void play(Link l) {
    frame = false; firstPos = -1; started = SystemClock.elapsedRealtime();
    String ua = l.headers.containsKey("User-Agent") ? l.headers.get("User-Agent") : UA;
    Map<String, String> h = new HashMap<>(l.headers); h.remove("User-Agent");
    DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory().setUserAgent(ua)
        .setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(8000).setReadTimeoutMs(8000).setDefaultRequestProperties(h);
    player = new ExoPlayer.Builder(this).setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http))).build();
    final ExoPlayer mine = player;
    player.addListener(new Player.Listener() {
      @Override public void onRenderedFirstFrame() { if (mine == player) frame = true; }
      @Override public void onPlayerError(PlaybackException e) {
        if (mine != player) return;
        String why = e.getErrorCodeName();
        for (Throwable t = e; t != null; t = t.getCause())
          if (t instanceof HttpDataSource.InvalidResponseCodeException) why = "HTTP " + ((HttpDataSource.InvalidResponseCodeException) t).responseCode;
        if (testing) finish(false, why); else detail.setText("Doesn't play: " + why + ". Back returns to the results.");
      }
    });
    video.setPlayer(player);
    player.setVolume(testing ? 0f : 1f);
    player.setMediaItem(new MediaItem.Builder().setUri(l.url)
        .setMimeType(l.url.contains(".mpd") ? MimeTypes.APPLICATION_MPD : MimeTypes.APPLICATION_M3U8).build());
    player.setPlayWhenReady(true);
    player.prepare();
  }
  void stopPlayer() {
    ui.removeCallbacks(tick);
    if (player != null) { ExoPlayer p = player; player = null; video.setPlayer(null); p.release(); }
  }

  String word(Link l, String m) {
    JSONObject r = result(l, m);
    if (r == null) return "not tested";
    if (!r.optBoolean("ok")) return "no (" + r.optString("why") + ")";
    int h = r.optInt("height");
    return "plays" + (h > 0 ? " " + h + "p" : "");
  }
  void showResults() {
    testing = false; watching = false; stopPlayer();
    List<String> rows = new ArrayList<>();
    for (Link l : links) rows.add(l.channel + "  " + l.n + "/" + l.of + "   VPN off: " + word(l, "off") + "   VPN on: " + word(l, "on") + "\n" + l.kind + ", " + l.label);
    list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, rows));
    list.setOnItemClickListener((p, v, i, id) -> {
      watching = true; list.setVisibility(View.GONE); buttons.setVisibility(View.GONE);
      Link l = links.get(i); title.setText(l.channel + "  (link " + l.n + " of " + l.of + ")");
      detail.setText(l.kind + ", " + l.label + ". Back returns to the results."); at = i; play(l);
    });
    list.setVisibility(View.VISIBLE); list.requestFocus();
    if (at > 0 && at < links.size()) list.setSelection(at);
  }

  @Override public void onBackPressed() {
    if (watching) showResults();
    else if (testing || list.getVisibility() == View.VISIBLE) home();
    else super.onBackPressed();
  }
  @Override protected void onStop() { super.onStop(); if (testing || watching) home(); }
  @Override protected void onResume() { super.onResume(); if (!testing && !watching && list.getVisibility() != View.VISIBLE) home(); }
}
