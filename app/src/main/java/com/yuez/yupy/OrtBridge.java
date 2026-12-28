package com.yuez.yupy;

import ai.onnxruntime.NodeInfo;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Java side of the Python onnxruntime shim.
 * v2: multiple inputs, multiple outputs (optionally selected by name),
 * float32/float64/int64/int32/int16/int8/uint8/bool tensors.
 * Data crosses as little-endian byte[] blobs, never per-element boxing.
 */
public final class OrtBridge {
    public static final class Result {
        public String name;
        public String type;   // float32/float64/int64/int32/int16/int8/uint8/bool
        public byte[] data;   // little-endian, element type per {@link #type}
        public long[] shape;
    }

    // Lazy: class load (app start) must not load ONNX native
    // libs for users who never run OCR/inference.
    private static volatile OrtEnvironment env;
    private static OrtEnvironment env() {
        OrtEnvironment e = env;
        if (e == null) {
            synchronized (OrtBridge.class) {
                e = env;
                if (e == null) { e = OrtEnvironment.getEnvironment(); env = e; }
            }
        }
        return e;
    }
    private static final ConcurrentHashMap<Long, OrtSession> SESSIONS = new ConcurrentHashMap<>();
    private static final AtomicLong NEXT = new AtomicLong(1);

    private OrtBridge() {}

    private static volatile Context appContext;

    /** Called from YuPyApp.onCreate (every process). */
    public static void init(Context context) {
        if (context != null) appContext = context.getApplicationContext();
    }

