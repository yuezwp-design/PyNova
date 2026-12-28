package com.yuez.yupy;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import com.android.apksig.ApkSigner;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * On-device APK packaging: takes the PyNova pack-template APK,
 * rewrites package name / label / version in its binary manifest,
 * swaps launcher icons, injects the user project under
 * assets/pynova_app/, re-zips with .so alignment and signs with a
 * persistent locally generated key (apksig v1+v2+v3).
 */
public final class ApkPackager {
    public interface Progress {
        void onProgress(int percent, String stage);
    }

    public static final class Config {
        public String appName;
        public String packageName;
        public String versionName = "1.0";
        public int versionCode = 1;
        public Bitmap icon;                 // nullable -> generated
        public File projectDir;             // contains main.py etc.
        public File templateApk;
        public File outputApk;
    }

    private ApkPackager() {}

    public static File templateDir(Context c) {
        return new File(c.getFilesDir(), "packtemplate");
    }

    public static File templateApk(Context c, boolean arm64) {
        return new File(templateDir(c),
                arm64 ? "template-arm64.apk" : "template-arm32.apk");
    }

    public static boolean isArm64() {
        // Emulators report x86_64 first but run arm64 via
        // translation; any arm64 support means arm64 template.
        for (String abi : android.os.Build.SUPPORTED_ABIS) {
            if (abi.contains("arm64")) return true;
        }
        return !"armeabi-v7a".equals(BuildConfig.APP_ABI);
    }

    // ------------------------------------------------------------ pack

    // Hard caps so a hostile/corrupt template or a huge project
    // cannot OOM the packer (audit medium-9).
    private static final long MAX_TEMPLATE_ENTRY = 64L * 1048576;
    private static final long MAX_TEMPLATE_TOTAL = 256L * 1048576;
    private static final int MAX_TEMPLATE_ENTRIES = 4000;
    private static final long MAX_PROJECT_FILE = 32L * 1048576;
    private static final long MAX_PROJECT_TOTAL = 64L * 1048576;
    private static final int MAX_PROJECT_FILES = 2000;

    public static void pack(Context ctx, Config cfg, Progress progress)
            throws Exception {
        if (cfg.versionCode < 1) {
            throw new IllegalStateException("版本号必须 >= 1");
        }
        if (cfg.versionName == null || cfg.versionName.trim().isEmpty()) {
            throw new IllegalStateException("版本名不能为空");
        }
        if (progress != null) progress.onProgress(2, "读取模板");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        Map<String, Boolean> stored = new HashMap<>();
        long templateTotal = 0;
        try (ZipFile zip = new ZipFile(cfg.templateApk)) {
            if (zip.size() > MAX_TEMPLATE_ENTRIES) {
                throw new IllegalStateException("模板条目过多");
            }
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String name = e.getName();
                if (name.contains("..") || name.startsWith("/")
                        || name.startsWith("\\")) {
                    throw new IllegalStateException("模板含非法条目：" + name);
                }
                if (e.getSize() > MAX_TEMPLATE_ENTRY) {
                    throw new IllegalStateException("模板条目过大：" + name);
                }
                templateTotal += Math.max(0, e.getSize());
                if (templateTotal > MAX_TEMPLATE_TOTAL) {
                    throw new IllegalStateException("模板总大小超限");
                }
                if (name.startsWith("META-INF/")
                        && (name.endsWith(".SF") || name.endsWith(".RSA")
                        || name.endsWith(".DSA") || name.endsWith(".EC")
                        || name.equals("META-INF/MANIFEST.MF"))) {
                    continue;
                }
                if (name.startsWith("assets/pynova_app/")) continue;
                try (InputStream in = zip.getInputStream(e)) {
                    entries.put(name, readAll(in, MAX_TEMPLATE_ENTRY));
                }
                stored.put(name, e.getMethod() == ZipEntry.STORED);
            }
        }

        if (progress != null) progress.onProgress(15, "改包名和应用名");
        byte[] manifest = entries.get("AndroidManifest.xml");
        if (manifest == null) throw new IllegalStateException("模板缺少清单");
        entries.put("AndroidManifest.xml", AxmlEditor.rewrite(manifest,
                cfg.packageName, cfg.appName, cfg.versionName,
                cfg.versionCode));

