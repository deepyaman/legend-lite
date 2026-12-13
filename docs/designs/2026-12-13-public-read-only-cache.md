# The build cache, readable by everyone, written only by our CI: a public read-only key (2026-12-13)

**Signed off:** the user, 2026-12-13: "Okay let's do it"; on keeping the cloud tests' results cached, given the
evidence in The proof, step 2: "Yes"; on Snowflake's time-series tests among them: "Timeseries yes"; and on the key
rule's amendment: "Either is fine, so choose the best option that keeps us still strong/safe" (a named exception: Tier
and landing); on opting in through a per-project `user.bazelrc` in place of `~/.bazelrc` (the audit of #283, steps 4
and 5): "Okay let's do it"; and on the temporary secret: "I'm keeping the readonly as repo secret that's harmless"

## The problem
- **Fork PRs build with no cache.** GitHub: "With the exception of GITHUB_TOKEN, secrets are not passed to the runner
  when a workflow is triggered from a forked repository." So a fork PR's jobs get no `BUILDBUDDY_API_KEY`, and their
  logs say "no BUILDBUDDY_API_KEY secret: building without the remote cache". Measured over Dec 11 to 13:
  - The ten unlabelled fork runs (all from rafaelbey/legend-lite) took 24.6 minutes at the median (p90 29.7, max 36.5).
    Same-repo PRs that change core took 9.0 (p90 11.2). dunstanm/legend-lite opened fork PRs on Dec 13 too.
  - In one fork run, shard-32's `bazel test` took 804.6 s with 822 actions built in the local sandbox. In a same-repo
    run it took 48.9 s with 919 remote cache hits. Its slowest test took 39.6 s; the time went on building what the
    build stage had already built.
- **Cloud sessions and desks build from scratch.** Every cloud session starts in a new container. Its focused tests
  compile core and its dependencies before the first test runs, even though CI has every output in BuildBuddy.
- **Bazel in a cloud session can reach the cache.** Bazel 9.3.3 in a cloud session, given
  `--remote_cache=grpcs://remote.buildbuddy.io` and no key, got `PERMISSION_DENIED: Missing API key` through the
  session's proxy (2026-12-13). The connection and its TLS work; only a key is missing. BuildBuddy has no anonymous
  access to our cache.

## The rulings it rests on
- The merge flow (`docs/decisions/merge-flow-2026-12-10.md`, section 1): CI policy starts from a signed-off design.
- `.bazelrc`'s rule for the `remote` config: "Only CI writes to the cache". This design keeps it. The new key can
  only read.
- "Nobody pastes a key anywhere": `AGENTS.md`'s traps and its ruling,
  `docs/decisions/dev-loop-and-landing-2026-12-09.md`. That rule is about credentials that open something. This key
  is deliberately public, so committing it is the exception this design rules (both texts are amended to say so: Tier
  and landing).
- The simple nightly's security review (`docs/records/ci-clean-sheet-2026-12-07/NIGHTLY-SIMPLE.md`, item 7, 2026-12-09):
  the cloud lanes' test logs are no longer uploaded as artifacts. The reason, in `gates-run.yml`'s comment on that step:
  "a cloud test's log may hold what its credentials let it see" (`tools/ci/bep.py`: "may hold what its credentials
  see"). And the user, the same day: "Yes of course we should cache everything on PR", so the cloud tests' results are
  in the cache. A public read key makes those cached logs readable; The proof, step 2, is the evidence
  on which the user kept them cached.

## The approach
**Why it is safe.** A cache is two stores. The file store keeps each file under its own hash, and Bazel checks every
download against that hash. The action cache maps "this command with these inputs" to "these outputs". Whoever can
write an action-cache entry can decide what main's build of a file produced, which is cache poisoning. So trust
decides who writes the action cache, never who reads. Only our CI writes, as today. The new key can only read.

1. **The user makes a read-only key.** In BuildBuddy's API keys, tick "Read-only key (disable remote cache
   uploads)": "This will allow users of these keys to download from the remote cache, but not upload artifacts into
   the cache".
2. **One opt-in config in `.bazelrc`:**
   `common:cache_read --config=remote --remote_header=x-buildbuddy-api-key=<key> --bes_backend=`.
   - The `remote` config already uploads nothing (`--noremote_upload_local_results`), and the empty `--bes_backend`
     sends no build events (the `remote` config's `--bes_results_url` and `--bes_upload_mode` stay, deliberately:
     without a backend they do nothing).
   - It is opt-in rather than on by default. On by default, every Bazel command anywhere would wait on the network,
     and CI's write path would carry two key headers.
3. **CI, without the write key, reads.** In `gates-run.yml`, the step "the remote cache (BuildBuddy)" keeps its write
   path when the secret is set. Its other branch, a fork, adds `common --config=cache_read` to the runner's
   `~/.bazelrc` in place of today's warning.
