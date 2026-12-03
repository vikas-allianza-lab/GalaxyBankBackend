# Backend table-name update

This package updates Java backend SQL and JPA mappings to the database table names supplied by the user. The mobile API and portal API route annotations, DTOs, request/response fields, and business logic are not intentionally changed.

## Bank and branch correction

The source previously queried `MB002001` and `MB002002` as bank and branch masters. Per the supplied mapping, bank master is now `public."MB008002"` and branch master is now `public."MB008003"`. The existing `MB002001` through `MB002004` tables remain separate and unchanged in the mapping.

## PostgreSQL case

All uppercase table names are quoted, e.g. `public."MB001005"`, because PostgreSQL folds unquoted identifiers to lowercase.

## Deployment

The database rename is assumed to have already been completed. Deploy this backend only after checking that all mapped tables exist in the target schema. Run `mvnw.cmd clean test` from the project root and from `portal-api` on Windows.
