package com.innbucks.loyaltyservice.service;

import com.innbucks.loyaltyservice.dto.Dtos;
import com.innbucks.loyaltyservice.entity.Merchant;
import com.innbucks.loyaltyservice.entity.Shop;
import com.innbucks.loyaltyservice.exception.LoyaltyException;
import com.innbucks.loyaltyservice.repository.ShopRepository;
import com.innbucks.loyaltyservice.security.MerchantAuthz;
import com.innbucks.loyaltyservice.util.HtmlSanitizer;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@Transactional
public class ShopService {

    /**
     * Upper bound on rows accepted in a single bulk upload. Protects the
     * service from a 500MB CSV holding a thread for minutes. A single
     * merchant launching 9 African markets at once is ~hundreds of
     * outlets, so 5000 is comfortably above any realistic onboarding
     * batch but still cheap to reject the pathological case.
     */
    private static final int MAX_BULK_ROWS = 5000;

    private final ShopRepository shops;
    private final MerchantService merchants;
    private final MerchantAuthz merchantAuthz;
    private final TransactionTemplate txTemplate;

    public ShopService(ShopRepository shops, MerchantService merchants, MerchantAuthz merchantAuthz,
                       PlatformTransactionManager txManager) {
        this.shops = shops;
        this.merchants = merchants;
        this.merchantAuthz = merchantAuthz;
        // Each row of a bulk upload runs in its own (default-propagation)
        // tx via this template — a failure on row N rolls back only row N.
        this.txTemplate = new TransactionTemplate(txManager);
    }

    public Dtos.ShopResponse create(UUID tenantId, Dtos.ShopRequest req) {
        Merchant m = requireMerchantWrite(tenantId, req.merchantId());

        // Duplicate-name guard: a merchant can't have two shops with the same
        // name (case-insensitive). Trim first so " Avondale" and "Avondale" collide.
        String name = req.name() == null ? "" : req.name().trim();
        // Printed in the till's guest-checkout message ("Thanks for shopping at
        // {name}"): never a link (2026-12-16).
        com.innbucks.loyaltyservice.util.PersonNames.refuseLink("name", name);
        if (shops.existsByMerchantIdAndNameIgnoreCase(m.getId(), name)) {
            throw LoyaltyException.conflict("SHOP_NAME_TAKEN",
                    "A shop with that name already exists for this merchant.");
        }

        Shop s = new Shop();
        s.setTenantId(tenantId);
        s.setMerchantId(m.getId());
        // Strip any HTML from the free-text fields before persisting (stored-XSS
        // hardening). Dedup above still runs on the raw trimmed name; stripAll is
        // a no-op on legitimate names, so the guard is unchanged for real input.
        s.setName(HtmlSanitizer.stripAll(name));
        s.setAddress(HtmlSanitizer.stripAll(req.address()));
        shops.save(s);
        return toResponse(s);
    }

