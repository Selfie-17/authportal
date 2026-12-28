"""Restrict model connections to the local Ollama status endpoint."""
import os
import sys


def offline():
    os.environ.update(PIP_NO_INDEX="1", PIP_DISABLE_PIP_VERSION_CHECK="1",
                      HF_HUB_OFFLINE="1", TRANSFORMERS_OFFLINE="1",
                      PADDLE_PDX_DISABLE_MODEL_SOURCE_CHECK="True",
                      PADDLE_PDX_DISABLE_AUTO_INSTALL_DEPS="True",
                      HTTP_PROXY="http://127.0.0.1:1", HTTPS_PROXY="http://127.0.0.1:1",
                      http_proxy="http://127.0.0.1:1", https_proxy="http://127.0.0.1:1",
                      NO_PROXY="127.0.0.1,localhost", no_proxy="127.0.0.1,localhost")

    def audit(event, args):
        if event == "socket.connect" and isinstance(args[1], tuple):
            if args[1][:2] != ("127.0.0.1", 11434):
                raise PermissionError("offline OCR")
        if event == "subprocess.Popen":
            cmd = args[1]
            if isinstance(cmd, (list, tuple)) and any(
                    os.path.basename(str(s)) in {"pip", "pip3", "uv", "wget", "curl"} for s in cmd):
                raise PermissionError("offline OCR")
    sys.addaudithook(audit)
