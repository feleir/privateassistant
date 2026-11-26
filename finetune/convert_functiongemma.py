#!/usr/bin/env python3
"""Converts a (fine-tuned) FunctionGemma 270M checkpoint to .litertlm the way Google's own fine-tuning notebook does
(gemma-cookbook, "Finetune FunctionGemma 270M for Mobile Actions"): litert-torch's hand-written Gemma 3 270M model,
transposed KV cache, mask as an input, int8 weights, a FunctionGemma model type and the two stop tokens.

Runs on macOS arm64 (checked on an M2, November 2026) as well as Linux, in its own venv:

  uv python install 3.12
  "$(uv python find --managed-python 3.12)" -m venv ~/.cache/privateassistant-convert-venv
  ~/.cache/privateassistant-convert-venv/bin/pip install "torch==2.10.0" "transformers==5.24.0" "litert-torch==0.10.0" \
      "litert-lm-builder==0.18.1" "jax==0.8.3" "jaxlib==0.8.3" sentencepiece
  ~/.cache/privateassistant-convert-venv/bin/python finetune/convert_functiongemma.py --model out/fg-merged --out out/litertlm

Do not install TensorFlow beside it on macOS: its bundled LLVM and litert-converter's collide on import ("Option
'info-output-file' registered more than once"). litert-torch only needs TensorFlow's flatbuffer schema module, which
ai-edge-litert also ships; it is aliased below when TensorFlow is absent.

Context: the default 1,024 tokens (prefill 256) fits the ~150-token compact prompt with room for a few earlier
exchanges, and is what Google's recipe uses; the app's Gemma 4 engine asks for 4,096, which this file then refuses and
the engine falls back to the file's own size (llmeval's engine does the same).
"""
import argparse
import importlib
import importlib.machinery
import importlib.util
import os
import sys
import tempfile
import time
import types


def alias_tensorflow_schema():
    """litert_torch.generative.layers.lora imports tensorflow.lite.python.schema_py_generated; nothing else is needed."""
    if importlib.util.find_spec("tensorflow") is not None:
        return
    schema = importlib.import_module("ai_edge_litert.schema_py_generated")
    for name in ["tensorflow", "tensorflow.lite", "tensorflow.lite.python"]:
        module = types.ModuleType(name)
        module.__spec__ = importlib.machinery.ModuleSpec(name, None, is_package=True)
        module.__path__ = []
        sys.modules[name] = module
    sys.modules["tensorflow.lite.python.schema_py_generated"] = schema
    sys.modules["tensorflow.lite.python"].schema_py_generated = schema


# As in Google's notebook: BOS 2, stop on end of turn or on the start of a function response.
METADATA = """start_token: { token_ids: { ids: [ 2 ] } }
stop_tokens: { token_str: "<end_of_turn>" }
stop_tokens: { token_str: "<start_function_response>" }
llm_model_type: { function_gemma: {} }
"""


def prefill_lengths(spec):
    """"256" -> 256; "32,64,128,256" -> [32, 64, 128, 256] (litert-torch takes an int or a list)."""
    lengths = sorted({int(x) for x in str(spec).split(",") if x.strip()})
    if not lengths or lengths[0] <= 0:
        raise ValueError(f"bad --prefill {spec!r}")
    return lengths[0] if len(lengths) == 1 else lengths


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True, help="merged Hugging Face checkpoint folder (safetensors + tokenizer.model)")
    ap.add_argument("--out", required=True, help="output folder")
    ap.add_argument("--name", default="functiongemma-home", help="file name prefix")
    ap.add_argument(
        "--prefill", default="256",
        help="prefill length, or several comma-separated (e.g. 32,64,128,256): LiteRT-LM pads each prompt chunk to a "
             "prefill signature, so with only 256 a 35-token request costs a 256-token prefill (docs/MODEL-PLAN.md, "
             "\"Replacing Gemma 4: resident models\")",
    )
    ap.add_argument("--context", type=int, default=1024)
    ap.add_argument("--quant", default="dynamic_int8")
    args = ap.parse_args()

    alias_tensorflow_schema()
    from litert_torch.generative.examples.gemma3 import gemma3
    from litert_torch.generative.layers import kv_cache
    from litert_torch.generative.utilities import converter
    from litert_torch.generative.utilities.export_config import ExportConfig

    tokenizer = os.path.join(args.model, "tokenizer.model")
    if not os.path.exists(tokenizer):
        sys.exit(f"{tokenizer} is missing: save the tokenizer with the merged model (train.py does)")
    os.makedirs(args.out, exist_ok=True)
    start = time.time()
    model = gemma3.build_model_270m(args.model)
    config = ExportConfig()
    config.kvcache_layout = kv_cache.KV_LAYOUT_TRANSPOSED
    config.mask_as_input = True
    with tempfile.NamedTemporaryFile("w", suffix=".textproto", delete=False) as f:
        f.write(METADATA)
        metadata = f.name
    converter.convert_to_litert(
        model,
        output_path=args.out,
        output_name_prefix=args.name,
        prefill_seq_len=prefill_lengths(args.prefill),
        kv_cache_max_len=args.context,
        quantize=args.quant,
        export_config=config,
        tokenizer_model_path=tokenizer,
        base_llm_metadata_path=metadata,
        output_format="litertlm",
    )
    produced = sorted((os.path.join(args.out, n) for n in os.listdir(args.out) if n.endswith(".litertlm")), key=os.path.getmtime)
    if not produced:
        sys.exit("no .litertlm produced")
    print(f"wrote {produced[-1]} ({os.path.getsize(produced[-1]) / 1e6:.0f} MB) in {(time.time() - start) / 60:.1f} min")


if __name__ == "__main__":
    main()
