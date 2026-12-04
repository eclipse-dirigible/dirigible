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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Locale;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.springframework.asm.ClassReader;
import org.springframework.asm.ClassVisitor;
import org.springframework.asm.ClassWriter;
import org.springframework.asm.MethodVisitor;
import org.springframework.asm.Opcodes;

/**
 * Makes the java-debug plugin's Debug Adapter Protocol server listen on the loopback interface
 * only.
 *
 * <p>
 * The plugin's {@code JavaDebugServer} opens its server socket with {@code new ServerSocket(0, 1)},
 * which binds every interface, and offers no setting to change that. The platform is the only
 * client of that server and always connects over the loopback interface, so the bundled plugin is
 * installed with that one constructor call replaced by {@code new ServerSocket(0, 1,
 * InetAddress.getLoopbackAddress())}. Every path that starts the server - the IDE's debugger as
 * well as any {@code vscode.java.startDebugSession} command reaching JDT.LS - then gets a
 * loopback-only listener.
 *
 * <p>
 * The rewrite refuses a plugin whose server class does not contain exactly one such call, so a
 * plugin upgrade that changes the class is reported instead of being installed with a listener on
 * every interface. The rewritten jar carries no signature: the signature files and per-entry
 * digests of the original no longer match its content.
 */
final class DebugAdapterLoopbackBinding {

    /** The internal name of the class that owns the server socket. */
    static final String SERVER_CLASS = "com/microsoft/java/debug/plugin/internal/JavaDebugServer";

    private static final String SERVER_CLASS_ENTRY = SERVER_CLASS + ".class";

    private static final String SERVER_SOCKET = "java/net/ServerSocket";

    private static final String CONSTRUCTOR = "<init>";

    private static final String PORT_AND_BACKLOG = "(II)V";

    private static final String PORT_BACKLOG_AND_ADDRESS = "(IILjava/net/InetAddress;)V";

    private DebugAdapterLoopbackBinding() {}

    /**
     * Writes a copy of the plugin jar whose debug server binds the loopback interface.
     *
     * @param plugin the plugin jar as published
     * @param target where to write the rewritten jar
     * @throws IOException when a jar cannot be read or written
     * @throws IllegalStateException when the plugin does not have the expected server class
     */
    static void rewritePlugin(Path plugin, Path target) throws IOException {
        boolean serverClassFound = false;
        try (JarFile source = new JarFile(plugin.toFile(), false)) {
            Manifest original = source.getManifest();
            if (original == null) {
                throw new IllegalStateException("The debug plugin " + plugin + " has no manifest");
            }
            Manifest unsigned = new Manifest();
            unsigned.getMainAttributes()
                    .putAll(original.getMainAttributes());
            try (OutputStream out = Files.newOutputStream(target); JarOutputStream jar = new JarOutputStream(out, unsigned)) {
                Enumeration<JarEntry> entries = source.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (JarFile.MANIFEST_NAME.equalsIgnoreCase(name) || isSignatureFile(name)) {
                        continue;
                    }
                    jar.putNextEntry(new JarEntry(name));
                    try (InputStream in = source.getInputStream(entry)) {
                        if (SERVER_CLASS_ENTRY.equals(name)) {
                            jar.write(bindToLoopback(in.readAllBytes()));
                            serverClassFound = true;
                        } else {
                            in.transferTo(jar);
                        }
                    }
                    jar.closeEntry();
                }
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(target);
            throw e;
        }
        if (!serverClassFound) {
            Files.deleteIfExists(target);
            throw new IllegalStateException("The debug plugin " + plugin + " has no " + SERVER_CLASS_ENTRY);
        }
    }

    /**
     * Rewrites the server class so that its server socket binds the loopback interface.
     *
     * @param serverClass the class file of {@link #SERVER_CLASS}
     * @return the rewritten class file
     * @throws IllegalStateException when the class does not construct exactly one server socket with
     *         {@code new ServerSocket(int, int)}
     */
    static byte[] bindToLoopback(byte[] serverClass) {
        ClassReader reader = new ClassReader(serverClass);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        LoopbackServerSocketVisitor visitor = new LoopbackServerSocketVisitor(writer);
        reader.accept(visitor, 0);
        if (visitor.replaced != 1) {
            throw new IllegalStateException("Expected exactly one 'new ServerSocket(int, int)' in " + reader.getClassName() + " but found "
                    + visitor.replaced + " - the debug plugin changed, review its server socket before installing it");
        }
        return writer.toByteArray();
    }

    private static boolean isSignatureFile(String name) {
        String upper = name.toUpperCase(Locale.ROOT);
        return upper.startsWith("META-INF/") && upper.indexOf('/', "META-INF/".length()) < 0
                && (upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC"));
    }

    /** Replaces every {@code new ServerSocket(int, int)} with its loopback-bound overload. */
    private static final class LoopbackServerSocketVisitor extends ClassVisitor {

        private int replaced;

        LoopbackServerSocketVisitor(ClassVisitor next) {
            super(Opcodes.ASM9, next);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                @Override
                public void visitMethodInsn(int opcode, String owner, String method, String methodDescriptor, boolean isInterface) {
                    if (opcode == Opcodes.INVOKESPECIAL && SERVER_SOCKET.equals(owner) && CONSTRUCTOR.equals(method)
                            && PORT_AND_BACKLOG.equals(methodDescriptor)) {
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "java/net/InetAddress", "getLoopbackAddress",
                                "()Ljava/net/InetAddress;", false);
                        super.visitMethodInsn(Opcodes.INVOKESPECIAL, SERVER_SOCKET, CONSTRUCTOR, PORT_BACKLOG_AND_ADDRESS, false);
                        replaced++;
                        return;
                    }
                    super.visitMethodInsn(opcode, owner, method, methodDescriptor, isInterface);
                }
            };
        }
    }
}
