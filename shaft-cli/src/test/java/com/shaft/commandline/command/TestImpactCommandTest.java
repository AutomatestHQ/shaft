package com.shaft.commandline.command;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestImpactCommandTest {
    @Test
    void pomChangesFallBackToFullModule() {
        StringWriter out = new StringWriter();
        int exit = new CommandLine(new TestImpactCommand())
                .setOut(new PrintWriter(out, true))
                .execute("--since", "pom.xml");
        assertEquals(0, exit);
        assertTrue(out.toString().contains("FULL_MODULE"));
    }
}
