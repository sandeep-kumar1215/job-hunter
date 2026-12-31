package com.jobhunter.userdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.jobhunter.util.NameLines;

/**
 * How the search box's text becomes the words the Jobs page looks for (SearchWords, SearchSynonyms): the words, the
 * signs around them, the synonyms and singulars each word also finds, phrases, cities and short words.
 */
class SearchWordsTest {

    @AfterEach
    void defaultSynonymsAgain() {
        SearchSynonyms.use(null);
    }

    private static SearchWords.Term onlyTerm(String typed) {
        List<SearchWords.Term> terms = SearchWords.termsOf(typed);
        assertThat(terms).hasSize(1);
        return terms.get(0);
    }

    @Test
    void theTextIsSplitIntoWordsAndSignsBetweenThemDoNotCount() {
        assertThat(SearchWords.wordsOf("Java Developer")).containsExactly("java", "developer");
        assertThat(SearchWords.wordsOf("java; developer!!")).containsExactly("java", "developer");
        assertThat(SearchWords.wordsOf("  ;;; ,, ")).isEmpty();
        assertThat(SearchWords.wordsOf("\"spring boot\" (pune)")).containsExactly("spring", "boot", "pune");
        assertThat(SearchWords.wordsOf("full-stack/ui")).containsExactly("full", "stack", "ui");
        assertThat(SearchWords.wordsOf(null)).isEmpty();
    }

    @Test
    void signsThatBelongToAWordStay() {
        assertThat(SearchWords.wordsOf("C++ C# .NET node.js 50% R&D")).containsExactly("c++", "c#", ".net", "node.js", "50%", "r&d");
        assertThat(SearchWords.wordsOf("developer. 'intern' ...java")).containsExactly("developer", "intern", "java");
    }

    @Test
    void oneLetterWordsAndFillerWordsAreLeftOut() {
        assertThat(SearchWords.wordsOf("jobs for freshers in pune")).containsExactly("freshers", "pune");
        assertThat(SearchWords.wordsOf("a java c developer")).containsExactly("java", "developer");
        assertThat(SearchWords.hasWords("jobs")).isFalse();
        assertThat(SearchWords.hasWords("p")).isFalse();
        assertThat(SearchWords.termsOf(";")).isEmpty();
    }

    @Test
    void anInvisibleCharacterNeverSplitsAWord() {
        assertThat(SearchWords.wordsOf("ja\u200bva")).containsExactly("java");
    }

    @Test
    void internshipAlsoFindsInternTraineeAndApprentice() {
        SearchWords.Term internship = onlyTerm("internship");

        // intern is a whole word; "interns" already finds every "internship", which needs no test of its own
        assertThat(internship.anywhere()).containsExactly("interns", "trainee", "apprentice");
        assertThat(internship.wholeWords()).containsExactly("intern");
        assertThat(internship.descriptionWords()).containsExactly("intern");
        assertThat(internship.alsoFinds()).containsExactly("trainee", "apprentice", "intern");
        assertThat(SearchWords.termsOf("java internship")).extracting(SearchWords.Term::typed)
                .containsExactly("java", "internship");
    }

    @Test
    void aPluralAlsoFindsItsSingular() {
        assertThat(onlyTerm("developers").anywhere()).containsExactly("developer");
        assertThat(onlyTerm("companies").anywhere()).containsExactly("companies", "company");
        assertThat(onlyTerm("searches").anywhere()).containsExactly("searches");
        assertThat(onlyTerm("searches").wholeWords()).containsExactly("search");
        // short words, and words that only look plural, stay as they are
        assertThat(onlyTerm("aws").wholeWords()).containsExactly("aws");
        assertThat(onlyTerm("business").anywhere()).containsExactly("business");
        assertThat(onlyTerm("status").wholeWords()).containsExactly("status");
    }

