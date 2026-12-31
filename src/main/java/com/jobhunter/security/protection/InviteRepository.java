package com.jobhunter.security.protection;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Database access for invites. Spring Data writes the simple queries from the method names. */
public interface InviteRepository extends JpaRepository<Invite, Long> {

    Optional<Invite> findByTokenHash(String tokenHash);

    List<Invite> findAllByOrderByIdDesc();

    /**
     * Marks an invite as used, but only while it is still open. One UPDATE both checks and claims it, so two
     * sign-ups with the same link at the same moment cannot both get in: the second one changes 0 rows.
     */
    @Modifying
    @Query("""
            update Invite i set i.usedAt = :now, i.usedByUserId = :userId
            where i.id = :id and i.usedAt is null and i.revokedAt is null and i.expiresAt > :now""")
    int claim(@Param("id") Long id, @Param("userId") Long userId, @Param("now") Instant now);
}
