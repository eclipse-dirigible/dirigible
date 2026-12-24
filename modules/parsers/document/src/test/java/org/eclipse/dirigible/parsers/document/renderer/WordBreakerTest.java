/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.parsers.document.renderer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WordBreakerTest {

    private static final String ZWSP = "\u200B";

    @Test
    public void aTextWhoseWordsFitIsLeftAsItIs() {
        String text = "Hex bolt M8 x 40, zinc-plated / DIN_933";
        assertEquals(text, WordBreaker.breakable(text, 100, 10, false));
    }

    @Test
    public void onlyTheWordThatDoesNotFitMayBreak() {
        // six letters "m" of 0.974em are 58pt at 10pt, five are 49pt
        assertEquals("mmmmm " + String.join(ZWSP, "mmmmmm".split("")) + " mmmmm",
                WordBreaker.breakable("mmmmm mmmmmm mmmmm", 50, 10, false));
        assertEquals("mmmmm mmmmmm mmmmm", WordBreaker.breakable("mmmmm mmmmmm mmmmm", 50, 8, false));
    }

    @Test
    public void aBoldWordIsMeasuredInTheBoldFace() {
        assertFalse(WordBreaker.isTooWide("mmmmm", 50, 10, false));
        assertTrue(WordBreaker.isTooWide("mmmmm", 50, 10, true));
    }

    @Test
    public void aWordWithSeparatorsBreaksAfterThemAndInsideAPartOnlyWhenThatIsTooWide() {
        assertEquals("aaa-" + ZWSP + "bbb/" + ZWSP + "ccc_" + ZWSP + "ddd", WordBreaker.breakable("aaa-bbb/ccc_ddd", 50, 10, false));
        assertEquals("aaa-" + ZWSP + String.join(ZWSP, "bbbbbbbbb".split("")), WordBreaker.breakable("aaa-bbbbbbbbb", 50, 10, false));
    }

    @Test
    public void aFigureIsNeverBroken() {
        for (String figure : new String[] {"1 234 567 890.00", "-1234567890123456", "1\u00A0234\u202F567\u00A0890,00",
                " 1234567890123% "}) {
            assertSame(figure, WordBreaker.breakable(figure, 20, 10, false));
        }
        assertFalse(WordBreaker.isFigure("."));
        assertFalse(WordBreaker.isFigure("12-34"));
    }

    @Test
    public void aCharacterOfSeveralCodePointsStaysWhole() {
        // a letter with a combining accent, and one outside the basic plane
        assertEquals("a\u0300" + ZWSP + "\uD835\uDC00" + ZWSP + "\u0438\u0300" + ZWSP + "b",
                WordBreaker.breakable("a\u0300\uD835\uDC00\u0438\u0300b", 12, 10, false));
    }

    @Test
    public void nothingIsBrokenIntoASpaceTooNarrowForText() {
        assertEquals("Widget", WordBreaker.breakable("Widget", 6, 10, false));
        assertEquals("Widget", WordBreaker.breakable("Widget", -4, 10, false));
    }

    /** Matching must not backtrack: the text comes from the data and has no length limit here. */
    @Test(timeout = 5000)
    public void aLongTextIsHandledInLinearTime() {
        String digits = "1".repeat(200_000);
        assertEquals(digits, WordBreaker.breakable(digits, 100, 10, false));
        assertFalse(WordBreaker.isFigure(digits + "x"));
        assertEquals(400_001, WordBreaker.breakable(digits + "x", 100, 10, false)
                                         .length());
    }
}
