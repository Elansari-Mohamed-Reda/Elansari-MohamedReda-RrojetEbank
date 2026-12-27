package com.lumenbank.credit.repository;

import com.lumenbank.credit.domain.TelegramAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface TelegramAccountRepository extends JpaRepository<TelegramAccount, String> {

    Optional<TelegramAccount> findByClientId(String clientId);
}