    /**
     * The shops the CALLER may see, not every shop in the tenant.
     *
     * <p>Shop staff carry the shop and merchant they belong to on their token
     * ({@code shopId} / {@code merchantId}, one of each — user-service stores a
     * single {@code loyalty_shop_id} per account). This list used to ignore both
     * and return the whole tenant, so a shop admin's picker offered other
     * merchants' outlets that every shop-scoped write then refused, and a
     * cashier had no way to read their own shop at all. Now:
     * <ul>
     *   <li>a token naming a shop sees exactly that shop;</li>
     *   <li>a token naming only a merchant sees that merchant's shops;</li>
     *   <li>everyone else sees the shops of the merchants it may read
     *       ({@link MerchantAuthz#readableMerchants}, FC-96): every shop for
     *       SUPER_ADMIN, TENANT_ADMIN, PLATFORM_ADMIN and read-only platform
     *       access; a merchant admin, its own business's shops. A tenant holds
     *       merchants of several businesses, and a merchant admin used to list
     *       every one of their outlets.</li>
     * </ul>
     * A {@code merchantFilter} outside the caller's scope narrows to nothing
     * (an empty page), the way a filter does — it is not an error.
     */
    @Transactional(readOnly = true)
    public Page<Dtos.ShopResponse> list(UUID tenantId, UUID merchantFilter, Pageable pageable) {
        UUID callerShop = callerShopScope();
        if (callerShop != null) {
            return shops.findById(callerShop)
                    .filter(s -> s.getTenantId().equals(tenantId))
                    .filter(s -> merchantFilter == null || merchantFilter.equals(s.getMerchantId()))
                    .<Page<Dtos.ShopResponse>>map(s -> new PageImpl<>(List.of(toResponse(s)), pageable, 1))
                    .orElseGet(() -> Page.empty(pageable));
        }
        UUID callerMerchant = callerMerchantScope();
        UUID effectiveFilter = merchantFilter;
        if (callerMerchant != null) {
            if (merchantFilter != null && !merchantFilter.equals(callerMerchant)) {
                return Page.empty(pageable);
            }
            effectiveFilter = callerMerchant;
        }
        if (callerMerchant == null) {
            // No merchant on the token (a merchant admin, tenant roles, platform
            // staff): the merchants it may read, null = all of them (FC-96).
            java.util.Set<UUID> readable = merchantAuthz.readableMerchants(tenantId);
            if (readable != null) {
                if (effectiveFilter != null) {
                    if (!readable.contains(effectiveFilter)) {
                        return Page.empty(pageable);
                    }
                } else {
                    // Empty means nothing, never everything (no IN ()).
                    return readable.isEmpty() ? Page.empty(pageable)
                            : shops.findByTenantIdAndMerchantIdIn(tenantId, readable, pageable)
                                    .map(ShopService::toResponse);
                }
            }
        }
        Page<Shop> page = effectiveFilter == null
                ? shops.findByTenantId(tenantId, pageable)
                : shops.findByTenantIdAndMerchantId(tenantId, effectiveFilter, pageable);
        return page.map(ShopService::toResponse);
    }

    /** A merchant's shops, narrowed to the caller's own shop when their token
     *  names one. Naming a merchant other than the token's is refused, since
     *  the merchant is the resource being asked for, not a filter. */
    @Transactional(readOnly = true)
    public List<Dtos.ShopResponse> listForMerchant(UUID tenantId, UUID merchantId) {
        UUID callerMerchant = callerMerchantScope();
        if (callerMerchant != null && !callerMerchant.equals(merchantId)) {
            throw notMerchantOwner();
        }
        Merchant m = merchants.requireMerchant(tenantId, merchantId);
        // A merchant admin reads only its own business's merchants (FC-96):
        // the same rule as the shop list, the same 403 a pinned caller gets.
        if (callerMerchant == null && !merchantAuthz.callerMayRead(m)) {
            throw notMerchantOwner();
        }
        UUID callerShop = callerShopScope();
        return shops.findByTenantIdAndMerchantId(tenantId, merchantId).stream()
                .filter(s -> callerShop == null || callerShop.equals(s.getId()))
                .map(ShopService::toResponse).toList();
    }

    /**
     * Unscoped read by id, for server-side callers that apply their own
     * ownership rule with their own error codes (guest checkout).
     * {@code GET /loyalty/shops/{id}} uses {@link #getForCaller} instead.
     */
    @Transactional(readOnly = true)
    public Dtos.ShopResponse get(UUID tenantId, UUID shopId) {
        return toResponse(requireShop(tenantId, shopId));
    }

