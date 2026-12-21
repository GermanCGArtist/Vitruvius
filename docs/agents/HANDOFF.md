# Milestone 1 · development preview

![Chromium desktop preview of the handbook](handbook-preview.jpg)

[Start here](../../handbook/start.md) · [Academy](../../handbook/academy.md) · [Examples](../../handbook/examples/README.md) · [Array](../../handbook/nodes/array.md)

## Reproduce the preview

Install Python 3.12 and Graphviz with dot on PATH. From the repository root run

```sh
python -m pip install mkdocs-material==9.6.21
python handbook_reference.py
python -m mkdocs build --strict
python -m mkdocs serve
```

Open the local address printed by MkDocs. The workflow builds a preview artifact. Production deployment requires a manual run from main after review and Pages configuration.

## Resume

Base 6f70ec20e00676871ace21727ec33916e78d77fb. Development target alpha.109. Local strict build passed. Nine site pages, six diagrams, four GraphScripts and seven tested slider positions. Node cards derive from the alpha.84 Markdown reference. Replace this interim extraction with live registry data and compare defaults before sign-off. The scripts are additional exercises with different dimensions from the manual lessons.

M1-01 remains open. Check the published release and run a clean Java 25 Minecraft 26.3 instance. The branch manifest and README support standalone use. The old editor introduction still describes Litematica. Verify before revising it. Compare the Liskov minimum in the manifest with the recommended version in the guide.

M1-02 through 04 are partial. Confirm CI and Pages, implement capture tooling, stage versioned examples in the dedicated repository, replay all examples and walkthroughs and collect actual game captures. No client runtime has been verified. Recheck lesson scripts against their matching project states. Continue with audits and the worker restart test in the [queue](TASKS.md). Do not expand until the owner approves. Report bugs separately.
