"""tkinter 兼容层（PyNova 内置，不是桌面版 Tk）。

手机上没有桌面 Tk 运行时，PyNova 用原生窗口（pynova_gui 画布）
把常用 tkinter 控件子集画出来，让教材/桌面写的典型代码能直接跑：

支持：Tk/Toplevel、Frame/LabelFrame、Label、Button、Entry、Text、
Checkbutton、Radiobutton、Listbox、Scale、Spinbox、Canvas
（create_line/rectangle/oval/text）、Scrollbar（占位）、
StringVar/IntVar/DoubleVar/BooleanVar、pack/grid/place 布局、
title/geometry/config/bind(<Button-1> 等)/after/destroy/mainloop，
以及 tkinter.ttk（Label/Button/Entry/Frame/Checkbutton/Radiobutton/
Combobox/Progressbar/Notebook）、messagebox、filedialog、
simpledialog（见各子模块）。

和桌面 Tk 的差别（写清，不冒充）：
- 布局是近似排版：窗口逻辑宽 360，pack 纵向/横向顺序排、grid
  按行列最大尺寸排、place 按坐标放；字体/像素级尺寸与桌面不同。
- Entry/Text 点按后用系统输入框编辑，Combobox/菜单点按后用
  系统列表选，Scale 可点按定值也可按住拖动连续改值（拖动中
  command 回调持续触发）；没有桌面式的键盘焦点。
- Canvas 只支持线/矩形/椭圆/文字，图片（PhotoImage）只占位不显示。
- 不支持：真多窗口层叠、控件拖放、剪贴板细节、Tcl 扩展、主题样式
  引擎（ttk.Style 只记录不生效）、<<虚拟事件>>（ComboboxSelected 除外）。
"""
import os
import threading

try:
    import pynova_gui as _gui
except Exception:  # host-side tests stub this module
    _gui = None

# ---- constants (values match desktop tkinter strings) ----
END = "end"
INSERT = "insert"
CURRENT = "current"
ANCHOR = "anchor"
ALL = "all"
LEFT, RIGHT, TOP, BOTTOM = "left", "right", "top", "bottom"
CENTER, N, S, E, W = "center", "n", "s", "e", "w"
NE, NW, SE, SW, NS, EW, NSEW = "ne", "nw", "se", "sw", "ns", "ew", "nsew"
X, Y, BOTH, NONE = "x", "y", "both", "none"
HORIZONTAL, VERTICAL = "horizontal", "vertical"
NORMAL, DISABLED, ACTIVE = "normal", "disabled", "active"
SINGLE, BROWSE, MULTIPLE, EXTENDED = "single", "browse", "multiple", "extended"
WORD, CHAR = "word", "char"
RAISED, SUNKEN, FLAT, RIDGE, GROOVE, SOLID = (
    "raised", "sunken", "flat", "ridge", "groove", "solid")
YES, NO, TRUE, FALSE, ON, OFF = "yes", "no", True, False, "on", "off"
TkVersion = 8.6
TclVersion = 8.6


class TclError(Exception):
    pass


class Event:
    def __init__(self, widget=None, x=0, y=0, char="", keysym=""):
        self.widget = widget
        self.x, self.y = x, y
        self.char, self.keysym = char, keysym
        self.type = "2"


# ---- variables ----
class Variable:
    _counter = 0

    def __init__(self, master=None, value=None, name=None):
        Variable._counter += 1
        self._name = name or "PY_VAR%d" % Variable._counter
        self._value = value
        self._traces = []

    def get(self):
        return self._value

    def set(self, value):
        self._value = value
        for cb in list(self._traces):
            try:
                cb(self._name, "", "write")
            except Exception:
                pass
        root = _default_root
        if root is not None:
            root._render()

    def trace_add(self, mode, callback):
        self._traces.append(callback)
        return "trace%d" % len(self._traces)

    trace = trace_add

    def trace_remove(self, mode, cbname):
        self._traces.clear()

    def __str__(self):
        return self._name


class StringVar(Variable):
    def __init__(self, master=None, value="", name=None):
        super().__init__(master, "" if value is None else str(value), name)

    def get(self):
        return "" if self._value is None else str(self._value)

    def set(self, value):
        super().set("" if value is None else str(value))


class IntVar(Variable):
    def __init__(self, master=None, value=0, name=None):
        super().__init__(master, int(value or 0), name)

    def get(self):
        return int(self._value or 0)


class DoubleVar(Variable):
    def __init__(self, master=None, value=0.0, name=None):
        super().__init__(master, float(value or 0.0), name)

    def get(self):
        return float(self._value or 0.0)


class BooleanVar(Variable):
    def __init__(self, master=None, value=False, name=None):
        super().__init__(master, bool(value), name)

    def get(self):
        return bool(self._value)


_default_root = None
_widget_seq = [0]


