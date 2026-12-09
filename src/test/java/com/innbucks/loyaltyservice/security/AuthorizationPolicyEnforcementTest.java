package com.innbucks.loyaltyservice.security;

import com.innbucks.loyaltyservice.testsupport.SpendGateCallGraph;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.asm.Type;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Authorization goes through one policy, and forgetting it fails the build
 * (2026-12-09).
 *
 * <p>Every hole of the 2026-12-08 review was one endpoint forgetting, or
 * getting wrong, an ownership check. {@link AccessPolicy} now holds every
 * per-resource rule; this test makes the omission impossible to ship: it walks
 * every handler of every {@code @RestController} (reflection, as
 * {@code SwaggerResponseCodeUniquenessTest} does) and asks the bytecode call
 * graph ({@link SpendGateCallGraph}, as {@code EligibilityDeferralWiringTest}
 * and {@code FraudEvidenceWiringTest} do) whether it can reach an
 * {@link AccessPolicy.Decision}. A handler that cannot must carry
 * {@link NoResourceCheck} with its reason.
 *
 * <p>The graph is a reachability over-approximation (a decision in any branch
 * counts), so this catches the endpoint with no decision at all, which is the
 * shape every review finding had. It does not prove the decision is the right
 * one; the policy's own tests and each feature's tests do that.
 */
class AuthorizationPolicyEnforcementTest {

    private static final String POLICY = Type.getInternalName(AccessPolicy.class);
    private static final String DECISION = Type.getDescriptor(AccessPolicy.Decision.class);
    private static final String REDACTION = Type.getDescriptor(AccessPolicy.Redaction.class);

    private static SpendGateCallGraph graph;
    private static Set<String> reachesDecision;

    @BeforeAll
    static void buildGraph() throws IOException {
        graph = SpendGateCallGraph.ofMainClasses();
        reachesDecision = graph.reachingMethodsAnnotated(POLICY, DECISION);
    }

    @Test
    void everyHandlerReachesThePolicy_orSaysWhyItHasNoResourceToCheck() {
        List<String> unclassified = new ArrayList<>();
        List<String> blankReasons = new ArrayList<>();
        for (Method handler : handlers()) {
            NoResourceCheck exemption = exemptionOf(handler);
            if (exemption != null) {
                if (exemption.value() == null || exemption.value().isBlank()) {
                    blankReasons.add(name(handler));
                }
                continue;
            }
            if (!reachesDecision.contains(key(handler))) {
                unclassified.add(name(handler));
            }
        }
        assertThat(blankReasons)
                .as("@NoResourceCheck needs a reason")
                .isEmpty();
        assertThat(unclassified)
                .as("These handlers reach no AccessPolicy decision. Check the merchant, shop, account, "
                        + "voucher or phone they act on through AccessPolicy (directly or through a helper "
                        + "that delegates to it, such as MerchantAuthz or UserService.requireCallerOwns), "
                        + "or, if there is genuinely nothing per-resource to decide, annotate the handler "
                        + "@NoResourceCheck(\"<why>\").")
                .isEmpty();
    }

    @Test
    void anExemptHandler_reachesNoDecision_soTheExemptionListStaysTrue() {
        List<String> stale = new ArrayList<>();
        for (Method handler : handlers()) {
            if (handler.isAnnotationPresent(NoResourceCheck.class) && reachesDecision.contains(key(handler))) {
                stale.add(name(handler));
            }
        }
        assertThat(stale)
                .as("These handlers carry @NoResourceCheck but reach an AccessPolicy decision: drop the "
                        + "exemption")
                .isEmpty();
    }

