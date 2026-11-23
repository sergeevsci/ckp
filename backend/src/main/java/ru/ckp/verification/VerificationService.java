package ru.ckp.verification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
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
import ru.ckp.shared.RevisionService;
import ru.ckp.shared.VerificationFingerprint;
import ru.ckp.aggregation.AggregationRules;
import org.springframework.http.HttpStatus;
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
    private final TransactionTemplate completion;
    private final org.springframework.jdbc.core.simple.JdbcClient jdbc;
    private final Audit audit;
    private final ScanService scanning;
    private final AggregationService aggregation;
    private final UpdService upd;
    private final RevisionService revisions;
    private final VerificationFingerprint fingerprint;
    public VerificationService(ShipmentService shipments,CatalogService catalog,VerificationEngine engine,RuleProfiles profiles,
                               ChzGateway chz,VeterinaryService veterinary,VerificationRepository runs,ObjectMapper mapper,
                                 TransactionTemplate transactions,Audit audit,ScanService scanning,AggregationService aggregation,UpdService upd,
                                 RevisionService revisions,org.springframework.jdbc.core.simple.JdbcClient jdbc,
                                 VerificationFingerprint fingerprint) {
        this.shipments=shipments; this.catalog=catalog; this.engine=engine; this.profiles=profiles;
        this.chz=chz; this.veterinary=veterinary; this.runs=runs; this.mapper=mapper;
        this.transactions=new TransactionTemplate(Objects.requireNonNull(transactions.getTransactionManager()));
        this.transactions.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.completion=new TransactionTemplate(transactions.getTransactionManager());
        this.completion.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.jdbc=jdbc;
        this.fingerprint=fingerprint;
        this.audit=audit; this.scanning=scanning; this.aggregation=aggregation; this.upd=upd; this.revisions=revisions;
    }

    private record Inputs(RevisionService.Head head,ShipmentService.ShipmentView shipment,
                          List<CatalogService.ProductView> products,List<VeterinaryService.DocumentView> veterinary,
                          AggregationService.View aggregation,List<UpdService.Document> upd,
                          List<ScanService.SessionView> samples,JsonNode rules,String fingerprint) {}

    // Materialize EVERY local input in one MVCC snapshot, then release the DB connection before any remote call.
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NEVER)
    public Report run(TenantPrincipal actor,UUID shipmentId) {
        UUID org=actor.organizationId();
        var inputs=Objects.requireNonNull(transactions.execute(tx -> {
            var head=revisions.head(org,shipmentId);
            if (head.archived()) throw new ApiException(HttpStatus.CONFLICT,"SHIPMENT_ARCHIVED","Поставка находится в архиве");
            var shipment=shipments.get(org,shipmentId);
            var products=catalog.list(org);
            return new Inputs(head,shipment,products,veterinary.list(org,shipmentId),aggregation.get(org,shipmentId),
                    upd.list(org,shipmentId),scanning.list(org,shipmentId),
                    mapper.valueToTree(profiles.snapshotFor(org,products.stream().map(CatalogService.ProductView::productGroup).toList())),
                    fingerprint.calculate(org,products));
        }));
        var shipment=inputs.shipment();
        var products=inputs.products();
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
        var findings=new ArrayList<>(engine.evaluate(org,shipment,products,evidence,now));
        var evidenceSnapshot=List.copyOf(evidence);
        findings.addAll(veterinary.evaluateSnapshot(org,shipment,products,inputs.veterinary(),now));
        findings.addAll(AggregationRules.evaluate(shipment,inputs.aggregation(),now));
        findings.addAll(UpdRules.evaluate(shipment,products,inputs.upd(),inputs.aggregation(),now));
        var samples=inputs.samples();
        if (samples.isEmpty()) findings.add(Finding.of("PHYSICAL_SAMPLE",shipmentId.toString(),"NOT_APPLICABLE","SCANNER",
                "Необязательная физическая выборка не выполнялась",now));
        for (var sample:samples) findings.add(Finding.of("PHYSICAL_SAMPLE",sample.id().toString(),sample.status(),"SCANNER",
                "Результат только данной выборки; событий: "+sample.events().size()+". Не доказательство качества всей партии или оценки печати ISO/IEC 15415",now));
        return completion.execute(tx -> {
            // Same lock order as catalog mutations: organization, then shipment. No remote calls under locks.
            jdbc.sql("select id from organizations where id=? for share").param(org).query(UUID.class).single();
            if (!inputs.head().equals(revisions.lock(org,shipmentId)) || !inputs.fingerprint().equals(fingerprint.calculate(org,products)))
                throw new ApiException(HttpStatus.CONFLICT,"INPUTS_CHANGED","Данные изменились во время проверки. Запустите проверку повторно");
            VerificationRun run=new VerificationRun(); run.id=UUID.randomUUID(); run.organizationId=actor.organizationId();
            run.shipmentRevision=inputs.head().revision(); run.inputVersion=inputs.head().inputVersion();
            run.catalogVersion=inputs.head().catalogVersion(); run.inputFingerprint=inputs.fingerprint();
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
                    "ruleProfiles",inputs.rules(),"veterinaryDocuments",inputs.veterinary(),"physicalSamples",samples,
                    "aggregation",inputs.aggregation(),"updDocuments",inputs.upd(),
                    "inputs",Map.of("shipmentRevision",run.shipmentRevision,"inputVersion",run.inputVersion,
                            "catalogVersion",run.catalogVersion,"fingerprint",run.inputFingerprint)));
            for (Finding f:findings) {
                VerificationRun.Result r=new VerificationRun.Result(); r.id=UUID.randomUUID(); r.organizationId=run.organizationId;
                r.ordinal=run.results.size()+1; r.ruleId=f.ruleId(); r.objectId=f.objectId(); r.status=f.status(); r.severity=f.severity();
                r.source=f.source(); r.explanation=f.explanation(); r.recommendation=f.recommendation(); r.checkedAt=f.checkedAt();
                run.results.add(r);
            }
            boolean restart=runs.findFirstByShipmentIdAndOrganizationIdOrderByCheckedAtDesc(shipmentId,org).isPresent();
            runs.save(run);
            audit.record(actor,restart?"VERIFICATION_RESTARTED":"VERIFICATION_RUN",run.id,"SUCCESS",
                    Map.of("shipmentId",shipmentId.toString(),"shipmentRevision",run.shipmentRevision.toString(),
                            "inputVersion",run.inputVersion.toString(),"fingerprint",run.inputFingerprint));
            return view(run);
        });
    }
    @Transactional(readOnly=true) public Report get(UUID org,UUID id) { return view(runs.findByIdAndOrganizationId(id,org).orElseThrow(ApiException::notFound)); }
    @Transactional(readOnly=true) public List<Report> list(UUID org,UUID shipmentId) {
        shipments.get(org,shipmentId);
        return runs.findByShipmentIdAndOrganizationIdOrderByCheckedAtDesc(shipmentId,org).stream().map(this::view).toList();
    }
    @Transactional(readOnly=true) public String latestStatus(UUID org,UUID shipmentId) {
        var head=revisions.head(org,shipmentId);
        if (head.archived()) return "ARCHIVED";
        String fingerprint=this.fingerprint.calculate(org,catalog.list(org));
        return runs.findFirstByShipmentIdAndOrganizationIdOrderByCheckedAtDesc(shipmentId,org)
                .map(r -> "CURRENT".equals(freshness(r,head,fingerprint))?r.status:"STALE").orElse("NOT_CHECKED");
    }
    @Transactional(readOnly=true) public Optional<Report> latest(UUID org,UUID shipmentId) {
        revisions.head(org,shipmentId);
        return runs.findFirstByShipmentIdAndOrganizationIdOrderByCheckedAtDesc(shipmentId,org).map(this::view);
    }
    public record State(String lifecycle,long currentRevision,long inputVersion,UUID lastVerificationId,String freshness,long issueCount) {}
    public record RunState(UUID id,Long shipmentRevision,String freshness) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public State state(UUID org,UUID shipmentId) {
        var head=revisions.head(org,shipmentId);
        var latest=runs.findFirstByShipmentIdAndOrganizationIdOrderByCheckedAtDesc(shipmentId,org);
        String freshness=latest.map(r -> freshness(r,head,fingerprint.calculate(org,catalog.list(org)))).orElse("NONE");
        long issues=latest.map(r -> r.results.stream().filter(f -> "HOLD".equals(f.status)||"INCOMPLETE".equals(f.status)).count()).orElse(0L);
        return new State(head.archived()?"ARCHIVED":"CURRENT".equals(freshness)?"CHECKED":"DRAFT",
                head.revision(),head.inputVersion(),latest.map(r -> r.id).orElse(null),freshness,issues);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<RunState> states(UUID org,UUID shipmentId) {
        var head=revisions.head(org,shipmentId);
        String fingerprint=this.fingerprint.calculate(org,catalog.list(org));
        return runs.findByShipmentIdAndOrganizationIdOrderByCheckedAtDesc(shipmentId,org).stream()
                .map(r -> new RunState(r.id,r.shipmentRevision,freshness(r,head,fingerprint))).toList();
    }
    private String freshness(VerificationRun run,RevisionService.Head head,String fingerprint) {
        if (run.shipmentRevision==null || run.inputVersion==null || run.catalogVersion==null || run.inputFingerprint==null) return "UNKNOWN";
        return run.shipmentRevision==head.revision() && run.inputVersion==head.inputVersion()
                && run.catalogVersion==head.catalogVersion() && run.inputFingerprint.equals(fingerprint)?"CURRENT":"STALE";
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
