import ast
import codecs
import builtins
import code
import glob
import importlib.abc
import importlib.util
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
        # Incremental decoder: a UTF-8 sequence split across buffer
        # writes must not become replacement characters.
        self._decoder = codecs.getincrementaldecoder("utf-8")("replace")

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
            text = self._decoder.decode(data)
            if text:
                self._bridge.onOutput(text)
        return len(data)


class _RawInput(io.RawIOBase):
    """Line source fed by bridge.requestInput, one line per read.

    EOF is not sticky: like a real terminal, the next read prompts
    again, so catching EOFError and retrying input() works.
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
        if not self._pending:
            value = self._bridge.requestInput("")
            if value is None or value == _EOF_SENTINEL:
                pass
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
                            errors="backslashreplace", line_buffering=True,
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
        if base == "command" and i + 1 < len(tokens) \
                and tokens[i + 1] in ("-v", "-V"):
            return  # query only, runs nothing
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
    # No $()/backtick regex scan: it false-positived on quoted text
    # (echo "$(python3)"). A real nested invocation still hits the
    # command-position guard or the shell's own not-found.
    # Lex with shell rules so quoted separators/text are not
    # mistaken for commands: echo "a; python3" passes, a real
    # `ls; python3 x.py` is still caught at command position.
    try:
        lexer = shlex.shlex(command, posix=True,
                            punctuation_chars=";|&\n")
        lexer.whitespace_split = True
        lexer.commenters = ""
        segments = [[]]
        for token in lexer:
            if token in (";", "|", "&", "&&", "||", "\n"):
                segments.append([])
            else:
                segments[-1].append(token)
    except ValueError:
        segments = [command.split()]
    for tokens in segments:
        while tokens and tokens[0] in ("(", "{"):
            tokens = tokens[1:]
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


_ACTIVE_PROCESSES = set()
_MP_LOCAL = threading.local()
_MP_COUNTER = [0]


class _ThreadProcess:
    """multiprocessing.Process over a thread: Android has no
    fork/spawn for embedded Python, but most user code only
    needs start/join/is_alive/terminate semantics."""

    def __init__(self, group=None, target=None, name=None,
                 args=(), kwargs=None, daemon=None):
        self._target = target
        self._args = args or ()
        self._kwargs = kwargs or {}
        _MP_COUNTER[0] += 1
        self.name = name or ("Process-%d" % _MP_COUNTER[0])
        self.daemon = (threading.current_thread().daemon
                       if daemon is None else daemon)
        self.exitcode = None
        self._thread = None
        self.pid = None
        _ACTIVE_PROCESSES.add(self)

    def run(self):
        if self._target is not None:
            self._target(*self._args, **self._kwargs)

    def _run(self):
        _MP_LOCAL.process = self
        try:
            self.run()
            if self.exitcode is None:
                self.exitcode = 0
        except SystemExit as e:
            self.exitcode = e.code if isinstance(e.code, int) else (0 if e.code is None else 1)
        except BaseException:
            traceback.print_exc()
            self.exitcode = 1

    @property
    def sentinel(self):
        return -1

    @property
    def ident(self):
        return self._thread.ident if self._thread else None

    authkey = b"pynova"

    def start(self):
        if self._thread is not None:
            raise RuntimeError("cannot start a process twice")
        self._thread = threading.Thread(
            target=self._run, name=self.name,
            daemon=bool(self.daemon))
        self._thread.start()
        self.pid = self._thread.ident

    def join(self, timeout=None):
        if self._thread is not None:
            # Async-exc cannot interrupt a C sleep; after
            # terminate() do not hang join() forever.
            if timeout is None and self.exitcode == -15:
                timeout = 1.0
            self._thread.join(timeout)
            if not self._thread.is_alive():
                _ACTIVE_PROCESSES.discard(self)

    def is_alive(self):
        return self._thread is not None and self._thread.is_alive()

    def terminate(self):
        if self.exitcode is None:
            self.exitcode = -15
        # Inject SystemExit so terminate();join() does not hang
        # waiting for the thread to finish naturally.
        t = self._thread
        if t is not None and t.is_alive() and t.ident:
            try:
                import ctypes
                ctypes.pythonapi.PyThreadState_SetAsyncExc(
                    ctypes.c_ulong(t.ident),
                    ctypes.py_object(SystemExit))
            except Exception:
                pass

    kill = terminate

    def close(self):
        pass


class _SharedMemory:
    """multiprocessing.shared_memory over a process-local registry:
    single embedded process, so name lookup + bytearray buf gives
    the same observable semantics without /dev/shm."""
    _registry = {}

    def __init__(self, name=None, create=False, size=0, *, track=True):
        if create:
            if name is None:
                name = "pynova_shm_%x" % id(self)
            if name in self._registry:
                raise FileExistsError(name)
            self._buf = bytearray(size)
            self._registry[name] = self._buf
        else:
            if name not in self._registry:
                raise FileNotFoundError(name)
            self._buf = self._registry[name]
        self._name = name
        self._size = len(self._buf)

    @property
    def name(self):
        return self._name

    @property
    def size(self):
        return self._size

    @property
    def buf(self):
        return memoryview(self._buf)

    def close(self):
        pass

    def unlink(self):
        self._registry.pop(self._name, None)


class _SharedMemoryModule:
    SharedMemory = _SharedMemory


class _AsyncResult:
    def __init__(self, fut, callback=None, error_callback=None):
        self._fut = fut
        if callback is not None or error_callback is not None:
            def _done(f):
                if f.exception() is None:
                    if callback: callback(f.result())
                elif error_callback:
                    error_callback(f.exception())
            fut.add_done_callback(_done)
    def get(self, timeout=None):
        return self._fut.result(timeout)
    def wait(self, timeout=None):
        try: self._fut.result(timeout)
        except Exception: pass
    def ready(self):
        return self._fut.done()
    def successful(self):
        return self._fut.done() and self._fut.exception() is None


class _ThreadPool:
    """multiprocessing.Pool over ThreadPoolExecutor."""

    def __init__(self, processes=None, initializer=None,
                 initargs=(), maxtasksperchild=None, context=None):
        if processes is not None and processes < 1:
            raise ValueError("Number of processes must be at least 1")
        from concurrent.futures import ThreadPoolExecutor
        self._exec = ThreadPoolExecutor(
            max_workers=processes or (os.cpu_count() or 4))
        self._initializer = initializer
        self._initargs = initargs
        self._init_local = threading.local()

    def _wrap(self, func):
        def run(x):
            if self._initializer is not None and not getattr(
                    self._init_local, 'done', False):
                self._initializer(*self._initargs)
                self._init_local.done = True
            return func(x)
        return run

    def _check_open(self):
        if getattr(self, '_closed', False):
            raise ValueError('Pool not running')

    def map(self, func, iterable, chunksize=None):
        self._check_open()
        return list(self._exec.map(self._wrap(func), iterable))

    def starmap(self, func, iterable, chunksize=None):
        self._check_open()
        return list(self._exec.map(
            self._wrap(lambda a: func(*a)), iterable))

    def imap(self, func, iterable, chunksize=1):
        self._check_open()
        return self._exec.map(self._wrap(func), iterable)

    def imap_unordered(self, func, iterable, chunksize=1):
        self._check_open()
        from concurrent.futures import as_completed
        futs = [self._exec.submit(self._wrap(func), x)
                for x in iterable]
        for fut in as_completed(futs):
            yield fut.result()

    def apply(self, func, args=(), kwds=None):
        self._check_open()
        return self._exec.submit(
            self._wrap(lambda a: func(*a[0], **a[1])),
            (args, kwds or {})).result()

    def apply_async(self, func, args=(), kwds=None, callback=None,
                    error_callback=None):
        if getattr(self, '_closed', False):
            raise ValueError('Pool not running')
        fut = self._exec.submit(self._wrap(lambda a: func(*a[0], **a[1])), (args, kwds or {}))
        return _AsyncResult(fut, callback, error_callback)

    def map_async(self, func, iterable, chunksize=None, callback=None, error_callback=None):
        if getattr(self, '_closed', False):
            raise ValueError('Pool not running')
        # Run the map in the calling worker sequentially: submitting
        # a wrapper that itself submits to the same executor
        # deadlocks Pool(1) (wrapper holds the only worker).
        items = list(iterable)
        futs = [self._exec.submit(self._wrap(func), x) for x in items]
        from concurrent.futures import Future
        agg = Future()
        def collect():
            try:
                agg.set_result([f.result() for f in futs])
            except BaseException as e:
                agg.set_exception(e)
        threading.Thread(target=collect, daemon=True).start()
        return _AsyncResult(agg, callback, error_callback)

    def starmap_async(self, func, iterable, chunksize=None, callback=None, error_callback=None):
        if getattr(self, '_closed', False):
            raise ValueError('Pool not running')
        items = list(iterable)
        futs = [self._exec.submit(self._wrap(lambda a: func(*a)), x)
                for x in items]
        from concurrent.futures import Future
        agg = Future()
        def collect():
            try:
                agg.set_result([f.result() for f in futs])
            except BaseException as e:
                agg.set_exception(e)
        threading.Thread(target=collect, daemon=True).start()
        return _AsyncResult(agg, callback, error_callback)

    def close(self):
        self._closed = True

    def terminate(self):
        self._exec.shutdown(wait=False, cancel_futures=True)

    def join(self):
        self._exec.shutdown(wait=True)

    def __enter__(self):
        return self

    def __exit__(self, *a):
        self.terminate()
        self.join()
        return False


class _MpValue:
    def __init__(self, typecode_or_type, *args, lock=True):
        self._type = typecode_or_type
        self._value = self._convert(args[0] if args else 0)
        self._lock = threading.RLock()

    def _convert(self, v):
        t = self._type
        if t in ('i', 'l', 'q', 'h', 'b', 'I', 'L', 'Q', 'H', 'B') or t is int:
            return int(v)
        if t in ('f', 'd') or t is float:
            return float(v)
        if t in ('c',):
            return bytes(v)[:1] if isinstance(v, (bytes, bytearray)) else str(v).encode()[:1]
        return v

    @property
    def value(self):
        return self._value

    @value.setter
    def value(self, v):
        self._value = self._convert(v)

    def get_lock(self):
        return self._lock

    def get_obj(self):
        return self


class _MpArray:
    def __init__(self, typecode_or_type, size_or_initializer,
                 lock=True):
        if isinstance(size_or_initializer, int):
            self._data = [0] * size_or_initializer
        else:
            self._data = list(size_or_initializer)
        self._lock = threading.RLock()

    def __len__(self):
        return len(self._data)

    def __getitem__(self, i):
        return self._data[i]

    def __setitem__(self, i, v):
        self._data[i] = v

    def get_lock(self):
        return self._lock

    def get_obj(self):
        return self


def _mp_pipe(duplex=True):
    import queue as _queue
    q1, q2 = _queue.Queue(), _queue.Queue()

    _EOF = object()

    class _Conn:
        def __init__(self, inbox, outbox):
            self._in, self._out = inbox, outbox
            self._closed = False
            self._peeked = None
            self._has_peek = False

        def send_bytes(self, buf, offset=0, size=None):
            data = bytes(buf)[offset:None if size is None
                               else offset + size]
            self.send(('__bytes__', data))

        def recv_bytes(self, maxlength=None):
            obj = self.recv()
            if isinstance(obj, tuple) and obj and obj[0] == '__bytes__':
                data = obj[1]
            else:
                import pickle as _pickle
                data = _pickle.dumps(obj)
            return data if maxlength is None else data[:maxlength]

        def fileno(self):
            return -1

        def send(self, obj):
            if self._closed:
                raise BrokenPipeError('connection closed')
            self._out.put(obj)

        def recv(self):
            if self._has_peek:
                self._has_peek = False
                obj = self._peeked
            else:
                obj = self._in.get()
            if obj is _EOF:
                raise EOFError('connection closed')
            return obj

        def poll(self, timeout=0):
            if self._has_peek:
                return True
            try:
                self._peeked = self._in.get(timeout=timeout)
                self._has_peek = True
                return True
            except Exception:
                return False

        def close(self):
            if not self._closed:
                self._closed = True
                self._out.put(_EOF)

    return _Conn(q1, q2), _Conn(q2, q1)


class _MpManager:
    def dict(self, *a, **k):
        return dict(*a, **k)

    def list(self, *a, **k):
        return list(*a, **k)

    def Value(self, *a, **k):
        return _MpValue(*a, **k)

    def Lock(self):
        return threading.Lock()

    def RLock(self):
        return threading.RLock()

    def Event(self):
        return threading.Event()

    def Array(self, *a, **k):
        return _MpArray(*a, **k)

    def Namespace(self):
        class _Ns:
            pass
        return _Ns()

    def Condition(self):
        return threading.Condition()

    def Semaphore(self, value=1):
        return threading.Semaphore(value)

    def BoundedSemaphore(self, value=1):
        return threading.BoundedSemaphore(value)

    def Barrier(self, parties):
        return threading.Barrier(parties)

    def Queue(self, maxsize=0):
        import queue as _queue
        return _queue.Queue(maxsize)

    address = None

    def register(self, *a, **k):
        pass

    def start(self, *a, **k):
        pass

    def shutdown(self):
        pass

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


import queue as _queue_mod


class _MpQueue(_queue_mod.Queue):
    def close(self):
        pass

    def join_thread(self):
        pass

    def cancel_join_thread(self):
        pass


class _MpSimpleQueue(_queue_mod.SimpleQueue):
    def close(self):
        pass

    def join_thread(self):
        pass

    def cancel_join_thread(self):
        pass

    def qsize(self):
        return self.empty() and 0 or 1


_MP_LISTENERS = {}


class _MpListener:
    def __init__(self, address=None, family=None, backlog=1,
                 authkey=None):
        self.address = address
        self._pending = _queue_mod.Queue()
        _MP_LISTENERS[address] = self

    def accept(self):
        return self._pending.get()

    def close(self):
        _MP_LISTENERS.pop(self.address, None)


def _mp_client(address, family=None, authkey=None):
    listener = _MP_LISTENERS.get(address)
    if listener is None:
        raise ConnectionRefusedError(str(address))
    mine, theirs = _mp_pipe()
    listener._pending.put(theirs)
    return mine


_MP_PATCHING = [False]


def _patch_multiprocessing(module):
    # No early return: during multiprocessing/__init__ exec the
    # context submodule hook patches the partial module, then
    # __init__ globals().update(default_context) overwrites Pool/
    # get_start_method with real bound methods. The post-import
    # callback must re-apply everything after init completes.
    if _MP_PATCHING[0]:
        return
    _MP_PATCHING[0] = True
    try:
        _patch_multiprocessing_inner(module)
        _refresh_mp_submodules()
    finally:
        _MP_PATCHING[0] = False


def _refresh_mp_submodules():
    # Submodules patched during partial init may hold stale
    # bound-method attrs (pool.Pool was BaseContext.Pool, which
    # then received context= and crashed). Refresh them now.
    for _sub in ("multiprocessing.pool", "multiprocessing.synchronize",
                 "multiprocessing.queues", "multiprocessing.managers",
                 "multiprocessing.connection", "multiprocessing.process",
                 "multiprocessing.sharedctypes"):
        _m = sys.modules.get(_sub)
        if _m is not None:
            try:
                _patch_mp_submodule(_m)
            except Exception:
                pass


def _patch_multiprocessing_inner(module):

    def blocked(*a, **kw):
        raise RuntimeError(_MP_MESSAGE)

    # Thread-backed shims instead of hard blocks: fewer
    # restrictions, same observable semantics for typical code.
    module.Pool = _ThreadPool
    module.Process = _ThreadProcess
    module.set_start_method = lambda *a, **k: None
    module.get_start_method = lambda *a, **k: "thread"
    module.cpu_count = lambda: os.cpu_count() or 4
    _main_proc = _ThreadProcess(name='MainProcess')
    _main_proc.pid = os.getpid()
    module.current_process = lambda: getattr(
        _MP_LOCAL, 'process', _main_proc)
    module.get_all_start_methods = lambda: ["thread"]
    module.RawValue = lambda *a, **k: _MpValue(*a, **k)
    module.RawArray = lambda *a, **k: _MpArray(*a, **k)
    module.active_children = lambda: [
        p for p in list(_ACTIVE_PROCESSES)
        if p is not _main_proc and p.is_alive()]
    # sem_open is missing on Android. Synchronization primitives
    # fall back to threading equivalents (single process anyway):
    # tqdm's default write lock calls multiprocessing.RLock() and
    # only tolerates ImportError/OSError, so a blocked RuntimeError
    # broke every tqdm bar (Yue, real device). True cross-process
    # facilities stay blocked with the Chinese hint.
    import threading as _threading
    for _name, _impl in (("Lock", _threading.Lock),
                         ("RLock", _threading.RLock),
                         ("Event", _threading.Event),
                         ("Condition", _threading.Condition),
                         ("Semaphore", _threading.Semaphore),
                         ("BoundedSemaphore",
                          _threading.BoundedSemaphore),
                         ("Barrier", _threading.Barrier)):
        if hasattr(module, _name):
            setattr(module, _name, _impl)
    import queue as _queue
    for _name, _impl in (("Queue", _MpQueue),
                         ("SimpleQueue", _MpSimpleQueue),
                         ("JoinableQueue", _MpQueue),
                         ("Manager", _MpManager),
                         ("Value", _MpValue),
                         ("Array", _MpArray),
                         ("Pipe", _mp_pipe)):
        if hasattr(module, _name):
            setattr(module, _name, _impl)
    # shared_memory: in-process registry shim, not a hard block.
    module.shared_memory = _SharedMemoryModule()
    try:
        import multiprocessing.shared_memory as _shm_mod
        _shm_mod.SharedMemory = _SharedMemory
    except Exception:
        pass
    try:
        import multiprocessing.context as context
        for name in ("BaseContext", "DefaultContext", "ForkContext",
                     "SpawnContext", "ForkServerContext"):
            cls = getattr(context, name, None)
            if cls is not None:
                cls.Pool = _ThreadPool
                cls.Process = _ThreadProcess
                cls.Queue = staticmethod(
                    lambda maxsize=0: _MpQueue(maxsize))
                cls.SimpleQueue = staticmethod(_MpSimpleQueue)
                cls.JoinableQueue = staticmethod(
                    lambda maxsize=0: _MpQueue(maxsize))
                cls.RawValue = staticmethod(
                    lambda *a, **k: _MpValue(*a, **k))
                cls.RawArray = staticmethod(
                    lambda *a, **k: _MpArray(*a, **k))
                cls.cpu_count = staticmethod(
                    lambda: os.cpu_count() or 4)
                cls.get_start_method = staticmethod(
                    lambda *a, **k: "thread")
                cls.get_all_start_methods = staticmethod(
                    lambda: ["thread"])
                cls.set_start_method = staticmethod(
                    lambda *a, **k: None)
                cls.current_process = staticmethod(
                    lambda: getattr(_MP_LOCAL, 'process', _main_proc))
                cls.Value = staticmethod(
                    lambda *a, **k: _MpValue(*a, **k))
                cls.Array = staticmethod(
                    lambda *a, **k: _MpArray(*a, **k))
                cls.Pipe = staticmethod(_mp_pipe)
                cls.Manager = staticmethod(_MpManager)
                for _n, _impl in (("Lock", _threading.Lock),
                                  ("RLock", _threading.RLock),
                                  ("Event", _threading.Event),
                                  ("Condition", _threading.Condition),
                                  ("Semaphore", _threading.Semaphore),
                                  ("BoundedSemaphore",
                                   _threading.BoundedSemaphore),
                                  ("Barrier", _threading.Barrier)):
                    if hasattr(cls, _n):
                        setattr(cls, _n, staticmethod(
                            lambda *a, _impl=_impl, **k: _impl(*a, **k)))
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
    try:
        import matplotlib
        _patch_matplotlib(matplotlib)
    except Exception:
        pass
    # Agg has no window: plt.show() (the ending of almost every
    # copied matplotlib snippet) only warned and produced no
    # file, so the console image preview never fired. Save the
    # figure instead and print the path.
    if getattr(module, "_yupy_show_patched", False):
        return
    module._yupy_show_patched = True
    _orig_show = module.show
    def _show(*args, **kwargs):
        try:
            if module.get_fignums():
                import time as _time
                name = "chart-%d.png" % int(_time.time() * 1000)
                module.savefig(name, dpi=150, bbox_inches="tight")
                print("[图形已保存为 %s]" % name)
                module.close("all")
                return
        except Exception:
            pass
        return _orig_show(*args, **kwargs)
    module.show = _show


# Lazy post-import hooks: subprocess / multiprocessing / matplotlib are
# only patched when user code (or a library) first imports them.
def _patch_mp_submodule(module):
    import multiprocessing as _mp
    _patch_multiprocessing(_mp)
    name = getattr(module, '__name__', '')
    if name == 'multiprocessing.sharedctypes':
        module.Value = lambda *a, **k: _MpValue(*a, **k)
        module.Array = lambda *a, **k: _MpArray(*a, **k)
        module.RawValue = module.Value
        module.RawArray = module.Array
        module.synchronized = lambda obj, *a, **k: obj
    elif name == 'multiprocessing.process':
        module.BaseProcess = _ThreadProcess
        module.current_process = _mp.current_process
        module.active_children = _mp.active_children
    elif name == 'multiprocessing.managers':
        module.SyncManager = _MpManager
        module.BaseManager = _MpManager
    elif name == 'multiprocessing.connection':
        module.Listener = _MpListener
        module.Client = _mp_client
    for _n in ("Pool", "Process", "Queue", "SimpleQueue", "JoinableQueue",
               "Manager", "Value", "Array", "Pipe", "Lock", "RLock",
               "Event", "Condition", "Semaphore", "BoundedSemaphore", "Barrier"):
        if hasattr(module, _n) and hasattr(_mp, _n):
            setattr(module, _n, getattr(_mp, _n))


def _patch_futures(module):
    if getattr(module, "_yupy_guarded", False):
        return
    _orig = getattr(module, "ThreadPoolExecutor", None)
    if _orig is None:
        from concurrent.futures.thread import ThreadPoolExecutor as _orig
    class _ProcessPoolExecutor(_orig):
        def __init__(self, max_workers=None, mp_context=None,
                     initializer=None, initargs=(), **kw):
            super().__init__(max_workers=max_workers,
                             initializer=initializer, initargs=initargs)
    module.ProcessPoolExecutor = _ProcessPoolExecutor
    module._yupy_guarded = True


def _patch_tqdm(module):
    # Phone console is ~30 columns: tqdm's default suffix
    # [elapsed<remaining, rate] overflows and wraps even at
    # ncols=28 (fixed parts exceed it), breaking the \r redraw.
    # Default to a short format; explicit bar_format still wins.
    cls = getattr(module, "tqdm", None)
    if cls is None or getattr(cls, "_yupy_patched", False):
        return
    _orig_init = cls.__init__
    def _init(self, *args, **kwargs):
        kwargs.setdefault(
            "bar_format",
            "{desc}: {percentage:3.0f}%|{bar}| {n_fmt}/{total_fmt}")
        kwargs.setdefault("ncols", 28)
        _orig_init(self, *args, **kwargs)
    cls.__init__ = _init
    cls._yupy_patched = True


_LAZY_TARGETS = {
    "subprocess": _patch_subprocess,
    "multiprocessing": _patch_multiprocessing,
    "multiprocessing.pool": _patch_mp_submodule,
    "multiprocessing.synchronize": _patch_mp_submodule,
    "multiprocessing.queues": _patch_mp_submodule,
    "multiprocessing.managers": _patch_mp_submodule,
    "multiprocessing.connection": _patch_mp_submodule,
    "multiprocessing.context": _patch_mp_submodule,
    "multiprocessing.sharedctypes": _patch_mp_submodule,
    "multiprocessing.process": _patch_mp_submodule,
    "concurrent.futures": _patch_futures,
    "concurrent.futures.process": _patch_futures,
    "matplotlib": _patch_matplotlib,
    "matplotlib.pyplot": _patch_pyplot,
    "tqdm": _patch_tqdm,
    "tqdm.std": _patch_tqdm,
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


def _install_compat_shims():
    # signal.signal only works in the main thread; user code runs
    # on a worker thread, so store handlers instead of crashing
    # (Flask/asyncio/graceful-exit code registers them at import).
    try:
        import signal as _signal
        if not getattr(_signal, '_yupy_shimmed', False):
            _orig_signal = _signal.signal
            _handlers = {}

            def _signal_shim(sig, handler):
                if threading.current_thread() is threading.main_thread():
                    return _orig_signal(sig, handler)
                old = _handlers.get(sig, _signal.SIG_DFL)
                _handlers[sig] = handler
                return old

            def _getsignal_shim(sig):
                if sig in _handlers:
                    return _handlers[sig]
                try:
                    return _signal.getsignal(sig)
                except Exception:
                    return _signal.SIG_DFL

            _signal.signal = _signal_shim
            _signal.getsignal = _getsignal_shim
            _signal._yupy_shimmed = True
    except Exception:
        pass
    # pwd/grp/readline are absent from the Chaquopy stdlib; tiny
    # shims unlock getpass/pathlib.owner/shutil/rlcompleter.
    import types as _types
    if 'pwd' not in sys.modules:
        try:
            import pwd  # noqa
        except Exception:
            m = _types.ModuleType('pwd')
            from collections import namedtuple as _nt
            _pw = _nt('struct_passwd', 'pw_name pw_passwd pw_uid '
                      'pw_gid pw_gecos pw_dir pw_shell')
            _entry = _pw('pynova', 'x', os.getuid(), os.getgid(),
                         '', os.path.expanduser('~'), '/bin/sh')
            m.struct_passwd = _pw
            m.getpwuid = lambda uid: _entry
            m.getpwnam = lambda name: _entry
            m.getpwall = lambda: [_entry]
            sys.modules['pwd'] = m
    if 'grp' not in sys.modules:
        try:
            import grp  # noqa
        except Exception:
            m = _types.ModuleType('grp')
            from collections import namedtuple as _nt
            _gr = _nt('struct_group', 'gr_name gr_passwd gr_gid gr_mem')
            _entry = _gr('pynova', 'x', os.getgid(), [])
            m.struct_group = _gr
            m.getgrgid = lambda gid: _entry
            m.getgrnam = lambda name: _entry
            m.getgrall = lambda: [_entry]
            sys.modules['grp'] = m
    if 'readline' not in sys.modules:
        try:
            import readline  # noqa
        except Exception:
            m = _types.ModuleType('readline')
            for _n in ('parse_and_bind', 'read_init_file',
                       'read_history_file', 'write_history_file',
                       'clear_history', 'set_completer',
                       'set_completer_delims', 'set_history_length',
                       'add_history', 'remove_history_item',
                       'replace_history_item', 'redisplay',
                       'set_startup_hook', 'set_pre_input_hook',
                       'set_completion_display_matches_hook'):
                setattr(m, _n, lambda *a, **k: None)
            m.get_history_length = lambda: 0
            m.get_current_history_length = lambda: 0
            m.get_history_item = lambda i: None
            m.get_line_buffer = lambda: ''
            m.get_begidx = lambda: 0
            m.get_endidx = lambda: 0
            m.get_completer = lambda: None
            sys.modules['readline'] = m


def _finish_run():
    # Desktop interpreter shutdown: wait non-daemon threads, then
    # run atexit handlers. Without this the 500ms process kill
    # silently drops thread output and cleanup code.
    # atexit first (desktop order): handlers often signal worker
    # threads to stop; joining first deadlocked such programs.
    try:
        import atexit as _atexit
        _atexit._run_exitfuncs()
    except Exception:
        pass
    try:
        import time as _time
        deadline = _time.time() + 10
        current = threading.current_thread()
        for t in list(threading.enumerate()):
            if t is current or t is threading.main_thread():
                continue
            if t.name.startswith('ThreadPoolExecutor'):
                continue
            if not t.daemon and t.is_alive():
                t.join(max(0.1, deadline - _time.time()))
    except Exception:
        pass


def _setup(bridge, work_dir, site_packages, omp_threads=0, env=None,
           cwd=None):
    global _bridge
    _bridge = bridge
    try:
        import pynova_gui
        pynova_gui._set_bridge(bridge)
    except Exception:
        pass
    for key, val in _parse_env(env).items():
        if val is None:
            os.environ.pop(key, None)
        else:
            os.environ[key] = val
    if omp_threads:
        os.environ["OMP_NUM_THREADS"] = str(omp_threads)
    os.environ.setdefault("TERM", "xterm-256color")
    os.environ.setdefault("TQDM_NCOLS", "28")
    # Console renders ANSI and \r; tell libraries the real-ish
    # width so rich/click tables do not overflow at 80 cols.
    os.environ.setdefault("COLUMNS", "40")
    os.environ.setdefault("LINES", "24")
    os.environ.setdefault("FORCE_COLOR", "1")
    # GIS packs (fiona/pyogrio/rasterio/gdal) ship proj.db under
    # chaquopy/share/proj; libproj otherwise looks in its build
    # prefix and every EPSG lookup fails ("Cannot find proj.db").
    # Only point at it when a pack actually installed it, and
    # never override a user-set value from the run config.
    if site_packages:
        _proj = os.path.join(site_packages, "chaquopy", "share",
                             "proj")
        if os.path.isfile(os.path.join(_proj, "proj.db")):
            os.environ.setdefault("PROJ_DATA", _proj)
            os.environ.setdefault("PROJ_LIB", _proj)
        _gdal = os.path.join(site_packages, "chaquopy", "share",
                             "gdal")
        if os.path.isdir(_gdal):
            os.environ.setdefault("GDAL_DATA", _gdal)
    _install_compat_shims()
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
    # PYTHONPATH from the run config: the interpreter is already
    # running, so os.environ alone never reaches sys.path. Split it
    # and insert (script dir is first in the value Java builds), so
    # sub/main.py can import sub/helper like desktop python, and a
    # user-written PYTHONPATH actually works.
    pythonpath = [p for p in os.environ.get("PYTHONPATH", "").split(os.pathsep) if p]
    # Script/project dir first (like CPython), then the run-config cwd,
    # then pip site-packages.
    for entry in [site_packages, cwd, work_dir] + list(reversed(pythonpath)):
        if entry:
            # Move to front even if present: a reused process must
            # not keep an old project's modules ahead of this one.
            while entry in sys.path:
                sys.path.remove(entry)
            sys.path.insert(0, entry)
    target_dir = cwd or work_dir
    if target_dir:
        try:
            os.chdir(target_dir)
        except Exception as e:
            print("无法切换到运行目录 %s：%s" % (target_dir, e),
                  file=sys.stderr)
    if site_packages:
        try:
            import site as _site
            _site.addsitedir(site_packages)
        except Exception:
            pass
    builtins.input = _input
    _apply_disabled_builtins(site_packages)
    _install_numpy_abi_guard(site_packages)
    _patch_os()
    _install_lazy_hooks()


_BUILTIN_MODULES = {
    "requests": ["requests"], "tqdm": ["tqdm"],
    "colorama": ["colorama"], "numpy": ["numpy"],
    "pillow": ["PIL"], "matplotlib": ["matplotlib"],
    "flask": ["flask"], "markupsafe": ["markupsafe"],
    "ddddocr": ["ddddocr"],
}


# Packs built against the numpy 1.x C-API. The scipy pack installs
# numpy 2.x into site-packages (shadowing the builtin 1.26.2), and
# importing these under numpy 2 segfaults the :run process instead
# of raising (aubio 0.4.9 verified on emulator 2026-12-21: the
# mega-pack check died silently at "import aubio"). Intercept with
# a readable ImportError; without the scipy stack they import fine
# against the builtin numpy 1.26.2. cv2 (self-built OpenCV 4.10,
# numpy 1.26 host) does not segfault but dies with the opaque
# "numpy.core.multiarray failed to import" under numpy 2
# (117-pack mega check 2026-12-21); intercept it the same way.
_NUMPY1_ABI_MODULES = {"aubio", "jpegio", "pycocotools.mask", "cv2"}


def _site_packages_numpy_major(site_packages):
    try:
        for name in os.listdir(site_packages):
            if name.startswith("numpy-") and name.endswith(".dist-info"):
                ver = name[len("numpy-"):-len(".dist-info")]
                return int(ver.split(".")[0])
    except Exception:
        pass
    return None


def _install_numpy_abi_guard(site_packages):
    try:
        if not site_packages:
            return
        major = _site_packages_numpy_major(site_packages)
        blocked = set(_NUMPY1_ABI_MODULES) if (major or 0) >= 2 else set()
        if (major or 0) >= 2:
            # Legacy combo: pandas 2.x pack + scipy stack (numpy 2)
            # dies with a raw "numpy.dtype size changed" ValueError
            # (164-pack mega check 2026-12-21). pandas 3 shares the
            # import name and is the numpy-2 build, so only block
            # when the installed pandas dist is older than 3.
            try:
                for name in os.listdir(site_packages):
                    if name.startswith("pandas-") and \
                            name.endswith(".dist-info"):
                        ver = name[len("pandas-"):-len(".dist-info")]
                        if int(ver.split(".")[0]) < 3:
                            blocked.add("pandas")
            except Exception:
                pass
        existing = None
        for finder in sys.meta_path:
            if getattr(finder, "_yupy_numpy_abi_guard", False):
                existing = finder
                break
        if existing is None:
            class _Guard(importlib.abc.MetaPathFinder):
                _yupy_numpy_abi_guard = True
                blocked = set()

                def find_spec(self, fullname, path=None, target=None):
                    hit = None
                    for mod in self.blocked:
                        if fullname == mod or fullname.startswith(mod + "."):
                            hit = mod
                            break
                    if hit is None:
                        return None

                    class _Loader(importlib.abc.Loader):
                        def create_module(self, spec):
                            return None

                        def exec_module(self, module):
                            raise ImportError(
                                "%s 与已安装的 scipy 栈（numpy 2）不兼容："
                                "它按 numpy 1 编译，强行导入会让运行进程"
                                "直接崩溃，已拦截。要用 %s 请先在 Pip 页"
                                "卸载 scipy 库包（恢复内置 numpy 1.26.2）。"
                                % (hit, hit))

                    return importlib.util.spec_from_loader(
                        fullname, _Loader())

            existing = _Guard()
            sys.meta_path.insert(0, existing)
        existing.blocked = blocked
        # A module imported before the guard armed (same reused
        # process, scipy installed between runs) must not slip past.
        for mod in list(sys.modules):
            for hit in blocked:
                if mod == hit or mod.startswith(hit + "."):
                    del sys.modules[mod]
    except Exception:
        pass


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
        for mod in list(sys.modules):
            if mod.split(".")[0] in blocked:
                del sys.modules[mod]
        # Singleton blocker whose blocked set is updated in place:
        # stacking a new finder per run meant restoring a library
        # in the same process stayed blocked. find_spec returns a
        # spec whose loader raises on exec, so optional-dependency
        # probes (find_spec) keep working.
        existing = None
        for finder in sys.meta_path:
            if getattr(finder, "_yupy_blocker", False):
                existing = finder
                break
        if existing is None:
            class _Blocker(importlib.abc.MetaPathFinder):
                _yupy_blocker = True
                blocked = set()

                def find_spec(self, fullname, path=None, target=None):
                    top = fullname.split(".")[0]
                    if top not in self.blocked:
                        return None
                    # User-installed copy in site-packages wins.
                    try:
                        from importlib.machinery import PathFinder
                        spec = PathFinder.find_spec(
                            fullname, [site_packages])
                        if spec is not None:
                            return spec
                    except Exception:
                        pass

                    class _Loader(importlib.abc.Loader):
                        def create_module(self, spec):
                            return None

                        def exec_module(self, module):
                            raise ImportError(
                                "内置库 %s 已被删除（Pip 页可恢复）" % top)

                    return importlib.util.spec_from_loader(
                        fullname, _Loader())

            existing = _Blocker()
            sys.meta_path.insert(0, existing)
        existing.blocked = blocked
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


def _read_source(path):
    with open(path, "rb") as f:
        raw = f.read()
    import tokenize as _tokenize
    import io as _io
    encoding, _ = _tokenize.detect_encoding(_io.BytesIO(raw).readline)
    return raw.decode(encoding or "utf-8")


def _package_context(path):
    """(package, spec) for a script inside a package, so relative
    imports and importlib.resources work like `python -m pkg.mod`."""
    try:
        directory = os.path.dirname(os.path.abspath(path))
        parts = []
        cur = directory
        while os.path.isfile(os.path.join(cur, "__init__.py")):
            parts.append(os.path.basename(cur))
            parent = os.path.dirname(cur)
            if parent == cur:
                break
            cur = parent
        if not parts:
            return "", None
        parts.reverse()
        package = ".".join(parts)
        if cur not in sys.path:
            sys.path.insert(0, cur)
        stem = os.path.splitext(os.path.basename(path))[0]
        fullname = package if stem == "__init__" else package + "." + stem
        import importlib.util as _ilu
        spec = _ilu.spec_from_file_location(fullname, path)
        return package, spec
    except Exception:
        return "", None


def run_file(bridge, path, work_dir, site_packages, argv=None, omp_threads=0,
             env=None, cwd=None):
    _setup(bridge, work_dir, site_packages, omp_threads, env=env, cwd=cwd)
    code_value = 0
    try:
        source = _read_source(path)
        _prime_linecache(path, source)
        sys.argv = [path] + _to_str_list(argv)
        _pkg, _spec = _package_context(path)
        globals_dict = {
            "__name__": "__main__",
            "__file__": path,
            "__builtins__": builtins,
            "__package__": _pkg,
            "__spec__": _spec,
            "__loader__": getattr(_spec, "loader", None),
            "__cached__": getattr(_spec, "cached", None),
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
        _finish_run()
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

    def reset(self):
        # Ctrl-C at the prompt: drop any half-typed block,
        # keep the session and its variables.
        self._console.resetbuffer()
        self._more = False
        self._block = []
        return False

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
            # InteractiveConsole.push only resets its buffer on
            # the normal path; a SystemExit (exit()/quit())
            # leaves the line buffered, so the NEXT command was
            # compiled together with it and died with
            # "multiple statements found while compiling a
            # single statement".
            self._console.resetbuffer()
        except BaseException:
            _print_exception(*sys.exc_info())
            more = False
            self._console.resetbuffer()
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
    # vc378: cap entries; a pasted 1..100000 list parsed and
    # stored every line for no benefit.
    for entry in entries[:1000]:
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
    # vc376: repr() of a huge list/dict/str built the whole
    # string before truncation (pause panel could OOM on the
    # very variable being inspected). Summarise big containers
    # by length + a bounded head instead.
    try:
        if isinstance(value, (list, tuple, set, frozenset, dict)) \
                and len(value) > 20:
            head = repr(list(value)[:5]) if not isinstance(
                value, dict) else repr(
                dict(list(value.items())[:5]))
            text = "%s(len=%d) %s..." % (
                type(value).__name__, len(value), head[:100])
            return text[:limit]
        if isinstance(value, (str, bytes)) and len(value) > limit:
            return repr(value[:limit]) + "...(len=%d)" % len(value)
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
        # vc378: only `limit` rows are shown; sorting 100k
        # globals on every pause was pure latency.
        names = sorted(list(mapping.keys())[:2000],
                       key=lambda n: str(n))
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
        source = _read_source(path)
        _prime_linecache(path, source)
        sys.argv = [path] + _to_str_list(argv)
        _pkg, _spec = _package_context(path)
        globals_dict = {
            "__name__": "__main__",
            "__file__": path,
            "__builtins__": builtins,
            "__package__": _pkg,
            "__spec__": _spec,
            "__loader__": getattr(_spec, "loader", None),
            "__cached__": getattr(_spec, "cached", None),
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
        _finish_run()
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
            source = _read_source(path)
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
