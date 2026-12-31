"""Local inference with a pinned, frozen multilingual sentence encoder."""
import hashlib
from pathlib import Path
import shutil
import urllib.request
import numpy as np

REPO = "sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2"
REV = "e8f8c211226b894fcb81acc59f3b34ba3efd5f42"
ARTIFACTS = {
    "tokenizer.json": "2c3387be76557bd40970cec13153b3bbf80407865484b209e655e5e4729076b8",
    "onnx/model_qint8_arm64.onnx": "783fea82d71a58179b830a4dbd2d58447e640609e98eedf9ffa12622d375a672",
}


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def fetch(folder):
    folder.mkdir(parents=True, exist_ok=True)
    result = []
    for name, expected in ARTIFACTS.items():
        path = folder / Path(name).name
        if not path.is_file() or digest(path) != expected:
            temp = path.with_suffix('.part')
            with urllib.request.urlopen(f'https://huggingface.co/{REPO}/resolve/{REV}/{name}', timeout=120) as source:
                with temp.open('wb') as dest:
                    shutil.copyfileobj(source, dest)
            if digest(temp) != expected:
                raise ValueError(f'Checksum mismatch for {name}')
            temp.replace(path)
        result.append(path)
    return result


def embeddings(texts, folder, *, offline=False):
    from tokenizers import Tokenizer
    import onnxruntime as ort
    if offline:
        paths = []
        for name, expected in ARTIFACTS.items():
            path = folder / Path(name).name
            if not path.is_file() or digest(path) != expected:
                raise ValueError(f'Missing or corrupt offline encoder file: {name}')
            paths.append(path)
        vocab, graph = paths
    else:
        vocab, graph = fetch(folder)
    tokenizer = Tokenizer.from_file(str(vocab))
    tokenizer.enable_truncation(max_length=128, direction="left")
    config = ort.SessionOptions()
    config.intra_op_num_threads = 2
    config.inter_op_num_threads = 1
    config.enable_cpu_mem_arena = False
    session = ort.InferenceSession(str(graph), sess_options=config, providers=['CPUExecutionProvider'])
    result = []
    for i, text in enumerate(texts):
        # One example at a time keeps dynamic quantization independent across folds.
        token = tokenizer.encode(text)
        ids = np.array([token.ids], dtype=np.int64)
        inputs = dict(input_ids=ids, attention_mask=np.ones_like(ids), token_type_ids=np.zeros_like(ids))
        encoded = session.run(None, {v.name: inputs[v.name] for v in session.get_inputs()})[0]
        assert encoded.shape == (1, ids.shape[1], 384)
        pooled = encoded[0].mean(axis=0)
        result.append(pooled / max(np.linalg.norm(pooled), 1e-12))
        if (i + 1) % 100 == 0:
            print(f'Encoded {i+1} of {len(texts)}', flush=True)
    matrix = np.asarray(result)
    assert np.isfinite(matrix).all()
    return matrix
