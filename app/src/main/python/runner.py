import ast
import builtins
import code
import glob
import importlib.abc
import io
import json
import linecache
import os
import re
import shlex
import sys
import threading
import traceback
import warnings

__all__ = ["run_file", "debug_run", "Repl", "lint_file"]

_RUNNER_FILE = os.path.abspath(__file__)
_EOF_SENTINEL = "\x00EOF"
_EOF_MESSAGE = "没有预置 stdin，input() 无输入可用（工具调用时传 stdin 参数）"
_MP_MESSAGE = "Android 内嵌环境不支持 multiprocessing 多进程，请用 threading 并发替代"
_bridge = None


# ---------------------------------------------------------------------------
# Real text IO over the Java bridge.
#
# sys.stdout/stderr/stdin are genuine io.TextIOWrapper objects wrapping a
# BufferedWriter/BufferedReader over a RawIOBase sink/source, so fileno()
# raises io.UnsupportedOperation, .buffer accepts bytes, reconfigure()
# works, isatty() is False, seekable() is False, encoding is utf-8.
# write_through keeps print() output immediate like the old writer did;
# users can reconfigure(line_buffering=..., write_through=...) themselves.
# ---------------------------------------------------------------------------

class _RawOutput(io.RawIOBase):
    def __init__(self, bridge, name):
        self._bridge = bridge
        self.name = name

    def writable(self):
        return True

    def readable(self):
        return False

    def seekable(self):
        return False

    def isatty(self):
        return False

    def write(self, b):
        if self.closed:
            raise ValueError("I/O operation on closed file.")
        data = bytes(b)
        if data:
            # The bridge carries Java strings; undecodable bytes written
            # via .buffer become U+FFFD instead of crashing the console.
            self._bridge.onOutput(data.decode("utf-8", "replace"))
        return len(data)


class _RawInput(io.RawIOBase):
    """Line source fed by bridge.requestInput, one line per read.

    EOF (the bridge sentinel) is sticky like a pipe at EOF: further
    reads return b"" instead of prompting again.
    """

    def __init__(self, bridge):
        self._bridge = bridge
        self.name = "<stdin>"
        self._pending = b""
        self._eof = False

    def readable(self):
        return True

    def writable(self):
        return False

    def seekable(self):
        return False

    def isatty(self):
        return False

    def readinto(self, b):
        if self.closed:
            raise ValueError("I/O operation on closed file.")
        if not self._pending and not self._eof:
            value = self._bridge.requestInput("")
            if value is None or value == _EOF_SENTINEL:
                self._eof = True
            else:
                self._pending = (str(value) + "\n").encode("utf-8", "replace")
        if not self._pending:
            return 0
        n = min(len(b), len(self._pending))
        b[:n] = self._pending[:n]
        self._pending = self._pending[n:]
        return n


class _ConsoleBufferedWriter(io.BufferedWriter):
    """BufferedWriter that flushes to the bridge on every write, so
    print(..., end="") shows immediately like a terminal instead of
    sitting in an 8 KiB buffer until exit."""

    def write(self, b):
        n = super().write(b)
        self.flush()
        return n

    def writelines(self, lines):
        super().writelines(lines)
        self.flush()


def _make_output(bridge, name):
    raw = _RawOutput(bridge, name)
    return io.TextIOWrapper(_ConsoleBufferedWriter(raw), encoding="utf-8",
                            errors="strict", line_buffering=True,
                            write_through=True)


def _make_input(bridge):
    raw = _RawInput(bridge)
    return io.TextIOWrapper(io.BufferedReader(raw), encoding="utf-8",
                            errors="strict")


def _input(prompt=""):
    if prompt:
        sys.stdout.write(str(prompt))
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.flush()
        except Exception:
            pass
    line = sys.stdin.readline()
    if line == "":
        raise EOFError(_EOF_MESSAGE)
    if line.endswith("\n"):
        line = line[:-1]
        if line.endswith("\r"):
            line = line[:-1]
    return line


def _flush_outputs():
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.flush()
        except Exception:
            pass


# ---------------------------------------------------------------------------
# Guard rails: no separate interpreter process, no git, no multiprocessing.
# System commands (sh/ls/echo ...) still run for real. Only the invoked
# program name is classified, so `echo python` and `ls python.py` pass.
# ---------------------------------------------------------------------------

_PYTHON_RE = re.compile(r"pythonw?(\d+(\.\d+)*)?(\.exe)?$")
_PIP_RE = re.compile(r"pip(\d+(\.\d+)*)?(\.exe)?$")
_GIT_RE = re.compile(r"git(\.exe)?$")
_SHELLS = {"sh", "bash", "zsh", "dash", "ash", "ksh"}
_PREFIXES = {"env", "command", "exec", "nohup", "sudo", "time", "nice",
             "stdbuf", "xargs"}


