"""Minimal turtle for PyNova: Chaquopy stdlib has no tkinter, so
the real turtle cannot exist. This records the same drawing
commands and renders them with PIL to a PNG on done()/mainloop(),
printing the path so the console image preview fires. Textbook
turtle code (forward/right/circle/fill) runs unchanged."""
import math
import os
import time

_COLORS = {
    "black": (0, 0, 0), "white": (255, 255, 255),
    "red": (255, 0, 0), "green": (0, 160, 0), "blue": (0, 0, 255),
    "yellow": (255, 220, 0), "orange": (255, 140, 0),
    "purple": (150, 0, 200), "pink": (255, 150, 180),
    "brown": (150, 90, 40), "gray": (140, 140, 140),
    "grey": (140, 140, 140), "cyan": (0, 200, 220),
    "magenta": (230, 0, 180), "gold": (220, 180, 40),
    "lime": (120, 220, 0), "navy": (0, 0, 140),
    "teal": (0, 150, 150), "violet": (160, 120, 230),
    "skyblue": (120, 200, 240), "lightgreen": (170, 240, 170),
    "darkgreen": (0, 110, 0), "crimson": (220, 20, 60),
}


def _rgb(color):
    if isinstance(color, (tuple, list)) and len(color) >= 3:
        vals = [float(c) for c in color[:3]]
        if max(vals) <= 1.0:
            vals = [v * 255 for v in vals]
        return tuple(max(0, min(255, int(v))) for v in vals)
    name = str(color).strip().lower().replace(" ", "")
    if name in _COLORS:
        return _COLORS[name]
    if name.startswith("#") and len(name) == 7:
        try:
            return tuple(int(name[i:i + 2], 16) for i in (1, 3, 5))
        except ValueError:
            pass
    return (0, 0, 0)


class _Canvas:
    def __init__(self):
        self.ops = []          # (kind, data, color, width)
        self.bg = (255, 255, 255)
        self.title = "turtle"

    def render(self, path):
        from PIL import Image, ImageDraw
        pts = []
        for kind, data, _c, _w in self.ops:
            if kind in ("line", "poly"):
                pts.extend(data)
            elif kind == "dot":
                pts.append(data[0])
            elif kind == "text":
                pts.append(data[0])
        if pts:
            xs = [p[0] for p in pts]
            ys = [p[1] for p in pts]
            minx, maxx = min(xs), max(xs)
            miny, maxy = min(ys), max(ys)
        else:
            minx = miny = -100
            maxx = maxy = 100
        pad = 30
        w = max(200, int(maxx - minx) + pad * 2)
        h = max(200, int(maxy - miny) + pad * 2)
        scale = min(1.0, 1600 / max(w, h))
        img = Image.new("RGB", (int(w * scale), int(h * scale)), self.bg)
        draw = ImageDraw.Draw(img)

        def tx(p):
            return ((p[0] - minx + pad) * scale,
                    (maxy - p[1] + pad) * scale)

        for kind, data, color, width in self.ops:
            if kind == "line":
                draw.line([tx(data[0]), tx(data[1])], fill=color,
                          width=max(1, int(width * scale)))
            elif kind == "poly":
                draw.polygon([tx(p) for p in data], fill=color)
            elif kind == "dot":
                cx, cy = tx(data[0])
                r = max(2, data[1] * scale / 2)
                draw.ellipse([cx - r, cy - r, cx + r, cy + r],
                             fill=color)
            elif kind == "text":
                draw.text(tx(data[0]), data[1], fill=color)
        img.save(path)
        return path


_canvas = _Canvas()


