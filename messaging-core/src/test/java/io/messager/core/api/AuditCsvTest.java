package io.messager.core.api;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AuditCsvTest {
    @Test void neutralisesSpreadsheetFormulasAndQuotes() {
        assertEquals("\"'=HYPERLINK(\"\"x\"\")\"", AuditController.csv("=HYPERLINK(\"x\")"));
        assertEquals("\"'+cmd\"", AuditController.csv("+cmd"));
        assertEquals("\"'@SUM(1)\"", AuditController.csv("@SUM(1)"));
        assertEquals("\"plain, text\"", AuditController.csv("plain, text"));
        assertEquals("", AuditController.csv(null));
    }
}
