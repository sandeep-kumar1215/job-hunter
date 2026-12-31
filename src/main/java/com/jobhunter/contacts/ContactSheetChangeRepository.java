package com.jobhunter.contacts;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Database access for the changes a companies file brings for approved contacts (ContactSheetChange). */
public interface ContactSheetChangeRepository extends JpaRepository<ContactSheetChange, Long> {

    List<ContactSheetChange> findByContactIdOrderByIdAsc(Long contactId);

    /** The changes that wait for the admin's decision, oldest first. */
    Page<ContactSheetChange> findByIgnoredFalseOrderByIdAsc(Pageable page);

    @Modifying
    @Query("delete from ContactSheetChange c where c.contactId = :contactId")
    int deleteByContact(@Param("contactId") Long contactId);
}
