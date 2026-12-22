"""tkinter.filedialog 兼容层：窗口显示中列出当前目录文件供点选；
未显示时返回空字符串（与桌面取消选择一致，不冒充系统文件框）。"""
import os

import tkinter as _tk


def askopenfilename(title=None, initialdir=None, filetypes=None,
                    **kw):
    root = _tk._default_root
    base = initialdir or os.getcwd()
    try:
        names = sorted(n for n in os.listdir(base)
                       if os.path.isfile(os.path.join(base, n)))[:8]
    except OSError:
        names = []
    if not names:
        print("[tkinter 兼容层] 当前目录没有可选文件")
        return ""
    dlg = _tk._Dialog(root, str(title or "打开文件"),
                      "选择一个文件（当前目录）", names + ["取消"])
    result = dlg.run("")
    if not result or result == "取消":
        return ""
    return os.path.join(base, result)


def askopenfilenames(title=None, **kw):
    one = askopenfilename(title=title, **kw)
    return (one,) if one else ()


def asksaveasfilename(title=None, initialfile=None, **kw):
    root = _tk._default_root
    dlg = _tk._Dialog(root, str(title or "保存文件"),
                      "输入文件名", [], entry=True,
                      initial=str(initialfile or ""))
    result = dlg.run("")
    return os.path.join(os.getcwd(), result) if result else ""


def askdirectory(title=None, initialdir=None, **kw):
    return initialdir or os.getcwd()
