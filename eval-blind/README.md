# Blind evaluation set (frozen)

302 cases (`blind-eval.json`) on a home the models never saw (`blind-home.json`), written separately from all training and tuning data. Do not train or tune on it, and do not read its failures to fix them: use it only for final decisions, and write a second blind set for experiments (docs/MODEL-PLAN.md).

Run: `./gradlew :assistant:evalBlind -Pcases=eval-blind/blind-eval.json -Phome=eval-blind/blind-home.json`
