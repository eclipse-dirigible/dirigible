/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.ide.Workbench;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;

/**
 * The Intent Editor's process diagram draws a parallel join the way the BPMN runs it (dirigible
 * #9894): the chain of a non-cancelling {@code timeout} inside a branch is a token beside the
 * branch's own and ends at the end event, and a branch with several ways out enters its join once,
 * through a merge of its own. The process is the one {@code ParallelJoinEngineTest} runs on the
 * engine, so the picture is held to the same answers: three flows into the outer join, two into the
 * nested one, both reminder chains to the end, and the merges {@code forkJoin_review},
 * {@code forkJoin_provision} and {@code innerJoin_ib}.
 *
 * <p>
 * Only a browser can catch this: {@code intent-diagrams.js} is framework-free JavaScript rendering
 * through mxGraph, so every service behind it stays green whatever edges it draws.
 */
public class IntentDiagramParallelJoinIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "intent-diagram-parallel-join-test";
    private static final String INTENT_FILE = "app.intent";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/workspace/" + PROJECT;

    private static final String PROCESS_DIAGRAM =
            "//h4[contains(@class, 'intent-section-title') and contains(text(), 'Process: Approval')]/following-sibling::div[1]";

    /**
     * Every edge of the Approval diagram as {@code source->target}: a step by its name, a join or a
     * branch merge by its cell id.
     */
    private static final String EDGES = """
            const graph = IntentDiagrams.graphsOf(document.getElementById('intent-diagrams'))
                .find(g => g.container.previousSibling && g.container.previousSibling.textContent === 'Process: Approval');
            const name = c => /^(join|merge):/.test(c.id) ? c.id : c.value;
            return Object.values(graph.getModel().cells).filter(c => c.edge)
                .map(e => name(e.source) + '->' + name(e.target)).join('\\n');
            """;

    private static final String INTENT = """
            name: purchasing
            entities:
              - name: RequestStatus
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: PurchaseRequest
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: integer }
                relations:
                  - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: 1 }
            seeds:
              - name: requestStatuses
                entity: RequestStatus
                rows:
                  - { id: 1, name: SUBMITTED }
                  - { id: 2, name: WITHDRAWN }
            processes:
              - name: Approval
                trigger: { onCreate: PurchaseRequest }
                steps:
                  - { name: fork, kind: parallel, args: { branches: [review, provision, inner], next: finish } }
                  - name: review
                    kind: userTask
                    args:
                      assignee: approver
                      timeout: { after: PT1H, then: join }
                      endOn:
                        - { onUpdate: PurchaseRequest, when: "Status == WITHDRAWN", next: join }
                  - { name: provision, kind: serviceTask, args: { delegate: com.example.P, onError: d1, next: join } }
                  - { name: d1, kind: decision, args: { if: "amount > 10", then: d2, else: join } }
                  - { name: d2, kind: decision, args: { if: "amount > 100", then: join, else: join } }
                  - { name: inner, kind: parallel, args: { branches: [ia, ib] } }
                  - { name: ia, kind: userTask, args: { assignee: approver, timeout: { after: PT1H, then: nag } } }
                  - { name: nag, kind: serviceTask, args: { delegate: com.example.N } }
                  - { name: ib, kind: decision, args: { if: "amount > 5", then: ib2, else: join } }
                  - { name: ib2, kind: serviceTask, args: { delegate: com.example.B } }
                  - { name: finish, kind: serviceTask, args: { delegate: com.example.F } }
            """;

    @Autowired
    private IRepository repository;

    @Test
    void aParallelJoinIsDrawnAsTheProcessRunsIt() {
        repository.createResource(PROJECT_PATH + "/" + INTENT_FILE, INTENT.getBytes(StandardCharsets.UTF_8));

        ide.openHomePage();
        Workbench workbench = ide.openWorkbench();
        workbench.openFile(PROJECT, INTENT_FILE);
        browser.findElementInAllFrames(By.cssSelector(".intent-monaco .monaco-editor"), Condition.visible);
        Selenide.$(By.xpath(PROCESS_DIAGRAM))
                .shouldBe(Condition.visible, Duration.ofSeconds(30));

        List<String> edges = Arrays.asList(Selenide.<String>executeJavaScript(EDGES)
                                                   .split("\n"));

        assertEquals(3, into(edges, "join:forkJoin"), "three branches, three edges into the outer join: " + edges);
        assertEquals(2, into(edges, "join:innerJoin"), "two branches, two edges into the nested join: " + edges);
        assertTrue(edges.contains("review->end") && edges.contains("nag->end"), "a reminder chain ends beside its branch: " + edges);
        for (String merge : List.of("forkJoin_review", "forkJoin_provision", "innerJoin_ib")) {
            String join = "join:" + merge.substring(0, merge.indexOf('_'));
            assertTrue(edges.contains("merge:" + merge + "->" + join), "the branch enters " + join + " through [" + merge + "]: " + edges);
        }
    }

    private static long into(List<String> edges, String target) {
        return edges.stream()
                    .filter(edge -> edge.endsWith("->" + target))
                    .count();
    }
}
