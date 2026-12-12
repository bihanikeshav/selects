"""Build the app's models for any Android phone: the original weights, unchanged in size and shape,
as LiteRT files with half-precision weights. Each is compared with its PyTorch original on photos.

    python build.py out [model ...]
"""
import hashlib
import json
import math
import sys
import traceback
from pathlib import Path

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
from PIL import Image, ImageOps

HERE = Path(__file__).parent
TOKENIZER = HERE.parent / "app/src/test/resources/siglip_tokenizer.json"
SIGLIP = "google/siglip2-base-patch16-224"
VERSION = "2026.12"


def photos():
    from skimage import data

    return [Image.fromarray(getattr(data, n)()).convert("RGB") for n in ("astronaut", "chelsea", "coffee", "rocket", "colorwheel")]


def image(im, size, fit):
    """As the app does it: a 512 px thumbnail, then a centre crop or the whole frame squashed."""
    im = im.copy()
    im.thumbnail((512, 512), Image.LANCZOS)
    im = ImageOps.fit(im, (size, size), Image.BILINEAR) if fit == "crop" else im.resize((size, size), Image.BILINEAR)
    return torch.from_numpy(np.asarray(im).copy()).permute(2, 0, 1)[None].float() / 255


class Wrap(nn.Module):
    def __init__(self, model, run):
        super().__init__()
        self.model = model
        self.run = run

    def forward(self, x):
        return self.run(self.model, x)


# ---- The same layers, written the way phone graphics chips can run them ----------------------------
# Their driver takes one batch at a time and no tensor without one, while the converter turns twelve
# attention heads into a batch of twelve. Same weights, same numbers (checked below).


class Gelu(nn.Module):
    def forward(self, x):
        return F.gelu(x, approximate="tanh")


class Norm(nn.Module):
    """A graphics chip counts in half precision, which ends at 65504. The squares in here went up to
    985000, and the answers were nonsense. [tame] finds how much smaller they must be made first."""

    def __init__(self, old):
        super().__init__()
        self.weight, self.bias, self.eps, self.scale = old.weight, old.bias, old.eps, 1.0

    def forward(self, x):
        d = (x - x.mean(-1, keepdim=True)) * self.scale
        return d * torch.rsqrt((d * d).mean(-1, keepdim=True) + self.eps * self.scale**2) * self.weight + self.bias


class Pool(nn.Module):
    """ResNet's 3 x 3 pooling. The edges are filled with 0 and not minus infinity, which half precision
    and some drivers do not take; after a ReLU nothing is below 0, so it comes to the same."""

    def forward(self, x):
        return F.max_pool2d(F.pad(x, (1, 1, 1, 1)), 3, 2)


def tame(model, xs):
    """Sets each [Norm]'s scale, a power of two, so the sum of its squares stays below 4096 on [xs]."""
    most = {}

    def look(m, given, _):
        d = given[0] - given[0].mean(-1, keepdim=True)
        most[m] = max(most.get(m, 0.0), float((d * d).sum(-1).max()))

    hooks = [m.register_forward_hook(look) for m in model.modules() if isinstance(m, Norm)]
    with torch.no_grad():
        for x in xs:
            model(x)
    for h in hooks:
        h.remove()
    for m, top in most.items():
        m.scale = min(1.0, 2.0 ** math.floor(math.log2(math.sqrt(4096 / top))))
    return model


def plain(side):
    """All black and all white: the photos that leave a model the least to work with."""
    return [torch.full((1, 3, side, side), v) for v in (0.0, 1.0)]


def survives_half(model, xs, limit):
    """The whole model in half precision, as a graphics chip runs it, against itself in full."""
    import copy

    small = copy.deepcopy(model).half()
    for m in small.modules():
        for k, v in vars(m).items():
            if isinstance(v, torch.Tensor) and v.is_floating_point():
                setattr(m, k, v.half())
    with torch.no_grad():
        worst = max(float((small(x.half()).float() - model(x)).abs().max()) for x in xs)
    print("  in half precision, largest difference", worst, flush=True)
    assert worst < limit, f"Half precision changes the answers by {worst}"


