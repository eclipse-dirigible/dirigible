ARG DIRIGIBLE_VERSION=latest
FROM amazoncorretto:25-alpine

VOLUME /tmp

# apk upgrade brings the base image's own packages (zlib, musl, openssl, ...) to the patch level of
# the Alpine repository: the base image is rebuilt less often than its packages are fixed.
RUN apk update && \
    apk upgrade --no-cache && \
    apk add --no-cache \
    # Consolidating all apk adds to ensure one layer and the latest patches
    ttyd \
    nodejs \
    npm \
    git \
    fontconfig ttf-dejavu ttf-liberation

# Install global npm packages:
# - npm itself, because the modules bundled in Alpine's npm package (tar, brace-expansion, pacote, ...)
#   trail their security fixes. Alpine's copy is removed afterwards, or the image carries both.
# - tsc, for the watcher that transpiles TypeScript projects. It starts only when the registry holds
#   TypeScript sources; DIRIGIBLE_TSC_WATCH_SERVICE_ENABLED=false turns it off. Pinned to the version
#   every workflow builds and tests with: an unpinned install floats to TypeScript 7, a Go binary
#   whose standard library the image would then have to track as well.
RUN npm i -g npm@latest typescript@5.9.3 \
    # Clean up npm cache to reduce image size
    && npm cache clean --force \
    && apk del --no-cache npm \
    # cleanup of apk cache
    && rm -rf /var/cache/apk/*


COPY target/dirigible-application-*-executable.jar dirigible.jar

# Drop-in directory for AOT compiled module jars (a jar carrying the module's compiled classes, its
# META-INF/dirigible/<project>/.compiled marker and its registry payload). A downstream image COPYs
# such jars here, or they are mounted at run time - the platform jar is consumed verbatim. Empty or
# missing /modules is a no-op. Set LOADER_PATH to use other locations (comma-separated).
#
# /root/.dirigible/resolved-modules is where the platform links the maven dependencies declared in
# project.json files (see DIRIGIBLE_DEPENDENCIES_DIR). It is deliberately NOT on loader.path: those
# jars are served by the swappable modules classloader, which the boot-time resolution installs. On
# loader.path they would also be defined by the application classloader, and the modules classloader
# is parent-first - every later upgrade and removal would resolve to that first, stale copy and the
# swap would silently change nothing. Mount /root/.dirigible on a volume to keep the local maven
# repository (and so an offline boot, see DIRIGIBLE_DEPENDENCIES_FROZEN) across runs.
RUN mkdir -p /modules /root/.dirigible/resolved-modules

# Heap sizing for the container: the JVM's default max heap is 25% of the container limit, which
# leaves most of a 1 GiB container unused and exhausts the heap on the first publish. MaxRAMPercentage
# raises the ceiling to half the limit (a ceiling, not a reservation - RSS still only grows with
# actual heap use), leaving room for the GraalVM-heavy edition's off-heap footprint. Override it from
# the launch for a differently sized container. ExitOnOutOfMemoryError makes the JVM exit on heap
# exhaustion instead of staying Up with a poisoned H2 store answering 401, so an orchestrator restarts
# it.
#
# UseCompactObjectHeaders (JEP 519, a product flag since JDK 25) shrinks every object header from 12
# to 8 bytes: less live heap and smaller class metadata for the same workload (#8902).
#
# A -jar launch: the executable jar's ZIP layout makes PropertiesLauncher the Main-Class (so
# -Dloader.path keeps working), and -jar is what makes the JVM honor the Launcher-Agent-Class
# manifest entry - the launcher agent that lets scope-platform dependency jars (JDBC drivers,
# JNI-bearing libraries) be appended to the system classloader without a restart.
# The JVM options are in docker-entrypoint.sh, which adds a JDWP agent for the IDE's Java debugger when
# DIRIGIBLE_JAVA_DEBUG_JDWP_PORT is set (loopback only, off by default; development instances only, never a
# shared multi-tenant one: every process in the container, and a debugger, reaches every tenant's data).
COPY docker-entrypoint.sh /docker-entrypoint.sh
RUN chmod +x /docker-entrypoint.sh
ENTRYPOINT ["/docker-entrypoint.sh"]

# 8080 for the spring boot application,
# 8081 for graalium debug port
EXPOSE 8080 8081
