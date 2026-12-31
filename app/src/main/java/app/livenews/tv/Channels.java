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
  static final String FAVORITES = "Favorites", ALL = "All", MINE = Playlist.MINE, NEWS = "News", SEARCH = "Search";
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
    mine = m.channels; loaded = m.signature; ready = true; forget();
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
  private List<Channel> narrowed(String category) {
    List<Channel> r = new ArrayList<>();
    Set<String> hide = set("hidden"), away = set("hiddenCategories");
    boolean all = showGone();
    for (Channel c : mine) {
      if (hide.contains(c.name) || away.containsAll(c.categories) || !all && gone(c)) continue;
      if (!category.isEmpty()) {
        boolean in = false;
        for (String g : c.categories) in |= g.equalsIgnoreCase(category);
        if (!in) continue;
      }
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
    List<String> order = favoriteOrder();
    if (key.equals("favorites") && !on && order.remove(c.name)) prefs.edit().putString("favoriteOrder", new JSONArray(order).toString()).apply();
  }
  Channel find(String name) { for (Channel c : all()) if (c.name.equals(name)) return c; return null; }
  /** The kinds of built-in news channel, in the list's own order. */
  List<String> newsGroups() {
    LinkedHashSet<String> g = new LinkedHashSet<>();
    for (Channel c : built) g.add(c.group);
    return new ArrayList<>(g);
  }
  /** The chosen kind of news, or "" for all of it. */
  String news() { String n = prefs.getString("newsGroup", ""); return newsGroups().contains(n) ? n : ""; }
  List<Channel> visible(String group) {
    if (group.equals(MINE)) return narrowed(category());
    if (group.equals(FAVORITES)) return favorites();
    List<Channel> r = new ArrayList<>();
    Set<String> hide = set("hidden");
    String news = group.equals(NEWS) ? news() : "";
    for (Channel c : built) if (!hide.contains(c.name) && (news.isEmpty() || c.group.equals(news))) r.add(c);
    if (group.equals(NEWS)) return r;
    r.addAll(narrowed(""));
    if (group.equals(SEARCH)) {
      String[] words = search.toLowerCase(Locale.US).trim().split("\\s+");
      List<Channel> hits = new ArrayList<>();
      next: for (Channel c : r) {
        String name = c.name.toLowerCase(Locale.US);
        for (String w : words) if (!name.contains(w)) continue next;
        hits.add(c);
      }
      return hits;
    }
    return alphabetical(r);
  }

  // ---- Favorites: the viewer's own order, and A to Z for whatever they haven't placed.

  static String sortName(String s) { return s.replaceFirst("(?i)^(the|an?) (?=\\S)", ""); }
  static List<Channel> alphabetical(List<Channel> l) {
    Collator abc = Collator.getInstance();
    final Map<Channel, CollationKey> keys = new HashMap<>();
    for (Channel c : l) keys.put(c, abc.getCollationKey(sortName(c.name)));
    List<Channel> r = new ArrayList<>(l);
    Collections.sort(r, (a, b) -> keys.get(a).compareTo(keys.get(b)));
    return r;
  }
  List<String> favoriteOrder() {
    List<String> r = new ArrayList<>();
    try { JSONArray a = new JSONArray(prefs.getString("favoriteOrder", "[]")); for (int i = 0; i < a.length(); i++) r.add(a.getString(i)); } catch (JSONException e) { r.clear(); }
    return r;
  }
  void resetOrder() { prefs.edit().remove("favoriteOrder").apply(); }
  List<Channel> favorites() {
    Set<String> hide = set("hidden"), fav = set("favorites");
    Map<String, Channel> left = new LinkedHashMap<>();
    for (Channel c : all()) if (fav.contains(c.name) && !hide.contains(c.name)) left.put(c.name, c);
    List<Channel> r = new ArrayList<>();
    for (String n : favoriteOrder()) { Channel c = left.remove(n); if (c != null) r.add(c); }
    r.addAll(alphabetical(new ArrayList<>(left.values())));
    return r;
  }
  /** Puts one favorite just before or after another. */
  void place(Channel c, Channel by, boolean after) {
    List<String> names = favoriteOrder();
    for (Channel x : favorites()) if (!names.contains(x.name)) names.add(x.name);
    names.remove(c.name);
    names.add(names.indexOf(by.name) + (after ? 1 : 0), c.name);
    prefs.edit().putString("favoriteOrder", new JSONArray(names).toString()).apply();
  }

  // ---- The TV guide

  Guide guide = new Guide();
  private final Map<Channel, Guide.Listing> listings = new HashMap<>();
  private final Map<Channel, Link> guideLinks = new HashMap<>();
  File guideFile() { return new File(context.getFilesDir(), "guide.txt.gz"); }
  /** Blocking. Fetches the listings if they are due. */
  synchronized boolean fetchGuide() {
    long now = System.currentTimeMillis();
    if (guideFile().exists() && now - guideFile().lastModified() < 3 * 3600_000L) return false;
    File part = new File(context.getFilesDir(), "guide.part");
    try {
      HttpURLConnection c = (HttpURLConnection) new URL(Guide.ADDRESS).openConnection();
      c.setConnectTimeout(10000); c.setReadTimeout(20000);
      try (InputStream in = c.getInputStream(); FileOutputStream o = new FileOutputStream(part)) {
        byte[] b = new byte[16384]; int n, all = 0;
        while ((n = in.read(b)) > 0) { o.write(b, 0, n); if ((all += n) > MAX_BYTES) throw new IOException("too large"); }
      } finally { c.disconnect(); }
      readGuide(part, Collections.<String>emptySet(), Collections.<String>emptySet());  // whole and readable, or the old one stays
      return part.renameTo(guideFile());
    } catch (IOException e) { part.delete(); return false; }
  }
  private static Guide readGuide(File f, Set<String> ids, Set<String> names) throws IOException {
    return Guide.read(new InputStreamReader(new java.util.zip.GZIPInputStream(new FileInputStream(f), 65536), StandardCharsets.UTF_8), ids, names);
  }
  /** Blocking. The listings for these channels, or null if there are none on the box yet. */
  Guide readGuide(List<Channel> all) {
    Set<String> ids = new HashSet<>(), names = new HashSet<>();
    for (Channel c : all) {
      for (Link l : c.links) { String id = Guide.id(l.url); if (id != null) ids.add(id); }
      Collections.addAll(names, Guide.plains(c.name));
    }
    names.remove("");
    try { return readGuide(guideFile(), ids, names); } catch (IOException e) { return null; }
  }
  void use(Guide g) { guide = g; forget(); }
  /** Work out again which listing goes with which channel. */
  void forget() { listings.clear(); guideLinks.clear(); }
  /** What's on, for this channel's stream; null if nothing is listed from now on. */
  Guide.Listing listing(Channel c) {
    if (!listings.containsKey(c)) listings.put(c, match(c));
    Guide.Listing l = listings.get(c);
    return l == null || l.at(Guide.minute()) >= l.shows.size() ? null : l;
  }
  /** The link whose schedule the listing is, when that is known: another service can run the same channel on different hours. */
  Link guideLink(Channel c) { return listing(c) == null ? null : guideLinks.get(c); }
  private Guide.Listing match(Channel c) {
    String chosen = chosen(c);
    Guide.Listing far = null; Link farLink = null;
    for (Link l : order(c)) {
      if (chosen != null && !l.url.equals(chosen) || failedLately(l) || dead.contains(l.url)) continue;
      Guide.Listing g = guide.byId.get(Guide.id(l.url));
      if (g != null && !g.abroad) { guideLinks.put(c, l); return g; }
      if (g != null && far == null) { far = g; farLink = l; }
    }
    if (far != null && chosen != null) { guideLinks.put(c, farLink); return far; }
    for (String n : Guide.plains(c.name)) if (guide.byName.containsKey(n)) return guide.byName.get(n);
    if (far != null) guideLinks.put(c, farLink);
    return far;
  }

  String chosen(Channel c) { return prefs.getString("chosen:" + c.name, null); }
  void choose(Channel c, Link l) { listings.remove(c); guideLinks.remove(c); prefs.edit().putString("chosen:" + c.name, l.url).apply(); }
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