class Heads(nn.Module):
    """Attention over [1, tokens, width], one head after another."""

    def __init__(self, heads, q, k, v, out):
        super().__init__()
        self.heads, self.q, self.k, self.v, self.out = heads, q, k, v, out

    @classmethod
    def of(cls, old):
        if hasattr(old, "q_proj") and isinstance(old.q_proj, nn.Linear):
            return cls(old.num_heads, old.q_proj, old.k_proj, old.v_proj, old.out_proj)
        width = old.embed_dim
        parts = []
        for i in range(3):
            linear = nn.Linear(width, width)
            linear.weight.data = old.in_proj_weight.data[i * width : (i + 1) * width].clone()
            linear.bias.data = old.in_proj_bias.data[i * width : (i + 1) * width].clone()
            parts.append(linear)
        return cls(old.num_heads, *parts, old.out_proj)

    def forward(self, query=None, key=None, value=None, **kwargs):
        query = kwargs.get("hidden_states", query)
        key = query if key is None else key
        q, k, v = self.q(query), self.k(key), self.v(key if value is None else value)
        size = q.shape[-1] // self.heads
        done = []
        for h in range(self.heads):
            at = slice(h * size, (h + 1) * size)
            score = torch.bmm(q[:, :, at], k[:, :, at].transpose(1, 2)) * size**-0.5
            done.append(torch.bmm(torch.softmax(score, dim=-1), v[:, :, at]))
        return self.out(torch.cat(done, dim=-1)), None


def friendly(net):
    """Swaps every norm and attention in [net] for the ones above."""
    for module in list(net.modules()):
        for name, child in list(module.named_children()):
            if isinstance(child, nn.LayerNorm):
                setattr(module, name, Norm(child))
            elif isinstance(child, nn.MultiheadAttention) or type(child).__name__ == "SiglipAttention":
                setattr(module, name, Heads.of(child))
            elif isinstance(child, nn.GELU):
                setattr(module, name, Gelu())
        if getattr(module, "activation", None) is F.gelu:
            module.activation = Gelu()
    return net


def unit(x):
    """Length 1, by way of the mean: the converter would turn the plain form into a step graphics chips lack."""
    return x * torch.rsqrt((x * x).mean(-1, keepdim=True)) * x.shape[-1] ** -0.5


def same(new, old, xs, limit):
    with torch.no_grad():
        worst = max(float((new(x) - old(x)).abs().max()) for x in xs)
    print("  rewritten against the original, largest difference", worst, flush=True)
    assert worst < limit, worst


class SiglipImage(nn.Module):
    def __init__(self, m):
        super().__init__()
        m = getattr(m, "vision_model", m)
        self.patch, self.layers, self.post, self.head = m.embeddings.patch_embedding, m.encoder.layers, m.post_layernorm, m.head
        self.position = nn.Parameter(m.embeddings.position_embedding.weight.data[None].clone())
        # The last step asks one fixed question of every token.
        self.question = nn.Parameter(self.head.attention.q(self.head.probe).detach()[0].clone())

    def pool(self, x):
        """The same attention, with the fixed side as the weights of a dense layer: graphics chips do
        not multiply by a fixed matrix in any other form."""
        a = self.head.attention
        k, v = a.k(x), a.v(x)
        size = k.shape[-1] // a.heads
        done = []
        for h in range(a.heads):
            at = slice(h * size, (h + 1) * size)
            score = F.linear(k[:, :, at], self.question[:, at]) * size**-0.5
            done.append(torch.bmm(torch.softmax(score.transpose(1, 2), dim=-1), v[:, :, at]))
        return a.out(torch.cat(done, dim=-1))

    def forward(self, image):
        x = self.patch(image * 2 - 1)
        x = x.reshape(1, x.shape[1], -1).transpose(1, 2) + self.position
        for layer in self.layers:
            x = x + layer.self_attn(layer.layer_norm1(x))[0]
            x = x + layer.mlp(layer.layer_norm2(x))
        x = self.pool(self.post(x))
        x = x + self.head.mlp(self.head.layernorm(x))
        return unit(x).reshape(1, -1)


def siglip2_image():
    import copy

    from transformers import SiglipVisionModel

    m = SiglipVisionModel.from_pretrained(SIGLIP, attn_implementation="eager").eval()
    xs = [image(p, 224, "crop") for p in photos()]
    old = Wrap(copy.deepcopy(m), lambda m, x: F.normalize(m(pixel_values=x * 2 - 1).pooler_output, dim=-1))
    new = tame(SiglipImage(friendly(m)).eval(), xs + plain(224))
    same(new, old, xs, 1e-4)
    survives_half(new, xs + plain(224), 0.01)
    return new, xs


