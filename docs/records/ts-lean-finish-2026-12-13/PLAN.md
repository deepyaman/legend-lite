# Finishing the #TS lean SQL: the fixed list, measured (2026-12-13)

The user, 2026-12-12: "Do the rest of the work measured so we don't go off script". This page is the script: one
baseline, a fixed list of steps, each one PR measured against the baseline before and after, nothing added to the list
but by the user's word. The rulings it works under are the lean SQL design
(`docs/designs/2026-12-12-ts-lean-sql.md`, signed off) and design A (`docs/designs/2026-12-12-ts-checks-once.md`,
signed off); no step needs another.

**Replaced from step 4 on (2026-12-13):** the program closes by `BURNDOWN.md`, measured statement by statement
against hand-written versions, on the user's word that day. Steps 4 to 6 below are kept as written; their work is
that page's C2 (design A's goal), its burndown table as a whole (step 5, the gallery's tail against hand versions),
and C6 (the size guard).

## The baseline (main at 0594371385, after #268)

Snowflake's compile of every #TS statement the replay and the documents hold, by `EXPLAIN` (it compiles and runs
nothing), best of 2 (the island's Sharpe best of 3), on the account, each statement in its own fresh schema of the
replay's sample tables. Per statement: `baseline-main-0594371385.tsv`.

| set | statements | compile, in all | the slowest |
|---|---|---|---|
| gallery (the replay) | 215 | 79.3 s | reversion B 5.0 s, lead_lag B 3.8, regression B 3.6, lead_lag A 3.6, ramp C 2.7 |
| documents | 29 | 33.1 s | spec-13 11.0 s, guide-13 5.5, spec-15 4.1, spec-16 3.0 |
| the island's Sharpe (seven words, one line) | 1 | 7.7 s | by hand 0.6 s (`../ts-snowflake-lean-sql-2026-12-11/`) |

CI on #268's last commit: the island's job 3.1 minutes (its test 134 s), the replay's 4.3 minutes (the documents 201
s); the lean design's target was 8.

## What is left, and where it comes from

- **Several words over one line write a pipeline and a join each.** The translator writes a word as a column of its
  line's own table where the library has the word's rows form (`timeseries::rows::`, `TsWords.rowsForm`); 30 words have
  one. `volatility` and `sharpe_ratio` have none, so the island's Sharpe is seven pipelines joined on the date: 51 KB
  against 2.5 KB by hand. Design A's prototype leaves its compile where it is (8.0 s): it is not the checks.
- **A single word writes more than it needs.** The gallery's slowest statements are each one word (`dickey_fuller`,
  `r_squared`, `sharpe_ratio` with a ramp, `basket`, `correlation` over two lines, `lead_lag`).
- **The library's checks** are written in each word that reads the line (design A): the documents' prototype, 32.5 s to
  28.1 s.

## The steps, in order

Each is one PR, its answers unchanged (the gallery's 215 statements compared row by row on DuckDB; the #TS suites;
`run-cloud` on its final commit), its SQL pins only down, and its row below filled from a fresh run of the same
measurement on its final commit.

