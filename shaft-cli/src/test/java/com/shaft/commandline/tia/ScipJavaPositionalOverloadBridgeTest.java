package com.shaft.commandline.tia;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScipJavaPositionalOverloadBridgeTest {
    @Test
    void positionalOverloadsJoinOntoDescriptorKeys() {
        assertEquals("com/shaft/driver/SHAFT$GUI$WebDriver",
                ScipJavaPositionalOverloadBridge.toAsmInternalName("com/shaft/driver/SHAFT#GUI#WebDriver#"));
        Map<String, String> joined = ScipJavaPositionalOverloadBridge.join("Sample", List.of(
                new ScipJavaPositionalOverloadBridge.ScipMethod("Sample.java", 2, "login", 0, "()V"),
                new ScipJavaPositionalOverloadBridge.ScipMethod("Sample.java", 3, "login", 1, "(Ljava/lang/String;)V")));
        assertEquals("Sample#login()V", joined.get("Sample#login()."));
        assertEquals("Sample#login(Ljava/lang/String;)V", joined.get("Sample#login(+1)."));
        List<AsmBytecodeGraphExtractor.Edge> deduped = ScipJavaPositionalOverloadBridge.dedupe(List.of(
                new AsmBytecodeGraphExtractor.Edge("a", "b", AsmBytecodeGraphExtractor.RefKind.CALLS),
                new AsmBytecodeGraphExtractor.Edge("a", "b", AsmBytecodeGraphExtractor.RefKind.CALLS)));
        assertEquals(1, deduped.size());
        assertEquals("", ScipJavaPositionalOverloadBridge.toAsmInternalName(null));
        assertEquals("com/shaft/Sample", ScipJavaPositionalOverloadBridge.toAsmInternalName("com/shaft/Sample"));
        assertTrue(ScipJavaPositionalOverloadBridge.join("Sample", null).isEmpty());
        assertTrue(ScipJavaPositionalOverloadBridge.dedupe(null).isEmpty());
        assertTrue(ScipJavaPositionalOverloadBridge.JDK25_ADD_EXPORTS_LINE.contains("javac.model=ALL-UNNAMED"));
        assertTrue(ScipJavaPositionalOverloadBridge.JDK25_ADD_EXPORTS_LINE.contains("javac.code=ALL-UNNAMED"));
        assertTrue(!ScipJavaPositionalOverloadBridge.JDK25_ADD_EXPORTS_LINE.contains("\n"));
        List<AsmBytecodeGraphExtractor.Edge> merged = ScipJavaPositionalOverloadBridge.unionImplementationEdges(
                List.of(new AsmBytecodeGraphExtractor.Edge("a", "b", AsmBytecodeGraphExtractor.RefKind.CALLS)),
                List.of(new AsmBytecodeGraphExtractor.Edge("Impl", "Iface", AsmBytecodeGraphExtractor.RefKind.EXTENDS)));
        assertEquals(2, merged.size());
        assertEquals(0, ScipJavaPositionalOverloadBridge.unionImplementationEdges(null, null).size());
    }
}
