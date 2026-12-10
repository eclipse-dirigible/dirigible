/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.core.convert.TypeDescriptor;
import org.springframework.expression.AccessException;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.expression.MethodExecutor;
import org.springframework.expression.MethodResolver;
import org.springframework.expression.ParseException;
import org.springframework.expression.PropertyAccessor;
import org.springframework.expression.TypeConverter;
import org.springframework.expression.TypedValue;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.Assign;
import org.springframework.expression.spel.ast.BeanReference;
import org.springframework.expression.spel.ast.ConstructorReference;
import org.springframework.expression.spel.ast.FunctionReference;
import org.springframework.expression.spel.ast.OpDec;
import org.springframework.expression.spel.ast.OpInc;
import org.springframework.expression.spel.ast.TypeReference;
import org.springframework.expression.spel.ast.VariableReference;
import org.springframework.expression.spel.standard.SpelExpression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.DataBindingMethodResolver;
import org.springframework.expression.spel.support.DataBindingPropertyAccessor;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.expression.spel.support.StandardTypeConverter;

/**
 * The expressions of a page file: Spring's expression language, narrowed to reading.
 *
 * <p>
 * An expression reads the page's data and calls the helpers, and that is all. It cannot name a
 * type, construct an object, reach a bean, assign, or call a static method; the first four are
 * refused when the page file is compiled, so a page that tries fails as a whole instead of at the
 * line that happens to run.
 *
 * <p>
 * A bare name is looked up in the {@link Scope} the expression runs in, and only there: a name
 * nobody declared is an error, never an empty text. That is the reason the language's own
 * {@code #variable} form is refused too - an unknown variable reads as nothing without complaint.
 *
 * <p>
 * The evaluation context is shared by every render and never changed. It is replaced as a whole by
 * {@link #reset()}, because it remembers how it read the classes of the page data, and those
 * classes are replaced whenever the application's code is rebuilt.
 */
final class PageExpressions {

    /** The two variables the language itself binds, inside a selection or a projection. */
    private static final Set<String> BUILT_IN_VARIABLES = Set.of("#this", "#root");

    private final SpelExpressionParser parser = new SpelExpressionParser();

    private final PageFunctions functions;

    private volatile EvaluationContext context;

    /**
     * Creates the expressions.
     *
     * @param functions the helpers an expression may call by a bare name
     */
    PageExpressions(PageFunctions functions) {
        this.functions = functions;
        this.context = newContext();
    }

    /**
     * Parses an expression.
     *
     * @param source the expression as written
     * @return the parsed expression
     * @throws IllegalArgumentException when the expression cannot be parsed, or uses a construct a page
     *         file may not use
     */
    Expression parse(String source) {
        SpelExpression expression;
        try {
            expression = parser.parseRaw(source);
        } catch (ParseException e) {
            throw new IllegalArgumentException(e.getSimpleMessage(), e);
        }
        refuseForbidden(expression.getAST());
        return expression;
    }

    /**
     * Evaluates an expression.
     *
     * @param expression the parsed expression
     * @param scope the names it can read
     * @return its value, may be {@code null}
     */
    Object evaluate(Expression expression, Scope scope) {
        return expression.getValue(context, scope);
    }

    /** Forgets how the classes of the page data were read. */
    void reset() {
        context = newContext();
    }

    private EvaluationContext newContext() {
        return SimpleEvaluationContext.forPropertyAccessors(new ScopeAccessor(), new MapKeyAccessor(),
                DataBindingPropertyAccessor.forReadOnlyAccess())
                                      .withMethodResolvers(new HelperResolver(functions),
                                              DataBindingMethodResolver.forInstanceMethodInvocation())
                                      .withTypeConverter(new TruthyTypeConverter())
                                      .withAssignmentDisabled()
                                      .build();
    }