    @Test
    void everyPublicPolicyMethod_isExactlyADecisionOrARedaction() {
        List<String> wrong = new ArrayList<>();
        for (Method m : AccessPolicy.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers()) || m.isSynthetic()) {
                continue;
            }
            boolean decision = m.isAnnotationPresent(AccessPolicy.Decision.class);
            boolean redaction = m.isAnnotationPresent(AccessPolicy.Redaction.class);
            if (decision == redaction) {
                wrong.add(m.getName());
            }
        }
        assertThat(wrong).as("each public AccessPolicy method is @Decision or @Redaction, not both").isEmpty();
        assertThat(graph.annotatedMethods(POLICY, DECISION)).isNotEmpty();
        assertThat(graph.annotatedMethods(POLICY, REDACTION)).isNotEmpty();
    }

    /**
     * A redaction runs in the mappers every response goes through. If one called
     * a decision, every handler that returns a voucher would count as checked.
     */
    @Test
    void noRedaction_reachesADecision() {
        Set<String> redactions = graph.annotatedMethods(POLICY, REDACTION);
        Set<String> leaking = new TreeSet<>(redactions);
        leaking.retainAll(reachesDecision);
        assertThat(leaking).isEmpty();
    }

    /**
     * The TEMPORARY exemptions: handlers that read or act tenant-wide where they
     * should narrow to the caller, each a documented gap. The set may only
     * shrink: fixing one removes it here; nothing new is ever added.
     */
    private static final Set<String> KNOWN_GAPS = Set.of(
            "LoyaltyUserAdminController.unblock",
            "MerchantController.feeAudit",
            "MerchantController.list",
            "ReportingController.pointsForUser",
            "ReportingController.pointsForUserByPhone",
            "RuleController.list",
            "RuleController.listCampaigns");

    @Test
    void theKnownGaps_areExactlyThese_andOnlyShrink() {
        Set<String> gaps = new TreeSet<>();
        for (Method handler : handlers()) {
            NoResourceCheck exemption = exemptionOf(handler);
            if (exemption != null && exemption.knownGap()) {
                gaps.add(name(handler));
            }
        }
        assertThat(gaps).isEqualTo(new TreeSet<>(KNOWN_GAPS));
    }

    /**
     * The mechanism, on two stand-in controllers: one whose handler goes through
     * MerchantAuthz (and so reaches the policy), one that forgot.
     */
    @Test
    void theGraph_seesAHandlerThroughAHelper_andCatchesOneThatForgot() throws IOException {
        SpendGateCallGraph g = SpendGateCallGraph.ofMainClasses()
                .addClass(Checked.class, true)
                .addClass(Forgot.class, true);
        Set<String> reaches = g.reachingMethodsAnnotated(POLICY, DECISION);
        assertThat(reaches).contains(key(method(Checked.class)));
        assertThat(reaches).doesNotContain(key(method(Forgot.class)));
    }

    static final class Checked {
        public Object handle(MerchantAuthz authz, java.util.UUID tenant, java.util.UUID merchant) {
            return authz.requireCallerAdministersMerchant(tenant, merchant);
        }
    }

    static final class Forgot {
        public Object handle(MerchantAuthz authz, java.util.UUID tenant, java.util.UUID merchant) {
            return merchant;
        }
    }

    private static Method method(Class<?> c) {
        return Arrays.stream(c.getDeclaredMethods()).filter(m -> m.getName().equals("handle")).findFirst()
                .orElseThrow();
    }

    /** The test is only as good as its handler count: it must see them all. */
    @Test
    void itSeesTheHandlers() {
        assertThat(handlers()).hasSizeGreaterThan(150);
        assertThat(handlers()).anySatisfy(m -> assertThat(m.getName()).isEqualTo("markViewed"));
    }

    // ------------------------------------------------------------------

    private static NoResourceCheck exemptionOf(Method handler) {
        NoResourceCheck onMethod = handler.getAnnotation(NoResourceCheck.class);
        return onMethod != null ? onMethod : handler.getDeclaringClass().getAnnotation(NoResourceCheck.class);
    }

    private static String key(Method m) {
        return Type.getInternalName(m.getDeclaringClass()) + "." + m.getName() + Type.getMethodDescriptor(m);
    }

    private static String name(Method m) {
        return m.getDeclaringClass().getSimpleName() + "." + m.getName();
    }

    /** Every request-mapped method declared on a {@code @RestController} of the build. */
    static List<Method> handlers() {
        List<Method> out = new ArrayList<>();
        for (Class<?> c : controllers()) {
            Arrays.stream(c.getDeclaredMethods())
                    .filter(m -> !m.isSynthetic() && !m.isBridge())
                    .filter(m -> AnnotatedElementUtils.hasAnnotation(m, RequestMapping.class))
                    .sorted((a, b) -> key(a).compareTo(key(b)))
                    .forEach(out::add);
        }
        return out;
    }

    private static List<Class<?>> controllers() {
        Path classes;
        try {
            Path root = Path.of(AuthorizationPolicyEnforcementTest.class
                    .getProtectionDomain().getCodeSource().getLocation().toURI());
            classes = root.resolveSibling("classes");
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
        assertThat(Files.isDirectory(classes)).as("compiled main classes at %s", classes).isTrue();
        List<Class<?>> found = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classes)) {
            walk.filter(p -> p.toString().endsWith(".class"))
                    .map(p -> classes.relativize(p).toString()
                            .replace(File.separatorChar, '.')
                            .replaceAll("\\.class$", ""))
                    .sorted()
                    .forEach(name -> {
                        try {
                            Class<?> c = Class.forName(name, false,
                                    AuthorizationPolicyEnforcementTest.class.getClassLoader());
                            if (c.isAnnotationPresent(RestController.class)) {
                                found.add(c);
                            }
                        } catch (Throwable ignored) {
                            // not loadable without Spring: not a controller we can inspect
                        }
                    });
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        assertThat(found).isNotEmpty();
        return found;
    }
}
