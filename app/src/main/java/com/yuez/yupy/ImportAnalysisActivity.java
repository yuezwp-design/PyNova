package com.yuez.yupy;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 导入分析: list every library this code needs, whether it is already
 * imported or only referenced (pd.xxx with no import, greet() defined
 * in a sibling module, ...). Rows are checkbox-selectable; copying
 * yields plain import statements, one per line:
 *     import pandas as pd
 *     from pathlib import Path
 *
 * Rigour notes:
 * - strings/comments are masked (f-string expressions kept) so names
 *   inside literals never count as references;
 * - multi-line / parenthesised / semicolon imports are parsed as
 *   logical statements, each bound name kept with its exact statement;
 * - a referenced name only counts as "needs import" when it is not
 *   bound in an enclosing scope (params, assignments, for/with/except
 *   targets, comprehension and lambda variables, def/class names,
 *   with class-scope bindings invisible inside methods);
 * - Analyzer's undefined-name issues are cross-checked as a second
 *   signal; star imports and ambiguous sibling definitions are
 *   listed but left unchecked instead of guessed.
 */
public class ImportAnalysisActivity extends Activity {

    /** Referenced identifier -> import statement that provides it. */
    private static final Map<String, String> KNOWN = new LinkedHashMap<>();
    static {
        String[][] rows = {
            // Conventional aliases
            {"pd", "import pandas as pd"}, {"np", "import numpy as np"},
            {"plt", "import matplotlib.pyplot as plt"},
            {"sns", "import seaborn as sns"}, {"tf", "import tensorflow as tf"},
            {"cv2", "import cv2"}, {"etree", "from lxml import etree"},
            {"Image", "from PIL import Image"},
            {"ImageDraw", "from PIL import ImageDraw"},
            {"ImageFont", "from PIL import ImageFont"},
            {"BeautifulSoup", "from bs4 import BeautifulSoup"},
            {"DataFrame", "from pandas import DataFrame"},
            {"Series", "from pandas import Series"},
            {"Flask", "from flask import Flask"},
            {"FastAPI", "from fastapi import FastAPI"},
            {"APIRouter", "from fastapi import APIRouter"},
            {"BaseModel", "from pydantic import BaseModel"},
            {"Field", "from pydantic import Field"},
            {"create_engine", "from sqlalchemy import create_engine"},
            {"sessionmaker", "from sqlalchemy.orm import sessionmaker"},
            {"declarative_base", "from sqlalchemy.orm import declarative_base"},
            {"tqdm", "from tqdm import tqdm"},
            // Stdlib names commonly used without importing
            {"Path", "from pathlib import Path"},
            {"PurePath", "from pathlib import PurePath"},
            {"datetime", "from datetime import datetime"},
            {"date", "from datetime import date"},
            {"time", "import time"}, {"timedelta", "from datetime import timedelta"},
            {"timezone", "from datetime import timezone"},
            {"Counter", "from collections import Counter"},
            {"defaultdict", "from collections import defaultdict"},
            {"deque", "from collections import deque"},
            {"OrderedDict", "from collections import OrderedDict"},
            {"namedtuple", "from collections import namedtuple"},
            {"lru_cache", "from functools import lru_cache"},
            {"wraps", "from functools import wraps"},
            {"partial", "from functools import partial"},
            {"reduce", "from functools import reduce"},
            {"dataclass", "from dataclasses import dataclass"},
            {"field", "from dataclasses import field"},
            {"Enum", "from enum import Enum"},
            {"IntEnum", "from enum import IntEnum"},
            {"ABC", "from abc import ABC"},
            {"abstractmethod", "from abc import abstractmethod"},
            {"Thread", "from threading import Thread"},
            {"Lock", "from threading import Lock"},
            {"Queue", "from queue import Queue"},
            {"Decimal", "from decimal import Decimal"},
            {"Fraction", "from fractions import Fraction"},
            {"UUID", "from uuid import UUID"},
            {"urlopen", "from urllib.request import urlopen"},
            {"Request", "from urllib.request import Request"},
            {"quote", "from urllib.parse import quote"},
            {"unquote", "from urllib.parse import unquote"},
            {"urlparse", "from urllib.parse import urlparse"},
            {"parse_qs", "from urllib.parse import parse_qs"},
            {"urlencode", "from urllib.parse import urlencode"},
            {"Tk", "from tkinter import Tk"},
            {"ttk", "from tkinter import ttk"},
            {"messagebox", "from tkinter import messagebox"},
            {"filedialog", "from tkinter import filedialog"},
            {"List", "from typing import List"},
            {"Dict", "from typing import Dict"},
            {"Set", "from typing import Set"},
            {"Tuple", "from typing import Tuple"},
            {"Optional", "from typing import Optional"},
            {"Union", "from typing import Union"},
            {"Any", "from typing import Any"},
            {"Callable", "from typing import Callable"},
            {"Iterable", "from typing import Iterable"},
            {"Iterator", "from typing import Iterator"},
            {"Sequence", "from typing import Sequence"},
            {"Mapping", "from typing import Mapping"},
            {"Literal", "from typing import Literal"},
            {"Final", "from typing import Final"},
            {"overload", "from typing import overload"},
            {"contextmanager", "from contextlib import contextmanager"},
            {"suppress", "from contextlib import suppress"},
            {"product", "from itertools import product"},
            {"permutations", "from itertools import permutations"},
            {"combinations", "from itertools import combinations"},
            {"chain", "from itertools import chain"},
            {"groupby", "from itertools import groupby"},
            {"islice", "from itertools import islice"},
            {"accumulate", "from itertools import accumulate"},
            {"heappush", "from heapq import heappush"},
            {"heappop", "from heapq import heappop"},
            {"bisect_left", "from bisect import bisect_left"},
            {"bisect_right", "from bisect import bisect_right"},
            {"StringIO", "from io import StringIO"},
            {"BytesIO", "from io import BytesIO"},
            {"ArgumentParser", "from argparse import ArgumentParser"},
            {"ConfigParser", "from configparser import ConfigParser"},
            {"ZipFile", "from zipfile import ZipFile"},
            {"TemporaryDirectory", "from tempfile import TemporaryDirectory"},
            {"NamedTemporaryFile", "from tempfile import NamedTemporaryFile"},
            {"b64encode", "from base64 import b64encode"},
            {"b64decode", "from base64 import b64decode"},
            {"md5", "from hashlib import md5"},
            {"sha256", "from hashlib import sha256"},
        };
        for (String[] r : rows) KNOWN.put(r[0], r[1]);
        // Module names used directly: os.path, requests.get, json.loads...
        String[] modules = {
            "os", "sys", "re", "json", "math", "random", "csv", "sqlite3",
            "hashlib", "base64", "threading", "asyncio", "socket", "shutil",
            "glob", "zipfile", "tarfile", "subprocess", "pathlib", "typing",
            "collections", "itertools", "functools", "datetime", "logging",
            "traceback", "pickle", "struct", "array", "heapq", "bisect",
            "queue", "copy", "unittest", "argparse", "configparser",
            "decimal", "fractions", "statistics", "calendar", "locale",
            "codecs", "platform", "signal", "weakref", "gc", "inspect",
            "ast", "pprint", "operator", "secrets", "uuid", "hmac", "ssl",
            "email", "html", "xml", "webbrowser", "getpass", "importlib",
            "pkgutil", "io", "string", "textwrap", "dataclasses", "enum",
            "abc", "contextlib", "tempfile", "urllib", "http", "tkinter",
            "requests", "pandas", "numpy", "matplotlib", "seaborn", "flask",
            "django", "fastapi", "aiohttp", "httpx", "tornado", "yaml",
            "openpyxl", "docx", "pptx", "fitz", "sklearn", "torch",
            "tensorflow", "pygame", "kivy", "selenium", "playwright",
            "paramiko", "redis", "pymysql", "sqlalchemy", "lxml", "bs4",
            "PIL", "Crypto", "nacl", "jwt", "dotenv", "serial", "git",
            "grpc", "cryptography", "dateutil", "attr", "attrs", "click",
            "jinja2", "werkzeug", "uvicorn", "pydantic", "httplib2",
            "websocket", "websockets", "schedule", "apscheduler", "celery",
            "pytest", "coverage", "black", "jedi", "dulwich", "sympy",
            "scipy", "networkx", "plotly", "streamlit", "gradio", "openai",
            "anthropic", "langchain", "transformers", "datasets",
        };
        for (String m : modules) {
            if (!KNOWN.containsKey(m)) KNOWN.put(m, "import " + m);
        }
    }

