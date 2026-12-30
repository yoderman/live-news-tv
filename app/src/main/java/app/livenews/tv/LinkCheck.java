package app.livenews.tv;

import app.livenews.tv.Playlist.Link;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Finds links that are gone, without playing them: opens each one, follows a playlist down to a recent piece of video,
 * and reads the start of that. Only a clear no counts, twice: a server that is slow or busy may just be tired of the
 * questions, so those links are left alone. No Android code, so it can be tested on a computer.
 */
class LinkCheck {
  static final int AT_ONCE = 10, PER_HOST = 2, LIST = 4 * 1024 * 1024;
  /** The server answered, or there is no such server: not a matter of trying later. */
  static class Gone extends IOException { Gone(String s) { super(s); } }
  static int TIMEOUT = 7000;
  final int total;
  final AtomicInteger done = new AtomicInteger(), good = new AtomicInteger(), unsure = new AtomicInteger();
  private final ConcurrentHashMap<String, Semaphore> hosts = new ConcurrentHashMap<>();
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
      try { works(l); good.incrementAndGet(); }
      catch (Gone | UnknownHostException | MalformedURLException | ConnectException e) { bad.add(l); }
      catch (Exception e) { unsure.incrementAndGet(); }
      done.incrementAndGet();
    });
    pool.shutdown();
    try { while (!pool.awaitTermination(1, TimeUnit.SECONDS)) if (stopped) { pool.shutdownNow(); return bad; } }
    catch (InterruptedException e) { stopped = true; pool.shutdownNow(); }
    return bad;
  }

  /** Returns if there is video there; throws Gone if there clearly isn't, and something else if it can't tell. */
  void works(Link l) throws IOException { follow(l.url, l.headers, 0, System.nanoTime() + 40_000_000_000L); }

  private void follow(String url, Map<String, String> headers, int level, long until) throws IOException {
    if (System.nanoTime() > until || stopped) throw new IOException("out of time");
    String[] at = {url};
    byte[] b = head(at, headers);
    String s = new String(b, 0, Math.min(b.length, 1024), StandardCharsets.ISO_8859_1).replace("\u00EF\u00BB\u00BF", "").trim();
    if (!s.startsWith("#EXTM3U")) {
      String low = s.toLowerCase(Locale.US);
      if (low.startsWith("<!doctype") || low.startsWith("<html") || low.startsWith("{\"")) throw new Gone("a page, not video");
      if (b.length < 16) throw new Gone("empty");
      return;
    }
    if (level > 3) throw new IOException("too many playlists");
    List<String> next = new ArrayList<>(); boolean variants = false;
    for (String raw : new String(b, StandardCharsets.UTF_8).split("\r?\n|\r")) {
      String line = raw.trim();
      if (line.startsWith("#EXT-X-STREAM-INF")) variants = true;
      else if (!line.isEmpty() && !line.startsWith("#")) next.add(line);
    }
    if (b.length >= LIST && !next.isEmpty()) next.remove(next.size() - 1);  // cut off partway
    if (next.isEmpty()) throw new Gone("nothing in the list");
    // A few to try. Players start three pieces back, because the newest is often not on every server yet.
    List<String> few = new ArrayList<>();
    int n = next.size();
    for (int i : variants ? new int[] {0, n / 2, n - 1} : new int[] {Math.max(0, n - 3), Math.max(0, n - 2), n - 1})
      if (!few.contains(next.get(i))) few.add(next.get(i));
    IOException last = null; boolean clear = true;
    for (String f : few) {
      try { follow(new URL(new URL(at[0]), f).toString(), headers, level + 1, until); return; }
      catch (IOException e) { last = e; clear &= e instanceof Gone; }
    }
    if (clear) throw last;
    throw new IOException("not sure: " + last);
  }

  /** The start of what is at that address. Leaves the address it ended up at in at[0]. */
  private byte[] head(String[] at, Map<String, String> headers) throws IOException {
    for (int hop = 0; hop < 8; hop++) {
      URL u = new URL(at[0]);
      Semaphore turn = hosts.computeIfAbsent(String.valueOf(u.getHost()), h -> new Semaphore(PER_HOST));
      try { turn.acquire(); } catch (InterruptedException e) { throw new IOException("stopped"); }
      try {
        URLConnection open = u.openConnection();
        if (!(open instanceof HttpURLConnection)) throw new Gone("not a web address");
        HttpURLConnection c = (HttpURLConnection) open;
        try {
          c.setConnectTimeout(TIMEOUT); c.setReadTimeout(TIMEOUT); c.setInstanceFollowRedirects(false);
          c.setRequestProperty("User-Agent", agent);
          for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
          int code = c.getResponseCode();
          String to = c.getHeaderField("Location");
          if (code >= 300 && code < 400 && to != null) { at[0] = new URL(u, to).toString(); continue; }
          if (code == 401 || code == 403 || code == 404 || code == 410 || code == 451) throw new Gone("HTTP " + code);
          if (code != 200 && code != 206) throw new IOException("HTTP " + code);  // busy, or having a bad moment
          InputStream in = c.getInputStream();
          ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192];
          long until = System.nanoTime() + TIMEOUT * 1_000_000L;
          boolean known = false, list = false;
          for (int n; o.size() < LIST && (n = in.read(b)) > 0; ) {
            o.write(b, 0, n);
            if (!known && o.size() >= 1024) { known = true; list = o.toString("ISO-8859-1").contains("#EXTM3U"); }
            if (known && !list) break;  // video: this much is enough
            if (System.nanoTime() > until) throw new IOException("too slow");
          }
          return o.toByteArray();
        } finally { c.disconnect(); }
      } finally { turn.release(); }
    }
    throw new IOException("too many redirects");
  }
}