def siglip2_text():
    import sentencepiece as spm
    from huggingface_hub import hf_hub_download
    from transformers import SiglipTextModel

    m = SiglipTextModel.from_pretrained(SIGLIP, attn_implementation="eager").eval()
    w = Wrap(m, lambda m, x: F.normalize(m(input_ids=x).pooler_output, dim=-1))
    sp = spm.SentencePieceProcessor(hf_hub_download(SIGLIP, "tokenizer.model"))
    old = {sp.id_to_piece(i): i for i in range(sp.get_piece_size())}
    # The app's smaller vocabulary: English, Hindi and Hinglish words keep their exact meaning.
    ids = [old[p[0]] for p in json.loads(TOKENIZER.read_text(encoding="utf-8"))["pieces"]]
    new = {o: i for i, o in enumerate(ids)}
    texts = ["a camel in the desert", "sunset over the mountains", "two friends smiling", "birthday cake with candles", "food on a plate"]

    def tokens(t):
        return (sp.encode(t.lower())[:63] + [1] + [0] * 64)[:64]

    with torch.no_grad():
        full = [w(torch.tensor([tokens(t)], dtype=torch.int32)) for t in texts]
        table = m.get_input_embeddings()
        small = nn.Embedding(len(ids), table.weight.shape[1])
        small.weight.data = table.weight.data[ids].clone()
        m.set_input_embeddings(small)
        xs = [torch.tensor([[new[i] for i in tokens(t)]], dtype=torch.int32) for t in texts]
        worst = min(float((w(x) * y).sum()) for x, y in zip(xs, full))
        assert worst > 0.99999, worst
        before = [w(x) for x in xs]
        friendly(m)
        worst = min(float((w(x) * y).sum()) for x, y in zip(xs, before))
    assert worst > 0.99999, worst
    return w, xs


