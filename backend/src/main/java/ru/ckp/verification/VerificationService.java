package ru.ckp.verification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import ru.ckp.catalog.CatalogService;
import ru.ckp.documents.VeterinaryService;
import ru.ckp.documents.UpdService;
import ru.ckp.documents.UpdRules;
import ru.ckp.identity.TenantPrincipal;
import ru.ckp.integration.chz.*;
import ru.ckp.shared.ApiException;
import ru.ckp.shared.Audit;
import ru.ckp.shipment.ShipmentService;
import ru.ckp.scanning.ScanService;
import ru.ckp.aggregation.AggregationService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class VerificationService {
    public record Report(UUID id,UUID shipmentId,String mode,String status,String realReadiness,String executionState,
                         String ruleVersion,Instant checkedAt,List<String> limitations,List<Finding> results,JsonNode snapshot,
                         String digitalStatus,String sampleStatus) {}
    private final ShipmentService shipments;
    private final CatalogService catalog;
    private final VerificationEngine engine;
    private final RuleProfiles profiles;
    private final ChzGateway chz;
    private final VeterinaryService veterinary;
    private final VerificationRepository runs;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;
    private final Audit audit;
    private final ScanService scanning;
    private final AggregationService aggregation;
    private final UpdService upd;
    public VerificationService(ShipmentService shipments,CatalogService catalog,VerificationEngine engine,RuleProfiles profiles,
                               ChzGateway chz,VeterinaryService veterinary,VerificationRepository runs,ObjectMapper mapper,
                                TransactionTemplate transactions,Audit audit,ScanService scanning,AggregationService aggregation,UpdService upd) {
        this.shipments=shipments; this.catalog=catalog; this.engine=engine; this.profiles=profiles;
        this.chz=chz; this.veterinary=veterinary; this.runs=runs; this.mapper=mapper;
        this.transactions=new TransactionTemplate(Objects.requireNonNull(transactions.getTransactionManager()));
        this.transactions.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.audit=audit; this.scanning=scanning; this.aggregation=aggregation; this.upd=upd;
    }

    // No database transaction spans the remote call. Shipment/catalog are create-only snapshots in MVP.
    public Report run(TenantPrincipal actor,UUID shipmentId) {
        var shipment=shipments.get(actor.organizationId(),shipmentId);
        var products=catalog.list(actor.organizationId());
        var queries=shipment.lines().stream().flatMap(l -> l.codes().stream()).filter(c -> c.identity()!=null)
                .map(c -> new CodeQuery(c.identity(),c.raw(),c.gtin()))
                .collect(Collectors.toMap(CodeQuery::identity,Function.identity(),(a,b)->a,LinkedHashMap::new));
        List<CodeEvidence> evidence;
        try { evidence=chz.check(new AccessContext(actor.organizationId(),actor.inn()),List.copyOf(queries.values())); }
        catch (RuntimeException ex) {
            evidence=queries.values().stream().map(c -> new CodeEvidence(c.identity(),"UNAVAILABLE","UNAVAILABLE",null,null,null,
                    Instant.now(),"Ошибка интеграции: сведения не получены")).toList();
        }
        // PostgreSQL timestamptz stores microseconds; first response must equal the persisted report.
        Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        var findings=new ArrayList<>(engine.evaluate(actor.organizationId(),shipment,products,evidence,now));
        var evidenceSnapshot=List.copyOf(evidence);
        return transactions.execute(tx -> {
            findings.addAll(veterinary.evaluate(actor.organizationId(),shipment,products,now));
            findings.addAll(aggregation.evaluate(actor.organizationId(),shipment,now));
            var aggregationSnapshot=aggregation.get(actor.organizationId(),shipmentId);
            var updSnapshot=upd.list(actor.organizationId(),shipmentId);
            findings.addAll(UpdRules.evaluate(shipment,products,updSnapshot,aggregationSnapshot,now));
            var samples=scanning.list(actor.organizationId(),shipmentId);
            if (samples.isEmpty()) findings.add(Finding.of("PHYSICAL_SAMPLE",shipmentId.toString(),"NOT_APPLICABLE","SCANNER",
                    "Необязательная физическая выборка не выполнялась",now));
            for (var sample:samples) findings.add(Finding.of("PHYSICAL_SAMPLE",sample.id().toString(),sample.status(),"SCANNER",
                    "Результат только данной выборки; событий: "+sample.events().size()+". Не доказательство качества всей партии или оценки печати ISO/IEC 15415",now));
            VerificationRun run=new VerificationRun(); run.id=UUID.randomUUID(); run.organizationId=actor.organizationId();
            run.shipmentId=shipmentId; run.mode=chz.mode(); run.status=VerificationEngine.overall(findings);
            // Local UPD consistency is not signature, authority, ownership or full shipment readiness validation.
            run.realReadiness="HOLD".equals(run.status)?"HOLD":"INCOMPLETE";
            run.executionState="COMPLETED"; run.ruleVersion=profiles.getVersion(); run.checkedAt=now;
            List<String> limitations=new ArrayList<>(List.of("Область отчёта: локальные данные и доступные сведения ЧЗ; не разрешение на отгрузку",
                    "Криптохвост и полномочия на отгрузку не проверены", "УПД: только локальная поэкземплярная сверка; подпись, полный XSD, бухгалтерские реквизиты и статус ЭДО не проверены",
                    "Агрегация проверяется только локально; состав ГИС МТ не запрашивался", "Физическая выборка не доказывает качество всей партии"));
            if ("MOCK".equals(run.mode)) limitations.add("ЧЗ: синтетические ответы MOCK, государственная проверка не выполнялась");
            run.limitations=json(limitations);
            run.snapshot=json(Map.of("shipment",shipment,"catalog",products,"chzEvidence",evidenceSnapshot,
                    "ruleProfiles",profiles.snapshotFor(actor.organizationId(),products.stream().map(CatalogService.ProductView::productGroup).toList()),
                    "veterinaryDocuments",veterinary.list(actor.organizationId(),shipmentId),"physicalSamples",samples,
                    "aggregation",aggregationSnapshot,"updDocuments",updSnapshot));
            for (Finding f:findings) {
                VerificationRun.Result r=new VerificationRun.Result(); r.id=UUID.randomUUID(); r.organizationId=run.organizationId;
                r.ordinal=run.results.size()+1; r.ruleId=f.ruleId(); r.objectId=f.objectId(); r.status=f.status(); r.severity=f.severity();
                r.source=f.source(); r.explanation=f.explanation(); r.recommendation=f.recommendation(); r.checkedAt=f.checkedAt();
                run.results.add(r);
            }
            runs.save(run); audit.record(actor,"VERIFICATION_RUN",run.id); return view(run);
        });
    }
    @Transactional(readOnly=true) public Report get(UUID org,UUID id) { return view(runs.findByIdAndOrganizationId(id,org).orElseThrow(ApiException::notFound)); }
    @Transactional(readOnly=true) public List<Report> list(UUID org,UUID shipmentId) {
        shipments.get(org,shipmentId);
        return runs.findByShipmentIdAndOrganizationIdOrderByCheckedAtDesc(shipmentId,org).stream().map(this::view).toList();
    }
    @Transactional(readOnly=true) public String latestStatus(UUID org,UUID shipmentId) {
        return runs.findFirstByShipmentIdAndOrganizationIdOrderByCheckedAtDesc(shipmentId,org).map(r -> r.status).orElse("NOT_CHECKED");
    }
    private Report view(VerificationRun r) {
        try {
            List<String> limits=mapper.readValue(r.limitations,mapper.getTypeFactory().constructCollectionType(List.class,String.class));
            return new Report(r.id,r.shipmentId,r.mode,r.status,r.realReadiness,r.executionState,r.ruleVersion,r.checkedAt,
                    limits,r.results.stream().map(VerificationRun.Result::finding).toList(),mapper.readTree(r.snapshot),
                    VerificationEngine.overall(r.results.stream().map(VerificationRun.Result::finding).filter(f -> !f.ruleId().equals("PHYSICAL_SAMPLE")).toList()),
                    sampleStatus(r));
        } catch (JsonProcessingException e) { throw new IllegalStateException("Stored report is unreadable",e); }
    }
    private String sampleStatus(VerificationRun r) {
        var samples=r.results.stream().map(VerificationRun.Result::finding).filter(f -> f.ruleId().equals("PHYSICAL_SAMPLE")).toList();
        return samples.isEmpty() || samples.stream().allMatch(f -> f.status().equals("NOT_APPLICABLE"))?"NOT_APPLICABLE":VerificationEngine.overall(samples);
    }
    private String json(Object value) {
        try { return mapper.writeValueAsString(value); } catch (JsonProcessingException e) { throw new IllegalStateException("Report serialization failed",e); }
    }
}
