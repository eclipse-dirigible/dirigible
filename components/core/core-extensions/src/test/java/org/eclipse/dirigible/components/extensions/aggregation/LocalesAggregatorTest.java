/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.extensions.aggregation;

import static org.eclipse.dirigible.components.extensions.aggregation.Modules.json;
import static org.eclipse.dirigible.components.extensions.aggregation.Modules.stub;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.extensions.modules.ExtensionModuleReader;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * The locales and their merged catalogs: {@code common} from the locale's own path, then each
 * registry module's {@code i18n/<locale>/*.json}, filtered by namespace - for the registered
 * locales and for every offered language no registered locale stands for (#8774).
 */
@ExtendWith(MockitoExtension.class)
class LocalesAggregatorTest {

    private static final String POINT = "test-locales";

    private static final String COMMON = "/resources-locale/i18n/en-US/common.json";

    private static final String EN_US = "{'id': 'en-US', 'label': 'English (US)', 'common': '" + COMMON + "'}";

    private static final String LANGUAGES = DirigibleConfig.APPLICATION_LANGUAGES.getKey();

    @Mock
    private ExtensionModuleReader reader;

    @Mock
    private IRepository repository;

    private ICollection root;

    private final ListAppender<ILoggingEvent> log = new ListAppender<>();

    @BeforeEach
    void captureLog() {
        log.start();
        ((Logger) LoggerFactory.getLogger(LocalesAggregator.class)).addAppender(log);
    }

    @AfterEach
    void releaseLog() {
        ((Logger) LoggerFactory.getLogger(LocalesAggregator.class)).detachAppender(log);
    }

    @BeforeEach
    void registry() {
        root = mock(ICollection.class);
        lenient().when(repository.getCollection(IRepositoryStructure.PATH_REGISTRY_PUBLIC))
                 .thenReturn(root);
        lenient().when(root.getCollectionsNames())
                 .thenReturn(List.of("resources-locale", "orders", "untranslated"));
        localeFolders("resources-locale", List.of("en-US"));
        localeFolders("orders", List.of("en-US"));
        localeFolders("untranslated", null);
        catalogs("resources-locale", "en-US", List.of("common.json"));
        catalogs("orders", "en-US", List.of("a.json", "b.json"));
        catalogs("untranslated", "en-US", null);
        catalog(COMMON, "{\"save\": \"Save\"}");
        catalog("/orders/i18n/en-US/a.json", "{\"title\": \"Orders\", \"shared\": \"from a\"}");
        catalog("/orders/i18n/en-US/b.json", "{\"shared\": \"from b\"}");
    }

    @AfterEach
    void languages() {
        Configuration.remove(LANGUAGES);
    }

    @Test
    void merges_the_catalogs_of_every_module_beside_common() {
        stub(reader, POINT, json(EN_US));

        Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), null, null);

        assertEquals(Map.of("en-US", Map.of("common", Map.of("save", "Save"), "orders", Map.of("title", "Orders", "shared", "from b"))),
                result.get("translations"));
    }

    @Test
    void includes_only_the_requested_namespaces() {
        stub(reader, POINT, json(EN_US));

        Map<String, Object> result =
                new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of("en-US"), List.of("other"));

        assertEquals(Map.of("en-US", Map.of("common", Map.of("save", "Save"))), result.get("translations"));
    }

    @Test
    void resolves_a_language_code_to_the_locale_it_starts() {
        stub(reader, POINT, json(EN_US));

        Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of("en"), List.of("other"));

        assertEquals(Map.of("en-US", Map.of("common", Map.of("save", "Save"))), result.get("translations"));
    }

    @Test
    void refuses_a_language_no_locale_stands_for() {
        stub(reader, POINT, json(EN_US));
        LocalesAggregator aggregator = new LocalesAggregator(reader, repository);
        List<String> languages = List.of("en-US", "xx");

        UnknownLocaleException refusal =
                assertThrows(UnknownLocaleException.class, () -> aggregator.aggregate(List.of(POINT), languages, null));
        assertEquals("Language 'xx' is not registered", refusal.getMessage());
    }

    @Test
    void offers_a_configured_language_as_the_locale_of_its_catalogs() {
        Configuration.set(LANGUAGES, "en,bg");
        stub(reader, POINT, json(EN_US));
        localeFolders("orders", List.of("bg-BG", "en-US"));
        localeFolders("resources-locale", List.of("en-US"));
        localeFolders("untranslated", null);
        catalogs("orders", "bg-BG", List.of("a.json"));
        catalogs("resources-locale", "bg-BG", null);
        catalogs("untranslated", "bg-BG", null);
        catalog("/orders/i18n/bg-BG/a.json", "{\"title\": \"Поръчки\"}");

        Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of("bg"), null);

        assertEquals(List.of(Modules.object(EN_US), Map.of("id", "bg-BG", "label", "Български")), result.get("locales"));
        assertEquals(Map.of("bg-BG", Map.of("common", Map.of(), "orders", Map.of("title", "Поръчки"))), result.get("translations"));
    }

    @Test
    void offers_a_language_without_catalogs_under_its_own_code() {
        Configuration.set(LANGUAGES, "en,fr");
        stub(reader, POINT, json(EN_US));
        localeFolders("orders", List.of("en-US"));
        localeFolders("resources-locale", List.of("en-US"));
        localeFolders("untranslated", null);

        Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), null, List.of("other"));

        assertEquals(List.of("en-US", "fr"), Modules.values(locales(result), "id"));
        assertEquals(List.of("English (US)", "Français"), Modules.values(locales(result), "label"));
    }

    @Test
    void keeps_a_registered_locale_of_an_offered_language() {
        Configuration.set(LANGUAGES, "en,bg");
        String bgCommon = "/nav/i18n/bg-BG/common.json";
        stub(reader, POINT, json(EN_US), json("{'id': 'bg-BG', 'label': 'Bulgarian', 'common': '" + bgCommon + "'}"));
        catalogs("resources-locale", "bg-BG", null);
        catalogs("orders", "bg-BG", null);
        catalogs("untranslated", "bg-BG", null);
        catalog(bgCommon, "{\"save\": \"Запази\"}");

        Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of("bg"), null);

        assertEquals(List.of("bg-BG", "en-US"), Modules.values(locales(result), "id"));
        assertEquals(List.of("Bulgarian", "English (US)"), Modules.values(locales(result), "label"));
        assertEquals(Map.of("bg-BG", Map.of("common", Map.of("save", "Запази"))), result.get("translations"));
    }

    /**
     * #9162: each module's folder is chosen by the one rule - a module shipping {@code bg} and one
     * shipping {@code bg-BG} both load under the locale {@code bg-BG}, however the request spells it.
     */
    @Test
    void every_module_serves_the_locale_from_the_folder_the_rule_picks() {
        Configuration.set(LANGUAGES, "en-US,bg_BG");
        stub(reader, POINT, json(EN_US));
        localeFolders("orders", List.of("bg", "en-US"));
        localeFolders("untranslated", List.of("bg-BG"));
        catalogs("orders", "bg", List.of("a.json"));
        catalogs("untranslated", "bg-BG", List.of("u.json"));
        catalog("/orders/i18n/bg/a.json", "{\"title\": \"Поръчки\"}");
        catalog("/untranslated/i18n/bg-BG/u.json", "{\"title\": \"Без превод\"}");
        Map<String, Object> expected = Map.of("bg-BG",
                Map.of("common", Map.of(), "orders", Map.of("title", "Поръчки"), "untranslated", Map.of("title", "Без превод")));

        for (String requested : List.of("bg-BG", "bg_BG", "BG", "bg")) {
            Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of(requested), null);

            assertEquals(expected, result.get("translations"), requested);
            assertEquals(List.of("en-US", "bg-BG"), Modules.values(locales(result), "id"), requested);
        }
    }

    @Test
    void a_module_shipping_both_spellings_serves_the_exact_one() {
        Configuration.set(LANGUAGES, "en,bg-BG");
        stub(reader, POINT, json(EN_US));
        localeFolders("orders", List.of("bg", "bg-BG", "en-US"));
        catalogs("orders", "bg", List.of("a.json"));
        catalogs("orders", "bg-BG", List.of("b.json"));
        catalog("/orders/i18n/bg/a.json", "{\"title\": \"код\"}");
        catalog("/orders/i18n/bg-BG/b.json", "{\"title\": \"локал\"}");

        Map<String, Object> result =
                new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of("bg-BG"), List.of("orders"));

        assertEquals(Map.of("bg-BG", Map.of("common", Map.of(), "orders", Map.of("title", "локал"))), result.get("translations"));
    }

    /**
     * #9462: a fallback language's catalogs narrowed to what the reader's language lacks - a complete
     * namespace answers empty, a partial one only its missing keys, nested or dotted, and a key the
     * reader's language carries in another plural form is not answered.
     */
    @Test
    void answers_only_the_keys_the_missing_in_language_lacks() {
        Configuration.set(LANGUAGES, "bg,en,ro");
        stub(reader, POINT, json(EN_US));
        localeFolders("orders", List.of("bg-BG", "ro-RO"));
        localeFolders("untranslated", List.of("bg-BG", "ro-RO"));
        localeFolders("resources-locale", null);
        catalogs("orders", "bg-BG", List.of("a.json"));
        catalogs("orders", "ro-RO", List.of("a.json"));
        catalogs("untranslated", "bg-BG", List.of("u.json"));
        catalogs("untranslated", "ro-RO", List.of("u.json"));
        catalog("/orders/i18n/bg-BG/a.json",
                "{\"title\": \"Поръчки\", \"rows_one\": \"{{count}} ред\", \"rows_other\": \"{{count}} реда\", \"nav\": {\"back\": \"Назад\", \"next\": \"Напред\"}}");
        catalog("/orders/i18n/ro-RO/a.json", "{\"title\": \"Comenzi\", \"rows_few\": \"{{count}} rânduri\", \"nav.back\": \"Înapoi\"}");
        catalog("/untranslated/i18n/bg-BG/u.json", "{\"title\": \"Без превод\"}");
        catalog("/untranslated/i18n/ro-RO/u.json", "{\"title\": \"Netradus\"}");

        Map<String, Object> result =
                new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of("bg"), List.of("orders", "untranslated"), "ro");

        assertEquals(
                Map.of("bg-BG", Map.of("common", Map.of(), "orders", Map.of("nav", Map.of("next", "Напред")), "untranslated", Map.of())),
                result.get("translations"));
    }

    /** #9462: without missingIn every key is answered, as before. */
    @Test
    void answers_every_key_without_missing_in() {
        stub(reader, POINT, json(EN_US));

        Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of("en-US"), null, null);

        assertEquals(Map.of("en-US", Map.of("common", Map.of("save", "Save"), "orders", Map.of("title", "Orders", "shared", "from b"))),
                result.get("translations"));
    }

    /** #9462: a missingIn language no locale stands for is refused as a requested one is. */
    @Test
    void refuses_a_missing_in_language_no_locale_stands_for() {
        stub(reader, POINT, json(EN_US));
        LocalesAggregator aggregator = new LocalesAggregator(reader, repository);
        List<String> languages = List.of("en-US");

        assertThrows(UnknownLocaleException.class, () -> aggregator.aggregate(List.of(POINT), languages, null, "xx"));
    }

    /**
     * #9459: a catalog that cannot be read - malformed, or JSON but not an object - is left out and
     * logged with its registry path; the module's other files, the other modules and {@code common} are
     * answered as usual.
     */
    @Test
    void an_unreadable_catalog_leaves_the_rest_of_the_answer() {
        stub(reader, POINT, json(EN_US));
        when(root.getCollectionsNames()).thenReturn(List.of("resources-locale", "orders", "broken"));
        localeFolders("broken", List.of("en-US"));
        catalogs("broken", "en-US", List.of("malformed.json", "array.json", "null.json", "good.json"));
        catalog("/broken/i18n/en-US/malformed.json", "{\"title\": \"Broken\",}");
        catalog("/broken/i18n/en-US/array.json", "[]");
        catalog("/broken/i18n/en-US/null.json", "null");
        catalog("/broken/i18n/en-US/good.json", "{\"save\": \"Keep\"}");

        Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of("en-US"), null);

        assertEquals(Map.of("en-US", Map.of("common", Map.of("save", "Save"), "orders", Map.of("title", "Orders", "shared", "from b"),
                "broken", Map.of("save", "Keep"))), result.get("translations"));
        assertEquals(List.of("/broken/i18n/en-US/array.json", "/broken/i18n/en-US/malformed.json", "/broken/i18n/en-US/null.json"),
                errorPaths());
    }

    /**
     * #9459: only {@code *.json} in a locale folder is a catalog - a README or a .DS_Store is not read.
     */
    @Test
    void reads_only_the_json_files_of_a_locale_folder() {
        stub(reader, POINT, json(EN_US));
        catalogs("orders", "en-US", List.of("a.json", "README.md", ".DS_Store", "b.json"));

        Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of("en-US"), null);

        assertEquals(Map.of("en-US", Map.of("common", Map.of("save", "Save"), "orders", Map.of("title", "Orders", "shared", "from b"))),
                result.get("translations"));
        verify(repository, never()).getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/orders/i18n/en-US/README.md");
        verify(repository, never()).getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/orders/i18n/en-US/.DS_Store");
        assertEquals(List.of(), errorPaths());
    }

    /** #9459: a common catalog a locale declares but the registry does not have yields an empty one. */
    @Test
    void a_missing_common_catalog_yields_an_empty_common() {
        String missing = "/nav/i18n/en-US/common.json";
        stub(reader, POINT, json("{'id': 'en-US', 'label': 'English (US)', 'common': '" + missing + "'}"));
        IResource absent = mock(IResource.class);
        when(repository.getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + missing)).thenReturn(absent);

        Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), List.of("en-US"), null);

        assertEquals(Map.of("en-US", Map.of("common", Map.of(), "resources-locale", Map.of("save", "Save"), "orders",
                Map.of("title", "Orders", "shared", "from b"))), result.get("translations"));
        assertEquals(List.of(missing), errorPaths());
    }

    /** The registry paths the ERROR lines name, in the order they were logged, each with its cause. */
    private List<String> errorPaths() {
        return log.list.stream()
                       .filter(event -> event.getLevel() == Level.ERROR)
                       .map(event -> String.valueOf(event.getArgumentArray()[0]))
                       .toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> locales(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("locales");
    }

    @Test
    void merges_two_files_carrying_the_same_top_level_key_and_the_authors_file_wins_a_leaf() {
        stub(reader, POINT, json(EN_US));
        // listed in both orders: the result must not depend on the listing
        for (List<String> listing : List.of(List.of("acc-chrome.json", "acc.model.json"), List.of("acc.model.json", "acc-chrome.json"))) {
            catalogs("orders", "en-US", listing);
            catalog("/orders/i18n/en-US/acc.model.json",
                    "{\"m\": {\"t\": {\"a\": \"generated a\"}, \"defaults\": {\"addChild\": \"Add child\", \"x\": \"gx\"}}}");
            catalog("/orders/i18n/en-US/acc-chrome.json", "{\"m\": {\"defaults\": {\"addChild\": \"Add sub-account\"}}}");

            Map<String, Object> result = new LocalesAggregator(reader, repository).aggregate(List.of(POINT), null, List.of("orders"));

            @SuppressWarnings("unchecked")
            Map<String, Object> orders =
                    (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) result.get("translations")).get("en-US")).get(
                            "orders");
            assertEquals(Map.of("m", Map.of("t", Map.of("a", "generated a"), "defaults", Map.of("addChild", "Add sub-account", "x", "gx"))),
                    orders);
        }
    }

    private void localeFolders(String module, List<String> locales) {
        ICollection folder = mock(ICollection.class);
        lenient().when(root.getCollection(module + "/i18n"))
                 .thenReturn(folder);
        lenient().when(folder.exists())
                 .thenReturn(locales != null);
        lenient().when(folder.getCollectionsNames())
                 .thenReturn(locales);
    }

    private void catalogs(String module, String locale, List<String> names) {
        ICollection folder = mock(ICollection.class);
        lenient().when(root.getCollection(module + "/i18n/" + locale))
                 .thenReturn(folder);
        lenient().when(folder.exists())
                 .thenReturn(names != null);
        lenient().when(folder.getResourcesNames())
                 .thenReturn(names);
    }

    private void catalog(String path, String content) {
        IResource resource = mock(IResource.class);
        lenient().when(repository.getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + path))
                 .thenReturn(resource);
        lenient().when(resource.exists())
                 .thenReturn(true);
        lenient().when(resource.getContent())
                 .thenReturn(content.getBytes(StandardCharsets.UTF_8));
    }
}
