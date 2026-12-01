# GalaxyBankBackend – PostgreSQL table rename backend changes

This source update aligns the mobile banking Spring Boot application and the bundled `portal-api` Spring Boot application with the supplied PostgreSQL table-name mapping.

## Updated areas
- JPA `@Table` mappings for `CustomerRegistry`, `MobileBankingUser`, `RegistrationChallenge`, and `MpinResetChallenge`.
- JdbcTemplate/native SQL references in mobile banking services, repositories, controllers, and portal API controllers.
- SQL migration and seed scripts under `src/main/resources/db/migration`, `portal-api/sql`, and `portal-api/payment-documents`.
- Uppercase PostgreSQL table names are explicitly double-quoted in SQL and JPA mappings, preserving the case-sensitive identifiers created by PostgreSQL `ALTER TABLE ... RENAME TO`.

## API compatibility
- REST endpoint paths, DTOs, request/response JSON fields, Java class names, and business logic were not intentionally renamed.
- In particular, `/api/v1/cards`, `/api/v1/branches`, and portal `/banks` and `/branches` routes remain API routes, not database table identifiers.

## Important deployment note
- Run the database table rename SQL against the target database before deploying this backend build.
- `ddl-auto: validate` is retained; it validates the renamed schema and does not perform the renames.
- Existing PostgreSQL foreign keys remain connected after table renames. No FK recreation is included.
- Review any external SQL, reporting jobs, BI queries, or other applications not included in this source archive.

## Verification status
- Source scan completed for the supplied old table identifiers in SQL table-reference positions.
- Maven compilation could not be completed in this environment because Maven was unavailable and the Maven Wrapper distribution download could not reach Maven Central. Run `mvn clean test` (or `mvnw.cmd clean test` on Windows) in your build environment before deployment.
