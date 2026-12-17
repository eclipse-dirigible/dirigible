/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.authorization;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * The secrets an assistant is handed: an authorization code, an access token, a refresh token. Each
 * is 256 random bits behind a prefix that tells what it is, and the platform keeps only its SHA-256
 * - a copy of the tables gives nobody a usable token. They carry no claims: what a token stands for
 * is read from its connection on every call, which is what makes ending a connection immediate.
 */
final class OpaqueTokens {

    /** The prefix of an authorization code. */
    static final String CODE = "mcpac_";

    /** The prefix of an access token. */
    static final String ACCESS = "mcpat_";

    /** The prefix of a refresh token. */
    static final String REFRESH = "mcprt_";

    private static final int RANDOM_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private OpaqueTokens() {}

    /**
     * A new secret.
     *
     * @param prefix what it is
     * @return the secret, as the assistant receives it
     */
    static String generate(String prefix) {
        byte[] bytes = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder()
                              .withoutPadding()
                              .encodeToString(bytes);
    }

    /**
     * What the platform keeps of a secret.
     *
     * @param secret the secret
     * @return its SHA-256, in hexadecimal
     */
    static String hash(String secret) {
        return HexFormat.of()
                        .formatHex(sha256(secret));
    }

    /**
     * The S256 code challenge of a PKCE code verifier (RFC 7636).
     *
     * @param verifier the code verifier
     * @return the challenge
     */
    static String challengeOf(String verifier) {
        return Base64.getUrlEncoder()
                     .withoutPadding()
                     .encodeToString(sha256(verifier));
    }

    /**
     * Compares two secrets in time that does not depend on where they differ.
     *
     * @param one a secret
     * @param other another
     * @return {@code true} when they are equal
     */
    static boolean same(String one, String other) {
        return one != null && other != null
                && MessageDigest.isEqual(one.getBytes(StandardCharsets.UTF_8), other.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256")
                                .digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is available on every Java platform", e);
        }
    }
}
