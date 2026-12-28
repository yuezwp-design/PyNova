# PyNova IDE helpers: formatting (black), completion / goto (jedi),
# unit tests + doctests, Git (dulwich), project-wide search/replace
# and project templates.
#
# Every public function returns a JSON string and never raises:
#   {"ok": true, ...}  or  {"ok": false, "error": "...", "message": "..."}
# This module only runs inside the :run process (the editor process
# has no interpreter); IdeTools.java drives it through a headless
# RunnerService helper script. Imports of black/jedi/dulwich are
# lazy so one missing package cannot break the other tools.

import difflib
import io
import json
import os
import re
import sys
import traceback

__all__ = [
    "format_code",
    "completions",
    "goto_definition",
    "run_tests",
    "git_status",
    "git_commit",
    "git_diff",
    "git_log",
    "git_rollback",
    "search_replace",
    "project_template",
    "dispatch",
]

_DIFF_CAP = 30000
_OUTPUT_CAP = 20000
_SKIP_DIRS = {
    ".git", "__pycache__", "site-packages", "node_modules",
    ".venv", "venv", ".idea", ".mypy_cache", ".pytest_cache",
}


def _ok(**kw):
    kw["ok"] = True
    return json.dumps(kw, ensure_ascii=False)


def _err(error, message, **kw):
    kw["ok"] = False
    kw["error"] = error
    kw["message"] = str(message)
    return json.dumps(kw, ensure_ascii=False)


def _guard(fn):
    """Decorator: any exception becomes a JSON error string."""
    def wrapper(*args, **kwargs):
        try:
            return fn(*args, **kwargs)
        except Exception as e:  # noqa: BLE001 - contract: never raise
            return _err(type(e).__name__, str(e) or repr(e),
                        traceback=traceback.format_exc(limit=5)[-2000:])
    wrapper.__name__ = fn.__name__
    return wrapper


def _s(v):
    if v is None:
        return ""
    if isinstance(v, bytes):
        return v.decode("utf-8", "replace")
    return str(v)


# ---------------------------------------------------------------------------
# black formatting
# ---------------------------------------------------------------------------

@_guard
def format_code(code):
    """Format Python source with black. line is 1-based, col 1-based
    on parse errors (matching the editor gutter)."""
    code = _s(code)
    try:
        import black
    except ImportError:
        return _err("missing_dependency",
                    "black 未预置，无法格式化（需在打包时预置 black）")
    try:
        formatted = black.format_str(code, mode=black.Mode())
    except Exception as e:
        # black.parsing.InvalidInput: "Cannot parse: 3:5: ..."
        m = re.search(r"Cannot parse:\s*(\d+):(\d+)", str(e))
        line = int(m.group(1)) if m else 0
        col = int(m.group(2)) if m else 0
        return _err("parse_error", "代码有语法错误，无法格式化：%s" % e,
                    line=line, col=col, column=col)
    return _ok(code=formatted, formatted=formatted,
               changed=(formatted != code))


# ---------------------------------------------------------------------------
# jedi completion / goto
# ---------------------------------------------------------------------------

def _jedi_script(code, path):
    import jedi
    path = _s(path)
    kwargs = {}
    if path and os.path.isfile(path):
        kwargs["path"] = path
        root = os.path.dirname(os.path.abspath(path))
        try:
            kwargs["project"] = jedi.Project(root)
        except Exception:
            pass
    return jedi.Script(code=_s(code), **kwargs)


@_guard
def completions(code, line, col, path=""):
    """line 1-based, col 0-based (jedi convention)."""
    try:
        import jedi  # noqa: F401
    except ImportError:
        return _err("missing_dependency",
                    "jedi 未预置，无法补全（需在打包时预置 jedi）",
                    completions=[], items=[])
    script = _jedi_script(code, path)
    out = []
    for c in script.complete(int(line), int(col))[:40]:
        # No docstring() here: it forces jedi to resolve every
        # candidate (the slow path) and the editor only shows
        # names. description is already computed by jedi.
        desc = _s(getattr(c, "description", ""))
        out.append({
            "name": _s(c.name),
            "type": _s(getattr(c, "type", "")),
            "description": desc[:200],
            "complete": _s(getattr(c, "complete", "")),
        })
    return _ok(completions=out, items=out, count=len(out))


@_guard
def goto_definition(code, line, col, path=""):
    """line 1-based, col 0-based. goto first, infer as fallback."""
    try:
        import jedi  # noqa: F401
    except ImportError:
        return _err("missing_dependency",
                    "jedi 未预置，无法跳转定义（需在打包时预置 jedi）",
                    definitions=[], items=[])
    script = _jedi_script(code, path)
    defs = []
    try:
        defs = list(script.goto(int(line), int(col),
                                follow_imports=True))
    except Exception:
        defs = []
    if not defs:
        try:
            defs = list(script.infer(int(line), int(col)))
        except Exception:
            defs = []
    out = []
    seen = set()
    for d in defs:
        p = _s(getattr(d, "module_path", "") or "")
        item = {
            "path": p,
            "line": int(getattr(d, "line", 0) or 0),
            "col": int(getattr(d, "column", 0) or 0),
            "name": _s(getattr(d, "name", "")),
            "type": _s(getattr(d, "type", "")),
            "description": _s(getattr(d, "description", ""))[:200],
        }
        key = (item["path"], item["line"], item["col"], item["name"])
        if key not in seen:
            seen.add(key)
            out.append(item)
            if len(out) >= 100:  # vc383
                break
    return _ok(definitions=out, items=out, count=len(out))


