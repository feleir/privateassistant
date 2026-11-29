#!/usr/bin/env python3
"""Stages the project's own models for Hugging Face, checks every file, and uploads only when told to.

    python3 -I finetune/publish_hf.py                          # dry run: stage, check, print the plan; no network
    python3 -I finetune/publish_hf.py --model talker           # one target (command, functiongemma, talker, functiongemma-data)
    python3 -I finetune/publish_hf.py --check-only             # hashes and cards only, nothing staged
    ~/.cache/privateassistant-finetune-venv/bin/python -I finetune/publish_hf.py --upload --hf-user NAME --repo-url URL [--private]

docs/PUBLISHING-MODELS.md says what is published, under which licence, and what the owner does first. Nothing is
uploaded without --upload (the owner said go, and the first upload was made, on 29 November 2026).

The dry run needs only the standard library (any python3). It hard-links (or copies) each file into
STAGE/<repo name>/, with its model card as README.md (finetune/model-cards/), the licence files and SHA256SUMS, and
checks:
  - every file's size and SHA-256 against this script's pins, and the two app models also against the app's own pins
    (ModelCatalog.COMMAND_TIER and ModelCatalog.TALKER in app/src/main/kotlin/.../models/ModelCatalog.kt), so a file that is not
    the one the app ships is never published by mistake;
  - every card's YAML front matter (license, language, and base_model for a model), and that the card lists each
    file's SHA-256;
  - no staged text file holds a local path (/Users/, /home/).
Any failed check stops the run before anything is uploaded.

--upload (only with huggingface_hub, which the finetune venv has) also needs --hf-user, --repo-url and a token: the
HF_TOKEN environment variable, or the login `hf auth login` saved. The token is never printed or written anywhere.
It asks for a typed confirmation, creates each repository (private with --private), uploads the staged folder in one
commit, then reads the repository back at that commit and compares every file's SHA-256 with the local one. It
prints the commit and the pinned download address the app would use.
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, ".."))
CARDS = os.path.join(HERE, "model-cards")
MODELS_KT = os.path.join(ROOT, "app", "src", "main", "kotlin", "dev", "privateassistant", "app", "models", "ModelCatalog.kt")
CACHE = os.path.expanduser("~/.cache/privateassistant-finetune")
DEFAULT_STAGE = os.path.join(CACHE, "hf-staging")

GEMMA_NOTICE = "Gemma is provided under and subject to the Gemma Terms of Use found at gemma.ai/resources/terms\n"
# Section 3.1 of the Gemma Terms of Use: the notice above, word for word, and a prominent notice that the files were modified.
GEMMA_NOTICE_FILE = GEMMA_NOTICE + (
    "\nfunctiongemma-home_q8_ekv1024.litertlm is a modified version of Google's FunctionGemma 270M\n"
    "(google/functiongemma-270m-it): fine-tuned and converted to LiteRT-LM int8 by the PrivateAssistant project.\n"
    "Its use is subject to the use restrictions in section 3.2 of the Gemma Terms of Use (GEMMA_TERMS.txt) and the\n"
    "Gemma Prohibited Use Policy (gemma.ai/resources/prohibited_use_policy).\n"
)


def f(src, sha256, size, app_pin=None, name=None):
    """One file to publish: where it is, its pinned hash and size, and the app's pin it must equal (if any)."""
    return {"src": src, "name": name or os.path.basename(src), "sha256": sha256, "size": size, "app_pin": app_pin}


