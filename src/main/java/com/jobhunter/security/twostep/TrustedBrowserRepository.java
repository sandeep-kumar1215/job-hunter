package com.jobhunter.security.twostep;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

/** Database access for trusted browsers. Spring Data writes the queries from the method names. */
public interface TrustedBrowserRepository extends JpaRepository<TrustedBrowser, Long> {

    Optional<TrustedBrowser> findByTokenHash(String tokenHash);

    List<TrustedBrowser> findByUserIdOrderByCreatedAtDesc(Long userId);

    @Transactional
    void deleteByUserId(Long userId);
}
