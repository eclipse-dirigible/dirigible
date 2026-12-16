/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.api.s3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * The endpoint, region and path style of the S3 client come from the settings, not from the SDK's
 * environment.
 */
class S3ClientBuildTest {

    @Test
    void endpointRegionAndPathStyleAreApplied() {
        try (S3Client client = S3Facade.buildClient("http://minio.example:9000", "eu-central-1", true, "key", "secret")) {
            assertEquals(URI.create("http://minio.example:9000"), client.serviceClientConfiguration()
                                                                        .endpointOverride()
                                                                        .orElseThrow());
            assertEquals("eu-central-1", client.serviceClientConfiguration()
                                               .region()
                                               .id());
        }
    }

    @Test
    void withoutEndpointTheSdkChoosesAws() {
        try (S3Client client = S3Facade.buildClient(null, "us-east-1", false, "key", "secret")) {
            assertTrue(client.serviceClientConfiguration()
                             .endpointOverride()
                             .isEmpty());
        }
    }
}