TARGETS = {
    "command": {
        "repo": "privateassistant-command-bert-l4-h256",
        "type": "model",
        "card": "command-model.md",
        "licence": "apache-2.0",
        "message": "Command model, iteration 13 (BERT L4-H256, int8)",
        "files": [
            f(os.path.join(ROOT, "nlu/assets/nlu/en/model.bin"), "a063b83559496d9a780aa28266cc49f3685d495a82ae0adc2ac665e44df9eca2", 11_218_952),
            f(os.path.join(ROOT, "nlu/assets/nlu/en/vocab.txt"), "07eced375cec144d27c900241f3e339478dec958f92fddbc551f295c992038a3", 231_508),
            f(os.path.join(ROOT, "nlu/assets/nlu/en/intents.json"), "9de09c23e210ac0b8d09f5a43b33c15c9ff97c3cef8544ce2bf9fe9333ec3bc6", 12_431),
        ],
        "extra": {"LICENSE": os.path.join(ROOT, "LICENSE")},
    },
    "functiongemma": {
        "repo": "privateassistant-functiongemma-home",
        "type": "model",
        "card": "functiongemma-home.md",
        "licence": "gemma",
        "message": "FunctionGemma home commands v6 (int8 LiteRT-LM, KV 1,024, prefill 32/64/128/256)",
        "files": [
            f(os.path.join(CACHE, "runs/fg-v6-litertlm-mp/functiongemma-home_q8_ekv1024.litertlm"),
              "ca91e6171e59b91891ca61cae94a1eb647ba3f3d85f95066a36e83cd7c1ac513", 300_822_656, app_pin="COMMAND_TIER"),
        ],
        "extra": {"GEMMA_TERMS.txt": os.path.join(CARDS, "GEMMA_TERMS.txt")},
        "notice": GEMMA_NOTICE_FILE,
    },
    "talker": {
        "repo": "privateassistant-talker-qwen3-0.6b-gguf",
        "type": "model",
        "card": "talker.md",
        "licence": "apache-2.0",
        "message": "Talker round 2 (Qwen3-0.6B fine-tune): Q8_0, with Q4_K_M and Q5_K_M",
        "files": [
            f(os.path.join(CACHE, "talker/runs/talker-v2.gguf"), "6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b", 639_446_976, app_pin="TALKER"),
            # Not pinned by the app: measured on the tablet and left off (docs/MEMORY.md, section 6).
            f(os.path.join(CACHE, "talker/runs/talker-v2-q4km.gguf"), "59071372038b21c0a0bbf59e9b6348c6a5f92d382b78b2fc6dbf9f3fb176a457", 396_704_704),
            f(os.path.join(CACHE, "talker/runs/talker-v2-q5km.gguf"), "c7afff52df4af5dd5f843fd8d5efa05f419cba2667209d08457249e5a7392369", 444_414_912),
        ],
        "extra": {"LICENSE": os.path.join(ROOT, "LICENSE")},
    },
    # Only when named: training data is published separately from the models (docs/PUBLISHING-MODELS.md).
    "functiongemma-data": {
        "repo": "privateassistant-functiongemma-home-data",
        "type": "dataset",
        "card": "functiongemma-home-data.md",
        "licence": "apache-2.0",
        "message": "FunctionGemma training data v6 (synthetic)",
        "files": [
            # The .counts.txt files are left out: they hold a local path.
            f(os.path.join(CACHE, "compact6-train.jsonl"), "8071b3eaf71f1e4b81b9df3fd5b4faac5c6d5e6088dabe9bfb8ee645315be1e0", 17_997_156),
            f(os.path.join(CACHE, "compact6-dev.jsonl"), "7dff7b67efffc021a75632b66c11c09f73d68a5e38d6c077673e2fb7eefb943d", 1_098_573),
            f(os.path.join(CACHE, "compact6-targets-dev.jsonl"), "240cec5d0fa5b504d7b27f22d80e4b79201b6f404e1c76a09ca924708910391c", 653_065),
        ],
        "extra": {"LICENSE": os.path.join(ROOT, "LICENSE")},
    },
}
DEFAULT_TARGETS = ["command", "functiongemma", "talker"]
LOCAL_PATH = re.compile(rb"/Users/|/home/[a-z]")
TEXT_SUFFIXES = (".md", ".txt", ".json", ".jsonl", "LICENSE", "NOTICE", "SHA256SUMS")


