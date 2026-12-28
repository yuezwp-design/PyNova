"""pynova_browser: playwright sync API 风格的安卓 WebView 浏览器。

playwright 原版要带完整 Chromium + Node 驱动，没有安卓版，手机跑不了。
本模块用系统 WebView 实现同名同习惯的 sync API：

    from pynova_browser import sync_playwright
    with sync_playwright() as p:
        browser = p.chromium.launch()
        context = browser.new_context(profile="配置名")  # 指纹配置
        page = context.new_page()
        page.goto("https://example.com")
        print(page.title(), page.inner_text("body"))
        page.screenshot(path="/sdcard/shot.png")
        browser.close()

也能简写：from pynova_browser import Browser / fetch_rendered

做不到的（明确报错，不假装）：真 Chromium 内核、TLS/IP 指纹、
多进程隔离、CDP 协议、视频录制、trace。
"""
import json
import time

try:
    from java import jclass
    _Bridge = jclass("com.yuez.yupy.BrowserBridge")
except Exception:  # 桌面调试
    _Bridge = None


class Error(Exception):
    pass


class TimeoutError(Error):
    pass


def _call(fn, *args):
    if _Bridge is None:
        raise Error("pynova_browser 只能在 PyNova 里用")
    raw = getattr(_Bridge, fn)(*args)
    if isinstance(raw, str) and raw.startswith("{"):
        data = json.loads(raw)
        if data.get("error"):
            raise Error(data["error"])
        return data
    return raw


def _q(s):
    return json.dumps(str(s), ensure_ascii=False)


class Locator:
    def __init__(self, page, selector):
        self.page = page
        self.selector = selector

    def _js(self, expr):
        if getattr(self, "_text", None) is not None:
            return self.page.evaluate(
                "(()=>{var t=%s;var els=[...document.querySelectorAll('*')]"
                ".filter(e=>e.children.length===0&&e.textContent.includes(t));"
                "var el=els[0]; if(!el) throw new Error('找不到文字: '+t);"
                "return (%s);})()" % (_q(self._text), expr))
        return self.page.evaluate(
            "(()=>{var els=document.querySelectorAll(%s);"
            "var el=els[0]; if(!el) throw new Error('元素不存在: '+%s);"
            "return (%s);})()" % (_q(self.selector), _q(self.selector), expr))

    def click(self, timeout=30000):
        self.wait_for(timeout=timeout)
        gen, url_before = self.page._arm_nav_watch()
        self._js("el.click(), true")
        # Playwright click waits for a navigation the click
        # triggers (e.g. login form POST -> 302 -> /home);
        # without this page.url still showed /login right
        # after click (batch8/vc353 finding).
        self.page._wait_navigation_after(gen, timeout, url_before)

    def fill(self, value, timeout=30000):
        self.wait_for(timeout=timeout)
        self._js("el.focus(), el.value=%s,"
                 "el.dispatchEvent(new Event('input',{bubbles:true})),"
                 "el.dispatchEvent(new Event('change',{bubbles:true})), true"
                 % _q(value))

    def type(self, value, **kw):
        return self.fill(value, **kw)

    def inner_text(self, timeout=30000):
        self.wait_for(timeout=timeout)
        return self._js("el.innerText")

    def text_content(self, timeout=30000):
        self.wait_for(timeout=timeout)
        return self._js("el.textContent")

    def get_attribute(self, name):
        return self._js("el.getAttribute(%s)" % _q(name))

    def count(self):
        if getattr(self, "_text", None) is not None:
            return self.page.evaluate(
                "[...document.querySelectorAll('*')].filter(e=>"
                "e.children.length===0&&e.textContent.includes(%s)).length"
                % _q(self._text))
        return self.page.evaluate(
            "document.querySelectorAll(%s).length" % _q(self.selector))

    def is_visible(self):
        return bool(self.page.evaluate(
            "(()=>{var el=document.querySelector(%s);"
            "return !!el && el.offsetParent!==null;})()" % _q(self.selector)))

    def wait_for(self, timeout=30000, **kw):
        if getattr(self, "_text", None) is not None:
            deadline = time.time() + timeout / 1000.0
            while time.time() < deadline:
                if self.count():
                    return
                time.sleep(0.2)
            raise TimeoutError("等不到文字: %s" % self._text)
        self.page.wait_for_selector(self.selector, timeout=timeout)

    def bounding_box(self, timeout=30000):
        """playwright 同名：元素在视口中的 {x,y,width,height}
        （CSS 像素）；元素不存在返回 None。"""
        try:
            self.wait_for(timeout=timeout)
        except Exception:
            return None
        box = self._js(
            "(()=>{var r=el.getBoundingClientRect();"
            "return {x:r.x,y:r.y,width:r.width,height:r.height};})()")
        return box

    def scroll_into_view_if_needed(self, timeout=30000):
        self.wait_for(timeout=timeout)
        self._js("el.scrollIntoView({block:'center'}), true")

    def hover(self, timeout=30000):
        self.scroll_into_view_if_needed(timeout=timeout)
        box = self.bounding_box(timeout=timeout)
        if box:
            self.page.mouse.move(box["x"] + box["width"] / 2,
                                 box["y"] + box["height"] / 2)

    @property
    def first(self):
        return self


