"""Shared reader for Rime octagram data used by the predictor and model trainer."""
import struct
import sys


def gram_ngrams(path):
    """Every key of a librime-octagram model with its value: {bytes: int}.

    The file is librime's MappedFile: a header (format name, checksum, size of the double array,
    offset to it), then a darts-clone double array whose keys are the n-grams in octagram's own
    encoding. darts-clone cannot list a node's children, so the whole trie is walked breadth
    first, every possible byte tried for every node of a level at once (with numpy).
    """
    try:
        import numpy as np
    except ImportError:
        sys.exit("gen_predict.py: numpy is needed to read the grammar model (pip install numpy)")
    b = open(path, "rb").read()
    if not b.startswith(b"Rime::Grammar/"):
        sys.exit(f"gen_predict.py: {path} is not a librime-octagram model")
    size, = struct.unpack_from("<I", b, 36)
    off, = struct.unpack_from("<i", b, 40)
    a = np.frombuffer(b, dtype="<u4", count=size, offset=40 + off).astype(np.int64)
    n = len(a)
    offset = (a >> 10) << ((a & (1 << 9)) >> 6)
    label = a & 0x800000FF
    has_leaf = (a >> 8) & 1
    frontier, keys = np.array([0]), [b""]
    found = {}
    while len(frontier):
        leaf = has_leaf[frontier] == 1
        at = frontier[leaf]
        values = (a[at ^ offset[at]] & 0x7FFFFFFF).tolist()
        for i, v in zip(np.nonzero(leaf)[0].tolist(), values):
            found[keys[i]] = v
        base = frontier ^ offset[frontier]
        next_nodes, next_keys = [], []
        for c in range(1, 256):
            child = base ^ c
            ok = child < n
            hit = np.zeros(len(child), bool)
            hit[ok] = label[child[ok]] == c
            if hit.any():
                sel = np.nonzero(hit)[0]
                next_nodes.append(child[sel])
                cb = bytes([c])
                next_keys.extend(keys[i] + cb for i in sel.tolist())
        if not next_nodes:
            break
        frontier, keys = np.concatenate(next_nodes), next_keys
    return found


def gram_decode(b):
    """octagram's encoding back to text; None for a key with characters outside U+4000-U+9FFF and
    ASCII (their encoding cannot be read back), which 联想 does not need."""
    out, i = [], 0
    while i < len(b):
        c = b[i]
        if c < 0x80:
            out.append(chr(c)); i += 1
        elif c == 0xE1:
            out.append(chr((b[i + 1] - 0x40) << 8)); i += 2
        elif (c & 0xF0) == 0xE0:
            return None
        else:
            out.append(chr(((c - 0x40) << 8) | b[i + 1])); i += 2
    return "".join(out)
