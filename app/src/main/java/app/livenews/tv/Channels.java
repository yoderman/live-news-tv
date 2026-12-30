package app.livenews.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import org.json.*;

/** The channel list, the viewer's own playlists, what they hid or starred, and which links work. */
class Channels {
  static final String REMOTE = "https://raw.githubusercontent.com/yoderman/live-news-tv/main/app/src/main/assets/channels.json";
  static final String FAVORITES = "Favorites", ALL = "All", MINE = "My links";
  static final long RETRY_AFTER = 6 * 3600_000L;
  static final int MAX_BYTES = 8_000_000, MAX_PLAYLIST = 500;
  static class Link { String url, name; int height; final Map<String, String> headers = new HashMap<>(); }
  static class Channel { String name, group, about; final List<Link> links = new ArrayList<>(); }

  final Context context;
  final SharedPreferences prefs;
  List<Channel> built = new ArrayList<>(), mine = new ArrayList<>();
  int version;

  Channels(Context c) {
    context = c;
    prefs = c.getSharedPreferences("news", Context.MODE_PRIVATE);
    try { use(read(c.getAssets().open("channels.json"))); } catch (Exception e) { throw new RuntimeException(e); }
    try { if (cache().exists()) useIfNewer(read(new FileInputStream(cache()))); } catch (Exception e) { cache().delete(); }
    loadMine();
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
    write(cache(), json); loadMine();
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
  int addPlaylist(String address, String text) {
    int found = parse(address, text).size();
    if (found == 0) return 0;
    List<String> p = playlists();
    if (!p.contains(address)) p.add(address);
    prefs.edit().putString("playlists", new JSONArray(p).toString()).apply();
    write(copy(address), text); loadMine();
    return found;
  }
  void removePlaylist(String address) {
    List<String> p = playlists(); p.remove(address);
    prefs.edit().putString("playlists", new JSONArray(p).toString()).apply();
    copy(address).delete(); loadMine();
  }
  void loadMine() {
    LinkedHashMap<String, Channel> byName = new LinkedHashMap<>();
    for (String address : playlists()) {
      try {
        for (Channel c : parse(address, read(new FileInputStream(copy(address))))) for (Link l : c.links) add(byName, c.name, l.url, l.headers);
      } catch (IOException e) { /* its saved copy is gone: Settings can fetch it again */ }
    }
    for (File f : files()) {
      try {
        for (Channel c : parse(f.toURI().toString(), read(new FileInputStream(f)))) for (Link l : c.links) add(byName, c.name, l.url, l.headers);
      } catch (IOException e) { /* unreadable: Settings shows it with no channels */ }
    }
    mine = new ArrayList<>(byName.values());
    // A name also in the built-in list gets a suffix, so stars, hiding and saved links stay separate.
    Set<String> names = new HashSet<>();
    for (Channel c : built) names.add(c.name);
    for (Channel c : mine) if (names.contains(c.name)) c.name += " (mine)";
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
    try { return parse(f.toURI().toString(), read(new FileInputStream(f))).size(); } catch (IOException e) { return 0; }
  }
  static final Pattern TVG_NAME = Pattern.compile("tvg-name=\"([^\"]+)\"");
  static List<Channel> parse(String address, String text) {
    if (text.startsWith("\uFEFF")) text = text.substring(1);
    LinkedHashMap<String, Channel> found = new LinkedHashMap<>();
    Map<String, String> headers = new HashMap<>();
    if (text.contains("#EXT-X-")) {
      if (!address.startsWith("http")) return new ArrayList<>();  // a stream itself, not a list of channels
      String s = address.replaceAll("[?#].*", "").replaceAll("^https?://", "");
      add(found, s.length() > 40 ? s.substring(0, 40) + "…" : s, address, headers);
      return new ArrayList<>(found.values());
    }
    if (!text.contains("#EXTM3U") && !text.contains("#EXTINF")) return new ArrayList<>();
    String name = null;
    for (String raw : text.split("\r?\n")) {
      String line = raw.trim();
      if (line.isEmpty()) continue;
      if (line.startsWith("#EXTINF")) {
        int comma = line.indexOf(',', Math.max(line.lastIndexOf('"'), 0));
        name = comma >= 0 ? line.substring(comma + 1).trim() : "";
        Matcher m = TVG_NAME.matcher(line);
        if (name.isEmpty() && m.find()) name = m.group(1);
        headers = new HashMap<>();
      } else if (line.startsWith("#EXTVLCOPT:http-referrer=")) headers.put("Referer", line.substring(25));
      else if (line.startsWith("#EXTVLCOPT:http-user-agent=")) headers.put("User-Agent", line.substring(27));
      else if (!line.startsWith("#")) {
        try {
          String url = new URL(new URL(address), line).toString();
          if (url.startsWith("http")) add(found, name == null || name.isEmpty() ? "Channel " + (found.size() + 1) : name, url, headers);
        } catch (MalformedURLException e) { /* not a web stream */ }
        name = null; headers = new HashMap<>();
        if (found.size() >= MAX_PLAYLIST) break;
      }
    }
    return new ArrayList<>(found.values());
  }
  static void add(Map<String, Channel> to, String name, String url, Map<String, String> headers) {
    Channel c = to.get(name);
    if (c == null) { c = new Channel(); c.name = name; c.group = MINE; c.about = "From your playlist"; to.put(name, c); }
    for (Link l : c.links) if (l.url.equals(url)) return;
    Link l = new Link(); l.url = url; l.name = "Link " + (c.links.size() + 1); l.headers.putAll(headers);
    c.links.add(l);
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
    return new ArrayList<>(g);
  }
  List<Channel> visible(String group) {
    List<Channel> r = new ArrayList<>();
    Set<String> hide = set("hidden"), fav = set("favorites");
    for (Channel c : all()) if (!hide.contains(c.name) && (group.equals(ALL) || (group.equals(FAVORITES) ? fav.contains(c.name) : c.group.equals(group)))) r.add(c);
    return r;
  }

  String chosen(Channel c) { return prefs.getString("chosen:" + c.name, null); }
  void choose(Channel c, Link l) { prefs.edit().putString("chosen:" + c.name, l.url).apply(); }
  boolean failedLately(Link l) { return System.currentTimeMillis() - prefs.getLong("failed:" + l.url, 0) < RETRY_AFTER; }
  void worked(Channel c, Link l) { prefs.edit().putString("good:" + c.name, l.url).remove("failed:" + l.url).apply(); }
  void failed(Link l) { prefs.edit().putLong("failed:" + l.url, System.currentTimeMillis()).apply(); }

  /** The viewer's own pick, then the last link that worked, then tested order; recent failures go last. */
  List<Link> order(Channel c) {
    String chosen = chosen(c), good = prefs.getString("good:" + c.name, null);
    List<Link> r = new ArrayList<>(c.links);
    final Map<Link, Integer> score = new HashMap<>();
    for (Link l : r) score.put(l, l.url.equals(chosen) ? 0 : failedLately(l) ? 3 : l.url.equals(good) ? 1 : 2);
    Collections.sort(r, (a, b) -> score.get(a) - score.get(b));
    return r;
  }
}