# ---------------------------------------------------------------------------
# unittest + doctest
# ---------------------------------------------------------------------------

class _RecordingResult(object):
    pass


@_guard
def run_tests(path, work_dir=""):
    """Discover unittest tests under path (file or directory) and run
    doctests from non-test .py files there. Returns counts, a text
    report (truncated) and per-test details."""
    import doctest
    import importlib.util
    import unittest

    path = os.path.abspath(_s(path))
    work_dir = os.path.abspath(_s(work_dir)) if work_dir else (
        path if os.path.isdir(path) else os.path.dirname(path))
    if not os.path.exists(path):
        return _err("not_found", "路径不存在：%s" % path,
                    passed=0, failed=0, errors=0, output="", details=[])

    details = []
    stream = io.StringIO()

    class Result(unittest.TextTestResult):
        def addSuccess(self, test):
            super().addSuccess(test)
            details.append({"name": str(test), "status": "passed",
                            "message": ""})

        def addFailure(self, test, err):
            super().addFailure(test, err)
            details.append({"name": str(test), "status": "failed",
                            "message": self._exc_info_to_string(err, test)[-2000:]})

        def addError(self, test, err):
            super().addError(test, err)
            details.append({"name": str(test), "status": "error",
                            "message": self._exc_info_to_string(err, test)[-2000:]})

        def addSkip(self, test, reason):
            super().addSkip(test, reason)
            details.append({"name": str(test), "status": "skipped",
                            "message": _s(reason)})

    added_path = []
    for entry in (work_dir, path if os.path.isdir(path)
                  else os.path.dirname(path)):
        if entry and entry not in sys.path:
            sys.path.insert(0, entry)
            added_path.append(entry)
    # Repeated calls in one interpreter (offline tests; on device the
    # :run process is fresh each run) must not reuse a previous
    # project's modules: purge anything loaded from this tree and any
    # top-level name that exists as a .py / package in work_dir
    # (core.py, tests/, ...), else `import core` hits the old project.
    local_names = set()
    if os.path.isdir(work_dir):
        for entry in os.listdir(work_dir):
            if entry.endswith(".py"):
                local_names.add(entry[:-3])
            elif os.path.isdir(os.path.join(work_dir, entry)):
                local_names.add(entry)
    for mod_name in list(sys.modules):
        if mod_name.split(".")[0] in local_names:
            del sys.modules[mod_name]
            continue
        mod_file = getattr(sys.modules[mod_name], "__file__", None)
        if mod_file and os.path.abspath(mod_file).startswith(path + os.sep):
            del sys.modules[mod_name]
    old_cwd = os.getcwd()
    try:
        if os.path.isdir(work_dir):
            os.chdir(work_dir)
        loader = unittest.TestLoader()
        suite = unittest.TestSuite()
        if os.path.isdir(path):
            suite.addTests(loader.discover(path, pattern="test*.py",
                                           top_level_dir=work_dir))
            # tests/ subpackage style: discover already recurses, but
            # a tests folder without __init__.py is skipped by
            # discover on some versions; add it explicitly.
            tests_dir = os.path.join(path, "tests")
            if os.path.isdir(tests_dir) and not os.path.isfile(
                    os.path.join(tests_dir, "__init__.py")):
                suite.addTests(loader.discover(tests_dir,
                                               pattern="test*.py",
                                               top_level_dir=tests_dir))
        else:
            suite.addTests(loader.discover(os.path.dirname(path),
                                           pattern=os.path.basename(path),
                                           top_level_dir=work_dir))

        # Doctests: import each non-test module that contains ">>>"
        # under a unique name and add its DocTestSuite.
        doctest_files = []
        if os.path.isdir(path):
            for dirpath, dirnames, filenames in os.walk(path):
                dirnames[:] = [d for d in dirnames if d not in _SKIP_DIRS]
                for name in sorted(filenames):
                    if name.endswith(".py") and not name.startswith("test"):
                        doctest_files.append(os.path.join(dirpath, name))
        elif path.endswith(".py") and not os.path.basename(path).startswith("test"):
            doctest_files.append(path)
        for i, f in enumerate(doctest_files[:50]):
            try:
                with open(f, "r", encoding="utf-8", errors="replace") as fh:
                    if ">>>" not in fh.read():
                        continue
                mod_name = "_yupy_doctest_%d_%s" % (
                    i, re.sub(r"\W", "_", os.path.basename(f)[:-3]))
                spec = importlib.util.spec_from_file_location(mod_name, f)
                module = importlib.util.module_from_spec(spec)
                sys.modules[mod_name] = module
                spec.loader.exec_module(module)
                suite.addTests(doctest.DocTestSuite(module))
            except Exception as e:
                details.append({"name": "doctest import %s" % f,
                                "status": "error", "message": str(e)})

        runner = unittest.TextTestRunner(stream=stream, verbosity=2,
                                         resultclass=Result)
        result = runner.run(suite)
    finally:
        try:
            os.chdir(old_cwd)
        except Exception:
            pass
        for entry in added_path:
            try:
                sys.path.remove(entry)
            except ValueError:
                pass

    failed = len(result.failures)
    errors = len(result.errors) + sum(
        1 for d in details if d["status"] == "error"
        and d["name"].startswith("doctest import"))
    skipped = len(result.skipped)
    total = result.testsRun
    passed = max(0, total - failed - len(result.errors) - skipped)
    output = stream.getvalue()
    if total == 0 and not details:
        output = (output + "\n没有发现测试（test*.py 或 doctest）").strip()
    return _ok(passed=passed, failed=failed, errors=errors,
               skipped=skipped, total=total,
               success=(failed == 0 and errors == 0 and total > 0),
               output=output[:_OUTPUT_CAP],
               truncated=len(output) > _OUTPUT_CAP,
               details=details[:200])


