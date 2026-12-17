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
 * own, so the class's own annotations are what the application offers from then on. A class that
 * exists but no longer declares the tool's name is reported as an advisory rather than rewritten.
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
                reportIfUndeclared(context, tool, endpoint, existing);
                continue; // preserve the developer's implementation
            }
            context.writeModelFile(fileName, stub(endpoint, tool.getName(), tool.getDescription()));
            LOGGER.info("Scaffolded tool endpoint stub [{}] (implement it - it will not be regenerated)", LoggedValue.of(fileName));
        }
    }

    /** A class the developer owns is never rewritten; one that lost the tool's name is reported. */
    private static void reportIfUndeclared(IntentGenerationContext context, ToolIntent tool, String endpoint, IResource existing) {
        String source = new String(existing.getContent(), StandardCharsets.UTF_8);
        if (!source.contains("\"" + tool.getName() + "\"")) {
            context.addAdvisory("tool [" + tool.getName() + "] names the endpoint [" + endpoint + "], but that class declares no tool of"
                    + " this name - the class is hand-written and never regenerated, so its own @Tool annotation is what the"
                    + " application offers");
        }
    }

    /**
     * The stub's source: a controller with one read operation offered as the tool.
     *
     * @param endpoint the qualified class name, under {@code custom.}
     * @param tool the tool's name
     * @param description the tool's description
     * @return the Java source
     */
    static String stub(String endpoint, String tool, String description) {
        String packageName = endpoint.substring(0, endpoint.lastIndexOf('.'));
        String className = endpoint.substring(endpoint.lastIndexOf('.') + 1);
        return """
                package %s;

                import java.util.List;

                import org.eclipse.dirigible.sdk.http.Controller;
                import org.eclipse.dirigible.sdk.http.Get;
                import org.eclipse.dirigible.sdk.mcp.Tool;
                import org.eclipse.dirigible.sdk.platform.Documentation;

                /**
                 * The tool [%s] the application offers to assistants - the intent names it, this class answers
                 * it.
                 *
                 * Scaffolded once under custom/ - it is yours: implement the read here, it is never regenerated or
                 * overwritten. Keep it a read: declare its arguments as @QueryParam parameters, describe each
                 * with @Documentation, answer a typed result so the assistant is told its shape, and name the
                 * roles that may call it with @Roles.
                 */
                @Controller
                public class %s {

                    @Get
                    @Tool(name = "%s", value = "%s")
                    public Result run() {
                        return new Result(List.of());
                    }

                    /** What the tool answers. */
                    public record Result(@Documentation("The rows the tool found") List<String> items) {
                    }
                }
                """.formatted(packageName, commentSafe(tool), className, tool, JavaLiterals.escape(description.strip()));
    }

    /** An authored name as it may stand inside a Java comment: one that cannot close it. */
    private static String commentSafe(String value) {
        return value == null ? "" : value.replace("*/", "* /");
    }
}
