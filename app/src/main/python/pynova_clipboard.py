"""PyNova clipboard: copy(text) via OSC52, paste() unsupported (returns '')."""
import base64, sys

def copy(text):
    data = base64.b64encode(str(text).encode('utf-8')).decode('ascii')
    sys.stdout.write('\x1b]52;c;' + data + '\x07')
    sys.stdout.flush()
    return True

def paste():
    return ''
