package com.shaft.commandline.command;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealerCommandTest {
    @Test
    void oracleLockAcceptsAMatchedWitness() {
        StringWriter out = new StringWriter();
        int exit = new CommandLine(new HealerCommand())
                .setOut(new PrintWriter(out, true))
                .execute("oracle-lock", "witness=true", "k=1");
        assertEquals(0, exit);
        assertTrue(out.toString().contains("HEAL_ACCEPTED"));
    }

    @Test
    void oracleLockRejectsMissingWitnessAndProductBugs() {
        StringWriter out = new StringWriter();
        int missing = new CommandLine(new HealerCommand())
                .setOut(new PrintWriter(out, true))
                .execute("witness", "k=0");
        assertEquals(1, missing);
        assertTrue(out.toString().contains("HEAL_REJECTED"));

        StringWriter product = new StringWriter();
        int bug = new CommandLine(new HealerCommand())
                .setOut(new PrintWriter(product, true))
                .execute("oracle-lock", "witness=true", "d6=true", "k=3");
        assertEquals(1, bug);
        assertTrue(product.toString().contains("HEAL_REJECTED"));
    }

    @Test
    void oracleLockRejectsANonNumericAttempt() {
        StringWriter err = new StringWriter();
        int exit = new CommandLine(new HealerCommand())
                .setErr(new PrintWriter(err, true))
                .execute("oracle-lock", "witness=true", "k=nope");
        assertEquals(1, exit);
        assertTrue(err.toString().contains("invalid k="));
    }

    @Test
    void oracleLockSupportsWitnessKindAndRejectsInvalidKind() {
        StringWriter out = new StringWriter();
        int ok = new CommandLine(new HealerCommand())
                .setOut(new PrintWriter(out, true))
                .execute("oracle-lock", "witness=true", "kind=OCULIX", "k=2");
        assertEquals(0, ok);
        assertTrue(out.toString().contains("HEAL_ACCEPTED"));
        assertTrue(out.toString().contains("kind=OCULIX"));

        StringWriter err = new StringWriter();
        int bad = new CommandLine(new HealerCommand())
                .setErr(new PrintWriter(err, true))
                .execute("oracle-lock", "witness=true", "kind=BOGUS");
        assertEquals(1, bad);
        assertTrue(err.toString().contains("invalid kind="));
    }
}
