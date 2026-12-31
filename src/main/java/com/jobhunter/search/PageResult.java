package com.jobhunter.search;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/**
 * One page of a list, in the one shape every paged API answers with: {items, total, page, size, pages}.
 * The dashboard's pager (pager.js) draws "Previous 1 2 3 ... Next" from it. Pages count from 0.
 * (Lives with the search code because every paged list is a search with filters.)
 *
 * @param items the rows of this page
 * @param total the rows of all pages together
 * @param page  this page's number, 0 = the first page
 * @param size  rows per page (after the limits below)
 * @param pages how many pages there are
 */
public record PageResult<T>(List<T> items, long total, int page, int size, int pages) {

    /** Rows per page when the request does not say. */
    public static final int DEFAULT_SIZE = 50;
    /** The most rows one request can ask for, so nobody downloads a huge list in one go. */
    public static final int MAX_SIZE = 100;

    /** The page size kept between 1 and MAX_SIZE. */
    public static int safeSize(int size) {
        return Math.min(MAX_SIZE, Math.max(1, size));
    }

    /**
     * The page number kept between 0 and the last page a database query can reach: Spring Data refuses an offset
     * (page x size) above Integer.MAX_VALUE. No list here is that long, so such a page is simply empty.
     */
    public static int safePage(int page, int size) {
        int lastReachablePage = Integer.MAX_VALUE / Math.max(1, size);
        return Math.min(lastReachablePage, Math.max(0, page));
    }

    /** A request for a repository: a negative page becomes the first page, the page and size are kept within the limits. */
    public static PageRequest request(int page, int size, Sort sort) {
        int rows = safeSize(size);
        return PageRequest.of(safePage(page, rows), rows, sort);
    }

    /** A page that a repository found. */
    public static <T> PageResult<T> of(Page<T> found) {
        return new PageResult<>(found.getContent(), found.getTotalElements(), found.getNumber(), found.getSize(),
                found.getTotalPages());
    }

    /** One page of a list that is already in memory, in the order it is shown. */
    public static <T> PageResult<T> ofList(List<T> all, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = safeSize(size);
        long from = (long) safePage * safeSize;
        List<T> items = new ArrayList<>();
        if (from < all.size()) items.addAll(all.subList((int) from, (int) Math.min(all.size(), from + safeSize)));
        return new PageResult<>(items, all.size(), safePage, safeSize, pagesFor(all.size(), safeSize));
    }

    /** How many pages "total" rows fill: 0 rows = 0 pages, 1 to size rows = 1 page, ... */
    static int pagesFor(long total, int size) {
        return (int) ((total + size - 1) / size);
    }

    /** The same page with every row turned into what the API shows. */
    public <R> PageResult<R> map(Function<T, R> convert) {
        List<R> converted = new ArrayList<>();
        for (T item : items) converted.add(convert.apply(item));
        return withItems(converted);
    }

    /** The same page with other rows (for views made for the whole page at once, e.g. with one query). */
    public <R> PageResult<R> withItems(List<R> newItems) {
        return new PageResult<>(newItems, total, page, size, pages);
    }

    /** The page as a JSON object, for an endpoint that adds its own fields (e.g. the Jobs page's "skillMode"). */
    public Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total);
        out.put("page", page);
        out.put("size", size);
        out.put("pages", pages);
        return out;
    }
}
