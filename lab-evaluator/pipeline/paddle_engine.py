"""Local, opt-in PaddleOCR. Imports GPU libraries only after the resource check."""
import hashlib
from importlib.metadata import version
import json
import os
from pathlib import Path
import shutil
import subprocess
import threading
from urllib.request import build_opener, ProxyHandler

from .ocr import Halt

MODELS = Path.home() / ".paddlex/official_models"
MIN_FREE = 12288  # MiB, conservative admission threshold on the 16 GiB workstation


def query(*cmd):
    return subprocess.check_output(cmd, timeout=8, text=True, stderr=subprocess.DEVNULL)


def preflight():
    try:
        fields = query("nvidia-smi", "-i", "0", "--query-gpu=memory.used,memory.free,utilization.gpu",
                       "--format=csv,noheader,nounits")
        used, free, utilization = map(int, fields.strip().split(","))
        compute = query("nvidia-smi", "-i", "0", "--query-compute-apps=pid",
                        "--format=csv,noheader,nounits").split()
        processes = query("ps", "-eo", "args=").splitlines()
        with build_opener(ProxyHandler({})).open("http://127.0.0.1:11434/api/ps", timeout=3) as r:
            loaded = len(json.load(r)["models"])
        return dict(used_mib=used, free_mib=free, gpu_percent=utilization,
                    other_compute=sum(pid != str(os.getpid()) for pid in compute),
                    v1_agent=any("portal_agent.py" in line for line in processes),
                    v1_worker=any("portal_worker.py" in line for line in processes),
                    ollama_models=loaded, free_disk_gib=shutil.disk_usage(".").free // 2**30,
                    download_bytes=0)
    except Exception as exc:
        raise Halt("Cannot verify GPU/V1/Ollama status. No inference allowed.") from exc


def guard(state, resident=False):
    if state["v1_worker"] or state["ollama_models"] or state["other_compute"]:
        raise Halt("GPU, V1 worker or Ollama busy. Stopping OCR.")
    if state["free_mib"] < (2048 if resident else MIN_FREE):
        raise Halt("Insufficient free GPU memory. Stopping OCR.")


def weights(root):
    h = hashlib.sha256()
    for name in ("PP-DocLayoutV4", "PaddleOCR-VL-1.8"):
        folder = root / name
        for file in sorted(folder.rglob("*")):
            if file.is_file() and "__pycache__" not in file.parts:
                h.update(str(file.relative_to(root)).encode())
                with file.open("rb") as f:
                    h.update(hashlib.file_digest(f, "sha256").digest())
    return h.hexdigest()


