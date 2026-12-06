# Host adaptation pipeline

Semi-automatic tooling for adapting the plugin to a new Apple Music build.
It accelerates triage; it does not replace human review. Evidence from the
1626 → 1629 mega-reshuffle (the hardest realistic case):

- ~50% of contracts resolve fully automatically (exact + unique-shape)
- automatic `renamed`/`moved` results are ~90% correct for methods but less
  for fields — same-shape primitive fields (the adamId/queueId problem) and
  obfuscated-name reuse by unrelated classes can produce confident-but-wrong
  matches
- **every automatic result must be reviewed against JADX before shipping**;
  `ambiguous`/`missing` entries are the manual work list, and structural
  redesigns (share flow, coroutine state machines) can never be auto-detected

## Usage

```
python scripts/adapt/adapt-profile.py \
    --package com.apple.android.music_X.Y.apkm \
    --base-version 1629 \
    --workdir out/adapt-16xx
```

Outputs in the workdir:

- `adapt-report.json` — per-contract resolution: `exact` / `renamed` / `moved`
  (auto, needs review), `ambiguous` (candidate list included), `missing`
- `candidate-profile.json` — base profile with resolved contracts applied;
  metadata, named sections and verification entries are NOT adapted and must
  be completed by hand

## Workflow

1. Run the pipeline against the new package with the newest shipped profile as base.
2. Decompile the package with JADX and review every `renamed`/`moved` entry;
   resolve `ambiguous` entries by shape plus semantics, drop what cannot be evidenced.
3. Adapt the named sections (`cardSharing`, `contentDownloads`, …) and the
   `verification` evidence entries by hand — automation covers indexed contracts only.
4. Verify with `python scripts/verify-host-profile.py <package>` and iterate until clean.
5. Ship with `runtimeVerified: false` until device-tested.

For small version bumps most contracts survive verbatim (`exact`) and the
pipeline is close to sufficient; for reshuffles expect a large manual work list.

## Runtime degraded fallback

Unrelated to this pipeline but complementary: when the host is an unadapted
build, the plugin substitutes the nearest lower profile only if ≥90% of its
contracts still resolve verbatim against the running host (reflection gate in
`PluginProfiles.load`). Minor bumps pass easily; reshuffles fail the gate and
the build is refused exactly as before. Features whose contracts broke fail
open per-contract at install time.
