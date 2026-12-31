package app.livenews.tv;

import java.net.*;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;

/** Reads .m3u playlists and folds repeats of a channel into one entry with several links. No Android code, so it can be tested on a computer. */
class Playlist {
  static class Link { String url, name; int height; final Map<String, String> headers = new HashMap<>(); }
  static class Channel {
    String name, group, about, country = "", logo = ""; int order;
    final List<Link> links = new ArrayList<>();
    final Set<String> categories = new LinkedHashSet<>();
    void logo(String s) { if (logo.isEmpty()) logo = s; }
    int height() { int h = 0; for (Link l : links) h = Math.max(h, l.height); return h; }
  }

  static final String MINE = "My links", OTHER = "Other";
  static final int MAX = 20_000;
  static final Pattern ATTRIBUTE = Pattern.compile("([a-zA-Z-]+)=\"([^\"]*)\"");
  static final Pattern CIRCLED = Pattern.compile("[\\u24B6-\\u24E9]");
  private static final String NOTES = "(?:geo-?blocked|not 24/7|offline|vip|backup|alt)";
  static final Pattern NOTE = Pattern.compile("(?i)[\\[(]" + NOTES + "(?:\\s*[;,]\\s*" + NOTES + ")*[\\])]");
  static final Pattern QUALITY = Pattern.compile("(?i)[\\s\\-|:]*[\\[(]?\\b(\\d{3,4})[pi]\\b(?:\\s?\\d\\d\\s?fps)?[\\])]?\\s*$"
      + "|(?:[\\s\\-|:]+|(?=[\\[(]))[\\[(]?\\b(8K|4K|UHD|FHD|HD|SD|HQ|LQ|RAW|HEVC|H\\.?26[45]|\\d\\dfps)[\\])]?\\s*$");
  static final Pattern PREFIX = Pattern.compile("^\\W{0,2}([A-Z]{2,3})\\s*[:|]\\W*(?=\\w)");
  static final Pattern PAGE = Pattern.compile("(?i)https?://([a-z]+\\.)?(youtube\\.com|youtu\\.be|twitch\\.tv)/.*");
  static final Set<String> COUNTRIES = new HashSet<>(Arrays.asList(Locale.getISOCountries()));
  static { COUNTRIES.addAll(Arrays.asList("UK", "USA", "CAN")); }

  final List<Channel> channels = new ArrayList<>();
  /** Links in the lists, exact repeats left out, and web pages that no video player can open. */
  int links, pages;
  private final Map<String, List<Channel>> byKey = new HashMap<>();
  private final Map<String, Channel> byId = new HashMap<>();

  Playlist add(String address, String text) {
    if (text.startsWith("\uFEFF")) text = text.substring(1);
    Map<String, String> headers = new HashMap<>();
    if (text.contains("#EXT-X-TARGETDURATION") || text.contains("#EXT-X-STREAM-INF")) {  // a stream itself, not a list of channels
      if (!address.startsWith("http")) return this;
      String s = address.replaceAll("[?#].*", "").replaceAll("^https?://", "");
      put(s.length() > 40 ? s.substring(0, 40) + "…" : s, "", 0, "", "", address, headers);
      return this;
    }
    if (!text.contains("#EXTM3U") && !text.contains("#EXTINF")) return this;
    String name = "", category = "", country = "", feed = "", folder = "", logo = "";
    for (String raw : text.split("\r?\n|\r")) {
      String line = raw.trim();
      if (line.isEmpty()) continue;
      if (line.startsWith("#EXTINF")) {
        int comma = line.indexOf(',', Math.max(line.lastIndexOf('"'), 0));
        name = comma >= 0 ? line.substring(comma + 1).trim() : "";
        category = country = feed = logo = ""; headers = new HashMap<>();
        String id = "";
        Matcher m = ATTRIBUTE.matcher(line);
        while (m.find()) switch (m.group(1)) {
          case "tvg-name": if (name.isEmpty()) name = m.group(2).trim(); break;
          case "tvg-logo": logo = m.group(2).trim(); break;
          case "tvg-id": id = m.group(2).trim(); break;
          case "tvg-country": country = m.group(2).trim(); break;
          case "group-title": category = m.group(2).trim(); break;
        }
        if (id.indexOf('@') > 0) feed = id;  // "channel@feed" names one exact feed, whatever the title says
        id = id.replaceAll("@.*", "");
        int dot = id.lastIndexOf('.');
        if (dot > 0 && id.length() - dot == 3) country = id.substring(dot + 1);
        if (country.length() > 3) country = "";
      } else if (line.startsWith("#EXTGRP:")) folder = line.substring(8).trim();
      else if (line.startsWith("#EXTVLCOPT:http-referrer=")) headers.put("Referer", line.substring(25));
      else if (line.startsWith("#EXTVLCOPT:http-user-agent=")) headers.put("User-Agent", line.substring(27));
      else if (!line.startsWith("#")) {
        String url = null;
        try { url = line.matches("(?i)https?://.*") ? line : new URL(new URL(address), line).toString(); } catch (MalformedURLException e) { /* not a web stream */ }
        if (url != null && PAGE.matcher(url).matches()) pages++;
        else if (url != null && url.startsWith("http")) named(name, category.isEmpty() ? folder : category, country, feed, url, headers).logo(logo);
        name = category = country = feed = logo = ""; headers = new HashMap<>();
        if (channels.size() >= MAX) break;
      }
    }
    return this;
  }

