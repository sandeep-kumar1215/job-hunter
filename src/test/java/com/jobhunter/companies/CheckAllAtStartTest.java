package com.jobhunter.companies;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

class CheckAllAtStartTest {

    @Test
    void theSwitchOffByDefaultStartsNothing() {
        CompanyDiscovery discovery = mock(CompanyDiscovery.class);
        new CheckAllAtStart(discovery, false).onStartup();
        verify(discovery, never()).startCheckAll();
    }

    @Test
    void theSwitchOnStartsCheckAllOnceAtStartUp() {
        CompanyDiscovery discovery = mock(CompanyDiscovery.class);
        when(discovery.isSwitchedOn()).thenReturn(true);
        when(discovery.startCheckAll()).thenReturn(true);
        new CheckAllAtStart(discovery, true).onStartup();
        verify(discovery).startCheckAll();
    }

    @Test
    void theStartUpSwitchStartsNothingWhileCompanyDiscoveryIsSwitchedOffInSources() {
        CompanyDiscovery discovery = mock(CompanyDiscovery.class);
        when(discovery.isSwitchedOn()).thenReturn(false);
        new CheckAllAtStart(discovery, true).onStartup();
        verify(discovery, never()).startCheckAll();
    }
}
