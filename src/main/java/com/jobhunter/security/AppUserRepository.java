package com.jobhunter.security;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/** Database access for accounts. Spring Data writes the queries from the method names. */
public interface AppUserRepository extends JpaRepository<AppUser, Long> {

    Optional<AppUser> findByUsername(String username);

    Optional<AppUser> findByEmailIgnoreCase(String email);

    Optional<AppUser> findByGoogleSubject(String googleSubject);

    boolean existsByUsername(String username);

    boolean existsByRole(UserRole role);

    /** The first admin (lowest id): the owner of data that background jobs create. */
    Optional<AppUser> findFirstByRoleOrderByIdAsc(UserRole role);

    long countByRoleAndEnabledTrue(UserRole role);

    List<AppUser> findAllByOrderByIdAsc();

    /** E.g. the sign-up requests that wait for the admin (PENDING), the oldest first. */
    List<AppUser> findAllByStatusOrderByIdAsc(AccountStatus status);

    /** AccountStatusMigration: accounts disabled before the status column existed got ACTIVE there by default. */
    @Modifying
    @Query("""
            update AppUser u set u.status = com.jobhunter.security.AccountStatus.DISABLED
            where u.enabled = false and u.status = com.jobhunter.security.AccountStatus.ACTIVE""")
    int markOldDisabledAccounts();
}
