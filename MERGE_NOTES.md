# Merge notes: control panel (portal-api) + mobile backend

One Spring Boot app, one port (8080). API paths are unchanged. api hub (cbs-hub/) was not merged.

Run:  mvnw spring-boot:run   (from this folder, so .env is picked up)

## Conflicts and how each was resolved
| Conflict | Resolution |
|---|---|
| Spring Boot 4.1.2 (mobile) vs 3.5.7 (portal) | Stayed on 4.1.2; portal ported to Jackson 3 |
| Ports 8080 / 8081 | Single port 8080 |
| Portal context-path /api/v1 | Prefix added to portal controllers only |
| GET /api/v1/themes in both | With ?bank_code -> mobile response; without -> portal list |
| Two security configs | Two filter chains; portal URLs listed in PortalPaths.java |
| Two JWT filters | Each runs only in its own chain |
| /api/v1/branches public in mobile rules, protected in portal | Portal rule applies (token required) |
| Two PasswordEncoder beans | Both kept (mobile cost 12, portal cost 10) |
| Same class names | Full-class-name bean naming |
| Mobile global error handlers would affect portal | PortalDefaultExceptionAdvice |
| Duplicate activity-log filters | One kept; still tags src=PORTAL or src=MOBILE |
| CORS (portal only) | Still applied to portal URLs only |
| application.yaml + application.properties + portal yaml | One application.yaml; ddl-auto none (the effective value before) |
| Upload limit 5/6 MB vs 10/12 MB | 10/12 MB (KYC keeps its own 5 MB check) |
| DB pool | One shared pool, max 15 (DB_POOL_SIZE) |
| Two .env files | Shared values were identical; portal-only keys appended |
| portal-api/portal-api (older copy) | Not compiled; kept in docs/portal/old-copy |

New portal URLs must be added to PortalPaths.ROOTS, or they get mobile security.

## Older copy difference to check
The old RequestHandlingController returned an "onHold" count in /request-handling/counts.
The current one does not. The current one was kept.

## Not verified here
- Maven build (no access to Maven Central); compiled with javac against the jar's libraries
- PDF generation (openhtmltopdf was stubbed for compiling)
- Any real database or real request data