        if (progress != null) progress.onProgress(25, "生成图标");
        Bitmap icon = cfg.icon != null ? cfg.icon
                : generateIcon(cfg.appName);
        Map<String, Integer> densities = new LinkedHashMap<>();
        densities.put("mipmap-mdpi", 48);
        densities.put("mipmap-hdpi", 72);
        densities.put("mipmap-xhdpi", 96);
        densities.put("mipmap-xxhdpi", 144);
        densities.put("mipmap-xxxhdpi", 192);
        for (String path : new ArrayList<>(entries.keySet())) {
            if (!path.startsWith("res/mipmap-")
                    || !path.endsWith("/ic_launcher.png")) continue;
            for (Map.Entry<String, Integer> d : densities.entrySet()) {
                if (path.contains(d.getKey())) {
                    entries.put(path,
                            pngBytes(scale(icon, d.getValue())));
                }
            }
        }

        if (progress != null) progress.onProgress(35, "注入工程文件");
        List<File> files = new ArrayList<>();
        collect(cfg.projectDir, files);
        if (files.size() > MAX_PROJECT_FILES) {
            throw new IllegalStateException("工程文件过多（上限 "
                    + MAX_PROJECT_FILES + "）");
        }
        long projectTotal = 0;
        for (File f : files) {
            if (f.length() > MAX_PROJECT_FILE) {
                throw new IllegalStateException("工程文件过大："
                        + f.getName() + "（单文件上限 32 MB）");
            }
            projectTotal += f.length();
            if (projectTotal > MAX_PROJECT_TOTAL) {
                throw new IllegalStateException("工程总大小超限（上限 64 MB）");
            }
            String rel = cfg.projectDir.toURI().relativize(f.toURI())
                    .getPath();
            if (rel.equals("project.json")) continue;
            try (InputStream in = new FileInputStream(f)) {
                entries.put("assets/pynova_app/" + rel,
                        readAll(in, MAX_PROJECT_FILE));
            }
        }
        if (!entries.containsKey("assets/pynova_app/main.py")) {
            throw new IllegalStateException("工程缺少 main.py");
        }

