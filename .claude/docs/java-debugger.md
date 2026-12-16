## Java Debugger (`ide-java-debug` + `view-java-debug`)

Implemented in PR [#5948](https://github.com/eclipse-dirigible/dirigible/pull/5948). Bridges the browser IDE to a JDWP-enabled JVM via the Debug Adapter Protocol (DAP).

### Architecture

```
Browser (debug.js) ←WebSocket→ JavaDebugWebSocketHandler
                                  ↓ JavaDebugManager
                                  ↓ JavaDebugBridge (per workspace)
                                  ↓ DAP TCP socket
                                  JDT.LS (vscode.java.startDebugSession)
                                  ↓ JDWP TCP (port 8000 by default)
                                  Target JVM
```

**Key classes:**
- `JavaDebugManager` (`components/ide/ide-java-debug`) — singleton Spring bean; one `JavaDebugBridge` per `username/workspace` key. `getOrStart()` is the entry point: asks JDT.LS for a DAP TCP port via `workspace/executeCommand → vscode.java.startDebugSession`, then creates the bridge. `removeSession()` tears down the bridge when the last WebSocket session leaves.
- `JavaDebugBridge` — reads Content-Length-framed DAP messages from the TCP socket and broadcasts them as raw JSON to all WebSocket sessions. Translates `setBreakpoints` source paths from virtual workspace paths (`/workspace/proj/Foo.java`) to real filesystem paths before forwarding to the DAP server. **`destroy()` sends `disconnect` with `terminateDebuggee:false` before closing the socket** — without this the DAP adapter calls `VM.exit()` and kills the JVM, making the JDWP port refuse the next attach.
- `JavaDebugWebSocketHandler` — Spring WebSocket handler at `/websockets/ide/java-debug?workspace=<name>`. On open: `manager.getOrStart(username, workspace).addSession(session)`. On message: `bridge.sendToDap(json)`. On close: `manager.removeSession(sessionId)`.
- `JavaDebugConfigEndpoint` — `GET /services/ide/java-debug/config` → `{"jdwpPort": N}`. The default port is `DirigibleConfig.JAVA_DEBUG_JDWP_PORT` (`DIRIGIBLE_JAVA_DEBUG_JDWP_PORT`, default `8000`).

**OSGi requirement:** `com.microsoft.java.debug.plugin-*.jar` must be in the JDT.LS `plugins/` directory **and** listed in every `config_<platform>/config.ini` `osgi.bundles` entry. `JdtLsManager.installDebugPlugin()` handles both — it reads `Bundle-Version` from the jar's manifest and appends the entry. Without this, `vscode.java.startDebugSession` returns "unknown command".

**Loopback-only DAP server:** the plugin's `JavaDebugServer` opens `new ServerSocket(0, 1)` (every interface) and has no setting for it, while the DAP protocol carries no authentication. `JdtLsManager.installDebugPlugin()` therefore installs the jar as rewritten by `DebugAdapterLoopbackBinding`: that one constructor call becomes `new ServerSocket(0, 1, InetAddress.getLoopbackAddress())` and the (now invalid) signature files and digests are dropped. `JavaDebugManager` connects to `InetAddress.getLoopbackAddress()` (never the name `localhost`, which may resolve to the other family), and `JdtLsManager` passes the platform JVM's `java.net.preferIPv6Addresses` on to JDT.LS, so both JVMs pick the same loopback address. A plugin whose server class does not contain exactly one such call is refused and not installed (ERROR, debugger unavailable) - on a `java.debug.plugin.version` bump, check `DebugAdapterLoopbackBindingTest` and `JavaDebugIT` (which asserts the port refuses connections on every non-loopback address). The JDT.LS install dir (`~/.dirigible/jdtls` unless `DIRIGIBLE_JAVA_LSP_INSTALL_DIR`) is shared by every instance on a machine and each reinstalls the plugin at start, so an older build started beside a newer one puts its own jar back.

**Path translation:** the browser sends virtual paths like `/workspace/proj/Foo.java`; the DAP server needs real paths like `/home/user/.dirigible/repository/root/users/admin/workspace/proj/Foo.java`. `JavaDebugBridge.translateSourcePaths()` rewrites `setBreakpoints` requests. In the reverse direction, `realToVirtualPath()` in `debug.js` uses `lastIndexOf('/' + workspaceName + '/')` to strip the server prefix from stack-frame source paths.

**Language server admission:** `JdtLsManager.getOrStart` is the one gate for every JDT.LS (editor websocket, `JavaLspQueryEndpoint`, the debugger). Before any lookup or start the workspace name must pass `WorkspacePaths.name` (400 / close `1008`) and be an existing folder under the caller's own `users/<user>/` (`UnknownWorkspaceException`, 404 / `1008`). A new process is then refused (`LanguageServerCapacityException`, 503 / `1013`) past `DIRIGIBLE_JAVA_LSP_MAX_INSTANCES` or when it does not fit into the memory left: `LanguageServerMemory` takes the total the JVM reports (the container limit), less the platform's max heap, a 512 MiB off-heap reserve and the running servers' heap + 256 MiB each; an unset `DIRIGIBLE_JAVA_LSP_MAX_HEAP` sizes the heap from that (768 MiB to 2 GiB), a set one is still checked against it, a malformed one is WARNed and ignored. A process that ends on its own closes its editor sessions with `1011` and a reason (the editor's status bar shows it via `window.javaLspUnavailable`) and is logged at ERROR with its last stderr lines.