    /** {@link #get} for the caller: a token naming a shop reads only that
     *  shop, and a token naming a merchant reads only that merchant's shops —
     *  the same pins {@code MerchantAuthz} applies elsewhere. */
    @Transactional(readOnly = true)
    public Dtos.ShopResponse getForCaller(UUID tenantId, UUID shopId) {
        Shop s = requireShop(tenantId, shopId);
        UUID callerShop = callerShopScope();
        if (callerShop != null && !callerShop.equals(s.getId())) {
            throw LoyaltyException.forbidden("NOT_SHOP_MEMBER", "You can only access shops you are assigned to.");
        }
        UUID callerMerchant = callerMerchantScope();
        if (callerMerchant != null && !callerMerchant.equals(s.getMerchantId())) {
            throw notMerchantOwner();
        }
        // No merchant on the token: a merchant admin reads only its own
        // business's shops (FC-96); every-merchant readers pass.
        if (callerMerchant == null && callerShop == null
                && !merchantAuthz.callerMayRead(merchants.requireMerchant(tenantId, s.getMerchantId()))) {
            throw notMerchantOwner();
        }
        return toResponse(s);
    }

    /** The shop the caller's token pins them to, or null. SUPER_ADMIN is never
     *  pinned, matching MerchantAuthz. */
    private static UUID callerShopScope() {
        return com.innbucks.loyaltyservice.security.AccessPolicy.shopPin();
    }

    private static UUID callerMerchantScope() {
        return com.innbucks.loyaltyservice.security.AccessPolicy.merchantPin();
    }

    private static LoyaltyException notMerchantOwner() {
        return LoyaltyException.forbidden("NOT_MERCHANT_OWNER", "You can only act on merchants you administer.");
    }

    /**
     * Loads a shop by id WITHOUT a tenant scope. Used by the public
     * guest-checkout endpoint (TODO(demo)) where an anonymous caller has no
     * tenant membership to scope by — the shop carries its own tenantId and
     * merchantId, which the downstream checkout resolves from the shop. Uses the
     * same {@link #toResponse(Shop)} mapper as {@link #get(UUID, UUID)}.
     */
    @Transactional(readOnly = true)
    public Dtos.ShopResponse getById(UUID shopId) {
        Shop s = shops.findById(shopId).orElseThrow(() -> LoyaltyException.notFound("shop"));
        return toResponse(s);
    }

    public Dtos.ShopResponse update(UUID tenantId, UUID shopId, Dtos.ShopRequest req) {
        com.innbucks.loyaltyservice.util.PersonNames.refuseLink("name", req.name());
        Shop s = requireShopWrite(tenantId, shopId);
        s.setName(HtmlSanitizer.stripAll(req.name()));
        if (req.address() != null) s.setAddress(HtmlSanitizer.stripAll(req.address()));
        return toResponse(s);
    }

    public Dtos.ShopResponse setActive(UUID tenantId, UUID shopId, boolean active) {
        Shop s = requireShopWrite(tenantId, shopId);
        s.setStatus(active ? Shop.Status.ACTIVE : Shop.Status.INACTIVE);
        return toResponse(s);
    }

    /**
     * Who may create shops under a merchant, or bulk-upload them. These writes
     * used to check only that the merchant was in the tenant, so any SHOP_ADMIN
     * or MERCHANT_ADMIN could add outlets to a merchant they have nothing to do
     * with. Tenant-level roles keep tenant-wide reach; everyone else must
     * administer the merchant (SHOP_ADMIN by its {@code merchantId} claim,
     * MERCHANT_ADMIN by organization ownership).
     */
    private Merchant requireMerchantWrite(UUID tenantId, UUID merchantId) {
        if (com.innbucks.loyaltyservice.security.AccessPolicy.actsOnEveryMerchantOfTheTenant()) {
            return merchants.requireMerchant(tenantId, merchantId);
        }
        return merchantAuthz.requireCallerAdministersMerchant(tenantId, merchantId);
    }

    /**
     * Who may rename, activate or deactivate a shop. Same tier: a SHOP_ADMIN may
     * change only the shop on its token, a MERCHANT_ADMIN only its own
     * merchants' shops. Before this, any of them could rename or switch off a
     * competitor's outlet in the same tenant — and deactivating a shop stops
     * guest checkout there.
     */
    private Shop requireShopWrite(UUID tenantId, UUID shopId) {
        if (com.innbucks.loyaltyservice.security.AccessPolicy.actsOnEveryMerchantOfTheTenant()) {
            return requireShop(tenantId, shopId);
        }
        return merchantAuthz.requireCallerAccessesShop(tenantId, shopId);
    }

