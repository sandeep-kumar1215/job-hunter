package com.jobhunter.service;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.model.AppSetting;
import com.jobhunter.repo.AppSettingRepository;
import com.jobhunter.util.SecretBox;

/** Reads and writes small settings; "secret" ones are stored encrypted by SecretBox (its key is in your private folder). */
@Service
public class SettingsStore {

    private static final Logger log = LoggerFactory.getLogger(SettingsStore.class);

    private final AppSettingRepository repo;

    public SettingsStore(AppSettingRepository repo) {
        this.repo = repo;
    }

    public Optional<String> get(String name) {
        return repo.findById(name).map(AppSetting::getValue).filter(v -> !v.isEmpty());
    }

    /**
     * A secret setting, decrypted. A value that the current key cannot open (the key file was lost or replaced, or the
     * database was moved to another PC without the private folder) counts as not set, with one warning in the log,
     * instead of stopping the whole app: the admin types that secret in again (the "keep me signed in" key is simply
     * made new, so everybody signs in once more).
     */
    public Optional<String> getSecret(String name) {
        Optional<String> stored = get(name);
        if (stored.isEmpty()) return stored;
        try {
            return Optional.ofNullable(SecretBox.decrypt(stored.get()));
        } catch (IllegalStateException e) {
            log.warn("The saved secret \"{}\" cannot be read with the current key (was the key in your private folder "
                    + "replaced?): it counts as not set and must be entered again", name);
            return Optional.empty();
        }
    }

    @Transactional
    public void set(String name, String value) {
        if (value == null || value.isEmpty()) repo.deleteById(name);
        else repo.save(new AppSetting(name, value));
    }

    @Transactional
    public void setSecret(String name, String value) {
        set(name, value == null || value.isEmpty() ? null : SecretBox.encrypt(value));
    }
}
