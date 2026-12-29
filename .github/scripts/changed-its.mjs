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
// Which of the changed IT classes boot the application (#10012). The PostgreSQL leg of
// changed-its asserts that its tests wrote to PostgreSQL (#7249), which only a class that boots
// the application does - about 9k rows of its own. A class that never does (I18nKeyCoverageIT
// reads catalogs off the classpath) writes nothing there and has nothing to prove on PostgreSQL,
// so it runs on H2 only. A class boots the application when its superclass chain reaches
// IntegrationTest, the one base carrying @SpringBootTest.
//
// Usage: node changed-its.mjs <IT source file>... - prints the class names that boot it, comma-separated.

import {readFileSync, readdirSync} from 'node:fs';
import {basename, join} from 'node:path';

const APPLICATION_BASE = 'IntegrationTest';

/** The roots the test classes and their bases live under. */
const SOURCE_ROOTS = ['tests/tests-framework/src/main/java', 'tests/tests-integrations/src/main/java'];

/** A name taken literally inside a pattern: a file name may carry any character. */
function literal(name) {
    return name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/** The simple name of the class a source declares `name` to extend, or null when it extends nothing. */
export function superclassOf(source, name) {
    const declaration = new RegExp(`\\bclass\\s+${literal(name)}\\b\\s*(?:<[^{]*?>)?\\s*extends\\s+([\\w.]+)`);
    const match = declaration.exec(source);
    return match ? match[1].substring(match[1].lastIndexOf('.') + 1) : null;
}

/**
 * Whether the class boots the application: its superclass chain, read through sourceOf(name) (the
 * class's source, or null when it is not one of ours), reaches IntegrationTest.
 */
export function bootsApplication(name, sourceOf) {
    const seen = new Set();
    for (let current = name; current && !seen.has(current); current = superclassOf(sourceOf(current) ?? '', current)) {
        if (current === APPLICATION_BASE) {
            return true;
        }
        seen.add(current);
    }
    return false;
}

function javaSources(root, index) {
    for (const entry of readdirSync(root, {withFileTypes: true})) {
        const path = join(root, entry.name);
        if (entry.isDirectory()) {
            javaSources(path, index);
        } else if (entry.name.endsWith('.java')) {
            index.set(basename(entry.name, '.java'), path);
        }
    }
    return index;
}

function main(files) {
    const index = new Map();
    SOURCE_ROOTS.forEach(root => javaSources(root, index));
    const sourceOf = name => (index.has(name) ? readFileSync(index.get(name), 'utf8') : null);
    const booting = files.map(file => basename(file, '.java')).filter(name => bootsApplication(name, sourceOf));
    console.log(booting.join(','));
}

if (import.meta.url === `file://${process.argv[1]}`) {
    main(process.argv.slice(2));
}
