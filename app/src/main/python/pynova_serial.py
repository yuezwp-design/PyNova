"""pynova_serial: pyserial 平替子集。

真做的：loopback:// 回环、socket://host:port 网络串口（TCP）、
蓝牙 SPP（已配对设备，RFCOMM）、USB CDC-ACM 串口（OTG 设备，
需用户在系统弹窗授权）、list_ports 枚举 USB/蓝牙设备。
用法照 pyserial：Serial(port, baudrate, timeout=).write/read/
readline/in_waiting/close。
"""
import socket
import threading

class SerialException(Exception):
    pass

def _context():
    from java import jclass
    return jclass("com.chaquo.python.Python").getPlatform() \
        .getApplication()

def list_ports():
    """返回 [{device, description}]：USB 设备 + 已配对蓝牙。"""
    ports = []
    try:
        ctx = _context()
        usb = ctx.getSystemService("usb")
        devices = usb.getDeviceList()
        for name in devices.keySet().toArray():
            dev = devices.get(name)
            ports.append({"device": str(name),
                          "description": "USB %04x:%04x" % (
                              dev.getVendorId(), dev.getProductId())})
    except Exception:
        pass
    try:
        from java import jclass
        adapter = jclass("android.bluetooth.BluetoothAdapter") \
            .getDefaultAdapter()
        if adapter is not None:
            for dev in adapter.getBondedDevices().toArray():
                ports.append({
                    "device": "bluetooth://" + str(dev.getAddress()),
                    "description": "蓝牙 " + str(dev.getName())})
    except Exception:
        pass
    return ports

class _Loopback:
    def __init__(self):
        self.buf = bytearray()
        self.lock = threading.Lock()
    def write(self, data):
        with self.lock:
            self.buf += data
        return len(data)
    def read(self, n, timeout):
        import time
        deadline = time.monotonic() + (timeout or 0)
        while True:
            with self.lock:
                if self.buf:
                    out = bytes(self.buf[:n])
                    del self.buf[:n]
                    return out
            if time.monotonic() >= deadline:
                return b""
            time.sleep(0.01)
    @property
    def in_waiting(self):
        with self.lock:
            return len(self.buf)
    def close(self):
        pass

class _SocketPort:
    def __init__(self, host, port, timeout):
        self.sock = socket.create_connection((host, port), timeout=10)
        self.sock.settimeout(timeout)
        self._buf = bytearray()
    def write(self, data):
        self.sock.sendall(data)
        return len(data)
    def read(self, n, timeout):
        if self._buf:
            out = bytes(self._buf[:n])
            del self._buf[:n]
            return out
        self.sock.settimeout(timeout)
        try:
            return self.sock.recv(n)
        except (socket.timeout, TimeoutError):
            return b""
    @property
    def in_waiting(self):
        return len(self._buf)
    def close(self):
        self.sock.close()

class _BluetoothPort:
    def __init__(self, address, timeout):
        from java import jclass
        adapter = jclass("android.bluetooth.BluetoothAdapter") \
            .getDefaultAdapter()
        if adapter is None:
            raise SerialException("这台设备没有蓝牙")
        device = adapter.getRemoteDevice(address)
        uuid = jclass("java.util.UUID").fromString(
            "00001101-0000-1000-8000-00805f9b34fb")  # SPP
        self._socket = device.createRfcommSocketToServiceRecord(uuid)
        adapter.cancelDiscovery()
        self._socket.connect()
        self._in = self._socket.getInputStream()
        self._out = self._socket.getOutputStream()
        self.timeout = timeout
    def write(self, data):
        self._out.write(bytes(data))
        self._out.flush()
        return len(data)
    def read(self, n, timeout):
        from java import jarray
        import time
        deadline = time.monotonic() + (timeout or 0)
        while self._in.available() == 0:
            if time.monotonic() >= deadline:
                return b""
            time.sleep(0.01)
        buf = jarray("B")(n)
        count = self._in.read(buf, 0, n)
        if count is None or int(count) <= 0:
            return b""
        return bytes(b & 0xFF for b in buf[:int(count)])
    @property
    def in_waiting(self):
        return int(self._in.available())
    def close(self):
        self._socket.close()

