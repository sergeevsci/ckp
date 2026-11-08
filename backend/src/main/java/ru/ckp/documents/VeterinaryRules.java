package ru.ckp.documents;

import ru.ckp.catalog.CatalogService;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.verification.Finding;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Local checks compare declared facts, never establish the legal validity of an imported document. */
public final class VeterinaryRules {
    private VeterinaryRules() {}
    public static List<Finding> evaluate(ShipmentService.ShipmentView shipment,List<CatalogService.ProductView> catalog,
                                         List<VeterinaryService.DocumentView> documents,Instant now) {
        var findings=new ArrayList<Finding>();
        LocalDate today=now.atZone(ZoneOffset.UTC).toLocalDate();
        for (var line : shipment.lines()) {
            String object=line.id().toString();
            var product=catalog.stream().filter(p -> p.sku().equals(line.sku())).findFirst().orElse(null);
            if (product==null) {
                add(findings,"VET_APPLICABILITY",object,"INCOMPLETE","SKU отсутствует в справочнике: необходимость ВСД неизвестна",now);
                continue;
            }
            if (!product.veterinaryRequired()) {
                add(findings,"VET_APPLICABILITY",object,"NOT_APPLICABLE","Для товара ВСД не требуется по справочнику",now);
                continue;
            }
            var matching=documents.stream().filter(d -> d.sku().equals(line.sku()) && d.batchNumber().equals(line.batchNumber())).toList();
            if (matching.isEmpty()) {
                add(findings,"VET_DOCUMENT",object,"HOLD","Отсутствует ВСД для SKU и партии строки",now);
                continue;
            }
            add(findings,"VET_DOCUMENT",object,"PASS","Найдены импортированные сведения ВСД для SKU и партии",now);
            boolean unitMismatch=!Objects.equals(line.unit(),product.unit()) || matching.stream().anyMatch(d -> !Objects.equals(d.unit(),line.unit()));
            // Equal SKU/batch may occur on several shipment lines: compare against their total, not each line in isolation.
            var sameBatch=shipment.lines().stream().filter(l -> l.sku().equals(line.sku()) && l.batchNumber().equals(line.batchNumber())).toList();
            unitMismatch |= sameBatch.stream().anyMatch(l -> !Objects.equals(l.unit(),line.unit()));
            BigDecimal expected=sameBatch.stream().filter(l -> Objects.equals(l.unit(),line.unit()))
                    .map(ShipmentService.LineView::quantity).reduce(BigDecimal.ZERO,BigDecimal::add);
            BigDecimal actual=matching.stream().filter(d -> Objects.equals(d.unit(),line.unit()))
                    .map(VeterinaryService.DocumentView::quantity).reduce(BigDecimal.ZERO,BigDecimal::add);
            String amountStatus=unitMismatch ? "INCOMPLETE" : actual.compareTo(expected)==0 ? "PASS" : "HOLD";
            add(findings,"VET_QUANTITY",object,amountStatus,unitMismatch
                    ? "Единицы измерения не совпадают; преобразование не выполнялось. Сумма только в "+line.unit()+": "+actual+", ожидается "+expected
                    : "Сумма ВСД по SKU/партии: "+actual+" "+line.unit()+", сумма поставки: "+expected,now);

            boolean datesMissing=line.productionDate()==null || line.expiryDate()==null;
            boolean datesInvalid=invalidDates(line.productionDate(),line.expiryDate(),today,shipment.plannedShipDate());
            for (var document : matching) {
                datesMissing |= document.productionDate()==null || document.expiryDate()==null;
                datesInvalid |= invalidDates(document.productionDate(),document.expiryDate(),today,shipment.plannedShipDate())
                        || differentKnownDates(document.productionDate(),line.productionDate())
                        || differentKnownDates(document.expiryDate(),line.expiryDate());
            }
            add(findings,"VET_DATES",object,datesInvalid ? "HOLD" : datesMissing ? "INCOMPLETE" : "PASS",
                    datesInvalid ? "Даты ВСД/партии противоречат друг другу, сроку отгрузки или дате проверки"
                            : datesMissing ? "Недостаточно дат для сопоставления ВСД и партии" : "Заявленные даты ВСД и партии совпадают, срок не истёк",now);
            boolean missingParties=matching.stream().anyMatch(d -> blank(d.sender()) || blank(d.recipient()) || blank(d.senderSite()) || blank(d.recipientSite()));
            add(findings,"VET_PARTIES",object,"INCOMPLETE",missingParties
                    ? "В ВСД отсутствуют отправитель, получатель или площадки; в поставке также нет целевых идентификаторов для сравнения"
                    : "Реквизиты отправителя, получателя и площадок заполнены, но в поставке нет целевых идентификаторов для сравнения; соответствие не проверено",now);
            add(findings,"VET_IMPORTED_STATUS",object,"INCOMPLETE","Статус из MANUFACTURER_IMPORT является заявлением поставщика и не подтверждает действительность ВСД",now);
        }
        for (var document : documents) {
            if (shipment.lines().stream().noneMatch(l -> l.sku().equals(document.sku()) && l.batchNumber().equals(document.batchNumber())))
                add(findings,"VET_DOCUMENT_MATCH",document.id().toString(),"HOLD","ВСД не соответствует ни одной SKU/партии поставки",now);
        }
        return List.copyOf(findings);
    }
    private static boolean invalidDates(LocalDate production,LocalDate expiry,LocalDate today,LocalDate shipping) {
        return production!=null && (production.isAfter(today) || shipping!=null && production.isAfter(shipping))
                || expiry!=null && (expiry.isBefore(today) || shipping!=null && expiry.isBefore(shipping))
                || production!=null && expiry!=null && production.isAfter(expiry);
    }
    private static boolean differentKnownDates(LocalDate first,LocalDate second) { return first!=null && second!=null && !first.equals(second); }
    private static boolean blank(String value) { return value==null || value.isBlank(); }
    private static void add(List<Finding> findings,String rule,String object,String status,String explanation,Instant now) {
        findings.add(Finding.of(rule,object,status,VeterinaryService.SOURCE,explanation,now));
    }
}
