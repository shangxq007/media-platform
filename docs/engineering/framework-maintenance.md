# Spring platform maintenance

The platform build maintainer reviews active versions monthly and before each release.
Check [Boot support](https://spring.io/projects/spring-boot#support), the
[Spring security feed](https://spring.io/security) and vendor advisories for the
installed Java 25 distribution. Plan the next supported minor at least 90 days
before the end of public support. Do not assume a commercial extension.
Triage applicable advisories immediately against the actual packaged libraries,
roles and exposed routes. Report credible deployment exposure to the operator
without contacting production. The owner decides integration and rollout separately.

## Version selection

Pin GA coordinates in the root plugin and BOM, module declarations and independent
verification inputs. Keep Java 25, the reviewed Gradle wrapper and Temporal family
aligned. Check the resolved graph, generator, annotation classpaths, offline locks
and both executable JARs. The API and workflow worker share the application JAR.
The media worker has a separate entry point. The optional AI adapter remains on hold.
Do not import its BOM into active modules. Record the owner, reason, test evidence
and deadline for any exception. Recheck at the next monthly review and expire it
before support ends or immediately on an applicable unmitigated advisory.

## Rehearsal and rollback

Follow [verification levels](../dev/verify.md) on a frozen commit. Capture matched
startup, queues, authentication, OpenAPI and a waiting workflow on the previous build.
Keep the documented proxy trust boundary. Boot 4.2 ignores forwarded prefixes by
default. Test any trusted prefix in isolation and never configure both strategy keys.
Keep Jackson 3 documentation trees separate from durable Jackson 2 codecs.

Use the controlled PG18 launcher. Compare fresh migration and an existing snapshot,
regenerate jOOQ outside Git and check pending and failed histories on disposable
copies. Runtime roles validate only. Replay both ways, resume the original wait,
exercise browser recovery and compare revision-pinned media. Preserve the complete
[review evidence](../governance/review-evidence-packaging.md).

Before reverting binaries, stop admissions, drain and fence writers, preserve
post-change data and confirm the old build can read and replay the current state.
If it cannot, isolate versioned workers or finish outstanding runs on the compatible
build before switching. Verify queue ownership and receipts after startup. Never
restore a stale database over newer work or use migration repair for a rollback.

### Revision decisions

Trace a save from RevisionPanel through creative-revisions, RevisionDeskController and RevisionDesk. Preview binds the selected head and decision sequence. Confirmation uses a fresh operation UUID. Correlate only that UUID and status in the authenticated project. Never log drafts, tokens or storage dumps. A receipt miss is inconclusive. Retry the identical in-memory intent or explicitly resolve under the same command lock before submitting another edit. Once confirmed, retry only history reads.

Change the record and Action rules in RevisionDesk and the scoped Spring schema in RevisionContract together. With the updated local app running, regenerate and check from the repository root:

```sh
bash scripts/api/export-openapi.sh http://127.0.0.1:8080 docs/api/openapi-preview-current.json
python3 scripts/api/generate-revision-types.py
./gradlew :platform-app:test --tests '*RevisionDesk*'
(cd frontend && npm run typecheck && npm run test -- src/product/workflows/Recovery.test.tsx)
```

RevisionText defines the shared nonblank pattern (Java whitespace) and 80/4000 Unicode code point limits. Keep spelling intact, including surrounding spaces and combining marks. RevisionContract exports these rules for both edit variants and both timeline rejection methods. Regenerate as above. RevisionPanel uses generated checks and counters because native maxlength counts UTF-16 units. A resolution is either closed with a null receipt or open with a matching committed receipt. Invalid pairs remain pending. Redact by outcome on access loss and forget the outcome on session retirement.