  private Channel named(String raw, String category, String country, String feed, String url, Map<String, String> headers) {
    int[] height = {0};
    String name = clean(raw, height);
    Matcher p = PREFIX.matcher(name);
    if (p.find() && COUNTRIES.contains(p.group(1))) { country = p.group(1); name = name.substring(p.end()); }
    country = country.toUpperCase(Locale.US);
    if (country.equals("GB")) country = "UK"; else if (country.equals("USA")) country = "US"; else if (country.equals("CAN")) country = "CA";
    return put(name.isEmpty() ? "Channel " + (channels.size() + 1) : name, category, height[0], country, feed, url, headers);
  }

  /** The name without picture-quality tags and notes; the quality goes in height[0]. */
  static String clean(String raw, int[] height) {
    String s = Normalizer.normalize(CIRCLED.matcher(raw).replaceAll(""), Normalizer.Form.NFKC);
    s = NOTE.matcher(s).replaceAll(" ").trim();
    for (Matcher m = QUALITY.matcher(s); m.find() && m.start() > 0; m = QUALITY.matcher(s)) {
      int h = m.group(1) != null ? Integer.parseInt(m.group(1)) : height(m.group(2).toUpperCase(Locale.US));
      if (height[0] == 0) height[0] = h;
      s = s.substring(0, m.start()).trim();
    }
    return s.replaceAll("\\s+", " ");
  }
  static int height(String tag) {
    switch (tag) { case "8K": return 4320; case "4K": case "UHD": return 2160; case "FHD": return 1080; case "HD": return 720; case "SD": return 480; default: return 0; }
  }

  private Channel put(String name, String category, int height, String country, String feed, String url, Map<String, String> headers) {
    String key = name.toLowerCase(Locale.US).replaceAll("[^\\p{L}\\p{M}\\p{N}+&]", "");
    if (key.isEmpty()) key = name;
    List<Channel> same = byKey.get(key);
    if (same == null) byKey.put(key, same = new ArrayList<>());
    // Different countries can have different channels with one name, so those stay apart.
    Channel c = byId.get(feed);
    if (c == null) for (Channel x : same) if (x.country.equals(country) || x.country.isEmpty() || country.isEmpty()) { c = x; break; }
    if (c == null) { c = new Channel(); c.name = name; c.group = MINE; c.order = channels.size(); same.add(c); channels.add(c); }
    if (!feed.isEmpty()) byId.put(feed, c);
    if (c.country.isEmpty()) c.country = country;
    for (String g : category.split(";")) if (!g.trim().isEmpty()) c.categories.add(g.trim());
    for (Link l : c.links) if (l.url.equals(url)) { if (l.height == 0) l.height = height; return c; }
    Link l = new Link(); l.url = url; l.height = height; l.headers.putAll(headers);
    c.links.add(l); links++;
    return c;
  }

  /** Best picture first within each channel, and a different name for each channel. */
  List<Channel> finish(Set<String> taken) {
    Set<String> used = new HashSet<>(taken);
    for (List<Channel> same : byKey.values()) if (same.size() > 1) for (Channel c : same) if (!c.country.isEmpty()) c.name += " (" + c.country + ")";
    for (Channel c : channels) {
      if (c.categories.isEmpty()) c.categories.add(OTHER);
      String about = c.categories.toString(); c.about = about.substring(1, about.length() - 1);
      Collections.sort(c.links, (a, b) -> b.height - a.height);
      for (int i = 0; i < c.links.size(); i++) c.links.get(i).name = "Link " + (i + 1);
      // A name also in the built-in list gets a suffix, so stars, hiding and saved links stay separate.
      String base = c.name;
      if (used.contains(base)) c.name = base + " (mine)";
      for (int i = 2; used.contains(c.name); i++) c.name = base + " (mine " + i + ")";
      used.add(c.name);
    }
    return channels;
  }
}
