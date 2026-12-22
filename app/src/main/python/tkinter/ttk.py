"""tkinter.ttk 兼容层：常用 ttk 控件映射到 tkinter 兼容层控件。
Style 只记录不生效（无桌面主题引擎），文案不冒充。"""
from tkinter import (Widget, Frame as _Frame, Label as _Label,
                     Button as _Button, Entry as _Entry,
                     Checkbutton as _Check, Radiobutton as _Radio,
                     _default_root)


class Frame(_Frame):
    pass


class Label(_Label):
    pass


class Button(_Button):
    pass


class Entry(_Entry):
    pass


class Checkbutton(_Check):
    pass


class Radiobutton(_Radio):
    pass


class Labelframe(_Frame):
    _kind = "labelframe"


LabelFrame = Labelframe


class Combobox(Widget):
    _kind = "combobox"

    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        self._values = list(self._opts.get("values") or [])
        self._value = ""
        var = self._opts.get("textvariable")
        if var is not None:
            self._value = str(var.get())

    def config(self, cnf=None, **kw):
        if cnf:
            kw.update(cnf)
        if "values" in kw:
            self._values = list(kw["values"] or [])
        return super().config(**kw)

    configure = config

    def get(self):
        var = self._opts.get("textvariable")
        return str(var.get()) if var is not None else self._value

    def set(self, value):
        self._value = str(value)
        var = self._opts.get("textvariable")
        if var is not None:
            var.set(self._value)
        if self._root is not None:
            self._root._render()

    def current(self, index=None):
        if index is None:
            try:
                return self._values.index(self.get())
            except ValueError:
                return -1
        if 0 <= int(index) < len(self._values):
            self.set(self._values[int(index)])
        return None

    def _handle_event(self, value):
        if value:
            self.set(value)
            self._fire_binds("<<ComboboxSelected>>")


class Progressbar(Widget):
    _kind = "progress"

    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        self._running = False

    def start(self, interval=50):
        self._running = True
        self._step(interval)

    def _step(self, interval):
        if not self._running or self._destroyed:
            return
        maximum = float(self._opts.get("maximum") or 100)
        var = self._opts.get("variable")
        if var is not None:
            var.set((float(var.get()) + 2) % (maximum + 2))
        else:
            self._opts["value"] = \
                (float(self._opts.get("value") or 0) + 2) \
                % (maximum + 2)
        if self._root is not None:
            self._root._render()
            self.after(interval, lambda: self._step(interval))

    def stop(self):
        self._running = False

    def step(self, amount=1.0):
        self._opts["value"] = \
            float(self._opts.get("value") or 0) + amount
        if self._root is not None:
            self._root._render()


class Notebook(Widget):
    _kind = "notebook"

    def __init__(self, master=None, cnf=None, **kw):
        super().__init__(master, cnf, **kw)
        self._tabs = []
        self._current = 0

    def add(self, child, **kw):
        self._tabs.append((child, str(kw.get("text", "页"))))
        if self._root is not None:
            self._root._render()

    def select(self, tab=None):
        if tab is None:
            return self._current
        if isinstance(tab, int):
            self._current = tab
        else:
            for i, (child, _t) in enumerate(self._tabs):
                if child is tab:
                    self._current = i
        if self._root is not None:
            self._root._render()
        return None

    def index(self, tab):
        return self._current if tab == "current" else 0

    def tab(self, tab, **kw):
        return {}


class Style:
    """只记录配置，不改变渲染（兼容层无主题引擎）。"""

    def __init__(self, master=None):
        self._styles = {}

    def configure(self, style, **kw):
        self._styles[style] = kw

    def map(self, style, **kw):
        self._styles[style] = kw

    def theme_use(self, name=None):
        return "default"

    def theme_names(self):
        return ("default",)


class Separator(Widget):
    _kind = "progress"

    def _req(self):
        return (320, 14)
