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

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.response.Response;

/**
 * The tenant files a public site shows (#9266), read the way a visitor's browser or a CDN reads
 * them: over HTTP, without a user, on each tenant's own host. A project declares one folder of the
 * document store public; each tenant keeps its own files in it, and only those are served - in the
 * tenant the host names, with headers a cache can hold and a 304 for an unchanged file.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PublicFilesIT extends IntegrationTest {

    private static final String PROJECT = "public-files-it";

    private static final String FILES = "/public/files/" + PROJECT;

    private static final String DEFAULT_HOST = "localhost";

    private static final byte[] DEFAULT_LOGO = {(byte) 0x89, 'P', 'N', 'G', 'd', 'e', 'f'};

    private static final byte[] OTHER_LOGO = {(byte) 0x89, 'P', 'N', 'G', 'o', 't', 'h'};

    @Autowired
    private IRepository repository;

    @Autowired
    private TenantContext tenantContext;

    @Autowired
    private CmsService cmsService;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void aTenantsPublicFileIsServedToAnybodyOnItsHostAndNothingElseIs() throws Exception {
        DirigibleTestTenant otherTenant = new DirigibleTestTenant("public-files-other");
        createTenants(otherTenant);
        waitForTenantsProvisioning(List.of(otherTenant));

        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/public-files.json",
                ("{\"folders\": [\"/" + PROJECT + "/images\"]}").getBytes(StandardCharsets.UTF_8));
        store(DirigibleTestTenant.createDefaultTenant()
                                 .getId(),
                "images", "logo.png", "image/png", DEFAULT_LOGO);
        store(DirigibleTestTenant.createDefaultTenant()
                                 .getId(),
                "private", "salaries.pdf", "application/pdf", "%PDF-1.7".getBytes(StandardCharsets.US_ASCII));
        store(otherTenant.getId(), "images", "logo.png", "image/png", OTHER_LOGO);
        store(otherTenant.getId(), "images", "only-other.png", "image/png", OTHER_LOGO);
        store(DirigibleTestTenant.createDefaultTenant()
                                 .getId(),
                "images/team", "photo.png", "image/png", DEFAULT_LOGO);

        // (1) A file under the declared folder is served to a visitor without a user, in the tenant of
        // the host, with headers a CDN can hold.
        AtomicReference<String> etag = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            Response served = given().when()
                                     .get(FILES + "/" + PROJECT + "/images/logo.png");
            served.then()
                  .statusCode(200)
                  .header("Content-Type", equalTo("image/png"))
                  .header("X-Content-Type-Options", equalTo("nosniff"))
                  .header("Content-Disposition", startsWith("inline"))
                  .header("Cache-Control", containsString("public"))
                  .header("Cache-Control", containsString("max-age=3600"))
                  // the internal store keeps no tag of the content: the validator is weak, from the time it changed
                  .header("ETag", startsWith("W/\""))
                  .header("Last-Modified", notNullValue())
                  .header("Set-Cookie", nullValue());
            assertArrayEquals(DEFAULT_LOGO, served.asByteArray(), "the default tenant's own logo");
            etag.set(served.header("ETag"));
        }, DEFAULT_HOST);
        restAssuredExecutor.execute(() -> {
            Response served = given().when()
                                     .get(FILES + "/" + PROJECT + "/images/logo.png");
            served.then()
                  .statusCode(200);
            assertArrayEquals(OTHER_LOGO, served.asByteArray(), "the same path is the other tenant's own logo on its host");
        }, otherTenant.getHost());

        // (2) Asked again with its validator, an unchanged file is answered 304 without a body.
        restAssuredExecutor.execute(() -> given().header("If-None-Match", etag.get())
                                                 .when()
                                                 .get(FILES + "/" + PROJECT + "/images/logo.png")
                                                 .then()
                                                 .statusCode(304)
                                                 .body(equalTo("")),
                DEFAULT_HOST);

        // (3) A file outside the declared folder, and anything that tries to climb out of it, is a 404.
        assertMiss(FILES + "/" + PROJECT + "/private/salaries.pdf", DEFAULT_HOST);
        assertRefused(FILES + "/" + PROJECT + "/images/../private/salaries.pdf");
        assertRefused(FILES + "/" + PROJECT + "/images/%2E%2E/private/salaries.pdf");
        assertRefused(FILES + "/" + PROJECT + "/images/..%2Fprivate%2Fsalaries.pdf");
        assertMiss(FILES + "/" + PROJECT + "/images", DEFAULT_HOST);
        assertMiss("/public/files/undeclared-project/" + PROJECT + "/images/logo.png", DEFAULT_HOST);

        // (4) Another tenant's file is nobody's on this tenant's host.
        assertMiss(FILES + "/" + PROJECT + "/images/only-other.png", DEFAULT_HOST);
        assertMiss(FILES + "/" + otherTenant.getId() + "/" + PROJECT + "/images/only-other.png", DEFAULT_HOST);

        // (5) A file is served under the spelling it is stored in, and under no other: the access rules of
        // a folder name the path as it is written, whatever the store's file system takes for one name.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(FILES + "/" + PROJECT + "/images/team/photo.png")
                                                 .then()
                                                 .statusCode(200),
                DEFAULT_HOST);
        assertMiss(FILES + "/" + PROJECT + "/images/Team/photo.png", DEFAULT_HOST);
        assertMiss(FILES + "/" + PROJECT + "/images/team/Photo.png", DEFAULT_HOST);
    }

    private void store(String tenantId, String folderPath, String name, String type, byte[] content) throws Exception {
        tenantContext.execute(tenantId, () -> {
            CmisFolder parent = folder(cmsService.getRootFolder(), PROJECT);
            for (String folder : folderPath.split("/")) {
                parent = folder(parent, folder);
            }
            cmsService.createDocument(parent, name, type, content.length, new ByteArrayInputStream(content));
            return null;
        });
    }

    private CmisFolder folder(CmisFolder parent, String name) throws Exception {
        CmisFolder existing = cmsService.getChildFolderByName(parent, name);
        return existing != null ? existing : cmsService.createFolder(parent, name);
    }

    /**
     * A path that climbs out of the folder, sent as it is written: refused by the firewall in front (a
     * 400) or by the route (a 404), and in neither case answered with the file.
     */
    private void assertRefused(String url) {
        restAssuredExecutor.execute(() -> {
            Response refused = given().urlEncodingEnabled(false)
                                      .when()
                                      .get(url);
            refused.then()
                   .statusCode(anyOf(is(400), is(404)));
            assertFalse(refused.asString()
                               .contains("%PDF"),
                    "a refusal serves no file");
        }, DEFAULT_HOST);
    }

    private void assertMiss(String url, String host) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(url)
                                                 .then()
                                                 .statusCode(404)
                                                 .body(equalTo(""))
                                                 .header("Set-Cookie", nullValue()),
                host);
    }
}
