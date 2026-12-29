/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.repository.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.repository.api.IEntityInformation;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.repository.api.RepositoryNotFoundException;
import org.eclipse.dirigible.repository.api.RepositoryReadException;
import org.junit.After;
import org.junit.Test;

/**
 * The reindex pass against a shutdown and against files deleted under it (#9872).
 */
public class RepositorySearcherTest {

    private final IRepository repository = mock(IRepository.class);
    private final ExecutorService threads = Executors.newFixedThreadPool(2);
    private RepositorySearcher searcher;

    @After
    public void tearDown() {
        threads.shutdownNow();
        if (searcher != null) {
            searcher.close();
        }
    }

    @Test
    public void closeStopsTheRunningPassAndWaitsForIt() throws Exception {
        CountDownLatch passStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(repository.getAllResourcePaths()).thenReturn(List.of("/project/first_file.txt", "/project/second_file.txt"));
        when(repository.getResource("/project/first_file.txt")).thenAnswer(invocation -> {
            passStarted.countDown();
            release.await();
            return null;
        });
        searcher = new RepositorySearcher(repository);

        Future<?> pass = threads.submit(searcher.new ReindexTask());
        assertTrue(passStarted.await(10, TimeUnit.SECONDS));
        Thread closer = new Thread(searcher::close);
        closer.start();
        while (closer.getState() != Thread.State.BLOCKED && closer.getState() != Thread.State.TERMINATED) {
            Thread.sleep(10);
        }

        assertEquals("close() returned while a reindex pass was still reading the repository", Thread.State.BLOCKED, closer.getState());
        release.countDown();
        closer.join(10_000);
        assertFalse(closer.isAlive());
        pass.get(10, TimeUnit.SECONDS);
        verify(repository, never()).getResource("/project/second_file.txt");
    }

    @Test
    public void aFileDeletedDuringThePassIsSkipped() throws Exception {
        when(repository.getAllResourcePaths()).thenReturn(
                List.of("/project/emptied_file.txt", "/project/removed_file.txt", "/project/not_found_file.txt", "/project/kept_file.txt"));
        IResource emptied = resource();
        // the file was there when its information was read, and gone when its content was
        when(emptied.getContent()).thenReturn(null);
        when(repository.getResource("/project/emptied_file.txt")).thenReturn(emptied);
        IResource removed = resource();
        // gone between the existence check and the read of the file
        when(removed.getContent()).thenThrow(
                new RepositoryReadException("Could not read resource content.", new NoSuchFileException("/project/removed_file.txt")));
        when(repository.getResource("/project/removed_file.txt")).thenReturn(removed);
        IResource notFound = resource();
        when(notFound.getContent()).thenThrow(
                new RepositoryNotFoundException("There is no resource at path '/project/not_found_file.txt'."));
        when(repository.getResource("/project/not_found_file.txt")).thenReturn(notFound);
        IResource kept = resource();
        when(kept.getContent()).thenReturn("O'Brien, the reindex9872 marker".getBytes(StandardCharsets.UTF_8));
        when(repository.getResource("/project/kept_file.txt")).thenReturn(kept);
        searcher = new RepositorySearcher(repository);

        searcher.new ReindexTask().run();

        assertEquals(List.of("/project/kept_file.txt"), searcher.search("reindex9872"));
    }

    private static IResource resource() {
        IEntityInformation information = mock(IEntityInformation.class);
        when(information.getModifiedAt()).thenReturn(new Date());
        IResource resource = mock(IResource.class);
        when(resource.getInformation()).thenReturn(information);
        return resource;
    }
}
