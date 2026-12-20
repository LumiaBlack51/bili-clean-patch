"""Convert the SSN v1.6 encoder to the 34 s graph expected by htp_probe.cpp."""
from tempfile import TemporaryDirectory
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
from onnx import helper, numpy_helper as nh

FRAMES = 567  # 34 s after SSN feature extraction and LFR stacking


def cpu(model, inputs, optimized=None):
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = 2
    opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
    if optimized:
        opts.optimized_model_filepath = str(optimized)
    return ort.InferenceSession(model, opts, providers=["CPUExecutionProvider"]).run(None, inputs)[0]


def convert(src: Path, dest: Path):
    model = onnx.load(src)
    g = model.graph
    g.input[0].CopyFrom(helper.make_tensor_value_info("speech", 1, [1, FRAMES, 560]))
    g.output[0].CopyFrom(helper.make_tensor_value_info("encoder_out", 1, [1, FRAMES, 512]))
    del g.input[1]
    length = np.array([FRAMES], dtype=np.int32)
    g.initializer.append(nh.from_array(length, "speech_lengths"))
    x = np.random.default_rng(734).standard_normal((1, FRAMES, 560), dtype=np.float32)
    with TemporaryDirectory(dir=dest.parent) as temp:
        folded = Path(temp) / "folded.onnx"
        cpu(model.SerializeToString(), {"speech": x}, folded)
        model = onnx.load(folded)

    g = model.graph
    arrays = {init.name: nh.to_array(init) for init in g.initializer}
    aliases, nodes = {}, []
    for node in g.node:
        for index, name in enumerate(node.input):
            node.input[index] = aliases.get(name, name)
        # With full windows the padding mask becomes a constant.
        inputs = node.input
        if node.op_type == "Where" and inputs[0] in arrays and not np.any(arrays[inputs[0]]):
            aliases[node.output[0]] = inputs[2]
            continue
        if node.op_type == "Mul" and inputs[1] in arrays and np.all(arrays[inputs[1]] == 1):
            aliases[node.output[0]] = inputs[0]
            continue
        # HTP cannot lower the first K=560 input in 128-element blocks.
        # Expand only this projection and leave the other 55 packed.
        if node.op_type == "MatMulNBits":
            attr = {a.name: a.i for a in node.attribute}
            k, block = attr["K"], attr["block_size"]
            if k % block:
                if (k, block, attr["bits"], len(inputs)) != (560, 128, 8, 3):
                    raise ValueError("Unexpected packed weight format")
                n = attr["N"]
                weight = arrays[inputs[1]].reshape(n, -1, block).astype(np.float32) - 128
                weight *= arrays[inputs[2]].reshape(n, -1, 1)
                name = inputs[1] + "_fp"
                g.initializer.append(nh.from_array(weight.reshape(n, -1)[:, :k].T.copy(), name))
                del inputs[1:]
                inputs.append(name)
                del node.attribute[:]
                node.op_type, node.domain = "MatMul", ""
        nodes.append(node)
    del g.node[:]
    g.node.extend(nodes)
    del g.value_info[:]
    used = {name for node in nodes for name in node.input}
    domains = {node.domain for node in nodes}
    for items, keep in ((g.initializer, lambda i: i.name in used),
                        (model.opset_import, lambda i: i.domain in domains)):
        for i in reversed(range(len(items))):
            if not keep(items[i]):
                del items[i]
    onnx.checker.check_model(model)
    expected = cpu(str(src), {"speech": x, "speech_lengths": length})
    actual = cpu(model.SerializeToString(), {"speech": x})
    mae = np.mean(np.abs(actual - expected))
    if actual.shape != (1, FRAMES, 512) or not mae < 0.001:
        raise ValueError(f"Encoder output mismatch: {mae=}")
    print(f"CPU graph conversion MAE {mae:.6g}")
    onnx.save(model, dest)
