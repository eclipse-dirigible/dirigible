/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package custom.helpdesk;

import java.time.LocalDate;
import java.util.List;

import org.eclipse.dirigible.components.data.store.java.repository.Criteria;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.QueryParam;
import org.eclipse.dirigible.sdk.mcp.Tool;
import org.eclipse.dirigible.sdk.platform.Documentation;
import org.eclipse.dirigible.sdk.security.Roles;

import gen.helpdesk.data.ticket.TicketEntity;
import gen.helpdesk.data.ticket.TicketRepository;

/**
 * The tool [oldest_open_tickets]: the intent names it, this class answers it. Generate scaffolded it
 * once and never rewrites it, so the name and the description an assistant is shown are the ones of
 * the @Tool annotation below.
 */
@Controller
public class OldestOpenTickets {

    /** The status a ticket has once nobody needs to act on it, as the intent's seed numbers it. */
    private static final int CLOSED = 3;

    private static final int MOST = 20;

    private final TicketRepository tickets;

    public OldestOpenTickets(TicketRepository tickets) {
        this.tickets = tickets;
    }

    @Get
    @Roles("SupportAgent")
    @Tool(name = "oldest_open_tickets", value = "The tickets that are still open, the longest waiting first.")
    public Result run(@QueryParam("limit") @Documentation("How many tickets to answer, 20 at most") Integer limit) {
        int count = limit == null || limit < 1 || limit > MOST ? MOST : limit;
        List<Waiting> waiting = tickets.findAll(Criteria.create()
                                                        .ne("Status", CLOSED)
                                                        .orderByAsc("OpenedOn"),
                count, 0)
                                       .stream()
                                       .map(OldestOpenTickets::waiting)
                                       .toList();
        return new Result(waiting);
    }

    private static Waiting waiting(TicketEntity ticket) {
        return new Waiting(ticket.Id, ticket.Subject, ticket.Priority, ticket.OpenedOn, ticket.Customer);
    }

    /** What the tool answers. */
    public record Result(@Documentation("The open tickets, the longest waiting first") List<Waiting> items) {
    }

    /** One open ticket. */
    public record Waiting(@Documentation("The ticket's id, for the ticket tool") Integer id,
            @Documentation("What the customer asked for") String subject, @Documentation("LOW, NORMAL or HIGH") String priority,
            @Documentation("The day the customer asked") LocalDate openedOn,
            @Documentation("The id of the customer who asked") Integer customer) {
    }
}
