package com.jobhunter.security.sessions;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** Database access for the sign-in history. Spring Data writes the queries from the method names. */
public interface SignInEventRepository extends JpaRepository<SignInEvent, Long> {

    List<SignInEvent> findByUserIdOrderByOccurredAtDescIdDesc(Long userId, Pageable page);

    List<SignInEvent> findByUserIdAndResultInOrderByOccurredAtDescIdDesc(Long userId, Collection<SignInResult> results,
                                                                         Pageable page);

    long countByUserIdAndResultAndOccurredAtAfter(Long userId, SignInResult result, Instant after);
}
