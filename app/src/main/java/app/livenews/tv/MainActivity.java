package app.livenews.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.*;
import android.os.*;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import androidx.annotation.OptIn;
import androidx.media3.common.*;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.*;
import app.livenews.tv.Playlist.Channel;
import app.livenews.tv.Playlist.Link;
import java.util.*;

@OptIn(markerClass = UnstableApi.class)
public class MainActivity extends Activity {
  static final String UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36";
  static final int GROUND = 0xFF33274A, ROW = 0xFF43365F, BUTTON = 0xFF46395F, GROUP = 0xFF584D79, LIGHT = 0xFFF6F2EA, SOFT = 0xFFC8C0D2, ACCENT = 0xFFB9A3F5, LINE = 0xFF60536A, ROW_LINE = 0xFF5A4E61, TRACK = 0xFF6A5E74, INK = 0xFF1C1426, PALE = 0xFFF1ECFD;
  static final long START_LIMIT = 10_000, STALL_LIMIT = 12_000, STEADY = 60_000;
  enum Screen { WATCH, PICK, MENU, LINKS, FILTER, SEARCH, MOVE, FAIL, SETTINGS;
    boolean card() { return this == MENU || this == LINKS || this == FILTER || this == SEARCH; } }

  final Handler ui = new Handler(Looper.getMainLooper());
  Channels channels;
  Screen screen = Screen.WATCH;
  FrameLayout root;
  PlayerView video;
  LinearLayout info, picker, bar, tools, card, full;
  TextView listNote, status, clock, half, dayName, dayNumber, vpn;
  RecyclerView guideList, channelList, strip;
  /** On the Favorites page: channels with no listings, in a row at the top, then the ones with a guide. */
  List<Channel> tiles = new ArrayList<>(), guided = new ArrayList<>(), listed = new ArrayList<>();
  Logos logos;
  Plate infoPlate; Progress infoBar;
  TextView infoName, infoTime, infoLeft, nextWhen, nextTitle, nextHint;
  EditText address;
  TextView addNote;
  View addButton;

