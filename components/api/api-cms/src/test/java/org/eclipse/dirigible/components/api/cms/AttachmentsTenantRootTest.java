/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.api.cms;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.cms.CmisSession;
import org.eclipse.dirigible.components.engine.cms.CmisSessionFactory;
import org.eclipse.dirigible.components.engine.cms.internal.provider.CmsProviderInternal;
import org.eclipse.dirigible.components.engine.cms.internal.repository.CmisInternalSession;
import org.eclipse.dirigible.repository.fs.FileSystemRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

/**
 * An attachment is read and deleted in the current tenant's store only: the facade over the real
 * internal CMS, one store per tenant.
 */
class AttachmentsTenantRootTest {

    private static final String TO_THE_OTHER_STORE = "/../../../../../other/cms/dirigible/repository/root";

    @TempDir
    Path stores;

    private MockedStatic<CmisSessionFactory> sessionFactory;
    private CmisSession acme;
    private CmisSession other;

    @BeforeEach
    void openTheStores() {
        acme = open("acme");
        other = open("other");
        sessionFactory = mockStatic(CmisSessionFactory.class);
    }

    @AfterEach
    void closeTheStores() {
        sessionFactory.close();
        close(acme);
        close(other);
    }

    @Test
    void anotherTenantsAttachmentIsNeitherReadNorDeleted() throws IOException {
        String theirs = store(other, "contract.pdf");
        Path theirFile = stores.resolve("other/cms/dirigible/repository/root" + theirs);
        assertTrue(Files.exists(theirFile));

        use(acme);

        assertThrows(Refusal.class, () -> AttachmentsFacade.read(TO_THE_OTHER_STORE + theirs));
        assertThrows(Refusal.class, () -> AttachmentsFacade.read(AttachmentPath.ROOT + "/.." + TO_THE_OTHER_STORE + theirs));
        assertThrows(Refusal.class, () -> AttachmentsFacade.delete(TO_THE_OTHER_STORE + theirs));
        assertThrows(Refusal.class, () -> AttachmentsFacade.delete(AttachmentPath.ROOT + "/.." + TO_THE_OTHER_STORE + theirs));
        assertTrue(Files.exists(theirFile));
    }

    @ParameterizedTest
    @ValueSource(strings = {"report..pdf", "a..b", "..hidden", "offer.pdf"})
    void anAttachmentIsStoredReadAndDeletedUnderItsOwnName(String name) throws IOException {
        String path = store(acme, name);

        assertTrue(path.endsWith("/" + name));
        try (InputStream content = AttachmentsFacade.read(path)) {
            assertEquals(name, new String(content.readAllBytes(), StandardCharsets.UTF_8));
        }
        AttachmentsFacade.delete(path);
        assertThrows(IOException.class, () -> AttachmentsFacade.read(path));
    }

    @Test
    void deletingAMissingAttachmentDoesNothing() {
        use(acme);

        assertDoesNotThrow(() -> AttachmentsFacade.delete(AttachmentPath.ROOT + "/Offer/2026/12/gone/offer.pdf"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/"})
    void theWholeStoreIsNotDeletedAsAnAttachment(String path) throws IOException {
        String stored = store(acme, "offer.pdf");

        assertThrows(Exception.class, () -> AttachmentsFacade.delete(path));

        try (InputStream content = AttachmentsFacade.read(stored)) {
            assertEquals("offer.pdf", new String(content.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private String store(CmisSession session, String name) throws IOException {
        use(session);
        return AttachmentsFacade.store("Offer", name, "application/pdf", name.getBytes(StandardCharsets.UTF_8))
                                .path();
    }

    private void use(CmisSession session) {
        sessionFactory.when(CmisSessionFactory::getSession)
                      .thenReturn(session);
    }

    private CmisSession open(String tenantId) {
        return (CmisSession) new CmsProviderInternal(stores.resolve(tenantId)
                                                           .toString(),
                true).getSession();
    }

    private static void close(CmisSession session) {
        ((FileSystemRepository) ((CmisInternalSession) session).getCmisRepository()
                                                               .getInternalObject()).close();
    }
}