class _UsbPort:
    """USB CDC-ACM：claim 接口 + bulk 端点收发。"""
    def __init__(self, device_name, baudrate, timeout):
        ctx = _context()
        usb = ctx.getSystemService("usb")
        devices = usb.getDeviceList()
        device = devices.get(device_name)
        if device is None:
            raise SerialException(
                "没找到 USB 设备 %s；先插 OTG 设备，"
                "list_ports() 看枚举" % device_name)
        if not usb.hasPermission(device):
            raise SerialException(
                "USB 设备未授权：请在系统弹窗里允许 PyNova "
                "访问该 USB 设备后重试（无弹窗说明设备未被识别）")
        self._conn = usb.openDevice(device)
        if self._conn is None:
            raise SerialException("打开 USB 设备失败")
        self._iface = None
        self._in_ep = self._out_ep = None
        for i in range(device.getInterfaceCount()):
            iface = device.getInterface(i)
            in_ep = out_ep = None
            for j in range(iface.getEndpointCount()):
                ep = iface.getEndpoint(j)
                if ep.getType() == 2:  # BULK
                    if ep.getDirection() == 128:  # IN
                        in_ep = ep
                    else:
                        out_ep = ep
            if in_ep is not None and out_ep is not None:
                self._iface, self._in_ep, self._out_ep = \
                    iface, in_ep, out_ep
                break
        if self._iface is None:
            raise SerialException(
                "该 USB 设备没有 bulk 端点，不是 CDC-ACM 串口")
        if not self._conn.claimInterface(self._iface, True):
            raise SerialException("占用 USB 接口失败（被其他应用占用）")
        self.timeout = timeout
        self._set_baudrate(baudrate)
    def _set_baudrate(self, baudrate):
        # CDC SET_LINE_CODING (0x20): 7 字节
        import struct
        payload = struct.pack("<IBBB", int(baudrate), 0, 0, 8)
        self._conn.controlTransfer(0x21, 0x20, 0, 0,
                                   payload, len(payload), 1000)
    def write(self, data):
        n = self._conn.bulkTransfer(self._out_ep, bytes(data),
                                    len(data), 1000)
        if n is None or int(n) < 0:
            raise SerialException("USB 串口写入失败")
        return int(n)
    def read(self, n, timeout):
        from java import jarray
        buf = jarray("B")(n)
        ms = int((timeout or 0) * 1000) or 100
        count = self._conn.bulkTransfer(self._in_ep, buf, n, ms)
        if count is None or int(count) <= 0:
            return b""
        return bytes(b & 0xFF for b in buf[:int(count)])
    @property
    def in_waiting(self):
        return 0  # bulk 端点无可查队列长度
    def close(self):
        try:
            self._conn.releaseInterface(self._iface)
        finally:
            self._conn.close()

class Serial:
    def __init__(self, port=None, baudrate=9600, timeout=None, **kw):
        self.port = port
        self.baudrate = baudrate
        self.timeout = timeout
        if port is None:
            raise SerialException(
                "请指定 port：loopback://、socket://主机:端口、"
                "bluetooth://MAC 或 list_ports() 里的 USB 设备名")
        p = str(port)
        if p.startswith("loopback://"):
            self._impl = _Loopback()
        elif p.startswith("socket://"):
            host, _, prt = p[len("socket://"):].rpartition(":")
            self._impl = _SocketPort(host, int(prt), timeout)
        elif p.startswith("bluetooth://"):
            try:
                self._impl = _BluetoothPort(
                    p[len("bluetooth://"):], timeout)
            except SerialException:
                raise
            except Exception as e:
                raise SerialException(
                    "蓝牙串口连接失败（需先在系统蓝牙配对，"
                    "并给 PyNova 蓝牙权限）：" + str(e))
        elif p.startswith("/dev/"):
            raise SerialException(
                "安卓没有 %s 直连串口；USB 串口用 list_ports() "
                "的设备名，蓝牙用 bluetooth://MAC" % p)
        else:
            try:
                self._impl = _UsbPort(p, baudrate, timeout)
            except SerialException:
                raise
            except Exception as e:
                raise SerialException("USB 串口打开失败：" + str(e))
        self.is_open = True
    def write(self, data):
        if isinstance(data, str):
            data = data.encode()
        return self._impl.write(bytes(data))
    def read(self, size=1):
        return self._impl.read(size, self.timeout)
    def readline(self):
        out = bytearray()
        while not out.endswith(b"\n"):
            chunk = self.read(1)
            if not chunk:
                break
            out += chunk
        return bytes(out)
    @property
    def in_waiting(self):
        return self._impl.in_waiting
    def flush(self):
        pass
    def close(self):
        self._impl.close()
        self.is_open = False
    def __enter__(self):
        return self
    def __exit__(self, *exc):
        self.close()