def _basename(token):
    token = str(token).strip().strip("'\"")
    return token.replace("\\", "/").rstrip("/").rsplit("/", 1)[-1].lower()


def _classify(token):
    """Return 'python' / 'pip' / 'git' if token invokes one, else None."""
    if token is None:
        return None
    text = str(token)
    exe = sys.executable or ""
    if exe and text == exe:
        return "python"
    base = _basename(text)
    if _PYTHON_RE.match(base) or base in ("py", "py.exe"):
        return "python"
    if exe and "python" in _basename(exe) and base == _basename(exe):
        return "python"
    if _PIP_RE.match(base):
        return "pip"
    if _GIT_RE.match(base):
        return "git"
    return None


def _raise_blocked(kind, via):
    if kind == "python":
        raise FileNotFoundError(
            "PyNova 内嵌 Python 无独立解释器进程，%s 调 python 不可用，"
            "请直接 import 或用工具 run_python_code" % via)
    if kind == "pip":
        raise FileNotFoundError(
            "PyNova 内嵌 Python 无独立解释器进程，%s 调 pip 不可用，"
            "请在 Pip 页安装，或用工具 pip_install" % via)
    if kind == "git":
        raise FileNotFoundError(
            "PyNova 内嵌环境无 git，%s 调 git 不可用，"
            "请改用下载 zip 解压等方式获取代码" % via)


def _guard_tokens(tokens, via):
    tokens = [str(t) for t in tokens]
    i = 0
    while i < len(tokens):
        token = tokens[i]
        base = _basename(token)
        if re.match(r"[A-Za-z_]\w*=", token):
            i += 1
            continue
        if base in _PREFIXES:
            i += 1
            # Skip simple options of the prefix (env -i, sudo -u root...).
            while i < len(tokens) and tokens[i].startswith("-") \
                    and tokens[i] != "-":
                i += 2 if tokens[i] in ("-u", "--user") else 1
            continue
        break
    if i >= len(tokens):
        return
    kind = _classify(tokens[i])
    if kind:
        _raise_blocked(kind, via)
    if _basename(tokens[i]) in _SHELLS and "-c" in tokens[i + 1:]:
        j = tokens.index("-c", i + 1)
        if j + 1 < len(tokens):
            _guard_shell(tokens[j + 1], via)


def _guard_shell(command, via):
    command = str(command)
    for inner in re.findall(r"\$\(\s*([^\s;|&)]+)", command):
        kind = _classify(inner)
        if kind:
            _raise_blocked(kind, via)
    for inner in re.findall(r"`\s*([^\s;|&`]+)", command):
        kind = _classify(inner)
        if kind:
            _raise_blocked(kind, via)
    for segment in re.split(r"\|\||&&|[;|\n]", command):
        segment = segment.strip().lstrip("({ ")
        if not segment:
            continue
        try:
            tokens = shlex.split(segment)
        except ValueError:
            tokens = segment.split()
        if tokens:
            _guard_tokens(tokens, via)


def _guard_command(args, shell, executable, via):
    if executable is not None:
        kind = _classify(os.fspath(executable)
                          if not isinstance(executable, str) else executable)
        if kind:
            _raise_blocked(kind, via)
    if isinstance(args, (str, bytes, os.PathLike)):
        text = os.fspath(args)
        if isinstance(text, bytes):
            text = text.decode("utf-8", "replace")
        if shell:
            _guard_shell(text, via)
        else:
            kind = _classify(text)
            if kind:
                _raise_blocked(kind, via)
    elif args is not None:
        tokens = []
        for arg in args:
            value = os.fspath(arg) if isinstance(arg, os.PathLike) else arg
            if isinstance(value, bytes):
                value = value.decode("utf-8", "replace")
            tokens.append(str(value))
        if tokens:
            _guard_tokens(tokens, via)


def _patch_subprocess(module):
    if getattr(module, "_yupy_guarded", False):
        return
    orig_popen = module.Popen

    class _GuardedPopen(orig_popen):
        def __init__(self, args, *a, **kw):
            # Popen(args, bufsize, executable, stdin, stdout, stderr,
            #       preexec_fn, close_fds, shell, ...)
            executable = kw.get("executable", a[1] if len(a) > 1 else None)
            shell = kw.get("shell", a[7] if len(a) > 7 else False)
            _guard_command(args, shell, executable, "subprocess")
            super().__init__(args, *a, **kw)

    module.Popen = _GuardedPopen
    module._yupy_guarded = True


