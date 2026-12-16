#!/bin/sh
#
# Copyright (c) 2010-2026 Eclipse Dirigible contributors
#
# All rights reserved. This program and the accompanying materials
# are made available under the terms of the Eclipse Public License v2.0
# which accompanies this distribution, and is available at
# http://www.eclipse.org/legal/epl-v20.html
#
# SPDX-FileCopyrightText: Eclipse Dirigible contributors
# SPDX-License-Identifier: EPL-2.0
#

# Starts the platform JVM. The Java debugger of the IDE attaches to this JVM over JDWP, so the agent is
# started on it - and only when DIRIGIBLE_JAVA_DEBUG_JDWP_PORT is set, the same setting the debugger view
# attaches to. The agent listens on the loopback address only: the debugger connects from inside the
# container, and JDWP has no authentication, so the port is never published.
#
# Pass the agent through this variable and not through JAVA_TOOL_OPTIONS: every JVM the platform starts
# (the Java language server) would inherit that one and fail to listen on the same port.

# A deployment that already starts an agent through the JVM option variables keeps it: a second agent
# makes the JVM exit ("Cannot load this JVM TI agent twice").

JDWP_AGENT=
if [ -n "${DIRIGIBLE_JAVA_DEBUG_JDWP_PORT}" ]; then
    case "${JAVA_TOOL_OPTIONS} ${JDK_JAVA_OPTIONS} ${_JAVA_OPTIONS}" in
        *jdwp*)
            echo "DIRIGIBLE_JAVA_DEBUG_JDWP_PORT is set, but the JVM options already start a JDWP agent: not adding a second one." >&2
            ;;
        *)
            JDWP_AGENT="-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:${DIRIGIBLE_JAVA_DEBUG_JDWP_PORT}"
            ;;
    esac
fi

exec java ${JDWP_AGENT:+"$JDWP_AGENT"} -XX:MaxRAMPercentage=50.0 -XX:+ExitOnOutOfMemoryError -XX:+UseCompactObjectHeaders \
    --add-opens java.base/java.lang=ALL-UNNAMED \
    --add-opens java.base/java.lang.reflect=ALL-UNNAMED \
    --add-opens java.base/java.nio=ALL-UNNAMED \
    -Dloader.path=/modules -jar /dirigible.jar "$@"
