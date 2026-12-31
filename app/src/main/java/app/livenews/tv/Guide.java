package app.livenews.tv;

import java.io.*;
import java.util.*;

/** The TV listings: a small file made every few hours by tools/guide.py. No Android code, so it can be tested on a computer. */
class Guide {
  static final String ADDRESS = "https://github.com/yoderman/live-news-tv/releases/download/guide/guide.txt.gz";
  static class Show { int start, end; String title; }
  static class Listing {
    String name, logo; boolean abroad;
    final List<Show> shows = new ArrayList<>();
    /** Where in the list that minute falls: the show on then, or the next one to start. */
    int at(int minute) { int i = 0; while (i < shows.size() && shows.get(i).end <= minute) i++; return i; }
    Show show(int i) { return i >= 0 && i < shows.size() ? shows.get(i) : null; }
  }
  int made;
  /** By "plu:" and the stream's id. */
  final Map<String, Listing> byId = new HashMap<>();
  /** By plain name, U.S. lists only. */
  final Map<String, Listing> byName = new HashMap<>();

  static int minute() { return (int) (System.currentTimeMillis() / 60_000L); }
  static String plain(String name) { return name.toLowerCase(Locale.US).replaceAll("\\s*\\((mine|[a-z]{2,3})[^)]*\\)", "").replaceAll("[^a-z0-9+]", ""); }
  /** The name as it is, then without a country or language at the end. */
  static String[] plains(String name) {
    String s = name.replaceAll("(?i)\\s*\\((mine|[a-z]{2,3})[^)]*\\)", "").trim();
    return new String[] {plain(s), plain(s.replaceAll("\\s+(US|USA|UK|United States|North America|English|English World)$", ""))};
  }
  /** The id inside a Pluto TV link, which is also its id in the listings; null for any other link. */
  static String id(String url) {
    int i = url.indexOf("/plu-");
    if (i < 0 || url.length() < i + 29) return null;
    String id = url.substring(i + 5, i + 29);
    return id.matches("[0-9a-f]{24}") ? "plu:" + id : null;
  }

  /** Keeps only the channels asked for, so that the box doesn't have to hold the rest. */
  static Guide read(Reader from, Set<String> ids, Set<String> names) throws IOException {
    Guide g = new Guide();
    try (BufferedReader in = new BufferedReader(from, 65536)) {
      String line = in.readLine();
      if (line == null || !line.startsWith("LIVETV 1 ")) throw new IOException("not a guide");
      g.made = Integer.parseInt(line.substring(9).trim());
      Listing on = null;
      while ((line = in.readLine()) != null) {
        if (line.isEmpty()) continue;
        char c = line.charAt(0);
        if (c == '=' || c == '~') {
          on = null;
          String[] p = line.split("\t", -1);
          if (p.length < 4) continue;
          String plain = c == '=' ? plain(p[2]) : "";
          boolean id = ids.contains(p[1]) && !g.byId.containsKey(p[1]), name = names.contains(plain) && !g.byName.containsKey(plain);
          if (!id && !name) continue;
          on = new Listing(); on.name = p[2]; on.logo = p[3]; on.abroad = c == '~';
          if (id) g.byId.put(p[1], on);
          if (name) g.byName.put(plain, on);
        } else if (on != null) {
          int a = line.indexOf('\t'), b = line.indexOf('\t', a + 1);
          if (a < 0 || b < 0) continue;
          Show s = new Show();
          s.start = Integer.parseInt(line.substring(0, a)); s.end = Integer.parseInt(line.substring(a + 1, b)); s.title = line.substring(b + 1);
          on.shows.add(s);
        }
      }
    } catch (NumberFormatException e) { throw new IOException("not a guide"); }
    return g;
  }
}
