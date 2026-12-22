"""PyNova 小游戏 API（pygame 风格子集，不是 pygame 本体）。

pygame / pygame-ce / Kivy 没有 Android 轮子，装不进 PyNova
（2026-12-21 实测 Chaquopy pip 解析无匹配发行版）。本模块借
SDL 原型验证过的窗口路线（开窗 / 触摸 / 返回退出 / 重跑不崩），
在 pynova_gui 原生画布上提供一小套 pygame 风格写法，让游戏类
脚本能真跑；它不兼容 import pygame，也没有图片/音效/精灵系统。

    import pynova_game as game

    game.init()
    screen = game.display.set_mode((360, 640))
    game.display.set_caption("接球")
    clock = game.time.Clock()
    x = 160
    running = True
    while running:
        for e in game.event.get():
            if e.type == game.QUIT:
                running = False
            elif e.type in (game.MOUSEBUTTONDOWN, game.MOUSEMOTION):
                x = e.pos[0]
        screen.fill((24, 26, 32))
        game.draw.rect(screen, (240, 200, 90), (x - 40, 580, 80, 14))
        game.draw.circle(screen, (240, 240, 240), (180, 200), 12)
        game.display.flip()
        clock.tick(30)
    game.quit()

支持：display.set_mode/set_caption/flip/update、Surface.fill/blit、
draw.rect/circle/line/polygon、event.get（QUIT/触摸 down/move/up，
坐标为逻辑像素）、time.Clock/get_ticks/delay、font 渲染文字、
Rect 碰撞、mouse.get_pos/get_pressed。
不支持：image.load、mixer 音效、键盘按键、精灵/变换——调用会
明确报错，不假装可用。返回键关闭窗口，event.get() 收到 QUIT。
"""
import json
import time as _time

import pynova_gui as _gui

QUIT = 256
KEYDOWN = 768
KEYUP = 769
MOUSEMOTION = 1024
MOUSEBUTTONDOWN = 1025
MOUSEBUTTONUP = 1026
FINGERDOWN = 1792
FINGERUP = 1793
FINGERMOTION = 1794

_screen = None
_caption = "PyNova 小游戏"
_mouse_pos = (0, 0)
_mouse_down = False
_quit_sent = False


def _hex(color):
    if isinstance(color, str):
        return color if color.startswith("#") else "#" + color
    r, g, b = (int(color[0]), int(color[1]), int(color[2]))
    return "#%02X%02X%02X" % (r & 255, g & 255, b & 255)


