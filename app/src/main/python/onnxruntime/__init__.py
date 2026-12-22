# Minimal onnxruntime-compatible shim for PyNova (Chaquopy + Java ORT AAR).
# Covers what ddddocr 1.6.1 uses (verified from wheel source):
#   onnxruntime.InferenceSession(path, providers=[...])
#   onnxruntime.set_default_logger_severity(3)
#   onnxruntime.get_available_providers()
#   session.get_inputs()[0].name / .shape / .type
#   session.get_outputs(), session.get_providers()
#   session.run(None, {name: np_float32_array}) -> [np.ndarray]
# v2 bridge: multiple inputs, multiple outputs selected by name
# (run(["out2", "out1"], {...}) returns in the requested order), and
# float32/float64/int64/int32/int16/int8/uint8/bool tensors in and out
# (float16 outputs are returned as numpy float16). String/sequence/map
# tensors raise a clear error instead of faking a result.
# Data crosses Python<->Java as little-endian byte[] (no per-element boxing).
import numpy as np

__version__ = "1.23.2-bridge"

_bridge = None

_DTYPES = {
    np.dtype(np.float32): "float32",
    np.dtype(np.float64): "float64",
    np.dtype(np.int64): "int64",
    np.dtype(np.int32): "int32",
    np.dtype(np.int16): "int16",
    np.dtype(np.int8): "int8",
    np.dtype(np.uint8): "uint8",
    np.dtype(np.bool_): "bool",
}
_TYPE_TO_DTYPE = {v: k for k, v in _DTYPES.items()}
_TYPE_TO_DTYPE["float16"] = np.dtype(np.float16)


def _get_bridge():
    global _bridge
    if _bridge is None:
        from java import jclass
        _bridge = jclass("com.yuez.yupy.OrtBridge")
    return _bridge


class NodeArg:
    def __init__(self, name, type_, shape):
        self.name = name
        self.type = type_
        self.shape = shape

    def __repr__(self):
        return f"NodeArg(name={self.name!r}, type={self.type!r}, shape={self.shape!r})"


class SessionOptions:
    # Accepted for API compatibility; options are not forwarded.
    def __init__(self):
        self.intra_op_num_threads = 0
        self.inter_op_num_threads = 0
        self.graph_optimization_level = None


def set_default_logger_severity(severity):
    pass


def get_available_providers():
    return ["CPUExecutionProvider"]


def _parse_meta(text):
    # "name|tensor(float)|1,1,64,-1;name2|..."
    out = []
    for part in str(text).split(";"):
        if not part:
            continue
        name, type_, dims = part.split("|")
        shape = [int(d) if int(d) > 0 else None for d in dims.split(",") if d != ""]
        out.append(NodeArg(name, type_, shape))
    return out


class InferenceSession:
    def __init__(self, path, sess_options=None, providers=None, **kwargs):
        bridge = _get_bridge()
        self._id = int(bridge.create(str(path)))
        self._inputs = _parse_meta(bridge.inputMeta(self._id))
        self._outputs = _parse_meta(bridge.outputMeta(self._id))

    def get_inputs(self):
        return list(self._inputs)

    def get_outputs(self):
        return list(self._outputs)

    def get_providers(self):
        return ["CPUExecutionProvider"]

    def run(self, output_names, input_feed, run_options=None):
        if not input_feed:
            raise ValueError("input_feed is empty")
        lines = []
        blob = bytearray()
        for name, arr in input_feed.items():
            if any(c in str(name) for c in "\t\n"):
                raise ValueError(f"bad input name: {name!r}")
            arr = np.asarray(arr)
            type_name = _DTYPES.get(arr.dtype)
            if type_name is None:
                # Match real onnxruntime loosely: plain python floats/ints
                # and float16 are cast; anything else is a clear error.
                if arr.dtype == np.float16:
                    arr = arr.astype(np.float32)
                    type_name = "float32"
                else:
                    raise TypeError(
                        f"unsupported input dtype {arr.dtype} for {name!r}; "
                        "bridge supports float32/float64/int64/int32/int16/"
                        "int8/uint8/bool")
            arr = np.ascontiguousarray(arr)
            data = arr.tobytes()
            shape_csv = ",".join(str(int(d)) for d in arr.shape)
            lines.append(f"{name}\t{type_name}\t{shape_csv}\t{len(blob)}\t{len(data)}")
            blob += data
        if output_names:
            known = [o.name for o in self._outputs]
            for n in output_names:
                if n not in known:
                    raise ValueError(
                        f"output {n!r} not in model outputs {known}")
            wanted = ",".join(output_names)
        else:
            wanted = ""
        bridge = _get_bridge()
        results = bridge.runEncoded(self._id, "\n".join(lines),
                                    bytes(blob), wanted)
        out = []
        for r in results:
            dtype = _TYPE_TO_DTYPE[str(r.type)]
            shape = [int(d) for d in r.shape]
            out.append(np.frombuffer(bytes(r.data), dtype=dtype)
                       .reshape(shape).copy())
        return out

    def __del__(self):
        try:
            if getattr(self, "_id", None) is not None:
                _get_bridge().close(self._id)
                self._id = None
        except Exception:
            pass


def resolve_model_path(path):
    """Return a real filesystem path for a bundled model.

    ddddocr looks for common_old.onnx / common.onnx / common_det.onnx
    next to its package, but in PyNova the models ship as Android
    assets (the Chaquopy python zip has no real path). Extract via
    Java on first use. The bundled beta model (common.onnx) is a
    weight-only int8 quantisation of upstream ddddocr 1.6.1's fp32
    beta model (51.6MB raw / ~48MB compressed -> 13.0MB / ~11.8MB;
    per-channel scales, Cast+Mul dequantise, opset 12 kept), made
    because the fp32 original is too large to bundle. Accuracy on a
    225-image synthetic captcha set matched the fp32 original
    (161 vs 160 exact); see workspace/yupy/scratch-beta/REPORT.md.
    """
    import os
    if os.path.exists(path):
        return path
    base = os.path.basename(str(path))
    return str(_get_bridge().extractModelAsset(base))