def _patch_multiprocessing(module):
    if getattr(module, "_yupy_guarded", False):
        return

    def blocked(*a, **kw):
        raise RuntimeError(_MP_MESSAGE)

    module.Pool = blocked
    module.Process = blocked
    module.set_start_method = blocked
    # sem_open is missing on Android: these would otherwise die
    # with a raw OSError instead of the Chinese alternative hint.
    for _name in ("Queue", "SimpleQueue", "JoinableQueue", "Manager",
                  "Value", "Array", "Lock", "RLock", "Semaphore",
                  "BoundedSemaphore", "Event", "Condition", "Barrier",
                  "Pipe", "shared_memory"):
        if hasattr(module, _name):
            setattr(module, _name, blocked)
    try:
        import multiprocessing.context as context
        for name in ("BaseContext", "DefaultContext", "ForkContext",
                     "SpawnContext", "ForkServerContext"):
            cls = getattr(context, name, None)
            if cls is not None:
                cls.Pool = blocked
                cls.Process = blocked
    except Exception:
        pass
    module._yupy_guarded = True


def _patch_os():
    if getattr(os, "_yupy_guarded", False):
        return
    orig_system = os.system
    orig_popen = os.popen

    def system(command):
        _guard_shell(command, "os.system")
        return orig_system(command)

    def popen(command, mode="r", buffering=-1):
        _guard_shell(command, "os.popen")
        return orig_popen(command, mode, buffering)

    os.system = system
    os.popen = popen

    if hasattr(os, "posix_spawn"):
        orig_spawn = os.posix_spawn

        def posix_spawn(path, argv, env, **kw):
            kind = _classify(path)
            if kind:
                _raise_blocked(kind, "os.posix_spawn")
            _guard_tokens(list(argv), "os.posix_spawn")
            return orig_spawn(path, argv, env, **kw)

        os.posix_spawn = posix_spawn

    for name in ("execv", "execve", "execl", "execle", "execlp",
                 "execlpe", "execvpe"):
        orig = getattr(os, name, None)
        if orig is None:
            continue

        def make(orig=orig, name=name):
            def wrapper(path, *a, **kw):
                kind = _classify(path)
                if kind:
                    _raise_blocked(kind, "os." + name)
                return orig(path, *a, **kw)
            return wrapper

        setattr(os, name, make())
    os._yupy_guarded = True


# ---------------------------------------------------------------------------
# matplotlib CJK fonts, applied lazily on first matplotlib import so plain
# scripts never pay for importing matplotlib.
# ---------------------------------------------------------------------------

_FONT_PATTERNS = [
    "/system/fonts/NotoSansSC-Regular.*",
    "/system/fonts/NotoSansSC*",
    "/system/fonts/NotoSansHans-Regular.*",
    "/system/fonts/NotoSansHans*",
    "/system/fonts/SourceHanSansCN-Regular.*",
    "/system/fonts/SourceHanSans*",
    "/system/fonts/DroidSansFallbackFull.ttf",
    "/system/fonts/DroidSansFallback.ttf",
    "/system/fonts/NotoSansCJK-Regular.ttc",
    "/system/fonts/NotoSansCJK*",
    "/system/fonts/NotoSerifCJK-Regular.ttc",
    "/system/fonts/NotoSerifCJK*",
    "/system/fonts/MiSans-Regular.*",
    "/system/fonts/MiSans*",
    "/system/fonts/HarmonyOS_Sans*",
    "/system/fonts/*CJK*",
    "/system/fonts/*Fallback*",
    "/product/fonts/*CJK*",
    "/vendor/fonts/*CJK*",
    "/usr/share/fonts/**/NotoSansCJK-Regular.*",
    "/usr/share/fonts/**/NotoSansCJK*",
]


def _font_has_cjk(path):
    """True when the font really carries a CJK glyph (中)."""
    try:
        from matplotlib.ft2font import FT2Font
        return FT2Font(path).get_char_index(0x4E2D) != 0
    except Exception:
        return False


