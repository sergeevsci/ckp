package ru.ckp.reporting;

import ru.ckp.verification.VerificationService.Report;

public final class CsvReport {
    private CsvReport() {}
    public static String export(Report report) {
        StringBuilder csv=new StringBuilder("\uFEFFrunId,shipmentId,mode,realReadiness,ruleId,objectId,status,severity,source,explanation,recommendation,checkedAt\r\n");
        for (var f:report.results()) {
            String[] fields={report.id().toString(),report.shipmentId().toString(),report.mode(),report.realReadiness(),
                    f.ruleId(),f.objectId(),f.status(),f.severity(),f.source(),f.explanation(),f.recommendation(),f.checkedAt().toString()};
            csv.append(java.util.Arrays.stream(fields).map(CsvReport::cell).collect(java.util.stream.Collectors.joining(","))).append("\r\n");
        }
        return csv.toString();
    }
    public static String cell(String value) {
        String v=value==null?"":value;
        String trimmed=v.stripLeading();
        if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0))>=0 || v.indexOf('\t')>=0 || v.indexOf('\r')>=0 || v.indexOf('\n')>=0) v="'"+v;
        return "\""+v.replace("\"","\"\"")+"\"";
    }
}
