import base64
import sys

import numpy as np
import onnxruntime as ort


ort.disable_telemetry_events()
options = ort.SessionOptions()
options.intra_op_num_threads = 4
options.inter_op_num_threads = 1
options.log_severity_level = 3
session = ort.InferenceSession(sys.argv[1], sess_options=options, providers=["CPUExecutionProvider"])
print("READY", flush=True)

for line in sys.stdin.buffer:
    photos = base64.b64decode(line.rstrip(b"\r\n"), validate=True)
    tensor = np.frombuffer(photos, dtype="<f4").reshape((2, 3, 224, 224))
    (embedding,) = session.run(["embedding"], {"image": tensor})
    reply = base64.b64encode(embedding.astype("<f4", copy=False).tobytes())
    sys.stdout.buffer.write(reply + b"\n")
    sys.stdout.buffer.flush()
