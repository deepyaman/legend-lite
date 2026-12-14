# Closing the #TS lean SQL: the burndown (2026-12-13)

The user, 2026-12-13: "Great, I approve you doing whatever we need here to wrap up this program, get as close to hand
written/floor that makes sense without hard coding or bad tricks / Let's get to the finish line! And close this out! /
Push product learnings back into the product where it makes sense, don't force it but if we learn something very smart
about SQL in general that everyone will benefit don't shy away from making product better only where it makes sense".
Before that, the same day: "Yes, Let's go", adding to this plan the use of declared primary keys and NOT NULL columns.

This page replaces `PLAN.md`'s steps 4 to 6. Steps 1 and 2 are merged (#277, #278); step 3 (A1) is a finding there.
The rulings stand: the lean SQL design (`docs/designs/2026-12-12-ts-lean-sql.md`) and design A
(`docs/designs/2026-12-12-ts-checks-once.md`). Any step below that needs a new mechanism or a new design says so.

## What a statement is measured against

- **Now:** Snowflake's compile of the statement at main aa95a5e1fd, best of 5 (`baseline-main-aa95a5e1fd.tsv`, 245
  rows): the gallery's 215 statements 72.6 s in all, the documents' 29 25.4 s, the island's Sharpe 4.9 s. 35 of the
  gallery's statements are over 0.5 s and hold 54.9 s of its 72.6.
- **Hand:** the same statement written by an expert, with the same answers (compared on DuckDB and on Snowflake) and the
  same checks and refusals (each check tested with data that should trip it).
- **Floor:** the hand version without the checks. Where a check written well costs little, hand and floor are close.
- **Ablation:** lite's own SQL with one habit removed or moved, timed only, to find what each habit costs.
- **Reverse ablation:** the hand version with one of lite's habits put back.

Per statement: `burndown-2026-12-13.tsv` (now, the gallery's hand and floor, and the seconds each ablation and the
keyed run save). Every figure on this page is from that file, unless it names its own run. The documents' hand and
floor are from their own hand run, which timed lite again beside them: spec-13 8.20 s, guide-13 4.48, spec-15 2.73,
spec-16 2.89.

## What was learned about SQL (Snowflake's compile)

1. **A check written per value is what is expensive, not the check.** The hand versions make the same checks at the
   line's own level, on plain columns: hand minus floor is 0.04 to 0.21 s in nine of the fourteen, and 0.69 to 1.15 s
   in reversion B and C and the three sharpes. Lite wraps every value that reads the line in the check, so each value's definition carries
   it. If the order check cost nothing, the burndown's 44 statements would save 19.5 s.
2. **The answer's filter `WHERE value IS NOT NULL` makes Snowflake write the value out a second time, in full.** The
   same condition over the value's inputs, as plain columns where they are, costs little. Written that way by hand:
   regression B 3.44 s to 1.93 s, reversion B 5.12 s to 2.76 s, correlation A 1.98 s to 1.69 s. A boolean column
   computed beside the value and read from above saves nothing, because Snowflake writes its definition out again.
3. **Nesting depth and a sub-expression written twice cost almost nothing**, measured by reverse ablation. Masks inside
   sums (reversion B +1.42 s) and a computation done twice (macd C +0.28 s) do cost.
4. **A declared primary key helps by about 30%.** With PRIMARY KEY declared on the gallery's samples, its 35
   statements over 0.5 s went from 54.9 s to 38.8 s: the product already proves the checks can never fire there
   (KeyedCounts, then #271's rule). Two got slower: interpolate A +33%, macd C +12%. The documents' tables already
   declare their keys, so their baseline has this.
5. **Some cost is in the program, not the SQL habits.** spec-13 is 6.5 s even by hand. spec-15 lines up its series
   through repeated unions and joins (0.38 s by hand, against 2.73 s in the same run). spec-16 computes every date
   when only the last one is answered (1.05 s by hand, 0.51 s written as an as-of, against 2.89 s).

## The burndown

The target is 2 times the hand version, or "done" where lite is already there. A ratio comes from the same run as
the hand version (for the documents, the lite times above). A lever's figure is the seconds its ablation saves ("by
hand" where the rewrite was written by hand; "in reverse" where it is the cost of putting the habit back into the
hand version).