class PaddleEngine:
    peak_gpu_mib = None
    pipeline = None

    def __init__(self, root=MODELS, *, trace=False, allocation=True, serial=True):
        self.trace = trace
        from .offline import offline
        offline()
        self.root = root
        if allocation:
            os.environ.update(FLAGS_allocator_strategy="auto_growth")
        self.allocation = allocation
        self.serial = serial
        if serial:
            os.environ["CUDA_LAUNCH_BLOCKING"] = "1"
        for file in ("PP-DocLayoutV4/inference.pdiparams", "PP-DocLayoutV4/inference.json",
                     "PaddleOCR-VL-1.8/model.safetensors", "PaddleOCR-VL-1.8/config.json"):
            if not (root/file).is_file():
                raise Halt("Missing local model files. Automatic downloads are disabled.")
        self.settings = dict(auto_growth=allocation, serial=serial, synchronous=serial, model="PaddleOCR-VL-1.8", layout="PP-DocLayoutV4",
                             weights_sha256=weights(root),
                             packages={k: version(k) for k in ("paddleocr","paddlex","paddlepaddle-gpu")},
                             options=dict(pipeline_version="v1.8", device="gpu:0", use_queues=False,
                                          use_doc_orientation_classify=False, use_doc_unwarping=False,
                                          markdown_ignore_labels=[]))

    def recognize(self, image):
        self.peak_gpu_mib = None
        self.metrics = {"pid": os.getpid(), "process_peak": 0}
        state = preflight()
        guard(state, self.pipeline is not None)
        os.environ.update(PADDLE_PDX_DISABLE_MODEL_SOURCE_CHECK="True", HF_HUB_OFFLINE="1",
                          TRANSFORMERS_OFFLINE="1", CUDA_VISIBLE_DEVICES="0")
        try:
            import pynvml as nv
            nv.nvmlInit()
            handle = nv.nvmlDeviceGetHandleByIndex(0)
        except Exception as exc:
            raise Halt("GPU monitoring unavailable.") from exc
        stop = threading.Event()
        failed = threading.Event()
        self.peak_gpu_mib = state["used_mib"]

        in_page = threading.Event()

        def snapshot():
            info = nv.nvmlDeviceGetMemoryInfo(handle)
            used = info.used // 2**20
            own = next((p.usedGpuMemory // 2**20 for p in nv.nvmlDeviceGetComputeRunningProcesses(handle)
                        if p.pid == os.getpid()), 0)
            self.peak_gpu_mib = max(self.peak_gpu_mib, used)
            if hasattr(self, "shared_peak"):
                self.shared_peak.value = self.peak_gpu_mib
            self.metrics["process_peak"] = max(self.metrics["process_peak"], own)
            if in_page.is_set():
                self.metrics["page_device_peak"] = max(self.metrics.get("page_device_peak", 0), used)
                self.metrics["page_process_peak"] = max(self.metrics.get("page_process_peak", 0), own)
            return dict(device=used, process=own, free=info.free // 2**20)

        def measure(stage):
            from paddle.device import cuda
            import paddle
            paddle.device.synchronize()
            self.metrics[stage] = dict(snapshot(), allocated=cuda.memory_allocated() // 2**20,
                                       reserved=cuda.memory_reserved() // 2**20,
                                       max_allocated=cuda.max_memory_allocated() // 2**20)
            if self.trace:
                print(stage, self.metrics[stage], "pid", os.getpid(), flush=True)

        def sample():
            try:
                while True:
                    snapshot()
                    if stop.wait(.05):
                        break
            except Exception:
                failed.set()

        thread = threading.Thread(target=sample, daemon=True)
        thread.start()
        try:
            if self.pipeline is None:
                from paddleocr import PaddleOCRVL
                config = None
                if self.serial:
                    from paddlex.inference import load_pipeline_config
                    config = load_pipeline_config("PaddleOCR-VL-1.8")
                    config["batch_size"] = 1
                    for module in ("LayoutDetection", "VLRecognition"):
                        config["SubModules"][module]["batch_size"] = 1
                self.pipeline = PaddleOCRVL(**self.settings["options"], paddlex_config=config,
                    layout_detection_model_dir=str(self.root/self.settings["layout"]),
                    vl_rec_model_dir=str(self.root/self.settings["model"]))
                if self.trace:
                    cfg = self.pipeline._merged_paddlex_config
                    print("page/layout/recognition batches", cfg["batch_size"],
                          *(cfg["SubModules"][name]["batch_size"] for name in
                            ("LayoutDetection", "VLRecognition")), flush=True)
                measure("loaded")
                if self.allocation:
                    from paddle.device import cuda
                    cuda.empty_cache()
                    measure("ready")
                guard(preflight(), True)
            from paddle.device import cuda
            cuda.reset_max_memory_allocated()
            import cv2
            import numpy as np
            page = cv2.imdecode(np.frombuffer(image, dtype=np.uint8), cv2.IMREAD_COLOR)
            in_page.set()
            result, = self.pipeline.predict(input=page)
            text = result.markdown["markdown_texts"]
            measure("after")
            in_page.clear()
            if self.allocation:
                del result
                cuda.empty_cache()
                measure("released")
        except Halt:
            raise
        except Exception as exc:
            if self.pipeline is None or isinstance(exc, MemoryError) or any(
                    label in str(exc).lower() for label in ("out of memory", "outofmemory", "resourceexhausted", "cuda_error_out_of_memory")):
                raise Halt("OCR startup or GPU memory failure. Stopping.") from None
            raise
        finally:
            stop.set()
            thread.join()
            nv.nvmlShutdown()
        if failed.is_set():
            raise Halt("GPU monitoring failed.")
        return text
