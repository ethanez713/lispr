# Archived experiments

One-off measurements behind choices in the design: which recognizer and cleaner to use, where to cut a
recording, what a take costs. They are kept as the record of how each choice was made. Nothing that ships
imports them, and they are not maintained beyond their tests in `tests/test_experiments.py`.

Each script's docstring says what it asked. The decisions they led to are in
[`docs/design.md`](../docs/design.md). Most of them need the models from `scripts/fetch_models.py` and
recordings under `data/`, which is not in the repository.