  Channel now;
  String group;
  List<Link> queue = new ArrayList<>();
  int at;
  ExoPlayer player;
  boolean started, retriedLive, asFile, okHeld, filling;
  long since, bufferingSince, playingSince;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    channels = new Channels(this); logos = new Logos(this);
    build();
    Channel last = channels.find(channels.prefs.getString("last", ""));
    if (last == null) last = channels.remembered(channels.prefs.getString("last", ""));
    if (last == null || channels.in("hidden", last)) last = channels.find("NBC News NOW");
    if (last == null) last = channels.built.get(0);
    group = channels.prefs.getString("view", "");
    if (!Arrays.asList(TABS).contains(group)) group = channels.set("favorites").isEmpty() ? Channels.NEWS : Channels.FAVORITES;
    now = last;
    splash(last.name);
    reload(null);
    refresh(false); loadGuide();
    offer(getIntent());
  }
  @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); offer(i); }
  /** A link sent to the app is only filled in; the viewer still has to press Add. */
  void offer(Intent i) {
    if (i == null || i.getData() == null) return;
    String u = i.getDataString();
    openSettings();
    address.setText(u);
    addNote.setText("Press Add to use this link.");
    addButton.requestFocus();
  }
  @Override protected void onStart() { super.onStart(); ui.removeCallbacks(tick); minuteShown = 0; ui.post(tick); if (channels.ready && channels.stale()) reload(null); tune(now, null); if (screen == Screen.SETTINGS) info.setVisibility(View.GONE); }
  @Override protected void onStop() { super.onStop(); ui.removeCallbacks(tick); stopPlayer(); }
  @Override protected void onDestroy() { if (check != null) check.stop(); if (session != null) session.release(); logos.stop(); super.onDestroy(); }

  // ---- Starting

  View splash;
  /** Up from the first moment until there is a picture, or something else to look at. */
  void splash(String name) {
    LinearLayout l = column(); l.setBackground(sky()); l.setGravity(Gravity.CENTER);
    TextView t = text("Live TV", 44, LIGHT, true); t.setGravity(Gravity.CENTER); l.addView(t);
    TextView n = text("Starting " + name, 22, SOFT, false); n.setGravity(Gravity.CENTER); n.setPadding(0, dp(8), 0, dp(24)); l.addView(n);
    ProgressBar b = new ProgressBar(this); b.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(ACCENT));
    l.addView(b, new LinearLayout.LayoutParams(dp(44), dp(44)));
    splash = l; root.addView(l, new FrameLayout.LayoutParams(-1, -1));
  }
  void unsplash() { if (splash != null) { root.removeView(splash); splash = null; } }

  int reloads;
  /** Reads the playlists again without holding anything up, then does that. */
  void reload(final Runnable then) {
    final int turn = ++reloads;
    new Thread(() -> {
      final Channels.Mine m = channels.readMine();
      ui.post(() -> {
        if (isDestroyed() || turn != reloads) return;
        channels.use(m); refreshNow();
        if (screen == Screen.PICK) refill();
        loadGuide();
        if (then != null) then.run();
      });
    }).start();
  }

  // ---- The TV guide

  int guideTurn; long guideTried;
  /** Shows the listings on the box, then fetches newer ones if they are due. */
  void loadGuide() {
    final int turn = ++guideTurn; guideTried = SystemClock.elapsedRealtime();
    final List<Channel> all = channels.all();
    new Thread(() -> {
      long had = channels.guideFile().lastModified();
      useGuide(channels.readGuide(all), turn);
      channels.fetchGuide();
      if (channels.guideFile().lastModified() != had) useGuide(channels.readGuide(all), turn);
    }).start();
  }
  void useGuide(final Guide g, final int turn) {
    if (g == null) return;
    ui.post(() -> {
      if (isDestroyed() || turn != guideTurn) return;
      channels.use(g);
      if (screen == Screen.PICK) refill();
      else if (info.getVisibility() == View.VISIBLE) fillInfo();
    });
  }
  int minuteShown;
  /** Keeps the clock, the times and the progress bars right. */
  final Runnable tick = new Runnable() { @Override public void run() {
    ui.postDelayed(this, 5000);
    if (minuteShown == Guide.minute() || small()) return;
    minuteShown = Guide.minute();
    setClock();
    if (picker.getVisibility() == View.VISIBLE) for (RecyclerView l : new RecyclerView[] {guideList, channelList})
      for (int i = 0; i < l.getChildCount(); i++) { RecyclerView.ViewHolder h = l.getChildViewHolder(l.getChildAt(i)); if (h instanceof Row) ((Row) h).fill(); }
    if (SystemClock.elapsedRealtime() - guideTried > 20 * 60_000L) loadGuide();
  } };
  String time(int minute) {
    boolean day = DateFormat.is24HourFormat(this);
    return new java.text.SimpleDateFormat(day ? "HH:mm" : "h:mm", Locale.US).format(new Date(minute * 60_000L));
  }
  void setClock() {
    Date d = new Date(); boolean day = DateFormat.is24HourFormat(this);
    clock.setText(time(Guide.minute()));
    half.setText(day ? "" : new java.text.SimpleDateFormat("a", Locale.US).format(d));
    dayName.setText(new java.text.SimpleDateFormat("EEE", Locale.US).format(d));
    dayNumber.setText(new java.text.SimpleDateFormat("d", Locale.US).format(d));
    boolean on = online(android.net.NetworkCapabilities.TRANSPORT_VPN);
    vpn.setBackground(on ? box(ACCENT, dp(5)) : ring(0, SOFT, 1, 5)); vpn.setTextColor(on ? INK : SOFT);
    ((View) vpn.getParent()).setContentDescription(on ? "VPN is on" : "VPN is off");
  }

  // ---- What the TV box is told, so that a launcher can offer the way back

  android.media.session.MediaSession session;
  void tell(boolean playing) {
    if (session == null) {
      if (!playing) return;
      session = new android.media.session.MediaSession(this, "Live TV");
      session.setSessionActivity(android.app.PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), android.app.PendingIntent.FLAG_IMMUTABLE));
      session.setCallback(new android.media.session.MediaSession.Callback() {
        @Override public void onPause() { onStop(); }
        @Override public void onStop() { if (small()) finish(); }
      });
      session.setActive(true);
    }
    session.setMetadata(new android.media.MediaMetadata.Builder().putString(android.media.MediaMetadata.METADATA_KEY_TITLE, now.name).build());
    session.setPlaybackState(new android.media.session.PlaybackState.Builder().setActions(android.media.session.PlaybackState.ACTION_PAUSE | android.media.session.PlaybackState.ACTION_STOP)
        .setState(playing ? android.media.session.PlaybackState.STATE_PLAYING : android.media.session.PlaybackState.STATE_STOPPED, 0, playing ? 1 : 0).build());
  }

  // ---- Corner window

  boolean small() { return Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode(); }
  /** Home was pressed: keep the video going in a corner. */
  @Override protected void onUserLeaveHint() {
    super.onUserLeaveHint();
    if (Build.VERSION.SDK_INT < 26 || player == null || !channels.prefs.getBoolean("corner", true)
        || !getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return;
    try { enterPictureInPictureMode(new android.app.PictureInPictureParams.Builder().setAspectRatio(new android.util.Rational(16, 9)).build()); }
    catch (RuntimeException e) { /* turned off for this app in the box's settings: it just stops */ }
  }
  @Override public void onPictureInPictureModeChanged(boolean in, android.content.res.Configuration c) {
    super.onPictureInPictureModeChanged(in, c);
    if (in) { show(Screen.WATCH); ui.removeCallbacks(hideInfo); info.setVisibility(View.GONE); if (started) status.setVisibility(View.GONE); }
    else if (player != null) watch();
  }

  // ---- Views

  int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
  static GradientDrawable box(int color, float r) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(r); return d; }
  GradientDrawable ring(int color, int line, float width, float r) { GradientDrawable d = box(color, dp(r)); d.setStroke(Math.max(1, dp(width)), line); return d; }
  static GradientDrawable sky() { return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xFF483C6E, 0xFF3E2E59, 0xFF342443, 0xFF1A141F}); }
  GradientDrawable glow(float r) {
    GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xFF5B4B86, 0xFF8472BC});
    d.setCornerRadius(dp(r)); d.setStroke(dp(2), ACCENT); return d;
  }
  StateListDrawable focusBox(int normal) { return focusBox(box(normal, dp(6)), 6); }
  StateListDrawable focusBox(android.graphics.drawable.Drawable normal, float r) {
    StateListDrawable s = new StateListDrawable();
    s.addState(new int[] {android.R.attr.state_focused}, glow(r));
    s.addState(new int[0], normal);
    return s;
  }
  TextView text(String s, float sp, int color, boolean bold) {
    TextView t = new TextView(this);
    t.setText(s); t.setTextSize(sp); t.setTextColor(color);
    t.setTypeface(Typeface.create(bold ? "sans-serif-condensed" : "sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
    return t;
  }
  LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
  TextView button(String s, int normal, final int color, Runnable go) {
    final TextView t = text(s, 18, color, false);
    t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    t.setPadding(dp(14), 0, dp(14), 0); t.setGravity(Gravity.CENTER_VERTICAL);
    t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END);
    t.setBackground(focusBox(normal)); t.setFocusable(true); t.setClickable(true);
    t.setOnClickListener(v -> go.run());
    t.setOnFocusChangeListener((v, has) -> t.setTextColor(has ? LIGHT : color));
    return t;
  }
  LinearLayout.LayoutParams row(int h, int gap) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(h)); p.bottomMargin = dp(gap); return p; }

  void build() {
    root = new FrameLayout(this); root.setBackgroundColor(Color.BLACK);
    video = new PlayerView(this); video.setUseController(false); video.setFocusable(false);
    video.setShutterBackgroundColor(Color.BLACK);
    root.addView(video, new FrameLayout.LayoutParams(-1, -1));

    status = text("", 18, LIGHT, false);
    status.setBackground(ring(0xF0332649, LINE, 0.5f, 8)); status.setPadding(dp(16), dp(10), dp(16), dp(10));
    FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
    sp.setMargins(0, dp(30), dp(36), 0);
    root.addView(status, sp); status.setVisibility(View.GONE);

    info = new LinearLayout(this); info.setGravity(Gravity.CENTER_VERTICAL);
    GradientDrawable ib = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0xFF433768, 0xFF2B2036});
    ib.setCornerRadius(dp(9)); ib.setStroke(1, LINE); info.setBackground(ib);
    infoPlate = new Plate(16);
    LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(110), dp(56)); pp.leftMargin = dp(16); info.addView(infoPlate, pp);
    LinearLayout names = column(); names.setPadding(dp(20), dp(13), dp(20), dp(13));
    infoName = small("", 21, LIGHT); infoName.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); names.addView(infoName);
    LinearLayout times = new LinearLayout(this);
    infoTime = small("", 14, SOFT); infoLeft = small("", 14, SOFT);
    times.addView(infoTime, new LinearLayout.LayoutParams(0, -2, 1)); times.addView(infoLeft); names.addView(times);
    infoBar = new Progress(); LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(3)); bp.topMargin = dp(5); names.addView(infoBar, bp);
    info.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    View il = new View(this); il.setBackgroundColor(LINE); info.addView(il, new LinearLayout.LayoutParams(1, dp(96)));
    LinearLayout next = column(); next.setPadding(dp(18), dp(12), dp(18), dp(12)); next.setGravity(Gravity.CENTER_VERTICAL);
    nextWhen = small("", 13, SOFT); nextTitle = small("", 15, LIGHT); nextHint = small("", 12, SOFT); nextHint.setPadding(0, dp(3), 0, 0);
    next.addView(nextWhen); next.addView(nextTitle); next.addView(nextHint);
    info.addView(next, new LinearLayout.LayoutParams(dp(250), -2));
    FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
    ip.setMargins(dp(24), 0, dp(24), dp(24));
    root.addView(info, ip); info.setVisibility(View.GONE);

    picker = column(); picker.setBackground(sky());
    buildBar();
    picker.addView(bar, new LinearLayout.LayoutParams(-1, dp(54)));
    View line = new View(this); line.setBackgroundColor(LINE); picker.addView(line, new LinearLayout.LayoutParams(-1, 1));
    tools = new LinearLayout(this); tools.setPadding(dp(14), dp(8), dp(14), dp(8));
    picker.addView(tools);
    listNote = text("", 18, SOFT, false); listNote.setPadding(dp(24), dp(20), dp(24), dp(10));
    picker.addView(listNote);
    guideList = rows(new Rows(true)); channelList = rows(new Rows(false));
    picker.addView(guideList, new LinearLayout.LayoutParams(-1, 0, 1));
    picker.addView(channelList, new LinearLayout.LayoutParams(-1, 0, 1));
    root.addView(picker, new FrameLayout.LayoutParams(-1, -1)); picker.setVisibility(View.GONE);

    card = column(); card.setBackground(ring(GROUND, ACCENT, 1, 9)); card.setPadding(dp(15), dp(15), dp(15), dp(15));
    FrameLayout.LayoutParams kp = new FrameLayout.LayoutParams(dp(420), -2, Gravity.CENTER);
    root.addView(card, kp); card.setVisibility(View.GONE);

    full = column(); full.setBackground(sky());
    root.addView(full, new FrameLayout.LayoutParams(-1, -1)); full.setVisibility(View.GONE);
    setContentView(root);
  }

  void show(Screen s) {
    if (s != Screen.WATCH) unsplash();
    screen = s;
    picker.setVisibility(s == Screen.PICK || s == Screen.MOVE || s.card() ? View.VISIBLE : View.GONE);
    card.setVisibility(s.card() ? View.VISIBLE : View.GONE);
    full.setVisibility(s == Screen.FAIL || s == Screen.SETTINGS ? View.VISIBLE : View.GONE);
    // Focus stays inside whatever is on top.
    picker.setDescendantFocusability(s == Screen.PICK || s == Screen.MOVE ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    if (s != Screen.WATCH) info.setVisibility(View.GONE);
  }

  // ---- The page of channels

  static final String[] TABS = {Channels.FAVORITES, Channels.NEWS, Channels.MINE, Channels.ALL, Channels.SEARCH};
  final Map<String, View> tabs = new HashMap<>();

  TextView small(String s, float size, int color) {
    TextView t = text(s, size, color, false); t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size);
    t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); return t;
  }
  TextView bold(String s, float size, int color) { TextView t = small(s, size, color); t.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD)); t.setIncludeFontPadding(false); return t; }
  View divider() { View v = new View(this); v.setBackgroundColor(LINE); return v; }
  void buildBar() {
    bar = new LinearLayout(this); bar.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout date = new LinearLayout(this); date.setGravity(Gravity.CENTER_VERTICAL); date.setPadding(dp(14), 0, 0, 0);
    LinearLayout chip = column(); chip.setGravity(Gravity.CENTER); chip.setBackground(ring(GROUP, 0xFF7A6D99, 1, 7));
    dayName = small("", 10, 0xFFC9B9F8); dayName.setIncludeFontPadding(false); dayNumber = bold("", 18, LIGHT);
    LinearLayout.LayoutParams mid = new LinearLayout.LayoutParams(-2, -2); mid.gravity = Gravity.CENTER_HORIZONTAL;
    chip.addView(dayName, mid); chip.addView(dayNumber, new LinearLayout.LayoutParams(mid));
    date.addView(chip, new LinearLayout.LayoutParams(dp(38), dp(37)));
    LinearLayout t = new LinearLayout(this); t.setBaselineAligned(true); t.setPadding(dp(11), 0, 0, 0);
    clock = bold("", 33, LIGHT); half = bold("", 13, SOFT); half.setPadding(dp(4), 0, 0, 0);
    t.addView(clock); t.addView(half); date.addView(t);
    bar.addView(date, new LinearLayout.LayoutParams(dp(158), -1)); bar.addView(divider(), new LinearLayout.LayoutParams(1, -1));
    int[] icons = {R.drawable.star, R.drawable.news, R.drawable.links, R.drawable.grid, R.drawable.search}, widths = {116, 92, 106, 128, 102};
    for (int i = 0; i < TABS.length; i++) {
      final String g = TABS[i];
      LinearLayout b = barButton(icons[i], g.equals(Channels.ALL) ? "All channels" : g, () -> { if (g.equals(Channels.SEARCH)) openSearch(); else focusTop(); });
      b.setOnFocusChangeListener((v, has) -> {
        if (has && !filling && screen == Screen.PICK && !g.equals(group) && !g.equals(Channels.SEARCH)) { group = g; fillChannels(); }
      });
      b.setOnKeyListener(this::downFromBar);
      tabs.put(g, b);
      bar.addView(b, new LinearLayout.LayoutParams(dp(widths[i]), -1)); bar.addView(divider(), new LinearLayout.LayoutParams(1, -1));
    }
    bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
    LinearLayout v = barButton(0, null, () -> open("android.settings.VPN_SETTINGS"));
    vpn = small("VPN", 11, INK); vpn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); vpn.setPadding(dp(5), dp(3), dp(5), dp(3)); v.addView(vpn);
    LinearLayout w = barButton(R.drawable.wifi, null, () -> open(android.provider.Settings.ACTION_WIFI_SETTINGS)); w.setContentDescription("Wi-Fi");
    LinearLayout s = barButton(R.drawable.settings, null, this::openSettings); s.setContentDescription("Settings");
    for (View x : new View[] {v, w, s}) {
      x.setOnKeyListener(this::downFromBar);
      bar.addView(divider(), new LinearLayout.LayoutParams(1, -1)); bar.addView(x, new LinearLayout.LayoutParams(dp(54), -1));
    }
  }
  LinearLayout barButton(int icon, String name, Runnable go) {
    LinearLayout b = new LinearLayout(this); b.setGravity(Gravity.CENTER); b.setId(View.generateViewId());
    if (icon != 0) { ImageView i = new ImageView(this); i.setImageResource(icon); b.addView(i, new LinearLayout.LayoutParams(dp(22), dp(22))); }
    if (name != null) { TextView t = small(name, 13, LIGHT); t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); t.setPadding(dp(7), 0, 0, 0); b.addView(t); }
    b.setBackground(focusBox(box(0, 0), 0)); b.setFocusable(true); b.setClickable(true); b.setOnClickListener(x -> go.run());
    return b;
  }
  boolean downFromBar(View v, int k, KeyEvent e) {
    if (k == KeyEvent.KEYCODE_DPAD_UP) return true;
    if (k != KeyEvent.KEYCODE_DPAD_DOWN) return false;
    if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
      if (tools.getVisibility() == View.VISIBLE && tools.getChildCount() > 0) tools.getChildAt(0).requestFocus(); else focusTop();
    }
    return true;
  }
  /** One of the box's own settings pages. */
  void open(String page) {
    try { startActivity(new Intent(page)); }
    catch (RuntimeException e) {
      try { startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS)); }
      catch (RuntimeException none) { Toast.makeText(this, "This box doesn’t let apps open that page.", Toast.LENGTH_LONG).show(); }
    }
  }
  RecyclerView rows(RecyclerView.Adapter<?> a) {
    RecyclerView l = new RecyclerView(this); l.setLayoutManager(new LinearLayoutManager(this)); l.setItemAnimator(null); l.setFocusable(false); l.setAdapter(a); return l;
  }

  void openPicker() {
    setClock(); fillChannels();  // while still hidden, so nothing takes focus early
    busy(true); show(Screen.PICK);
    focusChannel(now);
  }
  /** While the page changes, a passing focus must not land on a tab and switch pages. */
  void busy(boolean on) { filling = on; bar.setDescendantFocusability(on ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS); }

  /** What has focus on the page, so that it can be found again after a change. */
  Channel focused;
  /** Fills the page again without moving the viewer. */
  void refill() {
    View f = getCurrentFocus();
    boolean inBar = f != null && bar.hasFocus(), inTools = f != null && tools.hasFocus();
    Channel keep = focused;
    fillChannels();
    if (inBar) return;
    if (inTools && tools.getChildCount() > 0) tools.getChildAt(0).requestFocus();
    else focusChannel(keep);
  }
  void fillChannels() {
    for (Map.Entry<String, View> t : tabs.entrySet()) t.getValue().setBackground(focusBox(box(t.getKey().equals(group) ? 0x42B9A3F5 : 0, 0), 0));
    boolean favorites = group.equals(Channels.FAVORITES);
    listed = channels.visible(group);
    tiles = new ArrayList<>(); guided = new ArrayList<>();
    if (favorites) { for (Channel c : listed) (channels.listing(c) == null ? tiles : guided).add(c); }
    guideList.setVisibility(favorites ? View.VISIBLE : View.GONE);
    channelList.setVisibility(favorites ? View.GONE : View.VISIBLE);
    fillTools();
    boolean reading = !channels.ready && !(channels.playlists().isEmpty() && channels.files().isEmpty());
    String note = reading && (group.equals(Channels.MINE) || listed.isEmpty()) ? "Reading your playlist…"
        : !listed.isEmpty() ? "" : favorites ? "No favorites yet. Hold OK on a channel to add it."
        : group.equals(Channels.SEARCH) ? "No channel names match “" + channels.search + "”."
        : group.equals(Channels.MINE) && channels.mine.isEmpty() ? "Add a playlist in Settings, and its channels appear here." : "Every channel here is hidden. Settings can bring them back.";
    listNote.setText(note); listNote.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
    (favorites ? guideList : channelList).getAdapter().notifyDataSetChanged();
  }
  void fillTools() {
    boolean had = tools.hasFocus();
    if (had) busy(true);
    tools.removeAllViews();
    int now = 0;
    if (group.equals(Channels.NEWS)) {
      List<String> kinds = channels.newsGroups(); kinds.add(0, "");
      for (final String k : kinds) {
        if (k.equals(channels.news())) now = tools.getChildCount();
        tool(k.isEmpty() ? "All news" : k, k.equals(channels.news()), () -> { channels.prefs.edit().putString("newsGroup", k).apply(); fillChannels(); });
      }
    } else if (group.equals(Channels.MINE) && !channels.mine.isEmpty()) {
      String c = channels.category();
      tool((c.isEmpty() ? "All categories" : c) + "  ·  " + String.format(Locale.US, "%,d", listed.size()), false, this::openFilter);
    } else if (group.equals(Channels.SEARCH)) tool("“" + channels.search + "”  ·  " + String.format(Locale.US, "%,d", listed.size()), false, this::openSearch);
    tools.setVisibility(tools.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    if (had) { if (tools.getChildCount() > 0) tools.getChildAt(now).requestFocus(); busy(false); }
  }
  void tool(String name, boolean on, Runnable go) {
    TextView t = button(name, on ? GROUP : ROW, on ? ACCENT : LIGHT, go); t.setTextSize(15);
    t.setOnKeyListener((v, k, e) -> {
      if (k != KeyEvent.KEYCODE_DPAD_DOWN && k != KeyEvent.KEYCODE_DPAD_UP) return false;
      if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) { if (k == KeyEvent.KEYCODE_DPAD_UP) tabs.get(group).requestFocus(); else if (!listed.isEmpty()) focusRow(0); }
      return true;
    });
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(34)); p.rightMargin = dp(8); tools.addView(t, p);
  }

  /** A logo, or the channel's name until there is one. */
  class Plate extends FrameLayout {
    final TextView name; final ImageView logo; String url; final float corner;
    Plate(float size) {
      super(MainActivity.this); corner = size > 14 ? 7 : 5;
      name = new TextView(MainActivity.this); name.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD)); name.setGravity(Gravity.CENTER);
      name.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size); name.setMaxLines(size > 14 ? 3 : 2); name.setEllipsize(TextUtils.TruncateAt.END); name.setLineSpacing(0, 0.92f); name.setPadding(dp(4), 0, dp(4), 0);
      logo = new ImageView(MainActivity.this); logo.setScaleType(ImageView.ScaleType.FIT_CENTER); logo.setPadding(dp(6), dp(size > 14 ? 7 : 4), dp(6), dp(size > 14 ? 7 : 4));
      addView(name, new LayoutParams(-1, -1)); addView(logo, new LayoutParams(-1, -1));
    }
    void set(Channel c, Guide.Listing g) {
      name.setText(c.name); name.setVisibility(VISIBLE); name.setTextColor(INK); logo.setImageDrawable(null); setBackground(box(Logos.CREAM, dp(corner)));
      setContentDescription(c.name);
      final String own = c.logo, other = g == null ? "" : g.logo; url = c.name;
      if (!other.isEmpty() && own.isEmpty()) ask(c.name, other);
      else if (!own.isEmpty()) { if (!other.isEmpty()) ask(c.name, other); ask(c.name, own); }  // the playlist's own wins if both come
    }
    private void ask(final String who, final String from) {
      logos.get(from, l -> {
        if (!who.equals(url)) return;
        logo.setImageBitmap(l.picture); name.setVisibility(GONE); setBackground(box(l.plate, dp(corner)));
      });
    }
  }
  class Progress extends View {
    float done; boolean bright; final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    Progress() { super(MainActivity.this); }
    void set(Guide.Show s, int minute, boolean focus) { done = Math.max(0, Math.min(1, (minute - s.start) / (float) (s.end - s.start))); bright = focus; invalidate(); }
    @Override protected void onDraw(android.graphics.Canvas c) {
      float h = getHeight(), w = getWidth();
      paint.setColor(TRACK); c.drawRoundRect(0, 0, w, h, h / 2, h / 2, paint);
      paint.setColor(bright ? Color.WHITE : ACCENT); if (done > 0) c.drawRoundRect(0, 0, Math.max(h, w * done), h, h / 2, h / 2, paint);
    }
  }

  /** A channel across the whole screen: what's on now, and what comes next. */
  class Row extends RecyclerView.ViewHolder {
    final boolean inGuide; Channel c; int number;
    final TextView count = bold("", 18, LIGHT), title = small("", 14, LIGHT), when = small("", 11, SOFT), left = small("", 11, SOFT);
    final TextView[] at = {small("", 11, SOFT), small("", 11, SOFT)}, next = {small("", 12.5f, LIGHT), small("", 12.5f, LIGHT)};
    final Plate plate = new Plate(12); final Progress progress = new Progress();
    Row(boolean inGuide) {
      super(new LinearLayout(MainActivity.this)); this.inGuide = inGuide;
      final LinearLayout r = (LinearLayout) itemView; r.setGravity(Gravity.CENTER_VERTICAL); r.setId(View.generateViewId());
      r.setLayoutParams(new RecyclerView.LayoutParams(-1, dp(54)));
      count.setPadding(dp(14), 0, 0, 0); r.addView(count, new LinearLayout.LayoutParams(dp(48), -2));
      r.addView(plate, new LinearLayout.LayoutParams(dp(88), dp(38)));
      LinearLayout main = column(); main.setPadding(dp(14), 0, dp(16), 0);
      title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); main.addView(title);
      LinearLayout times = new LinearLayout(MainActivity.this); times.addView(when, new LinearLayout.LayoutParams(0, -2, 1)); times.addView(left); main.addView(times);
      LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(-1, dp(2)); pp.topMargin = dp(3); main.addView(progress, pp);
      r.addView(main, new LinearLayout.LayoutParams(0, -2, 348));
      for (int i = 0; i < 2; i++) {
        View line = new View(MainActivity.this); line.setBackgroundColor(ROW_LINE); r.addView(line, new LinearLayout.LayoutParams(1, -1));
        LinearLayout n = column(); n.setGravity(Gravity.CENTER_VERTICAL); n.setPadding(dp(14), 0, dp(10), 0); n.addView(at[i]); n.addView(next[i]);
        r.addView(n, new LinearLayout.LayoutParams(0, -1, 238));
      }
      r.setBackground(focusBox(new Underline(ROW_LINE), 0));
      r.setFocusable(true); r.setClickable(true);
      r.setOnFocusChangeListener((v, has) -> { if (has) focused = c; fill(); });
      r.setOnClickListener(v -> pick(c));
      r.setOnLongClickListener(v -> { openMenu(c); return true; });
      r.setOnKeyListener((v, k, e) -> {
        boolean press = e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0;
        if (k == KeyEvent.KEYCODE_DPAD_RIGHT) { if (press) toVideo(); return true; }
        if (k == KeyEvent.KEYCODE_DPAD_LEFT) return true;
        if (k == KeyEvent.KEYCODE_DPAD_UP && number == 1) { if (press) aboveRows(); return true; }  // a held key stops at the top
        return k == KeyEvent.KEYCODE_DPAD_DOWN && number == (Row.this.inGuide ? guided : listed).size();
      });
    }
    void set(Channel c, int number) { this.c = c; this.number = number; count.setText(String.valueOf(number)); plate.set(c, channels.listing(c)); fill(); }
    void fill() {
      if (c == null) return;
      boolean focus = itemView.isFocused(); int soft = focus ? PALE : SOFT, m = Guide.minute();
      Guide.Listing g = channels.listing(c);
      int i = g == null ? 0 : g.at(m);
      Guide.Show on = g == null ? null : g.show(i);
      if (on != null && on.start > m) { on = null; i--; }  // a gap before the next show
      count.setTextColor(c == now ? (focus ? Color.WHITE : ACCENT) : LIGHT);
      for (TextView t : new TextView[] {when, left, at[0], at[1]}) t.setTextColor(soft);
      if (inGuide || on != null) title.setText(on == null ? c.name : on.title); else title.setText(c.name);
      if (!inGuide && on != null) title.setText(c.name + "  ·  " + on.title);
      when.setText(on != null ? time(on.start) + " to " + time(on.end) : g != null ? "Nothing listed right now" : about(c));
      left.setText(on != null ? left(on, m) : c == now ? "Playing" : "");
      progress.setVisibility(on == null ? View.GONE : View.VISIBLE); if (on != null) progress.set(on, m, focus);
      for (int j = 0; j < 2; j++) {
        Guide.Show s = g == null ? null : g.show(i + 1 + j);
        at[j].setText(s == null ? "" : time(s.start)); next[j].setText(s == null ? "" : s.title);
      }
      itemView.setContentDescription(c.name + (on == null ? "" : ", " + on.title + ", until " + time(on.end)));
    }
  }
  /** A thin line along the bottom. Drawn here because an inset drawable would push the row's contents down. */
  static class Underline extends android.graphics.drawable.Drawable {
    final android.graphics.Paint paint = new android.graphics.Paint();
    Underline(int color) { paint.setColor(color); }
    @Override public void draw(android.graphics.Canvas c) { android.graphics.Rect b = getBounds(); c.drawRect(b.left, b.bottom - 1, b.right, b.bottom, paint); }
    @Override public void setAlpha(int a) { }
    @Override public void setColorFilter(android.graphics.ColorFilter f) { }
    @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
  }
  void pick(Channel c) { if (c != now || player == null) tune(c, null); else watch(); }
  void toVideo() { if (player == null) tune(now, null); else watch(); }
  void aboveRows() {
    if (group.equals(Channels.FAVORITES) && !tiles.isEmpty()) focusTile(tileAt);
    else if (tools.getVisibility() == View.VISIBLE) tools.getChildAt(0).requestFocus();
    else tabs.get(group).requestFocus();
  }

  /** Only the rows on screen exist, so a list of thousands stays quick. */
  class Rows extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    final boolean inGuide;
    Rows(boolean inGuide) { this.inGuide = inGuide; }
    @Override public int getItemCount() { return inGuide ? guided.size() + first() : listed.size(); }
    @Override public int getItemViewType(int i) { return inGuide && i < first() ? 1 : 0; }
    @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) { return type == 1 ? new Strip() : new Row(inGuide); }
    @Override public void onBindViewHolder(RecyclerView.ViewHolder h, int i) {
      if (h instanceof Strip) ((Strip) h).set();
      else { int at = inGuide ? i - first() : i; ((Row) h).set((inGuide ? guided : listed).get(at), at + 1); }
    }
  }
  /** 1 if the channel row is above the guide. */
  int first() { return tiles.isEmpty() ? 0 : 1; }

  int tileAt;
  /** The row of channels that have no listings. */
  class Strip extends RecyclerView.ViewHolder {
    final RecyclerView list; final View more;
    Strip() {
      super(new LinearLayout(MainActivity.this));
      LinearLayout r = (LinearLayout) itemView; r.setLayoutParams(new RecyclerView.LayoutParams(-1, dp(80)));
      r.setBackground(new Underline(LINE));
      list = new RecyclerView(MainActivity.this); list.setLayoutManager(new LinearLayoutManager(MainActivity.this, LinearLayoutManager.HORIZONTAL, false));
      list.setItemAnimator(null); list.setFocusable(false); list.setPadding(dp(8), dp(3), dp(8), 0); list.setClipToPadding(false); list.setAdapter(new Tiles());
      r.addView(list, new LinearLayout.LayoutParams(0, -1, 1));
      FrameLayout f = new FrameLayout(MainActivity.this); f.setBackgroundColor(0x17FFFFFF);
      ImageView i = new ImageView(MainActivity.this); i.setImageResource(R.drawable.more); f.addView(i, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(54), dp(80) - 1); r.addView(f, p); more = f;
      list.addOnScrollListener(new RecyclerView.OnScrollListener() { @Override public void onScrolled(RecyclerView v, int x, int y) { arrow(); } });
    }
    void arrow() { more.setVisibility(list.canScrollHorizontally(1) ? View.VISIBLE : View.INVISIBLE); }
    void set() {
      strip = list; list.getAdapter().notifyDataSetChanged();
      tileAt = Math.max(0, Math.min(tileAt, tiles.size() - 1));
      list.scrollToPosition(tileAt); list.post(this::arrow);
    }
  }
  class Tiles extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    @Override public int getItemCount() { return tiles.size(); }
    @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
      FrameLayout f = new FrameLayout(MainActivity.this); f.setPadding(dp(3), dp(3), dp(3), dp(3)); f.setId(View.generateViewId());
      f.setLayoutParams(new RecyclerView.LayoutParams(dp(106), dp(73)));
      f.addView(new Plate(16), new FrameLayout.LayoutParams(-1, -1));
      StateListDrawable s = new StateListDrawable(); s.addState(new int[] {android.R.attr.state_focused}, box(ACCENT, dp(9))); f.setBackground(s);
      f.setFocusable(true); f.setClickable(true);
      return new RecyclerView.ViewHolder(f) { };
    }
    @Override public void onBindViewHolder(RecyclerView.ViewHolder h, final int i) {
      final Channel c = tiles.get(i); final View v = h.itemView;
      ((Plate) ((FrameLayout) v).getChildAt(0)).set(c, null); v.setContentDescription(c.name);
      v.setOnFocusChangeListener((x, has) -> { if (has) { focused = c; tileAt = i; } });
      v.setOnClickListener(x -> pick(c));
      v.setOnLongClickListener(x -> { openMenu(c); return true; });
      v.setOnKeyListener((x, k, e) -> {
        boolean press = e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0;
        if (k == KeyEvent.KEYCODE_DPAD_UP) { if (press) tabs.get(group).requestFocus(); return true; }
        if (k == KeyEvent.KEYCODE_DPAD_DOWN) { if (press && !guided.isEmpty()) focusRow(0); return true; }
        return k == KeyEvent.KEYCODE_DPAD_LEFT && i == 0 || k == KeyEvent.KEYCODE_DPAD_RIGHT && i == tiles.size() - 1;
      });
    }
  }

  int focusing;
  void focusTop() { if (group.equals(Channels.FAVORITES) && !tiles.isEmpty()) focusTile(tileAt); else focusRow(0); }
  /** That channel on this page, or else the top of the page. */
  void focusChannel(Channel c) {
    if (group.equals(Channels.FAVORITES)) {
      int t = tiles.indexOf(c), g = guided.indexOf(c);
      if (t >= 0) focusTile(t); else if (guided.isEmpty()) focusTop(); else focusRow(Math.max(0, g));  // not the channel row: Back leaves the app from there
    } else focusRow(Math.max(0, listed.indexOf(c)));
  }
  void focusRow(int i) {
    boolean favorites = group.equals(Channels.FAVORITES);
    int size = (favorites ? guided : listed).size();
    if (size == 0) { focusing++; busy(false); if (tools.getVisibility() == View.VISIBLE) tools.getChildAt(0).requestFocus(); else tabs.get(group).requestFocus(); return; }
    RecyclerView l = favorites ? guideList : channelList; int at = i + (favorites ? first() : 0);
    // The channel row stays in view for the first few, and slides away further down.
    if (l.findViewHolderForAdapterPosition(at) == null || i == 0 || l.isLayoutRequested()) {
      if (i < 5) ((LinearLayoutManager) l.getLayoutManager()).scrollToPositionWithOffset(0, 0);
      else ((LinearLayoutManager) l.getLayoutManager()).scrollToPositionWithOffset(at, dp(162));
    }
    busy(true);
    settle(l, at, ++focusing, 20);
  }
  void focusTile(int i) {
    tileAt = Math.max(0, Math.min(i, tiles.size() - 1));
    ((LinearLayoutManager) guideList.getLayoutManager()).scrollToPositionWithOffset(0, 0);
    if (strip != null) strip.scrollToPosition(tileAt);
    busy(true);
    settle(null, tileAt, ++focusing, 20);
  }
  /** The row exists only after the next layout, so try until it does. */
  void settle(final RecyclerView l, final int at, final int turn, final int tries) {
    root.post(() -> {
      if (turn != focusing) return;
      RecyclerView in = l != null ? l : strip;
      boolean page = screen == Screen.PICK || screen == Screen.MOVE;
      boolean waiting = in == null || in.isLayoutRequested() || (l == null && guideList.isLayoutRequested());
      RecyclerView.ViewHolder h = page && !waiting ? in.findViewHolderForAdapterPosition(at) : null;
      if (h == null && page && tries > 0) { root.postDelayed(() -> { if (turn == focusing) settle(l, at, turn, tries - 1); }, 16); return; }
      if (h != null) h.itemView.requestFocus();
      busy(false);
      if (h == null && page && getCurrentFocus() == null) tabs.get(group).requestFocus();
    });
  }
  /** Back climbs the page before it leaves the app: the guide's top entry, then the channel row. */
  void backInPicker() {
    boolean favorites = group.equals(Channels.FAVORITES), inTiles = strip != null && strip.hasFocus();
    int row = (favorites ? guided : listed).indexOf(focused);
    if (bar.hasFocus()) { if (favorites) super.onBackPressed(); else home(); }
    else if (tools.hasFocus()) home();
    else if (inTiles && favorites) super.onBackPressed();
    else if (row > 0) focusRow(0);
    else if (!favorites) home();
    else if (!tiles.isEmpty()) focusTile(tileAt);
    else super.onBackPressed();
  }
  void home() { group = Channels.FAVORITES; fillChannels(); focusTop(); }

  // ---- Finding channels in My links

  void openFilter() {
    card.removeAllViews(); heading("Sort and categories"); menuFor = now;
    final TextView[] sort = new TextView[1];
    sort[0] = button("Sort: " + Channels.SORTS[channels.sort()], GROUP, LIGHT, () -> { channels.nextSort(); sort[0].setText("Sort: " + Channels.SORTS[channels.sort()]); });
    card.addView(sort[0], row(45, 8));
    ScrollView sc = new ScrollView(this); sc.setFocusable(false); sc.setVerticalScrollBarEnabled(false);
    LinearLayout list = column(); sc.addView(list);
    View focus = sort[0]; int n = 0;
    for (Map.Entry<String, Integer> e : channels.categories().entrySet()) {
      final String g = e.getKey(); boolean on = g.equalsIgnoreCase(channels.category());
      TextView t = button((g.isEmpty() ? "All categories" : g) + "   ·   " + String.format(Locale.US, "%,d", e.getValue()), BUTTON, on ? ACCENT : LIGHT,
          () -> { channels.setCategory(g); back(null); });
      if (!g.isEmpty()) t.setOnLongClickListener(v -> {
        Set<String> s = channels.set("hiddenCategories"); s.add(g);
        channels.prefs.edit().putStringSet("hiddenCategories", s).apply();
        if (g.equalsIgnoreCase(channels.category())) channels.setCategory("");
        openFilter();
        Toast.makeText(this, g + " is hidden. Settings can bring it back.", Toast.LENGTH_LONG).show();
        return true;
      });
      list.addView(t, row(45, 6)); n++;
      if (on) focus = t;
    }
    card.addView(sc, new LinearLayout.LayoutParams(-1, dp(Math.min(51 * n, 306))));
    TextView hint = text("Hold OK on a category to hide it.", 15, SOFT, false); hint.setPadding(dp(12), dp(8), 0, 0); card.addView(hint);
    show(Screen.FILTER); focus.requestFocus();
  }
  void openSearch() {
    card.removeAllViews(); heading("Search all channels"); menuFor = now;
    final EditText e = new EditText(this); field(e, "Channel name", InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH);
    e.setText(channels.search); e.setSelection(e.length());
    final Runnable go = () -> {
      channels.search = e.getText().toString().trim();
      if (!channels.search.isEmpty()) group = Channels.SEARCH; else if (group.equals(Channels.SEARCH)) group = Channels.ALL;
      ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(e.getWindowToken(), 0);
      back(null);
    };
    e.setOnEditorActionListener((v, action, k) -> {
      if (action != EditorInfo.IME_ACTION_SEARCH && action != EditorInfo.IME_ACTION_DONE) return false;
      go.run(); return true;
    });
    card.addView(e, row(45, 8));
    card.addView(button("Search", GROUP, LIGHT, go), row(45, 6));
    card.addView(button("Clear search", BUTTON, LIGHT, () -> { e.setText(""); go.run(); }), row(45, 0));
    // At the top, so the on-screen keyboard doesn't cover it.
    ((FrameLayout.LayoutParams) card.getLayoutParams()).gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
    ((FrameLayout.LayoutParams) card.getLayoutParams()).topMargin = dp(28);
    show(Screen.SEARCH); e.requestFocus();
    ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE)).showSoftInput(e, 0);
  }
  void field(EditText e, String hint, int type, int action) {
    e.setHint(hint); e.setTextSize(18); e.setSingleLine();
    e.setTextColor(LIGHT); e.setHintTextColor(0xFFA79BBB); e.setPadding(dp(14), 0, dp(14), 0);
    e.setInputType(type); e.setImeOptions(action);
    StateListDrawable bg = new StateListDrawable();
    GradientDrawable f = box(ROW, dp(6)); f.setStroke(dp(2), ACCENT);
    bg.addState(new int[] {android.R.attr.state_focused}, f); bg.addState(new int[0], box(ROW, dp(6)));
    e.setBackground(bg);
  }

  // ---- Options

  void heading(String s) {
    FrameLayout.LayoutParams at = (FrameLayout.LayoutParams) card.getLayoutParams(); at.gravity = Gravity.CENTER; at.topMargin = 0;
    TextView t = text(s, 24, LIGHT, true); t.setPadding(dp(12), 0, dp(12), dp(8)); t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); card.addView(t); }
  void openMenu(final Channel c) {
    if (screen != Screen.PICK && screen != Screen.LINKS) openPicker();
    card.removeAllViews(); heading(c.name);
    final boolean fav = channels.in("favorites", c), page = group.equals(Channels.FAVORITES) && fav;
    if (page) card.addView(button("Move " + (tiles.contains(c) ? "left or right" : "up or down"), BUTTON, LIGHT, () -> startMove(c)), row(45, 6));
    card.addView(button(fav ? "Remove from Favorites" : "Add to Favorites", BUTTON, LIGHT, () -> {
      List<Channel> l = page ? new ArrayList<>(tiles.contains(c) ? tiles : guided) : null; int i = page ? l.indexOf(c) : 0;
      channels.put("favorites", c, !fav);
      if (page) l.remove(c);
      back(!page ? c : l.isEmpty() ? null : l.get(Math.min(i, l.size() - 1)));
    }), row(45, 6));
    card.addView(button("Change link (" + c.links.size() + ")", BUTTON, LIGHT, () -> openLinks(c)), row(45, 6));
    card.addView(button("Hide this channel", BUTTON, LIGHT, () -> hide(c)), row(45, 6));
    if (page && !channels.favoriteOrder().isEmpty()) card.addView(button("Reset order to A to Z", BUTTON, LIGHT, () -> { channels.resetOrder(); back(c); }), row(45, 6));
    show(Screen.MENU); card.getChildAt(1).requestFocus();
    menuFor = c;
  }

  // ---- Moving a favorite

  Channel moving; boolean moveOk;
  void startMove(Channel c) {
    moving = c; moveOk = false;
    back(c); screen = Screen.MOVE;
    status.setText((tiles.contains(c) ? "◀ ▶" : "▲ ▼") + "  move " + c.name + ".  OK when done."); status.setVisibility(View.VISIBLE); status.bringToFront();
  }
  void move(int by) {
    List<Channel> l = tiles.contains(moving) ? tiles : guided;
    int i = l.indexOf(moving), to = i + by;
    if (i < 0 || to < 0 || to >= l.size()) return;
    channels.place(moving, l.get(to), by > 0);
    fillChannels(); focusChannel(moving);
  }
  void endMove() {
    Channel c = moving; moving = null;
    picker.bringToFront(); card.bringToFront(); full.bringToFront();
    status.setVisibility(player != null && !started ? View.VISIBLE : View.GONE);
    if (player != null && !started) status.setText("Loading " + now.name + "…");
    back(c);
  }
  Channel menuFor;
  void back(Channel c) { busy(true); show(Screen.PICK); fillChannels(); focusChannel(c); }
  void hide(final Channel c) {
    List<Channel> list = channels.visible(group);
    int i = list.indexOf(c);
    channels.put("hidden", c, true);
    list = channels.visible(group);
    Channel near = list.isEmpty() ? null : list.get(Math.max(0, Math.min(i, list.size() - 1)));
    if (c == now) {
      stopPlayer();
      if (near == null) for (Channel x : channels.all()) if (!channels.in("hidden", x)) { near = x; group = Channels.NEWS; break; }
      if (near != null) tune(near, null);
    }
    back(near);
    Toast.makeText(this, c.name + " is hidden. Settings can bring it back.", Toast.LENGTH_LONG).show();
  }
  void openLinks(final Channel c) {
    if (screen == Screen.FAIL || screen == Screen.WATCH) openPicker();
    card.removeAllViews(); heading(c.name + " links");
    ScrollView sc = new ScrollView(this); sc.setFocusable(false); sc.setVerticalScrollBarEnabled(false);
    LinearLayout list = column(); sc.addView(list);
    String chosen = channels.chosen(c);
    Link on = c == now && at < queue.size() ? queue.get(at) : null;
    View focus = null;
    for (final Link l : c.links) {
      String note = l == on && started ? "playing" : channels.failedLately(l) || channels.dead.contains(l.url) ? "didn’t work" : l.height > 0 ? l.height + "p" : "not tried";
      if (l.url.equals(chosen)) note += ", your pick";
      TextView t = button(l.name + "   ·   " + note, BUTTON, l == on ? ACCENT : LIGHT, () -> { channels.choose(c, l); tune(c, l); });
      list.addView(t, row(45, 6));
      if (focus == null || l == on) focus = t;
    }
    TextView none = button("None work, hide this channel", GROUND, ACCENT, () -> hide(c));
    list.addView(none, row(45, 0));
    card.addView(sc, new LinearLayout.LayoutParams(-1, dp(Math.min(51 * (c.links.size() + 1), 357))));
    menuFor = c;
    show(Screen.LINKS); if (focus != null) focus.requestFocus();
  }

  // ---- Settings

  void openSettings() {
    show(Screen.SETTINGS); full.removeAllViews(); full.setGravity(Gravity.TOP); full.setPadding(dp(36), dp(28), dp(36), dp(20));
    full.addView(text("Settings", 29, LIGHT, true));
    ScrollView sc = new ScrollView(this); sc.setFocusable(false); LinearLayout l = column(); sc.addView(l);
    l.setPadding(0, dp(10), 0, dp(10));

    section(l, "Add your own links", "Enter the address of an .m3u playlist or a single .m3u8 stream. Its channels appear under My links. You can also copy an .m3u file into this app’s folder on the box.");
    LinearLayout add = new LinearLayout(this); add.setGravity(Gravity.CENTER_VERTICAL);
    address = new EditText(this);
    field(address, "https://example.com/list.m3u", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, EditorInfo.IME_ACTION_DONE);
    address.setOnEditorActionListener((v, action, e) -> { if (action == EditorInfo.IME_ACTION_DONE) { addAddress(); return true; } return false; });
    add.addView(address, new LinearLayout.LayoutParams(0, dp(45), 1));
    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, dp(45)); bp.leftMargin = dp(10);
    addButton = button("Add", GROUP, LIGHT, this::addAddress); add.addView(addButton, bp);
    l.addView(add);
    addNote = text("", 16, ACCENT, false); addNote.setPadding(dp(2), dp(6), 0, dp(6)); l.addView(addNote);
    for (final String p : channels.playlists())
      item(l, p, "Remove", () -> { channels.removePlaylist(p); reload(() -> { if (screen == Screen.SETTINGS) openSettings(); }); });

    for (final java.io.File file : channels.files()) {
      int n = Channels.count(file);
      item(l, file.getName() + "   ·   " + (n == 0 ? "no channels found" : n + (n == 1 ? " channel" : " channels")), "Remove", () -> {
        if (!file.delete()) Toast.makeText(this, "Couldn’t remove that file.", Toast.LENGTH_LONG).show();
        reload(() -> { if (screen == Screen.SETTINGS) openSettings(); });
      });
    }

    if (!channels.mine.isEmpty()) {
      section(l, "Check My links", "Finds links that no longer work and hides channels with none left. Keep this app open while it runs; you can keep watching.");
      LinearLayout r = new LinearLayout(this);
      checkButton = button("", GROUP, LIGHT, this::toggleCheck); r.addView(checkButton, new LinearLayout.LayoutParams(-2, dp(45)));
      int gone = channels.goneCount();
      if (gone > 0 && check == null) {
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-2, dp(45)); sp.leftMargin = dp(10);
        r.addView(button(channels.showGone() ? "Hide them again" : "Show them anyway", GROUP, LIGHT, () -> {
          channels.prefs.edit().putBoolean("showGone", !channels.showGone()).apply(); openSettings(); checkButton.requestFocus();
        }), sp);
      }
      l.addView(r);
      checkNote = text("", 16, ACCENT, false); checkNote.setPadding(dp(2), dp(6), 0, 0); l.addView(checkNote);
      showCheck();
    }

    section(l, "Hidden channels", null);
    List<String> hidden = new ArrayList<>(channels.set("hidden")); Collections.sort(hidden);
    if (hidden.isEmpty()) l.addView(text("None. Hold OK on a channel to hide it.", 17, SOFT, false));
    for (final String n : hidden) item(l, n, "Show again", () -> {
      Set<String> s = channels.set("hidden"); s.remove(n);
      channels.prefs.edit().putStringSet("hidden", s).apply(); openSettings();
    });

    List<String> away = new ArrayList<>(channels.set("hiddenCategories")); Collections.sort(away);
    if (!away.isEmpty()) section(l, "Hidden categories", null);
    for (final String n : away) item(l, n, "Show again", () -> {
      Set<String> s = channels.set("hiddenCategories"); s.remove(n);
      channels.prefs.edit().putStringSet("hiddenCategories", s).apply(); openSettings();
    });

    section(l, "Channel links", "The app checks for a newer list each day.");
    LinearLayout two = new LinearLayout(this);
    two.addView(button("Update links now", GROUP, LIGHT, () -> refresh(true)), new LinearLayout.LayoutParams(-2, dp(45)));
    LinearLayout.LayoutParams q = new LinearLayout.LayoutParams(-2, dp(45)); q.leftMargin = dp(10);
    two.addView(button("Back to channels", GROUP, LIGHT, this::openPicker), q);
    l.addView(two);
    if (Build.VERSION.SDK_INT >= 26 && getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
      section(l, "When you press Home", null);
      final TextView[] b = new TextView[1];
      b[0] = button(channels.prefs.getBoolean("corner", true) ? "Keep playing in a corner" : "Stop playing", GROUP, LIGHT, () -> {
        boolean on = !channels.prefs.getBoolean("corner", true);
        channels.prefs.edit().putBoolean("corner", on).apply(); b[0].setText(on ? "Keep playing in a corner" : "Stop playing");
      });
      l.addView(b[0], new LinearLayout.LayoutParams(-2, dp(45)));
    }
    full.addView(sc, new LinearLayout.LayoutParams(-1, 0, 1));
    address.requestFocus();
  }
  LinkCheck check;
  TextView checkButton, checkNote;
  void toggleCheck() {
    if (check != null) { check.stop(); check = null; showCheck(); return; }
    if (!online()) { checkNote.setText("No internet connection."); return; }
    List<Link> all = new ArrayList<>();
    for (Channel c : channels.mine) all.addAll(c.links);
    final LinkCheck k = check = new LinkCheck(all, UA);
    new Thread(() -> {
      final Set<String> dead = k.run();
      ui.post(() -> {
        if (isDestroyed() || check != k) return;
        check = null;
        String say;
        if (dead == null) say = "";
        else if (!online() || k.good.get() == 0) say = "The connection dropped during the check, so nothing was changed.";
        else {
          channels.setDead(dead);
          int gone = channels.goneCount();
          say = String.format(Locale.US, "Checked %,d links: %,d work, %,d are gone%s. %,d channels had none left%s.", k.total, k.good.get(), dead.size(),
              k.unsure.get() > 0 ? String.format(Locale.US, ", %,d too slow to tell", k.unsure.get()) : "", gone, gone > 0 && !channels.showGone() ? " and are hidden" : "");
        }
        if (screen == Screen.SETTINGS) { boolean on = checkButton.isFocused(); openSettings(); if (on) checkButton.requestFocus(); checkNote.setText(say); }
        else if (!say.isEmpty() && !small()) Toast.makeText(this, say, Toast.LENGTH_LONG).show();
      });
    }).start();
    showCheck();
    ui.post(new Runnable() { @Override public void run() { if (check == k) { showCheck(); ui.postDelayed(this, 1000); } } });
  }
  void showCheck() {
    if (screen != Screen.SETTINGS || checkButton == null) return;
    LinkCheck k = check;
    checkButton.setText(k == null ? "Check links now" : "Stop");
    if (k != null) checkNote.setText(k.again ? String.format(Locale.US, "Trying %,d failed links once more: %,d done.", k.retrying, k.done.get())
        : String.format(Locale.US, "%,d of %,d checked, %,d work.", k.done.get(), k.total, k.good.get()));
    else {
      int gone = channels.goneCount(); long when = channels.prefs.getLong("linksChecked2", 0);
      checkNote.setText(when == 0 ? "" : "Last checked " + DateFormat.getMediumDateFormat(this).format(new Date(when))
          + String.format(Locale.US, ". %,d channels with no working links are %s.", gone, channels.showGone() ? "showing" : "hidden"));
    }
  }
  void section(LinearLayout l, String title, String body) {
    TextView t = text(title, 20, LIGHT, true); t.setPadding(0, dp(14), 0, dp(4)); l.addView(t);
    if (body != null) { TextView b = text(body, 16, SOFT, false); b.setPadding(0, 0, 0, dp(8)); l.addView(b); }
  }
  void item(LinearLayout l, String name, String action, Runnable go) {
    LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL); r.setBackground(box(ROW, dp(6))); r.setPadding(dp(14), 0, dp(6), 0);
    TextView t = text(name, 18, LIGHT, false); t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
    r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
    r.addView(button(action, GROUP, LIGHT, go), new LinearLayout.LayoutParams(-2, dp(39)));
    l.addView(r, row(51, 6));
  }
  void addAddress() {
    String typed = address.getText().toString().trim();
    if (typed.isEmpty()) { addNote.setText("Enter a link first."); return; }
    final String u = typed.matches("(?i)https?://.*") ? typed : "https://" + typed;
    ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(address.getWindowToken(), 0);
    addNote.setText("Checking the link…");
    new Thread(() -> {
      String text = null, why = null;
      try { text = Channels.fetch(u); } catch (Exception e) { why = e.getMessage(); }
      final String wrong = why;
      final int[] found = text == null ? new int[] {-1, 0, 0} : channels.keep(u, text);
      ui.post(() -> {
        if (isDestroyed()) return;
        int n = found[0];
        final String say = n > 0 ? String.format(Locale.US, "Added %,d %s", n, n == 1 ? "channel" : "channels")
            + (found[1] > n ? String.format(Locale.US, " with %,d links", found[1]) : "") + (found[2] > 0 ? String.format(Locale.US, ". Left out %,d YouTube or Twitch pages", found[2]) : "") + ". Find " + (n == 1 ? "it" : "them") + " under My links."
            : n == 0 ? "That link opened, but it isn’t an .m3u playlist or stream." : "Couldn’t open that link: " + wrong + ".";
        Runnable tell = () -> { if (screen == Screen.SETTINGS) { if (n > 0) openSettings(); addNote.setText(say); } else Toast.makeText(this, say, Toast.LENGTH_LONG).show(); };
        if (n > 0) { channels.addPlaylist(u); reload(tell); } else tell.run();
      });
    }).start();
  }
  /** After the list changes, point at the new copy of the current channel. */
  void refreshNow() {
    if (!channels.ready) return;
    Channel c = channels.find(now.name);
    if (c != null) now = c; else { now = channels.built.get(0); if (player != null) tune(now, null); }
  }
  void refresh(final boolean asked) {
    if (!asked && System.currentTimeMillis() - channels.prefs.getLong("checked", 0) < 20 * 3600_000L) return;
    if (asked) Toast.makeText(this, "Checking for new links…", Toast.LENGTH_SHORT).show();
    final List<String> own = channels.playlists();
    new Thread(() -> {
      String json = null; final Map<String, String> fresh = new HashMap<>();
      try { json = Channels.fetch(Channels.REMOTE); } catch (Exception e) { json = null; }
      for (String p : own) try { if (channels.keep(p, Channels.fetch(p))[0] > 0) fresh.put(p, p); } catch (Exception e) { /* keep the saved copy */ }
      final String got = json;
      ui.post(() -> {
        if (isDestroyed()) return;
        boolean newer = false, bad = got == null;
        try { newer = got != null && channels.take(got); } catch (Exception e) { bad = true; }
        final boolean reread = newer || !fresh.isEmpty();
        if (!bad) channels.prefs.edit().putLong("checked", System.currentTimeMillis()).apply();
        if (reread) reload(null);
        if (asked) Toast.makeText(this, bad ? "Couldn’t reach the link list. Try again later." : newer ? "Links updated." : "Links are already up to date.", Toast.LENGTH_LONG).show();
      });
    }).start();
  }

  // ---- Playing

  boolean online(int transport) {
    ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
    NetworkCapabilities c = cm.getNetworkCapabilities(cm.getActiveNetwork());
    return c != null && c.hasTransport(transport);
  }
  boolean online() {
    ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
    NetworkCapabilities c = cm.getNetworkCapabilities(cm.getActiveNetwork());
    return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
  }
  void watch() { show(Screen.WATCH); root.requestFocus(); showInfo(); }
  void showInfo() {
    if (screen != Screen.WATCH || now == null || small()) return;
    fillInfo();
    info.setVisibility(View.VISIBLE);
    ui.removeCallbacks(hideInfo); ui.postDelayed(hideInfo, 5000);
  }
  void fillInfo() {
    Guide.Listing g = channels.listing(now);
    int m = Guide.minute(), i = g == null ? 0 : g.at(m);
    Guide.Show on = g == null ? null : g.show(i), next = g == null ? null : g.show(i + 1);
    if (on != null && on.start > m) { next = on; on = null; }
    infoPlate.set(now, g);
    infoName.setText(on == null ? now.name : on.title);
    infoTime.setText(on == null ? about(now) : time(on.start) + " to " + time(on.end));
    infoLeft.setText(on == null ? "" : left(on, m));
    infoBar.setVisibility(on == null ? View.GONE : View.VISIBLE); if (on != null) infoBar.set(on, m, false);
    String open = group.equals(Channels.FAVORITES) ? "OK opens the guide" : "OK opens the channel list";
    List<Channel> l = inOrder(); int at = l.indexOf(now);
    if (next != null) { nextWhen.setText("Next at " + time(next.start)); nextTitle.setText(next.title); nextHint.setText(open); }
    else if (at >= 0 && l.size() > 1) { nextWhen.setText("▲  " + l.get((at + l.size() - 1) % l.size()).name); nextTitle.setText("▼  " + l.get((at + 1) % l.size()).name); nextHint.setText(open); }
    else { nextWhen.setText(""); nextTitle.setText(open); nextHint.setText(""); }
  }
  static String left(Guide.Show s, int m) { int n = s.end - m; return n < 60 ? n + " min" : n / 60 + " hr" + (n % 60 == 0 ? "" : " " + n % 60 + " min"); }
  String about(Channel c) { int h = c.group.equals(Channels.MINE) ? c.height() : 0; return c.about + (h > 0 ? (c.about.isEmpty() ? "" : " · ") + h + "p" : ""); }
  final Runnable hideInfo = () -> info.setVisibility(View.GONE);

  /** The channels as the page shows them, top to bottom. */
  List<Channel> inOrder() {
    List<Channel> l = channels.visible(group);
    if (!group.equals(Channels.FAVORITES)) return l;
    List<Channel> top = new ArrayList<>(), rest = new ArrayList<>();
    for (Channel c : l) (channels.listing(c) == null ? top : rest).add(c);
    top.addAll(rest); return top;
  }
  void step(int by) {
    List<Channel> l = inOrder();
    if (l.isEmpty()) return;
    int i = l.indexOf(now);
    tune(l.get(i < 0 ? 0 : (i + by + l.size()) % l.size()), null);
  }
  void tune(Channel c, Link first) {
    now = c; if (screen == Screen.MOVE) moving = null;
    channels.prefs.edit().putString("last", c.name).putString("view", group).apply();
    queue = channels.order(c);
    // The link the guide's times are for, unless the viewer picked one.
    if (first == null && channels.chosen(c) == null) first = channels.guideLink(c);
    if (first != null && queue.remove(first)) queue.add(0, first);
    at = 0;
    if (screen != Screen.SETTINGS) watch();
    play();
  }
  void play() { asFile = false; open(); }
  void open() {
    stopPlayer();
    if (at >= queue.size()) { fail(); return; }
    final Link l = queue.get(at);
    started = false; retriedLive = false; bufferingSince = 0; since = SystemClock.elapsedRealtime();
    status.setText(at == 0 ? "Loading " + now.name + "…" : "Trying link " + (at + 1) + " of " + queue.size() + "…");
    status.setVisibility(View.VISIBLE);
    Map<String, String> h = new HashMap<>(l.headers);
    String ua = h.containsKey("User-Agent") ? h.remove("User-Agent") : UA;
    DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory().setUserAgent(ua).setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(8000).setReadTimeoutMs(8000).setDefaultRequestProperties(h);
    final ExoPlayer p = new ExoPlayer.Builder(this).setMediaSourceFactory(new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http))).build();
    player = p;
    p.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true);
    // Captions only when the TV box has them turned on.
    android.view.accessibility.CaptioningManager cc = (android.view.accessibility.CaptioningManager) getSystemService(Context.CAPTIONING_SERVICE);
    p.setTrackSelectionParameters(p.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, cc == null || !cc.isEnabled()).build());
    p.addListener(new Player.Listener() {
      @Override public void onRenderedFirstFrame() {
        if (p != player || started) return;
        started = true; playingSince = SystemClock.elapsedRealtime(); unsplash(); channels.remember(now); tell(true);
        status.setVisibility(View.GONE); channels.worked(now, l);
      }
      @Override public void onPlayWhenReadyChanged(boolean play, int why) {  // another app started playing something
        if (p == player && !play && why == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS && small()) finish();
      }
      @Override public void onPlayerError(PlaybackException e) {
        if (p != player) return;
        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && !retriedLive) {
          retriedLive = true; p.seekToDefaultPosition(); p.prepare(); return;
        }
        // Many playlists give plain video streams with no file ending: not HLS after all, so let the player work it out.
        if (e.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED && !asFile && !started) { asFile = true; open(); return; }
        next();
      }
    });
    video.setPlayer(p);
    MediaItem.Builder m = new MediaItem.Builder().setUri(l.url);
    String path = l.url.replaceAll("[?#].*", "").toLowerCase(Locale.US);
    if (path.endsWith(".mpd")) m.setMimeType(MimeTypes.APPLICATION_MPD);
    else if (!asFile && !path.matches(".*\\.(ts|mp4|mkv|aac|mp3|flv)$")) m.setMimeType(MimeTypes.APPLICATION_M3U8);
    p.setMediaItem(m.build()); p.setPlayWhenReady(true); p.prepare();
    ui.postDelayed(watchdog, 500);
  }
  final Runnable watchdog = new Runnable() { @Override public void run() {
    if (player == null) return;
    long t = SystemClock.elapsedRealtime();
    int s = player.getPlaybackState();
    if (!started && t - since > START_LIMIT) { next(); return; }
    if (started) {
      if (s == Player.STATE_ENDED) { next(); return; }
      if (s != Player.STATE_BUFFERING) bufferingSince = 0;
      else if (bufferingSince == 0) bufferingSince = t;
      else if (t - bufferingSince > STALL_LIMIT) { next(); return; }
    }
    ui.postDelayed(this, 500);
  } };
  /** The current link failed: remember that and move on. */
  void next() {
    if (!online()) { stopPlayer(); fail(); return; }
    if (at < queue.size()) channels.failed(queue.get(at));
    // After a good long run, start over with every link rather than only the ones left.
    if (started && SystemClock.elapsedRealtime() - playingSince > STEADY) {
      Link bad = queue.get(at);
      queue = channels.order(now); queue.remove(bad); queue.add(bad); at = 0;
    } else at++;
    play();
  }
  void stopPlayer() {
    ui.removeCallbacks(watchdog);
    if (player != null) tell(false);
    if (player != null) { ExoPlayer p = player; player = null; video.setPlayer(null); p.release(); }
  }
  void fail() {
    status.setVisibility(View.GONE);
    if (small()) { Toast.makeText(this, now.name + " stopped playing", Toast.LENGTH_LONG).show(); finish(); return; }
    if (screen == Screen.SETTINGS) return;
    final Channel c = now; boolean net = online();
    full.removeAllViews(); full.setGravity(Gravity.CENTER_VERTICAL); full.setPadding(dp(132), 0, dp(60), 0);
    full.addView(text(c.name, 18, ACCENT, false));
    full.addView(text(net ? "This channel isn’t playing right now" : "No internet connection", 44, LIGHT, true));
    TextView t = text(!net ? "Check the TV box’s Wi-Fi, then try again."
        : (c.links.size() == 1 ? "Its only link didn’t work." : "None of its " + c.links.size() + " links worked.") + " If your VPN is on, try turning it off, because some channels only play in the U.S.", 19, SOFT, false);
    t.setPadding(0, dp(10), dp(60), dp(22)); full.addView(t);
    LinearLayout r = new LinearLayout(this);
    TextView first = net ? button("Next channel", GROUP, LIGHT, () -> { show(Screen.WATCH); step(1); }) : button("Try again", GROUP, LIGHT, () -> tune(c, null));
    r.addView(first, gap());
    if (net) { r.addView(button("Try again", GROUP, LIGHT, () -> tune(c, null)), gap()); r.addView(button("Change link", GROUP, LIGHT, () -> openLinks(c)), gap()); r.addView(button("Hide this channel", GROUP, LIGHT, () -> { openPicker(); hide(c); }), gap()); }
    full.addView(r);
    show(Screen.FAIL); first.requestFocus();
  }
  LinearLayout.LayoutParams gap() { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(48)); p.rightMargin = dp(10); return p; }

  // ---- Remote

  @Override public boolean dispatchKeyEvent(KeyEvent e) {
    int k = e.getKeyCode(); boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
    if (k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_CHANNEL_DOWN) {
      if (down && e.getRepeatCount() == 0 && (screen == Screen.WATCH || screen == Screen.FAIL)) { show(Screen.WATCH); step(k == KeyEvent.KEYCODE_CHANNEL_UP ? 1 : -1); }
      return true;
    }
    if (screen == Screen.MOVE) {
      switch (k) {
        case KeyEvent.KEYCODE_DPAD_UP: if (down && !tiles.contains(moving)) move(-1); return true;
        case KeyEvent.KEYCODE_DPAD_DOWN: if (down && !tiles.contains(moving)) move(1); return true;
        case KeyEvent.KEYCODE_DPAD_LEFT: if (down && tiles.contains(moving)) move(-1); return true;
        case KeyEvent.KEYCODE_DPAD_RIGHT: if (down && tiles.contains(moving)) move(1); return true;
        case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
          if (down && e.getRepeatCount() == 0) moveOk = true;
          else if (!down && moveOk) endMove();
          return true;
      }
    }
    if (screen == Screen.WATCH || okHeld) {
      switch (k) {
        case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
          if (down && e.getRepeatCount() == 0) okHeld = true;
          else if (down && e.isLongPress() && screen == Screen.WATCH) openMenu(now);
          else if (!down) { boolean held = okHeld; okHeld = false; if (held && screen == Screen.WATCH) openPicker(); }
          return true;
        case KeyEvent.KEYCODE_DPAD_UP: if (down && e.getRepeatCount() == 0) step(-1); return true;
        case KeyEvent.KEYCODE_DPAD_DOWN: if (down && e.getRepeatCount() == 0) step(1); return true;
        case KeyEvent.KEYCODE_DPAD_LEFT: case KeyEvent.KEYCODE_MENU: if (down) openPicker(); return true;
        case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_INFO: if (down) showInfo(); return true;
      }
    }
    return super.dispatchKeyEvent(e);
  }
  @Override public void onBackPressed() {
    switch (screen) {
      case MENU: case LINKS: case FILTER: case SEARCH: back(menuFor); break;
      case PICK: backInPicker(); break;
      case MOVE: endMove(); break;
      case SETTINGS: case FAIL: openPicker(); break;
      default: openPicker();
    }
  }
}