# ---------------------------------------------------------------------------
# Git via dulwich (pure Python; no git binary on Android)
# ---------------------------------------------------------------------------

def _open_repo(repo, init=False):
    """Returns (Repo, initialized_now). Raises ImportError if dulwich
    is missing, ValueError for a bad path."""
    from dulwich.repo import Repo
    from dulwich import porcelain
    repo = os.path.abspath(_s(repo))
    if os.path.isdir(os.path.join(repo, ".git")):
        return Repo(repo), False
    if not init:
        # Read-only git views must not create .git as a side effect;
        # only an explicit commit initialises a missing repo.
        raise ValueError("no_repo")
    os.makedirs(repo, exist_ok=True)
    r = porcelain.init(repo)
    return (r if r is not None else Repo(repo)), True


def _head_info(r):
    branch = ""
    head = ""
    try:
        ref = r.refs.read_ref(b"HEAD")
        if ref and ref.startswith(b"ref: "):
            branch = _s(ref[5:])
            if branch.startswith("refs/heads/"):
                branch = branch[len("refs/heads/"):]
    except Exception:
        pass
    try:
        head = _s(r.head())
    except Exception:
        head = ""
    return branch, head


def _status_dict(r):
    from dulwich import porcelain
    st = porcelain.status(r.path)
    staged = {}
    for key, paths in (st.staged or {}).items():
        staged[_s(key)] = sorted(_s(p) for p in paths)
    return {
        "staged": staged,
        "unstaged": sorted(_s(p) for p in (st.unstaged or [])),
        "untracked": sorted(_s(p) for p in (st.untracked or [])),
    }


@_guard
def git_status(repo):
    try:
        r, initialized = _open_repo(repo, init=False)
    except ValueError:
        return _ok(no_repo=True, initialized=False, branch="", head="",
                   clean=False, staged={}, unstaged=[], untracked=[],
                   commits=[], log=[], count=0, diff="")
    except ImportError:
        return _err("missing_dependency",
                    "dulwich 未预置，Git 功能不可用（需在打包时预置 dulwich）")
    branch, head = _head_info(r)
    st = _status_dict(r)
    clean = not (st["unstaged"] or st["untracked"]
                 or any(st["staged"].values()))
    return _ok(repo=r.path, branch=branch, head=head,
               initialized=initialized, clean=clean, **st)


@_guard
def git_commit(repo, message):
    """Stage everything (add -A) and commit."""
    message = _s(message).strip()
    if not message:
        return _err("empty_message", "提交信息不能为空")
    try:
        r, initialized = _open_repo(repo, init=True)
    except ImportError:
        return _err("missing_dependency",
                    "dulwich 未预置，Git 功能不可用（需在打包时预置 dulwich）")
    from dulwich import porcelain
    # Stage everything (git add -A). porcelain.add(paths=None) scans
    # the *cwd*, not the repo, and only finds untracked files, so
    # pass explicit paths: worktree files through porcelain.add
    # (honours .gitignore), already-tracked paths through r.stage
    # (covers modifications and deletions, ignored or not).
    worktree = []
    for dirpath, dirnames, filenames in os.walk(r.path):
        # vc376: skip symlinks (a link to outside the repo would
        # commit the target's content as a regular file).
        dirnames[:] = [d for d in dirnames if d != ".git"
                       and not os.path.islink(
                           os.path.join(dirpath, d))]
        for name in filenames:
            full = os.path.join(dirpath, name)
            if not os.path.islink(full):
                worktree.append(full)
    if worktree:
        porcelain.add(r.path, paths=worktree)
    try:
        tracked = [_s(p) for p in r.open_index().paths()]
    except Exception:
        tracked = []
    if tracked:
        r.stage(tracked)
    st = _status_dict(r)
    if not any(st["staged"].values()):
        branch, head = _head_info(r)
        return _ok(committed=False, repo=r.path, branch=branch, head=head,
                   initialized=initialized,
                   message="没有可提交的改动")
    # Identity: honour repo config, else a PyNova default so the first
    # commit never fails for missing user.name/user.email.
    author = None
    try:
        cfg = r.get_config()
        name = cfg.get((b"user",), b"name")
        email = cfg.get((b"user",), b"email")
        if name and email:
            author = name + b" <" + email + b">"
    except Exception:
        author = None
    if author is None:
        author = b"PyNova <yupy@localhost>"
    sha = porcelain.commit(r.path, message=message.encode("utf-8"),
                           author=author, committer=author)
    branch, head = _head_info(r)
    return _ok(committed=True, commit=_s(sha), repo=r.path,
               branch=branch, head=head or _s(sha),
               initialized=initialized, commitMessage=message)


