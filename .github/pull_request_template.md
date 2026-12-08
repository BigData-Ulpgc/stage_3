<!-- Title: Conventional Commits with scope and task ID, e.g. "feat(index): immutable manifest (DR-07)" -->

## What changes
<!-- One paragraph: what and why. -->

Closes #<!-- issue number -->

## How to test
<!-- Commands the reviewer runs (plan §8.4: the reviewer runs, not only reads). -->
```bash
mvn -B verify
```

## Checklist
- [ ] Port or contract touched? If yes: ADR in `docs/adr/`, a PR with only that change, and both other members warned before opening it (plan §7.6)
- [ ] Shared zone touched (`pom.xml`, `core/domain`, `core/application/port`, `apps/worker`, `api/contracts`, `deploy/infra`, `docs/adr`, `.github`)? Then it needs **2 approvals** (`shared-approvals` check)
- [ ] OpenAPI, `http/` examples and README updated, or does not apply
- [ ] Tokenizer, stopwords or search semantics changed? Then expected results and benchmarks are regenerated and the new measurement tag announced
- [ ] Fixes a bug? A regression test that fails before and passes after

## What was not checked
<!-- Be explicit: e.g. "not run on the lab machines", "only with the fakes". "Nothing" is a valid answer only if it is true. -->
