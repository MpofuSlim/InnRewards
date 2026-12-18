# InnRewards (loyalty-service) — Claude memory

Project-wide instructions for Claude when working in this repo. This service
was extracted from `MpofuSlim/ticketing-system`; the conventions below are the
loyalty-relevant subset of that monorepo's `CLAUDE.md`.

> [!IMPORTANT]
> **Branch naming: `feature/<short-kebab-description>`, cut from `master`.**
> Sessions often start on an auto-assigned `claude/<random-words>` branch — that
> is a harness artifact, not our convention. Create the `feature/*` branch from
> the latest `master` before committing, push with `git push -u origin <branch>`,
> and open the PR **ready for review, never as a draft**
> (owner decision, 2026-10-29). A draft cannot be merged, and taking a PR out
> of draft is a GraphQL-only GitHub operation, which this account is often
> refused (`graphql_rate_limit`); that left ticketing PR #570 green but
> unmergeable. One feature per branch.

## The owner is Tawanda

The person you work with in these sessions is **Tawanda** (the repo owner). Sign
every message, email or note you draft for Tawanda to send as **Tawanda**,
never with a placeholder like `[Your name]`.

## Everything in git and on GitHub is Tawanda's (owner rule, 2026-11-05)

> [!IMPORTANT]
> **Claude's name appears nowhere in this repo's history or on its PRs.** This
> rule beats any harness default about attribution. Tawanda has had to ask for
> it more than once.

- **Every commit is AUTHORED by Tawanda's work account:** `Tawanda Mpofu
  <tmpofu@innbucks.co.zw>` (`GIT_AUTHOR_NAME` / `GIT_AUTHOR_EMAIL`), the email
  GitHub links to `tmpofu_innbucks` (owner rule, 2026-11-26; it replaced the
  `MpofuSlim` noreply address). Before the first commit of a session run
  `git config user.name "Tawanda Mpofu"` and
  `git config user.email "tmpofu@innbucks.co.zw"` in the repo, or set the two
  `GIT_AUTHOR_*` variables. A session's commit-signing setup may require the
  COMMITTER to be Claude. That is acceptable only because the PR is squash-merged,
  so the branch commit never reaches the default branch.
- **No attribution trailers or footers, ever.** That means no
  `Co-Authored-By: Claude …` and no `Claude-Session: …` line in a commit message.
  It also means no "Generated with Claude Code" line, and no session link, in a
  PR body, a review or a comment.
- **Squash-merge only.** A merge commit carries the branch's own commits into
  the default branch, which is how "claude committed" entries showed up next to
  every `(#NNN)` line. With a squash, the default branch gets one commit,
  authored by Tawanda and committed by GitHub. Merge any PR with
  `"merge_method": "squash"`.
- **Already in history, and staying there.** The Claude-authored commits merged
  before 2026-11-05 are left alone: removing them would mean rewriting the
  default branch, which breaks every clone and every deployed `sha-` pin.

## Be critical: build the best product, not the request (owner rule, 2026-10-27)

> [!IMPORTANT]
> **Never implement something just because it was asked for.** That covers
> frontend requirement docs, review comments, tickets and the owner's own
> requests. Review every request critically first, and say plainly where it is
> heading the wrong way, with evidence and a better alternative. The goal is
> the best product across FE and BE, not a completed checklist.

- **Triage before building.** Sort every multi-item request into four groups:
  - **build**;
  - **build differently**: the need is real but the asked-for shape is wrong;
    give the better shape;
  - **don't build**: unsafe, unbuildable, duplicates what we already ship, or
    costs more than it returns; give the reason and the alternative;
  - **not ours**: another team or system, or a business decision.

  Get the owner's go on the build list before writing code.
- **Check claims against the code.** Before agreeing that something "doesn't
  exist" or "works like X", read the code. Credit what is already shipped
  instead of rebuilding it. Reuse shipped conventions (the `ApiResult`
  envelope, error codes, permission codes, paging) instead of inventing
  parallel ones.
- **Push back on the frontend too.** When an FE design is unsafe (an
  account-takeover path, a leaky mask, a secret in a URL), inconsistent with
  the backend, or worse for the user than an alternative, say so. Give the
  owner a reply they can send back.
- **Flag it when the owner's own request is the weak link.** Disagreeing with
  evidence is part of the job; silent compliance is not.

## Every change says what it does to production (owner rule, 2026-10-30)

**Before a change ships, tell the owner in plain words what it does to what
already works in production, and put the same note in the PR body.** Say what
existing users or clients will notice (a new key in a response, a new row on a
screen, a changed error), what the deploy needs (order, a quiet time for a
migration), and whether a rollback is still clean. "Nothing changes for
existing callers" is a claim to prove from the code, not a default.

## Jira status follows the PR (owner rule, 2026-11-26)

**A ticket moves to In Progress when work on it starts, to Testing when its PR
is ready for review, and to Done when the PR is merged and every check on
master's merge commit passes. A Bug waits for the owner's own test before
Done, and the owner moves it.**

- **We call the review step "Testing"** (owner decision, 2026-11-26, as on the
  team's other boards), in messages, PR bodies and tickets. Until the TIC
  status itself is renamed in Jira's workflow it still reads "In Review
  (QA/UAT)"; that is the same status. Renaming it is a Jira admin change: check
  afterwards that the reassign-to-Tawanda automation still fires.
- **InnRewards tickets go on the Foundry Console board (FC), never on Ticketize
  (TIC)** (owner rule, 2026-12-08). Ticketize is for ticketing work only
  (events, bookings, seats, scanning, ticket payments). Marketplace, InnRewards
  and the Foundry console with its users and customer support all go on FC.
  FC uses the same transition ids (31 In Progress, 41 Testing, 51 Done) and a
  Bug's key is FC-NNN ("Fix … (FC-NNN)"). Older tickets already on TIC stay
  where they are.
- **In Progress** (id 31): as soon as the work starts (the owner's go on the
  build list), before any code. Don't wait to be asked.
- **Testing:** as soon as the PR is open and ready (not a draft). In TIC the
  transition is named "Testing" (id 41) and leads to the status Jira shows as
  "In Review (QA/UAT)". A transition's name is not its target status: look it
  up with `listJiraIssueTransitions` and pick it by the status it leads to.
- **Done** (id 51), for a Task or Story: only once the PR is merged AND CI,
  Release and Qodana are green on the merge commit (`gh api
  "repos/MpofuSlim/InnRewards/actions/runs?head_sha=<sha>"`). A merge
  whose master run is red stays in Testing until it is fixed. Done does not
  wait for the EC2 deploy.
- A Jira automation reassigns a ticket that enters Testing to the "Tawanda"
  account. That is expected; leave it.
- **A bug found and fixed in a session gets its own ticket** (owner rule,
  2026-11-26), even when nobody asked for one: a TIC **Bug** with what breaks,
  who sees it, where it was found, the cause and how it was proved, the fix's
  PR, and the deploy. Raise it when the fix starts, then In Progress, then
  Testing with the PR. **A Bug is never moved to Done by Claude on its own**
  (owner rule, 2026-11-26): it stays in Testing after the merge and the green
  master, and the owner moves it, or tells Claude to, once they have tested
  the fix on staging and it works. Say in the merge message that it is
  waiting on their test. Put
  the key in the PR title, and word the title and the squash commit as a fix
  ("Fix … (TIC-NNN)"), never as a feature. A fix with no ticket leaves no
  trace on the board of what broke. TIC-117 (Paynow's TLS reset) is the
  example.

## From idea to done: the workflow (owner rule, 2026-12-01)

**Every piece of work goes through the same stages, in this order.** This
section is the map. Stages with their own section here point to it; the rest of
the rules are below.

1. **Intake.** Work comes from four places: Tawanda, a frontend requirement doc,
   a bug found in a session, or a red pipeline on `master`.
2. **Triage.** Sort the request into build / build differently / don't build /
   not ours ("Be critical", above). Get Tawanda's go on the build list before any
   code.
3. **Ticket.**
   - **A Task or Story** has:
     - a summary: the plan code and a plain title, e.g. `BE-A8: Aisles in a row
       and a stand name on a section`;
     - **Done when**: the result anyone can check;
     - **Why**: who needs it, what breaks without it, and which request asked
       for it, with its date;
     - the service(s), size (S = up to 3 days), epic and phase;
     - the deploy order, when there are several services;
     - labels, the parent epic, and **Blocks** links.
   - **A Bug** records:
     - what breaks and who sees it;
     - where it was found;
     - the cause, and how it was proved;
     - the fix's PR;
     - the deploy.
4. **In Progress** as the work starts ("Jira status follows the PR").
5. **Build** on `feature/<short-kebab-description>`, cut from the latest
   `master`.
   - **Commits are authored by `Tawanda Mpofu <tmpofu@innbucks.co.zw>`**, with
     no attribution trailers.
   - Set `GIT_AUTHOR_NAME` / `GIT_AUTHOR_EMAIL`: a `git -c user.name=…` flag
     loses to them when the environment already sets them. Check
     `git log -1 --format='%an <%ae>'` before you push.
   - Migrations are additive, and an applied one is never edited.
   - The tests ship with the change. A fix comes with a test that fails without
     it.
   - **Add or update this file's section for the feature:**
     - what was built and why, with Tawanda's decisions and their dates;
     - the rules that must not be broken;
     - the deploy order and the rollback;
     - the tests that pin it.
6. **PR.**
   - Open it ready for review, through the REST API
     (`gh api repos/MpofuSlim/InnRewards/pulls --method POST`), never as a draft.
   - **Body sections:** What, Why, **What it does to production**, Deploy order,
     Rollback.
   - **Title:** the ticket key in it. Word a Bug's title as a fix:
     `Fix … (TIC-NNN)`.
   - **When several PRs are open,** trial-merge them to find an order without
     conflicts.
   - Move the ticket to **Testing**.
7. **Watch the PR until it is merged.**
   - **CI red:** find the root cause and fix it. One re-run at most. Never skip,
     disable or quarantine a test.
   - **Review comments:** do the small asks; take design asks to Tawanda as a
     proposal.
   - **Merge:** squash only, and automatically: as soon as every check on the
     PR's head is green, merge it, with no need to wait for Tawanda's go (owner
     rule, 2026-12-02, every repo).
8. **After the merge.**
   - **Check every run on the merge commit:**
     `gh api "repos/MpofuSlim/InnRewards/actions/runs?head_sha=<merge sha>"`.
   - **Green:** deploy to STAGING yourself at once, with no need for Tawanda
     (owner rule, 2026-12-02: "run it on staging from now on...no need for my
     intervention"), then tell Tawanda what was deployed, the rollback and the
     checks. Give Tawanda the PRODUCTION commands to run. Move a Task or Story to Done. A Bug
     waits for Tawanda's staging test.
   - **Red:** fix forward in a new PR.
     - A red image scan on a new OS CVE is fixed by raising that package's
       minimum version in the Dockerfile, with the CVE named in the comment above
       it.
     - A library CVE is fixed by the pom override.
9. **Frontend guides.** Any merged change that alters what a client calls gets
   one Markdown guide per client app:
   - name the app at the top;
   - one file per app; several tickets for the same app may share one;
   - mark every request field Required, Optional or Conditional (give the
     condition), and give its default;
   - use the real hosts, never a placeholder;
   - **deliver the guides to the frontend lead, Sedrick Nyanyiwa, in his Slack
     DM**: upload the files with a short note signed as Tawanda, then give
     Tawanda the message link.

   A change with no client surface needs no guide; say so. A Markdown file
   Tawanda asks for directly (a process doc, a summary) is sent as asked.
10. **Deploy:** the k3s cell runs pinned images; note the pin, `set image deployment/loyalty-service` to `sha-<full merge sha>`, `rollout status`, and check Flyway where there is a migration ("Deploying loyalty-service after a merge").
    - **Staging: Claude runs it** (owner rule, 2026-12-02), with the functional
      checks the PR lists, on
      `innbucks-ticketing-staging`, through the Remote Control folder on Tawanda's
      Mac: `ssh -o BatchMode=yes innbucks-ticketing-staging 'kubectl -n ticketing
      set image deployment/loyalty-service "*=ghcr.io/mpofuslim/loyalty-service:sha-<full merge sha>"'`,
      then `rollout status` and Flyway where there is a migration.
      Nothing else on the box changes without Tawanda's yes, and no secret is
      ever printed.
    - **Production: Tawanda runs it**, from the commands Claude hands over, at a
      quiet time, never during a live event or a big on-sale.
    - New features stay switched off in production until staging has proved
      them.

## Files for the owner: Markdown only for the frontend (owner rule, 2026-10-29)

**Send a Markdown file (`SendUserFile`) only when it is a frontend integration
guide.** Everything meant for Tawanda (plans, briefs for another session,
deploy steps, investigation results, summaries) goes in the chat reply, not a
file. Don't re-send a file because one line in it changed; say what changed.

## Frontend integration docs on merge (standing)

> [!IMPORTANT]
> **Every time a PR that adds or changes a frontend-facing HTTP surface merges to
> `master`, automatically produce a frontend integration Markdown guide for that
> change and deliver it to the user in-session (`SendUserFile`) — without being
> asked, in the same session that observes the merge.** This holds in every
> session, not just the one that wrote the code. **Skip only when an equivalent
> guide for the same change already exists** (the user made it, or one was
> produced earlier for that surface).

- **"Frontend-facing"** = a new endpoint, or a changed request/response shape,
  auth, headers, status/error codes, or client-visible behaviour. Pure
  backend/infra/schema/CI/test/doc changes with **no** client surface need no
  guide — say so briefly instead of inventing one.
- **Shape** — mirror the guides already shared with the FE (the
  `*-Frontend-Integration.md` deliverables: Redemption, My-Tickets,
  ShopUser-Bulk-Upload): base URL + auth + required headers (note when a call
  needs `X-Tenant-Id` and when it doesn't), each endpoint with request/response
  JSON, error handling split into top-level vs per-row/field, realistic request
  examples, and a gotchas checklist. Anchor every field to the merged code, not
  memory.
- **Mark every request field Required, Optional or Conditional (owner rule,
  2026-11-12)**, in every guide, payload or example handed over (chat included),
  and give a Conditional field its condition ("required when `method` is
  CARD_SWIPE"). Say a field's default when it has one. The owner should never
  have to ask which fields are optional.
- **Name the client app at the top of every guide (owner rule, 2026-10-20).**
  Right under the title, say which frontend it is for:
  - the **Super app**, the InnBucks 2.0 customer app;
  - the **Foundry portal**, the admin and merchant console;
  - the **Till / POS integration**, e.g. GAAP's cloud, server to server;
  - **Ticketize web**, or a partner backend.

  When a guide spans several, label each section with its client. A guide that
  does not say who builds it gets built by nobody, or by the wrong team.
- Loyalty note: the customer-app surface is the **`/loyalty/public/**` staging
  endpoints** (no customer auth; an OPTIONAL shared `x-api-key` — see below),
  whose authenticated twins are the production target — keep new guides consistent with that
  authenticated-public-for-staging posture and map public → authenticated where
  it applies.

## Extraction context — what stayed behind in ticketing-system

- **The API gateway route stays in `ticketing-system`.** The gateway routes
  `/loyalty/**` → `lb://loyalty-service`, which resolves through the fleet's
  static discovery map to this service's k8s `Service` (`loyalty-service:8086`,
  in ticketing-system's `deploy/k8s/04-services.yaml`). Eureka is retired: keep
  the Service name and port stable, because every fleet service's map names
  them. When you add a new HTTP
  endpoint here, the gateway route in `ticketing-system`
  (`api-gateway/src/main/resources/application.yaml`) must be updated in
  lock-step — mirror the predicate prefix + rate limiter as the other routes.
- **The k8s Deployment/Service manifests stay in `ticketing-system`**
  (`deploy/k8s/04-services.yaml`) — loyalty runs in the shared `ticketing` cell
  and reuses its `cell-zw` ConfigMap/Secret. This repo only builds/publishes the
  image `ghcr.io/mpofuslim/loyalty-service`.
- **Runtime couplings are config, not code**: shared HS256 `JWT_SECRET`, shared
  `INTERNAL_API_TOKEN`, shared Redis logout denylist, and the `UserServiceClient`
  call to `GET /users/internal/{uuid}/contact` on ticketing's user-service. A
  future non-ticketing consumer will need these made pluggable (RS256/JWKS auth,
  a configurable contact provider, configurable sibling endpoints) — do that
  incrementally when the first real second-consumer lands, not upfront.

## Service discovery — Kubernetes Service DNS (Eureka retired)

Siblings are found by their **Kubernetes Service name**, through a static
`spring.cloud.discovery.client.simple.instances` map at the end of
`application.yaml` (plus a `local` profile mapping the same names to
`localhost`). The `@LoadBalanced` builder in `LoadBalancedRestClientConfig` and
`UserServiceClient`'s `http://user-service` are unchanged — only the resolver
moved from the Eureka registry to that map.

- **The map is the fleet map, identical in every service of both repos.**
  ticketing-system's `FleetServiceMapTest` pins its six copies against its k8s
  Services; this repo's `FleetServiceMapTest` pins this copy to the same
  entries, and fails on any `http://<x>-service` address with no entry, on
  leftover `eureka.*` config, or on YAML that does not bind into the real
  `SimpleDiscoveryClient`. Change the fleet map in BOTH repos together.
- `spring-cloud-starter-loadbalancer` **and Apache `httpclient5`** are declared
  explicitly; both used to arrive only through `eureka-client`. Losing
  `httpclient5` would silently move every `RestClient` that does not set a
  request factory onto the JDK `HttpClient` (HTTP/2) — it broke ticketing's
  notification contract tests exactly that way.
- Replicas need nothing here: the Service balances across ready pods. Per-request
  balancing and in-cluster mTLS are planned via the Linkerd mesh, again with no
  change to the map. Do not reintroduce a registry.

## Tracing

**Distributed tracing is Micrometer Tracing over OpenTelemetry, with W3C
`traceparent`, the same convention in every fleet service (ticketing-system,
market-place, innbucks-loans).** Ids are always generated and propagated;
**spans are exported only when a collector is named.**

- **Dependencies.** `spring-boot-micrometer-tracing-opentelemetry` (Boot 4's
  tracing AUTO-CONFIGURATION — Boot 4 moved it out of the actuator, so the two
  libraries alone gave no Tracer at all), `micrometer-tracing-bridge-otel` and
  `opentelemetry-exporter-otlp`, all BOM-managed. **Not**
  `spring-boot-starter-opentelemetry`: it also brings `micrometer-registry-otlp`,
  which pushes metrics to `localhost:4318` and logs a failure every step.
- **Env.** `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT` (blank = export nothing) and
  `TRACING_SAMPLING_PROBABILITY` (default `0.1`; parent-based, so an incoming
  sampled flag wins). Both come from the shared `cell-zw` ConfigMap that
  ticketing-system owns. Boot maps the endpoint variable itself — falling back to
  `OTEL_EXPORTER_OTLP_ENDPOINT` — and skips an EMPTY one.
- **Never put the endpoint in `application.yaml`.** `endpoint:
  ${OTEL_EXPORTER_OTLP_TRACES_ENDPOINT:}` defines the property as `""`, which
  satisfies the exporter's `@ConditionalOnProperty` and builds an exporter with
  no URL. `TracingExportGateTest` fails if the key appears.
- **`management.tracing.export.enabled` stays `true`.** In Boot 4,
  `false` does not just stop export — it swaps in a no-op propagator, so nothing
  is extracted or injected and every hop starts a new trace. Export is switched
  off by the missing endpoint, never by this. (Boot 4 also dropped
  `management.tracing.enabled` and `management.otlp.tracing.*`; the old
  `TRACING_ENABLED` / `TRACE_SAMPLE` / `OTLP_ENDPOINT` variables bound nothing.)
  The same trap is why `@SpringBootTest` classes that assert propagation need
  `@AutoConfigureTracing`.
- **Logs.** `traceId` / `spanId` are in the MDC for every line written inside a
  request or an `@Async` task, in both formats (`logback-spring.xml`: the plain
  pattern and the JSON `includeMdcKeyName`s). `correlationId` is separate and
  unchanged. Logs themselves are never
  exported over OTLP (`management.logging.export.otlp.enabled: false`), even if
  the generic `OTEL_EXPORTER_OTLP_ENDPOINT` is set.
- **Internal calls carry `traceparent`.** `TracingConfig` hands the
  `ObservationRegistry` to every `@LoadBalanced` `RestClient.Builder` (a
  post-processor, the way LoadBalancer adds its interceptor), so user-service
  calls are observed. A new internal client should clone that builder.
- **Partners NEVER get it — enforced by destination, not by builder.** Boot's
  sender handler is replaced by one over `FleetOnlyPropagator`, which writes
  trace headers only to a host that is a discovery name (`*-service`, no dot).
  The InnBucks platform / notification API, WhatsApp and Veengu are all dotted
  hosts, so even a partner client built from an observed builder sends nothing
  (SES is SMTP, which carries no HTTP headers at all). Partner WAFs have refused unknown headers before. Each partner
  contract test pins `withoutHeader("traceparent")`.
- **`@Async` keeps the trace.** `notificationExecutor`, `billingExecutor` and
  `expiryWarningExecutor` decorate tasks with
  `TracingConfig.traceContextTaskDecorator()` — a `ContextPropagatingTaskDecorator`
  scoped to the OBSERVATION only. The default one snapshots every registered
  `ThreadLocalAccessor`, and Spring Security registers one, so it would hand the
  caller's authentication to the notification threads. Rejection policies are
  untouched.
- **No response compression here.** It is done once at the ticketing api-gateway
  / edge; compressing here too would double-encode.
- Pinned by `TracingPropagationTest` (real context: incoming `traceparent`
  continued into the MDC, user-service call through the discovery map carries it,
  WhatsApp and an observed client to a non-fleet host do not, all three executors
  and `@Async` keep it, no exporter with no endpoint), `TracingExportGateTest`
  and `FleetOnlyPropagatorTest`.

## Deploying loyalty-service after a merge

> [!IMPORTANT]
> **Every time a PR merges to `master` and its runs are green, deploy it to
> STAGING yourself and output the exact PRODUCTION commands** — a standing
> expectation (owner rule, 2026-12-02), as in `ticketing-system`.

The cell runs every Deployment **pinned** to a `sha-<commit>` tag or an
`@sha256:` digest, never `:latest`. So **`kubectl rollout restart` deploys
nothing new**: it re-runs the build already pinned. On 2026-09-30 a restart
after #155 "successfully rolled out" and Flyway still reported V52. A deploy is
a `set image` to THIS repo's merge commit, which the Release workflow pushes as
`ghcr.io/mpofuslim/loyalty-service:sha-<full 40-char merge sha>`:

```sh
# once the merge commit's Release run is green; note the current pin first,
# it is your rollback:
kubectl -n ticketing get deploy loyalty-service -o jsonpath='{.spec.template.spec.containers[0].image}{"\n"}'
kubectl -n ticketing set image deployment/loyalty-service \
  '*=ghcr.io/mpofuslim/loyalty-service:sha-<merge commit sha>'
kubectl -n ticketing rollout status deployment/loyalty-service
```

- **Verify with Flyway** when the merge carried a migration:
  `SELECT version FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;`
  in the `loyalty_service` database (`kubectl -n ticketing exec -it postgres-0 …`).
- **Rollback** is the same `set image` to the pin you noted. Safe across an
  additive migration (a new nullable column or table); the old build ignores
  what it does not map.
- The manifest (`deploy/k8s/04-services.yaml` in `ticketing-system`) still says
  `:latest`, so a `kubectl apply` of it un-pins loyalty — re-run the `set image`
  afterwards. Full procedure in `ticketing-system`'s CLAUDE.md, "Deploying to
  the EC2 k3s cell after a merge".

## Internal endpoints — controller + SecurityConfig must agree (gateway lives in ticketing)

An internal-only endpoint (`/loyalty/internal/**`) is only correct when:

1. **The controller** declares the mapping AND enforces the shared secret
   (`X-Internal-Token`) with a constant-time compare.
2. **`SecurityConfig`** has a `.requestMatchers(HttpMethod.X, "/loyalty/internal/...")
   .permitAll()` for the exact same path — otherwise Spring Security's
   `.anyRequest().authenticated()` 401s the call before the controller's token
   check runs.
3. **The gateway `*-internal-deny` route** (in `ticketing-system`) forwards the
   path to `forward:/__edge_deny__` so it's unreachable from the public internet.

Test assertions for these endpoints use `.isBadRequest()` / `.isUnauthorized()`
(specific code) — never `.is4xxClientError()`, which silently passes for a
Spring-Security 401 even when the controller never ran.

## External-service contract tests (WireMock)

Every client that calls an external HTTP service (`UserServiceClient`, the
SMS/WhatsApp/Email notification clients) MUST have a WireMock-driven contract
test pinning one assertion per response shape observed in production — pure
JUnit + WireMock, **no `@SpringBootTest`**. Cover the happy 2xx, each distinct
non-2xx envelope, a connect-refused/fault case, the outbound wire contract
(`matchingJsonPath`), and the guard rails (blank inputs → `verify(0, ...)`).
Use the `wiremock-standalone` (shaded) classifier.

## Platform login tokens are single-flight — never `synchronized` across a network call

Every client that logs in to the InnBucks platform (`POST /auth/third-party`)
before calling it — `SmsNotificationClient`, `EmailNotificationClient`,
`InnbucksCustomerValidateClient` — keeps its bearer in `util/SingleFlightTokenCache`.
They used to guard it with `synchronized currentToken(...)`, which held the
monitor for the whole login: one slow login (about 19 s measured) stalled every
sender behind it, including the ones holding a good token.

- **A valid token never waits.** It is read lock-free; inside the 30 s refresh
  margin it is still returned to every caller except the one running the refresh.
- **One login at a time.** A short lock only starts or joins a
  `CompletableFuture`; it is never held during the call. A caller with no usable
  token waits at most connect + read timeout + 2 s, then gets the client's
  existing transient error (`NotificationDeliveryException`; for the validate
  client `login_timeout` → **Unavailable, never NotACustomer**).
- **After a 401/403 call `refreshAfterRejection(theTokenThatWasRefused)`**, not a
  blind refresh: it logs in only if that token is still cached, so N concurrent
  401s cost one login. The refused token is dropped from the cache.
- A failed login caches nothing and frees the slot, so the next caller retries.
- **A new platform client uses the same class.** Don't put `synchronized` (or any
  lock) around an HTTP call. Pinned by `SingleFlightTokenCacheTest` and
  `InnbucksCustomerValidateClientConcurrencyTest`.

## Outbound HTTP clients are pooled

Every outbound `RestClient` draws its connections from ONE Apache httpclient5
pool, `config/OutboundHttp` (`PoolingHttpClientConnectionManager`, sized by
`outbound-http.*`: 50 total / 20 per route by default, plus idle and expired
eviction, a connection time-to-live and validate-after-inactivity). Before it,
every client used a `SimpleClientHttpRequestFactory`: a new TCP (and TLS)
connection per call, and nothing bounding how many.

- **No per-call clients, and no default factory.** Get a factory from
  `OutboundHttp.requestFactory(connectMs, readMs)` (or `requestFactory()` for the
  shared defaults) and set it on the builder. Never `new
  SimpleClientHttpRequestFactory()`, never `RestClient.create()` / a bare
  `RestClient.builder()` without a factory: Spring then picks one from the
  classpath, which is how a client once moved onto the JDK `HttpClient`
  unnoticed. Both `RestClient.Builder` beans already start on the pool.
- **A client keeps its own timeouts.** The connect timeout rides on each
  request (Spring 7's factory has no connect-timeout setter; httpclient5 still
  honours one on the request config); a zero or missing value falls back to the
  shared default, never to "wait forever". The pool adds a
  connection-request timeout (2s, capped at the client's own connect timeout):
  past it a call fails as an I/O error.
- **No automatic retries** (`disableAutomaticRetries()`). httpclient5's default
  re-sends an idempotent request after an I/O error and ANY request after a
  429/503 — a second SMS, a second login. A retry is the caller's decision.
- **HTTP/1.1.** The classic httpclient5 transport never negotiates HTTP/2 (the
  JDK `HttpClient` did, and broke the WireMock contract tests with `RST_STREAM`).
- Also kept from `HttpURLConnection`: redirects followed for GET only, no cookie
  store (one client serves every upstream), no added `Accept-Encoding`, system
  proxy/TLS properties honoured. A factory's `destroy()` never closes the shared
  client; the context closes it.
- Pool metrics: `httpcomponents.httpclient.pool.*{httpclient=outbound}`. A
  sustained `total.pending` above zero means callers queue for a connection.
- Contract tests build their client through the same config method or
  constructor, on `testsupport/TestOutboundHttp.POOL`. Fleet copy: the same
  class lives in market-place and innbucks-loans; change them together. Pinned by
  `OutboundHttpTest` (the wire behaviour) and `OutboundHttpWiringTest` (every
  client is on the pool with its own timeouts).

## Copied code is pinned by a shared contract (2026-12-09)

**Security code the fleet copies between services, instead of sharing (services
share no code, on purpose), is pinned to ONE versioned contract file per family,
committed byte for byte in ticketing-system AND InnRewards at
`fleet-contracts/` (repository root).** Owner's decision, 2026-12-09, no
ticket. Why: on 2026-12-08 loyalty's `RegistrationAssertionVerifier` lacked the
future-`iat` rule user-service's verifier had, and no test noticed. "Change them
together" in a comment is not a check; the contract is.

- **The families and their hashes** (SHA-256 of the file with every
  CR byte removed, so a CRLF checkout hashes the same):

  | File | Version | Cases | SHA-256 |
  |---|---|---|---|
  | `jwt-verification.json` | 2 (2026-12-17: one spelling) | 36 tokens + 8 PEM shapes | `4ca2b447ebaf3065f7789ab660ebf8712a93fef2d04da80a8d824e7081047a4c` |
  | `assertion-verifier.json` | 1 | 34 assertions + 8 PEM shapes, per profile | `42a46951a341619bf677dfd355e96054b0a5c2b705c7f294e2992e3e521e150a` |
  | `sms-text-sanitizer.json` | 1 | 26 input → output | `14f01b4b7265ed8292655135a082cb7d782bb6f40313cd74a893785659a1644f` |

- **A token has one spelling (2026-12-17, `jwt-verification.json` version 2,
  with ticketing-system's same change).** jjwt 0.13.0 accepted a valid token
  with `~`, `=` or `+/` appended, or its last character spelled differently
  (the unused low bits set), so one token had many spellings: a separate
  denylist hash and a separate limiter bucket each. `JwtUtil.hasOneSpelling`
  now refuses, before anything is parsed, anything over 8192 characters, not
  three base64url segments (`[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*`),
  or not canonical, as the same clean "invalid token" (`MalformedJwtException`,
  `isTokenValid` false). A null or empty token keeps its old path. No client
  that sends the token it was given notices. The runner gained the token fields
  `append` / `prepend`, `signatureTail` and `padClaimChars`, identical in every
  copy. Deploy: loyalty-service alone, any order with ticketing; rollback is the
  previous image.

- **The runners in this repo:** `security/JwtFleetContractTest` (`JwtUtil`),
  `security/AssertionVerifierFleetContractTest` (`RegistrationAssertionVerifier`,
  profile `registration`) and `util/SmsTextSanitizerFleetContractTest`. In
  ticketing-system the same three files run against five `JwtUtil`s (booking,
  event, seat, user, payment), user-service's `FederationAssertionVerifier`
  (profile `federation`) and `SupportPortalAssertionVerifier` (profile
  `support-portal`), three `SmsTextSanitizer`s and the alert-notifier's Python
  `gsm_safe`.
- **Drift the first run found, fixed in the same change (2026-12-09):**
  - `RegistrationAssertionVerifier` never tried its PREVIOUS key while a
    current one was set (the locator returned the current key alone), so a key
    rotation was a cliff: every assertion the partner still signed with the old
    key was refused the moment the new one was configured. It now tries
    current, then previous; only a signature mismatch moves on, as in
    user-service's `FederationAssertionVerifier`.
  - It accepted an assertion whose `exp` was at or before its `iat`; the
    support-portal verifier refused it. All three now refuse it ("exp is not
    after iat").
  - `JwtUtil.isTokenValid` let jjwt's `IllegalArgumentException` escape for an
    empty token (as four ticketing copies did; payment's answered false). The
    `JwtFilter` already answered that `Bearer ` with 401 `INVALID_TOKEN` through
    its catch-all (and a WARN line); it now answers the same without the WARN.
  - In ticketing: `gsm_safe` kept enclosing and spacing marks that Java's
    `\p{M}` strips.
- **How a run works.** Each copy's test (`*FleetContractTest`) finds the file
  by walking up from the module directory to `fleet-contracts/`, fails unless its
  hash equals the test's `CONTRACT_SHA256` constant, then runs every case
  against that copy. JWT and assertion cases describe a token (algorithm, which
  key signs it, claims left out, times in seconds from now); the test builds it
  with keys generated at run time, so no key is committed. `accept` / `refuse`
  are exact: a refusal must be the copy's own clean "no" (`isTokenValid` false,
  the verifier's opaque refusal exception), and anything else escaping is a
  failure (`error <type>`). Only the small adapter at the top of each runner
  (how to build that copy) differs between runners; keep the rest identical.
- **Changing a rule** (a new check, a changed skew, a new accepted character):
  1. change EVERY copy in both repos;
  2. change the contract file: add or edit the case, bump `version`;
  3. put the new hash in every `CONTRACT_SHA256` of this repo (the failing
     test prints it), and open the same change in the other repo with the
     same file and the same hash;
  4. `diff -r` the two `fleet-contracts/` directories before merging either.
  A build here cannot see the other repo's file (both repos are private, and CI
  holds no token for the other), so the hash does not fail the other build by
  itself: it makes an edit deliberate (no silent change to a case), and makes
  "are both repos on the same contract" one grep for the hash. A CI job that
  checks out the other repo with a read-only token and diffs the directory would
  close that gap; it needs a secret, so it is not built.
- **Never change an expected outcome to match a copy.** A copy that fails a
  case is drift: fix the copy (or, if the case is wrong for the whole fleet,
  change it everywhere in the same pair of PRs, and say why).
- **Not in a contract, on purpose:** `jti` single use (each caller's own store),
  claims a single verifier adds (the support note's `name`, `role`, `email`).
  **Not yet pinned:** `SingleFlightTokenCache`, `PooledHttpClient` /
  `OutboundHttp`, `ClientIpResolver` / `ClientAddress` IP parsing (next
  candidates), and every copy in market-place and innbucks-loans, which hold
  their own `JwtUtil`, `SmsTextSanitizer` and `SingleFlightTokenCache` and need
  the same runner and the same files.
- **Keep contract files ASCII**: write a non-ASCII character as a `\uXXXX`
  escape, so an invisible no-break space or dash can never sit in a case
  unseen.

## Swagger response examples

Every endpoint MUST have meaningful `@ApiResponses` with `@ExampleObject`
bodies using the project's `ApiResult` envelope (`{ "code", "message", "data" }`)
— never the springdoc placeholder. Document success + realistic failure shapes
(400/401/403/404) with the real **`code` AND `message`** thrown by the service
code. `MerchantController` and `ShopController` are the canonical shape.

**Both halves, and `code` is the one that matters** — clients are told
throughout to branch on it, so an example with the right message and the wrong
code is the more expensive mistake, and the one a message-literal grep misses.
An audit of every annotation in this service found ~30 wrong, almost all of one
shape: a `LoyaltyException` keeps its **domain** code verbatim
(`NOT_MERCHANT_OWNER`, `ORDER_ALREADY_PAID`, `UNSUPPORTED_CURRENCY`), and the
example said `"403 FORBIDDEN"` / `"409 CONFLICT"` / `"400 BAD_REQUEST"` instead.
The status-format code comes only from the GENERIC handlers — and from
`LoyaltyException.notFound`, which is the deliberate exception at
`"404 NOT_FOUND"` / `"<thing> not found"`.

**Bean validation has ONE shape, and it is not the obvious one.** `@Valid` on a
body always renders `{"code":"400 BAD_REQUEST","message":"Validation failed",
"data":{"<field>":"<message>"}}` — the field detail is in `data`, never in
`message`. Nine examples across six controllers wrote `"message": "value: must
not be null"`, which is neither.

**Never declare the same `responseCode` twice on one handler.** OpenAPI keys
responses by status, so the second block is silently dropped from the published
spec — it compiles, it boots, and half the documentation simply never renders.
Use one `@ApiResponse` per status with several named `@ExampleObject`s.
`SwaggerResponseCodeUniquenessTest` walks every `@RestController` in the build
and fails on a duplicate; it found two live ones (`VoucherController.redeem`,
`TransactionController.transfer`) the moment it was written.

**A Swagger example is code that nothing executes**, which is why these rot
silently and why the checks above are worth the words. When you change a thrown
code or message, grep the controllers for the old literal in the same commit.

## Authorization goes through one policy (2026-12-09)

> [!IMPORTANT]
> **Every per-resource authorization rule lives in `security/AccessPolicy`, and
> every HTTP handler either reaches one of its `@Decision` methods or carries
> `@NoResourceCheck("<why>")`.** `AuthorizationPolicyEnforcementTest` fails the
> build otherwise. No Jira ticket (owner decision, 2026-12-09).

**Why.** Every hole of the 2026-12-08 review (FC-77 phone trust, FC-79 codes,
FC-80 invoices, FC-82 purchases, FC-84 brand vouchers, FC-96 viewed marks and
shops) was one endpoint forgetting an ownership check, or making it
differently from its neighbours. The rules lived in `MerchantAuthz`,
`UserService.requireCallerOwns*`, `VoucherService`'s private checks,
`VoucherCodeVisibility`, `PartnerVoucherCodes`, `ReportsPermissions`,
`FeesPermissions`, `ShopService`, `RuleAdminService`,
`VoucherPurchaseService`, `MerchantService`, `SupportActivityService`,
`PartnerVoucherService` and controller helpers.

- **A move, not a rule change.** Every code, status, message and order of
  checks is as it was; the old helpers keep their signatures and delegate
  (`MerchantAuthz` still LOADS the merchant or shop and gives the
  tenant-scoped 404, then applies `AccessPolicy.requireActsOnMerchant` /
  `shopPinAdmits`; `UserService.requireCallerOwns` is
  `AccessPolicy.requireOwnsWallet`; and so on). The whole existing suite
  passes unchanged, the POS guide tests included.
- **What lives where:** who the caller IS (roles, claims, the proven phone) is
  `CallerDetails`; what the caller may DO to a resource is `AccessPolicy`;
  loading the resource stays with whoever loads it; the endpoint's role gate is
  its `@PreAuthorize`; tenant membership is `TenantContext`. The last two
  answer no per-resource question, so neither counts as reaching the policy.
- **Two markers on every public `AccessPolicy` method**: `@Decision` (an
  access question: may act, may read, whose is it) and `@Redaction` (what of a
  reached resource is shown: voucher codes, fee authors). A redaction runs in
  the mappers every response goes through, so it never counts, and it may never
  call a decision (the test checks: otherwise every handler returning a voucher
  would look checked).
- **The enforcement test** (`AuthorizationPolicyEnforcementTest`) walks every
  handler of every `@RestController` by reflection and asks the bytecode call
  graph (`SpendGateCallGraph.reachingMethodsAnnotated`) whether it can reach a
  `@Decision`. It also fails on an exemption that is no longer needed (the
  handler reaches the policy after all), on a blank reason, and on any change to
  the set of `knownGap` exemptions. The graph is a reachability
  over-approximation: it catches the endpoint with NO decision, the shape every
  review finding had; it does not prove the decision is the right one.
- **`@NoResourceCheck`'s reasons:** `PLATFORM_ONLY` (SUPER_ADMIN, and read-only
  access on a GET, reach every resource), `INTERNAL` (`X-Internal-Token`,
  edge-denied), `TENANT_LEVEL` (tenant-level roles writing a tenant setting),
  `PUBLIC_STAGING`, `SAME_FOR_EVERY_CALLER`, or a sentence of its own
  (self-scoped reads, the support search that creates the lookup, tenant
  partnerships, a stub, a static template).
- **`knownGap = true` marks a TEMPORARY exemption**: a handler that reads or acts
  tenant-wide where it should narrow to the caller's merchants. Six, all
  pre-existing and documented: `GET /merchants`, `GET /merchants/fee-audit`,
  `GET /rules`, `GET /rules/campaigns` (the un-narrowed lists, 2026-09-30),
  and `GET /reports/points/user/{userId}` and `/phone/{phone}` (customer-level
  reads). The set may only shrink.
- **2026-12-09: `POST /users/{userId}/unblock` left the known gaps** (owner
  decision, 2026-12-09: lifting a fraud hold is SUPER_ADMIN's and the InnBucks
  support team's, never a merchant admin's). The rule is
  `AccessPolicy.fraudHoldLifter()`: SUPER_ADMIN (unbound, in the tenant
  `X-Tenant-Id` names), or `loyalty-support:supervise` (bound to the agent's own
  live lookup, with a reason); anyone else the `@PreAuthorize` 403. See "The
  fraud auto-block may only ever act on the CALLER".

**Rule for a new endpoint:** decide the resource through an `AccessPolicy`
`@Decision` (directly, or through a helper that delegates to it). A new rule is
a new `@Decision` method there, never an inline `hasAnyRole` in a service. Only
a handler with genuinely nothing per-resource to decide carries
`@NoResourceCheck`, with the reason; never use it to silence the test on an
endpoint that takes a merchant, shop, account, voucher or phone from the
request, and never add to the known gaps.

**Checks that disagree today, kept as they were (2026-12-09), for the owner:**
1. **TENANT_ADMIN / PLATFORM_ADMIN read every merchant** (`readsEveryMerchant`:
   tenant-wide reports, shop list) **but are refused `NOT_MERCHANT_OWNER` on
   every single-merchant read and write** (`requireActsOnMerchant` exempts only
   SUPER_ADMIN; the read twin widens only for `loyalty-reports:read`), except
   shop writes, merchant-scoped rule writes and partnership merchants, where
   `actsOnEveryMerchantOfTheTenant` lets them act on any merchant. Latent:
   nothing in the fleet mints either role.
2. **"Is the caller the voucher's holder?"** The partner-code redaction
   (`seesPartnerCode`) matches the proven phone against the holder through
   `PhoneSpellings` (any stored spelling); the view mark, transfer, customer
   redeem and phone list compare exactly.
3. **Tenant membership:** `TenantController.requireMemberOrSuperAdmin`
   (`GET /tenants/{id}/members`) admits SUPER_ADMIN, the reader and
   `tenant_members` rows only; `TenantContext` also admits by organization and
   by merchant pin. An organization admin working in a tenant is refused its
   roster (`NOT_TENANT_MEMBER`). Stricter, so not a hole.
4. **On-behalf staff are tenant-wide on one read that reaches the policy:**
   `requireOwnsWalletOrIsAdmin` (`GET /users/{id}/transactions`, its one
   caller) admits any SUPER_ADMIN, MERCHANT_ADMIN or SHOP_ADMIN with no merchant
   binding, like the known-gap customer reads.

**Not moved in this change (each answers a different kind of question):**
`TenantContext` (tenant scope), the `@PreAuthorize` role gates,
`TillReversalGuard` (may this role reverse at all), the adjustment ceilings'
SUPER_ADMIN exemption (a business limit), `FraudService` / `VoucherGuessGuard`
keys, and the S2S partner request verification (`VoucherPartnerAuthFilter`).

**Deploy:** loyalty-service alone, no migration, no config. Nothing a client
sees changes. Rollback is a clean `set image`.

Pinned by `AccessPolicyTest` (each rule), `AuthorizationPolicyEnforcementTest`
(every handler, the exemptions, the known gaps, redactions never reaching a
decision, and the mechanism on two stand-in controllers), and the whole
existing suite, unchanged.

## A plain CUSTOMER is exempt from tenant membership — so ownership checks are now load-bearing

> [!IMPORTANT]
> **Every new endpoint a `CUSTOMER` can reach MUST carry its own ownership
> check.** `TenantContext.verifyMembership` no longer catches the omission for
> them. Bind the acted-on account to the caller — `requireCallerOwns` (strict, no
> admin bypass) on anything that mints or moves value, `requireCallerOwnsOrIsAdmin`
> where support staff legitimately act on behalf.

**Why the exemption exists.** `tenant_members` has exactly two writers:
`TenantService.addMember`, called from ONE place (`TenantService:70`, inside
tenant creation, attaching the creator), and `TenantMemberBackfill`, which is
email-keyed off `tenant.ownerEmail`. `TenantController` has **no**
`POST /{id}/members`, and the string `CUSTOMER` appears nowhere in it. So a
customer could not self-join and no operator could add them: for a customer the
check was not a gate but a wall, and `POST /loyalty/transfer` and
`POST /loyalty/redeem` would have 403'd every one of them. That is why the
customer app has only ever reached loyalty through `/loyalty/public/**`.

**Why skipping it was safe.** All ten tenant-scoped endpoints a CUSTOMER can
reach already bind the acted-on account to the caller, and the mint/drain paths
use the STRICT check: transfer (`requireCallerOwns`), redeem
(`requireCallerMayRedeemFor` — owner, or staff pinned to its merchant),
`/users/{id}/transactions` (`requireCallerOwnsOrIsAdmin`), voucher redeem
(assignee phone), voucher transfer (`requireCallerMayTransferVoucher`),
vouchers-by-phone (`requireCallerOwnsPhoneOrIsAdmin`), QR issue
(`requireCallerAdministersMerchant` / `requireCallerOwns`), QR consume
(`requireCallerOwns`), QR status (strict owner of a transfer QR; a merchant
QR needs `MerchantAuthz`, so a customer gets the 404). The tenth, `GET /loyalty/mini-apps/manifest`, returns the
tenant's mini-app catalogue — storefront content whose role list already names
CUSTOMER.

**"Plain" is role-set EQUALITY** (`{ROLE_CUSTOMER}`), not a deny-list of today's
staff roles — a role invented later fails closed instead of inheriting the
exemption. A mixed CUSTOMER+staff token still needs membership, so this can never
widen a staff caller's reach. `SERVICE_*`, `TIER_*` and `VERIFIED` are filtered
out: they describe the token, not a role.

**What it does NOT change:** tenant RESOLUTION. A customer still needs a valid
`X-Tenant-Id`/`X-Tenant-Code` (400 without, 404 for an unknown one) — only the
membership check is skipped. And `/loyalty/public/**` is untouched: it never
consulted `TenantContext` at all.

## Only a customer's token proves its phone — ownership reads the PROVEN phone (FC-77, owner decision 2026-12-08)

> [!IMPORTANT]
> **The `phoneNumber` claim on a fleet token is not proof the caller holds
> that phone.** Every "is this the caller's own?" decision (wallet, voucher, QR,
> `/me`) reads `CallerDetails.currentProvenPhone()`, which answers only for a
> plain customer's token and is `null` for everyone else. The raw claim,
> `CallerDetails.currentUnprovenPhoneClaim()`, is for guards that can only
> REFUSE on a match and for stamps, nothing else.

**What broke (found in review, 2026-12-08).** user-service puts a phone on staff
and business accounts that nobody proved: a SHOP_ADMIN or MERCHANT_ADMIN types it
when creating shop staff (`ShopStaffService.buildStaff`), and `/auth/register`
takes it as typed. Every ownership check here compared that claim. So a shop
supervisor who made a SHOP_USER on a customer's number (with their own email)
read that customer's live voucher codes in every tenant through
`GET /loyalty/users/me/vouchers` and `GET /loyalty/vouchers/users/by-phone/{phone}/active`;
a merchant admin who made a SHOP_ADMIN on it passed the strict owner check on
`POST /loyalty/transfer` and on voucher transfer (as the HOLDER: no merchant pin,
no STAFF_RECIPIENT guard) and moved the customer's points and vouchers; and a
ticketing gate-scanner session (role GATE_SCANNER, scan only) read its number's
vouchers and wallet.

**The rule (owner decision, 2026-12-08).** Only a token that proves a phone may
use it for ownership: a plain customer token, role set exactly `{CUSTOMER}`
(`CallerDetails.isPlainCustomer`, the same role-set equality as `TenantContext`,
ignoring `SERVICE_*` / `TIER_*` / `VERIFIED` / permission codes). That covers:
- user-service's phone-proof sessions (`/auth/exchange`, the gate sign-in),
  whose roles it narrows to `[CUSTOMER]` at the mint and which it marks
  `phoneProof: true` (FC-90, kept across refreshes);
- loyalty's `loyalty-otp` / `loyalty-session` scoped tokens, which `JwtFilter`
  turns into `ROLE_CUSTOMER` and nothing else.

**And the token must say a phone proved it (2026-12-16, the bot-abuse review).**
`JwtFilter` puts `CallerDetails.phoneProven` on the request: true for a
`loyalty-otp` / `loyalty-session` scoped session, and for a fleet token carrying
user-service's `phoneProof: true` (`JwtUtil.PHONE_PROOF_CLAIM`,
`extractPhoneProof`, false on anything else). `currentProvenPhone()` needs BOTH
the plain-customer role set and `phoneProven`. Until user-service added the
claim, the role set was the only signal, and it let through every `[CUSTOMER]`
token minted WITHOUT a proof: a password sign-in to a customer account (its
email reset by email alone), an account an admin `setRoles`'d to `[CUSTOMER]`,
a business account whose business role a service suspension withheld. Each named
a phone that was only ever typed.
- **Main code builds `CallerDetails` with all six arguments** (the canonical
  constructor, stating `phoneProven`). The four- and five-argument constructors
  are for tests and count the phone as proven; `CallerDetailsConstructionTest`
  fails the build on a main-code caller of either.
- **Deploy:** needs user-service with FC-90 (the `phoneProof` claim) live first,
  or every Super app session loses its proven phone here until its next refresh.
  Staging runs it (ticketing #921, 2026-12-08); before production, check that
  production's user-service image includes #921. Test tokens: `TestJwtFactory` marks a token
  whose roles are exactly `[CUSTOMER]` `phoneProof: true` unless told otherwise
  (`phoneProof(false)` models a password sign-in).

- **Where the proven phone is read:** `UserService.requireCallerOwns` (points
  transfer, transfer-QR issue, QR consume), `requireCallerOwnsOrIsAdmin`'s owner
  branch (`GET /users/{id}/transactions`), `requireCallerMayRedeemForPhone`'s
  owner branch (`POST /loyalty/redeem`), `VoucherService`'s view, transfer and
  customer-redeem holder checks, `VoucherController.requireCallerMayListPhoneVouchers`,
  `QrService.callerMaySee` (transfer-QR status), every `/loyalty/users/me/**`
  read (`MeController.requirePhone`), `LoyaltySessionController.exchange`,
  `FraudService`'s auto-block (only a plain customer is ever blocked) and
  `VoucherGuessGuard`'s lockout key (a non-plain token is keyed by its account).
- **Where the raw claim stays, on purpose:** SELF_EARN (`TransactionService`),
  STAFF_RECIPIENT on a staff-acting voucher transfer, SELF_CONFIRM on a cash/card
  voucher confirmation, and the stamps (`issuer_phone` on vouchers and purchase
  orders, the cash confirmer, `created_by_phone` on a voucher list). A staff
  member's typed phone is the one they would credit themselves on, and a match
  there can only refuse.
- **Never read the claim around the accessors**: not `CallerDetails.phoneClaim()`,
  not `JwtUtil.extractPhoneNumber` outside `JwtFilter`. The old
  `currentPhoneNumber()` is gone so a caller has to choose.
- **What staff see now:** `/me/**` answers a staff, business or gate token `400
  NO_PHONE_CLAIM` ("/me endpoints require a customer session with a phoneNumber
  claim"), the same code a phone-less token always got; a SHOP_USER looking up
  the number on their own account gets the list with `code: null` like any other
  number; staff and mixed tokens are `NOT_WALLET_OWNER` / `NOT_VOUCHER_OWNER` on
  transfer, QR consume and voucher transfer as a holder (a mixed token holding
  CUSTOMER gets the unknown voucher's 404 on voucher transfer since 2026-12-17).
  Staff who are also
  customers do those things from the super app, on their customer session.
  Admin bypasses (`requireCallerOwnsOrIsAdmin`'s admin roles, the merchant-pinned
  admin voucher transfer, the burn's staff roles) are unchanged.
- **Tills are untouched.** A POS key's token carries no phone; a cashier or
  supervisor burns, redeems, lists by phone and marks viewed through the STAFF
  branches (roles + `MerchantAuthz`), which never read the phone. The POS guide
  v2.4 tests pass unchanged.
- **Closed 2026-12-16 (they were user-service's residuals):** a business account
  that gained CUSTOMER and then had its business role withheld, and an account
  an admin `setRoles`'d to `[CUSTOMER]` alone, mint `[CUSTOMER]` on a password
  sign-in, which carries no `phoneProof`: their phone no longer counts here.
- **Rule not to break:** a new ownership decision uses `currentProvenPhone()`.
  A new raw read must be a refusing guard or a stamp, listed with its reason.
- **Deploy:** loyalty-service alone, no migration. Rollback is a clean
  `set image` (and reopens the hole).
- Pinned by `ProvenPhoneTest`, `UnprovenPhoneClaimInventoryTest` (every raw read
  by file; fails on a new one), `UnprovenPhoneOwnershipTest` (the real
  `UserService` and `TransferService`), the FC-77 cases in
  `JwtFilterOtpSessionScopeTest` (real tokens through the filter),
  `MeStatementAndVouchersTest`, `PhoneVoucherViewTest`, `VoucherTransferStaffTest`,
  `QrShopAttributionAndStatusTest`, `VoucherRedemptionGuardsTest`,
  `LoyaltySessionControllerTest`, `FraudServiceAutoBlockTest`,
  `VoucherGuessGuardTest`, `CallerDetailsConstructionTest` (2026-12-16), the
  `phoneProof` cases in `JwtFilterOtpSessionScopeTest`, and through the real
  chain `MeControllerSecurityTest` and `VoucherControllerSecurityTest`.

## The fraud auto-block may only ever act on the CALLER

`FraudService.record` writes an evidence row and, past the velocity threshold,
puts the caller's PHONE under a fraud hold (V82, next section; until 2026-12-16
it set one projection's `status = BLOCKED`). Two rules, both learned the hard
way:

- **The block subject is resolved from the security context, never from a
  parameter.** It used to block the `userId` argument, which on the voucher
  path is `req.userId()` — a raw body field passed in on the FIRST branch of
  `VoucherService.doRedeem`, before the voucher is known to exist and before any
  ownership check. Five malformed redeems naming a victim's UUID blocked that
  victim, in any tenant. Only a plain customer (`CallerDetails.currentProvenPhone()`
  non-null) can be blocked, and only ever themselves: their PROVEN phone, held
  in every tenant since V82 (FC-84 found their account in the attempt's tenant
  only). The token's `userId` claim
  is never read for it: it is user-service's account uuid (loyalty's own session
  tokens carry none), never a `loyalty_users.id`, which is why the old
  `findById(userId claim)` lookup found nothing and the block never fired.
- **`fraud_attempts.user_id` is a CLAIM, not an attribution.** Several callers
  store an unvalidated body field there, so the row may name someone with no
  connection to the attempt. Never block an account on the strength of one.

Consequences worth knowing: a **staff-operated till and every S2S path now block
nobody** — at a till the token is the shop's while the person presenting bad
codes is a customer, so the old behaviour let any customer disable a cashier.
Since 2026-12-09 the velocity count itself is keyed by the caller's proven phone
too ("Security hardening batch" below), never by the device fingerprint. Attempts are still recorded and
still counted (`fraud_attempts`, `loyalty.fraud.rejected`); only the automatic
punishment is withheld where it cannot be aimed.

Unblock is the **only** way out of BLOCKED — nothing else in the service
clears it. Since V82 it lifts the PHONE's hold and releases every programme. It
refuses an account that is neither BLOCKED nor on a held phone rather than
becoming a general make-it-active lever that bypasses PENDING/INACTIVE.

**Who lifts a fraud hold (owner decision, 2026-12-09): SUPER_ADMIN and the
InnBucks support team, never a merchant.** Until then any MERCHANT_ADMIN member
of the tenant lifted any account's hold: a loyalty account belongs to the
tenant, not a merchant, so nothing bound it to the admin's business, and a
merchant could undo the hold its fraud rule exists to keep. One rule,
`AccessPolicy.fraudHoldLifter()`, reached by both doors:

- **`POST /loyalty/users/{userId}/unblock`** (`@PreAuthorize`
  `hasRole('SUPER_ADMIN') or hasAuthority('loyalty-support:supervise')`):
  - SUPER_ADMIN: unbound, `X-Tenant-Id` required, `CROSS_TENANT` as before; an
    optional `{"reason"}` body becomes a support note.
  - Support: `?lookupId=` (Required, `400 lookup_required`) naming the agent's
    OWN live lookup, and a reason (Required, `400 reason_required`); the account
    must be one of the looked-up customer's memberships (`404
    membership_not_found` / `lookup_not_found`). No `X-Tenant-Id`. Exactly the
    console's unblock (`SupportActionService.unblockBound`).
  - Everyone else (MERCHANT_ADMIN, SHOP_ADMIN, SHOP_USER, CUSTOMER, a support
    AGENT without `:supervise`, read-only access): `403 "403 FORBIDDEN"` "You
    don't have permission to do that.".
- **`POST /loyalty/support/lookups/{lookupId}/memberships/{userId}/unblock`**,
  the support portal's endpoint, unchanged (`:supervise`, bound, reasoned).
- **Why `:supervise`, not `:manage`:** it is the permission the console's
  unblock has required since V55 (agents escalate to a supervisor). Admitting
  `:manage` on the admin endpoint alone would let an agent do through one door
  what the other refuses them. Changing who in support may unblock means
  changing both, in `fraudHoldLifter()` and the console's `@PreAuthorize`.
- **Every lift is recorded**: one `MEMBERSHIP_UNBLOCKED` row in
  `support_activity` (append-only, same transaction as the lift) naming the
  actor (`agent_uuid` / `agent_login`, a SUPER_ADMIN's too), the customer's
  phone, and in `detail` the membership, tenant, `authority`
  (`SUPER_ADMIN` / `loyalty-support:supervise`), `via: admin_endpoint` and the
  note. Console rows are unchanged (no `authority` / `via`). So the supervisor's
  activity feed now also shows a SUPER_ADMIN's lifts.
- Pinned by `FraudHoldUnblockAuthorityTest` (real chain, Postgres),
  `LoyaltyUserAdminControllerSecurityTest`, `AccessPolicyTest` and the known
  gaps in `AuthorizationPolicyEnforcementTest`.

## A fraud hold is a property of the PHONE (V82, 2026-12-16)

**A fraud hold freezes the phone in every programme, not one membership.**
No ticket (owner decision: the bot-abuse batches run without tickets,
2026-12-16). Found in the bot-abuse review: the MAIN wallet is global per
phone, so `status = BLOCKED` on one per-tenant projection froze nothing. The
same phone spent the same wallet through its membership in any other
programme, and a new membership elsewhere started ACTIVE.

- **`phone_holds` (V82) is the fact; a projection's BLOCKED is its cache.** One
  row per held phone: `kind` (AUTOMATIC / MANUAL), `held_at`, `held_by` (the
  agent's login or the SUPER_ADMIN's email; null when automatic), `tenant_id`
  (where an automatic hold tripped), `note` (the reason, at most 500). Written
  only by `PhoneHoldService` (`insertIfAbsent`, `ON CONFLICT DO NOTHING`;
  `deleteByPhone`).
- **Every gate reads the fact first.** `UserService.spendabilityOf` answers
  BLOCKED for a held phone whatever its projection says, so every points spend,
  points transfer and voucher redeem refuses it `403 USER_BLOCKED`. The holder's
  own voucher transfer refuses it too ("This voucher's account is currently
  suspended. Please contact support.", also for a holder account BLOCKED before
  V82), and so does every earn (`TransactionService.post`, every channel), as
  it refused a BLOCKED account. A held phone still RECEIVES points and vouchers
  from someone else; it can use them after the lift. A voucher redeem whose
  holder has no account in the voucher's tenant reads the hold too.
- **Placing a hold** (`PhoneHoldService`):
  - every ACTIVE projection of the phone becomes BLOCKED, in every tenant.
    PENDING and INACTIVE keep their status: they spend nothing, and leaving them
    is what lets the lift restore BLOCKED to ACTIVE without ever skipping a
    registration;
  - the phone is signed out of every loyalty session
    (`LoyaltySessionService.revokeAllForPhone`, reason `fraud_hold` /
    `manual_hold`: every refresh chain, and its access tokens through the Redis
    cutoff after commit). A fleet CUSTOMER token from user-service stays valid,
    but everything it reaches here is refused;
  - holding a held phone again keeps the first hold row and its reason, still
    blocks any ACTIVE projection, signs out again, and is recorded;
  - a newly placed hold counts on `loyalty.phone_hold{action=placed,kind=automatic|manual}`
    (registered at 0).
- **While held, nothing makes the phone spendable:** a membership created is
  born BLOCKED where it would have been born ACTIVE (`createWithWallet`, the
  batch create); a registration makes BLOCKED what it would have made ACTIVE
  (`registerPhone`: still recorded, not counted as promoted); the sweeper's heal
  arm skips a held phone (`findPendingButRegistered`); the spend gate's PENDING
  heal never runs (the hold is checked first).
- **Who places one:**
  - the velocity rule (`FraudService`, AUTOMATIC), only on the caller's own
    PROVEN phone ("The fraud auto-block may only ever act on the CALLER");
  - InnBucks support: `POST /loyalty/support/lookups/{lookupId}/block`
    (`loyalty-support:manage`, the agent's own live lookup, `reason` Required),
    answering `{newlyHeld, membershipsBlocked, tokensRevoked, noteId}`; one
    `PHONE_HELD` activity row, the reason in a note;
  - SUPER_ADMIN: `POST /loyalty/users/{userId}/block` (`X-Tenant-Id` Required,
    `reason` Required), the same hold on the account's phone; `PHONE_HELD` with
    `authority: SUPER_ADMIN`, `via: admin_endpoint`;
  - `AccessPolicy.fraudHoldPlacer()` is the rule (SUPER_ADMIN, else
    `loyalty-support:manage`). Never a merchant: a merchant admin, shop staff
    and customers are 403 on both.
- **Who lifts one: unchanged** (`fraudHoldLifter()`: SUPER_ADMIN, or
  `loyalty-support:supervise` bound to a lookup), so one agent can stop a phone
  but never free one. The unblock lifts the PHONE: it deletes the hold and
  returns every BLOCKED projection of the phone, in every tenant, to ACTIVE
  (status reason cleared); PENDING and INACTIVE keep theirs. It is allowed when
  the named account is BLOCKED or its phone is held (so a held phone whose
  memberships are all PENDING can be released), else `409 USER_NOT_BLOCKED`.
  Counted on `loyalty.phone_hold{action=lifted,kind=manual}`.
- **Locks: none added.** An automatic hold runs in `FraudService.record`
  (REQUIRES_NEW, after the work's transaction through `FraudEvidence`), so it
  never waits on a row its caller holds. Not taken: the per-phone create lock.
  A membership created in the same instant as a hold can be left ACTIVE; the
  spend gate and the earn guard read the hold, so it earns and spends nothing,
  and the lift or the next hold converges it.
- **Residuals, stated:** a partner voucher of a held phone still redeems
  through the partner's own API (that path never reads the holder's account, so
  partners see no change); a fleet CUSTOMER access token is not signed out (it
  reaches nothing here, and user-service's sessions are user-service's).
- **What clients see:** the Super app gets `403 USER_BLOCKED` on spends,
  transfers and voucher transfers in every programme for a held phone, and its
  loyalty session ends. Tills: a held customer's earn and burn are
  `403 USER_BLOCKED`, a code the POS guide already lists; the POS guide tests
  pass unchanged. The Foundry portal and the support portal: the two new block
  endpoints, and the unblock now releases every programme.
- **Deploy:** loyalty-service alone, after V81 (#306). V82 is one new table.
  Rollback is a clean `set image` with a caveat: the old image ignores
  `phone_holds`, so a hold placed on the new image remains only as BLOCKED
  projections (per-tenant blocks the old unblock lifts), and a held phone's
  PENDING or new memberships are no longer refused. Lift holds before rolling
  back.
- Pinned by `PhoneHoldServiceTest`, `FraudServiceAutoBlockTest`,
  `FraudVelocityByCallerTest`, `FraudVelocityCountsOnlyGuessingTest`, the `v82_*`
  cases in `UserServiceTest`, the held-phone earn in `TransactionServiceTest`,
  `PhoneHoldFlowTest` (real chain and Postgres: placing by an agent and by
  SUPER_ADMIN, every refusal, spends refused in every programme, receiving and
  born BLOCKED, the lift releasing every programme),
  `FraudHoldUnblockAuthorityTest`, `AuthorizationPolicyEnforcementTest` and
  `SwaggerResponseCodeUniquenessTest`.

## Points abuse paths closed (FC-84, security review 2026-12-08)

Seven findings, each checked against master (e5be7a9) before fixing. All seven
held; item 7 was still broken after FC-77 (below).

1. **Transfers have a floor, a count and a recipient rule**
   (`TransferService`, `config/TransferProperties`, `loyalty.transfer.*`).
   0.00004 points passed `signum() > 0`, was stored as 0 on both legs
   (NUMERIC(19,4)), created an account and a wallet for any number in the world
   and sent it "you received points"; 0.00005 rounded to 0.0001 on the credit
   leg and minted it.
   - **Whole points only** (`400 TRANSFER_WHOLE_POINTS_ONLY` "Points can only be
     transferred in whole numbers."), **at least `min-points`**
     (`LOYALTY_TRANSFER_MIN_POINTS`, default 1; `400 TRANSFER_BELOW_MINIMUM`
     "You can transfer at least 1 point."). `250.0000` is whole. The same rule
     runs at transfer-QR ISSUE (`TransferService.requireTransferable`), so a QR
     that could never be consumed is never minted.
   - **At most `max-per-window` transfers out of one sender's wallet per
     `window`** (`LOYALTY_TRANSFER_MAX_PER_WINDOW` 20, `LOYALTY_TRANSFER_WINDOW`
     24h; 0 = no count): `429 TRANSFER_LIMIT_REACHED` "You've made 20 transfers
     in the last 24 hours. Please try again later.". The wallet is the phone's,
     so the count spans tenants. Counted from `points_ledger` rows with reason
     `transfer-out` (V55's `(wallet_id, created_at)` index) under a
     transaction-scoped advisory lock `transfer-sender:<walletId>`
     (`PointsLedgerRepository.lockTransferSender`), the `SupportMessageLedger`
     shape, so a burst cannot each see room. No Redis key, so no TTL to get
     wrong. Checked BEFORE the recipient is resolved, so a refused transfer
     creates no account. The lock is taken before any wallet row lock and
     nothing else takes it.
   - **A `toPhone` recipient must be a mobile number of the cell's country**
     (`UserService.normalizeLocalMobile` → `MsisdnValidator.isLocalMobile`:
     the number's own region is `innbucks.country` and libphonenumber types it
     MOBILE or FIXED_LINE_OR_MOBILE): `400 RECIPIENT_NOT_LOCAL_MOBILE` "Points
     can only be sent to a local mobile number."; unparseable stays `BAD_PHONE`.
     A `toUserId` recipient already exists here and is not checked.
   - The Super app is the only client; tills never transfer.
2. **The till's balance lookup answers `points: 0`, `pointsValue: 0` for a
   phone with no account at the brand** (`accountStatus: NONE`; owner decision
   2026-12-08, the guide stays at 2.5). The MAIN wallet is global per phone, so
   it used to hand any till the exact balance a stranger earned at OTHER brands.
   Everything else in that answer is unchanged (200, NONE, `canSpendHere:
   false`, currency, rate, message, fields), and ACTIVE / PENDING / BLOCKED /
   INACTIVE answers are unchanged. `PosGuideV24ContractIT.s61_*` already
   asserted `points: 0` for an unknown phone (one with no wallet anywhere).
3. **A BRAND voucher redeems only at merchants of the issuing merchant's
   ORGANIZATION** (`VoucherService.sameBusinessAndNotEscrow`): a tenant can
   hold several businesses, and nothing settles a voucher's value between two
   of them. A merchant with no `organization_id` matches nothing but itself
   (the issuer's own merchant is matched before). The refusal is the existing
   `403 WRONG_MERCHANT` "This voucher can't be redeemed at this shop.", word for
   word: no new answer a till sees. The issuer is read only on a cross-merchant
   BRAND redeem (one more `requireMerchant`), so an ordinary redeem costs
   nothing new. **Residual, stated:** the delivery message still names the
   brand (tenant) as where a BRAND voucher spends (`NotificationGateway.everyMerchant`);
   naming the business needs an organization name loyalty does not hold.
4. **A refused QR consume writes its evidence after its transaction ends**
   (`QrService.consume`, `SUPPORTS`, running the work in its own
   `TransactionTemplate` and collecting `Evidence` instead of calling
   `FraudService.record`). The REQUIRES_NEW evidence write used to need a
   second pooled connection while the consume held its first (and the QR row
   lock): a burst of bad consumes from one customer token, as many as the pool,
   each held one and waited for another, and every till's earn and burn waited
   behind them. Now one connection at a time, and the evidence still survives
   the refusal. A failed evidence write is a WARN and never replaces the
   refusal. The voucher-redeem, earn-guard and adjustment refusals got the
   same fix in FC-96 (next section).
5. **The per-operator daily adjustment ceiling is race-safe**: an advisory lock
   `adjustment-operator:<operator>` (`LoyaltyTransactionRepository.lockAdjustmentOperator`)
   is taken before the 24-hour sum, only when the ceiling applies (not for
   SUPER_ADMIN on the merchant screen). Parallel adjustments used to read the
   same total and all pass.
6. **A burn that would debit 0 points is refused**: `400 BAD_AMOUNT` "This
   amount is worth less than one point. Enter a larger amount." (the code the
   till already handles), before anything is written. A few ZWG, or a sub-cent
   USD amount, converts to 0 whole points; a points burn under 0.00005 is
   stored as 0; either way the till was told "Points redeemed successfully".
   **Not built, stopped on the POS guide:** rounding the debit UP. With the
   seed rate (100 points a USD), a 2-decimal USD amount always converts to whole
   points, but a normal ZWG burn does not (e.g. 7.00 ZWG at 26.5 is 0.2642 USD
   = 26.42 points: 26 today, 27 rounded up), so rounding up changes a normal
   till burn's `pointsDelta` and `newBalance`, and breaks the balance lookup's
   "use all never overshoots" (it works the value out with the same HALF_UP).
   Needs the owner's call and a guide change.
7. **The fraud auto-block fires** (section above): the caller's account is
   found by `(tenant, proven phone)`. It used to look the caller up with
   `users.findById(the token's userId claim)`, which is never a loyalty row id,
   so nobody was ever blocked. **Residual, closed 2026-12-09:** the velocity
   count was keyed by the caller-chosen `deviceFingerprint`; it is now keyed by
   the caller's proven phone ("Security hardening batch" below). The block only ever
   lands on the caller who presents the failing attempt, and unblock is
   `POST /loyalty/users/{userId}/unblock`. The QR consume never blocks: since
   2026-12-14 its unknown token is QR_NOT_FOUND, outside the counted set (it was
   INVALID_CODE and counted until then, "Guide review fixes" below).

**What tills see:** a 0-point burn is now `400 BAD_AMOUNT` instead of a free
200; a BRAND voucher of another business of the tenant is `403 WRONG_MERCHANT`;
the balance lookup of a phone with no account at the brand reads 0. Nothing
else in POS guide v2.4 changes; `PosGuideV24ShapeTest` passes unchanged.

**Rules not to break:** a transfer's count lock comes before the recipient and
before any wallet lock; a BRAND scope decision compares organizations, never
tenants alone; a new refusal path inside a transaction does not write
REQUIRES_NEW evidence while holding a connection a burst can multiply; a new
count of one actor's writes takes that actor's advisory lock before it sums.

**Deploy:** loyalty-service alone, no migration. Rollback is a clean
`set image` (and reopens the holes).

Pinned by `TransferAbuseLimitsTest`, `TillBalanceServiceTest.fc84_*`,
`BrandWideVoucherPostgresIT.fc84_*`, `QrConsumeEvidenceAfterTransactionTest`,
`AdjustmentCapTest.fc84_*`, `RedemptionValuationTest` (the FC-84 cases),
`FraudServiceAutoBlockTest` (now with real-shaped tokens) and `PointsAbuseRacesIT`
(Postgres: the forced adjustment and transfer races, a QR burst three times the
pool, a dust transfer creating no account).

## Issuance and transfer value limits, watch mode first (2026-12-16)

**Bots are abusing loyalty programmes, and points ISSUANCE and points
TRANSFERS had no value ceilings.** An earn's amount was unbounded (below
10^12); any `TransactionType` could be posted on the earn endpoint (a
TRANSFER-typed earn escapes the V16 reference index and can never be reversed:
`TRANSFER_NOT_REVERSIBLE`); a rule's points per unit times its multiplier times
a campaign's stacked to about 10^7 points per USD (1000 x 100 x 100, each within
its own write-time cap); nothing bounded what one poster, shop or merchant
issued in a day; and a transfer had a count (FC-84) but no value limit. Owner's
decisions (2026-12-16): **everything a partner could meet ships in WATCH mode**
(tills on POS guide v2.6, the partner voucher API, the Super app all integrate
against staging now and must see no change); a host ENFORCES a check later,
with a guide update; the numbers are placeholders the owner will set.

- **Modes** (`config/LimitMode`, bound from `off | watch | enforce` in any letter
  case), one place that gives them meaning (`service/LimitBreaches`, shared by
  both families):
  - `off`: not checked at all, no query, no metric, no log line;
  - `watch` (the default everywhere): counted `outcome=would_refuse`, warned
    about, and the request goes on exactly as before;
  - `enforce`: counted `outcome=refused`, warned about, and refused BEFORE
    anything is written.
  - The WARN is at most ONE per (check, subject) per hour, per replica, from a
    bounded least-recently-used map (10,000 subjects), and names the check, the
    tenant, merchant, shop and poster ids, the value and the limit. Never a
    phone, never a reference. The metric counts every crossing; the log is the
    pointer.
- **The issuance guard** (`service/IssuanceGuard`, `loyalty.issuance.*`) runs in
  ONE place: `TransactionService.post` (the 5-argument one), right after the
  rules engine has priced the earn and before its row or any wallet is written.
  Every door that issues points passes it: `POST /loyalty/transactions`, the
  till's guest checkout (`ShopCheckoutService.tillCheckout`), a merchant QR's
  consume, and the ticketing S2S earn (the internal shop checkout never earns).
  A refusal rolls back the earn's transaction, the PENDING account
  `findOrCreatePending` made for a new phone included. Each check has its own
  mode:

  | check (`check` tag) | key / env (default) | refusal when enforced |
  |---|---|---|
  | `type` | `type-check` / `LOYALTY_EARN_TYPE_CHECK` (watch): the earn's type is TRANSFER, REDEMPTION or ADJUSTMENT | `400 EARN_TYPE_NOT_ALLOWED` "This transaction type can't earn points." |
  | `sale_ceiling` | `sale-ceiling-check` / `LOYALTY_EARN_SALE_CEILING_CHECK` (watch), `max-sale-base-amount` / `LOYALTY_EARN_MAX_SALE_BASE_AMOUNT` (10000): the sale's USD `baseAmount`, after `fx.toBaseWithRate` | `400 SALE_AMOUNT_TOO_LARGE` "This sale is above the largest amount that can earn points." |
  | `points_ceiling` | `points-ceiling-check` / `LOYALTY_EARN_POINTS_CEILING_CHECK` (watch), `max-points-per-earn` / `LOYALTY_EARN_MAX_POINTS_PER_EARN` (1000000) | `400 EARN_TOO_LARGE` "This sale earns more points than one sale may." |
  | `rate_ceiling` | `rate-ceiling-check` / `LOYALTY_EARN_RATE_CEILING_CHECK` (watch), `max-effective-rate` / `LOYALTY_EARN_MAX_EFFECTIVE_RATE` (1000 points per USD) | `400 EARN_RATE_TOO_HIGH` "The points rate for this sale is above the allowed maximum." |
  | `poster_budget`, `shop_budget`, `merchant_budget` | `budget-check` / `LOYALTY_ISSUANCE_BUDGET_CHECK` (watch), `window` / `LOYALTY_ISSUANCE_WINDOW` (PT24H), `poster-budget` / `LOYALTY_ISSUANCE_POSTER_BUDGET` (2000000), `shop-budget` / `LOYALTY_ISSUANCE_SHOP_BUDGET` (2000000), `merchant-budget` / `LOYALTY_ISSUANCE_MERCHANT_BUDGET` (20000000) | `429 ISSUANCE_LIMIT_REACHED` "This shop has issued the most points allowed for now. Please try again later." (one message for all three; the metric and the log say which) |

  - Checked in that order. Under watch every crossing is counted; under enforce
    the first enforced crossing throws (a watched check before it is still
    counted). A ceiling or budget must be positive: `off` switches a check off,
    never 0 (a 0 fails the boot).
  - **The rate** is `RulesEngine.Evaluation.effectiveRate`: the rule's points per
    unit times its multiplier times the campaign's, before `maxPointsPerTxn` and
    the FLOOR. Null when no rate was applied (no rule, REFUND / ADJUSTMENT, below
    the earning floor), and then not checked. Worked out beside the points,
    never into them: the points are computed exactly as before.
  - **The type check also runs where an earn is SET UP**, same mode and metric:
    a MERCHANT QR's issue (its `transactionType` is the type its scan earns as;
    a USER (transfer) QR's type earns nothing and is not checked), `POST
    /loyalty/rules`, `POST /loyalty/rules/campaigns` (a campaign with no type
    multiplies every type and is not checked), and merchant onboarding's
    `loyaltyOverride` (it creates a rule). Rules and campaigns have no update
    endpoint. None of the three types is produced on an earn path by this
    service; only a caller's own `type` (or a QR's) could name one.
- **The budgets** sum what the same POSTER (the row's `posted_by`: the token's
  userId, so a POS key, a cashier, or the scanning customer on a QR consume),
  the same SHOP and the same MERCHANT issued in the rolling window, plus this
  earn. Issued = `status = 'POSTED'` (a reversed earn no longer counts),
  `points_delta > 0`, type not TRANSFER / REDEMPTION / ADJUSTMENT (a transfer's
  credit leg moves points that already existed; a reversal's compensation is an
  ADJUSTMENT). `LoyaltyTransactionRepository.ISSUED_BY_POSTER_SQL` /
  `ISSUED_AT_SHOP_SQL` / `ISSUED_BY_MERCHANT_SQL`, binding
  `IssuanceGuard.NON_EARNING_TYPE_NAMES` (the type check's own set: one
  definition). A null poster (S2S) or shop skips that sum; the budget check
  `off`, or an earn of 0 points, runs no sum at all.
  - **A SOFT tripwire, by design: no lock.** Earns landing at the same moment can
    each see room, so the total can overshoot by what they issue together. A
    lock per poster, shop and merchant on every earn would serialise a
    merchant's tills for a check that only has to notice a bot.
  - **Cost:** up to three indexed range sums per earn that issues points, the
    merchant's over its whole window of rows. Milliseconds at the cells'
    volumes; a merchant with tens of thousands of earns a day pays a scan of
    that size per earn. If that ever shows in latency, switch `budget-check` off
    or move to per-hour bucket counters.
- **The transfer value limits** (`loyalty.transfer.*`, `TransferService`): at most
  `max-points-per-transfer` (`LOYALTY_TRANSFER_MAX_POINTS_PER_TRANSFER`, 50000) in
  one transfer (`400 TRANSFER_ABOVE_MAXIMUM` "You can transfer at most 50000
  points at a time."), and at most `max-points-per-window`
  (`LOYALTY_TRANSFER_MAX_POINTS_PER_WINDOW`, 100000) sent out of the sender's
  wallet in the existing `window`, this transfer included (`429
  TRANSFER_VALUE_LIMIT_REACHED` "You can transfer at most 100000 points in 24
  hours."). The numbers in the messages are the cell's. ONE mode for both,
  `value-limits` (`LOYALTY_TRANSFER_VALUE_LIMITS`, watch); metric
  `loyalty.transfer.value_limit{check=per_transfer|per_window}`. Whole points,
  at least 1, and the per-transfer maximum at least `min-points` (else the boot
  fails).
  - **Under the SAME sender lock as the FC-84 count, and in this order:** lock,
    count, per-transfer maximum, window sum, all before the recipient is
    resolved, so a refused transfer creates no account. The lock is taken once,
    whenever the count or the value window runs (a cell with the count off and
    the value limits on now takes it).
  - **THE window sum is `TransferService.pointsSentInWindow`**: the negated sum
    of the wallet's `transfer-out` ledger deltas since now minus `window` (the
    same rows `sentInWindow` counts; V55's `(wallet_id, created_at)` index).
    Never a second copy.
  - The per-transfer maximum also runs where a transfer QR is ISSUED
    (`requireTransferable`, same mode; no lock, no ledger read).
  - A TransferService built by hand (no metrics wired) checks no value limit, so
    the FC-84 tests stand unchanged.
- **The transfer-limits read** (`GET /loyalty/users/me/transfer-limits`) gains
  `maxPointsPerTransfer`, `maxPointsPerWindow`, `pointsTransferredInWindow`,
  `pointsLeftInWindow` ONLY when the cell ENFORCES the value limits: appended,
  `@JsonInclude(NON_NULL)`, so in watch or off mode the body is byte for byte
  what it was (`TransferLimitsWatchModeBodyTest` pins the exact string). Still
  advisory and lock-free.
- **Metrics** (every series registered at 0): `loyalty.issuance.limit{check=type|sale_ceiling|points_ceiling|rate_ceiling|poster_budget|shop_budget|merchant_budget, outcome=would_refuse|refused}`
  and `loyalty.transfer.value_limit{check=per_transfer|per_window, outcome}`.
  Before enforcing a check on a host, read its `would_refuse` there: that is
  what enforcing would have refused, partners' traffic included.

**Rules not to break:** refuse before any write (row, wallet, QR token, rule,
campaign, merchant); never decide on a request field the caller can set: the
poster is the token's, the type, USD value, points and rate are the rules
engine's and FX's; the budgets are soft bounds, never a reason to add a lock on
the earn path; one definition of each window sum; WATCH is the shipped default,
and enforcing a check is partner-visible (a guide update first). The guest
checkout, the QR consume and the ticketing S2S earn can return the issuance
refusals too once enforced; their Swagger and the POS guide are updated with
the enforcement, not before.

**What production sees:** nothing a client can tell. Every check is in watch
mode; the only new things are two metric families, the throttled WARN lines,
up to three indexed sums per earn that issues points, and one ledger sum per
transfer. Swagger gains the enforce-mode answers (named examples) on `POST
/loyalty/transactions` (and a new 429), `POST /loyalty/transfer`, `POST
/loyalty/qr/issue`, `POST /loyalty/rules`, `POST /loyalty/rules/campaigns`,
`POST /loyalty/merchants`, and the transfer-limits read. No gateway change
(`/loyalty/**` is routed); no cell key is needed (the defaults are in
`application.yaml`).

**Deploy:** loyalty-service alone. **V81** adds one index,
`idx_txn_posted_by_created_at (posted_by, created_at)`, for the poster sum
(`idx_txn_posted_by` alone would read every row a busy key ever posted, on every
earn); the shop and merchant sums use V13's and V57's indexes. Plain `CREATE
INDEX` like V57/V59/V60, not CONCURRENTLY: Flyway runs it in a transaction,
where CONCURRENTLY is not allowed. The build holds a SHARE lock on
`loyalty_transactions`, so earns, burns, transfers and reversals WAIT for it
(none fails): well under a second at the cells' row counts; on a much larger
table build it CONCURRENTLY by hand first (`IF NOT EXISTS` then makes V81 a
no-op), or deploy at a quiet time. **Rollback:** a clean `set image`; the index
stays and is harmless. Nothing was enforced, so no client notices either way.

Pinned by `IssuanceGuardTest` (each check in the three modes, the WARN throttle,
the series at 0, the properties), `IssuanceGuardWiringTest` (the one call in
`TransactionService.post` with the priced earn and the token's poster, refused
before any write, the set-up checks, the rate the rules engine reports),
`TransferValueLimitsTest` (both limits in the three modes, under the one lock
before the recipient, the QR issue, the read's fields only when enforced),
`TransferLimitsWatchModeBodyTest` (the read's body through the real MVC stack)
and `IssuanceBudgetPostgresIT` (the sums count only POSTED issuing rows of their
subject in the window, each sum's index by EXPLAIN, the transfer window counts
only the sender's `transfer-out` rows, and an enforced refusal leaves no row, no
PENDING account and no wallet). `PosGuideV26ShapeTest`, `PosGuideV26ContractIT`
and the existing tests of every service it touches pass unchanged.

## Messages a bot can make us send are bounded (2026-12-16)

**Every SMS / WhatsApp loyalty sends to a customer now passes ONE check,
`integration/CustomerMessageGuard`, before its first channel is tried: the
recipient must be a mobile number of this cell's country, and the message must
fit a per-recipient and a per-merchant budget kept in Redis.** Bots are abusing
loyalty programmes, and every message is money and a reputation risk for
InnBucks' own sender: a till, a portal user or a customer could make us text any
valid number in the world (only `TransferService` used FC-84's
`normalizeLocalMobile`), as often as they liked, with a 200-character merchant or
shop name printed verbatim. Owner decision (2026-12-16): **nothing may change for
partners** (GAAP's till on POS guide v2.6, the partner voucher API / MWOS, the
bank's support portal). Where a partner could meet it, the message is simply not
sent and counted; only our own apps (Super app, Foundry portal) get new refusals.
No ticket (these batches run without tickets).

- **The guard never refuses the action.** The earn, voucher, transfer has already
  happened; the guard only decides whether its message goes out, and counts every
  one it stops on `loyalty.message.suppressed{reason, kind}`. It never throws (a
  fault in it sends the message). It is asked ONCE per message, before the first
  channel, so a WhatsApp-then-SMS fallback counts once.
  - **Where:** `NotificationGateway` (every method, `sendNow` included),
    `MemberActivityNotifier.dispatch`, `GuestCheckoutNotifier`,
    `TenantMemberNotifier` (the phone legs only; the email leg is not a phone
    message). Each takes it by setter, defaulting to `CustomerMessageGuard.permitAll()`,
    so a notifier built with `new` in a unit test behaves as before.
  - **The one exception: `SupportMessageService`** (the bank support portal's
    messages). A stopped message there would reach the portal as `502
    message_not_delivered`, a partner-visible change; those messages are already
    bounded by the agent's own limits and audited.
  - `CustomerMessageGuardWiringTest` scans `src/main` and fails on any class that
    calls `sendSms(` / `sendCustomNotification(` without being in its guarded
    list (or the stated exception). A new sender goes through the guard.
- **M1, local mobiles only** (`loyalty.messages.local-mobile-only`,
  `LOYALTY_MESSAGES_LOCAL_MOBILE_ONLY`, default `true`; `false` is the rollback
  lever): `MsisdnValidator.isLocalMobile` against `innbucks.country`, FC-84's
  rule. Any other recipient: not sent, `reason=not_local_mobile`. A customer
  registered on another country's number therefore gets no loyalty messages.
  - **Refused up front on OUR apps only**, with FC-84's code and the voucher's own
    words, `400 RECIPIENT_NOT_LOCAL_MOBILE` "Vouchers can only be sent to a local
    mobile number." (`UserService.normalizeLocalMobile(raw, message)`;
    unparseable stays `BAD_PHONE`), before anything is written: the portal's
    `POST /loyalty/vouchers/issue` (a typed `assigneePhone`; a recipient named by
    account is not checked, its message is guarded), `POST /loyalty/vouchers/{id}/transfer`
    (a `toPhone`, checked before the voucher is locked; customer and staff), and
    each line of a voucher list (`LIST_INVALID`, the same words as a line error,
    `VoucherListCsv.parse(…, localMobile)`).
  - **Deliberately NOT refused:** a paid purchase order's issue
    (`issueFromOrder`: the money has moved, so a refusal would strand it), the
    partner voucher API, the till's earn, guest checkout and every other
    POS-pinned endpoint. Their messages are skipped by the guard instead. A voucher's
    `senderPhone` is still never refused (as before); its sender copy is guarded.
- **M2, business names in messages.** A NEW merchant or shop name that reads as a
  link (`PersonNames.containsLink`, the FC-82 rule) is refused `400 "Validation
  failed"` `{"name": "can't contain a link or a web address"}`
  (`PersonNames.refuseLink`): `POST /loyalty/merchants`, `POST` / `PUT
  /loyalty/shops`, and a bulk-upload row (a failed row, "name can't contain a link
  or a web address"). Only the link rule: a business name keeps its 200 limit. At
  SEND time every merchant, shop and brand name goes through
  `MessageNames.forMessage`: a name that reads as a link is LEFT OUT (every
  template already reads without one: "Show this code at checkout", "our shop"),
  and one longer than 40 characters is cut at the last space. Stored names are
  never changed.
- **M3, budgets** (`loyalty.messages.*`): at most `recipient-budget`
  (`LOYALTY_MESSAGES_RECIPIENT_BUDGET`, 20) messages to one phone, and
  `merchant-budget` (`LOYALTY_MESSAGES_MERCHANT_BUDGET`, 10000) caused by one
  merchant, per `window` (`LOYALTY_MESSAGES_BUDGET_WINDOW`, 24h; a FIXED window
  from the first message). 0 = that budget off. Over: not sent,
  `reason=recipient_budget|merchant_budget`.
  - **One Lua script (`CustomerMessageGuard.TAKE`) checks every key, then counts
    the message on all of them and sets each key's TTL in the same call** (and
    re-sets it on a key found without one). Never INCR then EXPIRE. A message
    refused by one budget is counted against neither. Keys
    `loyalty:msg:budget:phone:<sha256(E.164)>` (never the phone) and
    `loyalty:msg:budget:merchant:<id>`.
  - **Redis unavailable: the message is SENT** (fail open: a message is not a
    safety key) and counted on `loyalty.message.budget_unavailable{kind}`.
  - **Which merchant:** the voucher's for its code, sender copy and expiry
    warning; the merchant where it was USED for a use notice; the earning
    merchant for an earn (`notifyPointsEarnedAt`), the burning one for a
    redemption, the adjusting one for an adjustment, the till's for a guest
    checkout, the order's for the Flow 2 code and receipt. Transfers, the unlock
    notice, tenant attach and voucher LISTS (`sendNow`'s 3-argument form) count
    against the recipient only.
  - **Voucher codes are inside the recipient budget**, on purpose: the defaults
    are far above normal use (a customer earns a few times a day). The expiry
    sweep's warnings count too, and a stopped one is never retried (it is stamped
    first); a phone that has had 20 messages today is being flooded anyway.
  - A voucher LIST line the guard stops is a failed attempt saying why ("Not sent:
    messages go only to local mobile numbers." / "...has had the most messages
    allowed for now."), retried by the list's own backoff, shown on the portal's
    delivery report.
- **M4, no notice on the holder's own use in the app.** `VoucherService.doRedeem`
  skips `notifyVoucherUsed` when the caller's PROVEN phone
  (`CallerDetails.currentProvenPhone`, a plain customer) is the voucher's holder:
  part uses of 0.01 are allowed, so the notice after every use let a holder make
  us text their phone without limit, and their own screen already shows what was
  used and what is left. A use by a till, staff, a partner or anyone else still
  notifies the holder.
- **M5, whole points.**
  - **The merchant screen's adjustment** (`POST /loyalty/transactions/adjust`):
    `points` must be a whole number other than 0, `400 ADJUSTMENT_ZERO` "An
    adjustment must move at least 1 point." / `400 ADJUSTMENT_WHOLE_POINTS_ONLY`
    "Points can only be adjusted in whole numbers.", before anything is read or
    written. Zero used to skip the ceilings and write a row; a 0.00001 adjustment
    was stored as 0 and texted.
  - **COUNT caps on it** (`loyalty.adjustment.max-count-per-operator`,
    `LOYALTY_MAX_ADJUSTMENTS_PER_OPERATOR` 200; `max-count-per-customer`,
    `LOYALTY_MAX_ADJUSTMENTS_PER_CUSTOMER` 10; per rolling 24h; 0 = off): the
    points ceilings alone let 20,000 one-point adjustments, and 20,000 SMSes, a day
    through. Refused like the ceilings (403, the refusal recorded as
    `ADJUSTMENT_LIMIT` evidence, SUPER_ADMIN exempt on this screen): `403
    ADJUSTMENT_COUNT_LIMIT_EXCEEDED` "You've posted the most adjustments allowed in
    24 hours. Ask a super admin to make this one." / `403
    ADJUSTMENT_CUSTOMER_LIMIT_EXCEEDED` "This customer has had the most
    adjustments allowed in 24 hours. Ask a super admin to make this one.". 403, not
    429/409, to match the two ceilings the portal already handles.
    - **Exact under concurrency:** the operator count runs under the existing
      `adjustment-operator:` advisory lock (now also taken when only the count
      applies); the customer count under a new `adjustment-customer:<loyalty user
      id>` lock, taken after it and before any wallet lock, by nothing else.
      Counted: ADJUSTMENT rows that are not a reversal's compensation
      (`reverses_id IS NULL`), any status (each one texted).
  - **The bank support portal's adjustment is unchanged** (`adjustAs`, a partner
    surface): it already refuses fractions and 0 itself, and gets no count cap.
  - **A customer's own spend:** `POST /loyalty/redeem` with a plain customer's
    token, and the S2S shop checkout (`POST /loyalty/internal/shop-checkout`,
    the Super app through payment-service), refuse a fraction of a point with `400
    REDEEM_WHOLE_POINTS_ONLY` "Points can only be spent in whole numbers."
    (`RedemptionService.requireWholePointsSpend`), before anything is read or
    written. **The till's burn and guest checkout are unchanged** (POS-pinned,
    fractional points burns allowed). An amount already converts to whole points.
    The ticketing S2S burn is unchanged.
- **M6, voucher codes have their own pool.** `NotificationGateway.deliver` (issue,
  a paid order's issue, a transfer's rotated code) and `notifyPayAtRedeemCode`
  run on `voucherDeliveryExecutor` (core 1 / max 2 / queue 1000, drop and count),
  so a flood of other notices on `notificationExecutor` can no longer drop a
  voucher's code. Its drops are `loyalty.notify.rejected{executor="voucher_delivery"}`,
  registered at 0: alert on any increase. The sender copy stays on the shared
  pool; voucher LISTS were never on either (their job sends synchronously and
  retries).
- **Metrics** (every series registered at 0): `loyalty.message.suppressed{reason=not_local_mobile|recipient_budget|merchant_budget, kind=voucher|voucher_notice|points|guest_checkout|tenant_member}`
  (Prometheus `loyalty_message_suppressed_total`),
  `loyalty.message.budget_unavailable{kind}` (`loyalty_message_budget_unavailable_total`),
  `loyalty.notify.rejected{executor="voucher_delivery"}` (`loyalty_notify_rejected_total`).
  A rising `not_local_mobile` after deploy is mostly existing foreign-number
  customers; a rising `recipient_budget` on one kind is someone flooding a number.

**Rules not to break:** a new customer message asks the guard once, before its
first channel, naming the merchant whose activity caused it; the guard never
refuses an action and never throws; every budget key gets its TTL in the same
script; budgets fail OPEN; a new refusal that a till, the partner API or the
support portal could meet is not added (skip the message and count it instead);
the voucher code stays on its own pool; never print a stored business name in a
message without `MessageNames.forMessage`.

**What production sees:** customers registered on a non-ZW number stop getting
loyalty messages; a phone gets at most 20 loyalty messages a day and a merchant's
activity at most 10,000; a merchant or shop name with a link is left out of
messages; a holder's own in-app voucher use sends no notice. Tills, the partner
voucher API and the support portal: no new answer. The Super app: `400
RECIPIENT_NOT_LOCAL_MOBILE` on a voucher transfer to a non-local number, `400
REDEEM_WHOLE_POINTS_ONLY` on a fractional own spend. The Foundry portal: the
voucher issue / transfer / list refusals, the name-with-a-link 400 on merchants
and shops, and the adjustment 400s and 403s. Swagger documents each.

**Deploy:** loyalty-service alone, no migration (the count queries use V81's
`(posted_by, created_at)` index and `idx_txn_user`), no cell key needed (defaults
in `application.yaml`). Owner decision: staging first. **Rollback:** a clean `set
image`; the Redis keys expire on their own within a day. Without a rollback,
`LOYALTY_MESSAGES_LOCAL_MOBILE_ONLY=false` and budgets `0` switch the message
checks off.

Pinned by `CustomerMessageGuardTest` (local mobiles, both budgets, keys, fail
open, the series at 0), `CustomerMessageGuardRedisIT` (the script on real Redis:
exact limit under a burst of 50, TTLs, a stray key healed, a refused message
counted nowhere), `CustomerMessageGuardWiringTest` (every notifier stops what the
guard stops, with the right kind and merchant; the source scan; the voucher pool),
`MessageNamesTest`, `ShopServiceTest` / `MerchantServiceTest` (the link refusals),
`VoucherRecipientLocalMobileTest`, `VoucherBalanceRedemptionTest` (the holder's own
use), `AdjustmentCapTest` (whole points, the count caps, the support path
unchanged), `PointsAbuseRacesIT` (fifteen operators racing one customer: exactly
ten land), `RedemptionWholePointsTest`, `ShopCheckoutServiceTest`,
`NotificationExecutorPolicyTest` and `MessageLimitsBindingTest` (the new keys bind
through Spring Boot's real binder). `PosGuideV26ShapeTest` and
`PosGuideV26ContractIT` pass unchanged.

**A binding trap found on the way, worth knowing for every properties record:**
Spring Boot binds a nested record only through a constructor it can pick. A
record with a second public constructor (a back-compat one) is NOT bound unless
its canonical constructor carries `@ConstructorBinding`; it silently keeps its
defaults, with no error. `LoyaltyProperties.Adjustment` gained one with its
back-compat constructor (pinned by `MessageLimitsBindingTest`).

## Lookups, QR codes and guess locks are bounded per caller (2026-12-17)

**One caller can no longer test phone numbers at the gateway's full rate, keep
any number of QR codes live, or lock a whole chain's voucher redemption with
one till's junk codes.** Bot-abuse batch 3, no ticket (owner: these batches run
without tickets). Owner decision (2026-12-16): staging first, and **nothing may
change for partners** (GAAP's till on POS guide v2.6, the partner voucher API /
MWOS, the bank's support portal): every limit a partner could meet ships in
WATCH mode (counted, refuses nothing) with a per-host switch; only our own apps
(Super app customer tokens, Foundry portal staff tokens) are enforced by default.

- **L3a, a lookup budget per caller** (`service/LookupBudget`,
  `config/LookupLimitProperties`, `loyalty.lookups.*`). The gateway allows one
  token 50 requests a second, about 4.3 million phone numbers a day.
  - **Which reads:** the till's `POST /loyalty/shops/{shopId}/balance-lookup`
    (the PHONE form only: a presence code proves the customer is there),
    `GET /loyalty/vouchers/users/by-phone/{phoneNumber}/active` (after the
    owner check), `GET /loyalty/reports/user/phone/{phone}`,
    `GET /loyalty/reports/points/user/phone/{phone}` and
    `POST /loyalty/support/customers/lookup`. A new by-phone lookup calls
    `lookupBudget.spend(...)` (or `spendSupport`) before it reads the phone,
    and goes in `LookupBudget.Lookup` and `LookupBudgetWiringTest`.
  - **Who, from the verified token only:** a POS key (`CallerDetails.isPosApiKey`,
    keyed by the KEY id: a merchant-wide key is one budget for its chain), a
    support agent (keyed by `SupportAgent.uuid`), any other non-customer token
    (`staff`: keyed by `userUuid`, else the subject; a cashier signed in as a
    person is staff). A plain customer reads only their own phone and is never
    counted.
  - **Two FIXED windows per caller** (an hour and a day, each from the first
    lookup in it), counted by `service/FixedWindowCounter`: ONE Lua script INCRs
    every key and gives it its TTL in the same call (re-set on a key found
    without one). Every call counts, a refused one included (a fixed window
    still ends on time). Keys `loyalty:lookup:budget:<caller>:<sha256(id)>:h|d`.
  - **Defaults:** POS key `watch`, 3000 an hour / 30000 a day (a merchant-wide
    key serving 50 tills that each look a customer up every minute);
    support `watch`, 300 / 2000 (every support token comes through the bank's
    portal, a partner surface); staff `enforce`, 300 / 2000 (one lookup every
    12 s for a whole hour, four a minute for a working day: far above a person,
    far below a script). 0 = that window off. Env:
    `LOYALTY_LOOKUPS_{POS_KEY,STAFF,SUPPORT}_MODE` / `_PER_HOUR` / `_PER_DAY`.
  - **Refusal (enforced only):** `429 LOOKUP_LIMIT_EXCEEDED` "Too many customer
    lookups from this account. Please try again later." with `Retry-After`,
    `Cache-Control: no-store` and `data.retryAfterSeconds` (when the later of the
    windows it is over ends); on the support surface the same with its lowercase
    style, `lookup_limit_exceeded`. Before the lookup runs. `TooManyRequestsException`,
    its own `GlobalExceptionHandler` method.
  - **Redis unavailable: the lookup goes on** (fail open: a lookup is not a
    safety key) and `loyalty.lookup.budget_unavailable{caller}` counts it.
  - **Not covered, stated:** `POST /loyalty/redeem` by `assigneePhone` and the
    guest checkout still answer per-phone (404 / USER_*), they are writes a till
    needs; the staging-only `/loyalty/public/customers/{phone}/**` (off in
    production); the by-id reports (a UUID cannot be enumerated).
- **L3b, QR caps** (`service/QrLimits`, `config/QrLimitProperties`,
  `loyalty.qr-limits.*`). Two caller kinds: TILL (every issuer that is not a
  plain customer: a till's supervisor issues merchant QRs, POS guide v2.6) is
  `watch` by default (`LOYALTY_QR_TILL_LIMITS`); CUSTOMER (a Super app transfer
  QR) is `enforce` (`LOYALTY_QR_CUSTOMER_LIMITS`).
  - **TTL cap** (`max-ttl-seconds`, `LOYALTY_QR_MAX_TTL_SECONDS`, 900, at least
    30): a requested `ttlSeconds` above it is lowered to it when enforced, and
    counted `would_clamp` when watched. Never refused: the answer's shape is
    the same, only `expiresAt` is earlier. The configured default
    (`loyalty.qr.ttl-seconds`, 300) is never lowered.
  - **Live-QR cap** (`max-live-per-issuer`, `LOYALTY_QR_MAX_LIVE_PER_ISSUER`, 50;
    0 = off): unused, unexpired QR codes per issuer. **V83** adds
    `qr_tokens.issued_by` (the token's `userUuid`; for a transfer QR whose token
    carries none, the sender's loyalty account; NULL on older rows, which are
    not counted) and the partial index `idx_qr_issued_by_live (issued_by,
    expires_at) WHERE used_at IS NULL`. Enforced: counted under a transaction
    advisory lock `qr-issuer:<id>` (taken only when enforced, so a till's issues
    never queue on it in watch mode), refused `429 QR_LIMIT_REACHED` "You have
    too many QR codes waiting to be scanned. Use one or let it expire, then try
    again." with `Retry-After` = when the first of them expires, before the row
    is written. Watched: counted `would_refuse`, no lock.
  - **Consume misses** (`miss-evidence-per-hour`, `LOYALTY_QR_MISS_EVIDENCE_PER_HOUR`,
    20; 0 = no cap): a consume of an unknown token writes its QR_NOT_FOUND
    fraud row at most 20 times an hour per caller (account, else proven phone,
    else subject; Redis fixed window). Past it the SAME 404 is answered and no
    row is written. Redis unavailable: written, as before. A 192-bit token
    cannot be guessed, so a stream of misses is only rows. Counted on
    `loyalty.qr.consume_miss{outcome=recorded|not_recorded|unchecked}`.
- **L3c, the guess lock is per key AND shop for a POS key**
  (`VoucherGuessGuard.callerIdentity`). A POS key's token names the KEY as its
  `userUuid`, and a merchant-wide key serves a whole chain: five junk codes in a
  minute from ONE till locked voucher redemption at EVERY shop on that key for
  30 minutes, a denial of service on a partner by anyone with one till's
  access. A POS key token naming a shop is now `staff:<key id>:shop:<shop id>`;
  one naming none keeps `staff:<key id>`. People (cashiers, admins) and
  customers keep their identities. It only narrows a lock: nobody gets a new
  refusal. Manual unlock (runbook): `printf 'staff:<key id>:shop:<shop id>' |
  sha256sum | cut -c1-32`. Locks taken under the old key-only identity end on
  their own within 30 minutes of the deploy.
- **L3d:** `VoucherService.baseAt`'s `BigDecimal.ZERO.setScale(4)` names
  `RoundingMode.UNNECESSARY` (exact), like its neighbours (Qodana).
  `SetScaleRoundingModeTest` fails on any `setScale(n)` in main code without a
  rounding mode (it throws `ArithmeticException` the first time a value needs
  rounding).
- **Metrics** (every series registered at 0):
  - `loyalty.lookup.limit{caller=pos_key|staff|support, lookup=balance_lookup|vouchers_by_phone|report_user_by_phone|report_points_by_phone|support_customer_lookup, outcome=would_refuse|refused}`
    (Prometheus `loyalty_lookup_limit_total`; only the caller/lookup pairs
    that can happen);
  - `loyalty.lookup.budget_unavailable{caller}` (`loyalty_lookup_budget_unavailable_total`);
  - `loyalty.qr.limit{check=ttl|live, caller=till|customer, outcome=would_clamp|clamped|would_refuse|refused}`
    (`loyalty_qr_limit_total`);
  - `loyalty.qr.consume_miss{outcome}` (`loyalty_qr_consume_miss_total`).
  - Before enforcing a partner-facing mode on a host, read its `would_refuse`
    / `would_clamp` there. A WARN names the check, caller kind and a ref (never a
    phone), at most once an hour per check and subject (`LimitBreaches`).

**Rules not to break:** a lookup budget, a QR cap or a guess identity is read
from the verified token, never a request field; every Redis key gets its TTL in
the same script, and the budgets fail OPEN; a limit a till, the partner API or
the support portal could meet ships in watch mode and is enforced only with a
guide update; the live-QR cap's lock is taken only when enforced; a POS key's
guess identity keeps its shop; `setScale` always names its rounding mode.

**What production sees:** tills, the partner voucher API and the support portal:
nothing (watch mode; `PosGuideV26ShapeTest` and `PosGuideV26ContractIT` pass
unchanged). One till's junk voucher codes now lock only that shop, never the
key's other shops. The Foundry portal: `429 LOOKUP_LIMIT_EXCEEDED` past 300
by-phone lookups an hour or 2000 a day per account (balance lookup, vouchers by
phone, both reports by phone). The Super app: a transfer QR asked for with a
`ttlSeconds` above 900 expires at 900; a 51st live transfer QR is `429
QR_LIMIT_REACHED`. Fewer QR_NOT_FOUND fraud rows from a caller flooding consumes.
Swagger documents each 429 (named examples, the partner-facing ones marked
"only when enforced"). No gateway change; no cell key needed.

**Deploy:** loyalty-service alone. **V83** adds one nullable column and one
partial index on `qr_tokens` (a brief SHARE lock: QR issue and consume wait,
none fails; the table is small and purged by retention). **Rollback:** a clean
`set image`; the old image ignores `issued_by`, and the Redis keys expire within
a day. Without a rollback: `LOYALTY_LOOKUPS_STAFF_MODE=watch` (or `off`) and
`LOYALTY_QR_CUSTOMER_LIMITS=watch` stop every new refusal.

Pinned by `LookupBudgetTest` (kinds, keys, modes, refusal, fail open, series at
0), `LookupBudgetWiringTest` (the five reads spend it, the till's writes do not),
`FixedWindowCounterRedisIT` (the script on real Redis: TTLs, a stray key healed,
a burst of 50 lets exactly 20 through), `QrLimitsTest` (TTL, live cap, miss
budget, and the QrService wiring: issuer stamped, refused before the save, the
same 404 with no row), `QrLiveCapPostgresIT` (the count, V83's index by EXPLAIN,
the 51st refused), `VoucherGuessGuardTest` (the POS key and shop identity, one
till's lock not blocking another shop), `LookupAndQrLimitsBindingTest` (the keys
bind through the real binder, the yaml names each), `GlobalExceptionHandlerDispatchTest`
and `SetScaleRoundingModeTest`.

## Outage risks are bounded: reports, exports, caps, lock waits, sweeps, unpaid orders (2026-12-17)

**One caller, or one slow statement, can no longer take the service down for
everyone.** Bot-abuse batch 4 ("outage risks"), no ticket (owner: these batches
run without tickets). Owner decision (2026-12-16): staging first, and **nothing
may change for partners** (GAAP's till on POS guide v2.6, the partner voucher
API / MWOS, the bank's support portal): a refusal a partner could meet ships in
WATCH mode; portal-only refusals (Foundry console) are enforced. Every new
metric series is registered at 0.

- **O1, a points time series covers at most 366 days, both days included**
  (`ReportingService.requireSeriesRange`, `MAX_SERIES_DAYS`):
  `GET /loyalty/reports/points/time-series` builds one row per day in Java, so a
  `from` in year 1 built millions of rows. Over it: `400 RANGE_TOO_LONG` "from
  and to can be at most 366 days apart, both days included. Ask for a shorter
  range.", before any query. Only that day-by-day report: the SQL-aggregated
  reports and every POS-guide read (`/transactions/my-shop` included) are
  unchanged.
- **O2, exports are bounded** (`GET /loyalty/reports/transactions/export`,
  `/reports/vouchers/export`, `/reports/vouchers/export/operator`; Foundry
  portal only):
  - **Concurrency** (`service/ExportGate`): at most `export-max-concurrent`
    (`LOYALTY_EXPORT_MAX_CONCURRENT`, 2) running per replica, and
    `export-max-per-caller` (`LOYALTY_EXPORT_MAX_PER_CALLER`, 1) per account
    (userId, else email). Over either: `429 EXPORT_BUSY` "An export is already
    running. Please wait for it to finish, then try again." with `Retry-After`
    (`LOYALTY_EXPORT_RETRY_AFTER_SECONDS`, 30). Per replica, in memory: a
    restart forgets running exports (they died with it).
  - **Rows:** at most `export-max-rows` (`LOYALTY_EXPORT_MAX_ROWS`, 100000). A
    larger export is cut there and says so in two headers set BEFORE the first
    byte: `X-Export-Truncated: true`, `X-Export-Row-Limit: <n>`
    (`CsvResponseWriter`, a `TruncationAware`). The CSV body itself gains no
    line, so a parser that reads it as a table still works. Truncation is
    detected by asking for the row after the limit before writing.
  - **No transaction is held across the export**: the write methods are
    `NOT_SUPPORTED`; each page (`export-page-size`, `LOYALTY_EXPORT_PAGE_SIZE`,
    500) is read in its own short read-only transaction under `SET LOCAL
    statement_timeout` (`export-statement-timeout`,
    `LOYALTY_EXPORT_STATEMENT_TIMEOUT`, 30s), by KEYSET (transactions by
    `(created_at, id)`, vouchers by `(issued_at DESC, id DESC)`, never OFFSET),
    built into a chunk and written to the client with no connection held. A
    slow client therefore holds a gate place, never a pooled connection.
  - Outcomes counted on `loyalty.export{export=transactions|vouchers,
    outcome=completed|truncated|failed|busy}`.
- **O3, configuration caps** (Foundry portal only, enforced; SUPER_ADMIN
  exempt; existing rows are never refused, only a NEW one past the cap):
  - active rules per (tenant, merchant, transaction type), tenant-wide rules
    counted on their own: `max-active-rules` (`LOYALTY_MAX_ACTIVE_RULES`, 20,
    1..100) → `409 RULE_LIMIT_REACHED` "This merchant already has 20 active
    rules for PURCHASE. Deactivate one before adding another." (tenant-wide:
    "This programme already has 20 active tenant-wide rules for …");
  - campaigns that have not ended per (tenant, merchant):
    `max-active-campaigns` (`LOYALTY_MAX_ACTIVE_CAMPAIGNS`, 20, 1..100) →
    `409 CAMPAIGN_LIMIT_REACHED` "This merchant already has 20 campaigns that
    have not ended. Wait for one to end before adding another.";
  - merchants per organization: `max-merchants-per-organization`
    (`LOYALTY_MAX_MERCHANTS_PER_ORGANIZATION`, 50; 0 = off) → `409
    MERCHANT_LIMIT_REACHED` "This business already has 50 merchants, the most
    allowed. Contact InnBucks to add more." (an unowned merchant is not
    counted).
  - Counted on `loyalty.config.limit{kind=rule|campaign|merchant}`. Soft caps:
    two creates at the same instant can each see room (overshoot by one).
  - **The earn path's rule and campaign reads are bounded too**:
    `LoyaltyRuleRepository.findApplicable` reads the merchant's rules and the
    tenant-wide rules in two queries of at most
    `CapacityProperties.APPLICABLE_FETCH_LIMIT` (100) each, newest first, so a
    merchant's rules can never push the tenant-wide ones out;
    `CampaignRepository.findActive` reads at most 100, highest multiplier first.
    With the caps at 20 and 100 the bound only matters for rows written before
    the caps (or by SUPER_ADMIN).
- **O4, lock waits are bounded and answered 503, never a 500 or a hang**:
  - Every pooled connection runs `SET lock_timeout = '<DB_LOCK_TIMEOUT>'`
    (Hikari `connection-init-sql`, default `5s`; `0` = wait for ever, as
    before). A statement that waits longer for a row or advisory lock fails
    with 55P03.
  - **Flyway is exempt**: `spring.flyway.init-sqls: SET lock_timeout = 0`, so a
    migration still waits as long as it always did (each migration that needs a
    bound says `SET LOCAL lock_timeout` itself), and `FlywayLockTimeoutConfig`
    soft-evicts the pool after migrating, so no connection Flyway touched is
    handed to the app with its setting.
  - `GlobalExceptionHandler` answers `PessimisticLockingFailureException`
    (`CannotAcquireLockException` included), the JPA `PessimisticLockException`
    / `LockTimeoutException`, and ANY exception whose cause chain carries
    SQLState 55P03 (lock timeout), 40P01 (deadlock) or 40001 (serialization)
    with `503 TRY_AGAIN` "We're busy right now. Please try again in a moment.",
    `Retry-After: 2`, `data.retryAfterSeconds`, `no-store`. **The SQLState walk
    is load-bearing**: through `JdbcTemplate` a 55P03 arrives UNTRANSLATED
    (`UncategorizedSQLException`, measured on Postgres 16), only JPA makes it a
    lock exception. Counted on `loyalty.db.lock_refused{cause=lock_timeout|deadlock|serialization|other}`.
  - **This one is partner-visible and cannot be watched**: a till, partner or
    support request that waited more than 5 s for a lock (it used to wait, then
    usually succeed, or meet the gateway's timeout) is now `503 TRY_AGAIN`.
    Normal waits are milliseconds. Read `loyalty_db_lock_refused_total` on
    staging; raise `DB_LOCK_TIMEOUT` (or set `0`) on a host before any refusal
    reaches a partner.
- **O5, the expiry sweeps are paged** (`scheduler/PagedSweep`):
  `VoucherExpirySweeper` and `PendingUserExpirySweeper` (heal and age-out) work
  in pages of `sweep-page-size` (`LOYALTY_SWEEP_PAGE_SIZE`, 500), each its own
  short transaction, by keyset on id, at most `sweep-max-pages`
  (`LOYALTY_SWEEP_MAX_PAGES`, 200) a run (the rest waits for the next run). A
  page that fails is logged, counted and stepped over; it never rolls back the
  pages before it. ShedLock names and schedules are unchanged. Counted on
  `loyalty.sweep.pages{sweep=voucher_expiry|pending_heal|pending_age_out,
  outcome=done|failed|capped}`. The scheduler has its own pool:
  `spring.task.scheduling.pool.size` (`LOYALTY_SCHEDULER_POOL_SIZE`, 4), so one
  long job no longer delays every other job.
- **O6a, unpaid voucher purchase orders:**
  - **Purged** (`scheduler/VoucherOrderPurgeJob`, daily 03:55,
    `LOYALTY_VOUCHER_ORDER_PURGE_CRON`, ShedLock `voucherOrderPurge`): orders
    whose deadline passed more than `voucher-order-retention-days`
    (`LOYALTY_VOUCHER_ORDER_RETENTION_DAYS`, 30, at least 7 because a late
    payment confirm is still honoured) ago, in batches
    (`LOYALTY_VOUCHER_ORDER_PURGE_BATCH_SIZE` 500, at most
    `_PURGE_MAX_BATCHES` 200 a run), each its own transaction. **Never** an
    order that was paid, issued a voucher, belongs to a partner, is pay-at-redeem
    or holds a reserved code, carries a payment reference, still has an
    electronic payment window open, or has a redeem-payment row
    (`VoucherPurchaseOrderRepository.purgeUnpaidBefore`; change its predicate
    only with its IT). `LOYALTY_VOUCHER_ORDER_PURGE_ENABLED=false` stops it.
    Counted on `loyalty.retention.purged{table=voucher_purchase_orders}`.
  - **Capped** (`service/VoucherOrderLimits`): at most
    `voucher-order-max-open-per-caller` (`LOYALTY_VOUCHER_ORDER_MAX_OPEN_PER_CALLER`,
    10) open (PENDING_PAYMENT, not past its deadline) orders per creating
    account and `voucher-order-max-open-per-payer` (`…_PER_PAYER`, 10) per payer
    phone, checked just before the order is written. A POS key (it holds
    SHOP_USER, so it may call `POST /loyalty/vouchers/purchase`, though the
    guide does not list it) is `watch` (`LOYALTY_VOUCHER_ORDER_POS_KEY_MODE`);
    every other caller `enforce` (`LOYALTY_VOUCHER_ORDER_STAFF_MODE`): `429
    VOUCHER_ORDER_LIMIT_REACHED` "Too many unpaid voucher orders are waiting.
    Complete one or let it expire, then try again." with `Retry-After` = when
    the first open order stops being payable. The partner API's orders are not
    counted. Counted on `loyalty.voucher_order.limit{check=caller|payer,
    caller=pos_key|staff, outcome=would_refuse|refused}`.
  - **V84** adds two partial indexes on `voucher_purchase_orders`
    (`idx_vpo_issuer_open` for the cap, `idx_vpo_unpaid_expires` for the purge).
- **O6b, refusal evidence on a redeem is throttled per caller**
  (`service/RefusalEvidenceBudget`): an EXPIRED, REVOKED or ALREADY_REDEEMED
  voucher redeem writes its fraud row and its REJECTED audit row at most
  `refusal-evidence-per-hour` (`LOYALTY_REFUSAL_EVIDENCE_PER_HOUR`, 20) times an
  hour per caller (partner id, else account, else proven phone, else subject;
  `FixedWindowCounter`, keys `loyalty:voucher:refusal:<sha256>`, TTL in the same
  script). Past it the SAME answer is given and no row is written; the expiry
  flip of an expired voucher still happens. Redis unavailable: written, as
  before. These reasons are not in `FraudService.VELOCITY_REASONS`, so the
  auto-block is unaffected. Counted on `loyalty.voucher.refusal_evidence{reason=expired|revoked|already_redeemed,
  outcome=recorded|not_recorded|unchecked}`.

**Rules not to break:** a new per-day series checks its range before it builds
rows; an export never holds a transaction or a connection while it writes to
the client, and pages by keyset; a new config cap refuses only a NEW row;
Flyway keeps `lock_timeout = 0`; a lock refusal is `503 TRY_AGAIN`, never a 500,
and the handler keeps reading the SQLState; a sweep is paged and never one
transaction; the purge never touches a paid, partner, pay-at-redeem or
in-window order; a limit a till or partner could meet ships in watch mode.

**What production sees:** tills, the partner voucher API and the support
portal: nothing, except that a request waiting more than 5 s for a database
lock gets `503 TRY_AGAIN` instead of waiting (and a lock failure that used to be
a 500 is a 503), and fewer duplicate refusal rows. `PosGuideV26ShapeTest` and
`PosGuideV26ContractIT` pass unchanged. The Foundry portal: `400
RANGE_TOO_LONG` on a time series over 366 days, `429 EXPORT_BUSY` on a second
concurrent export, the truncation headers on an export over 100,000 rows, `409
RULE_LIMIT_REACHED` / `CAMPAIGN_LIMIT_REACHED` / `MERCHANT_LIMIT_REACHED` past
the caps, `429 VOUCHER_ORDER_LIMIT_REACHED` past 10 open unpaid orders. Unpaid
orders older than 30 days disappear (from support's customer view too), and a
payment confirm for one after that is a 404 into payment-service's operator
queue. Swagger documents each.

**Deploy:** loyalty-service alone. V84 builds two small partial indexes under a
SHARE lock (`SET LOCAL lock_timeout = '10s'`: it fails rather than queue behind
live traffic; a voucher purchase create waits for it). No cell key needed (every
default is in `application.yaml`). **Rollback:** a clean `set image`; the old
image ignores the indexes, and the Redis keys expire within an hour. Without a
rollback: `DB_LOCK_TIMEOUT=0`, `LOYALTY_VOUCHER_ORDER_STAFF_MODE=watch`,
`LOYALTY_VOUCHER_ORDER_PURGE_ENABLED=false`, `LOYALTY_REFUSAL_EVIDENCE_PER_HOUR=0`
and higher caps switch the new behaviour off.

Pinned by `ReportRangeAndExportBoundsTest`, `ExportGateTest`, `ConfigCapsTest`,
`LockWaitTryAgainTest`, `OutageBoundsConfigTest` (the yaml lock settings, the
Flyway evict, the scheduler pool, the binding and defaults, bad values failing
the boot), `PagedSweepsTest`, `VoucherOrderAndRefusalBoundsTest`,
`RefusalEvidenceWiringTest`, and against Postgres `OutageBoundsPostgresIT` (every
pooled connection's lock timeout, a real 5 s lock wait answered 503 through the
JdbcTemplate path, the purge deleting only abandoned orders, the open-order
counts and V84's indexes, the export keyset reading every row once with equal
timestamps, the bounded rule reads).

## Kill switches that act (2026-12-18)

**Every switch InnBucks staff can pull now stops what it says it stops, and
nothing changes for anyone while no switch is pulled.** Bot-abuse batch 6a, no
ticket (owner: these batches run without tickets). Four findings, each checked
against master (41a2fa1) first; all four held.

1. **A suspended tenant moves no value** (`service/KillSwitches.requireTenantOpen`).
   `POST /loyalty/tenants/{id}/suspend` only ever WROTE `tenants.status`; nothing
   read it, though its Swagger promised refusals.
   - **Refused: `403 TENANT_SUSPENDED` "This loyalty programme is suspended.
     Points and vouchers can't be used in it right now."** for any status but
     ACTIVE (SUSPENDED, and INACTIVE, which no code writes). Asked at: every earn
     (`TransactionService.post`, 5 args: the portal, the till, the guest checkout,
     a merchant QR's consume, the ticketing S2S earn), every points burn
     (`RedemptionService.redeemPoints`, AFTER the reference replay, so a retry of
     a burn made before the suspension replays), every points transfer
     (`TransferService.transfer`), every adjustment (both screens, `adjustAs`),
     QR issue and consume, voucher issue / bulk issue / list / transfer, a
     voucher redeem (`doRedeem`, at the place check, after the replay), a new
     voucher purchase order, and the partner API's generate (after its replay)
     and pay-at-redeem.
   - **Never refused:** reads (balances, reports, the till's balance lookup,
     support), reversals and revokes (they take value back), the confirmation of
     an order already made (`confirm-cash` / `confirm-card` / payment-service's
     confirm: the money may have moved), tenant and merchant configuration.
   - **One place, read briefly cached:** the status is read with `findById` and
     kept per replica for `loyalty.kill-switches.tenant-status-ttl`
     (`LOYALTY_KILL_SWITCH_TENANT_STATUS_TTL`, 10s, at most 60s); suspend and
     activate forget it after commit on the replica that answered. **A suspend
     bites at once there and within 10 s everywhere.** The 5-minute `tenants`
     cache that `TenantContext` uses is never consulted for this. An unknown or
     unreadable tenant is treated as open (the request then fails on its own).
2. **A switched-off merchant or shop stops the points burn and the earn too**
   (`requireOpenForBurn`, `requireShopOpenForEarn`), with the voucher redeem's
   codes, words and order (owner decision, 2026-12-14): the till's own shop (the
   token's `shopId` pin) `400 SHOP_INACTIVE` "This shop isn't accepting
   purchases right now.", then the burning merchant `400 MERCHANT_INACTIVE`
   "merchant is not active; no loyalty operations will run". The burn asks after
   the reference replay. The earn asks the shop it is attributed to (the till's
   pin, or the shop that issued a merchant QR) AFTER its own unchanged
   `MERCHANT_INACTIVE` ("This merchant isn't accepting points right now."), so a
   closed merchant's earn answers as before. An unknown or other tenant's shop is
   not asked. The till checkout and the S2S checkout already refused both.
3. **Five runtime off-switches** (`GET /loyalty/admin/switches`, `PUT
   /loyalty/admin/switches/{name}` `{enabled, reason}`, `GET
   /loyalty/admin/switches/history?name=&limit=`; SUPER_ADMIN only;
   `RuntimeSwitchController`, `RuntimeSwitchService`). Env flags restarted the
   only pod; these act in seconds. **ON unless changed; OFF refuses everyone,
   partners included** (pulling one is always deliberate): `503 FEATURE_PAUSED`
   with the switch's own words, `503 feature_paused` on the support portal's
   surface (its lowercase style):

   | switch | what it stops |
   |---|---|
   | `transfers` | `POST /loyalty/transfer`, transfer QR issue and consume, the public test send ("Points transfers are paused right now. Please try again later.") |
   | `adjustments` | `POST /loyalty/transactions/adjust` and the support portal's adjustment ("Points adjustments are paused…") |
   | `exports` | the three CSV exports (`/reports/transactions/export`, `/reports/vouchers/export`, `/export/operator`) ("Report exports are paused…") |
   | `voucherIssue` | issue, bulk issue, voucher lists (after the list's replay), new purchase orders, the partner API's generate ("Issuing vouchers is paused…"); a paid order still gets its voucher |
   | `customerMessages` | every SMS / WhatsApp to a customer is SKIPPED and counted (`CustomerMessageGuard` verdict `PAUSED`, `loyalty.message.suppressed{reason=paused}`, checked first, no budget spent; a voucher list line retries later); the support portal's send and voucher resend REFUSE (`feature_paused`). The action that caused a message is never refused. |

   - **Stored durably, append-only** (V86 `runtime_switch_changes`: one row per
     change, `switch_name`, `enabled`, `reason` (required, 3 to 500, markup
     stripped), `changed_by` (the token's subject), `changed_by_id`,
     `changed_at`; the latest row is the state; `@Immutable`, a save-and-read
     repository, a trigger refusing UPDATE and DELETE). Every change is a WARN
     `RUNTIME SWITCH <name> turned ON|OFF by <who>: <reason>`.
   - **Read with a short cache** (`loyalty.kill-switches.switch-ttl`,
     `LOYALTY_KILL_SWITCH_SWITCH_TTL`, 5s, at most 10s): one query reloads all
     five; one caller reloads while the others keep the snapshot; a change
     reloads after commit on the replica that answered. An unreadable table keeps
     the last known state (ON at the very first read).
   - **The adjustment ceilings' `0 = unlimited` inversion is gone**
     (`config/AdjustmentCeilingCheck`): `LOYALTY_MAX_PER_ADJUSTMENT` and
     `LOYALTY_MAX_DAILY_ADJUSTMENT_PER_OPERATOR` must be positive, or the boot is
     refused naming the key. Setting 0 in an abuse wave would have REMOVED the
     only bound on points minted from nothing. Refusing the boot, not reading 0
     as "no adjustments": a host that set 0 meant "unlimited", and silently
     locking its staff out is worse than a loud stalled rollout (the old pod keeps
     serving). Neither key is set in any committed cell file (defaults 5000 /
     20000), so a host that never set them boots as before; **check each host's
     local file for a 0 before deploying.** The count caps keep `0 = off`.
4. **Production interlocks** (`config/ProductionInterlocks`). Loyalty could not
   tell production from staging (same image, same `prod,json` profiles, same
   committed `cell.zw.env`). **`LOYALTY_PRODUCTION=true`** (`loyalty.production`,
   default false, set only in production's local file) now refuses the boot
   while any of these is on, unless its own opt-in is also true (ticketing's
   `DEVICE_SECURITY_TEST_OTP_PRODUCTION_ALLOWED` pattern):
   - SIMULATED partner funding → `LOYALTY_VOUCHER_PARTNER_SIMULATED_FUNDING_PRODUCTION_ALLOWED`;
   - the public test surface → `LOYALTY_PUBLIC_TEST_PRODUCTION_ALLOWED`;
   - partner registration enabled in a RETIRED mode that mints sessions
     (`innbucks`, `veengu`) → `LOYALTY_PARTNER_REGISTRATION_RETIRED_MODE_PRODUCTION_ALLOWED`.
   - An opt-in in use is a WARN at every boot and 1 on
     `loyalty.production.test_feature{feature=simulated_funding|public_test|retired_registration_mode}`.
   - **Why a boot refusal cannot take a healthy production down by surprise:**
     the flag is off until an operator sets it on purpose; if production then
     runs one of the three, the new pod fails with an ERROR naming it and the
     rolling update keeps the old pod. Staging never sets it and boots as before.

**Partners (the rule for this batch): nothing changes for them while no switch
is pulled.** A tenant, merchant or shop switched off BEFORE this release (when
doing so changed nothing on these paths) could otherwise start refusing a till
the moment the image rolls. So the NEW refusals of items 1 and 2 run, for a
partner caller, in **`loyalty.kill-switches.partner-mode`
(`LOYALTY_KILL_SWITCH_PARTNER_MODE`, default `watch`; `off` refuses the boot)**:
counted `loyalty.kill_switch{gate=tenant_suspended|merchant_inactive|shop_inactive,
outcome=would_refuse}`, WARNed (once an hour per subject, `LimitBreaches`), and
let through. A partner caller is a POS key's till token (`CallerDetails.isPosApiKey`),
a verified partner voucher API request (`PartnerRequest.ATTRIBUTE`), or a
support-permission holder that is not SUPER_ADMIN (the bank's support portal;
`KillSwitches.callerKind`). Everyone else (people at a till, the Foundry portal,
the Super app, S2S) is refused. The runtime switches refuse partners too. Before
enforcing on a host, read its `would_refuse`: it is what enforcing would refuse.
Staging check before flipping (read-only): `SELECT id, code, status FROM tenants
WHERE status <> 'ACTIVE'; SELECT id, name FROM merchants WHERE status <>
'ACTIVE'; SELECT id, merchant_id, name FROM shops WHERE status <> 'ACTIVE';`.

- **Metrics** (registered at 0): `loyalty.kill_switch{gate, outcome}`
  (`loyalty_kill_switch_total`; gates `tenant_suspended`, `merchant_inactive`,
  `shop_inactive` with `refused|would_refuse`, and each switch name with
  `refused`), `loyalty.kill_switch.off{switch}` (gauge, 1 while OFF: alert when
  a switch has been off for a day), `loyalty.message.suppressed{reason=paused}`,
  `loyalty.production.test_feature{feature}`.
- **Setter-injected everywhere** (`KillSwitches.allOpen()` by default), so a
  service built with `new` in a unit test checks nothing, exactly as before.

**Rules not to break:** a new value-moving door asks `requireTenantOpen` (and
`KillSwitchWiringTest` lists it); a refusal that a replay could meet comes after
the replay; reads, reversals, revokes and paid-order confirmations are never
refused by a switch; a NEW refusal a partner could meet on existing state runs in
partner-mode; a switch change always carries a reason and is never rewritten;
never read a ceiling of 0 as "no ceiling" again.

**What clients see while nothing is pulled:** nothing. Tills on POS guide v2.6
(`PosGuideV26ShapeTest`, `PosGuideV26ContractIT` unchanged), the partner voucher
API and the support portal: nothing, and on existing switched-off state only
counted (watch). The Foundry portal and the Super app: the new refusals above,
on a suspended tenant or a closed shop or merchant (a person at a till), and on a
pulled switch. New SUPER_ADMIN endpoints `/loyalty/admin/switches/**` (the
gateway's `/loyalty/**` route covers them).

**Deploy:** loyalty-service alone. V86 is one new table and a trigger (no lock on
anything live). Before deploying, check each host's local env for
`LOYALTY_MAX_PER_ADJUSTMENT` / `LOYALTY_MAX_DAILY_ADJUSTMENT_PER_OPERATOR` of 0 or
blank (the boot is refused). On production, set `LOYALTY_PRODUCTION=true` after
the deploy has proved itself, on purpose. **Rollback:** a clean `set image`; the
old image ignores the table (switches then do nothing, as before) and treats
suspensions as before.

Pinned by `KillSwitchesTest` (every gate, every caller kind, watch and enforce,
caches, switches, series at 0), `KillSwitchWiringTest` (every door reaches the
gates; reads, reversals and paid confirmations do not), `RuntimeSwitchServiceTest`,
`CustomerMessagesPausedTest`, `AdjustmentCeilingCheckTest`,
`ProductionInterlocksTest` and `KillSwitchesFlowIT` (real chain and Postgres: a
cashier refused and a POS key watched in a suspended tenant and at a closed
shop, a closed merchant's burn refused while a pre-switch-off burn replays,
reads open, switches SUPER_ADMIN-only with a reason, adjustments and exports
paused and resumed).

## See who did it: the caller on every access line, staff voucher caps, top issuers (2026-12-18)

**Bot-abuse batch 6b, no ticket (owner: these batches run without tickets).
Three gaps found in the review, each checked against master (41a2fa1): the
access log named no caller, so an abuse investigation started from a status
column; a merchant or shop admin could revoke or re-point every customer voucher
of their merchant in one sitting, silently, a paid one included; and nothing
showed which merchant or shop was issuing most while under the issuance budgets.**
Owner decision (2026-12-16) holds: nothing may change for partners (GAAP's till
on POS guide v2.6, the partner voucher API, the bank's support portal); a new
refusal they could meet ships in watch mode with a per-host switch.

- **One access line per request, naming the caller** (`HttpAccessLogFilter`,
  `security/CallerSummary`). The request-start `>>` line is DEBUG now (it doubled
  the volume and said nothing the completion line does not); the INFO line is
  `<< METHOD masked-path status=… duration=…ms caller=<kind> caller_id=<id>
  shop=<id|-> merchant=<id|-> ip=<addr|-> [code=<CODE>] ua="<agent>"`.
  - **Kinds:** `customer` (plain customer), `pos_key`, `support` (holds
    `loyalty-support:read`, not SUPER_ADMIN), `staff` (every other token),
    `partner` (the verified `PartnerRequest`, by partner id), `anonymous`.
  - **The id is never a secret or a whole identifier:** the `userUuid` (a POS
    key's is its key id), else a customer's MASKED phone
    (`CallerDetails.maskedPhoneForLog`, `****4567`), else `sub#` and 12 hex of
    the subject's SHA-256 (never the email). Never a token.
  - **Read from what was verified:** `JwtFilter` stashes the authentication on
    the request (`CallerSummary.AUTHENTICATION_ATTRIBUTE`) because the access log
    runs outside the security chain and its context is gone by the time the line
    is written.
  - **The address is nginx's `X-Real-IP`** through `IpLiterals.realIp` (a
    literal, never resolved; two disagreeing values = `-`), never
    `X-Forwarded-For`, printed as is (IPv6 in full form). The user agent is
    printable ASCII only (a quote, backslash or control character becomes `?`),
    cut at 120.
  - **A refusal names its code** on the line: `GlobalExceptionHandler` reports
    every 403 (`@PreAuthorize`), domain refusal (`LoyaltyException` and
    subclasses) and 429 to `exception/RefusalMetrics`, which sets the code on the
    request and counts `loyalty.http.refused{status, code}`. `code` is the thrown
    error code, never a message; anything that is not a plain token is `other`,
    and past 300 distinct codes every new one is `other`. `{403, "403 FORBIDDEN"}`
    is registered at 0. One line per refusal, the access line: no second line.
- **Staff voucher revokes and transfers are capped per operator**
  (`service/VoucherActionLimits`, `config/VoucherActionLimitProperties`,
  `loyalty.voucher-actions.*`).
  - **What counts:** `POST /loyalty/vouchers/{id}/revoke` and a STAFF-acting
    `POST /loyalty/vouchers/{id}/transfer`, after every existing check (tenant,
    partner, merchant ownership, for a transfer the holder and voucher-state
    checks) and before anything is written. SUPER_ADMIN is never counted (as for
    the adjustment caps); a customer moving their own voucher never is.
  - **One FIXED window per operator** (`window`, PT24H), counted by
    `FixedWindowCounter` (one Lua call, TTL set in it); keys
    `loyalty:voucher-action:<revoke|transfer>:<sha256(kind:id)>`. Operator = the
    POS key id, else the token's `userUuid`, else its subject. Every counted call
    counts, a refused one included.
  - **Modes per operator kind and action** (`off | watch | enforce`):
    | kind | revoke | transfer |
    |---|---|---|
    | `pos_key` (a till's key) | watch | watch |
    | `shop_staff` (a shop-pinned SHOP_ADMIN / SHOP_USER: the till's supervisor) | **watch** (POS guide v2.6 §10.2 pins the supervisor's revoke) | enforce |
    | `staff` (the Foundry portal's merchant admins, other staff) | enforce | enforce |
    Env: `LOYALTY_VOUCHER_{REVOKE,TRANSFER}_{POS_KEY,SHOP_STAFF,STAFF}_MODE`,
    `LOYALTY_MAX_VOUCHER_REVOKES_PER_OPERATOR` /
    `LOYALTY_MAX_VOUCHER_TRANSFERS_PER_OPERATOR` (50; 0 = off),
    `LOYALTY_VOUCHER_ACTIONS_WINDOW`. A POS key's token is a SHOP_USER, which
    neither endpoint admits today: its mode is there so a later role change
    cannot make a till meet a refusal unannounced.
  - **Refusal (enforced):** `429 REVOKE_LIMIT_EXCEEDED` "You've revoked the most
    vouchers allowed in 24 hours. Ask a super admin to revoke this one." / `429
    TRANSFER_LIMIT_EXCEEDED` "You've transferred the most customer vouchers
    allowed in 24 hours. Ask a super admin to transfer this one." (the window in
    the message is the cell's), with `Retry-After`, `no-store` and
    `data.retryAfterSeconds` (`TooManyRequestsException`).
  - **Redis unavailable: allowed** (fail open, a cap is not a safety key),
    counted on `loyalty.voucher.action_limit_unavailable{action}`.
  - **Not to be confused with `TRANSFER_LIMIT_REACHED`**, the customer's own
    POINTS transfer count (FC-84).
- **A PAID voucher's revoke is never silent.** A voucher bought through a
  voucher purchase order whose status is PAID
  (`VoucherPurchaseOrderRepository.existsByVoucherIdAndStatus`, V56's
  `idx_vpo_voucher_id`), revoked while it still held value (ISSUED, VIEWED,
  PARTIALLY_USED), is counted on `loyalty.voucher.paid_revoked{caller=pos_key|shop_staff|staff|super_admin}`,
  logged (ids only), and its holder is told after the commit
  (`MemberActivityNotifier.notifyVoucherRevoked`, through the customer-message
  guard, kind `voucher_notice`, the voucher's merchant): "Your USD 10 off
  InnBucks voucher has been cancelled by the business that issued it. If you did
  not expect this, please contact them or InnBucks support." Never the code.
  **Whether staff may revoke a paid voucher at all is the owner's OPEN decision:
  it is not refused.** A spent or already-revoked one tells nobody.
- **A staff transfer tells the previous holder who moved it**: when staff act
  (`staffActing`), the previous holder gets `notifyVoucherMovedByStaff` ("Your
  USD 10 off InnBucks voucher was moved to another number by the business that
  issued it. If you did not ask for this, please contact them or InnBucks
  support.") INSTEAD of "You sent …", which was false for them. The holder's own
  transfer keeps "You sent". Same guard, the voucher's merchant.
- **Top issuers, as a fixed set of series** (`scheduler/IssuanceTopJob`, every 5
  minutes under ShedLock `issuanceTop`, `loyalty.issuance-top.*`,
  `LOYALTY_ISSUANCE_TOP_{ENABLED,SIZE,CRON}`): four grouped queries (merchant and
  shop, the last hour and the last 24 hours) over the budgets' own "issued"
  (`LoyaltyTransactionRepository.TOP_ISSUING_*_SQL`: `ISSUANCE_SINCE`,
  `IssuanceGuard.NON_EARNING_TYPE_NAMES`; `idx_txn_created_at`).
  - `loyalty.issuance.top.points{scope=merchant|shop, window=1h|24h, rank="1".."N"}`:
    points issued by the subject at that rank, 0 when none. 4N series, always
    present, stable for `for:` in an alert when the leader changes.
  - `loyalty.issuance.top.subject{scope, window, rank, id}` = 1: who holds the
    rank (a `MultiGauge` overwritten every refresh, so at most 4N series and a
    subject that leaves the list leaves the series). Join it onto the points with
    `* on(scope, window, rank) group_left(id)`.
  - `loyalty.issuance.top.refreshed`: the epoch second of the last refresh on
    this pod. Under ShedLock one replica refreshes each tick: with several, read
    the pod with the latest value.
  - A refresh queries everything first, then sets every gauge: one that fails
    half way changes nothing (WARN). `size` is 1 to 25 (default 10).
- **Alert series registered at 0** (`LoyaltyMetrics`): `loyalty.voucher.guard.{failures,locked,refused}{kind=phone|staff|user}`
  and `loyalty.session.rejected{reason=unknown|expired|revoked|registration_revoked|reuse_detected}`
  appeared only on their first increment, so `increase()` missed the first lock or
  reuse. (`loyalty.presence.code{outcome=locked}` and `loyalty.notify.rejected`
  were already registered.)
- **Metrics** (Prometheus names): `loyalty_http_refused_total{status,code}`,
  `loyalty_voucher_action_limit_total{action,caller,outcome}`,
  `loyalty_voucher_action_limit_unavailable_total{action}`,
  `loyalty_voucher_paid_revoked_total{caller}`, `loyalty_issuance_top_points`,
  `loyalty_issuance_top_subject`, `loyalty_issuance_top_refreshed`; the alert
  rules live in ticketing-system's `prometheus/alerts.yaml`.

**Rules not to break:** the access line never carries a token, an email or a
whole phone, and reads the address from `X-Real-IP` only; a refusal's metric
label is the thrown code, bounded, never free text; a voucher-action cap is read
from the verified token and counted after the endpoint's own checks and before
any write; the shop-staff revoke stays in watch mode until a POS guide update;
a paid voucher's revoke always tells its holder, without the code; the top-issuer
series stay a fixed set (never one series per merchant).

**What production sees:** tills, the partner voucher API and the support portal:
no new answer (`PosGuideV26ShapeTest` and `PosGuideV26ContractIT` unchanged; a
supervisor's revoke is only counted). The Foundry portal: `429
REVOKE_LIMIT_EXCEEDED` past 50 revokes, and `429 TRANSFER_LIMIT_EXCEEDED` past
50 customer-voucher transfers, per account per 24 hours (merchant admins; a
shop-pinned admin's transfers too). Customers: an SMS when a voucher they paid
for is revoked, and "moved by the business" instead of "You sent" when staff
move their voucher. Operations: one access line per request instead of two,
with the caller, address, agent and refusal code; new metric families. Swagger
documents both 429s.

**Deploy:** loyalty-service alone, no migration, no cell key needed (defaults in
`application.yaml`). **Rollback:** a clean `set image`; the Redis keys expire
within a day. Without a rollback: `LOYALTY_VOUCHER_REVOKE_STAFF_MODE=watch` and
`LOYALTY_VOUCHER_TRANSFER_{STAFF,SHOP_STAFF}_MODE=watch` stop every new refusal;
`LOYALTY_ISSUANCE_TOP_ENABLED=false` stops the queries. Log pipelines that
parsed the `>>` line must read the `<<` line (the request-start line is DEBUG).

Pinned by `HttpAccessLogCallerTest` (one INFO line, every kind, masked ids,
X-Real-IP over XFF and never resolved, the agent cleaned, the refusal code),
`HttpAccessLogVoucherCodeTest`, `RefusalMetricsTest` (counted by code, bounded,
capped, the access-line code), `VoucherActionLimitsTest` (modes per kind, the
POS-guide watch, SUPER_ADMIN and customers exempt, fail open, the paid notice,
binding, the yaml), `VoucherStaffActionWiringTest` (spent after the checks and
before the write, the paid notice, the moved-by notice, the holder's own
transfer unchanged), `IssuanceTopJobTest` (fixed series at 0, ranks and ids, a
subject leaving, a failed refresh changing nothing), `AlertSeriesAtZeroTest`,
`StaffVoucherActionNoticeTest` (the two notices: exact words, SMS-safe, guarded with
the voucher's merchant) and `NotificationAfterCommitIT` (a SUPER_ADMIN transfer
tells the holder it was moved).

## Every export is on the record (V87, 2026-12-18)

**Every attempt at one of the three CSV exports
(`/loyalty/reports/transactions/export`, `/reports/vouchers/export`,
`/reports/vouchers/export/operator`) is one `export_audit` row: who, which
export, which scope and filters, from where, when it started and ended, how it
ended and how many rows reached the client.** Bot-abuse review, last item, no
ticket (owner: these batches run without tickets). The exports hand out
customer phones and names and issuer emails, and nothing recorded who took
them.

- **One row, written when the attempt ends** (`service/ExportAuditService`,
  `ReportingController.audited`). The outcome and the row count are only known
  then, so a start row would need either an UPDATE of an append-only table or a
  second "completion" row to join; one row at the end needs neither. The cost,
  stated: an export killed with the pod (no `finally`) leaves no row.
  - **Never during the download, never in the way of the file.** The row is
    written after the last chunk has been flushed (every page is flushed as it
    is written), or after a refusal is decided and before its error is
    rendered, in its own `REQUIRES_NEW` transaction (5 s timeout) on a fresh
    pooled connection. Nothing is held while a client downloads.
  - **A failed write never throws**: a WARN and
    `loyalty.export.audit_write_failed`. The CSV is byte for byte what it would
    have been, and a refusal keeps its own answer.
- **Outcomes** (`outcome`, CHECKed): `completed`, `truncated` (stopped at the
  row cap; `rows_written` = the cap), `failed` (cut short after its first byte,
  `rows_written` = rows whose page was flushed, told by the export through
  `ReportingService.RowsWrittenAware`; or a server error before it), `refused`
  (a 4xx before the first byte: a merchant or shop not the caller's, a bad range
  or scope), `refused_busy` (`429 EXPORT_BUSY`), `paused` (`503 FEATURE_PAUSED`,
  recorded before the tenant is read, so its scope is empty). Refusals have
  `rows_written` 0. A request Spring Security refuses (no token, a role that may
  not export) never reaches the controller and is not recorded.
- **Who** (from the verified token, never a request field): `caller_kind`
  (`SUPER_ADMIN` first, because its wildcard also holds the read permission,
  then `REPORTS_READER` for `loyalty-reports:read`, `MERCHANT_ADMIN`,
  `SHOP_ADMIN`, `OTHER`), `caller_user_id` (the `userUuid` claim) and
  `caller_subject` (the token's subject, the login: the way
  `runtime_switch_changes.changed_by` records a person; a phone-shaped subject is
  stored masked). Never a token.
- **What is never stored:** a whole customer phone. `filters` is compact JSON of
  the filters the caller set: dates, status, merchant and shop ids, currency,
  payment method, campaign, value bounds; `phone` and the free-text `q` (a
  phone, a name or part of a code can be typed there) as `****` + their last
  four (`MsisdnMasking`), `issuedBy` masked when it reads as a phone; each text
  at most 64 characters.
- **From where:** `client_ip` = nginx's `X-Real-IP` through `IpLiterals.realIp`
  (a literal, never resolved; two different values or none = null). Never
  `X-Forwarded-For`.
- **Append-only three ways, like V86:** `@Immutable` entity
  (`ExportAuditRecord`), a save-and-read repository (`ExportAuditRepository`,
  its paged read a criteria fragment, `ExportAuditSearchImpl`, with no write),
  and a trigger refusing UPDATE and DELETE, whoever asks.
- **Refusal rows are budgeted per caller** (`loyalty.export-audit.refusals-per-hour`,
  `LOYALTY_EXPORT_AUDIT_REFUSALS_PER_HOUR`, 60; 0 = every refusal recorded): a
  refusal costs the caller nothing, so a script holding an export role could
  otherwise write a row per request at the gateway's rate while one export runs
  or the switch is pulled. Past it the refusal is answered the same and counted
  on `loyalty.export.audit_refusal_skipped{outcome}`. Keyed like the refusal
  evidence budget (account, else proven phone, else subject), one Redis fixed
  window an hour with its TTL in the same script; Redis unavailable = recorded.
  **Completed, truncated and failed exports are never skipped**: each is a file
  someone took.
- **The read: `GET /loyalty/reports/exports/audit`, SUPER_ADMIN only**
  (`ExportAuditController`, `@NoResourceCheck(PLATFORM_ONLY)`, no
  `X-Tenant-Id`, `no-store`). Newest first (`started_at`, then id), paged
  (`page` default 0; `size` default 20, at most 100, larger lowered); every
  filter Optional, combined with AND: `from` / `to` (UTC days, both whole),
  `callerId` (the account), `kind`, `tenantId`, `outcome`. `400 RANGE_INVERTED`,
  `UNKNOWN_EXPORT_KIND`, `UNKNOWN_EXPORT_OUTCOME`. **Not `loyalty-reports:read`,
  decided:** the record is oversight OF the people who hold export access,
  read-only holders included (they can export), with their logins and
  addresses; it is not a loyalty report. Not for organization or merchant admins
  either: the simplest correct reach is platform-only.
- **Partners never reach an export or the record:** the exports'
  `@PreAuthorize` admits MERCHANT_ADMIN, SHOP_ADMIN, SUPER_ADMIN and the read
  permission only; a POS key's token (SHOP_USER), a cashier and a support-portal
  token are 403 before the controller (so nothing is recorded); the partner
  voucher API's filter covers `/loyalty/partner/vouchers/*` only.
- **Metrics** (registered at 0): `loyalty.export.audited{kind=transactions|vouchers|vouchers_operator,
  outcome=completed|truncated|failed|refused|refused_busy|paused}` (rows
  written), `loyalty.export.audit_write_failed` (rows lost),
  `loyalty.export.audit_refusal_skipped{outcome=refused|refused_busy|paused}`.
  `audited + audit_write_failed + audit_refusal_skipped` = every attempt that
  reached a controller. Alert on any `audit_write_failed`.
- **Retention: nothing purges these rows; they are the record.** Growth is
  small: a row is about 0.5 KB with its indexes; exports run at most 2 at once
  per replica and 1 per account, and refusal rows are capped at 60 an hour per
  caller. A thousand exports a day is about 0.5 MB a day, under 200 MB a year.
  A purge, if ever wanted, is a deliberate migration that drops the trigger's
  DELETE refusal for rows older than a stated age.

**Rules not to break:** the row is written after the file, never while a
connection or a transaction is held during the download; an audit failure is
caught and counted, never thrown into the response; no token, whole customer
phone or voucher code in a row; the client address is `X-Real-IP` as a literal;
a new export goes through `ReportingController.audited` with its own `KIND_*`
(and V87's CHECK widened in a new migration); never UPDATE or DELETE a row.

**What clients see:** nothing new on the exports: the same files, headers and
refusals (`ExportAuditWiringTest` compares the CSV with the audit write failing).
Tills on POS guide v2.6 (`PosGuideV26ShapeTest`, `PosGuideV26ContractIT`
unchanged), the partner voucher API and the support portal: nothing. The Foundry
portal (SUPER_ADMIN): one new read, `GET /loyalty/reports/exports/audit` (the
gateway's `/loyalty/**` route covers it).

**Deploy:** loyalty-service alone. V87 is one new table, three indexes and a
trigger (no lock on anything live). No cell key needed. **Rollback:** a clean
`set image`; the old image ignores the table, and exports simply stop being
recorded.

Pinned by `ExportAuditServiceTest` (one row per attempt, the caller, masking,
`X-Real-IP` only, classification, the refusal budget, a failed write never
throwing, series at 0, the read's paging and refusals), `ExportAuditWiringTest`
(MVC and the real exception handler: completed, truncated, failed mid-stream,
paused, busy, refused, and the CSV unchanged when the audit write fails) and
`ExportAuditFlowIT` (real chain and Postgres: the trigger refuses UPDATE and
DELETE, a completed and a truncated export each write exactly one row with the
right count, a failed audit write leaves the CSV byte for byte the same, a
reader is recorded as one, no POS key, cashier or support-portal token reaches
an export or the record, the read is SUPER_ADMIN's).

## Review follow-ups: viewed marks, shop list, future-dated proofs, evidence after the transaction (FC-96, 2026-12-09)

Four findings from the 2026-12-08 security review, each checked against master
(bbcfe01) before fixing. All four held.

1. **Only the holder, SUPER_ADMIN and the voucher's own merchant's staff mark
   a voucher VIEWED** (`POST /loyalty/vouchers/codes/{code}/viewed`,
   `VoucherService.callerMayMarkViewed`). Any SHOP_USER, SHOP_ADMIN or
   MERCHANT_ADMIN token used to mark ANY voucher in the system VIEWED (the
   code names it, no tenant header), another business's and partner vouchers
   included. There is no id-based twin.
   - **Order:** the holder (`currentProvenPhone()` equals `holderPhone`,
     FC-77), then SUPER_ADMIN, then staff through
     `MerchantAuthz.requireCallerAdministersMerchant` on the voucher's
     merchant (a till or supervisor by its token's merchant, a merchant admin
     by its organization). **A partner voucher, or one with no merchant: the
     holder and SUPER_ADMIN only** (the FC-79 rule), so not even its escrow
     merchant's staff.
   - **Staff without the right get exactly the unknown-code answer: 200
     "Voucher view recorded", nothing written.** POS guide v2.5 §10.1 says an
     unknown code answers 200 and "shop and merchant roles may mark any"; a 403
     or 404 would change a till's documented answer, and a 403 would also tell
     staff which codes exist. Staff misses are not counted by the guess lockout
     (unchanged). A customer who is not the holder was the counted `403
     NOT_VOUCHER_OWNER` the guide lists; since 2026-12-17 they get the unknown
     code's silent 200, still counted ("Customer phones on the shop report, and
     vouchers that are not yours"). **Next guide version:** §10.1 should
     say "shop and merchant roles mark their own merchant's vouchers".
   - Tills see nothing new: their own merchant's vouchers are marked as before.
2. **The shop list is narrowed to `MerchantAuthz.readableMerchants`**
   (`ShopService.list`, `GET /loyalty/shops`): `null` (SUPER_ADMIN,
   TENANT_ADMIN, PLATFORM_ADMIN, `loyalty-reports:read` on a GET) sees every
   shop; a merchant admin, its own business's merchants' shops (an empty set
   is an empty page, never everything; `findByTenantIdAndMerchantIdIn` with a
   `Pageable`). It used to list every shop in the tenant to a merchant admin.
   The same leak was in `GET /loyalty/shops/{id}` and
   `/loyalty/shops/by-merchant/{merchantId}`, so both now refuse a merchant
   admin another business's shop or merchant with the documented `403
   NOT_MERCHANT_OWNER` (`MerchantAuthz.callerMayRead`). Tokens with a shop or
   merchant claim (tills, supervisors) are unchanged: their own shop(s). No
   till endpoint in the guide lists shops.
3. **A registration assertion issued more than 30 s in the future is refused**
   (`RegistrationAssertionVerifier.CLOCK_SKEW_SECONDS`, "iat is in the
   future"). jjwt checks `exp` and `nbf`, never `iat`, so an assertion dated a
   year ahead with a 5-minute life passed every check and stayed usable until
   then. Same refusal as every other claim failure (`AssertionInvalidException`
   → the opaque 401, `bad_assertion` metric, WARN with the reason), the same
   rule as user-service's `FederationAssertionVerifier` since FC-85: keep the
   two in lock-step.
4. **Voucher redeem, earn-guard and adjustment refusals write their fraud
   evidence AFTER the refused work's transaction** (`service/FraudEvidence`).
   `FraudService.record` is REQUIRES_NEW, so called inside the work's
   transaction it took a second pooled connection while the first (and on the
   redeem, the voucher's row lock; on the adjustment, the operator lock) was
   held. FC-84 fixed the QR consume; this is the same rule for the rest.
   - **Shape:** `FraudEvidence.run(work)` opens a thread-local scope with NO
     transaction open; `FraudEvidence.record(fraud, …)` inside it only
     collects; when the work returns or throws (every transaction it started
     has ended and returned its connection) the scope writes what it
     collected, one connection at a time. A write that fails is a WARN and
     never replaces the refusal. With no scope, `record` writes at once (never
     throwing), and `run` inside a transaction or another scope adds nothing.
   - **Where the scope opens:** `VoucherService.redeemIdempotent` and
     `redeemForPartnerIdempotent` (both `NOT_SUPPORTED`), and in the
     controllers around `TransactionController.post` / `adjust`,
     `ShopController.guestCheckout`, `QrController.consume`,
     `SupportActionController.adjust`, `InternalMerchantLookupController`
     shop-checkout and ticketing earn. Where a call is also an eligibility
     deferral, the evidence scope is OUTSIDE it:
     `FraudEvidence.run(() -> eligibilityDeferral.run(() -> …))`.
   - **`FraudEvidenceWiringTest`** reads the bytecode call graph
     (`SpendGateCallGraph`, now parameterised by gate and scope) and fails the
     build on a controller or unwrapped entry point that reaches
     `FraudEvidence.record` outside a `FraudEvidence.run`, wherever the run is
     called. A new path that records evidence must be inside one.
   - **Residuals, closed 2026-12-09** ("Security hardening batch" below): the
     refused redeem's REJECTED audit row (written in the rollback's
     after-completion, before the first connection was released) and the staff
     voucher-transfer STAFF_RECIPIENT evidence (written inside its transaction)
     now both run after the work, through `FraudEvidence`.

**What clients notice:** nothing on a till: a till's own vouchers are still
marked viewed, a stray call for another merchant's voucher is still a 200 (and
now records nothing), and refusals keep their codes and messages. The Foundry
portal: a merchant admin's shop list, shop read and by-merchant list show only
its own business. The Super app: nothing. A partner backend whose clock runs
more than 30 s ahead of ours gets the registration 401 until it is corrected.

**Deploy:** loyalty-service alone, no migration. Rollback is a clean
`set image` (and reopens the holes).

Pinned by `VoucherViewedMarkTest`, `ShopCallerScopeTest` (`fc96_*`, a real
`MerchantAuthz`), `RegistrationAssertionVerifierTest.futureIssuedAt_isRefused`
/ `issuedAtWithinTheSkew_isAccepted`, `FraudEvidenceAfterTransactionTest` (a
real `TransactionInterceptor` over a counting transaction manager, per path:
voucher redeem, partner redeem, SELF_EARN, STAFF_RECIPIENT, adjustment; each
fails on the old code) and `FraudEvidenceWiringTest`. `PosGuideV24ShapeTest`
and `PosGuideV24ContractIT` pass unchanged.

## Security hardening batch (2026-12-09)

Five items, no Jira ticket (owner decision, 2026-12-09: implement without
tickets). Each premise was checked against master (7afb1a9) first.

1. **RS256 dual verify: already shipped, now pinned.** The premise did not hold:
   `JwtUtil` already picks the verification key by the token's own `alg`
   (RS256/384/512 → `jwt.public-key` / `JWT_PUBLIC_KEY`, else the HS256
   `jwt.secret`), drops literal `\n` escapes from a one-line PEM, and fails the
   boot on a malformed key, exactly like ticketing's six. What was missing were
   the refusal cases: `JwtUtilRs256Test` adds them (no key → RS256 refused; key
   → both verify; an RS256 token of another key, an HS256 token of another
   secret, an unsigned `alg: none` token and an HS256 signature under an RS256
   header are refused; loyalty's own session tokens stay HS256 whatever is
   configured, because loyalty is their only consumer). No code change. Stage 2
   (minting RS256) is user-service's; loyalty only needs `JWT_PUBLIC_KEY` in the
   cell before user-service flips.
2. **A sign-out everywhere ends the phone's ACCESS tokens at once**
   (`security/PhoneSessionRevocations`). Logout (`POST /loyalty/session/logout`)
   and the support sign-out (`revokeAllForPhone`) used to end only the refresh
   chains; the 12-hour `loyalty-session` and `loyalty-otp` access tokens carry no
   `userUuid`, so the fleet's tokenVersion store never reached them.
   - **Built differently from the request (a version claim stamped at mint):**
     a per-phone "revoked before" cutoff, compared with the token's `iat`. Every
     phone-scoped token of BOTH mints carries an `iat`
     (`generateLoyaltySessionToken`, user-service's `generateScopedPhoneToken`),
     so user-service's tokens die with no change there, where a version claim
     would have had to treat its absence as 0; nothing is added to a token; and
     the key can expire safely: once the cutoff is older than the longest token
     life, nothing it refuses is still alive. A version counter whose key expired
     would restart at 1, below live tokens' versions, and stop refusing them —
     and `noeviction` forbids a key with no TTL.
   - **Key** `loyalty:session:revoked-before:<sha256(phone)>` (never the phone),
     value = the revocation's epoch second + 1 (iat has one-second resolution, so
     a token issued in the same second may predate it: refused, never the other
     way round). Written by ONE Lua script (`RAISE`) that keeps the later cutoff
     and sets the TTL in the same call: `LOYALTY_SESSION_ACCESS_REVOCATION_RETENTION_SECONDS`
     (86400; a value under the longest token life + 1 h is raised with a WARN).
     Written AFTER the revocation commits (`AfterCommit`): a rolled-back
     revocation revokes nothing.
   - **Checked in `JwtFilter`**, only on a phone-scoped session (roles empty,
     `loyalty-otp` / `loyalty-session` marker, a phone), before `ROLE_CUSTOMER` is
     granted: `iat` before the cutoff, or no `iat` under a cutoff, is the
     denylist's own `401 TOKEN_REVOKED` "Token has been revoked".
   - **Redis unavailable: reads fail OPEN** (the token's TTL is the bound), as for
     `TokenVersionStore`; a failed write is a WARN and
     `loyalty.session.access_revocation{outcome=recorded|failed|unavailable}`
     (registered at 0). The chains are revoked in the database either way.
   - **Not reached, deliberately:** a fleet CUSTOMER token from user-service
     (it has its own `tokenVersion`); reuse detection on refresh (it revokes one
     chain, and a phone-wide cutoff would 401 the customer's other devices); and
     a registration revoked by SQL (there is no code path that revokes one: the
     operator follows it with the support sign-out).
   - `revokeAllForPhone` writes the cutoff even when the phone had no chain: an
     OTP session the app never exchanged is a 12-hour access token and nothing
     else.
3. **The fraud auto-block counts by the caller's PROVEN phone** (`FraudService`,
   V79 `fraud_attempts.caller_phone` + `idx_fraud_caller_phone_created`). It
   counted by the caller-chosen `deviceFingerprint` (FC-84's stated residual):
   everyone sending the same value counted toward one customer, and a caller who
   rotated it or left it off was never counted.
   - `caller_phone` = `CallerDetails.currentProvenPhone()` at the attempt (null
     for staff, POS keys, S2S and older rows). Every other column is unchanged:
     `user_id` stays the unvalidated claim, the fingerprint and IP stay evidence.
   - **What counts:** a plain customer's refusals in
     `FraudService.VELOCITY_REASONS`, across tenants (the phone is the person),
     in the window, under a transaction-scoped advisory lock
     `fraud-caller:<phone>` taken before the row is written. **Since 2026-12-14
     the set is INVALID_CODE and NOT_ASSIGNEE only** (guessing, or someone
     else's voucher; "Guide review fixes" below). It was every voucher-redeem
     reason (INVALID_CODE … BLOCKED_USER), which blocked a customer retrying
     their own spent or expired voucher; and a QR consume of an unknown token
     was recorded as INVALID_CODE and counted too, so "QR refusals never block"
     was not true until QR_NOT_FOUND (V80). QR refusals now never block, and the
     staff-only reasons never name a plain customer. The block still lands only
     on the caller's account in the attempt's tenant.
4. **The partner registration shared-key mode is retired.** `auth-mode=key`
   (`X-Partner-Key`) let whoever held the key register ANY phone. No cell used it
   (`cell.zw.env` and `cell.example.env` say `assertion`; the live paths are the
   OTP webhook and `innbucks_validate`). Removed: the branch, the header, the
   `loyalty.registration.partner.key` property (`LOYALTY_PARTNER_REGISTRATION_KEY`)
   and its `ProductionSecretsGuard` entries (the `loyalty.secrets.weak` gauge loses
   that key). A host still set to `key` boots, logs an ERROR naming the mode as
   RETIRED, and answers every call `503 REGISTRATION_UNCONFIGURED` (the documented
   half-provisioned answer), registering nothing; it never falls through to
   another mode. `PhoneRegistration.Source.PARTNER_KEY` stays: rows may carry it.
5. **The last two double-connection paths** (FC-96's residuals):
   - **The refused redeem's REJECTED audit row.** Spring runs an `AFTER_ROLLBACK`
     listener in the rollback's after-completion, before it releases the
     connection, so `VoucherRedemptionAuditWriter`'s `REQUIRES_NEW` listener held
     two. The listener now opens no transaction and hands the write to
     `FraudEvidence.afterWork`, new: inside the scope every redeem entry point
     opens (`redeemIdempotent`, `redeemForPartnerIdempotent`) it runs once the
     redeem has ended, in its own `REQUIRES_NEW` `TransactionTemplate`, in order
     with the collected fraud evidence; with no scope, at once. The expiry flip
     shares the audit row's transaction as before; a failed write is a WARN.
   - **The staff voucher-transfer STAFF_RECIPIENT evidence** goes through
     `FraudEvidence.record`, and both transfer endpoints
     (`VoucherController.transfer`, the public-test transfer) open a
     `FraudEvidence.run` scope (`FraudEvidenceWiringTest` enforces it).

**What clients notice:** the Super app: an access token of a phone that was
signed out (its own logout on another device, or support) is refused at once
with `401 TOKEN_REVOKED`, the code a logged-out fleet token already gets; the app
verifies the phone again. Nothing else. Tills: nothing (`PosGuideV26ShapeTest`
and `PosGuideV26ContractIT` unchanged). Partners: only a partner on `key` mode,
of which there are none. The Foundry portal and support portal: nothing new on
screen; the support sign-out now takes effect at once.

**Rules not to break:** a sign-out cutoff only ever moves later, always carries
its TTL, and is read fail-open; a new evidence or audit write that a refusal
causes inside a transaction goes through `FraudEvidence.record` / `afterWork`, and
its entry point opens a scope; the fraud velocity count is keyed by the proven
phone, never by a request field; never bring back a credential that registers
any phone.

**Deploy:** loyalty-service alone. V79 adds one nullable column and a partial
index on `fraud_attempts` (a brief lock; deploy at a quiet time). No new config
required (the retention has a default). Before deploying, confirm no host's
`cell.zw.local.env` sets `LOYALTY_PARTNER_REGISTRATION_AUTH_MODE=key` (the boot
ERROR says so if one does). Rollback is a clean `set image`: the old image
ignores the column and the Redis keys (which expire on their own), and reopens
the holes.

Pinned by `JwtUtilRs256Test`, `PhoneSessionRevocationTest` (the real filter and
tokens of both mints), `PhoneSessionRevocationsRedisIT` (the script on Redis),
`LoyaltySessionServiceTest`, `FraudVelocityByCallerTest`,
`FraudServiceAutoBlockTest`, `PartnerRegistrationSessionScopingTest`,
`PartnerRegistrationProvisioningCheckInnbucksValidateTest`,
`EvidenceAfterTheConnectionIsReleasedTest` (real `@TransactionalEventListener`
dispatch and `TransactionInterceptor` over the counting transaction manager; all
three cases fail on the old code), `VoucherRedemptionAuditWriterTest` and
`FraudEvidenceWiringTest`.

## Requests are bounded: numbers, bodies, sorts, secrets, paths (FC-81, security review 2026-12-08)

Five findings, each checked against master (bbcfe01) before fixing. All held;
item 5's bypass needs a cell with a public-test key set (staging runs it blank).

1. **Every decimal a request carries is bounded at deserialisation**
   (`config/RequestNumberBounds`, `RequestNumberJacksonConfig`): **at most 12
   digits before the point (below 1,000,000,000,000) and at most 18 decimal
   places as written.** A JSON number like `1e100000000` parses cheaply and
   then costs minutes and the heap at the first `setScale` (measured locally:
   `1e10000000` 3.8 s; an earn with `1e100000000` did not answer within 10 s);
   any till or customer token could send one.
   - The bound runs inside the library's own `BigDecimal` reader, in BOTH
     Jackson generations: Jackson 3 (every MVC request body) and the Jackson 2
     `ObjectMapper` bean (the partner voucher API's `treeToValue`). Whatever the
     reader accepts today is unchanged inside the bound.
   - Outside it: **`400 "Validation failed"`, `data.<field>` = "must be smaller
     than 1000000000000, with at most 18 decimal places"**, the field path the
     way bean validation writes it (`amount`, `lines[1].amount`;
     `exception/OutOfRangeNumbers`), before any arithmetic. The partner API
     answers the same shape with the same field.
   - Twelve integer digits sit below every money and points column
     (`NUMERIC(19,4)` = 15, `NUMERIC(19,6)` = 13) with room for a rate.
     Jackson's own `maxNumberLength` (1000 characters) is left as it is: it
     bounds a literal's length, never its exponent.
   - **A value that still overflows a column** (an in-bound amount times a
     rate and a multiplier, a wallet balance) is **`400 "400 BAD_REQUEST"`
     "A number in this request is too large to record. Check the amount and try
     again."**, never `409 DUPLICATE_REFERENCE`: `exception/DataIntegrity`
     recognises SQLSTATE class 22, the earn and burn catch sites rethrow it, and
     the global `DataIntegrityViolationException` handler answers it. Before, a
     till retrying with a fresh reference got the same "already exists".
2. **The service bounds a request body itself** (`config/RequestBodyLimitFilter`,
   `loyalty.http.max-request-body-bytes` / `LOYALTY_MAX_REQUEST_BODY_BYTES`,
   default 1048576): `413 "413 CONTENT_TOO_LARGE"` "The request body is too
   large. Send at most 1048576 bytes." in the envelope, `Connection: close`.
   - A declared `Content-Length` over the limit is refused before a byte is
     read; a chunked body is counted while it is read
     (`RequestBodyTooLargeException`, answered by `GlobalExceptionHandler` or by
     the filter itself).
   - `multipart/*` is exempt (the voucher-list and shop CSV uploads keep the
     servlet multipart limits). The partner API keeps its own 16 KB.
   - The value may not exceed 2097152, the api-gateway's JSON cap since FC-86;
     a larger one refuses to boot. Nothing a client sends comes near 1 MiB.
3. **An unknown `sort` property is `400 "Validation failed"`, `data.sort` =
   "This list can't be sorted by that field."**, never a 500
   (`config/RepositorySortGuard`). The check is an advice on EVERY repository
   proxy: a sorted `Pageable` or `Sort` argument must walk the entity's JPA
   metamodel attribute by attribute (`merchant.name`), so a list added later is
   covered the day it exists. Native `@Query` methods are skipped (their sorts
   name columns). `GlobalExceptionHandler` maps a `PropertyReferenceException`
   to the same answer as a backstop. A real property sorts as before; lists
   that never pass the sort to a query (mini-apps, merchants/full, fraud) still
   ignore it; FC-79's `sort=code` refusal runs first, unchanged.
4. **Weak secrets are reported, never refused** (`ProductionSecretsGuard`,
   under a deployment profile only). Floors: 32 characters for `jwt.secret`,
   `innbucks.internal-api-token`, `loyalty.voucher.secret`, `loyalty.qr.secret`
   (and `loyalty.registration.partner.key` until the key mode was retired,
   2026-12-09); 16 for `whatsapp.api-key` and
   `spring.data.redis.password`; and at least 10 distinct characters. Below
   either: an ERROR `SECRET WEAK: <key> <why>` (never the value or its length)
   and the gauge `loyalty.secrets.weak{key}` = 1 (0 when strong; alert on
   `max(loyalty_secrets_weak) > 0`). **Boot is refused only for what was refused
   before** (a placeholder, a blank Redis password, a JWT secret under 32, a
   partner key of 1 to 31): we cannot see production's lengths, and refusing a
   live cell's secret would take it down at its next restart. A blank WhatsApp
   key or partner key is the feature off, not weak.
5. **Filters that decide on a path read the decoded path Spring matches**
   (`RequestPaths.applicationPath`: within the application, percent-decoded,
   matrix parameters dropped, `//` collapsed): `PublicTestApiKeyFilter`,
   `VoucherPartnerAuthFilter`, `MetricsScrapeAuthFilter`, `JwtFilter`'s skips,
   `HttpAccessLogFilter`'s skips. Before, `/loyalty/%70ublic/...` passed the
   public-surface key gate (Spring Security and MVC decoded it and served it),
   and `/loyalty/partner/vouchers/%67enerate` skipped the partner filter (the
   controller still refused it 401, but not with the switched-off 404 or the
   16 KB bound). `RequestPaths.forLog` / `queryForLog` now recognise a code
   segment or parameter by its DECODED name (`/vouchers/%63odes/<code>`,
   `%71=<code>`) and print the raw request otherwise unchanged.

**What tills see (POS guide v2.5):** nothing, for a request the guide shows.
`PosGuideV24ShapeTest` and `PosGuideV24ContractIT` pass unchanged. A till that
sent an absurd number now gets the 400 field error instead of a hang or a
`DUPLICATE_REFERENCE`; a till that sent an unknown sort on the shop feed or the
by-phone list gets the 400 instead of a 500. The partner voucher API behaves
identically for valid requests.

**Rules not to break:** never round, compare or multiply a request decimal
that did not come through the bound; a new catch of
`DataIntegrityViolationException` that maps to a domain conflict rethrows a
value-out-of-range first; a new filter that decides on a path uses
`RequestPaths.applicationPath`, never `getRequestURI()`; the body limit stays at
or below the gateway's; a new secret goes in `MIN_SECRET_LENGTHS` with a floor,
and a NEW refusal there needs proof every cell already meets it.

**Deploy:** loyalty-service alone, no migration, no new config required (the
body limit has a default). Rollback is a clean `set image` (and reopens the
holes). After the deploy, read the boot log for `SECRET WEAK` lines and the
`loyalty.secrets.weak` gauge on each cell.

Pinned by `UnboundedRequestInputIT` (Postgres, real chain: the huge exponent
answered in time, the in-bound overflow a 400, an ordinary earn unchanged, the
413, the spec examples), `UnknownSortPropertyIT` (every paged endpoint, a real
sort still sorting, FC-79's refusal kept), `RequestNumberBoundsTest`,
`RequestBodyLimitFilterTest`, `ProductionSecretsGuardWeakSecretsTest`,
`DecodedPathFiltersTest`, `RequestPathsDecodedTest` and
`GlobalExceptionHandlerFc81Test`. (CLAUDE.md's crypto section cites a
`ProductionSecretsGuardTest` this repo never had; the FC-81 test is the first
guard test here.)

## A merchant belongs to an ORGANIZATION, not an email (V51)

**`merchants.organization_id` is who a merchant belongs to.** It replaced
`merchants.admin_email` (V50's binding), which had been the ownership key, the
authorization rule AND the notification address at once — for loyalty, and
through user-service's login-time claim lookup, for the marketplace too. One
person per merchant, no colleagues, and an admin running two businesses got no
`merchantId` claim anywhere. user-service V39 made the BUSINESS the tenant;
this is loyalty's half of that (step 2 of the organizations plan, shipped in
lock-step with user-service dropping the `merchantId` claim and marketplace
re-keying sellers).

- **Who is a merchant admin here is decided from the ORGANIZATION claims,
  never the role alone.** `JwtFilter` grants `ROLE_MERCHANT_ADMIN` iff the token
  carries `orgId` + `orgRole` ∈ {OWNER, ADMIN} + `products` ∋ `loyalty`
  (`loyaltyOrganizationOf`) — and, on a token with shop scope, only where that
  organization owns the pinned merchant (next bullet) — and puts that org on
  `CallerDetails.organizationId`. **A bare `MERCHANT_ADMIN` in the roles claim
  grants nothing** — otherwise a marketplace-only business, or a pre-V39 token,
  would administer loyalty. The upside is the point: an ADMIN colleague added
  through `/organizations` with no staff role at all is a merchant admin here.
  STAFF is not (a cashier does not run the business). Product match is exact
  and lowercase, as user-service mints it. Pinned by
  `JwtFilterLoyaltyOrganizationTest`.
- **One hat per token: a shop-staff token wears the organization's hat only
  where that organization owns its pinned merchant.** user-service mints the
  `merchantId`/`shopId` claims for ANY holder of a shop role, next to whatever
  organization the session acts for, and `MerchantAuthz` honours the pin FIRST,
  for any role. So a cashier whom any loyalty business made OWNER/ADMIN was a
  merchant admin pinned to their EMPLOYER — measured: they could switch the
  employer's merchant off and plant their business's merchant in its program —
  and were refused on the business that granted it. `JwtFilter` now withholds
  the org-derived `ROLE_MERCHANT_ADMIN` and `CallerDetails.organizationId` from a
  token with ANY shop scope (a shop role, a `merchantId` or a `shopId`) unless
  `ShopPinOrganizationCheck` finds `merchants.organization_id` of the pin equals
  the token's org: the employer promoted its own shop staff (owner decision,
  2026-10-19, "keep promotions"), which keeps exactly what it had. Everything
  else — another business, no pin, an unknown merchant, a failed lookup — is
  shop staff here and nothing more; the till keeps working. A pinned merchant
  with NO organization (a pre-V51 row not yet stamped) is owned by nobody, so a
  promotion there needs the row stamped first. The check never throws (the
  filter's catch-all would 401 the till over a DB blip), is uncached like
  `organizationOwnsMerchantIn` (an operator can still stamp
  `merchants.organization_id`), and counts
  `loyalty.auth.two_hat{outcome=org_owns_pin|withheld|lookup_failed}` from 0 —
  `withheld` is ordinary traffic from two-hat accounts; a sustained
  `lookup_failed` means promoted staff are without merchant admin for now.
  **Such an account runs its other business from a separate ACCOUNT** (a
  different email, holding no shop role): every session of a shop-staff account
  carries the shop claims, whichever organization it picks, so signing in again
  does not help, and onboarding a merchant for the other business from it is
  `403 ORGANIZATION_SCOPE_MISSING`. Pinned by
  `JwtFilterTwoHatTest`, `ShopPinOrganizationCheckTest` and
  `TwoHatShopStaffSecurityTest`.
- **`MerchantAuthz` / `ReportingService` compare the merchant's
  `organizationId` with the caller's.** SUPER_ADMIN is exempt, SHOP_ADMIN is
  still pinned by its token `merchantId` (a row-stamped claim user-service
  keeps for shop staff). An unowned merchant (`organization_id IS NULL`) is
  reachable by SUPER_ADMIN only.
- **`POST /loyalty/merchants` takes an optional `organizationId`.** Omitted →
  the caller's own organization; a caller acting for none is **403
  `ORGANIZATION_SCOPE_MISSING`** (never an unowned merchant nobody can
  manage). Naming a different organization → SUPER_ADMIN only, anyone else
  **403 `ORGANIZATION_NOT_PERMITTED`** — refused rather than ignored, so a
  client never believes it onboarded a merchant for someone it did not.
  SUPER_ADMIN omitting it creates an unowned merchant, which is what service
  fixtures rely on (`testsupport/MerchantFixtures`).
- **Tenant membership has an ORGANIZATION path, checked first**
  (`TenantContext`): a caller acting for a business is a member of the program
  that business created (`tenants.organization_id`, stamped at create) and of
  any program where it owns a merchant (`TenantCachedLookup.organizationOwnsMerchantIn`
  — deliberately NOT cached: it must turn false the moment a merchant moves).
  `tenant_members` still works for everyone it always did. Pinned end to end
  by `MerchantOrganizationOwnershipSecurityTest`, including the case where one
  business's admin works in another's program only on its own merchant.
- **Invoices go to the organization's OWNERs and ADMINs, resolved at send time**
  (`UserServiceClient.organizationAdminEmails` →
  `GET /users/internal/organizations/{id}/admins`), so a colleague added today
  gets the next invoice and one removed does not. Best-effort per recipient; an
  unowned merchant emails nobody and never asks user-service.
- **S2S:** `GET /loyalty/internal/merchants/ids-by-organization?organizationId=`
  (plain map `{organizationId, merchantIds}`) is what user-service's
  `ShopStaffService` uses to scope a merchant admin's shop-staff calls.
- **Gone, with the binding:** `adminEmail` on the create request and response,
  `PUT`/`DELETE /loyalty/merchants/{id}/admin-email`,
  `GET /loyalty/merchants?unassigned=true`, and the internal `by-admin`,
  `ids-by-admin`, `{id}/admin-email` and `names` lookups (marketplace now reads
  seller names from user-service's organization directory). The
  `MerchantAdminChange` entity went too.
- **`admin_email` and `merchant_admin_changes` are left DORMANT, not dropped** —
  same call as `event_outbox`. They are the only record of who each pre-V51
  merchant belonged to, which is exactly what the staging remap reads
  (`admin_email` / `tenants.owner_email` → user → the organization it OWNS).
  V51 backfills nothing because this database holds no users or organizations
  to map an email to.
- **Not done, deliberately:** moving shop staff (SHOP_ADMIN / SHOP_USER) under
  organization membership. They keep their row-stamped `merchantId`/`shopId`
  claims; that move is a separate design change.

## Voucher report filters and payment type (V56, 2026-09-30)

Every voucher report (`/reports/vouchers/{operator,tenant,merchant/{id},shop/{id}}`)
and both CSV exports take one optional filter set, `VoucherReportFilters`
(bound as query parameters): merchantId, shopId, currency, paymentMethod,
issuedBy, phone, q, bulk, batchId, campaign, expiresFrom/To, redeemedFrom/To,
minValue/maxValue — on top of the existing status / from / to.

- **One Specification feeds the rows AND the summary.** A filtered report
  summarises through `VoucherReportQueries.summaryByStatus(spec)` (a Criteria
  fragment on `VoucherRepository`), minus `status` so the tabs still count the
  other statuses. An unfiltered report keeps the original JPQL summary. Every
  predicate is appended only when set — never a nullable bind — and LIKE input
  is escaped, so a typed `%` is literal.
- **Payment type = the voucher's purchase order.** No order = `FREE` (direct or
  bulk issue); `CASH` / `CARD_POS` from `paid_via`; an electronic payment is
  `INNBUCKS` / `ECOCASH` / `ONLINE_CARD` by **`payment_rail` (V56)**, which
  payment-service now sends on confirm-payment as `paymentRail` — and `ONLINE`
  when the rail is unknown (confirmed before V56). The `ONLINE` filter matches
  every electronic payment. The column has **no CHECK on purpose**: a rail
  payment-service adds later must never make a paid confirmation fail here;
  `cleanRail` just drops anything that is not a plain name. Payment filters are
  correlated `EXISTS` subqueries — a `NOT IN` over the nullable `voucher_id`
  would silently match nothing.
- Every row (and the detail) carries `paymentMethod` + `orderRef`; the CSV
  appends the same two columns at the END (`VoucherCsvHeaderTest`).
- `phone` matches the recipient OR sender on the last 9 digits, so `0777…`,
  `+263777…` and pre-V56 raw sender spellings all match.
- A `merchantId` / `shopId` filter is ownership-checked like every other named
  merchant (403 `NOT_MERCHANT_OWNER` / `NOT_SHOP_MEMBER`). Pinned against real
  Postgres by `VoucherReportFiltersIT`.

## Tenant-wide reports are narrowed to the caller's merchants (2026-09-30)

**A tenant holds merchants of several organizations, so "every row in the
tenant" is never the scope of a merchant or shop admin.** The tenant-wide reads
used to be: the dashboard (`/reports/tenant`), fraud, the voucher report
(`/reports/vouchers/tenant`), points by type / time series, transaction mix,
both CSV exports, the voucher detail/lookup and `GET /vouchers?status=` — so a
MERCHANT_ADMIN or SHOP_ADMIN read every sibling merchant's figures (and codes).

- **One rule, `MerchantAuthz.readableMerchants(tenantId)`** — `null` for
  SUPER_ADMIN / TENANT_ADMIN / PLATFORM_ADMIN (the whole tenant), else exactly
  the merchants `callerMayRead` admits (the org's merchants for MERCHANT_ADMIN,
  the token's merchant for SHOP_ADMIN / SHOP_USER). **Empty means nothing,
  never everything** — every consumer short-circuits it (`IN ()` is not
  portable SQL) rather than dropping the filter.
- **A `merchantId` / `shopId` filter the caller names is ownership-checked**
  (`requireCallerAdministersMerchant` / `requireCallerAccessesShop`, 403
  `NOT_MERCHANT_OWNER` / `NOT_SHOP_MEMBER`) — it used to be taken on trust.
- Queries take the set through dedicated `...ForMerchants` / `MerchantIdIn`
  twins; the single-merchant and tenant-wide methods are unchanged, so a
  SUPER_ADMIN's reports run exactly as before.
- A sibling merchant's voucher in the detail lookup: 403 `NOT_MERCHANT_OWNER`
  by id, the plain 404 by code (a typed code never confirms it exists).
- Tenant-wide campaigns (no merchant) still count on a scoped dashboard — they
  apply to the caller's merchants, as merchant-360 shows them.
- **Not narrowed (yet), deliberately out of this change:** the customer-level
  reads (`/reports/user/**`, `/reports/points/user/**`), which show a customer's
  activity across the tenant, and the merchant / rule / campaign / invoice
  LISTS outside `/reports`. Their voucher CODES are narrowed since FC-79
  (next section); the rows still are not.

## Another merchant's voucher code is never shown, logged or rebuilt (FC-79, owner's go 2026-12-08)

**A voucher code is a bearer credential: whoever holds it can spend it.** So a
staff caller sees a code only for a voucher of a merchant it may read
(`MerchantAuthz.readableMerchants`); read-only platform access sees none and
cannot rebuild one; and no log line, Sentry breadcrumb or trace span carries
one. Who may call each read is unchanged. A hidden code is `code: null`, the
value already documented; the one new key is a partner voucher's `codeLast4`
(below), absent from the JSON wherever it is null.

- **What leaked (each checked against the code, 2026-12-08):**
  - `GET /vouchers/users/by-phone/{phone}/active`, `GET /reports/user/{id}` and
    `/reports/user/phone/{phone}` list every live voucher the customer holds in
    the TENANT, and a tenant holds merchants of several businesses. The by-phone
    list hid codes from SHOP_USER only, the dashboards from nobody, so a merchant
    or shop admin read every sibling business's codes.
  - The fraud feed is narrowed by the row's `merchant_id`, which is the till that
    REFUSED the code. A WRONG_MERCHANT, NOT_ASSIGNEE or partner-off-the-API row
    carries the real code of another merchant's live voucher (or another tenant's
    partner voucher).
  - The access log printed `POST /vouchers/codes/{code}/viewed` (the app calls it
    every time it shows a voucher), `/reports/vouchers/detail/{code}` and `?q=`
    whole; `JwtFilter` and `TenantContext` WARNs print the path; the server
    span's `http.url` tag is the raw path. INFO lines are Sentry breadcrumbs.
  - `loyalty-reports:read` got `code: null`, but the voucher report's `q`
    matched the code column (substring, 4+ characters) and `sort=code` was
    allowed: about a thousand requests rebuilt a code.
- **The rule lives in `security/VoucherCodeVisibility`.** `null` readable
  (SUPER_ADMIN, TENANT_ADMIN, PLATFORM_ADMIN) keeps every code; on the phone
  list the caller's own PROVEN phone (`CallerDetails.currentProvenPhone()`,
  compared exactly as `requireCallerMayListPhoneVouchers` compares it) keeps
  every code, which is how a customer sees its own. **A staff token's phone
  claim unlocks nothing**: it is no proof the caller holds that phone (FC-77),
  so a supervisor looking up "their own" number still sees only its merchants'
  codes. Never key a code decision on `currentUnprovenPhoneClaim()`. Everything
  else of a hidden voucher (value, balance, expiry, merchant) stays.
- **On the by-phone list it runs AFTER `requireCallerMayListPhoneVouchers`,
  and only when that check let the codes through** (`WITH_CODES`). The
  ownership check is untouched, a cashier's lookup is unchanged and costs no
  merchant query, and the phone-ownership rule can change without touching this.
- **Fraud:** `ReportingService.recentFraud(tenant, scope)` resolves the codes on
  the page in ONE query (`VoucherRepository.findOwnersByCodeIn`: code, merchant,
  partner, any tenant, codes are unique) and shows a code only when its
  voucher's merchant is in scope. A code that is no voucher (a guess, an unpaid
  pay-at-redeem code) is withheld too: nothing says whose it is. A partner
  voucher's code is withheld from everyone but SUPER_ADMIN, with
  `voucherCodeLast4` only when the scope holds the voucher's merchant (below).
  SUPER_ADMIN asks nothing; a null scope that is not
  SUPER_ADMIN (TENANT_ADMIN, PLATFORM_ADMIN, read-only access) now costs that one
  query, for the partner rule.
- **Logs: `util/RequestPaths`.** `forLog(path[, query])` masks
  `/vouchers/codes/<x>` always, `/reports/vouchers/detail/<x>` unless it is a
  UUID (an id is no credential), and the query parameters `q`, `code` and
  `voucherCode` (whole name only, so `tenantCode` stays readable), plus the
  personal-data parameters as before. Used by `HttpAccessLogFilter`, `JwtFilter`,
  `TenantContext` and `TracingConfig.voucherCodeFreeHttpUrl` (an
  `ObservationFilter` that rewrites every observation's `http.url`). **A new
  place that writes a request path anywhere but the response goes through it.**
  Lines already in the log store keep their codes until retention drops them.
- **Withheld codes stay withheld** (`ReportsPermissions.codesWithheld()`):
  `reportFilters` reads it once on the request thread and leaves the code column
  out of `q`; `ReportsPermissions.refuseCodeSortWhenWithheld` answers `sort=code`
  (any case, any position) with `400 "Validation failed"`, `data.sort`, on the
  four voucher reports (before anything is read) and `GET /vouchers?status=`.
  SUPER_ADMIN, whose `*` carries the permission, searches and sorts as before.
- **A PARTNER voucher's code reaches SUPER_ADMIN and its holder only (owner
  decision, 2026-12-08: "hide them, show the last 4").** A partner voucher is
  `vouchers.partner_id` set (V62), the same test the redeem gate uses: it is paid
  into holding through the partner, goes to the customer from us, and is spent
  only through the partner, so nobody on our side needs the whole code but the
  platform owner and the holder (who reads it in their app).
  - **One rule, `security/PartnerVoucherCodes.withheld(partnerId, holderPhone)`**,
    read off the STORED voucher and the caller's token: false for an ordinary
    voucher, for SUPER_ADMIN, and for a plain customer whose PROVEN phone
    (`currentProvenPhone()`, matched through `PhoneSpellings`) is the holder's.
    True for everyone else: the escrow merchant's own MERCHANT_ADMIN and
    SHOP_ADMIN, other merchants, TENANT_ADMIN, read-only access, a staff token
    carrying the holder's phone (FC-77), and a job with no caller.
  - **Applied in the two mappers every read goes through**, so no read can show
    it by forgetting: `VoucherService.toResponse` (the by-phone list, both
    dashboards, `GET /vouchers?status=`, `/me/vouchers`, every issue, purchase
    and transfer answer) and `ReportingService.toDetail` (report rows, the
    detail, the CSV); plus the fraud feed (above). The partner's own surfaces
    (generate, inquire, redeem) read the code from the entity and are unchanged:
    the till still prints a POS sale's code. The staging-only, unauthenticated
    `GET /loyalty/public/customers/{phone}/vouchers` is no proof of anything, so
    it shows a partner voucher with neither the code nor the last 4; the
    holder's code is on `/me/vouchers`.
  - **The last 4 go to the escrow merchant's own staff ONLY (FC-79 follow-up,
    owner decision 2026-12-08).** `codeLast4` on `VoucherResponse` and
    `VoucherDetail`, `voucherCodeLast4` on the fraud row, each the LAST
    component and `@JsonInclude(NON_NULL)`, so a response without them carries
    no new key. The CSV appends a `codeLast4` column at its end, written
    `****8368` so a spreadsheet keeps the zeros, blank on every other row.
    - **Who:** a caller whose readable merchants (`MerchantAuthz.readableMerchants`)
      hold the voucher's merchant, i.e. that merchant's own MERCHANT_ADMIN and
      SHOP_ADMIN: `PartnerVoucherCodes.last4Shown(readable, merchantId)`. A
      `null` readable (every merchant) is nobody's own staff, so it is false.
    - **Everyone else gets neither the code nor the last 4:** another merchant's
      admin, read-only access, TENANT_ADMIN / PLATFORM_ADMIN, a staff token
      carrying the holder's phone, a job with no caller, and the public staging
      surface. SUPER_ADMIN and the holder still get the whole code; the till's
      by-phone view (SHOP_USER, POS keys) still gets neither
      (`withoutCodeOrLast4`), exactly POS guide v2.4. The first ruling (#273)
      gave the last 4 to everyone the code was withheld from; a read-only
      account or another business had no use for it.
    - **Where it is decided:** the two mappers cannot know the caller's
      merchants (a MERCHANT_ADMIN's are a database read), so they set the last 4
      wherever they withhold a partner code and every READ EDGE strips it unless
      `last4Shown`: `VoucherCodeVisibility` (`limit` on the by-phone list and
      both dashboards, `onReadableList` on `GET /vouchers?status=`),
      `ReportingController.forCaller` (the four voucher reports and the detail;
      the operator report passes `null`), the CSV's `last4Merchants` argument
      (the tenant, merchant and shop exports pass the readable set; the operator
      export and the old 10-argument overload pass none, so they fail closed),
      the fraud feed's scope, and an unconditional `withoutLast4` on
      `/me/vouchers` and the public staging list. Issue, purchase and transfer
      answers never carry a partner voucher. **A new read of a `VoucherResponse`
      or `VoucherDetail` decides the last 4 at its edge the same way.**
    - `withoutCode()` keeps the last 4; `withoutLast4()` drops only it;
      `withoutCodeOrLast4()` drops both.
  - **The search never matches a partner code except for SUPER_ADMIN**: with
    the last 4 in hand, a substring search would rebuild the rest a digit at a
    time. `reportFilters` adds `partner_id IS NULL` beside the code predicate.
  - **Never log the last 4 beside anything that rebuilds the code**, and never
    compute it from a request: `PartnerVoucherCodes.last4` of the stored code.
  - **Residual, stated: `sort=code`** is still allowed for a TENANT_ADMIN /
    PLATFORM_ADMIN tenant-wide list that mixes partner and ordinary vouchers, so
    a partner voucher's position among visible codes bounds its code. **Left as
    it is by owner decision (2026-12-08)**: refusing it would change those
    callers' sort. If that is ever revisited, the fix is extending
    `refuseCodeSortWhenWithheld` to any caller but SUPER_ADMIN.
- **A purchase order's response withholds the code from shop staff when it was
  SENT to the holder's phone (owner decision, 2026-12-08: "hide the code when it
  went to the phone").** `VoucherPurchaseService.forCaller`, on create, the poll,
  confirm-cash and confirm-card (there is no staff list of orders; support's
  order lines never carried a code). Shop staff = `isShopStaffOnly()` (SHOP_USER
  or SHOP_ADMIN not also MERCHANT_ADMIN or SUPER_ADMIN), which a POS key is.
  "Sent" is read off the STORED voucher: a holder phone and a channel other than
  NONE (an absent channel delivers), the conditions under which issue sends the
  message. With `deliveryChannel: NONE` (POS printing), or no holder phone,
  nothing is sent and the response is the only way the code reaches the buyer,
  so it stays. **Once the voucher has been TRANSFERRED (`transferredAt` set,
  FC-79 follow-up, owner decision 2026-12-08) shop staff lose the code whatever
  the channel**: a transfer gives the new holder a new code, and the order still
  points at the voucher, so a cashier re-polling a printed (NONE) voucher's
  order would otherwise read the new holder's code. Merchant admins and
  SUPER_ADMIN are unchanged. No `codeLast4` here: it is the partner rule's.
- **Tills:** nothing a till reads changes. A POS key token is SHOP_USER, which
  already got `code: null` on the by-phone list; redeem, earn, burn and checkout
  are untouched. A supervisor's own sign-in (SHOP_ADMIN) now gets `null` for
  ANOTHER merchant's voucher, which guide v2.4 §6.2 already says the till
  refuses with WRONG_MERCHANT; its `code` row reads "null for a SHOP_USER
  caller", so the next guide version should add "or another merchant's
  voucher" (a supervisor gets a partner voucher's `codeLast4` only for its own
  merchant). A cashier's purchase response no longer carries the code of a
  voucher sent to the recipient's phone, nor of one since transferred; a
  printed (NONE) voucher's still does until it is transferred.
- **Deploy:** loyalty-service alone, no migration. Rollback is a clean
  `set image`.
- Pinned by `VoucherCodeOtherMerchantTest` (both reads through the real
  handlers), `VoucherControllerSecurityTest` (the by-phone list through the real
  chain), `VoucherCodeReportExposureTest` (fraud, search, sort),
  `VoucherCodeSortRefusalTest` (the 400 and its Swagger examples),
  `RequestPathsTest`, `RequestPathLoggingGuardTest` (no log call in main
  code prints a raw `getRequestURI()` / `getQueryString()`),
  `HttpAccessLogVoucherCodeTest`, `TracingHttpUrlVoucherCodeTest`; for partner
  codes `PartnerVoucherCodesTest` (the rule), `PartnerVoucherCodeReadsTest`
  (by-phone, dashboards, by status, the till's view, through the real handlers
  and mapper), `PartnerVoucherCodeReportsTest` (rows, detail, CSV, fraud,
  search), `PartnerVoucherCodeReportControllerTest` (the last 4 on the reports
  and the detail, per caller), the partner case in `PublicTestControllerTest`
  and `PartnerVoucherFlowIT.aPartnerVouchersCode_*` (end to end on Postgres:
  the escrow admin gets the last 4, a reader and another business's admin get
  neither); for purchases `PurchaseCodeForShopStaffTest` (sent, printed and
  transferred).

## Reports and the invoice run cost a fixed number of queries, not one set per merchant (V59)

The operator dashboard, the merchant-360 report and the nightly invoice run
used to call per-merchant repository methods in a `for` over merchants (4, 17
and 7 queries per merchant). Each now runs a fixed set of grouped queries
(`GROUP BY merchant_id`, `merchant_id IN (:ids)`, or a `NOT IN ticketing
tenant` sub-select) and assembles per merchant in memory. Pinned by
`ReportingAndInvoicingQueryCountIT` (2 vs 6 merchants, Hibernate statistics).

- **A grouped twin keeps its per-merchant query's predicate exactly** — same
  window, same `BETWEEN` (inclusive, as the derived queries are) vs `>=`/`<`,
  same POSTED filter, `baseValue` for money. Only "this merchant" becomes a
  set. A merchant with no row in a grouped result had no matching rows: read it
  as the zero / empty / null the per-merchant query answered. Never call one
  with an empty set (`IN ()`); short-circuit first.
- **Don't add a repository call inside a per-merchant loop in a report.** Add a
  grouped twin and look the merchant up in the map. Fee pricing stays in
  `EffectiveFees` (`applicable(...)` over one rule query; the
  `feeFor*FaceValue` overloads take the `[merchantId, at, value]` projections;
  the redeem side prices each USE through `feeForRedemptionUse`, over
  `VoucherRedemptionRepository.usesBetween` / `usesBetweenForMerchants` — V61).
- **The invoice run gives every merchant its OWN transaction**
  (`TransactionTemplate`, `REQUIRES_NEW`; the run itself is `NOT_SUPPORTED`).
  One merchant failing rolls back alone, is logged and counted on
  `loyalty.invoice.run.failed` (registered at 0 — alert on any `increase()`),
  and the next run retries it. Each commit fires its own `InvoiceGeneratedEvent`.
  ShedLock is unchanged.
- **What is pre-loaded, and what is not.** The run reads, once: every invoice
  that could cover a period it looks at, and every rule of the merchants'
  tenants; then, once per distinct unbilled window, the voucher face values and
  uses (FC-80 walks back over missed periods, so a night has up to ~40 windows:
  the count grows with the look-back, never with merchants); a merchant owing
  nothing costs no further query. The
  **points sums are NOT pre-loaded**: they run inside the merchant's write
  transaction right before `stampInvoice`, as they always did, because a POSTED
  row can still be reversed after a pre-load and the stamped set must be the
  summed set. The write transaction also re-checks "already invoiced" (a manual
  generate may have landed since the pre-load). Both paths price through
  `InvoicingService.Billing.of`.
- **Voucher text search has GIN trigram indexes (V59, `pg_trgm`) on exactly the
  expressions it LIKEs** — `lower(name/email)`, bare `code`/phones — listed in
  `VoucherSearchColumn`. The filters OR them, and one unindexed branch sends
  the whole search back to a scan, so a new searchable column is a constant
  there plus an index in a new migration. `VoucherSearchIndexTest` ties the
  enum, the `@Column` names, V59 and the report's source together.

## Customer messages go out AFTER COMMIT, on a pool that drops and counts

**Every SMS/WhatsApp/email hand-off a transactional service makes goes through
`util/AfterCommit.run`** — voucher delivery and the sender copy (`finishIssue`),
the three transfer messages, points earned / redeemed / transferred / adjusted,
the holder's notice after each voucher use (`doRedeem`, V61), the tenant-attach
ping. Inside a transaction it registers an `afterCommit`
callback; outside one it runs now. So a spend that rolls back messages nobody,
and the `@Async` submission never happens while the caller holds its wallet /
voucher / order row locks. `@Async` alone never guaranteed either: the hand-off
ran inside the transaction. **A new message from a `@Transactional` path must go
through it too.** Compute every value the message needs (balances, phones)
BEFORE registering — the callback runs after the transaction, so nothing it
reads lazily is guaranteed. It never throws: an exception out of `afterCommit`
would reach the committer as an error for work that is already durable.
Content, recipients and ordering are unchanged — the same rules above (sender
copy, self-issue single message, transfer's code-less `notifyVoucherSent`).
Pinned by `AfterCommitTest` and `NotificationAfterCommitIT` (reads the row from
another connection inside the send: only committed data is visible there).

- **Voucher codes left this pool on 2026-12-16** for their own
  `voucherDeliveryExecutor` ("Messages a bot can make us send are bounded"), and
  every message here now passes `CustomerMessageGuard` first.
- **`notificationExecutor` DROPS AND COUNTS when saturated** (owner decision):
  core 2 / max 4 / queue 500, `DropAndCountPolicy` — never `CallerRunsPolicy`
  (it ran a 30s SMS send on the HTTP thread, in the spend's transaction), never
  `AbortPolicy` (`TaskRejectedException` would roll back the caller), never a
  silent discard. Every drop increments `loyalty.notify.rejected{executor}`,
  registered at 0 at startup, and logs a throttled WARN with no content and no
  phone. Alert on any `increase()`.
- **The 08:00 expiry sweep has its OWN executor and keeps caller-runs**
  (`expiryWarningExecutor`). Its stamps are written before the send (warn-once),
  so a dropped warning is never retried — it must not share the dropping pool.
  `NotificationGateway.warnExpiring` and `MemberActivityNotifier.notifyPointsExpiring`
  are therefore deliberately NOT `@Async`; adding it would re-route them to the
  dropping pool. Each page is stamped and committed in its own short transaction
  (`TransactionTemplate`), and only then dispatched, outside any transaction; a
  page that fails to commit sends nothing. Still one page of 500 wallets + 500
  vouchers per run, ShedLock unchanged.
- **Invoice emails run on `billingExecutor`, which never drops** (caller-runs,
  core 1 / max 2 / queue 1000). An invoice is a bill, and the nightly run sends
  one per merchant in a burst, exactly what would overflow the dropping pool.
  It is also `getAsyncExecutor()`, so a bare `@Async` never inherits
  drop-and-count; dropping is opted into by naming `notificationExecutor`.
- **The STAFF_RECIPIENT registry is pre-loaded before the transaction opens.**
  The guard runs inside a transaction (after the earn's PENDING insert, under
  the QR row lock, under the purchase order's row lock), and a cold cache there
  held those across a user-service round-trip. `StaffRegistry.warm` (same
  loader, same fail-open, never throws) is called from the earn and guest
  checkout controllers and, through a plain non-locking read
  (`QrService.prewarmStaffRecipientGuard`, `VoucherPurchaseService.prewarmStaffGuard`),
  before QR consume and cash/card confirmation. The pre-loads never refuse — every
  refusal code and its order are still the service's own. A new caller of
  `isStaffPhone` inside a transaction should get a pre-load too.

## Token retention purge — dead QR tokens and dead refresh chains (V60)

`TokenRetentionPurgeJob` (nightly, `0 25 3 * * *`, `@SchedulerLock
tokenRetentionPurge`) deletes what `qr_tokens` and `loyalty_refresh_tokens` no
longer need; both used to grow forever. On by default.

- **QR tokens go** once they expired, and if consumed were consumed, more than
  `LOYALTY_RETENTION_QR_TOKENS_DAYS` (90) ago. Nothing references a QR row (no
  FK; its `transaction_id` points OUT to the earn row, which stays), and every
  reader is keyed by the token value, so a purged token answers exactly like an
  unknown one: status and consume say 404 `NOT_FOUND` "This QR code is invalid
  or has expired." (a replay of a long-dead consumed QR now gets that instead of
  `QR_REUSED`).
- **Refresh tokens go a whole CHAIN at a time, never a row**, and only a chain
  in which EVERY row ended — at `revoked_at` if revoked, else `expires_at` —
  more than `LOYALTY_RETENTION_REFRESH_TOKENS_DAYS` (90) ago.
- **Never purged: any row of a chain that is, or within retention was,
  renewable** — above all its SPENT rows. A spent row is the reuse tripwire,
  and the refresh path checks `used_at` before expiry, so it matters even past
  its own window; deleting it would turn a replay into an ordinary "unknown"
  refusal and leave the thief's copy of the tip working. This supersedes V43's
  "keep each chain's newest row" note: a chain dead for the whole retention
  period answers the same opaque 401 either way.
- **Shape:** batches of `LOYALTY_RETENTION_PURGE_BATCH_SIZE` (1000), each its own
  transaction, stop at a short batch; at most `LOYALTY_RETENTION_PURGE_MAX_BATCHES`
  (500) per table per run, the rest next night. Non-positive settings mean the
  default (retention can never be configured to zero). A failure on one table
  does not stop the other. `loyalty.retention.purged{table}` counts rows
  (registered at 0); each run logs one line with both counts and cutoffs.
  Off switch: `LOYALTY_RETENTION_PURGE_ENABLED=false`.
- **Indexes:** the QR predicate leads with `expires_at` (`idx_qr_expires`, V1);
  V60 adds `idx_loyalty_refresh_purge_end` on `(COALESCE(revoked_at,
  expires_at))`, which must stay character-identical to
  `LoyaltyRefreshTokenRepository.PURGE_SQL`. `TokenRetentionPurgeIT` EXPLAINs
  both statements, pins that no FK points at either table, and that a spent row
  of a live chain survives and still revokes the chain.
- **Found alongside, and fixed:** `LoyaltySessionService.refresh` was a plain
  `@Transactional`, so the chain revocation written on `reuse_detected` and on
  `registration_revoked` ROLLED BACK with the 401 that reported it — the chain
  was logged as revoked and stayed renewable. It is now
  `noRollbackFor = LoyaltyException.class` (every `LoyaltyException` there is a
  refusal). A mocked repository cannot see this; only the Postgres IT can.

## Concurrent purchases by one customer must all land (2026-10-08)

**Two checkouts for the same phone at the same moment both earn.** Before this,
one of them failed — a failed checkout reported to the shop for a sale that
happened — in two different ways, both only under concurrency
(`ConcurrentShopCheckoutIT` reproduces both on the old code):

- **Lock a wallet with `WalletRepository.lockForUpdate`, never a `@Lock` query.**
  Almost every caller has read the wallet before it changes it (a checkout reads
  the balance, then the MAIN wallet). When a locking QUERY returns an entity the
  persistence context already holds, Hibernate keeps the earlier copy and
  compares versions, so a commit in between made the lock throw
  `ObjectOptimisticLockingFailureException` ("conflicting version of entity
  already held in persistence context") instead of waiting. `lockForUpdate`
  flushes, then refreshes the entity WITH the lock, which re-reads it. The old
  `WalletRepository.lockById` is gone so it cannot be reached for again. The
  voucher and transaction `lockById`s were not changed here; the same trap
  applies to them if a caller ever reads the row before locking it.
- **Create a phone's records under `lockPhoneForCreate`.** A first purchase
  creates the `loyalty_users` projection and the global MAIN wallet. Two of them
  for one new phone both missed and both inserted; the loser hit the unique
  index, and **a unique violation aborts the Postgres transaction**, so the
  old catch-and-re-read fallback in `createMainWallet` could never work either.
  `createWithWallet` and `createMainWallet` now take a transaction-scoped
  advisory lock keyed by the PHONE (the wallet is global, so two tenants' first
  purchases race on it too), look again, and create only on a second miss. It is
  taken only on a miss, so a returning customer pays nothing for it. Never "fix"
  a create race by catching `DataIntegrityViolationException` inside the
  transaction — nothing runs after it.

## Timestamps — UTC

Loyalty maps timestamps as `Instant`, which is always UTC. Containers also pass
`-Duser.timezone=UTC`. If you ever add a `LocalDateTime`, use
`LocalDateTime.now(ZoneOffset.UTC)`, never bare `.now()`.

## Schema changes (Flyway)

New schema goes in `src/main/resources/db/migration/V<N>__*.sql` (PostgreSQL +
Flyway, `ddl-auto: validate`). Current head is **V87** (V85 is unused on
purpose: V86 landed first, and Flyway refuses an out-of-order version); never
edit an applied migration — add the next version.

> [!IMPORTANT]
> **Removing a value from a `@Enumerated(EnumType.STRING)` enum is a DATA
> migration, not a code change.** Hibernate cannot hydrate a row holding a
> string the Java enum no longer has: it throws per row at query EXECUTION and
> `GlobalExceptionHandler` renders that as an opaque 500 on every read path
> that touches the table. **There is no compile, boot or CI signal** — every
> `@SpringBootTest` applies Flyway first, so the suite stays green and the
> breakage appears only against a cell with real history. Always ship the
> `UPDATE` that rewrites existing rows in the same migration, BEFORE narrowing
> any CHECK constraint (see V48).

## A tenant code is a unique short name, never the country (V64)

`tenants.code` is what a caller may send as `X-Tenant-Code` in place of the
tenant id. The Foundry portal filled it with the country (`ZW`), so most
tenants shared one code and every lookup by it answered `AMBIGUOUS_TENANT`;
our own Swagger example for `GET /tenants/me` showed `"code": "ZW"`. A tenant
has no country: every tenant on a cell is in that cell's country.

- **Create** (`TenantService.normalizeCode`): the code is trimmed and
  lower-cased, then must be 2 to 50 lowercase letters, digits and single
  hyphens (`400 BAD_TENANT_CODE`), and no other tenant may hold it in any
  letter case (`409 TENANT_CODE_TAKEN`). Lower-casing rather than refusing
  upper case keeps a client that sends `MWOS` working.
- **`uq_tenants_code_lower`** (V64) backs the check against two creates
  racing; a lost race is the same 409.
- **V64 renamed every shared code** from the tenant's name (`Simbisa Brands`
  -> `simbisa-brands`, oldest first, `-2` on a clash, `tenant` for a name with
  no letters or digits). A code nobody shared was left exactly as it was. Safe
  because a shared code identified nobody, and nothing in the fleet sends
  `X-Tenant-Code`: integrations send `X-Tenant-Id`.
- **`X-Tenant-Code` matches in any letter case.**
- There is no API to change a tenant's code. Pinned by `TenantServiceTest`,
  `TenantControllerSecurityTest` and `TenantCodeMigrationIT`.

## Registration is a property of the PHONE (V40)

**`phone_registrations` is the source of truth for "the owner of this number has
proven they hold it". `loyalty_users.status` is a per-projection CACHE of it.**

- **Why it moved.** A `LoyaltyUser` is a per-tenant projection, so storing "is
  registered" on it re-asks the question every time the customer touches a new
  merchant, and answers it wrongly: a customer promoted last year got a fresh
  PENDING row at a new merchant and was refused at that till. Registration is a
  fact about the human holding the SIM.
- **Never gate a spend on `status == PENDING`.** Ask
  `UserService.isRegistrationPending(u)`, which consults the phone-level fact.
  Both spend gates do (`requireSpendable`, and `VoucherService.redeem`'s own
  branch); a third gate added elsewhere must too, or registered customers get
  refused there and nowhere else.
- **`registerPhone` is the ONLY writer.** Both proofs route through it —
  ticketing's OTP webhook (`promoteByPhone` is now a one-line delegate,
  `source = TICKETING_OTP`, wire contract unchanged) and
  `POST /loyalty/partner/registrations`. It promotes PENDING and revives
  INACTIVE/`PENDING_EXPIRED`, and **never touches BLOCKED or
  INACTIVE/`OPERATOR`** — a fraud hold and a deliberate deactivation are not
  things a customer logging in may undo. That is what `status_reason` exists
  for; `deactivate()` stamps `OPERATOR`.
- **The sweeper has two arms** and only ages out phones with **no** registration
  (`findStaleUnregistered`, `NOT EXISTS`). Don't revert it to
  `findByStatusAndCreatedAtBefore`: that selects on status and age alone and
  would sweep a proven customer into a state the old promote refused to recover.
  The heal arm converges rows the spend gate hasn't touched.
  `loyalty.pending.ttl-days` is finally env-bound (`LOYALTY_PENDING_TTL_DAYS`).
- **V40 does NOT backfill registrations from `status`.** V1 created
  `loyalty_users` with `status DEFAULT 'ACTIVE'` and PENDING only appears in V6,
  so pre-V6 ACTIVE rows are a database default, not a proof, and nothing
  distinguishes them. The operator query is documented in the migration for
  whoever decides that population is worth registering anyway. Existing ACTIVE
  rows keep spending — the ACTIVE branch is untouched.
- **The partner endpoint is off by default** (`404`), and enabled-but-unprovisioned
  is `503` plus a boot HALF-PROVISIONED error. Auth modes:
  `assertion` (default — RS/ES-signed, phone in the signed `sub`, bounded TTL,
  monotonic replay guard; loyalty holds only the public key),
  `innbucks_validate` (V44, below), `veengu` (V41 — validates the customer's
  Veengu access token against Veengu's `GET /auth/identity`), and `innbucks`
  (V42). **The shared-key mode (`key`, `X-Partner-Key`) is RETIRED (2026-12-09):
  whoever held the key could register ANY phone.** A host still set to it logs a
  boot ERROR and answers every call `503 REGISTRATION_UNCONFIGURED`.
- **`veengu` (V41) and `innbucks` (V42) are BOTH dead — do not build on either,
  and never enable them.** `veengu` was superseded when the partner's Postman
  collections showed the app authenticates against the InnBucks **Client
  Service** API, not Veengu, so a Veengu access token is not what the app holds.
  `innbucks` replaced it and then failed on measurement: its proof assumed the
  platform binds a user token to its own msisdn, and it does not (see the
  `innbucks` section below for the evidence). Both are left in place only
  because V41/V42 are applied history; both stay off.
- **The live registration paths are ticketing's OTP webhook**
  (`source = TICKETING_OTP`), which reaches `registerPhone` through
  `promoteByPhone`, **and — where a cell enables it — the `innbucks_validate`
  eligibility mode (V44, see its own section below)**, called by the app after
  each middleware login and by the backlog sweeper. `assertion` remains
  available for a partner *backend* registering on a customer's behalf.
  None of these returns a session — the customer app's session still comes
  from ticketing's OTP verify.

### Registration hands back a SESSION — but only to the customer's own device

A proof is worth nothing to the app if it cannot then act on it. The
self-service modes therefore return `loyaltyToken` + `expiresInSeconds`
alongside the registration, minted by `LoyaltySessionIssuer` and accepted by
`JwtFilter` — so one call both registers the phone and yields the bearer for
loyalty's authenticated transfer/redeem endpoints.

> [!IMPORTANT]
> **The session machinery is sound and is the keeper; the proof channel it was
> built for is not.** Both self-service modes (`innbucks`, `veengu`) are
> disabled, so in practice the only thing minting a loyalty session today is
> **ticketing's OTP verify** (PR #545), which carries the `loyalty-otp` scope.
> Everything below about token shape, scope markers and revocation applies
> unchanged to that path — `JwtFilter` accepts either marker. Note this makes
> `selfServiceMode()` currently unreachable in production: keep it and its tests,
> because it is the guard that stops a future mode leaking sessions to partner
> backends.

- **`innbucks` / `veengu` get a session; `assertion` (and the retired `key`) NEVER do**, and
  `selfServiceMode()` is an allow-list so a mode added later fails closed. The
  partner modes' caller is a BACKEND proving a phone on someone's behalf:
  handing it a live customer session would let it act AS every customer it
  registers. Registering for someone is a legitimate partner power; becoming
  them is not. Widening this would be a SILENT escalation — nothing errors, the
  partner simply starts receiving tokens that spend other people's points —
  which is why `PartnerRegistrationSessionScopingTest` pins both directions
  (and, since 2026-12-09, that the retired `key` mode registers nothing).
- **The token's safety is its SHAPE: an empty roles list.** Every other service
  gates customer endpoints on `hasRole('CUSTOMER')`, so a roles-empty token is
  inert fleet-wide and loyalty alone grants the role for it. Minting with
  `roles: [CUSTOMER]` would turn a phone proof into a passwordless login for the
  whole platform. `LoyaltySessionIssuerTest` pins the empty list first.
- **loyalty minting is a new USE, not a new capability** — it already holds the
  shared HS256 `jwt.secret` to verify. Routing this through user-service would
  add an internal endpoint, a network hop on the registration path, and a state
  where the phone is registered but the token mint failed, for a token loyalty
  is the only consumer of.
- **Two scope markers, both accepted**: user-service's `loyalty-otp` and this
  service's `loyalty-session`. They grant the same role and differ only in
  recording HOW the phone was proved, so an incident on one proof channel can be
  scoped to the tokens it minted. `loyalty-otp` is cross-repo and drift-prone;
  `loyalty-session` is read straight from `LoyaltySessionIssuer`.
- **The access token lives `LOYALTY_SESSION_TTL_SECONDS` (12h, to match
  user-service).** No `userId` claim means the fleet's tokenVersion store — keyed
  by user UUID — cannot reach these tokens. V43 added the refresh chain (below);
  since 2026-12-09 a sign-out everywhere also ends the phone's access tokens at
  once (`PhoneSessionRevocations`, "Security hardening batch"), with the TTL as
  the bound only when Redis cannot answer.
- **A repeat registration still returns a fresh session.** `newlyRegistered:
  false` means the phone was already proved, not that the app holds a live
  token; withholding one would strand a returning customer.

### The session RENEWS — a rotating refresh token, not a longer TTL (V43)

**`loyalty_refresh_tokens` is what lets a customer stay signed in without a
second SMS.** Registration is a permanent phone-level fact (V40), so an OTP
should cost **one SMS per customer for life** — but with a 12h session and no
renewal it cost one SMS every twelve hours, per device. That is the price that
kept the customer app on `/loyalty/public/**`.

Three endpoints under `/loyalty/session`, and which credential each takes is the
whole design:

- `POST /exchange` — **bearer: a FRESH phone proof**. Trades it for a chain,
  once. Called right after the OTP verify that minted the session.
- `POST /refresh` — **credential: the refresh token in the BODY**. Rotates it
  and returns a fresh access token.
- `POST /logout` — same credential; revokes every chain of that phone (FC-83).

#### Sign-out cannot be outrun; one proof opens one chain (FC-83, owner's go 2026-12-08)

Three holes, each checked against the code and proved on Postgres
(`LoyaltySessionRaceIT` fails on the old code: two refresh winners, a live
successor after a sign-out, extra chains from one token, one device left
signed in):

- **A refresh was a read-modify-write with no lock.** It read the row, then
  saved the WHOLE row with `used_at` set (no `@DynamicUpdate`), so a refresh in
  flight wrote `revoked_at = NULL` back over a committed logout or support
  sign-out and minted a live successor; and two overlapping refreshes of one
  token both returned 200 (the chain forked, reuse detection never fired). Now:
  - **the presented row is spent by ONE guarded statement**
    (`markUsed`: `… WHERE id = ? AND used_at IS NULL AND revoked_at IS NULL AND
    expires_at > now`), never a save of the copy read earlier. 0 rows → re-read
    the state as plain values (`findStateById`, a projection, because a query
    for the entity returns the stale copy in the persistence context): revoked
    (or gone) → the opaque 401; used → reuse detected, the whole chain revoked,
    stamped with the time read AFTER the lock wait (so the winner's successor
    goes too); else expired → 401;
  - **every session write of a phone takes the same transaction-scoped advisory
    lock** (`lockPhone`, key `loyalty-session-phone:<phone>`): refresh, exchange,
    logout, `revokeAllForPhone` (support's sign-out). A revocation therefore
    either starts after a refresh committed (its UPDATE sees the successor) or
    commits before the refresh spends (the refresh finds its row revoked). Never
    a live successor after a sign-out. Taken only in its own key space, so it
    blocks nothing else in the service;
  - `noRollbackFor = LoyaltyException.class` stays, so the reuse and
    registration-revoked revocations commit with their 401.
- **`/exchange` accepted any live loyalty access token**, so one captured
  12-hour token opened any number of independent chains, each renewing for 90
  days. Now the bearer must be a FRESH, UNUSED proof:
  - **minted within `LOYALTY_SESSION_EXCHANGE_MAX_AGE_SECONDS` (600)** of now,
    allowing 60 s of clock skew the other way. The app calls exchange right
    after the OTP verify (user-service's `loyaltyToken`, `loyalty-otp`) or the
    registration (this service's `loyalty-session`), so this costs it nothing;
  - **once per token**: the SHA-256 of its `jti` is stored on the chain's FIRST
    row (`loyalty_refresh_tokens.origin_jti_hash`, V76), checked under the
    phone's lock, backed by the partial unique index
    `uq_loyalty_refresh_origin_jti`. A database row rather than a Redis SETNX:
    it is written in the same transaction as the chain it guards (never a spent
    proof with no chain, or the reverse), and sign-in does not depend on Redis.
    Both token kinds carry a `jti` and an `iat` (user-service's
    `generateScopedPhoneToken`, this service's `generateLoyaltySessionToken`);
  - **never a token a chain handed out**: the access tokens `exchange` and
    `refresh` return carry the claim `sessionChain: true`
    (`LoyaltySessionIssuer.issueForChain`), and the exchange refuses them.
    Without this, the 12-hour access token from any refresh would itself be a
    fresh proof. The partner registration's own `issue` is unmarked and still
    opens a chain;
  - `JwtFilter` puts the bearer's `jti`, `iat` and marker on the request as a
    `PhoneProof`, only for a phone-scoped customer session; the controller hands
    it to `start`, and a missing one is refused (fail closed);
  - every refusal is one opaque **`401 SESSION_EXCHANGE_REJECTED`** "This sign-in
    can no longer start a session. Please verify your phone again.", the reason
    counted on `loyalty.session.rejected{reason=exchange_*}` (`stale`,
    `proof_reused`, `from_chain`, `no_token_id`, `no_issued_at`,
    `issued_in_future`) and logged, never returned.
- **Logout ended only the presented chain**, so signing out on one phone left
  every other device (and any chain a stolen token opened) renewing. Now
  `signOut` revokes every chain of the token's phone, under the lock; any token
  of the phone the database still knows (live, spent, revoked or expired) does
  it, an unknown one is still a silent `200`.
- **The Super app must single-flight `/refresh`** (app-team note for the
  owner): overlapping refreshes of one token are now a replay, which signs the
  customer out everywhere in the chain, the first call's 200 included. One
  refresh in flight; everything else waits for its answer.
- Nothing else in the session contract changed: refresh's refusals are still
  the one opaque `401 SESSION_REFRESH_REJECTED`, logout still always `200`, the
  response shapes are the same (the access token gains one claim no client
  reads). Tills and POS keys never touch `/loyalty/session`.
- **Deploy:** loyalty-service alone. V76 adds one nullable column and a partial
  unique index on `loyalty_refresh_tokens` (small table; a brief lock). Chains
  opened before it carry no `origin_jti_hash` and keep refreshing. Rollback is a
  clean `set image`: the old image ignores the column (and reopens the holes).
- **Stated residuals:** a proof minted before a support sign-out and exchanged
  after it, inside its 10 minutes, opens a new chain (it is a fresh sign-in);
  and an access token already issued lived out its 12 hours, until 2026-12-09
  ("Security hardening batch": now refused at once).
- Pinned by `LoyaltySessionServiceTest` (guarded spend, the lock, both races,
  the exchange refusals, sign-out everywhere), `LoyaltySessionControllerTest`,
  `JwtFilterOtpSessionScopeTest.scopedSession_leavesItsProofOnTheRequest` and
  `LoyaltySessionRaceIT` (real Postgres and security chain; the races forced by
  a holder transaction and `pg_stat_activity`).

- **Do NOT "fix" this by lengthening the TTL or letting the access token renew
  itself.** Both make the access token a long-lived bearer that nothing can
  withdraw, and the self-renewing version is the worse of the two: a stolen copy
  renews alongside the legitimate one forever, and because *both keep working*
  there is no moment at which the theft is observable. A separate, rotating,
  server-recorded credential exists precisely so a second holder becomes
  **detectable**.
- **Reuse detection is the load-bearing property.** Each refresh stamps
  `used_at` on the presented row and issues a successor in the same `chain_id`.
  Presenting a spent row means two parties hold credentials from one chain, and
  nothing distinguishes them — so the WHOLE chain is revoked (the legitimate
  device included) and the customer re-proves. Revoking only the replayed row
  would leave the attacker's copy of the *current* token working, which is the
  opposite of the point. `LoyaltySessionServiceTest.reusingASpentTokenRevokesTheWholeChain`
  pins it; alert on `loyalty_session_rejected_total{reason="reuse_detected"}`,
  which should be zero.
- **Only the SHA-256 is stored, and bare SHA-256 is correct here.** The token is
  32 random bytes, so there is no space to enumerate — the fleet's keyed-HMAC
  rule exists for LOW-entropy secrets (a six-digit OTP, a voucher code). Don't
  "upgrade" this to an HMAC on pattern-match.
- **The window SLIDES** (`LOYALTY_SESSION_REFRESH_TTL_DAYS`, 90). Every rotation
  issues a successor with a fresh window, so an app in ordinary use never
  re-proves; a chain untouched for the whole window ages out, which is what
  stops an abandoned device being a permanent credential.
- **A refresh continues a proof; it never performs one.** Every refresh re-asks
  `UserService.isPhoneRegistered`, so revoking the V40 registration tombstone
  signs the customer out at their next renewal instead of being quietly outlived
  by a live chain. `revokeAllForPhone` is the operator's "sign them out
  everywhere" lever. It used to be deliberately NOT an endpoint, because it is
  aimed at a phone number. **Owner decision (2026-09-30): it is now the
  customer-support sign-out** (`POST /loyalty/support/lookups/{lookupId}/sign-out`),
  and it is safe there for three reasons: it is gated on the
  `loyalty-support:manage` PERMISSION (not a role), it writes an activity row
  and a note carrying the agent's reason, and the phone comes from a lookup the
  same agent made — never from the request — so it can only be aimed at a
  customer that agent looked up. It is still not reachable from any customer
  API. See "Customer support" below.
- **`/refresh` and `/logout` are `permitAll` AND in `JwtFilter`'s excluded
  paths** — exact paths, never the `/loyalty/session` prefix. Their credential is
  the body token and the access token they exist to replace is normally expired
  by the time they are called, so requiring a live bearer would make renewal
  possible only while renewal was unnecessary; and an app whose HTTP client
  attaches its stored bearer to everything would be 401'd out of the one call
  that would have fixed it. The sibling `/exchange` keeps running through the
  filter and stays `authenticated()`.
- **`/exchange` is gated on the SCOPE MARKER, not `isAuthenticated()`.** A chain
  is a long-lived phone-scoped credential, so only a caller already holding a
  phone-proved session may open one — a staff token's phone claim is an
  employee's number. The `@PreAuthorize` strings must be literals (the
  annotation takes a compile-time constant), so nothing but
  `LoyaltySessionControllerTest.authorityStringsMatchTheScopeMarkers` couples
  them to `LOYALTY_SESSION_SCOPE`; a drift would 403 every customer.
- **Every refresh refusal is one opaque `401 SESSION_REFRESH_REJECTED`** (every
  exchange refusal one `401 SESSION_EXCHANGE_REJECTED`, FC-83) and sign-out is
  always `200`, even for an unknown token — otherwise either becomes an oracle
  for whether a token exists. The client behaviour is the same for all of them:
  get a fresh phone proof.
- The gateway route lives in `ticketing-system`:
  `loyalty-session-refresh-route`, POST-only, the two exact paths, IP-keyed
  fail-safe limiter, ordered before `loyalty-service-route` and pinned in
  `GatewayRouteTableTest`. The catch-all's `gatewayKeyResolver` keys on the raw
  `Authorization` header, which these callers do not send — under it the whole
  internet would share one bucket.

### …and `GET /loyalty/users/me` turns that session into something spendable

A phone-scoped session authenticates the caller but does not tell them **who
they are in loyalty's own tables**, and the spend endpoints are addressed by
account UUID: `POST /loyalty/transfer` takes a `@NotNull fromUserId`,
`POST /loyalty/redeem` a `userId` (or, since 2026-10, the phone as
`assigneePhone` — see "Till flows"), and every tenant-scoped call needs
an `X-Tenant-Id`. An app holding a phone and a token has none of those, so the
authenticated surface was documented but **not actually callable** — which is
why the customer app was still on `/loyalty/public/**`. This endpoint closes
that, returning one row per tenant the caller has transacted with:
`{ userId, tenantId, merchantId, status }`.

- **It needs no ownership check, and that is a property of its shape, not an
  exemption.** The phone comes from the token; there is no path variable, body
  or filter. With no caller-supplied input there is nothing to bind against and
  nothing to point at another customer, which is what
  `MeAccountsTest.lookupUsesTheTokenPhoneOnly` pins. Do **not** add a
  `?phoneNumber=` or `/{id}` variant later without the ownership check the
  CUSTOMER rule above demands — that would turn a safe self-lookup into a
  directory of everyone's account ids.
- **PENDING rows are RETURNED, not filtered out.** The status is the reason a
  redeem gets refused, so hiding the row leaves the app unable to explain the
  refusal — it would show "no accounts" to a customer who plainly has one.
  Report the status; let the client decide what to say.
- **An empty list is a normal 200.** A customer who proved their phone but has
  never transacted has no projection anywhere. Points and vouchers are still
  readable via `/loyalty/users/me/wallet`, which is keyed by phone, not by
  projection — the two endpoints answer different questions and an empty
  `accounts` does not imply an empty wallet.
- A token that is not a customer session — no `phoneNumber` claim, or any
  staff, business or gate token whatever phone it carries (FC-77) — is a `400
  NO_PHONE_CLAIM` rather than an empty list, so a mis-aimed caller is told the
  endpoint isn't for them instead of being shown a plausible "you have nothing".
- No gateway change was needed: the existing `loyalty-service-route`
  (`Path=/loyalty/**`) already covers it. There is no mapping conflict with
  `/loyalty/users/{userId}/unblock` (POST) or `/loyalty/users/{id}/transactions`
  (a deeper path).
- **`GET /loyalty/users/me/transactions` and `/me/vouchers` are the
  authenticated twins of the public statement and voucher list**, so the
  customer app can stop calling `/loyalty/public/**`. Same shape as `/me`
  itself: keyed by the token's phone alone, across every tenant, no
  `X-Tenant-Id`, paged (default 20, at most 100). The statement is
  `TransactionService.statementForPhone` (newest first, `balanceAfter` null);
  the voucher list is the holder's live vouchers (`Voucher.LIVE_STATUSES`),
  codes included, because they are the caller's own. Every `VoucherResponse`
  now carries its `tenantId` (appended last), which is the `X-Tenant-Id` a holder
  sends to redeem or transfer that voucher. The same no-ownership-check
  reasoning as `/me` applies: there is no input to point at another customer,
  so never add a phone or id parameter to either.

### `innbucks_validate` (V44): ELIGIBILITY by owner decision — never identity

**Platform-owner decision (2026-09, reaffirmed explicitly): every InnBucks
customer is eligible to spend loyalty points.** Under that rule, "is this
msisdn a real InnBucks customer" — answered by the app-authorized
`GET /auth/client-service/msisdn/{msisdn}/validate` — is a sufficient basis to
REGISTER a phone (`source = INNBUCKS_VALIDATE`) and promote its projections.
This is the same endpoint the V42 post-mortem below disqualifies as an
OWNERSHIP probe, used deliberately for a different question: it answers "00"
for every real customer whoever asks, which is disqualifying for identity and
exactly the point for eligibility. Do not "fix" either section to match the
other — they answer different questions.

- **Three consumers of `InnbucksCustomerValidateClient`:** the
  `auth-mode=innbucks_validate` branch of `POST /loyalty/partner/registrations`
  (the app calls it after each middleware phone+PIN login; anyone MAY call it —
  the effect is only that a real customer's phone becomes spendable),
  `InnbucksValidateBacklogSweeper` (random bounded samples of NEVER-registered
  PENDING / `PENDING_EXPIRED` phones per run, so the pre-existing backlog
  drains without waiting for logins; a phone with a REVOKED registration is
  never re-sampled — a revocation is an operator decision the sweep must not
  undo, which is what keeps the batch-revocation lever below effective;
  aborts the run on the first Unavailable;
  sends NO customer notification — a bulk-backfill SMS campaign is a marketing
  decision, not a side effect), and **`OnDemandEligibilityCheck`** (below).
- **`OnDemandEligibilityCheck` is what makes the rule work with NO client
  involvement**, and it is the one to reach for first. The endpoint above has to
  be CALLED, so a customer's first spend depended on a client remembering to
  fire a request after sign-in — and a client that forgets, ships late or drops
  the response leaves that customer refused, with nothing here able to tell that
  apart from a phone that genuinely is not a customer. **The FE asked for this
  to be a backend concern and was right** (its own framing — "the FE can be
  exploited" — is not the reason: see the ownership note below). So
  the spend gate's PENDING arm (`UserService.spendabilityOf`, shared by
  `requireSpendable` and voucher redeem) now ASKS the directory at the moment it
  is about to refuse — from outside the spend transaction, see below —
  registers the confirmed customer (`source =
  INNBUCKS_VALIDATE`, `source_ref = on-demand-spend`) and lets the spend
  through. The registration endpoint stays — it is still the faster path when a
  client does call it, and the sweeper still converges everything else.
  - **At the spend gate ONLY.** It is the one place the answer changes an
    outcome, and an already-ACTIVE customer never reaches it, so the common path
    pays nothing. Deliberately **not** on the earn path: `findOrCreatePending`
    runs with a cashier waiting at a till.
  - **It re-reads the FACT after registering, and that is not belt-and-braces.**
    A confirmed customer is not always a registered phone — `registerPhone`
    leaves a REVOKED registration revoked for an eligibility-only proof, which
    is exactly what keeps the batch-revocation lever below working. Promoting on
    the directory's yes alone would wave the spend through with the row still
    revoked. Pinned by
    `requireSpendable_pending_confirmedButRevoked_isStillRefused`.
  - **The throttle is load-bearing, so no throttle means no check.** A spend
    attempt is caller-triggered and repeatable, so the cooldown key is claimed
    in Redis (`SETNX`) BEFORE the call, and with no Redis template available the
    check is **skipped** rather than run unthrottled (watch
    `outcome=no_throttle`). An `Unavailable` shortens the window rather than
    locking the phone out, and is never read as "not a customer".
  - **Nothing in it throws.** A fault in an optimisation must never fail a
    spend, so every failure path returns false and the caller falls back to the
    ordinary `USER_PENDING` — the pre-existing behaviour. Same reason an outage
    is not a 503 there: the account really is not spendable yet, and a
    retryable status invites a retry that cannot change.
  - **It runs OUTSIDE the spend transaction — defer and replay
    (`EligibilityDeferral`).** The gate sits inside the caller's transaction on
    every spend path (points redeem, transfer, transfer-QR consume, shop
    checkout, the ticketing burn) and, on voucher redeem, under the voucher's
    `PESSIMISTIC_WRITE` row lock — so asking the directory there held a pooled
    connection and that lock for the whole HTTP call. Inside a deferral scope
    the PENDING arm instead throws `EligibilityCheckDeferred` (deliberately not
    a `LoyaltyException` and not a `VoucherCodeGuessException`, so nothing maps
    or counts it as a refusal). The spend rolls back — safe, because nothing on
    any spend path writes or commits on its own before the gate: every refusal
    that publishes a `VoucherRedemptionRejectedEvent` or writes `REQUIRES_NEW`
    fraud evidence THROWS before the gate is reached. With no transaction open,
    `EligibilityDeferral.run` then asks the directory once, registers a
    confirmed customer through the `UserService` proxy in its OWN transaction,
    and replays the spend exactly once in REPLAY mode, where the gate never
    asks again: a registered phone heals and spends, anything else (no, outage,
    throttled, REVOKED) is the ordinary `USER_PENDING`. Never a loop, never two
    directory calls for one request.
    - **Behaviour change, accepted (owner, "include it now"): the on-demand
      registration COMMITS even when the replayed spend then fails**
      (INSUFFICIENT_FUNDS, say). It used to join the spend transaction and roll
      back with it. Under the eligibility rule every InnBucks customer is
      eligible and the sweeper or the endpoint would register them anyway, so
      only the timing moved.
    - **Every controller that reaches the gate wraps its call**:
      `TransactionController` transfer + redeem, `VoucherController.redeem`
      (INSIDE `VoucherGuessGuard.attempt`, so a deferral and its replay are one
      reserved slot, settled once, and the deferral is never a miss),
      `QrController.consume`, `ShopController`'s guest checkout,
      `InternalMerchantLookupController` shop-checkout + ticketing redeem, and
      `PublicTestController`'s three spends (inside `asCustomer`).
      `EligibilityDeferralWiringTest` reads the bytecode call graph and fails
      the build on a controller call into anything that reaches
      `spendabilityOf` without `eligibilityDeferral.run(() -> …)`, and on a
      `@Scheduled` / listener / `@Async` method that reaches it.
    - **No scope = the old shape, exactly** (inline ask, `registerPhone` by
      SELF-invocation joining the spend transaction). So is a `run` made while
      a transaction is already open — deferring there would poison the
      caller's transaction — and a nested `run` is a pass-through. A deferral
      therefore can never escape as a 500.
    - **The deferral fires only when the check could act**
      (`OnDemandEligibilityCheck.isActive()`: enabled and provisioned), so a
      cell with it off never rolls a spend back for nothing. A phone inside its
      cooldown still costs one rollback + replay; the metrics are unchanged
      (`confirmsCustomer` is still the one place that counts).
    - Pinned end to end, real Postgres, by `EligibilityDeferralIT`: the
      directory stub asserts no transaction is open on the thread and, on the
      voucher path, that another connection can take the row with
      `FOR UPDATE NOWAIT`.
  - Off by default: `LOYALTY_INNBUCKS_VALIDATE_ON_DEMAND_ENABLED`. Enabled
    without credentials is a HALF-PROVISIONED boot ERROR, because its failure is
    otherwise silent — no runs to log, every affected customer just keeps seeing
    `USER_PENDING`.
- **The load-bearing boundary: this mode NEVER mints a session.**
  `selfServiceMode()` excludes it and `PartnerRegistrationSessionScopingTest`
  pins it. A session here would be a passwordless login to any customer account
  by naming their number. Registering makes the phone's (already eligible)
  owner spendable; it grants the caller nothing. Identity remains the OTP /
  assertion channels' job.
  **Which is also why moving the check from a client into the spend gate does
  not make the phone trustworthy** — the directory answers whether a number
  exists, not who holds it, so neither placement is an ownership proof. What the
  backend placement genuinely buys is that no client can forget it, skip it, or
  send a number the user typed: the phone is read off the loyalty account the
  spend is already being performed against.
- **Accepted residual exposure, stated once:** wherever spends are bound to the
  caller only by account status — today that is the unauthenticated
  `/loyalty/public/**` staging surface (`.../points/send`, `.../points/redeem`,
  live only where `loyalty.public-test.enabled=true`) — promoting every
  InnBucks customer removes PENDING as the last per-account guard there. The
  authenticated surface is unaffected (`requireCallerOwns*` binds the session
  phone). The owner accepted this with the decision; the durable fix is moving
  app spends to the authenticated twins (OTP session + refresh) or retiring the
  public spend endpoints.
- **Ops:** client credentials default to the fleet `BANK_API_*` set (overrides:
  `LOYALTY_INNBUCKS_VALIDATE_*`); enable the endpoint with
  `LOYALTY_PARTNER_REGISTRATION_ENABLED=true` +
  `LOYALTY_PARTNER_REGISTRATION_AUTH_MODE=innbucks_validate`, the sweep with
  `LOYALTY_INNBUCKS_VALIDATE_SWEEP_ENABLED=true` — per host, in the gitignored
  `cell.<iso>.local.env`. Half-provisioning is a boot ERROR
  (`PartnerRegistrationProvisioningCheck` / `InnbucksValidateProvisioningCheck`).
  The 404→NotACustomer mapping in the client is an ASSUMPTION (unmeasured):
  after any config change, a run of `not_customer` outcomes across every phone
  in `loyalty.registration.backlog.checked` means the validate-path is wrong,
  not that the backlog is empty.
- **Reversal lever:** the registrations are batch-revocable —
  `WHERE source = 'INNBUCKS_VALIDATE'` — then re-PENDING the projections, per
  the V40 revocation notes. This lever is only correct because
  `registerPhone` treats INNBUCKS_VALIDATE as a WEAK signal that never
  overrides a stronger recorded fact: it does **not** overwrite an existing
  stronger `source` (an OTP/assertion/key-proven phone the app later re-touches
  keeps its real source, so the revoke query never captures a genuinely-proven
  customer, and `source` stays consistent with the FIRST-proof `registered_at`),
  and it does **not** reinstate a revoked row (only a real proof reinstates, so
  the app firing eligibility on every login can't resurrect an operator's
  revocation one customer at a time). A real proof still overwrites an
  eligibility-only source, so a customer who later OTP-verifies graduates out of
  the revocable population. Pinned by the four `registerPhone_*eligibility*` /
  `*RevokedRegistration` cases in `UserServiceTest`. Every other source's
  behaviour in `registerPhone` is unchanged.

### `innbucks` mode is UNSOUND and must stay disabled (V42)

> [!CAUTION]
> **Never set `LOYALTY_PARTNER_REGISTRATION_AUTH_MODE=innbucks`.** The mode's
> proof does not hold. Enabling it would let anyone holding *any* InnBucks
> customer token register *any* other customer's phone — and, because
> `innbucks` is a `selfServiceMode()`, receive a live `loyaltyToken` for it and
> spend that customer's points. It is off by default (`..._ENABLED=false`);
> leave it off. The code is retained only because V42 is applied history.

**The design.** The app authenticates its customers against the InnBucks Client
Service API (`POST /auth/client-service/user/login`, username + PIN block → a
user token), not against our fleet. That token is a possession proof we cannot
read — the API exposes **no identity endpoint**. So the question was asked
backwards: the caller sends `X-Innbucks-User-Token` **and the phone it claims**,
and `InnbucksSessionClient` asks the platform to read *that* msisdn under *that*
token, treating an answer as proof.

**Why it fails.** That is sound only if the platform refuses when the token does
not own the msisdn. It does not. Measured against `staging.innbucks.co.zw` with
an **app/merchant** bearer minted from our own `BANK_API_*` credentials — i.e.
credentials that prove nothing about any customer:

| Call | Result |
|---|---|
| `GET /api/v1/account/msisdn/{any}/details` | `200` `responseCode 000` + that customer's **name and account numbers** |
| `POST /bank/api/account/balance` `{accountNumber}` | `200` + that customer's **balance** |
| `POST /bank/api/account/mini-statement` `{accountNumber}` | `403` — the *only* refusal observed |

The probe endpoint is a **directory lookup**, not a token-bound read. Its
sibling `GET /api/account/msisdn/{msisdn}` is step 1 of the collection's own
**P2P recipient lookup** — cross-customer by design, which is what a directory
is for.

**The one contrary signal, and why it does not rescue the mode.** The
mini-statement `403` proves the platform does per-**client-type**
authorization (the merchant client lacks that permission). It does **not** show
per-**object** authorization (a token restricted to its own accounts). Those are
different checks. Mini-statement was evaluated as a replacement probe and
rejected: it takes a caller-supplied `accountNumber`, which an attacker harvests
from the open `/details` lookup given only the victim's phone number — and its
structural twin `POST /bank/api/account/balance` (same prefix, same body shape,
same `{{user_token}}` auth) provably returns `200` for an arbitrary account.

**All 88 request definitions across both partner collections were inventoried
looking for any endpoint that could serve as an ownership proof. There is none**
— no `/me`, no token introspection, nothing self-scoped. Every customer-token
read either takes a caller-supplied `msisdn`/`accountNumber` (aimable at anyone)
or is a global reference catalogue carrying no customer data. `GET /api/card/{msisdn}`
is not an exception: its "Agent Lookup" twin is the same path against the
collection's own demo number under the same `{{user_token}}`, and a card *list*
could not work as a proof anyway because its negative case is a `200` empty
array, indistinguishable from a legitimate owner who has linked no card.

**The durable lesson.** This mode was built, reviewed, documented and declared
complete on the strength of one sentence — *"the middleware binds a user token to
its own msisdn"* — that came from the frontend team and was never tested. It read
as a fact in this file for weeks. **A security property of someone else's
platform is an assumption until you have measured it**; write it down as an
assumption and test it before anything depends on it.

**What replaces it: SMS OTP, which is cheaper than it sounds.** Registration is a
permanent *phone-level* fact (V40, above), so an OTP costs **one SMS per customer
for life**, not one per session — and ticketing PR #545 already wires OTP verify →
`registerPhone` → `loyaltyToken`. The remaining gap is a refresh path so the 12h
session TTL never forces a second SMS.

**What would make an InnBucks-token proof viable** (only these; do not improvise):
1. InnBucks exposes a token-introspection endpoint authorized **solely** by the
   `user_token`, with no caller-supplied identifier in path, query or body,
   returning the msisdn bound to that token; **or**
2. InnBucks confirms in writing that a specific read endpoint performs
   object-level authorization, *and* a two-customer test confirms it: customer
   A's token addressing customer B's identifier must be refused, with a control
   proving B's account is real and readable by B.

The notes below record the engineering that is still correct in itself — the
`/validate` prohibition, the responseCode handling, the Rejected/Unavailable
split. They describe a client that must not be switched on.

- **`/auth/client-service/msisdn/{msisdn}/validate` is NOT the proof and must
  never become the probe path.** It is authorized by the APP's own credentials
  and answers success for **every real InnBucks customer**, so it proves the
  number EXISTS, never that the caller holds it — registering on it would let
  anyone name any customer's number and then spend their points, the exact thing
  PENDING exists to prevent. It stays useful to the FE as an onboarding
  pre-check (name, `pinSet`); it is simply never the proof. `probe-path` is
  configurable, so `PartnerRegistrationProvisioningCheck` logs a boot ERROR if
  it is ever pointed at a `/validate` endpoint.
- **A 2xx is not automatically a yes.** The platform reports business failures
  with HTTP 200 and a non-success `responseCode` (`"00"`/`"000"`/`0` succeed).
  Reading a bare 2xx as proof would accept the very cross-customer refusal this
  mode detects. Pinned by
  `InnbucksSessionClientContractTest.verify_2xxWithFailureCode_isRejected`;
  removing the code check fails exactly that test and nothing else.
- **Rejected vs Unavailable is load-bearing.** 401/403/404 or a 2xx with a
  failure code = the middleware answered and said no → opaque `401`. Connect
  failure, 5xx, an unexpected 4xx, or a 2xx that is not a JSON object (the
  EcoCash WAF-block-page lesson) = no answer → retryable
  `503 REGISTRATION_UPSTREAM_UNAVAILABLE`. Neither ever registers.
- **Normalise before probing.** The controller canonicalises through
  `UserService.normalizePhone` and probes *that* value, so the spelling proved
  is the spelling stored; the client strips the `+` for the platform's bare
  msisdn format.
- **The probe path is configurable, and no value of it makes the mode safe.**
  `PartnerRegistrationProvisioningCheck` still refuses a `/validate` path, but
  that guard now protects a mode that must not run at all — do not read a clean
  boot log as a green light. Every candidate replacement path was inventoried
  and rejected (above).
- **`INNBUCKS_SESSION` is its own `phone_registrations.source` value**, which is
  what makes any rows it ever wrote revocable as a batch:
  `SELECT * FROM phone_registrations WHERE source = 'INNBUCKS_SESSION'` should
  return **zero rows** — the mode has never been enabled on any cell. If it ever
  returns rows, treat every one as an unproven registration and revoke it.
- **Never add an activation path under `/loyalty/public/**`.** Those endpoints
  have no CUSTOMER authentication; activation there would let anyone who guesses
  a phone number activate and then drain it, which is precisely what PENDING
  exists to prevent. The `x-api-key` gate does not change this — it identifies
  the app, not the phone's owner, so a key holder is still "anyone".
- **The gateway route lives in `ticketing-system`** and IS added (ticketing
  PR #543): `loyalty-partner-registration-route`, POST-only, IP-keyed fail-safe
  limiter, ordered before `loyalty-service-route` and pinned in
  `GatewayRouteTableTest`. The route stays: `assertion` and `innbucks_validate`
  still reach the endpoint from outside the cluster (the shared-key mode the
  IP-keyed limiter also capped was retired on 2026-12-09). It was also shaped for the mobile-client
  traffic `innbucks` would have carried; with that mode dead, no mobile client
  calls this path at all.

## `/loyalty/public/**` has an OPT-IN `x-api-key` gate

`PublicTestApiKeyFilter` checks one header for the whole prefix, in constant
time, before any mapping in `PublicTestController` runs — **on the cells that
configure a key**. Blank (the default, and the ZW staging cell today) means the
surface behaves exactly as it did before the filter existed. Where a key is set
it lives in the super app's **Firebase Remote Config**, which is the property
that matters: it can be rotated or revoked without an app release.

- **It authenticates the APP, not the customer, and that is the whole limit of
  what it buys.** The key ships inside a client, so anyone who can read that
  client's config can read the key. It stops casual traffic and drive-by
  scanners and gives us a kill switch; it does NOT make these endpoints safe —
  the phone number in the URL is still the only identity, so a key holder can
  still spend any phone's points. **`loyalty.public-test.enabled=false` on
  production is still the control that matters.** Don't let the key be read as
  promoting this surface toward production-worthy.
- **A filter, not a per-method check.** The prefix is `permitAll()`, so nothing
  in the security chain asks who is calling. A check inside each handler has to
  be remembered by whoever adds the next mapping, and the one that forgets is a
  live unauthenticated spend. Covering the prefix by shape means a new endpoint
  is gated the moment it exists.
- **Three states.** Off → the filter answers every request under the prefix
  with exactly the unknown-path 404 (`GlobalExceptionHandler.NOT_FOUND_MESSAGE`),
  whatever the method, key or body. A 401 would confirm there is something behind
  a path that is meant to look absent. Leaving it to the controller was not enough
  either: its 404 runs only after Spring has bound the request, so an empty body
  was a 400 and a wrong verb a 405 with `Allow` (reported by the super app team,
  2026-10-22; `PublicTestSurfaceOffDispatchTest`). The controller's check stays as
  the backstop, with the same words. On with a blank key → the filter is **inert**, and a boot WARN says
  `Public test surface is UNGATED`. On with a key → one opaque **401** for
  missing and wrong alike; which it was lives in
  `loyalty.public.test.rejected{reason}`, never in the body.
- **The blank case deliberately does NOT fail closed, and this was reversed
  once — do not "fix" it back.** It shipped fail-closed (503 + a
  HALF-PROVISIONED ERROR) on the reasoning that a blank key must never read as
  "no key required". That reasoning ignored who was already calling: merging the
  filter instantly broke a client that had never needed a key, on a cell that
  had been serving this surface openly for weeks (operator's call to reverse it,
  2026-09-17). The safety argument survives intact anyway, because the switch
  ABOVE it fails closed: `public-test.enabled` defaults to false and its whole
  documented meaning is "this cell serves an unauthenticated surface where the
  phone in the URL is the identity". Anyone who set it already accepted that. So
  a blank key returns the surface to its own documented baseline rather than
  weakening anything, and the gate engages the moment a key is provisioned.
- **Checked in `shouldNotFilter`, not in the body.** An ungated cell never
  enters the filter at all, so there is no refusal to reach by accident and no
  per-call counter measuring ordinary traffic.
- **`OPTIONS` is never gated.** A CORS preflight carries no custom headers by
  construction, so gating it 401s the preflight and the browser never sends the
  real request.
- **Config:** `LOYALTY_PUBLIC_TEST_API_KEY`, committed BLANK in
  `ticketing-system`'s `deploy/cells/cell.zw.env` (the cell-wide ConfigMap is
  shared by both ZW hosts — a value there would be a committed credential) and
  set per host in the gitignored `cell.zw.local.env`, where the Secret wins.
  Setting it is a tightening that requires the client to send the header in the
  same change; leaving it blank is the supported default.
- **Watch `reason=bad_key`** — from real traffic it means the app is still
  shipping a key we have rotated. There is no meter for the ungated state by
  design; "is this surface gated" is answered by the boot line, not a counter.

## Multi-currency — USD base, allowlist, bank-rate default + tenant override (V36)

The cell supports USD (BASE) + ZAR + ZWG. Points stay ONE currency-neutral
pool anchored to USD; any non-USD money amount crosses `ExchangeRateService`
exactly once (earn: local → USD → points; redeem: points → USD → local).

- **`SupportedCurrencies` is the allowlist** — configured set
  (`LOYALTY_SUPPORTED_CURRENCIES`, default `USD`) ∪ BASE ∪ the cell currency
  (`INNBUCKS_CURRENCY`). Every write entry point that accepts or defaults a
  currency (merchant create, QR issue, voucher issue, earn, redeem)
  resolves through it and FAILS CLOSED (`UNSUPPORTED_CURRENCY`) on anything
  outside — the currency analogue of `KNOWN_COUNTRIES`.
- **`exchange_rates` (V36) is append-only + effective-dated** (the
  `redemption_rates` model) with TWO scopes and this resolution precedence
  (mirrors the loyalty_rules global/merchant inheritance): **tenant override
  (`tenant_id` set) → platform ADMIN (`tenant_id` NULL) → platform FEED**.
  The "bank rate" (platform scope; feed job is a later phase) applies ONLY
  when nobody set one — a tenant-set rate overrides it for that tenant, and a
  platform-admin rate overrides the feed for everyone, regardless of recency.
  Pinned by `ExchangeRateResolutionPrecedenceTest`. USD is never stored
  (`FX_BASE_IMMUTABLE`); no seed — a supported currency with no in-force rate
  refuses with `NO_FX_RATE`, never silently prices at 1.0.
  `FxProvisioningCheck` logs a boot-time HALF-PROVISIONED error for a
  supported-but-rateless currency.
- **Going back to the bank rate is a TOMBSTONE, not a delete (V39).**
  `DELETE /loyalty/exchange-rates/override` appends a tenant-scoped row with
  `cleared = true` and `rate_per_usd = NULL`; resolution sees it as the latest
  in-force tenant row and falls through to the platform scope. Append-only,
  attributable and effective-dated, and the history still reads as the true
  sequence of decisions. **Do NOT "clear" by writing an override equal to
  today's bank rate** — that looks equivalent but re-freezes the tenant at a
  stale number the moment the bank rate next moves. Only the LATEST in-force
  tenant row is inspected, so an override set after a clear is live again.
  Clearing when nothing is in force is refused (`FX_NO_OVERRIDE`) so stray
  tombstones don't accumulate; platform scope can't be cleared at all
  (`FX_CANNOT_CLEAR_PLATFORM` — "no bank rate" is just `NO_FX_RATE`).
- **`setRate` sanity band** (`LOYALTY_FX_MAX_CHANGE_PERCENT`, default 25):
  a change beyond the band vs the in-force rate for the same scope needs
  `force=true` WITH a note (`FX_RATE_OUT_OF_BAND` / `FX_FORCE_NEEDS_NOTE`).
  Endpoints: `POST /loyalty/exchange-rates` (SUPER_ADMIN, platform),
  `POST /loyalty/exchange-rates/override` (tenant admins, X-Tenant header),
  `GET /loyalty/exchange-rates?currency=` (effective, staff-readable),
  `GET /loyalty/exchange-rates/history` (SUPER_ADMIN, all scopes).
- **Earn is USD-anchored and frozen (V37).** `TransactionService.post` converts
  the transacted amount to USD via `fx.toBaseWithRate(...)` and evaluates
  `RulesEngine` on the **base** amount — the engine is currency-blind by design
  and must only ever see BASE. The ledger keeps all three: `amount` +
  `currency` (what the customer transacted), `base_amount` (the USD value
  points were awarded on) and `fx_rate_id` (the `exchange_rates` row that
  justifies it). **Read `base_amount` back; never recompute it** — re-deriving
  at a newer rate restates history, which for ZWG means the same row is worth a
  different number of dollars every day. `fx_rate_id` is NULL for a USD
  transaction (identity, no rate row exists) and for pre-V37 rows; `base_amount`
  is NULL only for a pre-V37 non-USD row (V37 backfilled USD history) and must
  never be read as zero.
- **`loyalty_rules.points_per_unit` means points-per-USD** (V37), and
  `min_transaction_amount` is a **USD** floor. No data migration: every existing
  rule was authored against a USD-only cell, so the numbers already mean that.
- **Redeem is USD-anchored too.** `RedemptionService` takes an optional request
  `currency` (defaulting to the merchant's), converts a requested local
  `amount` to USD, applies the redemption rate **in USD**, then converts the
  resulting liability back for the receipt. The row freezes all of it:
  `amount` + `currency` (local value off the bill), `base_amount` (the USD
  liability the platform owes) and `fx_rate_id`.
- **The redemption rate is read at BASE regardless of transaction currency.**
  One USD-denominated rate is what keeps a point worth the same real value
  everywhere; deriving local figures through FX means there is no second,
  independently-drifting per-currency rate to arbitrage. A non-USD row in
  `redemption_rates` is therefore never consulted — don't add one expecting it
  to take effect.
- **Voucher liability freezes at ISSUE (V38).** `vouchers.base_value` +
  `fx_rate_id` pin the USD worth of an issued voucher at the rate in force
  *when it was issued*, because that is when the platform makes the promise.
  Revaluing the outstanding book at today's rate would swing the liability
  daily on FX alone, with nothing issued and nothing redeemed.
  **Since V45 every voucher is a money AMOUNT, so the conversion is
  unconditional at issue.** Legacy PERCENT/FREE_ITEM/COMBO rows keep a NULL
  `base_value` forever — a percentage run through a rate would have minted a
  confident, meaningless figure — which is why a liability report still must
  never read NULL as zero.
- **QR needs no FX code of its own.** A QR carries an amount + currency and
  `consume` hands both to `TransactionService.post`, so it converts at
  scan time through the earn path above — correct, since the earn happens
  when scanned, and QR TTLs are short.
- **Money aggregations sum `baseValue` / `base_amount`, never the local
  amount.** Summing a local money column across a scope that mixes currencies
  adds ZWG to USD and returns a plausible number that is money in no currency —
  a regression that keeps working silently, which is why
  `VoucherMoneySumUnitTest` pins the column choice. Both voucher money sums
  (`reportSummaryByStatus`, `sumRedeemedValueByMerchantId`) are USD; since V61
  the redeemed one sums the USES' `voucher_redemptions.base_amount`, so a
  part-spent voucher counts what was actually spent. **Every
  points aggregation is currency-neutral and correct as-is** — don't "fix"
  those. Report DTOs label their money figures as USD.
  Side effect worth knowing: PERCENT/FREE_ITEM/COMBO vouchers have a NULL
  `baseValue`, so SQL `SUM` drops them from money totals while `COUNT` still
  includes them. That is a correction — a "10% off" voucher used to contribute
  a literal `10` to a money total.
- The temporary `requireBaseFor` rollout guard is **gone** (both paths now
  convert); don't reintroduce it.
- **Ticketing reads InnBucks' official rate from here (TIC-180, 2026-12-16):**
  `GET /loyalty/internal/exchange-rates/{currency}` (`InternalExchangeRateController`,
  `X-Internal-Token`, edge-denied by `loyalty-internal-deny`). One rate for both
  products. It resolves the PLATFORM scope only (`currentRate(null, …)`:
  platform ADMIN, else FEED); **a tenant override never applies to ticketing**,
  so never pass a tenant id there. 200 plain map `{currency, ratePerUsd (scale 6,
  a JSON number), rateId, effectiveFrom, source}`; `USD` answers `ratePerUsd` 1,
  `source` `BASE`, no row; an unsupported currency or no rate in force is 404
  `{currency, error: "NO_FX_RATE"}` (the service's text is not passed on); a
  missing or wrong token is a bodyless 401. Deploy before ticketing's
  booking-service starts calling it. Pinned by `InternalExchangeRateControllerTest`
  and `InternalExchangeRateControllerSecurityTest`.

## Transactions carry the invoice that billed them (V33, IN-9)

`loyalty_transactions.invoice_id` back-references the invoice whose billing
period covered the row, so a points report can name the bill a row was counted
on instead of reconstructing it from date ranges.

- **Direction matters.** An invoice does NOT generate points — points generate
  the invoice. `InvoicingService` sums `loyalty_transactions` over the billing
  window to produce `invoices.points_issued` / `points_redeemed`. This column is
  traceability, not a funding link. (The ticket's phrasing, "the invoice used to
  generate the points", reads the causality backwards.)
- **The stamping predicate MUST stay character-identical to `sumPointsIssued` /
  `sumPointsRedeemed`** (merchant + `createdAt` in `[from, to)` + status POSTED).
  The rows stamped have to be exactly the rows summed, or a report would cite an
  invoice whose printed `pointsIssued` doesn't account for the row — worse than
  no link, because it looks authoritative. `stampInvoice` and both sums live
  next to each other in `LoyaltyTransactionRepository` for that reason.
- **Claim-once**: `stampInvoice` only touches rows where `invoice_id IS NULL`, so
  a later invoice never re-attributes rows an earlier one billed. This matters
  when periods overlap (a merchant switching DAILY → MONTHLY can have a day
  covered twice). First invoice to bill a row owns it.
- **NULL is a real answer, not missing data.** Invoice totals come from *voucher*
  fees, not points, and `InvoicingService` skips zero-total invoices entirely —
  so a period with points but no billable voucher activity produces no invoice at
  all, and its rows keep `invoice_id = NULL`. Reports must render that as "not
  invoiced" rather than implying a gap.
- Surfaced as `invoiceId` on `Dtos.TransactionResponse` and as an
  `invoiceNumber` column on `GET /loyalty/reports/transactions/export` (the CSV
  resolves ids → numbers in one batched lookup per page, cached across pages).

## Points do NOT expire (V31)

Points carried a 30-day per-lot expiry and released the unspent remainder to the
ledger as breakage. **They no longer expire at all.**

- "Never expires" is `point_lot.expires_at IS NULL`, not a far-future sentinel.
  NULL is the honest representation, and it makes every expiry query skip the row
  **for free** via SQL three-valued logic (`NULL <= now()` is UNKNOWN, never
  true). `findDueForExpiry`, `findWalletsWithDueLots`, `findWalletsWithLotsToWarn`
  and `findWarnableLots` therefore needed no change — **do not "fix" them by
  coalescing the NULL to a date**, that would resurrect expiry.
- **`findLiveForConsumption` DID need an explicit `IS NULL` branch.** `NULL >
  :now` is UNKNOWN, so without it every non-expiring lot silently drops out of the
  burn list and the customer's whole balance becomes unspendable (`INSUFFICIENT_FUNDS`
  on a positive balance). Its `ORDER BY` also leads with a `CASE` putting expiring
  lots first and never-expiring last — written out rather than relying on Postgres
  sorting NULLs last in ASC, which is a dialect detail. Consequence: burn order is
  *not* plain earned-order FIFO — a newer lot with a deadline is spent before an
  older one without, so the customer keeps the points that never lapse.
- **The mechanism is off, not deleted.** `loyalty.points.expiry-days`
  (`LOYALTY_POINTS_EXPIRY_DAYS`) defaults to **0**, and `WalletService` treats any
  non-positive value as "never expires". A positive value re-enables per-lot expiry
  for newly earned points; existing NULL lots stay non-expiring.
- **V31 also cleared the expiry on every lot with `remaining_amount > 0`** — not
  just future-dated ones, since a lot whose timestamp has passed but which the
  hourly sweep hasn't released is still counted in the wallet balance. Lots at
  `remaining_amount = 0` are left alone: they're history (spent, or already
  released as breakage with a matching ledger entry), and reversing past breakage
  means crediting balances back, which needs its own ledger entries rather than a
  silent UPDATE.
- **Vouchers are unaffected** — `loyalty.voucher.default-validity-days` is still
  365 and the voucher expiry sweep/warning still runs. Only *points* stopped
  expiring.

## Voucher fees are InnBucks' to set (V67, owner decision 2026-11-12)

**A fee is what a merchant pays InnBucks for its vouchers, so InnBucks sets it,
never the merchant.** Before V67 the fee lived on the merchant record and on
`loyalty_rules`, both of which a merchant admin writes, so a merchant could set
its own fees to zero.

- **Who:** holders of `loyalty-fees:manage` (PLATFORM scope in user-service's
  `PermissionCatalog`, NOT wildcard-reserved, so a finance role that is not
  SUPER_ADMIN can hold it) and SUPER_ADMIN (role accepted too, so either repo
  deploys first). `FeesPermissions` holds the code, character-identical to the
  catalog. No built-in role is granted it.
- **Where:** `fee_schedules` (V67), written only through `/loyalty/fees/**`
  (`FeeController`, `PlatformFeeSchedules`): `PUT`/`DELETE
  /tenants/{tenantId}` (the tenant's default, every merchant under it) and
  `PUT`/`DELETE /merchants/{merchantId}` (that merchant's own). Both sides,
  issue and redeem, always together. `GET` of either returns the current
  schedule, where each side comes from (`feeIssuedSource`), and up to 50 rows of
  history. The merchant GET also admits a MERCHANT_ADMIN / SHOP_ADMIN for a
  merchant `MerchantAuthz.requireCallerMayReadMerchant` lets it read; they never
  see `setBy` (which staff member set it). Both GETs admit
  `loyalty-reports:read`. No `X-Tenant-Id`: platform staff span tenants.
- **Append-only by shape and by trigger.** `@Immutable` entity, a repository with
  save and reads only, and `trg_fee_schedules_append_only` refusing UPDATE and
  DELETE. A change is a new row; `DELETE` appends a tombstone (`cleared`, every
  fee column NULL, `chk_fee_schedule_shape`) and the scope falls through to the
  next level. Withdrawing what was never set is `409 NO_FEE_SCHEDULE`. A
  percentage above 100 is `400 FEE_PERCENT_TOO_HIGH`; the usual `FeeModel` rules
  apply. Zero is allowed: it is InnBucks choosing no fee.
- **Precedence (`EffectiveFees.resolve(m, rules, book, now)`):** the merchant's
  live schedule → the tenant's live default → the legacy levels exactly as
  before (merchant rule → merchant record if not FIXED 0/0 → global rule →
  none). A schedule sets BOTH sides, so a merchant cannot keep one side of a fee
  InnBucks replaced. A database with no `fee_schedules` rows prices every voucher
  exactly as before V67.
- **One read per batch.** Every pricing caller (the invoice run, single invoice
  generate, the dashboard and merchant-360 estimates, the zero-fee audit) loads a
  `PlatformFeeBook` through `PlatformFeeBookSource.forTenants` (one `DISTINCT ON`
  query) and resolves in memory, so `ReportingAndInvoicingQueryCountIT` counts
  stay flat. The source is setter-injected and defaults to `NONE` (the empty
  book), so a service built by hand in a unit test prices the legacy way.
  Fees are resolved at invoicing time, as they always were.
- **Every other fee writer refuses a caller without the authority:**
  `403 FEES_PLATFORM_ONLY`, checked before the fee is validated.
  - `POST /loyalty/merchants`: a fee other than FIXED 0/0 on the record,
    `waiveFees: true`, or any fee type on `loyaltyOverride`. FIXED 0/0 on the
    record is the onboarding default ("not configured"), so a form that always
    sends it keeps working.
  - `POST /loyalty/rules`: any fee type, FIXED 0 included (on a rule it is an
    explicit zero that beats the standard). Checked after the rule scope
    (`GLOBAL_RULE_ROLE` / `NOT_MERCHANT_OWNER` first).
  - The merchant admin keeps the earn rate, the floor and voucher validity.
- **Existing merchant and rule fees are left alone**: they keep pricing until
  InnBucks sets a schedule over them. Nothing was migrated.
- Pinned by `EffectiveFeesTest`, `PlatformFeeBookTest`,
  `PlatformFeeSchedulesTest`, `FeesPermissionsTest`, the `feeAuthority_*` cases
  in `MerchantServiceTest` and `FeeSchedulesPostgresIT` (constraints, trigger,
  the latest-row query, the endpoints through real JWTs, the refusals, and an
  invoice priced from a schedule).

## Invoices are generated and settled by InnBucks, and bill no day twice (V77, FC-80, 2026-12-08)

**An invoice is what a merchant owes InnBucks for its vouchers, so only InnBucks
generates one or marks one paid: SUPER_ADMIN or `loyalty-fees:manage`, the
same authority that sets the fees (V67, `FeesPermissions.HAS_MANAGE`).** Found
in a security review, 2026-12-08; all four findings checked against the code.

- **What was wrong:**
  - `POST /loyalty/invoices/{id}/pay` admitted the merchant's own
    MERCHANT_ADMIN / SHOP_ADMIN (`MerchantAuthz` only checked it was their
    merchant), so a merchant could mark its own invoice PAID without paying.
  - `POST /loyalty/invoices/generate` admitted them too and took any period,
    the current one included. The nightly run counted a period with an invoice
    as billed, so an invoice for the month so far meant the rest of the month
    was never billed.
  - Nothing in the database stopped two invoices for one merchant and period,
    so two writers that both passed the "already invoiced" check both billed.
  - The run only ever looked at the period that had just closed: a DAILY day or
    WEEKLY week whose night failed was never billed. WEEKLY was worse: its
    arithmetic gave an end before the start on six days of seven (an empty
    window), so weekly merchants were billed only by the Sunday run, for the
    week that had ended seven days earlier. And "already invoiced" was the
    EXACT period, so a merchant switched from DAILY to MONTHLY was billed its
    whole month again on top of the days already billed.
- **Who:** `generate` and `pay` are `@PreAuthorize(FeesPermissions.HAS_MANAGE)`,
  plus a service backstop (`InvoicingService.requireBillingAuthority`, `403
  INVOICE_PLATFORM_ONLY`, reachable only past the annotation). A merchant
  refused at the endpoint gets the generic `403 "403 FORBIDDEN"` "You don't have
  permission to do that.". The merchant keeps `GET /merchant/{merchantId}`
  exactly as before. Both writes still need `X-Tenant-Id`;
  `TenantContext.requireTenantIdForBilling` lets fee authority stand in for
  membership (finance staff are members of no tenant, as on `/loyalty/fees/**`)
  and runs the ordinary check for anyone else; the merchant (`MerchantService.
  requireMerchant`) and the invoice are still checked against the tenant
  (`403 CROSS_TENANT`). Never call it from a path that admits anyone else.
- **A manual generate bills only a period that is over and no day twice**
  (`InvoicingService.generateClosedPeriod`, the controller's only path):
  `periodEnd` must be before today in UTC (billing windows are UTC days), else
  `400 INVOICE_PERIOD_NOT_ENDED` "This billing period ends on <end> and has not
  ended yet. Invoice it from <end+1>."; `periodStart` after `periodEnd` is `400
  INVOICE_PERIOD_INVALID`; the exact period again is `409 INVOICE_EXISTS`; a
  period sharing any day with another of the merchant's invoices is `409
  INVOICE_PERIOD_OVERLAPS` naming that invoice. `generate()` itself stays the
  unchecked primitive the ITs call.
- **One invoice per merchant and period, in the database** (V77,
  `uq_invoices_merchant_period`). `persist` writes with `saveAndFlush` and turns
  that index's violation (recognised by NAME, `isDuplicatePeriod`) into `409
  INVOICE_EXISTS`; the nightly run treats it as already billed, not a failure
  (`loyalty.invoice.run.failed` stays flat). Any other constraint is rethrown.
  **V77 refuses to run over existing duplicates and deletes nothing**; its
  comment carries the query that lists them. Which of two invoices is real (and
  whether one was paid) is an operator's decision.
- **The run walks back over closed periods it missed**
  (`periodsToConsider`): the period that closed most recently, always, as
  before; then each earlier period of the merchant's cycle whose last day is on
  or after the floor = the latest of `today - loyalty.invoice.catch-up-days`
  (`LOYALTY_INVOICE_CATCH_UP_DAYS`, default 35: a missed month is still retried
  for the whole next month, as before), `loyalty.invoice.catch-up-from`
  (`LOYALTY_INVOICE_CATCH_UP_FROM`, default `2026-12-08`, the day this shipped,
  so it reaches no history the old run had already decided; blank = no floor)
  and the merchant's creation day. A bad value fails the boot.
  - **Why the date floor:** fees are resolved at invoicing time and a
    zero-total period writes no invoice, so a day priced at zero then and
    walked back to after InnBucks set a fee would be billed at today's fee. The
    old run already did that for MONTHLY within a month; the floor stops the
    walk-back doing it to history on deploy.
  - **Never a day twice:** a candidate overlapping any invoice of the merchant
    is billed only from the day after the latest overlapping invoice
    (`unbilledPart`), or not at all when one reaches its last day. Days before
    an overlapping invoice that no invoice covers stay unbilled (an operator
    can generate them).
  - WEEKLY is now the last full Monday-to-Sunday week on every day
    (`previousPeriodEnd`); on a Sunday it is the week the old code billed, so
    no week is billed twice.
  - Shape unchanged: one read-only pre-load (one query for the invoices that
    could cover the windows, then two per distinct window), each invoice its own
    `REQUIRES_NEW` write that re-checks overlap (`findOverlapping`), ShedLock
    `invoiceGeneration` unchanged. `ReportingAndInvoicingQueryCountIT` stays
    flat in merchants.
- **Foundry portal:** it calls neither endpoint as a merchant (its "mark paid"
  button shows for SUPER_ADMIN only, and it never calls generate). A finance
  role holding `loyalty-fees:manage` can now settle invoices but the portal
  does not show it the button yet.
- **Deploy:** loyalty-service alone. Before rolling out, run V77's duplicate
  query on the cell: any row fails the migration and the rollout (the old pod
  keeps serving). Rollback is a clean `set image`: the old image ignores the
  index (a second invoice for one period is then refused by it as a generic 409)
  and reopens the merchant-side writes.
- Pinned by `InvoiceControllerSecurityTest` (real chain: merchant and shop admin
  refused on both writes and still reading, SUPER_ADMIN and a finance role
  without membership settle, CROSS_TENANT, the not-ended 400, the 409s),
  `InvoiceGenerateAndPayAuthorityTest`, `InvoicingWalkBackTest`,
  `InvoicingServicePeriodTest` (weekly), `InvoicingRunIsolationTest` and
  `InvoiceUniquePeriodIT` (the index, a forced race, manual then nightly, V77's
  duplicate refusal).

## Rules are the tenant STANDARD — earning floor + voucher fees (V29)

> **Fees on rules are InnBucks-only since V67** (section above): what follows
> about who writes a rule holds for the earn rate, the floor and validity; a fee
> on a rule needs `loyalty-fees:manage`, and InnBucks' schedules beat it.

`loyalty_rules` carries the commercial config, with the same two-tier
inheritance the earn rate has always used (global rule = tenant template,
merchant rule = override, `LoyaltyRuleRepository.findApplicable` returns
merchant-specific first):

- **`min_transaction_amount`** — the earning floor. A transaction strictly
  below it completes normally but earns **ZERO** points. `RulesEngine` reads
  the chosen rule's floor and falls back to the first time-valid GLOBAL rule's
  floor when the merchant rule leaves it null, so a merchant inherits the
  standard without restating it. The floored evaluation still carries the
  `ruleId` + pocket so the ledger records *why* nothing was earned.
- **`fee_issued_*` / `fee_redeemed_*`** — the per-voucher fees the merchant is
  billed, same shapes as the merchant-record columns (percentage is
  whole-number, 2.5 = 2.5%). Resolution lives in **one** place,
  `EffectiveFees.resolve`, and each side resolves independently:
  **merchant rule → merchant record (only when explicitly configured, i.e.
  anything other than the onboarding default FIXED 0/0) → global rule → no
  fee**. **A zero fee is allowed on either side, FIXED 0 or PERCENTAGE 0
  (owner decision, 2026-10-20)**, on a merchant rule, a global rule or the
  merchant record. The console warns the merchant before saving one; the
  backend refuses nothing. This reverses the earlier `RULE_ZERO_ISSUE_FEE` /
  `MERCHANT_ZERO_ISSUE_FEE` / `FEE_PERCENT_ZERO` refusals; don't put them back.

> [!IMPORTANT]
> **The tenant is the BRAND, and its merchant admin runs every merchant under it
> (owner decision, 2026-10-08).** Example: tenant **Simbisa**, merchants **Chicken
> Inn** and **Pizza Inn**, run by the MERCHANT_ADMIN (an OWNER or ADMIN of the one
> business behind the brand; one business per tenant). So that merchant admin
> writes the brand's standard: the global rule (`merchantId` omitted), its
> deactivation, and global campaigns. Every merchant under the brand inherits it,
> and each can still carry its own override. That is
> `RuleAdminService.TENANT_STANDARD_WRITERS`. Since V67 that standard is the earn
> rate, floor and validity only: fees are InnBucks' (`403 FEES_PLATFORM_ONLY`). A
> SHOP_ADMIN is not the tenant and is refused (`403 GLOBAL_RULE_ROLE`).
> Merchant-scoped writes are unchanged: confined to merchants the caller
> administers through `MerchantAuthz`. Which tenant the caller writes is bounded
> by `TenantContext`'s membership check on `X-Tenant-Id`.
>
> **Don't take this away from the merchant admin again.** PR #72 (2026-09-01)
> did, as part of an audit fix: it reserved the standard to
> TENANT_ADMIN / PLATFORM_ADMIN / SUPER_ADMIN, which was a policy decision nobody
> asked for. Nothing in the fleet mints TENANT_ADMIN or PLATFORM_ADMIN, so only
> SUPER_ADMIN could set a standard, and merchant admins hit `GLOBAL_RULE_ROLE`
> on the console's Tenant Standard page. The rule rests on one business per
> tenant: if a tenant ever holds a second business, its admin could change the
> shared standard for both (fees excepted since V67). Raise that with the owner before it
> happens; don't re-restrict silently.

Every fee call-site goes through `EffectiveFees` (invoicing and both reporting
estimates) so the previewed figure and the eventual bill can't drift —
`MerchantFeeCalculator` still owns the arithmetic but must not be called
directly with a `Merchant` for new billing code. Fee lookups ride the
**PURCHASE** applicable-rule list; when a report already holds every tenant
rule, use `EffectiveFees.applicable(...)` (the in-memory twin of the repository
query) rather than re-querying per merchant.

All V29 columns are nullable — null means "not configured at this level,
inherit" — so existing rows keep their pre-V29 behaviour. `Dtos.RuleRequest`
keeps a back-compat 8-arg constructor for callers built against the old shape.

**Zero-fee merchants are allowed (2026-10-20; V30's refusal is gone).**
`POST /loyalty/merchants` no longer refuses a merchant whose effective issue
fee is zero. `waiveFees: true` + `waiveFeesReason` (`merchants.fee_waived`)
stays as an optional record that a merchant is free on purpose (InnBucks only
since V67), and
`GET /loyalty/merchants/fee-audit` still lists every merchant issuing for free,
waived or not, so an accidental zero stays visible.

**Onboarding shortcut:** `POST /loyalty/merchants` takes an optional
`loyaltyOverride` block (earn rate, floor, validity, and, for InnBucks only,
both fee schedules) and creates the
merchant's own rule in the same transaction, so an operator never onboards a
merchant and then forgets to POST its rule. The override lands in
`loyalty_rules` — NOT on new merchant columns — so there stays one home for rule
config and the existing merchant-beats-global precedence applies unchanged.
`MerchantService` injects `LoyaltyRuleRepository` (not `RuleAdminService`, which
already depends on `MerchantService` — that edge back would be a bean cycle) and
shares the mapping/validation through the static `RuleAdminService.build`. Add
new rule fields there, not in a second mapper.

## Vouchers are TEMPLATE-LESS, amount-only, two types (V45)

**Owner decision (2026-09-17): voucher templates are retired.** A voucher is
issued directly — `POST /loyalty/vouchers/issue` / `/issue-bulk` carry the
type, the money value and the currency; there is no template between the
operator and the voucher. The `voucher_templates` table is dormant history
(same call as `event_outbox`), kept mapped ONLY as a read model so pre-V45
vouchers can resolve a template name in reports. **Do not add a template write
path back.**

- **Value types are GONE.** `VoucherTemplate.ValueType` (PERCENT / FREE_ITEM /
  COMBO) no longer exists on the issue path: a voucher's `value` is always a
  money AMOUNT in an explicit `currency`. This is also what makes the
  per-voucher fee arithmetic sound — `EffectiveFees.faceValue` multiplies
  money now, never a percentage masquerading as one. `vouchers.value_type`
  stays as an unmapped legacy column.
- **One voucher type is issuable: `SINGLE_USE`.** CAMPAIGN / REFERRAL /
  CORPORATE went in V45 — distribution labels, not redemption semantics — and
  **`MULTI_USE` was retired after it** (owner decision, 2026-09-18). See the
  section below; `usageLimit` is retired with it and anything but 1 is refused.
- **Expiry is commercial config on `loyalty_rules.voucher_validity_days`**,
  with the same two-tier inheritance as the floor and the fees: merchant rule
  → tenant's global rule → the platform default
  (`loyalty.voucher.default-validity-days`, 365). Resolution lives in
  `EffectiveFees.resolveVoucherValidityDays` — one home, same time-valid +
  merchant-first filters as the fee sides. Resolved per ISSUE, so a rule
  change applies to the next voucher, never retroactively. There is no
  per-issue validity override, except a partner generate's `validityDays`
  (V65, see "Partner vouchers").
- **Currency is per issue, allowlist-validated, fail closed.** Absent inherits
  the merchant's currency; anything outside `SupportedCurrencies` refuses
  (`UNSUPPORTED_CURRENCY`), and a supported non-USD currency with no in-force
  exchange rate refuses (`NO_FX_RATE`) — the ZW cell ships
  `LOYALTY_SUPPORTED_CURRENCIES=USD,ZAR,ZWG`, but **supported is not rated**:
  post a rate before issuing in ZAR/ZWG or the issue fails closed.
  `base_value` conversion is now unconditional (every voucher is money).
- **Issue is object-level authorized now, and that is a tightening.** The
  template check was tenant-scoped only, so a MERCHANT_ADMIN could issue from
  a sibling merchant's template. Issue resolves the merchant via
  `CallerDetails.resolveMerchantId` and runs
  `MerchantAuthz.requireCallerAdministersMerchant` (SUPER_ADMIN exempt,
  SHOP_ADMIN pinned by the JWT claim).
- **The signature payload is back-compat by construction.**
  `VoucherService.signPayload` signs `tenant:templateId:code` when the stored
  row has a template id (every pre-V45 voucher) and `tenant:-:code` when it
  does not, and verify/rotate sites always recompute from the STORED row — so
  legacy vouchers keep verifying with no re-signing pass.
  `VoucherSignatureTamperingTest.legacyTemplateSignedVoucherStillVerifies`
  pins it; do not "simplify" the payload to drop the stored template id.
- **Response shapes changed**: `VoucherResponse` lost `templateId`/`valueType`
  and gained `voucherType`; `RedemptionResponse` lost `valueType`; the voucher
  report/CSV column `valueType` became `voucherType`. `MerchantRuleOverride`
  and `RuleRequest` gained `voucherValidityDays` (back-compat constructors for
  the old arities exist on both).
- **Sender identity (V46): a voucher knows who it is FROM, and both parties are
  messaged.** `IssueVoucherRequest` gained optional `senderName` + `senderPhone`
  (back-compat constructor for the pre-V46 arity); both are stamped on
  `vouchers.sender_name` / `sender_phone` and surface on `VoucherResponse`.
  These are PRESENTATION facts, distinct from the `issuer_*` audit columns
  (always from the JWT, never the body) — a staff member issuing on a
  customer's behalf makes the two differ legitimately. **`senderPhone` is the
  request's or nobody's — it is NEVER taken from the caller's token.** It used
  to fall back to the issuing caller's JWT phone, on the reasoning that a
  customer gifting from the app should not have to restate their number. **That
  caller cannot exist**: `/issue`, `/issue-bulk` and `/vouchers/purchase` are
  all `MERCHANT_ADMIN`/`SHOP_ADMIN`/`SUPER_ADMIN` only, so the fallback resolved
  to a STAFF phone every single time. The real flow is a customer at a till —
  the cashier types the customer's number as the sender and the recipient's as
  the assignee — and the fallback sent the sender's confirmation, **voucher code
  included**, to the cashier's own handset for a gift between two other people.
  On the purchase-order path it was worse than a disclosure: `payerPhone` falls
  back to `senderPhone`, so an order created without an explicit sender aimed
  the **EcoCash PIN prompt at the cashier**, asking a staff member to pay for a
  customer's voucher. Bulk stock stays sender-less as before (a per-voucher
  sender copy would message one phone `quantity` times). Pinned by
  `VoucherSenderIdentityTest.senderPhone_isNeverTakenFromTheIssuingStaffMembersToken`
  + `theTillFlow_*` on both paths. A named sender turns the
  recipient's message into "Tawanda Mpofu sent you an InnBucks voucher …", and
  `NotificationGateway.deliverSenderCopy` sends the sender their own
  WhatsApp-first/SMS-fallback confirmation (recipient name + number + the
  code — no new disclosure at issue: the issuer already holds the code in the
  API response). **Issue-path ONLY, never transfer** — transfer rotates the
  code away from the sender by design, and a sender copy there would hand the
  rotation right back; transfer keeps its code-less `notifyVoucherSent`.
  **A sender equal to the recipient is a voucher issued to YOURSELF, and is
  accepted** (owner decision 2026-09-30, reversing the 2026-09-29 `400
  SENDER_IS_RECIPIENT`: "if I issue to myself my name should appear twice").
  The refusal existed only because the message read "Hi Tawanda, Tawanda Mpofu
  sent you a voucher", so the fix is in the words: `VoucherService.isSelfIssued`
  (digits compared) makes the recipient's message "your InnBucks voucher is
  ready", and `finishIssue` sends ONE message, not a sender copy to the same
  phone. **The sender phone is stored canonical E.164** when it parses
  (`canonicalSenderPhone`; as typed when it does not — a sender number is never
  refused), so a report shows one spelling and the self check is a plain
  comparison. Rows written before this keep the spelling they were typed in.
  Every voucher message also **names the merchant**
  ("…a voucher for Pizza Inn… Show this code at any Pizza Inn checkout"), since
  redemption is merchant-wide and refused anywhere else; a failed name lookup
  costs the name, never the message. Pinned by `VoucherSenderIdentityTest` +
  the sender and merchant cases in `NotificationGatewayTest`.

### Bulk issue is capped, and its lookups do not grow with the quantity

`POST /loyalty/vouchers/issue-bulk` creates at most
`loyalty.voucher.bulk-max-quantity` vouchers per request
(`LOYALTY_VOUCHER_BULK_MAX_QUANTITY`, default 1000; non-positive means the
default, so the cap cannot be switched off). More is **400
`BULK_QUANTITY_TOO_LARGE`**, whose message names the limit; the client splits
the batch. It is checked in the service because a `@Max` cannot read config.

- **Why.** `quantity` was only `@Min(1)`, and every voucher ran its own
  `findByCode`, rule lookup and FX lookup. Each query auto-flushed and
  dirty-checked every voucher created so far in the transaction, so the work
  grew with the square of the quantity and one request could tie up a pod.
- **Now** the currency, frozen FX rate and expiry are resolved ONCE per batch
  (`IssueTerms`), codes are allocated in one `findExistingCodes(IN …)` query
  (only colliding codes are regenerated and rechecked, 8 rounds then fail), and
  the vouchers are then only persisted, so the inserts go out in JDBC batches.
  The UNIQUE constraint on `vouchers.code` is still the final backstop.
- Every other bulk rule is unchanged: no holder, no sender, no delivery,
  signed per code, fees/FX/expiry as for `/issue`. A new per-voucher query in
  this loop brings the quadratic cost back. Pinned by `BulkVoucherIssueTest`
  and `BulkVoucherIssueIT` (Hibernate statistics: the query count for 400
  vouchers equals the count for 5).

### The voucher list row carries all three people — including the cashier

**Owner decision (2026-09-18): one `VoucherResponse` shape on every surface, the
issuing staff member's identity included, because this cell is staging.** There
is deliberately NO per-audience redaction of the PEOPLE on it, so `GET
/loyalty/vouchers`, the customer wallet views and the unauthenticated
`/loyalty/public/**` endpoints all serve the same record. The CODE is the
exception, decided per caller since FC-79 (another merchant's, a partner
voucher's with `codeLast4` for its own merchant's staff only, a purchase sent
to the phone or transferred, to shop staff): see "Another merchant's voucher
code is never shown".

- **Three distinct people can appear on one voucher and the console must not
  conflate them.** The **assignee** holds it (`assignedUserId` / `assigneePhone`
  / `assigneeName`), the **sender** gifted it (`senderName` / `senderPhone` —
  V46 presentation facts taken from the request body, never a JWT), and the
  **issuer** keyed it in (`issuerUserId` / `issuerPhone` / `issuerEmail` — from
  the caller's JWT, audit). The real till flow makes all three different people:
  a cashier issuing a gift from Tawanda to Sedrick is only ever the issuer. PR
  #129 removed the write-path fallback that made the cashier the *sender*;
  `VoucherResponseMappingTest.theSenderAndTheIssuerAreNeverTheSameField` keeps
  the read path from re-merging them.
- **Why serving issuer PII publicly is acceptable HERE and nowhere else.** The
  public surface already returns the redeemable **code** for any phone anyone
  names, so a staff phone number is not what makes it unsafe; the control that
  matters remains `loyalty.public-test.enabled=false` on production. If that
  surface is ever promoted toward production, split the shape THEN — the
  single mapper `VoucherService.toResponse` is the one place to do it.
- **`issuedAt` was always a full instant.** A console rendering "17 Sept 2026"
  is discarding the time we already send; that is a client display fix, not a
  backend gap. Pinned by `issuedAtCarriesTheTimeOfDay_notJustTheDate`.
- **The mapping test is exhaustive on purpose.** The record is 28 positional
  components with long runs of adjacent same-typed ones (three UUIDs, four
  Strings, six Instants). Swapping neighbours compiles cleanly and no compiler
  can catch it — the symptom is the issuer's phone appearing in the sender
  column. Every component therefore gets a DISTINCT fixture value and its own
  assertion; a shared value would let exactly that swap pass. `withoutCode()`
  (formerly `redactCode`) moved onto the record for the same reason: it rebuilds
  positionally, so it belongs beside the component list it mirrors.
- **The CSV export's header is now tied to `VoucherDetail` by a test.** Its
  Swagger has always claimed "same columns as VoucherDetail" while the header
  was a hand-written string in another file — and that drift happened on this
  very change. `VoucherCsvHeaderTest` compares by SET (not order) because new
  columns are **appended** after `redemptionCount` so a positional parser of the
  old export keeps working; `redemptions` is the one allowed omission.

### Delivery is WhatsApp-then-SMS, always — `deliveryChannel` never routed anything

**Owner decision (2026-09-18): the channel selector goes.** `NotificationGateway.deliver`
has always done WhatsApp first, SMS fallback, and read `deliveryChannel` ONLY to
decide whether to send at all. Every non-`NONE` value took the identical path, so
a voucher issued "by EMAIL" was sent a WhatsApp, "by PUSH" was sent a WhatsApp,
and "by SMS" was sent a WhatsApp and reached SMS only if WhatsApp threw. The enum
advertised five transports the service cannot perform, and the console rendered
them as a choice. `NotificationGatewayTest` had shown this for as long as it has
existed: its fallback case passes `SMS` and asserts WhatsApp was tried.

- **The load-bearing change is that an ABSENT channel now DELIVERS.** It used to
  suppress, which made "the field was not sent" mean "never contact this
  customer" — so a client dropping an inert field would have silently stopped
  delivering every voucher it issued: issued fine, code in the API response,
  nothing reaching the holder. **This must deploy BEFORE any client stops
  sending the field.** Pinned by
  `NotificationGatewayTest.noChannelAtAll_STILL_DELIVERS` and
  `VoucherIssuedStatusTest.issuingWithNO_CHANNEL_deliversAndStampsTheAttempt`.
- **`NONE` still suppresses and is now the only value that does anything.** It
  is what bulk stock and POS printing use. Note bulk does not rely on it —
  `issueBulk` has no assignee, and the gateway returns early on a blank phone —
  which is why `bulkStock_withNoChannelAtAll_isStillUndispatched` proves the
  quiet comes from the missing phone rather than the channel.
- **Every constant stays on the enum.** `delivery_channel` is
  `@Enumerated(EnumType.STRING)` and historical rows hold all six; deleting one
  throws per row at query execution with no compile, boot or CI signal — the
  same rule that keeps `VoucherType.MULTI_USE` after V49. They are accepted and
  ignored, not a menu. The request `@Schema`s now advertise `NONE` alone.
- **`deliveredAt` got stricter in the same change, and this is a fix not a
  side effect.** It was stamped whenever a channel was set, including for a
  voucher with NO reachable phone — where the gateway returns early logging
  *"still issued"* while the column asserted a dispatch. That is precisely the
  lie V48 retired the DELIVERED *status* for, surviving one field over. It now
  stamps only when a send is genuinely attempted: not `NONE`, and a holder phone
  present.

## Vouchers issued to a list of named people (V73, FC-64, owner's go 2026-12-08)

**`POST /loyalty/vouchers/lists` (multipart: a CSV `file` with columns `phone`,
`amount`, optional `name`, plus `reference`, `merchantId`, `currency`,
`senderName`, `senderPhone`) issues one voucher per line, assigned to that
line's phone and name, and queues each voucher's message.** `GET
/loyalty/vouchers/lists/template` is the layout, `GET .../lists/{listId}` the
list with every line's voucher id and message state (`QUEUED` / `SENT` with
the channel / `FAILED` with a code and reason), `POST .../{listId}/resend`
queues the failed messages again. Same roles as `/issue` (MERCHANT_ADMIN,
SHOP_ADMIN, SUPER_ADMIN; never a cashier or a customer). `VoucherListService`,
`VoucherListCsv`, `VoucherListDeliveryJob`, `VoucherListController`. No gateway
change: `/loyalty/**` already routes here.

- **Same issue rules as `/issue`, resolved once per list.**
  `VoucherService.prepareListTerms` runs the merchant's object-level authz, the
  escrow refusal, the currency allowlist (`UNSUPPORTED_CURRENCY`) and the FX
  rate in force (`NO_FX_RATE`, through ONE `ExchangeRateService.toBaseConverter`
  read), the expiry from rules and the redeem scope (V72), BEFORE the file is
  read. `VoucherService.issueForList` then builds every voucher through the same
  `buildVoucher` as `/issue` (signed per code, USD worth frozen at that one
  rate, issuer stamped from the JWT, sender from the list), codes allocated in
  one query. Fees need nothing: they are priced at invoicing from the vouchers,
  as for every voucher.
- **All or nothing.** Every line is validated first (`VoucherListCsv`): phone
  valid for the cell and stored canonical E.164, amount above 0 with at most 2
  decimals (no sign, no thousands separator) and fitting `NUMERIC(19,4)`, name
  at most 40 characters with no line break, invisible character or link (FC-82),
  each phone once (the duplicate names EVERY line it is on). Any bad line is one `400
  LIST_INVALID` with `data.errors` = `[{line, field, message}]` and
  `data.lineCount`, and nothing is created: no voucher, no holder, no list.
  File-level refusals have their own codes (`LIST_FILE_REQUIRED`,
  `LIST_FILE_UNREADABLE` for non-UTF-8 or an unclosed quote,
  `LIST_HEADER_INVALID`, `LIST_EMPTY`, `LIST_TOO_MANY_ROWS`). Line numbers are
  PHYSICAL lines (header = 1, blank lines and quoted breaks counted), unlike the
  shop-upload parser. An unknown column is refused, not ignored, so a misspelt
  `nmae` never drops every name silently; a blank header cell (a spreadsheet's
  trailing column) is ignored only while every value under it is blank, else
  the line is refused. A quote opens a quoted value only at the START of a
  field: `5" pizza` is a value, and cannot swallow the lines after it.
- **The row cap** is `loyalty.voucher.list-max-rows`
  (`LOYALTY_VOUCHER_LIST_MAX_ROWS`), **default 200 until the WhatsApp gateway
  team confirms our 24-hour message limit** (owner, 2026-12-08), hard maximum
  1000 whatever it says (`VoucherListService.HARD_MAX_ROWS`, boot WARN above
  it), non-positive = 200.
- **The reference is the idempotency key**: `(tenant, merchant, reference)` is
  UNIQUE (`uq_voucher_lists_reference`). After the authz and BEFORE the sender,
  the terms or the file, `lockReference` (a transaction-scoped advisory lock) serialises two
  uploads of one reference, and a reference already used RETURNS that first list
  (`200`, `replayed: true`), issuing nothing whatever the second file holds. A
  refused list stores nothing, so its reference stays free for the corrected
  file. **The file is read only after all of that**: the controller hands the
  multipart part to the service unread (`VoucherListService.Upload`), so an
  unauthorised caller, a replay or a refused currency never has its bytes read.
- **The sender phone is checked before anything is read or written**: at most
  32 characters (`sender_phone VARCHAR(32)` on every voucher), on one line, else
  `400 LIST_SENDER_PHONE_INVALID`. Unchecked, a longer one failed at the flush
  as the 409 "the original may already have succeeded" for a list that issued
  nothing. Like `/issue`, a sender phone that is not a valid number is stored
  as typed, never refused. Never "fix" a race by catching the unique violation: it aborts the
  Postgres transaction.
- **Holders are found or created in a batch**
  (`UserService.findOrCreatePendingAll`): existing projections, registered
  phones and MAIN wallets are each one `IN` query; a new phone takes
  `lockPhoneForCreate` in phone order (the concurrent-create rule), then one
  re-read, then inserts. So the statements that grow with the list are the
  inserts and one create lock per NEW phone. `VoucherListPostgresIT` pins that a
  list of 40 known people runs the same number of queries as a list of 5.
- **List vouchers are not bulk stock.** They carry no `batch_id` and no new
  column, so the voucher report's `bulk` filter keeps meaning `/issue-bulk`
  only; the list's lines point at the vouchers (`voucher_list_rows.voucher_id`,
  unique). `/issue` and `/issue-bulk` are unchanged.
- **No sender copy** (one sender on every line would be messaged once per
  line, the bulk-issue reason); the sender still names the gift in each
  holder's message. A line whose phone equals the sender's reads "your voucher
  is ready", as `/issue` does for a self-issued voucher.
- **Delivery is a database queue, never the drop-and-count pool.**
  `VoucherListDeliveryJob` (`@SchedulerLock voucherListDelivery`, every
  `fixed-delay` 15s, at most `batch-size` 20 lines a tick, stops starting sends
  after `run-budget` 2m) claims each due line with ONE conditional UPDATE that
  counts the attempt and LEASES it (`lease` 5m), reads the voucher, sends with
  NO transaction open through `NotificationGateway.sendNow` (WhatsApp, then
  SMS; synchronous, the outcome returned instead of logged and dropped), and
  records the outcome in another short transaction: SENT with the channel, or
  QUEUED again after `first-retry` 1m doubling to `max-retry` 30m with the
  last error on the line, until `max-attempts` 5, then FAILED
  `DELIVERY_FAILED`. Every state change is a conditional UPDATE on the line's
  current status, so a resend and the sender never overwrite each other.
  - **Only the send is a send failure.** A message that went out but whose
    SENT could not be recorded never reaches the failure path (which would send
    the code again on every attempt left): it is logged at ERROR, counted on
    `loyalty.voucher_list.delivery.errors{kind=record_sent}`, and the lease
    decides (sent once more after it, the at-least-once case below).
  - **One bad line never blocks the queue.** A line whose handling throws is
    caught per line, counted on `loyalty.voucher_list.delivery.errors{kind=line}`
    (both registered at 0; alert on any increase), and moved on in its own
    transaction: one attempt counted, its next try pushed out by the backoff, or
    FAILED `DELIVERY_FAILED` past max-attempts. Without it the line stayed the
    oldest due and every list behind it waited for ever.
  **At least once, stated:** a pod that dies between the send and the record
  sends that line again after the lease.
- **The code is read from the voucher at send time and stored nowhere else.**
  A voucher transferred since issue (its holder phone no longer the line's) is
  FAILED `VOUCHER_MOVED` and NOT sent (the code went to someone else); one
  revoked, used up or expired is FAILED `VOUCHER_NOT_LIVE`, and so is one past
  its `expiresAt` that still reads ISSUED because the expiry sweep has not
  reached it. Resend queues only
  `DELIVERY_FAILED` lines. No response, log or row carries a code; a recorded
  reason has long digit runs masked.
- **`deliveredAt`** is stamped at the FIRST attempt (`stampDeliveredIfUnset`,
  a bulk update so it never takes the voucher's version from a redemption),
  keeping V48's meaning "dispatch was attempted at T". Rare residual: a
  redemption saving the voucher at that same instant can write it back to null.
- **The tick is off in the test profiles** (`list-delivery.enabled: false`);
  a test drives `sendDue()` itself.
- **Its Spring tests add no application context, and must not.** Every
  distinct set of `@MockitoBean`s / `@TestPropertySource`s is a cached context
  with its own connection pool; the first version of this PR added two, and
  CI's Testcontainers Postgres refused the eleventh pool (`FATAL: sorry, too
  many clients already`) in unrelated classes. `VoucherListControllerSecurityTest`
  therefore mocks nothing beyond `ControllerSecurityTestBase` (sharing the plain
  security tests' context) and `VoucherListPostgresIT` mocks only
  `UserServiceClient` (sharing the Postgres ITs'), building its own
  `NotificationGateway` and `VoucherListDeliveryJob` over plain client mocks. A
  new Spring test should reuse an existing annotation set the same way.
- **Multipart failures are 4xx now** (`GlobalExceptionHandler`): a file over
  the servlet's multipart limit is `413`, a body that is not multipart a `400`.
  Both used to hit the catch-all's 500 (the shop CSV upload too).
- **Deploy:** loyalty-service alone. V73 adds two tables and an index, nothing
  else. Rollback is a clean `set image`: the old build ignores the tables, and
  lines still QUEUED then wait (no message) until the new build is back.
- Pinned by `VoucherListCsvTest` (every refusal), `VoucherListServiceTest`
  (order, idempotent reference, all or nothing, cap), `VoucherListDeliveryJobTest`
  (claim, guards, retry, backoff), `NotificationGatewaySendNowTest`,
  `VoucherListControllerSecurityTest` (roles, multipart binding, the 400 body)
  and `VoucherListPostgresIT` (issue, queue, status, retries, resend, replay,
  nothing issued on a bad line, the query count, the CHECKs).

## Vouchers are PAID FOR before they exist (V47)

**Owner decision (2026-09-17): the console's issue flow collects payment
first.** `voucher_purchase_orders` snapshots one issue request (V46 sender
identity AND the creating caller's JWT identity — the confirmation arrives S2S
with no caller context) plus the money to collect; the voucher is minted only
at confirmation, through the SAME `createVoucher` path as a direct issue
(fees, FX freeze, expiry-from-rules, recipient WhatsApp + sender copy all ride
along via `VoucherService.issueFromOrder` → `finishIssue`).

- **Flow:** `POST /loyalty/vouchers/purchase` (staff, same object-level authz
  as issue) → pay: electronic rails via ticketing payment-service's
  `POST /payments` with `orderType=LOYALTY_VOUCHER` + the `orderRef`
  (`VCH-<12 hex>`; InnBucks 2D code+QR default, `ECOCASH` PIN prompt,
  `ZIMSWITCH_CARD` widget), or CASH via
  `POST /loyalty/vouchers/purchase/{ref}/confirm-cash` (staff-only — the
  cashier's confirmation IS the payment proof, and WHO confirmed is recorded
  in `cash_confirmed_by`) → console polls `GET .../​{ref}` until `PAID`, which
  carries the issued voucher. **`POST /loyalty/vouchers/issue` remains** for
  direct/promotional issuance — the payment gate is a business flow, not a
  security boundary (staff who can issue could always issue).
- **Everything issue would refuse is refused at CREATE**, on the staff caller
  — never after the customer paid: type/usageLimit contract, currency
  allowlist, in-force FX rate (`NO_FX_RATE` probed at creation), positive
  whole-cent value (`AMOUNT_PRECISION` — the rails collect integer cents).
  `payerPhone` (the EcoCash prompt target) defaults sender → assignee and is
  required (`PAYER_PHONE_REQUIRED`).
- **The S2S surface** (`/loyalty/internal/voucher-orders/{ref}` get /
  `extend-expiry` / `confirm-payment`) mirrors marketplace-service's internal
  order endpoints so payment-service's `LoyaltyVoucherOrderGateway` is a
  near-clone of its marketplace one. Loyalty serves DECIMAL major units —
  payment-service's gateway is the major↔minor conversion point, per its
  OrderGateway contract. Confirm is idempotent by `paymentRef`; a different
  ref on a paid order is 409, a cents mismatch is **422 AMOUNT_MISMATCH**
  (the 100x guard's confirm leg), and the voucher is issued IN the confirm
  transaction — a 200 means the voucher exists, and an issue failure rolls
  the PAID flip back for payment-service's retry sweep.
- **Expiry is LAZY and asymmetric, deliberately.** Nothing is reserved by an
  order, so no sweeper: past `expires_at` it just stops being payable /
  extendable / cash-confirmable (create a fresh order). But a LATE
  `confirm-payment` on an expired-yet-uncancelled order is HONOURED — the
  customer's money has already moved, and refusing would strand them on an
  operator queue for a bookkeeping deadline. Cash on an expired order IS
  refused: that money is being taken now, and a fresh order costs nothing.
  Pinned by `confirmPayment_lateButUncancelled_isStillHonoured` /
  `confirmCash_onAnExpiredOrder_isRefused`.
- **Double-payment guards:** confirm-cash on an order already paid
  electronically is 409 (`ORDER_ALREADY_PAID`) and vice versa; both
  confirmation writers take a pessimistic lock (`lockByOrderRef`) so a cash
  confirm racing a gateway confirm cannot issue two vouchers.
- **No cash while an electronic payment is live (V53).** The lock above stops
  two VOUCHERS, not two PAYMENTS: a cashier taking cash while the customer
  still holds a live EcoCash prompt or InnBucks code let the customer pay
  twice — their late approval is refused on the already-paid order and
  becomes a manual refund. payment-service calls `extend-expiry` before it
  mints EVERY instrument (all three rails), asking for the instrument TTL +
  margin, so that call is the reliable "an electronic payment is live until T"
  signal: it now stamps `voucher_purchase_orders.electronic_payment_until`
  (never shortened), and confirm-cash is `409 ELECTRONIC_PAYMENT_PENDING` while
  it lies in the future. The order response carries `electronicPaymentUntil`
  for the console's countdown. **The window guards cash only** — the
  electronic confirmation it describes must still land inside it. Residual,
  stated rather than hidden: an instrument whose upstream outcome is still
  UNKNOWN after its TTL (payment-service's VERIFYING) can in principle confirm
  later; cash after the window is then the same refund case, now narrowed from
  "any time" to that rare tail. Pinned by the double-payment cases in
  `VoucherPurchaseServiceTest`.
- **A card swiped on the till's OWN machine is confirmed like cash (V54)** —
  `POST /loyalty/vouchers/purchase/{ref}/confirm-card`, `paid_via = CARD_POS`.
  Not the online ZimSwitch card checkout (that is `POST /payments`): the
  terminal is outside our systems, so the cashier's word is the proof, with
  cash's authz, double-payment and expiry guards (one shared
  `requireOffSystemPayable`, so the two cannot drift). Two rules cash does not
  have, both load-bearing: the **slip's approval code is required** — the only
  fact that reconciles the voucher against the acquirer's settlement, and what
  makes a "card" click with no swipe behind it visible — and the order must be
  priced in a currency the terminals settle in (`loyalty.voucher.card-pos-currencies`,
  `LOYALTY_CARD_POS_CURRENCIES`, default `USD,ZWG`; else `422
  CARD_CURRENCY_UNSUPPORTED`), because a terminal charges the number it is given
  in ITS currency — the same overcharge payment-service's electronic rails
  refuse. Recorded as its own method, never as CASH: counted as cash, every card
  sale is a drawer shortage plus an unexplained settlement credit. The PAN is
  never stored (`card_last4` is optional). `PaidViaCheckConstraintTest` ties the
  CHECK to the enum — the drift payment-service's V16 and this repo's V52 fixed.
- **Cashiers (SHOP_USER) sell vouchers through this flow (owner decision,
  2026-09-30)** — they are the ones at the till. All four endpoints (create,
  poll, confirm-cash, confirm-card) admit SHOP_USER; the FREE
  `POST /loyalty/vouchers/issue` stays admin-only, so a cashier can hand out a
  voucher only against a payment. Three guards make that safe, all in
  `VoucherPurchaseService`, none in `@PreAuthorize`:
  (1) **shop pin** (`requireCallerMayActOn`, on get AND on every confirm):
  a token naming a shop reaches only orders of THAT shop, or orders with no
  shop (an admin-raised order the merchant's till settles); another shop's
  order is a 404 like an unknown one, so no cross-shop oracle;
  (2) **`403 SELF_CONFIRM`**: shop staff (SHOP_USER / SHOP_ADMIN not also
  holding MERCHANT_ADMIN / SUPER_ADMIN) cannot confirm cash or card on an
  order whose assignee, sender OR payer is their own phone
  (`VoucherService.samePhone`, E.164-canonical, so `0771…` = `+263771…`;
  since FC-82 the assignee is every phone the recipient is reached on, the
  `assignedUserId`'s account included);
  (3) **`403 STAFF_RECIPIENT`**: nor on one whose assignee is merchant staff
  (`StaffRegistry.isStaffPhone`, fail-open like every other staff check).
  Off-system confirmation is the only step where the cashier's word IS the
  payment; the EcoCash / InnBucks / online-card rails are never refused on
  these grounds, because the money itself proves the sale. `cash_confirmed_by`
  records email, else phone, else user id — a till account may have no email.
  Pinned by the `aCashier_*` cases in `VoucherPurchaseServiceTest`.
- Config: `loyalty.voucher.purchase-order-ttl` (`LOYALTY_VOUCHER_ORDER_TTL`,
  default PT30M); payment-service extends the window past its instrument TTL
  via extend-expiry (1..60 min, never shortens). No gateway route changes:
  `/loyalty/vouchers/purchase/**` rides `loyalty-service-route`, the internal
  surface is already covered by `loyalty-internal-deny`.

## A voucher is ISSUED until it is used — there is no DELIVERED (V48)

**Owner decision (2026-09-17): `DELIVERED` is merged into `ISSUED`.**
`Voucher.Status` is now `ISSUED, VIEWED, REDEEMED, PARTIALLY_USED, EXPIRED,
REVOKED`.

- **Why it had to go.** `finishIssue` flipped the status to DELIVERED
  SYNCHRONOUSLY at save time, before the `@Async` WhatsApp/SMS send ran, and
  never revised it — so a voucher whose WhatsApp failed AND whose SMS fallback
  failed still read DELIVERED, as did one with no reachable phone (the
  gateway's own log line for that case says *"still issued"* while the row said
  otherwise). It reported an intention as an outcome. And because every
  voucher issued to a named person carries a channel, the flip was immediate
  and universal: a single-issued voucher **never spent a moment in ISSUED**, so
  the console's ISSUED tab was permanently empty except for bulk stock (which
  `/issue-bulk` never attempts to deliver at all). Two statuses, one meaning,
  one of them misleading.
- **`vouchers.delivered_at` STAYS and is still stamped** — the honest version
  of what DELIVERED reached for ("dispatch was ATTEMPTED at T"), already
  surfaced as `deliveredAt` on the report row DTO and the report CSV. It is
  stamped **only inside the same channel guard** that used to set the status;
  do not "simplify" that away, or the column starts asserting a dispatch for
  `NONE`/POS vouchers that were never sent anywhere — the same lie, relocated.
  Pinned by `VoucherIssuedStatusTest.issuingWithChannelNONE_*`.
- **Do NOT reintroduce a delivery state on `Status`.** An outbound-message
  outcome is not a stage of a voucher's life. If delivery *confirmation* is
  ever wanted it needs its own column fed by a gateway receipt (and a resend
  path — there is none today), not a lifecycle value set optimistically.
- **`Voucher.LIVE_STATUSES` is now the ONE definition of an outstanding
  voucher** (`ISSUED, VIEWED, PARTIALLY_USED`). That set had been copy-pasted
  into six places — three lookups in `VoucherService`, the report's
  `OUTSTANDING` filter, the expiring-soon query, `PublicTestController` — which
  is exactly why retiring one value touched twelve files. The two JPQL `IN`
  lists in `VoucherRepository` can't reference a constant and carry
  change-together NOTEs instead — and `VoucherLiveStatusJpqlTest` turns those
  notes into an enforced invariant, reading the status names straight off the
  two `@Query` annotations and failing on the commit that changes the constant
  without them. That matters because a stale list there fails at BOOT (Spring
  Data validates a declared `@Query` when the repository bean is created), which
  in this repo is only reachable from a Docker-backed `@SpringBootTest` and so
  only in CI — and a list left merely *wrong* rather than unparseable boots fine
  and silently returns the wrong rows. `ReportingService.OUTSTANDING` is
  `EnumSet.copyOf(LIVE_STATUSES)`, derived rather than restated.
- **`LIVE_STATUSES` is NOT the transfer guard, and must not become it.**
  Transfer eligibility (`VoucherService.transfer`) is deliberately narrower —
  `ISSUED` or `VIEWED` only, excluding `PARTIALLY_USED` — because transferring a
  part-used voucher would split one voucher's value across two holders. "Is this
  voucher outstanding" and "may this voucher change hands" are different
  questions; the invitation to unify them is the one real trap this cleanup
  created. Pinned by `VoucherTransferTest.aPartiallyUsedVoucher_cannotBeTransferred`.
  Same shape one level down: `markViewed`'s `if (status == ISSUED)` now reads
  like a tautology with only one pre-view status left, but it is what stops a
  `PARTIALLY_USED` voucher being downgraded to `VIEWED` by a later view event.
- **`markDelivered(UUID)` is deleted.** It had no endpoint and no caller —
  nothing ever promoted a voucher to DELIVERED after the fact, which is part of
  why the status could only ever mean "we tried".
- **`?status=DELIVERED` is still ACCEPTED on input**, as an alias for ISSUED —
  `VoucherStatusConverter`, counted by `loyalty.voucher.status.legacy_alias`.
  Seven endpoints bind a `Voucher.Status` request param, and the console ships
  a DELIVERED filter tab today, so without the alias a backend deploy would
  break that tab until a separate frontend release landed — and, per the
  handler note below, break it as an opaque **500**, not a 400. The alias
  returns the right rows (V48 rewrote them), and the service NEVER emits the
  value.
  **Registering that converter REPLACES Spring's default enum binding**, so it
  must keep handling every live value — a gap there would 400 a request that
  used to work; `VoucherStatusConverterTest` iterates the whole enum for that
  reason. Delete the converter, the counter and the test once the meter
  flatlines in production.
- Client-visible fallout beyond the alias: the report's `byStatus` /
  `countByStatus` maps simply stop emitting a `DELIVERED` key, so a console
  rendering a fixed column list shows an empty column rather than erroring.

### A mistyped request parameter was a 500, fleet-wide on this service

Found while measuring what the retired `?status=DELIVERED` would actually have
returned. **`GlobalExceptionHandler`'s `@ExceptionHandler(Exception.class)`
catch-all shadows Spring's own status mapping**, because the
`@ExceptionHandler` resolver is consulted BEFORE
`DefaultHandlerExceptionResolver`. So `MethodArgumentTypeMismatchException` —
Spring's own 400 — was being answered *"Something went wrong on our end. Please
try again."* with a **500**, on every endpoint in the service, for any
unconvertible query param or path variable (`?status=FOO`, a non-UUID id,
`?page=abc`). A client error read as a service fault and invited a retry that
could never succeed.

- **It is now a 400** naming the parameter, and for an enum target the values it
  accepts. The rejected value is deliberately NOT echoed (caller-controlled →
  reflected into the body) and the conversion cause is logged, not returned —
  the narrow, type-bound version of the `IllegalArgumentException` handler this
  file's catch-all notes as removed for leaking library messages.
- **A BLANK value was a 500 by a second, separate route, and that one has a real
  client trigger.** `?status=` (a filter UI's "All" tab — a natural thing for a
  console to send) does not reach the handler above at all: an empty string
  converts to `null` for an enum target on BOTH paths — Spring's converter
  factory returns null outright, and `TypeConverterDelegate` reaches the same
  answer for a custom converter by catching its refusal and applying its
  empty-enum-identifier rule — and then
  `RequestParamMethodArgumentResolver` rejects a required parameter that *"is
  present but converted to null"* with `MissingServletRequestParameterException`.
  Also now a 400, with a message distinguishing **blank** from **absent**,
  because the two need different fixes. **`VoucherStatusConverter` is not the
  cause and returning null for blank would not help** — the default binder
  produced the identical exception before the converter existed; it would only
  make an unknown value and a blank one behave alike. Pinned by
  `aBlankStatusIs400_andSaysWhatToDoAboutIt`.
- **This class of bug is invisible to a unit test of the handler**: the defect
  was in *which* handler Spring picks. `GlobalExceptionHandlerDispatchTest`
  therefore goes through real dispatch (standalone MockMvc + the advice), and it
  is the pattern to copy — it fails with `expected:<400> but was:<500>` the
  moment the handler is removed, which is how the 500 was confirmed rather than
  assumed.
- **The three handlers above it exist for the same reason** and each says so
  (`ResponseStatusException`, `HttpMessageNotReadableException`,
  `NoResourceFoundException`). Treat the catch-all as *hostile to Spring's
  defaults*: when adding an endpoint whose failure mode is a standard Spring MVC
  exception, check there is a handler for it, or it will 500.
- **The whole shadowed family is now mapped**, each measured at 500 first and
  each with a handler carrying its own rationale comment: a mistyped parameter
  or path variable (400), a blank or absent required parameter (400), the rest
  of the request-binding family via `ServletRequestBindingException` — missing
  header, cookie, matrix variable (400; no live caller, since nothing in
  `src/main` declares a `@RequestHeader`, so it is there to make the next one
  correct by default), and **the wrong HTTP verb on a real path (405)**. The
  405 sets `Allow` from OUR mapping, because a 405 without it tells the caller
  they were wrong and never what would be right; the attempted method is a
  caller-controlled token and is deliberately neither echoed nor named.
- **The durable rule, which outlives this list: treat that catch-all as hostile
  to Spring's defaults.** It is a `@RestControllerAdvice`, and the
  `@ExceptionHandler` resolver runs before `DefaultHandlerExceptionResolver`, so
  every standard Spring MVC exception without its own handler here becomes a 500
  no matter what Spring would have returned. When you add an endpoint whose
  failure mode is one of those, check for a handler — and add the test to
  `GlobalExceptionHandlerDispatchTest`, not to the unit test, because the defect
  is never in the handler's body.

## Voucher redemption binds to the VOUCHER's holder, never to the request

**Voucher redemption is not new** — `POST /loyalty/vouchers/redeem` →
`VoucherService.doRedeem`, and `voucher_redemptions` dates to `V1__init.sql`.
V45–V48 changed only issue-side concerns and left it untouched, which is how
three of its guards came to guard nothing. The rules below are what they now do.

- **The holder is resolved from the voucher, by ONE method, with ONE
  precedence.** `holderPhone` is the assignee phone, else the assigned user's
  phone. It used to be called `resolveDeliveryPhone` and be consulted only when
  choosing where to send the code, while both ownership checks compared the
  caller against the raw `assigneePhone` column — **and the two disagree about
  what counts as "no phone"**: `holderPhone` treats a BLANK phone as absent and
  falls back to the assigned user's number, a bare column comparison does not.
  So a voucher issued with an explicitly blank `assigneePhone` alongside an
  `assignedUserId` was DELIVERED to that user and then refused to that same
  user, the check comparing their live phone claim against `""`.
  `createVoucher`'s backfill tested `== null` only, which is how a blank
  survived; it now normalises blank too, and resolving through `holderPhone`
  covers the rows already written that way.
  **Be exact about the trigger** — an earlier draft of this section claimed
  `createVoucher` "never backfills" the phone and that a voucher issued by user
  id ALONE was refused. It does backfill (`VoucherService`, in the
  `assignedUserId != null` branch), so that shape is unreachable through any
  issue path and only a legacy row can hold it. The blank is the reachable one.
- **`holderAccount` must share `holderPhone`'s precedence**, and its first draft
  did not: it preferred `assignedUserId` while `holderPhone` prefers the
  assignee phone. On a voucher carrying BOTH — which the issue API allows
  without cross-validating that they name the same person — the ownership check
  then admitted the phone's owner while the account gate inspected the id's
  owner, so a blocked holder walked through the gate that exists to stop them.
  Whatever order is chosen, one order. Pinned by
  `VoucherRedemptionGuardsTest.theOwnershipCheckAndTheAccountGateAreAboutTheSAMEPerson`.
- **A voucher with NO holder is not redeemable by a customer bearer.** Resolving
  the holder must not turn "nobody owns this" into "everybody owns this": bulk
  stock has nothing to match, so a customer is refused and only a till redeems
  it.
- **The account gates read the voucher's holder, not `req.userId()`.** Both
  BLOCKED and registration checks used to sit inside `if (req.userId() != null)`
  — a nullable, unvalidated body field never compared to the voucher's own
  holder. That made them **opt-in for the caller**: a till posting only the code
  performed no account checks at all, and naming any unrelated ACTIVE account
  satisfied them. `userId` is still recorded, as a CLAIM, exactly like
  `fraud_attempts.user_id`.
- **`UserService.spendabilityOf` is the ONE spend decision; only the wording is
  local.** The voucher gate had hand-rolled its own branch and drifted three ways
  from `requireSpendable` — no PENDING heal, no V44 on-demand eligibility check,
  and **no INACTIVE refusal at all**, so an operator-deactivated holder could
  still redeem. It now delegates. The copy stays separate deliberately: the
  points wording says points "keep accruing", which is meaningless read aloud to
  someone holding a gift voucher, and `VoucherController`'s 403 docs promise
  `message` is customer-safe. Add a third spend gate and it delegates too.
- **Redeem runs object-level merchant authz for STAFF callers**
  (`requireCallerAdministersMerchant`), mirroring issue. `requireMerchant` only
  proved the merchant existed in the tenant, so a caller with no `merchantId`
  claim to pin it — a multi-merchant MERCHANT_ADMIN, deliberately given none —
  could name a merchant it does not administer and burn that merchant's
  voucher. **A non-staff caller keeps `requireMerchant`, and that branch is
  load-bearing**: a CUSTOMER redeeming their own voucher administers no
  merchant, and `PublicTestController.asCustomer` installs no authentication at
  all for unassigned bulk stock — so requiring administration of either would
  have refused every self-redeem and the whole `/loyalty/public/**` surface
  `NOT_MERCHANT_OWNER`. The first draft of the change did exactly that. Those
  callers are already pinned by the holder check plus `WRONG_MERCHANT`.
  Side effect, **staff-only**: for a staff caller a cross-tenant merchant id is
  now `404` rather than `403 CROSS_TENANT`, which is the no-existence-oracle
  behaviour the rest of the service already had; the non-staff branch still
  throws `403 CROSS_TENANT` from `MerchantService.requireMerchant`. All three
  shapes — staff refused, customer self-redeem, unauthenticated bulk stock —
  are pinned by `VoucherRedemptionGuardsTest`.
  **It runs BEFORE the holder's account gate** (right after `WRONG_MERCHANT`),
  because that gate can ask the InnBucks directory and register the holder's
  phone (V44 on-demand): a staff caller for a foreign merchant is refused
  `NOT_MERCHANT_OWNER` before it can make loyalty do either, or learn the
  holder's state from `USER_PENDING` / `USER_BLOCKED`. The non-staff
  `requireMerchant` branch moved with it, unchanged. Same reasoning on
  `POST /loyalty/transfer`: `requireCallerOwns` now runs before
  `requireSpendable`, so a non-owner gets `NOT_WALLET_OWNER` and never reaches
  the gate. Both pinned by `EligibilityDeferralIT`.
- **REVOKED is checked before exhaustion.** Clients branch on `code`, and the old
  order made a voucher an operator had cancelled after its last use report
  itself as merely spent.

### A REJECTED redemption row cannot be written where it is decided

**`voucher_redemptions` could only ever hold SUCCESS rows.** Six refusal
branches carefully wrote `Result.REJECTED` and then threw, from inside a
class-level `@Transactional` service — so every one rolled back with the refusal
it was documenting. So did the `EXPIRED` status flip the controller's Swagger
promises.

- **It cannot be fixed by copying `FraudService.record`'s `REQUIRES_NEW`**, which
  solves the identical problem one line away, and the reason is a schema detail:
  `fraud_attempts` has **no foreign key**, while
  `voucher_redemptions.voucher_id REFERENCES vouchers(id)` does. The refusing
  transaction holds a `PESSIMISTIC_WRITE` lock on that voucher row
  (`lockByCode`), and Postgres takes a `FOR KEY SHARE` lock on the parent to
  validate the FK — which conflicts. A second transaction would block on a lock
  only the first can release while the first waits for it to return, and Postgres
  cannot break it as a deadlock because from its side the outer session is merely
  idle in transaction. **It would hang the redeem, not fail it.** Same reasoning
  forbids a `REQUIRES_NEW` update for the EXPIRED flip.
- **So refusals publish** `VoucherRedemptionRejectedEvent` and
  `VoucherRedemptionAuditWriter` writes the row on
  `@TransactionalEventListener(AFTER_ROLLBACK)` + `REQUIRES_NEW` — after the lock
  is released and while the parent row still exists. Mirrors this repo's existing
  `InvoiceGeneratedEvent` / AFTER_COMMIT pattern. Nothing in the listener may
  escape: a refusal that could not be recorded is a WARN and still a refusal.
- **That last promise needed `saveAndFlush` to be true, and the catch has to
  abandon the transaction.** `VoucherRedemption.id` is `@GeneratedValue` on a
  UUID, so Hibernate assigns it in memory and a plain `save` issues **no SQL** —
  the INSERT defers to the flush at commit, which happens in the transaction
  interceptor and therefore OUTSIDE the try. A constraint violation could not
  reach the handler written to handle it, so the documented WARN never fired and
  a stack trace escaped to the framework instead. Flushing in-method puts the
  failure back in reach; the catch then calls `setRollbackOnly()` on this
  transaction's OWN status, which is a **local** rollback and so rolls back
  quietly, where a globally-marked participating transaction would raise
  `UnexpectedRollbackException` on the way out and re-open the same hole.
  `VoucherRedemptionAuditWriterTest` pins the flush, both failure paths, the
  listener phase and the propagation — the class shipped with **no test at all**,
  which is how a promise that was never kept read as kept for a whole PR.
- **The listener must stay synchronous.** `VoucherController`'s Swagger says the
  EXPIRED flip lands BEFORE the refusal is returned, which is true only while
  this runs inside the redeem call — Spring invokes an AFTER_ROLLBACK listener
  from the rollback processing, still inside the service proxy. (That Swagger
  line previously said the opposite, promising clients a window in which a
  re-read might still show the old status. There is no such window.)
- **The SUCCESS row stays inside the transaction**, and must: if the redemption
  rolls back, the row saying it happened has to roll back with it. The two halves
  are mirror images, not an inconsistency.
- **The EXPIRED flip rides the same event**, applied through
  `VoucherRepository.markExpiredIfDue`, whose predicate re-checks the deadline
  and the live-status list so it can only ever write a fact that is already true
  and can never clobber a REDEEMED/REVOKED transition that landed in between.
  Idempotent and safe to lose — the expiry sweeper converges anything missed.
  It shares the audit row's transaction, so a failed audit write loses the flip
  too; that is the accepted trade, since splitting it into a second transaction
  buys a guaranteed status update at the price of a second failure mode on an
  error path that must stay simple.

### The redeem request's free-text fields are bounded, and were not

`outletCode`, `deviceFingerprint` and `ipAddress` on `RedeemVoucherRequest` are
written verbatim into `VARCHAR(80)` / `(128)` / `(64)` and carried **no
`@Size`**. (`code` joined them with `@Size(max = 64)`: an unknown code is
recorded — normalised — in `fraud_attempts.voucher_code VARCHAR(64)`, and
`VoucherCodes.normalize` never lengthens its input, which is what makes the
bound hold after normalisation.) An over-long value was caught nowhere until the INSERT, so a
**legitimate** redemption became a `500` with the burn rolled back — the client
told the server had broken when its own request was at fault, and invited to
retry something that could never succeed. It is now a `400` naming the field.

- **This is the same family as the `GlobalExceptionHandler` catch-all above**: a
  client error surfacing as a service fault. Different mechanism — a column
  width rather than a shadowed handler — same misdiagnosis for whoever is
  paged.
- **Keep each `@Size` in lock-step with its column.** They are a pair; widening
  one without the other restores the 500.
- The public surface was never exposed: `PublicTestController` passes `null` for
  all three.

**Closed by V61** (see "Vouchers hold a BALANCE" below): a partially used
voucher used to be billed no redeem-side fee and counted nowhere, because both
keyed on `redeemedAt`, which is stamped only at exhaustion. Fees and the
"value redeemed" figures now read each USE's `voucher_redemptions` row;
`redeemedAt` and the "fully redeemed" COUNTS keep their meaning.

## Voucher codes: 16 digits, a check digit, raw everywhere a machine reads

**Owner decision (2026-09-25): a voucher code is 16 digits, shown to people in
groups of four** (`9087 8765 9876 4566`), replacing the 12-character
alphanumeric. All the rules live in `util/VoucherCodes`; nothing else may
invent its own.

- **Format.** First digit 1–9 (a spreadsheet drops a leading zero), fourteen
  random digits, then a check digit = (Luhn digit + 5) mod 10 —
  `CryptoSigner.randomNumericVoucherCode`. 9×10¹⁴ codes. The check digit
  catches every single mistyped digit and every adjacent swap except 09↔90.
  **The +5 offset is load-bearing, not decoration:** it guarantees no code
  ever passes the plain Luhn test, because a Luhn-valid 16-digit number is,
  to every PCI/DLP scanner in mail, file shares and messaging gateways, a live
  card number — exports get quarantined and codes masked in WhatsApp. About
  2.3% of unconstrained random codes did. **Never change `LUHN_OFFSET`**: it
  invalidates the check digit of every issued code.
- **RAW at rest and on every machine surface.** The column, the API JSON, the
  HMAC signature payload (`signPayload`) and S2S bodies all carry the code
  exactly as stored. **Grouping is for text a PERSON reads, and only
  that**: `display()` in WhatsApp/SMS copy and `forExport()` in the CSV —
  both hyphen-grouped (`9087-8765-9876-4566`) since the owner's 2026-09-30
  decision, so a code reads the same in the message and in the report. (The
  message used spaces before; a UI may still show spaces — the FE's own
  display choice — and `normalize` accepts either back.) Putting a grouped code in a signature payload or an API field
  would break verification or every client's lookup.
- **Why the CSV uses hyphens, not spaces or raw.** Spreadsheets hold 15
  significant digits, so a raw 16-digit code opened from a CSV silently loses
  its last digit and never redeems. Spaces are a digit-grouping symbol in
  some locales (en-ZA, fr-FR), so a lenient parse can still read a
  space-grouped code as a number. No locale groups with a hyphen.
- **Every lookup by a typed code goes through `VoucherService.findByTypedCode` /
  `lockByTypedCode`**: the normalised form first, then the input exactly as
  typed (stripped). `normalize()` removes whitespace of every kind (including
  NBSP, which `isWhitespace` misses), dashes of every kind plus U+2212, and
  invisible format characters, and upper-cases **ASCII only** — full Unicode
  case mapping lengthens `ß`→`SS`, which would overflow the fraud column. The
  exact-as-typed second probe exists for rows whose stored code is not in
  canonical form (hand-made or pre-extraction rows with a hyphen or lower
  case); without it they could never be redeemed again.
- **Never run any of this on another identifier.** A tenant code, a `VCH-`
  purchase-order reference and a QR token are different things; normalising
  or grouping them breaks them. `display()`/`forExport()` also return any
  stored code that is not plain `[A-Z0-9]+` UNCHANGED, so a legacy
  non-canonical code prints as stored instead of as something that matches
  no row.
- **Legacy 12-character codes stay valid forever** — they are rows, not a
  format we can migrate (the code is inside the HMAC signature). They group
  and normalise the same way; they simply have no check digit, so
  `isWellFormedNumeric` returns false for them and that must never be read as
  "typo".
- **Never log a voucher code.** It is a bearer credential. Log the voucher id.
  A request path or query that can carry one is logged through
  `RequestPaths.forLog` (FC-79).
- **JavaScript clients must keep `code` a string** — 16 digits exceed 2^53.
  The Swagger descriptions and the FE guide both say so.

## Voucher guessing is locked out — 5 misses a minute, 30 minutes off (V52)

**Owner decision (2026-09-25): 5 unknown voucher codes within one minute locks
that caller out of voucher redemption for 30 minutes.** `VoucherGuessGuard`,
wired into `VoucherController.redeem` and `.markViewed` through
`guard.attempt(...)`; the numbers are `loyalty.voucher.redeem-guard.*`
(`VoucherGuardProperties`).

- **Keyed on the caller's TOKEN, never the request.** A customer by the
  `phoneNumber` claim (else `userUuid`); staff by their ACCOUNT (`userUuid`,
  else the subject) — even when a staff token carries a phone, and a
  CUSTOMER+staff account counts as staff. One cashier's lock never blocks
  another till (owner decision: same rule per cashier). A POS key's token is
  keyed on the key AND its token's shop since 2026-12-17 (`staff:<key>:shop:<shop>`),
  so one till's misses never lock the key's other shops. Body fields
  (`userId`, `deviceFingerprint`, `ipAddress`) and `X-Tenant-Id` are all
  caller-chosen, so keying on any of them lets an attacker rotate past the lock
  or aim it at someone else. Pinned by `VoucherRedeemLockoutTest.theBodyCannotSteerTheKey`.
- **No IP key — deliberately, not an omission.** Loyalty cannot see a client
  address: the gateway's `forward-headers-strategy: framework` replaces the
  remote address with the caller-controlled left-most `X-Forwarded-For` entry
  and strips `x-forwarded-*` before proxying, so every request reaches loyalty
  from the gateway pod. An IP key would be ONE key for the whole cell — five
  misses by anyone would lock everyone. Enabling one needs nginx realip +
  a dedicated overwritten header + port 30080 firewalled first; that is edge
  work, and the owner chose phone/account only.
- **The public `/loyalty/public/vouchers/redeem` is NOT locked** (owner
  decision). It has no caller identity (`asCustomer` installs the voucher's
  HOLDER, so a person key there would lock the victim), it is staging-only, and
  `loyalty.public-test.enabled=false` is its production control.
- **Attempts are RESERVED before the lookup, not counted after it.** The first
  version checked the lock first and counted afterwards — and a burst of
  parallel requests all passed the check before the fifth miss landed, so a
  caller could guess as many codes as the gateway let through at once (its
  per-token burst is 100). `attempt` now takes a slot BEFORE the call and
  settles it after: a guess becomes a counted miss, anything else gives the slot
  back. Misses plus in-flight attempts can never exceed the budget; the attempt
  past it is a 429 whose `Retry-After` is when the oldest slot frees (≤ the
  window), not the 30-minute lock, which only five settled misses set. Pinned by
  `aRealBurstOfParallelGuesses_getsExactlyFiveLookups` (in memory,
  `@RepeatedTest(20)` — the race it pins was intermittent) and
  `aConcurrentBurstOfGuesses_getsExactlyFiveThrough` (real Redis).
- **What counts.** A `VoucherCodeGuessException` from the call: an unknown code
  (or one in another tenant), or someone else's code refused to a customer
  (on redeem and on mark-viewed). Since 2026-12-17 a customer is answered for
  someone else's code exactly as for an unknown one (redeem: the 404; mark-viewed:
  the silent 200, counted from the result); staff answers are unchanged. And, on mark-viewed, a CUSTOMER's
  unknown code — still a silent 200, but counted from the result, because that
  endpoint answers 403 for a real code and 200 for an unknown one: counting only
  the 403s made misses free and hits the only cost, which is no limit at all.
  Staff unknown codes there are not counted (a 200 either way; nothing to learn).
- **What never counts:** EXPIRED / REVOKED / ALREADY_REDEEMED /
  WRONG_MERCHANT / BAD_SIGNATURE / holder-account refusals — honest answers
  about a real code (`ConcurrentVoucherRedemptionIT` alone produces nine
  ALREADY_REDEEMEDs from one caller) — and a check-digit typo. **For those
  honest answers to be safe, the customer ownership check runs FIRST**, right
  after the signature: before, a non-holder reached them and learned that
  someone else's code exists — spent, expired, or live at another shop (a
  customer names the merchant in the body, so a random one turned every live
  hit into an uncounted WRONG_MERCHANT). A non-holder now always gets the
  counted unknown-code 404 (it was `NOT_VOUCHER_OWNER` until 2026-12-17); the
  holder still gets the specific reason.
- **A mistyped code is a `400 VOUCHER_CODE_MISTYPED`, recorded nowhere and
  never counted.** `VoucherCodes.isMistypedNumeric`: all digits, 15–17 long,
  not well-formed. Be exact about what that catches: every single wrong digit,
  every swap of neighbours except 09↔90, and any dropped or extra digit — but
  NOT every multi-digit error (about one in ten slips past the check digit and
  counts), and **nothing at all on a legacy 12-character code**, which has no
  check digit, so every typo on one is a counted miss. It is computed from the
  code alone (reveals nothing) and decided only AFTER the lookup misses (a
  stored row that happens to look mistyped is still found).
- **Settled after the transaction.** The body runs inside `attempt`, so for
  redeem the `@Transactional` service has rolled back and released its
  `PESSIMISTIC_WRITE` lock before the slot is settled — a slow Redis never
  lengthens a row lock. A locked caller learns nothing, costs no connection or
  row lock, and is refused even with a correct code. The attempt that trips the
  lock keeps its own 404/403; the next gets the 429.
- **A success does NOT reset the count** (owner decision) — otherwise a guesser
  holding one real voucher resets their budget with it.
- **Redis first, memory as the fallback; never fail open, never 503.** Two Lua
  scripts (`ADMIT_SCRIPT`, `MISS_SCRIPT`) over three keys: a sliding log of
  misses and a sliding set of in-flight reservations (ZSETs, Redis `TIME`) and
  the lock, all always with a TTL. A miss settled while locked is neither logged
  nor allowed to extend the lock, so `Retry-After` is truthful and every lock
  ends; admit repairs a TTL-less lock; a reservation that is never settled ages
  out with the window. If Redis is absent or throws, `FallbackStore` (Caffeine,
  bounded) applies the same rules — and **every read and write of one
  identity's lock happens inside that identity's `compute`**: reading the lock
  outside it let a concurrent miss lock the caller and clear their log in
  between, and the late admit then saw an empty budget (a 40-thread burst got 11
  lookups). Locks Redis reports are MIRRORED locally so a blip mid-lock does not
  end it, but a mirror is ignored while Redis is up, so an operator's `DEL`
  really lifts a lock. Nothing escapes the guard except the 429 and whatever the
  guarded call itself throws.
- **Redis keys hold a SHA-256 ref, never the phone:**
  `loyalty:voucher-guard:{<ref>}:lock` / `:fails` / `:inflight`, ref = first 32
  hex of `sha256("<kind>:<value>")`. Manual unlock (runbook):
  `printf 'phone:+263771234567' | sha256sum | cut -c1-32`, then `DEL` the lock
  and fails keys. A lock taken while Redis was down lives in one replica's
  memory and ends with its TTL or a restart.
- **The 429** is `VOUCHER_ATTEMPTS_LOCKED` with `Retry-After`,
  `Cache-Control: no-store` and `data.retryAfterSeconds` (a browser client
  cannot read `Retry-After` unless the gateway's CORS exposes it). Its own
  `GlobalExceptionHandler` method, more specific than the `LoyaltyException`
  one; `GlobalExceptionHandlerDispatchTest` proves Spring picks it.
- **Redis timeouts are now bounded** (`REDIS_COMMAND_TIMEOUT` 500ms,
  `REDIS_CONNECT_TIMEOUT` 1s). Lettuce's default is 60s, which would have held a
  redemption for a minute before falling back. This also bounds `JwtFilter`'s
  fail-open denylist reads and `OnDemandEligibilityCheck`'s SETNX.
- **Metrics:** `loyalty.voucher.guard.{failures,locked,refused}{kind}`,
  `.degraded{op=admit|miss|release,cause}`, `.unkeyed`. Any `kind=staff` lock is
  worth a look; a burst of locks across many identities is a campaign; sustained
  `degraded` means locks are per-replica until Redis returns.

**V52 is part of this, and fixed a live bug on its own.** V17's
`chk_fraud_attempts_reason` listed eleven reasons; `NOT_ASSIGNEE`, `SELF_EARN`,
`STAFF_RECIPIENT` and `ADJUSTMENT_LIMIT` were added to the enum later without
widening it. Every refusal recording one of them failed its evidence INSERT,
which escaped as `DataIntegrityViolationException` → **409**, so a customer
presenting someone else's voucher got a 409 instead of `403 NOT_VOUCHER_OWNER`
(and the earn-integrity refusals likewise). `FraudReasonCheckConstraintTest`
now ties the newest CHECK to the enum, so adding a reason without a migration
fails the build. And `VoucherService.recordAttempt` wraps every redeem-path
`fraud.record` so a failed evidence row can never replace the refusal it was
documenting again.

## Customer phones on the shop report, and vouchers that are not yours (2026-12-17)

**A cashier no longer reads a shop's whole customer list, and a customer can no
longer tell whether a voucher id or code exists.** Bot-abuse batch 5 ("data
exposure"), no ticket (owner: these batches run without tickets). Same posture
as batch 3: nothing changes for partners (GAAP's till on POS guide v2.6, the
partner voucher API, the bank's support portal); where a partner might be
affected the change ships counted and switched off.

- **D1, the per-shop points report's phones**
  (`GET /loyalty/reports/points/shop/{shopId}`, `service/ShopReportPhones`,
  `AccessPolicy.shopReportReader()`, a `@Redaction`). Every phone in it,
  `byPhone` AND each `transactions` row, was whole for every reader, a cashier's
  token and a POS key's included: the shop's whole customer list, unpaged.
  - **Staff** (SHOP_ADMIN, MERCHANT_ADMIN, SUPER_ADMIN, `loyalty-reports:read`,
    whatever else the token holds): whole phones, as before.
  - **A cashier signed in as a person** (SHOP_USER, not a POS key, and any role
    added later: fails closed): every phone masked to its last four,
    `MsisdnMasking.mask` (`****4567`, the till balance lookup's `phoneMasked`).
    Always, no switch. `userId` stays (it is no phone, and no SHOP_USER read
    turns it into one).
  - **A POS key** (`CallerDetails.isPosApiKey`): whole phones by default,
    because a till integration might read the report (it is not one of the POS
    guide's 13 endpoints, and nothing here says whether GAAP calls it). Every
    call is counted, and a WARN names the key id (never a phone) at most once an
    hour per key (`LimitBreaches.firstWarningThisHour`). Per host:
    `loyalty.pos.shop-report-mask-for-pos-keys` /
    `LOYALTY_SHOP_REPORT_MASK_FOR_POS_KEYS` (default `false`) masks them too.
    Read `loyalty_report_shop_points_phones_total{caller="pos_key"}` on the
    cell first.
  - Applied after the report is built: totals, order and paging are the same
    for every reader.
- **D2, `byPhone` is paged.** `byPhonePage` (Optional, default 0, at least 0)
  and `byPhoneSize` (Optional, default 100, 1 to 100) pick one page; additive
  `byPhoneTotal` is how many customers the whole breakdown holds. Out of range is
  `400 "Validation failed"`, `data.byPhonePage` "must be 0 or more" /
  `data.byPhoneSize` "must be between 1 and 100". The query pages and orders
  (`LoyaltyTransactionRepository.pointsByPhoneForShop(…, Pageable)`: points issued
  descending, then phone ascending, a total order; a `COUNT(DISTINCT phone)` count
  query); pass it an UNSORTED `Pageable`. **A shop with more than 100 customers
  in the period used to get all of them and now gets the first 100**: the
  Foundry portal's leaderboard must page with the new parameters (portal change).
  The `transactions` list and the totals are unchanged.
- **D3, a voucher that is not yours reads as no voucher at all.** For a caller
  holding `ROLE_CUSTOMER` and none of the endpoint's staff roles, whose PROVEN
  phone is not the voucher's holder (`AccessPolicy.customerNamesAnotherHoldersVoucher`,
  a `@Decision`; a voucher with no holder is nobody's), the answer is exactly the
  unknown voucher's, status, code and message:
  - `POST /loyalty/vouchers/redeem`: `404 "404 NOT_FOUND"` "voucher not found"
    (was `403 NOT_VOUCHER_OWNER` "This voucher isn't assigned to you."). Still a
    counted guess for the lockout; the REJECTED row and the `NOT_ASSIGNEE` fraud
    evidence still record what happened.
  - `POST /loyalty/vouchers/{id}/transfer`: the same 404, checked right after the
    lock and BEFORE the tenant and partner checks, so a customer naming another
    customer's voucher no longer gets `403 CROSS_TENANT` or `409
    VOUCHER_NOT_TRANSFERABLE` either. The holder keeps both.
  - `POST /loyalty/vouchers/codes/{code}/viewed`: the unknown code's silent 200,
    nothing written, counted as a miss (`markViewed` returns false). No 403 is
    documented there any more.
  - Already one answer, unchanged: `GET /loyalty/users/me/vouchers/{voucherId}/where`
    (404 for unknown or not yours) and the lists (they read only the caller's own).
    The partner API's holder binding (`NOT_VOUCHER_OWNER` with a bound end user)
    is a partner surface and is unchanged.
  - **Staff, tills and POS keys keep every answer** (they hold no CUSTOMER
    role, or hold the endpoint's staff role): a gate session or a SHOP_USER on
    transfer is still `NOT_VOUCHER_OWNER`; a till never reached that code.
  - **Residual, stated:** a customer redeeming a TAMPERED voucher of someone
    else still gets `403 BAD_SIGNATURE` (the signature check runs before the
    holder check); a tampered row needs a database write, so it is no practical
    oracle.
- **Metrics** (`config/DataExposureMetrics`, every series registered at 0):
  `loyalty.report.shop_points.phones{caller=staff|cashier|pos_key, outcome=whole|masked}`
  (`loyalty_report_shop_points_phones_total`) and
  `loyalty.voucher.not_owner_hidden{endpoint=redeem|transfer|viewed}`
  (`loyalty_voucher_not_owner_hidden_total`): a burst from one customer is
  someone probing codes or ids.
- **Not changed, reported (D4):** `POST /loyalty/partner/registrations` in
  `innbucks_validate` mode answers `newlyRegistered` / `projectionsPromoted` /
  `replay`, which tell any caller whether a number already used loyalty (the
  endpoint is `permitAll`, capped only by the gateway's IP limiter, and already
  answers 200 vs 401 for "is an InnBucks customer"). A partner API: left as is;
  dropping the fields is the owner's call.

**Rules not to break:** a new read that returns other people's phones decides
its reader through `AccessPolicy` and masks for a cashier; a POS-key-visible
change ships counted and switched off; a customer refusal about a voucher that
is not theirs uses the unknown voucher's exact answer, never a code of its own.

**What clients see:** the Foundry portal: a cashier's shop report shows masked
phones; every report's `byPhone` stops at 100 rows (page it), gains
`byPhoneTotal`. The Super app: someone else's voucher id or code is the unknown
404 on redeem and transfer, a 200 on mark-viewed. Tills, the partner voucher API
and the support portal: nothing (`PosGuideV26ShapeTest` and
`PosGuideV26ContractIT` pass unchanged), unless a host sets
`LOYALTY_SHOP_REPORT_MASK_FOR_POS_KEYS=true`.

**Deploy:** loyalty-service alone, no migration, no cell key needed. **Rollback:**
a clean `set image` (and reopens both leaks).

Pinned by `ShopReportPhonesTest` (each reader, the POS-key switch, the hourly
WARN, the series at 0), `ShopPointsReportPhonesIT` (the real chain and query: a
cashier masked, a POS key whole and counted, the order and paging, the 400s),
`ForeignVoucherAnswersTest` (transfer and mark-viewed, the holder and staff
unchanged, the decision), the updated `VoucherRedemptionGuardsTest`,
`VoucherServiceTest`, `VoucherViewedMarkTest`, `VoucherHolderResolutionTest`,
`VoucherTransferTest` and `ReportingServiceTest`.

## SUPER_ADMIN is never scoped out of a read (owner decision, 2026-09-30)

**Every GET answers SUPER_ADMIN for every merchant, shop and tenant** — it
oversees the platform, so a read that refuses or silently narrows it is a bug.
`TenantContext` and `MerchantAuthz` already exempt it; a new read keyed on a
token claim SUPER_ADMIN does not carry (`shopId`, `merchantId`, `orgId`, a
phone) must give it a way in rather than a 400 or an empty list:
`GET /transactions/my-shop` takes `?shopId=` from SUPER_ADMIN (shop staff stay
pinned to their token's shop), `GET /tenants/me` lists every tenant for it,
and the purchase-order shop pin exempts it. Still open by design: a
tenant-scoped GET needs `X-Tenant-Id` (there is no cross-tenant list), and a
detail read sent with the wrong tenant is 403 `CROSS_TENANT`.

## Read-only platform access (`loyalty-reports:read`)

**A holder of `loyalty-reports:read` reads what SUPER_ADMIN reads, in every
tenant and merchant, through GET endpoints only, and changes nothing.** It
exists for a developer account (`PRODUCT_OFFICER` + a custom role): Ticketize
treats that role as a read-only platform reader, and loyalty had no read-only
platform role at all (TENANT_ADMIN and PLATFORM_ADMIN can write). So it is a
permission, not a role. The code is PLATFORM scope in user-service's
`PermissionCatalog`; `security/ReportsPermissions` holds it and must stay
character-identical.

- **What it grants:** 34 GETs carry `or hasAuthority('loyalty-reports:read')`:
  every report under `/reports/**` except the customer-level ones, merchants,
  shops, rules and campaigns, invoices, tenants (list, the picker, members),
  `/transactions/my-shop?shopId=`, `GET /vouchers?status=`, and both rate
  histories. `ReadOnlyPlatformAccessTest.GRANTED` is the list; adding a GET to it
  is a decision, not a copied annotation.
- **What it never does:**
  - **No write.** `ReadOnlyPlatformAccessTest` walks every non-GET handler of
    every controller (method and class `@PreAuthorize`; a `@RequestMapping` with
    no method counts as a write) and fails if one names the permission.
  - **No voucher code.** A code is a bearer credential. The voucher list, every
    voucher report row, the detail, both CSV exports and the fraud feed (whose
    rows carry the REAL code of live vouchers: wrong merchant, not the
    assignee, a blocked holder) return `code: null` to a holder
    (`ReportsPermissions.codesWithheld()`). Nor can a holder rebuild one: the
    report's `q` skips the code column and `sort=code` is a 400 (FC-79).
    SUPER_ADMIN keeps codes: its `*` wildcard puts the permission in its token
    too, so "holds the permission" alone must never be the redaction test.
  - **No customer-level read.** `/reports/user/**`, `/reports/points/user/**`,
    `/users/{id}/transactions` and the by-phone voucher list stay closed: one
    person's activity is support work, which has its own logged surface. So
    does the till's order poll (`/vouchers/purchase/{ref}`, which carries the
    issued code).
- **The scope helpers widen on a GET or HEAD only** (`readsOnThisRequest`):
  `TenantContext` skips membership (resolution is unchanged: `X-Tenant-Id` is
  still required and validated), `MerchantAuthz.readableMerchants` is `null`
  and `callerMayRead` true, and `ReportingService.callerMaySeeMerchant` follows.
  On any other method, and outside a request, the permission widens nothing.
  So a write that ever let it through its `@PreAuthorize` would still meet
  every membership and ownership check.
- **Single-merchant reads use the read twins**,
  `requireCallerMayReadMerchant` / `requireCallerMayReadShop`: the reader on a
  GET, else exactly the write-side check. `requireCallerAdministersMerchant`,
  `requireCallerAccessesShop` and the services' role lists are untouched; a
  reader fails every one of them, whatever the method. Never call a read twin
  from a write path.
- **Foundry portal:** show the InnRewards tile when the session's `permissions`
  holds `loyalty-reports:read`, and hide every write button for that account.
- Pinned by `ReadOnlyPlatformAccessTest`, `ReadOnlyPlatformAccessSecurityTest`
  (real JWT, real chain), `TenantContextReadOnlyAccessTest`,
  `MerchantAuthzReadOnlyAccessTest`, `ReportsPermissionsTest` and
  `VoucherReportDtosWithoutCodeTest`.

## A cashier (SHOP_USER) can serve a customer, never take from one

**Owner decision (2026-09-29):** a customer at the till who sends a voucher to
a friend still gets their own copy of the code, and so does the friend. That is
the issue-path sender copy (V46) and it is unchanged. What changed is what the
till's own role can do. An audit of every endpoint a SHOP_USER token reaches
found four ways for a cashier to take value from customers or the merchant.
Each is now closed:

- **The by-phone voucher list hides codes from a cashier.**
  `GET /loyalty/vouchers/users/by-phone/{phone}/active` used to hand a
  SHOP_USER every live code of any phone in the tenant. Redeem is keyed by the
  code and accepts it from any till of the merchant, so a code a cashier could
  read was a voucher they could spend without the customer present. The list
  now comes back with `code: null` for them (`requireCallerMayListPhoneVouchers`
  → `PhoneVoucherView.WITHOUT_CODES`). The customer supplies the code at the
  till from their own WhatsApp, SMS or app, and that is what proves they are
  there. The owner of the phone is checked FIRST, by the PROVEN phone (FC-77):
  a cashier's account phone was typed by their supervisor, so a cashier looking
  up that number gets it without codes like any other; they see their own codes
  in the super app. Merchant and shop admins see the codes of their own
  merchants' vouchers only (FC-79, "Another merchant's voucher code is never
  shown").
- **Transfer is closed to SHOP_USER.** It re-points a voucher's rotated code at
  a phone the caller names, so a cashier could send any customer's voucher in
  the tenant to an accomplice. The holder transfers their own. An admin acting
  for them is merchant-pinned through `MerchantAuthz`, the same pin as issue
  and revoke, which was missing. They also cannot name their own phone
  (`403 STAFF_RECIPIENT`, fraud-recorded). `requireCallerMayViewVoucher` still
  lets SHOP_USER through for mark-viewed, which moves nothing. **Do not route
  transfer back through it.** Pinned by `VoucherTransferStaffTest`.
- **Guest checkout posts as `TYPED_PHONE`, not `CHECKOUT_S2S`.** A cashier
  types that phone. The S2S label exempted it from `SELF_EARN` /
  `STAFF_RECIPIENT`, so every sale a customer did not claim could be rung up
  to the cashier's own number or a colleague's. `REFERENCE_REQUIRED` is met by
  the server-generated `SHOP-<uuid>`. `ShopCheckoutService.checkout`'s 5-arg
  form (payment-service's internal checkout) is `CHECKOUT_S2S` and spends
  points only: it refuses a cash leg (see "The S2S shop checkout never earns").
  The endpoint also pins a caller whose token names a shop to THAT shop
  (`403 NOT_SHOP_MEMBER`), so a sale cannot land at a sibling branch where
  nobody reconciles it against the till.
- **QR consume refuses the issuing merchant's own staff.** A merchant QR is
  shown at the counter for the customer to scan. `QR_PRESENCE` skips the
  typed-phone guards on the premise that the scanner IS the customer, and
  nothing checked it. Consume now refuses two cases before the token is marked
  used. `SELF_EARN`: the caller's token is scoped to the QR's merchant.
  `STAFF_RECIPIENT`: the credited phone is in `StaffRegistry` for that merchant,
  which also catches the same person on a plain customer token. A refused scan
  leaves the QR for the customer. The same `EARN_SELF_BLOCK` /
  `EARN_STAFF_RECIPIENT_BLOCK` switches govern both guards. SHOP_USER also lost
  consume in `@PreAuthorize`: it credits the caller, and a till token has no
  reason to credit itself. Staff of a DIFFERENT merchant earn like anyone
  else. Pinned by `QrStaffSelfEarnTest`.

**Shop reads are scoped to the token, too.** A staff account has exactly one
shop (user-service `users.loyalty_shop_id` → the `shopId` claim) and one
merchant (`merchantId`). `GET /loyalty/shops` used to return the whole tenant to
a SHOP_ADMIN and 403 a SHOP_USER, so a till had no way to learn its own shop and
an admin's picker offered other merchants' outlets that every shop-scoped write
then refused. `ShopService.list` / `listForMerchant` / `getForCaller` now narrow
to the token's shop, else to its merchant; SUPER_ADMIN and claim-less callers
(MERCHANT_ADMIN, tenant roles) are unchanged, and SHOP_USER may call the list
and `GET /{id}`. **`ShopService.get` stays unscoped on purpose** — guest checkout
reads through it and applies its own `SHOP_NOT_OWNED` / `NOT_SHOP_MEMBER`
checks, whose codes a scoped read would change. Pinned by `ShopCallerScopeTest`.
**The shop WRITES are gated the same way** (create, bulk-upload, update,
activate, deactivate). They used to check the tenant only, so any SHOP_ADMIN or
MERCHANT_ADMIN could add outlets to, rename, or switch off another merchant's
shop — and an inactive shop refuses guest checkout. `ShopService` now uses
`RuleAdminService`'s tier: SUPER_ADMIN / PLATFORM_ADMIN / TENANT_ADMIN keep
tenant-wide reach; everyone else goes through `MerchantAuthz`
(`requireCallerAdministersMerchant` for the merchant-keyed writes,
`requireCallerAccessesShop` for the shop-keyed ones), so a SHOP_ADMIN is pinned
to its token's merchant and shop and a MERCHANT_ADMIN to its organization's
merchants. **Don't delegate to MerchantAuthz wholesale**: it exempts only
SUPER_ADMIN and would 403 a TENANT_ADMIN in their own tenant. Pinned by
`ShopWriteAuthzTest`.

**Still open, deliberately:**
- A cashier can still ring a fake cash sale up to an ACCOMPLICE's phone who is
  not staff. That is inherent to a typed phone. The durable fix is
  reconciliation against the till's real sales, and a server-generated
  reference cannot provide it. Phase 3's receipt-claim channel is the intended
  answer.
- Guest checkout's `walletBalanceAfter` still tells the cashier any typed
  phone's balance. That is disclosure, not theft, and the POS displays it.
- A MERCHANT_ADMIN on guest checkout is still bounded by tenant only, not by
  organization.
- **A points burn needs no proof that the customer is present** (since the V58
  cashier-burn decision below). A voucher redeem does — the customer reads out
  the code — but `POST /loyalty/redeem` takes only an account: by `userId`
  (which guest checkout's `loyaltyUserId` hands any till for any typed phone,
  creating the projection if needed) and, since 2026-10, by phone directly. And
  the wallet is ONE pool per phone across the whole super-app, so a cashier in
  any program can burn a customer's points earned in every program: earn (or
  guest-checkout) a cent to the phone to create the local projection, then burn.
  The only controls are attribution (`posted_by`, the till's `shop_id` on the
  row) and the customer's after-commit burn SMS. **The presence factor is built
  (2026-12-09, "The customer must be present at the till" below) and enforced
  only once a cell turns `LOYALTY_TILL_REQUIRE_PRESENCE` on**; until then this
  stays open. A per-cashier burn ceiling is still an owner decision, not built.

## Till flows: cashier burn, shop-staff membership, QR shop + status (V58)

**Owner decision (2026-10): a cashier (SHOP_USER) may burn a customer's points
at the till.** Three gaps stopped a POS till working end to end; all closed
together.

- **Burn — `POST /loyalty/redeem`.** The path used `requireCallerOwnsOrIsAdmin`
  (SUPER_ADMIN / MERCHANT_ADMIN / SHOP_ADMIN only), so every cashier burn was
  `403 NOT_WALLET_OWNER` — and `TransactionControllerSecurityTest` mocked the
  service, so nothing noticed. It now uses `UserService.requireCallerMayRedeemFor`
  (owner, or SUPER_ADMIN / MERCHANT_ADMIN / SHOP_ADMIN / SHOP_USER), **on the
  redemption path only**: `requireCallerOwnsOrIsAdmin` is unchanged, so a cashier
  gains no other read (`/users/{id}/transactions` stays shut) and transfer stays
  strict. **Every caller that is not a plain customer** (`CallerDetails.isPlainCustomer`,
  the role-set-equality rule `TenantContext` uses) then passes
  `MerchantAuthz.requireCallerAdministersMerchant` — shop staff by their token
  `merchantId` (which the controller already prefers over the body), a merchant
  admin by organization, SUPER_ADMIN exempt — AFTER `requireMerchant` and BEFORE
  `requireSpendable`, so a refused caller never triggers the eligibility check or
  reads `USER_PENDING`. A mixed CUSTOMER+staff token is staff, so it is pinned even
  on its own wallet. The REDEMPTION row carries the caller's token `shopId` on the
  JWT path only (S2S burns keep their own attribution), so burns appear in
  `/transactions/my-shop`. Pinned by `CashierRedemptionTest` and `TillCashierFlowsIT`.
- **The burn takes the PHONE a till has (`assigneePhone`, owner decision 2026-10).**
  A till has no plain phone → `userId` lookup (the earn response carries none),
  so a `@NotNull userId` made the cashier burn impractical. **This is usability,
  not new reach**: a cashier could already get any typed phone's id from guest
  checkout's `loyaltyUserId` (which creates the projection if needed) and burn by
  it, so never read `userId` as an access-control boundary on this endpoint (see
  "Still open" in the cashier section above). `RedemptionRequest` now takes
  EXACTLY ONE of `userId` / `assigneePhone` — the earn's names, and its
  `400 RECIPIENT_REQUIRED` "supply exactly one of userId or assigneePhone" (a
  blank phone counts as absent). The phone resolves through
  `UserService.requireByPhone` (tenant-scoped, any spelling; unparseable is
  `400 BAD_PHONE`) and **never creates** — an unknown phone is `404`, because a
  burn spends what an account holds and minting a PENDING row would enrol
  whatever number a till mistyped. **Do not route it through
  `findOrCreatePending`.** It resolves where the `userId` path resolves, so every
  gate after it — `requireCallerMayRedeemFor`, the merchant pin, the spend gate
  and the `EligibilityDeferral` replay (which re-runs the request and so
  re-resolves the phone), the notification, the shop stamp — runs unchanged on
  the resolved account. One addition: a CUSTOMER naming a phone that is not
  their own is refused `NOT_WALLET_OWNER` BEFORE the lookup
  (`requireCallerMayRedeemForPhone`, which `requireCallerMayRedeemFor` delegates
  to), so 404-vs-403 never tells a customer whether someone else's number is
  enrolled in a program. Staff are admitted by role either way. **Accepted,
  unmonitored:** for staff the burn is a per-phone probe of their own tenant —
  `404` (no account here), `USER_PENDING` / `USER_BLOCKED` / `USER_INACTIVE`,
  or `INSUFFICIENT_FUNDS` for an over-large `points` — that leaves no ledger
  row, log line or metric (a refused burn rolls back). Shop and merchant admins
  already read more (the id and the balance) from
  `GET /reports/user/phone/{phone}`; what is new is that a SHOP_USER can probe
  too, and that nothing records it. A till needs the 404, so it stays;
  observing it (a refusal counter by reason) is a separate decision.
  In-process callers (shop checkout, the ticketing burn, the public test
  surface) keep addressing the account by id through the existing constructors;
  the 7-arg one only keeps the pre-phone canonical shape compiling. Pinned by
  `PhoneKeyedRedemptionTest`, `RedemptionServiceTest`, `PhoneKeyedBurnIT` and
  `EligibilityDeferralIT`.
- **A replayed redemption belongs to the customer it debited** — and, since
  FC-78, to the till that wrote it: the same caller, the same shop, or, for a
  token with no shop, a burn a business or staff token wrote (`posted_by_staff`,
  V74; section "A till's reference is the till's own" below). A repeat with the
  same `(merchant, reference)` replays the original — but it used to answer with
  the REQUEST's account's balance without ever comparing it with the stored
  REDEMPTION's `userId`, so a staff caller could resend a known reference with
  any spendable account at its merchant and read that customer's balance with no
  debit; with the phone-keyed burn that became a phone → balance oracle at every
  till. A different account is now `409 DUPLICATE_REFERENCE` ("transaction with
  this merchant reference already exists", the earn's message), refused before
  any wallet is read; the same account replays as before, by id or by phone. It
  lives in `redeemPoints`, so it binds EVERY caller — the public staging
  `/customers/{phone}/points/redeem` included (a reference reused for another
  phone there is the same 409). A double-tap race lost to ANOTHER customer's
  redemption retries once into that same 409, never the winner's replay. **The
  check must stay ahead of the balance read.** Deliberately NOT compared:
  points/amount. A same-customer resend asking for a different amount replays
  the original, because the stored row holds the debit COMPUTED from the request
  (amount → USD at the FX rate then in force → whole points), not the request
  itself — comparing it would refuse an honest retry after a rate move. Refusing
  a genuinely different resend needs a stored request fingerprint, which is a
  separate change. **Also not checked, pre-existing:** the original's `status`.
  A burn since REVERSED (its points credited back) still replays as a 200
  "Points redeemed successfully" carrying the reversed `transactionId` and
  nothing debited — so a till re-sending that receipt's reference gives the
  discount for free. Whether to refuse it (409, or a dedicated code) is an
  owner decision. Pinned by `RedemptionServiceTest`,
  `RedemptionServiceIdempotentRetryTest`, `PhoneKeyedRedemptionTest` and
  `PhoneKeyedBurnIT`.
- **Shop staff are tenant members by MERCHANT.** `tenant_members` has no writer
  that can add a cashier, so every tenant-scoped till call was a 403.
  `TenantContext` now admits a SHOP_USER / SHOP_ADMIN whose `merchantId` claim
  names a merchant of the tenant, after the organization path and before
  `tenant_members`. Role-gated (a merchant claim on any other token is not a way
  in), and `TenantCachedLookup.merchantBelongsTo` is **never cached**, like
  `organizationOwnsMerchantIn`. Pinned by `TenantContextShopStaffMembershipTest`.
- **QR earns belong to the ISSUING shop.** Consume used the scanner's shop claim —
  a customer's, i.e. none — so every QR earn had `shop_id` NULL. V58 adds
  `qr_tokens.shop_id` (stamped from the issuer's claim, merchant QRs only) and
  consume posts through `TransactionService.postForShop` (explicit shop, keeps the
  earn alert — the 5-arg `post` does NOT notify). Never take the shop from the
  scanner. V58 also records `transaction_id` / `points_awarded` at consume.
- **`POST /loyalty/qr/status`** (`{ "token" }` in the BODY — a token is a
  consumable credential, never put it in a URL) returns
  `{status: PENDING|CONSUMED|EXPIRED, expiresAt, consumedAt, transactionId, pointsAwarded}`.
  CONSUMED wins over EXPIRED; EXPIRED uses consume's own `isAfter` test. A merchant
  QR is visible to whoever `MerchantAuthz` admits for its merchant (any till of
  it); a transfer QR to its sender only, strictly. Unknown, other-tenant and
  not-yours are ONE answer — consume's `404 NOT_FOUND` "This QR code is invalid or
  has expired." — so it is no existence oracle. Pinned by
  `QrShopAttributionAndStatusTest` and `TillCashierFlowsIT`.
- **A QR's amount is signed at the column's scale.** `qr_tokens.amount` is
  NUMERIC(19,4) and the signature covers the amount's plain string, so an amount
  sent as `40.00` was signed "40.00", read back at consume as "40.0000", and
  every such QR was refused `403 BAD_SIGNATURE` — no merchant QR whose amount
  did not carry exactly four decimals could ever be scanned. Issue now stores and
  signs `setScale(4)` (more than four decimals is `400 INVALID_AMOUNT`). A new
  value in the signed payload must be normalised to what the database hands
  back. Pinned by `QrAmountScaleSignatureTest` and `TillCashierFlowsIT`.
- **Not changed:** `POST /loyalty/qr/issue` still excludes SHOP_USER (a merchant QR
  mints points, so a till's QR is issued by its SHOP_ADMIN); SELF_EARN /
  STAFF_RECIPIENT consume guards are untouched.

## Split checkout at the till: cash and points in one call

**A customer can pay part of a bill in cash (or card) and part with points.**
`POST /loyalty/shops/{shopId}/guest-checkout` takes `cashAmount` and/or
`pointsValue` (money paid with points, e.g. `5.00` = $5 off), plus optional
`currency`, `transactionType` (`PURCHASE` | `CARD_PAYMENT`, for the cash part)
and `reference`. `ShopCheckoutService.tillCheckout` runs it; the S2S
`checkout` used by payment-service spends points only (next section).

## The S2S shop checkout never earns (2026-10-22)

**`POST /loyalty/internal/shop-checkout` (payment-service's
`/payments/shop-checkout`) spends a customer's points and refuses a positive
`cashAmount` with `400 CASH_EARN_NOT_ACCEPTED`.** Its cash amount is whatever
the customer typed into their own session: payment-service collects nothing
and no till records the sale, so earning on it credited points for money
nobody saw. `CHECKOUT_S2S` skipped the earn guards on the premise that the
phone came from a real payment; on this path no payment exists.

- **Cash earns only where the shop vouches for the sale**: the till's guest
  checkout (`tillCheckout`, `TYPED_PHONE`, a cashier records it) and a merchant
  QR (`QR_PRESENCE`, issued by the shop). Do not reopen a cash earn on the S2S
  path without something that proves the money moved, such as a COMPLETED
  payment-service payment loyalty re-reads and binds one-to-one to the earn.
- **The refusal is in `ShopCheckoutService.doCheckout`, keyed on the channel**,
  right after the amount check and before any row is read or written. The
  6-arg `checkout` with another channel and `tillCheckout` are unchanged.
- payment-service refuses `CASH` and `CASH_AND_POINTS` at its own edge too
  (ticketing-system), so either service can deploy first: an old
  payment-service forwarding cash gets this 400 passed through.
- Pinned by `ShopCheckoutServiceTest` (`checkout_s2s*`) and
  `InternalMerchantLookupControllerSecurityTest`. `ConcurrentShopCheckoutIT`
  now drives the concurrent-earn races through `tillCheckout`.

- **The points part is burned FIRST**, so points earned on this sale's cash can
  never pay for the same sale. Don't reorder the legs.
- **The burn is `redeemPoints(..., enforceCallerOwnership = true)`**, exactly
  the `POST /loyalty/redeem` checks: an existing account (404, a burn never
  creates one), the caller's merchant, the spend gate (`USER_PENDING`), the
  balance (`INSUFFICIENT_FUNDS`). A cash-only checkout still needs no account.
- **Both legs share one transaction.** A refused earn (`SELF_EARN`,
  `STAFF_RECIPIENT`) rolls the burn back. `TillSplitCheckoutIT` pins it against
  real Postgres.
- **`reference` is the idempotency key for both legs** (the burn stores
  `reference + ":redeem"`). A resend for the same customer from the same till
  (the same caller, or another key, login or merchant admin at the same shop:
  the token's shop, else the one in the URL) returns the
  original checkout with `replayed: true`, moves nothing and sends no second
  message; another customer, another shop, or a row that is not a checkout's own
  leg gets `409 DUPLICATE_REFERENCE` (FC-78, below). With no reference the server
  generates one (`SHOP-<uuid>`), so a resend is a second sale.
- **Both rows carry the path's shop**, including a merchant or super admin's
  burn, which has no shop on its token.

## The till's balance lookup, and POS keys refunding their own sales

**`POST /loyalty/shops/{shopId}/balance-lookup` (`{ "phoneNumber" }`) tells a
till what a customer can pay with points there, before the checkout.**
`TillBalanceService`. Same roles and shop pin as guest checkout: both go
through `ShopController.requireTillShop`, so they cannot drift (including the
merchant admin's ownership check, FC-93, below).

- **Read-only, deliberately.** It never creates a projection or a wallet and
  never calls `spendabilityOf`, which heals and can register a phone through
  the InnBucks directory. A PENDING row is reported through the side-effect-free
  `isRegistrationPending` (a registered phone's stale row reads ACTIVE, since
  the burn heals it). A phone with no account here is `points: 0`,
  `accountStatus: NONE`, never a 404, so the endpoint is no directory of
  customers.
- **`points` is the MAIN wallet, not the total.** The burn debits MAIN only
  (`RedemptionService` → `walletService.mainWallet`), so counting pockets
  would promise points the checkout cannot spend.
- **`pointsValue` ("use all") can never overshoot.** It is the largest cent
  amount whose burn, through the same local → USD → whole-points conversion
  (`fx.toBase`, `rates.pointsFor` HALF_UP), needs no more than the balance:
  the first estimate is rounded down and stepped down a cent at a time until it
  fits. A till that sends it back is never refused `INSUFFICIENT_FUNDS` for a
  rounding cent. `TillBalanceServiceTest` pins an FX round trip that comes back
  one cent heavy.
- The phone is in the BODY (URL logs), the response is `no-store`, and
  `loyalty.till.balance_lookup{outcome=found|none}` is registered at 0: many
  `none` from one till is someone working through numbers. A per-caller
  ceiling is the next step if that ever shows up.

**A POS API key may reverse its own sales** (`POST /loyalty/transactions/{id}/reverse`).
A key's till token is a SHOP_USER, and reversals are a supervisor's, so a POS
backend could not refund through the API. `TillReversalGuard`, before
`TransactionService.reverse`:
- **A POS key is recognised by shape, not by a role:** subject
  `pos-key:<id>` AND `userUuid` = that id AND SHOP_USER
  (`CallerDetails.isPosApiKey`, ticketing V51's mint). A person's subject is an
  email or a phone, and a token whose subject names a key but whose `userUuid`
  does not match is treated as a person.
- **A key reverses only a PURCHASE / CARD_PAYMENT / REDEMPTION that it posted**
  (`posted_by` = the key id), within `loyalty.pos.reversal-window-days`
  (default 30): else `403 REVERSAL_NOT_PERMITTED` / `REVERSAL_WINDOW_PASSED`.
  It cannot reverse a reversal (undoing a refund is a supervisor's call). A
  missing, other-tenant or other-merchant row is left to `reverse`, which
  answers it as always (404 / CROSS_TENANT / WRONG_MERCHANT).
- **A cashier signed in as a person is still refused**, now as
  `403 REVERSAL_NOT_PERMITTED` from `requireMayReverse`, which runs before the
  tenant is resolved. SHOP_USER is in the endpoint's `@PreAuthorize` only so a
  key's token reaches the guard.
- The guard reads `posted_by`, `created_at` and the type before `reverse` takes
  its row lock: none of them changes after the row is written, so no race.
  `loyalty.till.pos_key_reversal{outcome}` counts allowed / not_own / too_old.
- Pinned by `TillBalanceAndPosReversalIT` (real JWTs and Postgres).

## A merchant admin uses the till only at its own business's shops (FC-93, 2026-12-08)

**A caller whose token names neither a merchant nor a shop must administer the
shop's merchant (`MerchantAuthz.requireCallerAdministersMerchant`) before
`POST /loyalty/shops/{shopId}/guest-checkout` or `/balance-lookup` reads or
writes anything about a customer.** `ShopController.requireTillShop` used to
load the shop in the caller's tenant and pin only a token with a `merchantId` or
`shopId` claim. A MERCHANT_ADMIN carries neither (it acts for its organization),
and a tenant can hold merchants of several businesses (see "Tenant-wide reports
are narrowed"). So business A's admin, at business B's shop, read any phone's
points and account status, and ran a cash-only checkout that credited points B
is invoiced for: only a checkout with a points part reached the burn's own
merchant check. Owner's go, 2026-12-08.

- **Who is checked, and how:**
  - a token with NEITHER claim: a MERCHANT_ADMIN passes for a merchant its
    organization owns, else `403 NOT_MERCHANT_OWNER` "You can only act on
    merchants you administer."; SUPER_ADMIN is exempt inside `MerchantAuthz`;
    an unowned merchant (`organization_id IS NULL`) is SUPER_ADMIN's only, as
    everywhere else; a merchant admin acting for no organization is refused;
  - a shop-staff token with no claims (a SHOP_ADMIN or SHOP_USER whose
    user-service row carries no loyalty merchant) is refused the same way. It
    used to reach every shop of the tenant;
  - a token WITH a claim (a merchant-wide POS key, a store key, a cashier, a
    supervisor, a promoted shop admin) keeps today's pins and codes exactly
    (`SHOP_NOT_OWNED`, `NOT_SHOP_MEMBER`) and costs no extra query.
- **The check comes before anything else in the handler**: no customer read, no
  staff-registry pre-load, no checkout, no balance. The 404 for an unknown shop
  still comes first (the shop is loaded to learn its merchant).
- **A brand tenant run by one business sees no difference**: its admin's
  organization owns every merchant under the brand. A till acting on its own
  merchant's shops sees no difference either, so POS guide v2.4 is unchanged; its
  §1.2 already says a MERCHANT_ADMIN may only name merchants its business owns
  (`NOT_MERCHANT_OWNER`).
- **The other till endpoints were already scoped, and stay as they are:**
  `POST /loyalty/transactions` (the controller), `POST /loyalty/transactions/{id}/reverse`
  (`TransactionService.doReverse`), `POST /loyalty/redeem` (`RedemptionService`),
  `POST /loyalty/vouchers/redeem` (`requireMayRedeemAt` on the staff path),
  `POST /loyalty/vouchers/{id}/revoke`, `POST /loyalty/qr/issue` and
  `/qr/status` (`QrService`), `GET /loyalty/transactions/my-shop?shopId=`
  (`requireCallerMayReadShop`), voucher issue, purchase and lists. The rest
  take no shop or merchant (`by-phone/{phone}/active`, `codes/{code}/viewed`,
  `redemption-rate`). **A new till endpoint that takes a shop or merchant from
  the URL or body goes through `requireTillShop` or `MerchantAuthz` too.**
- **The shop metadata reads were narrowed afterwards, by FC-96 (2026-12-09):**
  `GET /loyalty/shops` lists a merchant admin only its own business's shops, and
  `GET /loyalty/shops/{id}` and `/loyalty/shops/by-merchant/{merchantId}` refuse
  another business's shop or merchant with `403 NOT_MERCHANT_OWNER` ("Review
  follow-ups", item 2). This line used to say they still showed every shop of the
  tenant; that stopped being true with FC-96.
- **Deploy:** loyalty-service alone, no migration. Before it, check
  `SELECT count(*) FROM merchants WHERE organization_id IS NULL;`: a merchant
  admin using the till at such a merchant's shop is refused from now on, as it
  already is on every other merchant-admin write there. Rollback is a clean
  `set image` (and reopens the hole).
- Pinned by `TillShopMerchantScopeTest` (the real `MerchantAuthz`, every token
  shape), `ShopControllerSecurityTest` (`merchant_admin_*`, the real chain) and
  `TillMerchantShopScopeIT` (real JWTs and Postgres; fails on the old code with
  a 201 at the other business's shop).

## The customer must be present at the till: presence codes (2026-12-09)

**A signed-in Super app customer asks for a short-lived presence code
(`POST /loyalty/users/me/presence-code`); a till sends it as `presenceCode` in
place of the phone on the balance lookup, the points burn and the checkout.**
Security item #14, owner's go 2026-12-09 ("implement", no Jira ticket). Before
it, any till (a POS key, a cashier) read any number's balance and burned its
points by TYPING the phone: the burn needed no proof the customer was there
(the "Still open" bullet under "A cashier can serve a customer").

- **The code** (`service/PresenceCodeService`): two spellings of one code, the
  QR payload `IBPC1.` + 128 random bits (base64url, 22 characters) and a 6-digit
  number the customer reads out. Lives `LOYALTY_TILL_PRESENCE_CODE_TTL` (PT2M;
  30 s to 10 min, refused at boot outside). **One live code per customer**: a new
  one deletes the old record and its two indexes in the same script.
  Optional `X-Tenant-Id` / `X-Tenant-Code` on issue limits it to that brand;
  without one it works at any brand's till (`TenantContext.optionalTenantId`: a
  header that is sent is resolved and checked, never ignored).
- **Only keyed HMACs in Redis**, under a SUB-KEY of `loyalty.qr.secret`
  (`HMAC(qrSecret, "innbucks-loyalty:presence-code:v1")`): never a bare hash,
  which a million guesses reverse for 6 digits. Keys
  `loyalty:presence:c:<hmac(phone)>` (hash: phone, tenant, num, qr, state,
  till, ref, token), `:n:<hmac(number)>` and `:q:<hmac(qr)>` (both → the phone's
  HMAC). The record holds the phone (what a code resolves to) and the HMAC of the
  till that used it, never the code. **All three are written by ONE Lua script
  with the same `PX`**; every later write is an `HSET` on an existing record
  (keeps its TTL), and every writing script checks the record exists first, so
  no script can create a key without a TTL (`noeviction` rule). No new secret.
- **Life of a code** (`RESOLVE_SCRIPT`, `FINISH_SCRIPT`):
  - **LIVE**: the FIRST till that presents it (lookup or spend) is BOUND to it:
    no other till can use it. The till is the caller's account (a POS key's
    id, a cashier's login; else the token subject), never a request field.
  - **A balance lookup does not use it up**, so a till looks up and then charges
    on one scan. It answers only a LIVE code for its bound till.
  - **SPENDING**: a burn or checkout holds it. A concurrent spend of the same
    code is a miss, unless it carries the same reference (a retry of the same
    sale, which the reference itself dedups). **Single use under concurrency** is
    the script's state change, pinned with 24 threads.
  - **SPENT** when the spend succeeds; a spend that FAILED (insufficient funds,
    USER_PENDING, another merchant) puts it back to LIVE, and **unbinds it if
    that spend bound it**, so a till then refused cannot hold the customer's code.
  - **A spent code replays only for the same till with the same reference**: a
    till that lost the response retries exactly as with a phone (the reference
    idempotency answers it). A server-generated checkout reference never replays.
  - Wrong, expired, used, another tenant's or another till's: **one opaque
    `403 PRESENCE_CODE_INVALID`** "This presence code is not valid. Ask the
    customer to show a new one."
- **Wrong codes are locked out per TILL and per OUTLET**
  (`service/PresenceCodeGuard`): 5 wrong codes from one till
  (`LOYALTY_TILL_PRESENCE_TILL_MAX_FAILURES`) or 20 at one shop
  (`..._OUTLET_MAX_FAILURES`; a burn whose till names no shop counts under its
  merchant) within 15 minutes (`..._GUARD_WINDOW`) lock presence codes there for
  30 (`..._GUARD_LOCK_DURATION`): `429 PRESENCE_ATTEMPTS_LOCKED` with
  `Retry-After` and `data.retryAfterSeconds` (its own `GlobalExceptionHandler`
  method). **The voucher guard's machinery, reused, not copied**: its
  `ADMIT_SCRIPT` / `MISS_SCRIPT` (reservation before the lookup, every key with a
  TTL) and its in-memory `FallbackStore` when Redis is down, under the prefix
  `loyalty:presence-guard:{<sha256 ref>}:*`. Manual unlock as in the voucher
  runbook (`printf 'till:<account id>' | sha256sum | cut -c1-32`, or
  `shop:<uuid>`). The outlet lock is a deliberate DoS trade: one bad cashier can
  stop a shop's codes for 30 minutes; with the switch off the phone form still
  works.
- **Who may present one: `AccessPolicy.mayPresentPresenceCode()`** (new
  `@Decision`): SUPER_ADMIN, MERCHANT_ADMIN, SHOP_ADMIN, SHOP_USER, never a plain
  customer (`403 PRESENCE_CODE_TILL_ONLY` on `/loyalty/redeem`). The issue
  endpoint reaches `AccessPolicy.ownedPhone()`: a staff, business or gate token
  is `400 NO_PHONE_CLAIM` whatever phone it carries (FC-77).
- **Where the code is resolved, and in what order:**
  - balance lookup and checkout: AFTER `requireTillShop`, so a till that may not
    use the shop never touches (or binds) a code; the resolved phone replaces the
    typed one for everything after it (earn guards, burn, notifier);
  - burn: in the controller, before `EligibilityDeferral` (whose replay re-runs
    the request, which then carries the resolved phone as `assigneePhone`), and
    the service then runs every check exactly as on `assigneePhone`;
  - **exactly one way to name the customer**: phone and code together is
    `400 RECIPIENT_REQUIRED` ("supply exactly one of phoneNumber or presenceCode";
    on the burn "supply exactly one of userId, assigneePhone or presenceCode").
- **Additive, byte for byte, until the switch.** `phoneNumber` lost its
  `@NotBlank` (it is optional when a code is sent); `CustomerAtTill.PhoneOrPresenceCode`,
  a class-level constraint, reports a missing phone on `phoneNumber` with
  `@NotBlank`'s own message, so `{}` still answers
  `data.phoneNumber = "must not be blank"`. The records gained `presenceCode` as
  their LAST component and keep their old constructors. `PosGuideV26ShapeTest`
  and `PosGuideV26ContractIT` pass untouched. Redis unavailable: a code is
  `503 PRESENCE_UNAVAILABLE` (no in-memory fallback for a credential); the phone
  form never touches Redis.
- **The switch, `LOYALTY_TILL_REQUIRE_PRESENCE` (default false, enabled
  NOWHERE): the POS guide v3.0 cut-over.** On, a till's balance lookup by phone,
  its burn by `userId` or `assigneePhone`, and a checkout with a points part by
  phone are `400 PRESENCE_CODE_REQUIRED`. A cash-only checkout and a customer's
  own burn are unaffected. **Turn it on per cell only once
  `loyalty.till.phone_form{outcome=allowed}` has read 0 there for a while**
  (every till moved to codes), after a v3.0 guide has gone to every integrator
  (GAAP). It is not a deploy setting to flip for a test.
- **Metrics** (registered at 0): `loyalty.presence.code{outcome=issued|looked_up|spent|replayed|refused|locked|unavailable}`
  and `loyalty.till.phone_form{endpoint=balance_lookup|guest_checkout|redeem, outcome=allowed|refused}`.
  A run of `refused` or any `locked` from one till is someone guessing.
- **Residuals, stated:** a cash-only checkout by phone still returns
  `walletBalanceAfter` for any typed number (disclosure, open since V58), even
  with the switch on; the 6-digit spelling is guessable by design (the lockout is
  its bound: an outlet tries at most 20 in 15 minutes against however many codes
  are live); a SPENT that cannot be written (Redis down after the sale) leaves the
  code usable by the same till until its TTL (logged); the gateway route is
  unchanged (`/loyalty/**` already covers the new path).
- **Rules not to break:** never store or log a code or its bare hash; every new
  presence key is written by a script that sets its TTL, or is an `HSET` on an
  existing record; a code is resolved only after the endpoint's own shop and
  merchant checks; a new till endpoint that takes a customer's phone accepts
  `presenceCode` the same way and counts its phone form.
- **Deploy:** loyalty-service alone. No migration, no new secret, no config
  required (every key has a default; the switch defaults off). The Super app
  needs the new endpoint before any till can use codes; tills need nothing until
  v3.0. Rollback is a clean `set image`: the old image ignores `presenceCode`
  (Jackson drops unknown fields), so a till sending only a code would then get
  the old `400 data.phoneNumber` — roll back before integrators depend on it, or
  not at all. Redis keys expire on their own within minutes.
- Pinned by `PresenceCodeServiceTest` (keyed hashes, TTL handed to the script,
  clash retry, 503s, no Redis call for a malformed code), `TillPresenceTest` (who,
  the opaque refusal, the per-till and per-shop locks, the switch, finishing,
  metrics at 0), `PresenceCodeRedisIT` (real Redis: TTLs on every key, nothing in
  the keyspace names a phone or code, replace, bind, single use under 24 threads,
  replay, release and unbind, expiry, the guard's keys), `TillPresenceEndpointsTest`
  (both forms on all three till endpoints and the issue endpoint),
  `TillPresenceSecurityTest` (the real chain with the test profile's no-Redis: the
  unchanged validation answer, five wrong codes then the 429 on the in-memory
  lockout, the issue endpoint per token and its 503) and
  `AccessPolicyPresenceCodeTest`. `TillPresenceSecurityTest` declares exactly
  `ShopControllerSecurityTest`'s `@MockitoBean`s on purpose: a new mock set is a
  new cached Spring context with its own pool, and one more context took the
  shared test Postgres past `max_connections` ("too many clients already" in
  `VoucherControllerSecurityTest`). A new `@SpringBootTest` reuses an existing
  mock set where it can.

## A till's reference is the till's own: no customer can plant one (FC-78, 2026-12-08)

**`(merchant_id, reference)` is the till's idempotency key. Only the till that
wrote a row (the same caller, a caller of the same shop, or, for a till whose
token names no shop, any business or staff token's row) may have it replayed,
and a customer's own strings never enter that namespace.** Before this, a customer could write into it, and the till's replay
trusted whatever it found there:

- A plain customer calls `POST /loyalty/redeem` at any merchant of their tenant
  (a customer is not pinned to a merchant) for a cent, or an amount that rounds
  to 0.0000 points, with `reference` = the till's NEXT receipt number (they are
  sequential). The till's real burn for that receipt then "replayed": 200
  "Points redeemed", the customer's `transactionId`, nothing debited. Every visit.
- The same burn under `<receipt>:redeem` made the till's guest checkout answer
  `replayed: true` with neither leg run, so the points part was free. A QR earn or
  a transfer note of the customer's under `<receipt>` did the same (the replay
  accepted any non-REDEMPTION type for the earn leg).
- A transfer `reason` (stored as both legs' `reference`), a QR scanner's
  `reference`, or a customer's redeem reference made ANOTHER customer's till earn
  a 409, which the POS guide tells a till to treat as "already landed": that
  customer silently earned nothing. Or a burn a 409.

**The fix (owner's go on the outline, 2026-12-08).** One additive migration
(V74, below); the `reference` column, its index and every response field a till
reads are unchanged, and nothing in POS guide v2.4 changes.

1. **A replay answers only the till that wrote the row**
   (`MerchantReferences.replayableByCaller`), for the same customer as before:
   - **the same poster** (`postedByCaller`: the row's `posted_by` equals the
     caller's `userUuid`; NULL equals NULL, which is the service-to-service
     paths). A POS key's tokens all carry the key's id, a cashier's their account;
   - **or the same shop** (`atCallersShop`: the row's non-null `shop_id` equals
     the `shopId` on the caller's token). **This half is load-bearing (owner
     review, 2026-12-08):** POS guide v2.4 §2.4 says that during a key rotation
     "both work in between", so a retry can go out under the new key, or under
     another cashier's login at the same till. A 409 there would be read, per
     §6.4, as "nothing was debited, use a new reference" for a burn that DID
     debit: the till would burn twice. A customer's row never carries a shop
     (their token has none), so a planted row still never replays for a till;
   - **or, for a caller whose token names NO shop, a row a business or staff
     token wrote** (`staffWrittenForShoplessCaller`: the row's
     `posted_by_staff` is TRUE). That caller is a merchant-wide POS key that
     named no shop (§2.2), a MERCHANT_ADMIN or SUPER_ADMIN (§6.4), and its burn
     rows have `shop_id` NULL, so neither half above matched a retry under a
     rotated key or by another admin: a 409, and a double burn when the till
     followed §6.4. **Owner decision (2026-12-08): close it without changing the
     guide** (so not "a merchant key must name a shop"), and never accept a
     possible double debit. The burn has already refused a caller that does not
     administer or work for the merchant (`requireCallerAdministersMerchant`), so
     a TRUE row there is one of that merchant's own tills, staff, or InnBucks.
     A caller with a shop on its token keeps the shop rule, marker or not.

   Applied to the burn replay (`RedemptionService`, all three halves), the
   checkout replay (`ShopCheckoutService.replay`: the earn leg PURCHASE or
   CARD_PAYMENT, the burn leg REDEMPTION, the only types a checkout writes; same
   poster, or same SHOP, where the shop is the token's, else the one in the URL,
   because both legs of every checkout carry the URL's and a token with a shop
   may only check out there (`requireTillShop`). No marker half: a checkout
   always has its shop, and another shop's checkout under the receipt is a 409.
   By shop the earn leg must also be `TYPED_PHONE`, because a QR earn carries the
   shop that ISSUED the QR and, before this fix, a reference its scanning
   customer chose) and the
   ticketing earn replay (`TicketingLoyaltyService.earn`: an earn, for the same
   phone's account, same poster; its rows carry no shop, so there is no shop
   half there). A mismatch is the existing `409 DUPLICATE_REFERENCE` "transaction
   with this merchant reference already exists", never a new code.

   Which till rows carry a shop: a burn stamps the token's `shopId`
   (`RedemptionService`, JWT path), so a shop key, a merchant key's token that
   names a shop, SHOP_USER and SHOP_ADMIN (user-service always gives shop staff a
   shop) all do. Both checkout legs always carry the path's shop.
2. **A customer's own string is stored as `C:<loyalty user id>:<value>`**
   (`MerchantReferences.customerScoped`: readable up to 61 characters, else
   `C:<id>:#` + the value's SHA-256 in base64url, 83 characters, so it always
   fits the VARCHAR(100)). It covers a plain customer's redeem `reference`
   (`CallerDetails.isPlainCustomer()` on the JWT path, the public-test surface
   included), the `reason` stored in place of a missing reference, and every QR
   scanner's `reference` (always the scanner's, whatever their role: it is never
   the issuing merchant's). The customer's own retry finds its own row and
   replays; a till never sends that shape. The prefixed value is what history,
   reports and the shop feed show, which tells a merchant reconciling receipts
   that the row was the customer's, not a till's. Don't strip it for display.
3. **`loyalty_transactions.posted_by_staff` (V74), on every new row**: TRUE
   when written under a business or staff token (any ROLE besides exactly
   CUSTOMER: a POS key, a cashier, a shop or merchant admin, InnBucks staff, a
   token mixing CUSTOMER with another role), FALSE under a plain customer's token
   or one holding no role, NULL with no token (the S2S paths, jobs) and on every
   row written before V74. `CallerDetails.currentPosterIsStaff()` is the one
   source, read from the verified token; every writer (earn, burn, reversal,
   adjustment, both transfer legs) stamps it. A NULL row keeps the poster and
   shop rules only, so a burn a customer planted before the deploy still never
   replays. Only the burn replay reads it.
4. **The namespace is the index's, by type.** Every idempotency pre-check and
   replay reads `LoyaltyTransactionRepository.findMerchantReference`, which leaves
   out `OUTSIDE_MERCHANT_REFERENCES` (TRANSFER, ADJUSTMENT): exactly the types
   V16's `uq_txn_merchant_reference` leaves out (`MerchantReferenceNamespaceTest`
   ties the two). So a transfer note, an operator's adjustment reason or a
   reversal's `REV-…` no longer refuses or replays a till's earn or burn.
   Transfers still store their note as `reference` (it shows in history).

**Rules not to break:**
- A replay compares the customer AND who wrote the row (poster, shop, or the
  marker for a shopless till), never `(merchant, reference, customer)` alone.
- `posted_by_staff` comes from the verified token only
  (`CallerDetails.currentPosterIsStaff()`), never from a request field, and
  every `new LoyaltyTransaction()` stamps it (`PostedByStaffWriterSitesTest`
  counts them). A writer that forgot it would leave NULL (the till's rotated-key
  retry 409s again); one that took it from the body would let a customer set it.
- The marker means anything only on a burn the caller was authorised to make at
  that merchant. Don't read it on a path that skips
  `requireCallerAdministersMerchant`, and don't let it override a token's shop.
- Never write a customer-chosen string raw into `reference` on a type the index
  covers. A new customer-reachable writer goes through `customerScoped`.
- A new pre-check or replay reads `findMerchantReference`. The any-type
  `findFirstByMerchantIdAndReference` is for tests and display, never an
  idempotency decision.

**Accepted, stated:**
- **A shopless till's burn written BEFORE V74 has no marker**, so its retry
  under another key or admin after the deploy is still the 409. That needs a
  retry spanning the deploy with a different `userUuid`; the same key's retry
  replays (same poster).
- **A shopless staff caller replays any staff-written burn of that customer
  at that merchant under the reference**, another shop's included: it has no
  shop to tell them apart, and the burn is the merchant's own either way.
- **Pre-existing, not changed here:** a MERCHANT_ADMIN reaches
  `guest-checkout` and `balance-lookup` on any shop of its TENANT
  (`requireTillShop` checks the tenant, and a cash-only checkout reaches no
  `requireCallerAdministersMerchant`). The checkout replay now answers such a
  caller on the URL's shop, which tells it no more than `balance-lookup` already
  does. A follow-up for the owner.
- **Rows a customer planted before this deploy stay in the namespace.** A till
  meeting one now gets a 409 for that receipt (a nuisance, never a free replay).
  The S2S paths post with no token, and a phone-session customer's token has no
  `userUuid`, so both are NULL: a legacy plant under a ticketing `<booking>:redeem`
  or a payment-service `SHOP-<uuid>:redeem` would still replay there. Finding
  plants: `SELECT … FROM loyalty_transactions WHERE type = 'REDEMPTION' AND
  points_delta > -1 AND shop_id IS NULL` (a 0-point or sub-point burn from no till).
- Every user-service token carries `userUuid`. A staff token without one would
  share the NULL poster with the S2S paths.
- **Voucher redemption references** (`voucher_redemptions`, their own
  `(merchant, reference)`) got the same fix in FC-91, next section. A 0-point
  burn is still accepted (an amount that rounds to 0 points): a follow-up for the
  owner.

**Deploy:** loyalty-service alone. V74 adds one nullable BOOLEAN with no default
and no backfill (catalogue only, no table rewrite, `lock_timeout` 10s so it
fails fast instead of queueing every earn and burn behind a long transaction).
**Rollback** is a clean `set image`: the old build ignores the column and reads
a `C:` row as an ordinary reference nobody sends. Only a customer's retry
spanning the rollback would not find its own row; rows the old build writes
have the marker NULL, which the new build treats like pre-V74 rows.

Pinned by `ReferencePlantingTest` (burn, checkout, earn and QR; every planting
case fails on the old code, the till's own retry and the S2S replay still
replay, a retry under another key of the same shop replays, another shop's is a
409, a QR earn at the till's shop is not a checkout's earn; a shopless key's
retry under the rotated key and another merchant admin's retry replay once, a
customer's burn marked FALSE or from before V74 is still a 409 for them, and a
shopless token's checkout replays on the URL's shop and is a 409 at another),
`ReferencePlantingIT` (the same end to end against Postgres, the stamped marker,
plus the ticketing bridge), `MerchantReferencesTest` (the rules and
`currentPosterIsStaff`), `PostedByStaffWriterSitesTest` and
`MerchantReferenceNamespaceTest`.

## A till's voucher-redeem reference is the till's own too (FC-91, 2026-12-08)

**The voucher half of FC-78 (owner's go, 2026-12-08).** `(merchant_id,
reference)` is also the idempotency key of a voucher USE
(`uq_voucher_redemption_merchant_reference`, V61), and `POST
/loyalty/vouchers/redeem` answers a retry under it from the use already there.
Before this a customer could redeem their own voucher for a cent at the till's
merchant under the till's NEXT receipt number; the till's redeem of that voucher
under that receipt then came back `replayed: true` with the customer's use
(`value` 0.01, nothing spent this time). A till that follows guide v2.4 §6.3
("always deduct `value`") took a cent off a bill the customer meant to pay with
the voucher; one that applied the amount it asked for gave the bill away. And a
till redeeming ANOTHER customer's voucher under that receipt got 409, i.e. a
nuisance the customer could repeat at every visit.

1. **A customer's own reference is kept in their own namespace**: stored as
   `C:<loyalty account id>:<reference>` through FC-78's
   `MerchantReferences.customerScoped` (hashed past the column). "Customer" is
   `CallerDetails.isPlainCustomer()` on a non-partner redeem (the app and the
   public-test surface). The account is the voucher HOLDER's
   (`VoucherService.customerNamespace` → `holderAccount`): a customer redeems
   only a voucher held by the phone their token proves, and issuing to a phone
   creates its (PENDING) account, so it is there for every holder voucher; a
   legacy voucher whose phone never had an account in the program falls back to
   the voucher's own id, just as stable. **Not the caller's `userUuid`**: a
   loyalty-session token has none. **The response echoes the reference the
   caller SENT**, never the stored form, so the app's answer does not change
   shape. The customer's same reference on another of their vouchers is still a
   409 (one namespace per customer, not per voucher).
2. **A customer's own retry replays on the namespace alone**: no poster check,
   because only that customer (or a till typing that exact `C:` string at the
   same merchant) can write under it, and a replay of their own voucher's use
   moves nothing. So a retry under another of their token types still replays.
3. **A till's replay answers only a use that till made**
   (`MerchantReferences.replayableByCaller(VoucherRedemption)`), the same three
   halves as the burn: the same poster (`redeemed_by` = the token's
   `userUuid`), the same shop (`shop_id` = the token's), or, for a business or
   staff token that names NO shop (a merchant-wide key that named none, a
   merchant admin, SUPER_ADMIN), a use a business or staff token made
   (`posted_by_staff` TRUE). The staff half is safe because the replay has
   already run `requireMayRedeemAt` (a staff caller must administer the
   merchant). Anything else is the existing `409 DUPLICATE_REFERENCE` "This
   reference was already used for another voucher redemption." (same code and
   message as another voucher's use, so a reference says nothing about who used
   it). Guide §6.3 answers it with "use a new reference", which is only safe
   because a till's own retry, after a key rotation at the same shop included,
   always replays.
4. **A use with no marker (before V75, or no token behind it) replays only for
   a caller with no token either** (an in-process call), never for a till:
   stricter than the burn, whose pre-V74 rows keep poster-or-shop. A pre-V75
   row has neither a shop nor a poster, so "same poster" would be NULL = NULL,
   which a token without a `userUuid` matches. So a customer's pre-deploy plant
   never replays for any till.
5. **V75 adds `voucher_redemptions.redeemed_by`, `shop_id`, `posted_by_staff`**
   (nullable, no default, no backfill, no index, `lock_timeout` 10s). Set from
   the verified token (`CallerDetails.currentUserId()` / `currentShopId()` /
   `currentPosterIsStaff()`), never a request field: on every successful
   non-partner use (`recordSuccessfulUse`) and on every REFUSED attempt (the
   values ride `VoucherRedemptionRejectedEvent`, read when it is published).
   **A partner's use carries none** (named by `partner_id`, `end_user_ref`,
   `terminal_id`; the partner API is excluded from `JwtFilter` anyway).
   FC-82 traces uses by `redeemed_by` / `shop_id`.

**The partner API is unchanged:** it never namespaces, never reads the
attribution, and keeps its own replay rule (`requireSamePartnerUse`, 422
`IDEMPOTENCY_MISMATCH`). `usableAt` / `requireMayRedeemAt` are untouched.

**Rules not to break:**
- A till replay checks the voucher, then who made the use; never `(merchant,
  reference, voucher)` alone.
- The three V75 columns come from the token only, and every `new
  VoucherRedemption()` stamps them (`PostedByStaffWriterSitesTest` counts the
  two writers and checks the event's publish site).
- Never echo the stored `C:` form back to the customer, and never namespace a
  partner's or a till's reference.

**Accepted, stated:**
- **A till's use made before the deploy, retried after it, is a 409**, and
  §6.3's "use a new reference" then spends the voucher again for that bill. It
  needs a retry spanning the deploy (seconds); the alternative would let every
  old customer plant replay.
- Uses customers planted before the deploy stay under their receipts: a till
  meeting one gets a 409 for that receipt (a nuisance, never a replay). Finding
  them: `SELECT … FROM voucher_redemptions WHERE result = 'SUCCESS' AND
  reference IS NOT NULL AND posted_by_staff IS NULL AND partner_id IS NULL AND
  amount < 1` (a sub-dollar use with no attribution).
- A shopless staff caller replays any staff-made use of that voucher at that
  merchant under the reference, another shop's included (as for the burn).

**Swagger:** `POST /loyalty/vouchers/redeem` (description and 409),
`RedeemVoucherRequest.reference`, the public-test redeem. **Guide v2.4 text is
unchanged** (§6.3's retry and 409 rows still hold).

**Deploy:** loyalty-service alone; V75 runs on startup (catalogue-only ALTER,
fails fast after 10s rather than queue redeems). **Rollback** is a clean `set
image`: the old build ignores the columns and reads a `C:` reference as one no
till sends. A customer's retry spanning the rollback would not find its own
row; uses the old build writes have no markers, which the new build treats like
pre-V75 rows (a till's retry spanning a roll-forward is the 409 above).

Pinned by `VoucherReferencePlantingTest` (the till: a planted or customer use
is a 409 for a shop key, a shopless key and a merchant admin, a pre-V75 use
never replays for a token without a `userUuid`, a tokenless call still replays
an unattributed use, the own retry, another key of the same shop, a rotated
shopless key and another merchant admin replay, another shop is a 409, and what
a use and a refusal record; the customer: namespaced and echoed, replays under
another token type, the same reference on another voucher is a 409, the
voucher-id fallback; the partner: as before, including `IDEMPOTENCY_MISMATCH`),
`VoucherReferencePlantingIT` (the same against Postgres through real JWTs),
`PartnerVoucherFlowIT` (the partner's replay and mismatch, and its use carrying
no attribution), `VoucherRedemptionAuditWriterTest` and
`PostedByStaffWriterSitesTest`.

## Voucher purchases: a person confirms, the recipient is checked, one slip per order, no links in names (FC-82, 2026-12-08)

**Security review (2026-12-08) of the pay-before-issue flow (V47/V54).** Each
claim was checked against the code first; four held, one (redemption
attribution) was already done by FC-91.

1. **A POS API key never confirms an off-system payment.**
   `confirm-cash` / `confirm-card` take a cashier's word that the money is in the
   till. A key's token (user-service V51: subject `pos-key:<id>`, `userUuid` =
   that id, `SHOP_USER` only, no phone) has no person behind it, and the
   SELF_CONFIRM / STAFF_RECIPIENT guards compare the confirmer's PHONE, so they
   could never refuse it: a key could create an order of any value to anyone and
   confirm it paid. Now `403 POS_KEY_CANNOT_CONFIRM`
   (`VoucherPurchaseService.requireAPersonConfirms`), recognised by
   `CallerDetails.isPosApiKey()` (subject AND claim AND role must agree; a
   person's subject is an email or phone and cannot take that shape). It runs in
   the controller BEFORE the tenant is resolved (the `TillReversalGuard` shape:
   the key is told why whatever headers it sent) and again first in each confirm.
   A key may still CREATE an order: the customer then pays by EcoCash / InnBucks /
   online card, where the money is the proof. A cashier signed in as a person
   keeps confirming.
2. **The confirmation guards see a recipient named by account.** An order may
   name its recipient by `assignedUserId` alone, with no `assigneePhone`; the
   guards compared only the column, so a cashier could confirm cash on a voucher
   to their own account, or a colleague's. `VoucherService.recipientPhones`
   (the assignee phone plus the assigned account's phone, this tenant only)
   feeds SELF_CONFIRM and STAFF_RECIPIENT, and the pre-warm covers such orders.
3. **The recipient is checked at CREATE** (`VoucherService.requireIssuableRecipient`),
   so an order a customer can pay is one issue accepts: an `assignedUserId` that
   is not an account of this tenant is `400 UNKNOWN_RECIPIENT` (one answer for
   unknown and another tenant's, no oracle); an `assigneePhone` that is not a
   valid number is `400 BAD_PHONE` (the code issue answers with), also beside an
   account, because the message goes to the phone. Before, the paid confirm
   failed at issue and rolled back, and the customer's money sat on
   payment-service's operator queue. Naming no recipient is still allowed.
4. **One card-machine approval code confirms one order per merchant per 24
   hours** (`409 APPROVAL_CODE_ALREADY_USED`). One real slip's code used to
   confirm any number of orders. A locked check, not a unique index: a
   transaction-scoped advisory lock on (merchant, code)
   (`VoucherPurchaseOrderRepository.lockCardApprovalCode`, key space
   `card-approval:`), taken after the order's row lock and every other refusal,
   then the look (`cardApprovalCodeUsedSince`, served by V78's
   `idx_vpo_card_approval_code`). Two racing confirmations queue and the second
   sees the first's PAID row. Why not a unique index: the rule is a rolling
   window, and an index would refuse to build over the duplicates a cell may
   already hold. A double-click on the SAME order is still a replay.
   **Residual, stated:** two real swipes that happen to get the same code at one
   merchant within 24 hours are refused the second time; the cashier takes that
   one another way.
5. **Every name in a customer message follows the partner API's rule**
   (`util/PersonNames`, extracted from `PartnerVoucherService.cleanName`, which
   now delegates to it): HTML stripped and control / invisible / separator
   characters made spaces (silently: harmless), **no link or web address**, at
   most **40** characters. Applied to `assigneeName` and `senderName` on
   `POST /loyalty/vouchers/issue` and `/purchase`, to the voucher list's
   `senderName` and every line's `name`. Staff paths REFUSE (a rewritten link
   may still read as one): `400 "Validation failed"` with the field in `data`
   (`{"senderName": "can't contain a link or a web address"}` /
   `"can be at most 40 characters"`); the list keeps its own shapes (a line's
   name is a `LIST_INVALID` line error, an over-long sender name keeps
   `LIST_SENDER_NAME_TOO_LONG`, now at 40). The partner API keeps its published
   answers (`400 BAD_NAME` for a link, a longer name cut at 40;
   `PartnerNameRuleTest`). `buildVoucher` normalizes and never refuses, so a
   paid order created before the deploy still issues.
6. **Redemption attribution needed nothing**: FC-91's V75 stamps `redeemed_by`,
   `shop_id`, `posted_by_staff` on every non-partner use (staff and customer)
   and every refused attempt; partner uses carry `partner_id`, `end_user_ref`,
   `terminal_id` (Flow 2 included). Those two writers are the only places a
   voucher becomes used.

**Not built, deliberately: a value ceiling per confirmation.** With a person
always behind a confirmation, self-dealing and staff recipients refused, the
confirmer recorded and one slip per order, what remains is a cashier lying
about cash for a stranger, which the drawer count catches. A ceiling's amount
is a business decision per merchant and currency (it would need FX), and
pushes large legitimate sales to a merchant admin. Raise it with the owner if
wanted.

**Rules not to break:** never let a key confirm (keep the controller call);
compare EVERY recipient phone in the guards; check the recipient at create;
take the code's lock before the look; a new name writer goes through
`PersonNames` (staff: `check()`, refuse; partner: its own answers).

**Tills:** POS guide v2.4 does not cover voucher purchases (tills use earn,
burn, redeem, checkout and the by-phone list); `PosGuideV24ShapeTest` passes
unchanged.

**Deploy:** loyalty-service alone. **V78 must merge after FC-80's V77**
(renumber if FC-80 lands later than this). V78 is one partial index, `lock_timeout`
10s. **Rollback** is a clean `set image`: the old image ignores the index (and
reopens the holes).

Pinned by `PersonNamesTest`, `PartnerNameRuleTest`, the FC-82 cases in
`VoucherPurchaseServiceTest`, `VoucherIssueNamesAndRecipientTest`,
`VoucherListCsvTest`, `VoucherListServiceTest`,
`VoucherPurchaseControllerSecurityTest.a_pos_api_key_is_refused_cash_and_card_confirmation_through_the_real_chain`
(real JWT, real chain) and `CardApprovalCodeReuseIT` (Postgres: the forced race,
the 24-hour window, another merchant, the index).

## A voucher is worth its face value, ONCE — MULTI_USE is retired

**Owner decision (2026-09-18).** Asked whether a $5 voucher with 3 uses hands
the till $5 three times or $5 once, the answer was once — and that the type
should go. (A month later, 2026-10-21, every voucher DID gain a drawdown
balance — see the next section. That is not MULTI_USE coming back: a balance
voucher still pays out its face value once in total, however many uses it
takes, and `usageLimit` stays retired.)

- **Why it could not stay as it was.** `vouchers.value` is a face AMOUNT and
  `uses_remaining` was a bare counter; there was no remaining-value column (V61
  added one), and `RedeemVoucherRequest` carried no amount (V61 added one). `doRedeem` decremented the counter
  and returned `v.getValue()` unchanged, so a MULTI_USE voucher told the till
  its full face value on **every** use. The liability frozen at issue
  (`base_value`) is ONE face value, and the redeem-side fee is charged once, so
  the money model only ever described a single-use voucher.
- **Issuing one is REFUSED, not silently downgraded** (`MULTI_USE_RETIRED`). A
  caller asking for three uses has priced something; quietly giving them one is
  the kind of change that surfaces at a till. `usageLimit` is retired with the
  type — anything but 1 is `USAGE_LIMIT_CONFLICT`.
- **One gate, all three issue paths.** `VoucherService.resolveUsageLimit` is
  where the rule lives, and `VoucherPurchaseService.create` runs it at order
  creation, so a customer is never asked to pay for a voucher issue would refuse.
- **The outstanding stock was COLLAPSED in V49** — operator's call, the cell
  being in test phase. Refusing to MINT one was only half the retirement, and
  the half that does not hold the money: a live MULTI_USE row went on paying its
  full face value per use whatever the issue endpoint accepted, so a "$5, three
  uses" voucher stayed a $15 liability. V49 gives every **live** MULTI_USE
  voucher exactly one use, retypes every row SINGLE_USE, and narrows
  `chk_vouchers_voucher_type` to the one value.
  - **A part-used voucher keeps its one remaining use** rather than being
    treated as already finished. The kinder of the two readings, and the cost is
    stated rather than hidden: such a voucher will have paid its face value
    twice across the two regimes.
  - **Nobody is compensated for lost uses.** Collapsing the uses INTO the value
    (3 × $5 → one $10) was considered and rejected: it mints face values nobody
    issued, moves the outstanding liability, and would have to re-freeze
    `base_value`/`fx_rate_id` at today's rate — where V38's whole point is that
    a voucher's USD worth is fixed when the promise was made.
  - **Terminal rows (REDEEMED / EXPIRED / REVOKED) keep their counters**; only
    the type is rewritten. The counter is history, and the type describes
    semantics that no longer exist.
  - **The UPDATE runs BEFORE the CHECK narrows** — the EnumType.STRING rule
    above, in its other direction: narrowing first fails the ALTER on every
    surviving row and the migration cannot apply at all.
  - `VoucherLiveStatusMigrationTest` ties V49's status list to
    `Voucher.LIVE_STATUSES`, the third hand-spelled copy after the two JPQL
    ones. The stakes are higher here: a migration applies ONCE, so a status
    missing from that list is not a bug a later edit can fix — it is a set of
    live vouchers silently skipped on every cell, permanently. Adding a live
    status needs a NEW migration; never edit V49.
- **`Voucher.VoucherType.MULTI_USE` STAYS on the enum and must not be deleted**,
  even though V49 leaves no row holding it. The reason is hydration safety, not
  live stock: `voucher_type` is `@Enumerated(EnumType.STRING)`, so a row holding
  a string the enum lacks makes Hibernate throw per row at query execution, with
  no compile, boot or CI signal (the rule above). A restore from a pre-V49
  backup, a lagging replica, or any row written before the migration would take
  out every read path touching it. The constant costs nothing; deleting it buys
  tidiness and risks an outage.

## Vouchers hold a BALANCE — partial redemption (V61)

**Owner decisions (2026-10-21), all binding.** Every voucher is a balance
voucher: a $50 voucher can be spent $20 now and $30 later.
- A use takes the bill's amount from the balance. The voucher is
  `PARTIALLY_USED` until the balance reaches 0, then `REDEEMED` (with
  `redeemedAt`, exactly as before). No `amount` on the request = the whole
  balance, which is what every existing till sends.
- **A bill bigger than the balance applies what is left — never refused.** The
  response's `value` is what was applied; the till collects the rest by
  another means.
- **The redeem-side fee is charged per use**: the PERCENTAGE leg on each use's
  amount, a FIXED leg on the FIRST use only. So however a voucher is spent, the
  merchant is billed exactly today's one-shot fee on its face value
  (`RedemptionUseFeeTest` pins that for every `FeeType`).
- **After EVERY successful use the holder is messaged** (WhatsApp, SMS
  fallback), with what was used and what is left — never the code.
- Defaults the owner accepted: a use is FINAL (no undo endpoint); the balance
  expires with the voucher.
- MULTI_USE stays retired and `usageLimit` must be 1 (section above).
- **Superseded 2026-12-09: a TILL must send `amount`, `currency` and
  `reference`** — see the section below.

**Schema (V61).**
- `vouchers.remaining_balance` NUMERIC(19,4); CHECK
  `chk_vouchers_remaining_balance`: ≥ 0 and ≤ `face_value`.
- `voucher_redemptions` gained `amount` (what the use applied), `base_amount`
  (its USD share), `balance_after`, `reference` VARCHAR(100) and
  `first_use` NOT NULL.
- `uq_voucher_redemption_merchant_reference`: UNIQUE `(merchant_id, reference)`
  over SUCCESS rows with a reference.
- `idx_voucher_redemption_merchant_success_at` for the fee and report reads.
- **Backfill, once per cell (never edit V61).**
  - A money voucher (`value_type` NULL or `AMOUNT`) gets its whole face value
    as its balance, or 0 when spent (`REDEEMED`, or `uses_remaining <= 0` —
    a voucher revoked after its last use).
  - A legacy PERCENT / FREE_ITEM / COMBO row and a row with no face value keep
    NULL. They are spent WHOLE as before, ignore a requested amount, and send
    no notice: "10% off" is not 10 of anything.
  - Each SUCCESS row gets `amount` = face value and `base_amount` = base value;
    the earliest SUCCESS row of each voucher is its `first_use`
    (`DISTINCT ON`).
  - `balance_after` stays NULL on history: it was never recorded, so it is not
    guessed. Refusals are untouched.
  - Pinned against a real V60 → V61 migration by `VoucherBalanceMigrationIT`.

**The use (`VoucherService.doRedeem`).**
- **The amount is validated before the code lookup**: `@Positive` at the edge,
  and in the service `400 INVALID_AMOUNT` / `400 AMOUNT_PRECISION` ("A
  redemption amount cannot carry fractions of a cent.").
- **`amount` is in the VOUCHER's currency, so a till may send the bill's
  `currency` (2026-11-19, asked for by GAAP).** Optional; a 3-letter code in
  any case (else `400 Validation failed` on `data.currency`); blank = not sent.
  When it is not the voucher's: `400 CURRENCY_MISMATCH` "This voucher is in
  ZWG, not USD.", `data.currency` = the voucher's, nothing spent, not a counted
  guess (`VoucherService.requireBillCurrency`). It is checked after
  `requireMayRedeemAt`, so only a caller entitled to redeem there learns the
  currency, and NOT on a replayed `reference`: refusing a replay would tell a
  till nothing was deducted when it was. A legacy voucher with no currency is
  not checked. The partner redeem keeps its own currency check. Never stored:
  the use is recorded in the voucher's currency. Pinned by the currency cases
  in `VoucherBalanceRedemptionTest`, `RedeemVoucherRequestCurrencyTest` and
  `VoucherControllerSecurityTest`.
- `applied = min(amount, balance)`; `balanceAfter = balance − applied` (scale
  4). `uses_remaining` becomes a 1/0 "anything left" flag. The exhausted guard
  reads the balance too (`remainingBalanceOf`), with the same
  `409 ALREADY_REDEEMED` "This voucher has already been fully redeemed."
- **`base_amount` telescopes.** B(x) = x × base / face at 4 places,
  B(face) = base, B(0) = 0; a use's `base_amount` = B(before) − B(after). The
  uses of one voucher therefore sum EXACTLY to its frozen `base_value`
  whatever amounts they took. Never re-converted at today's rate (V38). Rounding
  each use on its own would drift from the liability it adds up to.
- `first_use` = no earlier SUCCESS row for the voucher, read under the row lock.

**The reference, its position, and concurrency.**
- `reference` (≤ 100, stripped, blank = none) is keyed per MERCHANT. A repeat
  for the SAME voucher, by the till that made the use (since FC-91: the same
  poster, the same shop, or a staff-made use for a till with no shop; a
  customer's own reference is in their own namespace), replays the original
  use: `replayed: true`, nothing spent, written, counted or sent, and the
  status, amount and balance come from the original row. So a retry after later
  uses still describes the use it retries.
- The same reference on ANOTHER voucher, or on a use a customer or another
  shop made, is `409 DUPLICATE_REFERENCE` "This reference was already used for
  another voucher redemption." (FC-91, "A till's voucher-redeem reference is the
  till's own too").
- **The check sits after the signature and the customer-holder check, and
  before expiry / REVOKED / exhausted.**
  - After the holder check, so a reference is never an oracle: a non-holder has
    already been refused (the unknown code's 404 since 2026-12-17).
  - Before the terminal refusals, so a till retrying the use that spent a
    voucher to zero gets that use back instead of `ALREADY_REDEEMED`.
  - The redeeming merchant is authorized for a replay exactly as for a fresh
    use (`requireMayRedeemAt`, one method).
- **Same voucher**: two uses are serialised by `lockByCode`'s row lock, so a
  duplicate sees the committed original.
- **Different vouchers** racing one reference meet at the unique index. The
  loser's `saveAndFlush` hits `uq_voucher_redemption_merchant_reference`,
  which becomes `VoucherRedemptionRaceException`. `redeemIdempotent`
  (`NOT_SUPPORTED`, through the bean's own proxy) retries ONCE in a fresh
  transaction, which then sees the winner and answers `DUPLICATE_REFERENCE`
  (or the replay). This mirrors `RedemptionService.redeemPointsIdempotent`.
  **Both redeem endpoints call `redeemIdempotent`, never `redeem`**, or the
  race surfaces as a 500. Any other integrity violation is rethrown.
- **Unchanged around it.** The eligibility deferral is thrown before any write
  or message, so its replay is clean. `VoucherGuessGuard` counts only
  `VoucherCodeGuessException`: a replay, a `DUPLICATE_REFERENCE` and an amount
  refusal are never misses.

**Fees, invoicing and reports.**
- **Fees per use**: `EffectiveFees.feeForRedemptionUse(amount, firstUse)`,
  built on `MerchantFeeCalculator.fixedLeg` + `percentageLeg` (whose sum is
  `compute`). Invoicing (single generate and the batched run) and the
  dashboard / merchant-360 estimates read the USES
  (`VoucherRedemptionRepository.usesBetween` / `usesBetweenForMerchants`,
  half-open `[from, to)`, grouped twins; no per-merchant loop, never `IN ()`).
  `vouchersRedeemed` on an invoice now counts uses.
- **"Fully redeemed" counts keep their meaning** — keyed on `redeemedAt` —
  and their descriptions now say "fully". The merchant dashboard's `today` is
  the day's uses. `sumRedeemedValueByMerchantId(s)` sums the uses'
  `base_amount`.
- **Report rows**:
  - `VoucherDetail` gained `remainingBalance`, appended last.
  - `RedemptionDetail` gained `amount`, `reference` and `balanceAfter`.
  - The voucher CSV appends `remainingBalance` at the END (after
    `paymentMethod,orderRef`), so a positional parser of the old export keeps
    working (`VoucherCsvHeaderTest`).
  - `countByVoucherIdIn` (redemption counts) is SUCCESS rows only.

**The holder's notice (`NotificationGateway.notifyVoucherUsed`).**
- `@Async` on `notificationExecutor`, registered through `AfterCommit.run`
  with every value snapshotted into `VoucherUse`. A use that rolls back tells
  nobody.
- WhatsApp first, SMS fallback, reference `VOUCHER-USE-<voucher id>`. The copy:
  - partial: "InnBucks voucher used at Pizza Inn. USD 20.00 used, USD 30.00
    left, valid until 20 Oct 2027.";
  - last use: "Your InnBucks voucher for Pizza Inn is now fully used (USD 20.00
    this time).".
- Every message round-trips `SmsTextSanitizer` unchanged (no `$ : / ! ?`) and
  never carries the code (`VoucherUseNoticeTest`). A failed merchant lookup
  costs the name, never the message.
- **Not sent**: on a replay, for a legacy whole use, for a voucher issued with
  channel `NONE` (POS-printed stock) and when there is no holder phone.
- `describeValue` (issue resend, expiry warning) quotes "USD 30 left of USD 50"
  once a voucher is part-used, never its full face value.

**Wire changes, all additive.** Back-compat constructors keep every old arity.
- `RedeemVoucherRequest` and the public twin gained `amount` and `reference`.
- `RedemptionResponse` gained `remainingBalance`, `currency`, `reference` and
  `replayed`.
- `VoucherResponse` gained `remainingBalance` (last; `withoutCode` keeps it),
  and so did support's `VoucherLine`.
- The issue path sets `remainingBalance` = `value`.

**Not done, deliberately.**
- No undo of a use: a use is final (owner default). Reversing a mistaken use is
  an operator procedure.
- Transfer still refuses `PARTIALLY_USED` (one voucher's value never splits
  across two holders — the section above).
- The fully-redeemed counts and `redeemedAt` still mean "spent to zero".
- Legacy non-money rows get no notice and no balance.

Pinned by `VoucherBalanceRedemptionTest`, `VoucherUseNoticeTest`,
`RedemptionUseFeeTest`, `VoucherBalancePostgresIT` (10 concurrent slices of one
voucher sum to its face value and its base value with exactly one first use; a
double submit replays; one reference on two vouchers is one success and one
`DUPLICATE_REFERENCE`; the index and the CHECK; an invoice over two uses) and
`VoucherBalanceMigrationIT`.

## A till must send amount, currency and reference on a voucher redeem

**Owner decision, 2026-12-09.** `POST /loyalty/vouchers/redeem` refuses a TILL
that leaves any of `amount`, `currency` or `reference` out or blank. It is
`VoucherController.requireTillFields`, not an annotation on
`Dtos.RedeemVoucherRequest` — see "why not an annotation" below.

- **Each one closes a hole an integrator hit in testing**, found when Touch
  Africa's POS sent the code alone on all five of its redemptions:
  - **no `reference`** makes every call a NEW use, so a retry after a timeout
    spends the voucher a SECOND time. Full-voucher use hid it (the retry met
    `ALREADY_REDEEMED`); partial use does not, and nothing in the data tells a
    double spend from a genuine second visit. **This is the one with money at
    stake**, and it only became reachable when partial redemption shipped
    (V61);
  - **no `amount`** meant "spend the whole voucher", which consumed a USD 50
    voucher on a USD 20 bill, the POS booking the remaining 30 as
    tips/overtender;
  - **no `currency`** leaves nothing for `requireBillCurrency` to compare, so a
    ZWG voucher was spent against a USD bill (the till's own system then
    converted it at its own rate). It is the ONLY input that check has.
- **A CUSTOMER redeeming their own voucher in the app still sends none of
  them** (`CallerDetails.isPlainCustomer()`, the same test `TenantContext` and
  `requireCallerMayRedeemFor` use, so a mixed CUSTOMER+staff token is a till).
  The app has no bill, no receipt number and nothing to name a currency from;
  requiring them there would break the one caller that cannot comply.
- **Why not a bean-validation annotation on the record.** The same
  `RedeemVoucherRequest` is built in process by the partner API
  (`PartnerVoucherService`), the staging public surface (`PublicTestController`)
  and the purchase-order path (`VoucherService`), where validation never runs,
  and is bound from a body by the customer app too. An annotation is
  caller-agnostic: it would either refuse the app or do nothing for the three
  in-process callers. Only `VoucherController.redeem` gained the requirement.
- **It runs BEFORE `guessGuard.attempt`**, so a malformed request reserves no
  guessing slot: a till that keeps forgetting a field must not spend its own
  lockout budget, and the refusal says nothing about whether the code exists.
- **The envelope is byte-identical to a bean-validation failure** — `400
  BAD_REQUEST` / "Validation failed" / a field-to-message map — so a client has
  one render path for "your request is missing fields". Every missing field is
  named in one answer, not the first one found.
- **Blast radius, measured before the decision, not assumed:** of the
  integrations that redeem vouchers, only Touch Africa (5 uses, `reference`
  never sent) and the partner rail MWOS (6 uses, all three always sent, 2
  partials) exist; **GAAP has never redeemed a voucher**. So the only client
  this can 400 is the one mid-integration that has to change anyway.
- **The guide moved with it.** `PosGuideV24ContractIT` / `PosGuideV24ShapeTest`
  became `PosGuideV26*`, under that suite's own rule — a promise already in
  partners' hands is not edited to make a change pass; a new guide version is
  issued and the test moves to it in the same PR. The version skips v2.5, which
  changed no behaviour (it added guidance about calling the token exchange
  server-side and about a bodyless 403 from a blocked origin).
- Pinned by the four `aTill*` / `aCustomerRedeeming*` cases in
  `VoucherRedeemLockoutTest` (including that a refused request spends no
  guessing attempt) and `s66_aTillMustSendAmountCurrencyAndReference` in
  `PosGuideV26ContractIT`.

## Partner vouchers: a merchant sold through the InnBucks middleware (V62)

**Owner decisions (2026-10-23 to 10-26).** MWOS, a betting company, sells
vouchers worth what the customer paid, and never logs in to our platform. Its
POS machines and its website reach us through the **InnBucks middleware**, which
holds MWOS's profile, credentials and accounts. The middleware calls three
operations: generate, inquire and redeem. **The money is held until the voucher
is used**, and the code goes to the customer from us. More merchants will follow
MWOS, so nothing here is MWOS-specific: a PARTNER (a calling system) is linked
to many merchants.

**Staging only, for now.** Money movement is simulated
(`LOYALTY_VOUCHER_PARTNER_FUNDING=SIMULATED`). The real provider (BR or Veengu)
is not built, so production must stay `enabled=false` / `funding=NONE`.

### The model

- `voucher_partners` (a calling system: `issuer`, `allowed_ips`, ACTIVE /
  SUSPENDED), `voucher_partner_keys` (its public keys by `kid`, ES256 / RS256,
  ACTIVE / REVOKED) and `voucher_partner_merchants` (one row per merchant it
  serves: the `merchant_code` it sends, plus per-merchant settings —
  `require_terminal`, `bind_redeem_to_holder`, `funding_methods`, `max_value`,
  `per_phone_daily_count`, `per_phone_daily_value`, `status`).
- Every request names its merchant (`"merchant": "MWOS"`), resolved through the
  caller's OWN links only. A code the partner is not linked to is
  `403 MERCHANT_NOT_PERMITTED`.
- Set up by SUPER_ADMIN at `/loyalty/admin/voucher-partners` (create, update,
  add / revoke key, link / update merchant). No `X-Tenant-Id`: a partner spans
  tenants. Linking a merchant puts it in **`merchants.escrow_mode`**.

### Escrow merchants: only the partner creates or spends their vouchers

A voucher of an escrow merchant exists only once its value is in holding, and
each use is owed to the merchant from holding. Every other path would break
that, so each refuses:
- free issue, bulk issue and till purchase orders: `409 ESCROW_MERCHANT`
  (`VoucherService.requireNotEscrow`);
- transfer: `409 VOUCHER_NOT_TRANSFERABLE` (the refund goes to whoever paid);
- revoke: `409 PARTNER_VOUCHER` (a revoke must refund, which is not built);
- any redeem but the partner's (a till, the customer's own app, the public
  staging surface): the counted 404, as for an unknown code. Mark-viewed still
  works: it moves no value;
- payment-service's order endpoints and the till's confirm-cash / confirm-card:
  a partner order is a 404 (`VoucherPurchaseService` filters them out).

Never add a path that issues, moves or spends an escrow merchant's voucher
without going through the partner flow.

**Its code is shown to SUPER_ADMIN and the holder only** (FC-79, owner decision
2026-12-08): the escrow merchant's own staff get `code: null` and its last 4
(`codeLast4`, FC-79 follow-up the same day), everyone else on our side gets
neither (read-only reports, other merchants, whole-tenant admins, the fraud
feed and the CSV outside that merchant), and the report search never matches
it for them. See "Another merchant's voucher code is never shown"
above. The partner's own responses are unchanged.

**The till surface and the partner surface share three things, so a change to
one is a change to both.** `VoucherService.usableAt`, `requireMayRedeemAt` and
the `voucher_redemptions` row are common to an ordinary till redeem and a
partner redeem, so anything touching them needs a deliberate "what does this do
to the partner surface" pass BEFORE it ships — and the answer usually has to be
"nothing", because a partner's integration guide is signed off and its money is
held in escrow per voucher. Two directions to check every time, because they
fail differently:
- **a partner's voucher widening**: anything that grants reach other than
  `redeemableAt` contradicts what the partner was told its vouchers can do;
- **a partner's merchant accepting more**: a voucher with no funding leg behind
  it, discharged at an escrow merchant, leaves a use owed from holding that
  nothing paid in — which the V70 reconciliation reports as `LEDGER_MISMATCH`
  and pages on.

Twice now a change aimed only at the till has come close: the escrow refusals
above, and the brand-wide redemption design (every merchant of a tenant
accepting each other's vouchers), where partner vouchers must be stamped
merchant-locked AND escrow merchants must be excluded as acceptors. Neither was
obvious from the till side alone.

### Authentication (`VoucherPartnerAuthFilter` + `PartnerRequestVerifier`)

- **The body is one compact JWS** (`Content-Type: application/jose`, ≤ 16 KB),
  ES256 or RS256, header `typ: voucher-request+jwt` and a `kid`. `jku`, `x5u`,
  `jwk`, `x5c` and `crit` are refused: a request never says where its own key is.
  `alg` must equal the key's registered algorithm, so `none`, HS256 and
  algorithm confusion all fail.
- **Claims:** `iss` = the partner's, `aud` = exactly this cell's
  `loyalty.voucher-partner.audience`, `op` = the path's operation (a generate
  token cannot be replayed at redeem), `jti` (8–128 of `[A-Za-z0-9_-]`),
  `iat` / `exp` with `exp − iat` ≤ 120 s and 30 s of clock skew. The request
  itself is the `body` claim.
- **The payload is parsed strictly** (BigDecimal numbers, duplicate keys
  refused), so `20.00` is never a double and a payload cannot carry two amounts.
- **The caller's address is nginx's `X-Real-IP`** (`IpLiterals`: a literal, never
  a DNS lookup; conflicting values count as none), checked against the
  partner's allow-list (addresses or CIDR ranges). An empty list refuses every
  call.
- **Replay:** the `jti` is `SET NX` in Redis with a TTL of its remaining life +
  60 s, as the last check (so unsigned junk never writes to Redis). If Redis
  cannot answer, the request is `503 PARTNER_REPLAY_CHECK_UNAVAILABLE`, never let
  through. `PartnerJtiStore` is an interface so tests can supply one.
- **Every authentication failure is one opaque `401 PARTNER_AUTH_REJECTED`**;
  the reason goes to the log and `loyalty.partner.rejected{reason}`. Off
  (`enabled=false`) = the unknown-path 404 for every method. Every response is
  `no-store` and echoes a well-formed `X-Request-Id`.
- The filter covers the three exact paths by SHAPE and `SecurityConfig` permits
  them without a JWT, so the filter is the only thing in front of them. Never
  widen the permit beyond those three paths.

### Generate (a voucher purchase order with a funding leg)

- **A generate is a `voucher_purchase_orders` row** (V47) with the partner
  columns. `partnerReference` is the idempotency key, unique per merchant
  (`uq_vpo_partner_reference`). The same reference with the same content
  replays the order as it now stands (`replayed: true`, 200 once issued); a
  different content is `422 IDEMPOTENCY_MISMATCH`. The fingerprint is SHA-256 of
  the money-relevant fields (channel, outlet, terminal, amount, currency, phone,
  method, approval code, collection ref).
- **No provider call ever runs inside a transaction.** Claim the order (one
  transaction), mark the leg PENDING (a second, BEFORE the call), call the
  provider with none open, record the outcome (a third), issue the voucher (a
  fourth, through the same `VoucherService.issueFromOrder` as a paid till
  order). A crash mid-call leaves PENDING, which is resolved by ASKING the
  provider (`status`), never by sending again. A leg starts only from
  NOT_STARTED, so a retry never starts a second one.
- **Funding methods:** CASH, CARD_SWIPE, MERCHANT_COLLECTED (the merchant's
  float is debited into holding) and INNBUCKS_CODE (the customer pays a code:
  `202 AWAITING_PAYMENT`, then the voucher appears). INNBUCKS_ACCOUNT and
  ECOCASH are in the vocabulary but not available yet
  (`400 FUNDING_METHOD_NOT_ALLOWED`); so are CASH and CARD_SWIPE on every
  channel but POS. **`channel` is POS, ONLINE, APP or API** on generate and
  redeem. APP is the provider's own app (2026-11-12). API is what the middleware
  sends for a third-party integrator that names no channel (V71, owner's go
  2026-11-13). Both are treated like ONLINE: no code in the response, no outlet
  or terminal, no cash or card. **Never give the code back to a caller because of
  the channel it chose**: a default must stay the cautious one. If an integrator
  ever needs the code, that is a per-link setting InnBucks controls.
  `PartnerVoucherService.CHANNELS` and the two channel CHECKs (`chk_vpo_channel`,
  `chk_vrp_channel`) must list the same values: a channel the service accepts
  and a CHECK refuses fails the INSERT after every rule has passed.
  `PartnerChannelCheckConstraintTest` fails the build when they differ, so a new
  channel needs a migration in the same change.
  `paid_via`: CASH → CASH, CARD_SWIPE → CARD_POS, the rest → GATEWAY with
  `payment_rail` = the method (no new `PaidVia` value, so V54's CHECK holds).
- **Evidence is used once:** a card approval code per terminal per day, a
  collection reference for ever (`uq_vpo_funding_evidence`; `409
  APPROVAL_CODE_ALREADY_USED` / `COLLECTION_REF_ALREADY_USED`).
- **Limits:** value between `min-value` and the link's `max_value` (else the
  config's), whole cents, a fundable currency (`currencies`, USD at launch),
  per phone per rolling 24 h (count and value, failed orders excluded), and a
  possible double sale (same terminal, phone and amount within
  `duplicate-window`) is `409 POSSIBLE_DUPLICATE` unless `confirmDuplicate`.
- **A POS sale's response carries the voucher code; an ONLINE sale's never
  does (owner decision, 2026-10-26: the POS prints it on the slip).** Every
  sale also sends the code to the customer's phone through the ordinary issue
  path. `toResult` sets `voucher.code` only for an order whose channel is POS,
  on generate, its replay and inquire by `PARTNER_REFERENCE`, so a slip that
  failed to print can be printed again. The code is raw, like every machine
  surface; the POS prints it hyphen-grouped. By default the code works like
  cash (next section): whoever holds the slip can spend it. Never log a generate
  or inquire result.
- A merchant whose vouchers would never expire is `503 MERCHANT_NOT_READY`:
  held money must have an end. A generate that sends `validityDays` is exempt,
  because it sets the end itself.
- **The partner may set the validity per sale (owner decision, 2026-11-11):**
  optional `validityDays` on generate, from issue, between
  `min-validity-days` and `max-validity-days` (1 and 365 by default;
  `400 Validation failed` with `data.validityDays` outside them). Absent = the
  merchant's configured validity, as before. It is snapshotted on the order
  (`voucher_purchase_orders.validity_days`, V65), because an order paid later
  is issued by the reconciler, and applied in `VoucherService.issueFromOrder`
  before `finishIssue`, so the customer's message carries the right date. It
  joins the idempotency fingerprint only when sent, so orders made without it
  keep their stored fingerprint.
- **A partner voucher may be SINGLE use (V66, owner decision 2026-11-11):**
  optional `usage` on generate, `SINGLE` (the default since 2026-11-12, as in
  the middleware's partner guide) or `MULTIPLE` (a balance voucher). A SINGLE voucher (`vouchers.single_redemption`, copied
  from the order in `issueFromOrder`) must be redeemed for its full value in
  one go: a redemption asking for less than the remaining balance is
  `400 PARTIAL_USE_NOT_ALLOWED` and spends nothing (checked in `doRedeem` right
  after `requireMayRedeemAt`). **Refuse, never forfeit**: spending part and
  dropping the rest would leave held customer money behind on a dead voucher.
  This is not the retired `MULTI_USE` type (face value per use); don't map
  `usage` onto `voucher_type`. Inquire and generate return `usage`. It joins the
  fingerprint only when SINGLE, so an order made before the default changed,
  without `usage`, now replays as a different request (staging only).

### Redeem and settlement

- **`VoucherService.redeemForPartnerIdempotent`** with a `PartnerRedeemScope`:
  only that partner's vouchers (anything else is the counted 404, before the
  signature check); the holder's phone must match `endUserPhone` only when the
  link binds redemption to the holder (`403 NOT_VOUCHER_OWNER`, counted). **The
  default is not to (owner decision, 2026-11-12; V68 switched every existing
  link off): a partner voucher code works like cash**, as the partner guide
  says ("possession of the code is sufficient"). A SUPER_ADMIN can still turn
  `bindRedeemToHolder` on for one merchant. The
  currency must match; a replayed `reference` with a different amount or end
  user is `422 IDEMPOTENCY_MISMATCH`. Partial uses, the balance and the per-use
  rules are V61's.
- **A partner redeem above the balance is always REFUSED** (owner decision,
  2026-11-11):
  - The refusal is `400 INSUFFICIENT_VOUCHER_BALANCE`. Nothing is spent, and
    `data.remainingBalance` and `data.currency` let the caller retry for exactly
    that amount.
  - There is no opt-in to take a part, deliberately.
  - **Why the partner API differs from tills.** Its callers are often
    unattended systems that read the response code only. A success that
    deducted less than they asked for would be paid out in full, and the
    difference lost.
  - **Tills, the customer app and the public surface are unchanged.** They
    still take what is left. The check keys on the `PartnerRedeemScope`, so
    never move it into the shared path.
  - It runs after the SINGLE check, so a SINGLE voucher asked for more than its
    balance is refused too.
  - A replay of an earlier use and an already spent voucher answer as before,
    because both are decided first.
- **The holder's loyalty account gate is skipped** for a partner use: the value
  was paid for and is held, and the customer authenticated on the partner's
  platform. It is the one spend path without it.
- **The guessing lockout is keyed by partner + merchant + `endUserRef`**
  (`VoucherGuessGuard.attemptAs`), so one MWOS account guessing codes locks that
  account, never MWOS as a whole.
- **Each use owes its amount to the merchant**: `voucher_redemptions.settlement_status`
  PENDING → SETTLED through the provider's `settle`, after the use commits.
  Never settled inside the redeem transaction.

### The funding port and the simulator

- `VoucherFundingProvider`: `fund` (NEVER retried), `status` (a read, retried),
  `settle` (idempotent by redemption id). `NONE` refuses every generate
  (`503 FUNDING_UNAVAILABLE`, nothing recorded).
- **`SIMULATED` is staging only** and WARNs at every boot. Everything confirms
  at once, except: INNBUCKS_CODE waits `simulated-delay`; a `partnerReference`
  starting `SIMFAIL-` is refused (`FLOAT_INSUFFICIENT`, or `PAYMENT_EXPIRED` for
  a code), `SIMSLOW-` confirms after the delay, `SIMSLOWFAIL-` is refused after
  it, and `SIMDOWN-` never reaches the provider (`503 PROVIDER_UNAVAILABLE`:
  use a new reference). Responses say `funding.simulated: true`.
- **`PartnerVoucherReconciler`** (every 15 s, ShedLock `partnerVoucherReconcile`)
  resolves open legs, issues funded orders that have no voucher yet, and
  settles PENDING uses. Each write is row-locked and compares its state first.

### Expired partner vouchers: the money goes back where it came from (D1, owner decision 2026-11-13)

**30 days after a partner voucher expires with value left, its remaining
balance is paid back to the account that paid it into holding. InnBucks keeps
none of it.** Not built yet; it ships with the real provider, because it uses
the same bank calls.

- **Where the money goes, by how the voucher was paid** (the order records it):
  - `CASH`, `CARD_SWIPE`, `MERCHANT_COLLECTED`: the issuer's account, whose float
    paid holding at the sale;
  - `INNBUCKS_CODE`: the customer's InnBucks wallet that paid the code;
  - Flow 2 (paid at the redeem): nothing. No money is held for an unpaid code,
    and a paid one is spent at once.
- **Why not the other two options.**
  - InnBucks keeping it: InnBucks only holds this money for others. Keeping it
    looks bad, likely needs compliance sign-off, and gives InnBucks a reason to
    want vouchers to expire.
  - Always refunding the customer: a customer who paid cash at an agent may have
    no InnBucks wallet, so the money would be stuck again. It would also go
    around the issuer, which owns the customer relationship.
- **The issuer answers its own customers' claims** under its own terms. The
  agreement with each issuer must say that unspent value comes back to it at
  expiry, and its customer terms should state the expiry. **Still open:**
  compliance must confirm that no rule on unclaimed balances in trust overrides
  this.
- **The 30-day grace.** The voucher stops working at `expiresAt`, as today. The
  money stays in holding until `expiresAt + 30 days`, which gives a customer who
  just missed the date time to reach the issuer. No endpoint extends an expired
  voucher. If one is ever added, it may only work inside the grace, before the
  release.
- **The shape to build:**
  - a nightly release job (ShedLock) that finds partner vouchers past
    `expiresAt + grace` with a balance left (a part-used voucher releases only
    what is left);
  - the same once-only leg pattern as funding and settlement: PENDING before the
    call, no transaction open, never sent twice, resolved by asking the
    provider;
  - a release record of its own, not a redemption: no redemption fee is billed
    on it (the issue fee stands), and the reconciliation reads holding = paid in
    − redeemed − released;
  - a message to the customer after the release commits: for an issuer refund,
    "Your MWOS voucher ending 4308 expired with USD 5.00 unused. The amount has
    been returned to MWOS; contact MWOS about it."; for an InnBucks-code sale,
    that it is back in their wallet;
  - the grace as config (`LOYALTY_VOUCHER_PARTNER_EXPIRY_RELEASE_GRACE`, default
    `P30D`).
- Customers are already warned before expiry: the 08:00 voucher expiry warning
  (`LOYALTY_EXPIRY_WARNING_DAYS`, 7) covers partner vouchers. The longest
  validity a partner may set stays 365 days.

### Not built yet — before any production use

- **The real provider:** InnBucks' `/bank/api/payment` and `/bank/api/deposit`,
  on the fleet `BANK_API_*` login. It is waiting on the platform team's answers:
  - which call and `type` serve each step;
  - cents or dollars;
  - what a repeated `participantReference` does, and whether there is a status
    call by reference (without one, an unknown outcome cannot be resolved
    safely);
  - sample responses;
  - the account numbers, and whose account each call debits.
- **The expiry release (D1)**, as decided above.
- **The bank side of the holding reconciliation.** The daily reconciliation of
  our own records and its alerts are built (V70, below). Comparing against the
  bank waits for the real provider to report a balance (`holdingBalance`). That
  change must decide how legs in flight and settlements not yet recorded are
  allowed for before `BANK_MISMATCH` pages.
- **Revoke and transfer** of a partner voucher (both refused today).
- **Whether the middleware sends outlet and terminal (D26).** They are optional
  unless the link sets `require_terminal`.

### Config and gateway

`LOYALTY_VOUCHER_PARTNER_ENABLED`, `_AUDIENCE` (e.g.
`innbucks-loyalty-vouchers:zw-staging`), `_FUNDING` (NONE | SIMULATED),
`_MAX_CLOCK_SKEW`, `_MAX_LIFETIME`, `_MIN_VALUE`, `_MAX_VALUE`,
`_PER_PHONE_DAILY_COUNT`, `_PER_PHONE_DAILY_VALUE`, `_CURRENCIES`,
`_DUPLICATE_WINDOW`, `_CODE_PAYMENT_TTL`, `_SIMULATED_DELAY`. The gateway route
lives in ticketing-system: `loyalty-voucher-partner-route`, POST only, the three
exact paths, IP-keyed fail-safe limiter, before `loyalty-service-route` (the
catch-all keys on the `Authorization` header, which these calls do not send).

Pinned by `PartnerRequestVerifierTest`, `VoucherPartnerAuthFilterTest`,
`IpLiteralsTest`, `PartnerSigningKeysTest`, `SimulatedVoucherFundingProviderTest`
and `PartnerVoucherFlowIT` (the whole flow through real signed requests and
Postgres).

## Partner vouchers usable at partner merchants: `redeemableAt` (V68)

**Owner decisions (2026-11-12):** a tenant's voucher can be accepted at another
tenant's merchants (MWOS vouchers at Bola Bet; later Simbisa vouchers at ZUVA).
Tenants onboard their own partners: one invites, the other accepts. InnBucks
(SUPER_ADMIN) oversees and acts for tenants with no login. On generate, the
partner sends `redeemableAt`: left out = the issuer only, `"ANY"` = every partner,
or merchant codes (owner, 2026-11-12, matching the middleware's partner guide).
A yes/no `generic` field was tried in between and dropped.

- **Partnerships** (`voucher_partnerships`, `voucher_partnership_merchants`,
  `VoucherPartnershipService`, `/loyalty/partnerships`):
  - A tenant invites another by its tenant code, naming its own merchants. The
    invited tenant accepts with its own merchants, or declines. Either side can
    change its own merchants or end it. Statuses: INVITED, ACTIVE, SUSPENDED,
    DECLINED, ENDED. One live partnership per pair of tenants
    (`uq_voucher_partnership_live_pair`, whichever side invited).
  - Writers: MERCHANT_ADMIN / TENANT_ADMIN / PLATFORM_ADMIN / SUPER_ADMIN with
    `X-Tenant-Id`. A merchant admin puts in only merchants it administers
    (`MerchantAuthz`). A SUPER_ADMIN acts for any tenant by sending its id, and
    the row records `*_on_behalf`.
  - SUPER_ADMIN only: `GET /loyalty/admin/partnerships`,
    `POST /loyalty/admin/partnerships/{id}/suspend` (reason required) and
    `/reinstate`. Who invited, answered or ended is shown to InnBucks only.
  - **The staging switch `LOYALTY_PARTNERSHIP_AUTO_ACCEPT`** makes an invitation
    ACTIVE at once with every active merchant of the invited tenant, marked
    `auto_accepted`. It is ignored (boot ERROR) unless voucher funding is
    SIMULATED, so it can never move real money across a partnership nobody
    agreed to.
- **`redeemableAt` on partner generate** (`PartnerVoucherService.redeemable` /
  `resolveRedeemableAt`): optional; a list, or a single string.
  - **Left out** (or naming only the issuer): the voucher works at `merchant`
    only, as before V68.
  - **`"ANY"`** (any case, alone; with codes it is `400 Validation failed`) adds
    every merchant that is: an ACTIVE link of the SAME partner; an active escrow
    merchant, other than the issuer; and in the issuer's own tenant (the tenant
    is the brand) or in an ACTIVE partnership in which both merchants take part.
    Never refused: with no partner, the voucher works at the issuer only.
    `ANY` is reserved: the partner admin refuses it as a merchant code.
  - **Codes** (trimmed, upper-cased, de-duplicated, the issuer's own dropped, at
    most 20): each must pass the same test, or the generate is
    `400 MERCHANT_NOT_A_PARTNER` naming every refused code, before anything is
    recorded.
  - **Worked out once, for a new order**, and fixed on the order and then the
    voucher (`redeemable_merchant_ids`, TEXT). A replay never asks again, so an
    order made before a partnership ended still replays.
  - **Left out of every list:** a merchant another partner serves (a partner
    voucher is redeemed through the partner that sold it), and one whose
    partnership is SUSPENDED.
  - It joins the idempotency fingerprint only when it reaches past the issuer
    (`|redeemableAt=ANY` or the sorted codes).
  - Generate and inquire return `redeemableAt`: every merchant, the issuer
    first, by the partner's codes and names.
- **Redeem and inquire at a listed merchant** (`VoucherService.usableAt`): a
  partner voucher is known at its own merchant and at the merchants in its list,
  across tenants. The partner's own voucher at any other merchant is
  `403 NOT_REDEEMABLE_HERE` (the partner guide's 006 "provider not permitted",
  2026-11-12), still a COUNTED guess; anything that is not the partner's own is
  the counted unknown code, as before.
  - The signature is checked with the voucher's OWN tenant
    (`signPayload(v.getTenantId(), …)`).
  - A suspended partnership refuses use at the other side's merchants:
    `409 PARTNERSHIP_SUSPENDED`. An ENDED one does not: vouchers already sold
    stay usable until they expire (owner default).
  - **The redemption row keeps the voucher's tenant and records the REDEEMING
    merchant**, so settlement pays that merchant and it is billed the redemption
    fee (`usesBetween` keys on `merchant_id`). The issuer pays the issue fee.
- **Messages:** the issue message and the expiry warning name every merchant
  ("Show this code at any MWOS or Bola Bet checkout"). The use notice says where
  it was used (`VoucherUse.usedAtMerchantId`).
- **`JwtFilter` skips `/loyalty/partner/` WITH the slash.** Without it the prefix
  skip swallowed `/loyalty/partnerships` and every call was a 401. The test that
  found it is `VoucherPartnershipFlowIT`.
- **Not built yet:**
  - vouchers accepted on credit (a till's or a promo's, not held in escrow) and
    who-owes-whom statements;
  - the "open to any tenant" setting;
  - a fee-payer option per partnership (the redeemer pays today);
  - `redeemableAt` on till issue and purchase orders;
  - reports by redeeming merchant;
  - a partner merchant served by a DIFFERENT partner (integrator): a voucher is
    redeemed through the partner that sold it.
- Pinned by `VoucherPartnershipFlowIT` (real signed requests and Postgres: use at
  the partner, payment and fees to the redeemer, what "ANY" and named codes
  include and refuse, suspension, ending, replay, the invitation rules,
  merchant-admin authority),
  `VoucherPartnershipServiceTest`, `NotificationGatewayTest` and
  `VoucherUseNoticeTest`.

## Partner vouchers paid at the redeem: Flow 2 (V69, owner's go 2026-11-12)

**A partner generate with no `funding` gives the customer a code and moves no
money. The customer pays it in full at one of the issuer's agents, whose redeem
carries the payment, from the agent's account straight to the issuer.** The
partner guide (v1.0.0-4) calls it "provider-funded". Nothing is held for it, so
**there is no voucher until it is paid**.

- **The code waits on its order.** `voucher_purchase_orders.pay_at_redeem` and
  `reserved_code` (unique, `uq_vpo_reserved_code`). `VoucherService` keeps voucher
  codes and reserved codes apart: `uniqueCode` / `allocateUniqueCodes` check both
  (setter-injected `purchaseOrders`). The order lives as long as the code
  (`partnerExpiry`: `validityDays`, else the merchant's validity) and has delivery
  channel NONE.
- **So an unpaid code is in no voucher total, wallet, expiry warning, fee or the
  holding account.** That is the reason for the shape; don't create the voucher at
  generate.
- **Generate rules:**
  - `channel` may be left out (ONLINE);
  - SINGLE only (`400 USAGE_NOT_ALLOWED` for MULTIPLE);
  - the issuer only (`400 REDEEMABLE_AT_NOT_ALLOWED`);
  - the code is always in the response (it is worth nothing until paid);
  - the customer gets "To pay MWOS USD 10.00, give code … at any MWOS agent
    before 12 Dec 2026." (`notifyPayAtRedeemCode`, sent after the order commits).
- **Status words are the partner guide's:** an unpaid code reads ISSUED, with
  `voucher.payAtRedeem: true`, `voucherId: null` and `funding.status: AT_REDEEM`.
  While a payment is in flight it reads PENDING. Once paid, the voucher's own
  REDEEMED, with `funding.status: CONFIRMED`. Inquire by code carries
  `payAtRedeem` too, which is how a POS knows to take the money first.
- **The payment is a `voucher_redeem_payments` attempt, shaped like a funding
  leg:**
  - claimed under the guessing lockout and the order's row lock;
  - PENDING before the call, which is made with no transaction open and is
    never sent twice;
  - resolved by `provider.status` (inquiries and the reconciler's third pass);
  - CONFIRMED or FAILED.
  - The leg is `FundingLeg(... Destination.MERCHANT)`, keyed by the attempt id.
  - At most one PENDING or CONFIRMED attempt per code (`uq_vrp_live_per_order`):
    a second agent gets `409 PAYMENT_IN_PROGRESS`.
  - A FAILED attempt moved nothing; the code can be paid again under a new
    reference.
  - The redeem's reference is unique per merchant (`uq_vrp_reference`): the same
    request replays, other content is `422 IDEMPOTENCY_MISMATCH`, another code is
    `409 DUPLICATE_REFERENCE`.
  - Evidence (card approval code, collection reference) pays one sale or one
    payment, across both tables.
- **The payment rules:**
  - `funding` is required (`400 PAYMENT_REQUIRED`);
  - CASH, CARD_SWIPE or MERCHANT_COLLECTED (cash and card at a POS only);
  - the full value or no amount (`PARTIAL_USE_NOT_ALLOWED` /
    `INSUFFICIENT_VOUCHER_BALANCE`);
  - `merchant` is the issuer, the one paid (a code at another merchant is
    `NOT_REDEEMABLE_HERE`, counted);
  - `CURRENCY_MISMATCH` and `EXPIRED` as for any voucher.
  - `funding` on any OTHER voucher is `400 PAYMENT_NOT_NEEDED`
    (`ALREADY_REDEEMED` once spent): it was paid for when it was sold, so a
    second payment is never taken.
- **CONFIRMED becomes the voucher in one transaction**
  (`completePayment` -> `VoucherService.issueAndSpendAtRedeem`):
  - the voucher takes the reserved code, is REDEEMED at once with one full first
    use at the issuer, and that use is already SETTLED (the money went straight
    to the merchant, so `trySettle` never pays it out of holding);
  - the order is PAID (`paid_via` from the method);
  - the customer gets "We received your payment of USD 10.00 to MWOS for code
    ending 4308." after commit.
  - A failure leaves the attempt CONFIRMED with no voucher, and the reconciler
    retries. The money has moved, so it must finish; the unique index keeps the
    code from being paid twice meanwhile.
- **Fees and reports:** the voucher is issued and used in the period the payment
  confirmed, so the issuer is billed both the issue and the redemption fee then,
  like a Flow 1 voucher sold and spent there. An unpaid code is billed nothing.
- **Two guide rules this change also brought into line:**
  - an InnBucks code is ONLINE, APP or API only (`fitsChannel`);
  - a MERCHANT_COLLECTED sale without `collectedVia` and `collectionRef` is
    `400 COLLECTION_DETAILS_REQUIRED` (was the generic "Validation failed").
- **Staging:** the SIMFAIL-, SIMSLOW-, SIMSLOWFAIL- and SIMDOWN- prefixes on the
  redeem's `reference` drive the payment. The real provider (InnBucks
  `/bank/api/payment` + `/bank/api/deposit`) is not built.
- **Rollback is clean:** the previous image ignores the columns and the table. An
  unpaid code then reads as an unknown code; a paid one is an ordinary used
  voucher.
- Pinned by `PayAtRedeemFlowIT` (real signed requests and Postgres: no voucher
  before payment, paid and spent at once, refused payments, a slow payment and a
  second agent, six agents racing for one code, the rules, replay, expiry) and
  `PayAtRedeemMessagesTest`.

## Partner voucher money: statements and the holding reconciliation (V70)

**Owner's go (2026-11-13): who is owed what for partner vouchers, and a daily
check that the holding account adds up.** Everything is computed from the rows
the partner flow already keeps (orders, vouchers, redemptions, Flow 2 payments).
Nothing keeps a running total of its own, so a figure cannot drift from its rows.

- **`PartnerLedger` holds every query.** Its shared fragments (`HELD_VOUCHER`,
  `PAID_IN_ORDER`, `NOT_SETTLED`, `STUCK_*`) are bracketed and spliced in by
  `sql()`. Change a fragment once, and every figure moves with it.
- **Holding only sees Flow 1.** A "held" voucher is a partner voucher that no
  pay-at-redeem order issued. A Flow 2 code's order, voucher and use are left out
  of every holding figure, because the agent pays the issuer directly.
  `PartnerMoneyIT` fails if that exclusion is dropped (checked).
- **The reconciliation, per currency:**
  - expected in holding = paid in (Flow 1 sales with funding CONFIRMED) minus
    settled out (uses SETTLED from holding);
  - accounted for = unspent balance of held vouchers (expired ones included,
    until D1 releases them) + uses not SETTLED (PENDING or ATTENTION, owed to
    the redeeming merchant) + funded sales whose voucher is not issued yet;
  - `ledger_difference` = expected minus accounted, and must be 0. Anything else
    is `LEDGER_MISMATCH`: our own records disagree, which no outside event
    explains. It is a bug, and it pages.
  - **When the D1 release is built**, a release leaves both sides in the same
    change: expected becomes paid in − settled out − released, and a released
    voucher's balance must leave the expired figure. Change one without the other and
    every release is a `LEDGER_MISMATCH`.
- **The bank comparison waits for the real provider.** It uses
  `VoucherFundingProvider.holdingBalance(currency)`, which defaults to empty:
  - `bank_difference` = the provider's balance minus expected; non-zero is
    `BANK_MISMATCH`;
  - until a provider reports a balance, both bank columns stay NULL. A provider
    that fails to answer leaves them NULL for that run; it is not a difference;
  - `funding_in_flight` (legs sent, outcome unknown) is stored beside it, because
    a leg the bank has booked and we have not can explain a bank difference;
  - **the real provider's change must decide how in-flight legs and unrecorded
    settlements are allowed for before `BANK_MISMATCH` pages.**
- **One snapshot.** All figures are read in ONE read-only, REPEATABLE READ
  transaction, so a sale committing mid-run cannot make a false difference. The
  provider is asked after that transaction closes; the run is written in its own
  transaction.
- **`partner_reconciliation_runs` (V70)** holds one row per currency per run.
  It is append-only, enforced by a trigger. `trigger` is SCHEDULED or MANUAL,
  with `triggered_by`. The CHECKs keep the two bank columns NULL together.
- **Stuck items are warnings, never figures.** They are counted on the row and
  listed live (oldest first, at most 50) on the admin view:
  - funding PENDING since before `stuck-after`, or an InnBucks code AWAITING past
    its expiry;
  - a use not settled since before it;
  - a Flow 2 payment PENDING, or CONFIRMED with no voucher recorded;
  - a funded sale with no voucher.
- **Daily job:** `PartnerHoldingReconciliationJob` runs at 04:17 UTC
  (`LOYALTY_VOUCHER_PARTNER_RECONCILIATION_CRON`) under ShedLock
  `partnerHoldingReconciliation`. It runs only where the partner API is enabled;
  the off switch is `LOYALTY_VOUCHER_PARTNER_RECONCILIATION_ENABLED=false`. The
  stuck threshold is `LOYALTY_VOUCHER_PARTNER_RECONCILIATION_STUCK_AFTER` (PT1H).
- **Metrics:**
  - `loyalty.partner.reconciliation.runs{outcome=balanced|ledger_mismatch|bank_mismatch|failed}`
    is registered at 0;
  - gauges `loyalty.partner.holding.ledger_difference{currency}`, `.expected`,
    `.bank_difference` (only once a bank figure exists),
    `.stuck{currency,kind}` and `loyalty.partner.reconciliation.last_run_seconds`;
  - the gauges register at the first run, so a cell with the partner API off
    shows no "balanced" zero and no stale-run alert.
- **Endpoints** (`PartnerVoucherMoneyController`, `/loyalty/partner-vouchers`,
  no `X-Tenant-Id`, `no-store`):
  - `GET /merchants/{merchantId}/statement?from=&to=`, a merchant's statement.
    Open to SUPER_ADMIN, the merchant's own MERCHANT_ADMIN (through
    `requireCallerMayReadMerchant`) and `loyalty-reports:read`. **Not to
    SHOP_ADMIN, deliberately**: it is the business's money, not a branch's. It
    shows, for the period: uses at the merchant by issuer (both flows), settled
    to it, Flow 2 payments to it, its sales into holding by method, and where its
    vouchers were used. As they stand now: owed to it (with each use, at most
    200, `owedUsesTruncated`), and its vouchers' unspent and expired value.
  - `GET /statement?from=&to=`, every partner merchant (InnBucks).
  - `GET /reconciliation?limit=`, the recent runs plus `stuckNow`.
  - `POST /reconciliation/run`, SUPER_ADMIN only.
- **Periods** are UTC days, `from`/`to` inclusive. The default is the month of
  `to` up to `to` (today). An inverted range is `400 RANGE_INVERTED`. Statement
  amounts are at 2 decimals; reconciliation amounts at 4, as stored.
- **No gateway change**: `/loyalty/partner-vouchers/**` rides
  `loyalty-service-route`. It does not start with `/loyalty/partner/`, so
  `JwtFilter` and the partner auth filter treat it like any staff path.
- **Rollback is clean**: the previous image ignores the table. The runs stay as
  history.
- Pinned by `PartnerMoneyIT` and `PartnerHoldingReconciliationTest`.
  - `PartnerMoneyIT` uses real signed partner requests and Postgres, and checks
    by how much each figure MOVED, because other ITs share the database. It
    covers: two merchants and a partnership, every figure, an owed use listed as
    stuck, a dollar removed from a voucher becoming `LEDGER_MISMATCH` with its
    metric, the append-only trigger, both statements, and the authorization.
  - `PartnerHoldingReconciliationTest` covers the arithmetic, the bank path and
    the job's switches.

## Guide review fixes (2026-12-14)

Found while writing the Super app and Foundry portal frontend guides; owner's go
to fix them in one PR (2026-12-14). Each was checked against master (6e348c4)
first. No Jira ticket.

1. **The fraud hold counts only guessing and someone else's voucher**
   (`FraudService.VELOCITY_REASONS` = INVALID_CODE, NOT_ASSIGNEE).
   - A plain customer reaches the EXPIRED, ALREADY_REDEEMED (spent or revoked),
     WRONG_MERCHANT and BLOCKED_USER refusals only for a voucher held on their
     OWN proven phone (the holder check, NOT_ASSIGNEE, runs first in
     `doRedeem`). Counting them blocked a customer who retried their own spent
     voucher five times in a minute, and only support lifts a hold.
     BAD_SIGNATURE is a fault in our stored row, not something a presenter can
     produce. BLOCKED_DEVICE and USAGE_EXCEEDED are written by nothing.
   - **A QR consume of an unknown token is QR_NOT_FOUND** (V80 widens
     `chk_fraud_attempts_reason`), never INVALID_CODE: the QR token is 192 random
     bits, nothing to guess. Every QR refusal is recorded and never counted.
   - Every refusal is still RECORDED (`fraud_attempts`, `loyalty.fraud.rejected`,
     `caller_phone`); only the count that blocks is narrowed. Rows written as
     INVALID_CODE by a QR consume before V80 keep that value.
2. **`QrConsumeRequest.userId` is optional for a plain customer.** Left out,
   the recipient is the account on the caller's PROVEN phone in the QR's tenant;
   a customer who never used the program had none and could not scan its QR.
   It is looked up first (no write), and created only once the token has
   verified (tenant, signature, unused, live), through `findOrCreatePending`
   (`lockPhoneForCreate`, PENDING unless the phone is registered, the phone's one
   global wallet), with the QR's merchant (a transfer QR: the sender's) as where
   it was enrolled. Lock order: the QR row, then the phone's create lock. The
   earn is any earn to a PENDING account: it accrues, spending waits for
   registration. A `userId` that is sent is checked exactly as before
   (`require` + `requireCallerOwns`). A caller that proves no phone (staff,
   mixed tokens) and sends none gets the old bean-validation answer, `400
   "Validation failed"`, `data.userId: "must not be null"`, before the tenant is
   resolved (`QrService.userIdRequired`).
3. **Partner vouchers in the app.** `VoucherResponse.redeemableIn` (appended
   last, `NON_NULL`) is `"PARTNER"` on a partner voucher for exactly the callers
   who see its whole code (its holder on their own customer session, and
   SUPER_ADMIN; the mapper's `codeWithheld` decides both), and absent for
   everyone else, tills included, and on every ordinary voucher. It names no
   partner. **The holder's in-app redeem of it is `409 PARTNER_VOUCHER`** "This
   voucher can only be used through the partner service it was bought on, not
   here." (`AccessPolicy.holdsPartnerVoucher`: a plain customer whose proven
   phone matches the stored holder in any spelling, as `seesPartnerCode`
   compares). Not recorded as fraud evidence, not a `VoucherCodeGuessException`,
   so no guess and no hold. Checked after the tenant match and before the
   partner branch; anyone else (another customer, a till, a till token carrying
   the holder's number, a mixed token) still gets the counted unknown-code 404.
   The public staging surface acts as the holder (`asCustomer`), so it answers
   the 409 too, as the app would.
4. **A points transfer note is at most 100 characters** (`TransferRequest.reason`
   and the public test twin, `@Size(max = 100)`): it is stored as the reference
   of both ledger rows, `loyalty_transactions.reference` VARCHAR(100). Over 100
   used to pass validation and fail at the INSERT (a 409 from the integrity
   handler). The column is not widened.
5. **The voucher transfer `note` is not stored anywhere**, and there is no
   transfer record to keep it in (the transfer rewrites the voucher row; the
   messages are fixed copy), so no migration was added for it: the schema now
   says it is accepted and not stored.
6. **Swagger only** (no behaviour change): the generic 403 body on
   `/loyalty/session/exchange` and the partner admin; `redeemScope` on
   `/me/vouchers`; the QR consume example (`currency`, `baseAmount`, the real
   `C:<id>:<ref>` reference); `balanceAfter: null` on `/users/{id}/transactions`;
   QR issue's 403 `CROSS_TENANT` for another program's USER `sourceId`; the
   partner registration 404 now reads "Partner registration is not enabled on
   this deployment." (built without `notFound`, which appended " not found");
   "tenant not found" / "rule not found"; the bean-validation shape on shop,
   rule and campaign examples (and campaign's `BAD_DATES`); redemption rate's
   `NO_REDEMPTION_RATE`, the validation 400 (BAD_RATE is unreachable through
   validation) and the generic 403; rule deactivate (`endsAt` unchanged,
   `CROSS_TENANT`); always-present keys added to VoucherResponse,
   MerchantResponse, ExchangeRateResponse and TenantResponse examples; the
   adjust 403s (`ADJUSTMENT_LIMIT_EXCEEDED`, `ADJUSTMENT_DAILY_LIMIT_EXCEEDED`);
   PublicTestController's stale MULTI_USE and authenticated-twin text; QR
   `ttlSeconds` documented (under 30 is raised to 30, no maximum: the Foundry
   till screens' merchant QRs may send any value, so no cap was added).
   **Checked and left:** the till guest-checkout doc is right (a missing
   `reference` gets a server-generated `SHOP-<uuid>`; REFERENCE_REQUIRED is the
   earn endpoint's), and the invoice `CROSS_TENANT` examples already match the
   code (generate: "merchant belongs to a different tenant", pay: "wrong
   tenant", the list answers another program's merchant with the 404).

**What clients notice:** the Super app: a partner voucher carries
`redeemableIn: "PARTNER"`, its in-app redeem is `409 PARTNER_VOUCHER`, QR
consume no longer needs `userId`, a transfer note over 100 characters is a 400
`data.reason`, and a customer is no longer fraud-held for retrying their own
voucher or for stale QR scans. The Foundry portal: SUPER_ADMIN sees
`redeemableIn` too; the fraud feed shows `QR_NOT_FOUND` for new unknown-QR
rows; Swagger corrections. Tills: nothing (`PosGuideV26ShapeTest` and
`PosGuideV26ContractIT` unchanged; a till's voucher list gains no key, its
refusals keep their codes).

**Rules not to break:** a new refusal reason joins `VELOCITY_REASONS` only if it
means guessing or another person's voucher; the QR consume never records a
counted reason; an account is created for a QR scan only after the QR verifies,
only for the PROVEN phone, and only through `findOrCreatePending`;
`redeemableIn` follows the code's visibility, never wider; a partner voucher
still answers the unknown code to everyone but its holder.

**Deploy:** loyalty-service alone. V80 rewrites one CHECK on `fraud_attempts`
(a brief lock; quiet time). **Rollback:** the old image cannot read a
`QR_NOT_FOUND` row (the fraud feed would fail on it), so before `set image`
back run `UPDATE fraud_attempts SET reason = 'INVALID_CODE' WHERE reason =
'QR_NOT_FOUND';` (the CHECK accepts both). Rollback reopens the holes.

Pinned by `FraudVelocityCountsOnlyGuessingTest`, `PartnerVoucherInAppRedeemTest`,
`PartnerVoucherRedeemableInTest`, `GuideReviewFixesIT` (Postgres: the QR account
creation, its race, QR_NOT_FOUND under V80, the own-voucher and guessing counts,
the 100-character note), `FraudReasonCheckConstraintTest`, and the updated
`QrConsumeEvidenceAfterTransactionTest` and `PointsAbuseRacesIT` (both pinned
the old INVALID_CODE reason for an unknown QR token).

## Super app reads: transfer limits and where a voucher spends (2026-12-14)

Two read-only endpoints so the Super app can show a rule BEFORE the customer
meets its refusal (owner's go, 2026-12-14; no Jira ticket). `MeSpendInfoController`,
both keyed by the token's PROVEN phone through `MeController.requirePhone`
(FC-77): a staff, business or gate token is `400 NO_PHONE_CLAIM` like every
`/me` read. Neither needs `X-Tenant-Id`; both answer `Cache-Control: no-store`.

- **`GET /loyalty/users/me/transfer-limits`** (`TransferService.limitsFor`):
  `minPoints`, `wholePointsOnly: true`, `maxPerWindow`, `window` (ISO-8601,
  `PT24H`), `usedInWindow`, `remainingInWindow` (never below 0),
  `recipientRule: "LOCAL_MOBILE"`, `recipientCountry` (`innbucks.country`, through
  `UserService.recipientCountry`, the value `normalizeLocalMobile` checks).
  `maxPerWindow`, `usedInWindow` and `remainingInWindow` are null when the cell
  has no count (`max-per-window` 0). A phone with no MAIN wallet has used 0, and
  the read creates nothing (`WalletService.findMainWallet`, never `mainWallet`).
  **Advisory**: no sender lock, so a transfer racing it can make it one out of
  date; the transfer's own refusal wins.
- **`GET /loyalty/users/me/vouchers/{voucherId}/where`** (`VoucherPlacesService`):
  `{voucherId, redeemScope, redeemableIn?, merchants: [{merchantId, name,
  category, shops: [{shopId, name, address}]}], truncated}`. ACTIVE merchants
  and shops only, merchants and shops by name; a merchant may list no shop. A
  partner voucher answers `redeemableIn: "PARTNER"` and `merchants: []` (spent
  only through its partner); the key is absent otherwise. At most 200 merchants
  and 200 shops (`MAX_MERCHANTS`, `MAX_SHOPS`, the shop query asks 201),
  `truncated: true` when either was cut. Never a voucher code.

**Rules not to break:**
- **One definition of the transfer count**: `TransferService.sentInWindow`
  (`transfer-out` ledger rows of the MAIN wallet since now minus `window`). The
  limit refuses on it and the read shows it. Never a second query.
- **One definition of where a voucher redeems**: `VoucherService.acceptsAt`. The
  redeem's `WRONG_MERCHANT` asks it (lazily: the acceptor and issuer are read
  only for a BRAND voucher away from its issuer, as before), and the list puts
  every ACTIVE merchant of the voucher's program through it. A merchant-less
  (legacy) voucher is pinned to none, as the redeem has always treated it. Change
  the rule there and nowhere else.
- **One definition of an open place: `VoucherService.takesVouchers`** (owner
  decision, 2026-12-14: a voucher redeem at an INACTIVE merchant is refused).
  A merchant, or a shop, takes vouchers only while ACTIVE. The list filters
  merchants and shops through it (the status queries are only a pre-filter), and
  the redeem refuses through `requireOpenForVouchers`:
  - **the till's own shop** (the token's `shopId` pin; a customer, a merchant
    admin and the public surface carry none) switched off: **`400 SHOP_INACTIVE`
    "This shop isn't accepting purchases right now."**; else the **redeeming
    merchant** switched off: **`400 MERCHANT_INACTIVE` "merchant is not active;
    no loyalty operations will run"**. The till checkout's own codes and words
    (`ShopCheckoutService`), shop first as there.
  - **Order:** after every fact about the voucher (unknown code, partner, signature,
    `NOT_VOUCHER_OWNER`, the reference REPLAY, EXPIRED, REVOKED,
    ALREADY_REDEEMED) and BEFORE `WRONG_MERCHANT`, so a till of a switched-off
    merchant learns that rather than "wrong merchant", and a retry of a use made
    before the switch-off still replays it. Before saying a place is closed, the
    caller must be entitled to redeem there (`requireMayRedeemAt`): staff naming a
    merchant they do not administer still get `NOT_MERCHANT_OWNER`.
  - **Never fraud evidence, never a counted guess, nothing spent, no REJECTED
    row**: it is the shop's state, not the caller's guess.
  - The merchant is read with `MerchantService.findInTenant` (never throws), so
    an unknown or another tenant's merchant keeps its old answer.
  - **Only the REDEEMING merchant is asked.** A BRAND voucher whose ISSUER is
    switched off is still taken by its business's other, open merchants (the
    value belongs to the business, and deactivation keeps unspent vouchers);
    the list shows them, never the issuer.
  - **Not on the partner API** (`partner != null`): a partner redeems only at
    its own escrow merchant, governed by the partner link, and its sale
    (`generate`) does not read the merchant's status, so refusing the redeem
    alone would sell vouchers nobody can spend. Gating both is the owner's call.
- **Holder only, one 404**: `AccessPolicy.holdsVoucher` (`@Decision`): the
  proven phone equals the resolved holder (`VoucherService.holderPhone`), exactly
  as the customer redeem compares, or, for a partner voucher, any stored spelling
  (`holdsPartnerVoucher`). An unknown voucher, another customer's, bulk stock
  with no holder and a staff token are all `404 "404 NOT_FOUND"` "voucher not
  found". It is NOT `/me/vouchers`' key (assigned account in the caller's
  accounts); where the two could differ, `where` follows the redeem.

**Production:** two new paths, nothing else. The redeem refactor keeps every
code, message, order and lookup (`BrandWideVoucherPostgresIT`, the POS guide
tests and the whole suite pass unchanged). No gateway change: `/loyalty/**` is
already routed by `loyalty-service-route`. **The status rule (2026-12-14)
changes one thing:** a voucher redeem at a switched-off merchant (any caller
but a partner) or from a till of a switched-off shop, which used to succeed, is
now the 400 above; active merchants and shops are unchanged. No migration; the
redeem reads the merchant (served from the persistence context the authz read
uses) and, for a till with a shop pin, one shop row.

**Deploy:** loyalty-service alone, no migration, no config. Rollback is a clean
`set image` (the two paths 404 again).

Pinned by `TransferLimitsReadTest` (the read and the transfer count through the
same query over the same window; no wallet created, no lock), `VoucherPlacesServiceTest`
(scopes, exclusions, escrow, partner, the 404s, truncation, every listed merchant
is one `acceptsAt` accepts), `VoucherPlacesPostgresIT` (real Postgres: every
listed merchant redeems the voucher and every unlisted ACTIVE merchant of the
program is refused `WRONG_MERCHANT`), `MeSpendInfoSecurityTest` (real chain and
tokens) and `AuthorizationPolicyEnforcementTest`; the status rule by
`VoucherRedeemPlaceStatusTest` (each refusal, nothing spent, no fraud, staff
who do not administer the merchant learn nothing, open places unchanged) and
`VoucherPlacesPostgresIT` (every switched-off merchant is neither listed nor
accepted, a switched-off issuer's BRAND voucher spends at its open siblings, a
till of a switched-off shop is refused, a pre-switch-off use still replays).

## Customer support (`/loyalty/support/**`, V55)

A call-centre agent can find a customer by phone across EVERY tenant, read
their whole loyalty record, keep notes, message them, and take a small set of
corrective actions. Owner decisions (2026-09-30), all binding: permissions live
in user-service's `PermissionCatalog` and are granted by a user-service
migration; a typed SMS/WhatsApp may only go to a customer ON RECORD, resolved
server-side — an agent can never type a destination; case management is notes
+ message log + activity log, **no tickets**. The table names, error codes,
limits and message shapes are a SHARED CONTRACT with marketplace-service, which
builds the same surface; change them only in lock-step.

- **Permission-gated, never role-gated.** `JwtFilter` turns each `perms` claim
  entry shaped `^[a-z][a-z0-9-]*(:[a-z][a-z0-9-]*)+$` into a BARE authority and
  drops everything else. That shape check is load-bearing: without it a perms
  entry `ROLE_SUPER_ADMIN` would satisfy `hasRole('SUPER_ADMIN')` and
  `SERVICE_LOYALTY-OTP` the session-exchange scope. Codes are lowercase and
  colon-namespaced, every other authority here is uppercase, so the sets never
  meet, and `TenantContext`'s plain-customer test only reads `ROLE_*` — a
  permission can ADD support authority and nothing else. Missing, non-array or
  non-string claim = no permissions; there is no roles→perms backfill here (it
  lives only in user-service), so a pre-perms staff token cannot use support
  until its holder signs in again. Perms are ignored on a phone-scoped
  loyalty session. Pinned by `JwtFilterPermissionsTest`.
  - `loyalty-support:read` (look up + read), `:manage` (notes, voucher resend,
    sign-out), `:supervise` (adjust/reverse points, unblock, the oversight feeds),
    `customer-messages:send` (typed messages; shared with marketplace). All
    PLATFORM scope; constants in `SupportPermissions`, `@PreAuthorize` built from
    them — `hasAuthority` only, never `hasRole`.
  - **SUPER_ADMIN reaches support through its `*` wildcard, which user-service
    expands at mint time — not through the role.** A SUPER_ADMIN role with no
    perms claim is a 403 on every support endpoint; `SupportSecurityTest` walks
    every endpoint through that case and four others.
  - **No `X-Tenant-Id`, no `TenantContext`, no role list.** Support is
    platform-wide. It reuses service logic through narrow methods that take the
    acting agent explicitly (`TransactionService.adjustAs` / `reverseAs`), so it
    never depends on — and must never be added to — `requireCallerOwnsOrIsAdmin`,
    `MerchantAuthz`, `VoucherService.requireCallerMay*` or any other role list.
- **Lookup sessions keep phones out of URLs.** The phone is typed once, into the
  BODY of `POST /customers/lookup`. On record = the phone appears in
  `phone_registrations` (live or revoked), `loyalty_users`, `wallets`, a voucher
  (assignee / sender / transferred-from) or a voucher order (payer / assignee /
  sender). Found: a `CUSTOMER_LOOKUP` activity row whose id IS the `lookupId`,
  and the 360. Not found: 404 `customer_not_found` and a `SEARCH` row holding
  only the MASKED phone (the lookup method is deliberately not transactional so
  that row commits despite the 404). A `lookupId` resolves to its phone only
  for the agent who made it and only for `loyalty.support.lookup-ttl` (12h);
  someone else's, an expired one and a made-up one are the same byte-identical
  404 `lookup_not_found`. Every drill-down (transactions, ledger, vouchers by
  role, voucher orders, notes, messages) writes its own `VIEW_*` row.
- **Masked phones, no voucher codes, anywhere.** Every response masks phones
  (`****4567`); `support_activity.subject_id` and `support_message.recipient_msisdn`
  hold the full E.164 at rest (it is the query key), `detail` never does. No
  support DTO has a voucher-code field — an agent who could read a code could
  spend it; the resend exists so the holder gets it without anyone else seeing
  it. Voucher sender phones and all three order phones were stored AS TYPED, so
  lookups match every spelling of the number (`PhoneSpellings`: `+263…`,
  `263…`, `0…`, bare national); spaces/dashes are not matched.
- **Record-bound messaging** (`SupportMessageService`, contract §4). Channels
  SMS / WHATSAPP / SMS_THEN_WHATSAPP. The last needs EITHER channel: it tries
  SMS when SMS is provisioned, and WhatsApp when WhatsApp is — after a failed
  SMS, or directly when the cell has no SMS — and is 503 only when neither is;
  `failureCode` names what was tried (`sms_failed` / `whatsapp_failed` /
  `sms_and_whatsapp_failed`). Body HTML-stripped, signed `- InnBucks Loyalty Support`
  on a new line, capped on the FINAL text: 459 SMS characters after
  `SmsTextSanitizer` (three GSM-7 segments), 1000 WhatsApp. A send checks only
  the legs it will try (`legsFor`, the same rule as the preview): an
  SMS_THEN_WHATSAPP send on a cell with no SMS is held to the WhatsApp cap, and
  used to be refused at the SMS one while the preview said it fit. **The sanitiser
  turns `:` and `/` into spaces, so a full URL never survives SMS** — the
  preview shows the agent that. **Link detection is STRICT and
  character-identical to marketplace's** (`SupportMessageComposer.URL_LIKE`):
  any `scheme://`, `www.`, an IPv4 address (bare or with a path), and a bare
  `name.tld` with or without a path — labels are Unicode letters, so a Cyrillic
  look-alike (`innbucks.cо.zw`) is SEEN and refused, never skipped — and an
  e-mail address is judged by its domain. The host is taken after the LAST `@`
  of every token (so `innbucks.co.zw@evil.example` is `evil.example`) and must be
  an `allowed-link-host` or a subdomain of one. NFKC runs first, so full-width
  characters cannot hide a link. Accepted false positive: a missing space after
  a full stop (`Thanks.Your`) reads as a domain, and the refusal tells the agent
  to add the space. `SupportProperties` refuses to BOOT on an allowed host that
  is not plain ASCII (`IDN.toASCII` round-trip) or carries a path, and on a
  WhatsApp cap above the gateway's own 1600. Order is load-bearing: validate
  (503 `channel_unavailable` before any row) → claim a PENDING row (both limits,
  every kind: 60/agent/rolling hour counting every attempt; 5/recipient/rolling
  24h counting what was SENT or is PENDING, and a FAILED attempt only for
  `failed-attempt-hold`, 1h) → gateway call OUTSIDE any transaction → complete
  the row + `MESSAGE_SENT`. **A failure holds the customer's slot for an hour,
  not the day**: one agent retrying a failing gateway used up the customer's day
  for every agent. It still holds it for that hour because the gateway clients
  cannot tell a refusal from a timeout that delivered. The customer's quota is
  shared by every agent on purpose: it protects the customer. The
  claim takes two Postgres advisory locks (agent, then recipient — fixed order,
  no cycle) so two concurrent sends cannot both squeeze under a limit. All
  attempted channels failing is 502 `message_not_delivered` carrying the FAILED record. A
  process dying between claim and complete leaves a PENDING row that still
  counts. **Preview never refuses on length** — it reports `characters` vs
  `maxCharacters` (the send refuses, 400 `message_too_long`); it does refuse a
  disallowed link or an empty body.
- **Voucher resend** sends the ISSUE template (`NotificationGateway.issueMessage`
  — one template, not two) to the looked-up phone only, for a voucher that
  phone HOLDS by the redemption holder rule and that is still live. `body` is
  NULL (it carries the code), and `chk_support_message_secret_body` makes the
  database refuse anything else.
- **Actions reuse the rules they correct.** Adjust goes through `adjustAs`:
  the SAME per-adjustment (5000) and per-operator-per-24h (20000) ceilings,
  counted against the AGENT as `posted_by`; **nobody is exempt on this path, a
  SUPER_ADMIN included** (`adjustAs(…, ceilingsForEveryRole = true)`): no one
  moves points alone from the console. A larger correction is a SUPER_ADMIN's,
  on the merchant screen (`POST /loyalty/transactions/adjust`, still exempt),
  under their own name. The customer gets the usual adjustment SMS. Adjust and
  reverse refuse a token with no `userUuid` (`403 agent_identity_required`) —
  the daily ceiling keys on `posted_by`, and an unattributed adjustment would
  be uncounted. Reverse keeps its lock and `ALREADY_REVERSED`; unblock keeps
  BLOCKED-only `USER_NOT_BLOCKED`. Every target (membership, transaction,
  voucher, merchant) must belong to the looked-up customer or it is a 404 — the
  same as not existing. **`GET /lookups/{lookupId}/memberships/{userId}/merchants`**
  lists what an adjustment's `merchantId` may name (the membership's programme,
  by name, INACTIVE included, paged): a membership with no history otherwise had
  nothing to take a merchant from. Programme data, so no activity row.
- **A reason goes where the action keeps one, never into `detail`.** Adjust →
  the transaction reference + ledger (`@Size(max = 96)`: `REV-` + reference must
  still fit VARCHAR(100)); reverse → the ledger (`@Size(max = 192)`:
  `reverse:` + reason ≤ 200) — both pinned to the entity columns by
  `SupportReasonWidthTest`. Sign-out and unblock have nowhere to keep a reason,
  so it becomes an internal note on the customer and the activity row names its
  `noteId`. **Sign-out revokes refresh chains; an access token already issued
  keeps working until its TTL** (it carries no user id the denylist could
  reach) — what stops is renewal. Swagger says so.
- **Error codes on this surface are lowercase** (`customer_not_found`,
  `lookup_not_found`, `link_not_allowed`, `support_message_rate_limited`,
  `channel_unavailable`, `message_not_delivered`, …) — the shared contract's
  style, so one console branches identically on loyalty and marketplace. The
  refusals of the REUSED rules keep their existing UPPER_SNAKE codes
  (`ADJUSTMENT_LIMIT_EXCEEDED`, `ALREADY_REVERSED`, `USER_NOT_BLOCKED`) rather
  than being translated. Refusals that carry data (429, 502, some 400s) are
  `LoyaltyDataException`, which has its own handler so `data` is not dropped.
- **Append-only by SHAPE and by TRIGGER.** `SupportActivity` and `SupportNote`
  are `@Immutable` and their repositories extend `Repository` with save and
  reads only — and V55's `support_log_is_append_only` refuses any UPDATE or
  DELETE on either table in Postgres, so no future code path can add one.
  `support_message` is completed once by a guarded bulk UPDATE
  (`outcome = PENDING`), and `support_message_is_final` makes that the only
  change a row can see: a completed row never changes, who/what/to whom never
  changes (only `body` may, while PENDING). **The one delete is retention
  (V63)**: a `support_activity` or `support_message` row more than 12 months
  old may be deleted, and the triggers refuse anything younger, whoever asks.
  `SupportRetentionPurgeJob` does it nightly (ShedLock `supportRetentionPurge`,
  plain SQL in the job so the repositories stay append-only by shape, cutoff
  computed by Postgres on the trigger's clock). `support_note` is never deleted:
  notes are case history, not a log. A longer period is
  `LOYALTY_RETENTION_SUPPORT_MONTHS`; a shorter one needs a migration (a lower
  setting is raised to 12). The schedule is the module's proposal for the data
  protection officer; nothing is old enough to go before Sep 2027. The same triggers guard
  marketplace-service's copies (shared contract); **V63's retention and the
  failed-attempt hold are not mirrored there yet** — the same change is owed
  in market-place. A test that must AGE a row
  goes through `SupportTestBase.maintenanceUpdate` (`session_replication_role =
  replica` for one transaction); the application has no such path. Pinned by
  `SupportMessageFlowTest.supportTablesAreAppendOnly`.
- **There is no tamper-evident audit chain in this service** (user-service,
  payment-service and marketplace have one). `support_activity` is THE record
  of who looked at which customer and what they did, written in the same
  transaction as the action it describes; the triggers stop the application
  rewriting it, but someone with database-owner access still could. Porting the
  chain here is a separate item.
- **Deliberately NOT done:** tickets or case states; dispute-like decisions
  (a bigger correction than the ceilings allow is SUPER_ADMIN's, as for
  merchants); an email channel; any typed destination number; any support
  edit/delete of notes; reversal ceilings (a reversal of a large DEBIT
  adjustment credits uncapped — an existing gap on the merchant endpoint too).
- **Latent bug in the MERCHANT endpoints, found here and NOT changed:**
  `POST /loyalty/transactions/adjust` accepts a `reason` up to 1000 characters
  into `loyalty_transactions.reference` VARCHAR(100). Measured: 101+ characters
  fail the INSERT and come back as `409 CONFLICT` "…the original may already
  have succeeded" — it did not. The earn request's `reference` has no `@Size`
  at all (101+ → `409 DUPLICATE_REFERENCE`). The support caps above are sized to
  avoid both; fixing the merchant contract is a separate change.
- **A reversal's reference is cut to the column, and only `uq_txn_reverses_id`
  means ALREADY_REVERSED** (`TransactionService.reversalReference` /
  `isReversesIdConflict`). `REV-` + a reference of 97+ characters (a long
  adjustment reason, or the reversal of a reversal: `REV-REV-…`) used to
  overflow VARCHAR(100), and the catch mapped every integrity failure to
  `409 ALREADY_REVERSED`, which the merchant endpoint's Swagger tells clients to
  "treat as success" — so the transaction could never be reversed, and the
  client was told it had been. The cut counts code points, as Postgres does.
  The reference is a label (`reverses_id` is the link, and ADJUSTMENT rows are
  outside V16's reference index), so a cut value cannot collide. Any other
  integrity failure now propagates. Pinned by `TransactionServiceTest` and
  `SupportActionFlowTest`.
- **Config** (`loyalty.support.*`, `SupportProperties`):
  `LOYALTY_SUPPORT_LOOKUP_TTL` (PT12H), `LOYALTY_SUPPORT_MESSAGE_SIGNATURE`,
  `LOYALTY_SUPPORT_SMS_MAX_CHARACTERS` (459),
  `LOYALTY_SUPPORT_WHATSAPP_MAX_CHARACTERS` (1000, ≤ 1600),
  `LOYALTY_SUPPORT_ALLOWED_LINK_HOSTS` (innbucks.co.zw),
  `LOYALTY_SUPPORT_MESSAGES_PER_AGENT_PER_HOUR` (60),
  `LOYALTY_SUPPORT_MESSAGES_PER_RECIPIENT_PER_DAY` (5),
  `LOYALTY_SUPPORT_FAILED_MESSAGE_HOLD` (PT1H, 1 minute..24h);
  `LOYALTY_RETENTION_SUPPORT_ENABLED` (true), `LOYALTY_RETENTION_SUPPORT_MONTHS`
  (12, never fewer), `LOYALTY_RETENTION_SUPPORT_PURGE_CRON`. Channels use the
  existing `BANK_API_*` / `WHATSAPP_*` settings; a `change-me` WhatsApp key
  counts as unprovisioned.
- **No gateway change.** It rides `loyalty-service-route` (`/loyalty/**`) and
  is NOT an internal surface: authenticated like any staff endpoint, no
  `permitAll`, no deny route.
- Pinned by `JwtFilterPermissionsTest`, `SupportSecurityTest`,
  `SupportCustomerFlowTest`, `SupportMessageFlowTest`, `SupportActionFlowTest`,
  `SupportMessageComposerTest`, `SupportReasonWidthTest`, `PhoneSpellingsTest`
  and the `LoyaltyDataException` case in `GlobalExceptionHandlerDispatchTest`.

## `loyalty.voucher.*` binds; old vouchers are re-signed (2026-12-16)

**`LoyaltyProperties.Voucher`'s canonical constructor carries
`@ConstructorBinding`, so `loyalty.voucher.*` binds.** Found in the bot-abuse
work (2026-12-16), no ticket (owner: these batches run without tickets). The
record has back-compat constructors, so Spring Boot found no constructor to
bind, bound nothing, and `LoyaltyProperties` fell back to its placeholder:
every voucher was signed with `change-me-voucher-secret-…` (public, in this
repository) whatever `LOYALTY_VOUCHER_SECRET` said, and every other
`LOYALTY_VOUCHER_*` / `LOYALTY_FRAUD_*` / `LOYALTY_CARD_POS_CURRENCIES` value a
host set was ignored. `ProductionSecretsGuard` reads the raw property, so it
passed. **A record with more than one constructor bound by
`@ConfigurationProperties` must mark the one to bind**: without it nothing
fails, the defaults just stay.

- **What the signature guards:** a voucher is found by its code in the
  database and its stored signature is then checked, so the placeholder let
  anyone who could write `vouchers` rows insert a voucher that verifies. It did
  not let anyone forge a code from outside.
- **What changes when this deploys:** vouchers are signed with the host's
  configured secret; any `LOYALTY_VOUCHER_*` override a host set starts to
  apply. The unbound fallbacks equal the yaml defaults (365 days, fraud 5 per
  60 s, 30-minute orders, USD/ZWG, 1000 a bulk), so a host that overrides
  nothing sees only the secret change.
- **Old vouchers keep working:** `VoucherSignatureCheck` accepts a signature
  under the configured secret, or under the placeholder while
  `loyalty.voucher.accept-legacy-signature` (`LOYALTY_VOUCHER_ACCEPT_LEGACY_SIGNATURE`,
  default true) holds, counted on
  `loyalty.voucher.legacy_signature{outcome="accepted"}`. Constant-time.
- **`VoucherSignatureRekeyJob` re-signs them** (2 minutes after start, then
  hourly, ShedLock `voucherSignatureRekey`): keyset pages of 500, each page its
  own transaction, a guarded `UPDATE … WHERE id = ? AND signature = <old>` only
  for a row whose stored signature is the placeholder's signature of its own
  payload. The version column is not bumped, so an in-flight redeem never fails
  for it; if that redeem saves the old signature back, the next run fixes it.
  Stops scanning after a run that re-signs nothing; does nothing when the
  configured secret is the placeholder. Counted on `outcome="resigned"`.
  `LOYALTY_VOUCHER_REKEY_ENABLED=false` switches it off; the test profiles do.
- **Then switch legacy off:** once `outcome="accepted"` stays flat and the job
  logs "none left on the placeholder secret", set
  `LOYALTY_VOUCHER_ACCEPT_LEGACY_SIGNATURE=false` on the host. Until then, a
  placeholder-signed row inserted by someone with database write access still
  verifies, as before this fix.
- **Rollback:** the previous image ignores `loyalty.voucher.*` again and signs
  with the placeholder, so vouchers the job re-signed would fail its check
  (`BAD_SIGNATURE`). Roll back only with the job not yet run, or accept those
  refusals; rolling forward again is clean.
- Pinned by `VoucherPropertiesBindingTest` (fails without the annotation: the
  bound secret is the placeholder), `VoucherSignatureCheckTest` and
  `VoucherSignatureRekeyJobTest`.

## Cryptography & key management (OWASP A02)

At-rest sensitive fields are keyed/hashed, never plaintext: loyalty voucher/QR
payloads via **HMAC-SHA256** (keyed by `loyalty.voucher.secret` /
`loyalty.qr.secret`); denylist tokens via SHA-256. Every keyed secret is an env
var and guarded by `ProductionSecretsGuard`, which fails boot under a deployment
profile (an active-profile set with no `dev`/`test`/`it`/`local` — including the
empty set) on a `change-me` placeholder or a too-short `JWT_SECRET`. Contract
pinned by `ProductionSecretsGuardTest`. Boot-required: `JWT_SECRET`,
`INTERNAL_API_TOKEN`, `LOYALTY_VOUCHER_SECRET`, `LOYALTY_QR_SECRET`,
`REDIS_PASSWORD`.

JWT verification is **dual-alg** (Stage-1 of the fleet's HS256→RS256 migration):
`JwtUtil` selects the verification key by the token's own `alg` header — RS* →
optional `jwt.public-key` (PEM), else the HS256 `jwt.secret`. Keys are optional
env vars (`JWT_PUBLIC_KEY`); default is HS256.

**Every PEM parser here accepts the key on one line** (`JwtUtil` and
`RegistrationAssertionVerifier`, kept in lock-step with ticketing's
`FederationAssertionVerifier`). An env-file value is one line, so a PEM arrives
with its breaks as literal two-character `\n` escapes, and those are dropped
before Base64-decoding. Without that the backslash failed the boot ("Illegal
base64 character 5c"), which is how user-service crash-looped the production
cell on its first federation key (2026-10-02). Any other stray character still
fails the boot, on purpose. Pinned by `JwtUtilPublicKeyPemTest` and
`RegistrationAssertionVerifierTest.provisionedKeyShapes_areAccepted`.

## CI/CD & supply-chain integrity (OWASP A08)

Invariants — weakening any needs a deliberate, called-out reason:

- **Every third-party GitHub Action is pinned to an immutable commit SHA** with a
  trailing `# vX.Y.Z` comment — never a movable tag. Dependabot's
  `github-actions` ecosystem bumps the SHA + comment together.
- **Every workflow declares least-privilege `permissions:`.** Default
  `contents: read`; escalate per-job only where needed (`pull-requests: write`
  for dependency-review; `packages/id-token/attestations: write` on Release).
- **Testcontainers pulls through `mirror.gcr.io` in CI** (2026-12-16, owner's
  go, no ticket): the `verify` steps of `ci.yml` and `release.yml` set
  `TESTCONTAINERS_HUB_IMAGE_NAME_PREFIX: mirror.gcr.io/`, Google's public
  mirror of Docker Hub. On 2026-12-16 from about 20:16 UTC Docker Hub answered
  GitHub's runners 401 "incorrect username or password" for anonymous pulls
  (CI never logs in), so every Postgres and Redis test failed to start. The
  prefix covers every image Testcontainers starts, `testcontainers/ryuk`
  included. **A new test image must exist on the mirror** (check
  `https://mirror.gcr.io/v2/<repo>/manifests/<tag>`); local runs are
  unaffected. The Release image build uses the same mirror: `setup-qemu-action`
  pulls `mirror.gcr.io/tonistiigi/binfmt`, `setup-buildx-action` runs
  `mirror.gcr.io/moby/buildkit:buildx-stable-1` and mirrors `docker.io` (the
  `eclipse-temurin` base images) through `buildkitd-config-inline`. A new base
  image must be on the mirror too. The same change is in ticketing-system;
  change them together.
- **The full test suite gates the image build.** `release.yml`'s `test` job is
  a `needs:` of the build job, because the Dockerfile builds with `-DskipTests`
  and `ci.yml` is a SEPARATE workflow with no ordering relationship to this one
  — so without it a merge can publish, tag and SBOM an image from a commit
  whose tests never ran. That was live until 2026-11-27: Release run 331 (the
  #259 merge) had exactly one job and pushed `sha-30eed84` with no test
  anywhere in the workflow that produced it. Same gate `market-place` and
  `ticketing-system` carry. It is deliberately NOT conditioned on the event: a
  `needs:` on a SKIPPED job skips the dependent too, so gating it to pushes
  would stop the build job running on the `pull_request` events this workflow
  subscribes to for Dockerfile/pom changes. The cost is that a PR touching one
  of those paths runs the suite twice; that is the cheaper side of the trade.
- **Release scans before it pushes, then signs.** Trivy scans the locally-loaded
  image (CRITICAL/HIGH, os+library, `--ignorefile .trivyignore`) and gates the
  push; only then is the image pushed with SLSA provenance + SBOM
  (`provenance: mode=max`, `sbom: true`) and a GitHub-native build-provenance
  attestation (with the OIDC retry step for transient token flakiness).

  **Called-out exception (this repo is PRIVATE):** the two
  `attest-build-provenance` steps are gated on
  `github.event.repository.private == false`. GitHub does not offer
  build-provenance attestations for **user-owned private** repos — the step
  fails `Failed to persist attestation: Feature not available for user-owned
  private repositories`. That is a permanent capability gap, not the transient
  OIDC blip the retry wrapper was built for, so the retry (which deliberately
  has no `continue-on-error`) failed on every run and **red-lined the whole
  Release workflow after the image was already scanned and pushed** — the #255
  and #256 merges both failed exactly that way, at the final step, with the
  image in GHCR. Only the GitHub-native attestation is lost: images still ship
  with buildx SLSA provenance (`provenance: mode=max`) + SBOM, and Trivy still
  gates the push. `gh attestation verify` will not work here until the repo is
  public or org-owned. The gate costs nothing once it is, and re-enables itself
  with no edit — same shape as `dependency-review`'s, and the same one
  `ticketing-system` carries.

  **So a red Release run no longer implies a missing image.** Check whether the
  `Push image + attach provenance & SBOM` step itself succeeded before
  concluding a deploy is blocked — on both of those merges it had, and the
  `sha-<commit>` tag was pullable the whole time the workflow showed failed.
- **`.trivyignore` is a governed waiver list** — every entry needs an owner +
  reason + review-date comment. Prefer fixing/upgrading over waiving; POM CVE
  overrides live in `pom.xml`.
- **CI tests on the JDK the image ships on: 25** (`ci.yml`'s `java-version`,
  the Dockerfile's `eclipse-temurin:25-jdk` / `25-jre`). CI used to run on 21
  while the image built and ran on 25, so a green CI did not prove the image
  worked. **Bytecode still targets 21** (`<java.version>21` through `<release>`,
  which also checks the code against the JDK 21 API — never `-source`/`-target`).
  Lombok is an explicit `annotationProcessorPaths` entry because JDK 23+ javac
  no longer runs a processor it only finds on the classpath (that broke the
  JDK-25 image build once). `dependabot.yml` ignores `eclipse-temurin` major
  bumps: move the Dockerfile and `java-version` together, to the next LTS, in
  one PR.
- **PR-time SCA**: `ci.yml`'s `dependency-review` flags any *new* High/Critical
  direct dependency a PR introduces (diff-scoped). **Called-out exception:** the
  `dependency-review` job is **gated to public repos**
  (`github.event.repository.private == false`) AND its step carries
  `continue-on-error: true`, because the action needs GitHub's Dependency Graph,
  which on a **private** repo requires paid GitHub Advanced Security — without it
  the action hard-errors and reds every PR. Belt-and-suspenders: an earlier gate
  on `repository.visibility == 'public'` did NOT skip (that payload field read
  as truthy on this private repo, so the job ran and failed), so the `if` now
  uses the canonical `repository.private` boolean AND `continue-on-error`
  guarantees the "not supported" error can never red a PR even if the metadata
  is wrong again. **This repo is PRIVATE** (confirmed 2026-11-27), so the gate
  fires and `dependency-review` reports `skipped` on every PR — PR #257
  included. **dependency-review gives no PR-time SCA here** (the OSV scan
  below does, since 2026-12-09). An earlier revision of this
  section claimed the repo had been made public and that the job "runs here
  normally, as it does on `ticketing-system`"; it did not, and a reader was
  being told a control was live that reports `skipped` on every run. If the repo
  is ever made public, or GitHub Advanced Security is licensed for it, the job
  re-enables itself with no edit here — the `if` is evaluated per run. Until
  then, a PR introducing a High/Critical dependency is caught by the OSV scan
  (next bullet), and by Trivy on Release after merge. The gate and `continue-on-error` stay: they cost
  nothing and are what keeps the "not supported" error off every PR.

- **OSV dependency scan on every PR and push (`ci.yml` `osv-scan`, 2026-12-09,
  owner decision, no ticket)** is the PR-time SCA this private repo now has,
  with no GHAS. It scans the dependency set Maven RESOLVES (a CycloneDX SBOM,
  test scope included, from `cyclonedx-maven-plugin:2.9.3:makeAggregateBom`,
  run from the command line: no pom change) with OSV-Scanner, and fails on a
  HIGH or CRITICAL advisory through `.github/scripts/osv_gate.py`
  (OSV-Scanner has no severity threshold of its own). The gate also fails
  closed on a severity it cannot read, on a report of fewer than 50 packages
  (a broken SBOM must never pass as "no findings"), and on an
  `osv-scanner.toml` waiver without `reason = "@owner: …"` and an
  `ignoreUntil` review date; its tests run in the same job. **Waivers live in
  `osv-scanner.toml`, governed like `.trivyignore`**; a fix is a pom override
  in the "CVE overrides" block. Lower findings are listed in the job summary
  (on 2026-12-09: `opentelemetry-api` 1.62.0, GHSA-ccrj-gw8r-854m, MODERATE,
  fixed in 1.67.0, Boot's BOM version). The same job, script and file are in
  ticketing-system; change them together.
  - **Why not OSV-Scanner on the pom directly:** its resolver re-derives the
    tree from BOM imports, and in ticketing-system it could not resolve five of
    eight modules and skipped them with a log line, so a pom scan can pass with
    parts of the build unscanned.
  - **Why not Google's reusable workflow:** it needs `security-events: write`
    to upload SARIF to Code Scanning (GHAS on a private repo) and fails on
    every severity. The scanner action it wraps is used directly, pinned by
    commit SHA, in a `contents: read` job.
  - **Residual, stated:** that action runs `ghcr.io/google/osv-scanner-action`
    by TAG (`v2.7.1`), so the image is not pinned the way Trivy's tarball is.
    The job holds no write scope and no persisted token, but the image sees the
    source. Swapping it for the release binary pinned by SHA-256 closes it, at
    the cost of Dependabot no longer bumping it.

  **Fixture hygiene does not depend on the repo being private.** Read access is
  always wider than whoever is in the room — collaborators, future org members,
  any CI or analysis service with a token, and anyone the repo is later opened
  to — and git history is permanent, so a value committed once survives a later
  scrub and travels with every clone. A stub transcribed verbatim from a live
  response once put a real customer's name and bank account number in this repo
  on exactly that basis — see `InnbucksSessionClientContractTest`, where the
  shape is real and the values are now placeholders. Private is not a reason to
  relax it; it only means a mistake is caught later rather than sooner.

### Qodana must import the project, or every finding is noise

`qodana_code_quality.yml` + `qodana.yaml`. **A green Qodana job proves
nothing on its own — read the log.** Two lines mean the scan had no classpath:

```
Roots jar:///data/cache/.m2/.../<some>.jar!/ ... were not resolved
Qodana - Sanity summary
```

`Roots ... were not resolved` is the failed Maven import; `Sanity summary` is
the fallback that follows it. Qodana's "sanity" inspections run against a
project with no dependencies, so what they report is invented: on PR #257 the
job posted "8 new problems" including `Call to 'BigDecimal' method without a
rounding mode argument` for a diff that contains no `BigDecimal`. **Do not fix
findings from such a run** — re-read whatever the scan reports once the import
works, and judge those on their merits.

Two things keep the import working, and **the log is the only proof of
either**:

- **The linter in `qodana.yaml` must match the CLI the pinned action bundles**
  (`common/cli.json` in `JetBrains/qodana-action`; v2026.2.2 ships CLI
  2026.2.2, so the linter is `jetbrains/qodana-jvm-community:2026.2`). A
  mismatch is only a `##[warning]You are using a non-compatible Qodana linter
  ... with the current CLI`, and the job still passes. **Dependabot bumps the
  action and never touches `qodana.yaml`**, so its PR re-breaks this unless the
  linter moves in the same PR — the open
  `dependabot/github_actions/JetBrains/qodana-action-2026.3.1` needs linter
  `2026.3` merged with it, not after it.
- **The dependencies must be on the runner before the scan**, resolved straight
  into the directory the linter reads its local repository from: the action's
  `cache-dir` (`${{ runner.temp }}/qodana/caches`), which the container sees as
  `/data/cache`. Hence the `dependency:go-offline` step with
  `-Dmaven.repo.local=${{ runner.temp }}/qodana/caches/.m2`, and a plain
  `actions/cache` of that path keyed on `pom.xml` with **no `restore-keys`** —
  a near-miss restore is a partial Maven repository, which is the failure
  itself.

`use-caches: false` is deliberate: the action's own GitHub cache is one opaque
blob of IDE indexes, project caches and `.m2` restored across linter versions,
and a stale one is indistinguishable from a good one. Both this section and the
settings it describes landed 2026-11-27; before that the repo had no Qodana
notes at all, which is how a 2025.3 linter sat against a 2026.2.2 CLI
unnoticed.

`pr-mode: false` keeps PR scans whole-project. Worth keeping that way: a
changed-files scan of a broken import can stay quiet while the full scan on
`master` reports dozens of phantom problems, which hides the breakage in
exactly the place it would be noticed.

### The first clean run's four findings, triaged (2026-11-27)

The first scan with a working import reported four problems, all High, with
`pr-mode: false` and `The analysis used no baseline` — so all four are
whole-project, not a diff. **None of the four is a defect.**

**Locations do not appear in the PR comment**, which carries counts only. They
come from the `Qodana for JVM` CHECK RUN's annotations, which `use-annotations:
true` already publishes:

```sh
gh api repos/MpofuSlim/InnRewards/commits/<sha>/check-runs \
  --jq '.check_runs[] | "\(.id) \(.name)"'
gh api repos/MpofuSlim/InnRewards/check-runs/<id>/annotations \
  --jq '.[] | "\(.path):\(.start_line) \(.title) :: \(.message)"'
```

Line numbers drift as the files change; the paths and titles identify a finding. Reach for that FIRST. It is already in every run, so it needs neither
`upload-result: true` nor a throwaway branch to carry one.

- `VoucherService:1832` (1745 at the triage) — `BigDecimal.ZERO.setScale(4)`. `setScale(int)` throws
  only when rounding is NECESSARY, and scaling the constant zero UP never
  rounds. It keeps the scale uniform with `baseAt`'s other branches. Left alone.
- `VoucherService:1685` (1598 at the triage) — `balanceAfter == null` "always false when reached".
  Short-circuit: the disjunct is reached only when `balanceBefore != null`, and
  that branch assigned `balanceBefore.subtract(applied).setScale(...)`.
  Redundant, and kept deliberately — it states the rule ("either side absent
  means the whole base value") instead of making the reader re-derive it from
  the branch above.
- `PartnerVoucherService:1629` — `s == null` "always false". `HtmlSanitizer
  .stripAll` returns null only for null input, and `raw` is null-checked two
  lines above. Redundant defensive check. Left alone.
- `TillReversalGuard:80` — `key.equals(...)` "may produce NullPointerException".
  NOT live: `check` early-returns unless `CallerDetails.isPosApiKey()`, and that
  is true only when `currentUserId() != null`. Qodana cannot carry the guarantee
  across two separate reads of a thread-local, so it reports the dereference.
  **But that leaves the safety of a money-reversal authorization check resting
  on an invariant held in another class and enforced by nothing**, so it is now
  pinned by `CallerDetailsPosKeyIdentityTest` — which fails if `isPosApiKey()`
  ever stops testing for null. A verdict of "not a defect" that nothing enforces
  is the kind of note that rots into a wrong one.

Also swept, because it is the shape that WOULD be a defect: every `divide(` in
`src/main` carries an explicit scale + `RoundingMode` or a `MathContext` (six
call sites), and the `setScale` above is the only bare one in main. An unrounded
`divide` of a non-terminating decimal throws `ArithmeticException` at runtime,
so re-run that sweep on its own rather than trusting an inspection count.

`Unused import` (`MerchantService:19`, `java.util.Set`) was real and is gone. It
is a SUGGESTED inspection, NOT in `qodana.starter` — it is reported under
`Qodana - Problems examples` and is not one of the four.

## The POS integration guide v2.4 is pinned by tests (FC-62, 2026-12-08)

**`PosGuideV24ShapeTest` (no database) and `PosGuideV24ContractIT` (Postgres,
CI) pin what the POS Integration Guide v2.4, the PDF already sent to till
partners, promises for every till call** (`/auth/pos/token` excepted, it lives
in user-service): who may call each endpoint, the request and response field
names, the request limits it quotes, the success messages, the error codes, a
same-reference retry that spends nothing, a voucher code read the same with
spaces or hyphens, voucher uses kept out of the shop feed, and no till endpoint
documenting a 422.

- **Never edit them to make a change pass.** A failure means the change breaks
  an integration built from that guide. Keep the promise, or issue a new guide
  version first and move the tests to it in the same PR, telling Tawanda.
- A change to a till endpoint (a role, a field, a code, a limit) is a guide
  change: run both before opening the PR.
- **The till's text fields stop at the guide's lengths (FC-66, 2026-12-08).** A
  points reversal `reason` is at most 192 (the ledger stores `"reverse:" +
  reason` in a 200-character column) and an earn or burn `reference` at most 96
  (the column holds 100). Longer is a 400 "Validation failed" naming the field.
  Before the fix a long reason reached the till as a 500 and a long reference as
  a misleading "already being processed". `TillFieldLengthsTest` pins all three.

## Local build (no Docker in some sandboxes)

`@SpringBootTest`/Testcontainers need a Docker daemon; where absent, write
pure-JUnit tests (Validator, WireMock, Mockito) and let CI run the
container-backed ones. Compile/verify a single test with
`./mvnw -Dtest=<Test> -DfailIfNoTests=false test`.