@_guard
def git_diff(repo):
    """Unified diff of tracked files: HEAD vs working tree (staged
    and unstaged combined). Untracked files are listed, not diffed,
    matching `git diff`. Text truncated to _DIFF_CAP chars."""
    try:
        r, initialized = _open_repo(repo, init=False)
    except ValueError:
        return _ok(no_repo=True, initialized=False, branch="", head="",
                   clean=False, staged={}, unstaged=[], untracked=[],
                   commits=[], log=[], count=0, diff="")
    except ImportError:
        return _err("missing_dependency",
                    "dulwich 未预置，Git 功能不可用（需在打包时预置 dulwich）")
    from dulwich.index import iter_tree_contents

    head_files = {}
    branch, head = _head_info(r)
    if head:
        try:
            tree_id = r[head.encode()].tree
            for entry in iter_tree_contents(r.object_store, tree_id):
                head_files[_s(entry.path)] = entry.sha
        except Exception:
            head_files = {}
    st = _status_dict(r)
    changed = set(st["unstaged"])
    for paths in st["staged"].values():
        changed.update(paths)
    # Tracked in HEAD but deleted from disk also belongs in the diff.
    for p in head_files:
        if not os.path.isfile(os.path.join(r.path, p)):
            changed.add(p)

    chunks = []
    for p in sorted(changed):
        old = b""
        if p in head_files:
            try:
                old = r.object_store[head_files[p]].data
            except Exception:
                old = b""
        full = os.path.join(r.path, p)
        new = b""
        if os.path.isfile(full):
            with open(full, "rb") as fh:
                new = fh.read()
        if old == new:
            continue
        chunks.append("diff --git a/%s b/%s\n" % (p, p))
        # vc380: whole-file read + splitlines of a huge changed
        # file OOMed before the diff cap ever applied.
        if len(old) > 2 * 1024 * 1024 or len(new) > 2 * 1024 * 1024:
            chunks.append("File too large to diff (%d -> %d bytes)\n"
                          % (len(old), len(new)))
            continue
        if b"\x00" in old[:8192] or b"\x00" in new[:8192]:
            chunks.append("Binary files differ\n")
            continue
        old_lines = old.decode("utf-8", "replace").splitlines(keepends=True)
        new_lines = new.decode("utf-8", "replace").splitlines(keepends=True)
        chunks.extend(difflib.unified_diff(
            old_lines, new_lines, fromfile="a/" + p, tofile="b/" + p))
    diff = "".join(chunks)
    return _ok(repo=r.path, branch=branch, head=head,
               initialized=initialized, diff=diff[:_DIFF_CAP],
               truncated=len(diff) > _DIFF_CAP,
               untracked=st["untracked"], clean=not diff and not st["untracked"])


@_guard
def git_log(repo, limit=50):
    try:
        r, initialized = _open_repo(repo, init=False)
    except ValueError:
        return _ok(no_repo=True, initialized=False, branch="", head="",
                   clean=False, staged={}, unstaged=[], untracked=[],
                   commits=[], log=[], count=0, diff="")
    except ImportError:
        return _err("missing_dependency",
                    "dulwich 未预置，Git 功能不可用（需在打包时预置 dulwich）")
    branch, head = _head_info(r)
    commits = []
    if head:
        walker = r.get_walker(max_entries=min(500, max(1, int(limit))))  # vc380
        for entry in walker:
            c = entry.commit
            commits.append({
                "commit": _s(c.id),
                "short": _s(c.id)[:8],
                "message": _s(c.message).strip(),
                "author": _s(c.author),
                "time": int(getattr(c, "commit_time", 0) or 0),
            })
    return _ok(repo=r.path, branch=branch, head=head,
               initialized=initialized, commits=commits, log=commits,
               count=len(commits))


