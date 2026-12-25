# sample-intent-assistant

A small help desk that an AI assistant works with on a person's behalf, through the Model Context
Protocol ([eclipse-dirigible/dirigible#9355](https://github.com/eclipse-dirigible/dirigible/issues/9355),
epic [#9347](https://github.com/eclipse-dirigible/dirigible/issues/9347)). It is the sample of the help
pages [Tools for AI assistants](https://www.dirigible.io/help/develop/assistant-tools) and
[Connecting an AI assistant](https://www.dirigible.io/help/operate/assistants).

This folder is both a project to import and try by hand ("Run it" below) and the fixture of
**`IntentAssistantSampleIT`**, which generates it, publishes it, turns assistant access on and calls
its tools with the protocol's reference client, so the sample cannot silently rot.

## What it shows

- **`app.intent`** - customers and their tickets, seeded with a few rows, a `SupportAgent` role that
  reads them, and a `tools:` list of five tools:
  - `ticket` (`read: Ticket`) - one ticket by its id;
  - `find_tickets` (`search: Ticket`) - tickets narrowed by `Status` or `Customer`, or by a word of
    the subject (`query`); each answered with its `Id`, which `fields:` does not have to name, so
    the assistant can go on to `ticket` with it, and with the name of its status and its customer
    next to their ids;
  - `find_customers` (`search: Customer`) - customers by `City` or a part of the name, to learn the
    id a ticket search needs;
  - `tickets_by_status` (`report: TicketsByStatus`) - how many tickets each status holds;
  - `oldest_open_tickets` (`endpoint: custom.helpdesk.OldestOpenTickets`, `roles: [SupportAgent]`) - answered by
    hand-written Java, for the role the tool names.
- **`tools: false`** on `Customer.email` and `Ticket.internalNote`: they are in the application's
  pages and REST API, and in no tool's answer or schema.
- **`custom/helpdesk/OldestOpenTickets.java`** - a controller with one `@Get` method carrying
  `@Tool` and `@Roles("SupportAgent")`, answering a typed record. Generate scaffolds such a class once
  when it is missing; this one is already written, so Generate keeps it and only checks that its
  `@Tool` says what the intent says and that its `@Roles` are the tool's `roles:`.

## Run it

1. Import the folder into a workspace (or create a project `sample-intent-assistant` and copy the
   files in), open `app.intent` and press **Generate**, then **Publish**.
2. Give a user the role `SupportAgent` (Settings > Users of the application shell,
   `/services/web/application/`).
3. As an owner, an administrator or an operator of the tenant, open Settings > Assistants and turn
   **Assistants may use the applications of this tenant** on. Until then both addresses answer 404.
4. Connect an assistant to `https://<host>/services/mcp/sample-intent-assistant` (this application)
   or `https://<host>/services/mcp` (every application of the tenant, the tools named
   `sample-intent-assistant__<tool>`). With `DIRIGIBLE_MCP_OAUTH_ENABLED=true` the assistant needs
   the address alone: the person signs in with the deployment's login and allows the connection.
5. Ask it "Which tickets have waited longest?" or "What did Northwind Traders ask for?".

Signed in as the `SupportAgent` user, the assistant is offered the five tools; a user without the
role is offered none.