4. **Cloud sessions read by default.** `tools/cloud-distdir.sh` adds `common --config=cache_read` to the clone's
   `user.bazelrc`, which `.bazelrc` reads after its own lines when it is there (`try-import
   %workspace%/user.bazelrc`; git ignores it). `docs/CLOUD_SESSIONS.md` says so.
5. **Desks opt in** with `--config=cache_read` on a command, or the same line in their clone's `user.bazelrc`.
   (This design first said `~/.bazelrc`, for both: a line there reaches every Bazel workspace on the machine, and one
   without this repository's `.bazelrc` stops at once, "Config value 'cache_read' is not defined in any .rc file";
   found by the audit of #283. `user.bazelrc` reaches this workspace alone.)

## The downsides, and what answers each
- **Anyone can read the cache and spend our BuildBuddy quota.** The cache holds a public repository's build outputs,
  test logs and public downloads; the cloud tests' logs among them hold no secret (The proof, step 2). Before the key
  is committed, read-only must be shown enforced (The proof, step 1).
  If the key is abused, deleting it in BuildBuddy and committing a new one is a one-line change.
- **Desks depend on the network.** `--remote_local_fallback` (already in the `remote` config) builds locally when
  the cache fails. The `remote` config's `--remote_timeout=600` suits CI, but a desk on a bad connection could wait on
  it. The proof measures a cold build; `cache_read` sets a shorter timeout if that shows a stall.
- **Desks get CI's passes as "cached".** A test that passed in CI shows as cached on a desk without running there.
  Failed results are never uploaded, so a failure always runs again. Reproducing a flaky pass needs
  `--nocache_test_results`; `docs/CLOUD_SESSIONS.md` says so.
- **Hits depend on platform and flags.** macOS and Windows desks hit only what the nightly built on their platform,
  and a desk only where its flags match CI's. The proof measures Linux.
- **Read-only might not be enforced.** BuildBuddy's docs promise the behaviour without saying where it is enforced.
  The proof tests it before the key is public.
- **A fork's test job can now end on a cache failure** (exit 39: `.bazelrc`'s `test:remote` leaves it to a rerun of
  the job), and `auto-rerun.yml` never reruns a fork's run (`tools/ci/rerun.py`'s `owned()`), so a maintainer reruns
  that job by hand; found by the audit of #283. A rare failure, as on same-repo runs; rerunning a fork's runs is a
  question of its own.

## What it will not do
- Fork runs, cloud sessions and desks never write to the cache. A fork PR's second push rebuilds its own changes
  again; only remote execution would let untrusted builds add to the cache safely (the CI clean sheet's option 5),
  and that is not this design.
- Same-repo CI is unchanged: the same secret, the same write path, the same build events.
- The read-only key gets no build-event uploads. It gets the remote downloader only if the proof shows a read-only key
  may use it. If it may, it would also fix the cloud sessions' refused GitHub archives (`docs/CLOUD_SESSIONS.md`).

## The proof
1. **Read-only is enforced.** The user adds the new key as a temporary repository secret. A throwaway workflow on a
   session branch (never merged, as the capacity probe of `NIGHTLY-DESIGN.md` 9.6 was) builds with the key and
   `--remote_upload_local_results` forced on, and the upload must be refused. It builds a target CI has built, which
   must hit the cache, and it tries the remote downloader. The temporary secret is deleted afterwards.
2. **No secret is in the cache (done, 2026-12-13).**
   - **Which tests could hold one.** Two groups of cached tests are given a credential, as a file path (`env_inherit`
     of `LEGENDLITE_PCT_CLOUD_PROPERTIES`), so no value is in an action's key:
     - the cloud PCT tests (`pct/BUILD.bazel`);
     - Snowflake's time-series tests (`core/BUILD.bazel`): `ts_island_snowflake_test`,
       `ts_replay_snowflake_test_part0` to `3`, `ts_ewma_forms_snowflake_test` and `ts_documents_snowflake_test`, run
       in the `cloud_snowflake_ts_island` and `cloud_snowflake_ts_replay` jobs.

     Core's cloud probes, `identifier_escaping_cloud_probe` and `product_raise_probe` (`core/BUILD.bazel`), are
     `external` and `local`, never cached. No other test inherits a variable or is given a
     secret by `gates-run.yml`. Both groups log in through the same code (`CloudBackend`'s `open` and `openSystem`):
     the URL and the driver's properties from the file, nothing printed.
   - **What a cloud test's log holds.** A cloud test flaked on 2026-12-13 (`//pct:pct_bigquery_grammar`, job
     150937737493), so CI printed its whole 2,920-line log. It holds each Pure expression the suite runs, the PCT
     suite's own test models, library warnings, and on failure the database's error, here with the BigQuery project's
     ID. The account coordinates (the Snowflake account, the Databricks host and warehouse, the BigQuery project) are
     already committed (`tools/cloud-lane-credentials.sh`, `BigQuery.java`).
   - **What a time-series test's log holds,** read from the code only: no such log has been printed (each passed in
     the three nights). Their reports name each series or example, its answer from the tables the test seeds itself,
     and the statement's text from the repository, with counts and timings; the island test also prints a workspace
     it could not drop, with the driver's message.
   - **No credential is printed.** The credentials reach only the drivers' logins; URLs carry none, and the runtime
     names them by reference (`'databricks.token'`). `tools/cloud-lane-credentials.sh` masks every secret value in CI,
     so a printed one would read `***`. In the 45 cloud jobs of the three nights 48939972720, 48989122890 and
     49068915948 (the time-series jobs and the known-red BigQuery job among them), `***` appears only in GitHub's own
     lines listing a step's secrets, never in Bazel's or a test's output. That search sees only what a job prints:
     a passing test's log is not printed, so it shows little about passing tests.
   - **A failure is never cached.** Bazel uploads only passing results, so a login failure, the one place a driver
     could echo a credential, never reaches the cache. A flaky test's failed first attempt is the exception unproven:
     whether its log reaches the cache with the passing attempt's result.
   - **Kept cached** (the user, 2026-12-13: "Yes", and of the time-series tests, "Timeseries yes"). What stays
     unproven is that no third-party driver prints a credential while a test passes.
