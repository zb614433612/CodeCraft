> 🌐 中文版：[🇨🇳 DATASOURCE](./datasource.md)

# datasource domain — external DB connections (config · SQL execution · schema browsing)

> Version: v5.2.5 ｜ Updated: 2026-12-21
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `datasource` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

The datasource domain manages user-configured **external business database connections** (MySQL / PostgreSQL / H2): passwords are stored with AES-GCM and sanitised on output; it provides connection tests, schema browsing and SQL execution; the AI `execute_sql` tool resolves a connection by name / id (falling back to CodeCraft's own system database when omitted).

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `DbConnectionController` | `/api/db-connections/**` (9 endpoints) |
| `service` | `DbConnectionService` (facade) | CRUD, test, schema, execute |
| `service/impl` | `DbConnectionServiceImpl` | sanitising, visibility, validation |
| `mapper` | `DbConnectionMapper` | SQL in `resources/mapper/datasource/DbConnectionMapper.xml` |
| `model` | entity: `DbConnection`; dto: `SqlExecuteRequest`; vo: `DbSchemaVO`, `DbTableColumnsVO`, `SqlExecuteResult` | — |
| `support` | `CredentialCipher` (password encryption), `DbConnectionManager` (resolve / build URL / connect), `SqlExecutor` (check and execute core) | infrastructure |

## 3. HTTP API (`/api/db-connections`)

| Method | Path | Notes |
|---|---|---|
| GET | `` | Visible connections (system-level + own), sanitised |
| POST | `` | Create connection (password encrypted) |
| PUT | `/{id}` | Update (re-encrypt only when `passwordPlain` is non-empty) |
| DELETE | `/{id}` | Delete connection |
| POST | `/{id}/test` | Test a saved connection (server decrypts the stored password) |
| POST | `/test` | Test an unsaved config (with `passwordPlain`) |
| GET | `/{id}/schema` | Database / table schema |
| GET | `/{id}/schema/columns` | Column details of a table |
| POST | `/{id}/execute` | Execute SQL (admin page, lenient mode) |

## 4. Key flows

### 4.1 Visibility and sanitising

- `user_id = null` means **system-level shared** (visible to all users); non-null is personal;
- `list(userId)` returns system-level + own;
- All outputs are sanitised: `passwordEncrypted` / `passwordPlain` are blanked, only `hasPassword` remains.

### 4.2 Password encryption (`CredentialCipher`)

- **AES-256-GCM** (reusing P2P's `P2pCrypto`), Base64 stored in `db_connection.password_encrypted`;
- Key: `application.yml → codecraft.db-connection.credential-key` (Base64, 32 bytes); falls back to a built-in default key with a warning (must be configured in production);
- Decryption failure returns null and logs a warning (key change / corrupted data).

### 4.3 Connection management (`DbConnectionManager`)

- `resolve(ref)`: **all-digits → by id**; otherwise by **name** (case-insensitive, `enabled=1` first); the decrypted password is put into `passwordPlain` in memory only;
- `buildJdbcUrl(c)`: builds the JDBC URL by `db_type` (mysql / postgresql / h2), appending `extraParams`;
- **Connections are opened on demand, no pool**: `execute_sql` is low-frequency and a pool would only add leak management; callers own opening and closing;
- Test connection accepts either an unsaved config (with plain password) or just an id (server decrypts).

### 4.4 SQL check and execution (`SqlExecutor`)

**Two check modes**:

| Mode | Entry | Rules |
|---|---|---|
| Strict (`checkStrict`) | AI tool `execute_sql` | **single statement** + SELECT / write whitelist + **5000** chars |
| Lenient (`checkUi`) | admin page "execute SQL" | any statement and **multiple statements** (semicolon separated) + **20000** chars |

- Write keywords: `INSERT / UPDATE / DELETE / REPLACE / CREATE / ALTER / DROP / TRUNCATE / MERGE / GRANT / REVOKE`; first keyword classified as `SELECT` / `WRITE` / `UNKNOWN` (lenient mode does not block `UNKNOWN`);
- Failure reasons: `EMPTY / TOO_LONG / MULTIPLE_STATEMENTS / UNKNOWN_TYPE`;
- **Execution**: the application splits statements on semicolons outside quotes and runs them one by one — independent of driver multi-statement support, consistent across H2 / MySQL / PostgreSQL, with per-statement result and error location;
- A single SELECT **without an explicit LIMIT** gets one appended (fetching one extra row to detect truncation);
- Result sets are capped by `maxRows` (`setMaxRows` plus read-loop fallback): default 200, max 1000;
- Statement timeout 30 seconds (a long query must not hold the connection); low-level errors are wrapped in `SqlExecutionException` keeping the raw message for user-facing hints.

### 4.5 Tool integration

- `resolveForTool(ref)`: fetch a connection by id or name (**with the decrypted password, connection use only, never exposed**);
- The AI `execute_sql` tool (in the tool domain) reuses `datasource.support` (`DbConnectionManager` / `SqlExecutor`) with `checkStrict`; without a `connection` parameter it targets CodeCraft's own system database.

## 5. Table

| Table | Key columns |
|---|---|
| `db_connection` | `name` (used as `execute_sql`'s `connection` param, e.g. "orders"), `db_type` (mysql / postgresql / h2), `host`, `port`, `database_name` (h2 file mode = `.mv.db` path), `username`, `password_encrypted` (AES-GCM, never echoed), `extra_params`, `enabled`, `user_id` (null = system-level shared), `created_at` / `updated_at` |

## 6. Configuration

| Key | Notes |
|---|---|
| `codecraft.db-connection.credential-key` | Password encryption key (Base64, 32 bytes; default key + warning when absent) |

## 7. Dependencies and collaboration

- Allowed dependencies (`datasource` row): `ops`, `platform`.
- Existing exceptions (guard allowlist baseline, only shrinks): `datasource/support/CredentialCipher.java` references `p2p.security.P2pCrypto` (R6, to be extracted as a shared crypto util); tool's `execute_sql` reuses `datasource.support` directly (R2_SUPPORT / R6, to be moved behind a datasource facade).
- Consumers: `tool` (`execute_sql`), `ops`, `workspace`, etc.

## 8. Tests

| Test | Focus |
|---|---|
| `datasource/mapper/DbConnectionMapperXmlTest` | mapper XML vs interface |
| `SqlExecutorTest` (root test package `com.example.agentdeepseek`) | two check modes, statement splitting, auto LIMIT, maxRows cap |

## 9. Change notes

- Passwords are never echoed (`passwordEncrypted` / `passwordPlain` must be sanitised); decryption failure returns null;
- do not merge the two check modes: strict mode must never allow multi-statements or a larger limit;
- statement splitting happens in the application layer (not a driver feature) — check quote handling before touching the regex;
- auto-LIMIT applies only to a single SELECT without an explicit LIMIT; keep the 1000 `maxRows` ceiling;
- no connection pool is intentional; new callers must close connections, and the 30-second statement timeout must stay;
- any new sensitive field must be handled in `sanitize`.
