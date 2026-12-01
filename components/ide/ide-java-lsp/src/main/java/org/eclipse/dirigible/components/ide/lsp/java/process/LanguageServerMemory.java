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

import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides the heap of a new JDT.LS process from the memory the instance has. A language server is a
 * second JVM beside the platform's own, so its heap comes out of what the platform leaves: the
 * memory the JVM reports (the container's limit inside a container), less the platform's maximum
 * heap and a reserve for its off-heap memory, less what the language servers already running may
 * take. A server that does not fit is refused - starting it anyway lets the operating system kill
 * the whole instance once both JVMs grow.
 */
final class LanguageServerMemory {

    static final long MIB = 1024L * 1024L;

    /** The largest heap given to a server unless one is configured: enough to index the platform. */
    static final long DEFAULT_MAX_HEAP = 2048 * MIB;

    /**
     * The smallest heap a server is sized to: below it JDT.LS runs out of heap indexing the platform.
     */
    static final long MIN_HEAP = 768 * MIB;

    /** The memory a JDT.LS process takes beside its heap (metaspace, code cache, threads). */
    static final long PROCESS_OVERHEAD = 256 * MIB;

    /** The memory the platform's own JVM takes beside its heap. */
    static final long PLATFORM_OFF_HEAP_RESERVE = 512 * MIB;

    private static final Pattern JVM_SIZE = Pattern.compile("(\\d{1,15})([kmg]?)");

    private LanguageServerMemory() {}

    /**
     * Parses a heap size the way {@code -Xmx} reads it: a number of bytes, or of kilobytes, megabytes
     * or gigabytes with a {@code k}, {@code m} or {@code g} suffix.
     *
     * @param value the configured value
     * @return the size in bytes, empty when the value is blank or not a size the JVM accepts
     */
    static OptionalLong parseHeap(String value) {
        if (value == null) {
            return OptionalLong.empty();
        }
        Matcher matcher = JVM_SIZE.matcher(value.trim()
                                                .toLowerCase(Locale.ROOT));
        if (!matcher.matches()) {
            return OptionalLong.empty();
        }
        long unit = switch (matcher.group(2)) {
            case "k" -> 1024L;
            case "m" -> MIB;
            case "g" -> 1024L * MIB;
            default -> 1L;
        };
        try {
            long size = Math.multiplyExact(Long.parseLong(matcher.group(1)), unit);
            return size == 0 ? OptionalLong.empty() : OptionalLong.of(size);
        } catch (NumberFormatException | ArithmeticException tooLarge) {
            return OptionalLong.empty();
        }
    }

    /**
     * The heap of a new server.
     *
     * @param totalMemory the memory the instance has, as the JVM reports it
     * @param platformMaxHeap the platform JVM's maximum heap
     * @param runningServers what the language servers already running may take, heap and overhead
     * @param configuredHeap the heap an operator configured, empty to size it from the memory left
     * @return the heap in bytes, a whole number of megabytes
     * @throws LanguageServerCapacityException when the server does not fit into the memory left
     */
    static long heapForNewServer(long totalMemory, long platformMaxHeap, long runningServers, OptionalLong configuredHeap) {
        long left = totalMemory - platformMaxHeap - PLATFORM_OFF_HEAP_RESERVE - runningServers;
        long needed = (configuredHeap.isPresent() ? configuredHeap.getAsLong() : MIN_HEAP) + PROCESS_OVERHEAD;
        if (left < needed) {
            throw new LanguageServerCapacityException("Not enough memory for a Java language server: it needs " + needed / MIB
                    + " MiB, the instance has " + Math.max(0, left) / MIB + " MiB left");
        }
        long heap = configuredHeap.isPresent() ? configuredHeap.getAsLong() : Math.min(DEFAULT_MAX_HEAP, left - PROCESS_OVERHEAD);
        return Math.max(MIB, heap / MIB * MIB);
    }

    /**
     * What a server with the given heap may take in all.
     *
     * @param heap the server's heap
     * @return the heap and the process overhead
     */
    static long footprint(long heap) {
        return heap + PROCESS_OVERHEAD;
    }
}
