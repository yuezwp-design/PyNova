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

支持：display.set_mode/set_caption/flip/update、Surface.fill/blit/
copy/set_alpha/get_at/set_at、draw.rect/circle/ellipse/arc/line/
lines/polygon（width 描边）、image.load/save（PIL 解码，原生画布
真画图）、transform.scale/flip/rotate、sprite.Sprite/Group 碰撞、
mixer.Sound/music（Android MediaPlayer 真播放）、event.get/post/
wait（QUIT/触摸 down/move/up，坐标逻辑像素）、time.Clock/
get_ticks/delay/set_timer、font、Rect、Color、Vector2、
mouse.get_pos/get_pressed、key.get_pressed（无键盘恒 False）。
不支持：键盘事件、joystick、OpenGL——明确报错。返回键关闭窗口，
event.get() 收到 QUIT。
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
        self._pil = None   # PIL Image for image.load surfaces
        self._alpha = 255
        self._b64 = None   # cached PNG base64 of _pil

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

    def set_alpha(self, alpha):
        self._alpha = max(0, min(255, int(alpha)))
        return self

    def get_alpha(self):
        return self._alpha

    def copy(self):
        import copy as _copy
        return _copy.deepcopy(self)

    convert = copy
    convert_alpha = copy

    def get_at(self, pos):
        if self._pil is not None:
            px = self._pil.convert("RGBA").getpixel(
                (int(pos[0]), int(pos[1])))
            return Color(*px)
        h = self._bg.lstrip("#")
        return Color(int(h[0:2], 16), int(h[2:4], 16),
                     int(h[4:6], 16))

    def set_at(self, pos, color):
        if self._pil is None:
            from PIL import Image
            self._pil = Image.new(
                "RGBA", (self.w, self.h), self.get_at((0, 0)).rgba)
        c = color if isinstance(color, Color) else Color(color)
        self._pil.putpixel((int(pos[0]), int(pos[1])), c.rgba)
        self._b64 = None

    def subsurface(self, rect):
        if self._pil is None:
            raise RuntimeError(
                "subsurface 只支持 image.load 的图片 Surface")
        r = rect if isinstance(rect, Rect) else Rect(rect)
        out = Surface((r.w, r.h))
        out._pil = self._pil.crop(
            (r.x, r.y, r.x + r.w, r.y + r.h))
        return out

    def _png_b64(self):
        if self._b64 is None and self._pil is not None:
            import base64
            import io
            buf = io.BytesIO()
            self._pil.save(buf, "PNG")
            self._b64 = base64.b64encode(
                buf.getvalue()).decode("ascii")
        return self._b64

    def fill(self, color, rect=None):
        if rect is None:
            self._bg = _hex(color)
            self.items = []
            self._pil = None
            self._b64 = None
        else:
            r = rect if isinstance(rect, Rect) else Rect(rect)
            self.items.append({"type": "rect", "x": r.x, "y": r.y,
                               "w": r.w, "h": r.h,
                               "color": _hex(color), "radius": 0})
        return self

    def blit(self, source, pos):
        if isinstance(pos, Rect):
            pos = (pos.x, pos.y)
        if getattr(source, "_pil", None) is not None:
            self.items.append(
                {"type": "image", "x": int(pos[0]),
                 "y": int(pos[1]), "w": source.w, "h": source.h,
                 "data": source._png_b64(),
                 "alpha": source._alpha})
        elif getattr(source, "_text", None) is not None:
            text, size, color = source._text
            self.items.append({"type": "text", "x": int(pos[0]),
                               "y": int(pos[1]), "text": text,
                               "size": size, "color": color,
                               "alpha": source._alpha})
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
        _gui._open_gui(_frame_json())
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
                              "width": int(width),
                              "radius": int(border_radius)})
        return r

    def ellipse(self, surface, color, rect, width=0):
        r = rect if isinstance(rect, Rect) else Rect(rect)
        surface.items.append({"type": "ellipse", "x": r.x,
                              "y": r.y, "w": r.w, "h": r.h,
                              "color": _hex(color),
                              "width": int(width)})
        return r

    def arc(self, surface, color, rect, start_angle, stop_angle,
            width=1):
        # pygame angles: radians, 0 = east, counter-clockwise.
        # Android drawArc: degrees, 0 = east, clockwise.
        import math
        r = rect if isinstance(rect, Rect) else Rect(rect)
        surface.items.append(
            {"type": "arc", "x": r.x, "y": r.y, "w": r.w,
             "h": r.h, "color": _hex(color), "width": int(width),
             "start": -math.degrees(stop_angle),
             "sweep": math.degrees(stop_angle - start_angle)})
        return r

    def lines(self, surface, color, closed, points, width=1):
        pts = list(points)
        if closed and pts:
            pts = pts + [pts[0]]
        for a, b in zip(pts, pts[1:]):
            self.line(surface, color, a, b, width)
        xs = [p[0] for p in points]
        ys = [p[1] for p in points]
        return Rect(min(xs), min(ys), max(xs) - min(xs),
                    max(ys) - min(ys))

    aaline = None  # set below (alias of line)

    def aalines(self, surface, color, closed, points):
        return self.lines(surface, color, closed, points, 1)

    def circle(self, surface, color, center, radius, width=0):
        surface.items.append({"type": "circle", "x": int(center[0]),
                              "y": int(center[1]), "r": int(radius),
                              "width": int(width),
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


_Draw.aaline = _Draw.line


class Event:
    def __init__(self, type_, pos=None, button=1):
        self.type = type_
        self.pos = pos or (0, 0)
        self.button = button

    def __repr__(self):
        return f"Event({self.type}, pos={self.pos})"


_posted = []
_timers = {}  # event type -> [interval_ms, next_fire_monotonic]


class _EventModule:
    def post(self, event):
        _posted.append(event)

    def clear(self):
        _posted.clear()
        _gui._touch_queue.clear()

    def wait(self, timeout=0):
        deadline = _time.monotonic() + timeout / 1000.0 \
            if timeout else None
        while True:
            evs = self.get()
            if evs:
                _posted[:0] = evs[1:]
                return evs[0]
            if deadline and _time.monotonic() >= deadline:
                return Event(0)
            _time.sleep(0.01)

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
        now = _time.monotonic()
        for etype, (interval, nxt) in list(_timers.items()):
            if now >= nxt:
                events.append(Event(etype))
                _timers[etype] = (interval, now + interval)
        if _posted:
            events = _posted[:] + events
            _posted.clear()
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

    def set_timer(self, event_type, millis):
        if millis <= 0:
            _timers.pop(event_type, None)
        else:
            _timers[event_type] = (
                millis / 1000.0,
                _time.monotonic() + millis / 1000.0)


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


class Color:
    def __init__(self, *args):
        if len(args) == 1 and isinstance(args[0], (tuple, list)):
            args = tuple(args[0])
        if len(args) == 1 and isinstance(args[0], str):
            h = args[0].lstrip("#")
            args = (int(h[0:2], 16), int(h[2:4], 16),
                    int(h[4:6], 16))
        self.r, self.g, self.b = (int(args[0]), int(args[1]),
                                  int(args[2]))
        self.a = int(args[3]) if len(args) > 3 else 255

    @property
    def rgba(self):
        return (self.r, self.g, self.b, self.a)

    def __iter__(self):
        return iter(self.rgba)

    def __eq__(self, other):
        try:
            return self.rgba == Color(other).rgba
        except Exception:
            return False

    def __repr__(self):
        return f"Color{self.rgba}"


class Vector2:
    def __init__(self, x=0.0, y=0.0):
        if isinstance(x, (tuple, list, Vector2)):
            x, y = x[0], x[1]
        self.x, self.y = float(x), float(y)

    def __add__(self, o):
        o = Vector2(o)
        return Vector2(self.x + o.x, self.y + o.y)

    def __sub__(self, o):
        o = Vector2(o)
        return Vector2(self.x - o.x, self.y - o.y)

    def __mul__(self, k):
        return Vector2(self.x * k, self.y * k)

    __rmul__ = __mul__

    def __getitem__(self, i):
        return (self.x, self.y)[i]

    def __iter__(self):
        return iter((self.x, self.y))

    def length(self):
        return (self.x ** 2 + self.y ** 2) ** 0.5

    def normalize(self):
        n = self.length() or 1.0
        return Vector2(self.x / n, self.y / n)

    def distance_to(self, o):
        return (self - Vector2(o)).length()

    def __repr__(self):
        return f"Vector2({self.x}, {self.y})"


# pygame key codes (subset); no physical keyboard on phone, so
# key.get_pressed() is all-False and KEYDOWN never fires.
K_LEFT, K_RIGHT, K_UP, K_DOWN = 1073741904, 1073741903, \
    1073741906, 1073741905
K_SPACE, K_RETURN, K_ESCAPE = 32, 13, 27
K_a, K_b, K_c, K_d, K_e, K_f = 97, 98, 99, 100, 101, 102
K_w, K_s = 119, 115
USEREVENT = 32848


class _Pressed:
    def __getitem__(self, key):
        return False

    def __bool__(self):
        return False


class _Key:
    def get_pressed(self):
        return _Pressed()

    def get_mods(self):
        return 0


class _Image:
    def load(self, path):
        from PIL import Image
        if hasattr(path, "read"):
            img = Image.open(path).convert("RGBA")
        else:
            img = Image.open(str(path)).convert("RGBA")
        surf = Surface(img.size)
        surf._pil = img
        return surf

    def save(self, surface, path):
        _surface_to_pil(surface).save(str(path))
        return str(path)


def _surface_to_pil(surface):
    from PIL import Image, ImageDraw
    if surface._pil is not None and not surface.items:
        return surface._pil.copy()
    img = Image.new("RGBA", (surface.w, surface.h),
                    surface._bg)
    d = ImageDraw.Draw(img)
    for it in surface.items:
        t, c = it.get("type"), it.get("color", "#000000")
        if t == "rect":
            box = [it["x"], it["y"], it["x"] + it["w"],
                   it["y"] + it["h"]]
            if it.get("width"):
                d.rectangle(box, outline=c, width=it["width"])
            else:
                d.rectangle(box, fill=c)
        elif t == "circle":
            r = it["r"]
            box = [it["x"] - r, it["y"] - r,
                   it["x"] + r, it["y"] + r]
            if it.get("width"):
                d.ellipse(box, outline=c, width=it["width"])
            else:
                d.ellipse(box, fill=c)
        elif t == "ellipse":
            box = [it["x"], it["y"], it["x"] + it["w"],
                   it["y"] + it["h"]]
            d.ellipse(box, outline=c if it.get("width") else None,
                      fill=None if it.get("width") else c,
                      width=it.get("width") or 1)
        elif t == "line":
            d.line([it["x"], it["y"], it["x2"], it["y2"]],
                   fill=c, width=it.get("width", 1))
        elif t == "polygon":
            pts = [tuple(p) for p in it["points"]]
            if it.get("width"):
                d.line(pts + [pts[0]], fill=c, width=it["width"])
            else:
                d.polygon(pts, fill=c)
        elif t == "text":
            d.text((it["x"], it["y"]), it["text"], fill=c)
        elif t == "image":
            import base64
            import io
            sub = Image.open(io.BytesIO(
                base64.b64decode(it["data"]))).convert("RGBA")
            img.paste(sub, (it["x"], it["y"]), sub)
    return img


class _Transform:
    def scale(self, surface, size):
        img = _surface_to_pil(surface).resize(
            (int(size[0]), int(size[1])))
        out = Surface(img.size)
        out._pil = img
        return out

    smoothscale = scale

    def flip(self, surface, flip_x, flip_y):
        from PIL import Image
        img = _surface_to_pil(surface)
        if flip_x:
            img = img.transpose(Image.FLIP_LEFT_RIGHT)
        if flip_y:
            img = img.transpose(Image.FLIP_TOP_BOTTOM)
        out = Surface(img.size)
        out._pil = img
        return out

    def rotate(self, surface, angle):
        img = _surface_to_pil(surface).rotate(
            float(angle), expand=True)
        out = Surface(img.size)
        out._pil = img
        return out


class _SpriteModule:
    class Sprite:
        def __init__(self, *groups):
            self.image = None
            self.rect = Rect(0, 0, 0, 0)
            self._groups = []
            for g in groups:
                g.add(self)

        def update(self, *args):
            pass

        def kill(self):
            for g in list(self._groups):
                g.remove(self)

        def alive(self):
            return bool(self._groups)

    class Group:
        def __init__(self, *sprites):
            self._sprites = []
            self.add(*sprites)

        def add(self, *sprites):
            for sp in sprites:
                if sp not in self._sprites:
                    self._sprites.append(sp)
                    sp._groups.append(self)

        def remove(self, *sprites):
            for sp in sprites:
                if sp in self._sprites:
                    self._sprites.remove(sp)
                    sp._groups.remove(self)

        def sprites(self):
            return list(self._sprites)

        def __iter__(self):
            return iter(self._sprites)

        def __len__(self):
            return len(self._sprites)

        def update(self, *args):
            for sp in self._sprites:
                sp.update(*args)

        def draw(self, surface):
            for sp in self._sprites:
                if sp.image is not None:
                    surface.blit(sp.image, sp.rect)

        def empty(self):
            self.remove(*self._sprites)

    @staticmethod
    def spritecollide(sprite, group, dokill):
        hits = [sp for sp in group
                if sp is not sprite
                and sprite.rect.colliderect(sp.rect)]
        if dokill:
            for sp in hits:
                sp.kill()
        return hits

    @staticmethod
    def groupcollide(a, b, dokilla, dokillb):
        out = {}
        for sp in list(a):
            hits = _SpriteModule.spritecollide(sp, b, dokillb)
            if hits:
                out[sp] = hits
                if dokilla:
                    sp.kill()
        return out

    @staticmethod
    def collide_rect(a, b):
        return a.rect.colliderect(b.rect)


def _media_player(path):
    try:
        from java import jclass
        player = jclass("android.media.MediaPlayer")()
    except Exception:
        raise RuntimeError(
            "mixer 播放只能在 PyNova 安卓环境里用"
            "（Android MediaPlayer）")
    player.setDataSource(str(path))
    player.prepare()
    return player


class _Sound:
    def __init__(self, path):
        self._player = _media_player(path)
        self._volume = 1.0

    def play(self, loops=0):
        self._player.setLooping(loops != 0)
        self._player.seekTo(0)
        self._player.start()

    def stop(self):
        if self._player.isPlaying():
            self._player.pause()

    def set_volume(self, v):
        self._volume = float(v)
        self._player.setVolume(self._volume, self._volume)

    def get_volume(self):
        return self._volume

    def get_length(self):
        return self._player.getDuration() / 1000.0

    def get_busy(self):
        return bool(self._player.isPlaying())


class _Music:
    def __init__(self):
        self._player = None
        self._path = None

    def load(self, path):
        self._path = str(path)
        self._player = _media_player(path)

    def play(self, loops=0, start=0.0):
        if self._player is None:
            raise RuntimeError("mixer.music 先 load() 再 play()")
        self._player.setLooping(loops != 0)
        self._player.seekTo(int(start * 1000))
        self._player.start()

    def pause(self):
        if self._player and self._player.isPlaying():
            self._player.pause()

    def unpause(self):
        if self._player:
            self._player.start()

    def stop(self):
        if self._player:
            self.pause()
            self._player.seekTo(0)

    def set_volume(self, v):
        if self._player:
            self._player.setVolume(float(v), float(v))

    def get_busy(self):
        return bool(self._player and self._player.isPlaying())


class _Mixer:
    Sound = _Sound

    def __init__(self):
        self.music = _Music()

    def init(self, *a, **k):
        pass

    def quit(self):
        self.music.stop()

    def get_init(self):
        return (44100, -16, 2)


display = _Display()
draw = _Draw()
event = _EventModule()
time = _Time()
font = _FontModule()
mouse = _Mouse()
key = _Key()
image = _Image()
transform = _Transform()
sprite = _SpriteModule()
mixer = _Mixer()
joystick = _Unsupported("joystick")