class _Mouse:
    """page.mouse：CSS 像素坐标真触摸点击（换算 devicePixelRatio
    后 dispatchTouchEvent 到 WebView）。"""
    def __init__(self, page):
        self._page = page

    def _scale(self):
        # CSS px -> WebView device px. devicePixelRatio is
        # wrong here: headless WebView is 1080px wide with a
        # 980 CSS viewport (scale ~1.10, dpr=4), so dpr
        # conversion clicks far off target (vc346 device).
        try:
            size = _call("pageSize", self._page._id)
            inner_w = float(self._page.evaluate("window.innerWidth") or 0)
            inner_h = float(self._page.evaluate("window.innerHeight") or 0)
            if size.get("width") and inner_w:
                return (size["width"] / inner_w,
                        size["height"] / inner_h if inner_h else size["width"] / inner_w)
        except Exception:
            pass
        try:
            dpr = float(self._page.evaluate("window.devicePixelRatio") or 1)
        except Exception:
            dpr = 1.0
        return (dpr, dpr)

    def click(self, x, y, timeout=30000, **kw):
        sx, sy = self._scale()
        gen, url_before = self._page._arm_nav_watch()
        _call("clickAt", self._page._id, float(x) * sx, float(y) * sy)
        time.sleep(0.15)
        self._page._pump()
        self._page._wait_navigation_after(gen, timeout, url_before)

    def dblclick(self, x, y, **kw):
        self.click(x, y)
        self.click(x, y)

    def move(self, x, y, **kw):
        self._page.evaluate(
            "document.elementFromPoint(%f,%f)?.dispatchEvent("
            "new MouseEvent('mousemove',{clientX:%f,clientY:%f,"
            "bubbles:true})), true" % (x, y, x, y))

    def wheel(self, delta_x=0, delta_y=0):
        self._page.scroll(int(delta_x), int(delta_y))


class _RouteRequest:
    def __init__(self, data):
        self.url = data.get("url", "")
        self.method = data.get("method", "GET")
        self.headers = data.get("headers", {}) or {}


class _Route:
    """route 回调里的 route 对象：fulfill/abort/continue_ 三选一，
    都不调默认 continue_。"""
    def __init__(self, page, req_id, request):
        self._page = page
        self._req_id = req_id
        self.request = request
        self._decided = False

    def _decide(self, decision):
        if self._decided:
            return
        self._decided = True
        _call("submitRouteDecision", self._req_id,
              json.dumps(decision, ensure_ascii=False))

    def fulfill(self, status=200, body="", content_type="text/html",
                headers=None, **kw):
        if isinstance(body, (dict, list)):
            body = json.dumps(body, ensure_ascii=False)
            if content_type == "text/html":
                content_type = "application/json"
        self._decide({"action": "fulfill", "status": int(status),
                      "body": str(body), "content_type": content_type,
                      "headers": headers or {}})

    def abort(self, **kw):
        self._decide({"action": "abort"})

    def continue_(self, **kw):
        self._decide({"action": "continue"})


