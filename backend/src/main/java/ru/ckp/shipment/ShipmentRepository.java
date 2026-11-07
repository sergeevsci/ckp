package ru.ckp.shipment;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Pageable;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ShipmentRepository extends JpaRepository<Shipment,UUID> {
    Optional<Shipment> findByIdAndOrganizationId(UUID id, UUID organizationId);
    List<Shipment> findByOrganizationIdOrderByCreatedAtDesc(UUID organizationId, Pageable page);
}