@_guard
def git_rollback(repo, commit):
    """Hard reset to commit: move the current branch ref, rewrite the
    index and working tree files from that tree, delete tracked files
    absent from it. Untracked files are kept (git reset --hard
    semantics). DESTRUCTIVE - the Java layer must confirm first."""
    commit = _s(commit).strip()
    if not commit:
        return _err("empty_commit", "要回滚到的提交不能为空")
    try:
        r, initialized = _open_repo(repo, init=False)
    except ValueError:
        return _ok(no_repo=True, initialized=False, branch="", head="",
                   clean=False, staged={}, unstaged=[], untracked=[],
                   commits=[], log=[], count=0, diff="")
    except ImportError:
        return _err("missing_dependency",
                    "dulwich 未预置，Git 功能不可用（需在打包时预置 dulwich）")
    from dulwich.index import iter_tree_contents
    from dulwich.objects import Commit

    # Resolve full or abbreviated sha.
    target = None
    try:
        obj = r[commit.encode()]
        if isinstance(obj, Commit):
            target = obj
    except Exception:
        target = None
    if target is None and re.fullmatch(r"[0-9a-fA-F]{4,40}", commit):
        matches = []
        try:
            for sha in r.object_store:
                if _s(sha).startswith(commit.lower()):
                    obj = r.object_store[sha]
                    if isinstance(obj, Commit):
                        matches.append(obj)
        except Exception:
            pass
        if len(matches) == 1:
            target = matches[0]
        elif len(matches) > 1:
            return _err("ambiguous_commit",
                        "提交缩写 %s 不唯一，请用更长的 sha" % commit)
    if target is None:
        return _err("unknown_commit", "找不到提交：%s" % commit)

    # Files tracked now (index) but absent from the target tree must
    # be deleted; build_index_from_tree alone never deletes.
    target_paths = set()
    for entry in iter_tree_contents(r.object_store, target.tree):
        target_paths.add(_s(entry.path))
    try:
        index_paths = [_s(p) for p in r.open_index().paths()]
    except Exception:
        index_paths = []
    removed = []
    repo_root = os.path.realpath(r.path)
    for p in index_paths:
        if p not in target_paths:
            # vc383: a crafted index entry like ../x must never
            # delete outside the repo during rollback.
            full = os.path.realpath(os.path.join(r.path, p))
            if full != repo_root and not full.startswith(
                    repo_root + os.sep):
                continue
            try:
                if os.path.isfile(full) or os.path.islink(full):
                    os.remove(full)
                    removed.append(p)
            except OSError:
                pass

    # Materialise target tree into worktree + index, then move HEAD.
    # (porcelain.reset only resets the index; it does not move HEAD.)
    r.reset_index(target.tree)
    ref = None
    try:
        raw = r.refs.read_ref(b"HEAD")
        if raw and raw.startswith(b"ref: "):
            ref = raw[5:].strip()
    except Exception:
        ref = None
    if ref:
        r.refs[ref] = target.id
    else:
        r.refs[b"HEAD"] = target.id
    branch, head = _head_info(r)
    return _ok(repo=r.path, branch=branch, head=head or _s(target.id),
               commit=_s(target.id), initialized=initialized,
               removed=removed, message=_s(target.message).strip())


# ---------------------------------------------------------------------------
# Project-wide search / replace
# ---------------------------------------------------------------------------

@_guard

def _regex_risky(pat):
    """vc387: catastrophic-backtracking shape check (mirrors the
    editor RegexGuard families). Python re has no timeout, so a
    pattern like (a+)+$ on a long line hung project search."""
    stack = [[False, False, None, False]]  # quant, alt, last atom, last unbounded
    i, n = 0, len(pat)
    def quant_at(j):
        if j >= n:
            return None
        c = pat[j]
        if c in "+*":
            end, unb = j + 1, True
        elif c == "?":
            end, unb = j + 1, False
        elif c == "{":
            m = re.match(r"\{(\d+)(,(\d*))?\}", pat[j:])
            if not m:
                return None
            end = j + m.end()
            unb = m.group(2) is not None and (
                m.group(3) == "" or int(m.group(3)) >= 10)
        else:
            return None
        poss = end < n and pat[end] == "+"
        if end < n and pat[end] in "+?":
            end += 1
        return end, unb and not poss
    while i < n:
        c = pat[i]
        if c == "(":
            stack.append([False, False, None, False])
            i += 1
            if i < n and pat[i] == "?":
                i += 1
                while i < n and pat[i] not in ":)>":
                    i += 1
                if i < n and pat[i] in ":>":
                    i += 1
            continue
        if c == ")":
            if len(stack) <= 1:
                i += 1
                continue
            done = stack.pop()
            i += 1
            q = quant_at(i)
            if q and (done[0] or done[1]):
                return True
            parent = stack[-1]
            if q:
                parent[0] = True
                i = q[0]
            parent[2], parent[3] = None, bool(q and q[1])
            continue
        if c == "|":
            stack[-1][1] = True
            stack[-1][3] = False
            i += 1
            continue
        if c == "\\" and i + 1 < n:
            atom = pat[i:i + 2]
            i += 2
            if atom in ("\\b", "\\B", "\\A", "\\z"):
                stack[-1][3] = False
                continue
        elif c == "[":
            j = i + 1
            if j < n and pat[j] == "^":
                j += 1
            if j < n and pat[j] == "]":
                j += 1
            while j < n and pat[j] != "]":
                j += 2 if pat[j] == "\\" else 1
            atom = pat[i:j + 1]
            i = min(j + 1, n)
        elif c in "+*?":
            i += 1
            continue
        else:
            atom = c
            i += 1
        q = quant_at(i)
        unb = bool(q and q[1])
        frame = stack[-1]
        if q:
            frame[0] = True
            i = q[0]
        if unb and frame[3] and frame[2] == atom:
            return True
        # [0-9] is \d spelled out
        if unb and frame[3] and {frame[2], atom} == {"[0-9]", "\\d"}:
            return True
        frame[2], frame[3] = atom, unb
    return False