def _find_cjk_font():
    # Known CJK families first (fast path on stock Android).
    for pattern in _FONT_PATTERNS:
        try:
            hits = glob.glob(pattern, recursive=True)
        except Exception:
            hits = []
        hits = [h for h in hits
                if os.path.isfile(h)
                and h.lower().endswith((".ttf", ".ttc", ".otf"))]
        # Prefer Regular over Bold/Thin variants of the same family.
        hits.sort(key=lambda h: ("bold" in h.lower(), "thin" in h.lower(),
                                 h.lower()))
        if hits:
            return hits[0]
    # Fallback for OEM font layouts the patterns miss: scan every
    # system font and keep the first that truly has CJK glyphs,
    # preferring sans/regular faces. This is what makes the
    # default actually take effect on non-stock devices instead
    # of silently leaving tofu boxes.
    candidates = []
    for root in ("/system/fonts", "/product/fonts", "/vendor/fonts"):
        try:
            names = os.listdir(root)
        except Exception:
            continue
        for name in names:
            if name.lower().endswith((".ttf", ".ttc", ".otf")):
                candidates.append(os.path.join(root, name))
    candidates.sort(key=lambda h: (
        "bold" in h.lower(), "thin" in h.lower(),
        "serif" in h.lower(), h.lower()))
    for path in candidates:
        if _font_has_cjk(path):
            return path
    return None


def _patch_matplotlib(module):
    try:
        module.rcParams["axes.unicode_minus"] = False
        path = _find_cjk_font()
        if not path:
            return
        import matplotlib.font_manager as font_manager
        font_manager.fontManager.addfont(path)
        name = font_manager.FontProperties(fname=path).get_name()
        if not name:
            return
        # Verify the family resolves and carries CJK before
        # claiming it as the default; a name matplotlib cannot
        # find would fall back to DejaVu and tofu again.
        found = font_manager.findfont(
            font_manager.FontProperties(family=name),
            fallback_to_default=False)
        if not found or not _font_has_cjk(found):
            if not _font_has_cjk(path):
                return
        module.rcParams["font.family"] = [name]
        sans = list(module.rcParams.get("font.sans-serif", []))
        module.rcParams["font.sans-serif"] = \
            [name] + [s for s in sans if s != name]
        module.rcParams["font.serif"] = \
            [name] + [s for s in module.rcParams.get("font.serif", [])
                      if s != name]
    except Exception:
        pass


def _patch_pyplot(module):
    # pyplot may be the first matplotlib submodule user code
    # imports; make sure the package-level CJK default is applied
    # even if the plain `matplotlib` hook was somehow skipped.
    try:
        import matplotlib
        _patch_matplotlib(matplotlib)
    except Exception:
        pass


# Lazy post-import hooks: subprocess / multiprocessing / matplotlib are
# only patched when user code (or a library) first imports them.
_LAZY_TARGETS = {
    "subprocess": _patch_subprocess,
    "multiprocessing": _patch_multiprocessing,
    "matplotlib": _patch_matplotlib,
    "matplotlib.pyplot": _patch_pyplot,
}
_lazy_installed = False


class _PostImportLoader(importlib.abc.Loader):
    def __init__(self, loader, callback):
        self._loader = loader
        self._callback = callback

    def create_module(self, spec):
        create = getattr(self._loader, "create_module", None)
        return create(spec) if create is not None else None

    def exec_module(self, module):
        self._loader.exec_module(module)
        try:
            self._callback(module)
        except Exception:
            pass


class _PostImportFinder(importlib.abc.MetaPathFinder):
    def find_spec(self, fullname, path=None, target=None):
        callback = _LAZY_TARGETS.get(fullname)
        if callback is None:
            return None
        for finder in sys.meta_path:
            if finder is self:
                continue
            find_spec = getattr(finder, "find_spec", None)
            if find_spec is None:
                continue
            spec = find_spec(fullname, path, target)
            if spec is not None:
                if spec.loader is not None and not isinstance(
                        spec.loader, _PostImportLoader):
                    spec.loader = _PostImportLoader(spec.loader, callback)
                return spec
        return None


def _install_lazy_hooks():
    global _lazy_installed
    for name, callback in _LAZY_TARGETS.items():
        module = sys.modules.get(name)
        if module is not None:
            try:
                callback(module)
            except Exception:
                pass
    if not _lazy_installed:
        sys.meta_path.insert(0, _PostImportFinder())
        _lazy_installed = True


# ---------------------------------------------------------------------------
# Traceback formatting: runner-internal frames filtered, source lines kept
# via linecache (primed for user files and REPL blocks).
# ---------------------------------------------------------------------------

def _is_runner_frame(filename):
    return filename == __file__ or os.path.abspath(filename) == _RUNNER_FILE


def _filter_traceback_exception(te):
    frames = [f for f in te.stack if not _is_runner_frame(f.filename)]
    if len(frames) != len(te.stack):
        te.stack = traceback.StackSummary.from_list(frames)
    for chained in (getattr(te, "__cause__", None),
                    getattr(te, "__context__", None)):
        if chained is not None:
            _filter_traceback_exception(chained)


def _format_exception(exc_type, exc_value, tb):
    te = traceback.TracebackException(exc_type, exc_value, tb)
    _filter_traceback_exception(te)
    return "".join(te.format())