    public Shop requireShop(UUID tenantId, UUID shopId) {
        Shop s = shops.findById(shopId).orElseThrow(() -> LoyaltyException.notFound("shop"));
        if (!s.getTenantId().equals(tenantId)) {
            throw LoyaltyException.forbidden("CROSS_TENANT", "shop belongs to a different tenant");
        }
        return s;
    }

    public static Dtos.ShopResponse toResponse(Shop s) {
        return new Dtos.ShopResponse(s.getId(), s.getTenantId(), s.getMerchantId(),
                s.getName(), s.getAddress(), s.getStatus(), s.getCreatedAt());
    }

    /**
     * Bulk-upload outlets from a CSV. Each row gets its own transaction so
     * a validation failure on row 7 doesn't roll back rows 1–6. The result
     * lists every failed row with the human-readable reason, so the
     * operator can correct the source spreadsheet and re-upload only the
     * affected rows.
     *
     * <p>Expected CSV shape: a header row of {@code name,address} followed
     * by data rows. The header is matched case-insensitively and tolerates
     * extra columns (they're ignored) so a spreadsheet export with bonus
     * columns doesn't blow up. Quoted fields support embedded commas
     * ({@code "123 King George Rd, Avondale, Harare"}) and escaped quotes
     * ({@code ""}).
     *
     * <p>{@code propagation = NOT_SUPPORTED} on the outer method so the
     * inherited class-level {@code @Transactional} doesn't wrap the whole
     * call in a single tx — defeating the per-row independence we want.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Dtos.BulkShopUploadResult bulkUploadFromCsv(UUID tenantId, UUID merchantId, java.io.InputStream csv) {
        // Validate merchant scope once up front — every row of the CSV
        // attaches to the same merchant, so re-checking per row would be
        // wasted DB hits.
        Merchant m = requireMerchantWrite(tenantId, merchantId);

        List<String[]> rows;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(csv, StandardCharsets.UTF_8))) {
            rows = parseCsv(reader);
        } catch (IOException ex) {
            throw LoyaltyException.badRequest("CSV_READ_FAILED", "could not read uploaded file: " + ex.getMessage());
        }

        if (rows.isEmpty()) {
            throw LoyaltyException.badRequest("CSV_EMPTY", "uploaded file has no rows");
        }

        String[] header = rows.get(0);
        int nameCol = indexOfHeader(header, "name");
        int addressCol = indexOfHeader(header, "address");
        if (nameCol < 0) {
            throw LoyaltyException.badRequest("CSV_MISSING_HEADER",
                    "header row must contain a 'name' column (case-insensitive); got: "
                            + String.join(",", header));
        }

        int dataRowCount = rows.size() - 1;
        if (dataRowCount > MAX_BULK_ROWS) {
            throw LoyaltyException.badRequest("CSV_TOO_LARGE",
                    "upload contains " + dataRowCount + " rows; max is " + MAX_BULK_ROWS);
        }

        int created = 0;
        List<Dtos.BulkShopRowFailure> failures = new ArrayList<>();
        // Names already accepted in THIS file, lower-cased — so two rows with the
        // same name (any casing) don't both insert; the first wins and later ones
        // are marked as failed rather than creating a duplicate.
        java.util.Set<String> seenNames = new java.util.HashSet<>();
        for (int i = 1; i < rows.size(); i++) {
            // 1-based row number for human display: header is row 1, first
            // data row is row 2. Matches how spreadsheet apps number rows.
            int rowNumber = i + 1;
            String[] row = rows.get(i);
            String name = nameCol < row.length ? row[nameCol].trim() : "";
            String address = (addressCol >= 0 && addressCol < row.length)
                    ? nullIfBlank(row[addressCol].trim()) : null;

            if (name.isBlank()) {
                failures.add(new Dtos.BulkShopRowFailure(rowNumber, null, "name is required"));
                continue;
            }
            // The single create's link rule (2026-12-16), as a row failure.
            if (com.innbucks.loyaltyservice.util.PersonNames.containsLink(
                    com.innbucks.loyaltyservice.util.PersonNames.normalize(name))) {
                failures.add(new Dtos.BulkShopRowFailure(rowNumber, name,
                        "name can't contain a link or a web address"));
                continue;
            }

            // Duplicate-name guard, mirroring the single-create path: reject a row
            // whose name duplicates another row already accepted in this file OR an
            // existing shop under the merchant (both case-insensitive). No insert —
            // the row is reported as a failure so the operator can fix the source.
            if (!seenNames.add(name.toLowerCase())
                    || shops.existsByMerchantIdAndNameIgnoreCase(m.getId(), name)) {
                failures.add(new Dtos.BulkShopRowFailure(rowNumber, name, "duplicate shop name"));
                continue;
            }

            try {
                final String finalName = name;
                final String finalAddress = address;
                txTemplate.executeWithoutResult(status -> {
                    Shop s = new Shop();
                    s.setTenantId(tenantId);
                    s.setMerchantId(m.getId());
                    s.setName(HtmlSanitizer.stripAll(finalName));
                    s.setAddress(HtmlSanitizer.stripAll(finalAddress));
                    shops.save(s);
                });
                created++;
            } catch (RuntimeException ex) {
                // Capture the row-level failure without aborting the batch.
                // The transaction template already rolled back this row's
                // insert; future rows continue cleanly.
                String reason = ex.getMessage();
                failures.add(new Dtos.BulkShopRowFailure(rowNumber, name,
                        reason == null ? ex.getClass().getSimpleName() : reason));
            }
        }

        return new Dtos.BulkShopUploadResult(dataRowCount, created, failures.size(), failures);
    }

    private static int indexOfHeader(String[] header, String wanted) {
        for (int i = 0; i < header.length; i++) {
            if (wanted.equalsIgnoreCase(header[i].trim())) return i;
        }
        return -1;
    }

    private static String nullIfBlank(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    /**
     * Minimal RFC 4180-ish CSV reader: quote-aware (so commas in addresses
     * work), supports escaped quotes via {@code ""}, skips fully blank
     * lines. Deliberately doesn't pull in a CSV library — the only shape
     * we accept is shop name + address, and a stand-alone library would
     * eclipse the parser's actual surface area.
     */
    static List<String[]> parseCsv(BufferedReader reader) throws IOException {
        List<String[]> rows = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;

        int c;
        while ((c = reader.read()) != -1) {
            char ch = (char) c;
            if (inQuotes) {
                if (ch == '"') {
                    // Peek for an escaped quote (`""` -> literal `"`).
                    reader.mark(1);
                    int next = reader.read();
                    if (next == '"') {
                        field.append('"');
                    } else {
                        inQuotes = false;
                        if (next != -1) reader.reset();
                    }
                } else {
                    field.append(ch);
                }
            } else if (ch == '"') {
                inQuotes = true;
            } else if (ch == ',') {
                currentRow.add(field.toString());
                field.setLength(0);
            } else if (ch == '\n' || ch == '\r') {
                // Swallow \r\n as a single line break, and skip blank lines.
                if (ch == '\r') {
                    reader.mark(1);
                    int next = reader.read();
                    if (next != '\n' && next != -1) reader.reset();
                }
                if (!field.isEmpty() || !currentRow.isEmpty()) {
                    currentRow.add(field.toString());
                    rows.add(currentRow.toArray(new String[0]));
                    currentRow = new ArrayList<>();
                    field.setLength(0);
                }
            } else {
                field.append(ch);
            }
        }
        // Trailing line without a final \n.
        if (!field.isEmpty() || !currentRow.isEmpty()) {
            currentRow.add(field.toString());
            rows.add(currentRow.toArray(new String[0]));
        }
        return rows;
    }
}
