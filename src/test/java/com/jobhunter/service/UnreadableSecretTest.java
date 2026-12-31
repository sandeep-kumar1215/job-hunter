package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Base64;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.jobhunter.model.AppSetting;
import com.jobhunter.repo.AppSettingRepository;

/** A secret saved with another key (key file lost or replaced) must not stop the app: it counts as not set. */
class UnreadableSecretTest {

    @Test
    void aSecretSavedWithAnotherKeyCountsAsNotSetInsteadOfStoppingTheApp() {
        AppSettingRepository repo = mock(AppSettingRepository.class);
        // "v1:" + random bytes: looks encrypted, but no key opens it (the GCM tag cannot match)
        String sealedWithAnotherKey = "v1:" + Base64.getEncoder().encodeToString(new byte[40]);
        when(repo.findById("telegram.bot.token")).thenReturn(Optional.of(new AppSetting("telegram.bot.token", sealedWithAnotherKey)));
        SettingsStore store = new SettingsStore(repo);

        assertThat(store.getSecret("telegram.bot.token")).isEmpty();
    }

    @Test
    void aMissingSecretIsEmpty() {
        AppSettingRepository repo = mock(AppSettingRepository.class);
        when(repo.findById("nothing")).thenReturn(Optional.empty());

        assertThat(new SettingsStore(repo).getSecret("nothing")).isEmpty();
    }
}
