package com.example.carwithin;

import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ZeehoIdentityTest {
    @Test public void acceptsOnlyVerifiedNameFamilies() {
        assertTrue(DeviceCatalog.matchesZeehoHuName("ZEEHO-ABC123", "ZEEHO-ABC123"));
        assertTrue(DeviceCatalog.matchesZeehoHuName("ZEEHO-ABC123", "CFDL29-F200"));
        assertTrue(DeviceCatalog.matchesZeehoHuName("ZEEHO-ABC123", "CFDL29-F171"));
        assertFalse(DeviceCatalog.matchesZeehoHuName("ZEEHO-ABC123", "ZEEHO-ABC124"));
        assertFalse(DeviceCatalog.matchesZeehoHuName("ZEEHO-ABC123", "CFDL-UNKNOWN"));
        assertFalse(DeviceCatalog.matchesZeehoHuName("ZEEHO-ABC123", "TL-DASH-V2"));
        assertFalse(DeviceCatalog.matchesZeehoHuName("ZEEHO-ABC123", ""));
        assertFalse(DeviceCatalog.matchesZeehoHuName("TL-DASH-ABC123", "CFDL29-F200"));
    }
}
