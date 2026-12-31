package com.jobhunter.repo;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.jobhunter.model.MailAccount;

/** Database access for mailboxes (global, managed by the admin). */
public interface MailAccountRepository extends JpaRepository<MailAccount, Long> {

    List<MailAccount> findByEnabledTrue();

    boolean existsByUsernameIgnoreCaseAndHostIgnoreCase(String username, String host);

    /** Gives the single-user version's mailboxes (no owner yet) to the admin. */
    @Modifying
    @Query("update MailAccount a set a.ownerUserId = :userId where a.ownerUserId is null")
    int assignOwnerless(@Param("userId") Long userId);
}
