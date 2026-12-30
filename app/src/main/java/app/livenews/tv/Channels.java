package app.livenews.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.text.*;
import java.util.*;
import app.livenews.tv.Playlist.Channel;
import app.livenews.tv.Playlist.Link;
import org.json.*;

/** The channel list, the viewer's own playlists, what they hid or starred, and which links work. */
class Channels {
  static final String REMOTE = "https://raw.githubusercontent.com/yoderman/live-news-tv/main/app/src/main/assets/channels.json";
  static final String FAVORITES = "Favorites", ALL = "All", MINE = Playlist.MINE;
  static final long RETRY_AFTER = 6 * 3600_000L;
  static final int MAX_BYTES = 24_000_000;
  static final String[] SORTS = {"A to Z", "Playlist order", "Best picture first"};

  final Context context;
  final SharedPreferences prefs;
  List<Channel> built = new ArrayList<>(), mine = new ArrayList<>();
  int version;

  Channels(Context c) {
    context = c;
    prefs = c.getSharedPreferences("news", Context.MODE_PRIVATE);
    try { use(read(c.getAssets().open("channels.json"))); } catch (Exception e) { throw new RuntimeException(e); }
    try { if (cache().exists()) useIfNewer(read(new FileInputStream(cache()))); } catch (Exception e) { cache().delete(); }
    try { if (deadFile().exists()) dead.addAll(Arrays.asList(read(new FileInputStream(deadFile())).split("\n"))); } catch (IOException e) { /* check again */ }
  }
  File cache() { return new File(context.getFilesDir(), "channels.json"); }

  static String read(InputStream in) throws IOException {
    ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
    try {
      while ((n = in.read(b)) > 0) { o.write(b, 0, n); if (o.size() > MAX_BYTES) throw new IOException("the file is too large"); }
    } finally { in.close(); }
    return new String(o.toByteArray(), StandardCharsets.UTF_8);
  }
  static void write(File f, String s) {
    try (FileOutputStream o = new FileOutputStream(f)) { o.write(s.getBytes(StandardCharsets.UTF_8)); } catch (IOException e) { f.delete(); }
  }
  void use(String json) throws JSONException {
    JSONObject root = new JSONObject(json);
    List<Channel> list = new ArrayList<>();
    JSONArray a = root.getJSONArray("channels");
    for (int i = 0; i < a.length(); i++) {
      JSONObject o = a.getJSONObject(i);
      Channel c = new Channel();
      c.name = o.getString("name"); c.group = o.getString("group"); c.about = o.optString("about");
      JSONArray ls = o.getJSONArray("links");
      for (int j = 0; j < ls.length(); j++) {
        JSONObject x = ls.getJSONObject(j);
        Link l = new Link();
        l.url = x.getString("url"); l.name = x.getString("name"); l.height = x.optInt("height");
        JSONObject h = x.optJSONObject("headers");
        if (h != null) for (Iterator<String> k = h.keys(); k.hasNext(); ) { String s = k.next(); l.headers.put(s, h.getString(s)); }
        c.links.add(l);
      }
      if (!c.links.isEmpty()) list.add(c);
    }
    if (list.size() < 5) throw new JSONException("channel list too short");
    built = list; version = root.getInt("version");
  }
  boolean useIfNewer(String json) throws JSONException {
    if (new JSONObject(json).getInt("version") <= version) return false;
    use(json); return true;
  }
  /** Takes a downloaded built-in list if it is newer. */
  boolean take(String json) throws JSONException {
    if (!useIfNewer(json)) return false;
    write(cache(), json);
    return true;
  }
  /** Blocking: call off the main thread. Follows redirects between http and https. */
  static String fetch(String address) throws IOException {
    for (int hop = 0; hop < 6; hop++) {
      URLConnection open = new URL(address).openConnection();
      if (!(open instanceof HttpURLConnection)) throw new IOException("that isn't a web address");
      HttpURLConnection c = (HttpURLConnection) open;
      try {
        c.setConnectTimeout(10000); c.setReadTimeout(15000); c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", MainActivity.UA);
        int code = c.getResponseCode();
        String to = c.getHeaderField("Location");
        if (code >= 300 && code < 400 && to != null) { address = new URL(new URL(address), to).toString(); continue; }
        if (code != 200) throw new IOException("the server answered " + code);
        return read(c.getInputStream());
      } finally { c.disconnect(); }
    }
    throw new IOException("too many redirects");
  }

