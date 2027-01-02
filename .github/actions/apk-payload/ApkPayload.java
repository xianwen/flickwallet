import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public class ApkPayload {
    static final byte[] MAGIC = "APK Sig Block 42".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    static final int V2 = 0x7109871a, PADDING = 0x42726577, PAGE = 4096;

    static void fail(String m) { System.err.println("ApkPayload: " + m); System.exit(1); }

    static ByteBuffer le(byte[] d) { return ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN); }

    static int eocd(byte[] d) {
        for (int i = d.length - 22; i >= Math.max(0, d.length - 22 - 65535); i--) {
            ByteBuffer b = le(d);
            if (b.getInt(i) == 0x06054b50 && i + 22 + (b.getShort(i + 20) & 0xffff) == d.length) return i;
        }
        fail("no end of central directory record");
        return -1;
    }

    static long cdOffset(byte[] d, int e) {
        long off = le(d).getInt(e + 16) & 0xffffffffL;
        long size = le(d).getInt(e + 12) & 0xffffffffL;
        if (off == 0xffffffffL || size == 0xffffffffL || off + size != e) fail("central directory is not right before its end record (zip64 or data after it)");
        return off;
    }

    static void noV1(byte[] d, int e, String what) {
        ByteBuffer b = le(d);
        int p = (int) cdOffset(d, e);
        while (p < e) {
            if (b.getInt(p) != 0x02014b50) fail(what + ": malformed central directory");
            int n = b.getShort(p + 28) & 0xffff, x = b.getShort(p + 30) & 0xffff, c = b.getShort(p + 32) & 0xffff;
            String name = new String(d, p + 46, n, java.nio.charset.StandardCharsets.UTF_8);
            String up = name.toUpperCase(java.util.Locale.ROOT);
            if (up.startsWith("META-INF/") && (up.endsWith(".SF") || up.endsWith(".RSA") || up.endsWith(".DSA") || up.endsWith(".EC")))
                fail(what + " has a v1 signature file " + name);
            p += 46 + n + x + c;
        }
        if (p != e) fail(what + ": malformed central directory");
    }

    static boolean hasBlock(byte[] d, long cd) {
        return cd >= 32 && Arrays.equals(Arrays.copyOfRange(d, (int) cd - 16, (int) cd), MAGIC);
    }

    public static void main(String[] a) throws Exception {
        if (a.length == 2 && a[0].equals("unsigned")) {
            byte[] d = Files.readAllBytes(Path.of(a[1]));
            int e = eocd(d);
            if (hasBlock(d, cdOffset(d, e))) fail(a[1] + " has an APK Signing Block");
            noV1(d, e, a[1]);
            System.out.println("unsigned: " + a[1]);
            return;
        }
        if (a.length != 3 || !a[0].equals("equal")) {
            System.err.println("usage: ApkPayload unsigned <apk> | equal <signed> <unsigned>");
            System.exit(2);
        }
        byte[] s = Files.readAllBytes(Path.of(a[1])), u = Files.readAllBytes(Path.of(a[2]));
        int e = eocd(s);
        long cd = cdOffset(s, e);
        if (!hasBlock(s, cd)) fail(a[1] + " has no APK Signing Block");
        noV1(s, e, a[1]);
        ByteBuffer b = le(s);
        long size = b.getLong((int) cd - 24);
        long start = cd - size - 8;
        if (size < 24 || start < 0 || b.getLong((int) start) != size) fail("malformed APK Signing Block");
        boolean v2 = false;
        long p = start + 8;
        while (p < cd - 24) {
            long len = b.getLong((int) p);
            if (len < 4 || p + 8 + len > cd - 24) fail("malformed APK Signing Block entry");
            int id = b.getInt((int) p + 8);
            if (id == V2) { if (v2) fail("two v2 blocks"); v2 = true; }
            else if (id != PADDING) fail(String.format("unexpected signing block entry 0x%08x (only v2 and padding)", id));
            p += 8 + len;
        }
        if (p != cd - 24 || !v2) fail("the APK Signing Block holds no v2 signature");
        long uc = cdOffset(u, eocd(u));
        long pad = (PAGE - uc % PAGE) % PAGE;
        if (start != uc + pad) fail("the APK Signing Block does not start at the unsigned central directory offset plus the page padding (" + start + " != " + uc + " + " + pad + ")");
        for (long i = uc; i < start; i++) if (s[(int) i] != 0) fail("nonzero byte at " + i + " in the padding before the APK Signing Block");
        int cut = (int) (cd - uc);
        byte[] r = new byte[s.length - cut];
        System.arraycopy(s, 0, r, 0, (int) uc);
        System.arraycopy(s, (int) cd, r, (int) uc, s.length - (int) cd);
        le(r).putInt(e - cut + 16, (int) uc);
        if (!Arrays.equals(r, u)) fail(a[1] + " without its signing block differs from " + a[2]);
        System.out.println("payload equal: " + a[1] + " = " + a[2] + " + v2 signature");
    }
}
