package com.jobhunter.security.protection;

import org.springframework.stereotype.Service;

import com.jobhunter.service.SettingsStore;

/**
 * The admin's sign-up mode (see SignUpMode), saved as the AppSetting "signup.mode".
 * Until the admin picks one, the default (APPROVAL) applies. Admin → Settings changes it (admin/AdminSettings).
 */
@Service
public class SignUpSettings {

    static final String MODE_SETTING = "signup.mode";

    private final SettingsStore settings;

    public SignUpSettings(SettingsStore settings) {
        this.settings = settings;
    }

    public SignUpMode mode() {
        String stored = settings.get(MODE_SETTING).orElse(null);
        if (stored == null) return SignUpMode.DEFAULT;
        try {
            return SignUpMode.parse(stored);
        } catch (IllegalArgumentException e) {
            return SignUpMode.DEFAULT;   // a value edited by hand in the database: the safe default, not an error
        }
    }

    public void setMode(SignUpMode mode) {
        settings.set(MODE_SETTING, mode.name());
    }
}
