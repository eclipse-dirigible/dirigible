/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.problems.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.dirigible.components.problems.domain.Problem;
import org.eclipse.dirigible.components.problems.domain.Problems;
import org.eclipse.dirigible.components.problems.repository.ProblemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * The search of the Problems view (#9386): an empty condition lists everything, a text is matched
 * as contained, ignoring case and taken literally, and the total counts the matches.
 */
@ExtendWith(MockitoExtension.class)
class ProblemServiceTest {

    @Mock
    private ProblemRepository problemRepository;

    @InjectMocks
    private ProblemService problemService;

    private final Problem compilation =
            new Problem("/hello/hello/Hello.java", "java", "22", "16", "cannot find symbol", null, "Compilation", null, null, null);
    private final Problem discount =
            new Problem("/shop/shop/Order.java", "java", "8", "3", "100% discount", null, "Compilation", null, null, null);

    @BeforeEach
    void setUp() {
        when(problemRepository.findAll()).thenReturn(List.of(compilation, discount));
    }

    @Test
    void anEmptyConditionListsEveryProblem() {
        Problems problems = problemService.fetchProblemsBatch("", 10);

        assertEquals(List.of(compilation, discount), problems.getResult());
        assertEquals(2, problems.getSelectedRows());
        assertEquals(2, problems.getTotalRows());
    }

    @Test
    void aPartOfALocationOrCauseMatchesIgnoringCase() {
        assertEquals(List.of(compilation), problemService.fetchProblemsBatch("HELLO", 10)
                                                         .getResult());
        assertEquals(List.of(compilation), problemService.fetchProblemsBatch("find sym", 10)
                                                         .getResult());
    }

    @Test
    void anotherTextEmptiesTheListAndTheCount() {
        Problems problems = problemService.fetchProblemsBatch("nothing like it", 10);

        assertEquals(List.of(), problems.getResult());
        assertEquals(0, problems.getTotalRows());
    }

    @Test
    void wildcardsAreTakenLiterally() {
        assertEquals(List.of(discount), problemService.fetchProblemsBatch("%", 10)
                                                      .getResult());
        assertEquals(List.of(), problemService.fetchProblemsBatch("_", 10)
                                              .getResult());
    }

    @Test
    void theLimitCutsTheListButNotTheTotal() {
        Problems problems = problemService.fetchProblemsBatch("java", 1);

        assertEquals(List.of(compilation), problems.getResult());
        assertEquals(1, problems.getSelectedRows());
        assertEquals(2, problems.getTotalRows());
    }
}
