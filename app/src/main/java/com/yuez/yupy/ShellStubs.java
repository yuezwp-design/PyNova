package com.yuez.yupy;

import android.content.Context;

import java.io.File;

/**
 * Wrapper scripts in filesDir/bin, prepended to PATH for every shell
 * PyNova spawns (terminal, run_terminal_command, start_process).
 *
 * There is no standalone python/pip/git/zip process to exec (the
 * interpreter lives in the :run process and git/zip are not
 * bundled), so these stubs exist so a shell script or sub-process
 * calling them gets a clear, recognisable failure instead of a
 * silent "command not found" or, worse, a fake success:
 * - the explanation goes to stderr (>&2), prefixed 错误：;
 * - the exit code is 127 (the conventional command-not-found code),
 *   so $? / exitCode in tool results is non-zero and identifiable;
 * - each message names the working alternative inside PyNova.
 *
 * Direct terminal input never reaches the python/pip stubs:
 * TerminalActivity intercepts python/pip first and really runs
 * them. git/zip typed directly do reach the stub, by design.
 *
 * `which` is stubbed too (D8): plain `which python` used to print
 * the stub path and look like a real interpreter exists. The which
 * stub names stub hits as 提示桩 (not a real program) and delegates
 * every other name to the system which. `command -v` is a shell
 * builtin and cannot be stubbed via PATH, so the tool layer
 * (BuiltinTools.run_terminal_command / ExtraRunTools.start_process)
 * annotates its result via stubNoteFor() instead.
 */
final class ShellStubs {
    /** Conventional "command not found" exit code. */
    static final int EXIT_NOT_IMPLEMENTED = 127;

    private ShellStubs() {}

    private static String stub(String... lines) {
        StringBuilder sb = new StringBuilder("#!/system/bin/sh\n");
        for (String line : lines) {
            sb.append("printf '%s\\n' '").append(line).append("' >&2\n");
        }
        sb.append("exit ").append(EXIT_NOT_IMPLEMENTED).append('\n');
        return sb.toString();
    }

    static final String PYTHON = stub(
            "错误：PyNova 没有独立的 python 进程，脚本/子进程里调用 python 无法真执行（退出码 127）。",
            "替代：在 PyNova 终端里直接输入 python、python 文件.py 或 python -c 代码（终端内置执行），或用 AI 工具 run_python_code / run_python_file。");
    static final String PIP = stub(
            "错误：PyNova 没有独立的 pip 进程，脚本/子进程里调用 pip 无法真执行（退出码 127）。",
            "替代：在 PyNova 终端里直接输入 pip list / pip install 包名（终端内置执行），或用 AI 工具 pip_install / Pip 装包页。");
    static final String GIT = stub(
            "错误：PyNova 未内置 git，终端里无法执行 git 命令（退出码 127）。",
            "替代：用文件管理器/项目页管理文件，或在电脑上 git 后把项目文件夹拷进 PyNova 项目目录。");
    /** Names that resolve to a PyNova hint stub, not a real program. */
    static final String[] STUB_NAMES = {
            "python", "python3", "pip", "pip3", "git", "zip"};

    static boolean isStubName(String name) {
        if (name == null) return false;
        String base = name.trim();
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        for (String n : STUB_NAMES) if (n.equals(base)) return true;
        return false;
    }

