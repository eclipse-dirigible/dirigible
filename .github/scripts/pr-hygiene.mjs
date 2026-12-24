#!/usr/bin/env node
/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
//
// The mechanical part of a pull request's description (#9741). Three PRs of December 2026 were
// merged with another PR's body, one with an empty one, one with placeholders where its test
// results belong, and two before the PR their body asked to wait for. Each left an issue open or
// a fix missing, and none of it needs a reader to notice.
//
// Usage (the workflow sets the variables from the pull_request event):
//   PR_TITLE=... PR_BODY=... PR_AUTHOR=... GITHUB_REPOSITORY=owner/repo GITHUB_TOKEN=... node pr-hygiene.mjs

const MINIMUM_BODY_LENGTH = 100;
const REFERENCE_WORDS = '(?:fix(?:e[sd])?|close[sd]?|resolve[sd]?|refs?|references?|part of|see|for|repairs?|follows?)';

/** The body as a person reads it: without HTML comments (the template's hints live in them). */
export function visibleBody(body) {
    let text = body || '';
    let previous;
    // Repeated until nothing changes: removing one comment can join the halves of another.
    do {
        previous = text;
        text = text.replace(/<!--[\s\S]*?-->/g, '');
    } while (text !== previous);
    // A comment that is never closed hides the rest of the description on GitHub too.
    const unclosed = text.indexOf('<!--');
    return (unclosed < 0 ? text : text.slice(0, unclosed)).trim();
}

/** The visible body without code, so a rule that quotes a placeholder does not trip over itself. */
function prose(body) {
    return visibleBody(body).replace(/```[\s\S]*?```/g, '')
                            .replace(/`[^`\n]*`/g, '');
}

/** The issue a title names: the trailing "(#1234)". */
export function titleIssue(title) {
    const match = /\(#(\d+)\)\s*$/.exec(title || '');
    return match ? match[1] : null;
}

/** The pull requests a body asks to be merged first: "Depends-on: #1234" lines. */
export function dependencies(body) {
    const found = [];
    for (const match of prose(body).matchAll(/^\s*depends-on:\s*(.+)$/gim)) {
        for (const number of match[1].matchAll(/#(\d+)/g)) {
            found.push(number[1]);
        }
    }
    return found;
}

function isAutomated(author, title) {
    return /\[bot\]$/.test(author || '') || /^version set to /.test(title || '');
}

function refersTo(body, issue, repository) {
    const text = visibleBody(body);
    const local = new RegExp(`#${issue}\\b`);
    const url = new RegExp(`${repository.replace('/', '\\/')}\\/(?:issues|pull)\\/${issue}\\b`, 'i');
    return local.test(text) || url.test(text);
}

function closedIssues(body) {
    const pattern = new RegExp(`\\b(?:fix(?:e[sd])?|close[sd]?|resolve[sd]?)\\s*:?\\s+#(\\d+)\\b`, 'gi');
    return [...prose(body).matchAll(pattern)].map(match => match[1]);
}

/**
 * The problems of one pull request's description; an empty list when there are none.
 *
 * @param pr {title, body, author}
 * @param context {repository: 'owner/repo', isMerged: async (number) => boolean}
 */
export async function problems(pr, context) {
    if (isAutomated(pr.author, pr.title)) {
        return [];
    }
    const found = [];
    const body = visibleBody(pr.body).replace(/^#+ .*$/gm, '')
                                     .trim();
    if (body.length < MINIMUM_BODY_LENGTH) {
        found.push(`The description is empty or under ${MINIMUM_BODY_LENGTH} characters: say what was wrong, what changed and how it was verified.`);
        return found;
    }

    const text = prose(pr.body);
    const placeholders = new Set();
    for (const match of text.matchAll(/\b(?:RESULT|TODO|FIXME|PLACEHOLDER)_[A-Z0-9_]+\b|#NNNN\b|\bXXXX\b/g)) {
        placeholders.add(match[0]);
    }
    if (new RegExp(`^\\s*${REFERENCE_WORDS}\\s*:?\\s+#\\s*$`, 'im').test(text)) {
        placeholders.add('an issue reference without a number');
    }
    if (placeholders.size > 0) {
        found.push(`The description has unfilled placeholders: ${[...placeholders].join(', ')}.`);
    }

    const issue = titleIssue(pr.title);
    if (issue && !refersTo(pr.body, issue, context.repository)) {
        const closes = closedIssues(pr.body);
        const other = closes.length > 0 ? ` It closes #${closes.join(', #')} instead - is this another pull request's description?` : '';
        found.push(`The title names #${issue}, but the description neither closes nor mentions it.${other}`);
    }

    for (const dependency of dependencies(pr.body)) {
        if (!(await context.isMerged(dependency))) {
            found.push(`Depends-on: #${dependency} is not merged yet. Merge it first, then re-run this check (or edit the description).`);
        }
    }
    return found;
}

async function isMergedOnGitHub(repository, token, number) {
    const response = await fetch(`https://api.github.com/repos/${repository}/pulls/${number}`, {
        headers: {
            'Accept': 'application/vnd.github+json',
            ...(token ? {'Authorization': `Bearer ${token}`} : {})
        }
    });
    if (response.status === 404) {
        return false;
    }
    if (!response.ok) {
        throw new Error(`GitHub answered ${response.status} for pull request #${number}`);
    }
    return (await response.json()).merged === true;
}

async function main() {
    const repository = process.env.GITHUB_REPOSITORY || 'eclipse-dirigible/dirigible';
    const found = await problems({
        title: process.env.PR_TITLE,
        body: process.env.PR_BODY,
        author: process.env.PR_AUTHOR
    }, {
        repository,
        isMerged: number => isMergedOnGitHub(repository, process.env.GITHUB_TOKEN, number)
    });
    if (found.length === 0) {
        console.log('The pull request description passes the mechanical checks.');
        return;
    }
    for (const problem of found) {
        console.log(`::error title=PR description::${problem}`);
    }
    console.log('The rules are in .claude/docs/take-this-workflow.md, "Commit, push, PR". Edit the description; the check runs again.');
    process.exitCode = 1;
}

if (import.meta.url === `file://${process.argv[1]}`) {
    await main();
}