class Topiq(nn.Module):
    """pyiqa's CFANet for one 448 x 448 photo, tokens as [1, count, width]."""

    def __init__(self, net, levels):
        super().__init__()
        self.net = net
        self.side = levels[-1].shape[2]
        position = torch.cat((net.h_emb.repeat(1, 1, 1, net.w_emb.shape[3]), net.w_emb.repeat(1, 1, net.h_emb.shape[2], 1)), dim=1)
        position = F.interpolate(position, size=(self.side, self.side), mode="bicubic", align_corners=False)
        self.position = nn.Parameter(position.flatten(2).transpose(1, 2).detach().clone())

    def forward(self, x):
        net = self.net
        tokens = []
        levels = net.semantic_model((x - net.default_mean) / net.default_std)
        for i in reversed(range(len(levels))):
            f = net.weight_pool[i](levels[i])
            if f.shape[2] > self.side:
                f = F.avg_pool2d(f, f.shape[2] // self.side)
            f = net.dim_reduce[i](f)
            f = f.reshape(1, f.shape[1], -1).transpose(1, 2) + self.position
            tokens.append(net.sa_attn_blks[i](f))
        query = tokens[0]
        for i, other in enumerate(tokens[1:]):
            query = net.attn_blks[i](query, other)
        return net.score_linear(net.attn_pool(query).mean(1, keepdim=True)).reshape(1, 1)


def topiq_quality():
    import copy

    import pyiqa

    net = pyiqa.create_metric("topiq_nr-spaq", device="cpu").net.eval()
    # The photo arrives at the model's size, so its own resizing is off.
    net.test_img_size = None
    xs = [image(p, 448, "squash") for p in photos()]
    old = Wrap(copy.deepcopy(net), lambda m, x: m(x).reshape(1, 1))
    with torch.no_grad():
        levels = net.semantic_model(xs[0])
    net.semantic_model.maxpool = Pool()
    new = tame(Topiq(friendly(net), levels).eval(), xs + plain(448))
    same(new, old, xs, 1e-3)
    survives_half(new, xs + plain(448), 0.01)
    return new, xs


def qualcomm(name):
    import importlib

    return importlib.import_module(f"qai_hub_models.models.{name}").Model.from_pretrained().eval()


def face_detect():
    grey = torch.tensor([0.2125, 0.7154, 0.0721]).view(1, 3, 1, 1)  # skimage's rgb2gray, as in Qualcomm's demo

    def run(m, x):
        faces, box, landmarks = m((x * grey).sum(1, keepdim=True))
        # One output: how likely a face is, its box, its five landmarks.
        return torch.cat([faces if m.phase == "test" else torch.sigmoid(faces), box, landmarks], dim=1)

    xs = [image(p, 1024, "squash") for p in photos()]
    w = Wrap(qualcomm("face_det_lite"), run)
    with torch.no_grad():
        best = [float(w(x)[0, 0].max()) for x in xs]
    # The first test photo is a portrait, the third a cup of coffee.
    assert w(xs[0]).shape == (1, 15, 128, 128) and best[0] > 0.6 > best[2], best
    return w, xs


def face_embed():
    # The face and its mirror image together, as one identity.
    return Wrap(qualcomm("cavaface"), lambda m, x: F.normalize(m(x) + m(torch.flip(x, [3])), dim=-1)), [image(p, 112, "crop") for p in photos()]


def face_attrib():
    # Left eye open, right eye open, glasses, mask, sunglasses: the order the app reads.
    return Wrap(qualcomm("face_attrib_net"), lambda m, x: m.forward_intermediate(x)[1]), [image(p, 128, "crop") for p in photos()]


MODELS = {"siglip2-image": siglip2_image, "siglip2-text": siglip2_text, "topiq-quality": topiq_quality, "face-detect": face_detect, "face-embed": face_embed, "face-attrib": face_attrib}


def keep_dimensions(model):
    """The converter lets a dense layer drop the leading 1 of [1, tokens, width] when what follows
    would stretch it back. Graphics chips cannot stretch, so the 1 stays."""
    from ai_edge_litert import schema_py_generated as schema

    count = 0
    kind = [max(c.builtinCode, c.deprecatedBuiltinCode) for c in model.operatorCodes]
    for graph in model.subgraphs:
        users = {}
        for op in graph.operators:
            for t in op.inputs:
                users.setdefault(int(t), []).append(kind[op.opcodeIndex])
        for op in graph.operators:
            code = model.operatorCodes[op.opcodeIndex]
            if max(code.builtinCode, code.deprecatedBuiltinCode) != schema.BuiltinOperator.FULLY_CONNECTED or op.builtinOptions.keepNumDims:
                continue
            given, made = graph.tensors[op.inputs[0]], graph.tensors[op.outputs[0]]
            # Only where the result is added to something: other steps count dimensions from the front.
            if len(made.shape) >= len(given.shape) or set(users.get(int(op.outputs[0]), [])) != {schema.BuiltinOperator.ADD}:
                continue
            made.shape = np.array([*given.shape[:-1], made.shape[-1]], np.int32)
            made.shapeSignature = None
            op.builtinOptions.keepNumDims = True
            code.version = max(code.version, 2)
            count += 1
    print(f"  {count} dense layers keep their dimensions", flush=True)


def keep_means(model):
    """The converter turns "mean, kept as [1, tokens, 1]" into a mean that drops the last dimension and
    a reshape that brings it back. Graphics chips lay the dropped one out differently: on real phones
    the first number came out right and the rest were garbage. So the 1 stays throughout."""
    from ai_edge_litert import schema_py_generated as schema

    B = schema.BuiltinOperator
    kind = [max(c.builtinCode, c.deprecatedBuiltinCode) for c in model.operatorCodes]
    count = 0
    for graph in model.subgraphs:
        users = {}
        for op in graph.operators:
            for t in op.inputs:
                users.setdefault(int(t), []).append(op)

        def scalar(t):
            return int(np.prod(graph.tensors[t].shape if graph.tensors[t].shape is not None else [])) == 1

        for op in graph.operators:
            if kind[op.opcodeIndex] not in (B.MEAN, B.SUM) or op.builtinOptions.keepDims:
                continue
            given, at = list(map(int, graph.tensors[op.inputs[0]].shape)), int(op.outputs[0])
            kept = [*given[:-1], 1]
            if len(given) != 3 or list(map(int, graph.tensors[at].shape)) != given[:-1]:
                continue
            # Through steps that go number by number, up to the reshape that restores the 1.
            chain = [at]
            while True:
                after = users.get(chain[-1], [])
                assert len(after) == 1, "A mean that loses a dimension is used in more than one place"
                step = after[0]
                if kind[step.opcodeIndex] == B.RESHAPE:
                    assert list(map(int, graph.tensors[step.outputs[0]].shape)) == kept
                    break
                others = [int(t) for t in step.inputs if int(t) != chain[-1]]
                assert kind[step.opcodeIndex] in (B.ADD, B.MUL, B.RSQRT, B.SQRT) and all(map(scalar, others))
                chain.append(int(step.outputs[0]))
            for t in chain:
                graph.tensors[t].shape = np.array(kept, np.int32)
                graph.tensors[t].shapeSignature = None
            op.builtinOptions.keepDims = True
            count += 1
    print(f"  {count} means keep their dimensions", flush=True)


def keep_products(model):
    """Before a matrix product the converter drops the leading 1 of the second matrix, [1, tokens, width].
    Graphics chips then take its rows for separate pictures: on real phones every attention head came
    out wrong from there on. So the product takes the matrix as it was."""
    from ai_edge_litert import schema_py_generated as schema

    B = schema.BuiltinOperator
    kind = [max(c.builtinCode, c.deprecatedBuiltinCode) for c in model.operatorCodes]
    count = 0
    for graph in model.subgraphs:
        made = {int(t): op for op in graph.operators for t in op.outputs}
        for op in graph.operators:
            if kind[op.opcodeIndex] != B.BATCH_MATMUL:
                continue
            for side in (0, 1):
                flat = int(op.inputs[side])
                step = made.get(flat)
                if step is None or kind[step.opcodeIndex] != B.RESHAPE:
                    continue
                whole = int(step.inputs[0])
                if list(map(int, graph.tensors[whole].shape)) == [1, *map(int, graph.tensors[flat].shape)]:
                    op.inputs[side] = whole
                    count += 1
        # Reshapes nothing reads any more.
        read = {int(t) for op in graph.operators for t in op.inputs} | {int(t) for t in graph.outputs}
        graph.operators = [op for op in graph.operators if kind[op.opcodeIndex] != B.RESHAPE or int(op.outputs[0]) in read]
    print(f"  {count} matrix products take their input whole", flush=True)


def half(path, out):
    """Weights as 16-bit floats: half the download, and what phone graphics chips compute in anyway."""
    import copy

    from ai_edge_litert import schema_py_generated as schema
    from ai_edge_litert.tools import flatbuffer_utils

    model = flatbuffer_utils.read_model(str(path))
    keep_dimensions(model)
    keep_means(model)
    keep_products(model)
    code = schema.OperatorCodeT()
    code.builtinCode = code.deprecatedBuiltinCode = schema.BuiltinOperator.DEQUANTIZE
    code.version = 3  # The first version that reads 16-bit floats.
    model.operatorCodes.append(code)
    count = 0
    for graph in model.subgraphs:
        start = []
        produced = {t for op in graph.operators for t in op.outputs} | set(graph.inputs)
        for index in range(len(graph.tensors)):
            tensor = graph.tensors[index]
            data = model.buffers[tensor.buffer].data
            if tensor.type != schema.TensorType.FLOAT32 or index in produced or data is None or len(data) < 4096:
                continue
            small = copy.copy(tensor)
            small.name = tensor.name + b"_half"
            small.type = schema.TensorType.FLOAT16
            buffer = schema.BufferT()
            values = np.frombuffer(bytes(data), np.float32)
            assert np.abs(values).max() < 65504, tensor.name
            buffer.data = np.frombuffer(values.astype(np.float16).tobytes(), np.uint8)
            model.buffers.append(buffer)
            small.buffer = len(model.buffers) - 1
            graph.tensors.append(small)
            tensor.buffer = 0
            op = schema.OperatorT()
            op.opcodeIndex = len(model.operatorCodes) - 1
            op.inputs, op.outputs = [len(graph.tensors) - 1], [index]
            start.append(op)
        graph.operators = start + list(graph.operators)
        count += len(start)
    # What the old tensors pointed at is no longer used by any of them.
    used = {t.buffer for g in model.subgraphs for t in g.tensors} | {m.buffer for m in model.metadata or []}
    for i, buffer in enumerate(model.buffers):
        if i not in used:
            buffer.data = None
    flatbuffer_utils.write_model(model, str(out))
    print(f"  {count} weight tables halved", flush=True)


def graphics_rules(path):
    """What the graphics driver turns down, from its source and its logs on real phones. One such step
    sends the whole model to the main processor, ten times slower."""
    from ai_edge_litert import schema_py_generated as schema
    from ai_edge_litert.tools import flatbuffer_utils

    names = {v: k for k, v in vars(schema.BuiltinOperator).items() if isinstance(v, int)}
    model = flatbuffer_utils.read_model(str(path))
    graph = model.subgraphs[0]

    def kind(op):
        code = model.operatorCodes[op.opcodeIndex]
        return names[max(code.builtinCode, code.deprecatedBuiltinCode)]

    live = {int(t) for t in graph.inputs} | {int(t) for op in graph.operators if kind(op) != "DEQUANTIZE" for t in op.outputs}
    trouble = []
    for op in graph.operators:
        name, shapes = kind(op), [list(map(int, graph.tensors[t].shape)) for t in op.inputs if t >= 0]
        if name == "L2_NORMALIZATION":
            trouble.append(name)
        if name == "BATCH_MATMUL" and (not all(int(t) in live for t in op.inputs) or any(len(s) < 3 or s[0] != 1 for s in shapes)):
            trouble.append(f"{name} {shapes}")
        if name in ("MEAN", "SUM") and not op.builtinOptions.keepDims and len(shapes[0]) == 3:
            trouble.append(f"{name} {shapes[0]} that drops a dimension")
        if name in ("ADD", "SUB", "MUL") and min(map(len, shapes)) >= 2 and len(set(map(len, shapes))) > 1:
            trouble.append(f"{name} {shapes}")
    for op in graph.operators:
        if kind(op) == "PADV2":
            trouble.append("PADV2")
    assert not trouble, f"{len(trouble)} steps graphics chips turn down: {trouble[:4]}"
    print("  follows the graphics chips' rules", flush=True)


def run_tflite(path, xs):
    from ai_edge_litert.interpreter import Interpreter

    it = Interpreter(str(path), num_threads=4)
    it.allocate_tensors()
    i, o = it.get_input_details(), it.get_output_details()
    print("  in", [(d["shape"].tolist(), d["dtype"].__name__) for d in i], "out", [(d["shape"].tolist(), d["dtype"].__name__) for d in o], flush=True)
    res = []
    for x in xs:
        it.set_tensor(i[0]["index"], x.numpy().astype(i[0]["dtype"]))
        it.invoke()
        res.append(it.get_tensor(o[0]["index"]).copy())
    return res


def main():
    import litert_torch

    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    report, failed = {}, []
    for name in sys.argv[2:] or MODELS:
        try:
            print("==", name, flush=True)
            model, xs = MODELS[name]()
            model = model.eval()
            with torch.no_grad():
                want = [model(x) for x in xs]
            if isinstance(want[0], (tuple, list)):
                raise TypeError(f"{name} has {len(want[0])} outputs")
            full = out / f"{name}-full.tflite"
            litert_torch.convert(model, (xs[0],)).export(str(full))
            final = out / f"{name}.tflite"
            half(full, final)
            if name in ("siglip2-image", "topiq-quality"):
                graphics_rules(final)
            got = run_tflite(final, xs)
            diff = max(float(np.abs(g - w.numpy()).max()) for g, w in zip(got, want))
            cos = min(float((g.ravel() * w.numpy().ravel()).sum() / np.linalg.norm(g) / np.linalg.norm(w.numpy())) for g, w in zip(got, want))
            report[name] = {"bytes": final.stat().st_size, "max_difference": diff, "min_cosine": cos, "sha256": hashlib.sha256(final.read_bytes()).hexdigest()}
            print("  ", report[name], "first values", [round(float(g.ravel()[0]), 4) for g in got], [round(float(w.numpy().ravel()[0]), 4) for w in want], flush=True)
            assert cos > 0.9999, f"{name} does not match its original: {cos}"
            np.savez(out / f"{name}-check.npz", **{f"x{i}": x.numpy() for i, x in enumerate(xs)}, **{f"y{i}": w.numpy() for i, w in enumerate(want)})
            full.unlink()
        except Exception:
            traceback.print_exc()
            failed.append(name)
    (out / "report.json").write_text(json.dumps(report, indent=2))
    if failed:
        sys.exit(f"Failed: {failed}")


if __name__ == "__main__":
    main()