| statement | now | hand | floor | target | the levers that reach it |
|---|---|---|---|---|---|
| reversion B | 5.18 | 2.40 | 1.28 | 4.80 | C1 (−2.36 by hand), C4 masks (+1.42), C3 keys (−2.25) |
| lead_lag B | 3.91 | 0.37 | 0.33 | 0.74 | C2 (order check −2.17), C3 keys (−1.64) |
| lead_lag A | 3.76 | 0.43 | 0.35 | 0.86 | C2 (order check −2.07), C3 keys (−1.80) |
| regression B | 3.28 | 0.36 | 0.32 | 0.72 | C1 (−1.51 by hand), C2 (order check −1.36) |
| basket B | 2.22 | 0.40 | 0.26 | 0.80 | C1 (filter +0.25 in reverse), C2 guards (−0.78) |
| correlation A | 1.93 | 0.37 | 0.30 | 0.74 | C1, C2 (order check −0.94) |
| macd C | 1.76 | 0.59 | 0.38 | 1.18 | C4 computed twice (+0.28), C2 guards (−0.66) |
| reversion C | 1.52 | 1.25 | 0.56 | done (1.2×) | |
| macd B | 1.18 | 0.53 | 0.39 | 1.06 | C2 guards (−0.45) |
| regression A | 1.16 | 0.29 | 0.23 | 0.58 | C1 (filter −0.68 by ablation) |
| basket A | 0.72 | 0.14 | 0.09 | 0.28 | C1 (filter −0.32 by ablation) |
| sharpe A, B, C | about 1.2 | 3.1 to 3.4 | 2.2 | done: lite is faster | |
| spec-13 | 7.55 | 6.53 | 6.30 | done (1.3×) | |
| guide-13 | 4.47 | 2.73 | 2.83 | done (1.6×) | |
| spec-15 | 3.00 | 0.38 | 0.30 | 0.76 | C5: the program's shape |
| spec-16 | 2.81 | 1.05 | 0.73 | 2.10 | C5: the program's shape |

Twelve more statements have no hand version yet. Five have correlation A's profile: removing the order check saves
0.76 to 0.91 s, removing the answer's filter 1.22 to 1.44 s (correlation B, vol_corr C and D, two_grids C, bonds C).
Seven save less: benchmark B 0.58 and 1.04 s, vol_corr E and beta A, B and C about 0.33 and 0.5 s, benchmark A 0.30 and
0.58 s, excess D 0.18 and 0.90 s. The twelve are 17.8 s in all. Each step's target for them is its own ablation
column in the file. When correlation A meets its target they are measured again, and any that falls behind its
expected saving gets its own hand version.

## The steps, in order

Each step is one PR. Its answers don't change:
- the gallery's 215 statements, compared row by row on DuckDB;
- the #TS suites;
- `run-cloud` on its final commit.

Its SQL pins only go down. It is measured on its final commit against main: every statement whose SQL changed, side by
side, best of 5. A step that saves no more than the noise (about 10% on one statement), or makes any statement slower
beyond it, is not merged; its finding is written here instead.

