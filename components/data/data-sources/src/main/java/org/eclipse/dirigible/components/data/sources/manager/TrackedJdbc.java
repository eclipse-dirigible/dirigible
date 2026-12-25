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
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;

/**
 * Reports what a borrower does with a connection, its metadata, its statements and their results to
 * the {@link ConnectionActivity} of the connection. Every call and every failure passes through
 * unchanged.
 * <p>
 * A result counts when the cursor moves, not when a cell is read: the getters run once per cell,
 * and reading a result to its end moves the cursor once per row anyway.
 */
final class TrackedJdbc implements InvocationHandler {

    private final Object target;
    /** What the target was obtained from, as its borrower knows it; null when that is not tracked. */
    private final Object origin;
    private final ConnectionActivity activity;

    private TrackedJdbc(Object target, Object origin, ConnectionActivity activity) {
        this.target = target;
        this.origin = origin;
        this.activity = activity;
    }

    static Connection track(Connection connection, ConnectionActivity activity) {
        return (Connection) proxy(Connection.class, connection, null, activity);
    }

    private static Object proxy(Class<?> type, Object target, Object origin, ConnectionActivity activity) {
        return Proxy.newProxyInstance(TrackedJdbc.class.getClassLoader(), new Class<?>[] {type}, new TrackedJdbc(target, origin, activity));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            return switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> call(method, args);
            };
        }
        Object result = isUse(method.getName()) ? activity.track(() -> call(method, args)) : call(method, args);
        return result == null ? null : tracked(proxy, method, args, result);
    }

    private boolean isUse(String method) {
        if (target instanceof ResultSet) {
            return switch (method) {
                case "next", "previous", "first", "last", "absolute", "relative", "beforeFirst", "afterLast", "insertRow", "updateRow", "deleteRow", "refreshRow" -> true;
                default -> false;
            };
        }
        if (target instanceof Statement) {
            return method.startsWith("execute") || method.equals("getMoreResults");
        }
        // asking a connection for its state is not a use of it
        return target instanceof DatabaseMetaData || !(method.startsWith("is") || method.startsWith("get"));
    }

    private Object tracked(Object proxy, Method method, Object[] args, Object result) {
        Class<?> type = method.getReturnType();
        if (type == Connection.class || type == Statement.class && target instanceof ResultSet) {
            // what the borrower goes on with from here is tracked too
            return origin == null ? result : origin;
        }
        if (type == ResultSet.class) {
            return proxy(type, result, target instanceof Statement ? proxy : null, activity);
        }
        if (type == DatabaseMetaData.class || Statement.class.isAssignableFrom(type)) {
            return proxy(type, result, proxy, activity);
        }
        if (result instanceof ResultSet && method.getName()
                                                 .equals("getObject")
                && args.length == 1) {
            // a cursor returned as a value; it has a statement of its own
            return proxy(ResultSet.class, result, null, activity);
        }
        return result;
    }

    private Object call(Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