  // The viewer's own .m3u playlists and .m3u8 streams: addresses in prefs, the last good copy of each in a file.
  List<String> playlists() {
    List<String> r = new ArrayList<>();
    try { JSONArray a = new JSONArray(prefs.getString("playlists", "[]")); for (int i = 0; i < a.length(); i++) r.add(a.getString(i)); } catch (JSONException e) { r.clear(); }
    return r;
  }
  File copy(String address) { return new File(context.getFilesDir(), "list-" + Integer.toHexString(address.hashCode()) + ".m3u"); }
  /** Blocking. The channels, links and unplayable web pages in the text; saves a copy unless there are no channels. */
  int[] keep(String address, String text) {
    Playlist found = new Playlist().add(address, text);
    if (!found.channels.isEmpty()) write(copy(address), text);
    return new int[] {found.channels.size(), found.links, found.pages};
  }
  void addPlaylist(String address) {
    List<String> p = playlists();
    if (!p.contains(address)) p.add(address);
    prefs.edit().putString("playlists", new JSONArray(p).toString()).apply();
  }
  void removePlaylist(String address) {
    List<String> p = playlists(); p.remove(address);
    prefs.edit().putString("playlists", new JSONArray(p).toString()).apply();
    copy(address).delete();
  }
  /** False until the playlists have been read once; the built-in channels work before that. */
  boolean ready;
  private String loaded;
  /** Whether the files are no longer the ones that were read. */
  boolean stale() { return !signature().equals(loaded); }
  private String signature() {
    StringBuilder now = new StringBuilder(playlists().toString()).append(version);
    for (String a : playlists()) now.append(copy(a).lastModified()).append(' ');
    for (File f : files()) now.append(f.getName()).append(f.length()).append('/').append(f.lastModified());
    return now.toString();
  }
  static class Mine { String signature; List<Channel> channels; }
  /** Blocking: thousands of channels take a few seconds on a TV box, so call it off the main thread. */
  Mine readMine() {
    Mine m = new Mine(); m.signature = signature();
    Playlist all = new Playlist();
    for (String address : playlists()) {
      try { all.add(address, read(new FileInputStream(copy(address)))); } catch (IOException e) { /* its saved copy is gone: Settings can fetch it again */ }
    }
    for (File f : files()) {
      try { all.add(f.toURI().toString(), read(new FileInputStream(f))); } catch (IOException e) { /* unreadable: Settings shows it with no channels */ }
    }
    Set<String> names = new HashSet<>();
    for (Channel c : built) names.add(c.name);
    m.channels = sorted(all.finish(names));
    return m;
  }
  void use(Mine m) {
    mine = m.channels; loaded = m.signature; ready = true;
    if (!categories().containsKey(category())) setCategory("");
  }
  /** The channel from a playlist that was on last, kept by itself so that it can start before the playlist is read. */
  void remember(Channel c) {
    try {
      JSONObject o = new JSONObject().put("name", c.name).put("about", c.about);
      JSONArray ls = new JSONArray();
      for (Link l : order(c)) ls.put(new JSONObject().put("url", l.url).put("name", l.name).put("height", l.height).put("headers", new JSONObject(l.headers)));
      prefs.edit().putString("lastMine", c.group.equals(MINE) ? o.put("links", ls).toString() : "").apply();
    } catch (JSONException e) { /* it will wait for the playlist instead */ }
  }
  Channel remembered(String name) {
    try {
      JSONObject o = new JSONObject(prefs.getString("lastMine", ""));
      if (!o.getString("name").equals(name)) return null;
      Channel c = new Channel(); c.name = name; c.about = o.getString("about"); c.group = MINE;
      JSONArray ls = o.getJSONArray("links");
      for (int i = 0; i < ls.length(); i++) {
        JSONObject x = ls.getJSONObject(i), h = x.getJSONObject("headers"); Link l = new Link();
        l.url = x.getString("url"); l.name = x.getString("name"); l.height = x.getInt("height");
        for (Iterator<String> k = h.keys(); k.hasNext(); ) { String s = k.next(); l.headers.put(s, h.getString(s)); }
        c.links.add(l);
      }
      return c.links.isEmpty() ? null : c;
    } catch (JSONException e) { return null; }
  }

  // What the last link check found. A link that plays after all comes back off the list.
  final Set<String> dead = new HashSet<>();
  private File deadFile() { return new File(context.getFilesDir(), "dead2.txt"); }
  /** Links that have shown a picture since the app opened: better proof than any check. */
  final Set<String> played = new HashSet<>();
  void setDead(Set<String> urls) { dead.clear(); dead.addAll(urls); dead.removeAll(played); saveDead(); prefs.edit().putLong("linksChecked2", System.currentTimeMillis()).apply(); }
  private void saveDead() { write(deadFile(), TextUtils.join("\n", dead)); }
  boolean gone(Channel c) {
    if (dead.isEmpty()) return false;
    for (Link l : c.links) if (!dead.contains(l.url)) return false;
    return true;
  }
  int goneCount() { int n = 0; for (Channel c : mine) if (gone(c)) n++; return n; }
  boolean showGone() { return prefs.getBoolean("showGone", false); }

