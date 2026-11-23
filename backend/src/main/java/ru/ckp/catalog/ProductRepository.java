package ru.ckp.catalog;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProductRepository extends JpaRepository<Product, UUID> {
    List<Product> findByOrganizationIdOrderBySku(UUID organizationId);
    Optional<Product> findByOrganizationIdAndSku(UUID organizationId, String sku);
    Optional<Product> findByOrganizationIdAndId(UUID organizationId, UUID id);
}