def search_replace(root, pattern, replacement, regex=False, apply=False,
                   backup_root=""):
    """Preview (apply=False) or perform (apply=True) a search/replace
    across text files under root. Skips .git/__pycache__/site-packages
    etc. and binary files. Returns per-file hit counts + preview
    lines (before -> after), capped."""
    root = os.path.abspath(_s(root))
    pattern = _s(pattern)
    replacement = _s(replacement)
    if not pattern:
        return _err("empty_pattern", "搜索内容不能为空",
                    files=[], totalMatches=0, totalFiles=0)
    if not os.path.isdir(root):
        return _err("not_found", "项目目录不存在：%s" % root,
                    files=[], totalMatches=0, totalFiles=0)
    if regex:
        if _regex_risky(pattern):
            return _err("risky_regex",
                        "这个正则可能导致回溯爆炸（如 (a+)+、.*.*），"
                        "已拒绝执行，请改写后再试",
                        files=[], totalMatches=0, totalFiles=0)
        try:
            rx = re.compile(pattern)
        except re.error as e:
            return _err("bad_regex", "正则表达式有误：%s" % e,
                        files=[], totalMatches=0, totalFiles=0)
    else:
        rx = re.compile(re.escape(pattern))

    def _repl(m):
        if regex:
            try:
                return m.expand(replacement)
            except Exception:
                return replacement
        return replacement

    files = []
    errors = []
    total_matches = 0
    total_files = 0
    skipped = 0
    preview_budget = 200
    backup_root = _s(backup_root) if apply else ""
    root_real = os.path.realpath(root)
    for dirpath, dirnames, filenames in os.walk(root):
        # vc376: never descend symlinked dirs or read/write
        # symlinked files -- a link inside the project pointing
        # outside used to leak the outside file into the preview
        # and get rewritten by apply.
        dirnames[:] = sorted(
            d for d in dirnames if d not in _SKIP_DIRS
            and not os.path.islink(os.path.join(dirpath, d)))
        for name in sorted(filenames):
            full = os.path.join(dirpath, name)
            if os.path.islink(full):
                skipped += 1
                continue
            real = os.path.realpath(full)
            if real != root_real and not real.startswith(
                    root_real + os.sep):
                skipped += 1
                continue
            try:
                if os.path.getsize(full) > 2 * 1024 * 1024:
                    skipped += 1
                    continue
                with open(full, "rb") as fh:
                    raw = fh.read()
            except OSError:
                skipped += 1
                continue
            if b"\x00" in raw[:8192]:
                skipped += 1
                continue  # binary
            try:
                text = raw.decode("utf-8")
            except UnicodeDecodeError:
                skipped += 1
                continue
            # vc381: count without storing every match (pattern
            # "a" in a 2MB file built ~2M match objects); keep
            # only the first few for preview.
            matches = []
            match_count = 0
            for _m in rx.finditer(text):
                match_count += 1
                if len(matches) < 5:
                    matches.append(_m)
            if not match_count:
                continue
            rel = os.path.relpath(full, root)
            preview = []
            for m in matches:
                if len(preview) >= 5 or preview_budget <= 0:
                    break
                line_no = text.count("\n", 0, m.start()) + 1
                line_start = text.rfind("\n", 0, m.start()) + 1
                line_end = text.find("\n", m.end())
                if line_end < 0:
                    line_end = len(text)
                before = text[line_start:line_end]
                after = rx.sub(_repl, before)
                preview.append({
                    "line": line_no,
                    "text": before.strip()[:200],
                    "replaced": after.strip()[:200],
                })
                preview_budget -= 1
            if apply:
                if backup_root:
                    try:
                        dest = os.path.join(backup_root, rel)
                        os.makedirs(os.path.dirname(dest), exist_ok=True)
                        with open(dest, "wb") as fh:
                            fh.write(raw)
                    except OSError as e:
                        errors.append({"path": rel,
                                       "error": "backup_failed: %s" % e})
                        continue
                new_text = rx.sub(_repl, text)
                # vc376: atomic replace (temp + rename, mode kept)
                # so a crash mid-write cannot truncate the file;
                # per-file errors are reported, not fatal to the
                # files already replaced.
                try:
                    tmp = full + ".pynova-tmp"
                    with open(tmp, "w", encoding="utf-8",
                              newline="") as fh:
                        fh.write(new_text)
                    try:
                        os.chmod(tmp, os.stat(full).st_mode)
                    except OSError:
                        pass
                    os.replace(tmp, full)
                except OSError as e:
                    errors.append({"path": rel,
                                   "error": "write_failed: %s" % e})
                    try:
                        os.remove(full + ".pynova-tmp")
                    except OSError:
                        pass
                    continue
            # vc381: cap listed files; totals stay exact.
            if len(files) < 1000:
                files.append({"path": rel, "count": match_count,
                              "preview": preview})
            total_files += 1
            total_matches += match_count
    return _ok(root=root, applied=bool(apply), regex=bool(regex),
               files=files, totalFiles=total_files,
               totalMatches=total_matches, errors=errors,
               skipped=skipped, backupDir=backup_root)


