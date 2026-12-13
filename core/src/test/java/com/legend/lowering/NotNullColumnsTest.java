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