class Page:
    def __init__(self, context, page_id):
        self.context = context
        self._id = page_id
        self._closed = False
        self._handlers = {}
        self._route_handlers = {}
        self._seen_route_reqs = set()
        self.mouse = _Mouse(self)

    # --- events (playwright page.on) ---
    def on(self, event, handler):
        self._handlers.setdefault(event, []).append(handler)
        if event in ("response", "requestfailed"):
            _call("setCaptureResponses", self._id, True)
        return handler

    def once(self, event, handler):
        def wrapper(*args):
            self.remove_listener(event, wrapper)
            handler(*args)
        return self.on(event, wrapper)

    def remove_listener(self, event, handler):
        lst = self._handlers.get(event, [])
        if handler in lst:
            lst.remove(handler)

    def _pump(self):
        """把 Java 侧排队的 response 事件分发给 handler，并处理
        等待中的 route 回调请求。goto/wait 期间自动调用。"""
        try:
            raw = _Bridge.pollRouteRequests(self._id) if _Bridge else "[]"
            for item in json.loads(raw or "[]"):
                if item.get("id") in self._seen_route_reqs:
                    continue
                self._seen_route_reqs.add(item.get("id"))
                self._dispatch_route(item)
        except Exception:
            pass
        try:
            raw = _Bridge.pollEvents(self._id) if _Bridge else "[]"
            for ev in json.loads(raw or "[]"):
                if ev.get("type") == "response":
                    resp = Response(ev.get("url", ""), ev.get("status", 0),
                                    method=ev.get("method", "GET"))
                    for h in list(self._handlers.get("response", [])):
                        try:
                            h(resp)
                        except Exception:
                            pass
                    if ev.get("status", 0) == 0:
                        for h in list(self._handlers.get(
                                "requestfailed", [])):
                            try:
                                h(resp)
                            except Exception:
                                pass
        except Exception:
            pass

    def _dispatch_route(self, item):
        request = _RouteRequest(item)
        route = _Route(self, item.get("id", ""), request)
        for pattern, handler in list(self._route_handlers.items()):
            core = pattern.replace("**/", "").replace("**", "") \
                .replace("*", "")
            if not core or core in request.url:
                try:
                    handler(route, request)
                except TypeError:
                    handler(route)
                except Exception:
                    pass
                break
        if not route._decided:
            route.continue_()

    # --- navigation ---
    def goto(self, url, timeout=30000, wait_until=None):
        # Async start + pump loop so page.on('response') handlers
        # and route callbacks run on this Python thread while the
        # page loads (the intercept thread waits for decisions).
        _call("startGoto", self._id, str(url))
        deadline = time.time() + timeout / 1000.0
        while time.time() < deadline:
            self._pump()
            state = _call("gotoState", self._id)
            if state.get("done"):
                self._pump()
                if not state.get("ok"):
                    raise TimeoutError("打开失败 %s: %s"
                                       % (url, state.get("error")))
                return Response(state.get("url", url),
                                state.get("status") or 200)
            time.sleep(0.05)
        self._pump()
        raise TimeoutError("打开失败 %s: timeout" % url)

    def reload(self, timeout=30000):
        _call("reload", self._id)
        time.sleep(0.5)

    def go_back(self):
        _call("goBack", self._id)

    def go_forward(self):
        _call("goForward", self._id)

    def set_content(self, html):
        _call("setContent", self._id, str(html))

    def _info(self):
        return _call("pageInfo", self._id)

    def _nav_gen(self):
        try:
            return int(self._info().get("navGen", 0))
        except Exception:
            return 0

    def _arm_nav_watch(self):
        """click 前装 JS 钩子：表单 submit / 链接点击 /
        beforeunload 一发生就置标志。POST 跳转在 WebView 里
        onPageStarted 出现得很晚（实测 POST 后约 1.5 秒才
        开始加载 /home），只看 Java 侧信号会误判没跳转。"""
        info = self._info()
        try:
            self.evaluate(
                "(()=>{window.__pnNav=0;"
                "addEventListener('beforeunload',"
                "()=>{window.__pnNav=1},{once:true});"
                "document.addEventListener('submit',"
                "()=>{window.__pnNav=1},true);"
                "document.addEventListener('click',e=>{"
                "var a=e.target.closest&&e.target.closest('a[href]');"
                "if(a&&!/^(javascript:|#)/.test(a.getAttribute('href')))"
                "window.__pnNav=1;},true);"
                "return true})()")
        except Exception:
            pass
        return int(info.get("navGen", 0)), info.get("url", "")

    def _wait_navigation_after(self, gen_before, timeout=30000,
                               url_before=""):
        """click 后等它触发的跳转完成（playwright 同款语义）。
        先给 1.2 秒宽限看有没有开始跳转（JS 钩子/onPageStarted/
        pushState）；没跳转的普通按钮只多等这段宽限。开始了
        就等新页面 loading 结束，最长 timeout；只有 JS 钩子
        响、5 秒内 Java 侧毫无动静（多半 submit 被页面 JS
        拦下）则放弃等待，不卡满 timeout。"""
        start = time.time()
        deadline = start + max(0, timeout) / 1000.0
        grace_end = min(deadline, start + 1.2)
        started = False
        while time.time() < grace_end:
            self._pump()
            info = self._info()
            if (info.get("loading")
                    or int(info.get("navGen", 0)) != gen_before
                    or (url_before and info.get("url") != url_before)):
                started = True
                break
            try:
                if self.evaluate("window.__pnNav||0"):
                    started = True
                    break
            except Exception:
                started = True  # 页面正在卸载，evaluate 已失效
                break
            time.sleep(0.05)
        if not started:
            return
        flag_only_deadline = min(deadline, start + 5.0)
        while time.time() < deadline:
            self._pump()
            info = self._info()
            moved = (int(info.get("navGen", 0)) != gen_before
                     or (url_before and info.get("url") != url_before))
            if moved and not info.get("loading"):
                self._pump()
                return
            if not moved and time.time() > flag_only_deadline:
                return
            time.sleep(0.05)

    def wait_for_url(self, url, timeout=30000):
        """playwright 同名：等 page.url 变成/包含目标。
        url 可以是子串、完整地址，或 lambda u: ...。"""
        deadline = time.time() + timeout / 1000.0
        while time.time() < deadline:
            self._pump()
            cur = self.url
            ok = url(cur) if callable(url) else (str(url) in cur)
            if ok:
                return cur
            time.sleep(0.1)
        raise TimeoutError("等不到 URL %r，现在是 %r" % (url, self.url))

    @property
    def url(self):
        # Java 侧取 WebView.getUrl() 实时值：POST 重定向和
        # SPA pushState 后的地址都能反映（vc354 修）。
        return self._info().get("url", "")

    def title(self):
        try:
            return self.evaluate("document.title") or ""
        except Exception:
            return _call("pageInfo", self._id).get("title", "")

    def content(self):
        return self.evaluate("document.documentElement.outerHTML")

    # --- evaluate / waiting ---
    def evaluate(self, expression, arg=None):
        js = str(expression)
        if arg is not None:
            js = "(%s)(%s)" % (js, json.dumps(arg, ensure_ascii=False))
        data = _call("evaluate", self._id, js, 30000)
        if not data.get("ok"):
            raise Error("evaluate 失败: %s" % data.get("error"))
        return data.get("value")

    def wait_for_selector(self, selector, timeout=30000, state=None):
        deadline = time.time() + timeout / 1000.0
        while time.time() < deadline:
            found = self.evaluate(
                "!!document.querySelector(%s)" % _q(selector))
            if found:
                return Locator(self, selector)
            time.sleep(0.2)
        raise TimeoutError("等不到元素: %s" % selector)

    def wait_for_timeout(self, timeout):
        deadline = time.time() + timeout / 1000.0
        while time.time() < deadline:
            self._pump()
            time.sleep(min(0.05, max(0, deadline - time.time())))
        self._pump()

    def wait_for_load_state(self, state="load", timeout=30000):
        deadline = time.time() + timeout / 1000.0
        while time.time() < deadline:
            if self.evaluate("document.readyState") in ("interactive", "complete"):
                return
            time.sleep(0.2)
        raise TimeoutError("页面加载超时")

    # --- locator shortcuts (playwright style) ---
    def locator(self, selector):
        return Locator(self, selector)

    def click(self, selector, timeout=30000):
        Locator(self, selector).click(timeout=timeout)

    def fill(self, selector, value, timeout=30000):
        Locator(self, selector).fill(value, timeout=timeout)

    def type(self, selector, value, **kw):
        Locator(self, selector).fill(value)

    def inner_text(self, selector, timeout=30000):
        return Locator(self, selector).inner_text(timeout=timeout)

    def text_content(self, selector, timeout=30000):
        return Locator(self, selector).text_content(timeout=timeout)

    def get_by_text(self, text):
        sel = "body"
        loc = Locator(self, sel)
        loc._text = text
        return loc

    # --- input helpers ---
    def scroll(self, x=0, y=800):
        self.evaluate("window.scrollBy(%d,%d), true" % (int(x), int(y)))

    def keyboard_press(self, key):
        self.evaluate(
            "document.activeElement.dispatchEvent(new KeyboardEvent("
            "'keydown',{key:%s,bubbles:true})), true" % _q(key))

    # --- route / download / media ---
    def route(self, pattern, handler=None, body=None, status=200,
              content_type="text/html", abort=False):
        """playwright 同名拦截。handler(route, request) 回调里可
        route.fulfill(status, body)/route.abort()/route.continue_()；
        也支持声明式 body=... / abort=True。回调在 goto/wait 的
        pump 循环里于 Python 线程执行。"""
        if handler is not None:
            route_id = "r%d" % (len(self._route_handlers) + 1)
            self._route_handlers[str(pattern)] = handler
            _call("addCallbackRoute", self._id, str(pattern), route_id)
            return
        _call("addRoute", self._id, str(pattern),
              "abort" if abort else "fulfill",
              "" if body is None else str(body), content_type, int(status))

    def unroute(self, pattern=None, handler=None):
        if pattern is not None:
            self._route_handlers.pop(str(pattern), None)
        if not self._route_handlers:
            _call("clearCallbackRoutes", self._id)

    def unroute_all(self):
        self._route_handlers.clear()
        _call("clearCallbackRoutes", self._id)
        _call("clearRoutes", self._id)

    def screenshot(self, path=None, full_page=False, **kw):
        if not path:
            raise Error("screenshot 需要 path= 保存路径")
        _call("screenshot", self._id, str(path), bool(full_page))
        return path

    def pdf(self, path=None, **kw):
        if not path:
            raise Error("pdf 需要 path= 保存路径")
        _call("pdf", self._id, str(path))
        return path

    def expect_download(self, timeout=30000):
        raise Error("expect_download 做不到；下载会自动存到 context "
                    "的 download_dir，用 page.last_download() 取路径")

    def last_download(self):
        return _call("lastDownload", self._id).get("path", "")

    def close(self):
        if not self._closed:
            _call("closePage", self._id)
            self._closed = True
            if self in self.context._pages:
                self.context._pages.remove(self)