# ---------------------------------------------------------------------------
# Project templates
# ---------------------------------------------------------------------------
# flask is not preinstalled, so "web"/"flask" use stdlib http.server.
# Every template: main.py + a module + README.md + requirements.txt
# + tests/test_*.py + .gitignore. __NAME__ is replaced by the folder
# name. Existing non-empty destinations are never overwritten.

_TEMPLATES = {
    "basic": {
        "requirements": "# 暂无第三方依赖\n",
        "files": {
            "main.py": '''"""__NAME__ 入口。"""

from core import greet


def main():
    print(greet("PyNova"))


if __name__ == "__main__":
    main()
''',
            "core.py": '''"""__NAME__ 的核心逻辑。"""


def greet(name):
    """返回一句问候。

    >>> greet("世界")
    '你好，世界！'
    """
    return f"你好，{name}！"


def add(a, b):
    return a + b
''',
            "tests/test_core.py": '''import unittest

from core import add, greet


class TestCore(unittest.TestCase):
    def test_greet(self):
        self.assertEqual(greet("世界"), "你好，世界！")

    def test_add(self):
        self.assertEqual(add(2, 3), 5)


if __name__ == "__main__":
    unittest.main()
''',
        },
    },
    "web": {
        "requirements": "# 使用标准库 http.server，暂无第三方依赖\n",
        "files": {
            "main.py": '''"""__NAME__：标准库 http.server 小网站（无第三方依赖）。"""

from http.server import BaseHTTPRequestHandler, HTTPServer

from core import render_page


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        body = render_page(self.path).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        print(fmt % args)


def main(port=8000):
    server = HTTPServer(("127.0.0.1", port), Handler)
    print(f"打开 http://127.0.0.1:{port}/ 查看，Ctrl+C 停止")
    server.serve_forever()


if __name__ == "__main__":
    main()
''',
            "core.py": '''"""页面渲染（纯函数，方便测试）。"""


def render_page(path="/"):
    """根据路径返回 HTML。

    >>> "首页" in render_page("/")
    True
    """
    title = "首页" if path == "/" else path
    return (
        "<!DOCTYPE html><html lang=\\"zh\\"><head><meta charset=\\"utf-8\\">"
        f"<title>{title}</title></head><body>"
        f"<h1>{title}</h1><p>来自 __NAME__</p></body></html>"
    )
''',
            "tests/test_core.py": '''import unittest

from core import render_page


class TestRender(unittest.TestCase):
    def test_home(self):
        self.assertIn("首页", render_page("/"))

    def test_path_title(self):
        self.assertIn("/about", render_page("/about"))


if __name__ == "__main__":
    unittest.main()
''',
        },
    },
    "data": {
        "requirements": "matplotlib\n",
        "files": {
            "main.py": '''"""__NAME__：数据统计 + matplotlib 画图，保存 chart.png。"""

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt

from core import summarize

DATA = [12, 19, 7, 25, 16, 22, 9]


def main():
    stats = summarize(DATA)
    print(stats)
    plt.figure(figsize=(6, 4))
    plt.bar(range(len(DATA)), DATA)
    plt.title("__NAME__")
    plt.savefig("chart.png", dpi=120)
    print("已保存 chart.png")


if __name__ == "__main__":
    main()
''',
            "core.py": '''"""数据统计（纯函数，方便测试）。"""


def summarize(values):
    """返回 count/sum/mean/max/min。

    >>> summarize([1, 2, 3])["mean"]
    2.0
    """
    values = list(values)
    if not values:
        return {"count": 0, "sum": 0, "mean": 0.0, "max": None, "min": None}
    total = sum(values)
    return {
        "count": len(values),
        "sum": total,
        "mean": total / len(values),
        "max": max(values),
        "min": min(values),
    }
''',
            "tests/test_core.py": '''import unittest

from core import summarize


class TestSummarize(unittest.TestCase):
    def test_basic(self):
        s = summarize([1, 2, 3])
        self.assertEqual(s["count"], 3)
        self.assertEqual(s["mean"], 2.0)
        self.assertEqual(s["max"], 3)

    def test_empty(self):
        self.assertEqual(summarize([])["count"], 0)


if __name__ == "__main__":
    unittest.main()
''',
        },
    },
    "cli": {
        "requirements": "# 暂无第三方依赖\n",
        "files": {
            "main.py": '''"""__NAME__：命令行工具。用法：python main.py 你好 --upper --repeat 2"""

import argparse

from core import transform


def main(argv=None):
    parser = argparse.ArgumentParser(description="__NAME__")
    parser.add_argument("text", help="要处理的文本")
    parser.add_argument("--upper", action="store_true", help="转大写")
    parser.add_argument("--repeat", type=int, default=1, help="重复次数")
    args = parser.parse_args(argv)
    print(transform(args.text, upper=args.upper, repeat=args.repeat))


if __name__ == "__main__":
    main()
''',
            "core.py": '''"""文本变换（纯函数，方便测试）。"""


def transform(text, upper=False, repeat=1):
    """按选项变换文本。

    >>> transform("hi", upper=True, repeat=2)
    'HIHI'
    """
    out = text.upper() if upper else text
    return out * max(1, repeat)
''',
            "tests/test_core.py": '''import unittest

from core import transform


class TestTransform(unittest.TestCase):
    def test_upper_repeat(self):
        self.assertEqual(transform("hi", upper=True, repeat=2), "HIHI")

    def test_plain(self):
        self.assertEqual(transform("hi"), "hi")


if __name__ == "__main__":
    unittest.main()
''',
        },
    },
    "unittest": {
        "requirements": "# 暂无第三方依赖\n",
        "files": {
            "main.py": '''"""__NAME__ 入口：演示 calculator，并提示怎么跑测试。"""

from calculator import Calculator


def main():
    calc = Calculator()
    print("1 + 2 =", calc.add(1, 2))
    print("跑测试：在 IDE 菜单里点「运行测试」，或运行 tests/test_calculator.py")


if __name__ == "__main__":
    main()
''',
            "calculator.py": '''"""一个带 doctest 的计算器。"""


class Calculator:
    """简单计算器。

    >>> Calculator().add(1, 2)
    3
    >>> Calculator().divide(1, 0)
    Traceback (most recent call last):
    ...
    ZeroDivisionError: 除数不能为 0
    """

    def add(self, a, b):
        return a + b

    def subtract(self, a, b):
        return a - b

    def multiply(self, a, b):
        return a * b

    def divide(self, a, b):
        if b == 0:
            raise ZeroDivisionError("除数不能为 0")
        return a / b
''',
            "tests/test_calculator.py": '''import unittest

from calculator import Calculator


class TestCalculator(unittest.TestCase):
    def setUp(self):
        self.calc = Calculator()

    def test_add(self):
        self.assertEqual(self.calc.add(1, 2), 3)

    def test_divide_by_zero(self):
        with self.assertRaises(ZeroDivisionError):
            self.calc.divide(1, 0)


if __name__ == "__main__":
    unittest.main()
''',
        },
    },
}

