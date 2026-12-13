# The build cache, readable by everyone, written only by our CI: a public read-only key (2026-12-13)

**Signed off:** the user, 2026-12-13: "Okay let's do it"

## The problem
- **Fork PRs build with no cache.** GitHub: "With the exception of GITHUB_TOKEN, secrets are not passed to the runner
  when a workflow is triggered from a forked repository." So a fork PR's jobs get no `BUILDBUDDY_API_KEY`, and their
  logs say "no BUILDBUDDY_API_KEY secret: building without the remote cache". Measured over Dec 11 to 13:
  - The ten unlabelled fork runs (all from rafaelbey/legend-lite) took 24.6 minutes at the median (p90 29.7, max 36.5).
    Same-repo PRs that change core took 9.0 (p90 11.2).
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
- `AGENTS.md`'s traps: "nobody pastes a key anywhere". That rule is about credentials that open something. This key
  is deliberately public, so committing it is the exception this design asks the user to rule on.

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
     sends no build events.
   - It is opt-in rather than on by default. On by default, every Bazel command anywhere would wait on the network,
     and CI's write path would carry two key headers.
3. **CI, without the write key, reads.** In `gates-run.yml`, the step "the remote cache (BuildBuddy)" keeps its write
   path when the secret is set. Its other branch, a fork, adds `common --config=cache_read` to the runner's
   `~/.bazelrc` in place of today's warning.
4. **Cloud sessions read by default.** `tools/cloud-distdir.sh` already writes the container's `~/.bazelrc`; it adds
   `common --config=cache_read`. `docs/CLOUD_SESSIONS.md` says so.
5. **Desks opt in** with `--config=cache_read`, or the same line in their own `~/.bazelrc`.

## The downsides, and what answers each
- **Anyone can read the cache and spend our BuildBuddy quota.** The cache holds a public repository's build outputs,
  test logs and public downloads. Before the key is committed, two things must be clean (The proof, steps 1 and 2).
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

## What it will not do
- Fork runs, cloud sessions and desks never write to the cache. A fork PR's second push rebuilds its own changes
  again; only remote execution would let untrusted builds add to the cache safely (the CI clean sheet's option 5),
  and that is not this design.
- Same-repo CI is unchanged: the same secret, the same write path, the same build events.
- The read-only key gets no build-event uploads. It gets the remote downloader only if the proof shows a read-only key
  may use it. If it may, it would also fix the cloud sessions' refused GitHub archives (`docs/CLOUD_SESSIONS.md`).

## The proof
1. **Read-only is enforced.** The user adds the new key as a temporary repository secret. A throwaway workflow on a
   session branch (never merged, as the capacity probe was) builds with the key and `--remote_upload_local_results`
   forced on, and the upload must be refused. It builds a target CI has built, which must hit the cache, and it tries
   the remote downloader. The temporary secret is deleted afterwards.
2. **No secret is in the cache.** The cloud tests get their credentials as a file path (`env_inherit` of
   `LEGENDLITE_PCT_CLOUD_PROPERTIES`, `pct/BUILD.bazel`), so no value is in an action's key. But their logs and
   results have been cached since 2026-12-09. The cloud tests' logs from the last `run-cloud` run and night are
   checked for credentials. If any could print one, those tests' results stay out of the remote cache.
3. **The PR's own CI** passes on the same-repo write path.
4. **A cold build in a cloud session**, with and without `cache_read`: wall time and remote cache hits for the
   focused targets of `AGENTS.md`'s tier 1.
5. **After merging**, the next fork PR's run is timed against the 24.6-minute median above.

## Tier and landing
Tier 2 (`.bazelrc`, `.github/`, `tools/`). One PR after proofs 1 and 2: the key in `.bazelrc`, the CI branch, the
cloud script and `docs/CLOUD_SESSIONS.md`. Its PR names this design and records proofs 1 to 4.
