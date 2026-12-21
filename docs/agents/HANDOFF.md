# Vitruvius handbook · development build

[Start here](../../handbook/start.md) · [Academy](../../handbook/academy.md) · [Operations](../../handbook/reference/operations.md) · [Examples](../../handbook/examples/README.md)

![Desktop homepage with the interactive colonnade study](handbook-preview.jpg)

[Dark theme node card](handbook-node.jpg) · [Mobile lesson](handbook-mobile.jpg)

## Verified revision

The owner authorized expansion. Commit 966bb26d5ea39ec621e9d7133ae18b2348738af3 passed the [mod and example tests](https://github.com/GermanCGArtist/Vitruvius/actions/runs/50832090811) and [handbook build](https://github.com/GermanCGArtist/Vitruvius/actions/runs/50832090709). Download the respective artifacts from these runs. Serve the extracted website folder containing index.html with `python -m http.server 8000` and visit http://localhost:8000/.

The handbook has 73 pages, including 72 offline topics. The Java enum supplies 61 operations. Related inputs and arithmetic operations share help cards. Earlier port notes still carry their alpha.84 provenance. The 27 scripts are evaluated and saved to temporary assemblies for validation by HandbookExamplesTest. Course studies can differ from their downloadable counterparts. Headless checks do not establish rendered appearance.

## Rebuild from the repository root

Install Python 3.12 and Graphviz with dot on PATH. Use Java 25 with the Liskov dependencies in the mod build workflow for the tests.

```sh
python -m pip install mkdocs-material==9.6.21
python handbook_reference.py
python handbook_registry.py
python handbook_catalog.py
python -m mkdocs build --strict
python testlinks.py
bash ./gradlew test --tests '*HandbookExamplesTest'
python -m mkdocs serve
```

Commit the regenerated cards, navigation, manifests and TSV resources with related source changes. The example menu uses the bundled TSV without downloading or running remote code.

## Remaining acceptance checks

- Use a disposable Minecraft 26.3 instance to test clean installation, project reload, cutaways, modal input, contextual help and script import. Verify legacy defaults against the installed build. Keep product defects separate.
- Run `python handbook_capture.py /path/to/instance/screenshots /path/to/private/captures --build 2.0.0-alpha.109`. Stage each requested scene manually at 1920 × 1080 and press the screenshot key. The collector watches for fresh PNGs, records hashes and resumes completed scenes. Review privacy, positioning and annotations before adding images to the public manual. No game captures have been supplied.
- Examples remain in handbook/examples pending creation of the separate repository. The development build has no release archive yet. Production deployment requires GitHub Pages configured for Actions and a manual dispatch from main after integration.
