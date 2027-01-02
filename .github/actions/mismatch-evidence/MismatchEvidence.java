import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

public class MismatchEvidence {
  record Entry(long size, long crc) {}

  static final Pattern PUBLIC_NAME = Pattern.compile(
      "(?!.*\\.\\.)(?:AndroidManifest\\.xml|resources\\.arsc|classes[0-9]{0,3}\\.dex|DebugProbesKt\\.bin"
      + "|assets/dexopt/baseline\\.profm?"
      + "|lib/(arm64-v8a|armeabi-v7a|x86|x86_64)/lib[A-Za-z0-9_.-]{1,80}\\.so"
      + "|res/([A-Za-z0-9_-]{1,40}/)?[A-Za-z0-9_-]{1,100}\\.(xml|png|webp|9\\.png|jpg|ttf|otf|json)"
      + "|META-INF/[A-Za-z0-9_.-]{1,120}\\.(version|kotlin_module)"
      + "|META-INF/(AL2\\.0|LGPL2\\.1|LICENSE|NOTICE)(\\.txt)?"
      + "|META-INF/com/android/build/gradle/app-metadata\\.properties"
      + "|META-INF/services/[A-Za-z0-9_.$-]{1,150}"
      + "|kotlin/([a-z]{1,20}/){0,3}[a-z]{1,20}\\.kotlin_builtins)");

  static String publicName(String name) throws Exception {
    if (PUBLIC_NAME.matcher(name).matches()) return name;
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    return "sha256:" + hex(md.digest(name.getBytes(StandardCharsets.UTF_8)), 0, 8);
  }
  static final int MAX_ENTRY = 256 << 20;

