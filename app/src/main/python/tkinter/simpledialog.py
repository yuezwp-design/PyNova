"""tkinter.simpledialog 兼容层：窗口显示中弹输入覆盖层；
未显示时返回 None（与桌面取消一致）。"""
import tkinter as _tk


def askstring(title, prompt, initialvalue="", **kw):
    dlg = _tk._Dialog(_tk._default_root, str(title or "输入"),
                      str(prompt or ""), [], entry=True,
                      initial=str(initialvalue or ""))
    result = dlg.run(None)
    return result if result else None


def askinteger(title, prompt, initialvalue=None, **kw):
    result = askstring(title, prompt,
                       "" if initialvalue is None
                       else str(initialvalue))
    try:
        return int(result) if result is not None else None
    except ValueError:
        return None


def askfloat(title, prompt, initialvalue=None, **kw):
    result = askstring(title, prompt,
                       "" if initialvalue is None
                       else str(initialvalue))
    try:
        return float(result) if result is not None else None
    except ValueError:
        return None
