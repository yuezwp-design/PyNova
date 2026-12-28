"""Kivy 平替子集（不是 Kivy 本体）：常用控件/布局映射 pynova_gui
原生画布，写法照 Kivy。支持 App/Label/Button/TextInput/CheckBox/
Switch/Slider/ProgressBar/Spinner/Image、BoxLayout/GridLayout/
FloatLayout、ScreenManager/Screen、Clock.schedule_once/interval、
canvas Color/Rectangle/Ellipse/Line、Animation（数值属性）、bind
on_press/on_text/on_active/on_value。改完属性调 app.refresh() 刷
窗口（按钮/输入回调后自动刷）。不支持 kv 语言（Builder 明确
报错）、手势/粒子。逻辑宽 360、高自适应，pos_hint/size_hint 比例。
"""
import threading
import pynova_gui as _gui
__version__ = "2.3.0-pynova-subset"
_current_app = None

def _color_hex(c, fallback="#191A18"):
    if c is None:
        return fallback
    if isinstance(c, str):
        return c if c.startswith("#") else "#" + c
    r, g, b = (int(max(0, min(1, float(c[0]))) * 255),
               int(max(0, min(1, float(c[1]))) * 255),
               int(max(0, min(1, float(c[2]))) * 255))
    return "#%02X%02X%02X" % (r, g, b)

class _Canvas:
    def __init__(self, owner):
        self.owner = owner
        self.instructions = []
    def __enter__(self):
        return self
    def __exit__(self, *exc):
        return False
    def add(self, instr):
        self.instructions.append(instr)

class _Instruction:
    def __init__(self, **kw):
        self.kw = kw

class Color(_Instruction):
    def __init__(self, *rgba):
        if len(rgba) == 1 and isinstance(rgba[0], (tuple, list)):
            rgba = tuple(rgba[0])
        super().__init__(rgba=rgba)

class Rectangle(_Instruction):
    pass

class Ellipse(_Instruction):
    pass

class Line(_Instruction):
    pass

class Widget:
    _kind = "widget"
    _counter = 0
    def __init__(self, **kw):
        Widget._counter += 1
        self._id = "kivy%d" % Widget._counter
        self.children = []
        self.parent = None
        self.text = kw.pop("text", "")
        self.font_size = kw.pop("font_size", 16)
        self.color = kw.pop("color", None)
        self.background_color = kw.pop("background_color", None)
        self.size_hint = kw.pop("size_hint", (1, None))
        self.pos_hint = kw.pop("pos_hint", {})
        self.size = kw.pop("size", (320, 48))
        self.pos = kw.pop("pos", (0, 0))
        self.disabled = kw.pop("disabled", False)
        self.opacity = kw.pop("opacity", 1)
        self.canvas = _Canvas(self)
        self._binds = {}
        for k, v in kw.items():
            setattr(self, k, v)
        self._x = self._y = 0
        self._w, self._h = 320, 48
    def add_widget(self, widget, index=None):
        widget.parent = self
        if index is None:
            self.children.append(widget)
        else:
            self.children.insert(index, widget)
        return widget
    def remove_widget(self, widget):
        if widget in self.children:
            self.children.remove(widget)
            widget.parent = None
    def clear_widgets(self):
        for c in list(self.children):
            self.remove_widget(c)
    def bind(self, **kw):
        for name, fn in kw.items():
            self._binds.setdefault(name, []).append(fn)
        return self
    def _fire(self, name, *args):
        for fn in self._binds.get(name, []):
            fn(self, *args)
    def _height(self):
        if self.size_hint and len(self.size_hint) > 1 and self.size_hint[1]:
            return None
        return float(self.size[1]) if self.size else 48
    def _layout(self, x, y, w, avail_h):
        self._x, self._y, self._w, self._h = x, y, w, avail_h
        return avail_h
    def _collect(self, items, handlers):
        color = "#A18B4E"
        for ins in self.canvas.instructions:
            if isinstance(ins, Color):
                color = _color_hex(ins.kw.get("rgba"), color)
            elif isinstance(ins, Rectangle):
                px, py = ins.kw.get("pos", (self._x, self._y))
                sw, sh = ins.kw.get("size", (self._w, self._h))
                items.append({"type": "rect", "x": px, "y": py, "w": sw,
                              "h": sh, "color": color, "radius": 0})
            elif isinstance(ins, Ellipse):
                px, py = ins.kw.get("pos", (self._x, self._y))
                sw, sh = ins.kw.get("size", (self._w, self._h))
                items.append({"type": "ellipse", "x": px, "y": py,
                              "w": sw, "h": sh, "color": color})
            elif isinstance(ins, Line):
                pts = ins.kw.get("points", [])
                for i in range(0, len(pts) - 3, 2):
                    items.append({"type": "line", "x": pts[i],
                                  "y": pts[i + 1], "x2": pts[i + 2],
                                  "y2": pts[i + 3], "color": color,
                                  "width": ins.kw.get("width", 1)})
        for c in self.children:
            c._collect(items, handlers)

