/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
// node --test .github/scripts/
import assert from 'node:assert/strict';
import {test} from 'node:test';
import {bootsApplication, superclassOf} from './changed-its.mjs';

const SOURCES = {
    IntegrationTest: '@SpringBootTest\npublic abstract class IntegrationTest {',
    UserInterfaceIntegrationTest: 'public abstract class UserInterfaceIntegrationTest extends IntegrationTest {',
    SampleProjectsIT: 'abstract class SampleProjectsIT\n        extends UserInterfaceIntegrationTest {',
    SampleShopIT: 'class SampleShopIT extends SampleProjectsIT {',
    PseudoLocaleHarmoniaIT: '@Tag("smoke")\nclass PseudoLocaleHarmoniaIT extends UserInterfaceIntegrationTest {',
    CsvimIT: 'class CsvimIT extends org.eclipse.dirigible.tests.base.IntegrationTest {',
    I18nKeyCoverageIT: 'class I18nKeyCoverageIT {\n    // extends nothing; "class Other extends IntegrationTest" in a comment',
    TemplateLiteralsIT: 'class TemplateLiteralsIT extends AbstractTemplateCheck {',
    AbstractTemplateCheck: 'abstract class AbstractTemplateCheck {',
    LoopIT: 'class LoopIT extends LoopIT {',
};
const sourceOf = name => SOURCES[name] ?? null;

test('a class whose chain reaches IntegrationTest boots the application, through any base and line break', () => {
    for (const name of ['UserInterfaceIntegrationTest', 'SampleShopIT', 'PseudoLocaleHarmoniaIT', 'CsvimIT']) {
        assert.equal(bootsApplication(name, sourceOf), true, name);
    }
});

test('a class extending nothing, or a base outside it, or an unknown class does not', () => {
    for (const name of ['I18nKeyCoverageIT', 'TemplateLiteralsIT', 'JUnitOnlyIT', 'LoopIT']) {
        assert.equal(bootsApplication(name, sourceOf), false, name);
    }
});

test('the superclass is read from the class declaration, generic arguments and a qualified name included', () => {
    assert.equal(superclassOf('class A<T extends B> extends Base<T> {', 'A'), 'Base');
    assert.equal(superclassOf('class A extends x.y.Base {', 'A'), 'Base');
    assert.equal(superclassOf('class A implements Runnable {', 'A'), null);
});

test('a name with pattern characters is taken literally, never as a pattern', () => {
    assert.equal(superclassOf('class AxIT extends IntegrationTest {', 'A.IT'), null);
    assert.equal(superclassOf('class A extends Base {', '(a+)+$'), null);
});
