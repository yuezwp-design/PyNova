"""pynova_ml: tensorflow/pytorch 推理平替（ONNX Runtime 桥接）。
只做推理不做训练（训练在电脑导出 .onnx 拷到手机）：

    import pynova_ml as ml
    model = ml.load_onnx("model.onnx")
    print(model.inputs, model.outputs)
    out = model.run([[1.0, 2.0]])          # list 自动转数组
    label, prob = ml.classify("model.onnx", "cat.jpg",
                              labels=["猫", "狗"])
    boxes = ml.yolo_decode(out[0], conf=0.25)  # YOLO 后处理

另有 softmax/topk/preprocess_image/cosine_similarity 等推理
常用后处理（纯 numpy 真算）。train() 明确报错。
"""
import numpy as np
import onnxruntime as _ort

def available_providers():
    return _ort.get_available_providers()

class Model:
    def __init__(self, path):
        self.path = str(path)
        self.session = _ort.InferenceSession(self.path)
        self._inputs = self.session.get_inputs()
        self._outputs = self.session.get_outputs()
        self.inputs = [i.name for i in self._inputs]
        self.outputs = [o.name for o in self._outputs]
    def input_info(self):
        return [{"name": i.name, "shape": i.shape, "type": i.type}
                for i in self._inputs]
    def output_info(self):
        return [{"name": o.name, "shape": o.shape, "type": o.type}
                for o in self._outputs]
    def _coerce(self, name, value):
        info = next(i for i in self._inputs if i.name == name)
        arr = np.asarray(value)
        type_map = {"tensor(float)": np.float32,
                    "tensor(double)": np.float64,
                    "tensor(int64)": np.int64,
                    "tensor(int32)": np.int32,
                    "tensor(uint8)": np.uint8}
        dtype = type_map.get(info.type)
        if dtype is not None and arr.dtype != dtype:
            arr = arr.astype(dtype)
        return arr
    def run(self, feed, output_names=None):
        if not isinstance(feed, dict):
            feed = {self.inputs[0]: feed}
        feed = {k: self._coerce(k, v) for k, v in feed.items()}
        return self.session.run(output_names, feed)
    predict = run
    def __repr__(self):
        return "Model(%r, inputs=%r, outputs=%r)" % (
            self.path, self.inputs, self.outputs)

def load_onnx(path):
    return Model(path)

load = load_onnx

def train(*a, **k):
    raise RuntimeError(
        "pynova_ml 只做推理不做训练：请在电脑用 PyTorch/TensorFlow "
        "训练后导出 .onnx，再拷到手机 load_onnx() 推理")

def softmax(x, axis=-1):
    x = np.asarray(x, dtype=np.float64)
    x = x - x.max(axis=axis, keepdims=True)
    e = np.exp(x)
    return e / e.sum(axis=axis, keepdims=True)

def topk(x, k=5):
    """返回 [(下标, 概率)]，概率为 softmax 后。"""
    probs = softmax(np.asarray(x).ravel())
    idx = np.argsort(-probs)[:k]
    return [(int(i), float(probs[i])) for i in idx]

def preprocess_image(path, size=(224, 224), mean=None, std=None,
                     layout="nchw"):
    """图片 -> float32 数组（RGB、/255、可选 mean/std 归一化）。"""
    from PIL import Image
    img = Image.open(path).convert("RGB").resize(size)
    arr = np.asarray(img, dtype=np.float32) / 255.0
    if mean is not None:
        arr = arr - np.asarray(mean, dtype=np.float32)
    if std is not None:
        arr = arr / np.asarray(std, dtype=np.float32)
    if layout == "nchw":
        arr = arr.transpose(2, 0, 1)[None]
    elif layout == "nhwc":
        arr = arr[None]
    else:
        raise ValueError("layout 只支持 nchw/nhwc")
    return np.ascontiguousarray(arr, dtype=np.float32)

def classify(model_or_path, image_path, labels=None, size=(224, 224),
             mean=None, std=None, top=1):
    """图像分类一键推理，返回 [(标签或下标, 概率)]。"""
    model = (model_or_path if isinstance(model_or_path, Model)
             else load_onnx(model_or_path))
    shape = model._inputs[0].shape
    if len(shape) == 4 and shape[2] and shape[3]:
        size = (int(shape[3]), int(shape[2]))
    arr = preprocess_image(image_path, size=size, mean=mean, std=std)
    out = model.run(arr)[0]
    result = []
    for idx, prob in topk(out, k=top):
        label = labels[idx] if labels and idx < len(labels) else idx
        result.append((label, prob))
    return result

def _iou(a, b):
    x1, y1 = max(a[0], b[0]), max(a[1], b[1])
    x2, y2 = min(a[2], b[2]), min(a[3], b[3])
    inter = max(0.0, x2 - x1) * max(0.0, y2 - y1)
    area_a = max(0.0, a[2] - a[0]) * max(0.0, a[3] - a[1])
    area_b = max(0.0, b[2] - b[0]) * max(0.0, b[3] - b[1])
    return inter / (area_a + area_b - inter + 1e-9)

def nms(boxes, scores, iou_threshold=0.45):
    """非极大值抑制，返回保留下标。boxes: [(x1,y1,x2,y2)]。"""
    order = sorted(range(len(boxes)), key=lambda i: -scores[i])
    keep = []
    while order:
        i = order.pop(0)
        keep.append(i)
        order = [j for j in order
                 if _iou(boxes[i], boxes[j]) < iou_threshold]
    return keep

def yolo_decode(output, conf=0.25, iou_threshold=0.45, labels=None):
    """YOLOv8 风格输出 [1, 4+nc, N] 或 [1, N, 4+nc] 解码。
    返回 [{box:(cx,cy,w,h) 归一化原样, score, class_id, label}]。"""
    arr = np.asarray(output, dtype=np.float64)
    if arr.ndim == 3:
        arr = arr[0]
    if arr.shape[0] < arr.shape[1]:
        arr = arr.T
    if arr.ndim != 2 or arr.shape[1] < 5:
        raise ValueError(
            "yolo_decode 需要 [1,4+类别数,锚框数] 或 "
            "[1,锚框数,4+类别数] 输出，收到 shape=%r"
            % (np.asarray(output).shape,))
    boxes, scores, classes = [], [], []
    for row in arr:
        cls_scores = row[4:]
        cid = int(np.argmax(cls_scores))
        score = float(cls_scores[cid])
        if score < conf:
            continue
        cx, cy, w, h = row[:4]
        boxes.append((cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2))
        scores.append(score)
        classes.append(cid)
    out = []
    for i in nms(boxes, scores, iou_threshold):
        x1, y1, x2, y2 = boxes[i]
        out.append({"box": ((x1 + x2) / 2, (y1 + y2) / 2,
                            x2 - x1, y2 - y1),
                    "xyxy": boxes[i], "score": scores[i],
                    "class_id": classes[i],
                    "label": labels[classes[i]]
                    if labels and classes[i] < len(labels)
                    else classes[i]})
    return out

def cosine_similarity(a, b):
    a = np.asarray(a, dtype=np.float64).ravel()
    b = np.asarray(b, dtype=np.float64).ravel()
    denom = np.linalg.norm(a) * np.linalg.norm(b)
    return float(a @ b / denom) if denom else 0.0

def load_tflite(path):
    try:
        from tflite_runtime.interpreter import Interpreter
    except ImportError:
        raise RuntimeError(
            "TFLite 需先在 Pip 页装「tflite-runtime」可选包；"
            "或把模型转成 .onnx 用 load_onnx()")
    interp = Interpreter(model_path=str(path))
    interp.allocate_tensors()
    return interp