class Rect:
    def __init__(self, x, y=None, w=None, h=None):
        if isinstance(x, (tuple, list)):
            x, y, w, h = x
        self.x, self.y, self.w, self.h = int(x), int(y), int(w), int(h)

    @property
    def left(self):
        return self.x

    @property
    def top(self):
        return self.y

    @property
    def right(self):
        return self.x + self.w

    @property
    def bottom(self):
        return self.y + self.h

    @property
    def center(self):
        return (self.x + self.w // 2, self.y + self.h // 2)

    @center.setter
    def center(self, pos):
        self.x = int(pos[0]) - self.w // 2
        self.y = int(pos[1]) - self.h // 2

    def move(self, dx, dy):
        return Rect(self.x + dx, self.y + dy, self.w, self.h)

    def colliderect(self, other):
        o = other if isinstance(other, Rect) else Rect(other)
        return (self.x < o.x + o.w and self.x + self.w > o.x
                and self.y < o.y + o.h and self.y + self.h > o.y)

    def collidepoint(self, pos):
        return (self.x <= pos[0] < self.x + self.w
                and self.y <= pos[1] < self.y + self.h)

    def __iter__(self):
        return iter((self.x, self.y, self.w, self.h))

    def __repr__(self):
        return f"Rect({self.x}, {self.y}, {self.w}, {self.h})"


class Surface:
    """一帧的绘制指令列表；flip 时整帧发给原生画布。"""

    def __init__(self, size):
        self.w, self.h = int(size[0]), int(size[1])
        self.items = []
        self._bg = "#181A20"
        self._text = None  # (text, size, color) for font surfaces

    def get_size(self):
        return (self.w, self.h)

    def get_width(self):
        return self.w

    def get_height(self):
        return self.h

    def get_rect(self, **kw):
        r = Rect(0, 0, self.w, self.h)
        if "center" in kw:
            r.center = kw["center"]
        if "topleft" in kw:
            r.x, r.y = kw["topleft"]
        return r

    def fill(self, color, rect=None):
        if rect is None:
            self._bg = _hex(color)
            self.items = []
        else:
            r = rect if isinstance(rect, Rect) else Rect(rect)
            self.items.append({"type": "rect", "x": r.x, "y": r.y,
                               "w": r.w, "h": r.h,
                               "color": _hex(color), "radius": 0})
        return self

    def blit(self, source, pos):
        if isinstance(pos, Rect):
            pos = (pos.x, pos.y)
        if getattr(source, "_text", None) is not None:
            text, size, color = source._text
            self.items.append({"type": "text", "x": int(pos[0]),
                               "y": int(pos[1]), "text": text,
                               "size": size, "color": color})
        else:
            # Plain surface: draw its background rect + its items
            # offset by pos (no pixel data in this subset).
            self.items.append({"type": "rect", "x": int(pos[0]),
                               "y": int(pos[1]), "w": source.w,
                               "h": source.h, "color": source._bg,
                               "radius": 0})
            for it in source.items:
                moved = dict(it)
                moved["x"] = moved.get("x", 0) + int(pos[0])
                moved["y"] = moved.get("y", 0) + int(pos[1])
                if "x2" in moved:
                    moved["x2"] += int(pos[0])
                    moved["y2"] += int(pos[1])
                if "points" in moved:
                    moved["points"] = [
                        [p[0] + int(pos[0]), p[1] + int(pos[1])]
                        for p in moved["points"]]
                self.items.append(moved)
        return Rect(pos[0], pos[1], source.w, source.h)


class _Display:
    def set_mode(self, size=(360, 640), flags=0, **kw):
        global _screen, _quit_sent
        if _gui._bridge is None:
            raise RuntimeError("pynova_game 只能在 PyNova 运行环境里用")
        _screen = Surface(size)
        _quit_sent = False
        _gui._touch_queue.clear()
        _gui._closed.clear()
        _gui._bridge.openGui(_frame_json())
        return _screen

    def set_caption(self, title):
        global _caption
        _caption = str(title)

    def flip(self):
        if _screen is None or _gui._bridge is None:
            return
        if _gui._closed.is_set():
            return  # window gone; event.get() delivers QUIT
        _gui._bridge.updateGui(_frame_json())

    update = flip

    def get_surface(self):
        return _screen


class _Draw:
    def rect(self, surface, color, rect, width=0, border_radius=0):
        r = rect if isinstance(rect, Rect) else Rect(rect)
        surface.items.append({"type": "rect", "x": r.x, "y": r.y,
                              "w": r.w, "h": r.h,
                              "color": _hex(color),
                              "radius": int(border_radius)})
        return r

    def circle(self, surface, color, center, radius, width=0):
        surface.items.append({"type": "circle", "x": int(center[0]),
                              "y": int(center[1]), "r": int(radius),
                              "color": _hex(color)})
        return Rect(center[0] - radius, center[1] - radius,
                    radius * 2, radius * 2)

    def line(self, surface, color, start, end, width=1):
        surface.items.append({"type": "line", "x": int(start[0]),
                              "y": int(start[1]),
                              "x2": int(end[0]), "y2": int(end[1]),
                              "color": _hex(color),
                              "width": int(width)})
        return Rect(min(start[0], end[0]), min(start[1], end[1]),
                    abs(end[0] - start[0]), abs(end[1] - start[1]))

    def polygon(self, surface, color, points, width=0):
        pts = [[int(p[0]), int(p[1])] for p in points]
        surface.items.append({"type": "polygon", "x": pts[0][0],
                              "y": pts[0][1], "points": pts,
                              "color": _hex(color)})
        xs = [p[0] for p in pts]
        ys = [p[1] for p in pts]
        return Rect(min(xs), min(ys), max(xs) - min(xs),
                    max(ys) - min(ys))


class Event:
    def __init__(self, type_, pos=None, button=1):
        self.type = type_
        self.pos = pos or (0, 0)
        self.button = button

    def __repr__(self):
        return f"Event({self.type}, pos={self.pos})"


class _EventModule:
    def get(self):
        global _mouse_pos, _mouse_down, _quit_sent
        events = []
        while _gui._touch_queue:
            action, x, y = _gui._touch_queue.pop(0)
            _mouse_pos = (x, y)
            if action == "down":
                _mouse_down = True
                events.append(Event(MOUSEBUTTONDOWN, (x, y)))
                events.append(Event(FINGERDOWN, (x, y)))
            elif action == "move":
                events.append(Event(MOUSEMOTION, (x, y)))
                events.append(Event(FINGERMOTION, (x, y)))
            elif action == "up":
                _mouse_down = False
                events.append(Event(MOUSEBUTTONUP, (x, y)))
                events.append(Event(FINGERUP, (x, y)))
        if _gui._closed.is_set() and not _quit_sent:
            _quit_sent = True
            events.append(Event(QUIT))
        return events

    def poll(self):
        evs = self.get()
        return evs[0] if evs else Event(0)


class _Clock:
    def __init__(self):
        self._last = _time.monotonic()
        self._fps = 0.0

    def tick(self, framerate=0):
        now = _time.monotonic()
        elapsed = now - self._last
        if framerate:
            target = 1.0 / framerate
            if elapsed < target:
                _time.sleep(target - elapsed)
                now = _time.monotonic()
                elapsed = now - self._last
        self._last = now
        self._fps = 1.0 / elapsed if elapsed > 0 else 0.0
        return int(elapsed * 1000)

    def get_fps(self):
        return self._fps


class _Time:
    Clock = _Clock

    def get_ticks(self):
        return int(_time.monotonic() * 1000)

    def delay(self, ms):
        _time.sleep(max(0, ms) / 1000.0)

    wait = delay


class _Font:
    def __init__(self, name=None, size=24):
        self.size = int(size)

    def render(self, text, antialias, color, background=None):
        text = str(text)
        # Rough advance: CJK ~1em, ASCII ~0.55em. Only used for
        # get_rect()/centering, drawing is native text.
        w = int(sum(self.size if ord(c) > 0x2E7F
                    else self.size * 0.55 for c in text)) or self.size
        surf = Surface((w, self.size))
        surf._text = (text, self.size, _hex(color))
        return surf

    def size(self, text):
        s = self.render(text, True, (0, 0, 0))
        return s.get_size()


class _FontModule:
    Font = _Font
    SysFont = _Font

    def init(self):
        pass


class _Mouse:
    def get_pos(self):
        return _mouse_pos

    def get_pressed(self):
        return (_mouse_down, False, False)


class _Unsupported:
    def __init__(self, what):
        self._what = what

    def __getattr__(self, name):
        raise RuntimeError(
            f"pynova_game 不支持 {self._what}.{name}：这是 pygame "
            "风格小 API，不是 pygame 本体（无图片/音效系统）")


def _frame_json():
    s = _screen
    return json.dumps(
        {"title": _caption, "bg": s._bg if s else "#181A20",
         "game": True, "gw": s.w if s else 360,
         "gh": s.h if s else 640,
         "items": s.items if s else []},
        ensure_ascii=False)


def init():
    return (1, 0)


def quit():
    if _gui._bridge is not None and not _gui._closed.is_set():
        try:
            _gui._bridge.closeGui()
        except Exception:
            pass


display = _Display()
draw = _Draw()
event = _EventModule()
time = _Time()
font = _FontModule()
mouse = _Mouse()
image = _Unsupported("image")
mixer = _Unsupported("mixer")
