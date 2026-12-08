package com.innbucks.loyaltyservice.config;

import com.innbucks.loyaltyservice.exception.LoyaltyDataException;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.persistence.metamodel.Type;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.core.support.RepositoryFactoryBeanSupport;
import org.springframework.http.HttpStatus;

import java.util.Map;

/**
 * Every sort a repository is asked for names a real attribute of the
 * repository's entity, or the call is refused as {@code 400 "Validation
 * failed"} with {@code data.sort} (FC-81).
 *
 * <p>Twenty-odd list endpoints take a Spring Data {@code Pageable}, and
 * {@code ?sort=<anything>} went straight to the query: an unknown property was
 * a {@code PropertyReferenceException} (derived queries and Specifications) or a
 * Hibernate path error (a JPQL {@code @Query}), and either one fell to the
 * catch-all as a 500 with an ERROR log and a Sentry event, from any caller who
 * could open the list.
 *
 * <p>Checking at the REPOSITORY, not per endpoint, is what makes it total: every
 * paged read goes through a repository method, so a list added tomorrow is
 * covered the day it exists, and the check reads the same JPA metamodel the
 * query is built from, so it cannot drift from what the database would accept.
 * A real property still sorts exactly as before, so no client sees a change
 * unless it sent a property the entity does not have; endpoints that ignore the
 * sort (they never pass it to a repository) still ignore it.
 *
 * <ul>
 *   <li>A path is walked attribute by attribute ({@code merchant.name}); an
 *       attribute that is not there, or a step past a plain column, is
 *       refused.</li>
 *   <li>A native {@code @Query} is not checked: its sort names columns, not
 *       attributes, and none of ours takes a caller's sort.</li>
 *   <li>Rules that refuse a REAL property for a caller (FC-79's
 *       {@code sort=code} while codes are withheld) run in the service before
 *       the repository and are unchanged.</li>
 * </ul>
 *
 * <p>{@code GlobalExceptionHandler} also maps a {@code PropertyReferenceException}
 * to the same answer, for a sort that reaches Spring Data some other way.
 */
@Configuration
public class RepositorySortGuard {

    /** {@code data.sort} of a refused sort. Never echoes the caller's text. */
    public static final String SORT_REFUSED = "This list can't be sorted by that field.";

    /** The refusal: the bean-validation shape, {@code data.sort}. */
    public static LoyaltyDataException refused() {
        return new LoyaltyDataException(HttpStatus.BAD_REQUEST, "400 BAD_REQUEST", "Validation failed",
                Map.of("sort", SORT_REFUSED));
    }

    @Bean
    static BeanPostProcessor repositorySortGuardPostProcessor(ObjectProvider<EntityManagerFactory> emf) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof RepositoryFactoryBeanSupport<?, ?, ?> factoryBean) {
                    factoryBean.addRepositoryFactoryCustomizer(factory -> factory.addRepositoryProxyPostProcessor(
                            (proxy, info) -> proxy.addAdvice(new Guard(info.getDomainType(), emf))));
                }
                return bean;
            }
        };
    }

    /** The advice on every repository proxy. */
    static final class Guard implements MethodInterceptor {

        private final Class<?> domainType;
        private final ObjectProvider<EntityManagerFactory> emf;

        Guard(Class<?> domainType, ObjectProvider<EntityManagerFactory> emf) {
            this.domainType = domainType;
            this.emf = emf;
        }

        @Override
        public Object invoke(MethodInvocation invocation) throws Throwable {
            Object[] args = invocation.getArguments();
            for (Object arg : args) {
                Sort sort = arg instanceof Pageable p ? p.getSort() : arg instanceof Sort s ? s : null;
                if (sort != null && sort.isSorted() && !isNative(invocation)) {
                    check(sort);
                }
            }
            return invocation.proceed();
        }

        private static boolean isNative(MethodInvocation invocation) {
            Query query = invocation.getMethod().getAnnotation(Query.class);
            return query != null && query.nativeQuery();
        }

        private void check(Sort sort) {
            EntityManagerFactory factory = emf.getIfAvailable();
            if (factory == null) {
                return;
            }
            for (Sort.Order order : sort) {
                if (!isAttributePath(factory.getMetamodel(), domainType, order.getProperty())) {
                    throw refused();
                }
            }
        }
    }

    /**
     * True when {@code path} ({@code a}, {@code a.b}) names an attribute of
     * {@code root}'s entity, each step through an entity or embeddable.
     */
    static boolean isAttributePath(Metamodel metamodel, Class<?> root, String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        ManagedType<?> type;
        try {
            type = metamodel.managedType(root);
        } catch (IllegalArgumentException notManaged) {
            // Not a JPA type: nothing to check against, leave it to the query.
            return true;
        }
        String[] parts = path.split("\\.", -1);
        for (int i = 0; i < parts.length; i++) {
            if (type == null || parts[i].isEmpty()) {
                return false;
            }
            Attribute<?, ?> attribute;
            try {
                attribute = type.getAttribute(parts[i]);
            } catch (IllegalArgumentException | IllegalStateException unknown) {
                return false;
            }
            Type<?> next = attribute instanceof PluralAttribute<?, ?, ?> plural ? plural.getElementType()
                    : attribute instanceof SingularAttribute<?, ?> singular ? singular.getType()
                    : null;
            type = next instanceof ManagedType<?> managed ? managed : null;
        }
        return true;
    }
}