def _write_stderr(text):
    try:
        sys.stderr.write(text)
        sys.stderr.flush()
    except Exception:
        if _bridge is not None:
            _bridge.onOutput(text)


def _print_exception(exc_type, exc_value, tb):
    _write_stderr(_format_exception(exc_type, exc_value, tb))


def _prime_linecache(filename, source):
    lines = source.splitlines(True)
    if lines and not lines[-1].endswith("\n"):
        lines[-1] += "\n"
    linecache.cache[filename] = (len(source), None, lines, filename)


# ---------------------------------------------------------------------------
# Setup / entry points
# ---------------------------------------------------------------------------

def _parse_env(value):
    """Run-config env: JSON string, dict, or Java Map proxy -> dict.

    Values are stringified; a JSON null deletes the key from os.environ.
    Anything unparseable is ignored rather than failing the run.
    """
    if value is None or value == "":
        return {}
    if isinstance(value, str):
        try:
            value = json.loads(value)
        except Exception:
            return {}
    items = None
    if isinstance(value, dict):
        items = value.items()
    else:
        key_set = getattr(value, "keySet", None)
        get = getattr(value, "get", None)
        if callable(key_set) and callable(get):
            try:
                items = [(k, get(k)) for k in _to_str_list(key_set())]
            except Exception:
                items = None
    if items is None:
        return {}
    return {str(k): (None if v is None else str(v)) for k, v in items}


def _setup(bridge, work_dir, site_packages, omp_threads=0, env=None,
           cwd=None):
    global _bridge
    _bridge = bridge
    for key, val in _parse_env(env).items():
        if val is None:
            os.environ.pop(key, None)
        else:
            os.environ[key] = val
    if omp_threads:
        os.environ["OMP_NUM_THREADS"] = str(omp_threads)
    os.environ.setdefault("TERM", "xterm-256color")
    os.environ.setdefault("FORCE_COLOR", "1")
    # Bundled matplotlib/pyparsing deprecation noise is not a user
    # error; never flood the console with it.
    warnings.filterwarnings("ignore", message=".*[Pp]yparsing.*")
    warnings.filterwarnings("ignore", category=DeprecationWarning,
                            module=r"matplotlib(\..*)?")
    warnings.filterwarnings("ignore", category=DeprecationWarning,
                            module=r"pyparsing(\..*)?")
    warnings.filterwarnings("ignore", category=ResourceWarning)
    sys.stdout = _make_output(bridge, "<stdout>")
    sys.stderr = _make_output(bridge, "<stderr>")
    sys.stdin = _make_input(bridge)
    # Script/project dir first (like CPython), then the run-config cwd,
    # then pip site-packages.
    for entry in (site_packages, cwd, work_dir):
        if entry and entry not in sys.path:
            sys.path.insert(0, entry)
    target_dir = cwd or work_dir
    if target_dir:
        try:
            os.chdir(target_dir)
        except Exception:
            pass
    builtins.input = _input
    _apply_disabled_builtins(site_packages)
    _patch_os()
    _install_lazy_hooks()


_BUILTIN_MODULES = {
    "requests": ["requests"], "tqdm": ["tqdm"],
    "colorama": ["colorama"], "numpy": ["numpy"],
    "pillow": ["PIL"], "matplotlib": ["matplotlib"],
    "flask": ["flask"], "markupsafe": ["markupsafe"],
}


def _apply_disabled_builtins(site_packages):
    """User-deleted builtin libraries: block their imports unless a
    user-installed copy exists in site-packages."""
    try:
        if not site_packages:
            return
        meta = os.path.join(os.path.dirname(
            os.path.abspath(site_packages)), "disabled-builtins.json")
        with open(meta, encoding="utf-8") as fh:
            disabled = json.load(fh)
        blocked = set()
        for name in disabled or []:
            for mod in _BUILTIN_MODULES.get(str(name).lower(), []):
                if not (os.path.isdir(os.path.join(site_packages, mod))
                        or os.path.isfile(os.path.join(
                            site_packages, mod + ".py"))):
                    blocked.add(mod)
        if not blocked:
            return
        for mod in list(sys.modules):
            if mod.split(".")[0] in blocked:
                del sys.modules[mod]

        class _Blocker(importlib.abc.MetaPathFinder):
            def find_spec(self, fullname, path=None, target=None):
                if fullname.split(".")[0] in blocked:
                    raise ImportError(
                        "内置库 %s 已被删除（Pip 页可恢复）"
                        % fullname.split(".")[0])
                return None

        sys.meta_path.insert(0, _Blocker())
    except Exception:
        pass


