package com.innbucks.loyaltyservice.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.List;

@Configuration
public class OpenApiConfig {

    /**
     * Path prefix the public edge mounts the fleet under (e.g. {@code /foundry}
     * on dtx.innbucks.co.zw). Swagger UI resolves this server URL in the BROWSER
     * against the public origin, so it must carry the prefix even though nginx
     * strips it before the request reaches any service. Blank (the default)
     * falls back to "/" — the domain-root behavior for local dev.
     */
    @Value("${PUBLIC_API_PREFIX:}")
    private String publicApiPrefix;

    @Bean
    public OpenAPI openAPI() {
        final String securitySchemeName = "bearerAuth";

        Server server = new Server();
        server.setUrl(publicApiPrefix.isBlank() ? "/" : publicApiPrefix);
        server.setDescription("Gateway relative server");

        return new OpenAPI()
                .servers(List.of(server))
                .info(new Info()
                        .title("Loyalty & Voucher Management Platform")
                        .version("1.0.0")
                        .description("""
                                Multi-tenant Loyalty & Voucher Management Platform (LVMP).

                                **Core domains** (each grouped under its own tag below):
                                - Tenants — top-level platform tenants
                                - Merchants — branded brands/outlets that issue points & vouchers
                                - Rules & Campaigns — earn-rate rules and time-bound multipliers
                                - Transactions — earn / redeem / adjust / reverse / transfer points
                                - Vouchers — templates, issuance, redemption, anti-fraud
                                - QR — signed merchant earn / P2P transfer tokens
                                - Invoicing — periodic merchant billing
                                - Reporting — operator/tenant/merchant/user dashboards
                                - Mini-apps — SuperApp shell manifest

                                **Tenant header (required on every tenant-scoped endpoint):**
                                send either `X-Tenant-Id: <uuid>` OR `X-Tenant-Code: <slug>`. The only
                                endpoints that do NOT require a tenant header are
                                `POST /loyalty/tenants` and `GET /loyalty/tenants` (operator-level).

                                **Identity boundary:** loyalty-service does NOT own user identity.
                                Customers register and are stored in user-service. This service only
                                holds a per-tenant projection (LoyaltyUser) keyed by phone number.
                                Wallets, transactions, and vouchers all reference that projection's
                                internal UUID, NOT the user-service userId directly.
                                """))
                .addSecurityItem(new SecurityRequirement().addList(securitySchemeName))
                .components(new Components()
                        .addSecuritySchemes(securitySchemeName,
                                new SecurityScheme()
                                        .name(securitySchemeName)
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT"))
                        .addParameters("X-Tenant-Id",
                                new HeaderParameter()
                                        .name("X-Tenant-Id")
                                        .description("Tenant UUID — required on every tenant-scoped endpoint (alternative to X-Tenant-Code).")
                                        .required(false)
                                        .schema(new StringSchema().format("uuid")))
                        .addParameters("X-Tenant-Code",
                                new HeaderParameter()
                                        .name("X-Tenant-Code")
                                        .description("Tenant short code — required on every tenant-scoped endpoint (alternative to X-Tenant-Id).")
                                        .required(false)
                                        .schema(new StringSchema()))
                        .addParameters("x-api-key",
                                new HeaderParameter()
                                        .name("x-api-key")
                                        .description("Shared key for the /loyalty/public/** test surface. "
                                                + "Missing or wrong: 401. Surface enabled with no key provisioned on the cell: 503.")
                                        .required(true)
                                        .schema(new StringSchema())));
    }

    /**
     * Renders the {@code x-api-key} input field on the {@code /loyalty/public/**}
     * operations. Those carry an empty {@code @SecurityRequirements} (no bearer
     * token), which is still true — but they are NOT credential-free, and a
     * Try-it-out form with nowhere to type the key makes the whole surface look
     * broken from Swagger UI: every call comes back 401 with no hint why. Same
     * failure the tenant-header customizer above exists to fix.
     */
    @Bean
    public OperationCustomizer publicTestApiKeyOperationCustomizer() {
        return (operation, handlerMethod) -> {
            RequestMapping classMapping = handlerMethod.getBeanType().getAnnotation(RequestMapping.class);
            boolean isPublicTest = classMapping != null && classMapping.value().length > 0
                    && classMapping.value()[0].startsWith("/loyalty/public");
            if (!isPublicTest) {
                return operation;
            }
            if (!declares(operation, "x-api-key")) {
                operation.addParametersItem(new Parameter().$ref("#/components/parameters/x-api-key"));
            }
            return operation;
        };
    }

    /**
     * Attaches the {@code X-Tenant-Id} / {@code X-Tenant-Code} header
     * parameters (defined as reusable components above) to every tenant-scoped
     * operation, so Swagger UI renders actual input fields for them. Before
     * this, the components existed but were never referenced — the description
     * SAID "requires X-Tenant-Id" while the Try-it-out form gave you nowhere to
     * type it, making tenant-scoped endpoints untestable from the UI.
     *
     * <p>Skipped (no tenant header field rendered):
     * <ul>
     *   <li>{@code /loyalty/internal/**} — S2S endpoints gated by
     *       X-Internal-Token, not a tenant header;</li>
     *   <li>operations marked public with an empty method-level
     *       {@code @SecurityRequirements} (e.g. guest-checkout) — the tenant
     *       comes from the resource itself;</li>
     *   <li>{@code TenantController} — tenant discovery/creation is what you
     *       call BEFORE you have a tenant to scope by;</li>
     *   <li>operations that already declare an X-Tenant-Id parameter
     *       explicitly (no duplicates).</li>
     * </ul>
     */
    @Bean
    public OperationCustomizer tenantHeaderOperationCustomizer() {
        return (operation, handlerMethod) -> {
            Class<?> controller = handlerMethod.getBeanType();
            if ("TenantController".equals(controller.getSimpleName())) {
                return operation;
            }
            RequestMapping classMapping = controller.getAnnotation(RequestMapping.class);
            if (classMapping != null && classMapping.value().length > 0
                    && classMapping.value()[0].startsWith("/loyalty/internal")) {
                return operation;
            }
            // The public-test surface takes NO tenant header — its controller
            // resolves the tenant from the phone's own projection or the voucher
            // row, and says so. It marks itself public at the CLASS level, which
            // the method-level check below never saw, so every one of its
            // operations rendered X-Tenant-Id / X-Tenant-Code fields that the
            // endpoint ignores. Skip it by prefix, the same way the internal
            // surface is skipped: a field the FE fills in and we discard is a
            // doc that lies.
            if (classMapping != null && classMapping.value().length > 0
                    && classMapping.value()[0].startsWith("/loyalty/public")) {
                return operation;
            }
            io.swagger.v3.oas.annotations.security.SecurityRequirements publicMarker =
                    handlerMethod.getMethodAnnotation(
                            io.swagger.v3.oas.annotations.security.SecurityRequirements.class);
            if (publicMarker != null && publicMarker.value().length == 0) {
                return operation;
            }
            if (!declares(operation, "X-Tenant-Id")) {
                operation.addParametersItem(new Parameter().$ref("#/components/parameters/X-Tenant-Id"));
                operation.addParametersItem(new Parameter().$ref("#/components/parameters/X-Tenant-Code"));
            }
            return operation;
        };
    }

    /**
     * FC-81: documents the refusals the request bounds add to every operation,
     * with the real code and message, instead of on ~150 handlers by hand:
     * <ul>
     *   <li>every operation with a non-multipart request body: {@code 413}
     *       {@code "413 CONTENT_TOO_LARGE"} ({@code RequestBodyLimitFilter});</li>
     *   <li>every operation whose body carries a decimal: a {@code 400}
     *       example "Number out of range" naming that field
     *       ({@link RequestNumberBounds});</li>
     *   <li>every operation that takes a {@code Pageable}: a {@code 400}
     *       example "Unknown sort" ({@code RepositorySortGuard}).</li>
     * </ul>
     * Examples are ADDED to an existing {@code 400} (never a second 400 block,
     * which OpenAPI would drop) and a declared 413 is left alone.
     */
    @Bean
    public OperationCustomizer requestBoundsOperationCustomizer(
            @Value("${loyalty.http.max-request-body-bytes:" + RequestBodyLimitFilter.DEFAULT_MAX_BYTES + "}")
            long maxBodyBytes) {
        return (operation, handlerMethod) -> {
            java.lang.reflect.Parameter[] params = handlerMethod.getMethod().getParameters();
            Class<?> bodyType = null;
            boolean paged = false;
            for (java.lang.reflect.Parameter param : params) {
                if (param.isAnnotationPresent(org.springframework.web.bind.annotation.RequestBody.class)) {
                    bodyType = param.getType();
                }
                if (org.springframework.data.domain.Pageable.class.isAssignableFrom(param.getType())) {
                    paged = true;
                }
            }
            boolean multipart = operation.getRequestBody() != null && operation.getRequestBody().getContent() != null
                    && operation.getRequestBody().getContent().keySet().stream()
                            .anyMatch(type -> type.startsWith("multipart/"));
            if (bodyType != null && !multipart) {
                ensureResponse(operation, "413", "The request body is larger than the service reads.")
                        .getContent().get("application/json")
                        .addExamples("Body too large", new io.swagger.v3.oas.models.examples.Example().value(
                                "{\n  \"code\": \"413 CONTENT_TOO_LARGE\",\n  \"message\": \""
                                        + RequestBodyLimitFilter.message(maxBodyBytes)
                                        + "\",\n  \"data\": null\n}"));
                String decimalField = firstDecimalField(bodyType, 0);
                if (decimalField != null) {
                    ensureResponse(operation, "400", "Bad request.").getContent().get("application/json")
                            .addExamples("Number out of range", new io.swagger.v3.oas.models.examples.Example()
                                    .value("{\n  \"code\": \"400 BAD_REQUEST\",\n  \"message\": "
                                            + "\"Validation failed\",\n  \"data\": { \"" + decimalField
                                            + "\": \"" + RequestNumberBounds.MESSAGE + "\" }\n}"));
                }
            }
            if (paged) {
                ensureResponse(operation, "400", "Bad request.").getContent().get("application/json")
                        .addExamples("Unknown sort", new io.swagger.v3.oas.models.examples.Example().value(
                                "{\n  \"code\": \"400 BAD_REQUEST\",\n  \"message\": \"Validation failed\",\n"
                                        + "  \"data\": { \"sort\": \"" + RepositorySortGuard.SORT_REFUSED
                                        + "\" }\n}"));
            }
            return operation;
        };
    }

    /** The operation's response for {@code status}, created with a JSON content when absent. */
    private static io.swagger.v3.oas.models.responses.ApiResponse ensureResponse(
            io.swagger.v3.oas.models.Operation operation, String status, String description) {
        if (operation.getResponses() == null) {
            operation.setResponses(new io.swagger.v3.oas.models.responses.ApiResponses());
        }
        io.swagger.v3.oas.models.responses.ApiResponse response = operation.getResponses().get(status);
        if (response == null) {
            response = new io.swagger.v3.oas.models.responses.ApiResponse().description(description);
            operation.getResponses().addApiResponse(status, response);
        }
        if (response.getContent() == null) {
            response.setContent(new io.swagger.v3.oas.models.media.Content());
        }
        if (response.getContent().get("application/json") == null) {
            response.getContent().addMediaType("application/json",
                    new io.swagger.v3.oas.models.media.MediaType()
                            .schema(new io.swagger.v3.oas.models.media.Schema<>()
                                    .$ref("#/components/schemas/ApiResult")));
        }
        return response;
    }

    /** The first {@code BigDecimal} field of a request body type, as its JSON path, or null. */
    static String firstDecimalField(Class<?> type, int depth) {
        if (type == null || depth > 3 || type.isPrimitive() || type.getName().startsWith("java.")) {
            return null;
        }
        java.lang.reflect.RecordComponent[] components = type.getRecordComponents();
        if (components == null) {
            return null;
        }
        for (java.lang.reflect.RecordComponent c : components) {
            if (c.getType() == java.math.BigDecimal.class) {
                return c.getName();
            }
        }
        for (java.lang.reflect.RecordComponent c : components) {
            Class<?> nested = c.getType();
            String suffix = "";
            if (java.util.Collection.class.isAssignableFrom(nested)
                    && c.getGenericType() instanceof java.lang.reflect.ParameterizedType pt
                    && pt.getActualTypeArguments()[0] instanceof Class<?> element) {
                nested = element;
                suffix = "[0]";
            }
            String inner = firstDecimalField(nested, depth + 1);
            if (inner != null) {
                return c.getName() + suffix + "." + inner;
            }
        }
        return null;
    }

    /**
     * True when the operation already carries the named header — declared
     * inline (a named parameter) OR as a {@code $ref} to the component. The
     * refs these customizers add have a null name, so matching on name alone
     * never sees them, and a second customizer pass over the same operation
     * stacks a duplicate field.
     */
    private static boolean declares(io.swagger.v3.oas.models.Operation operation, String header) {
        if (operation.getParameters() == null) {
            return false;
        }
        String ref = "#/components/parameters/" + header;
        return operation.getParameters().stream()
                .anyMatch(p -> header.equals(p.getName()) || ref.equals(p.get$ref()));
    }
}
