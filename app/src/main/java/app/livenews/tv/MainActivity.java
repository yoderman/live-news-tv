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
  static final int GROUND = 0xFF101A21, ROW = 0xFF1A2831, BUTTON = 0xFF22333F, GROUP = 0xFF2C414F, LIGHT = 0xFFF3F6F8, SOFT = 0xFFC3CFD7, AMBER = 0xFFFFC45C;
  static final long START_LIMIT = 10_000, STALL_LIMIT = 12_000, STEADY = 60_000;
  enum Screen { WATCH, PICK, MENU, LINKS, FILTER, SEARCH, FAIL, SETTINGS;
    boolean card() { return this == MENU || this == LINKS || this == FILTER || this == SEARCH; } }

  final Handler ui = new Handler(Looper.getMainLooper());
  Channels channels;
  Screen screen = Screen.WATCH;
  FrameLayout root;
  PlayerView video;
  LinearLayout info, picker, groupCol, card, full;
  LinearLayout tools;
  TextView searchButton, filterButton, listNote;
  RecyclerView channelList;
  List<Channel> listed = new ArrayList<>();
  TextView infoName, infoAbout, infoNear, infoNumber, status, clock;
  EditText address;
  TextView addNote;
  View addButton;

  Channel now;
  String group;
  List<Link> queue = new ArrayList<>();
  int at;
  ExoPlayer player;
  boolean started, retriedLive, asFile, okHeld, listFromBack, filling;
  long since, bufferingSince, playingSince;

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    channels = new Channels(this);
    build();
    Channel last = channels.find(channels.prefs.getString("last", ""));
    if (last == null) last = channels.remembered(channels.prefs.getString("last", ""));
    if (last == null || channels.in("hidden", last)) last = channels.find("NBC News NOW");
    if (last == null) last = channels.built.get(0);
    group = channels.prefs.getString("view", Channels.ALL);
    if (last.group.equals(Channels.MINE)) group = Channels.MINE;
    else if (!channels.visible(group).contains(last)) group = Channels.ALL;
    now = last;
    splash(last.name);
    reload(null);
    refresh(false);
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
  @Override protected void onStart() { super.onStart(); if (channels.ready && channels.stale()) reload(null); tune(now, null); if (screen == Screen.SETTINGS) info.setVisibility(View.GONE); }
  @Override protected void onStop() { super.onStop(); stopPlayer(); }
  @Override protected void onDestroy() { if (check != null) check.stop(); if (session != null) session.release(); super.onDestroy(); }

  // ---- Starting

  View splash;
  /** Up from the first moment until there is a picture, or something else to look at. */
  void splash(String name) {
    LinearLayout l = column(); l.setBackgroundColor(GROUND); l.setGravity(Gravity.CENTER);
    TextView t = text("Live News", 44, LIGHT, true); t.setGravity(Gravity.CENTER); l.addView(t);
    TextView n = text("Starting " + name, 22, SOFT, false); n.setGravity(Gravity.CENTER); n.setPadding(0, dp(8), 0, dp(24)); l.addView(n);
    ProgressBar b = new ProgressBar(this); b.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(AMBER));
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
        if (screen == Screen.PICK) { fillGroups(); markGroups(); if (group.equals(Channels.MINE)) { boolean had = channelList.hasFocus() || tools.hasFocus(); fillChannels(); if (had || getCurrentFocus() == null) focusChannel(now); } }
        if (then != null) then.run();
      });
    }).start();
  }

  // ---- What the TV box is told, so that a launcher can offer the way back

  android.media.session.MediaSession session;
  void tell(boolean playing) {
    if (session == null) {
      if (!playing) return;
      session = new android.media.session.MediaSession(this, "Live News");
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
  StateListDrawable focusBox(int normal) {
    StateListDrawable s = new StateListDrawable();
    s.addState(new int[] {android.R.attr.state_focused}, box(LIGHT, dp(6)));
    s.addState(new int[0], box(normal, dp(6)));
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
    t.setOnFocusChangeListener((v, has) -> t.setTextColor(has ? GROUND : color));
    return t;
  }
  LinearLayout.LayoutParams row(int h, int gap) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(h)); p.bottomMargin = dp(gap); return p; }

  void build() {
    root = new FrameLayout(this); root.setBackgroundColor(Color.BLACK);
    video = new PlayerView(this); video.setUseController(false); video.setFocusable(false);
    video.setShutterBackgroundColor(Color.BLACK);
    root.addView(video, new FrameLayout.LayoutParams(-1, -1));

    status = text("", 18, LIGHT, false);
    status.setBackground(box(0xE6101A21, dp(8))); status.setPadding(dp(16), dp(10), dp(16), dp(10));
    FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
    sp.setMargins(0, dp(30), dp(36), 0);
    root.addView(status, sp); status.setVisibility(View.GONE);

    info = new LinearLayout(this); info.setGravity(Gravity.CENTER_VERTICAL);
    info.setBackground(box(GROUND, dp(9))); info.setPadding(dp(21), dp(16), dp(21), dp(16));
    infoNumber = text("", 50, AMBER, true); infoNumber.setPadding(0, 0, dp(20), 0);
    LinearLayout names = column();
    infoName = text("", 32, LIGHT, true); infoName.setSingleLine(); infoName.setEllipsize(TextUtils.TruncateAt.END);
    infoAbout = text("", 16, 0xFFD5DEE4, false);
    names.addView(infoName); names.addView(infoAbout);
    infoNear = text("", 16, 0xFFD5DEE4, false); infoNear.setPadding(dp(20), 0, 0, 0);
    info.addView(infoNumber); info.addView(names, new LinearLayout.LayoutParams(0, -2, 1)); info.addView(infoNear);
    FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
    ip.setMargins(dp(36), 0, dp(36), dp(30));
    root.addView(info, ip); info.setVisibility(View.GONE);

    picker = column(); picker.setBackgroundColor(GROUND); picker.setPadding(dp(36), dp(28), dp(21), dp(24));
    LinearLayout top = new LinearLayout(this);
    top.addView(text("Live news", 29, LIGHT, true), new LinearLayout.LayoutParams(0, -2, 1));
    clock = text("", 17, 0xFFB4C2CC, false); top.addView(clock);
    picker.addView(top);
    LinearLayout cols = new LinearLayout(this); cols.setPadding(0, dp(12), 0, dp(10));
    groupCol = column();
    channelList = new RecyclerView(this); channelList.setLayoutManager(new LinearLayoutManager(this)); channelList.setItemAnimator(null);
    channelList.setFocusable(false); channelList.setAdapter(new Rows());
    tools = new LinearLayout(this);
    searchButton = button("", GROUP, LIGHT, this::openSearch); searchButton.setId(View.generateViewId());
    filterButton = button("", GROUP, LIGHT, this::openFilter); filterButton.setId(View.generateViewId());
    for (TextView t : new TextView[] {searchButton, filterButton}) t.setNextFocusUpId(t.getId());
    filterButton.setNextFocusRightId(filterButton.getId());
    tools.addView(searchButton, new LinearLayout.LayoutParams(dp(94), dp(39)));
    LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, dp(39), 1); fp.leftMargin = dp(6); tools.addView(filterButton, fp);
    listNote = text("", 18, SOFT, false); listNote.setPadding(dp(6), dp(8), 0, 0);
    LinearLayout right = column();
    LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2); tp.bottomMargin = dp(8);
    right.addView(tools, tp); right.addView(listNote); right.addView(channelList, new LinearLayout.LayoutParams(-1, 0, 1));
    cols.addView(groupCol, new LinearLayout.LayoutParams(dp(122), -1));
    LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, -1, 1); cp.leftMargin = dp(12);
    cols.addView(right, cp);
    picker.addView(cols, new LinearLayout.LayoutParams(-1, 0, 1));
    picker.addView(text("OK plays. Hold OK for options. Right returns to the video.", 15, 0xFFB4C2CC, false));
    root.addView(picker, new FrameLayout.LayoutParams(dp(480), -1)); picker.setVisibility(View.GONE);

    card = column(); card.setBackground(box(GROUND, dp(9))); card.setPadding(dp(15), dp(15), dp(15), dp(15));
    FrameLayout.LayoutParams kp = new FrameLayout.LayoutParams(dp(420), -2, Gravity.CENTER_VERTICAL); kp.leftMargin = dp(496);
    root.addView(card, kp); card.setVisibility(View.GONE);

    full = column(); full.setBackgroundColor(GROUND);
    root.addView(full, new FrameLayout.LayoutParams(-1, -1)); full.setVisibility(View.GONE);
    setContentView(root);
  }

  void show(Screen s) {
    if (s != Screen.WATCH) unsplash();
    screen = s;
    picker.setVisibility(s == Screen.PICK || s.card() ? View.VISIBLE : View.GONE);
    card.setVisibility(s.card() ? View.VISIBLE : View.GONE);
    full.setVisibility(s == Screen.FAIL || s == Screen.SETTINGS ? View.VISIBLE : View.GONE);
    // Focus stays inside whatever is on top.
    picker.setDescendantFocusability(s == Screen.PICK ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
    if (s != Screen.WATCH) info.setVisibility(View.GONE);
  }

  // ---- Picker

  void openPicker() {
    listFromBack = false;
    if (now != null && !channels.visible(group).contains(now) && !(group.equals(Channels.MINE) && now.group.equals(Channels.MINE)))
      group = now.group.equals(Channels.MINE) ? Channels.MINE : Channels.ALL;
    clock.setText(DateFormat.getTimeFormat(this).format(new Date()));
    fillGroups(); fillChannels();  // while still hidden, so nothing takes focus early
    filling = true; show(Screen.PICK); filling = false;
    focusChannel(now);
  }
  void fillGroups() {
    filling = true;  // building the column must not let a passing focus switch groups
    groupCol.removeAllViews();
    for (final String g : channels.groups()) {
      TextView t = button(g, g.equals(group) ? GROUP : GROUND, g.equals(group) ? LIGHT : SOFT, () -> focusChannel(null));
      t.setTag(g); t.setId(View.generateViewId());
      final View.OnFocusChangeListener paint = t.getOnFocusChangeListener();
      t.setOnFocusChangeListener((v, has) -> {
        paint.onFocusChange(v, has);
        if (has && !filling && screen == Screen.PICK && !g.equals(group)) { group = g; markGroups(); fillChannels(); }
      });
      groupCol.addView(t, row(39, 4));
    }
    TextView s = button("Settings", GROUND, SOFT, this::openSettings);
    LinearLayout.LayoutParams p = row(39, 0); p.topMargin = dp(12);
    groupCol.addView(s, p);
    filling = false;
  }
  void markGroups() {
    for (int i = 0; i < groupCol.getChildCount(); i++) {
      TextView t = (TextView) groupCol.getChildAt(i);
      boolean on = group.equals(t.getTag());
      t.setBackground(focusBox(on ? GROUP : GROUND));
    }
  }
  View groupView() { return groupCol.findViewWithTag(group); }
  void fillChannels() {
    listed = channels.visible(group);
    boolean mine = group.equals(Channels.MINE);
    tools.setVisibility(mine ? View.VISIBLE : View.GONE);
    searchButton.setText(channels.search.isEmpty() ? "Search" : "“" + channels.search + "”");
    String category = channels.search.isEmpty() ? channels.category() : "";
    filterButton.setText((category.isEmpty() ? "All" : category) + "  ·  " + String.format(Locale.US, "%,d", listed.size()));
    listNote.setVisibility(listed.isEmpty() ? View.VISIBLE : View.GONE);
    listNote.setText(mine && !channels.ready ? "Reading your playlist…" : group.equals(Channels.FAVORITES) ? "No favorites yet. Hold OK on a channel to add it."
        : mine && !channels.search.isEmpty() ? "No channel names match that search." : "Every channel here is hidden. Settings can bring them back.");
    View g = groupView();
    if (g != null) searchButton.setNextFocusLeftId(g.getId());
    channelList.getAdapter().notifyDataSetChanged();
    channelList.scrollToPosition(0);
  }
  /** Only the rows on screen exist, so a list of thousands stays quick. */
  class Rows extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    @Override public int getItemCount() { return listed.size(); }
    @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int type) {
      TextView t = button("", ROW, LIGHT, () -> { }); t.setId(View.generateViewId());
      RecyclerView.LayoutParams p = new RecyclerView.LayoutParams(-1, dp(45)); p.bottomMargin = dp(5); t.setLayoutParams(p);
      return new RecyclerView.ViewHolder(t) { };
    }
    @Override public void onBindViewHolder(RecyclerView.ViewHolder h, int i) {
      final Channel c = listed.get(i); final TextView t = (TextView) h.itemView;
      final int color = c == now ? AMBER : LIGHT, height = c.group.equals(Channels.MINE) ? c.height() : 0;
      t.setText((i + 1) + "   " + c.name + (height > 0 ? "  ·  " + height + "p" : "") + (c == now ? "   ▶" : ""));
      t.setTextColor(t.isFocused() ? GROUND : color);
      t.setOnFocusChangeListener((v, has) -> t.setTextColor(has ? GROUND : color));
      t.setOnClickListener(v -> { if (c != now || player == null) tune(c, null); else watch(); });
      t.setOnLongClickListener(v -> { openMenu(c); return true; });
      View g = groupView();
      t.setNextFocusLeftId(g == null ? View.NO_ID : g.getId());
      t.setNextFocusUpId(i > 0 ? View.NO_ID : group.equals(Channels.MINE) ? searchButton.getId() : t.getId());
      t.setNextFocusDownId(i == listed.size() - 1 ? t.getId() : View.NO_ID);
      t.setOnKeyListener((v, k, e) -> {
        if (k != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) { if (player == null) tune(now, null); else watch(); }
        return true;
      });
    }
  }
  int focusing;
  void focusChannel(final Channel c) {
    if (listed.isEmpty()) {
      View v = group.equals(Channels.MINE) ? searchButton : groupView();
      if (v != null) v.requestFocus();
      return;
    }
    int at = Math.max(0, listed.indexOf(c));
    ((LinearLayoutManager) channelList.getLayoutManager()).scrollToPositionWithOffset(at, at < 3 ? at * dp(50) : dp(100));
    filling = true;  // the row exists only after the next layout; until then a stray focus must not switch groups
    focusRow(at, ++focusing, 5);
  }
  void focusRow(int at, int turn, int tries) {
    channelList.post(() -> {
      if (turn != focusing) return;
      RecyclerView.ViewHolder h = screen == Screen.PICK ? channelList.findViewHolderForAdapterPosition(at) : null;
      if (h == null && screen == Screen.PICK && tries > 0) { focusRow(at, turn, tries - 1); return; }
      if (h != null) h.itemView.requestFocus();
      filling = false;
    });
  }

  // ---- Finding channels in My links

  void openFilter() {
    card.removeAllViews(); heading("Sort and categories"); menuFor = now;
    final TextView[] sort = new TextView[1];
    sort[0] = button("Sort: " + Channels.SORTS[channels.sort()], GROUP, LIGHT, () -> { channels.nextSort(); sort[0].setText("Sort: " + Channels.SORTS[channels.sort()]); fillChannels(); });
    card.addView(sort[0], row(45, 8));
    ScrollView sc = new ScrollView(this); sc.setFocusable(false); sc.setVerticalScrollBarEnabled(false);
    LinearLayout list = column(); sc.addView(list);
    View focus = sort[0]; int n = 0;
    for (Map.Entry<String, Integer> e : channels.categories().entrySet()) {
      final String g = e.getKey(); boolean on = channels.search.isEmpty() && g.equalsIgnoreCase(channels.category());
      TextView t = button((g.isEmpty() ? "All categories" : g) + "   ·   " + String.format(Locale.US, "%,d", e.getValue()), BUTTON, on ? AMBER : LIGHT,
          () -> { channels.setCategory(g); channels.search = ""; back(null); });
      if (!g.isEmpty()) t.setOnLongClickListener(v -> {
        Set<String> s = channels.set("hiddenCategories"); s.add(g);
        channels.prefs.edit().putStringSet("hiddenCategories", s).apply();
        if (g.equalsIgnoreCase(channels.category())) channels.setCategory("");
        fillChannels(); openFilter();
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
    card.removeAllViews(); heading("Search My links"); menuFor = now;
    final EditText e = new EditText(this); field(e, "Channel name", InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH);
    e.setText(channels.search); e.setSelection(e.length());
    final Runnable go = () -> {
      channels.search = e.getText().toString().trim();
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
    ((FrameLayout.LayoutParams) card.getLayoutParams()).gravity = Gravity.TOP;
    ((FrameLayout.LayoutParams) card.getLayoutParams()).topMargin = dp(28);
    show(Screen.SEARCH); e.requestFocus();
    ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE)).showSoftInput(e, 0);
  }
  void field(EditText e, String hint, int type, int action) {
    e.setHint(hint); e.setTextSize(18); e.setSingleLine();
    e.setTextColor(LIGHT); e.setHintTextColor(0xFF8FA1AD); e.setPadding(dp(14), 0, dp(14), 0);
    e.setInputType(type); e.setImeOptions(action);
    StateListDrawable bg = new StateListDrawable();
    GradientDrawable f = box(ROW, dp(6)); f.setStroke(dp(2), AMBER);
    bg.addState(new int[] {android.R.attr.state_focused}, f); bg.addState(new int[0], box(ROW, dp(6)));
    e.setBackground(bg);
  }

  // ---- Options

  void heading(String s) {
    FrameLayout.LayoutParams at = (FrameLayout.LayoutParams) card.getLayoutParams(); at.gravity = Gravity.CENTER_VERTICAL; at.topMargin = 0;
    TextView t = text(s, 24, LIGHT, true); t.setPadding(dp(12), 0, dp(12), dp(8)); t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); card.addView(t); }
  void openMenu(final Channel c) {
    if (screen != Screen.PICK && screen != Screen.LINKS) { openPicker(); }
    card.removeAllViews(); heading(c.name);
    final boolean fav = channels.in("favorites", c);
    TextView first = button("Change link (" + c.links.size() + ")", BUTTON, LIGHT, () -> openLinks(c));
    card.addView(first, row(45, 6));
    card.addView(button("Hide this channel", BUTTON, LIGHT, () -> hide(c)), row(45, 6));
    card.addView(button(fav ? "Remove from Favorites" : "Add to Favorites", BUTTON, LIGHT, () -> { channels.put("favorites", c, !fav); back(c); }), row(45, 6));
    card.addView(button("Cancel", BUTTON, LIGHT, () -> back(c)), row(45, 0));
    show(Screen.MENU); first.requestFocus();
    menuFor = c;
  }
  Channel menuFor;
  void back(Channel c) { show(Screen.PICK); fillChannels(); focusChannel(c); }
  void hide(final Channel c) {
    List<Channel> list = channels.visible(group);
    int i = list.indexOf(c);
    channels.put("hidden", c, true);
    list = channels.visible(group);
    Channel near = list.isEmpty() ? null : list.get(Math.max(0, Math.min(i, list.size() - 1)));
    if (c == now) {
      stopPlayer();
      if (near == null) for (Channel x : channels.all()) if (!channels.in("hidden", x)) { near = x; group = Channels.ALL; break; }
      if (near != null) tune(near, null);
      show(Screen.PICK); fillGroups();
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
      TextView t = button(l.name + "   ·   " + note, BUTTON, l == on ? AMBER : LIGHT, () -> { channels.choose(c, l); tune(c, l); });
      list.addView(t, row(45, 6));
      if (focus == null || l == on) focus = t;
    }
    TextView none = button("None work, hide this channel", GROUND, AMBER, () -> hide(c));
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
    addNote = text("", 16, AMBER, false); addNote.setPadding(dp(2), dp(6), 0, dp(6)); l.addView(addNote);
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
      checkNote = text("", 16, AMBER, false); checkNote.setPadding(dp(2), dp(6), 0, 0); l.addView(checkNote);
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
    if (c != null) now = c; else { now = channels.built.get(0); group = Channels.ALL; if (player != null) tune(now, null); }
    if (!channels.groups().contains(group)) group = Channels.ALL;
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

  boolean online() {
    ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
    NetworkCapabilities c = cm.getNetworkCapabilities(cm.getActiveNetwork());
    return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
  }
  void watch() { show(Screen.WATCH); root.requestFocus(); showInfo(); }
  void showInfo() {
    if (screen != Screen.WATCH || now == null || small()) return;
    List<Channel> l = channels.visible(group);
    int i = l.indexOf(now);
    infoNumber.setText(i < 0 ? "" : String.valueOf(i + 1));
    infoName.setText(now.name); infoAbout.setText(now.group + " · " + now.about);
    infoNear.setText(i < 0 || l.size() < 2 ? "OK  All channels" : "▲  " + l.get((i + l.size() - 1) % l.size()).name + "\n▼  " + l.get((i + 1) % l.size()).name + "\nOK  All channels");
    info.setVisibility(View.VISIBLE);
    ui.removeCallbacks(hideInfo); ui.postDelayed(hideInfo, 5000);
  }
  final Runnable hideInfo = () -> info.setVisibility(View.GONE);

  void step(int by) {
    List<Channel> l = channels.visible(group);
    if (l.isEmpty()) return;
    int i = l.indexOf(now);
    tune(l.get(i < 0 ? 0 : (i + by + l.size()) % l.size()), null);
  }
  void tune(Channel c, Link first) {
    now = c;
    channels.prefs.edit().putString("last", c.name).putString("view", group).apply();
    queue = channels.order(c);
    if (first != null) { queue.remove(first); queue.add(0, first); }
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
    full.addView(text(c.name, 18, AMBER, false));
    full.addView(text(net ? "This channel isn’t playing right now" : "No internet connection", 44, LIGHT, true));
    TextView t = text(!net ? "Check the TV box’s Wi-Fi, then try again."
        : (c.links.size() == 1 ? "Its only link didn’t work." : "None of its " + c.links.size() + " links worked.") + " If your VPN is on, try turning it off, because some channels only play in the U.S.", 19, 0xFFD5DEE4, false);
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
      case PICK: if (listFromBack) super.onBackPressed(); else if (player == null) tune(now, null); else watch(); break;
      case SETTINGS: case FAIL: openPicker(); break;
      default: openPicker(); listFromBack = true;  // Back again leaves the app
    }
  }
}