def _to_str_list(value):
    """Java collections arrive as proxies that are not Python-iterable."""
    if value is None:
        return []
    if isinstance(value, (list, tuple)):
        return [str(v) for v in value]
    size = getattr(value, "size", None)
    get = getattr(value, "get", None)
    if callable(size) and callable(get):
        return [str(get(i)) for i in range(int(size()))]
    try:
        return [str(v) for v in value]
    except TypeError:
        return [str(value)]


def run_file(bridge, path, work_dir, site_packages, argv=None, omp_threads=0,
             env=None, cwd=None):
    _setup(bridge, work_dir, site_packages, omp_threads, env=env, cwd=cwd)
    code_value = 0
    try:
        with open(path, "r", encoding="utf-8") as f:
            source = f.read()
        _prime_linecache(path, source)
        sys.argv = [path] + _to_str_list(argv)
        globals_dict = {
            "__name__": "__main__",
            "__file__": path,
            "__builtins__": builtins,
        }
        exec(compile(source, path, "exec"), globals_dict)
    except SystemExit as e:
        if e.code is None:
            code_value = 0
        elif isinstance(e.code, int):
            code_value = e.code
        else:
            print(e.code)
            code_value = 1
    except BaseException:
        _print_exception(*sys.exc_info())
        code_value = 1
    finally:
        _flush_outputs()
    return code_value


class _Console(code.InteractiveConsole):
    def showtraceback(self):
        exc_type, exc_value, tb = sys.exc_info()
        sys.last_type = exc_type
        sys.last_value = exc_value
        sys.last_traceback = tb
        sys.last_exc = exc_value
        # Drop the runcode frame (stdlib behaviour); _print_exception
        # additionally filters runner-internal frames.
        _print_exception(exc_type, exc_value,
                         tb.tb_next if tb is not None else None)

    def showsyntaxerror(self, filename=None):
        exc_type, exc_value, tb = sys.exc_info()
        sys.last_type = exc_type
        sys.last_value = exc_value
        sys.last_traceback = tb
        sys.last_exc = exc_value
        if filename and exc_type is SyntaxError:
            try:
                msg, (_, lineno, offset, line) = exc_value.args
                exc_value = SyntaxError(msg, (filename, lineno, offset, line))
                sys.last_exc = sys.last_value = exc_value
            except Exception:
                pass
        _write_stderr("".join(
            traceback.format_exception_only(exc_type, exc_value)))


class Repl:
    def __init__(self, bridge, work_dir, site_packages, omp_threads=0):
        _setup(bridge, work_dir, site_packages, omp_threads)
        self._console = _Console(locals={"__name__": "__main__"})
        self._more = False
        self._block = []
        self._block_no = 0

    def push(self, line):
        line = str(line)
        if not self._more:
            self._block = []
            self._block_no += 1
            # Unique filename per block so linecache keeps each block's
            # source lines for later tracebacks into functions it defined.
            self._console.filename = "<console>" if self._block_no == 1 \
                else "<console-%d>" % self._block_no
        self._block.append(line)
        _prime_linecache(self._console.filename, "\n".join(self._block))
        try:
            more = self._console.push(line)
        except SystemExit as e:
            if e.code is not None and not isinstance(e.code, int):
                _write_stderr(str(e.code) + "\n")
            more = False
        except BaseException:
            _print_exception(*sys.exc_info())
            more = False
        self._more = bool(more)
        _flush_outputs()
        return self._more


# ---------------------------------------------------------------------------
# Breakpoint debugger (sys.settrace).
#
# debug_run(bridge, path, work_dir, site_packages, breakpoints, argv,
#           env, cwd, omp_threads=0)
#   breakpoints: comma string "3,7" (main file), entries may also be
#   "other.py:12" / "/abs/path.py:12"; a list of ints/strings works too.
#   Empty breakpoints pause on the first user line (entry) so stepping
#   is usable without a breakpoint.
# On pause the bridge gets onDebugPause(json) and the traced thread
# blocks in bridge.waitDebugCommand() -> "continue" / "step" (into) /
# "next" (over) / "return" (out) / "stop". Pause JSON:
#   {"reason","file","line","function","source",
#    "locals":[{"name","type","value"}...],
#    "globals":[...same...],
#    "stack":[{"file","line","function","source"}...]}  outermost first
# Only .py files under the project dir (work_dir / script dir) are
# traced; stdlib, site-packages and runner frames are filtered out.
# Breakpoints interrupt step/next/return. "stop" raises _DebugStop
# (BaseException, so user `except Exception` cannot swallow it); the
# Java side still kills the :run process as the hard fallback.
# ---------------------------------------------------------------------------