    /**
     * Extract a bundled model asset (assets/ddddocr/<name>) to the
     * app-private files dir and return its real path. The ddddocr
     * model ships as an asset (not inside the Chaquopy python zip,
     * which has no real filesystem path), so the Python shim calls
     * this when the package-relative model path does not exist.
     * Only the bare file name is honoured (no path traversal).
     */
    public static synchronized String extractModelAsset(String name)
            throws Exception {
        String base = new File(name).getName();
        if (!base.endsWith(".onnx")) {
            throw new IllegalArgumentException("not a model asset: " + base);
        }
        Context ctx = appContext;
        if (ctx == null) throw new IllegalStateException("OrtBridge not initialised");
        File dir = new File(ctx.getFilesDir(), "ddddocr-models");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("cannot create " + dir);
        }
        File out = new File(dir, base);
        File pack = new File(ctx.getFilesDir(),
                "site-packages/ddddocr-models/" + base);
        if (pack.isFile() && pack.length() > 0) return pack.getAbsolutePath();
        if (!out.isFile() || out.length() == 0) {
            throw new IllegalStateException(
                "未安装 ddddocr 模型包：请到 Pip 页下载「ddddocr 模型包」后重试");
        }
        // Re-extract when missing or when the APK was updated after
        // the cached copy (model may change between versions).
        long apkTime = new File(ctx.getPackageCodePath()).lastModified();
        if (false) {
            File tmp = new File(dir, base + ".tmp");
            try (InputStream in = ctx.getAssets().open("ddddocr/" + base);
                 FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
            }
            if (!tmp.renameTo(out)) {
                throw new IllegalStateException("cannot install model " + base);
            }
        }
        return out.getAbsolutePath();
    }

    public static long create(String modelPath) throws Exception {
        // vc377: each session holds native model memory;
        // unbounded create() OOMs. Caller must close().
        if (SESSIONS.size() >= 16) {
            throw new IllegalStateException(
                    "ORT 会话已达上限 16，先 close 释放");
        }
        OrtSession session;
        try (OrtSession.SessionOptions opts =
                new OrtSession.SessionOptions()) {
            opts.setIntraOpNumThreads(2);
            session = env().createSession(modelPath, opts);
        }
        long id = NEXT.getAndIncrement();
        SESSIONS.put(id, session);
        return id;
    }

    private static String meta(Map<String, NodeInfo> infos) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, NodeInfo> e : infos.entrySet()) {
            TensorInfo t = (TensorInfo) e.getValue().getInfo();
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append("|tensor(")
              .append(t.type.name().toLowerCase(java.util.Locale.ROOT)).append(")|");
            long[] shape = t.getShape();
            for (int i = 0; i < shape.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(shape[i]);
            }
        }
        return sb.toString();
    }

    public static String inputMeta(long id) throws Exception {
        return meta(SESSIONS.get(id).getInputInfo());
    }

    public static String outputMeta(long id) throws Exception {
        return meta(SESSIONS.get(id).getOutputInfo());
    }

    /** Legacy single-input float32 entry (kept for compatibility). */
    public static Result runFloat(long id, String inputName, byte[] data, long[] shape)
            throws Exception {
        StringBuilder dims = new StringBuilder();
        for (int i = 0; i < shape.length; i++) {
            if (i > 0) dims.append(',');
            dims.append(shape[i]);
        }
        String meta = inputName + "\tfloat32\t" + dims + "\t0\t" + data.length;
        return runEncoded(id, meta, data, "")[0];
    }

    /**
     * Multi-input / multi-output run.
     *
     * @param meta one line per input: name \t type \t shapeCsv \t offset \t length
     *             (offset/length address into {@code blob}, little-endian)
     * @param outputNamesCsv comma-separated output names to return, in order;
     *                       empty means every model output in declaration order
     */
    public static Result[] runEncoded(long id, String meta, byte[] blob,
                                      String outputNamesCsv) throws Exception {
        OrtSession session = SESSIONS.get(id);
        if (session == null) throw new IllegalStateException("session closed");
        Map<String, OnnxTensor> inputs = new LinkedHashMap<>();
        try {
            for (String line : meta.split("\n")) {
                if (line.isEmpty()) continue;
                String[] f = line.split("\t", -1);
                String name = f[0];
                String type = f[1];
                long[] shape = parseShape(f[2]);
                int offset = Integer.parseInt(f[3]);
                int length = Integer.parseInt(f[4]);
                ByteBuffer raw = ByteBuffer.wrap(blob, offset, length)
                        .order(ByteOrder.LITTLE_ENDIAN);
                inputs.put(name, makeTensor(type, raw, shape));
            }
            List<String> wanted = new ArrayList<>();
            if (outputNamesCsv != null && !outputNamesCsv.isEmpty()) {
                for (String n : outputNamesCsv.split(",")) {
                    if (!n.isEmpty()) wanted.add(n);
                }
            } else {
                wanted.addAll(session.getOutputInfo().keySet());
            }
            try (OrtSession.Result res = session.run(
                    inputs, new LinkedHashSet<>(wanted))) {
                Result[] out = new Result[wanted.size()];
                for (int i = 0; i < wanted.size(); i++) {
                    String name = wanted.get(i);
                    OnnxValue value = res.get(name).orElseThrow(() ->
                            new IllegalArgumentException("no such output: " + name));
                    out[i] = convert(name, value);
                }
                return out;
            }
        } finally {
            for (OnnxTensor t : inputs.values()) {
                try { t.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static long[] parseShape(String csv) {
        if (csv == null || csv.isEmpty()) return new long[0]; // scalar
        String[] parts = csv.split(",");
        long[] shape = new long[parts.length];
        for (int i = 0; i < parts.length; i++) shape[i] = Long.parseLong(parts[i]);
        return shape;
    }

    private static OnnxTensor makeTensor(String type, ByteBuffer raw, long[] shape)
            throws Exception {
        switch (type) {
            case "float32":
                return OnnxTensor.createTensor(env(), raw.asFloatBuffer(), shape);
            case "float64":
                return OnnxTensor.createTensor(env(), raw.asDoubleBuffer(), shape);
            case "int64":
                return OnnxTensor.createTensor(env(), raw.asLongBuffer(), shape);
            case "int32":
                return OnnxTensor.createTensor(env(), raw.asIntBuffer(), shape);
            case "int16":
                return OnnxTensor.createTensor(env(), raw.asShortBuffer(), shape);
            case "int8":
                return OnnxTensor.createTensor(env(), raw, shape,
                        ai.onnxruntime.OnnxJavaType.INT8);
            case "uint8":
                return OnnxTensor.createTensor(env(), raw, shape,
                        ai.onnxruntime.OnnxJavaType.UINT8);
            case "bool":
                return OnnxTensor.createTensor(env(), raw, shape,
                        ai.onnxruntime.OnnxJavaType.BOOL);
            default:
                throw new IllegalArgumentException("unsupported input type: " + type);
        }
    }

    private static Result convert(String name, OnnxValue value) throws Exception {
        if (!(value instanceof OnnxTensor)) {
            throw new IllegalArgumentException(
                    "output " + name + " is not a tensor ("
                            + value.getType() + "); bridge supports tensors only");
        }
        OnnxTensor out = (OnnxTensor) value;
        TensorInfo info = out.getInfo();
        Result r = new Result();
        r.name = name;
        r.shape = info.getShape();
        switch (info.type) {
            case FLOAT: {
                r.type = "float32";
                FloatBuffer ob = out.getFloatBuffer();
                ByteBuffer bb = alloc(ob.remaining() * 4);
                bb.asFloatBuffer().put(ob);
                r.data = bb.array();
                break;
            }
            case DOUBLE: {
                r.type = "float64";
                DoubleBuffer ob = out.getDoubleBuffer();
                ByteBuffer bb = alloc(ob.remaining() * 8);
                bb.asDoubleBuffer().put(ob);
                r.data = bb.array();
                break;
            }
            case INT64: {
                r.type = "int64";
                LongBuffer ob = out.getLongBuffer();
                ByteBuffer bb = alloc(ob.remaining() * 8);
                bb.asLongBuffer().put(ob);
                r.data = bb.array();
                break;
            }
            case INT32: {
                r.type = "int32";
                IntBuffer ob = out.getIntBuffer();
                ByteBuffer bb = alloc(ob.remaining() * 4);
                bb.asIntBuffer().put(ob);
                r.data = bb.array();
                break;
            }
            case INT16:
            case FLOAT16:
            case BFLOAT16: {
                r.type = info.type == ai.onnxruntime.OnnxJavaType.INT16
                        ? "int16" : "float16";
                ShortBuffer ob = out.getShortBuffer();
                ByteBuffer bb = alloc(ob.remaining() * 2);
                bb.asShortBuffer().put(ob);
                r.data = bb.array();
                break;
            }
            case INT8:
            case UINT8:
            case BOOL: {
                r.type = info.type.name().toLowerCase(java.util.Locale.ROOT);
                ByteBuffer ob = out.getByteBuffer();
                byte[] data = new byte[ob.remaining()];
                ob.get(data);
                r.data = data;
                break;
            }
            default:
                throw new IllegalArgumentException(
                        "unsupported output type " + info.type + " for " + name);
        }
        return r;
    }

    private static ByteBuffer alloc(int bytes) {
        return ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    public static void close(long id) {
        OrtSession s = SESSIONS.remove(id);
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
    }
}