    /**
     * Note for a shell command that asks where a stub lives
     * (`which python`, `command -v pip`, possibly in a compound
     * command), or null when the command does not probe a stub.
     * The probe output alone (a bin/ path) reads as "installed";
     * this says plainly that it is a hint stub, not a real program.
     */
    static String stubNoteFor(String command) {
        if (command == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?:^|[;&|]|&&|\\|\\|)\s*(?:which|command\\s+-v|type)"
                        + "\\s+([^;&|\\n]+)")
                .matcher(command);
        java.util.List<String> hits = new java.util.ArrayList<>();
        while (m.find()) {
            for (String tok : m.group(1).trim().split("\\s+")) {
                String t = tok.replaceAll("^[('\"']+|[)'\"']+$", "");
                if (isStubName(t) && !hits.contains(t)) hits.add(t);
            }
        }
        if (hits.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("注意：");
        for (int i = 0; i < hits.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(hits.get(i));
        }
        sb.append(" 在 PyNova 里是提示桩（filesDir/bin 下的提示脚本），"
                + "不是真程序：直接执行只会打印中文提示并以 127 退出。"
                + "python/pip 在终端里直接输入可真执行，"
                + "或用 AI 工具 run_python_code / pip_install；"
                + "git/zip 未内置。");
        return sb.toString();
    }

    // which wrapper: stub names get an explicit 提示桩 line, other
    // names delegate to the system which so behaviour is unchanged.
    static final String WHICH =
            "#!/system/bin/sh\n"
            + "dir=$(dirname \"$0\")\n"
            + "status=0\n"
            + "for name in \"$@\"; do\n"
            + "  case \"$name\" in\n"
            + "    python|python3|pip|pip3|git|zip)\n"
            + "      printf '%s 是 PyNova 提示桩（%s/%s），不是真程序：执行只会打印提示并以 127 退出；python/pip 在终端直接输入可真执行，git/zip 未内置。\\n' \"$name\" \"$dir\" \"$name\"\n"
            + "      ;;\n"
            + "    -*)\n"
            + "      if [ -x /system/bin/which ]; then /system/bin/which \"$@\"; exit $?; fi\n"
            + "      ;;\n"
            + "    *)\n"
            + "      if [ -x /system/bin/which ]; then\n"
            + "        /system/bin/which \"$name\" || status=1\n"
            + "      else\n"
            + "        command -v \"$name\" || status=1\n"
            + "      fi\n"
            + "      ;;\n"
            + "  esac\n"
            + "done\n"
            + "exit $status\n";

    static final String ZIP = stub(
            "错误：PyNova 未内置 zip 命令，终端里无法执行 zip（退出码 127）。",
            "替代：压缩用 Python 标准库 zipfile（终端输入 python 后 import zipfile），解压可用 unzip 命令或 AI 工具 unzip_file。");

    /** Write/refresh all stubs; returns the bin dir for PATH. */
    static File ensureBin(Context ctx) {
        File bin = new File(ctx.getFilesDir(), "bin");
        try {
            if (!bin.exists()) bin.mkdirs();
            String[][] wrappers = {
                    {"python", PYTHON}, {"python3", PYTHON},
                    {"pip", PIP}, {"pip3", PIP},
                    {"git", GIT}, {"zip", ZIP}, {"which", WHICH}};
            for (String[] w : wrappers) {
                File f = new File(bin, w[0]);
                // Write-if-changed: ensureBin runs on every shell
                // spawn, and rewriting 7 files each time is pure
                // flash wear + latency when nothing changed.
                boolean same = false;
                try {
                    same = f.isFile() && f.length() == w[1].getBytes(
                            java.nio.charset.StandardCharsets.UTF_8).length
                            && w[1].equals(Io.read(f));
                } catch (Exception ignored) {
                }
                if (!same) Io.write(f, w[1]);
                // Private app dir: owner-only, and tighten files
                // created by older builds on every refresh.
                f.setReadable(false, false);
                f.setExecutable(false, false);
                f.setReadable(true, true);
                f.setExecutable(true, true);
            }
        } catch (Exception ignored) {
            // Stubs are a courtesy; a write failure must not break
            // the shell itself.
        }
        return bin;
    }

    /** PATH value with the stub bin first. */
    static String pathWithStubs(Context ctx, String oldPath) {
        File bin = ensureBin(ctx);
        return bin.getAbsolutePath() + ":"
                + (oldPath == null || oldPath.isEmpty()
                        ? "/system/bin:/system/xbin" : oldPath);
    }
}