| # | step | what it changes | its target |
|---|---|---|---|
| C1 | **the answer's not-null filter, on plain columns** | a general lowering pass. A filter `value IS NOT NULL` becomes the same condition over the value's inputs, passed up as plain columns: through a CASE's arms (a NULL arm is FALSE), an arithmetic's operands, and a quotient whose divisor can be neither zero nor NULL (a positive number literal in `greatest_ignore_nulls`). A check (a CASE whose condition raises) stays the CASE's condition, read before its arms, so it refuses on the same rows as now. It helps any query whose answer is filtered on a computed value | regression B ≤ 2.0 s, reversion B ≤ 3.0 s, correlation A down, none slower. spec-15 is the watch: taking its filter away made it 12 s slower |
| C2 | **the order check once a line** | the library: the order check (D8) written once a line, in the line's own filter right after its rows a date are counted, not in each value; the lowering's chain of levels reads through a filter that only checks, and writes a QUALIFY's check where its reads are; `KeyedCounts` and `NotNullColumns` read a QUALIFY as they read a WHERE (`docs/designs/2026-12-13-ts-line-check-once.md`, signed off and amended twice on the user's word, 2026-12-13). The meeting check (D1) is left out: it costs 0.02 s. The refusal is where it was; the engines' corner (an empty answer where another line is empty) is as it was | lead_lag A and B ≤ 0.9 s; every other statement down by most of its `order` column |
| C3 | **declared keys and NOT NULL columns** | keys are already in the product (S147, #271). The work: the two statements keys made slower (interpolate A, macd C); a paragraph telling Snowflake users that declaring a store's primary key lets lite leave out the checks it proves; reading DuckDB's catalog keys (the one catalog lite reads). NOT NULL is not measured yet: find whether a column the store declares NOT NULL reaches the lowering as never NULL. If the product doesn't already trust it, trusting it is a new difference from upstream where the data breaks the declaration (as S147 is for keys): a register row the user rules, before the work. The gallery's baseline stays without keys: it is the worst case, which is the honest one | the gallery's 35 over 0.5 s −30% with keys declared, and nothing slower |
| C4 | **small general passes**, each measured on its own | a pair's masks computed below the windows (reversion B); a value computed twice, written once (macd C); a division's or a logarithm's check that reads its operand twice | each past the noise, or a finding |
| C5 | **the documents' shapes, fixed** (the user, 2026-12-14: "It looks like c5 has 4 real things to fix ... Why is it documentation only?") | each its own PR: the calendar windows of the library's functions over a line of dates in one window frame, not a join of the line to itself (spec-15's 1-year max, min and volatility); reversion B's line check, written with the ramp's row filter in one condition, read where its reads are; spec-16's trailing windows computed on its one answered date, not on every date (a design first); spec-15's lines lined up by one union and a forward fill, not a union, a group and a join a line (a design first); spec-02's check read once across the three copies of a line, if it stays simple | each past the noise, or a finding |
| — | **the window filter (#290), finished** (the user, 2026-12-14: "fix 290 before we lock c6 in case we have to make bigger changes in 290 that impact TS") | legend-engine's edition across a user function call; it changes no #TS statement's SQL today (432 gallery and 60 documents and island files, byte for byte) | lands before C6 |
| C6 | **the size guard for #TS** | the gallery's and documents' statements added to `//core:lean_sql_baseline_test`, shrink-only, so no later change grows them unnoticed. Today it measures none of them | holds every step above |

## Done

The program is closed when:
- every statement in the burndown is at its target, or the reason it isn't is written here;
- every step above is merged, or written here as a finding;
- the final measurement is in, with the same runner, all 245 statements, best of 5, against
  `baseline-main-aa95a5e1fd.tsv`, and its totals are written here.

The runner (`sf_bench.py`) and the probe stay in this folder as tools run by hand. Nothing runs nightly: Snowflake time
costs money and is noisy, and the size guard (C6) catches growth on every PR for free.

## Findings

**C1 (2026-12-13): the answer's not-null filter, on plain columns.** `lowering/NotNullColumns`. Measured on its
final commit against main, every statement whose SQL changed, side by side, best of 5: the gallery's 51 went from
30.23 s to 24.77 s (−18%), the documents' one (guide-06) 33 ms to 32 ms, the island's Sharpe unchanged (its SQL is
the same). The answers are unchanged: the 216 statements the gallery's comparison reads, row by row on DuckDB.
- reversion B 4.84 s to 2.89 s (its hand version 2.9 s), regression B 3.24 s to 1.87 s, two_grids C −21%, beta B −21%,
  correlation B −16%, excess D −14%, correlation A and vol_corr C −10%.
- Slower: none past the noise at best of 9 (bonds C, first +5%, is −11%; pair B +2%), except a few statements of about
  40 ms that are about 4 ms slower, +10% at best of 9 (index B 37 to 41 ms, percent_change B from a date 45 to 50 ms):
  the columns the pass reads keep a level the final pruning would have merged away. Put to the user: they are below
  what the timer resolves well, and the 51 together are 18% faster.
- Its audit (#285, round 1) found three shapes the gallery never takes, each now refused by the pass and tested: a
  side an outer join pads with NULLs (a wrong answer: the condition was TRUE on the padded row), a testing select
  with a star (the columns brought up leaked into its answer), a condition holding a subquery (renamed with the
  select's columns). Also: a check in the ELSE of a guard stays in its branch (no AND, which keeps no order), and the
  clamp's GREATEST is taken apart only over the dividend's own columns (a GREATEST is NULL where an operand is on some
  databases, not on others). The gallery's SQL is the same after these fixes, byte for byte.

What the first build missed, each found by a measurement or a guard and each made a rule of the pass:
1. **Take a quotient apart where its divisor is never zero**: the correlation's clamp `c / greatest(1.0, abs(c))`,
   `NULLIF(x, 0)`, and a divisor an earlier condition of its CASE tested `= 0`. Without it the condition carried the
   whole value (the first build: 27 statements 34.34 s to 33.85 s).
2. **Read only plain columns and the value's own conditions.** Where an arm could not be taken apart, the first build
   copied it into the filter; that grew two Cypher statements of the core set (the SQL size pins caught it) and costs
   what it saves. Such a filter is now left as it is.
3. **Take something apart, or leave it.** A value that is a column under its CASE saves nothing, and passing its columns
   up kept a level the pruning would have merged (the island's Sharpe 4.3 s to 4.8 s). Now it is left as it is.
4. **Take the value apart at the level that computes it, no deeper.** Followed into the windows its quotient reads,
   reversion B saved nothing (5.0 s): each window column exposed from deeper is one more definition Snowflake writes
   out. Stopped at the quotient's own column, 2.9 s.
5. **Do not write a NULL test a comparison already makes.** `CASE WHEN se = 0 THEN FALSE ELSE b IS NOT NULL AND se IS
   NOT NULL END` written `NOT se = 0 AND b IS NOT NULL` (exact: `se = 0` is NULL where se is, and a WHERE drops NULL).
   With the test of `se` reversion B compiled in 4.9 s, without it 2.9 s: Snowflake's compile pays for a NOT NULL test
   of a column computed deep down. It is the learning of this step most worth keeping: the same holds for any filter.

**C2 (2026-12-13): the order check once a line.** The library (the 55 rows forms and `untied`) and
`sql/dialect/SelectLayers` (it reads through a WHERE that only checks and writes the check again at the lowest level its
reads allow), and what the measurement found, each fixed:
- `KeyedCounts` folds a keyed count in a QUALIFY too, and writes a QUALIFY left with no window as a WHERE (DuckDB refuses
  a QUALIFY without one);
- `NotNullColumns` reads a QUALIFY as it reads a WHERE (reversion B had lost C1's gain, 2.9 s to 5.0 s);
- `SelectLayers` writes the check of a chain's top QUALIFY (any select's, at any depth of the statement) where its
  reads are too, the QUALIFY's other filters staying the top's WHERE above every window, each read as a column where
  it is one of the chain's values (#289's third audit: a Boolean column written again at the top read a table out of
  scope). The outermost word's line is the statement's whole value, and its check
  had been a window over everything the statement computes: measured with only that check removed, excess D 1.77 s
  against 1.61 s, total_return B 146 ms against 125 ms, reversion B 2.83 s against 1.85 s.

Measured on its final commit against main with C1, every statement whose SQL changed, side by side, best of 5 (and best
of 9 where a first run's figure moved past the noise):
- the gallery's 154 went from 62.02 s to 49.25 s (−21%): lead_lag A 3.73 s to 1.86 s and B 3.69 s to 1.82 s (their
  targets, 0.86 s and 0.74 s, not met: C3's keys are the rest), vol_corr D −41%, regression B −37%, excess D 1.71 s to
  1.47 s, total_return B 139 ms to 127 ms; nothing slower past the noise;
- the documents' 29 went from 25.03 s to 25.57 s, inside the noise (spec-01's +56% and spec-10's +107% were noise:
  802 ms against 774 ms and 112 ms against 116 ms at best of 9); spec-12 −35%, spec-04 −31%; the island's Sharpe 4.52 s
  to 4.25 s;
- the SQL: the gallery's statements 8% smaller and their order checks 402 to 243 (fewer in 128, more in 4), the
  documents' 3% smaller and 63 to 43;
- the answers unchanged: the 216 statements the gallery's comparison reads, row by row on DuckDB, and every #TS suite.

Slower, and accepted by the user (2026-12-13, "Yes, amend and merge"): **spec-02, +0.07 s** (158 ms to 232 ms here, +62% and +79% in two earlier runs). The answer's
grid reads each line three times (its instruments, its periods, its values) and the check on the line's rows now runs in
all three; a check in a value's column was dropped with the column by the two copies that do not read it. Without the
two extra copies spec-02 is main's again (151 ms). Taking them out soundly needs a check read once a statement across
copies of a line, where an engine may skip a join's side: left as a finding. reversion B keeps the check at its top
(+4%, noise): its ramp's check is one condition with the ramp's row filter, below the top, which ends the chain.

**C3 (2026-12-14): declared keys and NOT NULL columns, a finding.** Measured on main with C1 and C2 (47db7b31bd),
every gallery statement with and without PRIMARY KEY declared on the samples' natural keys (prices symbol and date,
rates tenor and date, macro series and date, cash currency and date), side by side, best of 5, re-timed at best of 9
where a first run moved past the noise:
- keys now save 15% of Snowflake's compile time: the gallery's 215 went from 58.60 s to 50.09 s, the 32 statements over 0.5 s from 39.90 s to
  33.63 s (−16%). The target (−30% over the 35 over 0.5 s) is not met, and for a good reason: C1 and C2 now leave out
  for every store most of what only a key left out before. Unkeyed, those statements take 39.9 s, where they took
  38.8 s with keys at the baseline;
- nothing is slower with keys: interpolate A, +33% with keys at the baseline, is 491 ms unkeyed and 458 ms keyed;
  macd C, +12%, is 2.22 s and 1.95 s. The first run's three (candles_weekly A +68%, percentiles D +58%, excess C +16%)
  were noise: 243 against 232 ms, 106 against 113 ms, 203 against 207 ms at best of 9;
- the step's one change to the lowering, a CASE a key's decided check leaves folded to its value (`KeyedCounts`,
  `ConstantArms`), saves nothing measurable: the 23 statements it changes went from 12.30 s to 12.19 s keyed. Merged
  for its shorter SQL, on the user's word (2026-12-14: "Merge the shorter sql for sure"), past this page's rule: the
  keyed gallery's SQL is shorter in 24 statements on DuckDB, the unkeyed one's in 3 (ramp B and C: a `CASE WHEN TRUE`
  around a value), and the gallery's answers are the same (the 216 statements its comparison reads on DuckDB, with
  keys and without). Only a value that reads a column is folded so: a literal keeps its rules (a number held at the
  CASE's type, a text never folded), as #291's first audit found a bare `1` beside a SMALLINT overflows on DuckDB;
- NOT NULL is already trusted, so no new difference from upstream: a column the store declares NOT NULL or PRIMARY
  KEY is typed `[1]` (`compiler/element/StoreCompiler`), as legend-engine types it, and the lowering's not-null pass
  reads that (`lowering/NotNullColumns`). Snowflake enforces NOT NULL, though not a primary key;
- reading DuckDB's catalog keys is not one place but five: core's catalog question (`DuckDb.catalogColumnsQuery`), the
  browser's upload that reads its answer, the Python compiler's, and the warehouse's own questions for DuckDB and
  Postgres. Left as a follow-up of its own (every reader at once, with its tests), not forced into this step;
- the paragraph for Snowflake users is in the guide for quants, "Declaring your table's key".

**A filter written after a window is written under it (found while testing C1, 2026-12-13), not this program's.**
`->extend(over(~dept, ~ID->ascending()), ~n:{p,w,r|$p->lag($r).ID})->filter(x|$x.salary > 85.0)` over the island's
EMP table puts the filter in the window's own WHERE, which runs before the window, so the window reads only the rows the
filter keeps (row 4's previous ID is NULL where the window over every row gives 3). A spike the same day read both
upstreams: legend-pure computes the window over every row and then filters, for every form (its interpreter; its own
manifest records that answer for PCT `testExtendFilterOutNull`); legend-engine, run on H2 and DuckDB, does the same
for every form but one, an `extend` of a single aggregate column over a window, which its SQL generator does not wrap in
a subquery (`pureToSQLQuery.pure`), so a filter after it runs first. Lite filters first for every form: its `lag`,
row-number and rank windows answer as neither upstream does, and `RelationMappingWindowSeamTest`'s John = 1 is not
legend-engine's answer (2, run). The user, 2026-12-13: "The rule is that each edition is faithful to its upstream -
pure edition to pure and engine edition to engine - lite I think we said to use Pure mostly" (the edition ruling of
2026-11-25). So `pure` and `lite` compute the window first, `engine` keeps legend-engine's one exception, S16 is
corrected, and lite's difference from legend-engine for that one form is a register row. Its own PR, after C2.
