package com.shaft.commandline.command;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DoctorCommandHelpTest {

    @Test
    void helpDocumentsEveryActionAndSetupCrossReference() {
        StringWriter out = new StringWriter();
        int exit = new CommandLine(new DoctorCommand())
                .setOut(new PrintWriter(out, true))
                .execute("--help");
        assertEquals(0, exit);
        String help = out.toString();
        for (String action : DoctorCommand.documentedActionNames()) {
            assertTrue(help.contains(action), "missing action in --help: " + action + "\n" + help);
        }
        assertTrue(help.contains("shaft setup doctor"), help);
        assertTrue(help.contains("propose-fix"), help);
        assertTrue(help.contains("publish-draft-pr"), help);
        assertTrue(help.contains("env"), help);
    }

    @Test
    void unknownActionSuggestsClosestAndReturnsTwo() {
        StringWriter err = new StringWriter();
        int exit = new CommandLine(new DoctorCommand())
                .setErr(new PrintWriter(err, true))
                .execute("analyz");
        assertEquals(2, exit);
        assertTrue(err.toString().contains("Did you mean `analyze`?"), err.toString());
    }

    @Test
    void unknownActionWithoutCloseMatchOmitsSuggestion() {
        StringWriter err = new StringWriter();
        int exit = new CommandLine(new DoctorCommand())
                .setErr(new PrintWriter(err, true))
                .execute("zzzz-not-an-action");
        assertEquals(2, exit);
        assertTrue(err.toString().contains("propose-fix"), err.toString());
        assertTrue(!err.toString().contains("Did you mean"), err.toString());
        assertEquals(null, DoctorCommand.closestAction(null));
        assertEquals(null, DoctorCommand.closestAction("  "));
        assertEquals(null, DoctorCommand.closestAction("zzzz-not-an-action"));
    }

    @Test
    void desktopBenchPrintsTheStructuredReport() {
        StringWriter out = new StringWriter();
        int exit = new CommandLine(new DoctorCommand())
                .setOut(new PrintWriter(out, true))
                .execute("desktop-bench");
        assertEquals(0, exit);
        assertTrue(out.toString().contains("shaft.desktop-bench/v1"), out.toString());
    }
}
