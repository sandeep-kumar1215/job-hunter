package com.jobhunter.security.sessions;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Database access for "Keep me signed in" tokens. Spring Data writes the queries from the method names. */
public interface RememberMeTokenRepository extends JpaRepository<RememberMeToken, String> {

    List<RememberMeToken> findByUserIdOrderByLastUsedDesc(Long userId);

    @Transactional
    void deleteByUsername(String username);

    @Transactional
    void deleteByUserId(Long userId);

    /**
     * Ends one token; a token that is gone already is no error. Two requests of the same browser may end it at the
     * same moment (delete(token) would fail for the second one: "row was deleted by another transaction").
     * Returns how many tokens were deleted (0 or 1).
     */
    @Transactional
    @Modifying
    @Query("delete from RememberMeToken t where t.series = :series")
    int deleteSeries(@Param("series") String series);
}
