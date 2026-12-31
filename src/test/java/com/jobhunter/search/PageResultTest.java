package com.jobhunter.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/** The one paged shape {items, total, page, size, pages} and its limits. */
class PageResultTest {

    private static List<Integer> numbers(int count) {
        List<Integer> list = new ArrayList<>();
        for (int i = 1; i <= count; i++) list.add(i);
        return list;
    }

    @Test
    void aNegativePageIsTheFirstPageAndAHugeSizeIsCapped() {
        PageResult<Integer> page = PageResult.ofList(numbers(250), -3, 1_000_000);

        assertThat(page.page()).isZero();
        assertThat(page.size()).isEqualTo(PageResult.MAX_SIZE);
        assertThat(page.items()).hasSize(100).startsWith(1, 2, 3);
        assertThat(page.total()).isEqualTo(250);
        assertThat(page.pages()).isEqualTo(3);
    }

    @Test
    void theMiddleAndTheLastPageHoldTheRightRows() {
        assertThat(PageResult.ofList(numbers(7), 1, 3).items()).containsExactly(4, 5, 6);
        assertThat(PageResult.ofList(numbers(7), 2, 3).items()).containsExactly(7);
    }

    @Test
    void aPageAfterTheLastOneIsEmptyButKeepsTheTotals() {
        PageResult<Integer> page = PageResult.ofList(numbers(10), 5, 3);

        assertThat(page.items()).isEmpty();
        assertThat(page.total()).isEqualTo(10);
        assertThat(page.pages()).isEqualTo(4);
        assertThat(PageResult.ofList(numbers(10), Integer.MAX_VALUE, PageResult.MAX_SIZE).items()).isEmpty();   // no overflow
    }

    @Test
    void aSizeBelowOneBecomesOne() {
        assertThat(PageResult.ofList(numbers(3), 0, 0).size()).isEqualTo(1);
        assertThat(PageResult.ofList(numbers(3), 0, -5).items()).containsExactly(1);
    }

    @Test
    void pagesAreRoundedUp() {
        assertThat(PageResult.pagesFor(0, 30)).isZero();
        assertThat(PageResult.pagesFor(1, 30)).isEqualTo(1);
        assertThat(PageResult.pagesFor(30, 30)).isEqualTo(1);
        assertThat(PageResult.pagesFor(31, 30)).isEqualTo(2);
    }

    @Test
    void repositoryRequestsFollowTheSameLimits() {
        PageRequest request = PageResult.request(-1, 500, Sort.by("id"));

        assertThat(request.getPageNumber()).isZero();
        assertThat(request.getPageSize()).isEqualTo(PageResult.MAX_SIZE);
        assertThat(request.getSort()).isEqualTo(Sort.by("id"));
    }

    @Test
    void aHugePageNumberStillGivesARequestTheDatabaseCanRun() {
        // Spring Data refuses an offset (page x size) above Integer.MAX_VALUE: such a page is the last one possible
        PageRequest request = PageResult.request(Integer.MAX_VALUE, PageResult.MAX_SIZE, Sort.by("id"));

        assertThat(request.getOffset()).isLessThanOrEqualTo(Integer.MAX_VALUE);
        assertThat(PageResult.safePage(Integer.MAX_VALUE, 200) * 200L).isLessThanOrEqualTo(Integer.MAX_VALUE);
        assertThat(PageResult.safePage(7, 50)).isEqualTo(7);
        assertThat(PageResult.safePage(-7, 50)).isZero();
    }

    @Test
    void theJsonObjectHasTheFiveFieldsAndRoomForMore() {
        PageResult<String> page = PageResult.ofList(List.of("a", "b"), 0, 50).map(String::toUpperCase);

        assertThat(page.toMap()).containsOnlyKeys("items", "total", "page", "size", "pages");
        assertThat(page.toMap().get("items")).isEqualTo(List.of("A", "B"));
    }
}
