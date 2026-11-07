package ru.ckp.scanning;

import ru.ckp.catalog.CatalogService;
import ru.ckp.marking.Gs1;
import ru.ckp.shipment.ShipmentService;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Sample state only: a passing sample is never a shipment release decision. */
public final class ScanRules {
    private ScanRules() {}
    public record Previous(UUID lineId, String step, String identity, String status) {}
    public record Decision(String identity, String status, String reason) {}

    public static Decision evaluate(List<Previous> history, ShipmentService.LineView line,
                                    CatalogService.ProductView product, String step, String raw) {
        var accepted=history.stream().filter(e -> "PASS".equals(e.status())).toList();
        String expected=switch (accepted.size()%3) { case 0 -> "GROUP"; case 1 -> "UNIT"; default -> "MARKING"; };
        if (!expected.equals(step)) return hold(null,"Ожидается шаг "+expected);
        if (accepted.size()%3!=0 && !accepted.getLast().lineId().equals(line.id()))
            return hold(null,"Нельзя менять строку до завершения экземпляра");
        if (product==null) return hold(null,"SKU отсутствует в справочнике");
        if ("MARKING".equals(step)) {
            var code=Gs1.parse(raw);
            if (!code.valid()) return hold(null,code.error());
            if (history.stream().anyMatch(e -> "MARKING".equals(e.step()) && code.identity().equals(e.identity())))
                return hold(code.identity(),"Экземпляр уже сканировался в этой сессии");
            if (!Objects.equals(product.gtin(),code.gtin()) || line.codes().stream().noneMatch(c -> code.identity().equals(c.identity())))
                return hold(code.identity(),"Код маркировки не принадлежит выбранной строке/GTIN");
            return new Decision(code.identity(),"PASS","Код принадлежит выбранной строке");
        }
        String declared="GROUP".equals(step) ? line.groupBarcode() : line.unitBarcode();
        for (var barcode : product.barcodes()) {
            if (!step.equals(barcode.kind())) continue;
            String scanned=identity(raw,barcode.format()), catalog=identity(barcode.value(),barcode.format());
            if (scanned!=null && scanned.equals(catalog)
                    && (declared==null || declared.isBlank() || scanned.equals(identity(declared,barcode.format()))))
                return new Decision(scanned,"PASS","Штрихкод соответствует справочнику и строке");
        }
        return hold(null,"Штрихкод не соответствует строке, справочнику или формату GS1");
    }

    private static String identity(String raw,String format) {
        if (raw==null || raw.isBlank()) return null;
        if ("EXACT".equals(format)) return raw;
        if (!"GS1".equals(format)) return null;
        String value=raw.replaceFirst("[\\r\\n]+$","");
        if (Gs1.validCheckDigit(value)) return value;
        var parsed=Gs1.parse(value);
        return parsed.valid() ? parsed.identity() : null;
    }
    private static Decision hold(String identity,String reason) { return new Decision(identity,"HOLD",reason); }
    public static String status(List<Previous> history) {
        if (history.stream().anyMatch(e -> "HOLD".equals(e.status()))) return "HOLD";
        return !history.isEmpty() && history.size()%3==0 ? "PASS" : "INCOMPLETE";
    }
}
