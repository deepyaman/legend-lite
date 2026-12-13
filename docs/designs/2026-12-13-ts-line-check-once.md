# The #TS order check, once a line in the line's own filter; the correlation family's pairs read once (2026-12-13)

**Signed off:** the user, 2026-12-13: "Yes, I sign off on C2". Revised the same day before the sign-off: the refusal's
engine-independence is withdrawn (below, "Where it refuses").

## The problem

The lean SQL's closing plan (`docs/records/ts-lean-finish-2026-12-13/BURNDOWN.md`), step C2 (it was the finishing
plan's step 5): the gallery's statements over
1 s, each against a hand-written version. Six of them are one word: correlation_A and _B, vol_corr_C and _D, two_grids_C
and bonds_C (the rolling correlation of two lines' returns, 63 rows; about 2 s each). Their Snowflake compile, taken
apart by hand on main 61831be880 (`EXPLAIN`, best of 5). The later rows drop pieces, so they answer differently: they
show where the time goes, not a change to make.

| correlation_A | compile |
|---|---|
| lite today | 1.98 s |
| without the order check on each value (D8, below) | 1.24 s |
| also without the two lines' meeting check (D1) | 1.22 s |
| also without the pair masking repeated inside each window sum | 0.72 s |
| written by hand: the returns, the pairs masked once, five sums, the variance windows, both checks inside the values | 0.97 s |
| the same, the order check in each line's own WHERE instead | 0.47 s |
| the same, the order check in no value at all (the meeting check kept) | 0.43 s |
| a bare hand version: the returns, the pairs, five sums; no check, no variance windows | 0.12 s |

Two costs dominate:
- **The order check (D8, register S149).** `timeseries::lines::untied` wraps every value of a line read in order in
  `CASE WHEN (CASE WHEN n > 1 THEN <fail> ELSE TRUE END) THEN v END`, where n is the line's rows on that date, itself a
  window. Each of the word's eight window sums then reads a value that holds a raise and a second window.
  - Writing the raise as one literal, or flattening the two CASEs into one, helps little: 0.73 s and 0.81 s against
    0.97 s.
  - Moving the check out of the values does help: applied to lite's own SQL, it takes the six statements from 11.5 s to
    7.9 s, and regression_B from 3.2 s to 2.3 s.
- **The pairs.** `timeseries::correlation` computes its pairs (`pairs(first, second, ~pa, ~pb)`, each side NULL where the
  other is) but takes `corr` over the raw columns. Snowflake has no CORR over a sliding window, so its dialect writes the
  five sums, each masking the raw columns again (`CASE WHEN b IS NULL THEN NULL ELSE a END`).

## The rulings it rests on

- **S149** (the user, 2026-11-06, "Refuse, name the fix"; widened the same day, "Okay extend the refusal"). Over a line
  with several rows on one date, a word that reads it in order is refused, naming the fix. The reason: SQL keeps no
  order among one date's rows, so no answer is better than an arbitrary one.
- **The lean SQL design** (`docs/designs/2026-12-12-ts-lean-sql.md`). Every answer stays; no branching by database.
- **The second tenet** (`docs/TENETS.md`). What is refused is Pure's to decide. Both changes here are in the library, in
  Pure; the translator and the lowering are unchanged.
- **Design A** (`docs/designs/2026-12-12-ts-checks-once.md`). Its rule "nothing here answers where today it refuses, or
  refuses where today it answers" is kept, for both changes: only the order check's place changes, and the engines'
  corner below is recorded, not newly allowed.

## The approach

Two library changes in `projects/timeseries/model.pure`, one PR each, each measured on Snowflake before and after:

1. **The order check, once a line.**
   - `lines::untied`, and the rows forms that wrap their answer the same way (each `rows_o` extend of
     `timeseries::rows::*` in `projects/timeseries/model.pure`), filter the line once:
     `filter(r | lines::once($r.n))`, on the line's own rows, after n is counted. Today it wraps each value instead.
   - A filter that holds the check never drops a row: it is TRUE or it raises. So every answer is the same, and the
     refusal keeps its words.
   - **A recorded hazard, answered by measuring first.** The comment above `lines::untied` says the check is "never a
     filter of its own": on 2026-11-06 such a filter made H2's planner nest it exponentially, and `ts_island_test` ran
     out of memory. The lowering has changed much since. The first PR measures it again before anything else
     (`ts_island_test` on H2, its memory and time against main); if the hazard still holds, the PR stops and the design
     comes back to the user, rather than departing from it. The PR rewrites that comment to what is then true.
   - **Where it refuses: the same inputs as today, in SQL's terms and in the engines'.** In SQL's own terms every row
     of a derived table is computed, so today's check, in each value of the line's select, raises on exactly the
     inputs a check in the line's filter raises on: a line with several rows on one date (S149's wording).
     - Engines skip work no reader needs, and a check goes with it, wherever it is. Today's checks inside the values:
       with one line empty and the other holding a duplicate date, DuckDB answers lite's correlation_A, regression_A
       and regression_B with no rows instead of refusing; it skips the duplicated line's side of a join whose other
       side is empty (the hand-written targets, 2026-12-13).
     - A check in the line's own filter is no different: DuckDB moved such a check, a QUALIFY under a join, above
       the join and skipped it the same way (the reverse ablation, 2026-12-13). An earlier draft of this design said
       the filter's placement would make the refusal engine-independent; that was wrong, and is withdrawn.
     - So the refusal is where it is today: on every database wherever a row of the line reaches the answer; in the
       one corner where no row can (another line it meets is empty, so the answer is empty) an engine may answer
       the empty answer instead, today and after. The first PR writes that corner into the plan's findings
       (`docs/records/ts-lean-finish-2026-12-13/BURNDOWN.md`). Making it the
       same on every database needs the check outside the statement (a check statement of its own in the plan), a
       new mechanism and its own design, not this one.
   - The calendar windows, the whole-line figures and the per-point ones are not checked, as today.
