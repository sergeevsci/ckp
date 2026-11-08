package ru.ckp.reporting;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class CsvReportTest {
    @ParameterizedTest @ValueSource(strings={"=SUM(1,2)","  +cmd","-1+2","@IMPORT","\t=calc","\rformula"})
    void spreadsheetPayloadCannotBecomeFormula(String value) { assertThat(CsvReport.cell(value)).startsWith("\"'"); }
    @Test void quotesDelimitersAndQuotes() { assertThat(CsvReport.cell("a,\"b\"")).isEqualTo("\"a,\"\"b\"\"\""); }
}
