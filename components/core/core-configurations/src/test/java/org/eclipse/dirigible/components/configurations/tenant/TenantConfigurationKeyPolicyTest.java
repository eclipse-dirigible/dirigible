/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.configurations.tenant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link TenantConfigurationKeyPolicy} - pure logic, no Spring context. The policy
 * is an explicit white-list plus a few key-family prefixes.
 */
class TenantConfigurationKeyPolicyTest {

    private final TenantConfigurationKeyPolicy policy = new TenantConfigurationKeyPolicy();

    @Test
    void brandingKeysAreInjectable() {
        assertTrue(policy.isInjectable("DIRIGIBLE_BRANDING_NAME"));
        assertTrue(policy.isInjectable("DIRIGIBLE_BRANDING_THEME"));
        assertTrue(policy.isInjectable("DIRIGIBLE_BRANDING_BRAND_URL"));
        // The platform language set is tenant-overridable (default "en"; e.g. "en,bg,fr").
        assertTrue(policy.isInjectable("DIRIGIBLE_APPLICATION_LANGUAGES"));
        // The tenant's country, which resolves a generated application's country-scoped field labels.
        assertTrue(policy.isInjectable("DIRIGIBLE_APPLICATION_COUNTRY"));
        assertTrue(policy.isInjectable("DIRIGIBLE_DOCUMENTS_EXT_CONTENT_TYPE_MS_ENABLED"));
        assertTrue(policy.isInjectable("DIRIGIBLE_CMS_ROLES_ENABLED"));
        // The app's external base URL (the {appUrl} notify token) is per-tenant overridable.
        assertTrue(policy.isInjectable("DIRIGIBLE_APP_BASE_URL"));
        // The sender and reply-to of an application's own mail, so each tenant mails in its own name.
        assertTrue(policy.isInjectable("DIRIGIBLE_MAIL_SENDER"));
        assertTrue(policy.isInjectable("DIRIGIBLE_MAIL_REPLY_TO"));
        // Sharing a declared document through a public link can be switched off, and its expiry shortened.
        assertTrue(policy.isInjectable("DIRIGIBLE_DOCUMENTS_SHARE_ENABLED"));
        assertTrue(policy.isInjectable("DIRIGIBLE_DOCUMENTS_SHARE_MAX_EXPIRY_DAYS"));
        // The public address of a server-rendered site: each tenant's site has its own domain.
        assertTrue(policy.isInjectable("DIRIGIBLE_PAGES_SITES"));
    }

    @Test
    void nonWhitelistedKeysAreNotInjectable() {
        assertFalse(policy.isInjectable("DIRIGIBLE_TENANT_FEATURE_X"));
        assertFalse(policy.isInjectable("DIRIGIBLE_MAIL_SMTPS_HOST"));
        // The SMTP account itself stays the instance's.
        assertFalse(policy.isInjectable("DIRIGIBLE_MAIL_USERNAME"));
        assertFalse(policy.isInjectable("DIRIGIBLE_MAIL_PASSWORD"));
        assertFalse(policy.isInjectable("DIRIGIBLE_DATABASE_H2_URL"));
        assertFalse(policy.isInjectable("SOME_RANDOM_KEY"));
    }

    @Test
    void matchIsExactNotByPrefix() {
        // a branding-prefixed but non-predefined key is NOT injectable (no wildcards)
        assertFalse(policy.isInjectable("DIRIGIBLE_BRANDING_UNKNOWN"));
        assertFalse(policy.isInjectable("DIRIGIBLE_BRANDING_"));
        assertFalse(policy.isInjectable("DIRIGIBLE_BRANDING_NAME_SUFFIX"));
    }

    @Test
    void printTemplateKeysAreInjectableByPrefix() {
        // One key per document type and language - the family cannot be enumerated (#7755).
        assertTrue(policy.isInjectable("DIRIGIBLE_PRINT_TEMPLATE_SALESINVOICE_EN"));
        assertTrue(policy.isInjectable("DIRIGIBLE_PRINT_TEMPLATE_PURCHASEORDER_BG"));
        assertTrue(policy.isPrefixed("DIRIGIBLE_PRINT_TEMPLATE_SALESINVOICE_EN"));
        assertFalse(policy.isPrefixed("DIRIGIBLE_BRANDING_NAME"));
    }

    @Test
    void aBarePrefixIsNotAKey() {
        assertFalse(policy.isInjectable("DIRIGIBLE_PRINT_TEMPLATE_"));
        assertFalse(policy.isInjectable("DIRIGIBLE_PRINT_TEMPLATE"));
        assertFalse(policy.isPrefixed(null));
    }

    @Test
    void filterInjectableKeepsPrefixedKeys() {
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("DIRIGIBLE_PRINT_TEMPLATE_SALESINVOICE_EN", "acme-blue");
        raw.put("DIRIGIBLE_PRINT_TEMPLATES", "x");

        Map<String, String> injectable = policy.filterInjectable(raw);

        assertEquals(Map.of("DIRIGIBLE_PRINT_TEMPLATE_SALESINVOICE_EN", "acme-blue"), injectable);
    }

    @Test
    void allowedKeysAreTheBrandingProperties() {
        assertTrue(policy.allowedKeys()
                         .contains("DIRIGIBLE_BRANDING_NAME"));
        assertTrue(policy.allowedKeys()
                         .contains("DIRIGIBLE_BRANDING_THEME"));
        assertFalse(policy.allowedKeys()
                          .isEmpty());
    }

    @Test
    void allowedKeysAreTheTenantOverridableCatalogueEntriesInOrder() {
        assertEquals(DirigibleConfig.tenantOverridableKeys(), policy.allowedKeys());
        assertEquals(18, policy.allowedKeys()
                               .size());
        assertEquals("DIRIGIBLE_BRANDING_NAME", policy.allowedKeys()
                                                      .get(0));
        assertEquals("DIRIGIBLE_APP_BASE_URL", policy.allowedKeys()
                                                     .get(12));
        assertEquals("DIRIGIBLE_PAGES_SITES", policy.allowedKeys()
                                                    .get(17));
    }

    @Test
    void blankKeyIsNotInjectable() {
        assertFalse(policy.isInjectable(null));
        assertFalse(policy.isInjectable(""));
        assertFalse(policy.isInjectable("   "));
    }

    @Test
    void filterInjectableReturnsOnlyTheWhitelistedSubset() {
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("DIRIGIBLE_BRANDING_NAME", "My Brand");
        raw.put("DIRIGIBLE_DATABASE_H2_URL", "jdbc:h2:mem:hack");
        raw.put("DIRIGIBLE_BRANDING_THEME", "classic");
        raw.put("SOME_RANDOM_KEY", "x");

        Map<String, String> injectable = policy.filterInjectable(raw);

        assertEquals(2, injectable.size());
        assertEquals("My Brand", injectable.get("DIRIGIBLE_BRANDING_NAME"));
        assertEquals("classic", injectable.get("DIRIGIBLE_BRANDING_THEME"));
        assertFalse(injectable.containsKey("DIRIGIBLE_DATABASE_H2_URL"));
        assertFalse(injectable.containsKey("SOME_RANDOM_KEY"));
    }

}
