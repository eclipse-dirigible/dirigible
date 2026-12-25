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
 * On an operation that reads - a {@link org.eclipse.dirigible.sdk.http.Get @Get} without a
 * {@link org.eclipse.dirigible.sdk.http.Body @Body} - the path and query parameters are the tool's
 * arguments, and a call answers what the same REST call answers for the signed-in user - the
 * operation's {@link org.eclipse.dirigible.sdk.security.Roles @Roles} and the project's access
 * constraints apply unchanged.
 *
 * <pre>
 * &#64;Get("/open")
 * &#64;Tool("Lists the orders that are not delivered yet, newest first.")
 * public List&lt;Order&gt; open(&#64;QueryParam("customer") String customer) { ... }
 * </pre>
 *
 * <p>
 * On an operation that writes - a {@link org.eclipse.dirigible.sdk.http.Post @Post} or a
 * {@link org.eclipse.dirigible.sdk.http.Put @Put} - the tool <strong>proposes</strong>: a call
 * never runs the operation. The path parameters and the fields of the {@code @Body} are the tool's
 * arguments; the platform keeps them as a proposal, the person reviews it in the application, and
 * only their confirmation there makes the REST call, with the roles they hold at that moment. A
 * proposal that is not confirmed expires. There is no member that turns a proposal into a direct
 * write, and an operation that deletes is never offered.
 *
 * <pre>
 * &#64;Put("/orders/{id}/address")
 * &#64;Tool("Proposes a new delivery address for an order.")
 * public Order readdress(&#64;PathParam("id") long id, &#64;Body Address address) { ... }
 *
 * &#64;Get("/orders/{id}/address/review")
 * public ProposalReview review(&#64;PathParam("id") long id, &#64;QueryParam("city") String city) { ... }
 * </pre>
 *
 * <p>
 * The optional {@code @Get} at the tool's path followed by {@code /review} answers a
 * {@link ProposalReview}: how the proposal reads to the person - the labels of its fields, their
 * current values, the names behind the ids it carries. It is called with the proposal's arguments
 * as path and query parameters, when the proposal is made (an error it answers refuses the
 * proposal) and each time the person opens it.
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

    /**
     * What a person reads where their assistant lists the tool or asks to use it: a few words, such as
     * {@code Find customers}. Empty stands for the tool's name written as words. At the endpoint of
     * every application the title is followed by the project's name.
     *
     * @return the title of the tool
     */
    String title() default "";

}