class Turtle:
    def __init__(self, shape=None, undobuffersize=1000, visible=True):
        self._x = 0.0
        self._y = 0.0
        self._heading = 0.0
        self._pen = True
        self._color = (0, 0, 0)
        self._fill = (0, 0, 0)
        self._width = 1
        self._filling = None
        self._visible = visible

    # movement
    def forward(self, distance):
        rad = math.radians(self._heading)
        self.goto(self._x + distance * math.cos(rad),
                  self._y + distance * math.sin(rad))
    fd = forward

    def back(self, distance):
        self.forward(-distance)
    bk = backward = back

    def right(self, angle):
        self._heading -= angle
    rt = right

    def left(self, angle):
        self._heading += angle
    lt = left

    def goto(self, x, y=None):
        if y is None:
            x, y = x
        old = (self._x, self._y)
        self._x, self._y = float(x), float(y)
        if self._filling is not None:
            self._filling.append((self._x, self._y))
        if self._pen:
            _canvas.ops.append(("line", [old, (self._x, self._y)],
                                self._color, self._width))
    setpos = setposition = goto

    def setx(self, x):
        self.goto(x, self._y)

    def sety(self, y):
        self.goto(self._x, y)

    def home(self):
        self.goto(0, 0)
        self._heading = 0.0

    def circle(self, radius, extent=360, steps=None):
        if steps is None:
            steps = max(12, int(abs(extent) / 6))
        # Center is radius to the left of heading (right if r<0).
        direction = 1 if radius >= 0 else -1
        rad = math.radians(self._heading + 90 * direction)
        cx = self._x + abs(radius) * math.cos(rad)
        cy = self._y + abs(radius) * math.sin(rad)
        start = math.degrees(math.atan2(self._y - cy, self._x - cx))
        sweep = extent * direction
        for i in range(1, steps + 1):
            ang = math.radians(start + sweep * i / steps)
            self.goto(cx + abs(radius) * math.cos(ang),
                      cy + abs(radius) * math.sin(ang))
        self._heading += sweep

    def dot(self, size=None, color=None):
        _canvas.ops.append(("dot", [(self._x, self._y), size or 6],
                            _rgb(color) if color else self._color, 1))

    def write(self, arg, move=False, align="left", font=None):
        _canvas.ops.append(("text", [(self._x, self._y), str(arg)],
                            self._color, 1))

    # pen / color
    def penup(self):
        self._pen = False
    pu = up = penup

    def pendown(self):
        self._pen = True
    pd = down = pendown

    def isdown(self):
        return self._pen

    def pensize(self, width=None):
        if width is None:
            return self._width
        self._width = width
    width = pensize

    def pencolor(self, *args):
        if not args:
            return self._color
        self._color = _rgb(args[0] if len(args) == 1 else args)

    def fillcolor(self, *args):
        if not args:
            return self._fill
        self._fill = _rgb(args[0] if len(args) == 1 else args)

    def color(self, *args):
        if not args:
            return self._color, self._fill
        if len(args) == 1:
            self._color = self._fill = _rgb(args[0])
        else:
            self._color = _rgb(args[0])
            self._fill = _rgb(args[1])

    def begin_fill(self):
        self._filling = [(self._x, self._y)]

    def end_fill(self):
        if self._filling and len(self._filling) > 2:
            _canvas.ops.insert(
                max(0, len(_canvas.ops) - len(self._filling)),
                ("poly", list(self._filling), self._fill, 1))
        self._filling = None

    def filling(self):
        return self._filling is not None

    # state
    def position(self):
        return (self._x, self._y)
    pos = position

    def xcor(self):
        return self._x

    def ycor(self):
        return self._y

    def heading(self):
        return self._heading % 360

    def setheading(self, angle):
        self._heading = float(angle)
    seth = setheading

    def distance(self, x, y=None):
        if y is None:
            x, y = x
        return math.hypot(x - self._x, y - self._y)

    def speed(self, *args):
        return 0

    def hideturtle(self):
        self._visible = False
    ht = hideturtle

    def showturtle(self):
        self._visible = True
    st = showturtle

    def isvisible(self):
        return self._visible

    def shape(self, *args):
        return "classic"

    def clear(self):
        _canvas.ops.clear()

    def reset(self):
        self.clear()
        self._x = self._y = self._heading = 0.0
        self._pen = True


class Screen:
    def bgcolor(self, *args):
        if args:
            _canvas.bg = _rgb(args[0])
        return _canvas.bg

    def title(self, text=None):
        if text is not None:
            _canvas.title = str(text)
        return _canvas.title

    def setup(self, *args, **kwargs):
        pass

    def tracer(self, *args, **kwargs):
        pass

    def update(self):
        pass

    def mainloop(self):
        done()

    def exitonclick(self):
        done()

    def bye(self):
        done()


_default = Turtle()
_screen = Screen()


def done():
    name = "turtle-%d.png" % int(time.time() * 1000)
    try:
        _canvas.render(os.path.join(os.getcwd(), name))
        print("[图形已保存为 %s]" % name)
    except Exception as e:
        print("[turtle 渲染失败：%s]" % e)


mainloop = done
exitonclick = done
bye = done


def bgcolor(*args):
    return _screen.bgcolor(*args)


def title(text=None):
    return _screen.title(text)


def setup(*args, **kwargs):
    pass


def tracer(*args, **kwargs):
    pass


def update():
    pass


def getscreen():
    return _screen


def getturtle():
    return _default


for _name in ("forward", "fd", "back", "bk", "backward", "right",
              "rt", "left", "lt", "goto", "setpos", "setposition",
              "setx", "sety", "home", "circle", "dot", "write",
              "penup", "pu", "up", "pendown", "pd", "down",
              "isdown", "pensize", "width", "pencolor", "fillcolor",
              "color", "begin_fill", "end_fill", "filling",
              "position", "pos", "xcor", "ycor", "heading",
              "setheading", "seth", "distance", "speed",
              "hideturtle", "ht", "showturtle", "st", "isvisible",
              "shape", "clear", "reset"):
    globals()[_name] = getattr(_default, _name)