class Response:
    def __init__(self, url, status, method="GET", headers=None,
                 body_text=None):
        self.url = url
        self.status = status
        self.ok = 200 <= status < 300
        self.headers = headers or {}
        self._method = method
        self._body = body_text

    @property
    def request(self):
        return _RouteRequest({"url": self.url, "method": self._method,
                              "headers": {}})

    def text(self):
        if self._body is None:
            raise Error("页面 response 事件不带响应体；"
                        "要拿内容用 context.request.get(url).text()")
        return self._body

    def json(self):
        return json.loads(self.text())

    def body(self):
        return self.text().encode("utf-8")


class APIRequestContext:
    """context.request：带 WebView cookies 的 HTTP 请求
    （playwright APIRequestContext 同名子集）。"""
    def __init__(self, context):
        self._context = context

    def fetch(self, url, method="GET", headers=None, data=None,
              timeout=30000, **kw):
        body = ""
        hdrs = dict(headers or {})
        if data is not None:
            if isinstance(data, (dict, list)):
                body = json.dumps(data, ensure_ascii=False)
                hdrs.setdefault("Content-Type", "application/json")
            else:
                body = str(data)
        result = _call("apiRequest", self._context._id, method,
                       str(url), json.dumps(hdrs, ensure_ascii=False),
                       body, int(timeout))
        return Response(result.get("url", url), result.get("status", 0),
                        method=method, headers=result.get("headers", {}),
                        body_text=result.get("body", ""))

    def get(self, url, **kw):
        return self.fetch(url, method="GET", **kw)

    def post(self, url, **kw):
        return self.fetch(url, method="POST", **kw)

    def put(self, url, **kw):
        return self.fetch(url, method="PUT", **kw)

    def delete(self, url, **kw):
        return self.fetch(url, method="DELETE", **kw)

    def head(self, url, **kw):
        return self.fetch(url, method="HEAD", **kw)


