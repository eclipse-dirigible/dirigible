/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.configurations.domain.TenantConfiguration;
import org.eclipse.dirigible.components.configurations.tenant.TenantConfigurationService;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.CmisObject;
import org.eclipse.dirigible.components.engine.cms.CmisSessionFactory;
import org.eclipse.dirigible.components.engine.cms.access.CmsAccessService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The round trip of a tenant's data (#9508, #9509): a tenant is exported completely, the archive is
 * fetched through its link by the import of another, suspended tenant, and that tenant then holds
 * the same rows, the same counters and the same documents - and nothing of what it held before.
 *
 * <p>
 * Both tenants are on this one instance: the archive still travels over HTTP, through the link, and
 * lands in a tenant with another id and another schema. The table that carries the types is created
 * by hand in both tenants, with its columns in another order in the target, so that a value finds
 * its column by name.
 *
 * <p>
 * The steps share the two tenants and run in order. The last one waits for a step of the import to
 * give up, which the process engine does after its retries.
 */
@Tag("slow")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TenantImportIT extends IntegrationTest {

    private static final String DOCUMENTS = "/services/documents";
    private static final String SELECTION = "/services/security/tenant-selection";
    private static final String PROVISIONING = "/services/tenant-provisioning/tenants/";
    private static final String APP_ID = "library";
    private static final String GROUPS_CLAIM = "groups";
    private static final String PROJECT = "tenant-import-it";
    private static final String NOTES = "TENANT_IMPORT_NOTES";
    private static final String LEDGER = "TENANT_IMPORT_LEDGER";
    private static final String EXTRA = "TENANT_IMPORT_ONLY_HERE";
    private static final String SOURCE_OWNER = "owner.source@example.com";
    private static final String TARGET_OWNER = "owner.target@example.com";
    private static final String SOURCE_FILE = "source-contract.txt";
    private static final String TARGET_FILE = "target-draft.txt";
    private static final String SOURCE_FILE_CONTENT = "the contract of the source, \u0434\u043e\u0433\u043e\u0432\u043e\u0440";
    private static final String TEXT_AS_IT_IS = "  \"\u0424\u0430\u043a\u0442\u0443\u0440\u0430 \u2116 7\", with spaces around  ";
    private static final String LONG_TEXT = "a long text\nof two lines, with a , and a \"quote\"";
    private static final UUID REFERENCE = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
    private static final LocalDateTime AT = LocalDateTime.of(2026, 3, 29, 3, 30, 0, 250_000_000);
    private static final OffsetDateTime SEEN = OffsetDateTime.parse("2026-03-29T03:30:00.5+02:00");
    private static final Duration WAIT = Duration.ofSeconds(120);
    /** The table of a tenant's settings, which the platform makes at the tenant's first use of them. */
    private static final String SETTINGS = "DIRIGIBLE_CONFIGURATIONS";
    private static final String SETTING = "TENANT_IMPORT_IT_SETTING";
    private static final String LATER_SETTING = "TENANT_IMPORT_IT_LATER_SETTING";
    private static final String RESTRICTED_FOLDER = "/restricted, the board's";
    private static final Duration WAIT_FOR_A_STEP_TO_GIVE_UP = Duration.ofMinutes(5);

    private static DirigibleTestTenant source;
    private static DirigibleTestTenant target;
    private static long failedImport;
    private static String failedImportBody;

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private TenantContext tenantContext;

    @Autowired
    private TenantConfigurationService configurations;

    @Autowired
    private CmsAccessService documentAccess;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeAll
    static void enableTheExportAndTheImport() {
        DirigibleConfig.MULTI_TENANT_MODE_ENABLED.setBooleanValue(true);
        DirigibleConfig.TENANT_RESOLUTION_STRATEGY.setStringValue("TOKEN_GROUPS");
        DirigibleConfig.APP_ID.setStringValue(APP_ID);
        DirigibleConfig.TENANT_GROUPS_CLAIM.setStringValue(GROUPS_CLAIM);
        DirigibleConfig.TENANT_PROVISIONING_API_ENABLED.setBooleanValue(true);
        DirigibleConfig.TENANT_EXPORT_ENABLED.setBooleanValue(true);
    }

    @BeforeEach
    void provisionTheTenantsOnce() throws Exception {
        if (source != null) {
            return;
        }
        DirigibleTestTenant first = new DirigibleTestTenant("importsource");
        DirigibleTestTenant second = new DirigibleTestTenant("importtarget");
        createTenants(first, second);
        waitForTenantsProvisioning(List.of(first, second));
        publishTheTable();
        insertNote(first, 1, "a note of the source");
        insertNote(first, 2, null);
        insertNote(second, 7, "a note of the target, which the import removes");

        // the source: three entries, the last one deleted - the next entry is the fourth
        createTheLedger(first,
                "\"ENTRY_ID\" BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, \"ENTRY_TEXT\" VARCHAR(200), "
                        + "\"ENTRY_NOTES\" TEXT, \"ENTRY_AMOUNT\" DECIMAL(18, 2), \"ENTRY_PAID\" BOOLEAN, \"ENTRY_DAY\" DATE, "
                        + "\"ENTRY_AT\" TIMESTAMP, \"ENTRY_SEEN\" TIMESTAMP WITH TIME ZONE, \"ENTRY_REF\" UUID");
        insertEntry(first, TEXT_AS_IT_IS, LONG_TEXT, new BigDecimal("1234.50"), Boolean.TRUE, LocalDate.of(2026, 2, 28), AT, SEEN,
                REFERENCE);
        insertEntry(first, "", null, null, null, null, null, null, null);
        insertEntry(first, "deleted again", null, null, null, null, null, null, null);
        execute(first, "DELETE FROM \"" + LEDGER + "\" WHERE \"ENTRY_ID\" = 3");

        // the target: the same table with its columns in another order, and a row of its own
        createTheLedger(second,
                "\"ENTRY_REF\" UUID, \"ENTRY_SEEN\" TIMESTAMP WITH TIME ZONE, \"ENTRY_ID\" BIGINT GENERATED BY DEFAULT "
                        + "AS IDENTITY PRIMARY KEY, \"ENTRY_AT\" TIMESTAMP, \"ENTRY_DAY\" DATE, \"ENTRY_PAID\" BOOLEAN, "
                        + "\"ENTRY_AMOUNT\" DECIMAL(18, 2), \"ENTRY_NOTES\" TEXT, \"ENTRY_TEXT\" VARCHAR(200)");
        insertEntry(second, "an entry of the target", null, null, null, null, null, null, null);
        execute(second, "CREATE TABLE \"" + EXTRA + "\" (\"ONLY_ID\" INTEGER PRIMARY KEY)");
        execute(second, "INSERT INTO \"" + EXTRA + "\" VALUES (1)");

        // the source has used its settings, so the platform made their table there; the target never has
        tenantContext.execute(first.getId(), () -> {
            configurations.set(SETTING, "carried with the tenant");
            return null;
        });
        execute(second, "DROP TABLE IF EXISTS \"" + SETTINGS + "\"");

        source = first;
        target = second;
        upload(source, SOURCE_OWNER, SOURCE_FILE, SOURCE_FILE_CONTENT);
        upload(target, TARGET_OWNER, TARGET_FILE, "a draft of the target, which the import removes");
    }

    @Test
    @Order(1)
    void whatIsNotATenantToImportIntoIsRefused() throws Exception {
        String body = importBody(source.getId(), "http://localhost:" + port + "/public/tenant-export/never-made");

        mvc.perform(post(PROVISIONING + target.getId() + "/imports").with(provisioner())
                                                                    .contentType(MediaType.APPLICATION_JSON)
                                                                    .content(body))
           .andExpect(status().isConflict())
           .andExpect(jsonPath("$.status").value(409))
           .andExpect(jsonPath("$.message").exists());
        mvc.perform(post(PROVISIONING + target.getId() + "/imports").session(enter(target, TARGET_OWNER))
                                                                    .with(authentication(person(target, TARGET_OWNER)))
                                                                    .contentType(MediaType.APPLICATION_JSON)
                                                                    .content(body))
           .andExpect(status().isForbidden());
        mvc.perform(post(PROVISIONING + "no-such-tenant/imports").with(provisioner())
                                                                 .contentType(MediaType.APPLICATION_JSON)
                                                                 .content(body))
           .andExpect(status().isNotFound());
        mvc.perform(post(PROVISIONING + "default-tenant/imports").with(provisioner())
                                                                 .contentType(MediaType.APPLICATION_JSON)
                                                                 .content(body))
           .andExpect(status().isBadRequest());
        mvc.perform(get(PROVISIONING + target.getId() + "/imports/999999").with(provisioner()))
           .andExpect(status().isNotFound());

        changeStatus(target, "SUSPENDED");
        try {
            for (String invalid : List.of("{\"mode\":\"MERGE\",\"from\":{\"tenantId\":\"x\",\"link\":\"http://localhost/a\"}}",
                    "{\"mode\":\"REPLACE\"}", "{\"mode\":\"REPLACE\",\"from\":{\"link\":\"http://localhost/a\"}}",
                    "{\"mode\":\"REPLACE\",\"from\":{\"tenantId\":\"x\"}}",
                    "{\"mode\":\"REPLACE\",\"from\":{\"tenantId\":\"x\",\"link\":\"http://localhost/a\",\"path\":\"/__EXPORTS/a.zip\"}}",
                    "{\"mode\":\"REPLACE\",\"from\":{\"tenantId\":\"x\",\"link\":\"file:///etc/passwd\"}}",
                    "{\"mode\":\"REPLACE\",\"from\":{\"tenantId\":\"x\",\"path\":\"/documents/a.zip\"}}",
                    "{\"mode\":\"REPLACE\",\"from\":{\"tenantId\":\"x\",\"path\":\"/__EXPORTS/../a.zip\"}}")) {
                mvc.perform(post(PROVISIONING + target.getId() + "/imports").with(provisioner())
                                                                            .contentType(MediaType.APPLICATION_JSON)
                                                                            .content(invalid))
                   .andExpect(status().isBadRequest());
            }
        } finally {
            changeStatus(target, "PROVISIONED");
        }
    }

    @Test
    @Order(2)
    void anArchiveThatIsNotTheNamedTenantsIsRefusedBeforeAnythingIsTouched() throws Exception {
        long export = exportCompletely(source);
        changeStatus(target, "SUSPENDED");

        long refused = startImport(target, importBody("another-tenant", link(source, export)));
        JsonNode failed = awaitStatus(target, refused, "FAILED", WAIT);

        assertEquals("CHECK", failed.get("step")
                                    .asString());
        assertFalse(failed.get("tenantChanged")
                          .asBoolean());
        assertTrue(failed.get("error")
                         .asString()
                         .contains("not of the tenant the import names"),
                failed.toString());
        assertEquals(List.of("a note of the target, which the import removes"), notes(target), "not a row was deleted");
        assertTrue(document(target, TARGET_FILE).isPresent(), "not a document was deleted");

        // the tenant's data was not touched: it may run again, and the refused import is removed
        changeStatus(target, "PROVISIONED");
        mvc.perform(delete(PROVISIONING + target.getId() + "/imports/" + refused).with(provisioner()))
           .andExpect(status().isNoContent());
        mvc.perform(get(PROVISIONING + target.getId() + "/imports/" + refused).with(provisioner()))
           .andExpect(status().isNotFound());
        deleteExport(source, export);
    }

    @Test
    @Order(3)
    void aSuspendedTenantHoldsTheArchivesDataItsCountersAndItsDocuments() throws Exception {
        long export = exportCompletely(source);
        String link = link(source, export);
        changeStatus(target, "SUSPENDED");

        String accepted = mvc.perform(post(PROVISIONING + target.getId() + "/imports").with(provisioner())
                                                                                      .contentType(MediaType.APPLICATION_JSON)
                                                                                      .content(importBody(source.getId(), link)))
                             .andExpect(status().isAccepted())
                             .andExpect(jsonPath("$.tenantId").value(target.getId()))
                             .andExpect(jsonPath("$.sourceTenantId").value(source.getId()))
                             .andExpect(jsonPath("$.requestedBy").value("provisioner"))
                             .andReturn()
                             .getResponse()
                             .getContentAsString();
        assertFalse(accepted.contains("tenant-export"), "the link is in no answer: " + accepted);
        long id = json.readTree(accepted)
                      .get("id")
                      .asLong();

        // while it runs the tenant stays suspended
        JsonNode completed = awaitStatus(target, id, "COMPLETED", WAIT);
        JsonNode report = completed.get("report");
        assertNotNull(report, completed.toString());
        assertTrue(report.get("matches")
                         .asBoolean(),
                report.toString());
        Set<String> verified = new TreeSet<>();
        for (JsonNode table : report.get("tables")) {
            assertTrue(table.get("checksumMatches")
                            .asBoolean(),
                    table.toString());
            assertEquals(table.get("expectedRows")
                              .asLong(),
                    table.get("loadedRows")
                         .asLong(),
                    table.toString());
            verified.add(table.get("name")
                              .asString()
                              .toUpperCase(Locale.ROOT));
        }
        assertTrue(verified.contains(LEDGER) && verified.contains(NOTES), verified.toString());
        // a table of the platform's own that the target had not needed yet is made, then loaded
        assertTrue(verified.contains(SETTINGS), verified.toString());
        assertEquals("carried with the tenant",
                tenantContext.execute(target.getId(), () -> configurations.readStoredForCurrentTenant(SETTING)));
        assertTrue(report.get("counters")
                         .get("matches")
                         .asBoolean(),
                report.toString());
        assertTrue(report.get("counters")
                         .get("expected")
                         .asInt() >= 1,
                report.toString());
        assertTrue(report.get("documents")
                         .get("matches")
                         .asBoolean(),
                report.toString());
        assertTrue(names(report.get("tablesLeftAsTheyWere")).contains(EXTRA), report.toString());

        // the same rows, column by column, in a table whose columns are in another order
        assertEquals(rows(source, LEDGER), rows(target, LEDGER));
        assertEquals(2, rows(target, LEDGER).size());
        Map<String, Object> first = entry(target, 1);
        assertEquals(TEXT_AS_IT_IS, first.get("ENTRY_TEXT"), "a text as it is: its spaces and its quotes");
        assertEquals(LONG_TEXT, first.get("ENTRY_NOTES"));
        assertEquals(0, new BigDecimal("1234.50").compareTo((BigDecimal) first.get("ENTRY_AMOUNT")));
        assertEquals(Boolean.TRUE, first.get("ENTRY_PAID"));
        assertEquals(LocalDate.of(2026, 2, 28), first.get("ENTRY_DAY"));
        assertEquals(AT, first.get("ENTRY_AT"));
        assertEquals(SEEN.toInstant(), first.get("ENTRY_SEEN"));
        assertEquals(REFERENCE.toString(), first.get("ENTRY_REF"));
        Map<String, Object> second = entry(target, 2);
        assertEquals("", second.get("ENTRY_TEXT"), "an empty text is not a NULL");
        for (String column : List.of("ENTRY_NOTES", "ENTRY_AMOUNT", "ENTRY_PAID", "ENTRY_DAY", "ENTRY_AT", "ENTRY_SEEN", "ENTRY_REF")) {
            assertNull(second.get(column), "a NULL stays a NULL: " + column);
        }
        List<String> targetNotes = notes(target);
        assertEquals(2, targetNotes.size(), "the target's own row is gone");
        assertEquals("a note of the source", targetNotes.get(0));
        assertNull(targetNotes.get(1));
        assertEquals(1, count(target, EXTRA), "a table the archive does not have is left as it is");

        // the next entry gets the number it would have got at the source: 4, though the highest is 2
        assertEquals(4, nextEntryId(source));
        assertEquals(4, nextEntryId(target));

        // nothing in the copy names the tenant it came from
        assertEquals(List.of(), namingTheSource(target, verified));

        // the documents are the archive's
        assertEquals(Optional.of(SOURCE_FILE_CONTENT), document(target, SOURCE_FILE));
        assertEquals(Optional.empty(), document(target, TARGET_FILE), "the target's own document is gone");

        // the link was good for one fetch
        mvc.perform(get(link.substring(link.indexOf("/public/"))))
           .andExpect(status().isNotFound());

        // its data is one copy again: the tenant runs, and the archive the import kept is not a document of
        // it
        changeStatus(target, "PROVISIONED");
        assertTrue(rootNames(target).contains("__IMPORTS"), "the fetched archive is kept until the import is removed");
        assertFalse(listsTheImports(target), "the import's files are not listed");
        mvc.perform(delete(PROVISIONING + target.getId() + "/imports/" + id).with(provisioner()))
           .andExpect(status().isNoContent());
        mvc.perform(get(PROVISIONING + target.getId() + "/imports/" + id).with(provisioner()))
           .andExpect(status().isNotFound());
        deleteExport(source, export);
    }

    @Test
    @Order(4)
    void aLoadThatBreaksLeavesTheTenantSuspendedAndARepeatFinishesIt() throws Exception {
        // the source gets a setting and a restricted folder the first copy did not have, and the target
        // is asked for both the way a request asks: through what the platform keeps in memory
        tenantContext.execute(source.getId(), () -> {
            configurations.set(LATER_SETTING, "set after the first copy");
            documentAccess.grant(RESTRICTED_FOLDER, "READ", "TENANT_IMPORT_IT_AUDITOR", SOURCE_OWNER);
            return null;
        });
        assertFalse(settingsInMemory(target).containsKey(LATER_SETTING));
        assertTrue(readableWithoutRoles(target, RESTRICTED_FOLDER + "/contract.txt"));

        long export = exportCompletely(source);
        changeStatus(target, "SUSPENDED");
        // the target's table cannot take the archive's text: its load breaks in the middle of the import
        execute(target, "DELETE FROM \"" + LEDGER + "\"");
        execute(target, "ALTER TABLE \"" + LEDGER + "\" ALTER COLUMN \"ENTRY_TEXT\" SET DATA TYPE VARCHAR(5)");
        failedImportBody = importBody(source.getId(), link(source, export));
        failedImport = startImport(target, failedImportBody);

        // asked again while it runs, it answers the import that runs
        mvc.perform(post(PROVISIONING + target.getId() + "/imports").with(provisioner())
                                                                    .contentType(MediaType.APPLICATION_JSON)
                                                                    .content(failedImportBody))
           .andExpect(status().isAccepted())
           .andExpect(jsonPath("$.id").value(failedImport));
        mvc.perform(put(PROVISIONING + target.getId() + "/status").with(provisioner())
                                                                  .contentType(MediaType.APPLICATION_JSON)
                                                                  .content("{\"status\":\"PROVISIONED\"}"))
           .andExpect(status().isConflict());

        JsonNode failed = awaitStatus(target, failedImport, "FAILED", WAIT_FOR_A_STEP_TO_GIVE_UP);
        assertEquals("LOAD", failed.get("step")
                                   .asString());
        assertEquals(LEDGER, failed.get("table")
                                   .asString()
                                   .toUpperCase(Locale.ROOT));
        assertTrue(failed.get("tenantChanged")
                         .asBoolean());
        assertFalse(failed.get("error")
                          .asString()
                          .contains("spaces around"),
                "an error names a table, never a value: " + failed);

        // between two copies: the tenant cannot run, and the import cannot be removed
        mvc.perform(put(PROVISIONING + target.getId() + "/status").with(provisioner())
                                                                  .contentType(MediaType.APPLICATION_JSON)
                                                                  .content("{\"status\":\"PROVISIONED\"}"))
           .andExpect(status().isConflict())
           .andExpect(jsonPath("$.message").exists());
        mvc.perform(delete(PROVISIONING + target.getId() + "/imports/" + failedImport).with(provisioner()))
           .andExpect(status().isConflict());

        // repeated with the request it was asked with, it starts again with the archive it fetched
        execute(target, "ALTER TABLE \"" + LEDGER + "\" ALTER COLUMN \"ENTRY_TEXT\" SET DATA TYPE VARCHAR(200)");
        assertEquals(failedImport, startImport(target, failedImportBody));
        JsonNode completed = awaitStatus(target, failedImport, "COMPLETED", WAIT);
        assertTrue(completed.get("report")
                            .get("matches")
                            .asBoolean(),
                completed.toString());
        assertEquals(rows(source, LEDGER), rows(target, LEDGER));
        assertEquals(Optional.of(SOURCE_FILE_CONTENT), document(target, SOURCE_FILE));

        // what was read of the tenant before its tables were replaced is not what a request is answered
        // from now
        assertEquals("set after the first copy", settingsInMemory(target).get(LATER_SETTING));
        assertFalse(readableWithoutRoles(target, RESTRICTED_FOLDER + "/contract.txt"),
                "the folder is restricted in the copy, so it is restricted in the tenant");

        changeStatus(target, "PROVISIONED");
        mvc.perform(delete(PROVISIONING + target.getId() + "/imports/" + failedImport).with(provisioner()))
           .andExpect(status().isNoContent());
    }

    /**
     * The tenant's settings as the configuration service answers them, from its cache when it has them.
     */
    private Map<String, String> settingsInMemory(DirigibleTestTenant tenant) throws Exception {
        return tenantContext.execute(tenant.getId(), () -> {
            Map<String, String> settings = new TreeMap<>();
            for (TenantConfiguration setting : configurations.listForCurrentTenant()) {
                settings.put(setting.key(), setting.value());
            }
            return settings;
        });
    }

    /**
     * Whether the tenant's access grants, as the access service holds them, let anybody read a path.
     */
    private boolean readableWithoutRoles(DirigibleTestTenant tenant, String path) throws Exception {
        return tenantContext.execute(tenant.getId(), () -> documentAccess.isAllowed(path, "READ", role -> false));
    }

    private static String importBody(String fromTenantId, String link) {
        return "{\"mode\":\"REPLACE\",\"from\":{\"tenantId\":\"" + fromTenantId + "\",\"link\":\"" + link + "\"}}";
    }

    private static RequestPostProcessor provisioner() {
        return user("provisioner").roles("TENANT_PROVISIONER");
    }

    private void changeStatus(DirigibleTestTenant tenant, String status) throws Exception {
        mvc.perform(put(PROVISIONING + tenant.getId() + "/status").with(provisioner())
                                                                  .contentType(MediaType.APPLICATION_JSON)
                                                                  .content("{\"status\":\"" + status + "\"}"))
           .andExpect(status().isOk());
    }

    private long exportCompletely(DirigibleTestTenant tenant) throws Exception {
        long id = json.readTree(mvc.perform(post(PROVISIONING + tenant.getId() + "/exports").with(provisioner())
                                                                                            .contentType(MediaType.APPLICATION_JSON)
                                                                                            .content("{\"profile\":\"COMPLETE\"}"))
                                   .andExpect(status().isAccepted())
                                   .andReturn()
                                   .getResponse()
                                   .getContentAsString())
                      .get("id")
                      .asLong();
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(1))
                  .until(() -> {
                      JsonNode export = read(PROVISIONING + tenant.getId() + "/exports/" + id);
                      if ("FAILED".equals(export.get("status")
                                                .asString())) {
                          throw new AssertionError("export [" + id + "] failed: " + export);
                      }
                      return "COMPLETED".equals(export.get("status")
                                                      .asString());
                  });
        return id;
    }

    /** The link as another instance would be given it: an address of this server. */
    private String link(DirigibleTestTenant tenant, long export) throws Exception {
        JsonNode link = json.readTree(mvc.perform(post(PROVISIONING + tenant.getId() + "/exports/" + export + "/link").with(provisioner()))
                                         .andExpect(status().isCreated())
                                         .andReturn()
                                         .getResponse()
                                         .getContentAsString());
        return "http://localhost:" + port + link.get("path")
                                                .asString();
    }

    private void deleteExport(DirigibleTestTenant tenant, long export) throws Exception {
        mvc.perform(delete(PROVISIONING + tenant.getId() + "/exports/" + export).with(provisioner()))
           .andExpect(status().isNoContent());
    }

    private long startImport(DirigibleTestTenant tenant, String body) throws Exception {
        return json.readTree(mvc.perform(post(PROVISIONING + tenant.getId() + "/imports").with(provisioner())
                                                                                         .contentType(MediaType.APPLICATION_JSON)
                                                                                         .content(body))
                                .andExpect(status().isAccepted())
                                .andReturn()
                                .getResponse()
                                .getContentAsString())
                   .get("id")
                   .asLong();
    }

    private JsonNode awaitStatus(DirigibleTestTenant tenant, long id, String expected, Duration atMost) {
        String path = PROVISIONING + tenant.getId() + "/imports/" + id;
        Awaitility.await()
                  .atMost(atMost)
                  .pollInterval(Duration.ofSeconds(1))
                  .until(() -> {
                      JsonNode state = read(path);
                      String status = state.get("status")
                                           .asString();
                      if (!expected.equals(status) && ("FAILED".equals(status) || "COMPLETED".equals(status))) {
                          throw new AssertionError("import [" + id + "] is " + status + ", not " + expected + ": " + state);
                      }
                      return expected.equals(status);
                  });
        return read(path);
    }

    private JsonNode read(String path) {
        try {
            return json.readTree(mvc.perform(get(path).with(provisioner()))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
        } catch (Exception ex) {
            throw new IllegalStateException("Could not read [" + path + "]", ex);
        }
    }

    private static Set<String> names(JsonNode array) {
        Set<String> names = new TreeSet<>();
        array.forEach(name -> names.add(name.asString()
                                            .toUpperCase(Locale.ROOT)));
        return names;
    }

    private void publishTheTable() {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/" + NOTES + ".table", """
                {
                    "name": "%s",
                    "type": "TABLE",
                    "columns": [
                        { "name": "NOTE_ID", "type": "INTEGER", "length": "0", "nullable": "false", "primaryKey": "true" },
                        { "name": "NOTE_TEXT", "type": "VARCHAR", "length": "100", "nullable": "true" }
                    ]
                }
                """.formatted(NOTES)
                   .getBytes(StandardCharsets.UTF_8),
                false, "application/octet-stream", true);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void insertNote(DirigibleTestTenant tenant, int id, String text) {
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(2))
                  .ignoreExceptions()
                  .until(() -> {
                      try (Connection connection = tenantConnection(tenant);
                              PreparedStatement statement = connection.prepareStatement(
                                      "INSERT INTO \"" + NOTES + "\" (\"NOTE_ID\", \"NOTE_TEXT\") VALUES (?, ?)")) {
                          statement.setInt(1, id);
                          statement.setString(2, text);
                          return statement.executeUpdate() == 1;
                      }
                  });
    }

    private List<String> notes(DirigibleTestTenant tenant) throws SQLException {
        List<String> notes = new ArrayList<>();
        try (Connection connection = tenantConnection(tenant);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT \"NOTE_TEXT\" FROM \"" + NOTES + "\" ORDER BY \"NOTE_ID\"")) {
            while (rows.next()) {
                notes.add(rows.getString(1));
            }
        }
        return notes;
    }

    private void createTheLedger(DirigibleTestTenant tenant, String columns) throws SQLException {
        execute(tenant, "CREATE TABLE \"" + LEDGER + "\" (" + columns + ")");
    }

    private void insertEntry(DirigibleTestTenant tenant, String text, String notes, BigDecimal amount, Boolean paid, LocalDate day,
            LocalDateTime at, OffsetDateTime seen, UUID reference) throws SQLException {
        String sql = "INSERT INTO \"" + LEDGER + "\" (\"ENTRY_TEXT\", \"ENTRY_NOTES\", \"ENTRY_AMOUNT\", \"ENTRY_PAID\", \"ENTRY_DAY\", "
                + "\"ENTRY_AT\", \"ENTRY_SEEN\", \"ENTRY_REF\") VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection connection = tenantConnection(tenant); PreparedStatement insert = connection.prepareStatement(sql)) {
            insert.setString(1, text);
            insert.setString(2, notes);
            insert.setBigDecimal(3, amount);
            insert.setObject(4, paid, java.sql.Types.BOOLEAN);
            insert.setObject(5, day, java.sql.Types.DATE);
            insert.setObject(6, at, java.sql.Types.TIMESTAMP);
            insert.setObject(7, seen, java.sql.Types.TIMESTAMP_WITH_TIMEZONE);
            if (reference == null) {
                insert.setNull(8, java.sql.Types.OTHER);
            } else {
                insert.setObject(8, reference);
            }
            assertEquals(1, insert.executeUpdate());
        }
    }

    /** Inserts an entry that takes its number from the counter, and takes it out again. */
    private long nextEntryId(DirigibleTestTenant tenant) throws SQLException {
        try (Connection connection = tenantConnection(tenant)) {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO \"" + LEDGER + "\" (\"ENTRY_TEXT\") VALUES ('the next entry')", new String[] {"ENTRY_ID"})) {
                assertEquals(1, insert.executeUpdate());
                try (ResultSet keys = insert.getGeneratedKeys()) {
                    assertTrue(keys.next());
                    long id = keys.getLong(1);
                    try (Statement statement = connection.createStatement()) {
                        statement.executeUpdate("DELETE FROM \"" + LEDGER + "\" WHERE \"ENTRY_ID\" = " + id);
                    }
                    return id;
                }
            }
        }
    }

    /** A table's rows as comparable values, its columns by name and its rows by the first key. */
    private List<Map<String, Object>> rows(DirigibleTestTenant tenant, String table) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection connection = tenantConnection(tenant);
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("SELECT * FROM \"" + table + "\" ORDER BY \"ENTRY_ID\"")) {
            ResultSetMetaData metaData = result.getMetaData();
            while (result.next()) {
                Map<String, Object> row = new java.util.TreeMap<>();
                for (int column = 1; column <= metaData.getColumnCount(); column++) {
                    row.put(metaData.getColumnName(column)
                                    .toUpperCase(Locale.ROOT),
                            comparable(result, metaData, column));
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private static Object comparable(ResultSet result, ResultSetMetaData metaData, int column) throws SQLException {
        String name = metaData.getColumnName(column)
                              .toUpperCase(Locale.ROOT);
        Object value = switch (name) {
            case "ENTRY_SEEN" -> {
                OffsetDateTime seen = result.getObject(column, OffsetDateTime.class);
                yield seen == null ? null : seen.toInstant();
            }
            case "ENTRY_AT" -> result.getObject(column, LocalDateTime.class);
            case "ENTRY_DAY" -> result.getObject(column, LocalDate.class);
            case "ENTRY_REF", "ENTRY_NOTES", "ENTRY_TEXT" -> result.getString(column);
            default -> result.getObject(column);
        };
        return result.wasNull() ? null : value;
    }

    private Map<String, Object> entry(DirigibleTestTenant tenant, long id) throws SQLException {
        return rows(tenant, LEDGER).stream()
                                   .filter(row -> ((Number) row.get("ENTRY_ID")).longValue() == id)
                                   .findFirst()
                                   .orElseThrow(() -> new AssertionError("no entry [" + id + "]"));
    }

    private int count(DirigibleTestTenant tenant, String table) throws SQLException {
        try (Connection connection = tenantConnection(tenant);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    /** The places of the copied tables whose text names the source tenant's id. */
    private List<String> namingTheSource(DirigibleTestTenant tenant, Set<String> tables) throws SQLException {
        List<String> found = new ArrayList<>();
        try (Connection connection = tenantConnection(tenant)) {
            Set<String> actual = new TreeSet<>();
            try (ResultSet all = connection.getMetaData()
                                           .getTables(connection.getCatalog(), connection.getSchema(), null, null)) {
                while (all.next()) {
                    actual.add(all.getString("TABLE_NAME"));
                }
            }
            for (String table : actual) {
                if (!tables.contains(table.toUpperCase(Locale.ROOT))) {
                    continue;
                }
                try (Statement statement = connection.createStatement();
                        ResultSet rows = statement.executeQuery("SELECT * FROM \"" + table + "\"")) {
                    ResultSetMetaData metaData = rows.getMetaData();
                    while (rows.next()) {
                        for (int column = 1; column <= metaData.getColumnCount(); column++) {
                            Object value = rows.getObject(column);
                            if (value instanceof String text && text.contains(source.getId())) {
                                found.add(table + "." + metaData.getColumnName(column));
                            }
                        }
                    }
                }
            }
        }
        return found;
    }

    private void execute(DirigibleTestTenant tenant, String sql) throws SQLException {
        try (Connection connection = tenantConnection(tenant); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private Connection tenantConnection(DirigibleTestTenant tenant) throws SQLException {
        return tenantContext.execute(tenant.getId(), () -> dataSourcesManager.getDefaultDataSource()
                                                                             .getConnection());
    }

    private Optional<String> document(DirigibleTestTenant tenant, String name) throws Exception {
        return tenantContext.execute(tenant.getId(), () -> {
            for (CmisObject child : CmisSessionFactory.getSession()
                                                      .getRootFolder()
                                                      .getChildren()) {
                if (child instanceof CmisDocument document && name.equals(child.getName())) {
                    try (InputStream in = document.getContentStream()
                                                  .getInputStream()) {
                        return Optional.of(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                }
            }
            return Optional.<String>empty();
        });
    }

    private Set<String> rootNames(DirigibleTestTenant tenant) throws Exception {
        return tenantContext.execute(tenant.getId(), () -> {
            Set<String> names = new TreeSet<>();
            for (CmisObject child : CmisSessionFactory.getSession()
                                                      .getRootFolder()
                                                      .getChildren()) {
                if (child instanceof CmisFolder || child instanceof CmisDocument) {
                    names.add(child.getName());
                }
            }
            return names;
        });
    }

    /** Whether the Documents API lists the folder the import keeps its files in. */
    private boolean listsTheImports(DirigibleTestTenant tenant) throws Exception {
        String listed = mvc.perform(get(DOCUMENTS).session(enter(tenant, TARGET_OWNER))
                                                  .with(authentication(person(tenant, TARGET_OWNER))))
                           .andReturn()
                           .getResponse()
                           .getContentAsString();
        return listed.contains("__IMPORTS");
    }

    private void upload(DirigibleTestTenant tenant, String owner, String name, String content) throws Exception {
        mvc.perform(multipart(DOCUMENTS).file(new MockMultipartFile("file", name, "text/plain", content.getBytes(StandardCharsets.UTF_8)))
                                        .session(enter(tenant, owner))
                                        .with(authentication(person(tenant, owner))))
           .andExpect(status().isOk());
    }

    private MockHttpSession enter(DirigibleTestTenant tenant, String email) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post(SELECTION).session(session)
                                   .with(authentication(person(tenant, email)))
                                   .contentType(MediaType.APPLICATION_JSON)
                                   .content("{\"tenantId\":\"" + tenant.getId() + "\"}"))
           .andExpect(status().isOk());
        return session;
    }

    private static Authentication person(DirigibleTestTenant tenant, String email) {
        OidcIdToken idToken = new OidcIdToken("id-token", Instant.now(), Instant.now()
                                                                                .plusSeconds(300),
                Map.of("sub", email, "email", email, GROUPS_CLAIM, List.of(tenant.getId() + "." + APP_ID + ".Owner")));
        return new OAuth2AuthenticationToken(new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), idToken),
                List.of(new SimpleGrantedAuthority("ROLE_Owner")), "keycloak");
    }

}
