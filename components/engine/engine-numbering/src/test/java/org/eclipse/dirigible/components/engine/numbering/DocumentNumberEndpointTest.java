/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.numbering;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.sql.SQLException;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.numbering.DocumentNumberEndpoint.SetNextRequest;
import org.eclipse.dirigible.components.engine.numbering.DocumentNumberEndpoint.SetShapeRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The Document Numbering settings page's refusals are catalog sentences, and a failed write is a
 * plain 500 that carries no exception text.
 */
class DocumentNumberEndpointTest {

    private final DocumentNumberService service = mock(DocumentNumberService.class);

    private final DocumentNumberEndpoint endpoint = new DocumentNumberEndpoint(service, mock(NumberSeriesDeclarationService.class));

    @Test
    void aRequestWithoutASeriesIsRefusedAboutTheSeries() {
        Refusal refused = assertThrows(Refusal.class, () -> endpoint.setNext(new SetNextRequest(" ", null, 5)));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
        assertEquals("application-core:refusals.numbering.seriesRequired", refused.getMessageKey());
        assertEquals("series", refused.getField());
    }

    @Test
    void aWidthThatLeavesNoRoomForDigitsIsRefused() throws SQLException {
        Refusal refused = assertThrows(Refusal.class, () -> endpoint.setShape(new SetShapeRequest("INV", null, "INV-", 4)));

        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatus());
        assertEquals("application-core:refusals.numbering.sizeTooSmall", refused.getMessageKey());
        assertEquals("size", refused.getField());
        verify(service, never()).setShape(any(), any(), any(), anyInt());
    }

    @Test
    void aWidthAboveTheMaximumIsRefusedWithTheMaximum() {
        Refusal refused = assertThrows(Refusal.class,
                () -> endpoint.setShape(new SetShapeRequest("INV", null, "INV-", DocumentNumberService.MAX_SIZE + 1)));

        assertEquals("application-core:refusals.numbering.sizeTooLarge", refused.getMessageKey());
        assertEquals("The total width may be at most 40.", refused.getMessage());
    }

    @Test
    void aPartitionOfAnUndeclaredSeriesIsRefused() throws SQLException {
        doThrow(new IllegalStateException("not declared")).when(service)
                                                          .setNext(any(), any(), anyLong());

        Refusal refused = assertThrows(Refusal.class, () -> endpoint.setNext(new SetNextRequest("INV", "ACME", 5)));

        assertEquals(HttpStatus.CONFLICT, refused.getStatus());
        assertEquals("application-core:refusals.numbering.seriesNotDeclared", refused.getMessageKey());
        assertEquals("INV", refused.getMessageParams()
                                   .get("series"));
    }

    @Test
    void aFailedWriteIsA500WithoutTheExceptionsText() throws SQLException {
        doThrow(new SQLException("connection reset")).when(service)
                                                     .setNext(any(), any(), anyLong());

        ResponseStatusException failed =
                assertThrows(ResponseStatusException.class, () -> endpoint.setNext(new SetNextRequest("INV", null, 5)));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, failed.getStatusCode());
        assertNull(failed.getReason());
    }
}
