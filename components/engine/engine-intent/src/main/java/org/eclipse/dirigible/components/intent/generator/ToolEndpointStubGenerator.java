/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.ide.template.service.model.JavaLiterals;
import org.eclipse.dirigible.components.intent.LoggedValue;
import org.eclipse.dirigible.components.intent.model.ToolIntent;
import org.eclipse.dirigible.repository.api.IResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Scaffolds the {@code custom/} controller a tool's {@code endpoint:} names (dirigible #9351) when
 * the project does not have it yet.
 *
 * <p>
 * A tool the model cannot express - one that reads several entities, calls another system or
 * computes its answer - is a hand-written controller operation. The intent names it so that
 * everything the application offers to assistants is listed in one place, and this generator hands
 * the developer the file to open: a controller whose one operation carries the tool's name and
 * description and answers an empty, typed result.
 *
 * <p>
 * <b>Generate-once, never overwritten</b> - {@code custom/} is the tier the intent layer does not
 * own, so the class's own annotations are what the application offers from then on: an assistant is
 * shown the name and the description on its {@code @Tool}, never the intent's. A class that exists
 * is therefore compared with the intent and never rewritten: one that no longer declares the tool's
 * name, or declares it with another description than the intent's, is reported as an advisory.
 *
 * <p>
 * <b>Who may call it</b> (dirigible #9805) is the class's too: the {@code @Roles} of the tool's
 * operation is what the tool list and the tool call are held to, and nothing else is. The scaffold
 * carries the intent's {@code roles:}; a class that exists and admits other roles than the intent
 * declares is reported, and so is a tool no role restricts on either side.
 */
@Component
@Order(367)
public class ToolEndpointStubGenerator implements IntentTargetGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(ToolEndpointStubGenerator.class);

    @Override
    public String name() {
        return "tool-endpoint-stub";
    }

    @Override
    public void generate(IntentGenerationContext context) {
        for (ToolIntent tool : context.getModel()
                                      .getTools()) {
            if (tool.getEndpoint() == null) {
                continue;
            }
            String endpoint = tool.getEndpoint()
                                  .trim();
            String fileName = endpoint.replace('.', '/') + ".java";
            // No repository/project to look into (a dry run over an unsaved proposal): nothing can exist,
            // so the stub "is produced" - and the dry-run context then discards the write.
            boolean canLookUp = context.getRepository() != null && context.getProjectRoot() != null;
            IResource existing = canLookUp ? context.getRepository()
                                                    .getResource(context.getProjectRoot() + "/" + fileName)
                    : null;
            if (existing != null && existing.exists()) {
                // preserve the developer's implementation, and say where it no longer is what the intent says
                differences(tool.getName(), tool.getDescription(), tool.getRoles(), endpoint,
                        new String(existing.getContent(), StandardCharsets.UTF_8)).forEach(context::addAdvisory);
                continue;
            }
            context.writeModelFile(fileName, stub(endpoint, tool.getName(), tool.getDescription(), tool.getRoles()));
            if (tool.getRoles() == null) {
                context.addAdvisory(unrestricted(tool.getName(), endpoint));
            }
            LOGGER.info("Scaffolded tool endpoint stub [{}] (implement it - it will not be regenerated)", LoggedValue.of(fileName));
        }
    }

    /**
     * What an existing endpoint class declares differently from the intent: no tool of the intent's
     * name, that tool with another description, or that tool admitting other roles than the intent
     * declares - and a tool no role restricts on either side. A name, a description or a role the class
     * does not write as a string literal cannot be compared and is not reported.
     *
     * @param tool the tool's name in the intent
     * @param description the tool's description in the intent
     * @param roles the roles the intent declares for the tool, {@code null} when it declares none
     * @param endpoint the qualified class name
     * @param source the class's source
     * @return the advisories, empty when the class declares the tool as the intent does
     */
    static List<String> differences(String tool, String description, List<String> roles, String endpoint, String source) {
        Optional<DeclaredTools.Declared> declared = DeclaredTools.read(source)
                                                                 .stream()
                                                                 .filter(candidate -> tool.equals(candidate.name()))
                                                                 .findFirst();
        if (declared.isEmpty()) {
            // the name may be written as a constant, which is not read: only its absence from the source is
            // told
            if (source.contains("\"" + tool + "\"")) {
                return unnamedRolesDifference(tool, roles, endpoint, source);
            }
            return List.of("tool [" + tool + "] names the endpoint [" + endpoint + "], but that class declares no tool of"
                    + " this name - the class is hand-written and never regenerated, so its own @Tool annotation is what the"
                    + " application offers");
        }
        List<String> differences = new ArrayList<>();
        String offered = declared.get()
                                 .description();
        String authored = description == null ? "" : description.strip();
        if (offered != null && !offered.strip()
                                       .equals(authored)) {
            differences.add("tool [" + tool + "] is described in the intent as [" + authored + "], but its endpoint [" + endpoint
                    + "] declares it as [" + offered.strip() + "] - the class is hand-written and never regenerated, and an assistant is"
                    + " shown the description on its @Tool annotation, so change it there");
        }
        rolesDifference(tool, roles, endpoint, declared.get()
                                                       .roles()).ifPresent(differences::add);
        return differences;
    }

    /**
     * The roles difference of a class that keeps the tool's name in a constant: its one tool whose name
     * is not a literal is the intent's, so its roles are compared; with several such tools, which one
     * is meant is unknown and nothing is reported.
     */
    private static List<String> unnamedRolesDifference(String tool, List<String> roles, String endpoint, String source) {
        List<DeclaredTools.Declared> unnamed = DeclaredTools.read(source)
                                                            .stream()
                                                            .filter(candidate -> candidate.name() == null)
                                                            .toList();
        return unnamed.size() != 1 ? List.of()
                : rolesDifference(tool, roles, endpoint, unnamed.get(0)
                                                                .roles()).map(List::of)
                                                                         .orElse(List.of());
    }

    /**
     * What the class's roles say differently from the intent's: other roles than the declared ones, or
     * none where the intent declares none either. Roles the class does not write as string literals are
     * unknown ({@code null}) and never a difference; a class that restricts a tool the intent declares
     * no roles for is the developer's own decision, and is not reported.
     */
    private static Optional<String> rolesDifference(String tool, List<String> roles, String endpoint, List<String> admitted) {
        if (admitted == null) {
            return Optional.empty();
        }
        if (roles == null) {
            return admitted.isEmpty() ? Optional.of(unrestricted(tool, endpoint)) : Optional.empty();
        }
        Set<String> declared = roles.stream()
                                    .map(String::trim)
                                    .collect(Collectors.toCollection(LinkedHashSet::new));
        if (declared.equals(Set.copyOf(admitted))) {
            return Optional.empty();
        }
        return Optional.of("tool [" + tool + "] declares the roles " + declared + " in the intent, but its endpoint [" + endpoint + "] "
                + (admitted.isEmpty() ? "carries no @Roles that names a role, so no role restricts it"
                        : "admits " + new LinkedHashSet<>(admitted))
                + " - the class is hand-written and never regenerated, and the @Roles of the tool's operation is what decides who is"
                + " offered the tool and may call it, so change it there");
    }

    /** The advisory of a tool no role restricts: none in the intent, none on the class. */
    private static String unrestricted(String tool, String endpoint) {
        return "tool [" + tool + "] declares no roles and its endpoint [" + endpoint
                + "] carries no @Roles that names a role - no role restricts it, so"
                + " every user the project's access constraints let through is offered the tool and may call it; declare `roles:` on"
                + " the tool and put the same @Roles on the operation";
    }

    /**
     * The stub's source: a controller with one read operation offered as the tool.
     *
     * @param endpoint the qualified class name, under {@code custom.}
     * @param tool the tool's name
     * @param description the tool's description
     * @param roles the roles that may call the tool, {@code null} when the intent declares none
     * @return the Java source
     */
    static String stub(String endpoint, String tool, String description, List<String> roles) {
        String packageName = endpoint.substring(0, endpoint.lastIndexOf('.'));
        String className = endpoint.substring(endpoint.lastIndexOf('.') + 1);
        boolean restricted = roles != null && !roles.isEmpty();
        String rolesImport = restricted ? "import org.eclipse.dirigible.sdk.security.Roles;\n" : "";
        String rolesAnnotation = restricted ? "    @Roles({" + roles.stream()
                                                                    .map(role -> "\"" + JavaLiterals.escape(role.trim()) + "\"")
                                                                    .collect(Collectors.joining(", "))
                + "})\n" : "";
        String rolesAdvice = restricted ? "the\n * roles that may call it are the ones of its @Roles - the intent's when it was scaffolded."
                : "and name the\n * roles that may call it with @Roles.";
        return """
                package %s;

                import java.util.List;

                import org.eclipse.dirigible.sdk.http.Controller;
                import org.eclipse.dirigible.sdk.http.Get;
                import org.eclipse.dirigible.sdk.mcp.Tool;
                import org.eclipse.dirigible.sdk.platform.Documentation;
                %s
                /**
                 * The tool [%s] the application offers to assistants - the intent names it, this class answers
                 * it.
                 *
                 * Scaffolded once under custom/ - it is yours: implement the read here, it is never regenerated or
                 * overwritten. Keep it a read: declare its arguments as @QueryParam parameters, describe each
                 * with @Documentation, answer a typed result so the assistant is told its shape, %s
                 */
                @Controller
                public class %s {

                    @Get
                %s    @Tool(name = "%s", value = "%s")
                    public Result run() {
                        return new Result(List.of());
                    }

                    /** What the tool answers. */
                    public record Result(@Documentation("The rows the tool found") List<String> items) {
                    }
                }
                """.formatted(packageName, rolesImport, commentSafe(tool), rolesAdvice, className, rolesAnnotation, tool,
                JavaLiterals.escape(description.strip()));
    }

    /** An authored name as it may stand inside a Java comment: one that cannot close it. */
    private static String commentSafe(String value) {
        return value == null ? "" : value.replace("*/", "* /");
    }
}
