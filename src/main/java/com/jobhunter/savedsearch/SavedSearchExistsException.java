package com.jobhunter.savedsearch;

/**
 * The user saved the very same filters before (SavedSearchService.save): a second copy would only show the same new
 * jobs twice. The answer is HTTP 409 with the message, which names the saved search he already has.
 */
public class SavedSearchExistsException extends RuntimeException {

    public SavedSearchExistsException(String existingName) {
        super("You saved this search already, as \"" + existingName + "\"");
    }
}