| # | step | what it changes | its target | PR | measured after |
|---|---|---|---|---|---|
| 1 | rows forms for `volatility` and `sharpe_ratio` | the library (each word's rows form, as its line form answers) | the island's Sharpe 7.7 s toward 1 s; spec-15, spec-16 down | #277 | the ramps only (below), and the lowering's `NullGuards.leanAll`. Measured on the final commit against main, every statement whose SQL changed, side by side, best of 5: the island's Sharpe 7.81 s to 4.55 s, ramp C 2.52 s to 0.99 s, ramp B 0.81 s to 0.35 s. No other statement's SQL changes (spec-15 and spec-16 among them), so none is slower |
| 2 | the pairs trade | the lowering: a value its own condition makes known, read once (planned as the words spec-13 and guide-13 read without a rows form, or that recompute one regression; the cost was found in the lowering, a general pass under the lean SQL design's "write no SQL that changes nothing", 2026-12-13) | spec-13 11.0 s and guide-13 5.5 s toward 2 s | #278 | the lowering's KnownConditions (below). Against main with step 1, every changed statement side by side, best of 5: the documents' 17 changed 23.3 s to 18.9 s (spec-13 10.73 s to 7.83 s, the bounded pass's own run, #278's audit; guide-13 5.46 s to 4.65 s, spec-15 3.37 s to 2.85 s, measured before the bounds on SQL the bounds left unchanged), the gallery's 14 9.56 s to 9.08 s, the island's Sharpe 4.51 s to 4.31 s; none slower. The target's 2 s is not reached: the z-score itself (the calendar window's statistics over the regression's residual) is the next cost |
| 3 | design A, A1 | the lowering: a checked value written once, read by name | the documents down; the gallery's raises down | not merged (the code: branch `claude/ts-checks-once-a1`) | against main with step 1 (before step 2), every changed statement side by side, best of 5, the slower ones again at best of 7: the gallery's 124 changed 31.5 s to 31.3 s, the documents' 23 changed 26.6 s to 24.7 s (spec-13 11.0 s to 9.0 s), the island's Sharpe 4.4 s to 3.5 s; ramp C -40%, product_streaks A -51%. One slower, spec-02 135 ms to 153 ms (+13%, in two runs): not merged, the finding below |
| 4 | design A, A2 | the lowering: a passed key check establishes the key | the documents down by the prototype's share (32.5 s to 28.1 s at 98570429ad: 14%) from the baseline's 33.1 | | |
| 5 | the gallery's tail | each statement over 1 s (22, 48 s in all), word by word, against a hand-written version where one exists (ramp C: 0.4 s) | each within 3 times its hand version, or the reason written here | | |
| 6 | the written-out-size guard | `//core:lean_sql_baseline_test` measures the #TS statements' MIR, shrink-only | holds every step above | | |

A step that measures no better than the noise (about 10% on one statement) is not merged; its finding is written
here instead.

## Findings

**Step 1 (2026-12-13).** Rows forms of all eight overloads took the island's Sharpe from 7.6 s to 1.1 s, but made
two kinds of statement slower, so only the ramps' four (Window(w, r), Window(all, r)) are kept:
- a plain `sharpe_ratio` over a costly value (gallery sharpe A to C, over `excess_returns`): 1.2 s to 6 s;
- several plain `volatility`s over one cheap line (documents guide-03): 0.46 s to 0.73 s.

The cause, measured by cutting the statements by hand: the answer's filter (`WHERE value IS NOT NULL`) re-reads
each value, and Snowflake writes a rows form's value out again with every window and the periods a year under it
(guide-03 without the filter: the rows forms 0.27 s, the line forms 0.42 s; each value the filter reads adds 0.15
s; a column computed for the filter or a common table expression does not stop it). The line forms' values come out
of a join, which the filter reads cheaply. So the plain forms keep their line forms, and the answer's filter is the
next lever for every rows form: a step for the user's word, not on this list.

Step 1 also judges again, after the final passes, a guard whose test reads a square root (`NullGuards.leanAll`): it
was judged while the root still held its check, which NonNegative leaves out only at the end. Only such a guard, never
a canon of printed text (#277's audit: a cast is not NULL-strict on every database), so no other statement's SQL
changes and no pin moves.

**Step 2 (2026-12-13).** The pairs trade's position (`CASE WHEN z > 2 THEN -1 WHEN z < -2 THEN 1 ELSE 0 END`) read
the z-score four times and its points test five, each written out in full: the z-score's points
`CASE WHEN <points> THEN zscore END` written again under a CASE of the same points, and SQL's NULL logic spelled
`z IS NOT NULL AND z > 2`. Two identities (`lowering/KnownConditions`), each exact within its bounds, read it twice
and its points once: a value under its own CASE arm's condition is that value, where the condition reads only its
row's own values and draws nothing (#278's audit: two `random()`s are two draws); and in a value CASE's condition,
`x IS NOT NULL` beside a comparison of `x` is left out, where no other conjunct may raise (#278's audit: the test's
FALSE ended the AND before a division by zero that its NULL lets the database read, on H2 even after it). Applied also to WHEREs and checks, the second made two_grids C 2.0 s to 4.0 s and
guide-14 0.40 s to 0.98 s (Snowflake plans by those null tests), though spec-16 went from 3.0 s to 0.7 s: so it is
kept to value CASEs, and spec-16's gain is a finding for later.

**Step 3 (2026-12-13).** A1 (`Fold.Budget.spend`: a column that holds a raise is moved by its first write but never
written a second time; `Fold.overCopied` likewise for a rule's copies) is measured and not merged. Two things found:
- Behind A1's extra level a square root's check stayed: `Definitions` stopped at a select's star, so NonNegative and
  KeyedCounts found no definition under it (ramp B 0.33 s to 0.54 s). Following one star to its source fixed it; the
  change is on the branch, a candidate on its own.
- spec-02 is slower (135 ms to 153 ms): in its union of each value's points, A1 isolates a checked average that no
  reader there reads, and a column holding a raise is never dropped, so the average and its windows are computed
  there for nothing. On main the average is written into its readers, and a later simplification of the reader drops
  it with its check (the check stays where the value itself is read). Without `overCopied`'s hook spec-02's SQL is
  the same, so the cause is `spend`'s refusal, which cannot know the column ends unread. A1 needs either that
  knowledge (refuse the second write only where the column is read after the final passes) or a way to drop an
  isolated check its readers no longer need; both are new mechanisms, for the user's word.

## Method

- `probe-build.diff`, `TsSqlProbeTest.java.txt`, `TsSqlProbe2Test.java.txt`: a temporary probe (never committed) that
  writes each statement's SQL for Snowflake and DuckDB.
- `sf_bench.py`: the compile timing, by `EXPLAIN` and `QUERY_HISTORY_BY_SESSION`'s `COMPILATION_TIME`; it reads the
  account from `~/.legendlite/cloud-pct.properties` and prints no secret.
- The raises: `../ts-guards-review-2026-12-12/` (this branch).