def _color(value, fallback):
    if not value:
        return fallback
    s = str(value).strip()
    named = {"black": "#191A18", "white": "#FFFFFF", "red": "#D33A2C",
             "green": "#1E8E3E", "blue": "#1A56DB", "yellow": "#E8B400",
             "orange": "#E8710A", "purple": "#7B1FA2", "pink": "#E91E63",
             "gray": "#6E6F6A", "grey": "#6E6F6A", "cyan": "#0097A7",
             "magenta": "#C2185B", "brown": "#795548",
             "lightgray": "#E9E9E5", "lightgrey": "#E9E9E5",
             "lightblue": "#BBDEFB", "lightgreen": "#C8E6C9",
             "gold": "#A18B4E", "navy": "#1A237E", "teal": "#00796B",
             "skyblue": "#87CEEB", "systembuttonface": "#E9E9E5"}
    if s.lower() in named:
        return named[s.lower()]
    if s.startswith("#") and len(s) in (4, 7):
        return s
    return fallback


def _font_size(font, default=15):
    if isinstance(font, (tuple, list)):
        for part in font[1:]:
            if isinstance(part, (int, float)) and part:
                return max(10, min(34, abs(int(part)) + 3))
    if isinstance(font, (int, float)) and font:
        return max(10, min(34, abs(int(font)) + 3))
    return default


def _text_w(text, size):
    w = 0
    for ch in str(text):
        w += size if ord(ch) > 0x2E7F else size * 0.55
    return w


