"""tkinter.font 兼容层：记录字体描述，渲染用系统字体近似。"""


class Font:
    def __init__(self, family=None, size=None, weight=None, **kw):
        self._family = family
        self._size = size or 12
        self._weight = weight

    def actual(self, option=None):
        data = {"family": self._family or "sans",
                "size": self._size, "weight": self._weight
                or "normal"}
        return data.get(option) if option else data

    def measure(self, text):
        return len(str(text)) * 8

    def metrics(self, option=None):
        return 16


def families():
    return ("sans",)


def names():
    return ()