    private static final Set<String> KEYWORDS = new HashSet<>(Arrays.asList(
            "False", "None", "True", "and", "as", "assert", "async", "await",
            "break", "class", "continue", "def", "del", "elif", "else",
            "except", "finally", "for", "from", "global", "if", "import",
            "in", "is", "lambda", "nonlocal", "not", "or", "pass", "raise",
            "return", "try", "while", "with", "yield", "match", "case"));

    private static final Set<String> BUILTINS = new HashSet<>(Arrays.asList(
            "abs", "aiter", "all", "anext", "any", "ascii", "bin", "bool",
            "breakpoint", "bytearray", "bytes", "callable", "chr",
            "classmethod", "compile", "complex", "delattr", "dict", "dir",
            "divmod", "enumerate", "eval", "exec", "filter", "float",
            "format", "frozenset", "getattr", "globals", "hasattr", "hash",
            "help", "hex", "id", "input", "int", "isinstance", "issubclass",
            "iter", "len", "list", "locals", "map", "max", "memoryview",
            "min", "next", "object", "oct", "open", "ord", "pow", "print",
            "property", "range", "repr", "reversed", "round", "set",
            "setattr", "slice", "sorted", "staticmethod", "str", "sum",
            "super", "tuple", "type", "vars", "zip", "__import__",
            "self", "cls", "__name__", "__file__", "__doc__", "__package__",
            "__loader__", "__spec__", "__builtins__", "__cached__",
            "__annotations__", "__all__", "__debug__"));