    private static void refuseForbidden(SpelNode node) {
        String construct = switch (node) {
            case TypeReference type -> "a type reference";
            case ConstructorReference constructor -> "a constructor call";
            case BeanReference bean -> "a bean reference";
            case FunctionReference function -> "a # function";
            case Assign assign -> "an assignment";
            case OpInc increment -> "an increment";
            case OpDec decrement -> "a decrement";
            case VariableReference variable when !BUILT_IN_VARIABLES.contains(variable.toStringAST()) -> "a # variable";
            default -> null;
        };
        if (construct != null) {
            throw new IllegalArgumentException("a page file may not use " + construct + " [" + node.toStringAST() + "]");
        }
        for (int index = 0; index < node.getChildCount(); index++) {
            refuseForbidden(node.getChild(index));
        }
    }

    /** Resolves a bare name against the {@link Scope} an expression runs in. */
    private static final class ScopeAccessor implements PropertyAccessor {

        @Override
        public Class<?>[] getSpecificTargetClasses() {
            return new Class<?>[] {Scope.class};
        }

        @Override
        public boolean canRead(EvaluationContext context, Object target, String name) {
            return target instanceof Scope scope && scope.has(name);
        }

        // Called without canRead once the language has remembered this accessor for a name, so it
        // refuses by itself: the same expression runs in scopes that do not all declare the name.
        @Override
        public TypedValue read(EvaluationContext context, Object target, String name) throws AccessException {
            if (target instanceof Scope scope && scope.has(name)) {
                return new TypedValue(scope.get(name));
            }
            throw new AccessException("The name [" + name + "] is not declared here");
        }

        @Override
        public boolean canWrite(EvaluationContext context, Object target, String name) {
            return false;
        }

        @Override
        public void write(EvaluationContext context, Object target, String name, Object value) throws AccessException {
            throw new AccessException("A page file cannot assign");
        }
    }

    /**
     * Reads {@code map.key}. A key the map does not hold is an error, like an unknown property of an
     * object; {@code map['key']} is the form that answers nothing for it.
     */
    private static final class MapKeyAccessor implements PropertyAccessor {

        @Override
        public Class<?>[] getSpecificTargetClasses() {
            return new Class<?>[] {Map.class};
        }

        @Override
        public boolean canRead(EvaluationContext context, Object target, String name) {
            return target instanceof Map<?, ?> map && map.containsKey(name);
        }

        @Override
        public TypedValue read(EvaluationContext context, Object target, String name) throws AccessException {
            if (target instanceof Map<?, ?> map && map.containsKey(name)) {
                return new TypedValue(map.get(name));
            }
            throw new AccessException("The map holds no key [" + name + "]");
        }

        @Override
        public boolean canWrite(EvaluationContext context, Object target, String name) {
            return false;
        }

        @Override
        public void write(EvaluationContext context, Object target, String name, Object value) throws AccessException {
            throw new AccessException("A page file cannot assign");
        }
    }

    /** Resolves a bare call - a call on the {@link Scope} - to a helper. */
    private static final class HelperResolver implements MethodResolver {

        private final PageFunctions functions;

        private HelperResolver(PageFunctions functions) {
            this.functions = functions;
        }

        @Override
        public MethodExecutor resolve(EvaluationContext context, Object target, String name, List<TypeDescriptor> argumentTypes) {
            if (!(target instanceof Scope) || !functions.has(name)) {
                return null;
            }
            return (evaluationContext, scope, arguments) -> new TypedValue(functions.call(name, ((Scope) scope).context(), arguments));
        }
    }

    /**
     * Applies {@link Truthiness} wherever the language needs a boolean - {@code not}, {@code and},
     * {@code or}, the ternary - and leaves every other conversion to the standard converter.
     */
    private static final class TruthyTypeConverter implements TypeConverter {

        private final TypeConverter standard = new StandardTypeConverter();

        @Override
        public boolean canConvert(TypeDescriptor source, TypeDescriptor target) {
            return isBoolean(target) || standard.canConvert(source, target);
        }

        @Override
        public Object convertValue(Object value, TypeDescriptor source, TypeDescriptor target) {
            return isBoolean(target) ? Boolean.valueOf(Truthiness.of(value)) : standard.convertValue(value, source, target);
        }

        private static boolean isBoolean(TypeDescriptor target) {
            return target.getObjectType() == Boolean.class;
        }
    }
}
