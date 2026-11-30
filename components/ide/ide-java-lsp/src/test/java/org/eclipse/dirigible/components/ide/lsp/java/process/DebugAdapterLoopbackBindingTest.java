/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.lsp.java.process;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.asm.ClassWriter;
import org.springframework.asm.MethodVisitor;
import org.springframework.asm.Opcodes;

/**
 * The java-debug plugin is installed with its debug adapter's server socket bound to the loopback
 * interface, and a plugin whose server class does not match is refused.
 */
class DebugAdapterLoopbackBindingTest {

    private static final String SERVER_CLASS_NAME = DebugAdapterLoopbackBinding.SERVER_CLASS.replace('/', '.');

    @Test
    void theRewrittenServerSocketListensOnTheLoopbackInterfaceOnly() throws Exception {
        byte[] original = serverClass(1);
        try (ServerSocket socket = open(original)) {
            assertTrue(socket.getInetAddress()
                             .isAnyLocalAddress(),
                    "the unmodified class binds every interface");
        }
        try (ServerSocket socket = open(DebugAdapterLoopbackBinding.bindToLoopback(original))) {
            assertTrue(socket.getInetAddress()
                             .isLoopbackAddress(),
                    "bound to " + socket.getInetAddress());
        }
    }

    @Test
    void aServerClassWithoutExactlyOneServerSocketIsRefused() {
        assertThrows(IllegalStateException.class, () -> DebugAdapterLoopbackBinding.bindToLoopback(serverClass(0)));
        assertThrows(IllegalStateException.class, () -> DebugAdapterLoopbackBinding.bindToLoopback(serverClass(2)));
    }

    @Test
    void theRewrittenPluginIsUnsignedAndKeepsEveryOtherEntry(@TempDir Path dir) throws Exception {
        Path plugin = dir.resolve("plugin.jar");
        byte[] other = "other".getBytes(StandardCharsets.UTF_8);
        writePlugin(plugin, serverClass(1), other);
        Path rewritten = dir.resolve("rewritten.jar");

        DebugAdapterLoopbackBinding.rewritePlugin(plugin, rewritten);

        try (JarFile jar = new JarFile(rewritten.toFile())) {
            assertEquals("com.microsoft.java.debug.plugin", jar.getManifest()
                                                               .getMainAttributes()
                                                               .getValue("Bundle-SymbolicName"));
            assertTrue(jar.getManifest()
                          .getEntries()
                          .isEmpty(),
                    "per-entry digests are dropped");
            assertNull(jar.getEntry("META-INF/MSFTSIG.SF"));
            assertNull(jar.getEntry("META-INF/MSFTSIG.RSA"));
            assertArrayEquals(other, jar.getInputStream(jar.getEntry("lib/other.txt"))
                                        .readAllBytes());
            byte[] serverClass = jar.getInputStream(jar.getEntry(DebugAdapterLoopbackBinding.SERVER_CLASS + ".class"))
                                    .readAllBytes();
            try (ServerSocket socket = open(serverClass)) {
                assertTrue(socket.getInetAddress()
                                 .isLoopbackAddress());
            }
        }
    }

    @Test
    void aPluginThatCannotBeRewrittenLeavesNoJarBehind(@TempDir Path dir) throws Exception {
        Path plugin = dir.resolve("plugin.jar");
        writePlugin(plugin, serverClass(0), new byte[0]);
        Path rewritten = dir.resolve("rewritten.jar");

        assertThrows(IllegalStateException.class, () -> DebugAdapterLoopbackBinding.rewritePlugin(plugin, rewritten));
        assertFalse(Files.exists(rewritten));
    }

    /** A class named like the plugin's server with a static {@code open()} creating server sockets. */
    private static byte[] serverClass(int serverSockets) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, DebugAdapterLoopbackBinding.SERVER_CLASS, null, "java/lang/Object", null);
        MethodVisitor open = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "open", "()Ljava/net/ServerSocket;", null,
                new String[] {"java/io/IOException"});
        open.visitCode();
        if (serverSockets == 0) {
            open.visitInsn(Opcodes.ACONST_NULL);
        }
        for (int i = 0; i < serverSockets; i++) {
            if (i > 0) {
                open.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/net/ServerSocket", "close", "()V", false);
            }
            open.visitTypeInsn(Opcodes.NEW, "java/net/ServerSocket");
            open.visitInsn(Opcodes.DUP);
            open.visitInsn(Opcodes.ICONST_0);
            open.visitInsn(Opcodes.ICONST_1);
            open.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/net/ServerSocket", "<init>", "(II)V", false);
        }
        open.visitInsn(Opcodes.ARETURN);
        open.visitMaxs(0, 0);
        open.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static ServerSocket open(byte[] serverClass) throws Exception {
        ClassLoader loader = new ClassLoader(DebugAdapterLoopbackBindingTest.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (SERVER_CLASS_NAME.equals(name)) {
                    return defineClass(name, serverClass, 0, serverClass.length);
                }
                throw new ClassNotFoundException(name);
            }
        };
        ServerSocket socket = (ServerSocket) loader.loadClass(SERVER_CLASS_NAME)
                                                   .getMethod("open")
                                                   .invoke(null);
        assertNotNull(socket);
        return socket;
    }

    private static void writePlugin(Path plugin, byte[] serverClass, byte[] other) throws Exception {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes()
                .put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes()
                .putValue("Bundle-SymbolicName", "com.microsoft.java.debug.plugin");
        Attributes digest = new Attributes();
        digest.putValue("SHA-256-Digest", "AAAA");
        manifest.getEntries()
                .put("lib/other.txt", digest);
        try (OutputStream out = Files.newOutputStream(plugin); JarOutputStream jar = new JarOutputStream(out, manifest)) {
            put(jar, "META-INF/MSFTSIG.SF", "signature".getBytes(StandardCharsets.UTF_8));
            put(jar, "META-INF/MSFTSIG.RSA", "signature".getBytes(StandardCharsets.UTF_8));
            put(jar, "lib/other.txt", other);
            put(jar, DebugAdapterLoopbackBinding.SERVER_CLASS + ".class", serverClass);
        }
    }

    private static void put(JarOutputStream jar, String name, byte[] content) throws Exception {
        jar.putNextEntry(new JarEntry(name));
        jar.write(content);
        jar.closeEntry();
    }
}
