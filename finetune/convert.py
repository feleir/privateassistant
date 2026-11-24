#!/usr/bin/env python3
"""Converts a (fine-tuned, merged) Hugging Face checkpoint to a .litertlm file for the app.

Uses Google's documented path, litert-torch's `export_hf` (the exporter behind the litert-community
.litertlm files), and ships the prompt template of the published .litertlm of the same base model
(`--template-from`), which is the template the model was fine-tuned with (see render.py).

  python finetune/convert.py --model out/qwen3-0.6b-home --out out/litertlm \
      --template-from Qwen3-0.6B.litertlm --quant dynamic_wi8_afp32

Needs `pip install litert-torch==0.10.0` (pulls torch, ai-edge-litert, litert-lm-builder). A 0.6B model
needs about 10 GB of RAM and 10-20 minutes on a 4-core CPU.
"""
import argparse
import glob
import os
import shutil
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render import litertlm_metadata  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True, help="merged Hugging Face checkpoint folder")
    ap.add_argument("--out", required=True, help="output folder")
    ap.add_argument("--name", help="file name for the result, default <model folder>.litertlm")
    ap.add_argument("--template-from", help="published .litertlm whose Jinja prompt template to ship")
    ap.add_argument("--quant", default="dynamic_wi8_afp32", help="e.g. dynamic_wi8_afp32 (int8) or dynamic_wi4b32_afp32 (int4)")
    ap.add_argument("--cache-length", type=int, default=2048, help="context; the app asks for 2048")
    ap.add_argument("--prefill-lengths", default="128,512", help="comma separated prefill signature lengths")
    ap.add_argument("--lightweight", action="store_true", help="litert-torch experimental lightweight conversion (less RAM and time)")
    ap.add_argument("--model-type", help="LiteRT-LM model type override, e.g. function_gemma for FunctionGemma")
    ap.add_argument("--set", action="append", default=[], metavar="KEY=VALUE",
                    help="any other export_hf option, e.g. use_bool_mask=true (repeatable)")
    args = ap.parse_args()

    from litert_torch.generative.export_hf import export as hf_export

    os.makedirs(args.out, exist_ok=True)
    extra = {}
    if args.template_from:
        meta = litertlm_metadata(args.template_from)
        if meta.jinja_prompt_template:
            path = os.path.join(args.out, "chat_template.jinja")
            open(path, "w").write(meta.jinja_prompt_template)
            extra["jinja_chat_template_override"] = path
            print(f"shipping the prompt template of {args.template_from}")
    if args.lightweight:
        extra["experimental_lightweight_conversion"] = True
    for kv in args.set:
        key, value = kv.split("=", 1)
        extra[key] = {"true": True, "false": False}.get(value.lower(), int(value) if value.isdigit() else value)
    if args.model_type == "function_gemma":
        # LiteRT-LM formats FunctionGemma prompts itself (as in Google's published file). Shipping the Hugging Face
        # template breaks every conversation: it expects tools as {"type": "function", "function": {...}}.
        extra.setdefault("use_jinja_template", False)
    if args.model_type:
        extra["litert_lm_model_type_override"] = args.model_type
    start = time.time()
    hf_export.export(
        model=args.model,
        output_dir=args.out,
        prefill_lengths=[int(x) for x in args.prefill_lengths.split(",")],
        cache_length=args.cache_length,
        quantization_recipe=args.quant,
        bundle_litert_lm=True,
        **extra,
    )
    produced = sorted(glob.glob(os.path.join(args.out, "*.litertlm")), key=os.path.getmtime)
    if not produced:
        sys.exit("no .litertlm produced")
    name = args.name or (os.path.basename(os.path.normpath(args.model)) + ".litertlm")
    target = os.path.join(args.out, name)
    if produced[-1] != target:
        shutil.move(produced[-1], target)
    print(f"wrote {target} ({os.path.getsize(target) / 1e6:.0f} MB) in {(time.time() - start) / 60:.1f} min")


if __name__ == "__main__":
    main()
