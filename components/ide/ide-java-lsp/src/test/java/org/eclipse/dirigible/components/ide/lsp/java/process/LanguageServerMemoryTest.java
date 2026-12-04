/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.lsp.java.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.OptionalLong;

import org.junit.jupiter.api.Test;

/**
 * A language server's heap comes out of the memory the platform leaves, and a server that does not
 * fit is refused rather than started.
 */
class LanguageServerMemoryTest {

    private static final long MIB = LanguageServerMemory.MIB;

    private static final long GIB = 1024 * MIB;

    @Test
    void aOneGibContainerHasNoRoomForALanguageServer() {
        assertThatThrownBy(() -> LanguageServerMemory.heapForNewServer(GIB, 512 * MIB, 0,
                OptionalLong.empty())).isInstanceOf(LanguageServerCapacityException.class)
                                      .hasMessage(
                                              "Not enough memory for a Java language server: it needs 1024 MiB, the instance has 0 MiB left");
    }

    @Test
    void aConfiguredHeapThatDoesNotFitIsRefusedToo() {
        assertThatThrownBy(
                () -> LanguageServerMemory.heapForNewServer(GIB, 512 * MIB, 0, OptionalLong.of(384 * MIB))).isInstanceOf(
                        LanguageServerCapacityException.class)
                                                                                                           .hasMessageContaining(
                                                                                                                   "it needs 640 MiB");
    }

    @Test
    void theHeapIsWhatIsLeftBesideThePlatformWhenThatIsLessThanTwoGib() {
        long heap = LanguageServerMemory.heapForNewServer(3 * GIB, 1536 * MIB, 0, OptionalLong.empty());

        assertThat(heap).isEqualTo(768 * MIB);
    }

    @Test
    void theHeapIsAtMostTwoGibOnALargeInstance() {
        long heap = LanguageServerMemory.heapForNewServer(16 * GIB, 8 * GIB, 0, OptionalLong.empty());

        assertThat(heap).isEqualTo(2 * GIB);
    }

    @Test
    void theServersAlreadyRunningAreCountedAgainstTheMemoryLeft() {
        long running = LanguageServerMemory.footprint(2 * GIB);

        assertThat(LanguageServerMemory.heapForNewServer(6 * GIB, 3 * GIB, 0, OptionalLong.empty())).isEqualTo(2 * GIB);
        assertThatThrownBy(() -> LanguageServerMemory.heapForNewServer(6 * GIB, 3 * GIB, running, OptionalLong.empty())).isInstanceOf(
                LanguageServerCapacityException.class);
    }

    @Test
    void aConfiguredHeapThatFitsIsTakenAsItIsEvenBelowTheSizedMinimum() {
        long heap = LanguageServerMemory.heapForNewServer(3 * GIB, 1536 * MIB, 0, OptionalLong.of(512 * MIB));

        assertThat(heap).isEqualTo(512 * MIB);
    }

    @Test
    void parsesTheSizesTheJvmAccepts() {
        assertThat(LanguageServerMemory.parseHeap("2g")).hasValue(2 * GIB);
        assertThat(LanguageServerMemory.parseHeap("1536M")).hasValue(1536 * MIB);
        assertThat(LanguageServerMemory.parseHeap(" 524288k ")).hasValue(512 * MIB);
        assertThat(LanguageServerMemory.parseHeap("1073741824")).hasValue(GIB);
    }

    @Test
    void rejectsWhatTheJvmWouldNotStartWith() {
        assertThat(LanguageServerMemory.parseHeap(null)).isEmpty();
        assertThat(LanguageServerMemory.parseHeap("")).isEmpty();
        assertThat(LanguageServerMemory.parseHeap("2gb")).isEmpty();
        assertThat(LanguageServerMemory.parseHeap("-1g")).isEmpty();
        assertThat(LanguageServerMemory.parseHeap("0m")).isEmpty();
        assertThat(LanguageServerMemory.parseHeap("1.5g")).isEmpty();
        assertThat(LanguageServerMemory.parseHeap("999999999999999g")).isEmpty();
    }
}