class _DebugStop(BaseException):
    pass


def _parse_breakpoints(value, main_path, work_dir=None):
    """-> {abspath: {line,...}}"""
    result = {}
    if value is None or value == "":
        return result
    if isinstance(value, (int, float)):
        entries = [value]
    elif isinstance(value, str):
        entries = value.split(",")
    else:
        entries = _to_str_list(value)
    main_abs = os.path.abspath(str(main_path))
    for entry in entries:
        text = str(entry).strip()
        if not text:
            continue
        target = main_abs
        line_text = text
        if ":" in text:
            head, _, tail = text.rpartition(":")
            if head and tail.strip().isdigit():
                head = head.strip()
                if not os.path.isabs(head) and work_dir:
                    head = os.path.join(str(work_dir), head)
                target = os.path.abspath(head)
                line_text = tail.strip()
        try:
            line = int(float(line_text)) if "." in line_text else int(line_text)
        except ValueError:
            continue
        if line > 0:
            result.setdefault(target, set()).add(line)
    return result


def _safe_repr(value, limit=160):
    try:
        text = repr(value)
    except Exception:
        text = "<%s object>" % type(value).__name__
    text = text.replace("\n", "\\n")
    if len(text) > limit:
        text = text[:limit - 1] + "…"
    return text


def _summarize_vars(mapping, skip_names=(), limit=60):
    items = []
    try:
        names = sorted(mapping.keys(), key=lambda n: str(n))
    except Exception:
        return items
    for name in names:
        if len(items) >= limit:
            break
        text_name = str(name)
        if text_name in skip_names:
            continue
        if text_name.startswith("__") and text_name.endswith("__"):
            continue
        try:
            value = mapping[name]
        except Exception:
            continue
        if isinstance(value, type(sys)):
            continue  # modules: noise in the variable panel
        items.append({
            "name": text_name,
            "type": type(value).__name__,
            "value": _safe_repr(value),
        })
    return items


class _Debugger:
    def __init__(self, bridge, path, work_dir, site_packages, breakpoints):
        self._bridge = bridge
        self._breakpoints = _parse_breakpoints(breakpoints, path, work_dir)
        roots = []
        for root in (work_dir, os.path.dirname(os.path.abspath(str(path)))):
            if root:
                roots.append(os.path.abspath(str(root)))
        self._roots = roots
        self._site = os.path.abspath(str(site_packages)) \
            if site_packages else None
        self._user_cache = {}
        # mode: run (breakpoints only) / step / next / return.
        # With no breakpoints, pause at the first user line.
        self._mode = "run" if self._breakpoints else "step"
        self._target_depth = 0
        self._entry = not self._breakpoints

    def _is_user_file(self, filename):
        cached = self._user_cache.get(filename)
        if cached is not None:
            return cached
        result = False
        if filename and filename.endswith(".py") \
                and not _is_runner_frame(filename):
            absolute = os.path.abspath(filename)
            in_site = self._site and (
                absolute == self._site
                or absolute.startswith(self._site + os.sep))
            if not in_site:
                for root in self._roots:
                    if absolute == root \
                            or absolute.startswith(root + os.sep):
                        result = True
                        break
                # A breakpoint file outside the roots still counts.
                if absolute in self._breakpoints:
                    result = True
        self._user_cache[filename] = result
        return result

    def _depth(self, frame):
        depth = 0
        current = frame
        while current is not None:
            if self._is_user_file(current.f_code.co_filename):
                depth += 1
            current = current.f_back
        return depth

    def _stack(self, frame):
        frames = []
        current = frame
        while current is not None:
            filename = current.f_code.co_filename
            if self._is_user_file(filename):
                frames.append({
                    "file": os.path.abspath(filename),
                    "line": int(current.f_lineno),
                    "function": current.f_code.co_name,
                    "source": linecache.getline(
                        filename, current.f_lineno).strip()[:200],
                })
            current = current.f_back
        frames.reverse()
        return frames[-50:]

    def _pause(self, frame, reason):
        filename = os.path.abspath(frame.f_code.co_filename)
        local_names = set()
        try:
            local_names = {str(n) for n in frame.f_locals.keys()}
        except Exception:
            pass
        payload = {
            "reason": reason,
            "file": filename,
            "line": int(frame.f_lineno),
            "function": frame.f_code.co_name,
            "source": linecache.getline(
                frame.f_code.co_filename, frame.f_lineno).strip()[:200],
            # At module level locals IS globals: show them once, as
            # globals. Inside a function, globals already shown as
            # locals are not repeated.
            "locals": [] if frame.f_locals is frame.f_globals
                      else _summarize_vars(frame.f_locals),
            "globals": _summarize_vars(frame.f_globals,
                                       skip_names=set()
                                       if frame.f_locals is frame.f_globals
                                       else local_names),
            "stack": self._stack(frame),
        }
        _flush_outputs()
        self._bridge.onDebugPause(json.dumps(payload, ensure_ascii=False))
        command = self._bridge.waitDebugCommand()
        command = str(command or "continue").strip().lower()
        if command == "stop":
            raise _DebugStop()
        if command in ("step", "next", "return"):
            self._mode = command
            self._target_depth = self._depth(frame)
        else:  # continue and anything unknown
            self._mode = "run"
        self._entry = False

    def _local_trace(self, frame, event, arg):
        if event == "line":
            filename = os.path.abspath(frame.f_code.co_filename)
            lines = self._breakpoints.get(filename)
            if lines and frame.f_lineno in lines:
                self._pause(frame, "breakpoint")
            elif self._mode == "step":
                self._pause(frame, "entry" if self._entry else "step")
            elif self._mode == "next" \
                    and self._depth(frame) <= self._target_depth:
                self._pause(frame, "next")
            elif self._mode == "return" \
                    and self._depth(frame) < self._target_depth:
                self._pause(frame, "return")
        return self._local_trace

    def _global_trace(self, frame, event, arg):
        if event == "call" and self._is_user_file(frame.f_code.co_filename):
            return self._local_trace
        return None

    def install(self):
        sys.settrace(self._global_trace)
        threading.settrace(self._global_trace)

    def uninstall(self):
        sys.settrace(None)
        threading.settrace(None)


