/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.sources.manager;

import com.zaxxer.hikari.pool.ConnectionActivity;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Statement;

/**
 * Reports every execution of a statement to the activity of its connection, so that the
 * leaked-connection check can tell a long unit of work from a connection nobody returned (#9653).
 */
final class TrackedStatement implements InvocationHandler {

    private final Statement statement;
    private final ConnectionActivity activity;

    private TrackedStatement(Statement statement, ConnectionActivity activity) {
        this.statement = statement;
        this.activity = activity;
    }

    static <S extends Statement> S of(Class<S> type, S statement, ConnectionActivity activity) {
        return type.cast(Proxy.newProxyInstance(TrackedStatement.class.getClassLoader(), new Class<?>[] {type},
                new TrackedStatement(statement, activity)));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        return switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            default -> method.getName()
                             .startsWith("execute") ? activity.track(() -> call(method, args)) : call(method, args);
        };
    }

    private Object call(Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(statement, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
