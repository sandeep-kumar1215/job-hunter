package com.jobhunter.contacts;

/**
 * Who can see a contact.
 * PRIVATE: only its owner. SUGGESTED: the owner asked for it to join the HR directory and the admin has not decided yet.
 * PUBLIC: approved by the admin; everyone sees its shared fields (name, role, company, e-mail, phone, LinkedIn)
 * in the HR directory, never its notes or follow-up status.
 */
public enum ContactVisibility {
    PRIVATE, SUGGESTED, PUBLIC
}