class Label(Widget):
    _kind = "label"
    def _collect(self, items, handlers):
        Widget._collect(self, items, handlers)
        items.append({"type": "label", "x": self._x, "y": self._y,
                      "w": self._w, "h": self._h, "text": str(self.text),
                      "size": float(self.font_size or 16),
                      "color": _color_hex(self.color),
                      "align": getattr(self, "halign", "center"),
                      "id": self._id})

class Button(Widget):
    _kind = "button"
    def __init__(self, **kw):
        on_press = kw.pop("on_press", None)
        super().__init__(**kw)
        if on_press:
            self.bind(on_press=on_press)
    def _collect(self, items, handlers):
        Widget._collect(self, items, handlers)
        items.append({"type": "button", "x": self._x, "y": self._y,
                      "w": self._w, "h": self._h, "text": str(self.text),
                      "id": self._id, "enabled": not self.disabled,
                      "bg": _color_hex(self.background_color, "#191A18")})
        def _tap(value, self=self):
            self._fire("on_press")
            self._fire("on_release")
            _refresh_current()
        handlers[self._id] = _tap

class TextInput(Widget):
    _kind = "textinput"
    def __init__(self, **kw):
        self.hint_text = kw.pop("hint_text", "")
        self.multiline = kw.pop("multiline", True)
        self.password = kw.pop("password", False)
        super().__init__(**kw)
    def _collect(self, items, handlers):
        Widget._collect(self, items, handlers)
        shown = "*" * len(self.text) if self.password else self.text
        items.append({"type": "textview" if self.multiline else "entry",
                      "x": self._x, "y": self._y, "w": self._w,
                      "h": self._h, "text": shown, "value": self.text,
                      "hint": self.hint_text, "title": "输入",
                      "id": self._id, "enabled": not self.disabled})
        def _edited(value, self=self):
            self.text = value
            self._fire("on_text", value)
            _refresh_current()
        handlers[self._id] = _edited

class CheckBox(Widget):
    _kind = "check"
    def __init__(self, **kw):
        self.active = kw.pop("active", False)
        super().__init__(**kw)
    def _collect(self, items, handlers):
        Widget._collect(self, items, handlers)
        items.append({"type": "check", "x": self._x, "y": self._y,
                      "w": self._w, "h": self._h, "text": str(self.text),
                      "id": self._id, "checked": bool(self.active),
                      "enabled": not self.disabled})
        def _toggle(value, self=self):
            self.active = not self.active
            self._fire("on_active", self.active)
            _refresh_current()
        handlers[self._id] = _toggle

Switch = CheckBox

class Slider(Widget):
    _kind = "slider"
    def __init__(self, **kw):
        self.min = kw.pop("min", 0)
        self.max = kw.pop("max", 100)
        self.value = kw.pop("value", 0)
        super().__init__(**kw)
    def _collect(self, items, handlers):
        Widget._collect(self, items, handlers)
        span = (self.max - self.min) or 1
        frac = max(0.0, min(1.0, (self.value - self.min) / span))
        items.append({"type": "scale", "x": self._x, "y": self._y,
                      "w": self._w, "h": self._h, "fraction": frac,
                      "text": ("%s %g" % (self.text, self.value)).strip(),
                      "id": self._id, "enabled": not self.disabled})
        def _slide(value, self=self):
            try:
                frac = float(value)
            except ValueError:
                return
            self.value = self.min + frac * (self.max - self.min)
            self._fire("on_value", self.value)
            _refresh_current()
        handlers[self._id] = _slide

class ProgressBar(Widget):
    _kind = "progress"
    def __init__(self, **kw):
        self.max = kw.pop("max", 100)
        self.value = kw.pop("value", 0)
        super().__init__(**kw)
    def _collect(self, items, handlers):
        Widget._collect(self, items, handlers)
        frac = max(0.0, min(1.0, self.value / (self.max or 1)))
        items.append({"type": "progress", "x": self._x, "y": self._y,
                      "w": self._w, "h": self._h, "fraction": frac,
                      "id": self._id})

