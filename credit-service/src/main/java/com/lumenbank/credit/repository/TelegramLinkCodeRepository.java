package com.lumenbank.credit.repository;

import com.lumenbank.credit.domain.TelegramLinkCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TelegramLinkCodeRepository extends JpaRepository<TelegramLinkCode, String> {

    @Modifying
    @Query("update TelegramLinkCode c set c.consumed = true where c.clientId = :clientId and c.consumed = false")
    int revokeActiveCodes(@Param("clientId") String clientId);
}