2. **The correlation family's pairs read once.**
   - `correlation` (with `rSquared`, `leadLag` and the rest of the family over `pairs`) takes `corr` over its masked pairs
     (`rowMapper($r.pa, $r.pb)`), not over the raw columns.
   - Masking a pair that is already masked changes nothing: the same pairs, the same answers.
   - The PR measures whether the lowering keeps `pa` and `pb` as columns read by name, and adds nothing if the plain
     change already reaches the hand version's shape.

No new mechanism, no lowering pass, no change to the meeting check (D1). The plan's C2 row names the meeting check
too; it is left out because it costs 0.02 s (the table above), and the first PR corrects the plan's row to say so.

## What it will not do

- Change a refusal's words, or which words are checked.
- Change any answer, or any refusal: what SQL's own terms refuse is the same, and so is the engines' corner above
  (an empty answer where another line is empty). If any test's answer moves, it is listed for the user before the
  PR lands.
- Take the variance from the five sums instead of its own windows. It would round otherwise in the last digit, a moved
  answer, so it is left out.
- Touch the product's own guards (division, root, date range).

## The proof

- **Answers and refusals:** the #TS suites (`ts_documents_test`, `ts_island_test`, `ts_adversarial_test`,
  `ts_gsquant_parity_test`, `timeseries_library_test`), the replay's targets, the corpus, and the gallery's 215 statements
  compared row by row on DuckDB.
