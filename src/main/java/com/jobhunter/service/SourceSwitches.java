package com.jobhunter.service;

import org.springframework.stereotype.Service;

/**
 * The admin's On/Off switch of every job source (Admin → Sources → All sources). Each switch is one setting,
 * {@code source.<name>.enabled} = "true" or "false" (SettingsStore); a source nobody has switched yet is on.
 * A switched-off source is not read at all: not by the refresh, not by "Find jobs", not by the backlog searches and
 * not by its Run button (RefreshService), and the Telegram bot is not polled either. The jobs it found before stay;
 * the normal closed-job rules (ClosedJobService) close them once they are not seen for long enough.
 */
@Service
public class SourceSwitches {

    /**
     * Every source on, whatever is stored: for the tests that build a RefreshService by hand and do not care about
     * the switches (RefreshService's shorter constructor).
     */
    public static final SourceSwitches EVERY_SOURCE_ON = new SourceSwitches(null) {
        @Override
        public boolean isOn(String source) {
            return true;
        }

        @Override
        public void set(String source, boolean on) {
            throw new UnsupportedOperationException("These switches are always on");
        }
    };

    private final SettingsStore settings;

    public SourceSwitches(SettingsStore settings) {
        this.settings = settings;
    }

    /** The setting that keeps this source's switch, e.g. "source.remotive.enabled". */
    public static String settingName(String source) {
        return "source." + source + ".enabled";
    }

    /** True unless the admin has switched the source off. */
    public boolean isOn(String source) {
        return !"false".equals(settings.get(settingName(source)).orElse("true"));
    }

    /** Switches the source on or off. The next refresh, search or Run follows it at once (no restart). */
    public void set(String source, boolean on) {
        settings.set(settingName(source), String.valueOf(on));
    }
}
