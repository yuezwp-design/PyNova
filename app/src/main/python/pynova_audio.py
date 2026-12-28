"""pynova_audio: pyaudio 平替子集 + WAV 工具。

真做的：WAV 读写/生成正弦音/混音/音量/裁剪/拼接/重采样（numpy
真算）、play_file 播放（MediaPlayer）、record 录音到 WAV
（AudioRecord，需麦克风权限）、PyAudio 输出流 write 播放 PCM
（AudioTrack）、输入流 read 录 PCM。录音没权限时明确报错，
引导去系统设置给 PyNova 开麦克风。
"""
import math
import wave

import numpy as np

paInt16 = 8
paFloat32 = 1
paInt8 = 16

def _context():
    from java import jclass
    return jclass("com.chaquo.python.Python").getPlatform() \
        .getApplication()

def _has_mic_permission():
    try:
        ctx = _context()
        return ctx.checkSelfPermission(
            "android.permission.RECORD_AUDIO") == 0
    except Exception:
        return False

# ---------- WAV 工具（纯计算，离线可验） ----------
def write_wav(path, samples, sample_rate=44100):
    """samples: float 数组 [-1,1]，单声道或 (n, channels)。"""
    arr = np.asarray(samples, dtype=np.float64)
    if arr.ndim == 1:
        arr = arr[:, None]
    pcm = (np.clip(arr, -1, 1) * 32767).astype("<i2")
    with wave.open(str(path), "wb") as w:
        w.setnchannels(arr.shape[1])
        w.setsampwidth(2)
        w.setframerate(int(sample_rate))
        w.writeframes(pcm.tobytes())
    return str(path)

def read_wav(path):
    """返回 (float 数组 (n,channels), sample_rate)。"""
    with wave.open(str(path), "rb") as w:
        channels, width, rate = (w.getnchannels(), w.getsampwidth(),
                                 w.getframerate())
        raw = w.readframes(w.getnframes())
    if width == 2:
        data = np.frombuffer(raw, dtype="<i2").astype(np.float64) / 32767
    elif width == 1:
        data = (np.frombuffer(raw, dtype=np.uint8).astype(np.float64)
                - 128) / 128
    elif width == 4:
        data = np.frombuffer(raw, dtype="<i4").astype(np.float64) / 2**31
    else:
        raise ValueError("不支持的 WAV 位宽：" + str(width))
    return data.reshape(-1, channels), rate

def tone(freq=440, duration=1.0, sample_rate=44100, volume=0.5):
    t = np.arange(int(duration * sample_rate)) / sample_rate
    return (volume * np.sin(2 * math.pi * freq * t)).reshape(-1, 1)

def mix(a, b, gain_a=1.0, gain_b=1.0):
    a, b = np.asarray(a, dtype=np.float64), np.asarray(b, dtype=np.float64)
    n = max(len(a), len(b))
    out = np.zeros((n, max(a.shape[1], b.shape[1])))
    out[:len(a), :a.shape[1]] += a * gain_a
    out[:len(b), :b.shape[1]] += b * gain_b
    return np.clip(out, -1, 1)

def set_volume(samples, gain):
    return np.clip(np.asarray(samples, dtype=np.float64) * gain, -1, 1)

def trim(samples, sample_rate, start_s, end_s):
    return np.asarray(samples)[int(start_s * sample_rate):
                               int(end_s * sample_rate)]

def concat(parts):
    return np.concatenate([np.asarray(p) for p in parts], axis=0)

def resample(samples, from_rate, to_rate):
    arr = np.asarray(samples, dtype=np.float64)
    n_out = int(len(arr) * to_rate / from_rate)
    x_old = np.linspace(0, 1, len(arr))
    x_new = np.linspace(0, 1, n_out)
    return np.stack([np.interp(x_new, x_old, arr[:, c])
                     for c in range(arr.shape[1])], axis=1)

def duration_s(path):
    data, rate = read_wav(path)
    return len(data) / rate

# ---------- 安卓播放/录音 ----------
def play_file(path, wait=False):
    """MediaPlayer 真播放，返回 player（.pause()/.stop()）。"""
    try:
        from java import jclass
        player = jclass("android.media.MediaPlayer")()
    except Exception:
        raise RuntimeError("播放只能在 PyNova 安卓环境里用")
    player.setDataSource(str(path))
    player.prepare()
    player.start()
    if wait:
        import time
        while player.isPlaying():
            time.sleep(0.1)
    return player

