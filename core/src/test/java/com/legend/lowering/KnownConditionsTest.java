// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.lowering;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.spec.SpecCompiler;
import com.legend.model.ImportScope;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.sql.SqlQuery;
import com.legend.testbackend.TestBackend;
import com.legend.testbackend.TestBackends;
import com.legend.testcases.SqlIslandCases;
import com.legend.testing.Lean;
import com.legend.testing.Own;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * {@link KnownConditions}' bounds, on every in-process database over the island's EMP table (row 4 has no age; its ID
 * less 4 is 0): a not-null test is left out only where no other conjunct of its condition may raise, and a condition
 * holding a random draw is never known again (#278's audit, Q1, Q2 and Q4, 2026-12-13: each answer as main's; Q2 failed
 * on one database only, which reads an AND's right side where its left is NULL).
 */
class KnownConditionsTest {

    private static final String EMP = "|#>{store::HR.EMP}#";

    /** The test, a division that raises at row 4, then the comparison: Pure's {@code &&} stops at the empty age. */
    private static final String RAISING_BETWEEN = EMP + "->extend(~p: r|if($r.age->isNotEmpty()"
            + " && ((100.0 / ($r.ID - 4.0)) > 0.0) && ($r.age->toOne() > 25), |1, |0))->select(~[ID, p])"
            + "->sort(~ID->ascending())";

    /** The test, the comparison, then the division: one database reads an AND's right side where its left is NULL. */
    private static final String RAISING_AFTER = EMP + "->extend(~p: r|if($r.age->isNotEmpty()"
            + " && ($r.age->toOne() > 25) && ((100.0 / ($r.ID - 4.0)) > 0.0), |1, |0))->select(~[ID, p])"
            + "->sort(~ID->ascending())";

    /** The test beside its comparison alone: left out. */
    private static final String LEANED = EMP + "->extend(~p: r|if($r.age->isNotEmpty()"
            + " && ($r.age->toOne() > 25), |1, |0))->select(~[ID, p])->sort(~ID->ascending())";

    /** Two draws, one under the other's arm: each its own. */
    private static final String TWO_DRAWS = EMP + "->extend(~p: r|if(random() > 0.5, |if(random() > 0.5, |1,"
            + " |[]), |[]))->select(~[ID, p])->sort(~ID->ascending())";

    /** EMP's rows with no hire date (the queries read none), written alike on every database. */
    private static final String ROWS = "(1,'Ann','Lee','eng',100.0,10.50,30,NULL),(2,'Bob','Kim','eng',80.0,NULL,40,NULL),"
            + "(3,'Cid','Ng','ops',NULL,5.25,25,NULL),(4,'Dee',NULL,'ops',60.0,2.00,NULL,NULL),"
            + "(5,'Eve','Ito',NULL,90.0,1.00,35,NULL),(6,'Fay','Lee','eng',100.0,0.00,30,NULL)";

    private static final Pattern NOT_NULL = Pattern.compile("(?i)IS NOT NULL");
    private static final Pattern DRAW = Pattern.compile("(?i)\\brand(om)?\\s*\\(");

    @Test
    void aNotNullTestIsLeftOutOnlyWhereNoOtherConjunctMayRaise() throws Exception {
        for (TestBackend backend : TestBackends.inProcess()) {
            String type = backend.name();
            String model = SqlIslandCases.model(backend.connectionBody());
            ModelContext ctx = Compiler.compileModel(model);
            try (Connection session = seeded(backend)) {
                for (String q : List.of(RAISING_BETWEEN, RAISING_AFTER)) {
                    assertEquals("[[1, 0], [2, 0], [3, 0], [4, 0], [5, 1], [6, 1]]",
                            String.valueOf(Lean.run(model, q, SqlIslandCases.RUNTIME, session).rows()), type + ": " + q);
                    assertEquals(1, count(NOT_NULL, render(ctx, backend, q)), type + ": the test kept: " + q);
                }
                assertEquals("[[1, 1], [2, 1], [3, 0], [4, 0], [5, 1], [6, 1]]",
                        String.valueOf(Lean.run(model, LEANED, SqlIslandCases.RUNTIME, session).rows()), type);
                assertEquals(0, count(NOT_NULL, render(ctx, backend, LEANED)), type + ": the test left out");
            }
        }
    }

    @Test
    void aConditionHoldingADrawIsNeverKnownAgain() throws Exception {
        for (TestBackend backend : TestBackends.inProcess()) {
            String type = backend.name();
            String model = SqlIslandCases.model(backend.connectionBody());
            ModelContext ctx = Compiler.compileModel(model);
            String sql = render(ctx, backend, TWO_DRAWS);
            assertTrue(count(DRAW, sql) >= 2, type + ": two draws, each its own: " + sql);
            try (Connection session = seeded(backend)) {
                assertEquals(6, Lean.run(model, TWO_DRAWS, SqlIslandCases.RUNTIME, session).rows().size(), type);
            }
        }
    }

    private static Connection seeded(TestBackend backend) throws Exception {
        Connection session = backend.open();
        try (Statement s = session.createStatement()) {
            s.execute(SqlIslandCases.table(backend));
            s.execute("INSERT INTO EMP VALUES " + ROWS);
        }
        return session;
    }

    private static int count(Pattern p, String text) {
        Matcher m = p.matcher(text);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    private static String render(ModelContext ctx, TestBackend backend, String query) {
        var parsed = Own.spec(query);
        List<ValueSpecification> statements = parsed instanceof LambdaFunction lf && lf.parameters().isEmpty()
                ? lf.body() : List.of(parsed);
        var resolved = Compiler.resolveQuery(statements, new ImportScope(List.of()), ctx);
        SqlQuery q = Compiler.lowerResolved(resolved, new SpecCompiler(ctx), SqlIslandCases.RUNTIME, null);
        return backend.dialect().render(q).toString();
    }
}