  // Sorting and narrowing down My links.
  String search = "";
  int sort() { return prefs.getInt("sort", 0) % SORTS.length; }
  void nextSort() { prefs.edit().putInt("sort", (sort() + 1) % SORTS.length).apply(); mine = sorted(mine); }
  private List<Channel> sorted(List<Channel> mine) {
    final int by = sort();
    final Collator abc = Collator.getInstance();
    final Map<Channel, CollationKey> keys = new HashMap<>();
    if (by != 1) for (Channel c : mine) keys.put(c, abc.getCollationKey(c.name));
    List<Channel> r = new ArrayList<>(mine);
    Collections.sort(r, (a, b) -> {
      if (by == 1) return a.order - b.order;
      int d = by == 2 ? b.height() - a.height() : 0;
      return d != 0 ? d : keys.get(a).compareTo(keys.get(b));
    });
    return r;
  }
  /** The chosen category, or "" for all of them. */
  String category() { return prefs.getString("category", ""); }
  void setCategory(String c) { prefs.edit().putString("category", c).apply(); }
  /** Categories that aren't hidden, with how many channels each has; "" counts every channel. */
  Map<String, Integer> categories() {
    Map<String, Integer> r = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    Set<String> hide = set("hidden"), away = set("hiddenCategories");
    r.put("", 0);
    boolean all = showGone();
    for (Channel c : mine) {
      if (hide.contains(c.name) || !all && gone(c)) continue;
      boolean any = false;
      for (String g : c.categories) if (!away.contains(g)) { any = true; Integer n = r.get(g); r.put(g, n == null ? 1 : n + 1); }
      if (any) r.put("", r.get("") + 1);
    }
    return r;
  }
  private List<Channel> narrowed() {
    List<Channel> r = new ArrayList<>();
    Set<String> hide = set("hidden"), away = set("hiddenCategories");
    String category = search.isEmpty() ? category() : "";
    String[] words = search.toLowerCase(Locale.US).trim().split("\\s+");
    boolean all = showGone();
    next: for (Channel c : mine) {
      if (hide.contains(c.name) || away.containsAll(c.categories) || !all && gone(c)) continue;
      if (!category.isEmpty()) {
        boolean in = false;
        for (String g : c.categories) in |= g.equalsIgnoreCase(category);
        if (!in) continue;
      }
      String name = c.name.toLowerCase(Locale.US);
      for (String w : words) if (!name.contains(w)) continue next;
      r.add(c);
    }
    return r;
  }
  /** Playlist files copied into the app's own folder on the box. */
  List<File> files() {
    List<File> r = new ArrayList<>();
    File dir = context.getExternalFilesDir(null);
    File[] have = dir == null ? null : dir.listFiles();
    if (have != null) for (File f : have) if (f.isFile() && f.getName().toLowerCase(Locale.US).matches(".*\\.m3u8?")) r.add(f);
    Collections.sort(r);
    return r;
  }
  static int count(File f) {
    try { return new Playlist().add(f.toURI().toString(), read(new FileInputStream(f))).channels.size(); } catch (IOException e) { return 0; }
  }

  List<Channel> all() { List<Channel> r = new ArrayList<>(built); r.addAll(mine); return r; }
  Set<String> set(String key) { return new HashSet<>(prefs.getStringSet(key, Collections.<String>emptySet())); }
  boolean in(String key, Channel c) { return set(key).contains(c.name); }
  void put(String key, Channel c, boolean on) {
    Set<String> s = set(key);
    if (on) s.add(c.name); else s.remove(c.name);
    prefs.edit().putStringSet(key, s).apply();
  }
  Channel find(String name) { for (Channel c : all()) if (c.name.equals(name)) return c; return null; }
  List<String> groups() {
    LinkedHashSet<String> g = new LinkedHashSet<>();
    g.add(ALL); g.add(FAVORITES);
    for (Channel c : all()) g.add(c.group);
    if (!ready && !(playlists().isEmpty() && files().isEmpty())) g.add(MINE);
    return new ArrayList<>(g);
  }
  /** All holds the built-in channels only: a big playlist would bury them. */
  List<Channel> visible(String group) {
    if (group.equals(MINE)) return narrowed();
    List<Channel> r = new ArrayList<>();
    Set<String> hide = set("hidden"), fav = set("favorites");
    for (Channel c : all()) if (!hide.contains(c.name) && (group.equals(ALL) ? !c.group.equals(MINE) : (group.equals(FAVORITES) ? fav.contains(c.name) : c.group.equals(group)))) r.add(c);
    return r;
  }

  String chosen(Channel c) { return prefs.getString("chosen:" + c.name, null); }
  void choose(Channel c, Link l) { prefs.edit().putString("chosen:" + c.name, l.url).apply(); }
  boolean failedLately(Link l) { return System.currentTimeMillis() - prefs.getLong("failed:" + l.url, 0) < RETRY_AFTER; }
  void worked(Channel c, Link l) { played.add(l.url); prefs.edit().putString("good:" + c.name, l.url).remove("failed:" + l.url).apply(); if (dead.remove(l.url)) saveDead(); }
  void failed(Link l) { prefs.edit().putLong("failed:" + l.url, System.currentTimeMillis()).apply(); }

  /** The viewer's own pick, then the last link that worked, then tested order; recent failures go last. */
  List<Link> order(Channel c) {
    String chosen = chosen(c), good = prefs.getString("good:" + c.name, null);
    List<Link> r = new ArrayList<>(c.links);
    final Map<Link, Integer> score = new HashMap<>();
    for (Link l : r) score.put(l, l.url.equals(chosen) ? 0 : failedLately(l) || dead.contains(l.url) ? 3 : l.url.equals(good) ? 1 : 2);
    Collections.sort(r, (a, b) -> score.get(a) - score.get(b));
    return r;
  }
}
