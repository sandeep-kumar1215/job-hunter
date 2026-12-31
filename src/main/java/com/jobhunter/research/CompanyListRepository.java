package com.jobhunter.research;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

/** Database access for the company lists themselves (their companies are ResearchRow rows). */
public interface CompanyListRepository extends JpaRepository<CompanyList, Long> {

    List<CompanyList> findAllByOrderBySortOrderAscIdAsc();

    List<CompanyList> findByVisibleToVisitorsTrueOrderBySortOrderAscIdAsc();

    Optional<CompanyList> findFirstByWorkbookSheetOrderByIdAsc(ResearchList sheet);

    boolean existsByNameIgnoreCase(String name);
}
