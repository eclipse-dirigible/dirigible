/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import java.io.ByteArrayOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

/**
 * Takes what an operation answers instead of sending it: the status, the content type and the body
 * become the result of the tool call, and nothing reaches the response the call is answered on. An
 * operation's headers and cookies have no place in a tool result and are dropped.
 */
class ToolResponse extends HttpServletResponseWrapper {

    private final ByteArrayOutputStream body = new ByteArrayOutputStream();

    private final ServletOutputStream stream = new ServletOutputStream() {

        @Override
        public void write(int b) {
            body.write(b);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            body.write(bytes, offset, length);
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            throw new IllegalStateException("A tool result is not written asynchronously");
        }
    };

    private PrintWriter writer;

    private int status = SC_OK;

    private String contentType;

    private String characterEncoding;

    /**
     * @param response the response the tool call is answered on, which is never written to
     */
    ToolResponse(HttpServletResponse response) {
        super(response);
    }

    /** What the operation wrote, as text in the encoding it named, UTF-8 when it named none. */
    String text() {
        if (writer != null) {
            writer.flush();
        }
        return body.toString(charset());
    }

    private Charset charset() {
        if (characterEncoding != null) {
            try {
                return Charset.forName(characterEncoding);
            } catch (IllegalArgumentException e) {
                return StandardCharsets.UTF_8;
            }
        }
        return StandardCharsets.UTF_8;
    }

    @Override
    public int getStatus() {
        return status;
    }

    @Override
    public void setStatus(int sc) {
        this.status = sc;
    }

    @Override
    public void sendError(int sc) {
        sendError(sc, null);
    }

    @Override
    public void sendError(int sc, String msg) {
        this.status = sc;
        resetBuffer();
        if (msg != null) {
            byte[] bytes = msg.getBytes(StandardCharsets.UTF_8);
            body.write(bytes, 0, bytes.length);
            this.contentType = "text/plain";
            this.characterEncoding = StandardCharsets.UTF_8.name();
        }
    }

    @Override
    public void sendRedirect(String location) {
        sendRedirect(location, SC_FOUND, true);
    }

    @Override
    public void sendRedirect(String location, int sc, boolean clearBuffer) {
        this.status = sc;
        if (clearBuffer) {
            resetBuffer();
        }
    }

    @Override
    public String getContentType() {
        return contentType;
    }

    @Override
    public void setContentType(String type) {
        this.contentType = type;
        if (type != null) {
            int at = type.toLowerCase(Locale.ROOT)
                         .indexOf("charset=");
            if (at >= 0) {
                this.characterEncoding = type.substring(at + "charset=".length())
                                             .split(";")[0].trim()
                                                           .replace("\"", "");
            }
        }
    }

    @Override
    public String getCharacterEncoding() {
        return charset().name();
    }

    @Override
    public void setCharacterEncoding(String encoding) {
        this.characterEncoding = encoding;
    }

    @Override
    public ServletOutputStream getOutputStream() {
        return stream;
    }

    @Override
    public PrintWriter getWriter() {
        if (writer == null) {
            writer = new PrintWriter(new OutputStreamWriter(body, charset()));
        }
        return writer;
    }

    @Override
    public void setHeader(String name, String value) {
        if (HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name)) {
            setContentType(value);
        }
    }

    @Override
    public void addHeader(String name, String value) {
        setHeader(name, value);
    }

    @Override
    public void setIntHeader(String name, int value) {
        // dropped
    }

    @Override
    public void addIntHeader(String name, int value) {
        // dropped
    }

    @Override
    public void setDateHeader(String name, long date) {
        // dropped
    }

    @Override
    public void addDateHeader(String name, long date) {
        // dropped
    }

    @Override
    public void addCookie(Cookie cookie) {
        // dropped
    }

    @Override
    public void setContentLength(int len) {
        // the body is measured when it is read
    }

    @Override
    public void setContentLengthLong(long len) {
        // the body is measured when it is read
    }

    @Override
    public void setBufferSize(int size) {
        // the body is kept whole
    }

    @Override
    public void setLocale(Locale locale) {
        // dropped
    }

    @Override
    public void flushBuffer() {
        // nothing is sent
    }

    @Override
    public boolean isCommitted() {
        return false;
    }

    @Override
    public void reset() {
        resetBuffer();
        this.status = SC_OK;
        this.contentType = null;
        this.characterEncoding = null;
    }

    @Override
    public void resetBuffer() {
        if (writer != null) {
            writer.flush();
        }
        body.reset();
    }

}