class Widget:
    _kind = "frame"

    def __init__(self, master=None, cnf=None, **kw):
        if cnf:
            kw.update(cnf)
        self.master = master
        self.children = []
        self._opts = dict(kw)
        self._layout = None        # ("pack"|"grid"|"place", dict)
        self._x = self._y = self._w = self._h = 0
        self._binds = {}
        self._destroyed = False
        _widget_seq[0] += 1
        self._id = "w%d" % _widget_seq[0]
        if master is not None:
            master.children.append(self)
            self._root = master._root if hasattr(master, "_root") \
                else master
        else:
            self._root = _default_root

    # -- options --
    def config(self, cnf=None, **kw):
        if cnf:
            kw.update(cnf)
        if not kw:
            return {k: (k, "", "", v, v) for k, v in self._opts.items()}
        self._opts.update(kw)
        self._sync_from_opts()
        if self._root is not None:
            self._root._render()
        return None

    configure = config

    def cget(self, key):
        if key == "text" and "textvariable" in self._opts:
            return self._opts["textvariable"].get()
        return self._opts.get(key, "")

    __getitem__ = cget

    def __setitem__(self, key, value):
        self.config(**{key: value})

    def _sync_from_opts(self):
        pass

    def keys(self):
        return list(self._opts.keys())

    # -- layout --
    def pack(self, cnf=None, **kw):
        if cnf:
            kw.update(cnf)
        self._layout = ("pack", kw)
        if self._root is not None:
            self._root._render()
        return None

    def grid(self, cnf=None, **kw):
        if cnf:
            kw.update(cnf)
        self._layout = ("grid", kw)
        if self._root is not None:
            self._root._render()
        return None

    def place(self, cnf=None, **kw):
        if cnf:
            kw.update(cnf)
        self._layout = ("place", kw)
        if self._root is not None:
            self._root._render()
        return None

    def pack_forget(self):
        self._layout = None
        if self._root is not None:
            self._root._render()

    grid_forget = pack_forget
    place_forget = pack_forget
    pack_propagate = lambda self, *a, **k: None
    grid_propagate = pack_propagate
    grid_columnconfigure = pack_propagate
    grid_rowconfigure = pack_propagate
    columnconfigure = pack_propagate
    rowconfigure = pack_propagate

    # -- events / misc --
    def bind(self, sequence=None, func=None, add=None):
        if sequence and func:
            self._binds[sequence] = func
        return "bind%d" % len(self._binds)

    def bind_all(self, sequence=None, func=None, add=None):
        return self.bind(sequence, func, add)

    def unbind(self, sequence, funcid=None):
        self._binds.pop(sequence, None)

    def focus_set(self):
        pass

    focus = focus_set
    lift = focus_set
    lower = focus_set
    tkraise = focus_set

    def destroy(self):
        self._destroyed = True
        if self.master is not None and self in self.master.children:
            self.master.children.remove(self)
        if self._root is not None and self._root is not self:
            self._root._render()

    def winfo_width(self):
        return int(self._w or self._req()[0])

    def winfo_height(self):
        return int(self._h or self._req()[1])

    winfo_reqwidth = winfo_width
    winfo_reqheight = winfo_height

    def winfo_x(self):
        return int(self._x)

    def winfo_y(self):
        return int(self._y)

    def winfo_exists(self):
        return 0 if self._destroyed else 1

    def winfo_children(self):
        return list(self.children)

    def winfo_toplevel(self):
        return self._root

    def update(self):
        if self._root is not None:
            self._root._render()

    update_idletasks = update

    def after(self, ms, func=None, *args):
        if func is None:
            return "after#0"
        timer = threading.Timer(
            max(0, int(ms)) / 1000.0,
            lambda: self._after_fire(func, args))
        timer.daemon = True
        timer.start()
        return timer

    def _after_fire(self, func, args):
        root = self._root
        if root is not None and getattr(root, "_destroyed", False):
            return
        func(*args)
        if root is not None:
            root._render()

    def after_idle(self, func, *args):
        func(*args)
        return "after#idle"

    def after_cancel(self, timer):
        try:
            timer.cancel()
        except Exception:
            pass

    # -- sizing / rendering (overridden per kind) --
    def _text(self):
        var = self._opts.get("textvariable")
        if var is not None:
            return str(var.get())
        return str(self._opts.get("text", ""))

    def _req(self):
        size = _font_size(self._opts.get("font"))
        width_opt = self._opts.get("width")
        height_opt = self._opts.get("height")
        text = self._text()
        lines = text.split("\n") or [""]
        tw = max((_text_w(ln, size) for ln in lines), default=0)
        if self._kind == "label":
            w = width_opt * 8 if width_opt else tw + 8
            h = (height_opt * (size + 5) if height_opt
                 else len(lines) * (size + 6) + 6)
        elif self._kind == "button":
            w = width_opt * 8 + 24 if width_opt else tw + 36
            h = height_opt * (size + 8) if height_opt else 46
        elif self._kind in ("entry", "combobox"):
            w = width_opt * 8 + 20 if width_opt else 220
            h = 46
        elif self._kind == "text":
            w = width_opt * 8 + 20 if width_opt else 320
            h = (height_opt or 6) * 21 + 14
        elif self._kind in ("check", "radio"):
            w = width_opt * 8 + 32 if width_opt else tw + 40
            h = 38
        elif self._kind == "listbox":
            w = width_opt * 8 + 20 if width_opt else 240
            h = (height_opt or 5) * 34 + 8
        elif self._kind == "scale":
            w = self._opts.get("length") or 240
            h = 52 if self._opts.get("label") else 44
        elif self._kind == "progress":
            w = self._opts.get("length") or 240
            h = 30
        elif self._kind == "canvas":
            w = width_opt or 320
            h = height_opt or 240
        elif self._kind == "scrollbar":
            w, h = (320, 16) if self._opts.get(
                "orient") == "horizontal" else (16, 160)
        elif self._kind == "notebook":
            w, h = 336, 300
        else:  # frame-like: fit children
            w, h = self._children_extent()
            if width_opt:
                w = max(w, width_opt)
            if height_opt:
                h = max(h, height_opt)
        return (max(24, min(344, w)), max(18, h))

    def _children_extent(self):
        # Rough extent without a full layout pass (pack vertical).
        w = h = 0
        for child in self.children:
            if child._destroyed or child._layout is None:
                continue
            cw, ch = child._req()
            mode, opts = child._layout
            if mode == "place":
                w = max(w, (opts.get("x") or 0) + cw)
                h = max(h, (opts.get("y") or 0) + ch)
            elif mode == "grid":
                w = max(w, ((opts.get("column") or 0) + 1) * cw)
                h = max(h, ((opts.get("row") or 0) + 1) * ch)
            elif opts.get("side") in ("left", "right"):
                w += cw + (opts.get("padx") or 0) * 2
                h = max(h, ch)
            else:
                w = max(w, cw + (opts.get("padx") or 0) * 2)
                h += ch + (opts.get("pady") or 0) * 2
        pad = 20 if self._kind == "labelframe" else 4
        return (w + pad, h + pad + (18 if self._kind
                                     == "labelframe" else 0))

    def _layout_children(self, x, y, w, h):
        kids = [c for c in self.children
                if not c._destroyed and c._layout is not None]
        # place
        for c in kids:
            mode, opts = c._layout
            if mode != "place":
                continue
            cw, ch = c._req()
            cw = opts.get("width") or (
                int(w * opts["relwidth"]) if opts.get("relwidth")
                else cw)
            ch = opts.get("height") or (
                int(h * opts["relheight"]) if opts.get("relheight")
                else ch)
            cx = x + (opts.get("x") or 0) + int(
                w * (opts.get("relx") or 0))
            cy = y + (opts.get("y") or 0) + int(
                h * (opts.get("rely") or 0))
            if opts.get("anchor") == "center":
                cx -= cw // 2
                cy -= ch // 2
            c._place_at(cx, cy, cw, ch)
        # grid
        grid_kids = [c for c in kids if c._layout[0] == "grid"]
        if grid_kids:
            col_w, row_h = {}, {}
            for c in grid_kids:
                opts = c._layout[1]
                cw, ch = c._req()
                col = opts.get("column") or 0
                row = opts.get("row") or 0
                span = opts.get("columnspan") or 1
                col_w[col] = max(col_w.get(col, 0),
                                 cw // span + (opts.get("padx")
                                               or 0) * 2)
                row_h[row] = max(row_h.get(row, 0),
                                 ch + (opts.get("pady") or 0) * 2)
            # stretch columns to fill width (sticky/expand feel)
            total = sum(col_w.values())
            if total and total < w:
                extra = (w - total) / len(col_w)
                col_w = {k2: v + extra for k2, v in col_w.items()}
            col_x, acc = {}, x
            for col in sorted(col_w):
                col_x[col] = acc
                acc += col_w[col]
            row_y, acc = {}, y
            for row in sorted(row_h):
                row_y[row] = acc
                acc += row_h[row]
            for c in grid_kids:
                opts = c._layout[1]
                cw, ch = c._req()
                col = opts.get("column") or 0
                row = opts.get("row") or 0
                span = opts.get("columnspan") or 1
                cell_w = sum(col_w.get(col + i, 0)
                             for i in range(span))
                sticky = str(opts.get("sticky") or "")
                padx = opts.get("padx") or 0
                pady = opts.get("pady") or 0
                if "e" in sticky and "w" in sticky:
                    cw = cell_w - padx * 2
                    cx = col_x[col] + padx
                elif "e" in sticky:
                    cx = col_x[col] + cell_w - cw - padx
                elif "w" in sticky:
                    cx = col_x[col] + padx
                else:
                    cx = col_x[col] + (cell_w - cw) / 2
                cy = row_y[row] + pady
                c._place_at(cx, cy, cw, ch)
        # pack (sequential; side left/right share a row cursor)
        pack_kids = [c for c in kids if c._layout[0] == "pack"]
        cursor_y = y
        row_x, row_h = x, 0
        for c in pack_kids:
            opts = c._layout[1]
            cw, ch = c._req()
            padx = opts.get("padx") or 0
            pady = opts.get("pady") or 0
            fill = str(opts.get("fill") or "")
            side = opts.get("side") or "top"
            if side in ("left", "right"):
                if row_x > x and row_x + cw > x + w:
                    cursor_y += row_h
                    row_x, row_h = x, 0
                cx = row_x + padx if side == "left" else \
                    x + w - cw - padx
                if side == "left":
                    row_x = cx + cw + padx
                row_h = max(row_h, ch + pady * 2)
                c._place_at(cx, cursor_y + pady, cw, ch)
            else:
                if row_h:
                    cursor_y += row_h
                    row_x, row_h = x, 0
                if fill in ("x", "both") or opts.get("expand"):
                    cw = w - padx * 2
                anchor = str(opts.get("anchor") or "center")
                if anchor in ("w", "nw", "sw"):
                    cx = x + padx
                elif anchor in ("e", "ne", "se"):
                    cx = x + w - cw - padx
                else:
                    cx = x + (w - cw) / 2
                c._place_at(cx, cursor_y + pady, cw, ch)
                cursor_y += ch + pady * 2
        return cursor_y + row_h - y

    def _place_at(self, x, y, w, h):
        self._x, self._y, self._w, self._h = x, y, w, h

    def _collect(self, items):
        """Append render items for self + laid-out children."""
        if self._destroyed:
            return
        kind = self._kind
        x, y, w, h = self._x, self._y, self._w, self._h
        enabled = str(self._opts.get("state", "normal")) \
            != "disabled"
        if kind == "label":
            items.append({
                "type": "label", "x": x, "y": y, "w": w, "h": h,
                "text": self._text(),
                "size": _font_size(self._opts.get("font")),
                "color": _color(self._opts.get("fg")
                                or self._opts.get("foreground"),
                                "#191A18"),
                "align": str(self._opts.get("anchor") or
                             self._opts.get("justify") or "center"),
                "id": self._id})
        elif kind == "button":
            items.append({
                "type": "button", "x": x, "y": y, "w": w, "h": h,
                "text": self._text(), "id": self._id,
                "enabled": enabled,
                "bg": _color(self._opts.get("bg")
                             or self._opts.get("background"),
                             "#191A18")})
        elif kind in ("entry", "combobox"):
            value = self.get() if hasattr(self, "get") else ""
            show = self._opts.get("show")
            display = show * len(value) if show else value
            items.append({
                "type": "combobox" if kind == "combobox"
                else "entry",
                "x": x, "y": y, "w": w, "h": h,
                "text": display, "value": value,
                "options": list(getattr(self, "_values", []) or []),
                "title": "请选择" if kind == "combobox" else "输入",
                "id": self._id, "enabled": enabled})
        elif kind == "text":
            items.append({
                "type": "textview", "x": x, "y": y, "w": w,
                "h": h, "text": self._content,
                "value": self._content, "title": "编辑文本",
                "id": self._id, "enabled": enabled})
        elif kind in ("check", "radio"):
            items.append({
                "type": kind, "x": x, "y": y, "w": w, "h": h,
                "text": self._text(), "id": self._id,
                "checked": bool(self._is_checked()),
                "enabled": enabled})
        elif kind == "listbox":
            items.append({
                "type": "listbox", "x": x, "y": y, "w": w,
                "h": h, "options": list(self._items),
                "selected": self._sel[0] if self._sel else -1,
                "id": self._id, "enabled": enabled})
        elif kind == "scale":
            lo = float(self._opts.get("from_")
                       or self._opts.get("from") or 0)
            hi = float(self._opts.get("to") or 100)
            frac = 0 if hi == lo else \
                (self.get() - lo) / (hi - lo)
            label = str(self._opts.get("label") or "")
            items.append({
                "type": "scale", "x": x, "y": y, "w": w, "h": h,
                "fraction": max(0.0, min(1.0, frac)),
                "text": (label + " " if label else "")
                + self._fmt(self.get()),
                "id": self._id, "enabled": enabled})
        elif kind == "progress":
            maximum = float(self._opts.get("maximum") or 100)
            value = self._opts.get("variable")
            v = float(value.get()) if value is not None else \
                float(self._opts.get("value") or 0)
            items.append({
                "type": "progress", "x": x, "y": y, "w": w,
                "h": h,
                "fraction": max(0.0, min(
                    1.0, v / maximum if maximum else 0)),
                "id": self._id})
        elif kind == "canvas":
            items.append({
                "type": "box", "x": x, "y": y, "w": w, "h": h,
                "text": "", "color": "#C9C9C2", "id": self._id})
            for shape in self._shapes:
                item = dict(shape)
                if item["type"] == "line":
                    item["x"] += x
                    item["y"] += y
                    item["x2"] += x
                    item["y2"] += y
                elif item["type"] == "circle":
                    item["x"] += x
                    item["y"] += y
                else:
                    item["x"] += x
                    item["y"] += y
                items.append(item)
        elif kind in ("frame", "labelframe"):
            if kind == "labelframe" or self._opts.get("relief") \
                    in ("groove", "ridge", "sunken", "raised"):
                items.append({
                    "type": "box", "x": x, "y": y, "w": w, "h": h,
                    "text": self._text() if kind == "labelframe"
                    else "",
                    "color": "#C9C9C2", "id": self._id})
            top = y + (20 if kind == "labelframe" else 2)
            self._layout_children(x + 6, top, w - 12,
                                  h - (top - y) - 4)
            for c in self.children:
                if c._layout is not None and not c._destroyed:
                    c._collect(items)
            return
        elif kind == "notebook":
            self._collect_notebook(items)
            return
        elif kind == "scrollbar":
            items.append({
                "type": "progress", "x": x, "y": y, "w": w,
                "h": min(h, 16), "fraction": 0.3, "id": self._id})
        # container children of non-frame kinds (rare)
        if self.children:
            self._layout_children(x, y, w, h)
            for c in self.children:
                if c._layout is not None and not c._destroyed:
                    c._collect(items)

    def _collect_notebook(self, items):
        tabs = self._tabs
        if not tabs:
            return
        tab_w = max(64, min(120, self._w // max(1, len(tabs))))
        for i, (child, text) in enumerate(tabs):
            items.append({
                "type": "button", "x": self._x + i * tab_w,
                "y": self._y, "w": tab_w - 4, "h": 40,
                "text": text, "id": "%s:tab%d" % (self._id, i),
                "enabled": True,
                "bg": "#191A18" if i == self._current
                else "#8A8B84"})
        child = tabs[self._current][0]
        child._place_at(self._x, self._y + 46, self._w,
                        self._h - 46)
        child._collect(items)

    def _is_checked(self):
        return False

    def _fmt(self, v):
        return str(int(v)) if float(v) == int(v) else "%.2f" % v

    def _fire_binds(self, *sequences):
        for seq in sequences:
            fn = self._binds.get(seq)
            if fn:
                fn(Event(widget=self))

    def _handle_event(self, value):
        self._fire_binds("<Button-1>", "<ButtonPress-1>")


# ---- concrete widgets ----
class Frame(Widget):
    _kind = "frame"


class LabelFrame(Frame):
    _kind = "labelframe"


class Label(Widget):
    _kind = "label"


class Message(Label):
    pass


class Button(Widget):
    _kind = "button"

    def invoke(self):
        self._handle_event("")

    def _handle_event(self, value):
        cmd = self._opts.get("command")
        if cmd:
            cmd()
        self._fire_binds("<Button-1>")


class Entry(Widget):
    _kind = "entry"

    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        self._value = ""
        var = self._opts.get("textvariable")
        if var is not None:
            self._value = str(var.get())

    def get(self):
        var = self._opts.get("textvariable")
        return str(var.get()) if var is not None else self._value

    def _set(self, value):
        self._value = str(value)
        var = self._opts.get("textvariable")
        if var is not None:
            var.set(self._value)

    def insert(self, index, text):
        cur = self.get()
        if index in (END, "end"):
            self._set(cur + str(text))
        else:
            i = int(index)
            self._set(cur[:i] + str(text) + cur[i:])

    def delete(self, first, last=None):
        cur = self.get()
        if last in (END, "end"):
            self._set(cur[:int(first)])
        elif last is None:
            i = int(first)
            self._set(cur[:i] + cur[i + 1:])
        else:
            self._set(cur[:int(first)] + cur[int(last):])

    def icursor(self, index):
        pass

    def select_range(self, start, end):
        pass

    select_clear = icursor

    def _handle_event(self, value):
        self._set(value)
        self._fire_binds("<Return>", "<FocusOut>", "<KeyRelease>")


class Spinbox(Entry):
    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        values = self._opts.get("values")
        if values:
            self._set(str(values[0]))
        elif self._opts.get("from_") is not None:
            self._set(str(self._opts.get("from_")))


class Text(Widget):
    _kind = "text"

    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        self._content = ""

    def insert(self, index, text, *tags):
        if index in (END, "end"):
            self._content += str(text)
        else:
            self._content = str(text) + self._content
        if self._root is not None:
            self._root._render()

    def get(self, start="1.0", end=None):
        return self._content

    def delete(self, start, end=None):
        self._content = ""
        if self._root is not None:
            self._root._render()

    def see(self, index):
        pass

    def tag_config(self, *a, **k):
        pass

    tag_configure = tag_config

    def _handle_event(self, value):
        self._content = value
        self._fire_binds("<KeyRelease>")


class Checkbutton(Widget):
    _kind = "check"

    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        if self._opts.get("variable") is None:
            self._opts["variable"] = IntVar(
                value=1 if kw.get("value") else 0)

    def _on(self):
        return self._opts.get("onvalue", 1)

    def _off(self):
        return self._opts.get("offvalue", 0)

    def _is_checked(self):
        var = self._opts.get("variable")
        return var is not None and var.get() == self._on()

    def toggle(self):
        var = self._opts["variable"]
        var.set(self._off() if self._is_checked() else self._on())

    def select(self):
        self._opts["variable"].set(self._on())

    def deselect(self):
        self._opts["variable"].set(self._off())

    def _handle_event(self, value):
        self.toggle()
        cmd = self._opts.get("command")
        if cmd:
            cmd()
        self._fire_binds("<Button-1>")


class Radiobutton(Widget):
    _kind = "radio"

    def _is_checked(self):
        var = self._opts.get("variable")
        return var is not None and \
            var.get() == self._opts.get("value")

    def select(self):
        var = self._opts.get("variable")
        if var is not None:
            var.set(self._opts.get("value"))

    def _handle_event(self, value):
        self.select()
        cmd = self._opts.get("command")
        if cmd:
            cmd()
        self._fire_binds("<Button-1>")


class Listbox(Widget):
    _kind = "listbox"

    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        self._items = []
        self._sel = []
        var = self._opts.get("listvariable")
        if var is not None and var.get():
            self._items = [str(v) for v in var.get()]

    def insert(self, index, *elements):
        for el in elements:
            if index in (END, "end"):
                self._items.append(str(el))
            else:
                self._items.insert(int(index), str(el))
        if self._root is not None:
            self._root._render()

    def delete(self, first, last=None):
        if last in (END, "end"):
            del self._items[int(first):]
        elif last is None:
            del self._items[int(first)]
        else:
            del self._items[int(first):int(last) + 1]
        self._sel = []
        if self._root is not None:
            self._root._render()

    def get(self, first, last=None):
        if last is None:
            return self._items[int(first)]
        if last in (END, "end"):
            return tuple(self._items[int(first):])
        return tuple(self._items[int(first):int(last) + 1])

    def size(self):
        return len(self._items)

    def curselection(self):
        return tuple(self._sel)

    def selection_set(self, first, last=None):
        self._sel = [int(first)]
        if self._root is not None:
            self._root._render()

    def selection_clear(self, first, last=None):
        self._sel = []

    def activate(self, index):
        self.selection_set(index)

    def see(self, index):
        pass

    def _handle_event(self, value):
        try:
            row = int(value)
        except (TypeError, ValueError):
            return
        if 0 <= row < len(self._items):
            self._sel = [row]
            self._fire_binds("<<ListboxSelect>>", "<Button-1>")


class Scale(Widget):
    _kind = "scale"

    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        self._value = float(self._opts.get("from_")
                            or self._opts.get("from") or 0)
        var = self._opts.get("variable")
        if var is not None:
            self._value = float(var.get())

    def get(self):
        var = self._opts.get("variable")
        return float(var.get()) if var is not None else self._value

    def set(self, value):
        self._value = float(value)
        var = self._opts.get("variable")
        if var is not None:
            var.set(self._value)
        if self._root is not None:
            self._root._render()

    def _handle_event(self, value):
        try:
            frac = float(value)
        except (TypeError, ValueError):
            return
        lo = float(self._opts.get("from_")
                   or self._opts.get("from") or 0)
        hi = float(self._opts.get("to") or 100)
        resolution = float(self._opts.get("resolution") or 1)
        v = lo + frac * (hi - lo)
        if resolution:
            v = round(v / resolution) * resolution
        self.set(v)
        cmd = self._opts.get("command")
        if cmd:
            cmd(str(v))
        self._fire_binds("<Button-1>")


class Scrollbar(Widget):
    _kind = "scrollbar"

    def set(self, *args):
        pass

    def get(self):
        return (0.0, 1.0)


class Canvas(Widget):
    _kind = "canvas"

    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        self._shapes = []
        self._shape_seq = 0

    def _add_shape(self, item):
        self._shape_seq += 1
        item["id"] = "%s:s%d" % (self._id, self._shape_seq)
        self._shapes.append(item)
        if self._root is not None:
            self._root._render()
        return self._shape_seq

    def create_line(self, *coords, **kw):
        pts = coords[0] if len(coords) == 1 and isinstance(
            coords[0], (list, tuple)) else coords
        last = None
        for i in range(0, len(pts) - 3, 2):
            last = self._add_shape({
                "type": "line", "x": pts[i], "y": pts[i + 1],
                "x2": pts[i + 2], "y2": pts[i + 3],
                "color": _color(kw.get("fill"), "#191A18"),
                "width": kw.get("width") or 2})
        return last

    def create_rectangle(self, x1, y1, x2, y2, **kw):
        return self._add_shape({
            "type": "rect", "x": min(x1, x2), "y": min(y1, y2),
            "w": abs(x2 - x1), "h": abs(y2 - y1), "radius": 0,
            "color": _color(kw.get("fill") or kw.get("outline"),
                            "#A18B4E")})

    def create_oval(self, x1, y1, x2, y2, **kw):
        return self._add_shape({
            "type": "circle", "x": (x1 + x2) / 2,
            "y": (y1 + y2) / 2, "r": abs(x2 - x1) / 2,
            "color": _color(kw.get("fill") or kw.get("outline"),
                            "#A18B4E")})

    create_arc = create_oval
    create_polygon = create_rectangle

    def create_text(self, x, y, **kw):
        return self._add_shape({
            "type": "label", "x": x, "y": y, "w": 300, "h": 24,
            "text": str(kw.get("text", "")),
            "size": _font_size(kw.get("font")),
            "color": _color(kw.get("fill"), "#191A18"),
            "align": "left"})

    def delete(self, *args):
        self._shapes = []
        if self._root is not None:
            self._root._render()

    def coords(self, *args):
        return []


class Menu(Widget):
    _kind = "menu"

    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        self._entries = []   # (label, command)

    def add_command(self, label="", command=None, **kw):
        self._entries.append((str(label), command))

    def add_separator(self, **kw):
        pass

    def add_cascade(self, label="", menu=None, **kw):
        self._entries.append((str(label), menu))

    def add_checkbutton(self, label="", variable=None, **kw):
        self._entries.append((str(label), None))

    add_radiobutton = add_checkbutton

    def post(self, x, y):
        pass

    def unpost(self):
        pass


class PhotoImage:
    def __init__(self, file=None, data=None, **kw):
        self._file = file

    def width(self):
        return 0

    def height(self):
        return 0


class _Dialog:
    """Blocking overlay dialog rendered as box+buttons (messagebox /
    filedialog / simpledialog share this). Only blocks while the
    window is showing; otherwise prints and returns the default."""

    def __init__(self, root, title, message, options, entry=False,
                 initial=""):
        self.root = root
        self.title = title
        self.message = message
        self.options = options
        self.entry = entry
        self.initial = initial
        self.result = None
        self._done = threading.Event()

    def run(self, default):
        root = self.root
        if root is None or not getattr(root, "_showing", False):
            print("[tkinter 兼容层] %s：%s" % (self.title,
                                                self.message))
            return default
        root._dialog = self
        root._render()
        self._done.wait()
        root._dialog = None
        root._render()
        return self.result

    def _answer(self, value):
        self.result = value
        self._done.set()


class Tk(Widget):
    _kind = "root"

    def __init__(self, screenName=None, baseName=None, className="Tk",
                 useTk=1, sync=0, use=None):
        global _default_root
        super().__init__(None)
        self._root = self
        self._title = "tkinter 兼容层"
        self._geometry = None
        self._bg = "#F7F7F5"
        self._window = None
        self._showing = False
        self._dialog = None
        self._menu = None
        self._protocol = {}
        _default_root = self

    # window manager stubs that record what they can
    def title(self, text=None):
        if text is None:
            return self._title
        self._title = str(text)
        self._render()
        return None

    def geometry(self, spec=None):
        if spec is None:
            return self._geometry or "360x640+0+0"
        self._geometry = str(spec)
        return None

    def resizable(self, *a):
        pass

    minsize = resizable
    maxsize = resizable
    iconbitmap = resizable
    iconphoto = resizable
    attributes = resizable
    state = lambda self, *a: "normal"
    withdraw = resizable
    deiconify = resizable
    overrideredirect = resizable

    def protocol(self, name=None, func=None):
        if name and func:
            self._protocol[name] = func

    def config(self, cnf=None, **kw):
        if cnf:
            kw.update(cnf)
        if "menu" in kw:
            self._menu = kw.pop("menu")
        if "bg" in kw or "background" in kw:
            self._bg = _color(kw.pop("bg", None)
                              or kw.pop("background", None),
                              self._bg)
        return super().config(**kw) if kw else None

    configure = config

    def destroy(self):
        self._destroyed = True
        if self._window is not None:
            self._window.close()

    def quit(self):
        self.destroy()

    def _render(self):
        if self._window is None or not self._showing:
            return
        self._window.title = self._title
        self._window.bg = self._bg
        self._window.items = self._build_items()
        self._window.push()

    def _build_items(self):
        items = []
        top = 8
        if self._menu is not None:
            x = 8
            for label, sub in self._menu._entries:
                w = max(64, _text_w(label, 15) + 28)
                options = []
                if isinstance(sub, Menu):
                    options = [e[0] for e in sub._entries]
                items.append({
                    "type": "combobox", "x": x, "y": top, "w": w,
                    "h": 40, "text": label, "value": label,
                    "options": options, "title": label,
                    "id": "menu:%s" % label, "enabled": True})
                x += w + 6
            top += 48
        self._layout_children(8, top, 344, 2000)
        for c in self.children:
            if c._layout is not None and not c._destroyed:
                c._collect(items)
        if self._dialog is not None:
            d = self._dialog
            items.append({
                "type": "box", "x": 20, "y": 120, "w": 320,
                "h": 210, "text": d.title, "color": "#A18B4E",
                "id": "dialog:box"})
            items.append({
                "type": "label", "x": 36, "y": 146, "w": 288,
                "h": 70, "text": d.message, "size": 15,
                "color": "#191A18", "align": "left",
                "id": "dialog:msg"})
            if d.entry:
                items.append({
                    "type": "entry", "x": 36, "y": 216, "w": 288,
                    "h": 46, "text": d.initial, "value": d.initial,
                    "options": [], "title": d.title,
                    "id": "dialog:entry", "enabled": True})
            else:
                opts = d.options or ["确定"]
                bw = min(140, 288 // max(1, len(opts)))
                for i, opt in enumerate(opts):
                    items.append({
                        "type": "button",
                        "x": 36 + i * (bw + 8), "y": 268,
                        "w": bw, "h": 46, "text": opt,
                        "id": "dialog:opt:%s" % opt,
                        "enabled": True, "bg": "#191A18"})
        return items

    def _dispatch(self, wid, value):
        if wid.startswith("dialog:"):
            d = self._dialog
            if d is None:
                return
            if wid == "dialog:entry":
                d._answer(value)
            elif wid.startswith("dialog:opt:"):
                d._answer(wid[len("dialog:opt:"):])
            return
        if wid.startswith("menu:"):
            label = wid[len("menu:"):]
            if self._menu is not None:
                for entry_label, sub in self._menu._entries:
                    if entry_label == label and \
                            isinstance(sub, Menu):
                        for sub_label, cmd in sub._entries:
                            if sub_label == value and cmd:
                                cmd()
                    elif entry_label == label and \
                            callable(sub):
                        sub()
            self._render()
            return
        # notebook tab buttons: "<notebook id>:tab<i>"
        if ":tab" in wid:
            base, _, idx = wid.rpartition(":tab")
            target = self._find(base)
            if target is not None:
                target._current = int(idx)
                target._fire_binds("<<NotebookTabChanged>>")
                self._render()
                return
        target = self._find(wid)
        if target is not None:
            target._handle_event(value)
        self._render()

    def _find(self, wid):
        stack = list(self.children)
        while stack:
            w = stack.pop()
            if w._id == wid:
                return w
            stack.extend(w.children)
            if getattr(w, "_tabs", None):
                stack.extend(c for c, _t in w._tabs)
        return None

    def mainloop(self, n=0):
        if self._destroyed:
            return
        if _gui is None or _gui._bridge is None:
            print("[tkinter 兼容层] 当前不在 PyNova 窗口环境，"
                  "mainloop 直接返回（控件逻辑已构建）")
            return
        window = _gui.Window(self._title, bg=self._bg)
        window.align = "top"
        self._window = window
        window.event_handlers["__dispatch__"] = None
        # Route every item id through one dispatcher: GuiActivity
        # sends _event(id, value); pynova_gui looks the id up in
        # event_handlers, so register lazily via a dict subclass.
        window.event_handlers = _DispatchDict(self)
        self._showing = True
        window.items = self._build_items()
        try:
            window.show()
        finally:
            self._showing = False
            self._window = None
            handler = self._protocol.get("WM_DELETE_WINDOW")
            if handler and not self._destroyed:
                try:
                    handler()
                except Exception:
                    pass


class _DispatchDict(dict):
    def __init__(self, root):
        super().__init__()
        self._root = root

    def get(self, key, default=None):
        return lambda value="": self._root._dispatch(key, value)


class Toplevel(Tk):
    """兼容层里 Toplevel 复用根窗口渲染（不做真多窗口层叠）。"""

    def __init__(self, master=None, cnf=None, **kw):
        Widget.__init__(self, master)
        self._root = master._root if master is not None \
            else _default_root
        self._title = "窗口"
        self._geometry = None
        self._bg = "#F7F7F5"
        self._window = None
        self._showing = False
        self._dialog = None
        self._menu = None
        self._protocol = {}
        if self._root is not None and self._root is not self:
            # Show its children appended under the root layout.
            self._layout = ("pack", {"fill": "x"})

    def mainloop(self, n=0):
        if self._root is not None:
            self._root.mainloop(n)


def mainloop(n=0):
    if _default_root is not None:
        _default_root.mainloop(n)


def _get_default_root(what=""):
    return _default_root
