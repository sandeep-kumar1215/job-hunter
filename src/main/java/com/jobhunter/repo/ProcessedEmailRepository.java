package com.jobhunter.repo;

import org.springframework.data.jpa.repository.JpaRepository;

import com.jobhunter.model.ProcessedEmail;

public interface ProcessedEmailRepository extends JpaRepository<ProcessedEmail, Long> {

    boolean existsByAccountIdAndMessageKey(Long accountId, String messageKey);

    void deleteByAccountId(Long accountId);
}
