/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.endpoint;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.eclipse.dirigible.repository.api.RepositoryPathRefusedException;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A refused repository path is a 400 with a fixed text, also when a layer in between wrapped it.
 */
class RepositoryPathRefusedExceptionHandlerTest {

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ReadingEndpoint())
                                               .setControllerAdvice(new RepositoryPathRefusedExceptionHandler())
                                               .build();

    @Test
    void aRefusedPathIsTheCallersError() throws Exception {
        mvc.perform(get("/direct"))
           .andExpect(status().isBadRequest())
           .andExpect(status().reason("The path is not valid"));
    }

    @Test
    void aWrappedRefusalIsAnsweredTheSame() throws Exception {
        mvc.perform(get("/wrapped"))
           .andExpect(status().isBadRequest())
           .andExpect(status().reason("The path is not valid"));
    }

    @RestController
    static class ReadingEndpoint {

        @GetMapping("/direct")
        String direct() {
            throw new RepositoryPathRefusedException("Path [/../a.txt] leads outside the repository");
        }

        @GetMapping("/wrapped")
        String wrapped() {
            throw new IllegalStateException(new RepositoryPathRefusedException("Path [/../a.txt] leads outside the repository"));
        }
    }
}
