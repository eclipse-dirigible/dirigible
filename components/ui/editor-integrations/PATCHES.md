# Hand patches in the designer bundle

`src/main/resources/META-INF/dirigible/editor-integrations/designer/static/js/main.0447b661.js` is the
built (minified) Apache Camel Karavan designer (`karavan-core` + the React designer). It is not built from
source in this repository, and the upstream version it was built from is not recorded in the bundle or in
the repository. Three edits were made in the minified file by hand (#9403). Every other byte is upstream's.

The same file exists a second time, in
`components/resources/resources-karavan-libs/src/main/resources/META-INF/dirigible/ide-integrations/designer/static/js/main.0447b661.js`.
**Both copies must stay identical**: apart from the licence header the editor-integrations copy carries
(its first 11 lines) they are byte-for-byte the same file. Edit one, then apply the same replacement to the
other, and compare them with `diff <(tail -n +12 <editor-integrations copy>) <resources-karavan-libs copy>`.

The component catalogue next to it (`designer/components/components.json`) is generated, not patched, see
`.claude/docs/take-this-workflow.md` ("Generated files are committed").

## The edits

All of them are in `karavan-core`'s YAML reader and `ComponentApi`; the names below are the minified names
of the bundle (`Ff` is `CamelDefinitionYamlStep`, `Fa` is `ComponentApi`). Search for the BEFORE text.

### 1. `readStep` knows `onException`

The step reader had no case for `onException`; the default branch returned an empty element, so the canvas
crashed for an `onException` inside a route (and a save wrote `undefined: {}`).

```
BEFORE  ...case"multicast":return Ff.readMulticastDefinition(i);case"onFallback":...
AFTER   ...case"multicast":return Ff.readMulticastDefinition(i);case"onException":return Ff.readOnExceptionDefinition(i);case"onFallback":...
```

(only the inserted `case"onException":return Ff.readOnExceptionDefinition(i);` is new.)

### 2. `readRouteConfigurationDefinition` accepts the top-level form

A top-level `- onException:` (outside any route) is an object, not an array, and the reader called `.map` on
it. The same five lines exist for `onException`, `onCompletion`, `intercept`, `interceptFrom` and
`interceptSendToEndpoint`; each one changes the same way (shown for `onException`):

```
BEFORE  t.onException=e&&null!==e&&void 0!==e&&e.onException?null===e||void 0===e?void 0:e.onException.map((e=>Ff.readOnExceptionDefinition(e.onException))):[]
AFTER   t.onException=e&&null!==e&&void 0!==e&&e.onException?null===e||void 0===e?void 0:[e.onException].flat().map((e=>Ff.readOnExceptionDefinition(e?.onException??e))):[]
```

### 3. `parseElementUri` leaves a component the catalogue lacks alone

`ComponentApi.parseElementUri` splits `scheme:path` into the scheme and the component's path parameters, which
it knows only from the catalogue. For a component that is not in the catalogue (the catalogue is now exactly
what the runtime ships, so a route written for another Camel setup) it cut the uri to the scheme and a save
lost the path and the step's `parameters` (`uri: kafka:orders` became `uri: kafka`). The guard returns the
element untouched, so such a step is written back unchanged and still drawn as a generic step.

```
BEFORE  static parseElementUri(e){if("ToDynamicDefinition"===e.dslName)return e;const t=Fa.parseUri(e.uri);
AFTER   static parseElementUri(e){if("ToDynamicDefinition"===e.dslName)return e;if(!Fa.findByName(Fa.getComponentNameFromUri(e.uri)))return e;const t=Fa.parseUri(e.uri);
```

## Re-applying after an upgrade of the bundle

1. Take the new `main.<hash>.js` (and its `.LICENSE.txt`), put it in both folders, keep the licence header of
   the editor-integrations copy, and update the file name in `designer/index.html`,
   `designer/asset-manifest.json` and `js/editor.js` of the editor-integrations module (and in the
   `index.html` and `asset-manifest.json` of the legacy folder).
2. For each of the three edits search for its BEFORE text (the minified names change with the build; search
   for `readMulticastDefinition(`, `e.onException.map(` and `static parseElementUri(`) and apply the
   replacement. If upstream fixed one, drop that edit and this entry.
3. Check in the Workbench: a route with an `onException` inside it, a top-level `onException`, and a `.camel`
   using a component that is not in the catalogue (change another step, save, `git diff` the file: the uri and
   its `parameters` are unchanged).

## Source map and caching

The `.js.map` files next to the bundles are stale after these edits (they are the upstream maps); they are not
shipped, because module jars exclude `**/*.js.map`. The bundle keeps its hashed file name, which is safe:
`/services/web/...` answers `Cache-Control: public, must-revalidate, max-age=0` with an ETag that is a new
random value on every response, and a request carrying `If-None-Match` is answered 200 with the file, never
304, so a browser that cached the old file gets the new one on its next load.