_TEMPLATE_ALIASES = {"flask": "web", "http": "web", "matplotlib": "data"}


@_guard
def project_template(kind, dest):
    kind = _s(kind).strip().lower()
    kind = _TEMPLATE_ALIASES.get(kind, kind)
    if kind not in _TEMPLATES:
        return _err("unknown_template",
                    "未知模板：%s（可选 basic/web/data/cli/unittest）" % kind,
                    kinds=sorted(_TEMPLATES))
    dest = os.path.abspath(_s(dest))
    if os.path.isdir(dest) and os.listdir(dest):
        return _err("dest_not_empty",
                    "目标文件夹已存在且非空，不覆盖：%s" % dest)
    if os.path.isfile(dest):
        return _err("dest_is_file", "目标已是文件：%s" % dest)
    name = os.path.basename(dest) or "project"
    tpl = _TEMPLATES[kind]
    written = []
    for rel, content in tpl["files"].items():
        full = os.path.join(dest, rel)
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(content.replace("__NAME__", name))
        written.append(rel)
    extras = {
        "README.md": (
            "# %s\n\n由 PyNova %s 模板生成。\n\n"
            "- 运行：运行 `main.py`\n"
            "- 测试：IDE 菜单「运行测试」（unittest + doctest）\n"
            "- 依赖：见 `requirements.txt`\n" % (name, kind)),
        "requirements.txt": tpl["requirements"],
        ".gitignore": "__pycache__/\n*.pyc\nchart.png\n",
        "tests/__init__.py": "",
    }
    for rel, content in extras.items():
        full = os.path.join(dest, rel)
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(content)
        written.append(rel)
    return _ok(kind=kind, dest=dest, name=name, files=sorted(written))


# ---------------------------------------------------------------------------
# Dispatch used by IdeTools.java's headless helper script
# ---------------------------------------------------------------------------

_DISPATCH = {
    "format_code": format_code,
    "completions": completions,
    "goto_definition": goto_definition,
    "run_tests": run_tests,
    "git_status": git_status,
    "git_commit": git_commit,
    "git_diff": git_diff,
    "git_log": git_log,
    "git_rollback": git_rollback,
    "search_replace": search_replace,
    "project_template": project_template,
}


def dispatch(name, args_json):
    """name: function name; args_json: JSON object of kwargs.
    Always returns a JSON string."""
    fn = _DISPATCH.get(_s(name))
    if fn is None:
        return _err("unknown_function", "未知 IDE 功能：%s" % name)
    try:
        args = json.loads(args_json) if isinstance(args_json, str) else dict(args_json)
    except Exception as e:
        return _err("bad_args", "参数不是合法 JSON：%s" % e)
    if not isinstance(args, dict):
        return _err("bad_args", "参数必须是 JSON 对象")
    return fn(**args)
