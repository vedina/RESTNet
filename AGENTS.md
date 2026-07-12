# AGENTS.md — RESTNet

Guidance for AI agents and new contributors working on this repository.

## What this is

**RESTNet** (`net.ideaconsult.restnet:restnet`) is a skeleton REST application framework
built on Restlet 2.0-M6, extracted from the AMBIT `ambit-rest` module (LGPL-3). It layers
HTTP resources, representation convertors, and task management on top of
**modbcum**'s streaming JDBC processors/reporters. Downstream AMBIT services build on it.

## Layout and build

Maven multi-module, parent POM at the repo root. Modules:

| Module | Content |
|---|---|
| `restnet-i` | Interfaces (tasks, `ICallableTask`, `ITaskResult`) |
| `restnet-c` | Core: resources, `RepresentationConvertor`/`StringConvertor`, task machinery |
| `restnet-rdf` | RDF/Jena representation support |
| `restnet-a` | AAA: OpenSSO/OpenAM users and policies |
| `restnet-db` | DB-backed resources: `QueryResource`, convertors, `DBConnection`, local AA (`DBVerifier`) |
| `restnet-u`, `restnet-userdb` | Local user support (resources + user database) |
| `restnet-sparql` | SPARQL endpoint |
| `restnet-app`, `restnet-b` | Application assembly |

Build: `mvn -DskipTests compile` (source/target 1.8; surefire is configured `skip=true`).

**modbcum dependency**: version is set once, in the parent POM property
`modbcum.version`. Only `restnet-c` (modbcum-i, -r) and `restnet-db`
(modbcum-c, -r, -q) declare modbcum artifacts, all via `${modbcum.version}`.

## Findings from the modbcum 1.1.0-SNAPSHOT review (2026-07-11)

modbcum 1.1.0-SNAPSHOT fixed connection/statement leaks (`UpdateExecutor` statement
leak; `QueryAbstractReporter` footer-vs-cleanup connection leak). Compatibility review
against this codebase, full reactor compile verified:

- **Only the `modbcum.version` property bump is required — no source changes.**
- All `QueryReporter` subclasses here (`UserJSONReporter`, `QueryHTMLReporter`,
  `QueryURIReporter`, `QueryRDFReporter`, `AbstractJSONReporter`, …) override only
  `header`/`footer`/`processItem`, so they inherit the fixed `process()` lifecycle.
  `TaskCreator` overrides `process()` but delegates to `super.process()` — also covered.
- No class here extends `QueryExecutor`/`UpdateExecutor`; the statement-closing fix
  applies transparently to `CallableDBUpdateTask` and `DBVerifier`.
- Behavioral note: `footer()` exceptions no longer propagate out of reporter
  `process()`. `OutputWriterConvertor`/`OutputStreamConvertor` already treated them as
  best-effort and close the reporter in their own `finally`, so nothing here observes
  the difference.

## Connection lifecycle architecture (know before touching)

- **Executors/reporters are long-lived fields, connections are per-request.**
  `DBVerifier` and `DbEnroller` each hold one `QueryExecutor` as a field and, on every
  auth/enrolment, do `setConnection(c)` → `process(query)` → release. The same executor
  therefore sees a new pooled connection on every request. This is the core reuse pattern
  modbcum's `setConnection` is written to tolerate: re-pointing at a fresh connection while
  still holding a stale or already-closed previous one must **not** throw — a failed close
  of the previous connection is logged and swallowed, never surfaced. Do not add a throw
  to that path; it would abort the re-point over a stale connection even when the new one
  is valid.
- **Mark shared/lent connections `setCloseConnection(false)`.** When a connection is owned
  by the caller and only lent to a processor, set `closeConnection = false` so the
  processor never closes it. `DbEnroller`, `CallableQueryProcessor`, and `PolicyAuthorizer`
  all do this; follow that when a connection outlives (or is shared beyond) one processor.
  `DBVerifier` now does too (see below); the connection is owned by `verify()`'s
  try/finally, not by the reused executor.
