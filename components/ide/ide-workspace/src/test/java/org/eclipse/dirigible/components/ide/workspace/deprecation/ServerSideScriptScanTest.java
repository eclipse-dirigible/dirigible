/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.workspace.deprecation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * The scans the deprecation rule runs over a project's files find what they always found, in time
 * linear in the length of the file.
 *
 * <p>
 * Each scan is compared with the expression it replaced over a large set of short random texts
 * built from the characters that matter to it, and then run over a text of a few megabytes made of
 * the run that drove the old expression to quadratic time. The bound is generous - the scans take
 * milliseconds - and the old expressions miss it by hours: 80 000 characters of such a run already
 * took them tens of seconds.
 */
class ServerSideScriptScanTest {

    private static final Pattern OLD_SCRIPT_FILE = Pattern.compile("[\\w$@./-]+\\.(?:m?js|ts)(?![\\w.])");

    private static final Pattern OLD_DECORATOR = Pattern.compile("(?m)^\\s*@([A-Z]\\w*)");

    private static final Pattern OLD_IMPORT = Pattern.compile("(?:\\bfrom|\\bimport|\\brequire)\\s*\\(?\\s*['\"]([^'\"\\s]+)['\"]");

    private static final Pattern OLD_SDK_IMPORT = Pattern.compile("\\b(?:from|import|require)\\s*\\(?\\s*['\"](?:@aerokit/)?sdk/");

    private static final int RANDOM_TEXTS = 50_000;

    private static final int LONG_RUN = 4 * 1024 * 1024;

    private static final Duration GENEROUS_BOUND = Duration.ofSeconds(10);

    @Test
    void scriptFilesAreTheOnesTheOldExpressionFound() {
        List<String> cases = List.of("{\"handler\": \"shop/jobs/cleanup.ts\"}", "shop/events/orders.mjs",
                "<![CDATA[shop/process/notify.ts]]>", "javaScriptPath: shop/routes/import.ts\n", "gen.process.shop.ts.ShipDelegate",
                "a.js/b.ts", "a.js/b", "a.js.map", ".js", "x.js", "x.mjs-y", "x.tsx", "x.ts.ts", "$a@b.js", "a..js",
                "/services/web/shop/gen/forms/review/index.html", "");
        for (String text : cases) {
            assertThat(ServerSideScriptDetector.scriptFilesIn(text)).as(text)
                                                                    .isEqualTo(matches(OLD_SCRIPT_FILE, text, 0));
        }
        Random random = new Random(8049);
        for (int i = 0; i < RANDOM_TEXTS; i++) {
            String text = randomText(random, "aj.smt/-$@_x9 \"'\n", 40);
            assertThat(ServerSideScriptDetector.scriptFilesIn(text)).as(text)
                                                                    .isEqualTo(matches(OLD_SCRIPT_FILE, text, 0));
        }
    }

    @Test
    void decoratorsAreTheOnesTheOldExpressionFound() {
        Random random = new Random(8051);
        for (int i = 0; i < RANDOM_TEXTS; i++) {
            String text = randomText(random, "@AZaz_ \t\n\r\f\u000B\u2028x;", 30);
            assertThat(matches(ServerSideScriptInventory.DECORATOR, text, 1)).as(text)
                                                                             .isEqualTo(matches(OLD_DECORATOR, text, 1));
        }
    }

    @Test
    void importsAreTheOnesTheOldExpressionsFound() {
        String[] tokens = {"from", "import", "require", "sdk/", "@aerokit/", "(", " ", "\n", "'", "\"", "x", "/", "a"};
        Random random = new Random(8052);
        for (int i = 0; i < RANDOM_TEXTS; i++) {
            StringBuilder text = new StringBuilder();
            for (int j = random.nextInt(12); j > 0; j--) {
                text.append(tokens[random.nextInt(tokens.length)]);
            }
            String sample = text.toString();
            assertThat(matches(ServerSideScriptInventory.IMPORT, sample, 1)).as(sample)
                                                                            .isEqualTo(matches(OLD_IMPORT, sample, 1));
            assertThat(ServerSideScriptDetector.SDK_IMPORT.matcher(sample)
                                                          .find()).as(sample)
                                                                  .isEqualTo(OLD_SDK_IMPORT.matcher(sample)
                                                                                           .find());
        }
    }

    @Test
    void aLongRunOfNameCharactersIsScannedInLinearTime() {
        String text = "{\"handler\": \"shop/jobs/cleanup.ts\", \"description\": \"" + "a".repeat(LONG_RUN) + "\"}";

        List<String> found = assertTimeoutPreemptively(GENEROUS_BOUND, () -> ServerSideScriptDetector.scriptFilesIn(text));

        assertThat(found).containsExactly("shop/jobs/cleanup.ts");
    }

    @Test
    void aLongRunOfEmptyLinesIsScannedForDecoratorsInLinearTime() {
        String text = "export const a = 1;" + "\n".repeat(LONG_RUN) + "@Controller\nclass C {}";

        List<String> found = assertTimeoutPreemptively(GENEROUS_BOUND, () -> matches(ServerSideScriptInventory.DECORATOR, text, 1));

        assertThat(found).containsExactly("Controller");
    }

    @Test
    void aLongRunOfBlanksAfterAnImportKeywordIsScannedInLinearTime() {
        String text = "import" + " ".repeat(LONG_RUN) + "x";

        assertTimeoutPreemptively(GENEROUS_BOUND, () -> {
            assertThat(matches(ServerSideScriptInventory.IMPORT, text, 1)).isEmpty();
            assertThat(ServerSideScriptDetector.SDK_IMPORT.matcher(text)
                                                          .find()).isFalse();
        });
    }

    private static List<String> matches(Pattern pattern, String text, int group) {
        List<String> found = new ArrayList<>();
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            found.add(matcher.group(group));
        }
        return found;
    }

    private static String randomText(Random random, String alphabet, int maxLength) {
        StringBuilder text = new StringBuilder();
        for (int i = random.nextInt(maxLength + 1); i > 0; i--) {
            text.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return text.toString();
    }
}
