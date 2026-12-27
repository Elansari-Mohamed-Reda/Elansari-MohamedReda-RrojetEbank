package com.lumenbank.insight.repository;

import com.lumenbank.insight.domain.ProcessedEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, String> {

    List<ProcessedEvent> findByReferenceOrderByReceivedAtAsc(String reference);
}
