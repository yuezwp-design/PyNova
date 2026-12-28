"""pynova_auto: pyautogui 平替子集（无障碍服务真执行）。

先到系统设置→无障碍→已安装的应用→PyNova 自动操作 打开，
脚本才能 click/swipe/press/typewrite/screenshot 控制其他 App；
没开时调用明确报错，open_settings() 跳转设置页。
坐标为屏幕真实像素（size() 查分辨率）。
"""
import time

PAUSE = 0.0
FAILSAFE = True
_last_pos = (0, 0)

class AutoError(RuntimeError):
    pass

def _service():
    try:
        from java import jclass
        return jclass("com.yuez.yupy.AutoService")
    except Exception:
        raise AutoError("pynova_auto 只能在 PyNova 安卓环境里用")

def is_enabled():
    try:
        return bool(_service().isEnabled())
    except AutoError:
        return False

def _require():
    svc = _service()
    if not svc.isEnabled():
        raise AutoError(
            "自动操作未开启：系统设置→无障碍→已安装的应用→"
            "PyNova 自动操作 打开后重试（或调 open_settings()）")
    return svc

def open_settings():
    from java import jclass
    ctx = jclass("com.chaquo.python.Python").getPlatform() \
        .getApplication()
    intent = jclass("android.content.Intent")(
        "android.settings.ACCESSIBILITY_SETTINGS")
    intent.addFlags(0x10000000)  # FLAG_ACTIVITY_NEW_TASK
    ctx.startActivity(intent)

def size():
    """屏幕分辨率 (宽, 高) 像素。"""
    from java import jclass
    ctx = jclass("com.chaquo.python.Python").getPlatform() \
        .getApplication()
    metrics = ctx.getResources().getDisplayMetrics()
    return (int(metrics.widthPixels), int(metrics.heightPixels))

def position():
    return _last_pos

def moveTo(x, y, duration=0):
    global _last_pos
    _last_pos = (int(x), int(y))
    if duration:
        time.sleep(duration)

def click(x=None, y=None, clicks=1, interval=0.1, button="left"):
    global _last_pos
    svc = _require()
    if x is None:
        x, y = _last_pos
    _last_pos = (int(x), int(y))
    ms = 600 if button == "right" else 60
    for i in range(clicks):
        if not svc.click(float(x), float(y), ms):
            raise AutoError("点击手势被系统取消")
        if i + 1 < clicks:
            time.sleep(interval)
    if PAUSE:
        time.sleep(PAUSE)

def doubleClick(x=None, y=None):
    click(x, y, clicks=2)

def rightClick(x=None, y=None):
    click(x, y, button="right")

def dragTo(x, y, duration=0.5, button="left"):
    global _last_pos
    svc = _require()
    x1, y1 = _last_pos
    if not svc.swipe(float(x1), float(y1), float(x), float(y),
                     int(duration * 1000)):
        raise AutoError("滑动手势被系统取消")
    _last_pos = (int(x), int(y))

def swipe(x1, y1, x2, y2, duration=0.3):
    global _last_pos
    svc = _require()
    if not svc.swipe(float(x1), float(y1), float(x2), float(y2),
                     int(duration * 1000)):
        raise AutoError("滑动手势被系统取消")
    _last_pos = (int(x2), int(y2))

def scroll(clicks, x=None, y=None):
    """正数向上滚（内容下移），负数向下滚。"""
    w, h = size()
    cx = x if x is not None else w // 2
    cy = y if y is not None else h // 2
    dy = int(clicks) * 300
    swipe(cx, cy, cx, cy + dy, duration=0.3)

_GLOBAL_KEYS = {"back", "home", "recents", "notifications",
                "quicksettings", "esc", "escape"}

def press(key, presses=1, interval=0.1):
    svc = _require()
    key = str(key).lower()
    if key in ("esc", "escape"):
        key = "back"
    for i in range(presses):
        if key in _GLOBAL_KEYS:
            if not getattr(svc, "global")(key):
                raise AutoError("系统按键执行失败：" + key)
        elif key in ("enter", "return"):
            if not svc.setText("\n", True):
                raise AutoError(
                    "回车失败：当前没有可编辑的焦点输入框")
        elif key == "backspace":
            raise AutoError(
                "backspace 做不到（无障碍无删字动作）；"
                "改用 typewrite 覆盖或 set_text")
        else:
            raise AutoError(
                "press 不支持按键 %r；支持 back/home/recents/"
                "notifications/quicksettings/enter" % key)
        if i + 1 < presses:
            time.sleep(interval)

def typewrite(text, interval=0):
    """往焦点输入框追加文字（无障碍 SET_TEXT）。"""
    svc = _require()
    if not svc.setText(str(text), True):
        raise AutoError(
            "输入失败：先 click 点中输入框让它获得焦点再 typewrite")
    if interval:
        time.sleep(interval * len(str(text)))

write = typewrite

def set_text(text):
    """覆盖焦点输入框全部文字。"""
    svc = _require()
    if not svc.setText(str(text), False):
        raise AutoError("设置文字失败：没有焦点输入框")

def hotkey(*keys):
    svc = _require()
    combo = "+".join(str(k).lower() for k in keys)
    mapping = {"ctrl+c": "copy", "ctrl+v": "paste",
               "ctrl+x": "cut", "ctrl+a": "selectall"}
    if combo in mapping:
        if not svc.editAction(mapping[combo]):
            raise AutoError("编辑动作失败：" + combo)
        return
    raise AutoError(
        "hotkey 只支持 ctrl+c/v/x/a，收到：" + combo)

def screenshot(path=None):
    """截屏存 PNG（Android 11+），返回路径或 PIL Image。"""
    svc = _require()
    data = svc.screenshotPng()
    if data is None:
        raise AutoError(
            "截屏失败：需 Android 11 以上且无障碍服务正常运行")
    raw = bytes(b & 0xFF for b in data)
    if path:
        with open(path, "wb") as f:
            f.write(raw)
        return str(path)
    import io
    from PIL import Image
    return Image.open(io.BytesIO(raw))

def pixel(x, y):
    img = screenshot().convert("RGB")
    return img.getpixel((int(x), int(y)))

def locateOnScreen(image_path, confidence=0.9):
    """在当前屏幕找模板图，返回 (x, y, w, h) 或 None。
    纯 numpy 模板匹配（灰度归一化相关），大图较慢。"""
    import numpy as np
    from PIL import Image
    screen = np.asarray(screenshot().convert("L"), dtype=np.float64)
    tpl = np.asarray(Image.open(image_path).convert("L"),
                     dtype=np.float64)
    th, tw = tpl.shape
    if th > screen.shape[0] or tw > screen.shape[1]:
        return None
    tpl_c = tpl - tpl.mean()
    tpl_norm = np.sqrt((tpl_c ** 2).sum()) or 1.0
    best, best_xy = -1.0, None
    step = 4
    for y in range(0, screen.shape[0] - th + 1, step):
        for x in range(0, screen.shape[1] - tw + 1, step):
            patch = screen[y:y + th, x:x + tw]
            patch_c = patch - patch.mean()
            denom = np.sqrt((patch_c ** 2).sum()) or 1.0
            score = float((patch_c * tpl_c).sum()
                          / (denom * tpl_norm))
            if score > best:
                best, best_xy = score, (x, y)
    if best >= confidence and best_xy:
        return (best_xy[0], best_xy[1], tw, th)
    return None

def sleep(seconds):
    time.sleep(seconds)