def debug_run(bridge, path, work_dir, site_packages, breakpoints=None,
              argv=None, env=None, cwd=None, omp_threads=0):
    _setup(bridge, work_dir, site_packages, omp_threads, env=env, cwd=cwd)
    code_value = 0
    debugger = _Debugger(bridge, path, work_dir, site_packages, breakpoints)
    try:
        with open(path, "r", encoding="utf-8") as f:
            source = f.read()
        _prime_linecache(path, source)
        sys.argv = [path] + _to_str_list(argv)
        globals_dict = {
            "__name__": "__main__",
            "__file__": path,
            "__builtins__": builtins,
        }
        debugger.install()
        try:
            exec(compile(source, path, "exec"), globals_dict)
        finally:
            debugger.uninstall()
    except _DebugStop:
        print("[调试已停止]")
        code_value = 0
    except SystemExit as e:
        if e.code is None:
            code_value = 0
        elif isinstance(e.code, int):
            code_value = e.code
        else:
            print(e.code)
            code_value = 1
    except BaseException:
        _print_exception(*sys.exc_info())
        code_value = 1
    finally:
        debugger.uninstall()
        _flush_outputs()
    return code_value


# ---------------------------------------------------------------------------
# lint_file(path) -> JSON string: [{"file","line","col","message"}, ...]
# line/col are 1-based. Uses pyflakes when available, ast syntax check
# as fallback. Standalone: no bridge/setup needed.
# ---------------------------------------------------------------------------

def lint_file(path):
    path = str(path)
    items = None
    try:
        from pyflakes import api as pyflakes_api
    except Exception:
        pyflakes_api = None
    if pyflakes_api is not None:
        collected = []

        class _Reporter:
            def flake(self, message):
                collected.append({
                    "file": str(message.filename),
                    "line": int(message.lineno),
                    "col": int(message.col) + 1,
                    "message": message.message % message.message_args,
                })

            def syntaxError(self, filename, msg, lineno, offset, text):
                collected.append({
                    "file": str(filename),
                    "line": int(lineno or 0),
                    "col": int(offset or 0),
                    "message": str(msg),
                })

            def unexpectedError(self, filename, msg):
                collected.append({
                    "file": str(filename),
                    "line": 0,
                    "col": 0,
                    "message": str(msg),
                })

        try:
            pyflakes_api.checkPath(path, _Reporter())
            items = collected
        except Exception:
            items = None
    if items is None:
        items = []
        try:
            with open(path, "r", encoding="utf-8", errors="replace") as f:
                source = f.read()
        except OSError as e:
            items.append({"file": path, "line": 0, "col": 0,
                          "message": "无法读取文件: %s" % e})
        else:
            try:
                ast.parse(source, filename=path)
            except SyntaxError as e:
                items.append({"file": path, "line": int(e.lineno or 0),
                              "col": int(e.offset or 0),
                              "message": e.msg})
    items.sort(key=lambda d: (d["line"], d["col"]))
    return json.dumps(items, ensure_ascii=False)
