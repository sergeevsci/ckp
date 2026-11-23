package ru.ckp.verification;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity @Table(name="verification_runs")
public class VerificationRun {
    @Id public UUID id;
    public UUID organizationId;
    public UUID shipmentId;
    public String mode;
    public String status;
    public String realReadiness;
    public String executionState;
    public String ruleVersion;
    public Instant checkedAt;
    public Long shipmentRevision;
    public Long inputVersion;
    public Long catalogVersion;
    @Column(length=64) public String inputFingerprint;
    @Column(columnDefinition="text") public String snapshot;
    @Column(columnDefinition="text") public String limitations;
    @OneToMany(cascade=CascadeType.ALL) @JoinColumn(name="run_id",nullable=false)
    @OrderBy("ordinal") public List<Result> results=new ArrayList<>();

    @Entity @Table(name="verification_results")
    public static class Result {
        @Id public UUID id;
        public UUID organizationId;
        public int ordinal;
        public String ruleId;
        public String objectId;
        public String status;
        public String severity;
        public String source;
        @Column(columnDefinition="text") public String explanation;
        @Column(columnDefinition="text") public String recommendation;
        public Instant checkedAt;
        public Finding finding() { return new Finding(ruleId,objectId,status,severity,source,explanation,recommendation,checkedAt); }
    }
}
