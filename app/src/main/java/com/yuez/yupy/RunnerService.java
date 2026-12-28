package com.yuez.yupy;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;

import java.io.File;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Runs user Python code in the :run process. Stopping = killing this
 * process, which reliably terminates even infinite loops.
 */
public class RunnerService extends Service {
    public static volatile String guiStateJson = "";
    /** Set by bridge.closeGui() (tkinter destroy()); GuiActivity
     *  polls and finishes itself. */
    public static volatile boolean guiCloseRequested = false;
    // Batch337: window generation so a stale onDestroy from the
    // previous GUI/game window cannot close the next one
    // (sequential game -> kivy in one script exited instantly).
    public static volatile int guiGeneration = 0;
    public static final int MSG_RUN = 1;
    public static final int MSG_REPL_START = 2;
    public static final int MSG_REPL_LINE = 3;
    public static final int MSG_INPUT = 4;
    public static final int MSG_STOP = 5;
    /** Like MSG_RUN plus "breakpoints" (comma line numbers). */
    public static final int MSG_DEBUG_RUN = 6;
    /** Bundle "command": continue / step / next / return / stop. */
    public static final int MSG_DEBUG_CMD = 7;
    /** Ctrl-C at REPL prompt: drop half-typed block, keep session. */
    public static final int MSG_REPL_RESET = 8;

    public static final int MSG_OUTPUT = 101;
    public static final int MSG_INPUT_REQUEST = 102;
    public static final int MSG_EXIT = 103;
    public static final int MSG_REPL_MORE = 104;
    /** Bundle "json": pause payload from runner.debug_run. */
    public static final int MSG_DEBUG_PAUSE = 105;

    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    // vc376: both queues were unbounded -- a stuck program (never
    // reading stdin) plus type-ahead / AI-fed input, or repeated
    // debug step taps while paused, grew them without limit in
    // the :run process. Bounded offer drops the oldest line and
    // reports how many were dropped; EOF is never dropped.
    static final int INPUT_QUEUE_CAP = 512;
    static final int DEBUG_QUEUE_CAP = 64;
    private final BlockingQueue<String> inputQueue = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> debugQueue = new LinkedBlockingQueue<>();

    /** Offer keeping at most cap entries; returns dropped count.
     *  The EOF sentinel evicts older input instead of being lost:
     *  losing it would hang input() forever instead of EOFError. */
    static int offerBounded(BlockingQueue<String> q, String item,
                            int cap) {
        int dropped = 0;
        while (q.size() >= cap) {
            if (q.poll() == null) break;
            dropped++;
        }
        q.offer(item);
        return dropped;
    }
    private volatile boolean debugPaused;
    private volatile Messenger client;
    // Owner of the run currently executing on exec (single thread).
    // Output/EXIT go to the run's own client, captured at enqueue
    // time: a later MSG_RUN from another client (jedi headless vs
    // user console) must not steal the first run's output, and its
    // timeout MSG_STOP must not kill the user's program.
    private volatile Messenger activeClient;
    private volatile Messenger replClient;
    private final java.util.Set<android.os.IBinder> pendingClients =
            java.util.Collections.synchronizedSet(
                    new java.util.HashSet<>());
    private final java.util.Set<android.os.IBinder> cancelledClients =
            java.util.Collections.synchronizedSet(
                    new java.util.HashSet<>());

    private static boolean sameClient(Messenger a, Messenger b) {
        return a != null && b != null
                && a.getBinder() == b.getBinder();
    }

