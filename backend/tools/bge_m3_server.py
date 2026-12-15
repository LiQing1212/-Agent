"""Serve BGE-M3 dense ONNX embeddings over a loopback-only HTTP endpoint."""

import argparse
import json
import socket
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer


MODEL = "BAAI/bge-m3"
DIMENSIONS = 1024


class Encoder:
    def __init__(self, model_dir: Path, threads: int):
        options = ort.SessionOptions()
        options.intra_op_num_threads = threads
        options.inter_op_num_threads = 1
        options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_DISABLE_ALL
        self.session = ort.InferenceSession(str(model_dir / "model.onnx"), options,
                                            providers=["CPUExecutionProvider"])
        self.inputs = {field.name for field in self.session.get_inputs()}
        self.tokenizer = Tokenizer.from_file(str(model_dir / "tokenizer.json"))
        self.tokenizer.enable_truncation(max_length=256)
        self.tokenizer.enable_padding(pad_id=self.tokenizer.token_to_id("<pad>"), pad_token="<pad>")

    def encode(self, texts):
        tokens = self.tokenizer.encode_batch(texts)
        fields = {
            "input_ids": [token.ids for token in tokens],
            "attention_mask": [token.attention_mask for token in tokens],
            "token_type_ids": [token.type_ids for token in tokens],
        }
        feed = {name: np.asarray(fields[name], dtype=np.int64) for name in self.inputs}
        dense = self.session.run(["sentence_embedding"], feed)[0].astype(np.float32)
        norms = np.linalg.norm(dense, axis=1, keepdims=True)
        if dense.shape != (len(texts), DIMENSIONS) or not np.isfinite(norms).all() or (norms == 0).any():
            raise ValueError("Invalid dense output from the ONNX model")
        return (dense / norms).tolist()


class EmbeddingHandler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(5)

    def reply(self, status, payload):
        encoded = json.dumps(payload, allow_nan=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(encoded)))
        self.end_headers()
        self.wfile.write(encoded)

    def do_GET(self):
        if self.path != "/health":
            self.reply(404, {"error": "Not found"})
            return
        self.reply(200, {"model": MODEL, "dimensions": DIMENSIONS})

    def do_POST(self):
        if self.path != "/v1/embeddings":
            self.reply(404, {"error": "Not found"})
            return
        if self.headers.get("Origin") is not None or self.headers.get_content_type() != "application/json":
            self.reply(403, {"error": "Local JSON clients only"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 64 * 1024:
                raise ValueError("Invalid content length")
            request = json.loads(self.rfile.read(length))
            if not isinstance(request, dict):
                raise ValueError("Expected a JSON object")
            texts = request.get("input")
            if request.get("model") != MODEL or not isinstance(texts, list) or not 1 <= len(texts) <= 32:
                raise ValueError("Specify BAAI/bge-m3 and an input array of 1 to 32 items")
            if not all(isinstance(text, str) and 1 <= len(text.strip()) <= 2000 for text in texts):
                raise ValueError("Each embedding input must contain 1 to 2000 characters")
        except (ValueError, socket.timeout):
            self.reply(400, {"error": "Invalid embedding request"})
            return
        try:
            vectors = self.server.encoder.encode(texts)
        except (RuntimeError, ValueError, ort.capi.onnxruntime_pybind11_state.Fail):
            self.reply(503, {"error": "BGE-M3 inference failed"})
            return
        self.reply(200, {"model": MODEL, "data": [
            {"index": index, "embedding": vector} for index, vector in enumerate(vectors)
        ]})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model-dir", type=Path, required=True, help="ONNX folder containing the model and tokenizer")
    parser.add_argument("--port", type=int, default=18085)
    parser.add_argument("--threads", type=int, default=2)
    args = parser.parse_args()
    if args.threads < 1:
        parser.error("--threads must be positive")
    with HTTPServer(("127.0.0.1", args.port), EmbeddingHandler) as server:
        server.encoder = Encoder(args.model_dir, args.threads)
        print(f"{MODEL} ready on http://127.0.0.1:{args.port}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
