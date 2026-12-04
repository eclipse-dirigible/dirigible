/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.eclipse.dirigible.sdk.db.ConflictException;
import org.eclipse.dirigible.sdk.db.ValidationException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * A gate's rejection is recognised through whatever Flowable wrapped it in, so the completing user
 * is told why the transition was refused (issue #7014), in the refusal body (dirigible #8856).
 */
class ClientValidationFailureTest {

    /** A client subclass of the SDK exception - the shape hand-written domain logic may raise. */
    private static final class DocumentRejected extends ValidationException {

        private static final long serialVersionUID = 1L;

        DocumentRejected(String message) {
            super(message);
        }
    }

    @Test
    void theAuthoredMessageIsReadThroughFlowablesWrapping() {
        Throwable failure = new IllegalStateException("command failed",
                new RuntimeException("delegate failed", new ValidationException("There must be line items present")));

        assertEquals("There must be line items present", ClientValidationFailure.of(failure)
                                                                                .orElseThrow()
                                                                                .message());
    }

    @Test
    void aSubclassOfTheSdkExceptionCountsToo() {
        assertEquals("Unbalanced", ClientValidationFailure.of(new RuntimeException(new DocumentRejected("Unbalanced")))
                                                          .orElseThrow()
                                                          .message());
    }

    @Test
    void anOrdinaryFailureIsNotAValidation() {
        assertTrue(ClientValidationFailure.of(new IllegalStateException("no client class loader"))
                                          .isEmpty());
    }

    @Test
    void aBlankRejectionStaysAServerFault() {
        assertTrue(ClientValidationFailure.of(new ValidationException("  "))
                                          .isEmpty());
    }

    @Test
    void aCyclicCauseChainTerminates() {
        RuntimeException outer = new RuntimeException("outer");
        RuntimeException inner = new RuntimeException("inner", outer);
        outer.initCause(inner);

        assertTrue(ClientValidationFailure.of(outer)
                                          .isEmpty());
    }

    @Test
    void aCatalogRefusalIsAnsweredWithItsKeyParametersAndField() {
        ValidationException refusal =
                new ValidationException("Въведете количество.", "shop:shop.checks.quantity", Map.of("min", 1), "Quantity");

        ResponseEntity<Map<String, Object>> answer = ClientValidationFailure.of(new RuntimeException(refusal))
                                                                            .orElseThrow()
                                                                            .answer();

        assertEquals(HttpStatus.BAD_REQUEST, answer.getStatusCode());
        Map<String, Object> body = answer.getBody();
        assertEquals("Bad Request", body.get("error"));
        assertEquals("Въведете количество.", body.get("message"));
        assertEquals("shop:shop.checks.quantity", body.get("messageKey"));
        assertEquals(Map.of("min", 1), body.get("messageParams"));
        assertEquals("Quantity", body.get("field"));
    }

    @Test
    void aConflictIsAnsweredWithAConflict() {
        ResponseEntity<Map<String, Object>> answer = ClientValidationFailure.of(new ConflictException("The invoice is posted."))
                                                                            .orElseThrow()
                                                                            .answer();

        assertEquals(HttpStatus.CONFLICT, answer.getStatusCode());
        assertEquals("The invoice is posted.", answer.getBody()
                                                     .get("message"));
    }
}
