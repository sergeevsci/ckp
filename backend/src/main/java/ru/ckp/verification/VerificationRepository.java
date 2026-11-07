package ru.ckp.verification;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface VerificationRepository extends JpaRepository<VerificationRun,UUID> {
    Optional<VerificationRun> findByIdAndOrganizationId(UUID id,UUID org);
    List<VerificationRun> findByShipmentIdAndOrganizationIdOrderByCheckedAtDesc(UUID shipmentId,UUID org);
    Optional<VerificationRun> findFirstByShipmentIdAndOrganizationIdOrderByCheckedAtDesc(UUID shipmentId,UUID org);
}