- **The refusal where it stands:** a test of each checked word over a line with a duplicate date that reaches the
  answer, refused with S149's words on every in-process database, before and after. Also a duplicate date where the
  other line has no row but later dates meet (the duplicate still feeds later rows' lag and returns): if an engine
  skips it, before or after, the corner in the plan is widened to say so.
- **The target:** Snowflake's compile of every statement whose SQL changes, side by side against main, best of 5, with
  nothing slower beyond the noise. The burndown's targets (`docs/records/ts-lean-finish-2026-12-13/BURNDOWN.md`):
  lead_lag A and B within 2 times their hand versions (targets 0.86 s and 0.74 s); the correlation family down by
  most of each statement's order-check ablation (removing the check entirely would save 19.5 s across the burndown's
  44 statements; the hand versions make the same checks at the line's level for 0.04 to 0.21 s each).
- **The tile:** `//datacube:bundle_budget_test` (the library's text is in the tile).

## Tier and landing

Tier 2 (the library is product code under the #TS tile's budget). Two PRs, the order check then the pairs. Each is
audited at an effort proportional to it, with `run-cloud` on its final commit. The first amends the register row S149:
its mechanism text (the check once a line, in the line's own filter) and the engines' corner (an empty answer where
another line is empty, today and after).

## Amended 2026-12-13: the lowering reads through a check

**Signed off:** the user, 2026-12-13: "Yes on c2", answering "Do you approve amending C2's design to allow that one
lowering change: a check-only filter treated as keeping every row?"

Building the first PR found two things the design did not foresee:
- **Where the filter goes.** Right after a line's rows a date are counted, every refusal holds. Placed after the form's
  windows instead, an engine read a ramp's own filter first and skipped the check on the rows it dropped: DuckDB lost
  two refusals (`TsIslandTest`, a tie in a ramp; `TsGsquantParityTest`, an adversarial case). So the filter goes right
  after the count.
- **What that costs.** There, the filter is a level of its own, and the lowering's chain of levels (`SelectLayers`,
  which lays out a chain of windows each once) stopped at any level with a WHERE: a statement of hedge_ratio and
  residual computed their regression twice (`TsIslandTest.aPairsHedgeRatioAndResidualComputeTheirRegressionOnce`).

The amendment: `SelectLayers` treats a WHERE whose every conjunct is a CASE of TRUE or raising arms as keeping every row,
so the chain reads through it, and writes the check again as a WHERE of the lowest level its reads allow, never as a
column (an engine may skip a column no one reads, and the check with it). It is the one change to the lowering; the
rest of the design stands. The hazard of 2026-11-06 was measured first, as the design required: H2's planner no longer
nests such a filter (`ts_island_test`'s heap peaks about 200 MB of 512).

## Amended 2026-12-13 (second): three more lowering changes, and the targets as measured

**Signed off:** the user, 2026-12-13: "Yes, amend and merge", answering "C2 (#289) now: gallery 62.0 s → 49.3 s
(−21%), excess D and total_return B faster than main, answers unchanged. It made three lowering changes beyond the
approved design (keyed counts folded in a QUALIFY; C1's rewrite reading a QUALIFY; the top QUALIFY's check moved to
where its inputs are). Left short: spec-02 +0.07 s (the grid's 3 copies), lead_lag 1.8 s vs 0.9 s (C3's keys). Amend
the design, accept those two, run the third audit round and merge?"

The measurement found three things the first amendment did not foresee, each now part of this design:
- **A keyed count's check in a QUALIFY.** With the check a filter, a line of a table whose key is its instrument and
  date had its check in a QUALIFY, where the keyed fold did not reach it. `KeyedCounts` folds such a count to 1 there
  too, drops a clause left TRUE, and writes a QUALIFY left with no window as the WHERE it then is (DuckDB refuses a
  QUALIFY with no window function: guide-06, guide-07) -- not under a GROUP BY, a HAVING or an aggregate with no keys,
  nor where the QUALIFY holds a subquery.
- **C1's rewrite reads a QUALIFY.** The answer's not-null filter now sat in a QUALIFY beside the check, where
  `NotNullColumns` did not read it (reversion B 2.9 s back to 5.0 s); it reads a QUALIFY as it reads a WHERE.
- **The outermost word's check.** Its line is the statement's whole value, so its check was a window over everything
  the statement computes, in the top's QUALIFY. `SelectLayers` writes that check where its reads are, as it does a
  checking WHERE, the QUALIFY's other filters staying the top's WHERE above every window (excess D 1.71 s on main to
  1.47 s, total_return B 139 ms to 127 ms).

The targets, as measured and accepted: nothing slower beyond the noise but spec-02, +0.07 s, whose check runs in the
three copies of each line the answer's grid reads (a finding of the plan); lead_lag A and B at 1.86 s and 1.82 s, from
3.7 s, the rest left to the plan's step C3 (declared keys).
