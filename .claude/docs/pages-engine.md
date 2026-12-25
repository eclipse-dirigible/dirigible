## Server-rendered pages (`engine-pages`)

**Contents**

- What an application writes
- The page language
- One request
- Traps
- Tests
- Not there yet

A page of an application that a search engine can index: the server fills the page's data into its HTML, and in the browser Alpine and Harmonia only **enhance** that markup. No data is fetched by the client for the first render. It is the opposite of every other Harmonia surface of the platform, which is a signed-in SPA hidden under `x-cloak` until its script has fetched its data - a crawler reads nothing there. The first use is an online store.

The idea comes from a standalone Node server (`custom-meonamed/server`); the engine is its port to the platform, in Java, because no JavaScript engine can be assumed (the Java edition has none, and server-side JavaScript is removed in 16.0).

- Module: `components/engine/engine-pages`, package `org.eclipse.dirigible.components.engine.pages`, registered in `group-engines`, so it is in every edition. It depends on `engine-java` (the `JavaClassConsumer` SPI), `api-modules-java` (the client-facing types) and `engine-security` (the access constraints, `ReservedRoutes`), never on `engine-web`, `engine-javascript` or an `ide-*` module.
- Served at **`GET|HEAD /public/pages/<project>/<path>`**, without a user. `/public/**` is `permitAll` in every security chain, `HttpContextFilter` covers it and `SecurityFilter` is not registered on this prefix, so nobody is asked for a role here. **A route an `.access` constraint reserves for a role is therefore not a public page at all**: `ReservedRoutes` asks the same `AccessVerifier` the filter asks, for the path as a constraint is written for `/services/pages` (`/<project>/admin/**`, the most specific constraint deciding), and a route whose deciding constraints name any role other than `Public` is answered under `/public/pages` as a route the site does not have - the site's own 404 page, to a visitor and to a caller who sent credentials alike, for `GET` and `HEAD`, and it is left out of `sitemap.xml` (an entry whose path cannot be parsed is left out too, with a WARN). A page is one resource for both methods: what the constraints say for `GET` decides, and `HEAD` is asked only where they say nothing for `GET` - so a project reserved with method `*` opens a page with a `GET` + `Public` constraint, and a constraint on `HEAD` alone still reserves the route. A route without a constraint, or with `Public` alone, is served as before. The path is compared decoded and without segment parameters, as a route is matched; the lookup is the verifier's in-memory index (an exact-path lookup plus a scan of the Ant patterns of the `HTTP` scope; once per public request that matched a route when a constraint speaks for `GET`, twice otherwise, twice that for a path ending in `/`; no database, no cache of its own). The index is rebuilt when the synchronization that read the `.access` file finishes (`AccessSynchronizer.finishing`), which for a project published whole is before its routes are registered; a constraint added to a page that is already live holds from the end of that pass, under both prefixes. **A constraint that names a language segment literally covers one spelling of it** - `{language}` accepts the tag and the code (`bg-BG`, `bg`) - so write that segment as `*` (`/<project>/*/admin/**`); the same holds under `/services/pages`. **A constraint is shared by a project's pages, web files and Java endpoints**, so a project that reserves `/<project>/**` for a role has no public page left: open the public part with a more specific `Public` constraint.
- **The same sites are served to a signed-in user at `GET|HEAD /services/pages/<project>/<path>` (#9270).** Rendering decides nothing about who may see a page: the prefix does. `PageAccess` (`PUBLIC` / `SECURED`) is the one switch. On the secured prefix the security chain requires the sign-in, and `SecurityFilter` covers it as it covers `/services/web`: an `.access` constraint is written on the path with the prefix stripped (`/<project>/admin/**`), so a project's constraints reach its pages, web files and Java endpoints alike. The handler reads the user through the SDK (`org.eclipse.dirigible.sdk.security.User.getName()`, `isInRole(...)`). A secured answer is never indexed and never kept by a shared cache: `X-Robots-Tag: noindex` on every answer, `Cache-Control` made private by `PageAccess.privately` (a handler's `public` becomes `private`, the default is `private, no-cache`, `no-store` is kept), and no `sitemap.xml` or `robots.txt` (404). Its links, redirects and canonical addresses stay under `/services/pages/<project>`, its `asset(...)` under `/services/web/<project>/`, and `DIRIGIBLE_PAGES_SITES` does not apply to it. The same project may serve some pages publicly and others secured: a route reserved by a constraint is reached through the secured prefix only, and every other route through both, so a handler that personalizes without a constraint must check the user itself.
- No table, no synchronizer: a page file is read from the registry when it is asked for, like `engine-web` reads web content.

### What an application writes

A `@Component` implementing `org.eclipse.dirigible.sdk.pages.PageHandler` - the self-describing interface style of `JobHandler` and `MessageHandler` - and a page file:

```java
@Component
public class ProductPage implements PageHandler {
    private final Catalog catalog;
    public ProductPage(Catalog catalog) { this.catalog = catalog; }

    public String path() { return "/product/{slug}"; }

    public PageResult render(PageRequest request) {
        return catalog.findBySlug(request.pathParam("slug"))
                      .map(p -> PageResult.view("pages/product.ssr.html").with("product", p))
                      .orElseGet(PageResult::notFound);
    }
}
```

- `PageResult`: `view(file)`, `notFound()` (404), `gone()` (410), `redirect(location)` (302), `permanentRedirect(location)` (301), then `with(name, value)`, `canonical(pathAndQuery)`, `cacheControl(value)`, `noIndex()`. Immutable.
- `PageRequest`: `path`, `pathParam(name)`, `queryParam(name)`, `queryParams()`, `language()`. Headers and cookies are read through the existing `sdk.http.Request`.
- `SitemapContributor` (`List<SitemapEntry> sitemapEntries()`): a handler implementing it decides its own entries of the sitemap. A route without a variable is listed by itself; one with a variable is listed only through this; an empty list keeps the page out (a search page, an error page).
- `PageClassConsumer` (`@Order(350)`) registers the handlers. It is a class consumer, not a `ClientBeanResolver.getAll(...)` lookup like `engine-share`'s, for one reason: only `LoadedClass` carries the **project** a class belongs to, and the project is where a page is served and where its files are read from. A handler that is no bean, whose route does not parse, is `/sitemap.xml` or `/robots.txt`, or is already answered by another handler of the project is logged at ERROR and skipped - the other pages stay.
- Routes are Spring `PathPattern`s matched in `PathPattern.SPECIFICITY_COMPARATOR` order (a literal wins over a variable). A trailing slash is another path, except for the root of the site.

### The page language

A page file is HTML named **`*.ssr.html`**, with the data-filled regions written in `ssr` comment tags and double-brace interpolations. **It is processed as text, never parsed as HTML**: what is not a tag or an interpolation reaches the browser byte for byte, every `x-*`, `x-h-*`, `@click` and `:attr` included. The one thing removed is a line holding nothing but control tags and whitespace, with its line break.

| Construct | Meaning |
|---|---|
| `{{ expr }}` | the value, HTML-escaped: element text and quoted attributes |
| `{{{ expr }}}` | the value as it is: markup the application vouches for |
| `<!--ssr:if expr-->` ... `<!--ssr:elseif expr-->` ... `<!--ssr:else-->` ... `<!--ssr:end-->` | conditional |
| `<!--ssr:for item, i of expr-->` ... `<!--ssr:else-->` ... `<!--ssr:end-->` | loop over a collection, an array or a map (`entry.key`, `entry.value`); `else` renders when there is nothing to loop over |
| `<!--ssr:include 'pages/x.ssr.html' with name = expr, ...-->` | another file in place; it sees the including file's names plus its values |
| `<!--ssr:layout 'pages/layout.ssr.html'-->` | first thing in a page: the layout wraps it |
| `<!--ssr:block name-->` ... `<!--ssr:end-->` | what the page puts into the layout's slot of that name; what stands outside every block is the `content` block |
| `<!--ssr:slot name-->` default `<!--ssr:end-->` | in the layout: where a block lands, and what shows without one |
| `<!--ssr:raw-->` ... `<!--ssr:end-->` | verbatim, for a literal `{{` in an inline script |
| `<!--ssr:note text-->` | a comment that is not sent to the browser |

**Expressions are Spring's expression language, narrowed to reading** (`PageExpressions`): a `SimpleEvaluationContext`, plus a compile-time walk of the parsed expression that refuses a type reference, a constructor, a bean reference, an assignment and any `#variable` other than `#this` / `#root`. The current `Scope` is the root object, which is what makes a name bare (`product.name`, not `#product.name`) and a helper a bare call (`url('/x')`). **The syntax has no `$` and needs no `#`** on purpose: a Velocity generation template will emit such pages, and `$`/`#` are Velocity's. Write `lt`, `gt`, `and`, `or`, `not` in a page file - `<` and `&` are markup's.

- Data is read through public fields (a generated entity), getters, record accessors and map keys. `map.key` on a key the map does not hold is an error; `map['key']` answers nothing for it.
- **An unknown name or a read through nothing fails the request with a 500** (`a?.b` is the optional form). The page is built in memory, so half a page is never sent. The exception names the file, the line and the expression (`PageTemplateException`), and goes to the log, never to the visitor.
- A condition reads what is there as true (`Truthiness`): nothing, `false`, an empty text, zero and an empty collection are false - in `if`/`elseif` and, through the type converter, in `not`, `and`, `or` and the ternary.

**Helpers** (`PageFunctions`, a closed set): `url(path, segments...)` (a link to a page of the site, extra arguments percent-encoded as path segments), `asset(path)` (a static file of the project, served by `engine-web`), `file(path)` (a public file of the tenant's document store, see below), `absolute(link)`, `t('project:key', 'default text', {name: value})`, `json(value)`, `js(value)`, `number(value, pattern?)`, `money(value, currency)`, `date(value, pattern?)`. The reserved name `page` carries `path`, `canonical`, `language`, `languages`, `indexable`, `status`.

**Escaping is by place** (`PageEscapes`):

| Place | Write |
|---|---|
| element text, a quoted attribute | `{{ expr }}` |
| a scalar inside an Alpine expression | `x-h-accordion-trigger="{{ js(question) }}"` |
| structured state for Alpine | `x-data="{{ json(state) }}"` |
| JSON-LD, data of an inline script | `<script type="application/ld+json">{{{ json(data) }}}</script>` |
| markup the application vouches for | `{{{ product.descriptionHtml }}}` |

`js()` writes a text as a backtick template literal with `\`, the backtick, `$`, `< > & " '`, control characters and U+2028/U+2029 as `\uXXXX`, and `json()` writes `< > & '` and the two separators the same way. Neither output holds a character HTML gives a meaning, so the same text is right in an attribute and in a script and can end neither. A URL taken from data (`javascript:`) is not neutralized by any of this.

`t()` reads the catalogs the screens are translated with (`<project>/i18n/<locale>/*.json`) through `CatalogMessages`, so fallback, `{placeholders}` and plural forms (`key_one`, `key_other`) are the platform's. `PageCatalogs` parses a locale's files once and checks them for a change once per render; `CatalogMessages.readRegistryCatalog` would re-read every file for every text.

### One request

`PagesEndpoint` -> `PageDispatcher` -> `PageInvocation` (handler and render run with the handler's class loader on the thread and `ThreadLanguage.bind(language)`).

| Result | Status | Body |
|---|---|---|
| `view` | 200 | the rendered file |
| `notFound`, no route, a language the application does not have | 404 | `pages/404.ssr.html` if the project has it, else a plain page |
| `gone` | 410 | `pages/410.ssr.html`, else the 404 page |
| `redirect` / `permanentRedirect` | 302 / 301 | `Location` written by `SiteAddress` |
| an exception, a `null` result, a page file that fails | 500 | `pages/500.ssr.html`, else a plain page; `no-store` |

- **The language of a page is part of its address, never of the visitor.** It is the default application language, unless the route has a `{language}` variable, which then names one of `DIRIGIBLE_APPLICATION_LANGUAGES` by its tag or its code, case included (`/bg/products`, not `/BG/products`). `Accept-Language` is deliberately not read: a search engine indexes an address, and one that answers in the asker's language is indexed in the crawler's language only. This exact match is the documented exception to `AppLanguage.pick` being the one rule by which a language finds a locale (`refusals-and-translations.md`, #9376): with `pick`, `/BG/products` and `/bg-bg/products` would answer beside `/bg/products`. Binding the language around the handler is what makes a generated repository's multilingual overlay return the rows of that language.
- **Headers**: `Content-Language`, a weak `ETag` of the body (Spring answers a matching `If-None-Match` with 304), `Cache-Control: no-cache` unless the handler sets another (`public` is the handler's call: a handler can personalize), `X-Robots-Tag: noindex` for `noIndex()`, for every status page and for a site without an address. No cookie.
- **The address of a site** is `DIRIGIBLE_PAGES_SITES`, a tenant-overridable list of `<project>=<public address>` (`shop=https://shop.example.com`), read per request by `SiteAddresses`. With one, links are written relative to that address's path (`/product/x` for a site at the root of its domain) and canonical addresses and the sitemap use it. **Without one the site is served under `/public/pages/<project>` and kept out of search engines** (`noindex`, a `robots.txt` that disallows everything), so a development or staging address never reaches a search result. `SiteAddress` is the one place a link is built; the forwarding headers of a proxy are never read here.
- **Root mounting is the proxy's job for now**: it passes `/webjars/` and `/public/` through and maps `/` to `/public/pages/<project>/`. A site's routes are site-relative and every link goes through `SiteAddress`, so serving a site at the root natively later touches the endpoint and that class only.
- `sitemap.xml` and `robots.txt` are answered by the engine under the site (`SitemapWriter`), capped at the protocol's 50,000 addresses.
- **Static files stay with `engine-web`**: `asset('assets/site.css')` is `/public/web/<project>/assets/site.css`, and the project ships an `.access` constraint with the role `Public` on **the full path** (`/public/web/<project>/assets/**`; the filter strips no `/public/web` prefix), which the access verifier picks up on its own schedule, some seconds after the publish.
- **Files the tenant owns go through `/public/files/<project>/<path>` (#9266)**: a logo, a product photo, a leaflet live in the tenant's document store (CMS), not in the project, so `asset()` cannot reach them and the CMS endpoints need a user. `file('/shop/images/logo.png')` writes `/public/files/<project>/shop/images/logo.png`, each segment percent-encoded. The route is `PublicFilesEndpoint` in **`engine-cms`** (it owns the store; `engine-pages` only writes the link and stays free of the CMS), `GET|HEAD`, anonymous, `/public/**` like the pages. It serves a document only when **(a)** it lies under a folder the project declares in `<project>/public-files.json` - `{"folders": ["/shop/images", "/shop/leaflets"]}`, read from the registry per request, store paths the same in every tenant, the root and anything under a `__*` store folder refused with one WARN - and **(b)** the CMS access grants let a caller **without any role** read it (`DocumentAccessEvaluator.isReadableWithoutRoles`): the answer is cached by a CDN for everybody, so a signed-in visitor's roles must never widen it. Everything else - another folder, `..`/`.`/empty/backslash segments (`PublicPaths`), a folder, a missing file, another tenant's file - is the same empty 404 with `no-store`. Headers: the stored `Content-Type` (none stored = `application/octet-stream`, never sniffed) + `nosniff`; `Content-Disposition: inline` only for a raster image or a PDF (an SVG is a download - it runs script when opened by itself; an `<img>` shows it either way); a strong `ETag` (SHA-256 of the bytes) and `Last-Modified` where the store records it (`CmisContentStream.getLastModified`, internal and S3; SharePoint has none), so Spring answers a conditional request 304; `Cache-Control: public, max-age=` `DIRIGIBLE_DOCUMENTS_PUBLIC_FILES_MAX_AGE_SECONDS` (3600). A store that fails to read is a 500 without its text. **At most `DIRIGIBLE_DOCUMENTS_PUBLIC_FILES_MAX_CONCURRENT_STREAMS` (32, all tenants together, read at start, `0` or less = no cap) files are on their way to visitors at one time**: a file being sent holds a store connection for as long as its visitor reads, and on S3 that is one of the pool every tenant shares - a request beyond the cap is answered `503` + `Retry-After: 1` + `no-store` at once (it never waits; a plain `GET` before the store is asked for the content, a conditional one once the store's record says the content is needed), and a `HEAD`, a `304` and a `404` take no place. The cap is one number for the instance: there is no share per tenant or per address. **The internal store answers a path in its stored spelling only** (`StoredSpelling`, engine-cms-internal): the grants and `public-files.json` are matched against the path as written, so on a file system that takes `Staff` for `staff` (macOS, Windows) a second spelling of any segment is a 404 like a missing file, and a create or rename into a name taken in another spelling is a 409; nothing changes where the file system tells them apart. The spelling is read from the canonical path (one call), and from the folders' listings only where that proves nothing - a case-insensitive mount under Linux, found out once per store root. The tenant is the request's, through the CMS's own `TenantPathResolver` - which is why a path naming another tenant's id resolves inside this tenant and misses. The boot gate answers `/public/files/` 503 like a page, so a CDN never caches the busy-page redirect. `PublicFilesIT` covers it over HTTP on two tenants' hosts. Not there yet: an image size variant (`?w=480`), a per-document public flag.
- **The source of a page is never downloadable**: `WebContentPolicy` (`engine-web`) refuses `*.ssr.html` for every project, like client Java. That, and not `web.json`, is the protection - an `exposes` list is the project's to forget.
- **While the instance boots** `HealthCheckFilter` answers a page request `503` with `Retry-After`, whatever its `Accept`, instead of redirecting to the busy page: a crawler follows the redirect, and behind a root-mapping proxy the busy page is itself a page of the site. The same answer is given for a miss while a client-Java generation is being installed (`PageRoutes.isInstalling`), where the page that is missing is about to be back.

### Traps

- **Everything built against the applications' classes is dropped per generation.** A parsed expression remembers the reflective member it read a class through, and the evaluation context remembers the classes; kept across a publish they pin the previous `ClientClassLoader` for good. `PageClassConsumer.endGeneration()` calls `PageTemplates.reset()` and `PageCatalogs.clear()`. A new cache in this module joins that reset.
- **`Scope` has no public member.** It is the root object of every expression, and the expression language offers each public member of the root to page files as a name of its own.
- **The cached accessor's `read` is called without `canRead`.** The expression language remembers the accessor that read a name and calls it again directly; the same expression runs in scopes that do not all declare the name, so `ScopeAccessor.read` and `MapKeyAccessor.read` refuse by themselves. Returning `null` there turns "unknown name" into an empty text.
- **A page file is not parsed, so nothing knows where an interpolation stands.** `{{ }}` inside a `<script>` or a `<style>` is HTML-escaped, which is wrong there: use `{{{ json(x) }}}` / `{{ js(x) }}`.
- **The license plugin skips `**/*.ssr.html`** (root `pom.xml`): a header stamped into a layout or a fragment would be part of every page a site serves.
- **`HarmoniaContractIT` scans the fixture's pages** (`classpath*:PagesEngineIT/**/*.html`). It strips comments, so the `ssr` tags are invisible to it, but it reads `class="..."` literally: an interpolation inside a class attribute is reported as an unknown class. Keep classes static in a fixture and put the varying part in a `data-*` attribute or an `ssr:if`.
- **Harmonia styles a component from its script and takes some visible text from an expression** (an accordion trigger's title, a select's options, an icon). Such text is in the page for the browser and not for a crawler: text that must be indexed is written as markup, or goes into the page's JSON-LD (the fixture's FAQ does both: the answers are markup, the questions are in a `FAQPage`). Per `harmonia-ui.md`, nothing about this is worked around here.
- **Nothing is enhanced outside an `x-data` root.** Alpine initializes the elements under `[x-data]` (or `[x-init]`) and no others, so a page whose markup carries only `x-h-*` directives is served right and stays as the server sent it: unstyled components, an accordion without its titles. The layout's `<body x-data>` is what makes every page of a site a root; `PagesEngineHarmoniaIT` fails without it. A crawler never notices, which is why only a browser test can.
- **The server never runs Alpine or Harmonia**, so nothing is upgraded twice - as long as no page file carries markup Harmonia has already upgraded (no `data-slot` in a page file).
- **Tenants**: an anonymous request - a page, a public file, a public Java endpoint, a static file - has the tenant its host resolves to, under `SUBDOMAIN` and `TOKEN_GROUPS` alike (#9265), so the proxy must forward a host that names the tenant; with `DIRIGIBLE_TENANT_PUBLIC_HOST_REQUIRED` a host naming no provisioned tenant is a 404. See `tenants.md`.

### Tests

- Unit (`engine-pages/src/test`): `TemplateLexerTest`, `TemplateCompilerTest`, `TemplateRendererTest`, `PageExpressionsTest` (it pins what the design leans on in the expression language: bare names, the cached accessor, record and public-field access, truthiness through the type converter), `TruthinessTest`, `PageEscapesTest`, `PageFunctionsTest`, `TemplateStoreTest`, `PageRoutesTest`, `PageClassConsumerTest`, `PageLanguagesTest`, `SiteAddressesTest`, `SitemapWriterTest`, `PageCatalogsTest`, `PageDispatcherTest`, `ReservedRoutesTest`, `PagesEndpointTest` (`ETag` to 304), `PageAccessTest`. The public files: `PublicFoldersTest`, `PublicFilesEndpointTest` (engine-cms), `PublicFilesIT`. `PageResultTest`, `PageRequestTest` in `api-modules-java`.
- `PagesEngineIT` (HTTP only): the fixture site `PagesEngineIT/pages-engine-it` read anonymously, the way a crawler reads it.
- `SecuredPagesIT` (HTTP only): the fixture `SecuredPagesIT/secured-pages-it` under `/services/pages` - 401 without a user, the page names the signed-in user with secured links and assets, a private `Cache-Control` and `noindex`, no sitemap, and an `.access` role constraint answering 403.
- `ReservedPageRoutesIT` (HTTP only): the fixture `ReservedPageRoutesIT/reserved-pages-it` - a route reserved for a role is the site's 404 page under `/public/pages` (anonymous, signed in with the role, `HEAD`, a percent-encoded spelling, a route variable under the reserved path) and absent from the sitemap, still 200 / 403 under `/services/pages`, and a route without a constraint or with `Public` stays public. `PublicSiteTenantIT` holds the same on a tenant's host.
- `PagesEngineHarmoniaIT` (`ui`): the browser's half - each accordion trigger gets its one button, a value written into an Alpine expression arrives intact, the server's content is in the DOM once, the page makes no `fetch`.

### Not there yet

Native root mounting, POST and forms, a server-side page cache, `hreflang` and a sitemap index, asset fingerprinting, nested or cross-project layouts, dynamic includes, publish-time validation of page files in the Problems view, a starter or generation template, and anything in the intent DSL.
