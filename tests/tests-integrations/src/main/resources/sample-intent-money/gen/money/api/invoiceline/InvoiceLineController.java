package gen.money.api.invoiceline;

import gen.money.data.invoiceline.InvoiceLineEntity;
import gen.money.data.invoiceline.InvoiceLineRepository;

import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.sdk.platform.Documentation;
import org.eclipse.dirigible.sdk.http.Body;
import org.eclipse.dirigible.sdk.component.Component;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Delete;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.PathParam;
import org.eclipse.dirigible.sdk.http.Post;
import org.eclipse.dirigible.sdk.http.Put;
import org.eclipse.dirigible.sdk.http.QueryParam;
import org.eclipse.dirigible.sdk.log.Logger;
import org.eclipse.dirigible.sdk.log.Logging;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Controller
@Component("money_InvoiceLineController")
@Documentation("sample-intent-money - InvoiceLine Controller")
public class InvoiceLineController {

    private static final Set<String> FILTER_FIELDS = Set.of("Id", "Description", "Quantity", "UnitPrice", "VatRate", "VatAmount");

    /**
     * Reports a system-owned column or a primary key a create carried - see dropSystemOwnedOnCreate -
     * and a stored file a refused upload could not remove.
     */
    private static final Logger LOG = Logging.getLogger("gen.money.api.invoiceline.InvoiceLineController");

    private final InvoiceLineRepository repository;

    public InvoiceLineController(InvoiceLineRepository repository) {
        this.repository = repository;
    }

    @Get
    @Documentation("List InvoiceLine")
    public List<InvoiceLineEntity> getAll(@QueryParam("$limit") @Documentation("The most records to answer") Integer limit,
                                      @QueryParam("$offset") @Documentation("How many records to skip before the first one answered") Integer offset) {
        checkPermissions("read");
        int actualLimit = limit != null ? limit.intValue() : 20;
        int actualOffset = offset != null ? offset.intValue() : 0;
        // Always ordered, by the key at the end (dirigible #9890): without an order an edited row may move
        // to another page, and a reader that walks the pages misses a record or gets one twice.
        List<InvoiceLineEntity> result = repository.findAll(actualLimit, actualOffset, "e.Id");
        return result;
    }

    @Get("/count")
    @Documentation("Count InvoiceLine")
    public Map<String, Long> count() {
        checkPermissions("read");
        return Map.of("count", repository.count());
    }

    @Post("/count")
    @Documentation("Count InvoiceLine with filter")
    public Map<String, Long> countWithFilter(@Body Map<String, Object> filter) {
        checkPermissions("read");
        // counted in the database, not by loading every matching row (dirigible #7982)
        Map<String, Object> params = new LinkedHashMap<>();
        return Map.of("count", repository.countWhere(filterWhere(filter, params), params));
    }

    @Post("/search")
    @Documentation("Search InvoiceLine")
    public List<InvoiceLineEntity> search(@Body Map<String, Object> filter) {
        checkPermissions("read");
        List<InvoiceLineEntity> result = runFilter(filter);
        return result;
    }

