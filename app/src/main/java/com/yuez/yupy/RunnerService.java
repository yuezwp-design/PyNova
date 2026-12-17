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
    public static final int MSG_RUN = 1;
    public static final int MSG_REPL_START = 2;
    public static final int MSG_REPL_LINE = 3;
    public static final int MSG_INPUT = 4;
    public static final int MSG_STOP = 5;
    /** Like MSG_RUN plus "breakpoints" (comma line numbers). */
    public static final int MSG_DEBUG_RUN = 6;
    /** Bundle "command": continue / step / next / return / stop. */
    public static final int MSG_DEBUG_CMD = 7;

    public static final int MSG_OUTPUT = 101;
    public static final int MSG_INPUT_REQUEST = 102;
    public static final int MSG_EXIT = 103;
    public static final int MSG_REPL_MORE = 104;
    /** Bundle "json": pause payload from runner.debug_run. */
    public static final int MSG_DEBUG_PAUSE = 105;

    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final BlockingQueue<String> inputQueue = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> debugQueue = new LinkedBlockingQueue<>();
    private volatile boolean debugPaused;
    private volatile Messenger client;
    private PyObject repl;

    /** Called from Python (runner.py) on the executor thread. */
    public class Bridge {
        public void onOutput(String s) {
            // Keep each Binder transaction well under the size limit,
            // without splitting a surrogate pair across chunks.
            int max = 32768;
            int start = 0;
            while (start < s.length()) {
                int end = Math.min(s.length(), start + max);
                if (end < s.length()
                        && Character.isHighSurrogate(s.charAt(end - 1))) {
                    end--;
                }
                final String chunk = s.substring(start, end);
                send(MSG_OUTPUT, b -> b.putString("text", chunk));
                start = end;
            }
            if (s.isEmpty()) send(MSG_OUTPUT, b -> b.putString("text", ""));
        }

        public String requestInput(String prompt) {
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
            debugPaused = true;
            send(MSG_DEBUG_PAUSE, b -> b.putString("json", json));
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
            if (msg.replyTo != null) client = msg.replyTo;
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
                    debugQueue.clear();
                    debugPaused = false;
                    exec.execute(() -> {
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
                        send(MSG_EXIT, b -> b.putInt("code", exitCode));
                        // Fresh interpreter for the next run: end this process.
                        new Handler(Looper.getMainLooper()).postDelayed(
                                () -> android.os.Process.killProcess(android.os.Process.myPid()), 500);
                    });
                    break;
                }
                case MSG_DEBUG_CMD: {
                    String command = data.getString("command", "continue");
                    if (debugPaused) {
                        debugQueue.offer(command);
                    } else if ("stop".equals(command)) {
                        // Not paused (running / stuck): killing the
                        // process is the only reliable stop.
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
                    String name = data.getString("interpreterName", "PyNova Python 3.12");
                    exec.execute(() -> {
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
                    exec.execute(() -> {
                        boolean more = false;
                        try {
                            if (repl != null) more = repl.callAttr("push", line).toBoolean();
                        } catch (Throwable t) {
                            send(MSG_OUTPUT, b -> b.putString("text", "错误: " + t + "\n"));
                        }
                        final boolean m = more;
                        send(MSG_OUTPUT, b -> b.putString("text", m ? "... " : ">>> "));
                        send(MSG_REPL_MORE, b -> b.putBoolean("more", m));
                    });
                    break;
                }
                case MSG_INPUT:
                    inputQueue.offer(data.getBoolean("eof", false)
                            ? "\u0000EOF" : data.getString("text", ""));
                    break;
                case MSG_STOP:
                    android.os.Process.killProcess(android.os.Process.myPid());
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
        super.onDestroy();
    }

    public static String sitePackagesPath(android.content.Context c) {
        File d = new File(c.getFilesDir(), "site-packages");
        if (!d.exists()) d.mkdirs();
        return d.getAbsolutePath();
    }
}
