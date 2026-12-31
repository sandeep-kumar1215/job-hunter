package com.jobhunter.search;

/**
 * Whether a search is the one before it, typed on, cut back or corrected: "python dev" then "python developer",
 * "java internship" then "java intern", "pyhton developer" then "python developer", "blockchain develp" then
 * "blockchain developer". SearchLogService keeps one log row for such a chain (the same user, a few moments apart),
 * so the backlog gets "python developer" and not every step of the typing. Both texts are cleaned
 * (SearchText.forBacklog): lower case, single spaces.
 * <p>
 * The rule, in order:
 * <ol>
 *   <li>the same text is not a refinement (it is a repeat);</li>
 *   <li>one text starts with the other: typed on or cut back ("java i" and "java internship");</li>
 *   <li>otherwise the words are compared one by one, as many as the shorter search has: each word is the word of
 *       the other with a typo or two (allowedTypos: none for words of 1 or 2 letters, 1 up to 4 letters, 2 for
 *       longer words, so "java" and "jira" stay two searches); the last compared word may also be still half typed
 *       with one typo ("develp" is the start of "developer" with a typo). The longer search may go on with more
 *       words: "kotlin multplatform" then "kotlin multiplatform developer" is a typo fixed AND the search typed on.</li>
 * </ol>
 * Two different searches stay apart: "java developer" and "python developer", "sql developer" and "sap developer".
 */
final class SearchRefinement {

    /** A half-typed last word is compared with the start of the other word only from this many letters on. */
    private static final int MIN_HALF_TYPED_LENGTH = 3;
    /** Typos allowed in a half-typed last word ("develp" for "develo..."). */
    private static final int HALF_TYPED_TYPOS = 1;

    private SearchRefinement() {}

    /** True when next is previous typed on, cut back or corrected (see the class comment). */
    static boolean refines(String previous, String next) {
        if (previous == null || next == null || previous.equals(next)) return false;
        if (next.startsWith(previous) || previous.startsWith(next)) return true;
        String[] before = previous.split(" ");
        String[] after = next.split(" ");
        // Up to the shorter one's last word; the longer one's further words only extend it
        int last = Math.min(before.length, after.length) - 1;
        for (int i = 0; i < last; i++) {
            if (!closeWords(before[i], after[i])) return false;
        }
        return closeWords(before[last], after[last]) || halfTyped(before[last], after[last]);
    }

    /** The same word with at most allowedTypos letters changed, added or left out. */
    private static boolean closeWords(String a, String b) {
        return editDistance(a, b) <= allowedTypos(Math.max(a.length(), b.length()));
    }

    /** Short words must match more closely: one letter changes "java" into "lava", two into "jira". */
    static int allowedTypos(int wordLength) {
        if (wordLength <= 2) return 0;
        if (wordLength <= 4) return 1;
        return 2;
    }

    /** The shorter word is the start of the longer one with at most one typo: "develp" and "developer". */
    private static boolean halfTyped(String a, String b) {
        String shorter = a.length() <= b.length() ? a : b;
        String longer = a.length() <= b.length() ? b : a;
        if (shorter.length() < MIN_HALF_TYPED_LENGTH) return false;
        return editDistance(shorter, longer.substring(0, shorter.length())) <= HALF_TYPED_TYPOS;
    }

    /**
     * The Levenshtein distance: how many letters must be changed, added or left out to turn a into b
     * ("pyhton" to "python": 2). Two rows of the classic table are enough.
     */
    static int editDistance(String a, String b) {
        int[] previousRow = new int[b.length() + 1];
        int[] row = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) previousRow[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            row[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int change = previousRow[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                int leaveOut = previousRow[j] + 1;
                int add = row[j - 1] + 1;
                row[j] = Math.min(change, Math.min(leaveOut, add));
            }
            int[] done = previousRow;
            previousRow = row;
            row = done;
        }
        return previousRow[b.length()];
    }
}
