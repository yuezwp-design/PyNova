"""tkinter.messagebox 兼容层：窗口显示中弹覆盖层对话框并等待
点按；窗口未显示时打印到控制台并返回默认值（不冒充已弹窗）。"""
import tkinter as _tk


def _ask(title, message, options, default):
    root = _tk._default_root
    dlg = _tk._Dialog(root, str(title or "提示"),
                      str(message or ""), options)
    return dlg.run(default)


def showinfo(title=None, message=None, **kw):
    return _ask(title, message, ["确定"], "ok")


def showwarning(title=None, message=None, **kw):
    return _ask(title, message, ["确定"], "ok")


def showerror(title=None, message=None, **kw):
    return _ask(title, message, ["确定"], "ok")


def askyesno(title=None, message=None, **kw):
    result = _ask(title, message, ["是", "否"], "是")
    return result == "是"


def askokcancel(title=None, message=None, **kw):
    return _ask(title, message, ["确定", "取消"], "确定") == "确定"


def askretrycancel(title=None, message=None, **kw):
    return _ask(title, message, ["重试", "取消"], "重试") == "重试"


def askyesnocancel(title=None, message=None, **kw):
    result = _ask(title, message, ["是", "否", "取消"], "是")
    return {"是": True, "否": False}.get(result)
