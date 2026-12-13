# A fork's run shares its build stage with its own shards, through artifacts (2026-12-13)

**Signed off:** the user, 2026-12-13: "Let's do it, does this need a design or a spike? I'd rather just try to do it
and see if it works unless it's complex" (within-run sharing through artifacts, as described to them: a spike first,
then this page and the PR if it worked)

## The problem
- **A fork's PR that changes core still takes about 25 minutes.** The public read-only key
  (`docs/designs/2026-12-13-public-read-only-cache.md`) lets a fork's run read what our CI built. But what the fork's
  own change rebuilds, its build stage cannot upload: no write key reaches a fork's run.
- **So every late shard builds it again.** A simulated fork's PR that changes core (#286, run 49141054037) took 25.2
  minutes. Its slowest job, shard-32, took 24.8 of them. Its test step took 1145 s: 876 remote cache hits, and the rest
  built on the runner, the generators the build stage had just built among them. Every other job ended within 14
  minutes. A same-repo PR that changes core takes 9.0 at the median.
- **Forks change core.** Four of the last six fork PRs did: #262, #259 and #165 changed `core/`, and #164 `core/` and
  the build; #265 and #217 changed only docs.

## The rulings it rests on
- The merge flow (`docs/decisions/merge-flow-2026-12-10.md`, section 1): CI policy starts from a signed-off design.
- `.bazelrc`'s rule for the `remote` config: "Only CI writes to the cache". Kept: a fork's run still writes nothing to
  BuildBuddy.
- GitHub gives a fork's run no secrets. Nothing here gives it one, and nothing runs a fork's code with secrets
  (`pull_request_target`).

## The approach
- **One switch, set where the key is missing.** The cache step of `gates-run.yml` already turns on `cache_read` when
  there is no `BUILDBUDDY_API_KEY`. In that branch it now also sets `FORK_CACHE`, the path of the disk cache that
  `.bazelrc` already has every job write (`build --disk_cache=~/.cache/bazel-disk`). A run with the key never sets it,
  so same-repo PRs, `main` and the nightly are unchanged.
- **Each build job uploads its disk cache.** After a green build, each job of the build stage uploads its disk cache as
  an artifact of the run, named `fork-cache=<platform>=<job key>`, kept one day, zipped at compression level 1.
- **Each late shard downloads what it waits for.** After the wait for the build stage, a late shard downloads the
  artifacts of the jobs it waits for (its `waits_for` in `tools/ci/shards.json`), merged into its own disk cache. Bazel
  looks in the disk cache before the remote one, so it finds there what the stage built. Merging several is safe: a
  file of `cas/` is named by its content, and one of `ac/` by its action's key, where any job's entry is a valid result
  (the last written wins).
- **A failed download costs time, never a verdict.** The download step has `continue-on-error`. Bazel builds whatever
  it does not find. A file cut short fails the digest Bazel checks when it reads one (`--remote_verify_downloads`, on
  by default; `DiskCacheClient.downloadBlob` in Bazel 9.0.0's source, read, not run).
- **Why not the existing mechanisms.** The remote cache needs a write key, and giving one to a fork is the
  cache-poisoning hole. The Actions cache is keyed by ref and shared with the repository's other caches in one
  10 GB budget. Artifacts are scoped to their run, can be overwritten by a rerun, are picked by a glob, and expire
  after a day.

## What it will not do
- **No sharing across runs.** Each fork run starts from what `main` built (through `cache_read`) plus its own stage.
  A second push to the same fork PR builds its change again.
- **No early shards.** They read no piece of the build stage, so they download nothing.
- **No platform without a stage.** A `run-platforms` run's lanes do not wait for a stage, so they download nothing.
- **No `run-heavy` jobs.** A fork's `linux-heavy` jobs wait for the stage through `needs:`, not its wait step, so they
  download nothing either.
- **No remote execution, and no second BuildBuddy account for forks.**

## Safety
- **What the artifacts hold:** a fork's own build outputs, from code that is already public in its PR, and cache
  entries it read from the public cache. No secret reaches the run, so none can be in them. Anyone signed in to GitHub
  can download a public repository's artifacts.
- **Who reads them:** only the same run. The download names no other run (no `run-id`), so a fork's run can feed
  only its own shards, which run the same untrusted code anyway. A run with the key never downloads them.

## The proof
| | #286 (no sharing) | #287, the spike | #287, the final steps |
|---|---|---|---|
| The run | 25.2 min | 8.2 min, one guard red (below) | 8.2 min, every job green |
| shard-32, the job | 24.8 min | 5.7 min | 6.2 min |
| shard-32, its test step | 1145 s | 30 s (468 disk cache hits) | 30 s (468 disk cache hits) |

- Runs 49141054037 (#286), 49146000522 (the spike) and 49147318284 (the final steps). Each simulated a fork with an
  empty `BUILDBUDDY_API_KEY` and a comment line in `core/src/main/java/com/legend/Compiler.java`.
- The spike's one red job was shard-20's `//tools/ci:night_test`: its steps sat between the test step and the
  warehouse's two steps after it, which that guard holds together. The final steps come after those two.
- **The cost, from the spike:**
  - Each upload took 1 to 10 s, and each download 5 to 9 s.
  - The zipped artifacts came to 480 MB for the stage: the product 199 MB, each native image about 50 MB, each
    generator 18 to 30 MB.
  - warehouse_datacube's tests found 1188 actions in the downloaded disk cache.
- **The trial's change is a comment.** A change that rebuilds more makes the artifacts bigger. A same-repo run
  rebuilds the same actions, so the comparison holds.

## The downsides
- **Storage.** A fork run that changes core keeps about 0.5 GB of artifacts for a day. GitHub's billing page describes
  storage measured "for private repositories". This repository already keeps 85,849 artifacts, which suggests a public
  repository's are not billed, but the organization's billing page is the place to confirm it.
- **Downloads.** Each late shard downloads 200 to 500 MB (200 when it waits for the product job alone), in under
  10 s on GitHub's runners.
- **Reruns.** A shard rerun more than a day later finds no artifacts, and builds everything itself: slow, but correct.
- **Partial entries.** A disk cache also holds the cache entries of remote hits, whose outputs it does not hold
  (`--remote_download_minimal`). Bazel fetches those outputs from the remote cache, as the spike's shards did.

## Tier and landing
One PR: `gates-run.yml`, and this page. Its tier is CI's. A same-repo PR has the key, so its own run does not take
the new steps. The guards that read the workflow do run (`//tools/ci:night_test`, `//tools/guards:workflows_test`),
and the final steps ran as a simulated fork in #287 (above). The first real fork PR that changes core is the last
proof. Its time is reported to the user.