def record(path, duration=3.0, sample_rate=44100):
    """AudioRecord 真录音存 WAV。需麦克风权限。"""
    try:
        from java import jclass
    except Exception:
        raise RuntimeError("录音只能在 PyNova 安卓环境里用")
    if not _has_mic_permission():
        raise RuntimeError(
            "录音需麦克风权限：请到系统设置→应用→PyNova→权限"
            "打开麦克风后重试")
    AudioRecord = jclass("android.media.AudioRecord")
    min_buf = AudioRecord.getMinBufferSize(sample_rate, 16, 2)
    # channelConfig 16=CHANNEL_IN_MONO, format 2=ENCODING_PCM_16BIT
    recorder = AudioRecord(1, sample_rate, 16, 2,
                           max(min_buf, sample_rate * 2))
    if recorder.getState() != 1:
        raise RuntimeError("录音初始化失败（麦克风被占用或权限不足）")
    total = int(duration * sample_rate)
    chunks = []
    recorder.startRecording()
    try:
        from java import jarray
        remaining = total
        while remaining > 0:
            size = min(remaining, 4096) * 2
            buf = jarray("B")(size)
            n = recorder.read(buf, 0, size)
            if n is None or int(n) <= 0:
                break
            chunks.append(bytes(b & 0xFF for b in buf[:int(n)]))
            remaining -= int(n) // 2
    finally:
        recorder.stop()
        recorder.release()
    pcm = np.frombuffer(b"".join(chunks), dtype="<i2") \
        .astype(np.float64) / 32767
    return write_wav(path, pcm.reshape(-1, 1), sample_rate)

class _Stream:
    def __init__(self, rate, channels, output, input_):
        from java import jclass
        self.rate = rate
        self.channels = channels
        self._track = None
        self._recorder = None
        if output:
            AudioTrack = jclass("android.media.AudioTrack")
            channel_config = 4 if channels == 1 else 12
            min_buf = AudioTrack.getMinBufferSize(
                rate, channel_config, 2)
            # streamType 3=MUSIC, mode 1=MODE_STREAM
            self._track = AudioTrack(3, rate, channel_config, 2,
                                     max(min_buf, rate * 2), 1)
            self._track.play()
        if input_:
            if not _has_mic_permission():
                raise RuntimeError(
                    "录音需麦克风权限：系统设置→应用→PyNova→权限"
                    "打开麦克风后重试")
            AudioRecord = jclass("android.media.AudioRecord")
            channel_config = 16 if channels == 1 else 12
            min_buf = AudioRecord.getMinBufferSize(
                rate, channel_config, 2)
            self._recorder = AudioRecord(
                1, rate, channel_config, 2,
                max(min_buf, rate * 2))
            self._recorder.startRecording()
    def write(self, data):
        if self._track is None:
            raise RuntimeError("这是输入流，不能 write")
        from java import jarray
        raw = bytes(data)
        buf = jarray("B")([b - 256 if b > 127 else b
                            for b in raw])
        self._track.write(buf, 0, len(raw))
    def read(self, num_frames, exception_on_overflow=False):
        if self._recorder is None:
            raise RuntimeError("这是输出流，不能 read")
        from java import jarray
        size = num_frames * self.channels * 2
        buf = jarray("B")(size)
        n = self._recorder.read(buf, 0, size)
        return bytes(b & 0xFF for b in buf[:max(0, int(n or 0))])
    def stop_stream(self):
        if self._track:
            self._track.pause()
            self._track.flush()
        if self._recorder:
            self._recorder.stop()
    def close(self):
        self.stop_stream()
        if self._track:
            self._track.release()
        if self._recorder:
            self._recorder.release()

class PyAudio:
    def open(self, format=paInt16, channels=1, rate=44100,
             output=False, input=False, frames_per_buffer=1024,
             **kw):
        if format != paInt16:
            raise RuntimeError("pynova_audio 只支持 paInt16 格式")
        try:
            from java import jclass  # noqa
        except Exception:
            raise RuntimeError("PyAudio 流只能在 PyNova 安卓环境里用")
        return _Stream(rate, channels, output, input)
    def get_device_count(self):
        return 2  # 扬声器 + 麦克风
    def terminate(self):
        pass
