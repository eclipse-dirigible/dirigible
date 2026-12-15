/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.mcp;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Offers a controller operation to AI assistants as a tool of the application, over the Model
 * Context Protocol endpoint {@code /services/mcp/<project>}, and to the endpoint of every
 * application, {@code /services/mcp}, as {@code <project>__<name>}. An operation without this
 * annotation is neither listed nor callable there.
 *
 * <p>
 * Only an operation that reads is offered: the method also carries
 * {@link org.eclipse.dirigible.sdk.http.Get @Get}. Its path and query parameters are the tool's
 * arguments, and a call answers what the same REST call answers for the signed-in user - the
 * operation's {@link org.eclipse.dirigible.sdk.security.Roles @Roles} and the project's access
 * constraints apply unchanged.
 *
 * <pre>
 * &#64;Get("/open")
 * &#64;Tool("Lists the orders that are not delivered yet, newest first.")
 * public List&lt;Order&gt; open(&#64;QueryParam("customer") String customer) { ... }
 * </pre>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Tool {

    /**
     * What the operation answers and when to call it. The assistant chooses among the application's
     * tools by this text, so it is written for a reader that knows nothing else about the application.
     *
     * @return the description of the tool
     */
    String value();

    /**
     * The name the tool is called by, unique in its project: 1 to 64 characters of letters, digits,
     * {@code _} and {@code -}. Empty stands for {@code <ClassName>_<methodName>}. At the endpoint of
     * every application the name is preceded by the project's and {@code __}, and one that would pass
     * 64 characters is shortened there with a digest that keeps it unique.
     *
     * @return the name of the tool
     */
    String name() default "";

}
