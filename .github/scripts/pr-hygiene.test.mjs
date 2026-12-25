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
import {dependencies, problems, titleIssue, visibleBody} from './pr-hygiene.mjs';

const SENTENCES = 'The import stopped at the first refused record and skipped the identity restart. '
        + 'The restart now runs in a finally block. Verified with CsvimIdentityRestartIT on H2 and PostgreSQL.';

const context = (merged = []) => ({
    repository: 'eclipse-dirigible/dirigible',
    isMerged: async number => merged.includes(number)
});

const check = (pr, merged) => problems({author: 'someone', ...pr}, context(merged));

test('a description that closes the issue of its title passes', async () => {
    assert.deepEqual(await check({title: 'csvim: the identity restart runs after a refusal (#9109)', body: `${SENTENCES}\n\nFixes #9109`}), []);
});

test('the issue may be referred to by its URL, or with Refs', async () => {
    const title = 'csvim: the identity restart runs after a refusal (#9109)';
    assert.deepEqual(await check({title, body: `${SENTENCES}\n\nRefs https://github.com/eclipse-dirigible/dirigible/issues/9109`}), []);
    assert.deepEqual(await check({title, body: `${SENTENCES}\n\nRefs #9109`}), []);
});

test('an empty description is refused (#9418)', async () => {
    const found = await check({title: 'cms s3: an endpoint and path-style setting for S3-compatible stores (#9401)', body: ''});
    assert.equal(found.length, 1);
    assert.match(found[0], /empty/);
});

test('the untouched template is an empty description', async () => {
    const template = '<!-- Please review the following -->\n\n### Cause\n<!-- what was wrong -->\n\n### Change\n\nFixes #\n';
    assert.match((await check({title: 'x: y (#1)', body: template}))[0], /empty/);
});

test('another pull request\'s description is refused (#9423, #9429)', async () => {
    const found = await check({
        title: 'data transfer: a run reports its failed and skipped tables (#9404)',
        body: `${SENTENCES}\n\nFixes #9408`
    });
    assert.equal(found.length, 1);
    assert.match(found[0], /names #9404/);
    assert.match(found[0], /closes #9408 instead/);
});

test('placeholders left unfilled are refused (#9667)', async () => {
    const found = await check({
        title: 'harmonia: generated text inputs keep out of the address autofill (#9624)',
        body: `${SENTENCES}\n\nH2: RESULT_H2\nPostgreSQL: RESULT_PG\n\nFixes #9631`
    });
    assert.equal(found.length, 2);
    assert.match(found[0], /RESULT_H2, RESULT_PG/);
    assert.match(found[1], /names #9624/);
});

test('a reference without a number is a placeholder', async () => {
    const found = await check({title: 'x: something changed', body: `${SENTENCES}\n\nFixes #\n`});
    assert.match(found[0], /without a number/);
});

test('a placeholder quoted as code is not one', async () => {
    assert.deepEqual(await check({title: 'process: the rules (#9741)', body: `${SENTENCES} The body ends with \`Fixes #NNNN\`.\n\nFixes #9741`}), []);
});

test('a title without an issue is accepted', async () => {
    assert.deepEqual(await check({title: 'tests: master CI green again - the leave request forms', body: SENTENCES}), []);
});

test('an unmerged dependency is refused, a merged one passes (#9101, #9421)', async () => {
    const pr = {title: 'camel: the route editor keeps the exception clause (#9408)', body: `${SENTENCES}\n\nDepends-on: #9414\n\nFixes #9408`};
    assert.match((await check(pr))[0], /#9414 is not merged/);
    assert.deepEqual(await check(pr, ['9414']), []);
});

test('a dependency inside the template\'s comment is not one', () => {
    assert.deepEqual(dependencies('<!-- Depends-on: #NNNN -->\ntext'), []);
    assert.deepEqual(dependencies('Depends-on: #12, #13'), ['12', '13']);
});

test('automated pull requests are not checked', async () => {
    assert.deepEqual(await problems({title: 'Bump x from 1 to 2', body: '', author: 'dependabot[bot]'}, context()), []);
    assert.deepEqual(await problems({title: 'version set to 15.60.0 for release', body: '', author: 'someone'}, context()), []);
});

test('helpers', () => {
    assert.equal(titleIssue('a: b (#12)'), '12');
    assert.equal(titleIssue('a: b (#12) and more'), null);
    assert.equal(visibleBody('<!-- a -->b<!-- c\nd -->'), 'b');
    assert.equal(visibleBody('a<!-<!-- x -->- y -->b'), 'ab');
    assert.equal(visibleBody('a<!-- never closed'), 'a');
});

test('the headings of the template do not count as a description', async () => {
    const headings = ['Cause', 'Change', 'Same shape elsewhere', 'Verified', 'Not verified', 'Independent review', 'Documentation']
            .map(heading => `### ${heading}\n`).join('\n');
    assert.match((await check({title: 'x: y (#1)', body: `${headings}\nFixes #1`}))[0], /empty/);
});
