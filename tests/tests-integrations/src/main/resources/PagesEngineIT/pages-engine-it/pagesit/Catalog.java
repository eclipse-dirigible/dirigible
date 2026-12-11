/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors
 * SPDX-License-Identifier: EPL-2.0
 */
package pagesit;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.eclipse.dirigible.sdk.component.Component;

/** The data of the demo shop, kept in memory: the pages are what is under test, not a database. */
@Component
public class Catalog {

    private final List<Product> products = List.of(
            new Product("blue-shirt", "Blue shirt", "A cotton shirt in blue.", "<p>Soft cotton.</p><p>Machine washable.</p>",
                    new BigDecimal("24.90"), "EUR", 12, Instant.parse("2026-11-02T12:00:00Z")),
            new Product("straw-hat", "Straw hat", "A hat for the summer.", "<p>Hand woven.</p>", new BigDecimal("15.00"), "EUR", 3,
                    Instant.parse("2026-10-15T12:00:00Z")),
            new Product("tom-and-jerry", "<b>Tom & \"Jerry's\"</b> mug", "A mug whose name tests every escape.",
                    "<p>Dishwasher safe.</p>", new BigDecimal("9.50"), "EUR", 0, Instant.parse("2026-09-01T12:00:00Z")));

    private final List<Question> questions = List.of(new Question("How long does delivery take?", "Two to four working days."),
            new Question("Can I return a product?", "Yes, within 30 days."),
            new Question("Is the \"<Tom & Jerry's>\" mug dishwasher safe?", "Yes, it is."));

    public List<Product> all() {
        return products;
    }

    public Optional<Product> findBySlug(String slug) {
        return products.stream()
                       .filter(product -> product.slug()
                                                 .equals(slug))
                       .findFirst();
    }

    public List<Product> search(String text) {
        String needle = text.toLowerCase(Locale.ROOT);
        return products.stream()
                       .filter(product -> !needle.isBlank() && product.name()
                                                                      .toLowerCase(Locale.ROOT)
                                                                      .contains(needle))
                       .toList();
    }

    public List<Question> questions() {
        return questions;
    }
}
