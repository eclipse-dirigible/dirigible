/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.internal.repository;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.cms.CmisConstants;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.CmisObject;
import org.eclipse.dirigible.components.engine.cms.CmisObjectNotFoundException;
import org.eclipse.dirigible.components.engine.cms.internal.provider.CmsProviderInternal;
import org.eclipse.dirigible.repository.fs.FileSystemRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The internal store answers a path only in the spelling the file system holds its names in: the
 * access rules are matched against the path as it is written, so a second spelling of a restricted
 * folder must not reach it. The real store on a real folder.
 *
 * <p>
 * A file system that tells {@code Staff} from {@code staff} has no second spelling; there the tests
 * of one are skipped and {@link #onACaseSensitiveFileSystemTwoSpellingsAreTwoFolders()} holds the
 * store to what it did before. Which of the two the folder under test is, is found out by asking
 * it.
 */
class CmisInternalStoredSpellingTest {

    private static final byte[] PHOTO = "photo".getBytes(StandardCharsets.UTF_8);

    private static final String CYRILLIC = Normalizer.normalize("Снимки на Йордан", Normalizer.Form.NFC);

    private static final String CYRILLIC_DECOMPOSED = Normalizer.normalize(CYRILLIC, Normalizer.Form.NFD);

    @TempDir
    Path store;

    private CmisInternalSession session;

    @BeforeEach
    void storeAPhoto() throws IOException {
        session = (CmisInternalSession) new CmsProviderInternal(store.toString(), true).getSession();
        CmisFolder images = folder(folder(session.getRootFolder(), "shop"), "images");
        document(folder(images, "staff"), "x.png", PHOTO);
    }

    @AfterEach
    void close() {
        ((FileSystemRepository) session.getCmisRepository()
                                       .getInternalObject()).close();
    }

    @Test
    void aPathInItsStoredSpellingIsAnswered() throws IOException {
        assertArrayEquals(PHOTO, content("/shop/images/staff/x.png"));
        assertArrayEquals(PHOTO, content("shop/images/staff/x.png"));
        assertArrayEquals(PHOTO, content("//shop//images/staff/x.png"));
        assertEquals("/shop/images/staff", ((CmisFolder) session.getObjectByPath("/shop/images/staff")).getPath());
        assertTrue(session.getRootFolder()
                          .isRootFolder());
    }

    /** Where a canonical path does not give the stored names back, the listings are compared. */
    @Test
    void aSpellingIsComparedWithWhatEachFolderLists() {
        File root = storedFile("/").toFile();

        assertTrue(StoredSpelling.matchesByListing(root, Path.of("shop", "images", "staff", "x.png")));
        assertFalse(StoredSpelling.matchesByListing(root, Path.of("shop", "images", "Staff", "x.png")));
        assertFalse(StoredSpelling.matchesByListing(root, Path.of("Shop", "images", "staff", "x.png")));
        assertFalse(StoredSpelling.matchesByListing(root, Path.of("shop", "images", "staff", "X.png")));
        assertFalse(StoredSpelling.matchesByListing(root, Path.of("shop", "images", "staff", "gone.png")));
    }

    @Test
    void aSecondSpellingOfAFolderOrADocumentIsNotFound() throws IOException {
        assumeTrue(foldsCase(), "the file system tells Staff from staff: there is no second spelling");

        for (String path : List.of("/shop/images/Staff/x.png", "/shop/images/staff/X.png", "/SHOP/images/staff/x.png",
                "/shop/Images/staff/x.png", "/shop/images/Staff", "/Shop")) {
            assertThrows(CmisObjectNotFoundException.class, () -> session.getObjectByPath(path), path);
            assertThrows(CmisObjectNotFoundException.class, () -> session.getObject(path), path);
        }
    }

    @Test
    void aSecondSpellingCanNeitherBeDeletedNorRenamed() throws IOException {
        assumeTrue(foldsCase(), "the file system tells Staff from staff: there is no second spelling");

        assertThrows(CmisObjectNotFoundException.class, () -> session.getObjectByPath("/shop/Images/staff")
                                                                     .delete());
        assertThrows(CmisObjectNotFoundException.class, () -> session.getObjectByPath("/shop/images/Staff/x.png")
                                                                     .rename("y.png"));

        assertArrayEquals(PHOTO, content("/shop/images/staff/x.png"));
    }

    @Test
    void aNameTakenInAnotherSpellingIsNotWrittenInto() throws IOException {
        assumeTrue(foldsCase(), "the file system tells Staff from staff: the second name is free");
        CmisFolder images = (CmisFolder) session.getObjectByPath("/shop/images");
        CmisFolder staff = (CmisFolder) session.getObjectByPath("/shop/images/staff");

        assertEquals(409, assertThrows(Refusal.class, () -> document(staff, "X.png", "other".getBytes(StandardCharsets.UTF_8))).getStatus()
                                                                                                                               .value());
        assertEquals(409, assertThrows(Refusal.class, () -> folder(images, "Staff")).getStatus()
                                                                                    .value());

        assertArrayEquals(PHOTO, content("/shop/images/staff/x.png"));
        assertEquals(List.of("staff"), names(images));
    }

    /**
     * The file system would leave the folder where it is, while its access rules went with the new
     * name.
     */
    @Test
    void aRenameToAnotherSpellingOfATakenNameIsRefused() throws IOException {
        assumeTrue(foldsCase(), "the file system tells Staff from staff: the second name is free");
        folder((CmisFolder) session.getObjectByPath("/shop/images"), "office");

        for (String folder : List.of("staff", "office")) {
            CmisObject renamed = session.getObjectByPath("/shop/images/" + folder);
            assertEquals(409, assertThrows(Refusal.class, () -> renamed.rename("Staff")).getStatus()
                                                                                        .value());
        }
        CmisObject photo = session.getObjectByPath("/shop/images/staff/x.png");
        assertEquals(409, assertThrows(Refusal.class, () -> photo.rename("X.png")).getStatus()
                                                                                  .value());

        assertArrayEquals(PHOTO, content("/shop/images/staff/x.png"));
        assertEquals(List.of("office", "staff"), names((CmisFolder) session.getObjectByPath("/shop/images")));
    }

    @Test
    void aRenameToAFreeNameMovesTheFolder() throws IOException {
        session.getObjectByPath("/shop/images/staff")
               .rename("team");

        assertArrayEquals(PHOTO, content("/shop/images/team/x.png"));
        assertThrows(CmisObjectNotFoundException.class, () -> session.getObjectByPath("/shop/images/staff/x.png"));
    }

    @Test
    void onACaseSensitiveFileSystemTwoSpellingsAreTwoFolders() throws IOException {
        assumeFalse(foldsCase(), "the file system takes Staff for staff: the two cannot both exist");
        CmisFolder images = (CmisFolder) session.getObjectByPath("/shop/images");
        byte[] other = "other".getBytes(StandardCharsets.UTF_8);

        document(folder(images, "Staff"), "x.png", other);
        document((CmisFolder) session.getObjectByPath("/shop/images/staff"), "X.png", other);

        session.getObjectByPath("/shop/images/staff/x.png")
               .rename("X.PNG");

        assertArrayEquals(other, content("/shop/images/Staff/x.png"));
        assertArrayEquals(other, content("/shop/images/staff/X.png"));
        assertArrayEquals(PHOTO, content("/shop/images/staff/X.PNG"));
    }

    @Test
    void aNameOutsideAsciiIsAnsweredInTheSpellingItIsListedIn() throws IOException {
        CmisFolder shop = (CmisFolder) session.getObjectByPath("/shop");
        document(folder(shop, CYRILLIC), CYRILLIC + ".png", PHOTO);

        String listed = names(shop).stream()
                                   .filter(name -> !"images".equals(name))
                                   .findFirst()
                                   .orElseThrow();
        assertEquals(CYRILLIC, listed);
        assertArrayEquals(PHOTO, content("/shop/" + CYRILLIC + "/" + CYRILLIC + ".png"));
    }

    /**
     * A name the file system holds decomposed - as a file copied in by the operating system's own tools
     * may be - is reached in the spelling the file system gives it back in.
     */
    @Test
    void aNameTheFileSystemHoldsDecomposedIsAnsweredInTheSpellingItIsGivenBackIn() throws IOException {
        Path decomposed = Files.createDirectory(storedFile("/shop").resolve(CYRILLIC_DECOMPOSED));
        Files.write(decomposed.resolve("x.png"), PHOTO);
        String givenBack = decomposed.toFile()
                                     .getCanonicalFile()
                                     .getName();

        assertArrayEquals(PHOTO, content("/shop/" + givenBack + "/x.png"));
    }

    @Test
    void aSecondNormalFormOfANameIsNotFoundWhereTheFileSystemTakesItForTheFirst() throws IOException {
        document(folder((CmisFolder) session.getObjectByPath("/shop"), CYRILLIC), "x.png", PHOTO);
        assumeTrue(Files.exists(storedFile("/shop").resolve(CYRILLIC_DECOMPOSED)),
                "the file system tells the two normal forms of a name apart: there is no second spelling");

        assertThrows(CmisObjectNotFoundException.class, () -> session.getObjectByPath("/shop/" + CYRILLIC_DECOMPOSED + "/x.png"));
        assertArrayEquals(PHOTO, content("/shop/" + CYRILLIC + "/x.png"));
    }

    /**
     * A link an operator placed inside the store keeps working: its target's name is not the path's.
     */
    @Test
    void aFolderReachedThroughASymbolicLinkIsAnsweredUnderTheLinksName(@TempDir Path elsewhere) throws IOException {
        Path target = Files.createDirectory(elsewhere.resolve("Volume-B"));
        Files.write(target.resolve("y.png"), PHOTO);
        try {
            Files.createSymbolicLink(storedFile("/shop").resolve("archive"), target);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "this account may not create a symbolic link: " + e);
        }

        assertArrayEquals(PHOTO, content("/shop/archive/y.png"));
        if (foldsCase()) {
            assertThrows(CmisObjectNotFoundException.class, () -> session.getObjectByPath("/shop/Archive/y.png"));
            assertThrows(CmisObjectNotFoundException.class, () -> session.getObjectByPath("/shop/archive/Y.png"));
        }
    }

    @Test
    void aMissingPathIsNotFoundAsBefore() {
        assertThrows(CmisObjectNotFoundException.class, () -> session.getObjectByPath("/shop/images/staff/gone.png"));
        assertFalse(Files.exists(storedFile("/shop/images/staff/gone.png")));
    }

    /** Whether the file system under test takes a name in another case for the same name. */
    private boolean foldsCase() {
        return Files.exists(storedFile("/SHOP"));
    }

    private Path storedFile(String path) {
        return Path.of(((FileSystemRepository) session.getCmisRepository()
                                                      .getInternalObject()).getInternalResourcePath(path));
    }

    private byte[] content(String path) throws IOException {
        try (InputStream content = ((CmisDocument) session.getObjectByPath(path)).getContentStream()
                                                                                 .getInputStream()) {
            return content.readAllBytes();
        }
    }

    private static List<String> names(CmisFolder folder) throws IOException {
        Stream<? extends CmisObject> children = folder.getChildren()
                                                      .stream();
        return children.map(CmisObject::getName)
                       .sorted()
                       .toList();
    }

    private static CmisFolder folder(CmisFolder parent, String name) throws IOException {
        return parent.createFolder(Map.of(CmisConstants.NAME, name));
    }

    private CmisDocument document(CmisFolder parent, String name, byte[] bytes) throws IOException {
        return parent.createDocument(Map.of(CmisConstants.NAME, name), session.getObjectFactory()
                                                                              .createContentStream(name, bytes.length, "image/png",
                                                                                      new ByteArrayInputStream(bytes)));
    }
}