    @Test
    void aWordOfFourToSixCharactersMustBeAWholeWordEverywhereAndAlsoFindsItsPlural() {
        SearchWords.Term intern = onlyTerm("intern");
        SearchWords.Term java = onlyTerm("java");
        SearchWords.Term react = onlyTerm("react");

        // intern is never looked for inside internal, international or internet; its longer names still are
        assertThat(intern.descriptionWords()).containsExactly("intern");
        assertThat(intern.anywhere()).containsExactly("interns", "trainee", "apprentice");
        assertThat(intern.alsoFinds()).containsExactly("trainee", "apprentice");
        // java is no longer found inside javascript; react still finds reactjs and react.js through its synonyms
        assertThat(java.anywhere()).isEmpty();
        assertThat(java.wholeWords()).containsExactly("java", "javas");
        assertThat(java.alsoFinds()).isEmpty();
        assertThat(react.anywhere()).containsExactly("reactjs", "react.js");
        assertThat(react.descriptionWords()).containsExactly("react", "reacts");
        // a short word keeps its rule: whole word outside the description only
        assertThat(onlyTerm("sql").descriptionWords()).isEmpty();
        assertThat(onlyTerm("sql").wholeWords()).containsExactly("sql");
    }

    @Test
    void onlyAPlainWordOfFourToSixLettersGetsAPlural() {
        assertThat(SearchWords.pluralOf("intern")).contains("interns");
        assertThat(SearchWords.pluralOf("agency")).contains("agencies");
        assertThat(SearchWords.pluralOf("batch")).contains("batches");
        assertThat(SearchWords.pluralOf("devops")).isEmpty();
        assertThat(SearchWords.pluralOf("sql")).isEmpty();
        assertThat(SearchWords.pluralOf("fresher")).isEmpty();
        assertThat(SearchWords.pluralOf(".net")).isEmpty();
    }

    @Test
    void wordsThatTogetherAreOneNameOfAGroupCountAsOneWord() {
        List<SearchWords.Term> terms = SearchWords.termsOf("Machine Learning engineer");

        assertThat(terms).extracting(SearchWords.Term::typed).containsExactly("machine learning", "engineer");
        assertThat(terms.get(0).anywhere()).containsExactly("machine learning");
        assertThat(terms.get(0).wholeWords()).containsExactly("ml");
        assertThat(onlyTerm("front-end").anywhere()).containsExactly("front end", "frontend", "front-end");
    }

    @Test
    void aShortWordMustStandAloneAndItsLongerNamesAreFoundAnywhere() {
        SearchWords.Term ml = onlyTerm("ML");
        SearchWords.Term sde = onlyTerm("sde");

        assertThat(ml.wholeWords()).containsExactly("ml");
        assertThat(ml.anywhere()).containsExactly("machine learning");
        assertThat(sde.wholeWords()).containsExactly("sde");
        assertThat(sde.anywhere()).containsExactly("software development engineer", "software engineer");
        assertThat(onlyTerm("hr").wholeWords()).containsExactly("hr");
        assertThat(SearchWords.wholeWordForm("a.i")).isEqualTo("a i");
    }

    @Test
    void aCityFindsEveryNameOfTheCityInItsPlaceOnly() {
        SearchWords.Term bangalore = onlyTerm("bangalore");
        List<SearchWords.Term> naviMumbai = SearchWords.termsOf("java navi mumbai");

        assertThat(bangalore.places()).containsExactly("bengaluru", "bangalore");
        assertThat(bangalore.anywhere()).isEmpty();
        assertThat(naviMumbai).extracting(SearchWords.Term::typed).containsExactly("java", "navi mumbai");
        assertThat(naviMumbai.get(1).places()).containsExactly("mumbai", "bombay", "thane");
    }

    @Test
    void aSearchLooksForEightWordsAtMost() {
        assertThat(SearchWords.termsOf("one two three four five six seven eight nine ten")).hasSize(SearchWords.MAX_TERMS);
    }

    @Test
    void theAdminsGroupsReplaceTheDefaultOnesAndANameInTwoGroupsGetsBoth() {
        SearchSynonyms.use(NameLines.parse("salesforce = sfdc, crm\ncrm = zoho", SearchSynonyms.RULES));

        assertThat(onlyTerm("sfdc").anywhere()).containsExactly("salesforce");
        assertThat(onlyTerm("sfdc").wholeWords()).containsExactly("sfdc", "crm", "sfdcs");
        assertThat(onlyTerm("crm").anywhere()).containsExactly("salesforce");
        assertThat(onlyTerm("crm").alsoFinds()).containsExactly("salesforce", "sfdc", "zoho");
        assertThat(onlyTerm("internship").anywhere()).containsExactly("internship");    // the default groups are gone
    }
}
