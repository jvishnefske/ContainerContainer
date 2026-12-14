# Fuzz tests

[Jazzer](https://github.com/CodeIntelligenceTesting/jazzer) fuzz tests (`@FuzzTest`, JUnit 5) for the parsers that
read untrusted text. Each test checks oracles, not only that nothing throws.

| Test | Input | Oracles |
| --- | --- | --- |
| `AbiCodecFuzzTest#reply` | a WASM module's stdout (ABI v1 reply) | never throws; an accepted reply is UTF-8 JSON with `abi` exactly 1 and one of `result`/`effects`; execution results carry only allowed headers with clean values, a safe canonical Content-Type and `nosniff`; `state` round-trips |
| `AbiCodecFuzzTest#envelope` | strings and JSON the host puts in an envelope | the envelope is one strict JSON object that gives back every value |
| `ManifestParserFuzzTest#parse` | a `<plugin>.wasm.yaml` manifest | `Valid` or `Invalid`, never an exception or stack overflow; a valid manifest obeys every documented rule; `config` is strict JSON; parsing is deterministic |
| `ScopeGrammarFuzzTest#parse` | the `scp` claim of an access token | never throws; an accepted scope is exactly its tokens joined by spaces and re-parses the same; admin is only granted by a literal admin token |
| `AqlParserFuzzTest#parse` | an AQL query (`POST /api/search/aql`) | a result or `AqlParserException`, nothing else |
| `VersionParserFuzzTest#parse` | the version-info XML fetched from the network | only the documented exceptions; Jazzer's sanitizers report any external entity, DTD or file access |
| `SearchQueryTokenizerFuzzTest#tokenize` | the request-log `search` parameter | equals the documented algorithm; no operand carries tsquery syntax or NUL (each such character was checked to break `to_tsquery` on PostgreSQL 16) |
| `ErrorCatalogTsqueryFuzzTest#build` | the error-catalog `search` parameter | the terms equal the documented algorithm; no term carries whitespace, tsquery syntax (`& \| ! ( ) : * < > ' \`) or NUL; the `to_tsquery` argument is null exactly when no term survives and splits back into the terms |

Seeds are in `src/test/resources/org/artifactory/fuzz/<Test>Inputs/<method>/`. Jazzer writes the corpus it grows to
`.cifuzz-corpus/` (ignored by git) and a crashing input next to the seeds, where it then runs as a regression test.

## Running

The module is standalone: it is not a module of the root POM and is outside the Nix build's sources, so the main
build, the `ci` workflow and `nix/mvn-hash.txt` never see Jazzer. It tests the jars of the same checkout:

```sh
mvn -s .github/maven/settings.xml -DskipTests install -pl backend/core,storage/db -am
mvn -s .github/maven/settings.xml -f fuzz/pom.xml test        # regression: replays the seeds, a few seconds
JAZZER_FUZZ=1 mvn -s .github/maven/settings.xml -f fuzz/pom.xml test \
    -Dtest='ManifestParserFuzzTest#parse' -Djazzer.max_duration=10m   # fuzz one target
```

Jazzer fuzzes one test per run. Without `JAZZER_FUZZ` the tests only replay their seeds.

## CI

`.github/workflows/fuzz.yml` replays every seed, then fuzzes each target for 60 s on pushes to `main` and on pull
requests, and for 600 s in the daily scheduled run (or as many seconds as given to a manual run). The generated
corpus is cached between runs; a failing run uploads the crashing inputs and the surefire reports.
