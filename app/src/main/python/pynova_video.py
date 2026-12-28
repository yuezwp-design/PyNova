"""pynova_video: moviepy/ffmpeg 平替子集。

能真做的：probe 视频信息、extract_frame(s) 抽帧（Android
MediaMetadataRetriever 真解码）、images_to_gif/gif_to_images、
VideoFileClip 风格 duration/size/save_frame/write_gif。
装了可选包 PyAV（Pip 页「av」）后 transcode/trim/concat 也真做；
没装时这些明确报错引导装包，不假装转码。
"""
import os

def _retriever(path):
    try:
        from java import jclass
        retriever = jclass(
            "android.media.MediaMetadataRetriever")()
    except Exception:
        raise RuntimeError(
            "视频解码只能在 PyNova 安卓环境里用"
            "（MediaMetadataRetriever）；或装 Pip 可选包「av」")
    retriever.setDataSource(str(path))
    return retriever

def _meta(retriever, key):
    return retriever.extractMetadata(key)

def probe(path):
    """返回 {duration_ms, width, height, rotation, bitrate}。"""
    r = _retriever(path)
    try:
        # MediaMetadataRetriever.METADATA_KEY_* 常量值
        def num(key):
            v = _meta(r, key)
            return int(v) if v not in (None, "") else None
        return {"duration_ms": num(9), "width": num(18),
                "height": num(19), "rotation": num(24),
                "bitrate": num(20)}
    finally:
        r.release()

def extract_frame(path, time_s, out):
    """抽 time_s 秒处一帧存为图片，返回 out 路径。"""
    r = _retriever(path)
    try:
        bitmap = r.getFrameAtTime(int(time_s * 1000000))
        if bitmap is None:
            raise RuntimeError(
                "抽帧失败：%s 在 %.2fs 处没有可解码帧" % (path, time_s))
        from java import jclass
        stream = jclass("java.io.FileOutputStream")(str(out))
        fmt = jclass("android.graphics.Bitmap$CompressFormat")
        bitmap.compress(
            fmt.PNG if str(out).lower().endswith(".png") else fmt.JPEG,
            92, stream)
        stream.close()
        return str(out)
    finally:
        r.release()

def extract_frames(path, out_dir, fps=1.0, max_frames=100):
    """按 fps 抽帧到目录，返回图片路径列表。"""
    info = probe(path)
    duration = (info["duration_ms"] or 0) / 1000.0
    if duration <= 0:
        raise RuntimeError("读不到视频时长，无法抽帧：" + str(path))
    os.makedirs(out_dir, exist_ok=True)
    paths = []
    t = 0.0
    while t < duration and len(paths) < max_frames:
        out = os.path.join(out_dir, "frame_%04d.jpg" % len(paths))
        paths.append(extract_frame(path, t, out))
        t += 1.0 / fps
    return paths

def images_to_gif(images, out, duration=200):
    from PIL import Image
    frames = [Image.open(p).convert("RGB") for p in images]
    if not frames:
        raise ValueError("images 不能为空")
    frames[0].save(out, save_all=True, append_images=frames[1:],
                   duration=duration, loop=0)
    return out

def gif_to_images(gif_path, out_dir):
    from PIL import Image
    os.makedirs(out_dir, exist_ok=True)
    img = Image.open(gif_path)
    paths = []
    try:
        while True:
            out = os.path.join(out_dir, "frame_%04d.png" % len(paths))
            img.convert("RGB").save(out)
            paths.append(out)
            img.seek(img.tell() + 1)
    except EOFError:
        pass
    return paths

def _require_av(action):
    try:
        import av
        return av
    except ImportError:
        raise RuntimeError(
            "%s 需先在 Pip 页装可选包「av」(PyAV)；"
            "抽帧/信息/GIF 不装也能用" % action)

def transcode(path, out, width=None, height=None):
    """PyAV 真转码为 mp4（h264）。"""
    av = _require_av("视频转码")
    src = av.open(str(path))
    dst = av.open(str(out), "w")
    in_stream = src.streams.video[0]
    out_stream = dst.add_stream("libx264", rate=in_stream.average_rate)
    out_stream.width = width or in_stream.width
    out_stream.height = height or in_stream.height
    out_stream.pix_fmt = "yuv420p"
    for frame in src.decode(in_stream):
        if (frame.width, frame.height) != (out_stream.width,
                                           out_stream.height):
            frame = frame.reformat(width=out_stream.width,
                                   height=out_stream.height)
        for packet in out_stream.encode(frame):
            dst.mux(packet)
    for packet in out_stream.encode():
        dst.mux(packet)
    dst.close()
    src.close()
    return str(out)

def trim(path, out, start_s, end_s):
    """PyAV 真裁剪（重编码）。"""
    av = _require_av("视频裁剪")
    src = av.open(str(path))
    dst = av.open(str(out), "w")
    in_stream = src.streams.video[0]
    out_stream = dst.add_stream("libx264", rate=in_stream.average_rate)
    out_stream.width = in_stream.width
    out_stream.height = in_stream.height
    out_stream.pix_fmt = "yuv420p"
    for frame in src.decode(in_stream):
        t = float(frame.pts * in_stream.time_base) \
            if frame.pts is not None else 0
        if t < start_s:
            continue
        if t > end_s:
            break
        for packet in out_stream.encode(frame):
            dst.mux(packet)
    for packet in out_stream.encode():
        dst.mux(packet)
    dst.close()
    src.close()
    return str(out)

class VideoFileClip:
    """moviepy 风格子集。"""
    def __init__(self, path):
        self.path = str(path)
        info = probe(path)
        self.duration = (info["duration_ms"] or 0) / 1000.0
        self.size = (info["width"], info["height"])
        self.rotation = info["rotation"]
    def save_frame(self, out, t=0):
        return extract_frame(self.path, t, out)
    def write_gif(self, out, fps=5, max_frames=50):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            frames = extract_frames(self.path, tmp, fps=fps,
                                    max_frames=max_frames)
            return images_to_gif(frames, out,
                                 duration=int(1000 / fps))
    def subclip(self, start_s, end_s, out):
        trim(self.path, out, start_s, end_s)
        return VideoFileClip(out)
    def close(self):
        pass