  static Map<String, Entry> entries(ZipFile z) {
    Map<String, Entry> m = new TreeMap<>();
    for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
      ZipEntry x = e.nextElement();
      if (!x.isDirectory()) m.put(x.getName(), new Entry(x.getSize(), x.getCrc()));
    }
    return m;
  }

  static byte[] read(ZipFile z, String name) throws IOException {
    ZipEntry e = z.getEntry(name);
    if (e == null) return null;
    try (InputStream in = z.getInputStream(e)) { return in.readNBytes(MAX_ENTRY); }
  }

  static long u32(byte[] b, int o) {
    return (b[o] & 0xffL) | (b[o + 1] & 0xffL) << 8 | (b[o + 2] & 0xffL) << 16 | (b[o + 3] & 0xffL) << 24;
  }

  static int u16(byte[] b, int o) {
    return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8;
  }

  static String hex(byte[] b, int from, int to) {
    StringBuilder s = new StringBuilder();
    for (int i = from; i < to; i++) s.append(String.format("%02x", b[i]));
    return s.toString();
  }

  static String sha256(Collection<String> items) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    for (String s : items) { md.update(s.getBytes(StandardCharsets.UTF_8)); md.update((byte) 0); }
    return hex(md.digest(), 0, 32);
  }

  static String format(byte[] d) {
    if (d == null) return "missing";
    if (d.length < 0x70 || d[0] != 'd' || d[1] != 'e' || d[2] != 'x' || d[3] != '\n' || d[7] != 0
        || !Character.isDigit(d[4]) || !Character.isDigit(d[5]) || !Character.isDigit(d[6])) return "not-dex";
    return "dex";
  }

  static List<String> stringList(byte[] d) {
    List<String> out = new ArrayList<>();
    long n = u32(d, 0x38), off = u32(d, 0x3c);
    if (n > (1 << 24) || off + 4 * n > d.length) throw new IllegalStateException("string_ids");
    for (long i = 0; i < n; i++) {
      long p = u32(d, (int) (off + 4 * i));
      if (p >= d.length) throw new IllegalStateException("string data");
      int q = (int) p;
      while (q < d.length && (d[q] & 0x80) != 0) q++;
      q++;
      int end = q;
      while (end < d.length && d[end] != 0) end++;
      if (end >= d.length) throw new IllegalStateException("string end");
      out.add(new String(d, q, end - q, StandardCharsets.UTF_8));
    }
    return out;
  }

  static Set<String> methods(byte[] d, List<String> str) {
    Set<String> out = new TreeSet<>();
    int nt = (int) u32(d, 0x40), ot = (int) u32(d, 0x44), np = (int) u32(d, 0x48), op = (int) u32(d, 0x4c);
    int nm = (int) u32(d, 0x58), om = (int) u32(d, 0x5c);
    String[] types = new String[nt];
    for (int i = 0; i < nt; i++) types[i] = str.get((int) u32(d, ot + 4 * i));
    for (int i = 0; i < nm; i++) {
      int at = om + 8 * i;
      int cls = u16(d, at), proto = u16(d, at + 2);
      if (proto >= np) throw new IllegalStateException("proto index");
      String name = str.get((int) u32(d, at + 4));
      int pat = op + 12 * proto;
      String ret = types[(int) u32(d, pat + 4)];
      int params = (int) u32(d, pat + 8);
      StringBuilder ps = new StringBuilder();
      if (params != 0) {
        int n = (int) u32(d, params);
        for (int k = 0; k < n; k++) ps.append(types[u16(d, params + 4 + 2 * k)]);
      }
      out.add(types[cls] + "->" + name + "(" + ps + ")" + ret);
    }
    return out;
  }

  static final String[][] MARKER = {
      {"version", "\"version\":\"([0-9]{1,3}(?:\\.[0-9]{1,4}){1,3}(?:-dev)?)\""},
      {"pg-map-id", "\"pg-map-id\":\"([0-9a-f]{7,64})\""},
      {"min-api", "\"min-api\":([0-9]{1,3})[,}]"},
      {"compilation-mode", "\"compilation-mode\":\"(release|debug)\""},
      {"r8-mode", "\"r8-mode\":\"(full|compatibility)\""},
      {"backend", "\"backend\":\"(dex|cf)\""}};

  static String marker(List<String> strs) {
    for (String x : strs) {
      if (!x.startsWith("~~R8{")) continue;
      StringBuilder s = new StringBuilder();
      for (String[] f : MARKER) {
        Matcher m = Pattern.compile(f[1]).matcher(x);
        if (m.find()) s.append(s.length() == 0 ? "" : ";").append(f[0]).append('=').append(m.group(1));
      }
      return s.length() == 0 ? "unparsed" : s.toString();
    }
    return "-";
  }

  static class Dex {
    String format, checksum = "-", sha1 = "-", size = "-", r8 = "-", error = null;
    Set<String> strings = Set.of(), methods = Set.of();
    byte[] bytes;

    Dex(byte[] d) {
      bytes = d;
      format = format(d);
      if (d != null) size = Integer.toString(d.length);
      if (!format.equals("dex")) return;
      checksum = String.format("%08x", u32(d, 8));
      sha1 = hex(d, 12, 32);
      try {
        List<String> s = stringList(d);
        strings = new TreeSet<>(s);
        r8 = marker(s);
        methods = methods(d, s);
      } catch (RuntimeException e) {
        error = "unreadable";
      }
    }
  }

  static String only(Set<String> a, Set<String> b, boolean ok) throws Exception {
    if (!ok) return "unreadable\t-";
    Set<String> o = new TreeSet<>(a); o.removeAll(b);
    return o.size() + "\t" + (o.isEmpty() ? "-" : sha256(o));
  }

  static String profile(byte[] p, Map<String, Entry> entries) {
    if (p == null) return "missing\t-\t-";
    if (p.length < 8) return "not-profile\t-\t-";
    String magic = new String(p, 0, 4, StandardCharsets.ISO_8859_1);
    String ver = new String(p, 4, 3, StandardCharsets.ISO_8859_1);
    if (!ver.matches("[0-9]{3}") || p[7] != 0 || !(magic.equals("pro\0") || magic.equals("prm\0"))) return "not-profile\t-\t-";
    if (!magic.equals("pro\0") || !ver.equals("010")) return ver + "\t-\t-";
    try {
      int n = p[8] & 0xff;
      int raw = (int) u32(p, 9), comp = (int) u32(p, 13);
      if (raw < 0 || raw > MAX_ENTRY || comp < 0 || 17 + comp > p.length) return ver + "\tunparsed\t-";
      Inflater inf = new Inflater();
      inf.setInput(p, 17, comp);
      byte[] d = new byte[raw];
      int got = inf.inflate(d);
      inf.end();
      if (got != raw) return ver + "\tunparsed\t-";
      List<String> sums = new ArrayList<>(), own = new ArrayList<>();
      int at = 0;
      for (int i = 0; i < n; i++) {
        int key = u16(d, at);
        long crc = u32(d, at + 8);
        String name = new String(d, at + 16, key, StandardCharsets.UTF_8);
        at += 16 + key;
        sums.add(String.format("%08x", crc));
        Entry e = name.matches("classes[0-9]*\\.dex") ? entries.get(name) : null;
        own.add(e != null && e.crc == crc ? "own" : "other");
      }
      return ver + "\t" + String.join(",", sums) + "\t" + String.join(",", own);
    } catch (Exception e) {
      return ver + "\tunparsed\t-";
    }
  }

  public static void main(String[] a) throws Exception {
    if (a.length != 3) { System.err.println("usage: MismatchEvidence <first.apk> <second.apk> <out-dir>"); System.exit(2); }
    Path out = Paths.get(a[2]);
    Files.createDirectories(out);
    try (ZipFile z1 = new ZipFile(a[0]); ZipFile z2 = new ZipFile(a[1])) {
      Map<String, Entry> e1 = entries(z1), e2 = entries(z2);
      SortedSet<String> names = new TreeSet<>(e1.keySet());
      names.addAll(e2.keySet());
      int differ = 0;
      try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("entries.tsv")))) {
        w.println("status\tentry\tfirst_size\tfirst_crc32\tsecond_size\tsecond_crc32");
        for (String name : names) {
          Entry x = e1.get(name), y = e2.get(name);
          String st = x == null ? "only-second" : y == null ? "only-first" : x.equals(y) ? "same" : "differs";
          if (!st.equals("same")) differ++;
          w.printf("%s\t%s\t%s\t%s\t%s\t%s%n", st, publicName(name),
              x == null ? "-" : x.size, x == null ? "-" : String.format("%08x", x.crc),
              y == null ? "-" : y.size, y == null ? "-" : String.format("%08x", y.crc));
        }
      }
      try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("dex.tsv")))) {
        w.println("dex\tfirst_format\tfirst_checksum\tfirst_sha1\tfirst_size\tsecond_format\tsecond_checksum\tsecond_sha1\tsecond_size"
            + "\tfirst_differing_offset\tstrings_only_first\tstrings_only_first_sha256\tstrings_only_second\tstrings_only_second_sha256"
            + "\tmethods_only_first\tmethods_only_first_sha256\tmethods_only_second\tmethods_only_second_sha256\tfirst_r8\tsecond_r8");
        for (String name : names) {
          if (!name.matches("classes[0-9]{0,3}\\.dex")) continue;
          Dex d1 = new Dex(read(z1, name)), d2 = new Dex(read(z2, name));
          long first = -1;
          if (d1.bytes != null && d2.bytes != null) {
            int m = Math.min(d1.bytes.length, d2.bytes.length);
            for (int i = 0; i < m; i++) if (d1.bytes[i] != d2.bytes[i]) { first = i; break; }
            if (first < 0 && d1.bytes.length != d2.bytes.length) first = m;
          }
          boolean ok = d1.format.equals("dex") && d2.format.equals("dex") && d1.error == null && d2.error == null;
          w.printf("%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s%n", name,
              d1.format + (d1.error == null ? "" : "-" + d1.error), d1.checksum, d1.sha1, d1.size,
              d2.format + (d2.error == null ? "" : "-" + d2.error), d2.checksum, d2.sha1, d2.size,
              first < 0 ? "-" : first,
              only(d1.strings, d2.strings, ok), only(d2.strings, d1.strings, ok),
              only(d1.methods, d2.methods, ok), only(d2.methods, d1.methods, ok), d1.r8, d2.r8);
        }
      }
      try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("profile.tsv")))) {
        w.println("apk\tentry\tsize\tcrc32\tversion\tembedded_dex_crc32\tembedded_is");
        for (String name : new String[] {"assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm"}) {
          for (int k = 0; k < 2; k++) {
            ZipFile z = k == 0 ? z1 : z2;
            Map<String, Entry> es = k == 0 ? e1 : e2;
            Entry e = es.get(name);
            String parsed = name.endsWith(".prof") ? profile(read(z, name), es) : profm(read(z, name));
            w.printf("%s\t%s\t%s\t%s\t%s%n", k == 0 ? "first" : "second", name,
                e == null ? "-" : e.size, e == null ? "-" : String.format("%08x", e.crc), parsed);
          }
        }
      }
      System.out.println("entries: " + names.size() + ", differing or missing: " + differ);
    }
  }

  static String profm(byte[] p) {
    if (p == null) return "missing\t-\t-";
    if (p.length < 8 || p[0] != 'p' || p[1] != 'r' || p[2] != 'm' || p[3] != 0 || p[7] != 0) return "not-profile\t-\t-";
    String ver = new String(p, 4, 3, StandardCharsets.ISO_8859_1);
    return (ver.matches("[0-9]{3}") ? ver : "not-profile") + "\t-\t-";
  }
}