3. **The PR's own CI** passes on the same-repo write path.
4. **A cold build in a cloud session**, with and without `cache_read`: wall time and remote cache hits for the
   focused targets of `AGENTS.md`'s tier 1.
5. **After merging**, the next fork PR's run is timed against the 24.6-minute median above.

## The proof's results (2026-12-13)
1. **Read-only is enforced.** The throwaway workflow's runs 49125834351, 49126059360 and 49126263388, with the key as
   the temporary secret: with `--remote_upload_local_results` forced on, BuildBuddy answered "the current account is
   not authorized to write local results to the remote cache", and the write key then found no entry of the read-only
   key's action (0 hits), where the control, the read-only key reading the write key's entry, found 1. The key read
   `//:java` as the product job builds it: 110 of 121 actions from the cache, in 23 s. The remote downloader served
   the key a file CI had fetched (legend-pure's archive, with no local fallback) and refused one it would have to
   fetch ("FetchBlob requires CAS write permission to fetch missing content"); Bazel then downloads that file itself
   (checked in a cloud session). So `cache_read` has the downloader, with the local fallback. The key the user then
   pasted got BuildBuddy's same answer to an upload, checked before it was committed. The temporary secret is kept,
   not deleted (the user, 2026-12-13: "I'm keeping the readonly as repo secret that's harmless"): it holds the same
   public value, and nothing reads it.
2. **No secret in the cache:** The proof, step 2, done before the key was committed.
3. **The PR's own CI:** its pull request.
4. **A cold build in a cloud session** (4 cores; empty caches, a fresh output base, fetching apart from building):
   `tools/cloud-distdir.sh //:java` then a build of `//:java`, then the same for `//core:core_tests_root` and
   `//spec:corpus_one`.

   | | without the key | with `cache_read` |
   |---|---|---|
   | the script, `//:java` | 29 s | 25 s |
   | build `//:java` | 39 s, all 121 actions here | 6 s, 110 remote cache hits |
   | the script, the two targets | 29 s, both upstream archives cloned and packed | 7 s, both from the downloader |
   | build the two targets | 39 s, all 116 actions here | 6 s, 84 remote cache hits |

   No call stalled, so `cache_read` keeps the `remote` config's timeout.

## Tier and landing
Tier 2 (`.bazelrc`, `.github/`, `tools/`, the rules). One PR after proof 1:
- the `cache_read` config in `.bazelrc`, with its comment on keys (lines 89 to 94: "a desk puts its own key there,
  never in this file") rewritten to name this public key;
- the CI branch in `gates-run.yml`, the cloud script and `docs/CLOUD_SESSIONS.md`;
- a dated "Amended" section in `docs/decisions/dev-loop-and-landing-2026-12-09.md` and the matching words in
  `AGENTS.md`'s trap. The rule stays "nobody pastes a key anywhere", with ONE named exception: the read-only
  BuildBuddy key in `.bazelrc`'s `cache_read` config, which this design proved cannot write; any other exception needs
  the user's word. Not "nobody pastes a private key": that would leave each agent to judge which keys are private.
  This sign-off covers both texts.

Its PR names this design and records proofs 1, 3 and 4.
