package com.jobhunter.companies;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

/** Database access for the history of companies imports (CompanyImportRecord). */
public interface CompanyImportRecordRepository extends JpaRepository<CompanyImportRecord, Long> {

    /** Every import, the newest first (the history is kept short: CompanyImportService.HISTORY_SIZE). */
    List<CompanyImportRecord> findAllByOrderByIdDesc();
}