        if (progress != null) progress.onProgress(50, "打包 APK");
        File unsigned = new File(cfg.outputApk.getParentFile(),
                cfg.outputApk.getName() + ".unsigned");
        // vc367: sign into a .tmp sibling and rename over the
        // output only on success. The old flow deleted the
        // previous good APK before signing, so a sign failure
        // (or process death) destroyed it and left a partial
        // output plus the .unsigned intermediate behind.
        File signedTmp = new File(cfg.outputApk.getParentFile(),
                cfg.outputApk.getName() + ".tmp");
        try {
            writeAlignedZip(entries, stored, unsigned);

            if (progress != null) progress.onProgress(80, "签名");
            KeyMaterial key = loadOrCreateKey(ctx);
            if (key.regenerated && progress != null) {
                progress.onProgress(82,
                        "签名密钥损坏已重新生成，签名已变（旧包需卸载重装）");
            }
            ApkSigner.SignerConfig signer = new ApkSigner.SignerConfig.Builder(
                    "pynova", key.privateKey,
                    Collections.singletonList(key.certificate)).build();
            cfg.outputApk.getParentFile().mkdirs();
            if (signedTmp.exists()) signedTmp.delete();
            new ApkSigner.Builder(Collections.singletonList(signer))
                    .setInputApk(unsigned)
                    .setOutputApk(signedTmp)
                    .setV1SigningEnabled(true)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .setMinSdkVersion(24)
                    .build()
                    .sign();
            if (!signedTmp.renameTo(cfg.outputApk)) {
                // Same-directory rename should not fail; only
                // now is the old output expendable.
                if (cfg.outputApk.exists()) cfg.outputApk.delete();
                if (!signedTmp.renameTo(cfg.outputApk)) {
                    throw new IllegalStateException(
                            "打包产物写入失败：" + cfg.outputApk.getName());
                }
            }
        } finally {
            unsigned.delete();
            if (signedTmp.exists()) signedTmp.delete();
        }
        if (progress != null) progress.onProgress(100, "完成");
    }

    private static void collect(File dir, List<File> out)
            throws Exception {
        collect(dir, out, 0);
    }

    private static void collect(File dir, List<File> out, int depth)
            throws Exception {
        // Enforce caps during collection, not after: a tree
        // with a million files (or a deep symlink-free nest)
        // must fail fast instead of building the whole list.
        if (depth > 24) {
            throw new IllegalStateException("工程目录嵌套太深");
        }
        File[] children = dir.listFiles();
        if (children == null) return;
        Arrays.sort(children, (a, b) -> a.getName().compareTo(b.getName()));
        for (File f : children) {
            // Never follow symlinks out of the project and never
            // bundle hidden files (.git, .env, editor state).
            if (Io.isSymlink(f) || f.getName().startsWith(".")) continue;
            if (f.isDirectory()) {
                collect(f, out, depth + 1);
            } else if (!f.getName().endsWith(".pyc")) {
                out.add(f);
                if (out.size() > MAX_PROJECT_FILES) {
                    throw new IllegalStateException("工程文件过多（上限 "
                            + MAX_PROJECT_FILES + "）");
                }
            }
        }
    }

    /** Bounded read: declared zip/file sizes can lie or grow
     *  mid-read, so the cap is enforced on actual bytes. */
    private static byte[] readAll(InputStream in, long cap)
            throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[32768];
        int n;
        long total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > cap) {
                throw new IllegalStateException(
                        "文件过大（上限 " + (cap / 1048576) + " MB）");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static Bitmap scale(Bitmap src, int size) {
        return Bitmap.createScaledBitmap(src, size, size, true);
    }

    private static byte[] pngBytes(Bitmap bmp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        return out.toByteArray();
    }

    public static Bitmap generateIcon(String appName) {
        int size = 192;
        Bitmap bmp = Bitmap.createBitmap(size, size,
                Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xFF191A18);
        canvas.drawRoundRect(new RectF(0, 0, size, size),
                size / 5f, size / 5f, paint);
        String letter = "P";
        if (appName != null && !appName.trim().isEmpty()) {
            letter = appName.trim().substring(0, 1)
                        .toUpperCase(java.util.Locale.ROOT);
        }
        paint.setColor(0xFFA18B4E);
        paint.setTextSize(size * 0.52f);
        paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        paint.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = paint.getFontMetrics();
        canvas.drawText(letter, size / 2f,
                size / 2f - (fm.ascent + fm.descent) / 2f, paint);
        return bmp;
    }

    // ------------------------------------------------- aligned zip out

    /** Writes a zip keeping .so / resources.arsc stored and aligned
     *  (4096 / 4) so the result passes zipalign checks. */
    private static void writeAlignedZip(Map<String, byte[]> entries,
            Map<String, Boolean> storedHint, File out) throws Exception {
        try (OutputStream os = new FileOutputStream(out)) {
            List<Object[]> central = new ArrayList<>();
            long offset = 0;
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                String name = e.getKey();
                byte[] data = e.getValue();
                // extractNativeLibs is on in the template, so .so
                // can be deflated (21MB -> ~12MB); only arsc stored.
                boolean store = name.equals("resources.arsc");
                byte[] payload = data;
                int method = 0;
                if (!store) {
                    Deflater def = new Deflater(Deflater.BEST_SPEED, true);
                    def.setInput(data);
                    def.finish();
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[32768];
                    while (!def.finished()) {
                        int n = def.deflate(buf);
                        bos.write(buf, 0, n);
                    }
                    def.end();
                    payload = bos.toByteArray();
                    method = 8;
                    if (payload.length >= data.length) {
                        payload = data;
                        method = 0;
                        store = true;
                    }
                }
                CRC32 crc = new CRC32();
                crc.update(data);
                byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
                int align = name.endsWith(".so") ? 4096
                        : name.equals("resources.arsc") ? 4 : 1;
                int headerLen = 30 + nameBytes.length;
                int extraLen = 0;
                if (align > 1) {
                    long dataStart = offset + headerLen;
                    long rem = dataStart % align;
                    if (rem != 0) extraLen = (int) (align - rem);
                    // extra field needs at least 4 bytes header
                    if (extraLen > 0 && extraLen < 4) extraLen += align;
                }
                ByteBuffer local = ByteBuffer.allocate(30 + nameBytes.length
                        + extraLen).order(ByteOrder.LITTLE_ENDIAN);
                local.putInt(0x04034b50);
                local.putShort((short) 20);
                local.putShort((short) 0x0800); // UTF-8 names
                local.putShort((short) method);
                local.putShort((short) 0);
                local.putShort((short) 0x21);   // 1980-01-01
                local.putInt((int) crc.getValue());
                local.putInt(payload.length);
                local.putInt(data.length);
                local.putShort((short) nameBytes.length);
                local.putShort((short) extraLen);
                local.put(nameBytes);
                if (extraLen > 0) {
                    local.putShort((short) 0xFFFF);
                    local.putShort((short) (extraLen - 4));
                    for (int i = 4; i < extraLen; i++) local.put((byte) 0);
                }
                os.write(local.array());
                os.write(payload);
                central.add(new Object[]{nameBytes, method, crc.getValue(),
                        payload.length, data.length, offset});
                offset += local.array().length + payload.length;
            }
            long centralStart = offset;
            for (Object[] c : central) {
                byte[] nameBytes = (byte[]) c[0];
                ByteBuffer cen = ByteBuffer.allocate(46 + nameBytes.length)
                        .order(ByteOrder.LITTLE_ENDIAN);
                cen.putInt(0x02014b50);
                cen.putShort((short) 20);
                cen.putShort((short) 20);
                cen.putShort((short) 0x0800);
                cen.putShort((short) (int) c[1]);
                cen.putShort((short) 0);
                cen.putShort((short) 0x21);
                cen.putInt((int) (long) c[2]);
                cen.putInt((int) c[3]);
                cen.putInt((int) c[4]);
                cen.putShort((short) nameBytes.length);
                cen.putShort((short) 0); // extra
                cen.putShort((short) 0); // comment
                cen.putShort((short) 0); // disk
                cen.putShort((short) 0); // internal attrs
                cen.putInt(0);           // external attrs
                cen.putInt((int) (long) c[5]);
                cen.put(nameBytes);
                os.write(cen.array());
                offset += cen.array().length;
            }
            ByteBuffer end = ByteBuffer.allocate(22)
                    .order(ByteOrder.LITTLE_ENDIAN);
            end.putInt(0x06054b50);
            end.putShort((short) 0);
            end.putShort((short) 0);
            end.putShort((short) central.size());
            end.putShort((short) central.size());
            end.putInt((int) (offset - centralStart));
            end.putInt((int) centralStart);
            end.putShort((short) 0);
            os.write(end.array());
        }
    }

    // ------------------------------------------------------------ keys

    private static final class KeyMaterial {
        PrivateKey privateKey;
        X509Certificate certificate;
        boolean regenerated;
    }

    private static void writeAtomic(File dest, byte[] bytes)
            throws Exception {
        File tmp = new File(dest.getParentFile(),
                dest.getName() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes);
            out.flush();
        }
        if (!tmp.renameTo(dest)) {
            // Same-directory rename should not fail; fall back to
            // delete+rename rather than leaving a torn key file.
            dest.delete();
            if (!tmp.renameTo(dest)) {
                throw new IllegalStateException("密钥写入失败");
            }
        }
    }

    private static KeyMaterial loadOrCreateKey(Context ctx) throws Exception {
        File dir = new File(ctx.getFilesDir(), "packaging");
        dir.mkdirs();
        File keyFile = new File(dir, "signing-key.pkcs8");
        File certFile = new File(dir, "signing-cert.der");
        KeyMaterial km = new KeyMaterial();
        if (keyFile.isFile() && certFile.isFile()) {
            try {
                byte[] keyBytes;
                byte[] certBytes;
                try (InputStream in = new FileInputStream(keyFile)) {
                    keyBytes = readAll(in, 1048576);
                }
                try (InputStream in = new FileInputStream(certFile)) {
                    certBytes = readAll(in, 1048576);
                }
                km.privateKey = KeyFactory.getInstance("RSA")
                        .generatePrivate(
                                new PKCS8EncodedKeySpec(keyBytes));
                km.certificate = (X509Certificate) CertificateFactory
                        .getInstance("X.509").generateCertificate(
                                new ByteArrayInputStream(certBytes));
                if (km.certificate == null) {
                    throw new IllegalStateException("证书损坏");
                }
                return km;
            } catch (Exception bad) {
                // Corrupt key material must not brick packaging
                // forever: back the bad files up and regenerate.
                // The signature changes, so the caller warns the
                // user that old installs need uninstalling first.
                String stamp = String.valueOf(
                        System.currentTimeMillis());
                keyFile.renameTo(new File(dir,
                        "signing-key.pkcs8.bad-" + stamp));
                certFile.renameTo(new File(dir,
                        "signing-cert.der.bad-" + stamp));
                km.regenerated = true;
            }
        }
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair pair = gen.generateKeyPair();
        byte[] cert = selfSignedCert(pair);
        writeAtomic(keyFile, pair.getPrivate().getEncoded());
        writeAtomic(certFile, cert);
        km.privateKey = pair.getPrivate();
        km.certificate = (X509Certificate) CertificateFactory
                .getInstance("X.509").generateCertificate(
                        new ByteArrayInputStream(cert));
        return km;
    }

    /** Minimal DER encoder for a self-signed X.509 v3 certificate. */
    private static byte[] selfSignedCert(KeyPair pair) throws Exception {
        byte[] name = der(0x30, der(0x31, der(0x30, concat(
                derOid(new int[]{2, 5, 4, 3}),
                der(0x0C, "PyNova Packaged".getBytes(
                        StandardCharsets.UTF_8))))));
        long now = System.currentTimeMillis();
        byte[] validity = der(0x30, concat(
                derUtc(new Date(now - 86400000L)),
                derUtc(new Date(now + 20L * 365 * 86400000L))));
        byte[] algId = der(0x30, concat(
                derOid(new int[]{1, 2, 840, 113549, 1, 1, 11}),
                new byte[]{0x05, 0x00}));
        byte[] tbs = der(0x30, concat(
                der(0xA0, derInt(BigInteger.valueOf(2))),
                derInt(BigInteger.valueOf(now)),
                algId,
                name,
                validity,
                name,
                pair.getPublic().getEncoded()));
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(pair.getPrivate());
        sig.update(tbs);
        byte[] signature = sig.sign();
        return der(0x30, concat(tbs, algId,
                der(0x03, concat(new byte[]{0}, signature))));
    }

    private static byte[] derUtc(Date d) {
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(
                "yyMMddHHmmss'Z'", java.util.Locale.US);
        fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return der(0x17, fmt.format(d).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] derInt(BigInteger v) {
        return der(0x02, v.toByteArray());
    }

    private static byte[] derOid(int[] parts) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(parts[0] * 40 + parts[1]);
        for (int i = 2; i < parts.length; i++) {
            int v = parts[i];
            int[] stack = new int[5];
            int n = 0;
            stack[n++] = v & 0x7F;
            v >>>= 7;
            while (v > 0) {
                stack[n++] = 0x80 | (v & 0x7F);
                v >>>= 7;
            }
            for (int j = n - 1; j >= 0; j--) body.write(stack[j]);
        }
        return der(0x06, body.toByteArray());
    }

    private static byte[] der(int tag, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        if (body.length < 128) {
            out.write(body.length);
        } else if (body.length < 256) {
            out.write(0x81);
            out.write(body.length);
        } else {
            out.write(0x82);
            out.write(body.length >> 8);
            out.write(body.length & 0xFF);
        }
        out.write(body, 0, body.length);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    // ------------------------------------------------------ AXML edit

    /**
     * Rewrites package / versionCode / versionName on &lt;manifest&gt;
     * and the literal label on &lt;application&gt; in a binary
     * AndroidManifest.xml by appending strings to its string pool.
     */
    static final class AxmlEditor {
        static byte[] rewrite(byte[] axml, String pkg, String label,
                String versionName, int versionCode) throws Exception {
            ByteBuffer buf = ByteBuffer.wrap(axml)
                    .order(ByteOrder.LITTLE_ENDIAN);
            if ((buf.getShort(0) & 0xFFFF) != 0x0003) {
                throw new IllegalStateException("清单格式不对");
            }
            // Locate string pool chunk (first chunk after file header).
            int headerSize = buf.getShort(2) & 0xFFFF;
            int poolOff = headerSize;
            if ((buf.getShort(poolOff) & 0xFFFF) != 0x0001) {
                throw new IllegalStateException("清单缺少字符串池");
            }
            int poolHeader = buf.getShort(poolOff + 2) & 0xFFFF;
            int poolSize = buf.getInt(poolOff + 4);
            int stringCount = buf.getInt(poolOff + 8);
            int styleCount = buf.getInt(poolOff + 12);
            int flags = buf.getInt(poolOff + 16);
            int stringsStart = buf.getInt(poolOff + 20);
            boolean utf8 = (flags & 0x100) != 0;
            List<String> strings = new ArrayList<>();
            for (int i = 0; i < stringCount; i++) {
                int off = poolOff + stringsStart
                        + buf.getInt(poolOff + poolHeader + i * 4);
                strings.add(utf8 ? readUtf8(buf, off)
                        : readUtf16(buf, off));
            }
            int pkgIdx = addString(strings, pkg);
            int labelIdx = addString(strings, label);
            int verNameIdx = addString(strings, versionName);
            int manifestIdx = strings.indexOf("manifest");
            int appIdx = strings.indexOf("application");
            int packageAttr = strings.indexOf("package");
            int labelAttr = strings.indexOf("label");
            int versionCodeAttr = strings.indexOf("versionCode");
            int versionNameAttr = strings.indexOf("versionName");
            int debuggableAttr = strings.indexOf("debuggable");

            // Rebuild pool chunk.
            byte[] newPool = buildPool(strings, utf8, styleCount);
            int delta = newPool.length - poolSize;
            byte[] out = new byte[axml.length + delta];
            System.arraycopy(axml, 0, out, 0, poolOff);
            System.arraycopy(newPool, 0, out, poolOff, newPool.length);
            System.arraycopy(axml, poolOff + poolSize, out,
                    poolOff + newPool.length,
                    axml.length - poolOff - poolSize);
            ByteBuffer ob = ByteBuffer.wrap(out)
                    .order(ByteOrder.LITTLE_ENDIAN);
            ob.putInt(4, out.length);

            // Walk chunks after the pool, patching start elements.
            int pos = poolOff + newPool.length;
            while (pos + 8 <= out.length) {
                int type = ob.getShort(pos) & 0xFFFF;
                int chunkHeader = ob.getShort(pos + 2) & 0xFFFF;
                int chunkSize = ob.getInt(pos + 4);
                if (chunkSize < 8) break;
                if (type == 0x0102) { // start element
                    int nameIdx = ob.getInt(pos + 20);
                    int attrStart = ob.getShort(pos + 24) & 0xFFFF;
                    int attrCount = ob.getShort(pos + 28) & 0xFFFF;
                    int attrsOff = pos + 16 + attrStart;
                    for (int i = 0; i < attrCount; i++) {
                        int a = attrsOff + i * 20;
                        int attrName = ob.getInt(a + 4);
                        if (nameIdx == manifestIdx
                                && attrName == packageAttr) {
                            setStringAttr(ob, a, pkgIdx);
                        } else if (nameIdx == manifestIdx
                                && attrName == versionNameAttr) {
                            setStringAttr(ob, a, verNameIdx);
                        } else if (nameIdx == manifestIdx
                                && attrName == versionCodeAttr) {
                            ob.putInt(a + 8, -1);
                            ob.putShort(a + 12, (short) 8);
                            ob.put(a + 14, (byte) 0);
                            ob.put(a + 15, (byte) 0x10); // int dec
                            ob.putInt(a + 16, versionCode);
                        } else if (nameIdx == appIdx
                                && attrName == labelAttr) {
                            setStringAttr(ob, a, labelIdx);
                        } else if (nameIdx == appIdx
                                && debuggableAttr >= 0
                                && attrName == debuggableAttr) {
                            // Packaged apps are never debuggable,
                            // whatever the template claimed.
                            ob.putInt(a + 8, -1);
                            ob.putShort(a + 12, (short) 8);
                            ob.put(a + 14, (byte) 0);
                            ob.put(a + 15, (byte) 0x12); // boolean
                            ob.putInt(a + 16, 0);
                        }
                    }
                }
                pos += chunkSize;
            }
            return out;
        }

        private static void setStringAttr(ByteBuffer ob, int a, int idx) {
            ob.putInt(a + 8, idx);          // rawValue
            ob.putShort(a + 12, (short) 8); // typed value size
            ob.put(a + 14, (byte) 0);
            ob.put(a + 15, (byte) 0x03);    // TYPE_STRING
            ob.putInt(a + 16, idx);
        }

        private static int addString(List<String> strings, String s) {
            int i = strings.indexOf(s);
            if (i >= 0) return i;
            strings.add(s);
            return strings.size() - 1;
        }

        private static String readUtf8(ByteBuffer buf, int off) {
            int[] p = {off};
            readLen8(buf, p); // utf16 length
            int len = readLen8(buf, p);
            byte[] bytes = new byte[len];
            for (int i = 0; i < len; i++) bytes[i] = buf.get(p[0] + i);
            return new String(bytes, StandardCharsets.UTF_8);
        }

        private static int readLen8(ByteBuffer buf, int[] p) {
            int b = buf.get(p[0]++) & 0xFF;
            if ((b & 0x80) != 0) {
                b = ((b & 0x7F) << 8) | (buf.get(p[0]++) & 0xFF);
            }
            return b;
        }

        private static String readUtf16(ByteBuffer buf, int off) {
            int len = buf.getShort(off) & 0xFFFF;
            int p = off + 2;
            if ((len & 0x8000) != 0) {
                len = ((len & 0x7FFF) << 16)
                        | (buf.getShort(p) & 0xFFFF);
                p += 2;
            }
            byte[] bytes = new byte[len * 2];
            for (int i = 0; i < bytes.length; i++) {
                bytes[i] = buf.get(p + i);
            }
            return new String(bytes, StandardCharsets.UTF_16LE);
        }

        private static byte[] buildPool(List<String> strings, boolean utf8,
                int styleCount) throws Exception {
            // We drop styles (manifest pools have none in practice);
            // styleCount is preserved as 0 in the rebuilt chunk.
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            int[] offsets = new int[strings.size()];
            for (int i = 0; i < strings.size(); i++) {
                offsets[i] = data.size();
                String s = strings.get(i);
                if (utf8) {
                    byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
                    writeLen8(data, s.length());
                    writeLen8(data, bytes.length);
                    data.write(bytes);
                    data.write(0);
                } else {
                    byte[] bytes = s.getBytes(StandardCharsets.UTF_16LE);
                    int len = s.length();
                    if (len >= 0x8000) {
                        writeShort(data, 0x8000 | (len >> 16));
                        writeShort(data, len & 0xFFFF);
                    } else {
                        writeShort(data, len);
                    }
                    data.write(bytes);
                    writeShort(data, 0);
                }
            }
            while (data.size() % 4 != 0) data.write(0);
            int headerSize = 28;
            int stringsStart = headerSize + strings.size() * 4;
            int total = stringsStart + data.size();
            ByteBuffer pool = ByteBuffer.allocate(total)
                    .order(ByteOrder.LITTLE_ENDIAN);
            pool.putShort((short) 0x0001);
            pool.putShort((short) headerSize);
            pool.putInt(total);
            pool.putInt(strings.size());
            pool.putInt(0);
            pool.putInt(utf8 ? 0x100 : 0);
            pool.putInt(stringsStart);
            pool.putInt(0);
            for (int off : offsets) pool.putInt(off);
            pool.put(data.toByteArray());
            return pool.array();
        }

        private static void writeLen8(ByteArrayOutputStream out, int len) {
            if (len >= 0x80) out.write(0x80 | (len >> 8));
            out.write(len & 0xFF);
        }

        private static void writeShort(ByteArrayOutputStream out, int v) {
            out.write(v & 0xFF);
            out.write((v >> 8) & 0xFF);
        }
    }
}