    private void sendTo(Messenger c, int what, BundleFiller filler) {
        if (c == null) return;
        Message m = Message.obtain(null, what);
        Bundle b = new Bundle();
        if (filler != null) filler.fill(b);
        m.setData(b);
        try { c.send(m); } catch (RemoteException ignored) {}
    }
    private PyObject repl;
    // Output coalescing/backpressure: print floods used to become
    // one Binder message per write, flooding the main Looper so
    // input/stop events starved. Aggregate to ~32K or 30ms, cap
    // the queue by dropping oldest lines with a visible marker.
    private final StringBuilder outBuffer = new StringBuilder();
    private final java.util.concurrent.ScheduledExecutorService outTimer =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "yupy-out-flush");
                t.setDaemon(true);
                return t;
            });
    private java.util.concurrent.ScheduledFuture<?> outFlushTask;
    private long outDropped;
    private synchronized void flushOutputBuffer() {
        if (outFlushTask != null) { outFlushTask.cancel(false); outFlushTask = null; }
        if (outBuffer.length() == 0 && outDropped == 0) return;
        String text = (outDropped > 0
                ? "\n[输出过多，已省略 " + outDropped + " 字符]\n" : "")
                + outBuffer.toString();
        outBuffer.setLength(0);
        outDropped = 0;
        int max = 32768, start = 0;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + max);
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            final String chunk = text.substring(start, end);
            send(MSG_OUTPUT, b -> b.putString("text", chunk));
            start = end;
        }
    }

    /** Called from Python (runner.py) on the executor thread. */
    public class Bridge {
        public void onOutput(String s) {
            if (s == null || s.isEmpty()) return;
            synchronized (RunnerService.this) {
                outBuffer.append(s);
                if (outBuffer.length() > 524288) {
                    int cut = outBuffer.length() - 524288;
                    while (cut < outBuffer.length() && outBuffer.charAt(cut) != '\n') cut++;
                    cut = Math.min(cut + 1, outBuffer.length());
                    outDropped += cut;
                    outBuffer.delete(0, cut);
                }
                if (outBuffer.length() >= 32768) {
                    flushOutputBuffer();
                } else if (outFlushTask == null) {
                    outFlushTask = outTimer.schedule(
                            RunnerService.this::flushOutputBuffer,
                            30, java.util.concurrent.TimeUnit.MILLISECONDS);
                }
            }
        }

        public String requestInput(String prompt) {
            flushOutputBuffer();
            send(MSG_INPUT_REQUEST, b -> b.putString("prompt", prompt));
            try {
                return inputQueue.take();
            } catch (InterruptedException e) {
                // EOF sentinel: input() raises EOFError instead of
                // silently returning an empty line.
                return "\u0000EOF";
            }
        }

        /** Called from Python when the debugger pauses; the traced
         *  thread then blocks in waitDebugCommand(). */
        public void onDebugPause(String json) {
            flushOutputBuffer();
            debugPaused = true;
            send(MSG_DEBUG_PAUSE, b -> b.putString("json", json));
        }

        /** pynova_gui: open the real GUI window (same process).
         *  State travels through this static holder: polling the
         *  Python module from GuiActivity returned an empty item
         *  list on real devices (blank window, Yue screenshot). */
        public int openGui(String json) {
            guiCloseRequested = false;
            int gen = ++guiGeneration;
            guiStateJson = json == null ? "" : json;
            android.content.Intent intent = new android.content.Intent(
                    RunnerService.this, GuiActivity.class);
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra("gui_state", guiStateJson);
            intent.putExtra("gui_gen", gen);
            startActivity(intent);
            return gen;
        }

        public void updateGui(String json) {
            guiStateJson = json == null ? "" : json;
        }

        public void closeGui() {
            guiCloseRequested = true;
        }

        public String waitDebugCommand() {
            try {
                return debugQueue.take();
            } catch (InterruptedException e) {
                return "stop";
            } finally {
                debugPaused = false;
            }
        }
    }

    private interface BundleFiller { void fill(Bundle b); }

    private void send(int what, BundleFiller filler) {
        Messenger c = client;
        if (c == null) return;
        Message m = Message.obtain(null, what);
        Bundle b = new Bundle();
        if (filler != null) filler.fill(b);
        m.setData(b);
        try { c.send(m); } catch (RemoteException ignored) {}
    }

    private final Handler handler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            final Messenger sender = msg.replyTo;
            Bundle data = msg.getData();
            switch (msg.what) {
                case MSG_RUN:
                case MSG_DEBUG_RUN: {
                    // Run config bundle: path, workDir, sitePackages,
                    // args (ArrayList<String> argv), env (JSON string),
                    // cwd, ompThreads; debug adds breakpoints (comma
                    // line numbers, entries may be "file.py:12").
                    final boolean debug = msg.what == MSG_DEBUG_RUN;
                    String path = data.getString("path", "");
                    String workDir = data.getString("workDir", "");
                    String site = data.getString("sitePackages", "");
                    java.util.ArrayList<String> argv = data.getStringArrayList("args");
                    String env = data.getString("env", "");
                    String cwd = data.getString("cwd", "");
                    String breakpoints = data.getString("breakpoints", "");
                    int omp = data.getInt("ompThreads", 0);
                    debugPaused = false;
                    final Messenger owner = sender;
                    if (owner != null) {
                        pendingClients.add(owner.getBinder());
                    }
                    exec.execute(() -> {
                        if (owner != null) {
                            pendingClients.remove(owner.getBinder());
                            if (cancelledClients.remove(
                                    owner.getBinder())) {
                                sendTo(owner, MSG_EXIT,
                                        b -> b.putInt("code", 130));
                                return;
                            }
                        }
                        // Clear stale input only when this run
                        // actually starts: clearing at enqueue time
                        // wiped input typed for the program still
                        // running ahead in the queue.
                        debugQueue.clear();
                        inputQueue.clear();
                        activeClient = owner;
                        client = owner;
                        int code;
                        try {
                            PyObject runner = Python.getInstance().getModule("runner");
                            String[] argvArray = argv == null
                                    ? new String[0] : argv.toArray(new String[0]);
                            PyObject result = debug
                                    ? runner.callAttr("debug_run", new Bridge(), path, workDir, site,
                                            breakpoints, argvArray, env, cwd, omp)
                                    : runner.callAttr("run_file", new Bridge(), path, workDir, site,
                                            argvArray, omp, env, cwd);
                            code = result.toInt();
                        } catch (Throwable t) {
                            send(MSG_OUTPUT, b -> b.putString("text", "解释器错误: " + t + "\n"));
                            code = 1;
                        }
                        final int exitCode = code;
                        flushOutputBuffer();
                        sendTo(owner, MSG_EXIT,
                                b -> b.putInt("code", exitCode));
                        if (sameClient(activeClient, owner)) {
                            activeClient = null;
                        }
                        // Fresh interpreter for the next run: end this
                        // process, but only when nothing is queued or
                        // in a REPL session. A queued second run starts
                        // on exec immediately; killing on a timer would
                        // murder it mid-run (and headless callers would
                        // retry, re-running side effects). The queued
                        // run's own finish re-checks and kills then.
                        new Handler(Looper.getMainLooper()).postDelayed(() -> {
                            if (pendingClients.isEmpty()
                                    && activeClient == null
                                    && replClient == null) {
                                android.os.Process.killProcess(
                                        android.os.Process.myPid());
                            }
                        }, 500);
                    });
                    break;
                }
                case MSG_DEBUG_CMD: {
                    String command = data.getString("command", "continue");
                    if (debugPaused) {
                        offerBounded(debugQueue, command,
                                DEBUG_QUEUE_CAP);
                    } else if ("stop".equals(command)
                            && (sender == null
                                    || sameClient(sender, activeClient))) {
                        // Not paused (running / stuck): killing the
                        // process is the only reliable stop. Only
                        // the run's owner may stop it.
                        android.os.Process.killProcess(android.os.Process.myPid());
                    }
                    // Other commands while running are dropped, so a
                    // stale step can never fire at the next pause.
                    break;
                }
                case MSG_REPL_START: {
                    String workDir = data.getString("workDir", "");
                    String site = data.getString("sitePackages", "");
                    int omp = data.getInt("ompThreads", 0);
                    String name = data.getString("interpreterName", "PyNova Python " + BuildConfig.PY_VERSION);
                    final Messenger owner = sender;
                    if (owner != null) {
                        pendingClients.add(owner.getBinder());
                    }
                    exec.execute(() -> {
                        if (owner != null) {
                            pendingClients.remove(owner.getBinder());
                            if (cancelledClients.remove(
                                    owner.getBinder())) {
                                sendTo(owner, MSG_EXIT,
                                        bb -> bb.putInt("code", 130));
                                return;
                            }
                        }
                        inputQueue.clear();
                        replClient = owner;
                        client = owner;
                        try {
                            PyObject runner = Python.getInstance().getModule("runner");
                            repl = runner.callAttr("Repl", new Bridge(), workDir, site, omp);
                            send(MSG_OUTPUT, b -> b.putString("text",
                                    name + "\n输入代码回车执行，试试 print(1 + 1)\n>>> "));
                            send(MSG_REPL_MORE, b -> b.putBoolean("more", false));
                        } catch (Throwable t) {
                            send(MSG_OUTPUT, b -> b.putString("text", "解释器启动失败: " + t + "\n"));
                        }
                    });
                    break;
                }
                case MSG_REPL_LINE: {
                    String line = data.getString("line", "");
                    final Messenger owner = sender;
                    exec.execute(() -> {
                        if (owner != null && replClient != null
                                && !sameClient(owner, replClient)) {
                            sendTo(owner, MSG_OUTPUT, b -> b.putString(
                                    "text", "REPL 正被其他会话占用\n"));
                            sendTo(owner, MSG_REPL_MORE,
                                    b -> b.putBoolean("more", false));
                            return;
                        }
                        client = replClient != null ? replClient : owner;
                        boolean more = false;
                        try {
                            if (repl != null) more = repl.callAttr("push", line).toBoolean();
                        } catch (Throwable t) {
                            send(MSG_OUTPUT, b -> b.putString("text", "错误: " + t + "\n"));
                        }
                        final boolean m = more;
                        // Bridge output is coalesced for 30ms; the
                        // prompt must not overtake it, or it lands
                        // before the result (">>> 42" on one line).
                        flushOutputBuffer();
                        send(MSG_OUTPUT, b -> b.putString("text", m ? "... " : ">>> "));
                        send(MSG_REPL_MORE, b -> b.putBoolean("more", m));
                    });
                    break;
                }
                case MSG_REPL_RESET: {
                    final Messenger owner = sender;
                    exec.execute(() -> {
                        if (owner != null && replClient != null
                                && !sameClient(owner, replClient)) return;
                        try {
                            if (repl != null) repl.callAttr("reset");
                        } catch (Throwable ignored) {}
                        send(MSG_REPL_MORE,
                                b -> b.putBoolean("more", false));
                    });
                    break;
                }
                case MSG_INPUT:
                    // Only the executing run / REPL owner may feed
                    // stdin; a queued or stale client's input/EOF
                    // must not reach the current program.
                    if (sender == null
                            || sameClient(sender, activeClient)
                            || (activeClient == null
                                    && sameClient(sender, replClient))) {
                        int droppedIn = offerBounded(inputQueue,
                                data.getBoolean("eof", false)
                                        ? "\u0000EOF"
                                        : data.getString("text", ""),
                                INPUT_QUEUE_CAP);
                        if (droppedIn > 0) {
                            send(MSG_OUTPUT, b -> b.putString("text",
                                    "[输入过多，已丢弃最早的 "
                                            + droppedIn + " 行]\n"));
                        }
                    }
                    break;
                case MSG_STOP:
                    // Only the executing run's owner (or a REPL
                    // owner closing its session) may kill the
                    // process. A queued run's owner cancels its
                    // own pending run instead. A stale timeout
                    // from another client is ignored, so it can
                    // never kill the user's program.
                    if (sender == null
                            || sameClient(sender, activeClient)
                            || (activeClient == null
                                    && sameClient(sender, replClient))) {
                        android.os.Process.killProcess(
                                android.os.Process.myPid());
                    } else if (pendingClients.contains(
                            sender.getBinder())) {
                        cancelledClients.add(sender.getBinder());
                    }
                    break;
                default:
                    super.handleMessage(msg);
            }
        }
    };

    private final Messenger messenger = new Messenger(handler);

    @Override
    public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    @Override
    public void onDestroy() {
        exec.shutdownNow();
        outTimer.shutdownNow();
        super.onDestroy();
    }

    public static String sitePackagesPath(android.content.Context c) {
        File d = new File(c.getFilesDir(), "site-packages");
        if (!d.exists()) d.mkdirs();
        return d.getAbsolutePath();
    }
}
