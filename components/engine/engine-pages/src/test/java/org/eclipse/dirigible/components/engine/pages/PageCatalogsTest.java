/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.engine.pages.template.RenderContext;
import org.eclipse.dirigible.components.registry.accessor.RegistryAccessor;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IEntityInformation;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PageCatalogsTest {

    private final IRepository repository = mock(IRepository.class);

    private final ICollection locale = mock(ICollection.class);

    private final Map<String, IResource> files = new LinkedHashMap<>();

    private PageCatalogs catalogs;

    @BeforeEach
    void createCatalogs() {
        ICollection none = mock(ICollection.class);
        when(none.exists()).thenReturn(false);
        when(repository.getCollection(anyString())).thenReturn(none);
        ICollection i18n = mock(ICollection.class);
        when(i18n.exists()).thenReturn(true);
        when(i18n.getCollectionsNames()).thenReturn(List.of("en-US", "bg-BG"));
        when(i18n.getCollection("bg-BG")).thenReturn(locale);
        ICollection english = mock(ICollection.class);
        when(english.getResourcesNames()).thenReturn(List.of());
        when(i18n.getCollection("en-US")).thenReturn(english);
        when(repository.getCollection(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/shop/i18n")).thenReturn(i18n);
        when(locale.getResourcesNames()).thenAnswer(invocation -> new ArrayList<>(files.keySet()));
        RegistryAccessor registry = mock(RegistryAccessor.class);
        when(registry.getRepository()).thenReturn(repository);
        catalogs = new PageCatalogs(registry);
    }

    private IResource file(String name, String content, long modified) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        IEntityInformation information = mock(IEntityInformation.class);
        when(information.getModifiedAt()).thenReturn(new Date(modified));
        when(information.getSize()).thenReturn((long) bytes.length);
        IResource resource = mock(IResource.class);
        when(resource.getName()).thenReturn(name);
        when(resource.getPath()).thenReturn("/registry/public/shop/i18n/bg-BG/" + name);
        when(resource.getContent()).thenReturn(bytes);
        when(resource.getInformation()).thenReturn(information);
        when(locale.getResource(name)).thenReturn(resource);
        files.put(name, resource);
        return resource;
    }

    private String text(String language, String key, String fallback, Map<String, Object> parameters) {
        RenderContext.Messages messages = catalogs.messages(language);
        return messages.text(key, fallback, parameters);
    }

    @Test
    void aTextIsReadFromTheCatalogOfThePageLanguageElseItsDefault() {
        file("shop.json", "{\"nav\":{\"products\":\"Продукти\"}}", 1);

        assertEquals("Продукти", text("bg-BG", "shop:nav.products", "Products", Map.of()));
        assertEquals("Продукти", text("bg", "shop:nav.products", "Products", Map.of()));
        assertEquals("Cart", text("bg-BG", "shop:nav.cart", "Cart", Map.of()));
        assertEquals("Products", text("de", "shop:nav.products", "Products", Map.of()));
        assertEquals("Products", text("bg-BG", "other:nav.products", "Products", Map.of()));
    }

    @Test
    void theValuesOfATextAreFilledInAfterItIsTranslated() {
        file("shop.json", "{\"left\":\"Остават само {count}\"}", 1);

        assertEquals("Остават само 3", text("bg-BG", "shop:left", "Only {count} left", Map.of("count", 3)));
        assertEquals("Only 3 left", text("en", "shop:left", "Only {count} left", Map.of("count", 3)));
    }

    @Test
    void theFormOfATextFollowsItsCount() {
        file("shop.json", "{\"items_one\":\"{count} продукт\",\"items_other\":\"{count} продукта\"}", 1);

        assertEquals("1 продукт", text("bg-BG", "shop:items", "{count} items", Map.of("count", 1)));
        assertEquals("5 продукта", text("bg-BG", "shop:items", "{count} items", Map.of("count", 5)));
    }

    @Test
    void theFilesOfALocaleAreMergedInNameOrderAndALaterOneWins() {
        file("shop.json", "{\"title\":\"от shop\",\"only\":\"само тук\"}", 1);
        file("a-base.json", "{\"title\":\"от base\",\"base\":\"основа\"}", 1);
        file("notes.txt", "not a catalog", 1);

        assertEquals("от shop", text("bg-BG", "shop:title", "x", Map.of()));
        assertEquals("основа", text("bg-BG", "shop:base", "x", Map.of()));
        assertEquals("само тук", text("bg-BG", "shop:only", "x", Map.of()));
    }

    @Test
    void theFilesAreParsedOnceAndAgainOnlyWhenOneChanged() {
        IResource original = file("shop.json", "{\"title\":\"първо\"}", 1);

        assertEquals("първо", text("bg-BG", "shop:title", "x", Map.of()));
        assertEquals("първо", text("bg-BG", "shop:title", "x", Map.of()));
        verify(original, times(1)).getContent();

        IResource changed = file("shop.json", "{\"title\":\"второ\"}", 2);
        assertEquals("второ", text("bg-BG", "shop:title", "x", Map.of()));
        assertEquals("второ", text("bg-BG", "shop:title", "x", Map.of()));
        verify(changed, times(1)).getContent();
    }

    @Test
    void oneRenderChecksTheFilesOnceHoweverManyTextsItReads() {
        IResource resource = file("shop.json", "{\"a\":\"А\",\"b\":\"Б\"}", 1);
        RenderContext.Messages messages = catalogs.messages("bg-BG");

        assertEquals("А", messages.text("shop:a", "x", Map.of()));
        assertEquals("Б", messages.text("shop:b", "x", Map.of()));
        assertEquals("А", messages.text("shop:a", "x", Map.of()));

        verify(resource, times(1)).getInformation();
    }

    @Test
    void aFileThatIsNotJsonCostsItsOwnTextsOnly() {
        file("broken.json", "{ not json", 1);
        file("shop.json", "{\"title\":\"Магазин\"}", 1);

        assertEquals("Магазин", text("bg-BG", "shop:title", "Shop", Map.of()));
        assertEquals("Fallback", text("bg-BG", "shop:other", "Fallback", Map.of()));
    }

    @Test
    void clearingForgetsWhatWasParsed() {
        IResource resource = file("shop.json", "{\"title\":\"Магазин\"}", 1);
        assertEquals("Магазин", text("bg-BG", "shop:title", "Shop", Map.of()));

        catalogs.clear();

        assertEquals("Магазин", text("bg-BG", "shop:title", "Shop", Map.of()));
        verify(resource, times(2)).getContent();
    }
}
