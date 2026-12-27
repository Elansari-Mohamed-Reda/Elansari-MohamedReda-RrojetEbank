package com.lumenbank.credit.repository;

import com.lumenbank.credit.domain.CreditRequest;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CreditRequestRepository extends JpaRepository<CreditRequest, UUID> {

    Optional<CreditRequest> findByReference(String reference);

    boolean existsByReference(String reference);

    Optional<CreditRequest> findByClientIdAndIdempotencyKey(String clientId, String idempotencyKey);

    List<CreditRequest> findByClientIdOrderByCreatedAtDesc(String clientId);

    List<CreditRequest> findAllByOrderByCreatedAtDesc();
}