    private static final String IDENT = "[\\p{L}_][\\p{L}\\p{Mn}\\p{Mc}\\p{Nd}\\p{Pc}_]*";
    private static final Pattern IDENT_P = Pattern.compile(IDENT);

    private static final class Item {
        String statement;
        String bound;       // name the statement binds (may be "")
        int line;           // first reference / import line, 1-based
        boolean imported;
        boolean referenced;
        boolean checked = false;
        String note = "";
    }

    /** A binding with the line range where it is visible. */
    private static final class Binding {
        String name;
        int fromLine;
        int toLine;         // inclusive; Integer.MAX_VALUE = module level
        boolean classScope; // invisible inside nested def/class bodies
        int ownerIndent = -1;
    }

    private LinearLayout list;
    private final List<Item> items = new ArrayList<>();
    private final List<TextView> boxes = new ArrayList<>();
    private TextView summary;
    private String code = "";
    private String projectDir = "";
    private boolean syntaxBroken;

    @Override
    protected void onResume() {
        super.onResume();
        Ui.recreateIfThemeStale(this);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.applyTheme(this);
        String fileName = getIntent().getStringExtra("name");
        if (fileName == null) fileName = "当前文件";
        projectDir = getIntent().getStringExtra("projectDir");
        if (projectDir == null) projectDir = "";
        String path = getIntent().getStringExtra("codePath");

        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        root.addView(Ui.topBar(this, "导入分析", fileName, true),
                Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        // Top actions, equal width like the reference: 反选 / 复制.
        LinearLayout actions = Ui.row(this);
        actions.setPadding(Ui.dp(this, 20), Ui.dp(this, 12),
                Ui.dp(this, 20), Ui.dp(this, 4));
        TextView invert = Ui.button(this, "反选", false);
        invert.setOnClickListener(v -> {
            for (Item it : items) it.checked = !it.checked;
            refreshBoxes();
            refreshSummary();
        });
        TextView copy = Ui.button(this, "复制", false);
        copy.setOnClickListener(v -> copySelected());
        LinearLayout.LayoutParams half = Ui.lp(0, Ui.dp(this, 48), 1);
        actions.addView(invert, half);
        LinearLayout.LayoutParams half2 = Ui.lp(0, Ui.dp(this, 48), 1);
        half2.setMarginStart(Ui.dp(this, 12));
        actions.addView(copy, half2);
        root.addView(actions);

        summary = Ui.text(this, "", 12, Ui.MUTED, false);
        summary.setPadding(Ui.dp(this, 20), Ui.dp(this, 8),
                Ui.dp(this, 20), Ui.dp(this, 4));
        root.addView(summary);
        root.addView(Ui.divider(this));

        ScrollView scroll = new ScrollView(this);
        list = Ui.col(this);
        list.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20), Ui.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        summary.setText("正在分析…");
        // File read + full analysis + sibling scan off the UI
        // thread: a large file/project froze the page on open.
        new Thread(() -> {
            try {
                File f = path == null ? null : new File(path);
                if (f != null && f.length() <= 4L * 1024 * 1024) {
                    code = Io.read(f);
                }
            } catch (Exception ignored) {}
            if (code == null) code = "";
            List<Item> found;
            try {
                found = analyze();
            } catch (Throwable t) {
                found = new ArrayList<>();
            }
            final List<Item> result = found;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                items.clear();
                items.addAll(result);
                render();
            });
        }, "import-analysis").start();
    }

    private void render() {
        list.removeAllViews();
        boxes.clear();
        if (items.isEmpty()) {
            TextView empty = Ui.text(this,
                    "没有检测到需要的库\n代码没有引用外部库，也没有导入。",
                    14, Ui.MUTED, false);
            empty.setPadding(0, Ui.dp(this, 24), 0, 0);
            list.addView(empty);
        }
        for (Item it : items) list.addView(itemRow(it));
        refreshSummary();
    }

    private View itemRow(final Item it) {
        LinearLayout row = Ui.row(this);
        row.setMinimumHeight(Ui.dp(this, 56));
        row.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        LinearLayout texts = Ui.col(this);
        TextView title = Ui.text(this, it.statement, 15, Ui.TEXT, true);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        texts.addView(title);
        String sub = (it.imported
                ? (it.referenced ? "已导入" : "已导入 · 未引用")
                : "未导入")
                + " · 第 " + it.line + " 行"
                + (it.note.isEmpty() ? "" : " · " + it.note);
        TextView subView = Ui.text(this, sub, 12,
                it.imported ? Ui.MUTED : Ui.RED, false);
        LinearLayout.LayoutParams sp = Ui.lp(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = Ui.dp(this, 2);
        texts.addView(subView, sp);
        row.addView(texts, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        final TextView box = new TextView(this);
        box.setGravity(Gravity.CENTER);
        box.setTextSize(15);
        box.setContentDescription("选择 " + it.statement);
        LinearLayout.LayoutParams bp = Ui.lp(Ui.dp(this, 28), Ui.dp(this, 28));
        bp.setMarginStart(Ui.dp(this, 12));
        row.addView(box, bp);
        boxes.add(box);
        styleBox(box, it.checked);

        row.setClickable(true);
        Ui.addRipple(row, 0);
        row.setOnClickListener(v -> {
            it.checked = !it.checked;
            styleBox(box, it.checked);
            refreshSummary();
        });
        LinearLayout wrap = Ui.col(this);
        wrap.addView(row);
        wrap.addView(Ui.divider(this));
        return wrap;
    }

    private void styleBox(TextView box, boolean checked) {
        box.setText(checked ? "✓" : "");
        box.setTextColor(Ui.TEXT);
        box.setBackground(Ui.bgStroke(
                checked ? Ui.TRACK : Ui.CARD, Ui.BORDER, 6, this));
    }

    private void refreshBoxes() {
        for (int i = 0; i < items.size() && i < boxes.size(); i++) {
            styleBox(boxes.get(i), items.get(i).checked);
        }
    }

    private void refreshSummary() {
        int selected = 0;
        int missing = 0;
        for (Item it : items) {
            if (it.checked) selected++;
            if (!it.imported) missing++;
        }
        String s = "共 " + items.size() + " 个库"
                + (items.isEmpty() ? "" : missing > 0 ? "，其中 " + missing + " 个未导入" : "，全部已导入")
                + " · 已选 " + selected + " 条";
        if (syntaxBroken) s += "\n代码有语法错误，结果可能不完整";
        summary.setText(s);
    }

    private void copySelected() {
        List<String> lines = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Item it : items) {
            if (it.checked && seen.add(it.statement)) lines.add(it.statement);
        }
        if (lines.isEmpty()) {
            Ui.notice(this, "请先勾选要复制的导入");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(l);
        }
        ClipboardManager cm = (ClipboardManager)
                getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("import", sb.toString()));
        }
        Ui.notice(this, "已复制 " + lines.size() + " 条导入");
    }

    // ---------------- analysis ----------------

    private List<Item> analyze() {
        String masked = mask(code);
        String[] lines = masked.split("\n", -1);
        int[] indent = new int[lines.length];
        for (int i = 0; i < lines.length; i++) indent[i] = indentOf(lines[i]);

        // Logical statements (join bracket/backslash continuations).
        List<int[]> stmts = logicalStatements(lines);
        Set<Integer> importLines = new HashSet<>();
        Map<String, Item> byStatement = new LinkedHashMap<>();
        Map<String, Item> importedBound = new HashMap<>();
        boolean starImport = false;
        String starFrom = "";

        for (int[] st : stmts) {
            String text = joinLines(lines, st[0], st[1]).trim();
            // Split semicolon statements at top level.
            for (String part : splitSemicolons(text)) {
                String s = part.trim();
                if (s.startsWith("import ") || s.startsWith("from ")) {
                    for (int ln = st[0]; ln <= st[1]; ln++) importLines.add(ln);
                    List<Item> parsed = parseImport(s, st[0] + 1);
                    for (Item it : parsed) {
                        if (it.bound.equals("*")) {
                            starImport = true;
                            starFrom = it.statement;
                        }
                        Item prev = byStatement.get(it.statement);
                        if (prev == null) {
                            byStatement.put(it.statement, it);
                            if (!it.bound.isEmpty() && !it.bound.equals("*")) {
                                importedBound.put(it.bound, it);
                            }
                        }
                    }
                }
            }
        }

        // Dynamic imports with a literal module name.
        Matcher dyn = Pattern.compile(
                "(?:__import__|import_module)\\s*\\(\\s*['\"]([\\w.]+)['\"]")
                .matcher(code);
        while (dyn.find()) {
            String mod = dyn.group(1);
            String stmt = "import " + mod;
            if (!byStatement.containsKey(stmt)) {
                Item it = new Item();
                it.statement = stmt;
                it.bound = mod.split("\\.")[0];
                it.line = lineOf(code, dyn.start());
                it.imported = true;
                it.referenced = true;
                it.note = "动态导入";
                byStatement.put(stmt, it);
                importedBound.put(it.bound, it);
            }
        }

        List<Binding> bindings = collectBindings(lines, indent, stmts);
        // Imported names are module-level bindings too.
        for (String name : importedBound.keySet()) {
            Binding b = new Binding();
            b.name = name;
            b.fromLine = 0;
            b.toLine = Integer.MAX_VALUE;
            bindings.add(b);
        }

        // Cross-check with Analyzer's undefined-name signal.
        Set<String> analyzerUndefined = new HashSet<>();
        try {
            for (Analyzer.Issue issue : Analyzer.analyze(code, 100000)) {
                if (Analyzer.FATAL.equals(issue.level)) syntaxBroken = true;
                if ("undefined-name".equals(issue.code)
                        && issue.message.startsWith("未定义的名称：")) {
                    analyzerUndefined.add(
                            issue.message.substring("未定义的名称：".length())
                                    .trim());
                }
            }
        } catch (Exception ignored) {}

        Map<String, List<String>> localSymbols = localSymbols();
        Set<String> localModules = localModules();

        // Referenced names, first occurrence line each.
        Map<String, Integer> firstRef = new LinkedHashMap<>();
        for (int i = 0; i < lines.length; i++) {
            if (importLines.contains(i)) continue;
            String line = lines[i];
            Matcher m = IDENT_P.matcher(line);
            while (m.find()) {
                String name = m.group();
                if (KEYWORDS.contains(name) || BUILTINS.contains(name)) continue;
                if (m.start() > 0 && Character.isDigit(line.charAt(m.start() - 1))) {
                    continue;
                }
                if (precededByDot(line, m.start())) continue;
                if (isKwarg(line, m.end(), lines, i)) continue;
                String before = line.substring(0, m.start()).trim();
                if (before.endsWith("def") || before.endsWith("class")
                        || before.endsWith("async def")) continue;
                if (!firstRef.containsKey(name)) firstRef.put(name, i + 1);
            }
        }

        List<Item> out = new ArrayList<>(byStatement.values());
        for (Map.Entry<String, Integer> e : firstRef.entrySet()) {
            String name = e.getKey();
            int line = e.getValue();
            Item imp = importedBound.get(name);
            if (imp != null) {
                imp.referenced = true;
                continue;
            }
            if (isBound(bindings, name, line - 1, indent)) continue;
            // Not bound anywhere visible: it needs an import (or is a
            // plain typo, which we only list when we know its library
            // or a sibling module defines it).
            List<Item> candidates = new ArrayList<>();
            String known = KNOWN.get(name);
            if (known != null) {
                candidates.add(missingItem(known, name, line));
            } else if (localSymbols.containsKey(name)) {
                for (String mod : localSymbols.get(name)) {
                    Item it = missingItem(
                            "from " + mod + " import " + name, name, line);
                    it.note = "项目内模块 " + mod;
                    candidates.add(it);
                }
            } else if (localModules.contains(name)) {
                Item it = missingItem("import " + name, name, line);
                it.note = "项目内模块";
                candidates.add(it);
            } else if (analyzerUndefined.contains(name)) {
                // Undefined but unknown library: do not invent an
                // import for a likely typo / missing definition.
                continue;
            } else {
                continue;
            }
            if (candidates.size() > 1) {
                for (Item it : candidates) {
                    it.checked = false;
                    it.note = (it.note.isEmpty() ? "" : it.note + " · ")
                            + "多个模块都有此名称，请选一个";
                }
            }
            if (starImport) {
                for (Item it : candidates) {
                    it.checked = false;
                    it.note = (it.note.isEmpty() ? "" : it.note + " · ")
                            + "可能已由 " + starFrom + " 提供";
                }
            }
            for (Item it : candidates) {
                if (!byStatement.containsKey(it.statement)) {
                    byStatement.put(it.statement, it);
                    out.add(it);
                }
            }
        }

        Collections.sort(out, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                if (a.line != b.line) return a.line - b.line;
                return a.statement.compareTo(b.statement);
            }
        });
        return out;
    }

    private Item missingItem(String statement, String bound, int line) {
        Item it = new Item();
        it.statement = statement;
        it.bound = bound;
        it.line = line;
        it.imported = false;
        it.referenced = true;
        return it;
    }

    /** Parse one import statement into one Item per bound name. */
    private List<Item> parseImport(String s, int line) {
        List<Item> out = new ArrayList<>();
        Matcher from = Pattern.compile(
                "^from\\s+(\\.+[\\w.]*|[\\w.]+)\\s+import\\s+(.+)$").matcher(s);
        if (from.matches()) {
            String mod = from.group(1);
            String names = from.group(2).trim();
            if (names.startsWith("(") && names.endsWith(")")) {
                names = names.substring(1, names.length() - 1);
            }
            for (String part : names.split(",")) {
                String p = part.trim();
                if (p.isEmpty()) continue;
                String[] seg = p.split("\\s+as\\s+");
                String name = seg[0].trim();
                String bound = seg.length > 1 ? seg[1].trim() : name;
                Item it = new Item();
                it.statement = "from " + mod + " import " + name
                        + (seg.length > 1 ? " as " + bound : "");
                it.bound = bound;
                it.line = line;
                it.imported = true;
                out.add(it);
            }
            return out;
        }
        Matcher imp = Pattern.compile("^import\\s+(.+)$").matcher(s);
        if (imp.matches()) {
            for (String part : imp.group(1).split(",")) {
                String p = part.trim();
                if (p.isEmpty()) continue;
                String[] seg = p.split("\\s+as\\s+");
                String mod = seg[0].trim();
                String bound = seg.length > 1 ? seg[1].trim()
                        : mod.split("\\.")[0];
                Item it = new Item();
                it.statement = "import " + mod
                        + (seg.length > 1 ? " as " + bound : "");
                it.bound = bound;
                it.line = line;
                it.imported = true;
                out.add(it);
            }
        }
        return out;
    }

    /**
     * Bindings with visibility ranges. Module-level bindings are
     * visible everywhere; def/class bodies get a range by indentation;
     * class-body bindings are invisible inside nested def/class.
     */
    private List<Binding> collectBindings(String[] lines, int[] indent,
                                          List<int[]> stmts) {
        List<Binding> out = new ArrayList<>();
        // Scope ranges: [startLine, endLine, indent, isClass]
        List<int[]> scopes = new ArrayList<>();
        Pattern defP = Pattern.compile(
                "^(\\s*)(?:async\\s+)?(def|class)\\s+(" + IDENT + ")\\s*(\\(|:)");
        for (int i = 0; i < lines.length; i++) {
            Matcher m = defP.matcher(lines[i]);
            if (!m.find()) continue;
            int ind = indent[i];
            int end = lines.length - 1;
            for (int j = i + 1; j < lines.length; j++) {
                if (lines[j].trim().isEmpty()) continue;
                if (indent[j] <= ind) { end = j - 1; break; }
            }
            boolean isClass = "class".equals(m.group(2));
            scopes.add(new int[]{i, end, ind, isClass ? 1 : 0});
            // The def/class name binds in the enclosing scope.
            Binding b = new Binding();
            b.name = m.group(3);
            int[] owner = enclosingScope(scopes, i, ind);
            b.fromLine = owner == null ? 0 : owner[0];
            b.toLine = owner == null ? Integer.MAX_VALUE : owner[1];
            b.classScope = owner != null && owner[3] == 1;
            b.ownerIndent = owner == null ? -1 : owner[2];
            out.add(b);
            // Parameters bind inside the def body.
            if (!isClass) {
                String params = paramList(lines, i);
                for (String p : params.split(",")) {
                    String name = p.trim().split("[:=]")[0].trim()
                            .replace("*", "");
                    if (name.matches(IDENT)) {
                        Binding pb = new Binding();
                        pb.name = name;
                        pb.fromLine = i;
                        pb.toLine = end;
                        out.add(pb);
                    }
                }
            }
        }

        Pattern assignP = Pattern.compile(
                "^\\s*(" + IDENT + "(?:\\s*,\\s*" + IDENT + ")*)\\s*"
                        + "(?::[^=]+)?=(?!=)");
        Pattern augP = Pattern.compile("^\\s*(" + IDENT + ")\\s*[+\\-*/%@&|^]=(?!=)");
        Pattern forP = Pattern.compile(
                "\\bfor\\s+(" + IDENT + "(?:\\s*,\\s*" + IDENT + ")*)\\s+in\\b");
        Pattern withP = Pattern.compile("\\bas\\s+(" + IDENT + ")");
        Pattern walrusP = Pattern.compile("\\(\\s*(" + IDENT + ")\\s*:=");
        Pattern lambdaP = Pattern.compile("\\blambda\\s+([^:]*):");
        Pattern globalP = Pattern.compile("^\\s*(?:global|nonlocal)\\s+(.+)$");

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int[] scope = innermostScope(scopes, i);
            boolean moduleLevel = scope == null;
            int from = moduleLevel ? 0 : scope[0];
            int to = moduleLevel ? Integer.MAX_VALUE : scope[1];
            boolean classScope = !moduleLevel && scope[3] == 1;
            int ownerIndent = moduleLevel ? -1 : scope[2];

            Matcher g = globalP.matcher(line);
            if (g.find() && !moduleLevel) {
                for (String n : g.group(1).split(",")) {
                    String name = n.trim();
                    if (name.matches(IDENT)) {
                        Binding b = new Binding();
                        b.name = name;
                        b.fromLine = from;
                        b.toLine = to;
                        out.add(b);
                    }
                }
                continue;
            }
            List<String> names = new ArrayList<>();
            Matcher m = assignP.matcher(line);
            if (m.find()) {
                for (String n : m.group(1).split(",")) names.add(n.trim());
            }
            m = augP.matcher(line);
            if (m.find()) names.add(m.group(1));
            m = forP.matcher(line);
            while (m.find()) {
                for (String n : m.group(1).split(",")) names.add(n.trim());
            }
            if (line.trim().startsWith("with ") || line.contains(" with ")
                    || line.trim().startsWith("except")) {
                m = withP.matcher(line);
                while (m.find()) names.add(m.group(1));
            }
            m = walrusP.matcher(line);
            while (m.find()) names.add(m.group(1));
            for (String name : names) {
                if (!name.matches(IDENT) || KEYWORDS.contains(name)) continue;
                Binding b = new Binding();
                b.name = name;
                b.fromLine = from;
                b.toLine = to;
                b.classScope = classScope;
                b.ownerIndent = ownerIndent;
                out.add(b);
            }
            // Lambda params bind on that line only (approximation:
            // the lambda body cannot span a dedent).
            m = lambdaP.matcher(line);
            while (m.find()) {
                for (String p : m.group(1).split(",")) {
                    String name = p.trim().split("[:=]")[0].trim()
                            .replace("*", "");
                    if (name.matches(IDENT)) {
                        Binding b = new Binding();
                        b.name = name;
                        b.fromLine = i;
                        b.toLine = i;
                        out.add(b);
                    }
                }
            }
        }
        return out;
    }

    private boolean isBound(List<Binding> bindings, String name, int lineIdx,
                            int[] indent) {
        for (Binding b : bindings) {
            if (!b.name.equals(name)) continue;
            if (lineIdx < b.fromLine || lineIdx > b.toLine) continue;
            if (b.classScope && indent[lineIdx] > b.ownerIndent) {
                // Inside a nested def/class of that class body: class
                // bindings are not visible there. Direct class-body
                // lines sit exactly one level in; a method body is
                // deeper than the class indent + one level. Use the
                // def-line check: if any line between the class start
                // and here at indent ownerIndent+step opens def/class
                // and contains this line, it is invisible.
                if (insideNestedDef(lineIdx, b)) continue;
            }
            return true;
        }
        return false;
    }

    private boolean insideNestedDef(int lineIdx, Binding b) {
        String[] lines = mask(code).split("\n", -1);
        Pattern defP = Pattern.compile("^\\s*(?:async\\s+)?(?:def|class)\\s+");
        for (int i = b.fromLine + 1; i < lineIdx && i < lines.length; i++) {
            if (!defP.matcher(lines[i]).find()) continue;
            int ind = indentOf(lines[i]);
            if (ind <= b.ownerIndent) continue;
            int end = lines.length - 1;
            for (int j = i + 1; j < lines.length; j++) {
                if (lines[j].trim().isEmpty()) continue;
                if (indentOf(lines[j]) <= ind) { end = j - 1; break; }
            }
            if (lineIdx <= end) return true;
        }
        return false;
    }

    private int[] innermostScope(List<int[]> scopes, int lineIdx) {
        int[] best = null;
        for (int[] s : scopes) {
            if (lineIdx > s[0] && lineIdx <= s[1]) {
                if (best == null || s[2] > best[2]) best = s;
            }
        }
        return best;
    }

    private int[] enclosingScope(List<int[]> scopes, int defLine, int ind) {
        int[] best = null;
        for (int[] s : scopes) {
            if (s[0] < defLine && defLine <= s[1] && s[2] < ind) {
                if (best == null || s[2] > best[2]) best = s;
            }
        }
        return best;
    }

    private String paramList(String[] lines, int defLine) {
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        boolean started = false;
        for (int i = defLine; i < lines.length && i < defLine + 20; i++) {
            String line = lines[i];
            for (int j = 0; j < line.length(); j++) {
                char c = line.charAt(j);
                if (c == '(') { depth++; started = true; continue; }
                if (c == ')') { depth--; if (depth == 0) return sb.toString(); continue; }
                if (started && depth >= 1) sb.append(c);
            }
            if (started) sb.append(' ');
        }
        return sb.toString();
    }

    /** Top-level def/class/assignment names in sibling .py modules. */
    private Map<String, List<String>> localSymbols() {
        Map<String, List<String>> out = new HashMap<>();
        if (projectDir.isEmpty()) return out;
        File dir = new File(projectDir);
        File[] files = dir.listFiles();
        if (files == null) return out;
        Pattern top = Pattern.compile(
                "^(?:async\\s+)?(?:def|class)\\s+(" + IDENT + ")"
                        + "|^(" + IDENT + ")\\s*(?::[^=]+)?=(?!=)");
        int scanned = 0;
        for (File f : files) {
            if (!f.isFile() || !f.getName().endsWith(".py")) continue;
            if (f.length() > 2L * 1024 * 1024) continue;
            if (++scanned > 200) break;
            String mod = f.getName().substring(0, f.getName().length() - 3);
            if (!mod.matches(IDENT)) continue;
            try {
                String text = Io.read(f);
                if (text == null) continue;
                for (String line : mask(text).split("\n", -1)) {
                    Matcher m = top.matcher(line);
                    if (m.find()) {
                        String name = m.group(1) != null ? m.group(1) : m.group(2);
                        List<String> mods = out.get(name);
                        if (mods == null) {
                            mods = new ArrayList<>();
                            out.put(name, mods);
                        }
                        if (!mods.contains(mod)) mods.add(mod);
                    }
                }
            } catch (Exception ignored) {}
        }
        for (List<String> mods : out.values()) Collections.sort(mods);
        return out;
    }

    private Set<String> localModules() {
        Set<String> out = new HashSet<>();
        if (projectDir.isEmpty()) return out;
        File[] files = new File(projectDir).listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (f.isFile() && f.getName().endsWith(".py")) {
                String mod = f.getName().substring(0, f.getName().length() - 3);
                if (mod.matches(IDENT)) out.add(mod);
            } else if (f.isDirectory()
                    && new File(f, "__init__.py").isFile()
                    && f.getName().matches(IDENT)) {
                out.add(f.getName());
            }
        }
        return out;
    }

    // ---------------- lexing helpers ----------------

    /**
     * Mask strings and comments with spaces (newlines/offsets kept).
     * f-string literal parts are masked but {expressions} are kept,
     * since they contain real references.
     */
    static String mask(String src) {
        char[] a = src.toCharArray();
        int n = a.length;
        int i = 0;
        while (i < n) {
            char c = a[i];
            if (c == '#') {
                while (i < n && a[i] != '\n') a[i++] = ' ';
                continue;
            }
            // String prefix?
            int prefixEnd = i;
            boolean isF = false;
            boolean isRaw = false;
            while (prefixEnd < n && prefixEnd < i + 3) {
                char p = Character.toLowerCase(a[prefixEnd]);
                if (p == 'f') { isF = true; prefixEnd++; }
                else if (p == 'r') { isRaw = true; prefixEnd++; }
                else if (p == 'b' || p == 'u') { prefixEnd++; }
                else break;
            }
            boolean hasPrefix = prefixEnd > i
                    && (i == 0 || !(Character.isLetterOrDigit(a[i - 1])
                            || a[i - 1] == '_'));
            int q = hasPrefix ? prefixEnd : i;
            if (q < n && (a[q] == '\'' || a[q] == '"')) {
                char quote = a[q];
                boolean triple = q + 2 < n && a[q + 1] == quote && a[q + 2] == quote;
                int start = i;
                int j = q + (triple ? 3 : 1);
                int braceDepth = 0;
                while (j < n) {
                    char d = a[j];
                    if (!isRaw && d == '\\' && braceDepth == 0) { j += 2; continue; }
                    if (isF && d == '{') {
                        if (braceDepth == 0 && j + 1 < n && a[j + 1] == '{') {
                            j += 2;
                            continue;
                        }
                        braceDepth++;
                        j++;
                        continue;
                    }
                    if (isF && d == '}' && braceDepth > 0) {
                        braceDepth--;
                        j++;
                        continue;
                    }
                    if (braceDepth == 0) {
                        if (triple) {
                            if (d == quote && j + 2 < n
                                    && a[j + 1] == quote && a[j + 2] == quote) {
                                j += 3;
                                break;
                            }
                        } else {
                            if (d == quote) { j++; break; }
                            if (d == '\n') break;
                        }
                    }
                    j++;
                }
                // Blank everything except f-string expression contents.
                if (isF) {
                    int depth = 0;
                    for (int k = start; k < j && k < n; k++) {
                        char d = a[k];
                        if (d == '{' && depth == 0
                                && k + 1 < n && a[k + 1] == '{') {
                            a[k] = ' ';
                            a[k + 1] = ' ';
                            k++;
                            continue;
                        }
                        if (d == '{') { depth++; a[k] = ' '; continue; }
                        if (d == '}' && depth > 0) { depth--; a[k] = ' '; continue; }
                        if (depth == 0 && d != '\n') a[k] = ' ';
                    }
                } else {
                    for (int k = start; k < j && k < n; k++) {
                        if (a[k] != '\n') a[k] = ' ';
                    }
                }
                i = Math.max(j, i + 1);
                continue;
            }
            i++;
        }
        return new String(a);
    }

    private List<int[]> logicalStatements(String[] lines) {
        List<int[]> out = new ArrayList<>();
        int start = 0;
        int depth = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            for (int j = 0; j < line.length(); j++) {
                char c = line.charAt(j);
                if (c == '(' || c == '[' || c == '{') depth++;
                else if (c == ')' || c == ']' || c == '}') depth--;
            }
            boolean cont = depth > 0 || line.trim().endsWith("\\");
            if (!cont) {
                out.add(new int[]{start, i});
                start = i + 1;
                depth = 0;
            }
        }
        if (start < lines.length) out.add(new int[]{start, lines.length - 1});
        return out;
    }

    private String joinLines(String[] lines, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i <= to && i < lines.length; i++) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(lines[i].trim().replaceAll("\\\\$", ""));
        }
        return sb.toString();
    }

    private List<String> splitSemicolons(String text) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == ';' && depth == 0) {
                out.add(text.substring(start, i));
                start = i + 1;
            }
        }
        out.add(text.substring(start));
        return out;
    }

    private int indentOf(String line) {
        int ind = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') ind++;
            else if (c == '\t') ind += 4;
            else break;
        }
        return ind;
    }

    private boolean precededByDot(String line, int start) {
        int k = start - 1;
        while (k >= 0 && line.charAt(k) == ' ') k--;
        return k >= 0 && line.charAt(k) == '.';
    }

    private boolean isKwarg(String line, int end, String[] lines, int idx) {
        int k = end;
        while (k < line.length() && line.charAt(k) == ' ') k++;
        if (k >= line.length() || line.charAt(k) != '=') return false;
        if (k + 1 < line.length() && line.charAt(k + 1) == '=') return false;
        // name= at bracket depth > 0 is a keyword argument; at depth 0
        // it is an assignment target (a binding, not a reference).
        int depth = 0;
        for (int i = 0; i <= idx; i++) {
            String l = lines[i];
            int limit = i == idx ? end : l.length();
            for (int j = 0; j < limit; j++) {
                char c = l.charAt(j);
                if (c == '(' || c == '[' || c == '{') depth++;
                else if (c == ')' || c == ']' || c == '}') depth--;
            }
        }
        return depth > 0;
    }

    private int lineOf(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < text.length(); i++) {
            if (text.charAt(i) == '\n') line++;
        }
        return line;
    }
}
