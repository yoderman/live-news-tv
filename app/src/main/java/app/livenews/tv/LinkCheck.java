package app.livenews.tv;

import app.livenews.tv.Playlist.Link;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Finds links that are gone, without playing them: opens each one, follows a playlist down to its newest piece of
 * video, and reads the start of that. A link has to fail twice. No Android code, so it can be tested on a computer.
 */
class LinkCheck {
  static final int AT_ONCE = 10, HEAD = 256 * 1024;
  static int TIMEOUT = 7000;
  final int total;
  final AtomicInteger done = new AtomicInteger(), good = new AtomicInteger();
  volatile boolean again;  // on the second look at the ones that failed
  volatile int retrying;
  private volatile boolean stopped;
  private final List<Link> links;
  private final String agent;

  LinkCheck(List<Link> all, String agent) {
    Map<String, Link> once = new LinkedHashMap<>();
    for (Link l : all) once.put(l.url, l);
    links = new ArrayList<>(once.values()); total = links.size(); this.agent = agent;
    Collections.shuffle(links);  // so that no one server gets ten requests at a time
  }
  void stop() { stopped = true; }

  /** Blocks until finished. The addresses that don't work, or null if it was stopped. */
  Set<String> run() {
    List<Link> bad = pass(links);
    if (stopped) return null;
    done.set(0); retrying = bad.size(); again = true;
    bad = pass(bad);
    if (stopped) return null;
    Set<String> r = new HashSet<>();
    for (Link l : bad) r.add(l.url);
    return r;
  }
  private List<Link> pass(List<Link> list) {
    final List<Link> bad = Collections.synchronizedList(new ArrayList<Link>());
    ExecutorService pool = Executors.newFixedThreadPool(AT_ONCE);
    for (final Link l : list) pool.execute(() -> {
      if (stopped) return;
      boolean ok = false;
      try { ok = works(l); } catch (Exception e) { /* unreachable, refused or not understood */ }
      if (ok) good.incrementAndGet(); else bad.add(l);
      done.incrementAndGet();
    });
    pool.shutdown();
    try { while (!pool.awaitTermination(1, TimeUnit.SECONDS)) if (stopped) { pool.shutdownNow(); return bad; } }
    catch (InterruptedException e) { stopped = true; pool.shutdownNow(); }
    return bad;
  }

  boolean works(Link l) throws IOException {
    String[] at = {l.url};
    long until = System.nanoTime() + 20_000_000_000L;
    for (int level = 0; level < 4; level++) {
      if (System.nanoTime() > until) return false;
      byte[] b = head(at, l.headers);
      String s = new String(b, 0, Math.min(b.length, 1024), StandardCharsets.ISO_8859_1).replace("\u00EF\u00BB\u00BF", "").trim();
      if (!s.startsWith("#EXTM3U")) {
        String low = s.toLowerCase(Locale.US);
        if (low.contains("<mpd")) return true;
        return b.length >= 188 && !low.startsWith("<") && !low.startsWith("{");  // a web page or an error, not video
      }
      String next = null; boolean variant = false;
      for (String raw : new String(b, StandardCharsets.UTF_8).split("\r?\n|\r")) {
        String line = raw.trim();
        if (line.startsWith("#EXT-X-STREAM-INF")) variant = true;
        else if (!line.isEmpty() && !line.startsWith("#")) { next = line; if (variant) break; }  // the first quality, or the newest piece
      }
      if (next == null) return false;
      at[0] = new URL(new URL(at[0]), next).toString();
    }
    return false;
  }
  /** The start of what is at that address. Leaves the address it ended up at in at[0]. */
  private byte[] head(String[] at, Map<String, String> headers) throws IOException {
    for (int hop = 0; hop < 6; hop++) {
      URLConnection open = new URL(at[0]).openConnection();
      if (!(open instanceof HttpURLConnection)) throw new IOException("not a web address");
      HttpURLConnection c = (HttpURLConnection) open;
      try {
        c.setConnectTimeout(TIMEOUT); c.setReadTimeout(TIMEOUT); c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", agent);
        for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
        int code = c.getResponseCode();
        String to = c.getHeaderField("Location");
        if (code >= 300 && code < 400 && to != null) { at[0] = new URL(new URL(at[0]), to).toString(); continue; }
        if (code != 200 && code != 206) throw new IOException("HTTP " + code);
        InputStream in = c.getInputStream();
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192];
        long until = System.nanoTime() + TIMEOUT * 1_000_000L;
        for (int n; o.size() < HEAD && (n = in.read(b)) > 0; ) {
          o.write(b, 0, n);
          boolean list = o.size() >= 7 && o.toString("ISO-8859-1").contains("#EXTM3U");
          if (!list && o.size() >= 8192 || System.nanoTime() > until) break;  // video: this much is enough
        }
        return o.toByteArray();
      } finally { c.disconnect(); }
    }
    throw new IOException("too many redirects");
  }
}
