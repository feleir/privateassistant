#!/usr/bin/env python3
"""Renders generated conversations into the exact text a model sees through LiteRT-LM.

LiteRT-LM formats a conversation with the Jinja template stored in the .litertlm file (Qwen 3 and
other "generic" models) or with a built-in formatter matching the Hugging Face template (Gemma and
FunctionGemma files carry no template). Messages are passed the way the app's engine passes them:
the system instruction and tool list from `Assistant`, the request as one user turn, tool calls on
the model turn, tool results as `{"ok", "message"}` objects.

  python finetune/render.py --litertlm-template Qwen3-0.6B.litertlm --tokenizer Qwen/Qwen3-0.6B --data train.jsonl --show 2
"""
import argparse
import json
import re
import subprocess
import sys

import jinja2


def litertlm_metadata(path):
    """Reads the LlmMetadata of a .litertlm file with Google's litert_lm_builder."""
    out = subprocess.run(
        [sys.executable, "-I", "-m", "litert_lm_builder.litertlm_peek_main", "--litertlm_file", path],
        check=True, capture_output=True, text=True,
    ).stdout
    block = out.split("<<<<<<<< start of LlmMetadata", 1)[1].split(">>>>>>>> end of LlmMetadata", 1)[0]
    from google.protobuf import text_format
    from litert_lm_builder.runtime.proto import llm_metadata_pb2

    meta = llm_metadata_pb2.LlmMetadata()
    text_format.Parse(block, meta, allow_unknown_field=True)
    return meta


def _tojson(value, indent=None):
    # Keys keep the order the app sends them in (name, description, parameters).
    return json.dumps(value, ensure_ascii=False, indent=indent)


class Renderer:
    def __init__(self, template=None, hf_tokenizer=None, bos_id=None, flavour="litertlm"):
        self.flavour = flavour
        self.hf = hf_tokenizer
        self.bos_id = bos_id
        if template is not None:
            env = jinja2.Environment(trim_blocks=False, lstrip_blocks=False, keep_trailing_newline=True)
            env.filters["tojson"] = _tojson
            env.globals["raise_exception"] = lambda m: (_ for _ in ()).throw(ValueError(m))
            self.template = env.from_string(template)
        else:
            self.template = None

    @classmethod
    def for_model(cls, base, tokenizer, litertlm_path=None):
        if litertlm_path:
            meta = litertlm_metadata(litertlm_path)
            if meta.jinja_prompt_template:
                return cls(meta.jinja_prompt_template, tokenizer, bos_id=None, flavour="litertlm")
        # No template in the file: LiteRT-LM's built-in formatter follows the model's own template.
        bos = tokenizer.bos_token_id if getattr(tokenizer, "bos_token", None) and "gemma" in base.lower() else None
        return cls(None, tokenizer, bos_id=bos, flavour="hf")

    # ---- message conversion ----------------------------------------------

    @staticmethod
    def _litert_messages(row, upto):
        msgs = [{"role": "system", "content": [{"type": "text", "text": row["system"]}]}]
        for m in row["messages"][:upto]:
            if m["role"] == "user":
                msgs.append({"role": "user", "content": [{"type": "text", "text": m["content"]}]})
            elif m["role"] == "assistant":
                calls = [{"function": {"name": c["name"], "arguments": c["arguments"]}} for c in m.get("tool_calls", [])]
                content = [{"type": "text", "text": m["content"]}] if m.get("content") else []
                msgs.append({"role": "assistant", "content": content, "tool_calls": calls})
            elif m["role"] == "tool":
                msgs.append({"role": "tool", "content": [{"type": "tool_response", "name": m["name"], "response": m["content"]}]})
        return msgs

    @staticmethod
    def _hf_messages(row, upto):
        msgs = [{"role": "system", "content": row["system"]}]
        for m in row["messages"][:upto]:
            if m["role"] == "assistant" and m.get("tool_calls"):
                msgs.append({"role": "assistant", "content": m.get("content") or "", "tool_calls": [
                    {"type": "function", "function": {"name": c["name"], "arguments": c["arguments"]}} for c in m["tool_calls"]]})
            elif m["role"] == "tool":
                # As the app sends it: an object, which the template writes field by field.
                msgs.append({"role": "tool", "name": m["name"], "content": m["content"]})
            else:
                msgs.append({"role": m["role"], "content": m["content"]})
        return msgs

    def render(self, row, upto, generation_prompt, thinking=False):
        if self.flavour == "litertlm":
            return self.template.render(
                messages=self._litert_messages(row, upto), tools=row["tools"],
                add_generation_prompt=generation_prompt, enable_thinking=thinking,
            )
        tools = [{"type": "function", "function": t} for t in row["tools"]]
        return self.hf.apply_chat_template(
            self._hf_messages(row, upto), tools=tools, tokenize=False,
            add_generation_prompt=generation_prompt, enable_thinking=thinking,
        )

    def training_pairs(self, row):
        """(prompt, target) for every assistant turn: prompt as the device renders it, target as the model must write it."""
        pairs = []
        for k, m in enumerate(row["messages"]):
            if m["role"] != "assistant":
                continue
            prompt = self.render(row, k, generation_prompt=True, thinking=False)
            before = self.render(row, k, generation_prompt=False)
            header = self.render(row, k, generation_prompt=True, thinking=True)[len(before):]
            turn = self.render(row, k + 1, generation_prompt=False)
            if not turn.startswith(before):
                raise ValueError("template does not render incrementally")
            body = turn[len(before):]
            if not body.startswith(header):
                raise ValueError(f"unexpected turn header: {body[:40]!r} vs {header!r}")
            target = body[len(header):].rstrip("\n")
            # A tool-call turn may stop at the start of the tool response instead of an end-of-turn token.
            pairs.append((prompt, target))
        return pairs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", required=True)
    ap.add_argument("--tokenizer", required=True)
    ap.add_argument("--litertlm-template")
    ap.add_argument("--show", type=int, default=1)
    ap.add_argument("--count-tokens", action="store_true")
    args = ap.parse_args()
    from transformers import AutoTokenizer

    tok = AutoTokenizer.from_pretrained(args.tokenizer)
    r = Renderer.for_model(args.tokenizer, tok, args.litertlm_template)
    rows = [json.loads(l) for l in open(args.data)]
    for row in rows[: args.show]:
        for prompt, target in r.training_pairs(row):
            print("=" * 30 + " PROMPT (last 600 chars)\n" + prompt[-600:] + "\n" + "-" * 30 + " TARGET\n" + target)
    if args.count_tokens:
        n = [len(tok(p + t)["input_ids"]) for row in rows[:200] for p, t in r.training_pairs(row)]
        n.sort()
        print(f"tokens per turn over {len(n)} turns: median {n[len(n)//2]}, max {n[-1]}")


if __name__ == "__main__":
    main()
