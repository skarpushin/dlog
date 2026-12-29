# General SQL rules

* When writing SQL, do not use short aliases, use table names instead. In the case when the same table is involved in
  the query more than once, then define alias as full table name plus number.
* When writing SQL, prefer multi-line queries over one-liners.
* When changing existing queries, do not change the format from one-liners to multi-liners and vice versa.

# Liquibase migration script

* When creating a migration script, create a liquibase migration script using yaml only, similar to those that are
  already present. Use the same naming convention as the existing
  scripts. Get the ticket number from the name of the current git branch.
* The default `onFail` for migrations' preconditions is `HALT`.
* DO NOT put comments into liquibase DB migration scripts, like `comment: >-`