    @Get("/{id}")
    @Documentation("Get InvoiceLine by id")
    public InvoiceLineEntity getById(@PathParam("id") @Documentation("The id of the InvoiceLine") Integer id) {
        checkPermissions("read");
        InvoiceLineEntity entity = repository.findOne(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "InvoiceLine not found"));
        return entity;
    }

    @Get("/access")
    @Documentation("What the CURRENT caller may do with InvoiceLine: read and write, by the same gates every endpoint applies - what the generated pages show or hide their write controls by; the 403 of each write stays authoritative")
    public Map<String, Boolean> access() {
        // Never a 403: a caller who may not read is told so, the way a reader is told it may not write.
        return Map.of("read", mayRead(), "write", mayWrite());
    }

    @Post
    @Documentation("Create InvoiceLine")
    public InvoiceLineEntity create(@Body InvoiceLineEntity entity) {
        checkPermissions("write");
        // First, before anything reads the record: the key is the database's (#8103).
        dropClientPrimaryKey(entity);
        // The checks read the record as the write will store it - its calculated fields computed, not
        // taken from the payload (#7544). What is persisted is still computed by the repository.
        InvoiceLineEntity checked = repository.calculatedForCreate(entity);
        validate(checked);
        // After every check above, so what a create refuses is unchanged; before the save, so the
        // repository never sees a caller's value for a column it does not own (#7549, #7620).
        dropSystemOwnedOnCreate(entity);
        InvoiceLineEntity saved = repository.save(entity);
        return repository.findOne(saved.Id).orElse(saved);
    }

    @Put("/{id}")
    @Documentation("Update InvoiceLine by id")
    public InvoiceLineEntity update(@PathParam("id") @Documentation("The id of the InvoiceLine") Integer id, @Body InvoiceLineEntity entity) {
        checkPermissions("write");
        entity.Id = id;
        // The checks read the record as the write will store it - its calculated fields computed, not
        // taken from the payload (#7544). What is persisted is still computed by the repository.
        InvoiceLineEntity checked = repository.calculatedForUpdate(entity);
        validate(checked);
        return repository.update(entity);
    }

    @Delete("/{id}")
    @Documentation("Delete InvoiceLine by id")
    public void deleteById(@PathParam("id") @Documentation("The id of the InvoiceLine") Integer id) {
        checkPermissions("write");
        if (repository.findOne(id).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "InvoiceLine not found");
        }
        try {
            repository.deleteById(id);
        } catch (RuntimeException e) {
            // A foreign-key violation means other records still reference this one - a data-integrity
            // conflict the user can act on, not a server error.
            if (isConstraintViolation(e)) {
                // Answered 409 in the reader's language (#8569), as the refusal of a counted reference is.
                throw repository.referencedByOthers();
            }
            throw e;
        }
    }

    /** Whether a persistence failure is (caused by) a database constraint violation. */
    private static boolean isConstraintViolation(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            String type = cause.getClass().getName();
            if (type.contains("ConstraintViolation") || type.contains("DataIntegrityViolation")) {
                return true;
            }
        }
        return false;
    }

    private List<InvoiceLineEntity> runFilter(Map<String, Object> filter) {
        Map<String, Object> params = new LinkedHashMap<>();
        String where = filterWhere(filter, params);
        // A list sorted by one of its columns (dirigible #9273) reads its page in that order, the key
        // after it so that a page means the same rows on every call.
        Object sort = filter == null ? null : filter.get("$sort");
        String orderBy;
        if (sort != null && !String.valueOf(sort).isBlank()) {
            orderBy = "e." + requireKnownField(String.valueOf(sort))
                    + ("desc".equalsIgnoreCase(String.valueOf(filter.get("$order"))) ? " desc" : " asc")
                    + ", e.Id";
        } else {
            // a stable order, so that a page of the result means the same rows on every call
            orderBy = "e.Id";
            if (filter != null && filter.get("$labelOrder") instanceof Map<?, ?> label) {
                orderBy = labelOrder(label, params, orderBy);
            }
        }
        // The page the caller asked for, in the body next to the conditions (dirigible #7982): the
        // shell's report widgets ask for $limit 1 or 5 and were handed every matching row. On a
        // multilingual entity the condition and the order read the caller's language (#9165).
        return repository.findWhere(where, params, orderBy, pageParameter(filter, "$limit", -1), pageParameter(filter, "$offset", 0));
    }

    /**
     * The {@code $limit} / {@code $offset} of a search body - a number or a numeric string.
     */
    private static int pageParameter(Map<String, Object> filter, String key, int absent) {
        Object value = filter == null ? null : filter.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid " + key + ": " + text);
            }
        }
        return absent;
    }

    /**
     * The condition of a search body's {@code equals}, {@code conditions} and {@code anyOf}, over the
     * alias {@code e}, binding their values into {@code params} - shared by the search and its count.
     * The conditions all hold; of the {@code anyOf} conditions one does - a list's search box, which
     * looks for the typed text in every column it shows (dirigible #9273). Empty when the body has
     * none.
     */
    private String filterWhere(Map<String, Object> filter, Map<String, Object> params) {
        StringBuilder hql = new StringBuilder();
        boolean first = true;
        if (filter != null && filter.get("equals") instanceof Map<?, ?> equals) {
            for (Map.Entry<?, ?> entry : equals.entrySet()) {
                String field = requireKnownField(String.valueOf(entry.getKey()));
                String paramName = "p" + params.size();
                hql.append(first ? "e." : " and e.").append(field).append(" = :").append(paramName);
                params.put(paramName, coerceValue(field, entry.getValue()));
                first = false;
            }
        }
        if (filter != null && filter.get("conditions") instanceof List<?> conditions) {
            for (Object raw : conditions) {
                hql.append(first ? "" : " and ").append(conditionClause(raw, params));
                first = false;
            }
        }
        if (filter != null && filter.get("anyOf") instanceof List<?> anyOf && !anyOf.isEmpty()) {
            StringBuilder any = new StringBuilder();
            for (Object raw : anyOf) {
                any.append(any.length() == 0 ? "(" : " or ").append(conditionClause(raw, params));
            }
            hql.append(first ? "" : " and ").append(any).append(")");
        }
        return hql.toString();
    }

    /** One condition of a search body as an HQL predicate, its value bound into {@code params}. */
    private static String conditionClause(Object raw, Map<String, Object> params) {
        if (!(raw instanceof Map<?, ?> condition)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid filter condition");
        }
        String field = requireKnownField(String.valueOf(condition.get("propertyName")));
        String operator = String.valueOf(condition.get("operator")).toUpperCase(Locale.ROOT);
        Object value = condition.get("value");
        String paramName = "p" + params.size();
        String clause = switch (operator) {
            case "EQ" -> "e." + field + " = :" + paramName;
            case "IN" -> {
                if (!(value instanceof Collection<?>)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "IN value must be a list for field: " + field);
                }
                yield "e." + field + " in (:" + paramName + ")";
            }
            case "LIKE" -> "e." + field + " like :" + paramName;
            // A case-insensitive substring of a text field - what a relation picker over a large
            // table searches its target by as the user types (dirigible #8343).
            case "CONTAINS" -> "lower(e." + field + ") like :" + paramName + " escape '!'";
            // A half-open range [from, to) - what the slot picker asks for the days it shows (#7837).
            case "GTE" -> "e." + field + " >= :" + paramName;
            case "LT" -> "e." + field + " < :" + paramName;
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported operator: " + operator);
        };
        params.put(paramName, switch (operator) {
            case "IN" -> value;
            case "CONTAINS" -> containsPattern(field, value);
            default -> coerceValue(field, value);
        });
        return clause;
    }

    /**
     * The order a relation picker reads a page of its options in (dirigible #9622, #9629): of the rows
     * matching the text typed into it, the one whose label is that text first, then those whose label
     * starts with it, then the rest; within that by label, ignoring case, unless the picker lists the
     * rows in {@code declared}, the entity's own order. On a multilingual entity the label is the
     * translated one. The typed text is bound into {@code params}, its wildcards taken literally.
     */
    private static String labelOrder(Map<?, ?> label, Map<String, Object> params, String declared) {
        String field = String.valueOf(label.get("propertyName"));
        boolean text = isTextField(requireKnownField(field));
        String expression = text ? "lower(e." + field + ")" : "e." + field;
        StringBuilder order = new StringBuilder();
        String match = label.get("match") == null ? "" : String.valueOf(label.get("match"))
                                                               .trim()
                                                               .toLowerCase(Locale.ROOT);
        if (text && !match.isEmpty()) {
            order.append("case when ").append(expression).append(" = :labelText then 0 when ")
                 .append(expression).append(" like :labelPrefix escape '!' then 1 else 2 end, ");
            params.put("labelText", match);
            params.put("labelPrefix", escapeLike(match) + "%");
        }
        if (Boolean.TRUE.equals(label.get("sort"))) {
            order.append(expression).append(", ");
        }
        return order.append(declared)
                    .toString();
    }

    /** Whether a filter field holds text. */
    private static boolean isTextField(String field) {
        try {
            return InvoiceLineEntity.class.getField(field)
                                      .getType() == String.class;
        } catch (NoSuchFieldException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown filter field: " + field, e);
        }
    }

    /**
     * The LIKE pattern of a CONTAINS condition: the value lower-cased, its wildcards escaped, between
     * two {@code %}. Only a text field can be matched this way.
     */
    private static String containsPattern(String field, Object value) {
        if (!isTextField(field)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "CONTAINS needs a text field: " + field);
        }
        return "%" + escapeLike(value == null ? "" : String.valueOf(value)
                                                           .toLowerCase(Locale.ROOT))
                + "%";
    }

    /** A text with its LIKE wildcards escaped with {@code !}. */
    private static String escapeLike(String text) {
        return text.replace("!", "!!")
                   .replace("%", "!%")
                   .replace("_", "!_");
    }

    private static String requireKnownField(String field) {
        if (!FILTER_FIELDS.contains(field)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown filter field: " + field);
        }
        return field;
    }

    // Coerce a JSON-sourced filter value to the entity property's Java type so Hibernate can bind it.
    // Date/timestamp filters arrive as ISO strings and must become LocalDate/LocalDateTime/Instant,
    // else binding fails with "argument [2026-07-01] is not assignable to java.time.LocalDate". Reflects
    // the entity field type (the field is already validated against FILTER_FIELDS). LIKE/string values
    // and already-typed numbers pass through unchanged.
    private static Object coerceValue(String field, Object value) {
        if (!(value instanceof String s) || s.isBlank()) {
            return value;
        }
        try {
            Class<?> type = InvoiceLineEntity.class.getField(field)
                                                    .getType();
            if (type == java.time.LocalDate.class) {
                return java.time.LocalDate.parse(s);
            }
            if (type == java.time.LocalDateTime.class) {
                return java.time.LocalDateTime.parse(s);
            }
            if (type == java.time.Instant.class) {
                return java.time.Instant.parse(s);
            }
            if (type == Integer.class) {
                return Integer.valueOf(s);
            }
            if (type == Long.class) {
                return Long.valueOf(s);
            }
            if (type == java.math.BigDecimal.class) {
                return new java.math.BigDecimal(s);
            }
            if (type == Double.class) {
                return Double.valueOf(s);
            }
            if (type == Boolean.class || type == boolean.class) {
                return Boolean.valueOf(s);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Unknown field or unparseable value: leave as-is and let Hibernate's validator report it.
        }
        return value;
    }

    private void checkPermissions(String op) {
        if (!("write".equals(op) ? mayWrite() : mayRead())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    /** The read gate every read endpoint applies - and what GET /access answers as {@code read}. */
    private static boolean mayRead() {
        return isInAnyRole("sample-intent-money.InvoiceLine.InvoiceLineReadOnly") || isInAnyRole("sample-intent-money.InvoiceLine.InvoiceLineFullAccess");
    }

    /** The write gate every write endpoint applies - and what GET /access answers as {@code write}. */
    private static boolean mayWrite() {
        return isInAnyRole("sample-intent-money.InvoiceLine.InvoiceLineFullAccess");
    }

    /**
     * Drops the primary key a create carried (#8103): the database assigns it, so the row is created
     * under a new key and the answer names it. Kept, a key under the IDENTITY strategy turned the insert
     * into a merge of a detached entity - a 500; honoured, it would leave the sequence behind it for the
     * next ordinary create. Dropped before the checks, which tell this row from a stored one by its key:
     * a client's key would hide a duplicate from the soft duplicate check and a single flag's holder
     * from the takeover.
     */
    private static void dropClientPrimaryKey(InvoiceLineEntity entity) {
        if (entity.Id != null) {
            LOG.warn("A create of InvoiceLine carried its primary key Id={} - discarded. The key is"
                    + " assigned by the database, never from the request.", entity.Id);
            entity.Id = null;
        }
    }

    /**
     * Drops the system-owned columns a create carried (#7549): the readOnly fields, the roll-up and
     * aggregate targets, ProcessId(s), a label's Name - what update() preserves from the stored row.
     * The platform or a system writer fills them on create, never the request. Reported like
     * update()'s discard (#6937), so a client computing its own value for one of them is told rather
     * than silently ignored; a date is dropped but not reported, its round-trip being lossy.
     *
     * <p>
     * This lives on the REST surface and NOT in the repository's save() on purpose: save() is the
     * create path of every system writer - the attachment upload, the snapshot mint, a create-from, a
     * posting - and those assign exactly these columns by design (#7620).
     */
    private static void dropSystemOwnedOnCreate(InvoiceLineEntity entity) {
        java.util.List<String> discarded = new java.util.ArrayList<>();
        if (entity.VatAmount != null) {
            discarded.add("VatAmount=" + entity.VatAmount);
        }
        entity.VatAmount = null;
        if (!discarded.isEmpty()) {
            LOG.warn("A create of InvoiceLine carried system-owned {} - discarded. These columns are filled by"
                    + " the platform or a system writer, never from the request.", discarded);
        }
    }

    // Public so a process task's write-back (the generated <Process><Step>Write delegate) holds the
    // reviewer's edits to exactly these rules and messages before it writes them (#7552).
    public static void validate(InvoiceLineEntity entity) {
        if (entity.Description == null || org.eclipse.dirigible.sdk.db.Normalize.isBlank(entity.Description)) {
            throw org.eclipse.dirigible.sdk.db.FieldRefusals.required("sample-intent-money:money-model", "Description", "Description", "sample-intent-money:money-model.t.INVOICE_LINE_DESCRIPTION");
        }
        if (entity.Description.length() > 200) {
            throw org.eclipse.dirigible.sdk.db.FieldRefusals.tooLong("sample-intent-money:money-model", "Description", "Description", "sample-intent-money:money-model.t.INVOICE_LINE_DESCRIPTION", 200);
        }
        if (entity.Quantity == null) {
            throw org.eclipse.dirigible.sdk.db.FieldRefusals.required("sample-intent-money:money-model", "Quantity", "Quantity", "sample-intent-money:money-model.t.INVOICE_LINE_QUANTITY");
        }
        if (entity.UnitPrice == null) {
            throw org.eclipse.dirigible.sdk.db.FieldRefusals.required("sample-intent-money:money-model", "UnitPrice", "UnitPrice", "sample-intent-money:money-model.t.INVOICE_LINE_UNIT_PRICE");
        }
        if (entity.VatRate == null) {
            throw org.eclipse.dirigible.sdk.db.FieldRefusals.required("sample-intent-money:money-model", "VatRate", "VatRate", "sample-intent-money:money-model.t.INVOICE_LINE_VAT_RATE");
        }
    }

    /**
     * Whether the caller holds ANY of a comma-separated role list. One role name is what the entity
     * modeler's per-property read/write role and the convention-derived entity gates carry; a gate the
     * intent's `permissions[].can:` tokens authorized, and the intent's `visibleTo: [A, B]`
     * allow-list, arrive here as "A,B" and holding either of them is enough.
     */
    private static boolean isInAnyRole(String roles) {
        for (String role : roles.split(",")) {
            String name = role.trim();
            if (!name.isEmpty() && UserFacade.isInRole(name)) {
                return true;
            }
        }
        return false;
    }
}
