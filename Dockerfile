# syntax=docker/dockerfile:1.7
# Build from repo root:
#     docker build -t loyalty-service .

FROM eclipse-temurin:25-jdk-alpine AS builder
WORKDIR /workspace

COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw
RUN for i in 1 2 3; do ./mvnw -B -ntp -version && break || sleep 15; done

RUN ./mvnw -B -ntp -DskipTests dependency:go-offline || true

COPY src src
RUN ./mvnw -B -ntp -DskipTests package spring-boot:repackage \
    && cp target/loyalty-service-*.jar /workspace/app.jar

FROM eclipse-temurin:25-jre-alpine AS runtime
# Refresh the apk index + force-upgrade OpenSSL by name. Without naming the
# packages, Docker reuses a stale layer hash and the cached upgrade doesn't
# re-run when a new Alpine point release ships the fix.
# CVE-2026-45447 (HIGH) — libssl3 / libcrypto3 / openssl PKCS#7 / S/MIME
# signed-message handling. Fixed in alpine 3.5.7-r0.
# CVE-2026-2100 (HIGH) — p11-kit / p11-kit-trust NULL-deref via C_DeriveKey with
# specific NULL params. Fixed in alpine p11-kit 0.26.2-r0.
# CVE-2026-56131 / CVE-2026-56407 / CVE-2026-56408 (HIGH) — libexpat < 2.8.2
# (missing call-depth tracking + integer overflows in doProlog / copyString).
# Fixed in alpine libexpat 2.8.2-r0.
# libexpat >= 2.8.5-r0 — CVE-2026-93990 (HIGH), XML injection via malformed
# UTF-16 input. A version FLOOR, not a bare `apk upgrade libexpat`: that RUN
# string never changed, so buildx replayed the CACHED layer (the GHA build
# cache) still holding 2.8.4-r0 and the upgrade never re-ran — the Release for
# the #138 merge failed Trivy on exactly that. Bumping the floor changes the
# instruction (busting the cache) AND makes apk fail the build loudly if the
# fixed version is not reachable, instead of silently keeping the vulnerable
# one. Same convention as ticketing-system's Dockerfiles: raise the floor when
# Trivy reports a new CVE.
# libexpat >= 2.9.0-r0 — CVE-2026-77214 (HIGH), heap buffer over-read in
# XML_ParseBuffer (information disclosure). Fixed in 2.9.0-r0; failed the
# Release Trivy gate for the #194 merge. ticketing-system raised its floor in #715.
# brotli-libs >= 1.2.1-r0 — CVE-2026-111497 (HIGH), out-of-bounds write in the
# Brotli decoder. The alpine 3.24.3 base ships 1.2.0-r1; failed the Release
# Trivy gate for PR #209. ticketing-system raised its floor in #737.
# libssl3 / libcrypto3 / openssl >= 3.5.10-r0 — CVE-2026-107494 (HIGH),
# denial of service via an unbounded QUIC frame, and CVE-2026-124709 (HIGH),
# denial of service via a memory leak in QUIC (fixed in 3.5.9-r2). The base
# ships 3.5.9-r1; failed the Release Trivy gate for the #268 merge.
# busybox / ssl_client >= 1.37.0-r32 — CVE-2026-140044 (HIGH), information
# disclosure. The base ships 1.37.0-r31; same Release run.
RUN apk update \
 && apk --no-cache upgrade libssl3 libcrypto3 openssl p11-kit p11-kit-trust \
 && apk add --no-cache --upgrade 'libexpat>=2.9.0-r0' 'brotli-libs>=1.2.1-r0' \
      'libssl3>=3.5.10-r0' 'libcrypto3>=3.5.10-r0' 'openssl>=3.5.10-r0' \
      'busybox>=1.37.0-r32' 'ssl_client>=1.37.0-r32'
RUN addgroup -S app && adduser -S -G app app \
    && mkdir -p /app/data \
    && chown -R app:app /app
WORKDIR /app
USER app

COPY --from=builder --chown=app:app /workspace/app.jar /app/app.jar

EXPOSE 8086

# k8s-style probe: hits actuator/health from inside the container. Spring Boot
# returns 200 + {"status":"UP"} once the context is fully refreshed; before
# that, hits to /actuator/health return 503 and the orchestrator holds traffic.
# start-period gives the JVM + Flyway + Hibernate enough time to come up before
# failures start counting against retries.
HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=3 \
    CMD wget --quiet --tries=1 --spider http://localhost:8086/actuator/health || exit 1

ENTRYPOINT ["java", "-Duser.timezone=UTC", "-jar", "/app/app.jar"]
