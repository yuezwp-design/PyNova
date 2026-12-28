"""PyNova 真窗口 GUI（原生画布）：pygame/Kivy 无 Chaquopy 轮子时的
最小真窗口路线。坐标为逻辑像素，窗口宽 360、高自适应。

    import pynova_gui as gui
    w = gui.Window("布局示例")
    w.label(20, 20, "你好", size=24)
    count = [0]
    def tap():
        count[0] += 1
        w.set_text("n", f"点了 {count[0]} 次")
    w.label(20, 70, "点了 0 次", id="n")
    w.button(20, 120, 140, 48, "点我", on_click=tap)
    w.show()  # 阻塞到窗口关闭
"""
import json
import threading

_bridge = None
_current = None
_closed = threading.Event()
# pynova_game touch feed: (action, x, y) in game logical pixels,
# appended by GuiActivity through _touch(). Plain list: appends
# from the Java callback thread, pops from the game loop thread.
_touch_queue = []
_generation = None


def _open_gui(json_text):
    global _generation
    _closed.clear()
    try:
        _generation = _bridge.openGui(json_text)
    except Exception:
        _generation = None
    return _generation


def _set_bridge(bridge):
    global _bridge
    _bridge = bridge


class Window:
    def __init__(self, title="PyNova GUI", bg="#F7F7F5"):
        self.title = title
        self.bg = bg
        self.items = []
        self.callbacks = {}
        # Generic event handlers: id -> fn(value:str). The tkinter
        # compatibility layer registers one dispatcher here so entry
        # text, listbox rows, scale positions etc. come back with a
        # value, not just button taps.
        self.event_handlers = {}
        self.align = "center"  # tkinter layer sets "top"

    def _add(self, item):
        self.items.append(item)
        return item

    def label(self, x, y, text, size=16, color="#191A18", id=None):
        return self._add({"type": "label", "x": x, "y": y,
                          "text": str(text), "size": size,
                          "color": color, "id": id or ""})

    def button(self, x, y, w, h, text, on_click=None, id=None):
        bid = id or f"btn{len(self.callbacks)}"
        if on_click is not None:
            self.callbacks[bid] = on_click
        return self._add({"type": "button", "x": x, "y": y, "w": w,
                          "h": h, "text": str(text), "id": bid})

    def rect(self, x, y, w, h, color="#A18B4E", radius=12):
        return self._add({"type": "rect", "x": x, "y": y, "w": w,
                          "h": h, "color": color, "radius": radius})

    def circle(self, cx, cy, r, color="#A18B4E"):
        return self._add({"type": "circle", "x": cx, "y": cy,
                          "r": r, "color": color})

    def set_text(self, id, text):
        for item in self.items:
            if item.get("id") == id:
                item["text"] = str(text)
        if _bridge is not None and _current is self:
            try:
                _bridge.updateGui(_state_json())
            except Exception:
                pass

    def push(self):
        """Re-send current items to the open native window."""
        if _bridge is not None and _current is self:
            try:
                _bridge.updateGui(_state_json())
            except Exception:
                pass

    def close(self):
        """Ask the native window to finish (tkinter destroy())."""
        if _bridge is not None and _current is self:
            try:
                _bridge.closeGui()
            except Exception:
                _closed.set()

    def show(self):
        global _current
        if _bridge is None:
            raise RuntimeError("pynova_gui 只能在 PyNova 运行环境里用")
        _current = self
        _open_gui(_state_json())
        _closed.wait()
        _current = None


def _state_json():
    w = _current
    if w is None:
        return json.dumps({"title": "PyNova GUI", "bg": "#F7F7F5",
                           "items": []})
    return json.dumps({"title": w.title, "bg": w.bg,
                       "align": getattr(w, "align", "center"),
                       "items": w.items}, ensure_ascii=False)


def _click(bid):
    _event(bid, "")


def _event(bid, value=""):
    w = _current
    if w is None:
        return
    handler = w.event_handlers.get(bid)
    if handler is not None:
        handler("" if value is None else str(value))
    elif bid in w.callbacks:
        w.callbacks[bid]()


def _closed_window(gen=None):
    # Ignore stale destroys from a previous window (337).
    if gen and _generation and int(gen) != int(_generation):
        return
    _closed.set()


def _touch(action, x, y):
    # Cap the queue so a stalled game loop cannot grow it forever;
    # moves are the expendable ones.
    if len(_touch_queue) > 256 and action == "move":
        return
    _touch_queue.append((str(action), int(x), int(y)))
