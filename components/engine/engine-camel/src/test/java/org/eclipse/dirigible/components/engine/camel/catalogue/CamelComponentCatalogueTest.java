/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.camel.catalogue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.apache.camel.CamelContext;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.service.ServiceHelper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * The component catalogue the integrations editor offers (its "Components" tab) has to be the
 * components this module ships, at the Camel version it ships, with the platform's own components
 * among them: a component picked from a catalogue that is not the runtime's is saved and then fails
 * at start because it is not on the classpath.
 *
 * <p>
 * The catalogue is generated from the classpath of this module, which is the whole Camel classpath
 * of the application (no other module adds a Camel component). After a change of the Camel version
 * or of the components this module depends on, regenerate it with
 * {@code mvn -pl components/engine/engine-camel test -Dtest=CamelComponentCatalogueTest -Dcamel.catalogue.regenerate=true}
 * and commit the two files it rewrites in each of the two folders named below.
 */
class CamelComponentCatalogueTest {

    private static final String REGENERATE_PROPERTY = "camel.catalogue.regenerate";

    private static final String CAMEL_GROUP_ID = "org.apache.camel";

    private static final String COMPONENT_SERVICES = "classpath*:META-INF/services/org/apache/camel/component/*";

    private static final String LICENSE_HEADER = """
            #
            # Copyright (c) 2010-2026 Eclipse Dirigible contributors
            #
            # All rights reserved. This program and the accompanying materials
            # are made available under the terms of the Eclipse Public License v2.0
            # which accompanies this distribution, and is available at
            # http://www.eclipse.org/legal/epl-v20.html
            #
            # SPDX-FileCopyrightText: Eclipse Dirigible contributors
            # SPDX-License-Identifier: EPL-2.0
            #

            """;

    /** The editor's designer folder and the legacy copy of it the editor module depends on. */
    private static final List<Path> CATALOGUE_FOLDERS = List.of(
            Path.of("../../ui/editor-integrations/src/main/resources/META-INF/dirigible/editor-integrations/designer/components"),
            Path.of("../../resources/resources-karavan-libs/src/main/resources/META-INF/dirigible/ide-integrations/designer/components"));

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @BeforeAll
    static void regenerateOnRequest() throws IOException {
        if (Boolean.getBoolean(REGENERATE_PROPERTY)) {
            Map<String, JsonNode> shipped = shippedComponents();
            for (Path folder : CATALOGUE_FOLDERS) {
                write(folder, shipped);
            }
        }
    }

    @Test
    void catalogueIsTheShippedComponents() throws IOException {
        Map<String, JsonNode> shipped = shippedComponents();
        assertTrue(shipped.containsKey("dirigible-java"), "the platform's own components are shipped: " + shipped.keySet());

        for (Path folder : CATALOGUE_FOLDERS) {
            Map<String, JsonNode> offered = offeredComponents(folder);
            assertEquals(shipped.keySet(), offered.keySet(),
                    "the components offered by " + folder + " are not the shipped ones, regenerate it");
            shipped.forEach(
                    (name, descriptor) -> assertEquals(withoutPlatformVersion(descriptor), withoutPlatformVersion(offered.get(name)),
                            "the descriptor of '" + name + "' in " + folder + " is not the shipped one, regenerate it"));
            assertEquals(new ArrayList<>(shipped.keySet()), listedNames(folder),
                    "components.properties of " + folder + " lists other names, regenerate it");
        }
    }

    @Test
    void everyOfferedComponentIsOnTheClasspath() throws IOException {
        try (CamelContext context = new DefaultCamelContext()) {
            for (String name : offeredComponents(CATALOGUE_FOLDERS.get(0)).keySet()) {
                assertNotNull(context.getComponent(name, true, false),
                        "the component '" + name + "' is offered but the runtime cannot load it");
            }
            ServiceHelper.stopService(context);
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    @Test
    void dirigibleJavaOffersItsClassName() throws IOException {
        JsonNode properties = offeredComponents(CATALOGUE_FOLDERS.get(0)).get("dirigible-java")
                                                                         .get("properties");
        assertEquals("path", properties.get("className")
                                       .get("kind")
                                       .asText());
        assertTrue(properties.get("className")
                             .get("required")
                             .asBoolean());
    }

    @Test
    void camelComponentsAreAtTheShippedCamelVersion() throws IOException {
        String camelVersion;
        try (CamelContext context = new DefaultCamelContext()) {
            camelVersion = context.getVersion();
        } catch (Exception e) {
            throw new IOException(e);
        }
        for (JsonNode descriptor : offeredComponents(CATALOGUE_FOLDERS.get(0)).values()) {
            JsonNode component = descriptor.get("component");
            if (CAMEL_GROUP_ID.equals(component.get("groupId")
                                               .asText())) {
                assertEquals(camelVersion, component.get("version")
                                                    .asText(),
                        "the component '" + component.get("name") + "' is not at the shipped Camel version");
            }
        }
    }

    private static Map<String, JsonNode> shippedComponents() throws IOException {
        Map<String, JsonNode> shipped = new TreeMap<>();
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        for (Resource service : resolver.getResources(COMPONENT_SERVICES)) {
            String name = service.getFilename();
            Properties declaration = new Properties();
            try (InputStream in = service.getInputStream()) {
                declaration.load(in);
            }
            String javaType = declaration.getProperty("class");
            String descriptorPath = "META-INF/" + javaType.substring(0, javaType.lastIndexOf('.'))
                                                          .replace('.', '/')
                    + '/' + name + ".json";
            Resource descriptor = resolver.getResource("classpath:" + descriptorPath);
            assertTrue(descriptor.exists(), "no descriptor " + descriptorPath + " for the component '" + name + "'");
            try (InputStream in = descriptor.getInputStream()) {
                JsonNode full = MAPPER.readTree(in);
                ObjectNode entry = MAPPER.createObjectNode();
                entry.set("component", full.get("component"));
                if (full.has("headers")) {
                    entry.set("headers", full.get("headers"));
                }
                entry.set("properties", full.get("properties"));
                shipped.put(name, entry);
            }
        }
        assertFalse(shipped.isEmpty());
        return shipped;
    }

    private static Map<String, JsonNode> offeredComponents(Path folder) throws IOException {
        Map<String, JsonNode> offered = new TreeMap<>();
        for (JsonNode descriptor : MAPPER.readTree(folder.resolve("components.json")
                                                         .toFile())) {
            offered.put(descriptor.get("component")
                                  .get("name")
                                  .asText(),
                    descriptor);
        }
        return offered;
    }

    private static List<String> listedNames(Path folder) throws IOException {
        return Files.readAllLines(folder.resolve("components.properties"))
                    .stream()
                    .filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .toList();
    }

    /** The platform's own components carry the version of the build, which moves with every release. */
    private static JsonNode withoutPlatformVersion(JsonNode descriptor) {
        ObjectNode copy = descriptor.deepCopy();
        if (!CAMEL_GROUP_ID.equals(copy.get("component")
                                       .get("groupId")
                                       .asText())) {
            ((ObjectNode) copy.get("component")).remove("version");
        }
        return copy;
    }

    private static void write(Path folder, Map<String, JsonNode> shipped) throws IOException {
        StringBuilder json = new StringBuilder("[\n");
        json.append(String.join(",\n", shipped.values()
                                              .stream()
                                              .map(JsonNode::toString)
                                              .toList()));
        json.append("\n]\n");
        Files.writeString(folder.resolve("components.json"), json, StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("components.properties"), LICENSE_HEADER + String.join("\n", shipped.keySet()) + "\n",
                StandardCharsets.UTF_8);
    }
}