- **`QueryResource.getRepresentation()`** checks a c3p0 connection out at
  request-handling time, hands it to the reporter, and returns a Restlet
  `OutputRepresentation`. The connection is released only later, inside
  `Representation.write()` — `OutputWriterConvertor.write()` calls
  `getReporter().close()` in its `finally`. Every `catch` branch in
  `getRepresentation()` closes reporter + connection before rethrowing.
- **Streaming convertors release on `write()` or `release()`.** The two convertors that
  keep the connection checked out until streaming — `OutputWriterConvertor` and
  `OutputStreamConvertor` — close the reporter (and thus the connection) in `write()`'s
  `finally` on the normal path, and **also** override `OutputRepresentation.release()` as
  a backstop: if Restlet discards the entity without ever calling `write()` (client gone
  before streaming, HEAD, 304, …), `release()` still returns the connection to the pool.
  `close()` is idempotent, so the two paths don't double-return. The object/RDF convertors
  (`AbstractObjectConvertor`, `RDFJenaConvertor`) build fully in memory and close the
  reporter synchronously in `process()`, so they never hold a connection into `write()`.
  Residual gap: if Restlet neither writes nor releases the entity (a hard abort), the
  connection is still stranded — a c3p0 `unreturnedConnectionTimeout` would be the only
  true last-resort backstop, but it is blunt (must exceed the longest legitimate download)
  and is currently unset. When adding a streaming convertor, follow the same
  `write()`-finally + `release()` pattern.
- **`DBVerifier.verify()` is `synchronized` — keep it that way.** The verifier is a
  singleton shared across request threads (Restlet wires it once; AMBIT's `UserRouter`
  sets one anonymous `DBVerifier` per app), and `verify()` mutates the shared `query` and
  `executor` fields. Without synchronization, concurrent `/provider/` logins race on those
  fields and can cross-contaminate identifier/secret and connection — an auth-correctness
  bug. It opens a pooled connection per retry, and in `finally` releases deterministically
  with `executor.closeResults(rs)` → `executor.setConnection(null)` → `connection.close()`.
  (The sibling `DbEnroller.enrole()` is synchronized for the same reason.) If you ever make
  this lock-free, do it by removing the shared fields (per-call query + local executor),
  not by dropping the guard.
- **`CallableDBUpdateTask.doCall()`** owns its connection: commit/rollback, then
  `exec.close()` + `connection.close()` in `finally`. Follow this shape for new tasks.

## Build environment hazards (apply to modbcum too)

- **Keep the IDE's JDK aligned with the build (Java 8/11).** The corruption of
  `target/classes` seen during the review — Maven-compiled classes replaced by broken
  ones (unresolved cross-module types, superclasses erased to `Object`), producing
  phantom "cannot access Reporter" / "not an IProcessor" errors — came from the IDE's
  Java tooling compiling into the same `target/classes` with a much newer JDK than the
  Java-8 build. With the IDE pinned to JDK 11 this is resolved. If odd cross-module
  compile errors ever reappear, run `mvn clean` and rebuild, or build in a copy outside
  the IDE tree (excluding `target`, `.settings`, `.classpath`, `.project`).
- **Releases need the Java 8 toolchain.** `maven-jar-plugin 2.6` crashes on JDK 11+
  ("Index 1 out of bounds" in JarArchiver) during `package`/`install`; `compile` is
  fine on modern JDKs. Do not bump plugins/dependencies unprompted.
- **The `maven-restlet` repository returns HTML 200 pages for missing artifacts**,
  which Maven caches as invalid metadata (see repeated
  `maven-metadata-maven-restlet.xml is invalid` warnings). First-time SNAPSHOT
  resolution can fail spuriously; check the local repo for HTML-content files when
  resolution behaves strangely.

## Conventions

- Formatting is inconsistent across files (tabs vs. spaces); match the file you edit,
  never reformat wholesale in a functional change.
- IDE metadata and `target/` do not belong in commits.