class Spinner(Widget):
    _kind = "spinner"
    def __init__(self, **kw):
        self.values = kw.pop("values", [])
        super().__init__(**kw)
        if not self.text and self.values:
            self.text = self.values[0]
    def _collect(self, items, handlers):
        Widget._collect(self, items, handlers)
        items.append({"type": "combobox", "x": self._x, "y": self._y,
                      "w": self._w, "h": self._h, "text": str(self.text),
                      "value": self.text, "options": list(self.values),
                      "title": "请选择", "id": self._id,
                      "enabled": not self.disabled})
        def _pick(value, self=self):
            self.text = value
            self._fire("on_text", value)
            _refresh_current()
        handlers[self._id] = _pick

class Image(Widget):
    _kind = "image"
    def __init__(self, **kw):
        self.source = kw.pop("source", "")
        has_size = "size" in kw
        super().__init__(**kw)
        if not has_size:
            self.size = (320, 200)
    def _collect(self, items, handlers):
        Widget._collect(self, items, handlers)
        if self.source:
            import base64
            with open(self.source, "rb") as f:
                data = base64.b64encode(f.read()).decode("ascii")
            items.append({"type": "image", "x": self._x, "y": self._y,
                          "w": self._w, "h": self._h, "data": data})

def _pad4(pad):
    if isinstance(pad, (int, float)):
        return (pad, pad, pad, pad)
    if len(pad) == 2:
        return (pad[0], pad[1], pad[0], pad[1])
    return tuple(pad)

class BoxLayout(Widget):
    _kind = "box"
    def __init__(self, **kw):
        self.orientation = kw.pop("orientation", "vertical")
        self.spacing = kw.pop("spacing", 0)
        self.padding = _pad4(kw.pop("padding", 0))
        super().__init__(**kw)
    def _height(self):
        if self.orientation == "horizontal":
            hs = [c._height() for c in self.children]
            if any(h is None for h in hs):
                return None
            return (max(hs or [0]) + self.padding[1] + self.padding[3])
        fixed = 0.0
        for c in self.children:
            h = c._height()
            if h is None:
                return None
            fixed += h
        return (fixed + self.spacing * max(0, len(self.children) - 1)
                + self.padding[1] + self.padding[3])
    def _layout(self, x, y, w, avail_h):
        self._x, self._y, self._w = x, y, w
        pl, pt, pr, pb = self.padding
        inner_w = w - pl - pr
        if self.orientation == "horizontal":
            n = max(1, len(self.children))
            cw = (inner_w - self.spacing * (n - 1)) / n
            cx = x + pl
            heights = []
            for c in self.children:
                h = c._height() or avail_h
                heights.append(c._layout(cx, y + pt, cw, h))
                cx += cw + self.spacing
            self._h = max(heights or [0]) + pt + pb
            return self._h
        fixed = sum(c._height() or 0 for c in self.children)
        flex = [c for c in self.children if c._height() is None]
        gaps = self.spacing * max(0, len(self.children) - 1)
        flex_h = max(48.0, (avail_h - pt - pb - fixed - gaps)
                     / len(flex)) if flex else 0
        cy = y + pt
        for c in self.children:
            h = c._height() or flex_h
            cy += c._layout(x + pl, cy, inner_w, h) + self.spacing
        self._h = (cy - self.spacing + pb - y) if self.children else pt + pb
        return self._h

class GridLayout(Widget):
    _kind = "grid"
    def __init__(self, **kw):
        self.cols = kw.pop("cols", 2)
        self.spacing = kw.pop("spacing", 0)
        self.padding = _pad4(kw.pop("padding", 0))
        super().__init__(**kw)
    def _height(self):
        rows = (len(self.children) + self.cols - 1) // self.cols
        return (rows * 52 + self.spacing * max(0, rows - 1)
                + self.padding[1] + self.padding[3])
    def _layout(self, x, y, w, avail_h):
        self._x, self._y, self._w = x, y, w
        pl, pt, pr, pb = self.padding
        cw = (w - pl - pr - self.spacing * (self.cols - 1)) / self.cols
        cy = y + pt
        for i, c in enumerate(self.children):
            if i and i % self.cols == 0:
                cy += 52 + self.spacing
            c._layout(x + pl + (i % self.cols) * (cw + self.spacing),
                      cy, cw, c._height() or 48)
        self._h = self._height()
        return self._h