class BrowserContext:
    def __init__(self, browser, ctx_id, profile=None):
        self.browser = browser
        self._id = ctx_id
        self.profile = profile
        self._pages = []

    @property
    def request(self):
        return APIRequestContext(self)

    def new_page(self):
        data = _call("newPage", self._id)
        page = Page(self, data["id"])
        self._pages.append(page)
        return page

    @property
    def pages(self):
        return list(self._pages)

    def cookies(self, urls=None):
        return self.storage_state().get("cookies", [])

    def add_cookies(self, cookies):
        state = {"cookies": cookies}
        # 复用 storage_state 恢复通道：新建 context 时注入，
        # 运行中通过 JS 写 document.cookie（非 HttpOnly）
        for c in cookies:
            for page in self._pages:
                try:
                    page.evaluate(
                        "document.cookie=%s, true" % _q(
                            "%s=%s; path=/" % (c["name"], c["value"])))
                except Exception:
                    pass
        return state

    def storage_state(self, path=None):
        state = _call("storageState", self._id)
        if path:
            with open(path, "w", encoding="utf-8") as f:
                json.dump(state, f, ensure_ascii=False)
        return state

    def set_default_timeout(self, timeout):
        self._timeout = timeout

    def close(self):
        if getattr(self, "_closed", False):
            return
        self._closed = True
        _call("closeContext", self._id)
        self._pages = []


