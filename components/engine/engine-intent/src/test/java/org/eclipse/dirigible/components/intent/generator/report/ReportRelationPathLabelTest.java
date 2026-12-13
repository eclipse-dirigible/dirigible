/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.IntentGenerationContext;
import org.eclipse.dirigible.components.intent.generator.TestContexts;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;

/**
 * A dimension path ending in a to-one relation reached through another relation shows the last
 * target's label and still groups by its key (dirigible #9321). It read the intermediate entity's
 * foreign-key column, so a report showed a raw id under a column titled with the path.
 */
class ReportRelationPathLabelTest {

    private static final String YAML = """
            name: journal
            uses:
              - { model: companies }
            entities:
              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: JournalEntry
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Company, kind: manyToOne, to: Company, model: companies, required: true }
                  - { name: Account, kind: manyToOne, to: Account }
              - name: JournalEntryItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: JournalEntry, kind: manyToOne, to: JournalEntry, required: true }
            reports:
              - name: ByCompany
                source: JournalEntryItem
                dimensions: [JournalEntry.Company]
                measures: ["sum(amount)"]
              - name: ByAccount
                source: JournalEntryItem
                dimensions: [JournalEntry.Account]
                measures: ["sum(amount)"]
            """;

    private static final String OWNER_MODEL = """
            {
              "model": {
                "entities": [
                  {
                    "name": "Company",
                    "perspectiveName": "Company",
                    "dataName": "COMPANIES_COMPANY",
                    "properties": [
                      { "name": "Id", "dataName": "COMPANY_ID", "dataType": "INTEGER", "dataPrimaryKey": "true" },
                      { "name": "Name", "dataName": "COMPANY_NAME", "dataType": "VARCHAR" }
                    ]
                  }
                ]
              }
            }
            """;

    private static Map<String, Object> document(int report) {
        IntentModel model = IntentParser.parse(YAML);
        IRepository repository = mock(IRepository.class);
        IResource missing = mock(IResource.class);
        when(missing.exists()).thenReturn(false);
        IResource owner = mock(IResource.class);
        when(owner.exists()).thenReturn(true);
        when(owner.getContent()).thenReturn(OWNER_MODEL.getBytes(StandardCharsets.UTF_8));
        when(repository.getResource(anyString())).thenReturn(missing);
        when(repository.getResource("/users/admin/workspace/companies/companies.model")).thenReturn(owner);
        IntentGenerationContext context = TestContexts.context(model, repository, "/users/admin/workspace/journal", "app");
        return ReportIntentGenerator.buildForTest(context, model.getReports()
                                                                .get(report));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> column(Map<String, Object> document, String alias) {
        return ((List<Map<String, Object>>) document.get("columns")).stream()
                                                                    .filter(column -> alias.equals(column.get("alias")))
                                                                    .findFirst()
                                                                    .orElseThrow(() -> new AssertionError(
                                                                            "no column [" + alias + "] in " + document.get("columns")));
    }

    @Test
    void aCrossModelRelationReachedThroughARelationShowsItsLabelAndGroupsByItsKey() {
        Map<String, Object> document = document(0);
        String query = String.valueOf(document.get("query"));
        assertTrue(query.contains("Company_JournalEntry.\"COMPANY_NAME\" as \"Journal Entry Company\""), query);
        assertTrue(query.contains("INNER JOIN \"COMPANIES_COMPANY\" as Company_JournalEntry ON JournalEntry.\"JOURNAL_ENTRY_COMPANY\" = "
                + "Company_JournalEntry.\"COMPANY_ID\""), query);
        assertTrue(query.indexOf("JournalEntry ON") < query.indexOf("Company_JournalEntry ON"), query);
        assertTrue(query.contains("Company_JournalEntry.\"COMPANY_ID\"") && query.substring(query.indexOf("GROUP BY"))
                                                                                 .contains("Company_JournalEntry.\"COMPANY_ID\""),
                query);
        assertEquals("Company", column(document, "Journal Entry Company").get("label"));
    }

    @Test
    void aSameModelRelationReachedThroughARelationShowsItsLabel() {
        String query = String.valueOf(document(1).get("query"));
        assertTrue(query.contains("Account_JournalEntry.\"ACCOUNT_NAME\" as \"Journal Entry Account\""), query);
        assertTrue(query.substring(query.indexOf("GROUP BY"))
                        .contains("Account_JournalEntry.\"ACCOUNT_ID\""),
                query);
    }

    private static final String YEAR_CLOSE = """
            name: ledger
            entities:
              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, required: true }
                relations:
                  - { name: ClosingAccount, kind: manyToOne, to: Account }
              - name: FiscalYear
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: startDate, type: date }
                  - { name: endDate,   type: date }
              - name: Journal
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                relations:
                  - { name: Year, kind: manyToOne, to: FiscalYear }
              - name: JournalLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal }
                  - { name: credit, type: decimal }
                relations:
                  - { name: Journal, kind: manyToOne, to: Journal, composition: true, required: true }
                  - { name: Account, kind: manyToOne, to: Account }
            reports:
              - name: YearBalance
                kind: balance
                source: JournalLine
                date: Journal.date
                debit: debit
                credit: credit
                dimensions: [Account.id, Account.ClosingAccount]
              - name: ClosingBalance
                kind: balance
                source: JournalLine
                date: Journal.date
                debit: debit
                credit: credit
                dimensions: [Account.ClosingAccount]
            generates:
              - name: closeYear
                from: FiscalYear
                to: Journal
                map: { Year: id, date: endDate }
                items:
                  fromReport: YearBalance
                  parameters: { fromDate: startDate, toDate: endDate }
                  to: JournalLine
                  where:
                    - { field: Account.ClosingAccount, op: ne, value: null }
                  map: { Account: Account.id, debit: closingCredit, credit: closingDebit }
                  counter: { Account: Account.ClosingAccount, debit: closingDebit, credit: closingCredit }
            """;

    /**
     * A generation reading a balance report's rows books a relation path into a to-one relation, so it
     * needs the target's key, not the label the path's alias now shows: the report selects the key
     * under its own alias. A report no generation reads only groups by it.
     */
    @Test
    void aReportAGenerationReadsSelectsTheRelationPathsKey() {
        IntentModel model = IntentParser.parse(YEAR_CLOSE);
        IntentGenerationContext context = TestContexts.context(model);
        String read = String.valueOf(ReportIntentGenerator.buildForTest(context, model.getReports()
                                                                                      .get(0))
                                                          .get("query"));
        assertTrue(read.contains("Account_Account_.\"ACCOUNT_CODE\" as \"Account Closing Account\""), read);
        assertTrue(read.contains("Account_Account_.\"ACCOUNT_ID\" as \"Account Closing Account Id\""), read);
        assertEquals("Account Closing Account Id", ReportIntentGenerator.relationPathKeyAlias(model, model.getReports()
                                                                                                          .get(0),
                "Account.ClosingAccount"));
        assertEquals(null, ReportIntentGenerator.relationPathKeyAlias(model, model.getReports()
                                                                                  .get(0),
                "Account.id"));

        String unread = String.valueOf(ReportIntentGenerator.buildForTest(context, model.getReports()
                                                                                        .get(1))
                                                            .get("query"));
        assertFalse(unread.contains("\"Account Closing Account Id\""), unread);
        assertTrue(unread.substring(unread.indexOf("GROUP BY"))
                         .contains("Account_Account_.\"ACCOUNT_ID\""),
                unread);
    }
}