class Failed(Exception):
    pass


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for block in iter(lambda: fh.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def app_pins():
    """ModelCatalog's sha256 and sizeBytes for each `val NAME = ModelSpec(` in ModelCatalog.kt."""
    text = open(MODELS_KT, encoding="utf-8").read()
    pins = {}
    for m in re.finditer(r"val (\w+) = ModelSpec\((.*?)\n    \)", text, re.S):
        sha = re.search(r'sha256 = "([0-9a-f]{64})"', m.group(2))
        size = re.search(r"sizeBytes = ([0-9_]+)L", m.group(2))
        if sha and size:
            pins[m.group(1)] = (sha.group(1), int(size.group(1).replace("_", "")))
    return pins


def front_matter(card_text):
    """The YAML front matter's top-level keys and their inline values (enough to check a card; no YAML library)."""
    if not card_text.startswith("---\n"):
        raise Failed("the card has no YAML front matter")
    end = card_text.find("\n---\n", 4)
    if end < 0:
        raise Failed("the card's front matter is not closed")
    keys = {}
    for line in card_text[4:end].splitlines():
        m = re.match(r"^([a-z_]+):\s*(.*)$", line)
        if m:
            keys[m.group(1)] = m.group(2).strip()
    return keys


def human(n):
    return f"{n:,} bytes ({n / 1e6:.1f} MB)"


def check_target(name, t, pins):
    """Checks the target's files and card; returns the problems found (empty when all is well)."""
    problems = []
    for spec in t["files"]:
        src = spec["src"]
        if not os.path.isfile(src):
            problems.append(f"missing: {src}")
            continue
        size = os.path.getsize(src)
        if size != spec["size"]:
            problems.append(f"{spec['name']}: {size} bytes, pinned {spec['size']}")
            continue
        got = sha256_of(src)
        spec["actual"] = got
        if got != spec["sha256"]:
            problems.append(f"{spec['name']}: SHA-256 {got}, pinned {spec['sha256']}")
        if spec["app_pin"]:
            app = pins.get(spec["app_pin"])
            if app is None:
                problems.append(f"{spec['name']}: no ModelCatalog.{spec['app_pin']} pin found in ModelCatalog.kt")
            elif app != (got, size):
                problems.append(f"{spec['name']}: ModelCatalog.{spec['app_pin']} pins {app[0]} / {app[1]} bytes, the file is {got} / {size}: "
                                "publish only the file the app ships")
    card_path = os.path.join(CARDS, t["card"])
    if not os.path.isfile(card_path):
        problems.append(f"missing card: {card_path}")
        return problems
    card = open(card_path, encoding="utf-8").read()
    try:
        keys = front_matter(card)
        if keys.get("license") != t["licence"]:
            problems.append(f"card licence is {keys.get('license')!r}, expected {t['licence']!r}")
        if "language" not in keys:
            problems.append("card front matter has no language")
        if t["type"] == "model" and not keys.get("base_model"):
            problems.append("card front matter has no base_model")
    except Failed as e:
        problems.append(f"{t['card']}: {e}")
    for spec in t["files"]:
        if spec["sha256"] not in card:
            problems.append(f"{t['card']} does not list {spec['name']}'s SHA-256")
    for dest, src in t.get("extra", {}).items():
        if not os.path.isfile(src):
            problems.append(f"missing {dest}: {src}")
    if t["licence"] == "gemma":
        terms = os.path.join(CARDS, "GEMMA_TERMS.txt")
        if os.path.isfile(terms):
            body = open(terms, encoding="utf-8").read()
            for needed in ("Gemma Terms of Use", "3.1 Distribution and Redistribution", "3.2 Use Restrictions", "prohibited_use_policy"):
                if needed not in body:
                    problems.append(f"GEMMA_TERMS.txt lacks {needed!r}: save the current terms from gemma.ai/resources/terms")
        if GEMMA_NOTICE.strip() not in card:
            problems.append(f"{t['card']} does not quote the Gemma notice")
    return problems


def fill(text, hf_user, repo_url):
    if hf_user:
        text = text.replace("<hf-user>", hf_user)
    if repo_url:
        text = text.replace("<repo-url>", repo_url)
    return text


def place(src, dest):
    """Hard-links a big file into the staging folder (no copy, same bytes), or copies it across file systems."""
    if os.path.exists(dest):
        os.remove(dest)
    try:
        os.link(src, dest)
        return "linked"
    except OSError:
        shutil.copy2(src, dest)
        return "copied"


def stage_target(name, t, stage_root, hf_user, repo_url):
    folder = os.path.join(stage_root, t["repo"])
    if os.path.isdir(folder):
        shutil.rmtree(folder)
    os.makedirs(folder)
    actions = []
    for spec in t["files"]:
        dest = os.path.join(folder, spec["name"])
        how = place(spec["src"], dest)
        if how == "copied" and sha256_of(dest) != spec["sha256"]:
            raise Failed(f"{dest}: the copy's SHA-256 differs from the source")
        actions.append((spec["name"], how))
    for dest, src in t.get("extra", {}).items():
        shutil.copyfile(src, os.path.join(folder, dest))
        actions.append((dest, "copied"))
    if t.get("notice"):
        with open(os.path.join(folder, "NOTICE"), "w", encoding="utf-8") as out:
            out.write(t["notice"])
        actions.append(("NOTICE", "written"))
    card = fill(open(os.path.join(CARDS, t["card"]), encoding="utf-8").read(), hf_user, repo_url)
    with open(os.path.join(folder, "README.md"), "w", encoding="utf-8") as out:
        out.write(card)
    actions.append(("README.md", f"from model-cards/{t['card']}"))
    with open(os.path.join(folder, "SHA256SUMS"), "w", encoding="utf-8") as out:
        for spec in t["files"]:
            out.write(f"{spec['sha256']}  {spec['name']}\n")
    actions.append(("SHA256SUMS", "written"))
    # No local path may leave the machine in a text file.
    for entry in sorted(os.listdir(folder)):
        if entry.endswith(TEXT_SUFFIXES):
            with open(os.path.join(folder, entry), "rb") as fh:
                if LOCAL_PATH.search(fh.read()):
                    raise Failed(f"{folder}/{entry} holds a local path")
    return folder, actions


def placeholders_left(folder):
    left = []
    for entry in sorted(os.listdir(folder)):
        if entry.endswith(".md"):
            text = open(os.path.join(folder, entry), encoding="utf-8").read()
            left += sorted({m for m in re.findall(r"<(?:hf-user|repo-url)>", text)})
    return left


def upload(staged, hf_user, private, assume_yes):
    try:
        from huggingface_hub import HfApi, get_token
    except ImportError:
        raise Failed("--upload needs huggingface_hub: run with ~/.cache/privateassistant-finetune-venv/bin/python")
    token = os.environ.get("HF_TOKEN") or get_token()
    if not token:
        raise Failed("no token: export HF_TOKEN (a write token), or run `hf auth login` and type it there")
    api = HfApi(token=token)
    me = api.whoami()
    account = me.get("name", "?")
    orgs = [o.get("name") for o in me.get("orgs", [])]
    if hf_user != account and hf_user not in orgs:
        raise Failed(f"the token's account cannot write to {hf_user!r} (its account and organisations: {[account] + orgs})")
    print(f"\nLogged in as {account}. About to upload {len(staged)} repositories under {hf_user} "
          f"({'private' if private else 'PUBLIC'}):")
    for name, t, folder in staged:
        print(f"  {hf_user}/{t['repo']} ({t['type']}) from {folder}")
    if not assume_yes:
        if input("Type 'upload' to go on: ").strip() != "upload":
            raise Failed("not confirmed; nothing was uploaded")
    for name, t, folder in staged:
        repo_id = f"{hf_user}/{t['repo']}"
        api.create_repo(repo_id, repo_type=t["type"], private=private, exist_ok=True)
        info = api.upload_folder(repo_id=repo_id, repo_type=t["type"], folder_path=folder, commit_message=t["message"])
        commit = info.oid
        print(f"\n{repo_id}: commit {commit}\n  {info.commit_url}")
        remote = {e.path: e for e in api.list_repo_tree(repo_id, repo_type=t["type"], revision=commit, recursive=True, expand=True)}
        for spec in t["files"]:
            e = remote.get(spec["name"])
            lfs = getattr(e, "lfs", None) if e is not None else None
            sha = (lfs.get("sha256") if isinstance(lfs, dict) else getattr(lfs, "sha256", None)) if lfs else None
            if e is None:
                raise Failed(f"{repo_id}: {spec['name']} is not in the commit")
            if sha is None:
                print(f"  {spec['name']}: uploaded, {e.size:,} bytes; the hub gave no SHA-256 to compare (check SHA256SUMS by hand)")
            elif sha != spec["sha256"]:
                raise Failed(f"{repo_id}: {spec['name']} has SHA-256 {sha} on the hub, {spec['sha256']} here")
            else:
                print(f"  {spec['name']}: SHA-256 matches on the hub")
            if spec["app_pin"]:
                prefix = "datasets/" if t["type"] == "dataset" else ""
                print(f"  app download address for ModelCatalog.{spec['app_pin']} (pinned to this commit):\n"
                      f"    https://huggingface.co/{prefix}{repo_id}/resolve/{commit}/{spec['name']}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--model", action="append", choices=sorted(TARGETS), help="a target (repeatable); default: the three models")
    ap.add_argument("--stage", default=DEFAULT_STAGE, help=f"staging folder (default {DEFAULT_STAGE})")
    ap.add_argument("--hf-user", help="the Hugging Face user or organisation the repositories go under")
    ap.add_argument("--repo-url", help="the source repository's URL, written into the cards")
    ap.add_argument("--check-only", action="store_true", help="check hashes and cards; stage nothing")
    ap.add_argument("--upload", action="store_true", help="upload after staging (needs the owner's go, a token and huggingface_hub)")
    ap.add_argument("--private", action="store_true", help="create the repositories private (flip them public on the hub after a look)")
    ap.add_argument("--yes", action="store_true", help="skip the typed confirmation")
    args = ap.parse_args()
    names = args.model or DEFAULT_TARGETS
    if args.upload and (not args.hf_user or not args.repo_url):
        ap.error("--upload needs --hf-user and --repo-url")
    if args.upload and args.check_only:
        ap.error("--upload and --check-only exclude each other")

    print("DRY RUN: nothing is uploaded and no network is used." if not args.upload else "UPLOAD RUN.")
    print("Reminder: the app downloads FunctionGemma and the talker at a pinned commit; a new upload needs its "
          "resolve/<commit>/ address and hash in ModelCatalog in the same change.")
    pins = app_pins()
    failed = False
    staged = []
    for name in names:
        t = TARGETS[name]
        repo_id = f"{args.hf_user or '<hf-user>'}/{t['repo']}"
        print(f"\n== {name}: {repo_id} ({t['type']}, licence {t['licence']})")
        problems = check_target(name, t, pins)
        for spec in t["files"]:
            ok = spec.get("actual") == spec["sha256"]
            pin = f", equals ModelCatalog.{spec['app_pin']}" if spec["app_pin"] and ok else ""
            print(f"  {'ok ' if ok else 'BAD'} {spec['name']}: {human(spec['size'])}, {spec['sha256'][:12]}…{pin}")
        if problems:
            failed = True
            for p in problems:
                print(f"  PROBLEM: {p}")
            continue
        if args.check_only:
            continue
        try:
            folder, actions = stage_target(name, t, args.stage, args.hf_user, args.repo_url)
        except Failed as e:
            failed = True
            print(f"  PROBLEM: {e}")
            continue
        print(f"  staged in {folder}:")
        for entry, how in actions:
            print(f"    {entry} ({how})")
        left = placeholders_left(folder)
        if left:
            print(f"  placeholders left in README.md: {', '.join(left)} (filled by --hf-user / --repo-url)")
        if t["licence"] == "gemma":
            print("  Gemma: check gemma.ai/resources/terms for a newer version than GEMMA_TERMS.txt's (April 1, 2026) before uploading.")
        visibility = "private" if args.private else "public"
        print(f"  would run: create_repo({repo_id!r}, repo_type={t['type']!r}, private={args.private}, exist_ok=True)  [{visibility}]")
        print(f"             upload_folder({folder!r}) in one commit: {t['message']!r}")
        print("             then compare each file's SHA-256 on the hub at that commit")
        staged.append((name, t, folder))
    if failed:
        print("\nStopped: fix the problems above. Nothing was uploaded.")
        return 1
    if args.upload:
        for name, t, folder in staged:
            if placeholders_left(folder):
                print(f"\nStopped: {folder}/README.md still has placeholders. Nothing was uploaded.")
                return 1
        try:
            upload(staged, args.hf_user, args.private, args.yes)
        except Failed as e:
            print(f"\nStopped: {e}")
            return 1
        print("\nDone. Next: docs/PUBLISHING-MODELS.md, \"After the upload\".")
    else:
        print("\nDry run complete: every check passed." + ("" if args.check_only else f" Staged folders are under {args.stage}."))
        print("To upload (after the owner's go): ~/.cache/privateassistant-finetune-venv/bin/python -I finetune/publish_hf.py "
              "--upload --hf-user <hf-user> --repo-url <repo-url> --private")
    return 0


if __name__ == "__main__":
    sys.exit(main())
