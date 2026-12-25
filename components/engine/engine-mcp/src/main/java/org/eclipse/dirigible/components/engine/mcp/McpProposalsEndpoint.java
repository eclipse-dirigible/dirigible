/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import java.util.List;
import java.util.Map;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The proposals of assistants that wait for the signed-in person in the tenant they work in: the
 * list, one proposal as it is reviewed, and the two decisions - confirm and dismiss. It is the only
 * place a proposal is confirmed, it is no part of the MCP endpoints, and a token an assistant holds
 * is not accepted here: every request is the person's own sign-in to the application. Reading a
 * proposal changes nothing; only the two POSTs decide, and a POST from another site is refused
 * before it arrives.
 */
@RestController
class McpProposalsEndpoint {

    static final String PROPOSALS = "/" + BaseEndpoint.PREFIX_ENDPOINT_SECURED + "security/mcp/proposals";

    private final ToolProposer proposer;

    McpProposalsEndpoint(ToolProposer proposer) {
        this.proposer = proposer;
    }

    /**
     * Lists the proposals that wait for the person.
     *
     * @return the proposals, the newest first
     */
    @GetMapping(PROPOSALS)
    List<Map<String, Object>> list() {
        return proposer.waiting();
    }

    /**
     * Reads one proposal as the person reviews it.
     *
     * @param id the proposal
     * @param request the request of the signed-in person
     * @param response the response
     * @return the proposal, or 404 when none of that id waits for the person
     */
    @GetMapping(PROPOSALS + "/{id}")
    ResponseEntity<Map<String, Object>> review(@PathVariable("id") long id, HttpServletRequest request, HttpServletResponse response) {
        return proposer.review(id, request, response)
                       .map(ResponseEntity::ok)
                       .orElseGet(() -> ResponseEntity.notFound()
                                                      .build());
    }

    /**
     * Confirms one proposal: the application makes the change as the person, now.
     *
     * @param id the proposal
     * @param request the request of the signed-in person
     * @param response the response
     * @return what the application's own operation answered - a success ends the proposal, a refusal
     *         leaves it waiting - or 409 when its confirmation was started before and the change may
     *         have been made, or 404 when none of that id waits for the person
     */
    @PostMapping(PROPOSALS + "/{id}/confirm")
    ResponseEntity<String> confirm(@PathVariable("id") long id, HttpServletRequest request, HttpServletResponse response) {
        ToolProposer.Answer answer = proposer.confirm(id, request, response)
                                             .orElse(null);
        if (answer == null) {
            return ResponseEntity.notFound()
                                 .build();
        }
        if (answer.refusal() != null) {
            throw answer.refusal();
        }
        ResponseEntity.BodyBuilder answered = ResponseEntity.status(answer.status());
        if (answer.contentType() != null) {
            answered.header(HttpHeaders.CONTENT_TYPE, answer.contentType());
        }
        return answer.body()
                     .isEmpty() ? answered.build() : answered.body(answer.body());
    }

    /**
     * Dismisses one proposal: it is removed and nothing is changed by that.
     *
     * @param id the proposal
     * @param request the request of the signed-in person
     * @return 204 when nothing was changed; 200 with {@code mayHaveChanged} when its confirmation was
     *         started before, so the change may have been made; 404 when none of that id waits for the
     *         person
     */
    @PostMapping(PROPOSALS + "/{id}/dismiss")
    ResponseEntity<Map<String, Object>> dismiss(@PathVariable("id") long id, HttpServletRequest request) {
        return switch (proposer.dismiss(id, request)) {
            case UNCHANGED -> ResponseEntity.noContent()
                                            .build();
            case STARTED -> ResponseEntity.ok(Map.of("mayHaveChanged", true));
            case NONE -> ResponseEntity.notFound()
                                       .build();
        };
    }
}