**Server-side LSP init:** `JdtLsInstance.ensureInitialized()` sends `initialize` + `initialized` to JDT.LS without a browser editor session so that `workspace/executeCommand` is not queued forever waiting for a client. Timeout: 60 s for `ensureInitialized`, 90 s for `startDebugSession` (CI runners are slow).

**A debuggee in the images (#9004):** the platform JVM is the debuggee. `build/application*/docker-entrypoint.sh` adds `-agentlib:jdwp=...,address=127.0.0.1:<port>` only when `DIRIGIBLE_JAVA_DEBUG_JDWP_PORT` is set (off by default, loopback only, never published). Do not use `JAVA_TOOL_OPTIONS` for it: `JdtLsManager.languageServerProcess` strips that, `JDK_JAVA_OPTIONS` and `_JAVA_OPTIONS` from the language server's environment so it does not fail on the same port. **Development instances only, never a shared multi-tenant one:** "loopback only" keeps the port off the network, not away from the processes inside the container (the terminal, native apps, user code), and a debugger attached to the platform JVM reads every tenant's memory and data. **Upgrade note:** the variable now STARTS the agent in the image (before, it only named the port the view attaches to). A deployment that set it together with its own agent options (`JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS`, `_JAVA_OPTIONS` containing `jdwp`) keeps working: the entrypoint adds no second agent in that case (a second one makes the JVM exit) and says so on stderr. An inherited `JDWP_AGENT` variable is reset by the script.

### Frontend (`components/ui/view-java-debug`)

- **Region:** `left` (sits alongside Projects/Import/Search in the left sidebar)
- **Config:** `configs/debug-view.json` — `"region": "left"`, `"lazyLoad": true`
- **Layout:** compact toolbar (Attach, Disconnect, step controls) + status strip + three collapsible sections (Call Stack, Variables, Breakpoints)
- **Workspace:** read from `localStorage[${getBrandingInfo().prefix}.workspace.selected]` on load; kept in sync via `platform.workspace.changed` hub topic (same source as the Projects view)
- **Status:** `connected` only after the DAP `attach` response succeeds; a failed `initialize`/`attach` is `error` with the port named (`errorDetail`).
- **Port:** fetched from `GET /services/ide/java-debug/config` on startup; falls back to 8000
- **Host:** always `localhost` — not configurable from the UI
- **Connecting animation:** `$interval` cycles through 18 descriptive phrases every 3 s while `status === 'connecting'`; cancelled on connected / error / disconnect / terminate / `$destroy`
- **Breakpoints persistence:** stored in `localStorage['dirigible.java.debug.breakpoints']` as `{ virtualPath → int[] }`. Restored on load; `refreshBpList()` must be called after restoring to populate `$scope.bpList`.

### Editor integration (`components/ui/editor-monaco`)

- **`java.debug.highlight` topic:** `debug.js` posts `{ filePath: realPath, lineNumber }` when paused; editors match via `filePath.endsWith(myPath)`. Post is repeated after 1500 ms for newly opened tabs. `clearPausedState()` in `dapContinue()` posts `{ filePath: null, lineNumber: 0 }` immediately (the DAP `continued` event is optional and often skipped by the Java adapter for long-running JVMs).
- **`java.debug.breakpoints` topic:** `debug.js` broadcasts the full `breakpoints` map; each editor restores glyph decorations for its own path. After registering its listener the editor immediately posts `java.debug.breakpoints.request` so the debug view re-broadcasts — this handles the race where the debug view's startup broadcast fires before the editor iframe is ready.
- **Glyph CSS** (`editor.css`): `.debug-breakpoint-glyph` — red circle (14 × 14 px, `border-radius:50%`). `.debug-current-line-glyph` — right-pointing yellow triangle (CSS border trick, `#ffcc00`, 12 × 14 px). `.debug-current-line` — faint yellow line background.
- **Glyph margin clicks:** `onMouseDown` with `isGlyphMarginLineNumber` toggles breakpoints and posts `java.debug.breakpoints.changed` with the updated lines array for that file.

