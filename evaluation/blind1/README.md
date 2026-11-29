# Blind evaluation set (frozen)

302 cases (`cases.json`) on a home the models never saw (`home.json`), written separately from all training and tuning data. Like the later sets, it was written with Claude Code (Anthropic's AI coding assistant), not by a person. Do not train or tune on it, and do not read its failures to fix them: use it only for final decisions, and write a second blind set for experiments (docs/MODEL-PLAN.md).

Run: `./gradlew :assistant:evalBlind -Pcases=evaluation/blind1/cases.json -Phome=evaluation/blind1/home.json`