class FloatLayout(Widget):
    _kind = "float"
    def _height(self):
        return float(self.size[1]) if self.size else 320
    def _layout(self, x, y, w, avail_h):
        self._x, self._y, self._w, self._h = x, y, w, avail_h
        for c in self.children:
            sh = c.size_hint or (None, None)
            cw = w * sh[0] if sh[0] else float(c.size[0])
            ch = avail_h * sh[1] if len(sh) > 1 and sh[1] else float(c.size[1])
            ph = c.pos_hint or {}
            if "center_x" in ph:
                cx = x + w * ph["center_x"] - cw / 2
            elif "right" in ph:
                cx = x + w * ph["right"] - cw
            elif "x" in ph:
                cx = x + w * ph["x"]
            else:
                cx = x + float(c.pos[0])
            if "top" in ph:
                cy = y + avail_h * (1 - ph["top"])
            elif "center_y" in ph:
                cy = y + avail_h * (1 - ph["center_y"]) - ch / 2
            elif "y" in ph:
                cy = y + avail_h * (1 - ph["y"]) - ch
            else:
                cy = y + float(c.pos[1])
            c._layout(cx, cy, cw, ch)
        return avail_h

class ScrollView(Widget):
    """子集：直接显示子控件（画布无滚动，超高会被缩放）。"""
    _kind = "scroll"
    def _layout(self, x, y, w, avail_h):
        self._x, self._y, self._w = x, y, w
        total = 0
        for c in self.children:
            total = c._layout(x, y, w, avail_h)
        self._h = total
        return total

class Screen(Widget):
    _kind = "screen"
    def __init__(self, **kw):
        self.name = kw.pop("name", "")
        super().__init__(**kw)
    def _layout(self, x, y, w, avail_h):
        self._x, self._y, self._w = x, y, w
        total = 0
        for c in self.children:
            total = c._layout(x, y, w, avail_h)
        self._h = total
        return total

class ScreenManager(Widget):
    _kind = "screens"
    def __init__(self, **kw):
        self._current = kw.pop("current", None)
        super().__init__(**kw)
    @property
    def current(self):
        if self._current:
            return self._current
        return self.children[0].name if self.children else None
    @current.setter
    def current(self, name):
        self._current = name
        _refresh_current()
    def _layout(self, x, y, w, avail_h):
        self._x, self._y, self._w = x, y, w
        total = 0
        for c in self.children:
            if c.name == self.current:
                total = c._layout(x, y, w, avail_h)
        self._h = total
        return total
    def _collect(self, items, handlers):
        for c in self.children:
            if c.name == self.current:
                c._collect(items, handlers)

class _Clock:
    def schedule_once(self, fn, timeout=0):
        timer = threading.Timer(max(0, timeout),
                                lambda: (fn(timeout), _refresh_current()))
        timer.daemon = True
        timer.start()
        return timer
    def schedule_interval(self, fn, interval):
        state = {"cancelled": False, "timer": None}
        def _tick():
            if state["cancelled"]:
                return
            fn(interval)
            _refresh_current()
            t = threading.Timer(interval, _tick)
            t.daemon = True
            t.start()
            state["timer"] = t
        t = threading.Timer(interval, _tick)
        t.daemon = True
        t.start()
        state["timer"] = t
        class _Event:
            def cancel(self_inner):
                state["cancelled"] = True
                if state["timer"]:
                    state["timer"].cancel()
        return _Event()

Clock = _Clock()

class Animation:
    """数值属性动画 Animation(value=100, duration=0.5).start(w)。"""
    def __init__(self, duration=1.0, **props):
        self.duration = duration
        self.props = props
    def start(self, widget):
        import time
        starts = {k: float(getattr(widget, k)) for k in self.props}
        def _run():
            t0 = time.monotonic()
            while True:
                t = (time.monotonic() - t0) / self.duration
                if t >= 1:
                    t = 1
                for k, end in self.props.items():
                    setattr(widget, k, starts[k] + (float(end) - starts[k]) * t)
                _refresh_current()
                if t >= 1:
                    break
                time.sleep(0.03)
        threading.Thread(target=_run, daemon=True).start()
        return self

class _Builder:
    def load_string(self, *a, **k):
        raise RuntimeError("kivy 平替不支持 kv 语言；请用 Python 代码建控件")
    load_file = load_string

Builder = _Builder()

def _refresh_current():
    if _current_app is not None:
        _current_app.refresh()

class App:
    title = "Kivy 平替"
    def build(self):
        return Label(text="Kivy 平替")
    def refresh(self):
        if getattr(self, "_window", None) is None:
            return
        root = self.root
        height = root._height() or 560
        root._layout(0, 0, 360, max(320.0, float(height)))
        items, handlers = [], {}
        root._collect(items, handlers)
        self._window.items = items
        self._window.event_handlers = handlers
        self._window.push()
    def run(self):
        global _current_app
        _current_app = self
        self.root = self.build()
        self._window = _gui.Window(getattr(self, "title", "") or "Kivy 平替")
        self._window.align = "top"
        self.refresh()
        try:
            self._window.show()
        finally:
            _current_app = None
            self._window = None
    def stop(self):
        if getattr(self, "_window", None) is not None:
            self._window.close()
