// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.lowering;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.legend.sql.OutputCol;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlType;
import com.legend.testbackend.TestBackends;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link NotNullColumns}: an answer's filter {@code v IS NOT NULL}, over a value a select below computes, read from the
 * value's own inputs passed up by name, where it takes a computation apart -- and each place it must not reach: a
 * value that is a column under its CASE (it would take nothing apart, and its passed columns can keep a level that
 * would have been merged away: the island's Sharpe, 2026-12-13), a quotient whose divisor may be zero, an arm it
 * cannot take apart (copied, it would cost what it saved: the core set's Cypher statements). A check stays its CASE's
 * condition, read before its arm, so it refuses on the rows it refused on.
 */
class NotNullColumnsTest {

    private static SqlExpr num(String table, String name) {
        return SqlExpr.Column.of(table, name, SqlType.Scalar.DOUBLE, true, OutputCol.Origin.DERIVED);
    }

    private static SqlSource.Table t(String alias) {
        return new SqlSource.Table("t", alias, List.of(), false, Map.of(), com.legend.sql.NameQuoting.BARE);
    }

    private static SqlSelect select(SqlSource from, SqlExpr where, Map<String, SqlExpr> projections) {
        List<SqlSelect.Projection> ps = new java.util.ArrayList<>();
        projections.forEach((name, e) -> ps.add(new SqlSelect.Projection(e, name,
                new OutputCol(name, SqlType.Scalar.DOUBLE, true, OutputCol.Origin.DERIVED))));
        return SqlSelect.starOf(from).withProjections(ps).withWhere(where);
    }

    private static SqlExpr notNull(SqlExpr e) {
        return SqlExpr.Call.of(SqlFn.IS_NOT_NULL, e);
    }

    private static SqlExpr dbl(SqlExpr e) {
        return new SqlExpr.Cast(e, SqlType.Scalar.DOUBLE, SqlExpr.Reason.OPERATOR);
    }

    private static SqlExpr when(SqlExpr condition, SqlExpr then, SqlExpr otherwise) {
        return new SqlExpr.Case(List.of(new SqlExpr.Case.When(condition, then)), otherwise, SqlExpr.Reason.OPERATOR);
    }

    private static final SqlExpr ZERO = new SqlExpr.IntLit(0);

    /** {@code SELECT t1.v FROM (SELECT <value> AS v FROM t AS t0) AS t1 WHERE <test of t1.v>}. */
    private static SqlQuery answer(SqlExpr value, java.util.function.UnaryOperator<SqlExpr> test) {
        SqlSelect inner = select(t("t0"), null, Map.of("v", value));
        SqlExpr v = num("t1", "v");
        return select(new SqlSource.Subselect(inner, "t1", null), test.apply(v), Map.of("v", v));
    }

    /** The select's WHERE, as the in-process database writes it. */
    private static String where(SqlSelect s) {
        SqlExpr w = java.util.Objects.requireNonNull(s.where());
        String text = sql(select(t("t9"), w, Map.of("one", new SqlExpr.IntLit(1))));
        return text.substring(text.indexOf(" WHERE ") + " WHERE ".length()).trim();
    }

    private static String sql(SqlQuery q) {
        return TestBackends.inProcess().get(0).dialect().render(q).toString().replaceAll("\\s+", " ");
    }

    /** A quotient its CASE guards against a zero divisor. */
    private static final SqlExpr GUARDED = when(SqlExpr.Call.of(SqlFn.EQUAL, num("t0", "y"), ZERO),
            new SqlExpr.NullLit(), SqlExpr.Call.of(SqlFn.DIVIDE, dbl(num("t0", "x")), dbl(num("t0", "y"))));

    @Test
    void aGuardedQuotientIsReadFromItsInputs() {
        SqlSelect lifted = (SqlSelect) NotNullColumns.lean(answer(GUARDED, NotNullColumnsTest::notNull));
        // CASE WHEN y = 0 THEN FALSE ELSE x IS NOT NULL AND y IS NOT NULL END: y = 0 not TRUE and y not NULL is
        // NOT y = 0, which is NULL where y is (a WHERE's FALSE); y's own NULL test is not written again
        assertEquals("NOT \"t1\".\"nn0_y\" = 0 AND \"t1\".\"nn0_x\" IS NOT NULL", where(lifted));
        String rewritten = sql(lifted);
        // NOT v IS NULL is the same test
        assertEquals(rewritten, sql(NotNullColumns.lean(answer(GUARDED, v -> SqlExpr.Call.of(SqlFn.NOT,
                SqlExpr.Call.of(SqlFn.IS_NULL, v))))));
    }

    @Test
    void aClampedQuotientAndAnArithmeticAreReadFromTheirInputs() {
        // c / greatest(1.0, abs(c)): the divisor is at least 1, never NULL
        SqlExpr clamp = SqlExpr.Call.of(SqlFn.DIVIDE, dbl(num("t0", "x")), dbl(SqlExpr.Call.of(SqlFn.GREATEST,
                new SqlExpr.DecimalLit(java.math.BigDecimal.ONE), SqlExpr.Call.of(SqlFn.ABS, num("t0", "x")))));
        assertEquals("\"t1\".\"nn0_x\" IS NOT NULL",
                where((SqlSelect) NotNullColumns.lean(answer(clamp, NotNullColumnsTest::notNull))));
        // the same operand twice is tested once
        SqlExpr square = SqlExpr.Call.of(SqlFn.TIMES, num("t0", "x"), num("t0", "x"));
        assertEquals("\"t1\".\"nn0_x\" IS NOT NULL",
                where((SqlSelect) NotNullColumns.lean(answer(square, NotNullColumnsTest::notNull))));
    }

    @Test
    void aCheckStaysTheConditionReadFirst() {
        // CASE WHEN <check> THEN v ELSE NULL END: the check is the condition of the rewritten test, read before its arm
        SqlExpr raise = SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(RaiseKind.DIVIDE_BY_ZERO, List.of()));
        SqlExpr check = when(SqlExpr.Call.of(SqlFn.GREATER, num("t0", "m"), new SqlExpr.IntLit(1)), raise,
                new SqlExpr.BoolLit(true));
        String rewritten = where((SqlSelect) NotNullColumns.lean(answer(when(check, GUARDED, new SqlExpr.NullLit()),
                NotNullColumnsTest::notNull)));
        assertEquals(true, rewritten.startsWith("CASE WHEN CASE WHEN \"t1\".\"nn0_m\" > 1 THEN"), rewritten);
        assertEquals(true, rewritten.contains("THEN NOT \"t1\".\"nn0_y\" = 0 AND \"t1\".\"nn0_x\" IS NOT NULL ELSE"
                + " FALSE END"), rewritten);
    }

    @Test
    void aGuardOverAColumnNothingTestsStaysACase() {
        // z > 0 is NULL where z is, and nothing else tests z: NOT (z > 0) AND ... would drop the rows CASE keeps
        SqlExpr sum = when(SqlExpr.Call.of(SqlFn.GREATER, num("t0", "z"), ZERO), new SqlExpr.NullLit(),
                SqlExpr.Call.of(SqlFn.PLUS, num("t0", "x"), num("t0", "y")));
        assertEquals("CASE WHEN \"t1\".\"nn0_z\" > 0 THEN FALSE ELSE \"t1\".\"nn0_x\" IS NOT NULL AND \"t1\"."
                + "\"nn0_y\" IS NOT NULL END", where((SqlSelect) NotNullColumns.lean(answer(sum,
                NotNullColumnsTest::notNull))));
    }

    @Test
    void aFilterThatWouldTakeNothingApartIsLeftAsItIs() {
        // a column under its CASE
        SqlQuery bare = answer(when(SqlExpr.Call.of(SqlFn.GREATER, num("t0", "y"), ZERO), num("t0", "x"),
                new SqlExpr.NullLit()), NotNullColumnsTest::notNull);
        assertSame(bare, NotNullColumns.lean(bare));
        // a quotient whose divisor may be zero (a NULL there on one database, an error on another)
        SqlQuery unguarded = answer(SqlExpr.Call.of(SqlFn.DIVIDE, dbl(num("t0", "x")), dbl(num("t0", "y"))),
                NotNullColumnsTest::notNull);
        assertSame(unguarded, NotNullColumns.lean(unguarded));
        // an arm it cannot take apart
        SqlQuery upper = answer(when(SqlExpr.Call.of(SqlFn.GREATER, num("t0", "y"), ZERO), SqlExpr.Call.of(SqlFn.TIMES,
                num("t0", "x"), SqlExpr.Call.of(SqlFn.SQRT, num("t0", "y"))), new SqlExpr.NullLit()),
                NotNullColumnsTest::notNull);
        assertSame(upper, NotNullColumns.lean(upper));
    }

    @Test
    void aSideAJoinPadsIsNotFollowed() {
        // #285's audit, 2: on a LEFT join's unmatched row every column of the right side is NULL; a test TRUE there
        // (CASE WHEN x > 0 THEN x IS NOT NULL ELSE TRUE END) would keep a row whose value is NULL
        SqlExpr arm = when(SqlExpr.Call.of(SqlFn.GREATER, num("t0", "x"), ZERO),
                SqlExpr.Call.of(SqlFn.TIMES, num("t0", "x"), new SqlExpr.IntLit(2)), new SqlExpr.IntLit(0));
        SqlSelect right = select(t("t0"), null, Map.of("v", arm));
        SqlExpr v = num("t2", "v");
        for (SqlSource.Join.Kind kind : List.of(SqlSource.Join.Kind.LEFT, SqlSource.Join.Kind.FULL,
                SqlSource.Join.Kind.ASOF_LEFT)) {
            SqlSource joined = new SqlSource.Join(t("t9"), new SqlSource.Subselect(right, "t2", null), kind,
                    SqlExpr.Call.of(SqlFn.GREATER, num("t9", "id"), ZERO));
            SqlQuery q = select(joined, notNull(v), Map.of("v", v));
            assertSame(q, NotNullColumns.lean(q), kind.toString());
        }
        // a RIGHT join pads its left side: the subselect there is not followed
        SqlSource padsLeft = new SqlSource.Join(new SqlSource.Subselect(right, "t2", null), t("t9"),
                SqlSource.Join.Kind.RIGHT, SqlExpr.Call.of(SqlFn.GREATER, num("t9", "id"), ZERO));
        SqlQuery rightJoined = select(padsLeft, notNull(v), Map.of("v", v));
        assertSame(rightJoined, NotNullColumns.lean(rightJoined));
        // nor through a level that only passes the value on over a LEFT join's padded side
        SqlSelect passing = select(new SqlSource.Join(t("t9"), new SqlSource.Subselect(right, "t2", null),
                SqlSource.Join.Kind.LEFT, SqlExpr.Call.of(SqlFn.GREATER, num("t9", "id"), ZERO)), null, Map.of("v", v));
        SqlExpr pv = num("t3", "v");
        SqlQuery passed = select(new SqlSource.Subselect(passing, "t3", null), notNull(pv), Map.of("v", pv));
        assertSame(passed, NotNullColumns.lean(passed));
        // the side a join never pads is followed
        SqlSource inner = new SqlSource.Join(t("t9"), new SqlSource.Subselect(right, "t2", null),
                SqlSource.Join.Kind.INNER, SqlExpr.Call.of(SqlFn.GREATER, num("t9", "id"), ZERO));
        SqlSelect followed = (SqlSelect) NotNullColumns.lean(select(inner, notNull(v), Map.of("v", v)));
        assertEquals(true, where(followed).contains("nn0_x"), where(followed));
    }

    @Test
    void aTestingSelectWithAStarIsLeftAsItIs() {
        // #285's audit, 3: its star would answer the columns brought up
        SqlSelect inner = select(t("t0"), null, Map.of("v", GUARDED));
        SqlQuery starred = SqlSelect.starOf(new SqlSource.Subselect(inner, "t1", null)).withProjections(List.of(
                new SqlSelect.Projection(new SqlExpr.Star("t1"), null, null))).withWhere(notNull(num("t1", "v")));
        assertSame(starred, NotNullColumns.lean(starred));
    }

    @Test
    void aConditionHoldingASubqueryIsLeftAsItIs() {
        // #285's audit, 4: brought up, the subquery's own columns would be renamed with the select's
        SqlExpr exists = new SqlExpr.Exists(select(t("t5"), SqlExpr.Call.of(SqlFn.GREATER, num("t5", "id"),
                num("t0", "y")), Map.of("one", new SqlExpr.IntLit(1))));
        SqlQuery q = answer(when(exists, SqlExpr.Call.of(SqlFn.PLUS, num("t0", "x"), new SqlExpr.IntLit(1)),
                new SqlExpr.NullLit()), NotNullColumnsTest::notNull);
        assertSame(q, NotNullColumns.lean(q));
    }

    @Test
    void aCheckInTheElseStaysInItsBranch() {
        // #285's audit, S1: CASE WHEN y = 0 THEN FALSE ELSE <a test holding a check> END is not written as an AND, which
        // keeps no order: the check could be read where y = 0
        SqlExpr raise = SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(RaiseKind.DIVIDE_BY_ZERO, List.of()));
        SqlExpr check = when(SqlExpr.Call.of(SqlFn.GREATER, num("t0", "m"), new SqlExpr.IntLit(1)), raise,
                new SqlExpr.BoolLit(true));
        // y never NULL, so a guard over it alone could be written NOT y = 0 AND ...: only the check stops it (#285's
        // second audit, S-a: with a nullable y the test passed without the fix)
        SqlExpr y = SqlExpr.Column.of("t0", "y", SqlType.Scalar.DOUBLE, false, OutputCol.Origin.DERIVED);
        SqlExpr value = when(SqlExpr.Call.of(SqlFn.EQUAL, y, ZERO), new SqlExpr.NullLit(),
                when(check, SqlExpr.Call.of(SqlFn.PLUS, num("t0", "x"), new SqlExpr.IntLit(1)), new SqlExpr.NullLit()));
        String rewritten = where((SqlSelect) NotNullColumns.lean(answer(value, NotNullColumnsTest::notNull)));
        assertEquals(true, rewritten.startsWith("CASE WHEN \"t1\".\"nn0_y\" = 0 THEN FALSE ELSE CASE WHEN CASE WHEN"),
                rewritten);
    }

    @Test
    void aClampOverAnotherColumnIsNotTakenApart() {
        // #285's audit, S2: x / greatest(1, abs(y)) is NULL where y is on some databases (a GREATEST that does not
        // skip NULLs) and not on others; the clamp is taken apart only over the dividend's own columns
        SqlExpr other = SqlExpr.Call.of(SqlFn.DIVIDE, dbl(num("t0", "x")), dbl(SqlExpr.Call.of(SqlFn.GREATEST,
                new SqlExpr.DecimalLit(java.math.BigDecimal.ONE), SqlExpr.Call.of(SqlFn.ABS, num("t0", "y")))));
        SqlQuery q = answer(other, NotNullColumnsTest::notNull);
        assertSame(q, NotNullColumns.lean(q));
    }

    @Test
    void aStarLevelIsFollowed() {
        // SELECT t2.v FROM (SELECT t1.*, x AS w FROM (SELECT <guarded> AS v FROM t AS t0) AS t1) AS t2 WHERE t2.v ...
        SqlSelect inner = select(t("t0"), null, Map.of("v", GUARDED));
        SqlSelect starred = SqlSelect.starOf(new SqlSource.Subselect(inner, "t1", null)).withProjections(List.of(
                new SqlSelect.Projection(new SqlExpr.Star("t1"), null, null),
                new SqlSelect.Projection(new SqlExpr.IntLit(7), "w", null)));
        SqlExpr v = num("t2", "v");
        SqlQuery q = select(new SqlSource.Subselect(starred, "t2", null), notNull(v), Map.of("v", v));
        String rewritten = where((SqlSelect) NotNullColumns.lean(q));
        assertEquals(true, rewritten.startsWith("NOT \"t2\".\"nn0_y\" = 0 AND"), rewritten);
    }
}
