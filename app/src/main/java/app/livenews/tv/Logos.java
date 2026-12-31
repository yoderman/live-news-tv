package app.livenews.tv;

import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.util.LruCache;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Channel logos: fetched once, kept on the box, and set on whichever plate suits them. */
class Logos {
  static final int CREAM = 0xFFF1EEE6, DARK = 0xFF0B1214;
  static class Logo { Bitmap picture; int plate; }
  interface Ready { void show(Logo l); }
  private final File dir;
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final ExecutorService pool = Executors.newFixedThreadPool(3);
  private final LruCache<String, Logo> have = new LruCache<String, Logo>(12_000_000) {
    @Override protected int sizeOf(String k, Logo l) { return l.picture.getByteCount(); }
  };
  private final Set<String> bad = new HashSet<>();
  private final Map<String, List<Ready>> waiting = new HashMap<>();

  Logos(Context c) { dir = new File(c.getCacheDir(), "logos"); dir.mkdirs(); }
  void stop() { pool.shutdownNow(); }

  /** Main thread. Calls back at once if the logo is at hand, later if it has to be fetched, and never if there is none. */
  void get(String url, Ready r) {
    if (url == null || !url.startsWith("http") || bad.contains(url)) return;
    Logo l = have.get(url);
    if (l != null) { r.show(l); return; }
    List<Ready> w = waiting.get(url);
    if (w != null) { w.add(r); return; }
    waiting.put(url, w = new ArrayList<>()); w.add(r);
    pool.execute(() -> {
      Logo got = null;
      try { got = load(url); } catch (IOException | RuntimeException | OutOfMemoryError e) { /* the name is shown instead */ }
      final Logo done = got;
      ui.post(() -> {
        List<Ready> all = waiting.remove(url);
        if (done == null) { bad.add(url); return; }
        have.put(url, done);
        if (all != null) for (Ready x : all) x.show(done);
      });
    });
  }
  private Logo load(String url) throws IOException {
    File f = new File(dir, Integer.toHexString(url.hashCode()) + "-" + url.length());
    if (!f.exists()) {
      File part = new File(dir, f.getName() + ".part");
      HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
      c.setConnectTimeout(8000); c.setReadTimeout(8000); c.setRequestProperty("User-Agent", MainActivity.UA);
      try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(part)) {
        byte[] b = new byte[8192]; int n, all = 0;
        while ((n = in.read(b)) > 0) { o.write(b, 0, n); if ((all += n) > 4_000_000) throw new IOException("too large"); }
      } finally { c.disconnect(); }
      if (!part.renameTo(f)) throw new IOException("couldn't keep it");
    }
    BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(f.getPath(), o);
    if (o.outWidth <= 0) throw new IOException("not a picture");  // SVG, or a page
    o.inSampleSize = 1;
    while (o.outWidth / o.inSampleSize > 480 || o.outHeight / o.inSampleSize > 320) o.inSampleSize *= 2;
    o.inJustDecodeBounds = false;
    Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
    if (b == null) throw new IOException("not a picture");
    return judge(b);
  }
  /** Trims clear edges, and picks a dark plate for a light logo; a logo with its own background gets a plate to match. */
  private static Logo judge(Bitmap b) {
    int w = b.getWidth(), h = b.getHeight(), left = w, top = h, right = -1, bottom = -1;
    int[] p = new int[w * h]; b.getPixels(p, 0, w, 0, 0, w, h);
    long seen = 0, pale = 0, dim = 0;
    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
      int c = p[y * w + x];
      if (Color.alpha(c) < 100) continue;
      left = Math.min(left, x); right = Math.max(right, x); top = Math.min(top, y); bottom = Math.max(bottom, y);
      int light = (Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100;
      seen++; if (light > 200) pale++; else if (light < 60) dim++;
    }
    if (seen < 20) throw new IllegalArgumentException("blank");
    Logo l = new Logo();
    boolean solid = seen > 0.98 * w * h;
    l.plate = solid ? p[0] | 0xFF000000 : pale > 0.12 * seen && pale > dim ? DARK : CREAM;
    l.picture = solid ? b : Bitmap.createBitmap(b, left, top, right - left + 1, bottom - top + 1);
    return l;
  }
}