class Browser:
    """简写入口，也兼容 playwright 的 browser 对象。"""
    def __init__(self, **kw):
        self._contexts = []

    def new_context(self, profile=None, user_agent=None, viewport=None,
                    storage_state=None, download_dir=None,
                    locale=None, timezone_id=None, proxy=None, **kw):
        opts = {}
        if profile:
            opts["profile"] = profile
        if user_agent:
            opts["user_agent"] = user_agent
        if viewport:
            opts["viewport"] = viewport
        if isinstance(storage_state, str):
            with open(storage_state, encoding="utf-8") as f:
                storage_state = json.load(f)
        if storage_state:
            opts["storage_state"] = storage_state
        if locale or timezone_id or proxy:
            fp = {}
            if locale:
                fp["language"] = locale
            if timezone_id:
                fp["timezone"] = timezone_id
            if proxy:
                fp["proxy"] = proxy.get("server", "") if isinstance(proxy, dict) else str(proxy)
            opts["fingerprint"] = fp
        data = _call("createContext", json.dumps(opts, ensure_ascii=False))
        ctx = BrowserContext(self, data["id"], data.get("profile"))
        if download_dir:
            _call("setDownloadDir", ctx._id, str(download_dir))
        self._contexts.append(ctx)
        return ctx

    def new_page(self, **kw):
        return self.new_context(**kw).new_page()

    @property
    def contexts(self):
        return list(self._contexts)

    def close(self):
        for ctx in self._contexts:
            try:
                ctx.close()
            except Exception:
                pass
        self._contexts = []


class _Chromium:
    def launch(self, headless=True, **kw):
        if not headless:
            raise Error("有头模式请用抽屉「浏览器」打开配置；"
                        "Python 里固定无头 WebView")
        return Browser()

    def launch_persistent_context(self, user_data_dir, profile=None, **kw):
        browser = Browser()
        return browser.new_context(profile=profile, **kw)


class _Playwright:
    def __init__(self):
        self.chromium = _Chromium()
        self.firefox = _Unsupported("firefox")
        self.webkit = _Unsupported("webkit")

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


class _Unsupported:
    def __init__(self, name):
        self.name = name

    def launch(self, **kw):
        raise Error("%s 内核安卓没有，只有 chromium(WebView) 等价" % self.name)


def sync_playwright():
    return _Playwright()


def list_profiles():
    if _Bridge is None:
        raise Error("pynova_browser 只能在 PyNova 里用")
    return json.loads(_Bridge.listProfiles())


def fetch_rendered(url, wait=None, timeout=30000, profile=None):
    with sync_playwright() as p:
        browser = p.chromium.launch()
        page = browser.new_context(profile=profile).new_page()
        page.goto(url, timeout=timeout)
        if wait:
            page.wait_for_selector(wait, timeout=timeout)
        html = page.content()
        browser.close()
        return html
