# CLAUDE.md — Pin Saúde Monorepo

Instruções específicas deste projeto para o Claude Code.

---

## Stack e Versões

| Camada | Tecnologia | Versão |
|---|---|---|
| Orquestrador | Nx | 19.8.14 |
| Frontend | React + Vite + TypeScript | 18 / 5.x / 5.x |
| Backend | Spring Boot | 3.2.5 |
| Gateway | Spring Cloud Gateway | 4.1.x |
| Java | JDK | 17 |
| Build Java | Maven | 3.6.3 |
| Gerenciador JS | pnpm | 9.11.0 |

---

## Estrutura do Monorepo

```
pinsaude/
  apps/web/          → React 18 (porta 3000, proxy /api → 8091)
  services/fiscal/   → Spring Boot (porta 8081)
  services/faturamento/ → Spring Boot (porta 8082)
  services/ledger/   → Spring Boot (porta 8083)
  services/repasse/  → Spring Boot (porta 8084)
  services/onboarding/ → Spring Boot (porta 8085)
  services/gestao/   → Spring Boot (porta 8086)
  services/portal/   → Spring Boot (porta 8087) ← Portal do Médico (EPIC-06.1)
  gateway/           → Spring Cloud Gateway (porta 8091, ver nota abaixo)
  tools/scripts/     → Scripts Node.js de build/test
  docs/              → PRD, ADR
```

---

## Regras Nx 19

**Nx 19 NÃO suporta a seção `projects` inline no `nx.json`.**
Cada projeto (app, service, gateway) deve ter seu próprio `project.json` na raiz do módulo.
Nunca adicionar `"projects": { ... }` ao `nx.json`.

Estrutura mínima de um `project.json`:
```json
{
  "$schema": "../../node_modules/nx/schemas/project-schema.json",
  "name": "nome-do-projeto",
  "sourceRoot": "caminho/src",
  "projectType": "application",
  "targets": {
    "build": {
      "executor": "nx:run-commands",
      "options": {
        "command": "tools\\scripts\\run.cmd tools/scripts/mvn-build.js :nome-do-modulo",
        "cwd": "{workspaceRoot}"
      }
    }
  }
}
```

Usar sempre `"command":` (singular) nos targets — `"commands": [...]` (array) não propaga exit codes corretamente e o Nx reporta sucesso mesmo quando o build falha.

---

## Ambiente Windows — Problemas Conhecidos

### Porta 8090 do gateway em conflito com software de terceiro (mudado para 8091)
Em pelo menos uma máquina de desenvolvimento, um software de periférico (`MCHOSE HUB.exe`, driver
de mouse/teclado) reserva a porta 8090 via `bind()` sem colocar em modo `listen()` — o Spring Boot
recusa o bind ("porta em uso"), mas **`netstat -ano` não mostra nada** (netstat só lista sockets em
`LISTENING`/`ESTABLISHED`, não um bind puro). Diagnosticado via `Get-NetTCPConnection -LocalPort
8090` (mostra o processo dono, estado `Bound`) — nunca confiar só no `netstat` para essa classe de
conflito de porta no Windows.

**Solução adotada:** porta dev do gateway movida de `8090` para **`8091`**
(`gateway/src/main/resources/application.yml` + proxy `/api` do `apps/web/vite.config.ts`) — evita
depender de encerrar um processo de terceiro (que pode exigir privilégio de admin para matar) toda
vez que o ambiente for iniciado. Porta de produção (`8100`, ver seção de deploy) não foi afetada.

### PATH overflow no cmd.exe
O PATH do Windows tem limite de ~8.191 caracteres. Com 292+ entradas no PATH, `pnpm`, `mvn`, `npm` e outros executáveis não são encontrados pelo cmd.exe quando invocado pelo Nx.

**Solução:** O wrapper `tools/scripts/run.cmd` usa o caminho absoluto do Node.js:
```batch
"C:\Program Files\nodejs\node.exe" %*
```
Todo target Nx deve chamar scripts via `tools\scripts\run.cmd <script>`.

### WSL bash interceptando chamadas Node.js
Quando o Nx (cmd.exe) spawna um processo Node.js, e esse processo chama `spawnSync('bash', ...)`, o Windows encontra o bash do WSL — que não tem Node.js, Maven, nem acesso a caminhos Windows (`G:\...`).

**Solução:** Nunca usar `bash` em scripts Node.js neste projeto. Usar sempre:
- `process.execPath` para chamar binários Node (tsc, vite, etc.)
- `fs.readdirSync` para localizar binários dentro de `node_modules/.pnpm/`
- Caminho absoluto `.cmd` para Maven (ver seção Maven abaixo)

### Arquivos `.cmd` no spawnSync
`spawnSync(path, args, { shell: false })` falha para arquivos `.cmd` no Windows.

**Solução:** Sempre usar `shell: true` ao chamar qualquer `.cmd`:
```javascript
spawnSync(mvnPath, ['clean', 'package', ...], { shell: true, ... })
```

---

## Maven

### Localização do executável
O script `tools/scripts/mvn-build.js` e `mvn-test.js` resolvem o Maven por candidatos conhecidos:
```javascript
const candidates = [
  process.env.MAVEN_HOME && path.join(process.env.MAVEN_HOME, 'bin', 'mvn.cmd'),
  'C:\\ProgramData\\chocolatey\\lib\\maven\\apache-maven-3.6.3\\bin\\mvn.cmd',
  'C:\\Program Files\\Apache\\maven\\bin\\mvn.cmd',
  'C:\\maven\\bin\\mvn.cmd'
].filter(Boolean);
```
Se um novo caminho for necessário, adicionar aqui.

### SSL corporativo
O ambiente tem inspeção SSL corporativa que bloqueia downloads do Maven Central.
Sempre passar estas flags via `MAVEN_OPTS`:
```
-Dmaven.wagon.http.ssl.insecure=true
-Dmaven.wagon.http.ssl.allowall=true
-Dmaven.wagon.http.ssl.ignore.validity.dates=true
```
Já configurado nos scripts. Não remover.

### JAVA_HOME
Usar `C:\Program Files\Java\jdk-17.0.2` (instalado nesta máquina). Verificar com `Get-ChildItem "C:\Program Files\Java"`.
Sempre passar explicitamente no env do spawnSync:
```javascript
const javaHome = process.env.JAVA_HOME || 'C:\\Program Files\\Java\\jdk-17.0.2';
env: { ...process.env, JAVA_HOME: javaHome, MAVEN_OPTS: mavenOpts }
```

---

## Flyway — Convenções e Armadilhas

### Executar migrations sem iniciar o servidor
O serviço depende do Keycloak (issuer-uri) para subir. Para rodar migrations isoladamente:
```powershell
node tools/scripts/mvn-flyway.js :pinsaude-onboarding migrate
node tools/scripts/mvn-flyway.js :pinsaude-onboarding info
```
O script `tools/scripts/mvn-flyway.js` aceita qualquer goal do Flyway Maven Plugin.

### Extensões pgcrypto e uuid-ossp
Extensões PostgreSQL são "trusted" no PG 13+ e exigem `GRANT CREATE ON DATABASE pinsaude TO svc_<serviço>`.
Esse grant está no `tools/db/init.sql`. As extensões são instaladas pelo superuser no init e as migrations
usam `IF NOT EXISTS` para serem idempotentes.

### User Profile do Keycloak 24 bloqueia atributos customizados
O Keycloak 24 habilita User Profile por padrão. Atributos não declarados (ex: `cnpj_id`) são aceitos via Admin API mas silenciosamente ignorados no PUT.
Para adicionar um atributo: declarar em `PUT /admin/realms/{realm}/users/profile` com `permissions.view/edit: ["admin"]`.
O `realm-export.json` já declara `cnpj_id` em `userProfileConfig.attributes`.

### RLS no PostgreSQL — FORCE e padrão de bypass (implementado em EPIC-02.5)
`ALTER TABLE ... ENABLE ROW LEVEL SECURITY` sem `FORCE` faz o owner (svc_X) bypassar RLS automaticamente.
Com `FORCE ROW LEVEL SECURITY` o owner também fica sujeito às policies.
Superusers PostgreSQL bypassam RLS **mesmo com FORCE** — em produção, o app deve conectar como não-superuser.

**Padrão de policy com bypass para gestão/Flyway (tenant vazio = ver tudo):**
```sql
USING (
    COALESCE(current_setting('app.current_tenant', TRUE), '') = ''
    OR cnpj = current_setting('app.current_tenant', TRUE)
)
```
`COALESCE(NULL, '') = ''` → bypass quando variável não está definida (Flyway, health checks).
`COALESCE('', '') = ''` → bypass quando tenant é string vazia (gestão).

**Policy em tabelas filhas** (com `empresa_id` FK, sem coluna `cnpj`):
```sql
USING (
    COALESCE(current_setting('app.current_tenant', TRUE), '') = ''
    OR empresa_id IN (
        SELECT id FROM onboarding.empresas
        WHERE cnpj = current_setting('app.current_tenant', TRUE)
    )
)
```

### Multi-tenancy — propagação do tenant (EPIC-02.5)
A propagação do CNPJ do tenant para o PostgreSQL usa três camadas:

1. **TenantContext** (ThreadLocal estático) — armazena o CNPJ durante o request
2. **TenantFilter** — `OncePerRequestFilter` registrado na cadeia Spring Security **via `http.addFilterAfter(new TenantFilter(), BearerTokenAuthenticationFilter.class)`**, NÃO como `@Component` (evita duplo registro como servlet filter). Lê `JwtAuthenticationToken` do `SecurityContextHolder` (JWT já autenticado) e define: gestão → `""`, demais roles → `cnpj_id` do JWT. `finally` garante limpeza do ThreadLocal.
3. **TenantAwareDataSource + TenantDataSourcePostProcessor** — `BeanPostProcessor` (sem `@Autowired`) envolve o HikariCP e executa `SELECT set_config('app.current_tenant', ?, false)` a cada `getConnection()`. `is_local=false` = sessão, não transação — sempre sobrescrito no borrow seguinte. Falha silenciosa em H2 (testes).

**Testcontainers e FORCE RLS:** o usuário padrão `test` do Testcontainers é superuser → bypassa FORCE RLS. Para testar isolamento real, criar um usuário não-superuser em `@BeforeEach` e conectar via JDBC direto:
```java
conn.createStatement().execute("CREATE ROLE svc_rls_test LOGIN PASSWORD 'rls_test'");
conn.createStatement().execute("GRANT SELECT ON ALL TABLES IN SCHEMA onboarding TO svc_rls_test");
// Depois conectar como svc_rls_test para validar que as policies filtram corretamente
```

### Tipos enum em migrações Flyway
Criar enums PostgreSQL como `CREATE TYPE schema.nome_enum AS ENUM (...)` antes das tabelas que os referenciam.
Usar o schema explícito (`onboarding.regime_tributario_enum`) para evitar ambiguidade.

### Flyway com `classpath:` exige `mvn process-resources` antes de `flyway:migrate`
O `flyway-maven-plugin` configurado com `<location>classpath:db/migration</location>` lê os SQLs do diretório
`target/classes/db/migration`, **não** diretamente de `src/main/resources/db/migration`.
Ao criar um novo arquivo SQL, o Maven precisa copiar o recurso para `target/` antes que o Flyway o veja:
```powershell
$mvn = "C:\ProgramData\chocolatey\lib\maven\apache-maven-3.6.3\bin\mvn.cmd"
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17.0.2"
& $mvn process-resources -pl :pinsaude-onboarding
node tools/scripts/mvn-flyway.js :pinsaude-onboarding migrate
```
Sem esse passo, `flyway info` mostrará apenas as migrations já em `target/` e reportará "up to date" incorretamente.

### Criptografia em repouso com pgcrypto (implementado em EPIC-03.1)
CPF e chave PIX são armazenados como `bytea` usando `pgp_sym_encrypt`. A chave é fornecida pela aplicação.

**Funções criadas no schema `onboarding`:**
```sql
CREATE OR REPLACE FUNCTION onboarding.encrypt_sensitive(data TEXT, crypto_key TEXT)
    RETURNS BYTEA LANGUAGE sql SECURITY DEFINER AS
$$ SELECT pgp_sym_encrypt(data, crypto_key); $$;

CREATE OR REPLACE FUNCTION onboarding.decrypt_sensitive(data BYTEA, crypto_key TEXT)
    RETURNS TEXT LANGUAGE sql SECURITY DEFINER AS
$$ SELECT pgp_sym_decrypt(data, crypto_key); $$;
```
`SECURITY DEFINER` garante que apenas o owner execute as funções diretamente.
A variável de ambiente `CRYPTO_KEY` deve ser definida na aplicação Spring Boot.
Colunas criptografadas são do tipo `bytea` — nunca `text` ou `varchar`.

### RLS em tabelas sem coluna de tenant direto (padrão médico)
Tabelas como `medicos`, `dados_bancarios_medico`, `documentos_medico` e `checklist_conduta` não têm
uma coluna `cnpj` ou `empresa_id` direto. O isolamento resolve via join com `vinculos_medico_empresa`:
```sql
CREATE POLICY tenant_isolation ON onboarding.medicos
    USING (
        COALESCE(current_setting('app.current_tenant', TRUE), '') = ''
        OR id IN (
            SELECT v.medico_id
            FROM onboarding.vinculos_medico_empresa v
            JOIN onboarding.empresas e ON e.id = v.empresa_id
            WHERE e.cnpj = current_setting('app.current_tenant', TRUE)
        )
    );
```
A tabela `vinculos_medico_empresa` é a âncora do isolamento: ela tem `empresa_id` e resolve via `empresas.cnpj`.

### RLS INSERT bloqueado por USING sem WITH CHECK (implementado em EPIC-03.2)
Policies criadas apenas com `USING (...)` usam a mesma expressão como `WITH CHECK` em INSERTs.
Quando a tabela usa lookup em outra tabela (ex: `medicos` verifica `vinculos_medico_empresa`),
o INSERT falha porque o vínculo ainda não existe no momento da inserção:
```
ERROR: new row violates row-level security policy for table "medicos"
```
**Solução:** adicionar `WITH CHECK (true)` explícito para permitir INSERTs livremente,
mantendo o `USING` apenas para SELECT/UPDATE:
```sql
ALTER POLICY tenant_isolation ON onboarding.medicos WITH CHECK (true);
-- Idem para checklist_conduta, dados_bancarios_medico, documentos_medico
```
O isolamento de leitura continua garantido pelo `USING`; a aplicação é responsável por
inserir imediatamente o vínculo na mesma transação.

---

## JPA / Hibernate 6 — Armadilhas com PostgreSQL

### CHAR(n) vs VARCHAR: mapeamento correto no Hibernate 6
O PostgreSQL armazena `CHAR(n)` como `bpchar` (tipo JDBC `Types#CHAR`).
Hibernate 6 mapeia `String` para `VARCHAR` por padrão — isso causa falha no `ddl-auto=validate`.
**Solução:** combinar `columnDefinition = "char(n)"` com `@JdbcTypeCode(SqlTypes.CHAR)`:
```java
@JdbcTypeCode(SqlTypes.CHAR)
@Column(name = "codigo_municipio_ibge", columnDefinition = "char(7)")
private String codigoMunicipioIbge;
```

### PageRequest com Sort em queries nativas — camelCase quebra no PostgreSQL (EPIC-03.2)
Ao usar `PageRequest.of(page, size, Sort.by("createdAt").descending())` com `@Query(nativeQuery=true)`,
o Hibernate 6 acrescenta `createdAt desc` ao final do SQL. PostgreSQL não reconhece camelCase:
```
ERROR: column "createdat" does not exist
```
**Solução:** passar `PageRequest.of(page, size)` sem Sort e incluir `ORDER BY created_at DESC`
diretamente na query nativa. Nunca misturar Sort do Spring Data com queries nativas que usam
nomes de colunas em snake_case.

### PostgreSQL ENUM com Hibernate 6 — @ColumnTransformer
Hibernate 6 envia enums como `character varying`, mas PostgreSQL não faz cast automático para `user-defined ENUM`.
Isso causa: `column "x" is of type schema.enum_type but expression is of type character varying`.
**Solução:** usar `@ColumnTransformer(write = "?::schema.nome_enum")` para cast explícito na escrita:
```java
@Enumerated(EnumType.STRING)
@Column(name = "regime_tributario")
@ColumnTransformer(write = "?::onboarding.regime_tributario_enum")
private RegimeTributario regimeTributario;
```
A leitura funciona sem transformer — PostgreSQL retorna o label do enum como String.

### Testcontainers com Spring Boot 3.2.5
Para testes de integração com banco real (PostgreSQL):
```xml
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-testcontainers</artifactId><scope>test</scope></dependency>
<dependency><groupId>org.testcontainers</groupId><artifactId>postgresql</artifactId><scope>test</scope></dependency>
<dependency><groupId>org.testcontainers</groupId><artifactId>junit-jupiter</artifactId><scope>test</scope></dependency>
```

Configuração do teste (sobrescreve `application.properties` de teste):
```java
@SpringBootTest(properties = {
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:9999/dummy",
    "spring.security.oauth2.resourceserver.jwt.issuer-uri=http://localhost:9999/dummy"
})
@AutoConfigureMockMvc
@Testcontainers
class MinhaIntegrationTest {
    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");
```
- `@ServiceConnection` sobrescreve automaticamente datasource (URL, user, password, driver) — não conflita com H2 do `application.properties` de teste.
- O `test` user do Testcontainers PostgreSQL é superuser — extensões (`pgcrypto`, `uuid-ossp`) são instaladas sem problemas.
- Para JWT mockado no teste, usar `SecurityMockMvcRequestPostProcessors.jwt().authorities(new SimpleGrantedAuthority("ROLE_xxx"))` — não precisa de WireMock.

---

## Dependências Maven — Armadilhas Conhecidas

### flyway-database-postgresql
**NÃO existe** como artefato separado no Flyway 9.22.3 (versão gerenciada pelo BOM do Spring Boot 3.2.5).
Nunca adicionar `flyway-database-postgresql` como dependência nos POMs dos serviços.
Usar apenas `flyway-core` + `postgresql` (driver JDBC).

---

## Frontend (apps/web)

### Vite e o `root`
Ao rodar `vite build --config /caminho/absoluto/vite.config.ts`, o Vite usa o CWD como root para localizar `index.html` — não o diretório do config.

**Solução:** Sempre definir `root` explicitamente no `vite.config.ts`:
```typescript
export default defineConfig({
  root: path.resolve(__dirname, '.'),
  ...
})
```

### Localização de binários pnpm
Binários instalados pelo pnpm ficam em `node_modules/.pnpm/<pkg>@<version>/node_modules/<pkg>/bin/`.
Para localizar sem bash, usar `fs.readdirSync` em `node_modules/.pnpm/` e filtrar por prefixo de pacote:
```javascript
function resolveNodeBin(pkg, binFile) {
  const pnpmDir = path.join(workspaceRoot, 'node_modules', '.pnpm');
  const entries = fs.readdirSync(pnpmDir);
  for (const entry of entries) {
    if (!entry.startsWith(pkg + '@')) continue;
    const candidate = path.join(pnpmDir, entry, 'node_modules', pkg, 'bin', binFile);
    if (fs.existsSync(candidate)) return candidate;
  }
  return null;
}
```

### React StrictMode
Importar `StrictMode` nomeado, não via `React.StrictMode`:
```tsx
import { StrictMode } from 'react'
// não: import React from 'react' ... <React.StrictMode>
```

---

## Nx Cache

O Nx armazena resultados em `.nx/cache/`. Em caso de comportamento estranho (build reporta sucesso mas artefato não foi gerado), limpar o cache:
```powershell
Remove-Item -Recurse -Force .nx\cache
Remove-Item -Recurse -Force .nx\workspace-data
```
Se o diretório estiver bloqueado por processo Node.js em execução, matar o processo primeiro:
```powershell
Get-Process node | Stop-Process -Force
```

---

## Comandos Úteis

```powershell
# Build de todos os projetos
npx nx run-many --target=build --all

# Build de um projeto específico
npx nx run web:build
npx nx run fiscal:build

# Testes de um serviço Java
node tools/scripts/mvn-test.js :fiscal

# Dev server frontend
npx nx run web:dev

# Limpar cache Nx
Remove-Item -Recurse -Force .nx\cache
```

---

## Frontend (apps/web) — Armadilhas Conhecidas

### pnpm install precisa de `--no-frozen-lockfile` ao adicionar pacotes novos
O `CI=true` ativado pelo ambiente faz o pnpm rodar com `frozen-lockfile` por padrão.
Ao adicionar novas dependências ao `package.json`, rodar:
```powershell
$env:NODE_TLS_REJECT_UNAUTHORIZED = "0"   # SSL corporativo
& "C:\Users\Fernando\AppData\Roaming\npm\pnpm.cmd" install --no-frozen-lockfile
```

### pnpm v11: `allowBuilds` vai em `pnpm-workspace.yaml`
O campo `"pnpm"` no `package.json` foi removido no pnpm v11. Build scripts de `esbuild` e `nx` são aprovados em `pnpm-workspace.yaml`:
```yaml
allowBuilds:
  esbuild: true
  nx: true
```

### Resolução de `lucide-react` a partir de `libs/frontend` (Rollup)
Rollup não consegue resolver `lucide-react` importado em `libs/frontend/src/` durante o build, pois o pacote está somente em `apps/web/node_modules`.
**Solução:** alias explícito em `vite.config.ts`:
```typescript
'lucide-react': path.resolve(__dirname, './node_modules/lucide-react'),
```

### TypeScript paths para React e Lucide ao incluir `libs/frontend` no projeto
Quando `libs/frontend/src` está no `include` do `tsconfig.json` de `apps/web`, TypeScript não encontra `react` e `lucide-react` a partir do caminho das libs.
**Solução:** adicionar paths explícitos em `tsconfig.json`:
```json
"paths": {
  "react": ["./node_modules/@types/react"],
  "react/jsx-runtime": ["./node_modules/@types/react/jsx-runtime"],
  "lucide-react": ["./node_modules/lucide-react/dist/lucide-react.d.ts"]
}
```

### `postcss.config.js` e `tailwind.config.js` precisam de `"type": "module"` no package.json
Com Vite 5 + Node 22, configs `.js` são tratadas como CJS se não houver `"type": "module"`.
Adicionado em `apps/web/package.json`.

### Tailwind não encontra os templates quando o build roda fora de `apps/web`
O Nx executa o build com `cwd: workspaceRoot` (`G:\olisystem\pinsaude`). O PostCSS/Tailwind resolve o `tailwind.config.js` pelo CWD — que é a raiz do monorepo, não `apps/web`. Resultado: warning `content option missing or empty` e CSS de 4.8kB sem nenhuma utility class.

**Solução em duas partes:**

1. `postcss.config.js` — passar o caminho absoluto do config explicitamente:
```javascript
import { fileURLToPath } from 'url'
import path from 'path'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const configPath = path.join(__dirname, 'tailwind.config.js').replace(/\\/g, '/')

export default {
  plugins: {
    tailwindcss: { config: configPath },
    autoprefixer: {},
  },
}
```

2. `tailwind.config.js` — usar paths absolutos com forward slashes (glob falha com backslash no Windows):
```javascript
import { fileURLToPath } from 'url'
import path from 'path'

const dir = path.dirname(fileURLToPath(import.meta.url)).replace(/\\/g, '/')

export default {
  content: [
    `${dir}/index.html`,
    `${dir}/src/**/*.{js,ts,jsx,tsx}`,
    `${dir}/../../libs/frontend/src/**/*.{js,ts,jsx,tsx}`,
  ],
  ...
}
```

Com essa configuração o CSS de produção sobe de 4.8kB para ~19.6kB com todas as utility classes.

---

## Infraestrutura Docker — Armadilhas Conhecidas

### Porta 5432 em conflito com PostgreSQL local
O ambiente de desenvolvimento tem um PostgreSQL nativo rodando na porta 5432.
O container Docker do pinsaude usa **porta 5433** para evitar conflito.

| Serviço | Porta Host | Porta Container |
|---|---|---|
| PostgreSQL | **5433** | 5432 |
| RabbitMQ | 5672 / 15672 | 5672 / 15672 |
| Keycloak | 8080 | 8080 |
| Vault | 8200 | 8200 |
| Jaeger | 16686 / 4317 | 16686 / 4317 |
| Mailhog | 1025 / 8025 | 1025 / 8025 |

Para se conectar ao banco via string JDBC nos serviços Spring Boot locais (fora do Docker):
```
spring.datasource.url=jdbc:postgresql://localhost:5433/pinsaude?currentSchema=<schema>
```

### Keycloak usa PostgreSQL (não dev-mem)
`KC_DB: dev-mem` causava perda de estado periodicamente (H2 in-memory). Substituído por:
```yaml
KC_DB: postgres
KC_DB_URL: jdbc:postgresql://postgres:5432/keycloak
KC_DB_USERNAME: postgres
KC_DB_PASSWORD: postgres
```
O banco `keycloak` é criado automaticamente pelo `tools/db/init.sql` via `\gexec`.

**Recriando o volume do PostgreSQL** (necessário apenas uma vez ao migrar de `dev-mem`):
```powershell
$docker = "C:\Program Files\Docker\Docker\resources\bin\docker.exe"
# Cria o banco manualmente se o volume já existir
& $docker exec pinsaude-postgres psql -U postgres -c "CREATE DATABASE keycloak;"
# Ou recria tudo do zero:
.\tools\scripts\start-infra.ps1 -Down
& $docker volume rm pinsaude_postgres_data
.\tools\scripts\start-infra.ps1
```

### Keycloak 24 não tem curl nem wget
`quay.io/keycloak/keycloak:24.0` é baseado em Red Hat UBI 9 minimal.
Não possui `curl`, `wget`, `nc` nem Python. **Possui `bash` e suporta `/dev/tcp`**.

Healthcheck correto — usar `CMD` array (não `CMD-SHELL`, que usa `sh` sem `/dev/tcp`):
```yaml
test: ["CMD", "bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /health/ready HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && timeout 3 head -1 <&3 | grep -q '200'"]
```

`KC_HEALTH_ENABLED: "true"` deve estar nos env vars do Keycloak para o endpoint `/health/ready` ser exposto.

### Docker CLI não está no PATH padrão do PowerShell
O Docker Desktop instala o binário em `C:\Program Files\Docker\Docker\resources\bin\`.
Em sessões PowerShell sem o PATH configurado, usar caminho absoluto:
```powershell
$docker = "C:\Program Files\Docker\Docker\resources\bin\docker.exe"
$env:PATH = "C:\Program Files\Docker\Docker\resources\bin;" + $env:PATH
```
O `docker-credential-desktop.exe` também fica nessa pasta — sem ele no PATH, pulls falham.

### Atributo `version:` obsoleto no docker-compose.yml
Docker Compose v2+ ignora o campo `version`. Não usar para evitar warning no `compose up`.

### Iniciar a infra local
```powershell
# Windows (recomendado)
.\tools\scripts\start-infra.ps1

# Derrubar tudo
.\tools\scripts\start-infra.ps1 -Down
```

---

## Design System Oficial — Pin Saúde (Corvi Design)

Arquivo de referência: `design_system/corvidesign_defesa_pin-saude-02.pdf`
**Sempre consultar este arquivo ao criar ou revisar componentes visuais.**

### Cores

| Token Tailwind | Hex | Uso |
|---|---|---|
| `primary` / DEFAULT | `#02A9F7` | Cor principal — azul confiança/tecnologia |
| `primary-700` | `#0069A0` | Sidebar, nav ativa (escuro) |
| `secondary` | `#8EDD65` | Verde saúde — cor opcional |
| `gray-brand-mid` | `#939598` | Textos, boa leiturabilidade |
| `gray-brand-light` | `#B7B9BC` | Elementos auxiliares |

Paleta `primary` completa no Tailwind:
```
50: #E6F6FF | 100: #BAE9FF | 200: #7DD4FF | 300: #40BEFF | 400: #17B3FF
500: #02A9F7 | 600: #0089CC | 700: #0069A0 | 800: #004C74 | 900: #002F47
```

### Tipografia

**Source Sans Pro** (Google Fonts) — font sem serifa projetada para UI.
- Black 900 → títulos / logotipo
- Semi-bold 600 → subtítulos, labels
- Regular 400 → parágrafos, textos

### Logo

`apps/web/public/logo-pinsaude.png` — baixada do site institucional.
Em sidebar escura: usar `className="brightness-0 invert"` para versão branca.

---

## CI/CD — GitHub Actions

### Estrutura dos workflows
- `.github/workflows/ci.yml` — executa em cada push para `main` e em PRs
- `.github/workflows/release.yml` — stub, ativa em tags `v*.*.*`

### Jobs do CI
| Job | O que executa |
|---|---|
| `build-web` | `node tools/scripts/build-web.js` (tsc + vite) |
| `test-web` | `node tools/scripts/build-web.js test` (vitest) |
| `lint-web` | `node tools/scripts/build-web.js lint` (eslint) |
| `build-java` | `mvn clean install --no-transfer-progress -DskipTests` |
| `affected` | Relatório Nx affected (somente PRs) |

### Por que não usar `npx nx run-many` no CI
Os `project.json` referenciam `tools\scripts\run.cmd` que é um wrapper Windows-only para contornar o overflow de PATH. Em Linux (Ubuntu runner), esse `.cmd` não existe.
**Solução:** chamar `pnpm --filter web run <script>` e `mvn` diretamente, sem passar pelo Nx executor.

### Por que não usar `node tools/scripts/build-web.js` no CI
`build-web.js` usa `resolveNodeBin` que busca em `node_modules/.pnpm/`. Com `node-linker=hoisted` no Linux, o pnpm **não cria** o diretório `.pnpm` — logo os binários (vite, vitest, eslint) não são encontrados.
**Solução:** usar `pnpm --filter web run build|test|lint` que executa os scripts do `apps/web/package.json` com os binários corretos do workspace.
`build-web.js` continua sendo usado localmente no Windows via Nx targets (funciona porque `.pnpm` existe no Windows).

### Vitest: `--passWithNoTests` no script do package.json
`apps/web/package.json` tem `"test": "vitest run --passWithNoTests"` para não falhar enquanto não há arquivos de teste.

---

## Keycloak — Configuração do Realm

### Realm `pinsaude`
- Arquivo de configuração: `tools/keycloak/realm-export.json`
- Script de setup via REST API: `tools/keycloak/setup-realm.sh`
- Auto-importado pelo Docker via `--import-realm` + volume em `/opt/keycloak/data/import/`

### Clients
| Client | Tipo | Uso |
|---|---|---|
| `pinsaude-web` | Public (PKCE S256) | SPA React — flow OIDC |
| `pinsaude-gateway` | Confidential | Spring Cloud Gateway — validação server-side |

Segredo do gateway: `pinsaude-gateway-secret` (alterar em produção)

### Roles
`medico` · `operacao` · `financeiro` · `contabil` · `gestao`

### MFA (TOTP)
- Perfis privilegiados (`operacao`, `financeiro`, `contabil`, `gestao`) têm `CONFIGURE_TOTP` como required action
- Flow `pinsaude browser` contém sub-flows CONDITIONAL com `conditional-user-role` por role
- `pinsaude-web` tem `directAccessGrantsEnabled: true` para testes (desabilitar em produção)
- Usuários com CONFIGURE_TOTP pendente recebem `invalid_grant: Account is not fully set up` no password grant

### Claim `cnpj_id`
Protocol mapper `oidc-usermodel-attribute-mapper` no client `pinsaude-web` lê o atributo `cnpj_id` do usuário e injeta no JWT. Definir o atributo no cadastro do usuário no Keycloak.

### Usuários de teste
| Email | Senha | Role | MFA |
|---|---|---|---|
| medico@pinsaude.com.br | test123 | medico | Não |
| operacao@pinsaude.com.br | test123 | operacao | Sim (CONFIGURE_TOTP) |
| gestao@pinsaude.com.br | test123 | gestao | Sim (CONFIGURE_TOTP) |

### Scope `basic` não existe no Keycloak 24
O scope `basic` foi removido em versões mais novas. Não adicionar em `defaultClientScopes` — causará warning silencioso na importação.

---

## Autenticação Frontend (React + Keycloak ROPC)

### Abordagem adotada
Fluxo ROPC (Resource Owner Password Credentials) via `fetch` direto ao endpoint `/token` do Keycloak.
NÃO usa o adapter `keycloak-js` para o login — o adapter é para redirect flow (PKCE).
ROPC permite formulário customizado sem redirect para o Keycloak.

### Estrutura dos arquivos de auth
```
apps/web/src/auth/
  keycloak.ts        → constantes (URL, realm, client, endpoints) + decodeJwt()
  AuthContext.tsx    → Context, AuthProvider, useAuth() — gerencia tokens + refresh automático
  useAuth.ts         → re-export de useAuth e AuthUser para imports limpos
```

### Armazenamento de tokens
Tokens (access + refresh + expiresAt) armazenados em `sessionStorage` com chave `pinsaude_tokens`.
Sessão é restaurada ao recarregar a página; expirada automaticamente com o refresh timer.

### Refresh automático
`setTimeout` agendado `(expires_in - 60) * 1000` ms após cada token emitido.
Usa `useRef` para o callback (evita circular dependency entre `applyTokens` e `performRefresh`).

### `import.meta.env` no TypeScript
Vite expõe variáveis de ambiente via `import.meta.env`. Para o TypeScript não reclamar,
criar `apps/web/src/vite-env.d.ts` com:
```ts
/// <reference types="vite/client" />
```
Sem esse arquivo: `error TS2339: Property 'env' does not exist on type 'ImportMeta'`.

### Variáveis de ambiente Vite (auth)
```
VITE_KC_URL    → URL base do Keycloak (default: http://localhost:8080)
VITE_KC_REALM  → Realm (default: pinsaude)
VITE_KC_CLIENT → Client ID (default: pinsaude-web)
```

### Erros ROPC tratados
| Resposta Keycloak | Tratamento |
|---|---|
| `invalid_grant` + `"Invalid user credentials"` | "E-mail ou senha incorretos" |
| `invalid_grant` + `"Account is not fully set up"` | Mensagem sobre configuração de MFA |
| Outros 4xx/5xx | Mensagem genérica com status |

### Roles no JWT — `realm_access.roles`, não `user.roles`
O `AuthUser` extende `JwtPayload`. As roles do Keycloak ficam em `realm_access.roles` (array).
**NUNCA usar `user.roles`** — essa propriedade não existe.
```typescript
const isGestao = user?.realm_access?.roles.includes('gestao') ?? false
```

### Token de acesso — ler do sessionStorage, não de export do keycloak.ts
O `keycloak.ts` exporta apenas constantes e `decodeJwt()`. O token em si fica em `sessionStorage`.
Padrão adotado em todos os módulos de API (`usersApi.ts`, `empresasApi.ts`):
```typescript
const STORAGE_KEY = 'pinsaude_tokens'
function getAccessToken(): string {
  const raw = sessionStorage.getItem(STORAGE_KEY)
  if (!raw) throw new Error('Não autenticado')
  return JSON.parse(raw).accessToken
}
```

---

## Keycloak Admin API — Armadilhas Conhecidas (EPIC-01.5)

### Token do admin usa o realm `master`, não `pinsaude`
```
POST /realms/master/protocol/openid-connect/token
grant_type=password&client_id=admin-cli&username=admin&password=admin
```
Chamar com realm `pinsaude` retorna 401.

### GET /role-mappings/realm retorna lista flat, não objeto
```
GET /admin/realms/pinsaude/users/{id}/role-mappings/realm
→ [ { "id": "...", "name": "gestao", ... }, ... ]
```
Não é `{ mappings: [...] }`. Desserializar direto como `List<Map<String, Object>>`.

### DELETE com body requer `RestClient.method(HttpMethod.DELETE)`
`restClient.delete()` no Spring não aceita body. Para remover roles (DELETE com payload JSON):
```java
restClient.method(HttpMethod.DELETE)
    .uri(url)
    .contentType(MediaType.APPLICATION_JSON)
    .body(List.of(role))
    .retrieve()
    .toBodilessEntity();
```

### smtpServer no realm-export.json usa nome do serviço Docker
O Keycloak roda dentro do container Docker. O SMTP deve apontar para `mailhog` (nome do serviço),
não `localhost`. `localhost` funcionaria apenas fora do Docker.
```json
"smtpServer": { "host": "mailhog", "port": "1025", ... }
```

### `execute-actions-email` envia o e-mail de convite
```
PUT /admin/realms/pinsaude/users/{id}/execute-actions-email
Body: ["UPDATE_PASSWORD", "VERIFY_EMAIL"]
```
Requer que o realm tenha `smtpServer` configurado; caso contrário retorna 500 silencioso.

---

## Configuração Fiscal e Versionamento por Competência (EPIC-02.4)

### Tabela `aliquotas_competencia` — padrão de versionamento
Alíquotas fiscais (ISS, IR, CSLL, PIS, COFINS) são armazenadas por empresa + competência (YYYY-MM).
Cada competência é independente: salvar alíquotas de julho não retroage em notas de junho.
Modelo: UNIQUE (empresa_id, competencia) → upsert por mês. NFS-e buscará sempre pela competência do mês da nota.

### `regime_presuncao` como VARCHAR (não enum PostgreSQL)
A coluna `regime_presuncao` em `aliquotas_competencia` usa `VARCHAR(10)` com `CHECK IN ('REDUZIDA', 'CHEIA')`.
Evita o problema de cast do Hibernate 6 com enums PostgreSQL (`@ColumnTransformer` não é necessário).
Java usa `@Enumerated(EnumType.STRING)` normalmente.

### Status do Certificado A1 — calculado em runtime
Não armazenar status no banco. Calculado no `ConfiguracaoFiscalResponse.from()` comparando `vencimentoCertificadoA1` com `LocalDate.now()`:
- `VALIDO` → vence em mais de 30 dias
- `EXPIRANDO` → vence em menos de 30 dias (mas ainda válido)
- `VENCIDO` → já passou da data
- `NAO_CONFIGURADO` → campo nulo

### Filtro de busca em arrays JavaScript — `includes("")` é sempre true
`anyString.includes("")` retorna `true` em JavaScript. Ao combinar filtros OR com `.includes(searchTerm)`, sempre verificar se o termo pós-processamento é não-vazio antes de aplicar o filtro:
```typescript
const qDigits = q.replace(/\D/g, '')
const match = !q
  || e.campo.toLowerCase().includes(q)
  || (qDigits.length > 0 && e.outro.replace(/\D/g, '').includes(qDigits))
```

---

## Upload de Documentos — Padrões e Armadilhas (EPIC-03.4)

### Preview de imagens autenticadas via URL pré-assinada do MinIO
Imagens armazenadas no MinIO não são diretamente acessíveis pelo `<img src>` de um endpoint protegido por JWT (o browser não inclui o header `Authorization` em requisições de imagem).

**Padrão adotado:**
- Para uploads recém-feitos na sessão atual: `URL.createObjectURL(file)` (blob local, sem requisição ao servidor)
- Para imagens de sessões anteriores: endpoint `GET /api/medicos/{id}/documentos/{docId}/url` retorna uma URL pré-assinada do MinIO. A URL pré-assinada do MinIO usa assinatura HMAC (sem JWT) e pode ser usada diretamente como `<img src>` ou `window.open()`.
- MinIO no ambiente de desenvolvimento está disponível em `localhost:9000` (host port). A URL pré-assinada usa `localhost:9000` e é acessível pelo browser.

### Replace de documento sem duplicata
Ao fazer re-upload do mesmo tipo de documento, o service deve:
1. Buscar documento existente do mesmo tipo com `findByMedicoIdAndTipo`
2. Deletar o arquivo antigo do MinIO com `StorageService.delete`
3. Deletar o registro do banco com `documentoRepo.delete`
4. Fazer upload do novo arquivo e criar novo registro

`StorageService.delete` captura todas as exceções silenciosamente (objeto órfão é aceitável; não bloqueia o re-upload).

### Gating de ativação por documentos
`MedicoService.ativar` agora verifica dois pré-requisitos antes de mudar status para ATIVO:
1. Checklist de conduta completo (existente)
2. Todos os 4 documentos obrigatórios (CRM, DIPLOMA, IDENTIDADE, RESIDENCIA) com `statusValidacao = APROVADO`

Se algum documento estiver PENDENTE ou REPROVADO, a ativação lança `422 Unprocessable Entity`.

### Revogação de blob URLs no React
Componentes que criam blob URLs com `URL.createObjectURL` devem revogar ao desmontar para evitar memory leak:
```typescript
const previewsRef = useRef(previews)
previewsRef.current = previews
useEffect(() => () => {
  Object.values(previewsRef.current).forEach(url => {
    if (url?.startsWith('blob:')) URL.revokeObjectURL(url)
  })
}, [])
```
Usar `useRef` para capturar o valor mais recente sem re-registrar o cleanup a cada render.

### Upload multipart sem Content-Type no header
Para `fetch` com `FormData` (multipart), **não incluir** `Content-Type: multipart/form-data` manualmente. O browser define o header correto com o boundary automaticamente. Se incluído manualmente, o boundary fica ausente e o Spring `MultipartResolver` rejeita com 400.

```typescript
// CORRETO — apenas Authorization, sem Content-Type
headers: { Authorization: `Bearer ${token}` },
body: formData

// ERRADO — sobrescreve o Content-Type que o browser geraria
headers: { Authorization: `...`, 'Content-Type': 'multipart/form-data' },
```

---

## Envio de E-mail com Spring Mail (EPIC-03.6)

### Dependência e configuração mínima para Mailhog
```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-mail</artifactId>
</dependency>
```
```yaml
spring:
  mail:
    host: ${SMTP_HOST:localhost}
    port: ${SMTP_PORT:1025}  # porta do Mailhog
    properties:
      mail.smtp.auth: false
      mail.smtp.starttls.enable: false
```
O Mailhog roda dentro do Docker mas o serviço Spring acessa em `localhost:1025` (host port mapeado).
Usar `SimpleMailMessage` para e-mails sem template HTML. Capturar exceção de envio para torná-la não-fatal:
```java
try {
    mailSender.send(msg);
    convite.setStatus("ENVIADO");
} catch (Exception e) {
    log.error("Falha ao enviar e-mail de convite", e);
    convite.setStatus("PENDENTE");
}
```

### Injeção de valores simples via @Value no construtor
Para `ConviteService`, os parâmetros `emailFrom`, `baseUrl` e `expiracaoHoras` vêm via `@Value`:
```java
public ConviteService(
    ConviteMedicoRepository repo,
    JavaMailSender mailSender,
    @Value("${app.email-from}") String emailFrom,
    @Value("${app.base-url}") String baseUrl,
    @Value("${app.convite.expiracao-horas:168}") Long expiracaoHoras
) { ... }
```

---

## Integração com Clicksign — Port/Adapter Pattern (EPIC-03.6)

### Interface + Adapter com feature flag
Usar Port/Adapter para isolar a integração de assinatura digital.
O Adapter lança `503 SERVICE_UNAVAILABLE` quando não configurado — nunca `NullPointerException`:
```java
// Port
public interface ContratoAssinaturaPort {
    ContratoAssinatura enviar(Medico medico, String emailMedico) throws Exception;
}

// Adapter
@Component
@ConfigurationProperties(prefix = "clicksign")
public class ClicksignAdapter implements ContratoAssinaturaPort {
    private boolean enabled;
    private String accessToken;
    ...
    @Override
    public ContratoAssinatura enviar(Medico medico, String emailMedico) {
        if (!enabled || accessToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Integração Clicksign não configurada");
        }
        // chamadas reais à API Clicksign
    }
}
```
```yaml
clicksign:
  enabled: ${CLICKSIGN_ENABLED:false}
  base-url: ${CLICKSIGN_BASE_URL:https://sandbox.clicksign.com}
  access-token: ${CLICKSIGN_ACCESS_TOKEN:}
  template-key: ${CLICKSIGN_TEMPLATE_KEY:}
```
Nos testes, usar `@Mock ContratoAssinaturaPort contratoPort` — o Adapter real nunca é invocado.

### Webhook sem autenticação
O endpoint de webhook do Clicksign deve ser liberado no SecurityConfig:
```java
.requestMatchers("/api/onboarding/webhooks/**").permitAll()
```
O webhook sempre retorna `200 OK` independente do resultado (Clicksign retransmite até receber 200).

---

## Auto-ativação de Médico (EPIC-03.6)

### Quatro condições necessárias
A ativação automática ocorre quando **todas** as condições são satisfeitas simultaneamente:
1. Checklist de conduta completo (`numeroConselhoVerificado` + `registrosDisciplinares` + `processosMedicos` = true)
2. 4 documentos obrigatórios com `statusValidacao = APROVADO` (CRM, DIPLOMA, IDENTIDADE, RESIDENCIA)
3. Contrato com `status = "ASSINADO"` (via webhook Clicksign ou atualização manual)
4. Junta comercial com `statusJuntaComercial = "APROVADO"` (atualizado pelo operador)

Disparadores da verificação:
- `atualizarJuntaComercial(id, req)` quando status = "APROVADO"
- `processarWebhookClicksign(docKey, "sign")` quando evento = "sign"

```java
private void verificarAtivacaoAutomatica(Medico medico) {
    try {
        validarPreRequisitosAtivacao(medico.getId(), medico);
        medico.setStatus(StatusMedico.ATIVO);
        medicoRepo.save(medico);
        historicoRepo.save(new HistoricoMedico(medico.getId(), TipoAcaoMedico.ATIVACAO_AUTOMATICA, "..."));
    } catch (ResponseStatusException e) {
        // pré-requisitos não cumpridos — silencioso, sem log de erro
    }
}
```

---

## Mockito — Armadilhas com Múltiplos Mocks do Mesmo Tipo

### Dois `@Mock` do mesmo tipo causam injeção ambígua
Se uma classe de teste declara dois campos `@Mock` do mesmo tipo, o Mockito injeta um deles de forma
imprevisível no `@InjectMocks`. Stubs configurados no mock "errado" nunca são invocados → `UnnecessaryStubbing`.

**Regra:** nunca declarar dois `@Mock` do mesmo tipo na mesma classe de teste.

**Solução para testes que precisam testar um serviço diretamente E injeta-lo via InjectMocks:**
```java
@Mock ConviteMedicoRepository conviteRepo;  // único mock do tipo — injetado no MedicoService
@Mock JavaMailSender mailSender;            // único mock do tipo

@InjectMocks MedicoService medicoService;

@Test
void testaConviteService_diretamente() {
    // Criar ConviteService manualmente usando os MESMOS mocks
    var svc = new ConviteService(conviteRepo, mailSender, "from@x.com", "http://x", 168L);
    // ... testar svc diretamente
}
```
Isso garante que o mock injetado no MedicoService e o usado no ConviteService manual são o mesmo objeto.

---

## Produção Médica — Padrões e Armadilhas (EPIC-04.4)

### Fetch LAZY em associações ManyToOne — @Transactional(readOnly = true) obrigatório
Entidades como `Producao` usam `@ManyToOne(fetch = FetchType.LAZY)` para `tomador` e `servico`.
Acessar essas associações fora de uma transação ativa causa `LazyInitializationException`.

**Regra:** todo método de serviço que lê e projeta associações lazy DEVE ser `@Transactional(readOnly = true)`:
```java
@Transactional(readOnly = true)
public List<ProducaoResponse> listar(...) { ... }
```
Apenas os métodos de escrita usam `@Transactional` (sem readOnly).

### Preview de cálculo — lógica de centavos com BigDecimal
Todos os valores monetários estão em centavos (BIGINT). O preview usa `BigDecimal` para evitar
perda de precisão ao calcular percentuais:
```java
// aliquota vem como 5.0000 (percent) → dividir por 100 para obter 0.05 (decimal)
BigDecimal fator = aliquota.divide(BigDecimal.valueOf(100), 8, RoundingMode.HALF_UP);
long resultado = valorCentavos.multiply(fator).setScale(0, RoundingMode.HALF_UP).longValue();
```
Taxa Pin Saúde = 15% do valor bruto. Retenções fiscais só aplicam quando `indicadorRetencaoIss` ou
`indicadorRetencaoFederal` do tomador = true.

### Inner records em ProducaoResponse — sem crypto no contexto de listagem
`ProducaoResponse` usa inner records `TomadorResumo` e `ServicoResumo` ao invés de reusar
`TomadorResponse` completo. Razão: `TomadorResponse` inclui `cnpjCpf` que requer o `CryptoService`
para decifrar — não disponível em métodos estáticos (`from()`). Na listagem de produções só precisamos
de nome e cidade, então os resumos são suficientes.

### Catálogo de serviços LC 116 — seed em V4 migration
A tabela `faturamento.servicos` é compartilhada entre todos os tenants (sem RLS).
Os 15 serviços médicos mais comuns foram inseridos na migration `V4__seed_servicos_lc116.sql`.
Alíquotas padrão: ISS 5%, IR 1,5%, CSLL 1%, PIS 0,65%, COFINS 3%.
Ajustes por competência/empresa são feitos via `aliquotas_competencia` (EPIC-02.4).

### Modelo de negócio — médico sempre recebe 85%, impostos saem dos 15% da Pin
**REGRA FUNDAMENTAL:** A Pin Saúde retém 15% do valor bruto **por participante**.
O médico **sempre** recebe exatamente 85% do SEU valor bruto, independente de quais impostos são retidos.
Os impostos (ISS, IR, CSLL, PIS, COFINS) são custo fiscal da **Pin**, não do médico.
Em produções multi-médico (EPIC-04.6), a regra se aplica individualmente a cada participante.

```
Valor Bruto (do tomador):        R$ 10.000
− Taxa Pin Saúde (15%):          R$  1.500
= Valor Líquido ao Médico:       R$  8.500  ← sempre 85% do SEU valor bruto

Pin Saúde retém:                 R$  1.500
− Impostos pagos/retidos:        R$  (815)
= Resultado Pin Saúde:           R$    685  ← lucro da Pin
```

O negócio da Pin é conseguir pagar menos impostos para maximizar o resultado dentro dos 15%.
Nunca deduzir tributos do valor líquido do médico — só deduzir `taxaPin` (15%):
```java
long valorLiquidoMedico = valorBruto - taxaPin;   // CORRETO — sempre 85%
long resultadoPin       = taxaPin - totalRetencoes; // resultado da Pin após tributos
// ERRADO: valorLiquidoMedico = valorBruto - taxaPin - totalRetencoes
```

### Autocomplete no frontend — debounce de preview com setTimeout/useRef
O preview de cálculo fiscal é disparado com debounce de 400ms após qualquer mudança em
`servicoId`, `tomadorId` ou `valorBruto`. O timer é armazenado em `useRef` para evitar
race conditions quando o usuário digita rápido:
```tsx
const previewTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null)
// cancela o timer anterior antes de agendar novo
if (previewTimerRef.current) clearTimeout(previewTimerRef.current)
previewTimerRef.current = setTimeout(() => { /* chamar API */ }, 400)
```

### Máscara de moeda em centavos no React — pattern correto
Para campos de valor monetário, sempre armazenar em centavos e exibir com máscara:
```tsx
// input: armazena apenas os dígitos e recomputa centavos
const raw = e.target.value.replace(/\D/g, '')
const cents = parseInt(raw || '0', 10)
setValorStr(maskBRL(cents))  // exibe "1.500,00"

// parsear de volta: mesma estratégia
function parseBRL(str: string): number {
  return parseInt(str.replace(/\D/g, '') || '0', 10)
}
```
Isso evita problemas com separadores de milhar e vírgula decimal do pt-BR.

---

## Consulta e Exportação de Produção — Padrões (EPIC-04.5)

### Filtros combinados via stream — nunca if-branches mutuamente exclusivos
Quando o service precisa suportar múltiplos filtros opcionais simultaneamente, usar stream com predicados independentes.
**Atenção:** a partir do EPIC-04.6, o filtro por `medicoId` é feito via `participacoes_producao`, não por `p.getMedicoId()` (que é null para produções multi-médico). Ver padrão em EPIC-04.6.

Comparação lexicográfica de `String` funciona corretamente para competência no formato `YYYY-MM` (ordem ISO = ordem cronológica).

### Export CSV pt-BR no browser — BOM + ponto-e-vírgula
Para abrir corretamente no Excel em pt-BR, o CSV deve usar ponto-e-vírgula como separador e incluir o BOM UTF-8:
```typescript
const csv = rows.map(r => r.map(c => `"${c}"`).join(';')).join('\n')
const blob = new Blob(['﻿' + csv], { type: 'text/csv;charset=utf-8;' })  // '﻿' = BOM
const url = URL.createObjectURL(blob)
const a = document.createElement('a'); a.href = url; a.download = 'arquivo.csv'; a.click()
URL.revokeObjectURL(url)
```
Sem o BOM, caracteres especiais (acentos) aparecem errados no Excel Windows.

### Totalizadores condicionais — mostrar só com filtro ativo
O painel de totalizadores (quantidade, bruto, líquido estimado) deve aparecer apenas quando um filtro está ativo,
para não confundir com as stats globais do header:
```typescript
const temFiltroAtivo = q || filtroStatus || filtroMedico || filtroTomador || periodoInicio || periodoFim
{temFiltroAtivo && (
  <div className="bg-primary-50 ...">
    <p>Registros: {filtered.length}</p>
    <p>Valor Bruto: {formatBRL(totalFiltradoBruto)}</p>
    <p>Estimativa Líquido (−15%): {formatBRL(Math.round(totalFiltradoBruto * 0.85))}</p>
  </div>
)}
```

### Enriquecimento do DTO para modal de detalhe — adicionar alíquotas ao ServicoResumo
Para exibir o breakdown fiscal completo no modal sem fazer uma chamada extra ao servidor,
adicionar as alíquotas ao inner record `ServicoResumo` do `ProducaoResponse`:
```java
public record ServicoResumo(UUID id, String codigoLc116, String descricaoPadrao,
                             BigDecimal aliquotaIss, BigDecimal aliquotaIr,
                             BigDecimal aliquotaCsll, BigDecimal aliquotaPis,
                             BigDecimal aliquotaCofins) { ... }
```
O cálculo fiscal no frontend repete a lógica do backend:
```typescript
const issRetido = tomador.retencaoIss ? Math.round(valorBruto * servico.aliquotaIss / 100) : 0
```

---

## Produção Multi-Médico — Padrões e Armadilhas (EPIC-04.6)

### Modelo: uma NFS-e para N médicos via `participacoes_producao`
Uma produção pode envolver N médicos somados (ex.: hospital com 2, 4, 10 médicos em uma nota).
A emissão é **uma única NFS-e pelo total** (valor somado dos participantes). O detalhamento
por médico fica em `faturamento.participacoes_producao`, que é a tabela âncora do isolamento
multi-médico.

```
producoes (uma por nota)
  ├── tomador_id
  ├── servico_id
  ├── valor_total (soma dos participantes)
  ├── medico_id NULL (preenchido apenas em single-médico por compat. histórica)
  └── participacoes_producao (N linhas)
        ├── medico_id
        ├── valor_bruto (contribuição deste médico)
        └── taxaPin = Math.round(valor_bruto * 0.15)
```

### API contract — `ProducaoRequest` agora usa lista de participantes
```json
// ANTES (single-médico):
{ "medicoId": "uuid", "valorBruto": 1000000, "tomadorId": "...", ... }

// DEPOIS (EPIC-04.6):
{
  "tomadorId": "...", "servicoId": "...", "competencia": "2026-06",
  "participantes": [
    { "medicoId": "uuid-medico-1", "valorBruto": 600000 },
    { "medicoId": "uuid-medico-2", "valorBruto": 400000 }
  ]
}
```
`@NotEmpty List<@Valid ParticipacaoRequest> participantes` — obrigatório, mínimo 1 item.
`valorTotal` da produção = soma dos `valorBruto` de cada participante (calculado no service).

### `ProducaoResponse` — campos de compatibilidade
- `medicoId` retorna `participantes[0].medicoId` para produções de 1 médico, `null` para multi.
- `valorBruto` = soma total de todos os participantes.
- `participantes: List<ParticipacaoResponse>` — lista completa sempre presente.

```java
public record ParticipacaoResponse(UUID id, UUID medicoId, long valorBruto, long taxaPin, long valorLiquido) {
    static ParticipacaoResponse from(ParticipacaoProducao p) {
        long taxaPin = Math.round(p.getValorBruto() * 0.15);
        return new ParticipacaoResponse(p.getId(), p.getMedicoId(), p.getValorBruto(),
                                        taxaPin, p.getValorBruto() - taxaPin);
    }
}
```

### Filtro por médico — batch para evitar N+1
O filtro de `listar(medicoId)` no `ProducaoService` não usa `p.getMedicoId()` (é null para multi).
Usa-se dois queries em sequência sem N+1:
```java
// 1. busca IDs das produções onde o médico participa
List<UUID> ids = participacaoRepo.findProducaoIdsByMedicoId(medicoId);

// 2. carrega todas as participações dessas produções em batch
Map<UUID, List<ParticipacaoProducao>> partsMap =
    participacaoRepo.findByProducaoIdIn(ids)
        .stream().collect(groupingBy(ParticipacaoProducao::getProducaoId));
```
```java
// JPQL — retorna só os IDs (não as entidades)
@Query("SELECT p.producaoId FROM ParticipacaoProducao p WHERE p.medicoId = :medicoId")
List<UUID> findProducaoIdsByMedicoId(@Param("medicoId") UUID medicoId);
```

### RLS em `participacoes_producao` — subquery para `producoes`
A tabela `participacoes_producao` não tem coluna `cnpj_id_tenant` diretamente.
O isolamento é por subquery:
```sql
CREATE POLICY tenant_isolation ON faturamento.participacoes_producao
USING (
    COALESCE(current_setting('app.current_tenant', TRUE), '') = ''
    OR producao_id IN (
        SELECT id FROM faturamento.producoes
        WHERE cnpj_id_tenant = current_setting('app.current_tenant', TRUE)
    )
);
```
Bypass via `COALESCE = ''` para gestão e portal (sem tenant no JWT).

### Migration V5 — auto-migra produções existentes
`V5__add_participacoes_producao.sql`:
1. Cria a tabela `participacoes_producao` com RLS e UNIQUE `(producao_id, medico_id)`
2. Migra todas as produções existentes automaticamente (single-médico → 1 participação)
3. Remove NOT NULL de `producoes.medico_id` (passa a ser nullable)

O campo `medico_id` em `producoes` é mantido por compatibilidade histórica com as notas fiscais já emitidas.

### NfseService — `medicoId` nullable para multi-médico
A lógica de "primeira nota" (que determina se vai para `AGUARDANDO_VALIDACAO` antes de emitir)
só se aplica quando `medicoId != null`. Produções multi-médico vão direto para `PENDENTE`:
```java
boolean primeiraNotaMedico = req.medicoId() != null
    && !notaRepo.existsByMedicoIdAndStatus(req.medicoId(), StatusNota.EMITIDA);
String statusInicial = primeiraNotaMedico ? "AGUARDANDO_VALIDACAO" : "PENDENTE";
```

### Portal — backward compat com notas antigas (CASE WHEN)
O `PortalService` usa CASE WHEN para suportar notas emitidas antes e depois do EPIC-04.6:
```sql
LEFT JOIN faturamento.participacoes_producao pp
       ON pp.producao_id = nf.producao_id AND pp.medico_id = ?

WHERE (nf.medico_id = ? OR pp.medico_id IS NOT NULL)

-- valores por médico:
CASE WHEN nf.medico_id IS NOT NULL
     THEN nf.valor_bruto            -- nota single-médico legada
     ELSE pp.valor_bruto            -- nota multi-médico: usa a participação deste médico
END AS valor_bruto,
CASE WHEN nf.medico_id IS NOT NULL
     THEN nf.valor_liquido_medico
     ELSE pp.valor_bruto * 0.85
END AS valor_liquido_medico
```

### Frontend — `filtroMedico` via `participantes.some()`
A listagem `ProducoesPage` filtra por médico usando a lista de participantes, nunca `medicoId` (que é null para multi):
```typescript
.filter(p => !filtroMedico || p.participantes.some(pt => pt.medicoId === filtroMedico))
```

No CSV export, participantes de uma mesma produção são concatenados:
```typescript
participantes.map(pt => medicoNomeMap[pt.medicoId] ?? pt.medicoId).join(' / ')
```

### `NfseEmissaoPage` — `medicoId` null para multi-médico
```typescript
const medicoId = producao.participantes.length === 1
    ? producao.participantes[0].medicoId
    : null   // multi-médico: nota não vinculada a um único médico
```

---

## Parâmetros Fiscais — IBS/CBS Reforma Tributária 2027 (TASK-04.5)

### Convenção de alíquotas: fiscal service usa FRAÇÕES DECIMAIS
O `fiscal service` (`services/fiscal/`) armazena alíquotas como **frações decimais**:
- `0.0200` = 2% (ISS municipal)
- `0.0100` = 1% (alíquota base IBS/CBS fase-teste 2027)

O `faturamento service` usa **percentual inteiro com 4 casas**:
- `5.0000` = 5% (ISS)
- `1.5000` = 1,5% (IR)

**Crítico ao integrar os dois serviços** — nunca tratar os valores da mesma forma.

### Seleção de regime por competência — findFirst...LessThanEqual...Desc
Para selecionar o parâmetro fiscal vigente em uma competência específica:
```java
Optional<ParametroFiscal> findFirstByCnpjIdAndVigenciaInicioLessThanEqualOrderByVigenciaInicioDesc(
        String cnpjId, LocalDate dataReferencia);
```
- `dataReferencia` = `LocalDate.of(ano, mes, 1)` a partir de "YYYY-MM"
- Retorna o parâmetro mais recente com `vigencia_inicio <= dataReferencia`
- Um parâmetro de 2027-01-01 só é selecionado para competências >= 2027-01

### Alíquota efetiva IBS/CBS saúde
Calculada em `ParametroFiscalResponse.from()`:
```java
aliqIbsCbsEfetiva = aliqIbsCbs.multiply(BigDecimal.ONE.subtract(reducaoIbsCbsSaude))
```
Exemplo: 1% × (1 − 60%) = 0,4% efetivo — serviços de saúde têm redução de 60% (NBS 200029).

### Homologação como fluxo de aprovação contábil
Parâmetros criados via `POST /api/parametros-fiscais/ibs-cbs` começam com `homologado=false` (rascunho).
A contabilidade deve chamar `PUT /api/parametros-fiscais/{id}/homologar` antes do go-live.
O frontend exibe alerta de governança quando há parâmetros não homologados.

### Cronograma da reforma e chave por empresa (CBS-10)
`fiscal.cronograma_reforma` (V15) é um catálogo global, sem RLS, com as alíquotas de referência por
ano de 2026 a 2033. Colunas: `aliq_cbs`, `aliq_ibs_uf`, `aliq_ibs_mun`, `fator_iss` (1 até 2028;
0,9/0,8/0,7/0,6 de 2029 a 2032; 0 em 2033) e `aliquotas_definitivas`. Todas as alíquotas são frações.
Valor nulo = ainda não fixado. Um CHECK impede marcar o ano como definitivo sem as 3 alíquotas.
2027–2028 nascem **provisórios** (CBS 11,2% = referência TCU 11,3% − 0,1 p.p.) e serão ajustados
pela resolução do Senado (CBS-50) via `PUT /api/fiscal/cronograma-reforma/{ano}`.
- Leitura: `contabil`/`gestao`/`financeiro`/`perm_fiscal`.
- Escrita: `contabil`/`gestao`/`perm_fiscal`.

A chave continua por empresa em `parametro_fiscal`: `ibs_cbs_ativo=true` + `vigencia_inicio` na
primeira competência no regime novo, valendo só homologada. A homologação agora grava
`homologado_por` (preferred_username do JWT, via `SecurityUtils.currentUsuario()`) e `homologado_em`.
`aliq_ibs_cbs`/`reducao_ibs_cbs_saude` estão **deprecados**: as alíquotas vêm do cronograma do ano e a
redução de 60% passa a ser do serviço (cClassTrib 200029, CBS-12).

### Ligar e desligar a chave CBS/IBS (CBS-14)
`POST /api/parametros-fiscais/ibs-cbs` só liga a chave da empresa a partir de `competenciaInicio`:
copia ISS/IR/CSLL/PIS/COFINS do parâmetro vigente (422 se não houver nenhum), não zera mais nada
(`aliqIss` opcional sobrescreve o ISS; `aliqIbsCbs`/`reducaoSaude` viraram opcionais e deprecados).
Se já existe parâmetro na mesma vigência, liga nesse registro (409 se já ligado). Ligar sempre zera
a homologação. `DELETE /api/parametros-fiscais/{id}/ibs-cbs` desliga.
Travas (422), sempre no período do parâmetro, isto é, da vigência até a vigência do próximo parâmetro:
- ligar (aqui ou no `POST` genérico) e homologar uma chave ligada: bloqueia se já há nota da empresa
  não cancelada/rejeitada no período;
- desligar (aqui ou num `POST` genérico com chave desligada depois de um regime novo homologado):
  bloqueia se há nota no regime `IBS_CBS` no período.
`homologar` virou idempotente e, como `desligar`, devolve "não encontrado" para parâmetro de outra
empresa (gestão sem tenant altera qualquer um).

### Regime e valores de CBS/IBS na nota fiscal (CBS-11)
`fiscal.notas_fiscais` (V16) guarda o snapshot do regime usado no cálculo: `regime_tributario`
(`LEGADO` | `IBS_CBS`, default `LEGADO`, enum Java `RegimeTributario`), `valor_cbs`/`valor_ibs`
(centavos, default 0), `aliq_cbs`/`aliq_ibs` (fração efetiva, já com a redução do serviço),
`cst_ibs_cbs` (3 dígitos), `c_class_trib` (6 dígitos) e `fator_iss`. Notas antigas ficaram LEGADO
com CBS/IBS zerados. Telas e relatórios devem ler esses campos da nota, nunca do parâmetro fiscal
atual da empresa. `NotaFiscalStatusResponse` e o tipo `NotaFiscal` do `nfseApi.ts` expõem tudo.
`retencoes_sofridas` não mudou: retenção de CBS/IBS só existe para tomador público, fora de escopo.

### Classificação CBS/IBS do serviço LC116 (CBS-12)
Decisão (Fernando, 2026-11-13): o NBS fica no **serviço LC116** (`faturamento.servicos`), não no
setor operacional. A V53 do faturamento adicionou `nbs` (formato `1.2301.19.00`), `cst_ibs_cbs`
(3 dígitos), `c_class_trib` (6 dígitos) e `reducao_ibs_cbs` (**fração**, 0.6000 = 60%, default 0),
com CHECKs de formato e de 0..1. Atenção: as alíquotas antigas dessa mesma tabela são percentuais
(5.0000), a redução nova é fração.
Preenchidos na V53 (provisório, a confirmar com o contador): 4.01/4.03/4.11 → NBS 1.2301.19.00 e
4.02/4.13 → 1.2301.22.00, todos com CST 200, cClassTrib 200029 e redução 60%. Os demais ficam nulos
(a Pin não fatura). Edição: `PUT /api/servicos/{id}/classificacao-tributaria`
(`contabil`/`gestao`/`perm_fiscal`), na aba "Serviços Cadastrados" da Configuração Fiscal (a tela
recebe a redução em % e envia fração). O fiscal não conhece o serviço (`EmitirNfseRequest` não tem
servicoId): o motor (CBS-13) precisa receber a classificação vinda do serviço da produção.

### Regime por competência para telas e faturamento (CBS-15)
`GET /api/fiscal/regime?competencia=AAAA-MM` devolve o regime da empresa do token na competência,
com a mesma regra do motor (`ParametroFiscal.isRegimeIbsCbsVigente()`: chave ligada **e** homologada):
`regime` (`LEGADO` | `IBS_CBS`), `tributosVisiveis` (`[ISS, IR, CSLL, PIS, COFINS]` ou
`[ISS, IR, CSLL, CBS, IBS]`, sem ISS quando o `fator_iss` do ano é 0, isto é, 2033), `chaveLigada`,
`homologado` (do parâmetro vigente, para a tela avisar "ligada, aguardando homologação"),
`vigenciaParametro` (AAAA-MM) e `aliquotas` do ano no cronograma (frações, sem a redução do serviço;
`ibs` = UF + municipal; nulas se ainda não fixadas; `null` no LEGADO). Ano sem cronograma → 422;
competência fora do formato → 400.
Perfis: `contabil`/`gestao`/`financeiro`/`operacao`/`perm_fiscal`/`perm_notas`/`perm_producao`
(os mesmos que calculam tributos nas telas). Quem não tem `cnpj_id` no token (gestão) passa
`&cnpj=` (sem ele, 400); com `cnpj_id` no token o parâmetro é ignorado. Médico não usa: o portal
lê o regime gravado na nota (CBS-22). Para notas já emitidas, sempre o snapshot da nota (CBS-11).

### Telas de emissão, prévia e detalhe pelo motor fiscal (CBS-21)
`NfseEmissaoPage`, `NfsePreviewModal` e `ProducaoDetalheModal` não calculam mais tributo: montam o
pedido em `fiscal/calculoNota.ts` (`montarCalculoRequest`), chamam `POST /api/motor-fiscal/calcular`
pelo hook `useCalculoNota` e desenham a resposta com `LinhasTributo` (CBS-20). A lista de tributos vem
do regime devolvido pelo motor (`tributosDoRegime(regime, fatorIss)`).
- Alíquotas ISS/IR/CSLL/PIS/COFINS: as mesmas de antes (tomador sobrepõe o serviço LC116), enviadas
  como `aliquotasOverride` em fração. No IBS_CBS o motor zera PIS/COFINS e aplica o fator do ISS.
- Classificação CBS/IBS do serviço (NBS, CST, cClassTrib, redução) agora vem no `ServicoResumo` da
  produção. `cbsIbsPorFora` vai nulo (dentro do preço) até existir o cadastro por tomador (CBS-01).
- O motor devolve `tributosRetidos` (só os com valor); as telas marcam RETIDO/PRESTADORA por ele.
  Cenário B passou a reter ISS quando `indicadorRetencaoIss` (a retenção municipal independe da federal,
  como as telas já mostravam).
- Gestão sem `cnpj_id` passa `?cnpj=` com a empresa emissora (mesma regra do `/api/fiscal/regime`).
  Perfis do motor agora incluem `perm_notas`/`perm_producao`.
- Taxa Pin continua na tela (percentual do cadastro do médico); o `taxaPin` fixo de 15% do motor é ignorado.
- A emissão envia as retenções do motor; CBS/IBS ainda não vão no `EmitirNfseRequest` (CBS-41/42).
- Cadastro do tomador (sem competência) segue o regime do mês corrente: no IBS_CBS esconde PIS/COFINS
  das alíquotas diferenciadas (valores guardados continuam) e o texto da retenção federal vira "IR e CSLL".

### Portal do médico pelo regime da nota (CBS-22)
`NotaPortalResponse` (`/api/portal/notas` e últimas notas do dashboard) traz `regimeTributario`
(`LEGADO` quando nulo), `valorCbs`, `valorIbs` e `fatorIss`, lidos da própria nota (CBS-11).
`MinhasNotasPage` monta linhas, total por nota e totalizador com `tributosDaNota` + `totalTributos`:
nota antiga mostra PIS/COFINS, nota IBS_CBS mostra CBS/IBS (rótulos sem "Retido": é débito da Pin).
O CSV ganhou as colunas CBS e IBS. No celular (< md) o painel de detalhe abre em tela cheia.
O Extrato do portal não mostra tributos (só bruto, taxa Pin e previsto), então não mudou.

### Tela da chave CBS/IBS na Configuração Fiscal (CBS-23)
A aba "Reforma tributária" da `ConfiguracaoFiscalPage` é o `ReformaTributariaAba.tsx` (o antigo
`ParametrosFiscaisPage`, sem rota e com o texto errado "IR, CSLL, PIS e COFINS substituídos", foi removido).
- Card da chave: a chave é o parâmetro mais recente da empresa quando `ibsCbsAtivo`. Estados: desligada,
  ligada aguardando homologação (aviso amarelo) e ligada/homologada. Ligar abre modal com a competência
  (mês atual até 2033-12, sugestão 2027-01) e caixa de confirmação; desligar e homologar pedem confirmação.
  Ações para `contabil`/`gestao`/`perm_fiscal` (os mesmos perfis do backend).
- Gestão sem `cnpj_id` escolhe a empresa (lista de `empresasApi`); a lista de parâmetros é filtrada pelo
  CNPJ e o `POST /api/parametros-fiscais/ibs-cbs` recebe `cnpj` no corpo (ignorado quando o token tem `cnpj_id`).
- Cronograma 2026–2033 em tabela (`GET /api/fiscal/cronograma-reforma`); edição por linha só para
  `contabil`/`gestao` (`PUT /{ano}`), em % na tela e fração no envio.

### Prévia da produção pelo motor fiscal (CBS-30)
`POST /api/producoes/preview-calculo` (faturamento) não calcula mais tributo: o `PreviaTributosService`
monta o pedido e chama `POST /api/motor-fiscal/calcular` do Fiscal (`MotorFiscalPort`/`MotorFiscalAdapter`,
token do próprio usuário, `?cnpj=` com o `cnpj_id_tenant` do tomador para a gestão). Mesmas regras de
`apps/web/src/fiscal/calculoNota.ts`: alíquota do tomador sobrepõe a do serviço LC116, convertidas de
**percentual (5.0000) para fração (0.05)**; redução/CST/cClassTrib do serviço; PACIENTE_PF = não PJ;
`cbsIbsPorFora` nulo (dentro do preço). O pedido aceita `competencia` (AAAA-MM, nula = mês atual).
- Resposta mantém os campos antigos (`issRetido`… só o retido pelo tomador) e ganha `regime`, `cenario`,
  `valorIss..valorCofins`, `valorCbs`/`valorIbs`, alíquotas, `valorTotalNota`, `tributosRetidos`.
- Taxa Pin = a do pedido (cadastro do médico) ou 15%; `resultadoPin` = taxa Pin − tributos que saem da
  cota da Pin segundo o motor (antes era só taxa Pin − retenções).
- Recusa do Fiscal (4xx) volta com o mesmo status e mensagem; Fiscal fora do ar → 503.
- Perfil `medico` saiu do endpoint (o motor não aceita médico e o portal não usa a prévia).
Com isso o único cálculo de tributo do sistema é o `MotorFiscalService`.

### Conciliação pelo líquido esperado da nota (CBS-31)
O tomador deposita o bruto **menos o que reteve na fonte** (6,15% = IR+CSLL+PIS+COFINS até 2026-12;
2,5% = IRRF+CSLL a partir de 2027-01). O matching (`MatchingService`) não compara mais só com o bruto:
- O Fiscal manda no evento `faturamento.producao.emitida` (`ProducaoEmitidaMessage`) o
  `valorLiquidoEsperado` = bruto da nota − ISS/IR/CSLL/PIS/COFINS gravados nela (desde a CBS-21 esses
  campos são os **retidos** pelo tomador) e `emitidaEm` (AAAA-MM-DD, fuso de São Paulo). CBS/IBS não entram
  (débito da Pin; split payment ainda não vale). O `ProducaoEmitidaConsumer` grava em
  `producoes.valor_liquido_esperado` / `nota_emitida_em` (V54) e atualiza se a nota for substituída.
- Produção emitida antes da V54 (colunas nulas): o líquido é **estimado** pelo cadastro do tomador na regra
  LEGADO (PJ com retenção federal → IR/CSLL/PIS/COFINS; retenção de ISS → ISS; alíquota do tomador sobrepõe a
  do serviço, percentual). PF não tem estimativa.
- Valor: compara com o líquido **e** com o bruto (tomador que não reteve) e fica o melhor. "Exato" (+40) =
  diferença ≤ 10 centavos (arredondamento das retenções); ±1% = +20.
- Data: com a emissão conhecida, depósito de 3 dias antes até 45 dias depois da nota = +20, até 90 = +10;
  sem ela, a regra antiga (início da competência ±7/±30).
- `CandidatoMatchResponse` traz `valorLiquidoEsperado`; a Conciliação mostra "Líquido esperado" na sugestão.

### Posição de Caixa: retenções separadas de CBS/IBS (CBS-32)
`GET /api/fiscal/tributos-mes?mes=AAAA-MM` (Fiscal, `TributosMesService`) soma as notas **EMITIDAS** com
`emitida_at` no mês (fuso de São Paulo; sem `mes` = todas), por regime gravado na nota:
`retencoes` (ISS/IR/CSLL/PIS/COFINS da nota, que desde a CBS-21 são os **retidos** pelo tomador; no
IBS_CBS não há PIS/COFINS) e `cbsIbs` (CBS/IBS da nota, débito da Pin a recolher), com totais e `porRegime`.
Isolamento pelo RLS (gestão vê todas as empresas, como a Posição de Caixa). Perfis = os do
`/api/conciliacao/posicao-caixa` (`operacao`/`gestao`/`financeiro`/`contabil`/`perm_caixa`/`perm_conciliacao`/`perm_notas`).
A `PosicaoCaixaPage` chama esse endpoint direto (o faturamento não lê o schema fiscal) e mostra o bloco
"Impostos das notas emitidas em …" pela **data de emissão**, separado do resumo por data do depósito; falha
nele não derruba a página. O `PosicaoCaixaService` não mudou: as retenções por recebimento continuam
bruto − depósito. Enquanto a emissão não gravar CBS/IBS na nota (CBS-41/42), o bloco de CBS/IBS fica zerado.

### Ledger: CBS e IBS a recolher (CBS-40)
O Fiscal agora publica a nota emitida para o ledger (`LedgerProducer`, fila `ledger.nota.emitida`,
`LedgerNotaEmitidaMessage`) nos dois caminhos de emissão (`NfseService.processarEmissao` e
`NfseEmissaoExternaService`). Antes disso nenhum serviço publicava nessa fila. O Fiscal declara a fila
com os **mesmos argumentos** do `RabbitLedgerConfig` (DLX `ledger.dlx`, routing key = nome da fila):
argumentos diferentes fazem o RabbitMQ recusar a declaração. Com o ledger parado, a mensagem fica na fila.
- `NotaEmitidaEvent` ganhou `regime`, `valorCbsCentavos`, `valorIbsCentavos` e `cbsIbsPorFora`, todos
  opcionais: mensagem antiga vira LEGADO, CBS/IBS 0, dentro do preço (lançamento igual ao de antes).
- Contas novas (ledger V6, códigos provisórios a validar com o contador): `2.1.03 CBS a Recolher` e
  `2.1.04 IBS a Recolher`. CBS/IBS **nunca** vão para `2.1.01` (retenções do tomador).
- Receita da Pin = a receber − líquido do médico − retenções − CBS − IBS. Por fora, o recebível é
  bruto + CBS + IBS e a receita não muda. Margem negativa vira **débito** na receita (continua balanceado).
- O tenant do evento é normalizado para dígitos (`lancamentos_ledger.cnpj_id_tenant` é VARCHAR(14)).
- A nota ainda não grava se CBS/IBS foram por fora: o Fiscal manda `cbsIbsPorFora` nulo. Nota
  multi-médico vai com `medicoId` nulo (o fiscal não conhece os participantes).

### Emissão grava CBS/IBS e manda o grupo IBSCBS ao agregador (CBS-41)
`NfseService.emitir` grava o snapshot da reforma na nota (`aplicarReforma`): o regime e os valores
vêm de `MotorFiscalService.tributacaoIbsCbs(cnpj, competencia, bruto, reducao, porFora)`, a mesma regra
do motor (chave ligada **e** homologada da empresa, cronograma do ano × (1 − redução)). O navegador só
manda a classificação do serviço LC116 da produção no `EmitirNfseRequest` (`reducaoIbsCbs`, `cstIbsCbs`,
`cClassTrib`, `cbsIbsPorFora`); nunca o regime nem os valores de CBS/IBS.
- No IBS_CBS sem CST/cClassTrib → 422 (a NFS-e sem o grupo IBSCBS é rejeitada). PIS/COFINS gravados zero.
- V17 (fiscal) guarda o detalhe do grupo: `base_calculo_ibs_cbs`, `cbs_ibs_por_fora`, `reducao_ibs_cbs`,
  `aliq_ibs_uf`/`aliq_ibs_mun`, `valor_ibs_uf`/`valor_ibs_mun`. O IBS total é calculado sobre a soma das
  alíquotas e o municipal fica com a diferença (CHECK: UF + mun = total ou 0).
- `DadosNota.ibsCbs` (nulo no LEGADO) vira `NfseRpsRequest.ibsCbs` (`GrupoIbsCbs`). O pedido ganhou
  CSLL/PIS/COFINS retidos e `tipoRetencaoPisCofins` (NT 007). **O contrato do agregador real (PlugNotas)
  ainda não foi validado em homologação:** os nomes dos campos são os nossos; mapear para o JSON da
  PlugNotas quando houver credenciais (`nfse.enabled` vem desligado por padrão).
- O `LedgerProducer` manda `cbsIbsPorFora` da nota (nulo no LEGADO).
- A emissão externa também grava (CBS-42, abaixo).

### Nota emitida na prefeitura com CBS/IBS (CBS-42)
`NfseEmissaoExternaService.registrar` grava o regime e CBS/IBS pela mesma regra da emissão pelo sistema:
os dois caminhos usam `ReformaNota.aplicar` (motor `tributacaoIbsCbs`, 422 sem CST/cClassTrib no IBS_CBS,
PIS/COFINS zerados). No LEGADO os campos da reforma voltam ao padrão (nota reaproveitada de tentativa anterior).
- `RegistrarEmissaoExternaRequest` ganhou `valorCbs`/`valorIbs` (centavos, opcionais): os valores impressos
  na nota real quando diferem do cálculo (`ReformaNota.corrigirValores`). Nulos = vale o motor. Informar no
  LEGADO → 422. O IBS corrigido é repartido entre UF e município na proporção das alíquotas do ano.
- Front: o modal "Registrar nota emitida" mostra CBS/IBS do motor (só no IBS_CBS), editáveis; lê `vCBS` e
  `vIBSTot` do XML do padrão nacional quando houver; só envia os valores se diferirem do cálculo.
- O ledger recebe os valores gravados na nota (corrigidos, se for o caso).

### Regras de apuração parametrizáveis (APU-00)
As fórmulas da apuração mensal (PRD §7.9) não foram homologadas pela contabilidade, então **nada fica
fixo no código**. V18 (fiscal) cria `fiscal.regra_apuracao` (por empresa `cnpj_id` ou padrão global com
`cnpj_id` nulo, por `competencia_inicio` AAAA-MM; índice único em `COALESCE(cnpj_id,'*'), competencia_inicio`)
e `fiscal.regra_apuracao_tributo` (uma linha por IRPJ/CSLL/PIS/COFINS/ISS/CBS/IBS). Frações e centavos.
- Cabeçalho: presunções IRPJ/CSLL com e sem equiparação, alíquota e limite mensal do adicional de IRPJ
  (limite × 3 no trimestral), teto do Lucro Presumido + % de alerta (APU-03), valor mínimo da guia.
- Tributo: `ativo`, `aplica_em` (LEGADO/IBS_CBS/AMBOS, segue a chave CBS/IBS), `aliquota` (nula só para
  CBS/IBS = cronograma), `base_calculo` (RECEITA_BRUTA, BASE_PRESUMIDA só IRPJ/CSLL, SOMA_NOTAS só CBS/IBS),
  `regime_reconhecimento` (CAIXA/COMPETENCIA), `periodicidade` (MENSAL/TRIMESTRAL civil), `deduz_retencao`,
  código de receita, guia e vencimento (dia, 31 = último; meses após o fim do período; ANTECIPA/POSTERGA
  no fim de semana, **sem feriados**).
- Semeado o padrão global 2026-01 como **rascunho** (valores do PRD; IRPJ/CSLL trimestrais, PIS/COFINS
  caixa dia 25, ISS/CBS/IBS sem vencimento).
- Fórmula única: `apuracao.CalculadoraApuracao.calcular(regra, cnpj, regime, competencia, meses, reforma)`,
  pura, devolve `ResultadoApuracao` com memória de cálculo e `aHomologar`. A APU-01 deve só alimentar os
  `MesApuracao` com notas/recebimentos/retenções reais, nunca reescrever as fórmulas.
- API `/api/fiscal/regras-apuracao`: GET (lista, `?cnpj=` para gestão), `/vigente?competencia=`
  (da empresa, senão global; 422 se nenhuma), `/{id}`, POST, PUT (volta para rascunho), `/{id}/homologar`,
  DELETE (só rascunho), POST `/simular` (não grava). Leitura/simulação: contabil/gestao/financeiro/perm_fiscal;
  escrita: contabil/gestao/perm_fiscal. Usuário com `cnpj_id` só altera a regra da sua empresa (global → 403).
- Front: aba "Apuração" (`ApuracaoAba.tsx`) na Configuração Fiscal, com editor e simulador.

### Motor da apuração mensal sobre as notas reais (APU-01)
`GET /api/fiscal/apuracao?competencia=AAAA-MM[&cnpj=]` (`ApuracaoMensalService`, só leitura, mesmos perfis de leitura
das regras: contabil/gestao/financeiro/perm_fiscal; gestão sem `cnpj_id` precisa do `cnpj`, senão 400). Não tem
fórmula: monta os `MesApuracao` do início do trimestre civil até a competência e chama a `CalculadoraApuracao`
com a regra vigente (empresa ou global). Regra não homologada → `aHomologar = true`.
- Notas: só `EMITIDA` da empresa. Receita por competência: pela competência da nota ou pela data de emissão
  (fuso de São Paulo), conforme `regra_apuracao.referencia_competencia` (V19, `COMPETENCIA_NOTA` padrão |
  `DATA_EMISSAO`; editável na aba Apuração).
- Receita por caixa: mês do depósito conciliado, lido do Faturamento por HTTP com o token do usuário
  (`RecebimentosPort`/`FaturamentoRecebimentosAdapter` → `GET /api/conciliacao/recebimentos?de=&ate=`, que aceita
  `perm_fiscal`; `pinsaude.servicos.faturamento-url`, 8082 dev / 8182 prod). Valor = bruto da nota. Só chama se
  algum tributo aplicável é por caixa; Faturamento fora → 503 (não apura com caixa zerado).
- Equiparação hospitalar: CNAE da nota (dígitos) nas `regras_equiparacao` da empresa. Sem CNAE, sem regra ou com
  regras divergentes para o CNAE → sem equiparação (presunção maior) e aviso.
- Retenções = ISS/IR/CSLL/PIS/COFINS gravados na nota (o IR abate o IRPJ). `MesApuracao` ganhou retenções e CBS/IBS
  também por caixa: o tributo por caixa abate as retenções das notas recebidas no mês; o por competência, as das
  notas do mês. Notas anteriores à CBS-21 podem ter nesses campos tributos não retidos.
- Resposta: `apuracao` (resultado da calculadora + avisos do motor), `meses` (composição por mês) e `notas`
  (o que entrou, para conferência). Nada é gravado; fechamento/tela ficam para a APU-02.

### flyway-maven-plugin no fiscal service
Configurado no `pom.xml` do `services/fiscal/` com `svc_fiscal / fiscal_dev / porta 5433`.
Sempre rodar `mvn process-resources` antes de `mvn-flyway.js` para copiar os SQLs para `target/classes/`.

---

## Motor Fiscal — Cenários e Invariantes (EPIC-05.2)

### Os 4 cenários do motor fiscal
Derivados dos flags `tomadorPj`, `indicadorRetencaoFederal`, `equiparacaoHospitalar`:

| Cenário | Condição | Retenções |
|---------|----------|-----------|
| A | PJ + retencaoFederal=true | IR/CSLL/PIS/COFINS retidos pelo tomador |
| B | PJ + retencaoFederal=false | Pin paga todos por guia própria |
| C | PF + equiparacaoHospitalar=true | Nota com tributos zerados |
| D | PF + equiparacaoHospitalar=false | IR na fonte pelo tomador PF |

**Invariante absoluta:** `valorLiquidoMedico = valorBruto − taxaPin` em QUALQUER cenário.
Tributos saem dos 15% da Pin, nunca do repasse do médico.

### Hierarquia de alíquotas (fallback)
```
1. parametros_fiscais (V2, EPIC-05.1) — per-tributo com competencia_inicio/fim
   ↓ se não encontrar:
2. parametro_fiscal (V1, TASK-04.5) — regime geral por vigencia_inicio
   ↓ se não encontrar:
3. Zeros (calcula, tributos = 0)
```

### jqwik — Property-based tests com Mockito
**Import correto:** `@BeforeProperty` está em `net.jqwik.api.lifecycle.BeforeProperty`, não em `net.jqwik.api`.

**Stubs lenient no setUp:** se um teste individual redefine um stub do `@BeforeEach`, Mockito strict mode lança `UnnecessaryStubbing`. Usar `Mockito.lenient().when(...)` no setUp para stubs que podem ser sobrepostos:
```java
org.mockito.Mockito.lenient()
    .when(repo.findFirst...(anyString(), any()))
    .thenReturn(Optional.of(padrao));
```

**Compatibilidade:** jqwik 1.8.3 + Spring Boot 3.2.5 (JUnit 5.10.x) — funciona via SPI sem configuração extra.
Maven: `<dependency><groupId>net.jqwik</groupId><artifactId>jqwik</artifactId><version>1.8.3</version><scope>test</scope></dependency>`

### Motor no regime IBS_CBS (CBS-13)
O regime da competência vem do `parametro_fiscal` vigente: `ibs_cbs_ativo` **e** `homologado` →
`IBS_CBS`; senão `LEGADO` (cálculo idêntico ao anterior). No `IBS_CBS`:
- PIS/COFINS = 0; IR/CSLL continuam como antes (a reforma não os extingue).
- ISS = alíquota × `fator_iss` do ano no `cronograma_reforma` (1 até 2028, 0 em 2033).
- CBS = `aliq_cbs` do ano × (1 − redução do serviço); IBS = (`aliq_ibs_uf` + `aliq_ibs_mun`) × (1 − redução).
  A redução e CST/cClassTrib chegam no `CalculoFiscalRequest` (vêm do serviço LC116, CBS-12).
- `cbsIbsPorFora` (acerto com o tomador, CBS-01): `false`/null = dentro do preço, base =
  bruto / (1 + CBS + IBS); `true` = base = bruto e `valorTotalNota` = bruto + CBS + IBS.
- CBS/IBS são débito próprio da Pin em todos os cenários e **nunca** entram em `totalRetencoes`.
  `totalTributos` inclui CBS/IBS; `resultadoPin` só desconta CBS/IBS quando estão dentro do preço.
- Ano sem cronograma ou com alíquotas nulas → 422.
- O antigo comportamento (IBS/CBS gravado em `valorIr` e IR/CSLL zerados) foi removido: estava errado.

---

## Configuração Fiscal Backoffice — Padrões (EPIC-05.3)

### Tabela `parametros_fiscais` V2 — append-only com sobreposição validada
Alíquotas por tributo/competência são append-only: nunca atualizar registros existentes.
O controller faz `requireCnpj()` para POST (requer tenant), mas `listar()` retorna `[]` quando
não há tenant (gestao superuser) — evita 400 no RBAC test e nas telas cross-tenant.

### `not()` do Mockito não aceita matchers de enum — usar `argThat`
`not(eq(TipoTributo.ISS))` não compila; usar `argThat(t -> t != TipoTributo.ISS)`.
Quando o service faz short-circuit (retorna ao achar ISS faltando), o stub do `argThat`
nunca é invocado — marcar como `lenient()` para evitar `UnnecessaryStubbing`.

### Histórico de alterações por campo (audit trail leve)
Cada campo alterado em `RegraEquiparacao` gera uma linha em `historico_regras_equiparacao`
com `campo_alterado`, `valor_anterior`, `valor_novo`, `alterado_por`, `alterado_em`.
Padrão: compare via `!Objects.equals(antes, depois)` antes de salvar o histórico.

### Entidades sem `setId()` em testes — usar reflection
JPA entities com `@GeneratedValue` não expõem `setId()`. Para simular o mock do
`repo.save()` retornando um objeto com ID, usar reflection no `thenAnswer`:
```java
when(repo.save(any())).thenAnswer(inv -> {
    var r = inv.getArgument(0, MinhaEntidade.class);
    var f = MinhaEntidade.class.getDeclaredField("id");
    f.setAccessible(true); f.set(r, UUID.randomUUID()); return r;
});
```

### Alíquotas no fiscal service são frações decimais (não percentual)
`0.0200` = 2%. O frontend recebe `valorAliquota` (0.0200) e `valorAliquotaPct` (2.00).
Na tela, o usuário digita em % e o `createParametroFiscal` divide por 100 antes de enviar.
Ao exibir, usar `valorAliquota × 100` para mostrar em %.

### Verificação da próxima competência — retorna false quando sem tenant
`GET /api/fiscal/parametros/verificar-proxima-competencia` retorna
`{ proximaCompetenciaConfigurada: false }` quando o usuário não tem CNPJ no JWT
(gestao superuser). O frontend exibe o alerta amarelo nesse caso.

---

## Integração NFS-e — Padrões e Armadilhas (EPIC-05.4)

### Resilience4j 2.x — `registry.retry("name")` usa config DEFAULT, não a config nomeada
`RetryRegistry.of(Map.of("minha-config", config))` armazena como NAMED config.
`retryRegistry.retry("instancia")` cria com DEFAULT config (Resilience4j built-in), ignorando a config nomeada.
**Solução:** usar a sobrecarga de dois argumentos: `retryRegistry.retry("instancia", "minha-config")`.
Idem para CircuitBreaker: `cbRegistry.circuitBreaker("instancia", "minha-config")`.
O mapa de configs deve usar "default" como chave para ser usado automaticamente pelo `retry("name")`.

### Resilience4j 2.x — `enableExponentialBackoff()` não existe; usar `intervalFunction`
Em Resilience4j 2.x, o builder de `RetryConfig` não tem `enableExponentialBackoff()` nem `exponentialBackoffMultiplier()`.
**Solução:** usar `intervalFunction(IntervalFunction.ofExponentialBackoff(Duration, multiplier))`:
```java
import io.github.resilience4j.core.IntervalFunction;
RetryConfig config = RetryConfig.custom()
    .maxAttempts(3)
    .intervalFunction(IntervalFunction.ofExponentialBackoff(Duration.ofSeconds(1), 2.0))
    .retryExceptions(IOException.class, HttpServerErrorException.class)
    .build();
```

### CircuitBreaker + Retry aninhados — CB vê um evento por chamada (não por tentativa)
```java
CircuitBreaker.decorateCheckedSupplier(cb,
    Retry.decorateCheckedSupplier(retry, () -> doEmitir(dados)));
```
O CB registra **um** evento por `decorated.get()` (sucesso ou falha final após retries).
Com `slidingWindowSize=5, minimumNumberOfCalls=5, failureRateThreshold=100%`: o CB abre após 5 chamadas todas falhando.
Nas chamadas seguintes, `CallNotPermittedException` é lançada sem executar nenhuma tentativa.

### `onStatus` com `RestClientException` não é capturada pelo Retry
`RestClient.retrieve().onStatus(pred, (req,res) -> { throw new RestClientException(...); })` —
`RestClientException` é a superclasse, mas não está na lista de `retryExceptions`.
**Regra:** não usar `onStatus` customizado quando retries são necessários para 5xx.
Sem `onStatus`, o `RestClient` lança `HttpServerErrorException` para 5xx automaticamente — que JÁ está no `retryExceptions`.

### ArgumentCaptor com mesmo objeto entre saves — capturar estado no momento da chamada
Quando o service chama `repo.save(entity)` duas vezes com o mesmo objeto (status muda entre saves),
o `ArgumentCaptor` captura a REFERÊNCIA, não o estado. Na hora de verificar, o objeto já foi mutado.
**Solução:** usar `thenAnswer` para capturar o estado imediatamente:
```java
List<StatusNota> statusNaSalva = new ArrayList<>();
when(repo.save(any())).thenAnswer(inv -> {
    statusNaSalva.add(inv.getArgument(0, MinhaEntidade.class).getStatus());
    return inv.getArgument(0);
});
// depois:
assertThat(statusNaSalva).containsExactly(StatusNota.PROCESSANDO, StatusNota.EMITIDA);
```

### Flyway: DROP TYPE falha quando coluna tem DEFAULT que referencia o enum
`ALTER COLUMN status TYPE varchar(40)` tem sucesso, mas `DROP TYPE status_enum` falha com:
`cannot drop type status_nota_enum because other objects depend on it — default value for column status`
**Solução:** remover o DEFAULT antes, converter, remover o tipo, restaurar DEFAULT:
```sql
ALTER TABLE t ALTER COLUMN status DROP DEFAULT;
ALTER TABLE t ALTER COLUMN status TYPE varchar(40) USING status::text;
DROP TYPE meu_enum;
ALTER TABLE t ALTER COLUMN status SET DEFAULT 'VALOR';
ALTER TABLE t ADD CONSTRAINT t_status_check CHECK (status IN (...));
```

### Spring Cloud Vault — `optional:vault://` sem bootstrap.yml (Config Data API)
```yaml
spring:
  config:
    import: "optional:vault://"
  cloud:
    vault:
      uri: ${VAULT_ADDR:http://localhost:8200}
      token: ${VAULT_TOKEN:root}
      kv:
        enabled: true
        application-name: pinsaude/fiscal  # path no Vault KV
      fail-fast: false  # não falha se Vault indisponível
```
Chaves no Vault em `pinsaude/fiscal` (ex: `nfse.api-token`) são injetadas como properties Spring.
`optional:` evita falha de startup quando Vault não está disponível (dev local).

### RabbitMQ DLQ — rejeição após 3 tentativas de consumer
Configurar no queue args `x-dead-letter-exchange` + `spring.rabbitmq.listener.simple.retry.*`:
```yaml
spring.rabbitmq.listener.simple:
  default-requeue-rejected: false
  retry:
    enabled: true
    max-attempts: 3
```
Após 3 falhas de consumer, a mensagem vai para a DLQ (não reencaminhada).
Este é o retry de **mensagem** (AMQP), diferente do retry de **HTTP** (Resilience4j).

### Outbox Pattern — save + publish na mesma transação `@Transactional`
```java
@Transactional
public void emitir(Request req) {
    var nota = notaRepo.save(buildNota(req));
    producer.enviar(new NfseMessage(nota.getId())); // dentro da mesma transação
}
```
Se o publish falhar (RabbitMQ down), a transação faz rollback e a nota NÃO é salva.
Se o save falhar, a mensagem NÃO é publicada. Consistência garantida sem saga.

---

## Listagem de Notas com Painel Lateral — Padrões (EPIC-05.6)

### Layout de painel lateral deslizante em React/Tailwind
Para implementar uma tabela + painel lateral que abrem ao clicar numa linha:
```tsx
{/* Container body — NUNCA usar overflow-auto aqui */}
<div className="flex-1 overflow-hidden flex">
  {/* Conteúdo principal — scroll vertical independente */}
  <div className="flex-1 overflow-auto p-5">
    ...table ou cards...
  </div>
  {/* Painel lateral — largura fixa, scroll interno próprio */}
  {selecionado && (
    <div className="w-96 bg-white border-l border-ds-border flex flex-col h-full">
      <div className="flex-1 overflow-y-auto">...detalhe...</div>
      <div className="p-4 border-t">...ações...</div>
    </div>
  )}
</div>
```
O `overflow-hidden` no container impede que o conteúdo principal vaze; cada filho controla seu próprio scroll.

### TypeScript: `as const` com objetos de formas diferentes
`[{ id: 'a', count: 1 }, { id: 'b', count: 2, alert: true }] as const` cria um tipo union onde
TypeScript não consegue narrowar `alert` (não existe em todos). Solução: mover o valor variant para
um campo presente em todos os objetos (ex: `badgeCls`):
```tsx
// ERRADO — alert não narrowa
tabs.map(tab => tab.alert && ...)

// CORRETO — campo normalizado presente em todos
[
  { id: 'todas',    label: 'Todas',  badgeCls: 'bg-ds-surface text-ds-light' },
  { id: 'excecoes', label: 'Fila',   badgeCls: 'bg-yellow-100 text-yellow-700' },
].map(tab => <span className={tab.badgeCls}>...</span>)
```

### Denormalização de nome do tomador em NFS-e
`notas_fiscais` armazena `tomador_nome VARCHAR(200)` para exibição em listagens sem join cross-service.
O nome é passado pelo frontend no momento da emissão via `EmitirNfseRequest.tomadorNome`.
Notas antigas (antes do EPIC-05.6) terão `tomadorNome = null` — o frontend exibe o UUID truncado nesse caso.

### Endpoints de cancelamento e rejeição com motivo
- `PUT /api/nfse/{id}/cancelar` — EMITIDA → CANCELADA; requer role `gestao|contabil|financeiro`
- `PUT /api/nfse/{id}/rejeitar` — AGUARDANDO_VALIDACAO → CANCELADA; requer role `gestao|contabil`
- Ambos persistem o motivo em `observacoes` com prefixo ("Cancelada: " / "Rejeitada: ")
- Sem coluna `motivo_cancelamento` separada — `observacoes` já supre para auditoria leve

---

## Processamento em Lote — Padrões (EPIC-05.7)

### Lock distribuído via banco — existsByCompetenciaAndStatus
Para garantir que apenas um lote por competência esteja EM_ANDAMENTO, verificar antes de criar:
```java
if (loteRepo.existsByCompetenciaAndStatus(competencia, "EM_ANDAMENTO")) {
    throw new ResponseStatusException(HttpStatus.CONFLICT, "Lote já em andamento...");
}
```
Não usar UNIQUE constraint na tabela pois permite reprocessar a mesma competência (CONCLUIDO → novo lote).

### Contadores atômicos com native SQL + GREATEST()
Para evitar race condition em processamento paralelo (consumer RabbitMQ processa múltiplas notas em paralelo):
```java
@Modifying
@Query(value = """
    UPDATE fiscal.lotes_emissao
       SET emitidas = emitidas + 1,
           em_processamento = GREATEST(em_processamento - 1, 0)
     WHERE competencia = :comp AND status = 'EM_ANDAMENTO'
    """, nativeQuery = true)
int incrementarEmitida(@Param("comp") String competencia);
```
`GREATEST(em_processamento - 1, 0)` evita valores negativos sem lock de aplicação.
Chamar `loteRepo.incrementarEmitida()` / `incrementarFalha()` no final de `NfseService.processarEmissao()`.

### Finalização lazy do lote
O status do lote (CONCLUIDO/FALHA) é atualizado on-demand quando `getProgresso()` é chamado:
```java
if ("EM_ANDAMENTO".equals(lote.getStatus()) && lote.getTotal() > 0
        && lote.getEmitidas() + lote.getFalhas() >= lote.getTotal()) {
    lote.setStatus(lote.getFalhas() > 0 ? "FALHA" : "CONCLUIDO");
    lote.setConcluidoEm(OffsetDateTime.now());
    loteRepo.save(lote);
}
```
Evita complexidade de verificar conclusão após cada nota processada.

### Resetar ERRO para PENDENTE no início do lote
Notas que falharam em lotes anteriores devem ser resetadas antes de enfileirar:
```java
if (nota.getStatus() == StatusNota.ERRO) {
    nota.setStatus(StatusNota.PENDENTE);
    notaRepo.save(nota);
}
producer.enviar(new NfseEmissaoMessage(nota.getId()));
```
Garante que o consumer (`processarEmissao()`) aceite a nota (exige status == PENDENTE).

### Job agendado — YearMonth para competência anterior
```java
@Scheduled(cron = "0 0 2 1 * *")  // Dia 1 de cada mês às 02:00
public void executarEmissaoMensal() {
    String competencia = YearMonth.now().minusMonths(1).toString(); // "2026-05"
    // ...
}
```
`@EnableScheduling` já está em `FiscalApplication.java`.

### Percentual calculado no DTO — não armazenar no banco
```java
double pct = l.getTotal() > 0
    ? Math.min(100.0, (double)(l.getEmitidas() + l.getFalhas()) / l.getTotal() * 100)
    : 0.0;
```
`Math.min(100.0, ...)` evita exibir >100% em edge cases de race condition.

---

## Multi-empresa para Médicos — Padrões (EPIC-03.8)

### Vínculos médico-empresa — gerenciamento via endpoints dedicados
A tabela `vinculos_medico_empresa` é N:N. Ao editar dados pessoais de um médico (`PUT /api/medicos/{id}`),
os vínculos NÃO devem ser tocados — `MedicoService.atualizar()` não chama nenhum método de vínculo.
O gerenciamento de vínculos é feito exclusivamente pelos endpoints:
- `GET /api/medicos/{id}/vinculos` — lista com dados enriquecidos da empresa
- `POST /api/medicos/{id}/vinculos` — body `{ "empresaId": "uuid" }`
- `DELETE /api/medicos/{id}/vinculos/{empresaId}`

**Regra de negócio:** não é possível remover o único vínculo de um médico (422).

### TenantFilter — CNPJ deve ser propagado SEM strip de formatação
O claim `cnpj_id` do JWT contém o CNPJ com formatação (`XX.XXX.XXX/XXXX-XX`).
A coluna `cnpj` da tabela `empresas` também armazena o CNPJ formatado.
O RLS compara `cnpj = current_setting('app.current_tenant')` — portanto os valores devem bater.

**NUNCA** fazer `replaceAll("\\D", "")` no CNPJ dentro do `TenantFilter`:
```java
// CORRETO
String cnpj = jwtToken.getToken().getClaimAsString("cnpj_id");
return cnpj != null ? cnpj : "";

// ERRADO — quebra o RLS
return cnpj != null ? cnpj.replaceAll("\\D", "") : "";
```

### MedicoResponse — backward compat com empresaId
O campo `empresaId` (UUID do primeiro vínculo) é mantido para não quebrar clientes existentes.
O campo `empresas` (lista completa) é a forma correta de consumir os vínculos:
```java
UUID primeiraEmpresaId = empresas.isEmpty() ? null : empresas.get(0).empresaId();
```

### Mock de EmpresaRepository em testes do MedicoService
Sempre que um teste usa `@InjectMocks MedicoService`, o `EmpresaRepository` deve estar presente
como `@Mock` — mesmo que o teste não chame métodos de empresa diretamente:
```java
@Mock EmpresaRepository empresaRepo; // obrigatório — usado por toFullResponse()
```
Quando `vinculoRepo.findByIdMedicoId()` retorna lista vazia, o `empresaRepo.findAllById(emptyList)`
é chamado mas retorna lista vazia por padrão do Mockito (sem stub explícito necessário).

---

## Portal do Médico — Padrões e Armadilhas (EPIC-06.1)

### Serviço portal: leitura cross-schema sem JPA/Flyway
O `services/portal/` é um serviço Spring Boot leve (porta 8087 dev / 8187 prod) que agrega dados
de `onboarding.medicos`, `fiscal.notas_fiscais` e `faturamento.producoes` usando **JdbcTemplate**.
Não tem JPA, Hibernate, nem Flyway — não é dono de nenhum schema, apenas lê de outros.

Usar `spring-boot-starter-jdbc` em vez de `spring-boot-starter-data-jpa`:
```xml
<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-jdbc</artifactId></dependency>
```

### Usuário svc_portal — cross-schema read-only
O `svc_portal` precisa de `USAGE` nos schemas e `SELECT` em todas as tabelas.
Para instâncias já existentes (init.sql não recria), executar como superuser:
```sql
CREATE USER svc_portal WITH PASSWORD 'portal_dev';
GRANT USAGE ON SCHEMA onboarding, fiscal, faturamento TO svc_portal;
GRANT SELECT ON ALL TABLES IN SCHEMA onboarding TO svc_portal;
GRANT SELECT ON ALL TABLES IN SCHEMA fiscal TO svc_portal;
GRANT SELECT ON ALL TABLES IN SCHEMA faturamento TO svc_portal;
ALTER DEFAULT PRIVILEGES IN SCHEMA onboarding  GRANT SELECT ON TABLES TO svc_portal;
ALTER DEFAULT PRIVILEGES IN SCHEMA fiscal      GRANT SELECT ON TABLES TO svc_portal;
ALTER DEFAULT PRIVILEGES IN SCHEMA faturamento GRANT SELECT ON TABLES TO svc_portal;
```
`ALTER DEFAULT PRIVILEGES` cobre tabelas criadas no futuro; `GRANT SELECT ON ALL TABLES` cobre as já existentes.

### Identificação do médico via JWT email
O JWT do médico contém `email` mas **não** `medico_db_id` (não mapeado no Keycloak).
O portal resolve o médico via: `SELECT id FROM onboarding.medicos WHERE email = ?`
A coluna `email` é texto plano (não criptografada), lookup por email é seguro e eficiente.

Para o teste funcionar: o usuário `medico@pinsaude.com.br` no Keycloak deve ter um registro
correspondente em `onboarding.medicos` com o mesmo e-mail.

### RLS bypass no portal (sem TenantFilter)
O portal não usa TenantFilter. O médico JWT não tem `cnpj_id`, então `current_setting('app.current_tenant', TRUE)` retorna NULL.
`COALESCE(NULL, '') = ''` → TRUE → bypass do RLS em todos os schemas.
Isolamento de dados garante-se via filtro de aplicação: `WHERE medico_id = ?`.

### @WebMvcTest + @EnableMethodSecurity exige @Import(SecurityConfig.class)
`@WebMvcTest` não aplica o interceptor AOP do `@PreAuthorize` automaticamente.
Sem `@Import(SecurityConfig.class)`, testes que esperam 403 recebem 200 (controller executado sem guard):
```java
@WebMvcTest(PortalMedicoController.class)
@Import(SecurityConfig.class)  // obrigatório para @PreAuthorize funcionar no slice de teste
class PortalMedicoControllerTest { ... }
```

### UUID e OffsetDateTime com JdbcTemplate + PostgreSQL JDBC
- UUID: `rs.getObject("id", UUID.class)` — suportado nativo pelo driver PostgreSQL
- Timestamp: `rs.getTimestamp("created_at").toInstant().atOffset(ZoneOffset.UTC)` — converter Timestamp para OffsetDateTime
- Colunas nullable timestamp: verificar `ts != null` antes de converter

---

## Extrato Financeiro — Lançamentos Virtuais (EPIC-06.4)

### Extrato derivado de NFS-e quando Ledger não existe
Quando o serviço de Ledger (EPIC-08.2) ainda não existe, o extrato financeiro
pode ser gerado como **lançamentos virtuais** a partir das `fiscal.notas_fiscais`:

```
Cada NFS-e EMITIDA gera automaticamente:
  1. CREDITO  NFS_E     — valor_bruto da nota
  2. DEBITO   ISS       — valor_iss       (se > 0)
  3. DEBITO   IR        — valor_ir        (se > 0)
  4. DEBITO   CSLL      — valor_csll      (se > 0)
  5. DEBITO   PIS       — valor_pis       (se > 0)
  6. DEBITO   COFINS    — valor_cofins    (se > 0)
  7. DEBITO   TAXA_PIN  — taxa_pin (15%)
```

O saldo running é calculado do mais antigo para o mais recente, depois a lista
é revertida antes de retornar (mais recentes primeiro = leitura natural de extrato).

```java
// Saldo running acumulado — gerado antes do reverse:
saldo += nota.valorBrutoCentavos();  // crédito
saldo -= nota.valorIss();            // débito por tributo
// ... outros tributos ...
saldo -= nota.taxaPinCentavos();     // taxa Pin
lancamentos.add(new ExtratoLancamentoResponse(..., saldoApos: saldo, ...));
Collections.reverse(lancamentos);   // mais recentes primeiro
```

Quando o Ledger for criado (EPIC-08.2), substituir `getExtrato()` no PortalService
por uma consulta à tabela `ledger.lancamentos` — a interface do endpoint e do frontend
não mudam.

### Export PDF sem dependência externa
Usar `window.open()` + `window.print()` para PDF do extrato. A URL do logo deve
usar `window.location.origin` para funcionar no contexto da nova janela:
```typescript
const logoUrl = `${window.location.origin}/logo-pinsaude.png`
```
O logo em `/public/logo-pinsaude.png` é servido pelo Vite dev server e pelo build
de produção como arquivo estático — a URL absoluta com `origin` funciona em ambos.

### `KpiCard.sub` como ReactNode (padrão DashboardMedicoPage)
O `KpiCard` do DashboardMedicoPage aceita `sub: ReactNode` (não `string`) para
permitir links como "Ver extrato →". Importar `ReactNode` de `react`:
```tsx
import { ReactNode } from 'react'
// ...
sub: ReactNode  // NOT sub: string
```


### Extrato do Portal por Lançamento — substitui os lançamentos virtuais acima
`GET /api/portal/extrato?competencia=YYYY-MM` não deriva mais débitos/créditos das NFS-e. Retorna
um item por **Produção** (participação do médico) e um por **Frequência Médica**, com valor bruto,
Taxa Pin (`participacoes_producao.taxa_pin_pct` → `medicos.taxa_pin_pct` → 15%, HALF_UP), valor
previsto (bruto − taxa) e status:
- **PROVISIONADO**: lançado pelo médico, sem NFS-e `EMITIDA` para a produção.
- **FATURADO**: existe NFS-e `EMITIDA` com `producao_id` da produção (na frequência, o
  `producao_id` gravado pelo Fechamento por Grupo).
- **RECEBIDO** (REC-04): faturado e a produção está conciliada com um crédito do extrato bancário
  (`faturamento.conciliacoes` + `lancamentos_extrato.status_conciliacao = 'CONCILIADO'`). O item traz
  `recebidoEm` (data do depósito) e o resumo traz `totalRecebido`. Consulta tolerante a falha, como a do ledger.
- **PAGO**: faturado e há lançamento `REPASSE` no `ledger.lancamentos_ledger` do médico naquela
  competência. Pago prevalece sobre Recebido (houve repasse ⇒ o tomador pagou). O módulo de repasse (EPIC-09) ainda é stub, então "Pago" só aparece quando houver
  repasse no ledger. A consulta ao ledger é tolerante a falha (sem grant, o extrato segue sem "Pago").

Produções geradas pelo Fechamento por Grupo são excluídas da lista de produção
(`NOT EXISTS frequencias_medicas fm WHERE fm.producao_id = p.id AND fm.medico_id = pp.medico_id`)
para não contar duas vezes: o valor aparece pela frequência. O bruto da frequência replica
`FrequenciaMedicaResponse.from()` (itens + valor mensal Diarista + ocorrência fixa) em SQL.
O portal precisa de `SELECT` em `ledger.lancamentos_ledger`: migration `ledger/V5__grant_select_portal.sql`
(condicional à existência de `svc_portal`) + `GRANT USAGE ON SCHEMA ledger TO svc_portal` no `init.sql`.
---

## Notificações por E-mail — Fila RabbitMQ + Thymeleaf (EPIC-06.6)

### Arquitetura: fire-and-forget via fila email.envio
O envio de e-mail é 100% assíncrono. O serviço que origina o evento publica na fila
`email.envio` (durable, JSON) e retorna imediatamente — nunca aguarda o envio do e-mail:
```java
private void publicar(EmailEnvioMessage msg) {
    try {
        rabbitTemplate.convertAndSend("email.envio", msg);
    } catch (Exception e) {
        log.warn("Falha ao enfileirar — tipo={}: {}", msg.tipo(), e.getMessage());
        // silencioso: não propaga para o caller
    }
}
```
O consumer (`EmailEventConsumer` no onboarding) é assíncrono por natureza (`@RabbitListener`
roda em thread pool separado) — não precisa de `@Async`.

### Cross-service medicoId resolution (sem HTTP)
O fiscal não sabe o email do médico — só tem o UUID. O fiscal publica com `destinatario=null`
e `medicoId=<uuid>`. O onboarding consumer resolve localmente via `MedicoRepository`:
```java
@RabbitListener(queues = EmailRabbitConfig.EMAIL_QUEUE)
public void consumir(EmailEnvioMessage message) {
    EmailEnvioMessage resolved = resolverDestinatario(message);
    emailTemplateService.enviar(resolved);
}
// resolverDestinatario: se destinatario nulo, busca email por medicoId no MedicoRepository
```
Isso evita chamada HTTP cross-service e mantém o onboarding como dono dos dados do médico.

### EmailEnvioMessage — record compartilhado (duplicado por serviço)
```java
public record EmailEnvioMessage(
    String tipo,         // "NOTA_FISCAL_EMITIDA", "CONVITE_CADASTRO", etc.
    String destinatario, // email direto, ou null quando medicoId é usado
    String medicoId,     // UUID como string, null quando destinatario é direto
    String assunto,
    Map<String, Object> dados  // variáveis do template Thymeleaf
) {}
```
Cada serviço tem sua cópia do record (onboarding e fiscal). Sem módulo compartilhado.
A serialização JSON é consistente desde que os campos sejam idênticos.

### Tipos de notificação suportados
| tipo | Origem | Destinatário |
|------|--------|-------------|
| `CONVITE_CADASTRO` | onboarding (ConviteService) | email direto do convite |
| `DOCUMENTO_REPROVADO` | onboarding (NotificacaoService) | email do médico (direto) |
| `MEDICO_ATIVADO` | onboarding (NotificacaoService) | email do médico (direto) |
| `NOTA_FISCAL_EMITIDA` | fiscal (NfseService) | medicoId → resolve no consumer |
| `ALERTA_TETO_FISCAL` | fiscal (EmailNotificacaoProducer) | email direto do gestor |
| `REPASSE_EFETUADO` | repasse (futuro) | email direto do médico |

### Templates Thymeleaf — localização e convenção
Templates em `services/onboarding/src/main/resources/templates/email/<tipo>.html`.
Referenciados no TIPO_TEMPLATE map de `EmailTemplateService`:
```java
"NOTA_FISCAL_EMITIDA" → "email/nota-fiscal-emitida"   // sem .html
```
Design: table-based HTML com inline CSS (máxima compatibilidade de cliente de e-mail).
Paleta Pin Saúde: header `#02A9F7`, verde sucesso `#15803d`, alerta laranja `#b45309`.

### Fila declarada em ambos os serviços — idempotente
Tanto `onboarding/EmailRabbitConfig.java` quanto `fiscal/RabbitConfig.java` declaram
`email.envio` como Queue durable. O RabbitMQ ignora re-declaração com mesmos parâmetros.
Garante que a fila existe independente de qual serviço iniciar primeiro.

### Thymeleaf com SpringTemplateEngine — não processa views web
Adicionar `spring-boot-starter-thymeleaf` em um `@RestController` não afeta endpoints REST.
O Thymeleaf é usado apenas via `SpringTemplateEngine.process(template, ctx)` no `EmailTemplateService`.
NÃO remover nem adicionar `spring.thymeleaf.check-template: false` — templates existem e devem ser verificados.

### Nota: multi-médico sem e-mail individual
Produções com múltiplos médicos (`medicoId = null` na `NotaFiscal`) não disparam e-mail.
```java
public void notificarNotaEmitida(NotaFiscal nota) {
    if (nota.getMedicoId() == null) return; // multi-médico: sem e-mail individual
    ...
}
```

---

## API Upload de Extrato Bancário — Padrões (EPIC-07.2)

### Parsers sem dependência externa (OFX4J descartado)
Os parsers CSV e OFX foram implementados sem biblioteca externa (OFX4J descartado por risco de SSL corporativo).
O `OfxParser` detecta OFX 1.x SGML vs OFX 2.x XML e usa `javax.xml.parsers.DocumentBuilderFactory` para XML.
Para SGML, converte inline com regex para transformar `<TAG>valor\n` em `<TAG>valor</TAG>` antes de parsear.

### Interface `ExtratoBancarioParser` — seleção por banco + nome de arquivo
```java
boolean suporta(BancoEnum banco, String nomeArquivo);
```
`ExtratoService` injeta `List<ExtratoBancarioParser>` (todos os @Component) e usa `findFirst` filtrando por `suporta`.
Para `BancoEnum.OUTRO`, os parsers usam o nome do arquivo como fallback (ex: `nomeArquivo.contains("inter")`).
`OfxParser` suporta qualquer banco desde que o arquivo termine em `.ofx` ou `.qfx`.

### Detecção de duplicatas — escopo tenant
O check de duplicata usa `(nomeArquivo, periodoInicio, periodoFim, cnpjIdTenant)` — nunca cross-tenant.
Retorna HTTP 409 imediatamente sem processar o arquivo.

### Deduplicação interna de lançamentos — `identificadorExterno`
Para OFX: usa o campo `FITID` (único por transação bancária).
Para CSV: gera sintético `<BANCO>-<data>-<idx>-<valor>` — idempotente para reimportação do mesmo arquivo.
O check `existsByExtratoIdAndIdentificadorExterno` previne duplicatas no mesmo extrato.

### Ciclo de vida do extrato durante importação
1. Salva `ExtratoBancario` com `statusImportacao = PROCESSANDO`
2. Parseia o arquivo — em caso de erro: atualiza para `ERRO`, lança 400
3. Salva lançamentos com `statusConciliacao = PENDENTE`
4. Atualiza extrato para `OK` com `totalLancamentos = salvos`
5. Publica `MatchingMessage(extratoId, cnpjTenant)` na fila `conciliacao.matching`

### RabbitMQ — fila `conciliacao.matching`
Declarada em `RabbitConciliacaoConfig` como queue durable. Formato JSON via `Jackson2JsonMessageConverter`.
O producer captura exceções silenciosamente — falha de RabbitMQ não impede a resposta HTTP da importação.

### Encoding CSV — BOM e ISO-8859-1
Arquivos CSV de bancos brasileiros podem ter BOM UTF-8 (`EF BB BF`) ou encoding ISO-8859-1.
Ambos os parsers removem o BOM e detectam ISO-8859-1 procurando o character replacement `�` no resultado UTF-8.

### V14 migration — coluna `banco` adicionada pós-V13
A coluna `banco VARCHAR(20)` foi esquecida na V13 inicial e adicionada na V14.
Padrão documentado: ao esquecer coluna em uma migration já aplicada, criar nova migration (`ALTER TABLE ADD COLUMN`).
**Nunca editar** uma migration já aplicada — o checksum do Flyway mudaria e causaria falha de validação.

---

## Conciliação Bancária — Padrões e Armadilhas (EPIC-07.1)

### "Recebido" = produção conciliada — `conciliacoes.nota_id` é o ID da PRODUÇÃO (REC-04)
Apesar do nome e do comentário da V13 ("FK lógica para fiscal.notas_fiscais"), `conciliacoes.nota_id`
guarda **`faturamento.producoes.id`** (`MatchingService` e `ExtratoService.conciliarManual` gravam o ID
da produção). Para saber se uma nota foi recebida: `JOIN fiscal.notas_fiscais n ON n.producao_id = c.nota_id`.
Enquanto a produção não tiver status próprio de recebimento (REC-02), a fonte de verdade de
"Recebido" é: existe `conciliacoes` para a produção **e** o lançamento está `CONCILIADO`. Usado em:
- Portal (`PortalService.producoesRecebidas`) → status RECEBIDO no extrato do médico;
- `PosicaoCaixaService` → `aRepassar` + `recebidasAguardandoRepasse`;
- `GET /api/conciliacao/recebimentos` → badge "Recebida" na tela de Notas (o fiscal não lê o
  schema faturamento; o front cruza `producaoId`). Liberado também para `perm_notas`/`perm_caixa`.

**A repassar** = por participação, `valor_bruto − ROUND(valor_bruto × taxa_pin_pct)` (mesma regra do
extrato do portal), somado nas produções recebidas. Produção legada sem participações cai no bruto da
produção com 15%. Não confundir com o crédito recebido no banco, que vem líquido das retenções (6,15%).
Enquanto o repasse (EPIC-09) não existir, toda recebida está "aguardando repasse"; quando existir,
excluir as já repassadas nessa query.

### Mockito `contains("producoes p")` casa com qualquer alias que comece com `p`
`PosicaoCaixaServiceTest` stuba `jdbc.query(contains("producoes p"), …)`. Uma query nova com
`producoes prod` ou `producoes pr` também casa e recebe a lista errada (ClassCastException no record).
Use alias que não comece com `p` (ex.: `producoes rp`) e stube a query nova por um trecho único dela.

### `SecurityIntegrationTest` do faturamento falha fora do ambiente completo
`actuatorHealth_semToken_retorna200` e `tokenValido_cnpjIdPresente` recebem 503 quando não há
RabbitMQ (health DOWN). Falha também na `main`; não é regressão de quem rodou `mvn test` sem a infra.

### Schema em `faturamento` service — não em serviço separado
As tabelas de conciliação ficam no schema `faturamento` (migration V13), pois a conciliação
associa lançamentos bancários às `fiscal.notas_fiscais` do serviço fiscal. Manter no faturamento
evita dependência cross-service e simplifica queries de matching.

### Hierarquia de isolamento multi-tenancy
```
extratos_bancarios      → cnpj_id_tenant (coluna direta)
lancamentos_extrato     → subquery em extratos_bancarios por cnpj_id_tenant
conciliacoes            → subquery dupla: lancamentos_extrato → extratos_bancarios → cnpj_id_tenant
```
Padrão já estabelecido para tabelas filhas sem coluna de tenant direta (ver EPIC-03.2).

### `nota_id` em `conciliacoes` — FK lógica cross-service
A coluna `nota_id` referencia `fiscal.notas_fiscais(id)` mas **não tem FK explícita** no banco.
Motivo: FK cross-schema com schemas de serviços diferentes quebra independência de deploy.
O serviço de conciliação valida existência da nota via chamada HTTP antes de gravar.

### `score_match` e `score_confianca` — convenção 0-100
- `0` = nenhum candidato encontrado / conciliação manual sem score calculado
- `100` = match perfeito (valor, data e CNPJ idênticos)
- `score_match` fica em `lancamentos_extrato` (calculado durante matching automático)
- `score_confianca` fica em `conciliacoes` (herdado do `score_match` no momento da conciliação)
- Ambos têm `CHECK (BETWEEN 0 AND 100)` no banco

### `identificador_externo` em `lancamentos_extrato` — idempotência de reimportação
Código único do banco (ex: número do documento OFX). Índice parcial `WHERE identificador_externo IS NOT NULL`.
O serviço de upload deve verificar duplicata antes de inserir para evitar reimportação do mesmo arquivo.

### `status_importacao` no extrato — ciclo de vida
`PROCESSANDO` → `OK` (todos os lançamentos parseados) ou `ERRO` (falha no parse).
`total_lancamentos` é atualizado pelo serviço após processar todo o arquivo.

### RLS `WITH CHECK (true)` em todas as tabelas filhas
Seguindo o padrão estabelecido em EPIC-03.2: `WITH CHECK (true)` em todas as políticas para
permitir INSERT sem restrição de tenant, mantendo `USING` apenas para SELECT/UPDATE.

---

## Motor de Matching Automático — Padrões (EPIC-07.3)

### Matching contra `faturamento.producoes` (não contra `fiscal.notas_fiscais`)
O motor de matching correlaciona lançamentos bancários com **produções confirmadas/emitidas**
(`faturamento.producoes`), não diretamente com notas fiscais.
Motivo: `notas_fiscais` está no schema `fiscal` (serviço diferente); `svc_faturamento` só tem acesso
ao schema `faturamento`. A `producao.id` é armazenada em `conciliacoes.nota_id` (FK lógica, sem constraint explícita).

### Algoritmo de scoring — pontuação aditiva (max 100)
Três dimensões avaliadas por par (lançamento, produção):

| Dimensão | Pontuação | Condição |
|---|---|---|
| Valor exato | +40 | `|lancamento.valor - producao.valorBruto| == 0` |
| Valor tolerância ±1% | +20 | diferença percentual ≤ 1% |
| Valor fora de 1% | 0 (skip) | par descartado — não entra no max |
| CNPJ do tomador na descrição | +40 | dígitos CNPJ presentes nos dígitos da descrição |
| Nome/razão social na descrição | +20 | descrição contém nome em uppercase (exclusivo com CNPJ) |
| Data dentro de 7 dias | +20 | `|dataLancamento - firstDayCompetencia| ≤ 7 dias` |
| Data dentro de 30 dias | +10 | `|dataLancamento - firstDayCompetencia| ≤ 30 dias` |

Score ≥ 90 → auto-conciliação (`CONCILIADO` + cria `conciliacoes` com `AUTOMATICO`)
Score 50-89 → sugestão (`scoreMatch` atualizado, status continua `PENDENTE`)
Score < 50 → sem ação

### Pré-descriptografia para evitar N×M chamadas
O `MatchingService` descriptografa o CNPJ de **todos os candidatos uma vez**, antes do loop de scoring:
```java
Map<UUID, String> cnpjDigitosMap = pré_decriptografar(candidatas);
// Reduz chamadas CryptoService de N×M para M (número de produções candidatas)
```

### Tenant vazio (gestão) — guard no início do método
```java
if (cnpjTenant == null || cnpjTenant.isBlank()) return; // gestão sem CNPJ = sem matching
```
Evita busca de produções com `cnpjIdTenant = ''` (não existem no schema).

### Idempotência do consumer
Antes de criar cada conciliação, verifica `conciliacaoRepo.existsByLancamentoExtratoId(id)`.
O constraint `UNIQUE (lancamento_extrato_id)` na tabela garante unicidade no nível de banco.
Se o consumer reprocessar a mesma mensagem (retry RabbitMQ), lançamentos já CONCILIADOS são pulados.

### Um candidato por lançamento — remoção da pool
Após auto-conciliar um par, a produção é removida da lista `candidatas` para não ser associada
a um segundo lançamento no mesmo batch. Garantia de 1:1 por execução (sem duplicata intra-batch).

### `calcularScore` é `public` — testabilidade direta
O método `calcularScore(LancamentoExtrato, Producao, String cnpjDigitosPlain)` é `public` para
permitir testes unitários diretos da função de pontuação sem mock de repositórios.
O terceiro argumento é o CNPJ já descriptografado em dígitos — `null` quando o tomador não tem CNPJ.

### Consumer propaga exceção para DLQ
`MatchingAutomaticoJob.consumir` relança exceções do `MatchingService`. Com a config padrão do
RabbitMQ listener (`max-attempts: 3`, `default-requeue-rejected: false`), após 3 falhas a mensagem
vai para a DLQ sem loop infinito.

---

## Tela de Upload de Extrato Bancário — Padrões (EPIC-07.4)

### Gateway: rota `/api/conciliacao/**` em faturamento service
O `ConciliacaoController` vive no `faturamento` service (porta 8082). A rota no gateway
usa o prefixo `/api/conciliacao/**` → `http://localhost:8082`. Sem essa rota, todas as
chamadas da tela retornam 404 mesmo com o backend respondendo corretamente.

### Parsers client-side — somente para preview, não substituem o backend
O frontend implementa parsers em TypeScript (Inter CSV, BTG CSV, OFX SGML/XML) para exibir
prévia dos 10 primeiros lançamentos antes do upload. O parsing real e o armazenamento são
feitos pelo backend. Diferenças de interpretação entre os parsers client-side e backend são
aceitáveis — apenas o preview é afetado.

**Convenções dos parsers client-side:**
- Remover BOM UTF-8 (`text.charCodeAt(0) === 0xFEFF ? text.slice(1) : text`)
- Ler com `FileReader.readAsText(file, 'ISO-8859-1')` para compatibilidade com arquivos pt-BR
- Inter CSV: separador `;`, tipo "Entrada"/"Saída", valor `"1.500,00"` (remover pontos, substituir vírgula)
- BTG CSV: separador `,` com aspas, valor `1500.00` ou `-500.00` (sinal indica tipo)
- OFX: detectar XML vs SGML pelo presença de `<STMTTRN>...</STMTTRN>` com fechamento

### `DragEvent<HTMLDivElement>` — import nomeado de 'react'
Para tipar handlers de drag-and-drop sem `React.DragEvent` (que exige `import React`):
```tsx
import type { DragEvent, ElementType } from 'react'
// ...
const handleDrop = useCallback((e: DragEvent<HTMLDivElement>) => { ... }, [dep])
```

### Barra de progresso simulada sem polling
Para uploads sem server-sent events, simular progresso com `setInterval`:
```tsx
progressTimerRef.current = setInterval(() => {
  pct = Math.min(pct + 7, 82)   // nunca passa de 82% antes da resposta
  setProgresso(pct)
}, 350)
// Ao receber resposta: clearInterval → setProgresso(95) → setTimeout → setProgresso(100)
```
O timer é limpo no `clearInterval` do `try/catch` e também no cleanup do `useEffect` com `[]`.

### Detecção de duplicata no frontend — compara banco + periodoInicio + periodoFim
O alerta de possível duplicata é exibido quando o extrato já importado tem o mesmo
`banco`, `periodoInicio` e `periodoFim` detectados pelo parser client-side:
```tsx
const dup = extratos.find(e =>
  e.banco === bancoSel &&
  e.periodoInicio === pv.periodoInicio &&   // "YYYY-MM-DD"
  e.periodoFim === pv.periodoFim,
)
if (dup) setAlerta('Atenção: já existe um extrato importado...')
```
O backend ainda realiza a verificação formal e retorna 409 se detectar duplicata real.

### `ExtratoResponse.periodoInicio` / `periodoFim` — LocalDate serializado como "YYYY-MM-DD"
Spring Boot + jackson-datatype-jsr310 auto-configurado serializa `LocalDate` como string ISO
`"YYYY-MM-DD"` (não como array `[year, month, day]`). Tipos TypeScript: `periodoInicio: string`.

---

## Tela de Conciliação Assistida — Padrões (EPIC-07.5)

### Arquitetura da página — lista + painel lateral
A `ConciliacaoAssistidaPage` segue o mesmo padrão de layout do EPIC-05.6 (duas colunas com scroll independente):
```tsx
{/* Container body — overflow-hidden no pai */}
<div className="flex-1 overflow-hidden flex">
  {/* Lista de lançamentos — scroll próprio */}
  <div className="flex-1 overflow-auto">...</div>
  {/* Painel lateral — largura fixa, só aparece quando lançamento selecionado */}
  {selecionado && (
    <div className="w-80 xl:w-96 bg-white border-l ... flex flex-col h-full shrink-0">
      <DetalhePanel ... />
    </div>
  )}
</div>
```

### Candidatos — lazy load por lançamento com cache local
Candidatos de match são carregados apenas quando o usuário clica em um lançamento PENDENTE.
O estado `candidatesMap: Record<string, CandidatoMatchResponse[] | null>` guarda por `lancamentoId`.
`undefined` = ainda não carregado; `[]` = carregado e vazio; lista = carregado com candidatos.
O loading spinner usa `candidatesMap[id] === undefined` para detectar "ainda não tentou".

### Conciliação manual — modal com busca client-side
O modal "Buscar produção manualmente" carrega todas as producoes na primeira abertura (lazy, cached em `useState`).
Filtro via `.includes(ql)` nos campos `tomadorNome`, `competencia`, `formatBRL(valorBruto)`.
A seleção chama `conciliarLancamento(lancId, prodId, 'Conciliação manual')`.

### `recarregarLancamentos` — atualiza lista e painel sem perder seleção
Após qualquer mutação (conciliar, ignorar, desfazer), recarrega `listarLancamentos(extratoId)`
e atualiza `selecionado` para o item atual (preservando o painel aberto):
```typescript
const atualizado = data.find((l) => l.id === selecionado.id)
setSelecionado(atualizado ?? null)
```

### Desfazer lançamento IGNORADO — usa `desfazerConciliacao`
O endpoint `DELETE /api/conciliacao/lancamentos/{id}/conciliacao` (originalmente para desfazer conciliação)
é reutilizado para reativar lançamentos ignorados — o service faz um check mais permissivo para IGNORADO:
- Para CONCILIADO: remove a `Conciliacao` do banco + volta para PENDENTE
- Para IGNORADO: não tem `Conciliacao` no banco, apenas volta o status para PENDENTE

**Atenção:** ao implementar o service, usar `@Transactional` e verificar status antes de deletar.

### `ExtratoService` — injeção de `ConciliacaoRepository` + `ProducaoRepository`
O construtor do `ExtratoService` ganhou dois novos parâmetros. Em testes que usam
`@InjectMocks ExtratoService`, adicionar os respectivos `@Mock`:
```java
@Mock ConciliacaoRepository conciliacaoRepo;
@Mock ProducaoRepository producaoRepo;
```

### `MatchingService.getSugestoes` — usa `ExtratoBancarioRepository`
Para resolver o tenant do lançamento, `getSugestoes(lancamentoId)` agora injeta
`ExtratoBancarioRepository` e faz lookup `lancamento.extratoId → extrato.cnpjIdTenant`.
Em testes do `MatchingService`, adicionar `@Mock ExtratoBancarioRepository extratoRepo`.

### `LancamentoExtratoResponse` — campo `ConciliacaoResumo` nullable
O campo `conciliacao: ConciliacaoResumo | null` foi adicionado ao record.
O factory `from(LancamentoExtrato l)` (sem conciliacao) delega para `from(l, null, null, 0L, null)`.
O `listarLancamentos` no service faz dois batch loads (conciliações + producoes) para preencher o campo.

### `ConciliacaoRepository` — métodos adicionais necessários para EPIC-07.5
```java
Optional<Conciliacao> findByLancamentoExtratoId(UUID lancamentoExtratoId);
List<Conciliacao> findByLancamentoExtratoIdIn(List<UUID> lancamentoIds);

@Transactional
void deleteByLancamentoExtratoId(UUID lancamentoExtratoId);
```

### Sidebar — dois itens de conciliação
```
Upload Extrato  → /conciliacao/upload     (ícone Upload)
Conciliação     → /conciliacao/assistida  (ícone ArrowLeftRight)
```
A rota `/conciliacao` também aponta para `ConciliacaoAssistidaPage` (redirect implícito por ordem de rota).

---

## Outbox Pattern — Race Condition com RabbitMQ (EPIC-07.6 / fiscal NfseService)

### Sintoma
Consumer recebe mensagem e lança `IllegalArgumentException: Nota não encontrada: <uuid>`.
A nota existe no banco, mas o consumer a busca antes da transação do producer ter commitado.

### Causa
Publicar mensagem RabbitMQ dentro de um método `@Transactional` antes do commit:
```java
@Transactional
public void emitir(Request req) {
    var nota = notaRepo.save(buildNota(req));
    producer.enviar(new NfseEmissaoMessage(nota.getId())); // ERRADO — tx ainda aberta
}
```
O consumer (em outra thread/processo) recebe a mensagem e faz `notaRepo.findById(id)` — mas a
transação ainda não foi commitada, então o SELECT retorna vazio.

### Solução — `TransactionSynchronizationManager.afterCommit()`
```java
@Transactional
public void emitir(Request req) {
    var nota = notaRepo.save(buildNota(req));
    final UUID notaId = nota.getId();
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() {
            producer.enviar(new NfseEmissaoMessage(notaId));
        }
    });
}
```
O `afterCommit()` só executa após o commit bem-sucedido da transação. Se a transação fizer rollback,
a mensagem não é publicada. Imports: `org.springframework.transaction.support.TransactionSynchronization`
e `TransactionSynchronizationManager`.

### Também se aplica a
Qualquer método `@Transactional` que publica eventos (RabbitMQ, Kafka, webhooks) baseados em
entidades recém-salvas. Padrão obrigatório no NfseService: `emitir()`, `aprovar()`, `reprocessarNota()`.

---

## Posição de Caixa — Padrões (EPIC-07.6)

### `PosicaoCaixaService` — queries analíticas com JdbcTemplate
Para queries de agregação cross-table sem JPA complexo, usar `JdbcTemplate` diretamente:
```java
@Service
public class PosicaoCaixaService {
    private final JdbcTemplate jdbc;
    // ...
    private long calcularAReceber() {
        return jdbc.queryForObject("""
            SELECT COALESCE(SUM(p.valor_bruto), 0)
            FROM faturamento.producoes p
            WHERE p.status = 'EMITIDA'
              AND NOT EXISTS (
                  SELECT 1 FROM faturamento.conciliacoes c WHERE c.nota_id = p.id
              )
            """, Long.class);
    }
}
```

### `nota_id` em `conciliacoes` armazena `producoes.id`
A coluna `faturamento.conciliacoes.nota_id` referencia `faturamento.producoes(id)`, NÃO `fiscal.notas_fiscais(id)`.
O nome é historicamente confuso — FK lógica sem constraint explícita (cross-service).

### Gráfico de barras CSS sem biblioteca
Implementar gráfico de barras como `flex divs` com altura percentual. Tooltip via `group-hover:opacity-100`:
```tsx
<div className="flex items-end gap-1.5 h-40 px-1">
  {data.map((d) => {
    const pct = Math.max((d.valor / max) * 100, 2)
    return (
      <div key={d.semanaKey} className="flex-1 flex flex-col items-center gap-1 group relative">
        {/* Tooltip */}
        <div className="absolute bottom-full mb-2 ... opacity-0 group-hover:opacity-100">
          {formatBRL(d.valor)}
        </div>
        {/* Barra */}
        <div className="w-full flex-1 flex items-end">
          <div className="w-full bg-primary rounded-t" style={{ height: `${pct}%` }} />
        </div>
        <span className="text-[9px] text-ds-light">{d.semanaLabel}</span>
      </div>
    )
  })}
</div>
```
`Math.max(pct, 2)` garante que barras com valor muito pequeno ainda apareçam visivelmente.

### Gráfico semanal — `DATE_TRUNC('week', ...)` retorna segunda-feira (ISO)
PostgreSQL `DATE_TRUNC('week', data)` usa semana ISO (segunda = início).
Usar `TO_CHAR(DATE_TRUNC('week', data), 'IYYY-"W"IW')` como key e `'DD/MM'` como label.

### `repassadoNoMes = 0L` até EPIC-09
EPIC-09 (repasses) não implementado. Hardcoded: `long repassado = 0L; // EPIC-09 pendente`.
Quando EPIC-09 for implementado, substituir por query em `repasse.repasses WHERE status = 'LIQUIDADO'
AND date_trunc('month', data_liquidacao) = date_trunc('month', CURRENT_DATE)`.

### Destaque de dias em aberto — convensão de cores
```typescript
function diasEmAbertoClass(dias: number): string {
  if (dias > 30) return 'text-red-600 font-bold'    // alerta crítico
  if (dias > 15) return 'text-yellow-600 font-semibold' // atenção
  return 'text-ds-mid'                               // normal
}
// Em >30 dias: adicionar AlertTriangle size={12} inline
```

### Mock NFS-e — `@ConditionalOnProperty` + `@Primary`
Para testar o fluxo completo sem integrador real:
```java
@Primary
@Component
@ConditionalOnProperty(name = "nfse.mock.enabled", havingValue = "true")
public class MockEmissaoNfseAdapter implements EmissaoNfsePort {
    @Override
    public ResultadoEmissao emitir(DadosEmissaoNfse dados) {
        return ResultadoEmissao.sucesso("MOCK-" + System.currentTimeMillis(), "PROTOCOLO-MOCK");
    }
}
```
Ativar em `application.yml` com `nfse.mock.enabled: true`. `@Primary` garante que sobrepõe o adapter real.

---

## Ledger — Schema de Partidas Dobradas (EPIC-08.1)

O serviço `services/ledger/` (porta 8083) mantém o livro-razão financeiro com **partidas
dobradas** (double-entry). Três tabelas no schema `ledger`: `contas_ledger` (plano de contas,
catálogo compartilhado sem RLS), `lancamentos_ledger` (cabeçalho imutável, RLS por tenant) e
`partidas_ledger` (débitos/créditos, RLS via subquery no lançamento pai).

### Constraint de equilíbrio — CONSTRAINT TRIGGER DEFERRABLE INITIALLY DEFERRED
A validação `SUM(DEBITO) = SUM(CREDITO)` **não pode** ser um trigger `AFTER INSERT` normal:
ele dispararia após a primeira partida (quando débito≠crédito ainda) e bloquearia a construção
do lançamento. A solução é uma **constraint trigger diferida**, validada apenas no `COMMIT`:
```sql
CREATE CONSTRAINT TRIGGER trg_equilibrio_partidas
    AFTER INSERT OR UPDATE OR DELETE ON ledger.partidas_ledger
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger.fn_verifica_equilibrio();
```
**Consequência para o app:** o lançamento e TODAS as suas partidas devem ser inseridos na
**mesma transação**. Inserir partidas em transações separadas (autocommit) falha na primeira,
pois cada COMMIT valida o equilíbrio. A função usa `SUM(...) FILTER (WHERE tipo='DEBITO')`.

### Imutabilidade — trigger BEFORE UPDATE OR DELETE (append-only)
`lancamentos_ledger` e `partidas_ledger` são append-only. Um trigger `BEFORE UPDATE OR DELETE`
levanta exceção (`ERRCODE = 'restrict_violation'`). Correções são feitas via novo lançamento de
`AJUSTE`, nunca alterando o histórico.

**Armadilha de limpeza:** como o `DELETE` é bloqueado pelo trigger, para limpar dados de teste
no dev use `TRUNCATE ledger.partidas_ledger, ledger.lancamentos_ledger;` — o `TRUNCATE` dispara
apenas triggers `BEFORE TRUNCATE` (que não existem aqui), **não** o `BEFORE DELETE`. `TRUNCATE`
também ignora RLS. `DELETE` normal jamais funcionará nessas tabelas.

### Idempotência — correlation_id NOT NULL UNIQUE
Cada lançamento tem `correlation_id VARCHAR(120) NOT NULL UNIQUE` (ex.: `"NOTA:<uuid-nfse>"`).
Reprocessar o mesmo evento (retry de fila, replay) viola a constraint única e não duplica.
Escolhido `NOT NULL UNIQUE` (não índice parcial) para garantir idempotência em 100% dos lançamentos.

### gen_random_uuid() é nativo no PostgreSQL 13+
O ledger **não** precisa de `CREATE EXTENSION pgcrypto`/`uuid-ossp` (diferente do faturamento/
onboarding, que usam pgcrypto para criptografia). `gen_random_uuid()` é função core do PG 13+.
Por isso `svc_ledger` **não** recebe `GRANT CREATE ON DATABASE` no `init.sql` — não cria extensões.

### flyway-maven-plugin no ledger
Adicionado ao `pom.xml` do `services/ledger/` com `svc_ledger / ledger_dev / porta 5433`.
Rodar sempre `mvn process-resources -pl :pinsaude-ledger` antes de `mvn-flyway.js` para copiar os
SQLs para `target/classes/` (o plugin lê de `classpath:db/migration`).

### Valores em centavos e enums no schema
`valor_centavos BIGINT CHECK (> 0)` — o sinal contábil vem do enum `tipo_partida_enum`
(DEBITO/CREDITO), nunca do sinal do número. Enums: `tipo_conta_enum`
(ATIVO/PASSIVO/RECEITA/DESPESA/INTERMEDIARIO), `tipo_origem_enum`
(NOTA/CONCILIACAO/REPASSE/AJUSTE), `tipo_partida_enum` (DEBITO/CREDITO).

**Nota (EPIC-08.2):** os enums nativos foram convertidos para VARCHAR+CHECK na `V2` — ver abaixo.

---

## Ledger — API REST e Consultas (EPIC-08.2)

Endpoints em `services/ledger/` (porta 8083): `GET /api/ledger/lancamentos` (paginado, filtros
médico/tipo_origem/datas), `GET /api/ledger/lancamentos/{id}` (detalhe com partidas),
`GET /api/ledger/saldo/{medicoId}`, `GET /api/ledger/extrato/{medicoId}` e
`POST /api/ledger/lancamentos` (criação — só service token).

### Enums nativos PG → VARCHAR+CHECK quando a API filtra por eles (V2)
A `V1` criou enums nativos (`tipo_origem_enum` etc.). A API filtra lançamentos por `tipo_origem`
e o Hibernate 6 envia enums como `character varying` no WHERE → `operator does not exist: enum = varchar`.
A `V2__convert_enums_to_varchar.sql` converte as 3 colunas para `VARCHAR(n) + CHECK` e dá `DROP TYPE`
nos enums. Mesmo precedente do fiscal (`V6`). As triggers comparam com literais (`tipo = 'DEBITO'`),
que continuam válidos com varchar — nenhuma trigger muda. Com colunas varchar, a camada JPA fica
limpa: `@Enumerated(EnumType.STRING)` sem `@ColumnTransformer`, filtros JPQL diretos e `Pageable+Sort`
por propriedade da entidade (sem native query com CAST).

### Ordem de `@Valid` (400) vs `@PreAuthorize` (403) em POST
Na resolução do `@RequestBody`, o `@Valid` dispara `MethodArgumentNotValidException` (400) **antes**
do interceptor de método `@PreAuthorize` (403). Logo, um POST com corpo inválido de um usuário sem
permissão retorna **400, não 403**. Para testar autorização de POST, envie um **corpo válido** — aí o
único gate é o `@PreAuthorize`.

### Service token — POST interno protegido por `ROLE_service`
`POST /api/ledger/lancamentos` exige `hasRole('service')`; leituras exigem `financeiro/gestao/contabil`.
Tokens de usuário final (medico/operacao/financeiro/gestao) **não** têm `ROLE_service` → 403.
O realm role `service` foi declarado em `realm-export.json` (para service accounts / client credentials).

### Saldo/extrato do médico = posição da conta de repasse (2.1.02), não a soma global
Num ledger de partidas dobradas todo lançamento é balanceado, então
`SUM(créditos) − SUM(débitos)` sobre **todas** as partidas do médico é sempre 0 (inútil). O saldo do
médico é a **posição da conta "Repasses a Médicos a Pagar" (2.1.02)**: quanto a Pin ainda deve a ele.
`SaldoCalculator.CONTA_REPASSE_MEDICO = "2.1.02"`. O extrato acumula o saldo running a partir do
efeito líquido de cada lançamento nessa conta, em ordem cronológica (`data_lancamento`, `created_at`).
O extrato bruto usa constructor expression JPQL com `SUM(CASE WHEN tipo=:credito ...)` + `GROUP BY`.

### Centavos internamente, R$ nas respostas
Armazenamento e cálculo em centavos (long/BIGINT). As respostas convertem para reais com 2 casas:
`Money.reais(centavos) = BigDecimal.valueOf(centavos, 2)`. Requests de criação recebem `valorCentavos`.

### Cache de saldo por médico
`SaldoCalculator.saldoCentavos` é `@Cacheable("ledgerSaldo", key=medicoId)`; `LancamentoService.criar`
chama `invalidarSaldo(medicoId)` (`@CacheEvict`) após persistir. `@EnableCaching` no `LedgerApplication`
(ConcurrentMapCacheManager default). A evicção cross-bean funciona pois service → calculator são beans distintos (proxy AOP).

### Idempotência e equilíbrio na criação
`criar()` valida o equilíbrio em Java (`SUM(débitos)=SUM(créditos)` e total>0) → **422** antes de tocar
o banco (a constraint diferida do banco é backstop). Idempotência: se `correlation_id` já existe,
retorna o lançamento existente sem duplicar.

### Multi-tenancy replicado do faturamento
O ledger ganhou `TenantContext/TenantFilter/TenantAwareDataSource/TenantDataSourcePostProcessor`
(idênticos ao faturamento) + `TenantFilter` registrado no `SecurityConfig` via `addFilterAfter(...,
BearerTokenAuthenticationFilter.class)`. Nos testes Testcontainers, o usuário `test` (superuser)
bypassa FORCE RLS, então os dados ficam visíveis independentemente do tenant propagado.

---

## Ledger — Lançamentos via Eventos RabbitMQ (EPIC-08.3)

O ledger consome 4 filas e gera lançamentos automáticos, reusando `LancamentoService.criar`
(equilíbrio validado + idempotência por `correlation_id`):
`ledger.nota.emitida`, `ledger.recebimento.conciliado`, `ledger.repasse.efetuado`, `ledger.ajuste.manual`.

### Mapeamento evento → partidas (sempre balanceado)
- **NotaEmitida** → DR "Honorários a Receber" (bruto) · CR "Repasses a Médicos a Pagar" (85% do médico)
  · CR "Receita de Honorários" (margem da Pin = bruto − líquido − retenções) · CR uma retenção por imposto.
  Credita 2.1.02 → o saldo do médico (EPIC-08.2) reflete o que a Pin passa a dever.
- **RecebimentoConciliado** → DR "Caixa e Bancos" · CR "Honorários a Receber" (baixa do recebível).
- **RepasseEfetuado** → DR "Repasses a Médicos a Pagar" · CR "Caixa e Bancos" (reduz o saldo do médico).
- **AjusteManual** → exige **autorização dupla** (dois aprovadores distintos e não nulos); partidas
  informadas no evento. Sem a dupla autorização, o consumer lança exceção → DLQ.

A conta `1.1.02 Caixa e Bancos` foi adicionada na `V3` (necessária para recebimento/repasse).

### Idempotência — correlation_id determinístico
Cada evento vira um lançamento com `correlation_id` fixo: `"NOTA:<id>"`, `"CONCILIACAO:<id>"`,
`"REPASSE:<id>"`, `"AJUSTE:<id>"`. Reprocessar o mesmo evento não duplica (índice único +
`LancamentoService.criar` devolve o existente). É o "outbox / idempotent consumer": o `@Transactional`
no listener liga a persistência ao processamento da mensagem; uma redelivery pós-commit é neutralizada
pela idempotência.

### DLQ com retry aplicado a factory customizado
Filas principais têm `x-dead-letter-exchange` → `ledger.dlx` → `ledger.dlq` (uma DLQ única, routing key =
nome da fila). O retry (`max-attempts=3`, `default-requeue-rejected=false`) vem do `application.yml`. Como
há um `SimpleRabbitListenerContainerFactory` **customizado** (para o converter JSON), é preciso aplicar o
yml a ele com `SimpleRabbitListenerContainerFactoryConfigurer.configure(factory, cf)` — senão o retry/DLQ
não são aplicados. Após 3 tentativas, a mensagem é rejeitada e roteada à DLQ.

### Jackson converter com TypePrecedence.INFERRED (eventos cross-service)
Produtores em OUTROS serviços (fiscal, faturamento, repasse) publicam com o header `__TypeId__` da
classe DELES. Para o ledger desserializar no contrato local, o `Jackson2JsonMessageConverter` usa
`DefaultJackson2JavaTypeMapper` com `TypePrecedence.INFERRED` (usa o tipo do parâmetro do
`@RabbitListener`, ignorando o header) + `setTrustedPackages("*")`.

### Consumers rodam fora do request HTTP → sem TenantFilter
Threads do listener não passam pelo `TenantFilter` (servlet filter). `TenantContext` fica nulo →
`app.current_tenant` vazio → RLS bypass. O `cnpj_id_tenant` do lançamento vem do **payload do evento**,
não do JWT. Padrão idêntico ao portal.

### Testcontainers RabbitMQ + PostgreSQL
`LedgerEventIntegrationTest` sobe `PostgreSQLContainer` + `RabbitMQContainer` (ambos `@ServiceConnection`).
Publica eventos com `RabbitTemplate.convertAndSend`, aguarda o processamento assíncrono por polling e
valida os lançamentos. Para a DLQ, o profile de teste reduz `retry.initial-interval` (100ms, multiplier
1.0) e consome de `ledger.dlq` com `rabbitTemplate.receive(DLQ, timeout)`.

---

## Ledger — Tela de Extrato + Ajuste com Dupla Aprovação (EPIC-08.4)

Tela `/financeiro/ledger` (`LedgerExtratoPage`, perfis financeiro/gestao/contabil): extrato
contábil por médico (débito/crédito/saldo running), links de origem, ajuste manual com dupla
aprovação e export CSV/PDF.

### Ajuste manual com dupla aprovação (backend)
Tabela `ledger.ajustes_manuais` (V4) é **mutável** (workflow) — diferente das tabelas do razão,
que são append-only. Fluxo: o solicitante cria um ajuste `PENDENTE`; um **segundo usuário, com id
E perfil diferentes**, aprova — só então o lançamento imutável é gerado (via `LancamentoService.criar`,
reuso). Regras em `AjusteManualService.aprovar`: `aprovadorId != solicitanteId` (422) e
`aprovadorPerfil != solicitantePerfil` (422); segunda decisão do mesmo ajuste → 409. O perfil vem de
`SecurityUtils.currentPerfil()` (primeiro entre financeiro/gestao/contabil) e o usuário de
`currentUserId()` (subject do JWT). O lançamento gerado usa `tipoOrigem=AJUSTE`, `origemId=ajusteId`,
`correlationId="AJUSTE:<id>"` → aparece imediatamente no extrato.

### Extrato reusa o endpoint do médico (08.2) — valores em REAIS no JSON
A tela consome `GET /api/ledger/extrato/{medicoId}` (posição da conta de repasse). Os campos
`valor` e `saldoApos` já vêm em **reais** (o backend converte de centavos com `Money.reais`,
`BigDecimal.valueOf(centavos, 2)`), então o frontend **não divide por 100** — formata direto com
`toLocaleString('pt-BR', {style:'currency'})`. As colunas Débito/Crédito derivam do **sinal de
`valor`** (negativo = débito, positivo = crédito). O `origemId` (adicionado ao `ExtratoItemResponse`
nesta task) alimenta os links da coluna Origem: NOTA→/notas, CONCILIACAO→/conciliacao/assistida,
REPASSE→/repasses (AJUSTE não tem link).

### Teste de aprovação — simular usuários distintos no MockMvc
Para exercitar a dupla aprovação, o `jwt()` post-processor customiza o token:
`jwt().jwt(j -> j.subject("user-A").claim("cnpj_id", TENANT)).authorities(...)`. Assim dá para
testar solicitante `user-A/financeiro` vs aprovadores `user-B/financeiro` (422, mesmo perfil) e
`user-C/gestao` (aprova). O teste desabilita os consumers com
`spring.rabbitmq.listener.simple.auto-startup=false` (não precisa de broker).

---

## Faturamento por Grupo — Cadastros do Tomador (EPIC-13.1)

### Três novas entidades no schema `faturamento` (migration V17)

- **`tomador_grupos_faturamento`**: um grupo = uma NFS-e. Campos: `nome`, `descricao_nota` (template com `{competencia}`), `servico_lc116_id` (FK fiscal), `ordem`, `ativo`. RLS via subquery em `tomadores.cnpj_id_tenant`.
- **`tomador_modalidades`**: tabela de preços única por tomador. Campos: `turno` (DIURNO/NOTURNO), `horario` (ex: "19:00 as 07:00"), `horas` NUMERIC(6,2), `valor_centavos`, `deslocamento_centavos`. RLS idêntico.
- **`tomador_servicos_operacionais`**: setores operacionais (Emergência Cardiológica, UTI-URCT…) vinculados a um grupo via `grupo_id`. Não confundir com `tomador_servicos` (catálogo LC116, V16).

### Endpoints aninhados em `/api/tomadores/{id}/...`

- `GET|POST|PUT|DELETE /grupos` — grupos de faturamento (com lista de setores no GET)
- `GET|POST|PUT|DELETE /modalidades` — tabela de preços
- `GET|POST|PUT|DELETE /servicos-operacionais` — setores operacionais

Leitura: roles `operacao|gestao|financeiro|contabil|medico`. Escrita: roles `operacao|gestao`.

### Padrão de teste com `@GeneratedValue` sem `setId()`

Entidades com `@GeneratedValue(strategy = GenerationType.UUID)` não expõem `setId()`. Para setar IDs em fixtures de teste, usar reflection:
```java
var f = MinhaEntidade.class.getDeclaredField("id");
f.setAccessible(true); f.set(obj, UUID.randomUUID());
```

### `listarGrupos` inclui setores aninhados — batch evita N+1

O método carrega grupos, depois em batch `servicoRepo.findAllById(ids distintos)` + um `findByGrupoIdOrderByNomeAsc` por grupo. Aceitável dado que grupos por tomador são poucos (< 10); para volumes maiores, refatorar para query única.

### `TomadorGrupoFaturamentoResponse.servicosOperacionais`

O factory method tem duas sobrecargas: `from(g, servico)` (sem setores, para POST/PUT) e `from(g, servico, setores)` (com setores, para GET lista). Evita carregar setores em mutations.

### Mocks obrigatórios em `TomadorServiceTest`

`TomadorService` tem agora 10 dependências via construtor. Qualquer teste com `@InjectMocks TomadorService` deve declarar `@Mock` para:
`TomadorGrupoFaturamentoRepository`, `TomadorModalidadeRepository`, `TomadorServicoOperacionalRepository`.
Sem esses mocks, o `@InjectMocks` falha silenciosamente injetando `null`.

---

## Frequência Médica — Padrões e Armadilhas (EPIC-13.3)

### Schema `frequencias_medicas` + `frequencia_itens` (migration V18)

Uma **frequência médica** é o documento oficial de ponto por médico+setor+competência.
Unicidade: `UNIQUE (medico_id, servico_operacional_id, competencia)` — uma folha por médico, setor e mês.
RLS: `frequencias_medicas` tem `cnpj_id_tenant` diretamente (WITH CHECK true); `frequencia_itens` via subquery por `frequencia_id`.

### Snapshot de preço obrigatório nos itens

`frequencia_itens` armazena `valor_unitario_centavos` e `deslocamento_centavos` como **snapshot** da modalidade no momento do lançamento:
```java
item.setValorUnitarioCentavos(modalidade.getValorCentavos());
item.setDeslocamentoCentavos(modalidade.getDeslocamentoCentavos());
```
Isso garante que mudanças futuras na tabela de preços não retroagem em itens já lançados. O `totalItemCentavos` do response = `valorUnitario + deslocamento`.

### Ciclo de vida de status — guard de FATURADA

Status possíveis: `RASCUNHO → PDF_GERADO → AGUARDANDO_ASSINATURA → ASSINADA_RECEBIDA → ENVIADA_TOMADOR → FATURADA`

Qualquer mutação (adicionar/editar/remover item) em frequência `FATURADA` lança **422**:
```java
if ("FATURADA".equals(f.getStatus())) {
    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Não é possível modificar frequência já faturada");
}
```

### Batch load em `listar()` — evitar N+1

O service `listar()` usa discriminação por filtro primário (medicoId, tomadorId, setorId ou sem filtro), depois filtra em-stream com predicados independentes. O enriquecimento usa batch loads:
1. `setorRepo.findAllById(setorIds distintos)` — um SELECT para todos os setores
2. `itemRepo.findAll()` filtrado in-stream por `freqIds` (aceitável para volumes baixos por tenant; refatorar para `findByFrequenciaIdIn(freqIds)` quando volumes crescerem)
3. `modalidadeRepo.findAllById(modalidadeIds distintos)` — um SELECT para todas as modalidades dos itens

### `FrequenciaItemResponse.from()` — modalidade nullable

O factory aceita `modalidade = null` para tolerância a orfa. Exibe `null` nos campos de nome/turno/horário quando a modalidade não for encontrada no batch — nunca lança NPE.

### Mocks obrigatórios em `FrequenciaServiceTest`

`FrequenciaService` tem 4 dependências: `FrequenciaMedicaRepository`, `FrequenciaItemRepository`, `TomadorServicoOperacionalRepository`, `TomadorModalidadeRepository`. Sempre declarar os 4 `@Mock` ao usar `@InjectMocks FrequenciaService`.

### `SecurityUtils.currentCnpjTenant()` no faturamento = dígitos limpos

O `TenantFilter` do faturamento faz `replaceAll("\\D", "")` no claim `cnpj_id`. O `cnpj_id_tenant` gravado em `frequencias_medicas` usa dígitos apenas (`VARCHAR(20)`). Nunca armazenar CNPJ com formatação neste serviço.

---

## PDF Formulário Oficial — Geração Client-Side (EPIC-13.5)

### Geração de PDF de formulário governamental via `window.open()` + HTML template

Para formulários oficiais (ex.: Relatório de Frequência Médica Individual — Governo do Estado de PE / SES-PE), a abordagem é gerar um HTML print-friendly completo no frontend e abrir em nova janela, sem dependência de biblioteca externa:
```typescript
export function abrirPdfFrequencia(params: FrequenciaPdfParams): void {
  const html = buildHtml(params)
  const win = window.open('', '_blank', 'width=900,height=1100,scrollbars=yes')
  if (!win) {
    alert('Habilite pop-ups para gerar o PDF desta frequência.')
    return
  }
  win.document.write(html)
  win.document.close()
}
```
O auto-print usa `window.onload` com delay de 300ms para o browser renderizar antes de imprimir:
```html
<script>
  window.onload = function() {
    setTimeout(function() { window.print(); }, 300);
  };
</script>
```
CSS: `@page { size: A4 portrait; margin: 0; }` + `@media print { ... }` para garantir formato A4 sem margens extras.

### Fontes de dados para o PDF — usar estado já disponível no frontend

O PDF precisa de: nome/CRM do médico, nome do tomador, CNPJ da empresa, itens da frequência.
**Nunca fazer uma chamada extra à API para montar o PDF** — os dados já estão disponíveis:
- `medicoNome` / `medicoCrm` / `medicoCrmUf`: do `medicosApi.listar()` (backoffice) ou `portalApi.getPerfil()` (portal)
- `tomadorNome`: da lista de tomadores já carregada na página
- `empresaCnpj`: do claim `cnpj_id` do JWT via `user?.cnpj_id` do `useAuth()`
- `freq` (itens, competência, setor): do estado local da página

### `gerarPdf()` no backend — regras de transição e idempotência

Status permitidos para gerar PDF (transicionam para AGUARDANDO_ASSINATURA):
- `RASCUNHO` → chama `frequenciaRepo.save(f)` com novo status
- `PDF_GERADO` → chama `frequenciaRepo.save(f)` com novo status
- `AGUARDANDO_ASSINATURA` → **idempotente**: não chama `save()`, apenas retorna o response

Status que lançam 422 (não podem gerar PDF da transição):
- `ASSINADA_RECEBIDA`, `ENVIADA_TOMADOR`, `FATURADA`

```java
@Transactional
public FrequenciaMedicaResponse gerarPdf(UUID id) {
    FrequenciaMedica f = findOrThrow(id);
    Set<String> permitidos = Set.of("RASCUNHO", "PDF_GERADO", "AGUARDANDO_ASSINATURA");
    if (!permitidos.contains(f.getStatus())) {
        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "...");
    }
    if (!"AGUARDANDO_ASSINATURA".equals(f.getStatus())) {
        f.setStatus("AGUARDANDO_ASSINATURA");
        frequenciaRepo.save(f);
    }
    return toResponse(f);
}
```

### Botão de reimpressão — não chamar API para status avançados

No frontend, o botão "Gerar PDF" deve verificar o status antes de chamar a API:
```typescript
const handleGerarPdf = async () => {
  const statusNovos = ['RASCUNHO', 'PDF_GERADO']
  if (statusNovos.includes(freq.status)) {
    // chama API → atualiza status → abre PDF
    const updated = await frequenciasApi.gerarPdf(freq.id)
    atualizarLista(updated)
    abrirPdfFrequencia({ freq: updated, ... })
  } else {
    // reimpressão: só abre o PDF sem chamar a API
    abrirPdfFrequencia({ freq, ... })
  }
}
```
Isso garante que frequências em `ASSINADA_RECEBIDA`, `ENVIADA_TOMADOR` ou `FATURADA` ainda possam ser reimpresas sem erro 422.

### Linhas em branco no PDF para preenchimento manual

O formulário oficial exige espaço para plantões adicionados manualmente pelo médico após impressão.
Garantir mínimo de 20 linhas visíveis na tabela:
```typescript
const totalLinhas = Math.max(20, freq.itens.length + 5)
const linhasVazias = Array.from({ length: totalLinhas - freq.itens.length }, () => `
  <tr><td></td><td></td><td></td><td></td><td></td><td></td></tr>
`).join('')
```

---

## Recebimento de Documento Assinado — MinIO no Faturamento (EPIC-13.6)

### MinIO como dependência do faturamento service

O onboarding já tinha `io.minio:minio:8.5.7`. O faturamento não tinha MinIO até o EPIC-13.6.
Ao adicionar a mesma dependência no `pom.xml` do faturamento, reusar o padrão de
`StorageConfig.java` (MinioClient bean) e `StorageService.java` do onboarding — porém
com o método `upload(String prefix, MultipartFile arquivo)` genérico (sem acoplamento
a `medicoId` ou `tipoDocumento`):
```java
String objectKey = storageService.upload("frequencias/" + frequenciaId, arquivo);
```
Propriedades em `application.yml` do faturamento:
```yaml
minio:
  endpoint: ${MINIO_ENDPOINT:http://localhost:9000}
  access-key: ${MINIO_ACCESS_KEY:minioadmin}
  secret-key: ${MINIO_SECRET_KEY:minioadmin}
  bucket: ${MINIO_BUCKET:pinsaude-documentos}
```

### Regras de status para `receberDocumentoAssinado`

Upload de documento assinado **só é permitido** quando `status = AGUARDANDO_ASSINATURA` → 422 caso contrário.
Após upload com sucesso: `status → ASSINADA_RECEBIDA`.
Re-upload (quando já há `documentoAssinadoKey`): o arquivo anterior é deletado do MinIO antes do novo upload.
```java
if (!"AGUARDANDO_ASSINATURA".equals(f.getStatus())) {
    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "...");
}
if (f.getDocumentoAssinadoKey() != null) {
    storageService.delete(f.getDocumentoAssinadoKey());  // silencioso se órfão
}
String objectKey = storageService.upload("frequencias/" + id, arquivo);
f.setDocumentoAssinadoKey(objectKey);
f.setStatus("ASSINADA_RECEBIDA");
```

### Upload multipart sem Content-Type (mesmo padrão EPIC-03.4)

O frontend usa `FormData` com apenas `Authorization` no header — **sem** `Content-Type`:
```typescript
async uploadDocumentoAssinado(id: string, arquivo: File): Promise<FrequenciaMedicaResp> {
  const token = JSON.parse(sessionStorage.getItem('pinsaude_tokens') ?? '{}').accessToken ?? ''
  const form = new FormData()
  form.append('arquivo', arquivo)
  const res = await fetch(`/api/frequencias/${id}/documento`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}` },  // SEM Content-Type
    body: form,
  })
  return handleResponse<FrequenciaMedicaResp>(res)
},
```
O browser define o `Content-Type: multipart/form-data; boundary=...` automaticamente.

### MockMultipartFile em testes unitários do faturamento

Para testar o serviço com upload:
```java
import org.springframework.mock.web.MockMultipartFile;
// ...
MockMultipartFile arquivo = new MockMultipartFile(
    "arquivo", "doc.pdf", "application/pdf", new byte[10]);
service.receberDocumentoAssinado(freqId, arquivo);
```
O `spring-boot-starter-test` já inclui `spring-mock`, não precisa de dependência extra.
Mockar `StorageService` com `@Mock` e adicionar ao `@InjectMocks`:
```java
@Mock StorageService storageService;
@InjectMocks FrequenciaService service;
// O construtor de FrequenciaService recebe StorageService como 5º parâmetro
```

### URL pré-assinada — endpoint `GET /api/frequencias/{id}/documento/url`

Segue o padrão de `GET /api/medicos/{id}/documentos/{docId}/url` do onboarding:
```java
@GetMapping("/{id}/documento/url")
@PreAuthorize("hasAnyRole('operacao','gestao','medico','financeiro','contabil')")
public ResponseEntity<Map<String, String>> getDocumentoUrl(@PathVariable UUID id) {
    return ResponseEntity.ok(Map.of("url", service.getDocumentoUrl(id)));
}
```
No frontend: `window.open(url, '_blank', 'noopener')` — a URL pré-assinada é acessível
diretamente pelo browser sem JWT.

### `fileInputRef.current.value = ''` ao final do upload

Após processar o arquivo (sucesso ou erro), zerar o value do input para permitir
re-upload do mesmo arquivo sem precisar escolher outro:
```typescript
} finally {
  setUploadingDoc(false)
  if (fileInputRef.current) fileInputRef.current.value = ''
}
```
Sem isso, `onChange` não dispara se o usuário escolhe o mesmo arquivo novamente.

---

## Fechamento por Grupo — Padrões e Armadilhas (EPIC-13.8)

### Modelo: agregação de frequência_itens → grupo → uma producao por grupo
O fechamento agrega os `frequencia_itens` de todas as frequências não-FATURADA do tomador+competência:
```
frequencia_medica (setor)
  └── frequencia_itens (valor_unitario + deslocamento)
        → setor.grupo_id
            → grupo de faturamento (nome, descricao_nota, servico_lc116_id)
                → Producao (valor = Σ itens de todos os médicos do grupo)
                    └── ParticipacaoProducao (por médico: valor = Σ dos itens deste médico)
```
Grupos com total = 0 são ignorados (nenhuma `producao` criada). Frequências sem itens ainda participam do fechamento e ficam marcadas como FATURADA.

### Idempotência — UNIQUE (tomador_id, competencia) + status check
O fechamento é idempotente via duas camadas:
1. UNIQUE constraint no banco: impede dois fechamentos para a mesma competência
2. Status check em `executar()`: se já existe com `status = 'FECHADO'`, lança 409

```java
fechamentoRepo.findByTomadorIdAndCompetencia(req.tomadorId(), req.competencia())
    .filter(f -> "FECHADO".equals(f.getStatus()))
    .ifPresent(f -> { throw new ResponseStatusException(HttpStatus.CONFLICT, "..."); });
```

### Ordem de persistência: Fechamento ABERTO primeiro, depois produções, depois FECHADO
```java
// 1. Salva o fechamento em status ABERTO para obter o UUID (referenciado pelas frequências)
fechamentoRepo.save(fechamento); // status = ABERTO

// 2. Para cada grupo: cria producao + participacoes + marca frequencias como FATURADA
// (dentro do loop, passando fechamento.getId() para freq.setFechamentoId())

// 3. Atualiza o fechamento para FECHADO ao final
fechamento.setStatus("FECHADO");
fechamento.setTotalCentavos(totalGeral);
fechamentoRepo.save(fechamento);
```
Essa ordem garante que o UUID do fechamento existe quando as frequências são atualizadas.

### Interpolação de competência em descrição de nota
`{competencia}` no template `descricao_nota` do grupo é substituído por mês por extenso + ano:
```java
public static String interpolarDescricao(String template, String competencia) {
    String[] parts = competencia.split("-");
    int mes = Integer.parseInt(parts[1]);
    String mesNome = MESES[mes - 1]; // "JULHO"
    return template.replace("{competencia}", mesNome + " DE " + parts[0]);
}
// "JULHO DE 2026"
```
Método `public static` para permitir testes unitários diretos.

### AggregationResult — record privado para compartilhar computação entre preview e executar
```java
private record AggregationResult(
    List<FrequenciaMedica> frequencias,
    Map<UUID, TomadorServicoOperacional> setoresMap,
    Map<UUID, TomadorGrupoFaturamento> gruposMap,
    Map<UUID, Map<UUID, Long>> agrupado  // grupoId → (medicoId → totalCentavos)
) {}
```
`computeAggregation()` é chamado por `preview()` e por `executar()` — sem duplicação de lógica.

### Batch load em dois níveis — evitar N+1
```java
// 1. Carrega todos os itens das frequências em um único SELECT
List<FrequenciaItem> todosItens = itemRepo.findByFrequenciaIdIn(freqIds);

// 2. Carrega todos os setores em um único SELECT
Map<UUID, TomadorServicoOperacional> setoresMap = setorRepo.findAllById(setorIds)...

// 3. Carrega todos os grupos necessários em um único SELECT (após agrupar)
Map<UUID, TomadorGrupoFaturamento> gruposMap = grupoRepo.findAllById(grupoIds)...
```
Nenhuma query dentro de loops.

### RLS em `fechamentos`: FORCE com bypass para gestão
Mesmo padrão das demais tabelas do faturamento: `FORCE ROW LEVEL SECURITY` com `WITH CHECK (true)`.
`cnpj_id_tenant` vem de `SecurityUtils.currentCnpjTenant()` (dígitos sem formatação).

### ArgumentCaptor com save() que usa thenAnswer — não redifinir stub no corpo do teste
Se o `@BeforeEach` define `when(producaoRepo.save(any())).thenAnswer(...)` (para setar UUID via reflection),
redefinir esse stub dentro de um teste corpo causa NPE: o setUp lambda (lambda$setUp$1) pode ser
invocado com argumento null quando o stub é sobrescrito.

**Solução:** usar `ArgumentCaptor` no lugar da redefinição do thenAnswer:
```java
// No teste — NÃO redefinir when(producaoRepo.save(any()))
ArgumentCaptor<Producao> captor = ArgumentCaptor.forClass(Producao.class);
verify(producaoRepo).save(captor.capture());
assertThat(captor.getValue().getDescricaoComplementar()).isEqualTo("JULHO DE 2026...");
```

---

## Discriminação da NFS-e — Propagação da Descrição do Grupo (EPIC-13.9)

### Campo `discriminacao` — cadeia completa backend + frontend

O campo `discriminacao TEXT` em `fiscal.notas_fiscais` propaga a descrição interpolada do grupo de faturamento até a nota fiscal emitida. Cadeia completa:

```
FechamentoService.executar()
  → producao.descricaoComplementar ("Prestação de serviços... JULHO de 2026")
  → NfseEmissaoPage.tsx emitirNfse({ discriminacao: producao.descricaoComplementar })
  → EmitirNfseRequest.discriminacao (campo String, nullable)
  → NfseService.emitir() → nota.setDiscriminacao(req.discriminacao())
  → DadosNota.discriminacao (14º campo do record)
  → NfseRpsRequest.from(d): descricao = d.discriminacao() ?? "Serviços médicos — competência..."
  → Nota emitida na prefeitura com a discriminação correta
```

Backward compat: `discriminacao = null` → fallback para texto genérico em toda a cadeia.

### Migration Flyway — V13 no fiscal service

Migrations do `fiscal` service têm numeração própria e independente do `faturamento`.
V13 do fiscal: `ALTER TABLE fiscal.notas_fiscais ADD COLUMN discriminacao TEXT;`
Sempre rodar `mvn process-resources -pl :pinsaude-fiscal` antes de `mvn-flyway.js` ao criar novo SQL.

### `TransactionSynchronizationManager.isSynchronizationActive()` — guard obrigatório

Métodos `@Transactional` que chamam `registerSynchronization()` falham em testes unitários sem contexto de transação ativa. Adicionar o guard:
```java
if (TransactionSynchronizationManager.isSynchronizationActive()) {
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() { producer.enviar(msg); }
    });
} else {
    producer.enviar(msg); // testes unitários sem transação: publica diretamente
}
```
Este padrão deve ser aplicado em todo método que usa outbox via `afterCommit()`:
`emitir()`, `aprovar()`, `reprocessarNota()` no `NfseService`.

### `NotaFiscalStatusResponse` — incluir `discriminacao` no DTO

Sempre que `NotaFiscal` ganhar um campo novo, incluir em `NotaFiscalStatusResponse.from()` e no record.
Frontend: adicionar o campo como `discriminacao?: string | null` nas interfaces TypeScript (`NotaFiscal` em `nfseApi.ts`).

### Frontend — exibir discriminação no painel lateral e no preview

- `NotasPage.tsx` `DetalhePanel`: renderizar `{nota.discriminacao && <p>...</p>}` antes das observações.
- `NfsePreviewModal.tsx`: usar `producao.descricaoComplementar` como primeira linha da discriminação quando presente, fallback para texto genérico.
- `NfseEmissaoPage.tsx`: passar `discriminacao: producao.descricaoComplementar ?? null` no `emitirNfse({...})`.

---

## Auto-cadastro Público de Médico — Schema (EPIC-14.1)

### Tabelas satélite 1:1 para dados que não cabem em `medicos`
`dados_civis_medico` e `declaracoes_lgpd_medico` seguem o mesmo padrão de `checklist_conduta`/
`dados_bancarios_medico`: PK = `medico_id`, FK com `ON DELETE CASCADE`, RLS via join em
`vinculos_medico_empresa` com `WITH CHECK (true)` **já na criação** (não precisa do fix em 2
migrations do V7, pois a tabela nasce sem o problema de INSERT bloqueado por USING).

### `origem_cadastro` em vez de novo valor em `StatusMedico`
Para diferenciar médico auto-cadastrado (formulário público) de cadastro manual (operação/gestão),
foi adicionado `medicos.origem_cadastro VARCHAR(20) DEFAULT 'MANUAL'` (valores: `MANUAL` |
`AUTO_CADASTRO`) em vez de mexer no enum `StatusMedico`. Isso mantém `MedicoService.listarFilaAprovacao()`
(que filtra por `status = RASCUNHO`) funcionando sem alteração — a fila de aprovação só ganha um
badge extra para identificar a origem.

### Array Postgres (`TEXT[]`) no Hibernate 6 — `@JdbcTypeCode(SqlTypes.ARRAY)`
Para `situacao_formacao TEXT[]` (multi-seleção de formação/titulação), o mapeamento correto no
Hibernate 6 é:
```java
@JdbcTypeCode(SqlTypes.ARRAY)
@Column(name = "situacao_formacao", columnDefinition = "text[]")
private String[] situacaoFormacao;
```
Não precisa de conversor customizado nem de `@Type` do Hibernate 5 — `String[]` funciona direto.

### RLS sem vínculo — quem enxerga um auto-cadastro antes da triagem
Um médico criado via auto-cadastro público nasce **sem** `vinculos_medico_empresa` (a empresa é
atribuída depois, manualmente, por `gestao`). Como o RLS de `medicos`/`dados_civis_medico`/
`declaracoes_lgpd_medico` resolve isolamento via join nesse vínculo, um registro sem vínculo só é
visível para quem tem `app.current_tenant` vazio (role `gestao`, que faz bypass) — o papel
`operacao` de uma empresa específica não vê a candidatura até alguém atribuir o vínculo. Isso é
esperado por design, não é bug: `gestao` é quem faz a triagem inicial cross-empresa.

### ⚠️ Testcontainers Postgres não tem `svc_onboarding`/`svc_portal` — migrations V14+ falham sem `withInitScript`
As migrations `V14__add_taxa_pin_medico.sql` e `V15__create_documentos_empresa.sql` fazem
`GRANT ... TO svc_onboarding` / `GRANT ... TO svc_portal`. Essas roles são criadas por
`tools/db/init.sql` no Postgres real (Docker), mas **não existem** no container efêmero do
Testcontainers — isso faz o Flyway falhar com `ERROR: role "svc_onboarding" does not exist`
durante o boot do `ApplicationContext`, derrubando **qualquer** teste `@SpringBootTest` com
`spring.flyway.enabled=true` + `PostgreSQLContainer` (não é um problema pontual: afeta todos os
testes de integração do onboarding igualmente). Como o CI roda `mvn ... -DskipTests`
(ver `.github/workflows/ci.yml`), esse problema nunca foi pego automaticamente.

**Solução:** script `services/onboarding/src/test/resources/db/test-roles-init.sql` (cria as 2
roles com `CREATE ROLE ... IF NOT EXISTS`) + `.withInitScript("db/test-roles-init.sql")` no
container, **antes** do Flyway rodar:
```java
@Container
@ServiceConnection
static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16")
    .withInitScript("db/test-roles-init.sql");
```
Aplicado em todos os testes `@SpringBootTest` + `PostgreSQLContainer` do onboarding
(`MultitenancyIsolationTest`, `EmpresaIntegrationTest`, `ConfiguracaoFiscalIntegrationTest`,
`DadosCivisLgpdSchemaIntegrationTest`). Se uma migration futura adicionar `GRANT ... TO` uma nova
role, atualizar também esse script de teste.

### Problema conhecido (não corrigido nesta task) — datas fixas em testes fiscais
`ConfiguracaoFiscalServiceTest`/`ConfiguracaoFiscalIntegrationTest` têm 5 testes que falham com
`422 competência passada` conforme o relógio real avança (competência mínima é calculada a partir
de `LocalDate.now()`, mas os testes usam uma competência fixa que já ficou no passado). Não é
relacionado ao onboarding/EPIC-14 — sinalizado aqui para quem for mexer nesses testes no futuro.

---

## Auto-cadastro Público de Médico — API de Candidatura (EPIC-14.2)

### Novo serviço/controller isolados, nunca reaproveitar `MedicoService`/`MedicoController`
`CadastroPublicoService`/`CadastroPublicoController` são componentes **novos e separados** de
`MedicoService`/`MedicoController` — o fluxo público não deve reaproveitar os métodos existentes
porque eles assumem sempre um operador/gestão autenticado (`getCurrentUser()` via
`SecurityContextHolder`, `@PreAuthorize` em todo endpoint). O serviço público só enxerga/edita
médicos com `origemCadastro = "AUTO_CADASTRO"` — nunca cadastros manuais, mesmo sabendo o UUID.

### UUID da candidatura funciona como "capability handle" — sem tabela de token
`POST /api/onboarding/publico/candidaturas` retorna o `id` do `Medico` recém-criado; esse mesmo
UUID é usado depois em `PUT/GET .../candidaturas/{id}` para continuar o preenchimento — não existe
tabela de token separada (mesmo espírito do token opaco de `ConviteMedico`, mas reaproveitando o
próprio ID gerado). `GET` funciona em qualquer status (somente leitura); `PUT` só funciona enquanto
`status = RASCUNHO` — depois de aprovado/ativado, a candidatura fica travada para edição pública.

### Duas camadas de `SecurityConfig` precisam liberar o mesmo path
Rota pública nova precisa de **dois** ajustes, não só um:
1. `services/onboarding/.../config/SecurityConfig.java` — `.requestMatchers("/api/onboarding/publico/**").permitAll()`.
2. `gateway/.../config/SecurityConfig.java` — `.pathMatchers("/api/onboarding/publico/**").permitAll()`.

O gateway hoje faz `anyExchange().authenticated()` para tudo exceto `/actuator/health`/`/actuator/info`
— **isso bloqueia até o webhook do Clicksign** (`/api/onboarding/webhooks/**`, permitAll só no
onboarding, nunca liberado no gateway). Não corrigimos o webhook nesta task (integração externa já
em produção, fora do escopo do EPIC-14), mas documentamos aqui: qualquer novo endpoint público de
qualquer serviço só é realmente público se **ambos** os SecurityConfig liberarem o mesmo path.

### Testcontainers — `search_path` não replica `ALTER USER ... SET search_path` do Postgres real
Além das roles `svc_onboarding`/`svc_portal` (EPIC-14.1), o Postgres real tem
`ALTER USER svc_onboarding SET search_path TO onboarding, public` (`tools/db/init.sql`). Isso faz
com que `pgcrypto` (instalado no schema `onboarding` pois `spring.flyway.schemas=onboarding`) seja
resolvido também nas conexões normais da aplicação — `onboarding.encrypt_sensitive()` chama
`pgp_sym_encrypt()` sem qualificar o schema, contando com esse `search_path`. O usuário `test` do
Testcontainers não tem esse `ALTER`, então qualquer teste que exercite `CryptoService` de verdade
(não mockado) falha com `function pgp_sym_encrypt(text, text) does not exist`. Nenhum teste
anterior ao EPIC-14.2 tinha exercitado esse caminho com banco real (todos usam `CryptoService`
mockado). Corrigido incluindo no mesmo `test-roles-init.sql` (EPIC-14.1):
```sql
ALTER DATABASE test SET search_path TO onboarding, public;
```

### Gateway — testando "este path é público" sem depender de um backend real no ar
Um teste que faz round-trip completo (`WebTestClient` num `@SpringBootTest` do gateway) para um
path que tem rota configurada (`Path=/api/onboarding/**` → `localhost:8085`) pode **acidentalmente
bater num serviço onboarding real** rodando localmente (ex.: IDE com run configuration ativa) — e
nesse caso o 401 vem do *downstream* (que pode estar com código desatualizado), não do gateway.
Testar apenas `status != 401` é frágil por isso. Sinal confiável: o header `Vary` só aparece quando
o request passa da checagem de autorização e entra no roteamento reativo do WebFlux — o 401
imediato do próprio `SecurityConfig` (rota não permitida) nunca tem esse header. Ver
`gateway/src/test/java/.../SecurityIntegrationTest.cadastroPublico_semToken_naoEhBloqueadoPeloGateway`.
Tentar sobrescrever `spring.cloud.gateway.routes[N].uri` via `@DynamicPropertySource` para apontar
a uma porta morta quebrou o carregamento do `ApplicationContext` — não investigado a fundo, evitar
esse caminho.

---

## Auto-cadastro Público de Médico — Documentos, Bancário e LGPD (EPIC-14.3)

### `finalizar()` valida completude mas NÃO cria usuário Keycloak — isso é a 14.4
`POST .../candidaturas/{id}/finalizar` só valida que os documentos obrigatórios
(`CRM`, `COMPROVANTE_ENDERECO` — os únicos sem "(Opcional)" no formulário original) e as
declarações LGPD estão completos, registra histórico (`CANDIDATURA_FINALIZADA`) e dispara o
e-mail de confirmação. A criação do usuário Keycloak (`enabled=false`) é responsabilidade da
EPIC-14.4 — o ponto de extensão é `CadastroPublicoService.finalizar()`, que deve ganhar a chamada
ao futuro `KeycloakAdminService.createUser(...)` + persistir `medico.keycloakUserId` logo após a
validação de completude passar.

### `TipoAcaoMedico` é `VARCHAR` puro — adicionar valor novo não precisa de migration
Diferente de `StatusMedico`/`TipoDocumentoMedico` (enums Postgres nativos, exigem
`ALTER TYPE ... ADD VALUE` isolado), `HistoricoMedico.tipoAcao` é uma coluna `VARCHAR(50)` comum —
`TipoAcaoMedico` é só um enum Java usado via `.name()`. Adicionar `CANDIDATURA_FINALIZADA` (ou
qualquer novo tipo de ação) não exige nenhuma migration, só editar o enum.

### `@AssertTrue` do Jakarta Validation para aceites legais obrigatórios
Os 4 aceites de `DeclaracaoLgpdRequest` (veracidade, uso de dados, compartilhamento, aviso de
privacidade) usam `@AssertTrue` (não `@NotNull Boolean`) — força o valor a ser exatamente `true`,
retornando 400 automaticamente se qualquer um vier `false`. Mais direto que validar manualmente no
service para esse tipo de consentimento onde "false" nunca é uma resposta válida.

### Testando upload multipart sem depender de MinIO real — `@MockBean StorageService`
Nenhum teste do onboarding antes desta task exercitava upload de documento com Spring context real
(os existentes usam `@Mock` em testes unitários). Para testar o round-trip HTTP completo
(multipart, `permitAll`, persistência no Postgres) sem exigir um MinIO rodando — o que tornaria o
teste dependente de infraestrutura externa e diferente entre local/CI — usar `@MockBean
StorageService` no teste `@SpringBootTest`: substitui só esse bean por um mock, mantendo o resto
do contexto (JPA, RLS, Postgres via Testcontainers) real. Ver
`CadastroPublicoControllerIntegrationTest`.

### IP de origem atrás do gateway — `X-Forwarded-For` antes de `getRemoteAddr()`
Como toda requisição pública passa pelo Spring Cloud Gateway (que injeta `X-Forwarded-For` por
padrão), `HttpServletRequest.getRemoteAddr()` sozinho captura o IP do gateway, não do médico. Ler
`X-Forwarded-For` primeiro (pegando o primeiro IP da lista, caso haja múltiplos proxies) e só cair
para `getRemoteAddr()` se o header não vier — usado para popular `declaracoes_lgpd_medico.ip_origem`.

### Documentos obrigatórios para finalizar — só os sem "(Opcional)" no formulário original
Do formulário fornecido pelo usuário, só "Foto do CRM" e "Comprovante de Endereço" não têm
indicação de opcional — RQE, certidão de casamento, certificado de residência e títulos de
especialista são todos "(Opcional)". `CadastroPublicoService.DOCUMENTOS_OBRIGATORIOS` reflete só
esses dois; qualquer ajuste de regra de negócio deve mexer nessa lista, não espalhar validação
pelo controller.

---

## Auto-cadastro Público de Médico — Integração Keycloak (EPIC-14.4)

### `KeycloakAdminService` duplicado no onboarding — só o subconjunto usado
Mesmo padrão do `services/gestao/.../KeycloakAdminService.java` (mesmo mecanismo de cache de
token via `RestClient` + `/realms/master/protocol/openid-connect/token`), mas **não** é uma cópia
1:1: o onboarding só implementa `createUserDesabilitado`, `getRoleByName` e `assignRole`/
`updateUserEnabled` — não duplica `listUsers`/`removeRole`/`sendInvitationEmail`/`getUser`, que
não são usados neste fluxo. `RestClient.Builder` já vem auto-configurado pelo
`spring-boot-starter-web` (Spring Boot 3.2+), não precisa de bean extra — só
`@EnableConfigurationProperties(KeycloakAdminProperties.class)` num `@Configuration` vazio
(`KeycloakAdminConfig`), reaproveitando o mesmo `record` de properties do gestao com o prefixo
`keycloak.admin`.

### `createUserDesabilitado` sempre `enabled=false`, `cnpj_id` só se não for nulo/vazio
Diferente do `gestao` (sempre `enabled=true`, sempre seta `attributes.cnpj_id`), o onboarding
cria o usuário do médico **desabilitado** e só inclui o atributo `cnpj_id` no corpo da requisição
se vier não-nulo/não-vazio (`Map.of("cnpj_id", List.of(cnpjId))` com `cnpjId=null` lançaria NPE
em `List.of`). Hoje sempre é chamado com `cnpjId=null` — o médico não tem empresa definida no
momento do auto-cadastro (ver EPIC-14 no plano) — mas o método aceita o parâmetro para o caso de,
no futuro, o vínculo já ser conhecido nesse ponto.

### Idempotência de `finalizar()` — só cria o usuário Keycloak se `keycloakUserId` ainda for nulo
`CadastroPublicoService.finalizar()` só chama `createUserDesabilitado` quando
`medico.getKeycloakUserId() == null`; como só persistimos o ID DEPOIS de a chamada ao Keycloak
retornar com sucesso, uma falha nunca deixa o `Medico` num estado inconsistente — a transação não
tem nada para desfazer (historico/e-mail só acontecem depois) e uma nova chamada a `finalizar()`
tenta de novo. Falha na criação lança **502 Bad Gateway** (não 422/500) — sinaliza ao cliente que é
um problema transitório de infraestrutura, não um erro de validação do usuário.

### Liberação de acesso é tolerante a falha — ativação nunca é bloqueada pelo Keycloak
Em `MedicoService.ativar()`/`verificarAtivacaoAutomatica()`, `liberarAcessoKeycloak()` (novo
helper privado) só roda se `medico.getKeycloakUserId() != null` (médicos cadastrados manualmente,
sem Keycloak, não passam por aqui) e **captura qualquer exceção só com log.error**, sem propagar —
diferente da criação em `finalizar()` (que propaga como 502). Justificativa: a ativação do médico
no onboarding já é um fato consumado e correto independente do Keycloak; se a chamada
`assignRole`/`updateUserEnabled` falhar, um operador pode liberar manualmente pelo Console do
Keycloak sem precisar reverter/reprocessar a ativação. Mesmo padrão tolerante já usado em
`NotificacaoService.publicar()` para notificações por e-mail.

### Testando `finalizar()`/`ativar()` com Keycloak — `@MockBean`/`@Mock`, sem WireMock
Assim como `services/gestao` não tem teste dedicado testando as chamadas HTTP internas do seu
`KeycloakAdminService` (nenhum WireMock), o onboarding segue o mesmo padrão: `KeycloakAdminService`
é mockado na fronteira (`@Mock` nos testes unitários de `CadastroPublicoService`/`MedicoService` via
`OnboardingFluxoTest`, `@MockBean` no `CadastroPublicoControllerIntegrationTest`) — sem tentar
simular a API HTTP do Keycloak em si. Consistente com como `@MockBean StorageService` já evita
depender de MinIO real (EPIC-14.3): sem isso, `finalizar()` chamaria `http://localhost:8080` de
verdade e falharia com 502 em qualquer ambiente sem Keycloak rodando (ex.: CI).

---

## Wizard Reutilizável — StepWizard (EPIC-14.5)

### Extração de padrão triplicado em `libs/frontend/src/components/StepWizard.tsx`
`MedicoWizardModal.tsx`, `EmpresaWizardModal.tsx` e `ContaBancariaWizardModal.tsx` tinham cada um
sua própria cópia quase idêntica do indicador de progresso (`STEPS` array + função interna
`WizardSteps` com círculos numerados + linha de conexão). Extraído para um componente único e
compartilhado no pacote `@pinsaude/ui`, exportado em `libs/frontend/src/index.ts`:
```typescript
export { StepWizard }           from './components/StepWizard'
export type { StepWizardStep }  from './components/StepWizard'
```
Props: `steps: {label, icon}[]`, `current`, `maxVisited`, `onStepClick`, `className?`. **Sem
acoplamento a `Modal`** — só renderiza o indicador; navegação (`goTo`/`handleNext`) e validação por
etapa (`validateStep`) continuam responsabilidade de cada tela consumidora.

### Escolha da variante mais responsiva como base do componente compartilhado
Das 3 implementações originais, `ContaBancariaWizardModal` tinha o tratamento mobile mais completo
(`hidden sm:block` para labels + `sm:hidden` para números compactos, `flex-1` nas linhas de conexão
em vez de larguras fixas). Ao extrair, essa foi escolhida como base — as outras duas perderam
pequenas diferenças de largura/responsividade que não eram desejadas, apenas inconsistência não
intencional entre cópias.

### Consumo sem `as const` no array STEPS
Os arrays `STEPS` originais usavam `{ label, Icon } as const` (campo capitalizado). O componente
compartilhado usa a prop `icon` (minúsculo, consistente com a interface `StepWizardStep`) e não
precisa de `as const` — o tipo `ComponentType<{ className?: string }>` já é inferido corretamente
sem satisfazer literal types. Renomear `Icon` → `icon` nos 3 arquivos consumidores e remover
`as const` ao adotar o componente.

### Funciona tanto em Modal quanto full-page sem alteração
Por não ter nenhuma dependência de `Modal` (nem CSS nem contexto), o mesmo `StepWizard` é
reutilizável diretamente em uma página pública full-page (ex.: futuro wizard de auto-cadastro do
EPIC-14.6/14.7) só passando `className` para ajustar o container externo — não precisa de nenhuma
variante nova do componente.

---

## Jornada Pública de Auto-cadastro — Etapas 1-3 (EPIC-14.6)

### Módulo de API sem token — primeiro do projeto sem `authHeaders()`
`apps/web/src/api/candidaturaMedicoApi.ts` é o primeiro módulo de API do projeto que **não**
usa `getAccessToken()`/`Authorization`. Os endpoints em `/api/onboarding/publico/candidaturas/**`
são `permitAll` (onboarding e gateway, já configurado na 14.2/14.3) — incluir qualquer header
de autenticação aqui seria inofensivo (o backend ignora), mas incorreto conceitualmente: esta é
uma jornada de visitante sem sessão.

### Reordenação de campos entre "steps do ticket" e "steps da tela" — CRM/e-mail movidos para a etapa 1
O ticket original agrupava os campos como Etapa 1 = dados civis, Etapa 2 = contato (inclui e-mail),
Etapa 3 = documentos profissionais (inclui CRM+UF). Isso é **incompatível** com o contrato já
implementado do backend: `CandidaturaPublicaRequest` exige `@NotBlank` em `nome`, `cpf`, `crm`,
`crmUf` e `email` simultaneamente — não existe um POST parcial só com dados da etapa 1 literal.
Como os uploads de documento (etapa 2 em diante) exigem um `candidaturaId` já existente, e o
`id` só nasce quando o POST tem sucesso, os campos `crm`/`crmUf`/`email` foram antecipados para a
tela de etapa 1 (renomeada para cobrir identificação completa), mantendo os nomes de step do
ticket (`Dados Pessoais` → `Contato e Endereço` → `Documentos Profissionais`) mas redistribuindo
os campos internos. Sem essa mudança, não haveria como fazer upload de nenhum documento antes da
etapa 3, travando a etapa 2 (comprovante de endereço, certidão de casamento).

### "Retomar depois" via `id` em `sessionStorage` + hidratação por `GET`
Ao concluir a etapa 1 (primeiro `POST`/`PUT` bem-sucedido), o `id` retornado é persistido em
`sessionStorage` (`pinsaude_candidatura_id`). No `useEffect` de montagem da página, se esse `id`
existir, chama `candidaturaMedicoApi.buscar(id)` para restaurar o formulário inteiro — em caso de
404 (candidatura removida ou já avançou de status), limpa o `sessionStorage` e começa do zero
silenciosamente. Como a API pública não expõe listagem de documentos já enviados, o retomar não
sabe quais arquivos já foram enviados anteriormente — aceitável porque o backend permite reenvio
sem limite de quantidade por tipo (mesma decisão do EPIC-14.3).

### `StepWizard` com 6 passos declarados, só 3 navegáveis
A tela declara os 6 passos da jornada completa (`Dados Pessoais` → ... → `LGPD`) no array `STEPS`
passado ao `StepWizard` (EPIC-14.5), mas `maxVisited` nunca ultrapassa o índice 2 nesta task — os
3 passos finais aparecem visualmente (dão contexto de progresso) mas são bloqueados para clique
(`isClickable = i <= maxVisited`). A 14.7 estende essa mesma página, no mesmo arquivo, adicionando
o conteúdo das etapas 4-6 e elevando `maxVisited` até 5 — não precisa recriar o `StepWizard` nem
alterar seu array de `steps`.

### Upload simplificado nesta task — extração completa fica para a 14.7
`UploadField` (componente local em `CadastroMedicoWizardPage.tsx`) é uma versão enxuta do padrão
de `DocumentosModal.tsx` (clique ou arraste, sem preview de imagem nem múltiplos arquivos visíveis
por tipo) — suficiente para validar que os 4 tipos de documento desta etapa (`COMPROVANTE_ENDERECO`,
`CERTIDAO_CASAMENTO`, `CRM`, `RQE`) sobem corretamente sem sessão. A extração de um componente de
upload compartilhado (drag-and-drop completo, reutilizável entre `DocumentosModal` autenticado e
a jornada pública) é escopo da 14.7, que também adiciona os uploads das etapas 4-6.

### Ambiente local: onboarding/gateway rodando às vezes vêm de um branch desatualizado
Os processos Java de `onboarding` (8085) e `gateway` (8090) já em execução no ambiente podem ter
sido compilados a partir do diretório principal `G:\olisystem\pinsaude` — que é o worktree de
trabalho do usuário e pode estar em um branch/commit **anterior** aos merges recentes (ex.: ainda
sem as rotas `/api/onboarding/publico/**`). Isso se manifesta como `401 Unauthorized` em endpoints
que deveriam ser `permitAll`, mesmo com o código-fonte correto no worktree de feature. Antes de
depurar "por que o permitAll não funciona", checar a origem do `.jar`/`target/classes` do processo
em execução (`Get-CimInstance Win32_Process | Select CommandLine`) — se apontar para outro
worktree/branch, matar o processo e resubir com `mvn-build.js` + `java -jar` a partir do worktree
correto (branch atualizado).

---

## Jornada Pública de Auto-cadastro — Etapas 4-6 e Envio Final (EPIC-14.7)

### Componente de upload compartilhado — extraído sem tocar em `DocumentosModal.tsx`
`apps/web/src/components/MultiFileUploadField.tsx` extrai o padrão de drag-and-drop + preview de
status + múltiplos arquivos por tipo de `DocumentosModal.tsx`, mas como um componente **novo e
genérico** (`<T extends string>`), aceitando `onUpload: (tipo: T, file: File) => Promise<unknown>`
injetado — funciona tanto com `candidaturaMedicoApi` (sem token) quanto, no futuro, com
`medicosApi` (autenticado). **Decisão deliberada:** `DocumentosModal.tsx` (autenticado, já em
produção) não foi refatorado para consumir este componente nesta task — o ticket pedia extração
"reaproveitada nas etapas 3 e 5 do wizard público", não a substituição de uma tela autenticada já
estável. Evita risco de regressão em uma tela madura por uma tarefa cujo escopo é a jornada
pública.

### `MultiFileUploadField` com `multiplos` por tipo de documento
Prop `multiplos?: boolean` (default `true`) controla se o campo aceita reenvio após o primeiro
arquivo: `multiplos={false}` para documentos oficiais únicos (CRM, comprovante de endereço,
certidão de casamento, RQE) — mostra apenas "Enviado: nome.ext" e desabilita novo upload;
`multiplos={true}` (om ausência de prop) para os campos da Etapa 5 que decisão do usuário definiu
como "quantidade livre" (títulos de especialista) ou plausivelmente múltiplos (certificado de
residência/especialização) — mostra contador "N arquivo(s) enviado(s) — clique para adicionar
mais" + lista dos nomes.

### PhoneInput — mesmo padrão de CpfInput, sem validação de dígito verificador
`apps/web/src/components/PhoneInput.tsx` + `apps/web/src/utils/phone.ts` replicam a estrutura de
`CpfInput.tsx`/`utils/cpf.ts` (máscara aplicada em `onChange`, `forwardRef`), mas sem estado de
validade (telefone não tem dígito verificador) — só formata `(DD) NNNNN-NNNN` conforme o usuário
digita. Usado no campo "Telefone/WhatsApp" da Etapa 1 do wizard público.

### Etapa 4 (Dados Bancários) usa endpoint próprio, não o `atualizar()` geral
Diferente das etapas 1/2/3/5 (que persistem via `candidaturaMedicoApi.atualizar(id, toRequest(form))`,
substituindo o recurso inteiro), a Etapa 4 chama `atualizarDadosBancarios(id, req)` — um sub-recurso
separado no backend (`dados_bancarios_medico`, EPIC-14.3). `persistBank()` é uma função dedicada,
com sua própria validação (`validateStep(3)`), independente da validação geral de `form`.

### Envio final = 2 chamadas sequenciais, nunca uma só
`handleEnviar()` (Etapa 6 — LGPD) primeiro chama `registrarDeclaracaoLgpd(id, req)` e só then
`finalizar(id)` — são dois endpoints distintos no backend (EPIC-14.2/14.3), sem endpoint combinado.
Se `registrarDeclaracaoLgpd` falhar, `finalizar` nunca é chamado (a candidatura fica incompleta e
o usuário pode tentar de novo). Só após ambos terem sucesso o `sessionStorage` é limpo
(`STORAGE_KEY_ID` removido) — diferente das etapas 1-5, que sempre persistem o id para retomada,
aqui a candidatura está genuinamente finalizada (status avança além de `RASCUNHO`, e
`findEditavelOrThrow` no backend passa a rejeitar novas edições com 422).

### Validação de teste ponta-a-ponta: e-mail + Keycloak confirmados via API, não só a UI
Além do teste manual no navegador, a finalização foi confirmada consultando diretamente o Mailhog
(`http://localhost:8025`, e-mail "Recebemos sua candidatura" recebido) e o Keycloak Admin API
(`GET /admin/realms/pinsaude/users?email=...` retornando `enabled: false`) — validação que a
cadeia completa (candidatura → LGPD → finalizar → criar usuário Keycloak desabilitado → notificar
e-mail) funciona de ponta a ponta, não apenas que a tela de sucesso aparece.

### Armadilha de automação: viewport grande faz `left_click` por coordenada errar o alvo
Em uma sessão de teste manual com uma nova aba do Chrome cujo viewport lógico era muito maior
(2390×1142) que a screenshot retornada (1568×750, escala ~0.656), cliques por coordenada (mesmo
recalculados a partir do screenshot) erraram o campo alvo, fazendo texto ser digitado no campo
errado ou em nenhum campo. **Solução:** usar `form_input` (via `ref` do `read_page`/`find`) para
todos os campos de texto/select quando o viewport parecer desproporcional ao screenshot — `form_input`
manipula o elemento diretamente via referência, sem depender de coordenadas de tela.

---

## Remoção de Documento no Auto-cadastro Público (pós-EPIC-14)

### `MultiFileUploadField` nasceu sem opção de remover — bloqueava troca de arquivo errado
O componente `MultiFileUploadField.tsx` (EPIC-14.7) desabilitava a dropzone assim que um arquivo
era enviado em campos `multiplos={false}` (CRM, comprovante de endereço, certidão de casamento,
RQE) — sem nenhum botão de remoção, quem selecionava o arquivo errado ficava travado, sem
conseguir corrigir. Adicionado prop opcional `onRemove?: (tipo, arquivo) => Promise<unknown>`:
em `multiplos={false}` aparece um ícone de lixeira ao lado de "Enviado: nome.ext" (reabre a
dropzone ao remover); em `multiplos={true}` cada item da lista ganha seu próprio ícone de remoção
individual. `onRemove` é opcional de propósito — se omitido, o campo se comporta como antes
(nenhum breaking change nos consumidores existentes).

### Backend público não tinha `DELETE`/`GET` de documentos — só existia no fluxo autenticado
`CadastroPublicoController`/`CadastroPublicoService` (EPIC-14.2/14.3) só tinham `uploadDocumento`.
O fluxo autenticado (`MedicoController`/`MedicoService`) já tinha `listarDocumentos`/
`deletarDocumento` havia tempo — replicados 1:1 no serviço público, reusando o mesmo guard
`findEditavelOrThrow` (bloqueia remoção depois que a candidatura sai de `RASCUNHO`, mesma regra
que já protegia `uploadDocumento`). Endpoints novos: `GET/DELETE
/api/onboarding/publico/candidaturas/{id}/documentos[/{docId}]`.

### Retomada de candidatura (resume) passou a carregar os documentos já enviados
Antes desta correção, resumir uma candidatura salva (`sessionStorage` + `GET /candidaturas/{id}`)
não recuperava a lista de documentos já enviados — limitação já documentada no EPIC-14.6
("a retomada não sabe quais arquivos já foram enviados"). Como o novo endpoint `listarDocumentos`
já existia para viabilizar a remoção, o `useEffect` de restauração em `CadastroMedicoWizardPage.tsx`
passou a chamar `candidaturaMedicoApi.listarDocumentos(id)` logo após `buscar(id)` ter sucesso e
popular `docsEnviados` agrupando por tipo — sem isso, o botão de remover não apareceria após um
refresh de página (o array `arquivos` estaria vazio mesmo com documentos já no servidor).

---

## Ajustes na Tela de Aprovação de Onboarding (EPIC-14.8)

### `MedicoResponse` não expunha `origemCadastro`/dados civis/LGPD — precisou de novo DTO e novo `from()`
O endpoint autenticado `GET /api/medicos/fila-aprovacao` (usado por `AprovacaoOnboardingPage.tsx`)
retornava `MedicoResponse`, que **não** incluía `origemCadastro`, `DadosCivisMedico` nem
`DeclaracoesLgpdMedico` — só a API pública (`CandidaturaPublicaResponse`, EPIC-14.2) tinha esses
dados. Criado `DadosCivisMedicoResponse` (novo DTO, análogo aos campos civis de
`CandidaturaPublicaResponse` mas sem duplicar nome/cpf/crm, que já existem no `MedicoResponse`
pai) e reaproveitado `DeclaracaoLgpdResponse` (já existia, criado na 14.3 para a API pública —
sem acoplamento a "público", reutilizável como está). `MedicoResponse.from(...)` ganhou 2 novos
parâmetros (`dadosCivis`, `declaracoesLgpd`); `MedicoService.toFullResponse()` faz mais dois
`findById(medico.getId())` (em `DadosCivisMedicoRepository`/`DeclaracoesLgpdMedicoRepository`)
com `.orElse(null)` — médicos `MANUAL` não têm essas linhas, então os campos vêm `null` no JSON
sem quebrar nada no frontend.

### Só `OnboardingFluxoTest` precisou dos 2 novos `@Mock` — não todos os testes de `MedicoService`
`MedicoServiceDadosBancariosTest`/`MedicoServiceDocumentosTest` **não** foram alterados: eles só
exercitam `atualizarDadosBancarios`/`validarDocumento`, que nunca chamam `toFullResponse()` (o
único método que agora usa os 2 repositórios novos). Só `OnboardingFluxoTest` (que testa
`ativar()`/`atualizarJuntaComercial()` com sucesso, ambos retornando `toFullResponse()`) precisou
ganhar `@Mock DadosCivisMedicoRepository` e `@Mock DeclaracoesLgpdMedicoRepository`. Sem stub
explícito, o comportamento padrão do Mockito para métodos que retornam `Optional` já é
`Optional.empty()` — suficiente para os testes passarem sem setup adicional. Confirma o padrão já
documentado no projeto: nem todo teste com `@InjectMocks MedicoService` precisa de todos os mocks,
só os que exercitam o caminho de sucesso que efetivamente toca aquele campo.

### Frontend — badge, seções novas e nota de liberação automática, tudo condicional a `dadosCivis`/`origemCadastro`
`AprovacaoOnboardingPage.tsx`: badge "Auto-cadastro" (ícone `Sparkles`) no cabeçalho do
`DetalhePanel` e em cada item da lista lateral quando `medico.origemCadastro === 'AUTO_CADASTRO'`.
Duas novas seções no `DetalhePanel` — "Dados Civis e Profissionais" e "Declarações LGPD" — só
renderizam quando `medico.dadosCivis`/`medico.declaracoesLgpd` existem (nulos para médicos
manuais). Nota de texto abaixo do botão "Ativar Médico" explicando a liberação automática do
Keycloak (sem botão novo — só um parágrafo informativo), visível apenas quando
`origemCadastro === 'AUTO_CADASTRO'` e o médico ainda não está `ATIVO`.

### RLS de auto-cadastro sem vínculo — comportamento confirmado manualmente, banner só para `operacao`
Testado ao vivo com os dois papéis: logado como `gestao`, a fila mostra os auto-cadastros sem
vínculo normalmente (bypass de RLS por tenant vazio, ver EPIC-14 plano). Logado como `operacao`,
os mesmos registros **não aparecem** — confirma o comportamento de RLS já esperado por design
(ver seção "RLS sem vínculo" em EPIC-14.1). Um `Alert variant="info"` foi adicionado no topo da
página, visível só para `operacao` (`isOperacao && !isGestao`), explicando a limitação. Não é bug
nem requer mudança de política — é o comportamento correto documentado, apenas tornado visível
para não confundir o operador.

---

## Testes e Roteiro de Teste Manual Ponta-a-Ponta (EPIC-14.9)

### Cobertura de testes automatizados já estava completa desde 14.2/14.3/14.4 — só faltava um teste
Ao auditar os critérios de aceite ("testes unitários da criação de candidatura, duplicidade
409, upload sem limite, LGPD, finalizar() com Keycloak mockado" + "testes de
`ativar()`/`verificarAtivacaoAutomatica()` chamando `assignRole`+`updateUserEnabled`"), todos já
existiam em `CadastroPublicoServiceTest`/`CadastroPublicoControllerIntegrationTest`/
`OnboardingFluxoTest` (implementados nas tasks 14.2-14.4, seguindo o padrão do time de TDD já
documentado). Só faltava um teste para o **segundo gatilho** de ativação automática —
`processarWebhookClicksign(docKey, "sign")` — que só tinha teste para o caminho de pré-requisitos
incompletos, não para o caminho de sucesso com liberação de Keycloak (o outro gatilho,
`atualizarJuntaComercial`, já tinha ambos). Adicionado
`webhook_sign_todosRequisitosJaCumpridos_ativaAutomaticamenteEliberaKeycloak` em
`OnboardingFluxoTest.java`.

### 🐛 Achado crítico do roteiro manual: `CadastroPublicoService.criar()` nunca semeava o checklist de conduta
Executando o roteiro E2E completo (candidatura → aprovação → ativação), a ativação do médico
**nunca saía do estado bloqueado** por "Checklist de conduta incompleto" — e pior, não havia
NENHUMA tela onde criar esse checklist pela primeira vez, porque `ChecklistEditor` (tanto em
`MedicoPerfilPage.tsx` quanto na leitura do médico em `AprovacaoOnboardingPage.tsx`) só renderiza
quando `medico.checklist != null`. Causa raiz: `MedicoService.criar()` (cadastro manual,
operação/gestão) sempre chama `checklistRepo.save(new ChecklistConduta(medico.getId()))` na
criação (ver EPIC-03.2) — mas `CadastroPublicoService.criar()` (EPIC-14.2, auto-cadastro
público) nunca fazia isso, por ser um serviço espelhado mas escrito do zero. **Consequência: TODO
médico vindo do auto-cadastro público estava permanentemente impossibilitado de ser ativado.**
Esse é exatamente o tipo de gap que só aparece testando a jornada de ponta a ponta — nenhum teste
unitário isolado pegaria isso, porque cada serviço em separado se comporta corretamente (o
checklist nunca existir é um estado "válido" do ponto de vista de cada chamada individual).

**Correção:** `CadastroPublicoService` passou a receber `ChecklistCondutaRepository` no
construtor e semear `new ChecklistConduta(medico.getId())` em `criar()`, no mesmo padrão do
cadastro manual. Cobertura adicionada em `CadastroPublicoServiceTest` (verifica a chamada ao
mock) e `CadastroPublicoControllerIntegrationTest` (verifica a persistência real via
Testcontainers). Nenhuma mudança de frontend foi necessária — o `ChecklistEditor` já existente
passou a renderizar corretamente assim que o backend parou de retornar `checklist: null`.

### Mensagem de erro "requer configuração de MFA" no login é genérica para qualquer required action pendente
`AuthContext.tsx` (`login()`) mapeia QUALQUER `error_description` do Keycloak contendo
`"not fully set up"` ou `"actions"` para a mensagem fixa "Sua conta requer configuração de MFA" —
não é exclusiva de `CONFIGURE_TOTP`. Um usuário recém-criado por `createUserDesabilitado()` tem
`requiredActions: ["UPDATE_PASSWORD", "VERIFY_EMAIL"]`; mesmo depois de definir senha via
Admin API (`reset-password` com `temporary:false`, que limpa `UPDATE_PASSWORD`), o
`VERIFY_EMAIL` pendente sozinho já dispara essa mesma mensagem de "MFA" — o texto do frontend
é enganoso para depuração. Ao testar login de um médico recém-ativado sem ter passado pelo
fluxo real de e-mail, limpar manualmente via Admin API:
```bash
curl -X PUT .../admin/realms/pinsaude/users/{id} \
  -d '{"requiredActions":[],"emailVerified":true}'
```

### Contrato Clicksign — `MockClicksignAdapter` substitui o workaround via SQL direto (pós-EPIC-14.9)
A abordagem original (inserir manualmente um registro em `onboarding.contratos_assinatura` com
`status='ASSINADO'` via SQL) foi substituída por um adapter mock, no mesmo padrão de
`MockEmissaoNfseAdapter` do fiscal (`@Primary` + `@ConditionalOnProperty`):
`services/onboarding/.../adapter/MockClicksignAdapter.java`, ativado por
`clicksign.mock.enabled` (`CLICKSIGN_MOCK_ENABLED`, **default `true`** — funciona sem nenhuma
configuração extra em dev). Quando ativo, sobrepõe o `ClicksignAdapter` real e faz
`enviarContrato()` criar um registro `ENVIADO` com `documentoKey`/`signatarioKey` fake (sem chamar
a API do Clicksign) — isso desbloqueia o botão "Marcar como Assinado" (`assinarContratoManual`,
já existente na tela) que antes nunca aparecia porque `enviarContrato()` retornava 503 sem
Clicksign configurado. Fluxo completo na tela de Aprovação: clicar "Enviar Clicksign" (mock) →
"Marcar como Assinado" → se checklist/documentos/junta já estiverem OK, `verificarAtivacaoAutomatica`
ativa o médico automaticamente. Para desligar o mock e forçar o comportamento real (503 sem
Clicksign configurado): `CLICKSIGN_MOCK_ENABLED=false`. Para o checklist de conduta (já semeado na
criação desde o fix do EPIC-14.9), usar `PUT /api/medicos/{id}/checklist` diretamente se precisar
ajustar manualmente — mesmo endpoint que a tela usa.

### Roteiro de teste manual documentado em `docs/roteiros-teste/`
Novo padrão de repositório: roteiros de teste E2E ficam em `docs/roteiros-teste/<epic>.md`
(não existia essa pasta antes). Cada roteiro documenta os passos executados de verdade nesta
sessão (não um roteiro genérico) — com resultado real de cada passo e achados encontrados
durante a execução, para servir de referência de regressão em EPICs futuros que toquem o mesmo
fluxo.

---

## Tela de Usuários — gestão deve ver todos, não só quem compartilha seu cnpj_id (pós-EPIC-14.9)

### Bug: `GET /api/usuarios` filtrava pelo cnpj_id de quem está logado
`UsuarioController` é `@PreAuthorize("hasRole('gestao')")` na classe inteira — só gestão chama
esse endpoint. Mesmo assim, `KeycloakAdminService.listUsers(cnpjId)` (gestao) filtrava no
Keycloak com `q=cnpj_id:{valor}`, usando o `cnpj_id` do PRÓPRIO usuário logado. Isso só faz
sentido se cada empresa tivesse seu próprio "gestão" — não é o modelo do projeto (gestão é o
único papel cross-tenant, com bypass de RLS em todos os outros serviços). Resultado: um médico
(ou qualquer usuário) com `cnpj_id` diferente do `cnpj_id` do usuário `gestao@pinsaude.com.br`
nunca aparecia na lista, mesmo estando ativo e corretamente provisionado no Keycloak.

**Correção:** `KeycloakAdminService.listAllUsers()` (sem filtro `q`) substitui `listUsers(cnpjId)`;
`UsuarioService.listar()` (sem parâmetro) e `UsuarioController.listar()` não resolvem mais
`currentCnpjId()` para este endpoint (só `convidar()` continua precisando, pois define o `cnpj_id`
do usuário sendo criado). Um filtro novo em `UsuarioService.listar()` exclui contas sem nenhuma
role de negócio (`medico/operacao/financeiro/contabil/gestao`) — necessário porque listar TODOS os
usuários do realm agora inclui o service-account do client `pinsaude-gateway`
(`serviceAccountsEnabled: true` no `realm-export.json`), que não é um usuário gerido por essa tela.

A armadilha do PUT parcial de `attributes` zerando `firstName`/`lastName` no Keycloak 24 (achado
enquanto testava esta mesma tela) está documentada na seção seguinte, "Sincronização de cnpj_id no
Keycloak ao Atribuir Vínculo" — é onde o código do fix realmente vive (onboarding).

---

## Sincronização de cnpj_id no Keycloak ao Atribuir Vínculo (pós-EPIC-14.9)

### Sintoma: médico auto-cadastrado ativo não aparece na tela de Usuários
`GET /api/usuarios` (services/gestao) lista usuários do Keycloak filtrando por
`q=cnpj_id:{valor}`, onde `{valor}` é o **próprio `cnpj_id` de quem está logado** (não é uma
listagem cross-tenant, nem para `gestao`). Os 3 usuários seed (`medico@`, `operacao@`,
`gestao@pinsaude.com.br`) compartilham `cnpj_id: "11.222.333/0001-81"` no `realm-export.json` —
por isso só eles aparecem por padrão. Médicos de auto-cadastro (EPIC-14) nascem no Keycloak com
`cnpj_id` vazio (`KeycloakAdminService.createUserDesabilitado(..., cnpjId=null)`, correto na
criação — o médico ainda não tem vínculo com nenhuma empresa) e **nada sincronizava esse atributo
depois**, nem quando um operador atribuía manualmente um vínculo médico↔empresa. Resultado: um
médico auto-cadastrado, mesmo `ATIVO`, nunca aparecia em `/usuarios` para ninguém.

### Correção — sincroniza no primeiro vínculo, não sobrescreve depois
`MedicoService.adicionarVinculo()` agora chama `sincronizarCnpjIdKeycloak(medico, empresa)` **só
quando é o primeiro vínculo do médico** (`vinculoRepo.findByIdMedicoId(medicoId).isEmpty()` antes
do save) — vínculos adicionais com outras empresas não sobrescrevem, mesmo critério de "primeira
empresa define" já usado em `MedicoResponse.empresaId` (compat). `KeycloakAdminService` ganhou
`updateUserAttributeCnpjId(userId, cnpjId)`. Só roda se `medico.getKeycloakUserId() != null`
(médicos cadastrados manualmente, sem Keycloak vinculado pelo onboarding, não são afetados — o
deles é gerenciado só pela tela de Usuários). Falha na chamada ao Keycloak é tolerada (log apenas),
mesmo padrão de `liberarAcessoKeycloak` — não bloqueia a criação do vínculo em si.

### ⚠️ Armadilha crítica: PUT parcial só com `attributes` ZERA firstName/lastName (Keycloak 24 User Profile)
Diferente do que se poderia assumir pelo padrão já usado em `updateUserEnabled` (PUT parcial só com
`{"enabled": ...}`, que é seguro), um PUT parcial contendo **apenas** `{"attributes": {...}}`
**apaga `firstName`/`lastName`** do usuário. Confirmado empiricamente com `curl` direto na Admin
API nesta sessão — dois usuários reais tiveram o nome zerado até serem restaurados manualmente.
Causa: o realm tem User Profile habilitado (Keycloak 24) e `cnpj_id` está declarado em
`userProfileConfig.attributes` (ver seção "User Profile do Keycloak 24 bloqueia atributos
customizados") — qualquer atualização de `attributes` é tratada como submissão completa do
formulário de perfil, zerando os campos do perfil ausentes do corpo da requisição. O bug é
**específico de enviar `attributes`**, não de PUT parcial em geral.

**`updateUserAttributeCnpjId` corrigido para fazer GET antes do PUT** e reenviar
`firstName`/`lastName` no mesmo corpo:
```java
Map<String, Object> atual = restClient.get().uri(...).retrieve().body(...);
Map<String, Object> body = new LinkedHashMap<>();
body.put("firstName", atual.get("firstName"));
body.put("lastName", atual.get("lastName"));
body.put("attributes", Map.of("cnpj_id", List.of(cnpjId)));
restClient.put().uri(...).body(body)...
```
Qualquer código futuro que precise atualizar `attributes` de um usuário Keycloak neste realm deve
seguir o mesmo padrão — nunca enviar `attributes` isolado. Se encontrar um usuário com
`firstName`/`lastName` nulos no Admin Console sem explicação (consultar o nome de origem no banco:
`onboarding.medicos.nome` para médicos), essa é a causa mais provável.

### Limitação conhecida: vínculos criados antes da correção não são retroativos
Médicos que já tinham um vínculo atribuído **antes** deste fix não têm o `cnpj_id` sincronizado
automaticamente — a sincronização só dispara no evento de criação de um novo vínculo. Para um
médico legado nessa situação, remover e reatribuir o vínculo (`DELETE` + `POST
/api/medicos/{id}/vinculos`) dispara a sincronização retroativamente.

### Verificação direta via Keycloak Admin API (sem depender da tela)
Para confirmar o atributo sem logar como o usuário certo (que pode não existir em dev):
```bash
TOKEN=$(curl -s -X POST "http://localhost:8080/realms/master/protocol/openid-connect/token" \
  -d "grant_type=password&client_id=admin-cli&username=admin&password=admin" \
  | grep -o '"access_token":"[^"]*"' | cut -d'"' -f4)
curl -s "http://localhost:8080/admin/realms/pinsaude/users/{keycloakUserId}" \
  -H "Authorization: Bearer $TOKEN"
# ou simular a query exata do gestao:
curl -s -G "http://localhost:8080/admin/realms/pinsaude/users" \
  --data-urlencode "q=cnpj_id:{cnpj-da-empresa}" -H "Authorization: Bearer $TOKEN"
```

### Senha do médico auto-cadastrado — não é definida na criação
`createUserDesabilitado` cria o usuário com `requiredActions: [UPDATE_PASSWORD, VERIFY_EMAIL]` e
sem senha. O caminho de primeiro acesso é o link "Esqueceu a senha?" em `LoginPage.tsx`
(`KC_RESET_PASSWORD_URL`, fluxo nativo `reset-credentials` do Keycloak — `resetPasswordAllowed:
true` no realm) — não é um passo manual que falta fazer, é o mecanismo pretendido. Em dev, o
e-mail de redefinição cai no Mailhog (`http://localhost:8025`).

---

## Alocação de Médico a Tomadores — RLS em tabela-filha nova (EPIC-15.1)

### ⚠️ FORCE ROW LEVEL SECURITY é obrigatório em toda tabela nova do faturamento — o padrão do V17 (sem FORCE) está incorreto
Testado empiricamente ao criar `faturamento.medico_tomadores`: o app do `faturamento` conecta
como `svc_faturamento` (`application.yml`), que é o **mesmo usuário dono da tabela** (Flyway roda
com o datasource da própria aplicação). Sem `FORCE ROW LEVEL SECURITY`, o owner **bypassa a
política de RLS automaticamente** — confirmado na prática: com `ALTER TABLE ... ENABLE ROW LEVEL
SECURITY` (sem FORCE), uma query como `svc_faturamento` com `app.current_tenant` de outro tenant
ainda retornou a linha, ou seja, a política virou letra morta para o próprio serviço.

Isso significa que `tomador_grupos_faturamento`, `tomador_modalidades` e
`tomador_servicos_operacionais` (criadas na V17, EPIC-13.1) **não têm FORCE** e sofrem do mesmo
bypass — inconsistente com o padrão mais usado no schema (`producoes`, `participacoes_producao`,
`conciliacoes`, `frequencias_medicas`, `tomadores` — todas com `FORCE ROW LEVEL SECURITY`,
confirmado via `pg_class.relforcerowsecurity`). O padrão correto e testado (usado por
`participacoes_producao`/`conciliacoes`, tabelas-filhas via subquery para uma tabela pai) é:
```sql
ALTER TABLE faturamento.minha_tabela ENABLE ROW LEVEL SECURITY;
ALTER TABLE faturamento.minha_tabela FORCE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON faturamento.minha_tabela
    USING (
        COALESCE(current_setting('app.current_tenant', TRUE), '') = ''
        OR pai_id IN (SELECT id FROM faturamento.tabela_pai WHERE cnpj_id_tenant = current_setting('app.current_tenant', TRUE))
    )
    WITH CHECK (true);
```
`WITH CHECK (true)` evita bloquear o INSERT (a linha pai já existe e já pertence ao tenant no
momento da inserção — sem o problema de "USING sem WITH CHECK" de tabelas com `cnpj_id_tenant`
própria, documentado na seção de RLS do onboarding). **Nunca copiar o padrão da V17 sem adicionar
FORCE + WITH CHECK** — não corrigimos V17 retroativamente nesta task (fora de escopo), mas
qualquer nova tabela-filha do faturamento deve seguir o padrão com FORCE, não o da V17.

### Teste funcional de RLS deve simular o usuário real da aplicação, não o superuser
`docker exec ... psql -U postgres` (superuser) sempre bypassa RLS **mesmo com FORCE** — não serve
para validar isolamento. O teste correto conecta como o usuário de verdade do serviço
(`svc_faturamento`, senha em `tools/db/init.sql`) e faz `SET app.current_tenant = '...'` antes da
query, comparando tenant correto (retorna linha) vs. tenant errado (deve retornar vazio) vs. tenant
vazio (bypass esperado para gestão/portal).

### Migration de backfill funciona normalmente mesmo com FORCE ROW LEVEL SECURITY (EPIC-15.2)
Migrations Flyway rodam como `svc_faturamento` (o mesmo usuário/owner das tabelas) e **sem**
`app.current_tenant` definido na sessão. Pela policy padrão (`COALESCE(current_setting(...), '')
= ''`), sessão sem a variável definida se comporta como tenant vazio → **bypass total do RLS**,
mesmo em tabelas com `FORCE`. Ou seja: um `INSERT ... SELECT` de backfill cross-tenant dentro de
uma migration enxerga e grava linhas de **todos** os tenants normalmente — não precisa (e não deve)
setar `app.current_tenant` manualmente na migration. Confirmado ao criar `V22__backfill_medico_tomadores.sql`.

### Padrão de backfill idempotente a partir de múltiplas fontes sobrepostas
Quando o backfill precisa juntar dados de N tabelas-fonte que podem gerar a mesma combinação de
chave (ex.: o mesmo médico+tomador aparece tanto em produções quanto em frequências), usar um
`INSERT ... SELECT DISTINCT ... ON CONFLICT (colunas_unique) DO NOTHING` por fonte, na tabela de
destino já com `UNIQUE` — dispensa `UNION`/deduplicação manual entre as fontes, e a migration fica
idempotente por natureza (reexecutar os mesmos `INSERT`s não duplica nem falha).

### ⚠️ `mvn test` no faturamento NUNCA valida o mapeamento JPA contra o schema real (EPIC-15.3)
`services/faturamento/src/test/resources/application.properties` força
`spring.flyway.enabled=false` + `spring.jpa.hibernate.ddl-auto=none` com H2 em memória
(`jdbc:h2:mem:testdb`) — ou seja, a suíte de testes padrão nunca cria nem valida schema nenhum. Os
testes `@SpringBootTest` existentes (`RbacIntegrationTest`, `SecurityIntegrationTest`) só validam
autorização (401/403 antes de qualquer query tocar o banco); todo o resto da suíte usa `@Mock`
nos repositories. **Rodar `mvn test` com sucesso não prova que uma entidade JPA nova bate com o
schema real** — descoberto ao criar `MedicoTomador.java`, cuja mapeamento só foi de fato validado
apontando o teste para o Postgres local de verdade (override via `@SpringBootTest(properties =
{...})`, nunca commitado — não existe precedente de teste de repository isolado em nenhum serviço
do monorepo):
```java
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:postgresql://localhost:5433/pinsaude",
    "spring.datasource.driver-class-name=org.postgresql.Driver",
    "spring.datasource.username=svc_faturamento",
    "spring.datasource.password=faturamento_dev",
    "spring.jpa.properties.hibernate.default_schema=faturamento",
    "spring.flyway.enabled=false",   // schema já migrado de verdade, não precisa recriar
    "spring.jpa.hibernate.ddl-auto=validate"
})
@Transactional  // rollback automático — não suja o banco de dev
```
Ao escrever esse teste ad-hoc contra dados reais (tomadores já existentes por causa do `FK`),
**cuidado com dados pré-existentes** (ex.: backfill do EPIC-15.2): `findByTomadorId(tomadorReal)`
pode retornar mais linhas do que as inseridas no próprio teste — usar `medicoId` aleatório (nunca
colide com dado real) e `assertThat(lista).extracting(...).contains(...)` em vez de `hasSize(N)`
fixo quando a chave de busca é uma entidade que já tem histórico real no banco.

### ⚠️ `grep -o '"id":"[^"]*"'` conta demais em DTOs com listas aninhadas (EPIC-15.5)
Ao testar manualmente via `curl` + `grep` quantos registros um endpoint de listagem retorna,
**nunca** usar `grep -o '"id":"[^"]*"' | wc -l` em respostas cujo DTO tenha coleções aninhadas com
seu próprio campo `id` — é exatamente o caso de `TomadorResponse` (`aliquotas`, `cnaes`,
`servicos` cada um tem `id` próprio). O grep casa TODOS os `"id":"..."` da resposta inteira,
não só os do objeto de topo, inflando a contagem (chegou a mostrar 32 "tomadores" onde só
existiam 12 de verdade — quase 1h perdida investigando uma "duplicação de dados" que não
existia, incluindo reiniciar o serviço e comparar contagens via `psql` direto). **Solução:**
parsear o JSON de verdade (`node -e "JSON.parse(...).length"` ou um script `.js` no scratchpad)
para contar só os elementos do array de nível superior — nunca grep ingênuo em JSON com
estrutura aninhada desconhecida.

### Portal nunca descriptografa o CNPJ do tomador — só usa razao_social_nome/municipio (EPIC-15.6)
`GET /api/portal/tomadores` (novo endpoint, EPIC-15.6) segue o precedente já estabelecido em
`PortalService.getProducoes()` (EPIC-06.5): ao fazer `JOIN faturamento.tomadores`, só seleciona
`razao_social_nome`/`municipio` — **nunca** `cnpj_cpf_tomador_criptografado`. Descriptografar
exigiria chamar `faturamento.decrypt_sensitive(bytea, crypto_key)` via SQL nativo (a função é
`SECURITY DEFINER` e tem EXECUTE liberado para PUBLIC por padrão, então funcionaria), mas o
`services/portal` não tem `crypto.key` configurado em nenhum lugar hoje — nenhum endpoint do
portal jamais precisou do CNPJ do tomador, só do nome para exibição em listas/dropdowns. Antes de
adicionar `crypto.key` ao portal só para isso, confirmar que a tela realmente precisa mostrar o
CNPJ (não precisou até agora).

### Teste manual do portal — resolver o medico_id real primeiro, evita massa de dados fake
Para testar `GET /api/portal/tomadores` (ou qualquer endpoint que dependa de alocações reais),
buscar o `medico_id` de `onboarding.medicos` pelo e-mail do usuário de teste
(`medico@pinsaude.com.br`) e checar `faturamento.medico_tomadores` para esse ID — o backfill do
EPIC-15.2 normalmente já populou vínculos reais o suficiente para testar sem precisar criar dado
fake. `SELECT id FROM onboarding.medicos WHERE email = '...'` seguido de `SELECT * FROM
faturamento.medico_tomadores WHERE medico_id = '<id>'`.

### Teste pré-existente quebrado no portal — corrigido no Extrato por lançamento
`PortalMedicoControllerTest.extrato_semImplementacao_retornaListaVazia` falhava desde o EPIC-06.4.
Foi substituído por `extrato_comRoleMedico_retornaLancamentosComStatus` quando o extrato passou a
ser por lançamento (seção "Extrato do Portal por Lançamento" abaixo).

### ⚠️ `ProducaoService` nunca teve testes unitários antes do EPIC-15.7
Ao adicionar a validação de bloqueio em `ProducaoService.criar()`, descobri que **não existia
nenhum arquivo de teste** para esse serviço (`ProducaoController`/`ProducaoService` são código do
EPIC-04.4, bem antigo) — nenhum `ProducaoServiceTest.java` em lugar nenhum do módulo. Criado
`producao/ProducaoServiceTest.java` cobrindo a nova validação (médico não alocado → 422, médico
alocado → sucesso, múltiplos participantes com um não alocado → 422) mais alguns testes de
sanidade do caminho já existente (tomador inexistente → 404, valor total zero → 400). **Não é
cobertura completa do serviço** (cálculo de preview, listagem com filtros, etc. continuam sem
teste) — só o suficiente para validar com segurança a mudança desta task. Sinalizado aqui para
quem for ampliar a cobertura no futuro.

### Validação de bloqueio vale para TODAS as roles que podem criar produção, incluindo `medico`
`POST /api/producoes` aceita `hasAnyRole('operacao','gestao','medico')` — o médico pode lançar a
própria produção diretamente (não só via portal). Testado manualmente com token real de médico:
tentar criar produção com um `medicoId` (dele mesmo ou de terceiro) não alocado ao tomador
retorna 422 igual para qualquer role, sem bypass — confirma o requisito do plano ("sem bypass por
papel") na prática, não só na intenção do código.

### Teste manual do cenário crítico do backfill — médico com histórico real não pode ficar bloqueado
Antes de validar o bloqueio, testei o caso mais importante: um médico **real** (`medico@pinsaude.com.br`,
já com 11 alocações vindas do backfill do EPIC-15.2) consegue criar uma **nova** produção no mesmo
tomador onde já tem histórico → 201 normalmente. Esse é exatamente o cenário que o backfill existe
para proteger — se esse teste falhasse, seria sinal de que o backfill não rodou ou está incompleto
no ambiente.

### `FrequenciaService.criar()` — ordem das validações importa ao testar manualmente (EPIC-15.8)
A ordem é: (1) duplicidade `medico+setor+competência` (409) → (2) setor existe (404) → (3) setor
pertence ao tomador informado (422) → (4) médico alocado ao tomador (422). Ao testar manualmente o
cenário 3 (setor de outro tomador) reusando o mesmo médico+setor+competência de um teste anterior,
a checagem de duplicidade (1) dispara primeiro e mascara a validação que se quer testar — retorna
409 em vez do 422 esperado, parecendo (por engano) que a nova validação não está funcionando.
Sempre usar uma competência nova a cada cenário de teste manual deste endpoint.

---

## E-mails Nativos do Keycloak em Inglês — Faltava Internacionalização no Realm

### Sintoma: "Reenviar Convite" (tela de Usuários) envia e-mail em inglês, genérico
`UsuarioService.reenviarConvite()`/`convidar()` (services/gestao) chamam
`KeycloakAdminService.sendInvitationEmail()`, que aciona o endpoint nativo do Keycloak
`PUT /users/{id}/execute-actions-email` — o Keycloak quem renderiza e envia esse e-mail (não é
um template Thymeleaf nosso), usando seu tema `email` embutido. Sem internacionalização habilitada
no realm, o Keycloak sempre usa o locale padrão do tema (inglês): assunto "Update Your Account",
corpo "Your administrator has just requested...". Mesmo problema afeta o e-mail nativo de "Esqueci
minha senha" (`resetPasswordAllowed`, acionado pelo link `KC_RESET_PASSWORD_URL`/`primeiroAcessoUrl`)
e o de verificação de e-mail — todos usam o mesmo tema `email` do Keycloak.

### Correção — habilitar internacionalização com pt-BR (sem precisar de tema customizado)
O Keycloak 24 já traz traduções pt-BR embutidas no tema base `email` (mensagens como
`executeActionsSubject`/`executeActionsBody`, `passwordResetSubject`/`Body` etc. já têm bundle
`messages_pt_BR.properties` no tema padrão) — não foi necessário criar um tema customizado nem
montar volume novo no container. Bastou habilitar i18n no realm, em `tools/keycloak/realm-export.json`:
```json
"internationalizationEnabled": true,
"supportedLocales": ["pt-BR"],
"defaultLocale": "pt-BR",
```
Como o projeto é 100% em português, `supportedLocales` só tem `pt-BR` — não precisa de seletor de
idioma nem lógica de detecção. Resultado confirmado no Mailhog: assunto muda de "Update Your
Account" para "Atualização de conta", corpo inteiro traduzido.

### Aplicar em um Keycloak já rodando (sem esperar reimport do realm)
`--import-realm` no `docker-compose.yml` só importa o `realm-export.json` na **criação** do realm
— não reaplica em um realm que já existe (o caso comum em dev, onde o container já rodou antes).
Para aplicar imediatamente sem recriar o container/volume, usar a Admin API direto:
```bash
TOKEN=$(curl -s -X POST "http://localhost:8080/realms/master/protocol/openid-connect/token" \
  -d "grant_type=password&client_id=admin-cli&username=admin&password=admin" \
  | grep -o '"access_token":"[^"]*"' | cut -d'"' -f4)
curl -s -X PUT "http://localhost:8080/admin/realms/pinsaude" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"internationalizationEnabled": true, "supportedLocales": ["pt-BR"], "defaultLocale": "pt-BR"}'
```

### ⚠️ Achado adicional: `updateUserAttributeCnpjId` ainda zerava o `email` do usuário
Investigando por que "Reenviar Convite" retornava `400 "User email missing"` para médicos que já
tinham passado pela sincronização de `cnpj_id` (ver seção "Sincronização de cnpj_id no Keycloak"),
descobri que a correção anterior daquele bug (reenviar `firstName`/`lastName` no mesmo PUT que
`attributes`) era **incompleta** — o Keycloak 24 com User Profile trata QUALQUER PUT com
`attributes` como submissão completa do formulário de perfil, e `email` também é um campo desse
formulário. A correção anterior só reenviava `firstName`/`lastName`, então `email` continuava
sendo zerado silenciosamente. Dois usuários reais (`Fernando Costa Nardi`, `Dr. Roberto Almeida
Costa`) ficaram sem e-mail no Keycloak por causa disso — restaurados manualmente via Admin API.

**Correção definitiva:** `KeycloakAdminService.updateUserAttributeCnpjId()` (onboarding) agora faz
GET da representação **completa** do usuário e copia tudo para o corpo do PUT, sobrescrevendo só
`attributes` — em vez de escolher campos a dedo (`firstName`, `lastName`), que é frágil a qualquer
novo campo que o Keycloak passe a gerenciar no futuro:
```java
Map<String, Object> atual = restClient.get().uri(...).retrieve().body(...);
Map<String, Object> body = new LinkedHashMap<>(atual);
body.put("attributes", Map.of("cnpj_id", List.of(cnpjId)));
restClient.put().uri(...).body(body)...
```
Essa é a lição geral: **qualquer PUT parcial para `/admin/realms/{realm}/users/{id}` que inclua
`attributes` deve sempre partir de um GET completo e sobrescrever só o campo desejado** — nunca
montar o corpo do zero escolhendo campos manualmente.

---

## Tema Customizado de E-mail do Keycloak — Branding Pin Saúde (pós-EPIC-14.9)

### De i18n pt-BR (texto correto) para tema visual (logo, cor, card) — dois problemas diferentes
Habilitar `internationalizationEnabled`/pt-BR (seção anterior) resolveu o **idioma** dos e-mails
nativos do Keycloak, mas o layout continuava sendo o HTML mínimo do tema `base` (`<html><body>
<#nested></body></html>`, sem nenhum estilo) — bem diferente dos e-mails Thymeleaf do onboarding
(`templates/email/*.html`, com header azul, card branco centralizado e rodapé). Corrigido criando
um tema de e-mail customizado (`tools/keycloak/themes/pinsaude/email/`) com `parent=base` no
`theme.properties` — herda todos os templates de conteúdo (`executeActions.ftl`,
`password-reset.ftl`, `email-verification.ftl` etc.), só sobrescrevendo:

1. **`html/template.ftl`** — o macro `emailLayout` que TODOS os templates de conteúdo chamam via
   `<@layout.emailLayout>...</@layout.emailLayout>`. Sobrescrever só este arquivo já aplica o
   header azul (`#02A9F7`) + "Pin Saúde" + subtítulo, o card branco centralizado (`width:600`,
   `border-radius`, `box-shadow`) e o rodapé cinza claro a **todos** os e-mails nativos de uma vez
   — sem precisar duplicar cada template de conteúdo individualmente.
2. **`messages/messages_pt_BR.properties`** — sobrescreve só as chaves `*BodyHtml`
   (`executeActionsBodyHtml`, `passwordResetBodyHtml`, `emailVerificationBodyHtml`) para trocar o
   link `<a href="{0}">texto</a>` simples por um botão de CTA estilizado (`<table><tr><td
   style="background:#02A9F7;border-radius:8px;"><a href="{0}" style="...">Texto →</a></td></tr>
   </table>`), consistente com os botões dos e-mails Thymeleaf. As versões plaintext e os assuntos
   continuam herdados do tema base (já corretos em pt-BR). **`kcSanitize` (o sanitizador do
   Keycloak sobre o HTML de `msg()`) permite `style` inline em `table`/`td`/`a`** — testado e
   confirmado, o botão azul renderiza corretamente no Mailhog, não foi preciso usar CSS externo.
3. `"emailTheme": "pinsaude"` no realm (`realm-export.json` + aplicado via Admin API na sessão).

### Descobrindo a estrutura de templates do tema `base` sem documentação local
Os `.ftl`/`.properties` do tema padrão não existem como arquivos soltos — vêm empacotados dentro
de `/opt/keycloak/lib/lib/main/org.keycloak.keycloak-themes-<versão>.jar` dentro do container. Sem
`jar`/`unzip` disponíveis no container (imagem mínima), o caminho usado foi:
```powershell
docker cp pinsaude-keycloak:/opt/keycloak/lib/lib/main/org.keycloak.keycloak-themes-24.0.5.jar ./kc-themes.jar
```
e então extrair localmente (`unzip` no Git Bash funciona direto, já que um `.jar` é um `.zip`) para
inspecionar `theme/base/email/html/*.ftl` (estrutura/macros) e `theme/base/email/messages/
messages_pt_BR.properties` (textos e nomes/ordem exata dos parâmetros `{0}`, `{1}`... de cada
`msg(...)`, que **variam por template** — `executeActionsBodyHtml` tem 5 parâmetros
`(link, linkExpiration, realmName, requiredActionsText, linkExpirationFormatter(...))` enquanto
`passwordResetBodyHtml`/`emailVerificationBodyHtml` têm só 4, sem `requiredActionsText`).

### Aplicar tema customizado num Keycloak já rodando (sem recriar o container)
Igual à seção de i18n: `--import-realm` não reaplica em realm já existente, e um volume novo no
`docker-compose.yml` só é montado na **criação** do container. Para testar imediatamente:
```powershell
docker exec pinsaude-keycloak mkdir -p /opt/keycloak/themes/pinsaude/email/html /opt/keycloak/themes/pinsaude/email/messages
docker cp tools/keycloak/themes/pinsaude/email/theme.properties pinsaude-keycloak:/opt/keycloak/themes/pinsaude/email/theme.properties
docker cp tools/keycloak/themes/pinsaude/email/html/template.ftl pinsaude-keycloak:/opt/keycloak/themes/pinsaude/email/html/template.ftl
docker cp tools/keycloak/themes/pinsaude/email/messages/messages_pt_BR.properties pinsaude-keycloak:/opt/keycloak/themes/pinsaude/email/messages/messages_pt_BR.properties
```
Depois setar `emailTheme` via Admin API (`PUT /admin/realms/pinsaude` com `{"emailTheme":
"pinsaude"}`) — Keycloak em modo `start-dev` não cacheia temas/templates, então o efeito é
imediato, sem reiniciar o container. Para um container **recriado do zero** (`docker compose up`
depois desta mudança), o volume `./tools/keycloak/themes/pinsaude:/opt/keycloak/themes/pinsaude:ro`
já monta os arquivos automaticamente e o `emailTheme` já vem do `realm-export.json`.

### Onde estender no futuro (novos tipos de e-mail nativo do Keycloak)
Qualquer novo fluxo que dispare e-mail nativo do Keycloak (ex.: `email-verification-with-code`,
eventos de segurança como `event-update_password.ftl`) já herda automaticamente o layout
`template.ftl` — só precisa de uma entrada nova em `messages_pt_BR.properties` se quiser o botão de
CTA estilizado; sem override, o texto plaintext do tema `base` (já em pt-BR) continua funcionando,
só sem o botão colorido.

---

## E-mail de Ativação — Faltava no Caminho de Auto-ativação (pós-EPIC-14.9)

### Bug: `verificarAtivacaoAutomatica()` nunca disparava o e-mail "MEDICO_ATIVADO"
`MedicoService.ativar()` (botão manual "Ativar Médico") sempre chamou
`notificacaoService.notificarMedicoAtivado(medico)`. `verificarAtivacaoAutomatica()` (disparada
por `assinarContratoManual()` e `atualizarJuntaComercial()`/webhook Clicksign — o caminho que
médicos de auto-cadastro efetivamente percorrem, já que eles nunca passam pelo botão manual)
**nunca fazia essa chamada**. Resultado: todo médico auto-cadastrado ativado automaticamente virava
`ATIVO` silenciosamente, sem nenhum e-mail de boas-vindas — só descoberto testando o fluxo completo
(nenhum teste unitário cobria essa lacuna porque cada caminho de ativação era testado
isoladamente). Corrigido adicionando a mesma chamada em `verificarAtivacaoAutomatica()`.

### E-mail "MEDICO_ATIVADO" não tinha instrução de primeiro acesso — só o médico auto-cadastro precisa
Mesmo com o e-mail disparado, o botão "Acessar meu Portal" simplesmente linkava para
`http://localhost:3000` — inútil para um médico de auto-cadastro, que não tem senha nenhuma
definida (`createUserDesabilitado` nunca passa por `sendInvitationEmail`/`execute-actions-email` do
Keycloak, que só existe no `KeycloakAdminService` do **gestao**, usado no convite manual). A
`NotificacaoService.notificarMedicoAtivado()` (onboarding) passou a montar e incluir
`primeiroAcessoUrl` no `dados` do e-mail — o mesmo link nativo `reset-credentials` do Keycloak
usado por `KC_RESET_PASSWORD_URL` no frontend, construído a partir de
`KeycloakAdminProperties.serverUrl()/realm()` + client hardcoded `"pinsaude-web"` (duplicado do
frontend, já que o e-mail é montado sem acesso ao build do frontend). Incluído **sempre**, mesmo
para médicos cadastrados manualmente via convite do gestao (que já têm senha) — inofensivo, só uma
alternativa de redefinição de senha a mais, evita ter que diferenciar por `origemCadastro`.
Template `medico-ativado.html` ganhou uma seção destacada "🔑 Primeiro acesso?" com botão "Definir
minha senha →" antes do CTA "Acessar meu Portal".

### Testando localmente: médicos antigos podem não ter `checklist_conduta` (pré-fix EPIC-14.9)
Médicos de auto-cadastro criados **antes** do fix de seeding do checklist (EPIC-14.9) não têm
linha em `onboarding.checklist_conduta` e a tela de Aprovação não mostra nenhum editor para criá-la
retroativamente (`ChecklistEditor` só renderiza quando `medico.checklist != null`). Para destravar
um médico legado desses em teste manual, inserir direto via SQL:
```sql
INSERT INTO onboarding.checklist_conduta
  (medico_id, numero_conselho_verificado, registros_disciplinares, processos_medicos, verificado_por, verificado_em)
VALUES ('<medico-id>', true, true, true, 'teste-manual', now());
```
Médicos criados após o fix já nascem com essa linha automaticamente — não precisam desse workaround.

---

## Alocação de Médico a Tomadores — Frontend `tomadoresApi.ts` (EPIC-15.9)

### Branches de backend paralelas mescladas em `main` entre a criação e a execução da task
A task 15.9 (frontend) depende de 15.4/15.5 (backend), mas as 3 tasks foram criadas como branches
irmãs (`feature/pinsaude-15.3/15.4/15.5`), cada uma a partir de `main`, e não sequencialmente uma
sobre a outra. No momento em que a 15.9 começou a ser codada, `feature/pinsaude-15.9` (criada
alguns dias antes, também a partir de `main`) estava **desatualizada**: as PRs #106/#107/#108
(15.3/15.4/15.5) só foram mescladas em `main` minutos antes desta sessão. Sem atualizar a branch
local, o arquivo `tomadoresApi.ts` estaria sendo escrito às cegas, sem o contrato real do backend
disponível no working tree (nenhuma classe `MedicoTomador*` existia localmente até o merge).
**Lição:** antes de implementar uma task de frontend que "depende de" tasks de backend, sempre
conferir com `gh pr list --state all` se as dependências já foram de fato mescladas em `main` —
não confiar apenas no status do ClickUp ("ready to deploy" pode significar só "aprovado, PR aberta
mas não mesclada", como era o caso de 15.6/15.7/15.8 nesta mesma EPIC) — e rodar
`git merge origin/main` (ou rebase) na branch de trabalho antes de escrever qualquer código que
consuma esse contrato.

### Contrato `MedicoTomadorResponse` — sem envelope, snake→camel automático
`GET/POST /api/tomadores/{id}/medicos` retornam `{ medicoId, tomadorId, createdAt }` (sem
`id` do vínculo em si — só as duas FKs + timestamp). O tipo `MedicoTomador` no frontend espelha
exatamente esse shape. `POST` aceita `{ medicoId }` no body (schema `MedicoTomadorRequest`,
`@NotNull UUID medicoId`) e retorna `201 Created` com o mesmo shape do GET.
`DELETE /api/tomadores/{id}/medicos/{medicoId}` retorna `204 No Content` — sem corpo, mapeado por
`handleResponse` que já trata `res.status === 204` retornando `undefined as T`.

### `listar(q?, medicoId?)` — extensão por query param opcional, 100% compatível com chamadas existentes
A assinatura de `tomadoresApi.listar()` ganhou um segundo parâmetro opcional `medicoId?: string`,
que popula `?medicoId=<uuid>` via `URLSearchParams` só quando presente. Como todos os 7 call sites
existentes (`TomadoresPage`, `ProducaoNovaPage`, `FrequenciasPage`, `FechamentoPage`,
`ProducoesPage`, `PortalProducaoNovaPage`, `PortalFrequenciaPage`) chamam `listar()` sem argumentos,
a mudança não quebra nenhum consumidor — confirmado com `tsc --noEmit` + build de produção limpos.
O consumo real desse filtro (telas passando `medicoId` de fato) é escopo de 15.13/15.14/15.15/15.16,
fora desta task.

---

## Alocação de Médico a Tomadores — Frontend `portalApi.ts` (EPIC-15.10)

### Descrição da task no ClickUp ficou desatualizada em relação ao contrato real do backend
A task 15.10 (criada em 2026-07-24, antes de 15.6 ser codada) especificava o tipo
`TomadorPortal { id, razaoSocial, cnpj, municipio }` — mas o `TomadorPortalResponse` (EPIC-15.6,
mesclado em `main` dias depois) **nunca inclui `cnpj`**: `PortalService.getTomadoresDoMedico()`
retorna só `{ id, razaoSocial (razao_social_nome), municipio }`, exatamente pela decisão já
documentada em "Portal nunca descriptografa o CNPJ do tomador" (seção EPIC-15.6 acima) — o portal
não tem `crypto.key` configurado e nunca precisou expor o CNPJ do tomador em nenhuma tela. Segui o
contrato real do backend (conferido lendo `TomadorPortalResponse.java`/`PortalService.java`
diretamente), não a descrição da task, e omiti o campo `cnpj` do tipo `TomadorPortal` no frontend.
**Lição geral (reforça a de EPIC-15.9):** descrições de task no ClickUp são escritas no momento do
planejamento e podem ficar desatualizadas assim que a implementação de uma dependência (mesmo já
concluída) toma uma decisão diferente da prevista — sempre validar contra o código-fonte real da
dependência, nunca só contra o texto da task.

### `getTomadoresAlocados()` — GET simples, sem paginação nem filtro
`GET /api/portal/tomadores` (`hasRole('medico')`, resolve o médico via e-mail do JWT, mesmo padrão
de todos os outros endpoints do portal) retorna a lista completa de tomadores alocados ao médico
logado, ordenada por `razao_social_nome` no próprio SQL — sem paginação, sem query params. O método
no frontend segue o padrão mais simples já usado por `getPerfil()`/`getVinculosEmpresa()` (fetch
direto, sem `URLSearchParams`).

---

## Seção "Tomadores Associados" em MedicoPerfilPage.tsx (EPIC-15.11)

### Reuso de `listar(medicoId)` da EPIC-15.9 em vez de `listarMedicos` — evita N+1
A descrição da task citava `tomadoresApi.listarMedicos/adicionarMedico/removerMedico` como a API
consumida, mas `listarMedicos(tomadorId)` lista médicos de **um** tomador — não serve para "listar
tomadores de **um** médico" sem fazer um loop `listarMedicos` por tomador do tenant (N+1). A forma
correta e já existente para essa direção é `tomadoresApi.listar(q?, medicoId?)` (extensão da
EPIC-15.5/15.9): uma chamada com `medicoId` retorna só os tomadores já alocados, outra sem filtro
retorna todos (para montar o combo de "Adicionar"). `adicionarMedico(tomadorId, medicoId)` e
`removerMedico(tomadorId, medicoId)` continuam sendo os únicos usados para mutação, exatamente como
a task previa.

### Espelhamento exato do padrão "Empresas Associadas" — inclusive a ausência de padrão de estado por página
Estado (`todosTomadores`/`tomadoresAlocados`/`addTomadorId`/`addingTomador`/`removingTomadorId`/
`tomadorError`), efeito de carga (dentro do mesmo `useEffect` que já buscava o médico) e handlers
(`handleAdicionarTomador`/`handleRemoverTomador`) replicam 1:1 a estrutura já usada para
`empresas`/`vinculo*` — incluindo o update otimista da lista local após sucesso da API (sem
refetch), que é o padrão já estabelecido nesta página. `canEdit` (`isGestao || isOperacao`)
substitui `isGestao` sozinho, e não há a regra de "não remover o último vínculo" (perguntado
explicitamente na task — diferente do `vinculo` médico↔empresa do onboarding).

### `formatDocumentoTomador` — helper duplicado localmente, não exportado do TomadoresPage.tsx
`TomadoresPage.tsx` já tem uma função idêntica (`formatDocumento`) mas não exportada — replicada
localmente em `MedicoPerfilPage.tsx` como `formatDocumentoTomador` em vez de exportar/importar,
seguindo o mesmo precedente já estabelecido no projeto (funções helper pequenas e específicas de
tela não são extraídas para um módulo compartilhado só por aparecerem em duas páginas).

### Teste manual ponta-a-ponta confirmou o gating de permissão sem alteração de código
Testado ao vivo: como `operacao`, adicionar um tomador (`HAPVIDA ASSISTENCIA MEDICA S.A.`) e
remover, cada ação confirmada com reload de página (não é só estado otimista — persiste no
backend). Como `medico`, a mesma URL (`/medicos/{id}`) é acessível (rota SPA não bloqueia por
role) mas renderiza **somente leitura**: sem select "Adicionar tomador...", sem botão "Adicionar",
sem ícone de remover em nenhuma linha — `canEdit=false` já cobre tudo automaticamente, sem
nenhuma lógica extra necessária. Zero erros no console em ambos os cenários.

### Dado de seed com tomador duplicado (mesmo CNPJ, 2 linhas) — não é bug desta task
Ao testar com o médico `medico@pinsaude.com.br` (mesmo dos testes de EPIC-15.7/15.8), a lista de
"Tomadores Associados" mostra "SECRETARIA DA SAUDE DO ESTADO DO CEARA" duas vezes (mesmo CNPJ
`07.954.571/0001-04`). São dois registros de `tomadores` distintos (IDs diferentes) do backfill de
dados de teste, não uma duplicação introduzida pelo frontend nem pelo backend do EPIC-15.5/15.9 —
o filtro de duplicidade do backend é por `(tomador_id, medico_id)`, não por CNPJ. Não corrigido
(dado de ambiente de dev, fora do escopo desta task) — sinalizado para quem for mexer em seed de
tomadores no futuro.

---

## `tools/scripts/start-infra.ps1` sem BOM UTF-8 quebra o parser do Windows PowerShell 5.1

### Sintoma
`.\tools\scripts\start-infra.ps1` falha com `A cadeia de caracteres não tem o terminador: "` e
`'}' de fechamento ausente` em linhas que, abertas em qualquer editor, parecem perfeitamente
válidas (ex.: `Write-Host "  Mailhog     : http://localhost:8025"`).

### Causa
O arquivo estava salvo em UTF-8 **sem BOM** (confirmado com
`[System.IO.File]::ReadAllBytes($path)` — primeiros 3 bytes não eram `EF BB BF`). O Windows
PowerShell 5.1 (`powershell.exe`, diferente do PowerShell 7/`pwsh`) só interpreta um arquivo
`.ps1` como UTF-8 se ele tiver o BOM explícito; sem BOM, o parser usa o codepage ANSI ativo do
sistema para decodificar o arquivo. Os caracteres multi-byte do script (`✅`, `⚠️`, acentos como
`á`/`ã`/`ç`, o em-dash `—`) viram sequências de bytes inválidas nesse codepage, e a corrupção
resultante confunde o tokenizer do PowerShell — não necessariamente na mesma linha do caractere
especial, o que torna a mensagem de erro enganosa (aponta para uma linha "normal" mais adiante).

### Solução
Regravar o arquivo com BOM UTF-8 explícito, preservando o conteúdo:
```powershell
$path = "tools\scripts\start-infra.ps1"
$content = [System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8)
$utf8Bom = New-Object System.Text.UTF8Encoding($true)
[System.IO.File]::WriteAllText($path, $content, $utf8Bom)
```
Isso força o PowerShell 5.1 a reconhecer o arquivo como UTF-8 independente do codepage do sistema.
**Qualquer novo `.ps1` com acentos/emojis neste repositório deve ser salvo com BOM UTF-8** — bash
(`cat`/`file`) lê o arquivo normalmente sem BOM, então esse tipo de bug só aparece ao executar de
verdade no PowerShell do Windows, nunca em uma revisão de código feita fora dele.

---

## `TomadorMedicosModal.tsx` — visão inversa de "Tomadores Associados" (EPIC-15.12, opcional)

### `MedicoTomador` não tem nome do médico — join client-side com `medicosApi.listar()`
`tomadoresApi.listarMedicos(tomadorId)` retorna só `{ medicoId, tomadorId, createdAt }` (sem nome/
CRM). Para exibir "Dr. Fulano — CRM 12345/SP" no modal, é preciso um segundo fetch com
`medicosApi.listar(0, 1000)` e montar um `Map<string, Medico>` por `id` no client — mesmo padrão
já usado no `MedicoPerfilPage.tsx` (EPIC-15.11) para resolver nome de tomador a partir do
`MedicoTomador`, só que na direção oposta.

### `GET /api/medicos` não inclui a role `medico` — fallback silencioso obrigatório
Diferente de `GET /api/tomadores` (`hasAnyRole('operacao','gestao','financeiro','contabil',
'medico')`), o endpoint `GET /api/medicos` do onboarding **não** libera a role `medico`
(`hasAnyRole('gestao','operacao','financeiro','contabil')`). Como a rota SPA `/tomadores` é
alcançável por navegação direta de URL por qualquer role autenticada (mesmo achado do EPIC-15.11
— rotas do React Router não são bloqueadas por papel, só os elementos condicionais dentro da
página), um usuário `medico` que abrir o modal `TomadorMedicosModal` dispara um 403 nessa segunda
chamada. A troca é sempre feita com `.catch(() => [] as Medico[])` (nunca deixar propagar) —
com `todosMedicos` vazio, o componente já tem um fallback nativo (`medico?.nome ?? a.medicoId`)
que exibe o UUID cru em vez de travar o modal ou lançar erro no console. Testado ao vivo: logado
como `medico`, o modal abre normalmente mostrando o UUID; logado como `operacao`, mostra o nome
completo + CRM/UF normalmente. Zero erros de console em ambos os cenários.

### Botão do modal fica visível para todos os papéis — só os controles internos são gated
Igual ao ícone `Layers` (grupos de faturamento) já existente em `TomadoresPage.tsx`, o novo botão
"Médicos alocados" (ícone `Stethoscope`) aparece na linha de qualquer tomador independente de
`canWrite` — é o modal que decide, internamente, se mostra os controles de adicionar/remover
(`canWrite = isOperacao || isGestao`, já calculado na página e repassado como prop). Não há
necessidade de esconder o botão em si: um usuário só-leitura abrindo o modal vê a lista, sem
nenhuma opção de mutação.

---

## Filtro por médico em ProducaoNovaPage.tsx (EPIC-15.13)

### Fluxo real da tela é invertido em relação à leitura literal da task — filtro reage ao(s) participante(s), não o contrário
A tela pede o Tomador **antes** da lista de Participantes (médicos). A task descrevia "ao trocar o
médico selecionado, refazer `tomadoresApi.listar(medicoId)`" — implementado exatamente assim, mas
o efeito reage à lista completa de médicos já escolhidos em **todos** os participantes (chave
derivada `medicoIdsSelecionados`), não a um único médico isolado. Sem médico nenhum selecionado,
`tomadoresDisponiveis` cai no array completo já carregado no mount (comportamento anterior
preservado); assim que o primeiro participante ganha um médico, o combo de Tomador já filtra.

### Produção multi-médico — interseção via N chamadas paralelas, não client-side filtering do array já carregado
Para `N` médicos distintos selecionados nos participantes, o efeito dispara `N` chamadas
`tomadoresApi.listar(undefined, medicoId)` em paralelo (`Promise.all`) e computa a interseção por
`id` (`primeira.filter(t => resto.every(lista => lista.some(x => x.id === t.id)))`) — não reaproveita
o array `tomadores` (carregado uma vez, sem filtro, no mount) porque esse array não carrega a
informação de qual tomador pertence a qual médico; só o endpoint filtrado por `medicoId` tem essa
informação. Testado ao vivo com 2 médicos reais (`Medico Teste`: 11 tomadores; `Fulano de tal`: 1
tomador) — a interseção reduziu corretamente para exatamente o 1 tomador em comum, confirmando que
o algoritmo de interseção funciona mesmo em cenários altamente assimétricos.

### Tomador já selecionado que "sai" da interseção não é limpo automaticamente — só um aviso
Se o usuário seleciona um Tomador e depois adiciona um segundo participante cujo médico não está
alocado a esse tomador, a seleção **não é apagada** (evita surpreender o usuário limpando um campo
que ele já preencheu) — em vez disso, aparece um aviso amarelo "Atenção: o tomador selecionado não
está alocado a todos os médicos participantes." A validação definitiva (422) já existe no backend
desde a EPIC-15.7; este aviso é só uma dica de UX antes do submit, não uma trava client-side.
Testado ao vivo: o aviso apareceu corretamente no cenário de interseção quase vazia.

### `tomadorObj`/`servicosDisponiveis`/preview fiscal continuam usando o array `tomadores` completo, nunca o filtrado
O array filtrado (`tomadoresDisponiveis`) só alimenta as opções do `Autocomplete` de Tomador. Todo
o resto do formulário que precisa dos dados completos de um tomador já selecionado (CNAEs, serviços
vinculados, cálculo fiscal) continua consultando `tomadores` (a lista completa carregada uma vez no
mount) — nunca o array filtrado, que pode nem conter o tomador já selecionado no cenário de
interseção vazia descrito acima.

### Ambiente de teste sem o serviço `fiscal` (porta 8081) rodando — preview fiscal e combo de empresa vazios
Nesta sessão de teste manual só `faturamento`(8082)/`onboarding`(8085)/`gateway`(8090)/`web`(3000)
estavam de pé — sem o serviço `fiscal` nem dados de `empresas` no ambiente, o card de "Cálculo
Fiscal da Nota" nunca resolve e o select de "Empresa Emissora" fica vazio. Isso é uma limitação do
ambiente de teste (fora do escopo desta task, que só mexe no filtro de tomador por médico) — não
uma regressão introduzida por esta mudança; confirmado que o restante do formulário (tomador,
CNAE, serviço, participantes, valores, total) funciona normalmente até o ponto em que dependeria
desses dois pré-requisitos ausentes.

---

## Filtro por médico em FrequenciasPage.tsx (EPIC-15.14)

### Fluxo mais simples que EPIC-15.13 — 1 médico só, sem interseção
Diferente de `ProducaoNovaPage.tsx` (múltiplos participantes/médicos por produção), o modal
"Nova Frequência Médica" tem um único campo Médico (a frequência é sempre de 1 médico + 1 setor +
1 competência). O filtro do combo de Tomador é então uma única chamada
`tomadoresApi.listar(undefined, medico.id)` reagindo a `medico?.id`, sem necessidade do algoritmo
de interseção de N chamadas paralelas criado na EPIC-15.13. Mesmo padrão de hint/aviso (mensagem
informativa quando o filtro está ativo + aviso amarelo se o tomador já selecionado não estiver
mais na lista filtrada, sem limpar o campo automaticamente).

### `Dropdown` genérico deste arquivo não suporta prop `loading` — sem indicador de carregamento
Diferente do `Autocomplete` de `ProducaoNovaPage.tsx` (que já tinha suporte a `loading` com ícone
`Loader2`), o `Dropdown<T>` genérico usado em `FrequenciasPage.tsx` não tem essa prop. Como a
chamada de filtro é uma única requisição (não N em paralelo), o delay é imprescindível mas
pequeno o suficiente para não precisar de spinner — mantido minimalista, sem adicionar a prop ao
componente compartilhado só para este caso (evita expandir a superfície de um componente usado
em várias outras chamadas de `Dropdown` nesta mesma tela — médico, tomador, setor, modalidade).

### Teste manual confirmou exclusão correta de um vínculo já removido em sessão anterior (EPIC-15.11)
Testado com o médico `Medico Teste` (11 tomadores alocados) — o combo de Tomador do modal de nova
frequência mostrou exatamente os 11 tomadores esperados, **sem** o "HAPVIDA ASSISTENCIA MEDICA
S.A." que havia sido adicionado e depois removido durante os testes manuais da EPIC-15.11. Confirma
que o filtro lê o estado real e atual da tabela `medico_tomadores`, não uma versão em cache.

---

## Filtro no Portal — PortalProducaoNovaPage.tsx (EPIC-15.15)

### `TomadorPortal` (EPIC-15.10) não tem `cnaes`/`servicos` — usado só como safelist de IDs, não como fonte dos dados
A task pedia para usar `portalApi.getTomadoresAlocados()` no lugar de `tomadoresApi.listar()`, mas
o tipo `TomadorPortal { id, razaoSocial, municipio }` é deliberadamente enxuto (decisão de
privacidade da EPIC-15.6/15.10 — portal nunca expõe CNPJ do tomador) e **não carrega** `cnaes`
nem `servicos`, que o formulário já usava para auto-selecionar CNAE/serviço quando o tomador tem
cadastro específico. Trocar o tipo por completo quebraria essa funcionalidade existente (CNAE
sumiria sempre, serviço nunca mais auto-selecionaria).

**Solução híbrida:** buscar as duas fontes em paralelo — `tomadoresApi.listar()` (shape completo,
já usado antes) e `portalApi.getTomadoresAlocados()` (a safelist de IDs alocados ao médico) — e
filtrar o array completo pelos IDs alocados:
```typescript
const idsAlocados = new Set(alocados.map(a => a.id))
setTomadores(t.filter(tom => idsAlocados.has(tom.id)))
```
Isso fecha o gap de UX (médico só vê tomadores onde atua) **sem** perder a lógica de CNAE/serviço
por tomador já existente — o componente `SearchDropdown`/lógica de `servicosDisponiveis` continuam
inalterados, só o array de entrada agora vem filtrado.

### Estado vazio explícito quando o médico não tem nenhum tomador alocado
Antes desta mudança, um médico sem nenhuma alocação via **todos** os tomadores do tenant no combo
— o gap mais crítico apontado pelo usuário. Agora, `tomadores.length === 0` renderiza um aviso
laranja substituindo o campo ("Você ainda não está alocado a nenhum tomador. Entre em contato com
o time operacional...") em vez de um dropdown vazio e confuso — mesmo padrão visual já usado para
"Nenhuma empresa vinculada" (`empresas.length === 0`) alguns campos abaixo.

### Teste manual confirmou a correção do gap crítico com dados reais
Logado como `medico@pinsaude.com.br` (Medico Teste, 11 tomadores alocados) em
`/portal/producao/nova`: o combo de Tomador mostrou exatamente os 11 tomadores alocados —
**sem** o "HAPVIDA ASSISTENCIA MEDICA S.A." (não alocado) — confirmando que antes desta mudança
esse médico veria também o HAPVIDA e qualquer outro tomador do tenant. Selecionar
"SECRETARIA DA SAUDE DO ESTADO DO CEARA" continuou auto-selecionando CNAE (3 opções) e Serviço
(único, "4.01 — Medicina e biomedicina") normalmente — confirma que a lógica híbrida preserva
100% da funcionalidade de CNAE/serviço por tomador. Preview de valor (85%/15%) calculou
corretamente. Zero erros de console.

### Ambiente de teste precisou do `services/portal` (porta 8087) — não estava rodando por padrão
Diferente das tasks anteriores desta EPIC (que só precisavam de faturamento/onboarding/gateway),
esta é a primeira tela cujo teste manual depende do `services/portal`. Sessão anterior só tinha
web/faturamento/onboarding/gateway/keycloak de pé — precisou subir `services/portal` via
`mvn -f services/portal/pom.xml spring-boot:run` antes de testar.

---

## Filtro no Portal — PortalFrequenciaPage.tsx (EPIC-15.16)

### Duas coleções de tomadores necessárias — histórico precisa do array completo, formulário não
Diferente da EPIC-15.15, esta tela usa `tomadores` para **dois** propósitos distintos:
1. `FrequenciaCard` resolve o nome do tomador de cada frequência já lançada via
   `tomadores.find(t => t.id === freq.tomadorId)` — precisa do array **completo**, sem filtro,
   porque uma frequência antiga pode referenciar um tomador do qual o médico **já foi desalocado**
   (o vínculo pode ter sido removido depois que a frequência foi criada). Filtrar esse array
   quebraria a exibição do nome em frequências históricas, mostrando "—" em vez do nome real.
2. `NovaFrequenciaModal` precisa do array **filtrado**, restrito aos tomadores atualmente
   alocados — esse é o gap de UX real que a task pede para fechar.

**Solução:** duas states separadas — `tomadores` (completo, alimenta `FrequenciaCard` via
`tomadoresSorted`) e `tomadoresAlocados` (filtrado por `portalApi.getTomadoresAlocados()`,
alimenta só `NovaFrequenciaModal` via `tomadoresAlocadosSorted`). Mesma técnica híbrida da
EPIC-15.15 (buscar `tomadoresApi.listar()` completo + `portalApi.getTomadoresAlocados()` como
safelist de IDs, filtrar client-side), mas aqui com o cuidado extra de **não** substituir a
única fonte de dados por uma versão filtrada — precisava de duas.

### Este arquivo é código duplicado de `FrequenciasPage.tsx` (EPIC-15.14) — mesmo padrão de fix
A própria descrição da task já apontava isso ("`Dropdown<T>` local, código hoje duplicado de
`FrequenciasPage.tsx`"). O fix de UI (estado vazio laranja quando `tomadores.length === 0`) segue
exatamente o mesmo texto/estilo já usado na EPIC-15.14/15.15 — mantém consistência visual entre
as 3 telas de lançamento (admin Produção, admin Frequência, Portal Produção, Portal Frequência)
que já compartilham esse mesmo padrão de aviso.

### Teste manual — ordenação alfabética expôs a ausência do HAPVIDA de forma mais visível
Com `tomadoresAlocadosSorted` (ordenado por `razaoSocialNome`), a ausência do tomador não-alocado
fica visualmente óbvia: a lista pula de "CLINICA VIDA SAUDAVEL" direto para "HOSPITAL NOSSA SRA
APARECIDA" — "HAPVIDA" (que alfabeticamente ficaria entre os dois) simplesmente não aparece.
Confirmado ao vivo com `Medico Teste` (11 tomadores alocados, sem HAPVIDA) — mesmo padrão de teste
das EPICs 15.11/15.14/15.15. Setor Operacional habilitou normalmente após selecionar o tomador
(dependência de `listarGrupos(tomador.id)` intacta — só precisa do `.id`, não do shape completo).
Zero erros de console.

---

## Testes e Roteiro Manual E2E do EPIC-15 (EPIC-15.17)

### Épico com TDD incremental — a task final de "testes" não precisou de nenhum teste novo
Diferente do EPIC-14 (onde a 14.9 descobriu um gap real — checklist nunca semeado), o EPIC-15
já tinha 100% da cobertura automatizada exigida pelos critérios de aceite implementada nas
próprias tasks de backend (15.3 `TomadorServiceTest`, 15.7 `ProducaoServiceTest`, 15.8
`FrequenciaServiceTest`, 15.6 `PortalMedicoControllerTest`). A 15.17 rodou tudo de novo
(`node tools/scripts/mvn-test.js services/faturamento` → 140/140; `services/portal` → 9/10,
a falha é a `extrato_semImplementacao_retornaListaVazia` já conhecida desde EPIC-06.4/14/15.6)
e escreveu o roteiro manual, sem precisar adicionar nenhum teste novo. **Lição:** quando cada
task de backend do épico já inclui sua própria cobertura de teste (prática já estabelecida no
projeto), a task final de "testes" vira validação de integração ponta-a-ponta, não a primeira
oportunidade de testar — não assumir que sempre haverá gaps grandes tipo EPIC-14.9.

### Testar bloqueio 422 em 3 roles via curl+JWT direto é mais rápido e confiável que via browser
Para confirmar "sem bypass por papel" (operação/gestão/médico recebem 422 igual ao tentar
criar Produção/Frequência com médico não alocado), obter token real via ROPC do Keycloak e
chamar o endpoint direto pelo gateway é muito mais rápido e determinístico que repetir 3 logins
completos no browser:
```bash
TOKEN=$(curl -s -X POST "http://localhost:8080/realms/pinsaude/protocol/openid-connect/token" \
  -d "grant_type=password&client_id=pinsaude-web&username=$USER&password=test123" | \
  node -e "let d='';process.stdin.on('data',c=>d+=c);process.stdin.on('end',()=>console.log(JSON.parse(d).access_token))")
curl -s -w "HTTP %{http_code}\n" -X POST "http://localhost:8090/api/producoes" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d "$BODY"
```
Um `medicoId` sintético (UUID aleatório nunca inserido em `medico_tomadores`) serve tão bem
quanto um médico real não-alocado para testar o bloqueio — não precisa existir em
`onboarding.medicos`, já que `faturamento` não tem FK cruzada (mesmo padrão já usado nos testes
unitários de `ProducaoServiceTest`/`FrequenciaServiceTest`).

### Verificação cruzada de contagem do backfill — `medico_tomadores` deve ser ≥ combinações históricas
Para validar que o backfill (EPIC-15.2) e as alocações adicionadas depois cobrem o histórico
real, comparar a contagem total de `medico_tomadores` com o número de combinações **distintas**
médico+tomador em `participacoes_producao`/`producoes` e em `frequencias_medicas` — a primeira
deve ser sempre `>=` a soma das segundas (nunca poderia ser menor, ou médicos com histórico
ficariam bloqueados). `GROUP BY medico_id` na mesma tabela também serve para auditoria rápida
de quantos tomadores cada médico tem alocado, sem precisar abrir a UI.

### Aba do Chrome trava de forma recorrente após uso prolongado — abrir aba nova é o workaround
Ao longo de toda a EPIC-15, a mesma aba usada por múltiplas tasks eventualmente para de
responder a `find`/`screenshot` (`"Page still loading (executeScript waited 45000ms for
document_idle)"`), mesmo com a página aparentemente carregada e o console respondendo
normalmente — sintoma consistente com o processo de renderização da aba ficando preso após
muitas navegações/logins consecutivos na mesma sessão de automação. `tabs_create_mcp` para
uma aba nova e login do zero sempre resolve — não vale a pena tentar recuperar a aba travada.

---

## Checklist de Conduta editável também na Aprovação (pós-EPIC-15)

### `ChecklistEditor` extraído de `MedicoPerfilPage.tsx` para componente compartilhado
A tela de Aprovação (`AprovacaoOnboardingPage.tsx`) mostrava o Checklist de Conduta em modo
somente-leitura — só era possível marcar os 3 itens no perfil do médico (`MedicoPerfilPage.tsx`),
obrigando o operador a navegar entre as duas telas para concluir a aprovação. `ChecklistEditor`
(antes uma função local em `MedicoPerfilPage.tsx`) foi extraído para
`apps/web/src/components/ChecklistEditor.tsx` e importado nas duas páginas — sem duplicar a
lógica de dirty-check/save/cancel. O wrapper visual (`mt-6 pt-6 border-t`) usado no perfil do
médico ficou no local de uso (`MedicoPerfilPage.tsx`), não no componente, porque a Aprovação já
envolve o checklist num card próprio (`border rounded-xl p-4`) — o componente compartilhado não
assume nenhum wrapper externo.

### `canEdit` sempre `true` na Aprovação — não existe view somente-leitura nessa tela
Diferente do perfil do médico (onde `canEdit = isGestao || isOperacao`, pensado para o caso do
próprio médico visualizar seu perfil sem poder editar), `DetalhePanel` em
`AprovacaoOnboardingPage.tsx` só é renderizado para quem já passou pelo gate
`canAccess = isOperacao || isGestao` da página — não há cenário de acesso somente-leitura. Por
isso `<ChecklistEditor canEdit ... />` é passado sem condicional nenhuma.

### `onSaved` do componente devolve só o checklist — a página componente é quem funde no estado do médico
A assinatura de `ChecklistEditor` retorna `onSaved(updated: Checklist)`, não o `Medico` inteiro
(o endpoint `atualizarChecklist` só retorna o sub-recurso). Cada página consumidora funde esse
retorno no seu próprio estado: `MedicoPerfilPage.tsx` faz
`setMedico(m => m ? { ...m, checklist: updated } : m)`; `AprovacaoOnboardingPage.tsx` (que não
guarda o médico selecionado num `useState` próprio dentro de `DetalhePanel`, e sim recebe via
prop `medico` + callback `onRefresh(updated: Medico)`) faz
`onRefresh({ ...medico, checklist: updated })` — reaproveitando o mesmo `onRefresh` que já
atualiza a lista lateral e o `checklistOk`/`prontoPraAtivar` usados no card "Requisitos para
Ativação", sem precisar de um refetch.

---

## Ocultar Tomadores com Faturamento por Grupo em Nova Produção (PINSAUDE-13.11)

### Regra de negócio: tomador com grupo ativo não gera produção manual
Um tomador com `tomador_grupos_faturamento` ativo (EPIC-13.1/13.8) tem sua produção gerada
exclusivamente pelo fluxo Frequência Médica → Fechamento por Grupo, que agrega os itens de
frequência por grupo/médico. Lançar produção manualmente (`POST /api/producoes`) para esse
tomador cria uma segunda produção não relacionada ao fechamento, duplicando/conflitando com o
valor que o Fechamento por Grupo geraria depois. A regra vale para **todas** as roles que podem
criar produção (`operacao`, `gestao`, `medico`), sem bypass — mesmo padrão "sem bypass por papel"
já usado na alocação médico↔tomador (EPIC-15.7).

### `TomadorResponse.temGrupoFaturamento` — campo computado, sem endpoint novo
Em vez de criar um endpoint dedicado ou um query param `semGrupoFaturamento`, `TomadorResponse`
(bare record, sem `from()` — construído manualmente em `TomadorService.toResponse()`) ganhou um
campo boolean `temGrupoFaturamento`, calculado com
`grupoRepo.existsByTomadorIdAndAtivoTrue(t.getId())` — reaproveitando o repositório já injetado
no service para `listarGrupos`/`criarGrupo`. Segue o mesmo padrão de N+1 já aceito nesse método
para `aliquotas`/`cnaes`/`servicos` (uma query extra por tomador em `toResponse`, sem batch— ver
nota já existente sobre isso no service) — não vale a pena introduzir batch-loading só para um
boolean quando o método já paga esse custo para 3 outras coleções.

### `ProducaoService.criar()` — novo check antes do loop de médico alocado
```java
if (grupoRepo.existsByTomadorIdAndAtivoTrue(req.tomadorId())) {
    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
        "Tomador possui faturamento por grupo configurado. Lance a produção pelo Fechamento por Grupo.");
}
```
Posicionado logo após carregar `tomador`/`servico` (que lançam 404) e antes do loop de
`medicoTomadorRepo.existsByTomadorIdAndMedicoId` (422 de médico não alocado, EPIC-15.7) — um
tomador-level gate deve vir antes de qualquer checagem por participante. `TomadorGrupoFaturamentoRepository`
foi injetado como 6º parâmetro do construtor de `ProducaoService`; testes com `@InjectMocks`
só precisam adicionar `@Mock TomadorGrupoFaturamentoRepository grupoRepo` — como o Mockito
retorna `false` por padrão para métodos boolean não stubados, nenhum teste existente quebrou.

### Frontend — filtro aplicado no ponto de montagem da lista, não em um novo estado
`ProducaoNovaPage.tsx`: `tomadoresDisponiveis` (já existente, EPIC-15.13 — interseção por médico
alocado) ganhou `.filter(t => !t.temGrupoFaturamento)` na mesma linha, e um hint estático
(`existeTomadorComGrupo = tomadores.some(t => t.temGrupoFaturamento)`) explica a ausência só
quando há pelo menos um tomador excluído no tenant. `PortalProducaoNovaPage.tsx`: mesmo filtro
adicionado ao `.filter(...)` que já restringia por tomador alocado ao médico (EPIC-15.15) — uma
única linha, sem estado novo.

### ⚠️ Achado ao testar manualmente — tomador duplicado (mesmo CNPJ) já documentado em EPIC-15.11 serviu de teste natural
Ao tentar validar o filtro no navegador, "SECRETARIA DA SAUDE DO ESTADO DO CEARA" aparecia no
combo de Tomador mesmo após eu confirmar (via modal "Grupos de Faturamento") que ela tinha um
grupo ativo. Investigando via `fetch('/api/tomadores?q=SECRETARIA')` no console, havia **dois**
registros com o mesmo nome/CNPJ (o duplicado de dado de seed já documentado na seção EPIC-15.11
do CLAUDE.md) — um com `temGrupoFaturamento: true` (corretamente ausente do combo) e outro com
`false` (corretamente presente). Não é um bug desta task; serviu como confirmação de que o filtro
diferencia corretamente registros por `id`, não por nome — sinalizado aqui para quem for investigar
comportamento parecido no futuro sem lembrar do duplicado.

---

## Associação Tomador ↔ Empresa Pin (PINSAUDE-13.12)

### Nova tabela `faturamento.tomador_empresas` — mesmo padrão de `medico_tomadores` (EPIC-15.1)
Tomador nunca era vinculado a uma empresa Pin específica — ao criar Produção/Nota, o operador
escolhia a empresa emissora manualmente toda vez, e não havia como saber "quais tomadores cada
empresa Pin atende" para relatórios futuros. Migration `V23__create_tomador_empresas.sql`
replica exatamente o padrão de `V21__create_medico_tomadores.sql`: `FORCE ROW LEVEL SECURITY`
obrigatório (app conecta como `svc_faturamento`, dono da tabela), `WITH CHECK (true)` para não
bloquear o INSERT, `empresa_id` sem FK (Empresa é entidade do onboarding, outro schema/serviço —
mesmo motivo de `producoes.empresa_id`/`medico_tomadores.medico_id`), `UNIQUE(tomador_id,
empresa_id)` permite N empresas por tomador (requisito explícito: "deve ser possível adicionar
mais de uma empresa Pin ao tomador").

### Duplo propósito do vínculo — DTO embutido no `TomadorResponse` **e** endpoints dedicados
Diferente de `medicos`/`grupos`/`modalidades`/`setores` (só endpoints dedicados, nunca embutidos
em `TomadorResponse`), `empresas` aparece nos dois lugares:
1. **Embutido** — `TomadorResponse.empresas: List<TomadorEmpresaResponse>`, calculado em
   `toResponse()` via `empresaTomadorRepo.findByTomadorId(t.getId())` (mesmo padrão de N+1 já
   aceito nesse método para `aliquotas`/`cnaes`/`servicos`/`temGrupoFaturamento` — uma query
   extra por tomador, sem batch). Necessário porque o frontend precisa saber, para CADA tomador
   já carregado na tela de Nova Produção, quais empresas estão vinculadas — sem isso seria um
   fetch extra por tomador (N+1 client-side) só para popular o auto-select.
2. **Endpoints dedicados** (`GET/POST/DELETE /api/tomadores/{id}/empresas`) — para o modal de
   gestão (`TomadorEmpresasModal.tsx`) e para o filtro `GET /api/tomadores?empresaId=` (relatórios
   futuros "quais tomadores pertencem à empresa X"), mesmo padrão de `?medicoId=` (EPIC-15.5).

`TomadorService.buscar(String q, UUID medicoId)` virou um overload que delega para
`buscar(q, medicoId, null)` — evita quebrar as 8 chamadas de teste existentes com 2 argumentos.

### Auto-seleção da Empresa Emissora em Nova Produção — mesmo padrão de CNAE/Serviço (EPIC-04.4)
`ProducaoNovaPage.tsx`: `empresasDisponiveis` restringe o combo às empresas vinculadas ao tomador
selecionado (fallback pro catálogo completo quando o tomador não tem vínculo — maioria dos casos
hoje). Auto-seleciona quando há exatamente 1 vínculo; limpa a seleção manual anterior só quando o
tomador TEM vínculos e a seleção atual não está entre eles (nunca limpa quando o tomador não tem
nenhum vínculo, para não quebrar o fluxo de seleção manual pré-existente — diferente do CNAE, que
é campo opcional e pode ser limpo sem problema, `empresaId` é obrigatório).

**Não confundir com o auto-select pré-existente por `cnpj_id` do JWT:** antes desta task já
existia um auto-select de empresa **ao carregar a página** (linhas ~424-431), tentando casar
`user.cnpj_id` do JWT logado com o CNPJ de alguma empresa — histórico de EPIC-04.4, roda **antes**
de qualquer tomador ser selecionado. Os dois mecanismos coexistem sem conflito porque o novo só
age depois que `tomador?.id` muda (dependência do `useEffect`); mas ao testar manualmente, um
tomador cuja empresa vinculada coincide com a do JWT (mesmo CNPJ) torna os dois mecanismos
indistinguíveis no resultado final — testar a restrição de **opções do `<select>`** (contagem de
`<option>`), não só o valor selecionado, para confirmar que o novo filtro está de fato ativo.

### ⚠️ Achado (não corrigido nesta task): `operacao` recebe 403 em `GET /api/empresas`
`EmpresaController` (onboarding) tem `@PreAuthorize("hasRole('gestao')")` **a nível de classe**
— nenhum método libera `operacao`, nem o `GET` de listagem. Isso significa que `ProducaoNovaPage.tsx`
(acessível a `operacao`) sempre teve o combo "Empresa Emissora" **vazio** para esse papel: a
chamada já tinha um fallback silencioso (`.catch(() => ({ content: [] ... }))`) que mascara o 403
como "nenhuma empresa cadastrada". Descoberto ao testar esta task como `operacao` — o combo
aparecia vazio mesmo tendo 3 empresas cadastradas no tenant. Não corrigido aqui por estar fora do
escopo (bug pré-existente, não introduzido por esta mudança) — sinalizado para abrir como bug de
produção separado. Contornado nesta sessão testando como `gestao`, que tem acesso normal.

---

## Modal "Editar Tomador" com Abas no Desktop (PINSAUDE-13.13)

### Problema: modal `size="lg"` (max-w-lg, 512px) com formulário longo empilhado verticalmente
`TomadorFormModal.tsx` tinha ~9 seções (Tipo, Documento, Dados básicos, Contato e Endereço,
Retenções na Fonte, Alíquotas Diferenciadas, CNAEs, Serviços) todas empilhadas num único scroll
vertical dentro de um modal estreito — no mobile isso é o layout correto (bottom sheet, tela
cheia), mas no desktop sobrava muito espaço horizontal não aproveitado e o formulário ficava
"espremido" e muito longo para rolar.

### Solução: abas só no desktop, mobile continua com tudo empilhado — via CSS puro, sem duplicar JSX
Em vez de renderizar duas árvores de DOM diferentes (mobile vs desktop), cada grupo de seções
("Identificação", "Contato e Endereço", "Fiscal", "CNAEs e Serviços") é envolvido numa única
`<div>` cuja classe alterna entre `'flex flex-col gap-5'` (aba ativa — sempre visível) e
`'flex flex-col gap-5 sm:hidden'` (aba inativa — visível só abaixo do breakpoint `sm` porque
`sm:hidden` é `min-width`, então nunca ativa no mobile). A barra de abas em si usa `hidden
sm:flex` (o inverso — só aparece no desktop). Resultado: no mobile, todos os grupos ficam com
`display:flex` o tempo todo (independente do estado `aba`, que é irrelevante lá porque a barra
de abas nem aparece) — comportamento anterior 100% preservado; no desktop, só o grupo da aba
ativa aparece. Mesmo padrão `hidden sm:X` / `X sm:hidden` já usado em todo o resto do projeto
(inclusive no próprio `Modal.tsx`, que já faz bottom-sheet mobile vs dialog centralizado desktop
dessa forma) — não foi inventado um mecanismo novo.

```tsx
function abaClass(key: Aba): string {
  return aba === key ? 'flex flex-col gap-5' : 'flex flex-col gap-5 sm:hidden'
}
// ...
<div className="hidden sm:flex gap-1 p-1 bg-ds-input rounded-xl border border-ds-border">
  {ABAS.map(({ key, label }) => <button onClick={() => setAba(key)} ...>{label}</button>)}
</div>
<div className={abaClass('identificacao')}>{/* Tipo, Documento, Dados básicos */}</div>
<div className={abaClass('contato')}>{/* Contato e Endereço */}</div>
<div className={abaClass('fiscal')}>{/* Retenções + Alíquotas Diferenciadas */}</div>
<div className={abaClass('servicos')}>{/* CNAEs + Serviços LC116 */}</div>
```

### Modal `size` sobe de `lg` (512px) para `2xl` (768px) — sem efeito visual no mobile
`libs/frontend/src/components/Modal.tsx` já é responsivo por natureza: no mobile, `w-full` sempre
vence porque a viewport é mais estreita que qualquer `max-w-*`; o `size` só importa a partir do
breakpoint onde `sm:p-4` entra em ação (desktop). Trocar `size="lg"` por `size="2xl"` (mesmo valor
já usado em `TomadorGruposModal.tsx`) alarga o modal só no desktop, sem tocar no mobile.

### Botões "Ações" (Cancelar/Salvar) ficam fora de qualquer aba — sempre visíveis
Intencional: o rodapé com os botões de submit não está dentro de nenhum `abaClass(...)`, então
aparece em qualquer aba/tamanho de tela — o usuário nunca precisa navegar até uma aba específica
só para salvar ou cancelar.

### Auto-troca de aba na validação — evita erro "invisível" numa aba não ativa
`validate()` só valida `cnpjCpf`/`razaoSocialNome`, ambos na aba "Identificação". Se a validação
falhar enquanto o usuário está em outra aba (ex.: preencheu CNAEs primeiro), `setAba('identificacao')`
é chamado dentro do próprio `validate()` para garantir que o erro fique visível assim que o submit
falha — sem esse auto-switch, o `<Alert>`/mensagens de erro ficariam escondidas atrás de `sm:hidden`.

### Reset da aba ativa ao trocar de tomador (ou abrir "Novo Tomador")
`setAba('identificacao')` foi adicionado ao mesmo `useEffect` que já reseta form/alíquotas/CNAEs/
serviços quando a prop `tomador` muda — evita abrir o modal de um tomador novo já numa aba que não
é a primeira (resíduo de uma edição anterior na mesma sessão do componente).

---

## Empresas Pin consolidado no Modal de Tomador (PINSAUDE-13.14)

### De modal separado + ícone próprio para 5ª aba do TomadorFormModal
A associação Tomador ↔ Empresa Pin (EPIC-13.12) nasceu como um modal dedicado
(`TomadorEmpresasModal.tsx`), aberto por um ícone próprio na tela de Tomadores — mesmo padrão de
`TomadorGruposModal`/`TomadorMedicosModal`. Assim que o modal de cadastro/edição ganhou abas
(EPIC-13.13), o usuário pediu pra consolidar ali, sem precisar de mais um ícone. `TomadorEmpresasModal.tsx`
foi **deletado** (não sobrou nenhum outro consumidor) e sua lógica foi portada como 5ª aba
("Empresas Pin") dentro de `TomadorFormModal.tsx`, seguindo o mesmo padrão de duas fontes
(pendente no cadastro, imediato na edição) já usado por CNAEs/Serviços no mesmo arquivo.

### Funciona em cadastro E edição — lista pendente igual a CNAEs/Serviços
Diferente do modal antigo (que só existia para tomador já persistido, `tomador: Tomador` sem
`| null` nas props), a aba dentro do form precisa suportar `tomador === null` (Novo Tomador).
Replicado o padrão exato já usado por `pendingCnaes`/`pendingServicos`: `pendingEmpresas:
PendingEmpresa[]` acumula vínculos localmente até o `handleSubmit` criar o tomador, e só então
`tomadoresApi.adicionarEmpresa(id, ...)` é chamado pra cada pendente. Na edição, cada
adicionar/remover já dispara a API na hora (padrão idêntico ao das outras seções).

### `vinculadas` inicializado direto de `tomador.empresas` — sem fetch extra
Como `TomadorResponse.empresas` já vem embutido na resposta de `GET /api/tomadores` (decisão da
EPIC-13.12, exatamente pra evitar esse tipo de fetch adicional), a aba não precisa de nenhuma
chamada própria pra carregar os vínculos existentes — `setVinculadas(tomador.empresas ?? [])` no
mesmo `useEffect` que já reresseta form/CNAEs/serviços ao trocar de tomador. Só o catálogo
completo de empresas (`todasEmpresas`, pro combo de "adicionar") precisa de fetch, carregado uma
vez no mount junto com `catalogoServicos`.

### Ícone "Empresas Pin vinculadas" removido de `TomadoresPage.tsx` (mobile + desktop)
Os dois blocos de botões de ação (card mobile e linha de tabela desktop) tinham o ícone
`Building2` chamando `setEmpresasTomador(t)`. Removidos junto com o state `empresasTomador`, o
import de `TomadorEmpresasModal` e o bloco de render condicional do modal — a gestão de empresas
agora só existe dentro do fluxo de Editar/Novo Tomador.

---

## Grid Estilo Planilha para Adicionar Plantões (PINSAUDE-13.15)

### Problema: lançar vários plantões era 1 formulário → salvar → reabrir, repetido N vezes
`PlantaoFormPanel` (painel de "Novo Plantão" em `FrequenciasPage.tsx`) só lançava um plantão por
vez — o usuário reportou que preencher uma frequência inteira (várias datas) era muito repetitivo.
Pediu algo "como uma planilha do Excel": uma coluna de dia, uma coluna de modalidade (select) e
uma coluna de ocorrência, navegável por Tab — só no desktop, mobile continua como está.

### Novo `PlantaoGridPanel` — várias linhas, cada uma persistida via `adicionarItem` individual
Componente novo (não reaproveita `PlantaoFormPanel`) com uma tabela HTML de `<input type="date">`
+ `<select>` + `<input type="text">` por linha — **Tab funciona nativamente** sem nenhum JS extra,
porque são elementos de formulário reais em ordem de DOM (mesmo princípio de qualquer form HTML).
Começa com 6 linhas vazias (`criarLinhasVazias(6)`), com botão "+ Adicionar linha" pra quem precisar
de mais. Ao clicar "Adicionar Plantões", itera as linhas com `dataExecucao` e `modalidadeId`
preenchidos e chama `frequenciasApi.adicionarItem` uma vez por linha (sequencial, não em paralelo)
— **não existe endpoint de criação em lote no backend**, nem foi criado um; o grid só melhora a
ergonomia do preenchimento no frontend.

### Falha parcial não duplica no retry — linhas já salvas somem da grade
Se uma chamada falhar no meio do loop (ex.: 3ª de 5 linhas), as linhas já persistidas são removidas
do estado local (`restantes`) antes do erro ser exibido — clicar "Adicionar Plantões" de novo só
reenvia o que ainda não foi salvo, sem duplicar as 2 primeiras. Implementado com um array `restantes`
copiado antes do loop, removendo cada linha bem-sucedida por `key`, e só substituindo `rows` por
`restantes` no `catch`.

### Desktop vs mobile — dois componentes montados, um escondido por CSS (mesmo padrão de EPIC-13.13)
```tsx
<div className="hidden sm:block">
  <PlantaoGridPanel freqId={freq.id} tomadorId={freq.tomadorId} onSaved={handleAddGrid} onCancel={...} />
</div>
<div className="sm:hidden">
  <PlantaoFormPanel tomadorId={freq.tomadorId} onSave={handleAdd} onCancel={...} />
</div>
```
Mesma técnica já usada em `TomadorFormModal.tsx` (EPIC-13.13): os dois ficam montados, CSS decide
qual aparece. Custo aceito: ambos chamam `tomadoresApi.listarModalidades` de forma independente
(pequena duplicação de fetch), mas evita qualquer lógica de detecção de viewport em JS.

### Fora de escopo, deliberadamente: `PlantaoFormPanel` de edição e Portal do Médico
Só o formulário de **adicionar** foi trocado — editar um plantão (`editandoId`) continua sendo o
`PlantaoFormPanel` de 1 linha, sem grid (editar é sempre uma linha, não tem o mesmo problema de
repetição). `PortalFrequenciaPage.tsx` tem uma cópia própria de `PlantaoFormPanel` (código
duplicado, já documentado antes) — mantida como estava, porque o médico lançando o próprio plantão
individual não tem o mesmo padrão de uso em massa que motivou o pedido do grid na tela de operação.

### Tab na última linha também adiciona linha nova (refinamento pós-13.15)
Cliente pediu que, além do botão "+ Adicionar linha", dar Tab a partir do campo Ocorrência da
**última** linha já adicione e foque a próxima — fluxo 100% por teclado, sem precisar soltar o Tab
para clicar no botão. Implementado com um `useRef<number | null>` (`focarProximaLinha`) que guarda
a `key` da linha recém-criada; um `useEffect` com dependência `[rows]` faz o `querySelector`
por `input[data-row-key="${key}"][data-field="dia"]` e chama `.focus()` assim que a linha nova
já estiver no DOM, depois zera o ref. Funciona porque a `key` da nova linha é gerada de forma
síncrona (contador `plantaoRowKey++` no module scope) **antes** do `setRows`, então não há
stale-closure entre o clique/Tab e o `useEffect`:
```tsx
function handleOcorrenciaKeyDown(e: React.KeyboardEvent<HTMLInputElement>, rowKey: number) {
  const isUltimaLinha = rows[rows.length - 1]?.key === rowKey
  if (e.key === 'Tab' && !e.shiftKey && isUltimaLinha) {
    e.preventDefault()
    addRow(true) // true = foca a nova linha via o ref acima
  }
}
```
Tab em qualquer linha que **não** seja a última continua com o comportamento nativo do browser
(vai para a próxima linha), sem `preventDefault` — só a última linha aciona o auto-add. O botão
"Remover linha" (ícone de lixeira) já tinha `tabIndex={-1}` desde a 13.15, então continua fora da
ordem de Tab e não interfere nesse fluxo.

### Validação de modalidade obrigatória no grid — bloqueia o submit e destaca a linha (refinamento pós-13.15)
Antes, `handleSalvarTodos` filtrava silenciosamente as linhas incompletas
(`rows.filter(r => r.dataExecucao && r.modalidadeId)`) — uma linha com dia preenchido mas sem
modalidade selecionada era simplesmente ignorada, sem nenhum aviso, dando a falsa impressão de que
"não tinha nada pra salvar ali". Corrigido: uma linha é considerada **"em uso"** quando tem
`dataExecucao` OU `ocorrencia` preenchidos; se alguma linha em uso estiver sem `modalidadeId`, o
submit é bloqueado e a mensagem `"Selecione a modalidade em N linha(s) destacada(s)..."` aparece,
com o `<select>` daquela(s) linha(s) ganhando borda vermelha (`linhasSemModalidade: Set<number>`
guarda as `key`s). O destaque some assim que o usuário seleciona uma modalidade naquela linha
(`updateRow` remove a key do set quando `patch.modalidadeId` é truthy) ou remove a linha
(`removeRow` também limpa o set).

**Armadilha corrigida junto:** o botão "Adicionar Plantões" ficava com `disabled={qtdPreenchidas
=== 0}` — que usa o mesmo critério de linha **completa** (dia + modalidade). Isso significa que,
com só uma linha parcialmente preenchida (dia sem modalidade) e nenhuma outra completa, o botão
ficava desabilitado e o clique nunca disparava a validação — o usuário ficaria sem nenhum feedback.
Criado um segundo derivado, `linhasEmUso` (mesmo critério de "em uso" da validação, mas incluindo
`modalidadeId` também), e o `disabled` do botão passou a usar `linhasEmUso === 0` — `qtdPreenchidas`
continua servindo só pro texto do botão ("Adicionar N Plantões").

---

## Paginação dos Plantões no Modal de Frequência (PINSAUDE-13.16)

### Problema: tabela de itens sem paginação deixava o modal gigantesco
`PainelFrequencia` (modal de detalhe da Frequência Médica) listava todos os `freq.itens` numa
única tabela sem paginação — frequências com muitos plantões lançados (dezenas de linhas) faziam
o modal crescer demais, exigindo scroll extenso e prejudicando a leitura dos dados.

### Implementação — mesmo padrão de paginação já usado na lista principal da página
Reaproveitado o padrão já estabelecido no `FrequenciasPage` (lista de frequências, `page`/
`pageSize`/`totalPages` com botões `Anterior`/`Próximo` do `@pinsaude/ui`), mas aplicado à lista
de itens dentro do modal, com `ITENS_POR_PAGINA = 5` (constante de módulo):
```tsx
const [itemPage, setItemPage] = useState(0)
useEffect(() => { setItemPage(0) }, [freq.id])   // reseta ao abrir outra frequência

const totalItemPages = Math.max(1, Math.ceil(freq.itens.length / ITENS_POR_PAGINA))
const itemPageAtual  = Math.min(itemPage, totalItemPages - 1)
const itensPaginados = freq.itens.slice(itemPageAtual * ITENS_POR_PAGINA, (itemPageAtual + 1) * ITENS_POR_PAGINA)
```
A tabela mapeia `itensPaginados` em vez de `freq.itens` diretamente. Os controles
(Anterior/Próximo + "X / Y") só aparecem quando `totalItemPages > 1` — com poucos itens (≤5), só
o texto "Exibindo N de N plantões" é exibido, sem botões.

### `itemPageAtual` clampado no render evita depender de `useEffect` para corrigir overflow
Em vez de um `useEffect` adicional para "clampar" a página quando um plantão é removido e a
página atual fica fora do range (ex.: estava na última página com 1 item e esse item foi
removido), `itemPageAtual` já é derivado com `Math.min(itemPage, totalItemPages - 1)` a cada
render — a página nunca aparece fora do intervalo válido, mesmo que o state bruto `itemPage`
temporariamente guarde um valor mais alto. Simplicidade equivalente ao padrão de reset explícito
já usado na lista principal (`setPage(0)` a cada mudança de filtro), sem precisar espalhar
chamadas de clamp em `handleRemove`/`handleAdd`/`handleEdit`.

### Fora de escopo: grid de adição (`PlantaoGridPanel`) e painel de edição
A paginação afeta só a tabela de leitura dos plantões já lançados. O grid de adicionar vários
plantões de uma vez (PINSAUDE-13.15) e o painel de edição de um plantão continuam operando sobre
`freq.itens` completo (edição busca o item por `id` na lista inteira, não na página atual) — sem
nenhuma alteração nesses fluxos.

---

## Modalidades com Horas Livres e Tipo Mensal (PINSAUDE-13.17)

### Novo campo `tipo` — PLANTAO (padrão) vs MENSAL, com turno/horário/horas condicionais
A tabela de preços (`faturamento.tomador_modalidades`) só suportava um modelo: turno
(DIURNO/NOTURNO) + horário (texto livre) + horas, todos `NOT NULL`. Cliente pediu duas coisas:
(1) modalidades com quantidade de horas livre (ex: "Diária 10h", "Diarista 20h" — não só 6/12
como antes) e (2) modalidades sem turno/horário/horas, com valor fixo mensal (ex: "Coordenação
de UTI"). Resolvido com um discriminador `tipo VARCHAR(10) CHECK IN ('PLANTAO','MENSAL')`
(migration `V24__add_tipo_modalidade.sql`, mesmo padrão VARCHAR+CHECK já usado no projeto em vez
de enum nativo do Postgres — ver `regime_presuncao`), tornando `turno`/`horario`/`horas`
opcionais (`DROP NOT NULL`) com CHECK condicional garantindo consistência:
```sql
ALTER TABLE faturamento.tomador_modalidades
    ADD CONSTRAINT tomador_modalidades_tipo_campos_check CHECK (
        (tipo = 'PLANTAO' AND turno IS NOT NULL AND horario IS NOT NULL AND horas IS NOT NULL)
        OR
        (tipo = 'MENSAL' AND turno IS NULL AND horario IS NULL AND horas IS NULL)
    );
```
Os CHECKs antigos de `turno`/`horas` (que exigiam sempre não-nulo) foram recriados tolerando
`NULL` (`turno IS NULL OR turno IN (...)`, `horas IS NULL OR horas > 0`) — sem isso, o `DROP NOT
NULL` sozinho não bastaria, o CHECK antigo continuaria rejeitando linhas MENSAL.

### Validação condicional no service, não em Bean Validation declarativo
`TomadorModalidadeRequest` teve `@NotBlank`/`@NotNull` removidos de `turno`/`horario`/`horas`
(Bean Validation trata `null` como válido para a maioria dos constraints quando não combinado com
`@NotNull` — `@Pattern`/`@Size`/`@DecimalMin` continuam funcionando normalmente quando o valor
vem preenchido, só passam a tolerar `null`). A obrigatoriedade condicional (PLANTAO exige os 3
campos; MENSAL não aceita nenhum) é validada em `TomadorService.aplicarCamposPorTipo()`, chamado
por `criarModalidade`/`atualizarModalidade`: lança 422 se PLANTAO vier incompleto; se MENSAL,
**ignora** silenciosamente qualquer turno/horário/horas que vier no request (zera os 3 campos),
em vez de rejeitar — mais tolerante a um frontend que não limpe esses campos corretamente.

### Frontend — `TomadorGruposModal.tsx`, aba Modalidades
Removida a lógica de sincronização automática `syncByTurnoHoras`/`syncByHorario` (que travava
Horário↔Turno↔Horas nos 4 combos fixos de `HORARIOS_FIXOS`). Agora:
- **Seletor de Tipo** (2 botões: "Por Plantão" / "Valor Fixo Mensal") no topo do form, controla
  quais campos aparecem.
- **PLANTAO**: `HORARIOS_FIXOS` vira uma linha de "chips" de preenchimento rápido (clicar prepreenche
  turno+horas+horário, mas os 3 campos continuam livres para editar depois) — Turno continua
  `<select>`, mas **Horas agora é `<input type="number" step="0.5">` livre** (não mais limitado a
  6/12) e **Horário é `<input type="text">` livre** (não mais um `<select>` fechado).
- **MENSAL**: esconde Turno/Horário/Horas/Deslocamento por completo, mostra só Nome + "Valor
  Mensal" + Ativo.
- Tabela de listagem ganhou coluna "Tipo" (badge PLANTÃO azul / MENSAL roxo); Turno/Horário/Horas
  mostram "—" quando `null` (linhas MENSAL).

### Outras telas que exibem turno/horário — todas já toleravam `null`, só precisou ajustar o label
`FrequenciasPage.tsx`/`PortalFrequenciaPage.tsx`: o label do `<select>` de modalidade
(`` `${m.nome} — ${m.turno} · ${m.horario}` ``) virou condicional:
`m.tipo === 'MENSAL' ? \`${m.nome} — Mensal\` : ...`. O preview de valores (`modalidade.horario`)
segue o mesmo padrão. `frequenciaPdf.ts` (`gerarOcorrencia()`) **já era null-safe** (`item.
modalidadeTurno ? ... : ''`, filtrado com `.filter(Boolean)`) — uma linha MENSAL no PDF mostra só
o dia da semana, sem turno/horas, sem nenhuma mudança de código. `FechamentoPage.tsx`
(`fmtHoras`) só precisou aceitar `number | null` na assinatura (já retornava `''` para valores
falsy). `ModalidadeDetalhe` (`fechamentosApi.ts`) teve `turno`/`horas` tipados como `string |
null`/`number | null` — o backend (`FechamentoPreviewResponse.ModalidadeDetalhe`, Java) já eram
tipos de referência (`String`/`BigDecimal`), então nenhuma mudança foi necessária no Java além da
tipagem do TS no frontend.

### ⚠️ Armadilha: processo Java do faturamento rodando com código compilado ANTES da mudança
Ao testar manualmente a criação de uma modalidade MENSAL pela UI, o backend retornou 400 com
`"turno: não deve estar em branco"` — exatamente a mensagem do `@NotBlank` que **já tinha sido
removido** do código-fonte. Causa: o processo `java.exe` do `faturamento` em execução no ambiente
local (via `mvn spring-boot:run`) foi iniciado **antes** desta sessão de edição, rodando o `.class`
antigo em `target/classes` — mesmo padrão já documentado para onboarding/gateway (ver EPIC-14.6),
agora confirmado também no faturamento. **Sempre que uma mudança de backend não aparentar efeito
ao testar manualmente (comportamento antigo persistindo), verificar se o processo em execução foi
iniciado antes da edição** (`Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where
CommandLine -like "*faturamento*"`) e reiniciá-lo (`mvn compile` + `mvn spring-boot:run`) antes de
assumir que o código está errado.

### Refinamento pós-13.17 — Turno também vira opcional em modalidades PLANTAO
Cliente pediu, logo após o merge inicial: modalidades "Por Plantão" com horas específicas (ex:
"Diária 15h") às vezes **não têm turno definido** — só horário e horas importam. Migration
`V25__make_turno_opcional_plantao.sql` recria `tomador_modalidades_tipo_campos_check` exigindo
apenas `horario IS NOT NULL AND horas IS NOT NULL` para `tipo = 'PLANTAO'` (turno já era nullable
desde a V24, só o CHECK de consistência ainda o exigia). `TomadorService.aplicarCamposPorTipo()`:
`incompleto` não checa mais `req.turno()`; `m.setTurno(req.turno() != null && !req.turno().isBlank()
? req.turno() : null)` normaliza string vazia pra `null`. Frontend: `<select>` de Turno ganhou a
opção `"Não especificar"` (value `''`), `ModalidadeForm.turno` virou `'DIURNO' | 'NOTURNO' | ''`,
`emptyModalidadeForm()` passou a iniciar todos os campos de Plantão vazios (sem default 12h/DIURNO)
já que os chips de preenchimento rápido cobrem o caso comum. `getLabel` do `<select>` de modalidade
em `FrequenciasPage.tsx`/`PortalFrequenciaPage.tsx` ganhou um terceiro ramo: modalidade PLANTAO sem
turno mostra `"${nome} — ${horario}"` (sem o `turno ·` no meio) — sem isso apareceria "undefined"
no label. Tabela de listagem já mostrava "—" para turno nulo (reaproveitado do caso MENSAL, nenhuma
mudança necessária ali).

### Segundo refinamento pós-13.17 — Horário também vira opcional, só Horas é obrigatório
Sequência do pedido anterior: "quando não tem turno, o horário pode nem ser pedido" — decisão:
horário vira **sempre opcional** pra PLANTAO (não só quando falta turno), deixando `horas` como o
único campo realmente obrigatório desse tipo. Migration `V26__make_horario_opcional_plantao.sql`
recria o CHECK mais uma vez: `tipo = 'PLANTAO' AND horas IS NOT NULL` (sem mais exigir horário).
`aplicarCamposPorTipo()`: a checagem de incompletude virou só `req.horas() == null`; `horario`
segue o mesmo padrão de normalização do turno (`string vazia/branco → null`).

**Helper `detalheModalidade(m)`** criado em `FrequenciasPage.tsx` e `PortalFrequenciaPage.tsx`
(duplicado localmente em cada arquivo, mesmo padrão já usado pra outros helpers pequenos e
específicos de tela neste projeto — ver `formatDocumentoTomador` em `MedicoPerfilPage.tsx`) pra
não espalhar `if/else` toda vez que o texto de detalhe da modalidade (label do dropdown + preview)
precisa ser montado a partir de turno/horário/horas, todos agora potencialmente `null`:
```tsx
function detalheModalidade(m: TomadorModalidade): string {
  if (m.tipo === 'MENSAL') return 'Mensal'
  const partes = [m.turno, m.horario].filter(Boolean)
  return partes.length > 0 ? partes.join(' · ') : `${m.horas}h`
}
```
Cobre as 4 combinações possíveis pra PLANTAO (turno+horário, só turno, só horário, nenhum dos
dois → cai pro fallback `"Nh"`) sem nunca imprimir `"undefined"` no label do `<select>` de
modalidade nem no preview de valores.

---

## Nome Fantasia do Tomador no Filtro e na Tabela de Frequências (PINSAUDE-13.18)

### Mesmo padrão visual já usado em `ProducoesPage.tsx` — sem novo componente
`FrequenciasPage.tsx` já carregava `tomadoresMap` com o objeto `Tomador` completo (não só um mapa
id→nome), então `nomeFantasia` já estava disponível sem precisar de nenhum map novo (diferente de
`ProducoesPage.tsx`, que precisou de um `tomadorNomeFantasiaMap` dedicado). Coluna "Tomador" da
tabela ganhou a mesma segunda linha condicional já usada na Produção:
```tsx
{tomadoresMap[f.tomadorId]?.nomeFantasia && (
  <div className="text-xs font-medium text-red-600 truncate max-w-[200px]">
    {tomadoresMap[f.tomadorId]?.nomeFantasia}
  </div>
)}
```

### Filtro de tomador é um `<select>` nativo — nome fantasia entra concatenado no texto da opção
Diferente da tabela (HTML livre, duas linhas), um `<option>` de `<select>` nativo só aceita texto
puro em uma linha — não dá pra replicar o span vermelho ali. Solução: concatenar direto no label
da opção, mesmo padrão já usado no `getLabel` do `Dropdown` de tomador desta mesma página (que já
concatenava `municipio`): `` `${t.razaoSocialNome}${t.nomeFantasia ? ` — ${t.nomeFantasia}` : ''}` ``.

### Busca por texto livre (`q`) passou a considerar `nomeFantasia`
`filtradas` (useMemo) ganhou `tomFantasia = tomadoresMap[f.tomadorId]?.nomeFantasia?.toLowerCase()
?? ''` no `matchQ`. Testado manualmente buscando por `"sesa"` (nome fantasia de "SECRETARIA DA
SAUDE DO ESTADO DO CEARA", que **não** é substring da razão social — bom caso de teste, garante
que o match realmente veio do nome fantasia e não só coincidência com a razão social) — filtrou
corretamente para as 3 frequências desse tomador.

### Refinamento pós-13.18 — mesmo tratamento no header do modal de detalhe
O cabeçalho "Dados do profissional" do modal `PainelFrequencia` (célula "Tomador", ao lado de
"Médico" e "Total Apurado") também mostrava só a razão social. Adicionado o mesmo parágrafo
vermelho condicional entre a razão social e a linha de competência:
```tsx
<p className="text-sm font-semibold text-ds-text truncate">{tomador?.razaoSocialNome ?? '—'}</p>
{tomador?.nomeFantasia && (
  <p className="text-xs font-medium text-red-600 truncate">{tomador.nomeFantasia}</p>
)}
<p className="text-xs text-ds-light">{formatCompetencia(freq.competencia)}</p>
```
`tomador` já vinha resolvido via `tomadores.find(t => t.id === freq.tomadorId)` no topo do
componente — nenhum dado novo precisou ser buscado.

### Segundo refinamento pós-13.18 — `Dropdown<T>` genérico ganha `getSubLabel`/`getMeta` (3 linhas)
O modal "Nova Frequência Médica" seleciona o tomador via um `Dropdown<T>` genérico (componente
local do arquivo, com portal + busca — diferente da tabela/header, que são HTML livre), então não
dava pra simplesmente inserir um `<span>` vermelho como nos outros lugares: o componente só tinha
`getLabel(v): string`, uma linha só, tanto no botão fechado quanto em cada item da lista aberta.

Estendido com dois novos render props opcionais, replicando a mesma hierarquia visual de 3 níveis
já usada no `Autocomplete` de `ProducaoNovaPage.tsx` (`label` → `highlight` vermelho → `sublabel`
cinza):
```tsx
getSubLabel?: (v: T) => string | null | undefined  // linha vermelha (nome fantasia)
getMeta?:     (v: T) => string | null | undefined  // linha cinza (município)
```
Renderizado tanto no botão fechado (`value ? getLabel(value) : placeholder`) quanto em cada
`<button>` da lista de opções — cada linha só aparece (`{getSubLabel?.(v) && ...}`) quando a
função existe E retorna algo truthy, então itens sem nome fantasia continuam mostrando só 2 linhas
(razão social + município), sem espaço em branco.

**Busca (`filtered`) também passou a considerar as 3 fontes** (`getLabel` OR `getSubLabel` OR
`getMeta`) — antes a busca só batia contra `getLabel`, que já embutia o município concatenado
numa string só (`razaoSocialNome + ' — ' + municipio`); ao quebrar isso em 3 campos separados
para poder estilizar cada um, a busca por município deixaria de funcionar se o filtro não fosse
atualizado junto.

Chamada no Dropdown de Tomador (única que usa os novos props — Médico e Setor continuam só com
`getLabel`, sem sublabel/meta):
```tsx
getLabel={t => t.razaoSocialNome}
getSubLabel={t => t.nomeFantasia}
getMeta={t => t.municipio}
```
Testado manualmente: abri "Nova Frequência" → dropdown de Tomador → confirmado via inspeção de
classes CSS que "SECRETARIA DA SAUDE DO ESTADO DO CEARA" mostra "SESA" em vermelho e "FORTALEZA"
em cinza, tanto na lista aberta quanto no botão fechado após selecionar; tomadores sem nome
fantasia mostram só 2 linhas, sem lacuna vazia no lugar da linha vermelha.

### Terceiro refinamento pós-13.18 — mesmo padrão em `FechamentoPage.tsx`
Rota é `/fechamentos` (plural) — não confundir com `/frequencias`. O `<select>` de tomador (nativo,
mesmo caso do filtro de `FrequenciasPage.tsx`) ganhou nome fantasia concatenado na opção:
`` `${t.razaoSocialNome}${t.nomeFantasia ? ` — ${t.nomeFantasia}` : ''}` ``. O cabeçalho do preview
("Totalizador — competência", ao lado de `tomadorSelecionado?.razaoSocialNome`) ganhou o mesmo
parágrafo vermelho condicional usado no header do modal de Frequência:
```tsx
<p className="text-xs text-ds-light">{tomadorSelecionado?.razaoSocialNome}</p>
{tomadorSelecionado?.nomeFantasia && (
  <p className="text-xs font-medium text-red-600">{tomadorSelecionado.nomeFantasia}</p>
)}
```
Testado manualmente: selecionei HAPVIDA no `<select>`, gerei o preview e confirmei via inspeção de
classes CSS que "HAPVIDA" aparece com `text-xs font-medium text-red-600` abaixo da razão social no
cabeçalho do totalizador.

---

## Modalidade META — pagamento proporcional por hora/dia (PINSAUDE-13.19.1, backend)

Terceiro tipo de modalidade em `faturamento.tomador_modalidades` (além de PLANTAO e MENSAL): `META`,
para "por horas" (ex: Diária 40h) e "por mês" (ex: Evolucionista). Regra de negócio: pagamento
**proporcional por unidade** (`valor_por_unidade = valor_do_bloco ÷ meta`); ao passar da meta,
inicia um novo bloco — como é linear, o dinheiro é simplesmente proporcional às unidades lançadas
(o "bloco" é acompanhamento/validação, decidido com o cliente). **Esta task é só o cadastro** — a
valoração no lançamento da frequência é a 13.19.3.

### Colunas novas (V27) e o CHECK de 3 vias
`unidade_calculo VARCHAR(4)` (HORA|DIA), `meta_horas NUMERIC(6,2)`, `meta_dias INT`. `valor_centavos`
(já existia) = valor de **um bloco completo**. A `unidade_calculo` decide a base do rateio do
dinheiro; a outra meta (dias quando unidade=HORA, ou vice-versa) é **opcional** e serve de validação
secundária ("x horas e/ou x dias"). O `tomador_modalidades_tipo_campos_check` virou 3 ramos —
PLANTAO exige `horas` + campos META vazios; MENSAL vazio tudo + campos META vazios; META exige
`unidade_calculo` + a meta da unidade (`HORA→meta_horas`, `DIA→meta_dias`) e proíbe turno/horário/horas.
O `..._tipo_check` inline (nomeado `tomador_modalidades_tipo_check` pelo Postgres) precisou de DROP +
recreate pra aceitar `'META'`. Padrão já usado nas V24-V26; ver nomes exatos das constraints com
`SELECT conname, pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid = 'faturamento.tomador_modalidades'::regclass AND contype='c'`.

### Validação condicional no service, não só no CHECK
`TomadorService.aplicarCamposPorTipo` ganhou um ramo `aplicarCamposMeta` que lança **422** com
mensagem amigável (unidade obrigatória; meta de horas/dias obrigatória conforme a unidade) — o CHECK
do banco é o backstop. Nos tipos PLANTAO/MENSAL, os campos META são sempre **zerados** (`setUnidadeCalculo(null)`
etc.) pra não violar o CHECK caso o request venha sujo. META também **ignora** (zera) turno/horário/horas
mesmo se enviados, igual ao MENSAL.

### ⚠️ Record `TomadorModalidadeRequest` ganhou 3 campos → todos os `new TomadorModalidadeRequest(...)` quebram
Adicionar campos a um Java `record` muda a aridade do construtor canônico. As 7 chamadas em
`TomadorGruposModalidadesServiceTest` tiveram que receber `, null, null, null` no fim (não-META).
Os novos campos foram **anexados no fim** do record (`unidadeCalculo, metaHoras, metaDias`) — mantém
o diff dos campos existentes limpo e agrupa os campos META. `@Positive Integer metaDias` e
`@DecimalMin("0.5") BigDecimal metaHoras` no request; `@Pattern("HORA|DIA")` em `unidadeCalculo`;
`tipo` agora `@Pattern("PLANTAO|MENSAL|META")`.

### Teste funcional das constraints — savepoints, não um único BEGIN
Ao validar os CHECKs via `psql` como `svc_faturamento`, um único `BEGIN ... vários INSERT ... ROLLBACK`
**aborta a transação no primeiro erro** (Postgres) e os comandos seguintes falham com "current
transaction is aborted". Para exercitar cada caso inválido isoladamente, rodar cada INSERT em sua
própria transação (`BEGIN; INSERT; ROLLBACK;` por caso) ou usar `SAVEPOINT`/`ROLLBACK TO`. E lembrar:
`psql -q` (quiet) **suprime o tag `INSERT 0 1`** — um insert válido aparece como saída vazia; só os
`ERROR` continuam visíveis. Conferir persistência com um `SELECT count(*)` fora da transação.

---

## Cadastro de Modalidade META no frontend (PINSAUDE-13.19.2)

Tela de cadastro (`TomadorGruposModal.tsx`, aba Modalidades) para o tipo META da 13.19.1.

### Modo de UI (4) ≠ tipo do backend (3)
O backend tem 3 tipos (`PLANTAO`/`MENSAL`/`META`), mas o form apresenta **4 modos** —
`ModalidadeModo = 'PLANTAO' | 'MENSAL' | 'HORAS' | 'MES'` — porque META é mostrado com o vocabulário
do cliente em dois botões: **"Por Horas"** (META unidade HORA) e **"Por Mês"** (META unidade
HORA/DIA + metas). `ModalidadeForm.tipo` guarda o **modo de UI**, não o tipo do backend. A conversão
mora em duas funções:
- `salvarModalidade`: modo → request. HORAS/MES viram `tipo:'META'` (HORAS força `unidadeCalculo:'HORA'`;
  MES usa a unidade escolhida). PLANTAO/MENSAL 1:1. Valida no cliente antes do POST (meta da unidade > 0).
- `abrirEditarModalidade`: backend → modo. `META + unidade HORA + metaDias==null → 'HORAS'`; qualquer
  outro META → `'MES'`. Round-trip testado (editar uma "Por Horas" reabre no modo certo com a meta).
  Essa heurística é cosmética: uma "Por Mês" criada com unidade HORA e sem meta de dias reabre como
  "Por Horas" — funcionalmente idênticas, aceitável.

### Tabela: badge por unidade + coluna "Horas/Meta"
`tipoBadgeInfo(m)` mostra PLANTÃO (azul) / MENSAL (roxo) / **POR HORA|POR DIA (teal)** — para META o
badge reflete a `unidadeCalculo`, não o modo de UI (que não é persistido). A coluna "Horas" virou
"Horas/Meta": para META usa `metaResumo(m)` (`"40h"`, `"20d"`, ou `"160h + 20d"`); para PLANTAO segue `${horas}h`.

### `detalheModalidade` (label do lançamento) precisou tratar META pra não imprimir `undefinedh`
`detalheModalidade` em `FrequenciasPage.tsx` **e** `PortalFrequenciaPage.tsx` (helper duplicado) caía
no fallback `${m.horas}h` → `nullh` para META (horas é null). Adicionado ramo META que monta
`"Meta 40h"` / `"Meta 20d"`. Necessário mesmo nesta task (cadastro) porque o tipo TS
`TomadorModalidade` ganhou `unidadeCalculo/metaHoras/metaDias` **obrigatórios** (não-opcionais) — e
qualquer modalidade META já aparece nesses dropdowns. A valoração/uso real no lançamento é a 13.19.4.

### ⚠️ Dev server web precisa ser iniciado — porta 3000 não sobe sozinha
O `gateway` (8090) e o `faturamento` (8082) podem estar no ar sem o dev server do frontend. Checar
`curl -s -o /dev/null -w "%{http_code}" http://localhost:3000/` (000 = não está rodando) e subir com
`node tools/scripts/build-web.js dev` (em background) antes de testar no navegador — senão o
`navigate` do Chrome cai em "error page". E, como sempre nesta feature: **reiniciar o faturamento**
(rebuild + `spring-boot:run`) pra ter o código da 13.19.1 no ar, senão o POST de META volta 400.

---

## Horas trabalhadas + valoração proporcional da Modalidade META (PINSAUDE-13.19.3)

Coração da feature de modalidades avançadas: calcula o `valor_unitario_centavos` de cada item de
frequência conforme o `tipo` da modalidade, no momento do lançamento (`adicionarItem`/`atualizarItem`).

### Insight-chave confirmado na prática: Fechamento não precisou de nenhuma mudança
Como a valoração proporcional é **linear**, bastou calcular o valor certo no snapshot já existente
(`valor_unitario_centavos`) — `FechamentoService.computeAggregation` (l.316,
`item.getValorUnitarioCentavos() + item.getDeslocamentoCentavos()`) continuou funcionando sem
nenhuma alteração. Testado manualmente ponta a ponta: lancei itens META/HORA e META/DIA numa
frequência real e o preview de Fechamento (`GET /api/fechamentos/preview`) somou corretamente os
valores já calculados, junto com modalidades PLANTAO pré-existentes na mesma competência — zero
regressão, zero código novo no Fechamento.

### `horas_trabalhadas` em `frequencia_itens` (V28) — nullable, só participa do cálculo em META/HORA
Coluna aditiva (`NUMERIC(6,2) NULL`, CHECK `> 0` quando não nulo) — não quebra itens já existentes.
`FrequenciaItemRequest` ganhou `horasTrabalhadas` (4º campo do record — quebrou os 3 construtores
`new FrequenciaItemRequest(...)` do teste existente, mesmo padrão de arity-break já documentado
outras vezes neste projeto). Validação de obrigatoriedade **não é Bean Validation** (é condicional
ao tipo da modalidade) — fica no service.

### `calcularValorItem` — três ramos, PLANTAO/MENSAL inalterados
```java
private long calcularValorItem(TomadorModalidade modalidade, BigDecimal horasTrabalhadas) {
    if (!"META".equals(modalidade.getTipo())) return modalidade.getValorCentavos(); // inalterado
    // HORA: round(horasTrabalhadas × (valorCentavos ÷ metaHoras)), exige horasTrabalhadas > 0
    // DIA : round(valorCentavos ÷ metaDias) — cada item lançado = 1 dia, ignora horasTrabalhadas
}
```
`BigDecimal.divide(..., 8, RoundingMode.HALF_UP)` para o valor-por-hora (precisão intermediária),
depois `.setScale(0, HALF_UP).longValueExact()` no resultado final em centavos. **Excedente da meta
não é bloqueado** — testado manualmente lançando 45h contra uma meta de 40h: pagou R$4.500,00
(45 × R$100/h) sem erro, exatamente como definido com o cliente ("o bloco é conceito de
acompanhamento, não muda o cálculo do dinheiro, que é sempre linear").

### Progresso da meta — `FrequenciaModalidadeProgressoResponse`, calculado em `FrequenciaMedicaResponse`
Novo campo `progressoMetas: List<FrequenciaModalidadeProgressoResponse>` no response da frequência,
um item por modalidade META **efetivamente usada** nos itens já lançados (modalidades PLANTAO/MENSAL
nunca aparecem ali). Precisou de um novo overload `FrequenciaMedicaResponse.from(f, setor, itens,
modalidadesMap)` (o overload de 3 argumentos existente delega para este com `Map.of()`, preservando
o call site de `criar()` que nunca tem itens). Cálculo do "quanto falta pro bloco atual"
(`restanteBlocoAtual`) tem um caso de borda que exigiu tratamento explícito: quando o acumulado é
**exatamente** um múltiplo da meta (ex: 40h de uma meta de 40h), o resto da divisão é 0 — mas isso
significa "bloco fechado, nada pendente" (`restante=0`), **não** "meta zerada, falta tudo". Já
`acumulado=0` (nenhum item lançado ainda) deve retornar `restante=meta` (falta a meta inteira). As
duas situações têm resto=0 mas significados opostos — resolvido checando `acumulado.signum()==0`
antes de aplicar a fórmula do resto. Testado manualmente: 25h de 40h → restam 15h; 45h de 40h →
1 bloco completo, restam 35h pro próximo.

### Teste manual ponta a ponta — reaproveitando dados reais já existentes (sem massa fake)
Reaproveitado o tomador/setor/médico já usados em sessões anteriores desta EPIC (`SECRETARIA DA
SAUDE DO ESTADO DO CEARA`, setor `Emergência Cardiológica`, médico `medico@pinsaude.com.br`, já
alocado via `medico_tomadores`) — criadas 2 modalidades META temporárias (`TESTE-13.19.3 Diaria
40h` HORA, `TESTE-13.19.3 Evolucionista` DIA) via API, uma frequência nova na competência `2026-08`
(não colide com dados reais de competências anteriores), lançados os itens, validado o cálculo e o
preview de Fechamento, depois tudo removido: itens e modalidades via `DELETE` da API (204), a
`FrequenciaMedica` de teste via SQL direto (sem endpoint de exclusão de frequência inteira — só de
itens). Terminou com 0 registros de teste remanescentes, confirmado por `SELECT count(*)`.

---

## Lançamento com horas + progresso da meta no frontend (PINSAUDE-13.19.4)

Consome o motor de valoração da 13.19.3 nas 3 telas de lançamento/relatório: `FrequenciasPage.tsx`
(admin, grid + form), `PortalFrequenciaPage.tsx` (médico, form) e `FechamentoPage.tsx` (preview
agregado). Nenhuma mudança de backend — só os 3 campos novos já expostos pela 13.19.3
(`horasTrabalhadas`, `progressoMetas`) consumidos no frontend.

### `calcularValorPreview` — espelha o backend só para feedback visual antes de salvar
Duplicado (mesmo padrão de `detalheModalidade`) em `FrequenciasPage.tsx` e `PortalFrequenciaPage.tsx`:
PLANTAO/MENSAL retorna o valor flat; META/DIA retorna `valorCentavos ÷ metaDias`; META/HORA retorna
`null` até o usuário digitar horas válidas (`horas > 0`), aí calcula `horas × (valorCentavos ÷
metaHoras)`. O preview nunca é a fonte da verdade — o back recalcula tudo de novo no POST — mas
evita a UI mostrar "Total: R$ 4.000,00" (valor do bloco inteiro) quando na verdade o médico só vai
receber uma fração proporcional.

### Grid (`PlantaoGridPanel`) — coluna Horas com 3 estados por linha, reagindo à modalidade daquela linha
Diferente do form de 1 plantão (onde `precisaHoras` é um único booleano fixo), o grid tem N linhas
com modalidades independentes — `precisaHorasRow(modalidadeId)` resolve isso por linha, consultando
o array `modalidades` já carregado. O input de Horas fica **sempre visível** mas `disabled` (com
placeholder "—") nas linhas que não precisam; habilita e exige preenchimento (`type=number`) nas
linhas META/HORA. Mesma UX de destaque em vermelho já usada para "linha sem modalidade" (EPIC-13.15)
foi replicada para "linha sem horas" (`linhasSemHoras: Set<number>`), incluindo limpar o destaque
tanto quando o usuário preenche as horas quanto quando troca para uma modalidade que não precisa
delas (`updateRow` reavalia os dois sets a cada mudança).

### Progresso da meta — `ProgressoMetas`, mesmo componente duplicado nas 2 telas de lançamento
Renderiza uma linha por modalidade META presente em `freq.progressoMetas` (o backend já filtra só
as que têm itens lançados — nunca aparece vazio à toa). Barra de progresso calculada a partir de
`restanteBlocoAtual` já vindo do backend (não recalcula "resto" no frontend, evita duplicar a lógica
de borda documentada na 13.19.3): `pct = (meta - restante) / meta`. Isso automaticamente cobre os
casos de borda (0% quando nada lançado, 100% quando o bloco acabou de fechar) porque o backend já
resolveu a ambiguidade "resto=0 pode significar duas coisas opostas" — o frontend só desenha o que
recebe.

### `TabelaModalidades` do Fechamento — sem nenhuma mudança de backend, só enriquecimento client-side
O DTO `ModalidadeDetalhe` do preview (`fechamentosApi.ts`) nunca teve `tipo`/`unidadeCalculo`/meta —
e não precisou ganhar: como `totalCentavos`/`quantidade` já somam corretamente os valores
proporcionais (confirmado na 13.19.3), bastou buscar o catálogo de modalidades do tomador em paralelo
(`tomadoresApi.listarModalidades`, já existente) e fazer um `Map` por `id` no `FechamentoPage.tsx`
para saber quais linhas são META. Duas correções puramente visuais nessas linhas: badge de meta
("40h"/"20d") no lugar da coluna "H" (que ficaria vazia, já que META não tem `horas`); e a coluna
"VALOR" — que antes mostrava `m.valorItemCentavos` (o **valor do bloco inteiro** cadastrado, ex.
R$4.000, sempre o mesmo não importa quantos itens) — passa a mostrar `totalCentavos ÷ quantidade`
(o valor médio **realmente apurado** por lançamento) só para as linhas META. Sem essa correção, a
tabela mostrava um "VALOR" enganoso que nunca batia com QUANT × VALOR = TOTAL para modalidades META.

### ⚠️ Ambiente: onboarding e portal não estavam de pé — 401 mascarado, não óbvio
Testando manualmente via browser, `/api/medicos` retornava 401 mesmo com um JWT válido (confirmado
via `fetch` direto no console, mesmo token funcionando em `/api/tomadores`/`/api/frequencias`).
Causa raiz: **nenhum processo Java do `onboarding` estava rodando** — a porta 8085 estava ocupada
por um processo totalmente alheio ao monorepo (`java -jar backend/app/target/fullwatches.jar`,
provavelmente de outro projeto na mesma máquina), então o gateway repassava a chamada só para
achar... nada relacionado ao Spring Boot esperado, resultando num 401 sem corpo. `curl
localhost:8085/actuator/health` retornando 404 (em vez de connection refused) mascarou o sintoma —
parecia "serviço no ar mas rota errada", não "porta ocupada por outro programa". Diagnóstico real
veio de `Get-CimInstance Win32_Process -Filter "ProcessId=<pid da porta>"` (via `netstat -ano`) —
sempre que uma porta conhecida do projeto responde algo inesperado (404/401 sem padrão Spring),
checar `netstat -ano | grep :<porta>` **antes** de assumir bug de código. Como `Promise.all([
tomadoresApi.listar(), medicosApi.listar()])` falha inteiro se qualquer uma rejeitar, o 401 do
médicos também zerava silenciosamente a lista de frequências (nunca chegava a buscar) — um único
serviço fora do ar derruba three telas que dependiam do mesmo `useEffect` combinado.
`services/portal` (8087) também não estava de pé (connection refused, `000`) — precisou ser
iniciado à parte para testar o Portal do Médico.

### Teste manual sem depender de screenshot — CDP com aba presa em ambiente com muitas abas antigas
`Page.captureScreenshot` deu timeout repetidamente (30s) em várias abas diferentes, mesmo com
`javascript_tool` respondendo normalmente nas mesmas abas — sintoma de sobrecarga do CDP com ~10
abas remanescentes de sessões anteriores, não de página travada. Em vez de insistir em screenshot,
o teste inteiro (login via injeção de `sessionStorage`, preenchimento de grid/form, cliques,
asserts) foi conduzido só com `javascript_tool` lendo `element.textContent`/`className`/`.value` —
suficiente para validar comportamento sem depender do pipeline visual. Útil registrar: `tr.click()`
em uma linha de tabela **funciona** para abrir modais controlados por `onClick` do React mesmo
disparado via DOM puro (a suspeita inicial de que o clique não estava registrando era falsa — o modal
abria normalmente, só o meu primeiro método de verificação, checar substring em
`document.body.innerText`, deu falso-negativo por algum motivo de espaçamento; checar
`element.textContent` do próprio overlay é mais confiável que `document.body.innerText` inteiro).

---

## Catálogo de Ocorrências + valor na frequência (PINSAUDE-13.19.5)

Terceiro child-catalog por tomador (junto de grupos/modalidades/setores/médicos/empresas), todo
dentro do já existente `TomadorController`/`TomadorService` — nenhuma classe nova de
controller/service, só mais uma seção nesses dois arquivos (mesmo padrão dos demais).

### `tipo_valor` com 3 valores, mas PERCENTUAL e FIXO podem coexistir ("e/ou")
A regra de negócio do ticket usa "e/ou" e a fórmula `ocorrencia_valor = round(valor × %/100) +
fixo` soma os dois campos sempre que presentes — mas o CHECK do banco só tem 3 valores
(`PERCENTUAL`/`FIXO`/`SEM_VALOR`). Resolvido fazendo `tipo_valor` exigir só o campo "principal"
do tipo, sem proibir o outro: `PERCENTUAL` exige `valor_percentual` (mas aceita um `valor_centavos`
extra opcional); `FIXO` exige `valor_centavos` (mas aceita um `valor_percentual` extra opcional).
Isso permite uma ocorrência "10% + R$ 50,00" tanto cadastrada como `PERCENTUAL` quanto como `FIXO`
— o cálculo real (`FrequenciaService.calcularValorOcorrencia`) nunca olha pra `tipo_valor`, só soma
os dois campos que estiverem não-nulos. `SEM_VALOR` é o único caso que exige os dois campos vazios.

### % incide sobre o valor CADASTRADO da modalidade, não sobre o valor proporcional do item
Para modalidade META (13.19.3), o item pode ter um `valorUnitarioCentavos` bem diferente do
`valorCentavos` cadastrado (proporcional às horas/dias). O plano original já esclarecia isso entre
parênteses: "o valor_centavos cadastrado da modalidade lançada" — ou seja, `calcularValorOcorrencia`
usa `modalidade.getValorCentavos()` (o valor do bloco/flat cadastrado), nunca
`item.getValorUnitarioCentavos()`. Sem essa distinção, o mesmo % geraria valores de ocorrência
diferentes dependendo de quantas horas o médico lançou naquele dia específico — o que não faz
sentido para uma ocorrência tipo "adicional de feriado".

### `ocorrenciaId` (catálogo) e `ocorrencia` (texto livre) são independentes, não mutuamente exclusivos
Um item de frequência pode ter os dois, só um, ou nenhum. `ocorrenciaId` dirige o valor
(`ocorrenciaValorCentavos`, snapshot calculado no lançamento); `ocorrencia` continua sendo só uma
nota de texto sem nenhum efeito financeiro, exatamente como antes desta task. Nenhuma validação
força escolher um ou outro — decisão deliberada para não travar o médico que quer digitar uma nota
extra além de selecionar uma ocorrência do catálogo.

### Nome da ocorrência resolvido por join no read-time, nunca snapshotted como string
Mesmo padrão já usado para `modalidadeNome`/`modalidadeTurno` em `FrequenciaItemResponse`: o campo
`ocorrenciaNome` é resolvido a partir de um `Map<UUID, TomadorOcorrencia>` carregado em batch
(`listar()`/`toResponse()`), nunca gravado como coluna própria em `frequencia_itens`. Se a ocorrência
do catálogo for renomeada depois, itens antigos passam a exibir o nome novo — comportamento aceito
(mesmo já valia pra nome de modalidade, não é regressão desta task).

### `FrequenciaItemResponse.from()` ganhou 3º parâmetro obrigatório — sem overload de compat
Diferente de outras extensões deste EPIC (que sempre preservaram overloads de 2-3 args pra não
quebrar chamadas existentes), aqui não havia nenhum caller fora de `FrequenciaService.java` — os 4
call sites (`listar`, `toResponse`, `adicionarItem`, `atualizarItem`) já estavam sendo editados na
mesma task, então o record ganhou o `TomadorOcorrencia ocorrencia` direto como 3º parâmetro sem
overload, evitando um método morto. Vale a lição geral: antes de criar um overload "de
compatibilidade", `grep` os call sites reais — às vezes não existe nenhum consumidor externo a
preservar.

### `FechamentoService` — zero mudança na lógica de agregação, só uma linha somando o snapshot
Confirma de novo o insight-chave do EPIC-13.19 (já validado nas 13.19.3/13.19.4): a agregação em
`computeAggregation` só precisou de `+ (item.getOcorrenciaValorCentavos() != null ?
item.getOcorrenciaValorCentavos() : 0L)` na linha que já calculava `itemTotal`. Testado manualmente
via API real: frequência com 4 itens (ocorrência %+fixo combinados, só fixo, SEM_VALOR, texto livre
sem catálogo) somou R$ 3.356,07, e o preview de Fechamento retornou exatamente o mesmo total sem
nenhum código novo em `FechamentoPreviewResponse`/`ModalidadeDetalhe`.

### `@InjectMocks` com novo repositório — zero mock extra necessário nos testes não relacionados
Adicionar `TomadorOcorrenciaRepository` ao construtor de `TomadorService` e `FrequenciaService` não
exigiu tocar em `TomadorGruposModalidadesServiceTest`/`FechamentoServiceTest` (46+15+25 testes
inalterados, todos verdes sem nenhum `@Mock` novo) — só as duas classes que efetivamente exercitam
os novos caminhos (`TomadorServiceTest` para o CRUD, `FrequenciaServiceTest` para a valoração)
precisaram do `@Mock TomadorOcorrenciaRepository`. Confirma pela enésima vez o padrão já documentado
no projeto: o Mockito injeta `null` nos parâmetros de construtor sem mock correspondente, e isso só
quebra o teste que efetivamente toca aquele campo.

---

## Cadastro de Ocorrências + seleção na frequência (PINSAUDE-13.19.6) — fecha o EPIC-13.19

Última task do EPIC-13.19 (Modalidades por meta + Ocorrências com valor). Puramente frontend —
zero mudança de backend, só consome os endpoints/campos já prontos desde a 13.19.5.

### Terceira aba no `TomadorGruposModal.tsx` — mesmo padrão de Grupos/Modalidades, sem componente novo
`aba` virou `'grupos' | 'modalidades' | 'ocorrencias'`. O form (`OcorrenciaFormInline`) espelha a
UX do `ModalidadeFormInline`: 3 botões de tipo (Percentual/Fixo/Sem Valor) que decidem qual campo é
obrigatório, mas **os dois campos de valor (percentual e fixo) ficam sempre visíveis e editáveis**
quando o tipo não é SEM_VALOR — refletindo na UI a mesma flexibilidade "e/ou" já implementada no
backend (13.19.5): uma ocorrência tipo PERCENTUAL pode ter um valor fixo extra preenchido, e
vice-versa. O rótulo do campo não-obrigatório muda dinamicamente para "(opcional, soma ao
percentual/fixo)" — evita a UI mentir sobre o que realmente acontece no cálculo.

### Ocorrência do item = 2 campos independentes, não um único seletor com "modo texto livre"
A primeira ideia (um único `<select>` com uma opção sentinela "✍️ Texto livre" que troca pra um
`<input>`) foi descartada em favor de **dois controles sempre visíveis e independentes**:
`<select>` "Ocorrência do catálogo (opcional)" (dirige `ocorrenciaId` + o valor) e `<input>`
"Observação (opcional, texto livre sem valor)" (mapeia pro `ocorrencia` de sempre, nunca afeta
valor). Motivo: o backend já modela os dois campos como totalmente independentes (podem coexistir,
um dos dois, ou nenhum — ver 13.19.5) — um único seletor com toggle esconderia essa capacidade e
obrigaria escolher entre "nota" OU "catálogo", quando na real o médico pode querer os dois ao
mesmo tempo (ex: escolher "Sobreaviso" do catálogo E escrever "chegou 15min atrasado" como nota).

### Grid (`PlantaoGridPanel`) ganhou uma coluna nova, não substituiu a existente
Tabela passou de "Dia | Modalidade | Horas | Ocorrência | (remover)" para "Dia | Modalidade | Horas
| **Ocorrência** (select do catálogo, nova) | **Nota** (o antigo input de texto livre, renomeado) |
(remover)". O `<select>` de Ocorrência funciona exatamente como o de Modalidade (`<option>` vazia
= nenhuma) — sem precisar do tratamento de "opção inativa selecionada" que o form de edição precisa
(grid nunca edita, só adiciona, então toda ocorrência oferecida já está ativa por definição). O
`handleOcorrenciaKeyDown` (Tab-para-adicionar-linha, EPIC-13.15/13.16) continua ancorado no campo
"Nota" (ainda o último campo de texto antes do botão remover) — não precisou de nenhum ajuste.

### Preview de valor no form de 1 item — replica a fórmula do backend, mas só para feedback visual
`calcularValorOcorrenciaPreview(ocorrencia, valorModalidadeCentavos)` (duplicado nas 2 páginas,
mesmo padrão de `calcularValorPreview` da 13.19.4): `round(valorModalidade × %/100) + fixo`. Testado
manualmente: modalidade de R$801,48 + ocorrência "Feriado" (50%) → preview mostrou "Ocorrência:
R$400,74" e o valor persistido bateu exatamente igual depois do POST — confirma que a fórmula do
frontend está sincronizada com `FrequenciaService.calcularValorOcorrencia` (backend).

### Edição de item com ocorrência inativa — mesmo tratamento já usado para modalidade inativa
`PlantaoFormPanel` (form de 1 item, com modo edição) busca **todas** as ocorrências do tomador
(sem filtrar por `ativo`), mas só oferece as ativas como opção — **exceto** quando a ocorrência
atualmente selecionada no item sendo editado está inativa, caso em que ela é injetada no topo da
lista de opções (`[ocorrenciaSelecionada, ...ocorrenciasAtivas]`) pra não deixar o `<select>` em
branco. Réplica exata do padrão já usado pra modalidade inativa (13.19.2) — só que ali era resolvido
via o componente `Dropdown` custom (que aceita `value` fora da lista `items`); aqui, como optei por
`<select>` nativo (mais simples pra permitir "nenhuma" com uma option vazia), o `<select>` exige que
a opção exista de fato no DOM, daí a necessidade de injetá-la manualmente na lista.

### Teste manual ponta a ponta — 4 cenários no grid + 1 no Portal, todos batendo com o cálculo do backend
`PLANTAO (R$801,48) + Feriado 50%` → R$1.202,22 ✅ · `PLANTAO + Sobreaviso R$150 fixo` → R$951,48 ✅
· `PLANTAO + nota livre sem catálogo` → R$801,48 inalterado (zero regressão) ✅ · edição trocando
Feriado→Sobreaviso recalculou o item e o total da frequência corretamente ✅ · mesmo fluxo repetido
no Portal do Médico (form de 1 item) com idêntico resultado ✅. Total apurado da frequência de teste
bateu em cada etapa (verificado por soma manual dos itens).

---

## Preenchimento Rápido de Turno configurável por Tomador (PINSAUDE-13.20)

### `HORARIOS_FIXOS` era um array global — virou 5º child-catalog por tomador (mesmo padrão de Modalidades/Ocorrências/Setores)
Os 4 botões de "preencher rápido" (Diurno 6h/12h, Noturno 6h/12h) no formulário de Nova Modalidade
Por Plantão eram uma constante fixa em `TomadorGruposModal.tsx`, compartilhada por **todos** os
tomadores. Cliente pediu que cada tomador pudesse ter seus próprios presets (turnos/horas diferem
por local). Nova tabela `faturamento.tomador_horarios_padrao` (migration V30) segue exatamente o
mesmo shape/CRUD já usado por `tomador_ocorrencias`/`tomador_servicos_operacionais`: `FORCE ROW
LEVEL SECURITY` obrigatório (mesma armadilha documentada em EPIC-15.1 — app conecta como
`svc_faturamento`, dono da tabela), `WITH CHECK (true)`, RLS via subquery em `tomadores.cnpj_id_tenant`.

### Backfill no mesmo migration evita regressão de UX no dia do deploy
A V30 já nasce com um `INSERT ... SELECT` (4 `UNION ALL`) que semeia os 4 presets antigos para
**todo** tomador já existente — sem isso, todo tomador do ambiente perderia os botões de preenchimento
rápido até alguém cadastrar manualmente. Mesmo padrão já usado no backfill de `medico_tomadores`
(EPIC-15.2). Verificado: 12 tomadores × 4 presets = 48 linhas após a migration.

### Nova aba "Preenchimento Rápido" no `TomadorGruposModal.tsx` — CRUD completo, réplica do padrão de Ocorrências
Tab bar ganhou uma 4ª entrada (`'horarios'`); estado/handlers/`HorarioPadraoFormInline` replicam
1:1 a estrutura já usada pela aba Ocorrências (13.19.5/13.19.6). A constante `HORARIOS_FIXOS` foi
**removida por completo** — o array de botões "Preencher rápido" dentro de `ModalidadeFormInline`
passou a vir de uma prop (`horariosPadrao: TomadorHorarioPadrao[]`, filtrada por `ativo`),
carregada via `tomadoresApi.listarHorariosPadrao(tomadorId)` no mesmo `useEffect` de mount que já
carrega grupos/modalidades/ocorrências.

### Teste manual confirmou isolamento por tomador
Cadastrado um preset customizado ("☀️ Diurno 8h — 07:00 as 15:00") no tomador SESA — o formulário
de Nova Modalidade → Por Plantão desse tomador passou a mostrar 5 botões (4 padrão + o novo).
Abrindo o mesmo formulário para outro tomador (CLINICA VIDA SAUDAVEL, sem nenhuma customização),
os botões mostraram só os 4 defaults do backfill — confirma que a lista é por tomador, não global.
Preset de teste removido via API (`DELETE .../turnos-padrao/{id}`, evitando o `window.confirm`
nativo do browser, que trava a automação via CDP) — contagem final voltou a 48 linhas no banco.

---

## Bug: scroll no grid de plantões sobrepondo o cabeçalho da tabela (pós-13.21)

### Cabeçalho sticky em `<table>` — precisa ir no `<th>`, não no `<thead>`, com `border-collapse`
`PlantaoGridPanel` (`FrequenciasPage.tsx`) ganhou `max-h-[282px] overflow-y-auto` pra limitar a
grade de lançamento de plantões a exatamente 5 linhas visíveis (o resto rola) — mas a primeira
tentativa de fixar o cabeçalho durante o scroll (`sticky top-0` no `<thead>`) não funcionou: o
texto das linhas rolando por baixo "vazava" visualmente por cima do cabeçalho. Causa: o preflight
do Tailwind aplica `border-collapse: collapse` em todo `<table>` por padrão, e sob esse modelo um
`<thead>` com `position: sticky` não pinta um fundo sólido sobre as linhas que passam por baixo
(comportamento conhecido de tabelas HTML) — **o `sticky` (e o `background-color`) precisam ir em
cada `<th>` individualmente**, não no `<thead>`. Padrão corrigido:
```tsx
<thead>
  <tr>
    <th className="sticky top-0 z-10 bg-white border-b border-ds-border ...">Dia</th>
    ...
```

### ⚠️ `bg-ds-surface` (sem opacidade) é uma classe morta — não existe no `tailwind.config.js`
Ao aplicar a correção acima, copiei `bg-ds-surface` do padrão já usado em várias telas do projeto
(`ConciliacaoAssistidaPage.tsx`, `TomadorGruposModal.tsx`, etc. — **~100 ocorrências em ~20
arquivos**) — mas testando o resultado real no navegador (`getComputedStyle(...).backgroundColor`
num elemento de prova), a classe resolve para `rgba(0,0,0,0)` (transparente) em qualquer lugar da
aplicação. Causa raiz: a paleta `ds` no `tailwind.config.js` define `bg/border/card/input/hover/
text/mid/light/nav`, mas **não define `surface`** — `bg-ds-surface` referencia uma cor que não
existe no config, então o Tailwind JIT nunca gera nenhuma regra CSS para essa classe; ela é
puramente decorativa no JSX e nunca teve efeito visual algum. Isso só ficou aparente aqui porque
era a ÚNICA coisa impedindo o cabeçalho de ficar opaco — nos outros ~100 usos existentes, o
elemento já tinha outro fundo por trás (branco da página) tornando a ausência de cor invisível.
**Corrigido apenas nos `<th>` desta tela** (trocado por `bg-white`, mesmo padrão já usado no
cabeçalho sticky da tabela de itens da própria `PainelFrequencia`) — os ~100 usos pré-existentes
de `bg-ds-surface` em outras telas **não foram tocados** (fora do escopo deste bug, achado
incidentalmente; provavelmente todos são no-ops inofensivos, mas caso alguma tela dependa de um
contraste visual que não está aparecendo, essa é a causa mais provável).

### Verificação de scroll/overlap sem depender de screenshot (CDP instável no ambiente)
Como `Page.captureScreenshot` frequentemente trava (~30s timeout) neste ambiente de automação, a
correção foi validada 100% via `javascript_tool`, comparando o necessário programaticamente:
`grid.scrollHeight > grid.clientHeight` (scroll ativo), contagem de linhas com
`getBoundingClientRect()` totalmente dentro do container (exatamente 5 linhas visíveis),
`document.elementFromPoint(x, y)` dentro da área do cabeçalho após rolar (deve retornar o `<TH>`,
nunca uma célula de linha) e `document.elementsFromPoint(x, y)` pra conferir a pilha de
empilhamento inteira naquele ponto (o `<TH>` deve ser sempre o primeiro/mais no topo).

---

## Simplificação de Tipos de Modalidade → Plantonista/Diarista (PINSAUDE-13.22)

Primeira de 4 tasks (13.22-13.25) que colapsam os 3 tipos de modalidade (PLANTAO/MENSAL/META)
em apenas 2 (PLANTONISTA/DIARISTA), unificando o vocabulário com o `tipo_medico` que já existia
em `frequencias_medicas`. Esta task cobre só a migration + entity/DTO + `TomadorService`; o motor
de cálculo do Diarista (valor mensal único, progresso semanal, coupling com a frequência) é
13.23.

### ⚠️ `docker exec` sem `-i` engole um heredoc silenciosamente — sem erro, sem efeito
Ao tentar rodar um bloco de SQL multi-statement via `docker exec pinsaude-postgres psql -U ... <<'EOF' ... EOF`,
o comando retornou sem nenhum erro e sem nenhuma mudança no banco — `docker exec` **precisa da
flag `-i`** para anexar o stdin do host ao processo dentro do container; sem ela, o heredoc nunca
chega ao `psql`, que simplesmente recebe EOF imediato e sai limpo (exit 0, sem output). Isso é
perigosamente silencioso — pareceu que o comando "não fez nada" em vez de sinalizar erro. Sempre
usar `docker exec -i ...` ao piping de heredoc/stdin para dentro de um container.

### Renomear/remover campo de entidade compartilhado entre 2 tasks "sequenciais" força um touch mínimo na task de trás
O plano original previa `TomadorModalidade.metaHoras`→`horasSemanais` (+ remover `unidadeCalculo`/
`metaDias`) só na 13.22, deixando o motor de cálculo (`FrequenciaService.calcularValorItem`) e o
progresso por bloco (`FrequenciaMedicaResponse.calcularProgressoMetas`) pra 13.23. Na prática,
como Java é estaticamente tipado, renomear/remover esses getters na entidade quebra a compilação
de QUALQUER arquivo que os referencie, mesmo que a lógica de negócio desses arquivos esteja fora
do escopo desta task. Resolvido com um **stub mínimo, sem implementar lógica nova**: `calcularValorItem`
virou `return modalidade.getValorCentavos();` incondicional (equivalente ao comportamento antigo
de PLANTAO/MENSAL — a proporcionalidade do extinto META fica pra 13.23 reimplementar do zero pro
Diarista) e `calcularProgressoMetas` virou `return List.of();`. Lição geral: ao quebrar uma
mudança de modelo de dados em tasks sequenciais, o campo/entidade só pode ser fisicamente
renomeado/removido na PRIMEIRA task se todo consumidor for tocado com um stub de compilação — não
dá pra "reservar" a remoção pra uma task futura sem quebrar o build imediatamente.

### `ADD CONSTRAINT ... CHECK (...) NOT VALID` — o padrão certo pra "regra nova só vale daqui pra frente"
Requisito de negócio: turno passa a ser obrigatório pra Plantonista, mas sem forçar retroativamente
as modalidades já cadastradas sem turno (1 registro real no ambiente). Um `CHECK` normal do Postgres
**valida todas as linhas existentes no momento em que é criado** — tentaria falhar a própria
migration por causa do registro legado. A saída limpa e nativa do Postgres é criar o constraint com
`NOT VALID`: não revalida as linhas já existentes na hora de criar, mas passa a ser aplicado
normalmente em todo INSERT/UPDATE daí em diante — inclusive se alguém editar a linha legada sem
corrigir o campo, a edição falha (confirmado manualmente via `PUT` na modalidade sem turno). Esse é
o primeiro uso de `NOT VALID` no projeto (V24-V27 sempre validavam o CHECK inteiro); vale reutilizar
esse padrão sempre que uma regra nova não puder ser aplicada retroativamente aos dados existentes.

### Backfill de `horas_semanais` pro extinto META/DIA é um placeholder, não um valor real
Das 2 modalidades META reclassificadas para DIARISTA: a que era META/HORA (`meta_horas=30`) migrou
naturalmente pra `horas_semanais=30` (o número já existia e fazia sentido como meta semanal). A que
era META/DIA (`meta_dias=3`, sem nenhuma métrica de horas registrada) **não tem conversão direta
possível** — a migration aplicou um valor placeholder (`20.00`) só pra satisfazer o novo `NOT NULL`
funcional. Esse valor precisa ser revisado/corrigido pela operação junto ao tomador real antes de
qualquer novo lançamento nessa modalidade específica — não é um dado confiável herdado do cadastro
anterior, é só o mínimo pra não deixar a linha inconsistente.

### Testando validação de regra de negócio sem reiniciar o serviço primeiro = testar código antigo
Confirmado de novo (mesma armadilha já documentada em EPIC-13.17/13.19.3): o processo Java do
faturamento em execução local tinha sido iniciado ANTES desta sessão de edição — os primeiros
testes manuais teriam validado o código desatualizado se o processo não tivesse sido identificado
e reiniciado (`Get-CimInstance Win32_Process -Filter "Name='java.exe'"` filtrando por
`CommandLine -like "*faturamento*"`, depois `Stop-Process` + `mvn spring-boot:run` em background)
antes de rodar qualquer `curl` de verificação.

---

## Motor de Cálculo do Diarista — valor mensal único + coupling + progresso semanal (PINSAUDE-13.23)

Segunda de 4 tasks (13.22-13.25) da simplificação de tipos de modalidade. Esta implementa a
mecânica de pagamento do Diarista: N lançamentos por mês (1 por dia trabalhado, cada um com
`valorUnitarioCentavos=0`), mas o valor total da frequência é o `valorCentavos` mensal fixo da
modalidade, somado **uma única vez**, independente de quantos dias foram lançados.

### Novo campo `progressoSemanal` ADICIONADO, não substituindo `progressoMetas`
O plano original cogitava renomear `progressoMetas` (usado até a 13.22 pro extinto acompanhamento
por bloco do META) para `progressoSemanal`. Na prática isso quebraria o frontend **já em produção**
(shippado no EPIC-13.21): `FrequenciasPage.tsx`/`PortalFrequenciaPage.tsx` fazem
`mesclarProgressoComDraft(freq.progressoMetas, draftMeta)`, que chama `.map()` sobre esse array — se
o campo simplesmente sumisse do JSON (virasse `undefined`), essas duas telas quebrariam com
`TypeError: Cannot read properties of undefined` ao abrir QUALQUER frequência, não só as Diarista.
Solução: `progressoMetas` continua existindo no response (sempre `[]`, já era assim desde a 13.22)
e `progressoSemanal` foi **adicionado como campo novo**, com seu próprio DTO
(`FrequenciaSemanaProgressoResponse`). Isso mantém compatibilidade retroativa total com telas que
ainda não foram atualizadas — lição geral: ao evoluir um contrato de API já consumido por um
frontend shippado, prefira ADITIVO a RENOMEAR/REMOVER, mesmo que o campo antigo fique
permanentemente vazio/morto até a próxima limpeza (que aqui é a 13.24/13.25).

### Agregação "uma vez por frequência" no Fechamento — padrão de 2 passadas
`FechamentoService.computeAggregation` somava tudo num único loop `for (FrequenciaItem item :
todosItens)`. Como cada item Diarista vale R$0, esse loop sozinho nunca capturaria o valor mensal
fixo. A solução foi uma **segunda passada**, depois do loop principal: agrupar `todosItens` por
`(frequenciaId, modalidadeId)` filtrando só modalidades DIARISTA, e para cada combinação distinta
somar `modalidade.valorCentavos` uma única vez nos 3 acumuladores (`modalidadeAgg`,
`grupoSetorTotal`, `agrupado`) — sem tocar no `count` (`ct[0]`) da modalidade, que já é
corretamente incrementado por item no loop principal (reflete "quantos dias trabalhados", uma
métrica útil mesmo não afetando o total em dinheiro). Validado manualmente via API real: uma
frequência Diarista com 4 dias lançados no mês gerou `quantidade: 4` mas `totalCentavos: 1500000`
(não 4×) no preview do Fechamento — a `Producao`/`ParticipacaoProducao` criada em `executar()`
herda esse total correto automaticamente, sem nenhuma mudança adicional no método `executar()`.

### Coupling Frequência↔Modalidade — `tipoMedico` nulo faz bypass (compat com dado legado)
`FrequenciaMedica.tipoMedico` é nullable no banco (coluna criada em V20, EPIC-13.11, antes de ser
obrigatória na request) — o ambiente de dev tem 1 frequência real com esse campo nulo. A validação
de coupling (`modalidade.getTipo().equals(frequencia.getTipoMedico())`) só é aplicada quando
`tipoMedico != null`; frequências legadas sem esse campo continuam aceitando qualquer modalidade,
exatamente como sempre aceitaram.

### ⚠️ Ocorrências do catálogo pra Diarista — bloqueio removido depois (ver seção pós-13.25 "Revertido logo em seguida")
Esta task bloqueava ocorrência do catálogo pra modalidade Diarista com 422 (`ocorrenciaId != null
&& tipo == DIARISTA`), porque o % incide sobre `modalidade.valorCentavos` (o valor do MÊS inteiro
pro Diarista, não de um dia) — uma ocorrência "Feriado +50%" produziria um bônus de 50% de um
salário mensal inteiro. **O cliente pediu a remoção dessa trava logo depois** (mesmo dia,
documentado na seção "Horário de Entrada/Saída... — Revertido logo em seguida" mais abaixo neste
arquivo): `validarOcorrenciaNaoSeAplicaADiarista` não existe mais no `FrequenciaService`. A
ressalva matemática acima continua válida como conhecimento de domínio, só deixou de ser imposta
pelo sistema.

### Testes: `FrequenciaServiceTest` ganhou fixture de data configurável
`itemFixture` tinha `dataExecucao` hardcoded (`2026-07-05`) — inútil pros testes de progresso
semanal, que precisam de datas em semanas ISO diferentes de propósito. Adicionado parâmetro
`LocalDate dataExecucao` à assinatura (sem outros callers pra quebrar, já que a 13.22 tinha deixado
esse fixture temporariamente sem uso). Datas de teste verificadas com `node -e "new
Date(...).toLocaleDateString('en-US',{weekday:'long'})"` antes de escrever as asserções, pra não
assumir de cabeça em que dia da semana uma data cai.

---

## Frontend: Cadastro de Modalidade Simplificado — Plantonista/Diarista (PINSAUDE-13.24)

### Mudar um `interface` exportado quebra a compilação em arquivos fora do escopo da task — mesmo padrão do backend, agora em TypeScript
Trocar `TomadorModalidade`/`TomadorModalidadeRequest` (`tomadoresApi.ts`) de 3 tipos
(PLANTAO/MENSAL/META) pra 2 (PLANTONISTA/DIARISTA) quebrou a compilação em **3 arquivos** que a
task não menciona: `FrequenciasPage.tsx`, `PortalFrequenciaPage.tsx` (cópia quase idêntica —
duplicação já documentada) e `FechamentoPage.tsx`. O TypeScript, assim como o Java, força um
"minimal compile-safe touch" nesses arquivos: ajustar só o necessário pra compilar sem quebrar o
comportamento, sem implementar a lógica completa das tasks seguintes (13.25 — lançamento com
acompanhamento semanal). `tsc --noEmit -p tsconfig.json` (de dentro de `apps/web`) é o jeito mais
rápido de enumerar exatamente quais arquivos/linhas quebram antes de sair editando.

### Máquina de "progresso da meta" (EPIC-13.19.4) virou código morto — neutralizada, não removida
`FrequenciasPage.tsx`/`PortalFrequenciaPage.tsx` tinham um sistema inteiro de prévia em tempo real
da barrinha de progresso (tipo `DraftMetaEntry`, `computeRestante`/`computeBlocos`,
`mesclarProgressoComDraft`, componente `ProgressoMetas`) construído em cima do extinto tipo META.
Como o backend (`progressoMetas`) sempre retorna `[]` agora, esse sistema nunca recebe dado — mas
continua compilando porque opera sobre `FrequenciaModalidadeProgresso` (tipo próprio, não derivado
de `TomadorModalidade`). Em vez de arrancar tudo (escopo da 13.25, que substitui por acompanhamento
semanal), o `useEffect` que alimentava o draft foi só neutralizado pra sempre chamar
`onDraftChange([])` — minimiza o diff, mantém os contratos de prop intactos.

### `precisaHorasTrabalhadas` foi além do compile-safe — julgamento de risco, não escopo creep
Deixar essa função retornando `false` pra DIARISTA (só pra compilar) faria o campo "Horas
trabalhadas" nunca aparecer nesse tipo — e o backend (13.23) exige `horasTrabalhadas` pra item
Diarista, rejeitando com 422 sem nenhum jeito de corrigir pela UI. Corrigido pra `m?.tipo ===
'DIARISTA'` de verdade (comportamento correto, não só compilável) — julgado baixo risco/alto valor
o suficiente pra incluir nesta task em vez de esperar a 13.25.

### Deslocamento passa a aparecer nos 2 tipos — antes só existia visualmente pra Plantão
O campo `deslocamentoCentavos` sempre foi salvo pelo backend independente do tipo
(`TomadorService.criarModalidade`/`atualizarModalidade` nunca zeram esse campo em
`aplicarCamposPorTipo`), mas o formulário anterior (`TomadorGruposModal.tsx`) só renderizava o
input de Deslocamento quando `isPlantao` — modalidades MENSAL/META nunca tinham como cadastrar
deslocamento pela UI (só via API direta). Corrigido: Diarista agora mostra o campo Deslocamento
lado a lado com o Valor Mensal, refletindo que reembolso de transporte por lançamento é ortogonal
ao salário mensal fixo (decisão já confirmada no plano da 13.20-13.25).

### Turno passa de opcional pra obrigatório (Plantonista) — sem migration retroativa
Turno/horário eram opcionais desde as migrations V25/V26 (EPIC-13.17). A 13.22 (backend) reverteu
isso: `TomadorService.aplicarCamposPorTipo` agora lança 422 se `turno`/`horario`/`horas` vierem
nulos pra PLANTONISTA — mas só nos cadastros/edições **novos**, sem migration forçando um valor nos
registros legados que ficaram sem turno. O form (`ModalidadeFormInline`) reflete isso: `<select>`
de Turno perdeu a opção "Não especificar", virou `*` obrigatório, e `salvarModalidade` valida os 3
campos antes de montar o request — mensagens de erro espelham 1:1 as do backend ("Turno é
obrigatório para modalidade Plantonista", etc.), então o teste manual de bloqueio bate exatamente
com a mensagem que a API devolveria numa tentativa direta.

### Teste manual via API real confirmou dado já migrado da 13.22/13.23 — sem massa fake
O tomador SESA (`5ccaf956-e9d2-46ba-a1a9-f375d1386d73`, mesmo usado em sessões anteriores) já tinha
5 modalidades reclassificadas em produção local (3 PLANTONISTA + 2 DIARISTA, migradas pela V31 da
13.22) — a aba "Modalidades" renderizou a tabela inteira corretamente (badges PLANTONISTA/DIARISTA,
coluna "Horas/Semana") sem precisar criar nenhum dado de teste só pra validar a leitura. Os 2
registros de teste criados para validar bloqueio de submit (Plantonista sem turno, Diarista sem
horas semanais) foram removidos via `DELETE /api/tomadores/{id}/modalidades/{modId}` direto pela
API ao final — evita o `window.confirm` nativo do botão de lixeira da UI, que trava a automação via
CDP (mesma armadilha já documentada em sessões anteriores).

---

## Lançamento de Plantões com Filtro por Tipo de Escala + Progresso Semanal do Diarista (PINSAUDE-13.25)

Fecha o EPIC de simplificação de modalidades (13.22-13.25): as telas de lançamento de plantão
(`FrequenciasPage.tsx`, `PortalFrequenciaPage.tsx`) passam a filtrar o dropdown de modalidade pelo
`tipoMedico` da frequência aberta, e ganham o bloco "Progresso Semanal" consumindo o campo
`progressoSemanal` do backend (PINSAUDE-13.23).

### A máquina de "progresso da meta" (dead code desde a 13.24) foi finalmente removida, não só neutralizada
`DraftMetaEntry`, `computeRestante`/`computeBlocos`, `mesclarProgressoComDraft` e o componente
`ProgressoMetas` (EPIC-13.19.4, baseados no extinto tipo META) nunca mais recebiam dado desde a
13.24 (`freq.progressoMetas` sempre `[]`) — só continuavam compilando. Esta task finalmente os
removeu por completo (junto com o prop `onDraftChange` de `PlantaoFormPanel`/`PlantaoGridPanel` e o
estado `draftMeta`/`draftIds` em `PainelFrequencia`/`FrequenciaItensPanel`), substituindo por
`ProgressoSemanal` — um componente novo e mais simples, sem prévia em tempo real (ao contrário da
barrinha antiga, que atualizava enquanto o usuário digitava): o bloco só reflete o que já foi
persistido, porque cada `handleAdd`/`handleAddGrid`/`handleEdit`/`handleRemove` já recarrega a
frequência inteira via `frequenciasApi.buscarPorId` logo em seguida — não há necessidade de
duplicar no frontend a lógica de agrupamento por semana ISO que o backend já faz.

### Filtro de modalidade por Tipo de Escala — prop `tipoMedico` passado explicitamente, não inferido
`PlantaoFormPanel`/`PlantaoGridPanel` ganharam uma prop obrigatória `tipoMedico: 'PLANTONISTA' |
'DIARISTA' | null` (o `null` cobre frequências legadas sem esse campo — nesse caso não filtra,
mantém o comportamento anterior). O filtro é aplicado no mesmo `.then()` que já busca as
modalidades do tomador: `ms.filter(m => m.tipo === tipoMedico)` antes do `.filter(m => m.ativo)`
de sempre. `tipoMedico` vem sempre de `freq.tipoMedico` (nunca recalculado) — nenhuma modalidade
"errada" pode ser mostrada mesmo que o catálogo do tomador tenha os dois tipos misturados.

### ⚠️ Revertido logo em seguida: Ocorrência do catálogo passou a ser permitida em qualquer Tipo de Escala
A restrição original desta task (Ocorrência oculta/desabilitada — "N/A (Diarista)" — pra modalidade
Diarista, com `validarOcorrenciaNaoSeAplicaADiarista` bloqueando com 422 no backend) foi **revertida
no mesmo dia**, a pedido do cliente: ele quer poder selecionar qualquer ocorrência do catálogo
independente do Tipo de Escala. `validarOcorrenciaNaoSeAplicaADiarista` foi removida do
`FrequenciaService` (backend não bloqueia mais); no frontend, `isDiarista`/`isDiaristaRow` deixaram
de existir como aliases pra essa checagem — `precisaHorasTrabalhadas`/`precisaHorasRow` continuam
existindo (ainda controlam só o campo de horário, que segue exclusivo do Diarista), mas não têm mais
nenhuma relação com a visibilidade da Ocorrência. O `<select>` de Ocorrência (form de 1 plantão e
grid, admin e portal) voltou a ficar sempre habilitado com "Nenhuma"/"Sem ocorrências" padrão — sem
nenhuma pista visual de tipo. **A ressalva de design documentada originalmente continua válida
como conhecimento de domínio** (o % de uma ocorrência incide sobre `modalidade.valorCentavos`, que
pro Diarista é o valor do MÊS inteiro — um percentual gera um valor proporcionalmente maior que
numa modalidade Plantonista), só que agora é uma escolha consciente do cliente, não mais bloqueada
pelo sistema. Testado via API real: 10% de ocorrência sobre uma modalidade Diarista de R$11.153,10
soma R$1.115,31 ao item — matemática correta, sem nenhum tratamento especial por tipo.

### `frequenciaPdf.ts` — achado incidental confirmado: rótulo mentia sobre o conteúdo há várias EPICs
O campo "Especialidade Médica:" no PDF sempre imprimiu `freq.tipoMedico` (PLANTONISTA/DIARISTA) —
nunca existiu uma especialidade médica de verdade nesse campo (o campo real `especialidade` da
`FrequenciaMedica` nem é usado no PDF). Corrigido só o rótulo (`"Tipo de Escala:"`), sem nenhuma
mudança de dado — o `freq.tipoMedico` já vem certo desde sempre.

### Teste manual com múltiplas abas — sessionStorage não é compartilhado entre abas, mesmo mesma origem
Confirmado de novo nesta sessão (já suspeitado antes): abrir uma nova aba do Chrome via
`tabs_create_mcp` e navegar para `localhost:3000` **não** herda o `sessionStorage` da aba anterior,
mesmo sendo a mesma origem — `sessionStorage` é escopado por *browsing context* (aba), não por
origem. Cada aba nova precisa de sua própria injeção de token via `javascript_tool` antes de
navegar para uma rota protegida (senão cai em `/login`).

### CDP trava após `window.open()` real (não só após muitas navegações) — usar `Gerar PDF` derruba a aba
Clicar em "Gerar PDF" (que chama `window.open('', '_blank', ...)`, ver `frequenciaPdf.ts`) travou o
`Page.captureScreenshot`/`Runtime.evaluate` da aba de origem com timeout de 30-45s, mesmo a
requisição HTTP subjacente (`PUT /gerar-pdf`) tendo sido concluída com sucesso no backend antes do
travamento (confirmado depois: o status da frequência avançou para `AGUARDANDO_ASSINATURA`
normalmente). Reforça a orientação já documentada (EPIC-14.7/15.9): abrir uma aba nova é o
workaround, não tentar recuperar a aba travada — mas agora com um gatilho adicional identificado
(popup real via `window.open`, não só sessão longa).

### Teste manual do preview de Fechamento confirmou a agregação "uma vez por modalidade Diarista"
`GET /api/fechamentos/preview` para a competência de teste retornou `quantidade: 3` (os 3
lançamentos) mas `totalCentavos` igual ao valor mensal cadastrado da modalidade — nunca 3× esse
valor — confirmando que a agregação implementada na 13.23 (`FechamentoService.computeAggregation`,
soma o `valorCentavos` da modalidade Diarista uma única vez por frequência) segue correta e não
precisou de nenhuma mudança nesta task, apesar do lançamento ter sido feito via UI/grid (não só
via chamadas diretas de teste automatizado).

---

## Horário de Entrada/Saída no Lançamento Diarista — Cálculo Automático de Horas (pós-EPIC-13.25)

Pedido do cliente: no lançamento de plantão de modalidade Diarista, em vez do médico digitar a
quantidade de horas trabalhadas diretamente, ele digita a hora de entrada e a hora de saída
daquele dia — o sistema calcula a quantidade. O PDF da frequência (Rubrica/Ocorrência) também
precisa mostrar esse horário digitado, já que a modalidade Diarista nunca teve turno/horário
cadastrados (só Plantonista tem).

### `horasTrabalhadas` deixou de ser um campo aceito do cliente — vira 100% derivado
`FrequenciaItemRequest` trocou o campo `horasTrabalhadas` (BigDecimal) por `horaInicio`/`horaFim`
(`LocalTime`, nullable). `FrequenciaService` ganhou `calcularHorasTrabalhadas(modalidade, req)`,
chamado antes de `calcularValorItem` em `adicionarItem`/`atualizarItem`: para PLANTONISTA retorna
`null` (nunca usou esse campo); para DIARISTA exige os dois horários (422 se faltar algum),
rejeita `horaInicio == horaFim` (422 — mensagem "Horário de saída deve ser diferente do horário
de entrada") e calcula a duração com `Duration.between(horaInicio, horaFim)`. **Turnos que
atravessam a meia-noite são detectados automaticamente**: `duracao.isNegative()` (ex.: 19:00 →
07:00 dá uma duração negativa em `Duration.between`) soma 24h — testado e confirmado via API que
19:00 às 07:00 calcula corretamente 12h. `FrequenciaItem` (entidade) ganhou as colunas
`hora_inicio`/`hora_fim` (`TIME`, nullable) — migration `V32__add_hora_inicio_fim_frequencia_itens.sql`,
com `CHECK (hora_inicio IS NULL OR hora_fim IS NULL OR hora_inicio <> hora_fim)` como backstop do
banco (a validação de negócio já bloqueia no service, mas segue o padrão do projeto de sempre
adicionar o CHECK espelhando a regra).

### `FrequenciaItemResponse.horaInicio/horaFim` serializam como "HH:mm:ss", não "HH:mm"
Diferente do que se poderia esperar de `DateTimeFormatter.ISO_LOCAL_TIME` (que omite segundos
quando são zero), o Jackson `jackson-datatype-jsr310` do Spring Boot 3.2.5 serializa `LocalTime`
sempre com segundos — confirmado empiricamente via `curl` (`"horaInicio":"07:00:00"`). O frontend
sempre usa `.slice(0, 5)` ao ler esses campos (tanto para preencher `<input type="time">` quanto
para exibir "07:00 às 15:00") — nunca assumir que o valor já vem no formato "HH:mm" pronto para
uso direto num input nativo.

### Preview de horas no frontend duplica a lógica do backend — mesmo padrão já estabelecido no projeto
`calcularHorasEntrePeriodo(horaInicio, horaFim)` (duplicada em `FrequenciasPage.tsx` e
`PortalFrequenciaPage.tsx`, mesmo padrão de `calcularValorPreview`/`calcularValorOcorrenciaPreview`
já documentado) espelha `FrequenciaService.calcularHorasTrabalhadas` só para feedback visual antes
de salvar — usa strings "HH:mm" (minutos totais, sem `Duration`), soma 24h quando o resultado é
`<= 0`. O valor real sempre vem recalculado do servidor na resposta.

### Grid (`PlantaoGridPanel`) trocou 1 coluna "Horas" por 2 inputs de horário na mesma célula
Em vez de adicionar uma coluna nova à tabela (que exigiria recalcular `colSpan`/larguras em vários
lugares), a coluna "Horário" (renomeada de "Horas") passou a conter dois `<input type="time">`
lado a lado com um "às" entre eles, dentro da mesma `<td>` — mesmo padrão de disable/highlight
vermelho (`linhasSemHoras`) já usado para o antigo input numérico único, só que agora `updateRow`
verifica `patch.horaInicio || patch.horaFim` (em vez de `patch.horasTrabalhadas`) pra limpar o
destaque. `PlantaoRow.horasTrabalhadas: string` virou `horaInicio: string` + `horaFim: string`.

### PDF — Horário do item sobrepõe o Horário da modalidade, Turno nunca é preenchido pro Diarista
`frequenciaPdf.ts` ganhou `formatHorarioItem(item)` (retorna `"HH:mm às HH:mm"` a partir de
`item.horaInicio`/`item.horaFim`, ou `null` se ausente). A coluna "Horário" da tabela de plantões
usa `formatHorarioItem(item) ?? item.modalidadeHorario ?? ''` — Diarista sempre tem
`modalidadeHorario = null` (a modalidade em si não tem esse campo), então o item-level sempre
vence quando presente; Plantonista nunca tem `horaInicio`/`horaFim`, então cai no
`modalidadeHorario` de sempre, sem regressão. A coluna "Turno" **não** foi alterada — continua
`item.modalidadeTurno ?? ''`, que fica vazia pra Diarista por design (não existe conceito de turno
digitado nesse fluxo, só um intervalo de horário). `gerarOcorrencia()` (texto auto-gerado da coluna
Ocorrência quando o campo livre está vazio) também prioriza `formatHorarioItem(item)` sobre
`modalidadeHoras` — confirmado no PDF real: item Diarista gerou "SEGUNDA-FEIRA - 07:00 às 15:00"
em vez do antigo "SEGUNDA-FEIRA" (sem turno/horas, já que a modalidade não tinha nenhum dos dois).

### Testando `window.open()` sem travar a aba — interceptar antes de clicar em "Gerar PDF"
Confirmado de novo nesta sessão (mesma armadilha documentada após a 13.25): clicar em "Gerar PDF"
de verdade trava a aba via CDP (`Page.captureScreenshot`/`Runtime.evaluate` com timeout de
30-45s). Desta vez, em vez de aceitar a perda da aba e abrir uma nova, um `javascript_tool`
rodado **antes** do clique substituiu `window.open` por um stub que só captura o HTML gerado
(`window.__capturedHtml`) sem criar uma janela de verdade — permite inspecionar o conteúdo exato
do PDF (`window.__capturedHtml`) via `javascript_tool` depois, sem nunca travar a aba. Padrão
reutilizável para qualquer teste manual futuro que precise inspecionar o HTML de
`abrirPdfFrequencia`/`window.open` sem esse risco.

### `sessionStorage` não é compartilhado entre abas — confirmado outra vez, agora com token expirado no meio do teste
O token injetado numa aba fica preso àquela aba (mesma origem, mas `sessionStorage` é por
*browsing context*). Como o realm Keycloak deste ambiente expira o access token em ~30 minutos,
uma sessão de teste manual longa (várias telas: admin grid, admin edição, PDF, portal) frequentemente
precisa de um novo `POST /realms/pinsaude/protocol/openid-connect/token` a cada nova aba aberta —
não vale reaproveitar um token de sessões anteriores da mesma conversa sem checar a idade.

---

## Modalidade/Ocorrência Fixas na Criação da Frequência (PINSAUDE-13.26)

Modalidade (obrigatória) e Ocorrência (opcional) passam a ser escolhidas **uma única vez** no
modal "Nova Frequência" — o formulário de lançamento de plantão (grid e painel de 1 item, admin e
Portal) não pergunta mais nenhuma das duas; todo item lançado usa sempre o valor fixo da
frequência.

### Dual-path via coluna nullable — nunca migra dado legado à força
`frequencias_medicas.modalidade_id`/`ocorrencia_id` (migration V33) são **nullable** de propósito.
Investigação direta no banco de dev (antes de decidir o design) encontrou frequências reais com
até 5 modalidades distintas entre os itens já lançados — inviabiliza qualquer "modalidade única"
retroativa nesses casos. Backfill (`array_agg(DISTINCT modalidade_id))[1] ... HAVING
COUNT(DISTINCT modalidade_id) = 1`) só preenche `modalidade_id` quando **todos** os itens já
lançados usam a mesma modalidade; frequências com modalidades variadas ficam com `modalidade_id
NULL` e continuam para sempre no fluxo antigo (seletor por lançamento, sem regressão). O
`FrequenciaService` resolve isso com um único helper:
```java
private UUID resolverModalidadeIdParaItem(FrequenciaMedica f, UUID reqModalidadeId) {
    if (f.getModalidadeId() != null) return f.getModalidadeId();  // fixa — ignora o request
    if (reqModalidadeId == null) throw new ResponseStatusException(UNPROCESSABLE_ENTITY, "...");
    return reqModalidadeId;  // legado — exige como sempre
}
```
Ocorrência segue o mesmo princípio, mas mais estrito: `f.getOcorrenciaId() != null ?
f.getOcorrenciaId() : req.ocorrenciaId()` — quando a frequência tem modalidade fixa mas **nenhuma**
ocorrência foi escolhida na criação, nenhum item dela jamais terá ocorrência (não há fallback por
item, diferente da modalidade).

### ⚠️ PostgreSQL não tem `MIN(uuid)`/`MAX(uuid)` — usar `array_agg(DISTINCT ...)[1]`
Migration V33 tentou `SELECT frequencia_id, MIN(modalidade_id) ... GROUP BY frequencia_id HAVING
COUNT(DISTINCT modalidade_id) = 1` e falhou com `ERROR: function min(uuid) does not exist`. UUID
não tem operador de ordenação natural no Postgres, então os agregados `MIN`/`MAX` simplesmente não
existem para esse tipo. Solução: `(array_agg(DISTINCT modalidade_id))[1]` — pega o único valor
distinto (já garantido pelo `HAVING COUNT(DISTINCT ...) = 1` da mesma query), sem depender de
ordenação.

### ⚠️ `Map.of()` (imutável) lança NPE em `.get(chaveNula)` — `Collectors.toMap` (HashMap) não
Um "otimização" `modalidadeIds.isEmpty() ? Map.of() : modalidadeRepo.findAllById(...).stream()
.collect(Collectors.toMap(...))` quebrou 5 testes com `NullPointerException` em
`ImmutableCollections$MapN.get()`. Causa: `Map.of()` é uma coleção imutável que **rejeita
explicitamente chaves `null`** em `.get()` — a maioria dos itens de frequência não tem
`ocorrenciaId` (campo opcional), então `ocorrenciasMap.get(null)` é uma chamada rotineira, e o
`Collectors.toMap(...)` original (que sempre produz um `HashMap` normal, tolerante a
`.get(null) → null`) nunca tinha esse problema. **Nunca** usar `Map.of()` como atalho para o caso
"lista de IDs vazia" quando o mapa resultante for consultado depois com uma chave potencialmente
nula — deixar o `Collectors.toMap(...)` rodar incondicionalmente (uma lista vazia já produz um
`HashMap` vazio, sem custo extra real).

### Exclusão de frequência — só em RASCUNHO, decisão conservadora
Como modalidade/ocorrência não são editáveis depois de criada a frequência, a única forma de
corrigir uma escolha errada é excluir e criar de novo. `DELETE /api/frequencias/{id}`
(`FrequenciaService.excluir`) só permite quando `status == "RASCUNHO"` (antes de gerar PDF) — decisão
conservadora para nunca arriscar apagar algo já compartilhado/assinado. Itens são apagados em
cascata pela FK já existente (`frequencia_itens.frequencia_id ON DELETE CASCADE`, desde a V18) —
nenhum código de limpeza manual necessário no service.

### Frontend — grid/form trocam de layout conforme `freq.modalidadeId`, não um prop booleano solto
`PainelFrequencia`/`FrequenciaItensPanel` constroem um objeto `modalidadeFixa: TomadorModalidade |
null` a partir dos campos já embutidos no `FrequenciaMedicaResp` (`modalidadeNome`, `modalidadeTipo`,
`modalidadeTurno`, etc. — todos já existiam desde EPIC-13.19-13.25, reaproveitados aqui) e passam
para `PlantaoGridPanel`/`PlantaoFormPanel`. Quando não-nulo: a grade perde as colunas
Modalidade/Ocorrência por completo (não só desabilitadas) e mostra um aviso fixo
("Modalidade: X · Ocorrência: Y") acima da tabela; o formulário de 1 item mostra o nome da
modalidade como texto read-only em vez de um `<select>`. Quando nulo (frequência legada): as duas
telas continuam pixel-a-pixel idênticas ao comportamento anterior — nenhum branch novo é executado.
Testado ao vivo abrindo uma das frequências reais com 3 modalidades distintas encontradas na
investigação: seletor por lançamento intacto, zero regressão.

### Teste manual confirmou o "tomador duplicado (mesmo CNPJ)" já documentado — não é bug desta task
Ao testar o Portal com o médico `medico@pinsaude.com.br` (mesmo "Medico Teste" usado no admin), o
tomador "SECRETARIA DA SAUDE DO ESTADO DO CEARA" apareceu duas vezes no dropdown de tomador (dois
registros com IDs diferentes, mesmo CNPJ — já documentado em EPIC-15.11). Um dos dois não tem
nenhum grupo/modalidade cadastrado (mostra "Nenhum setor cadastrado"/"Nenhuma modalidade..."); o
outro tem o catálogo completo. Nenhuma mudança de código necessária — só uma armadilha a lembrar
ao testar manualmente esse tomador específico no ambiente de dev.

---

## Ajuste pós-implantação: Ocorrência fixa aplica valor uma única vez, não por lançamento

### Bug reportado pelo cliente logo após o merge da PINSAUDE-13.26
A implementação original da PINSAUDE-13.26 (modalidade/ocorrência fixas na criação da
frequência) continuou aplicando o valor da ocorrência **por item lançado** — mesmo cálculo de
antes, quando a ocorrência era escolhida por lançamento. Como agora a ocorrência é escolhida
**uma única vez** para toda a frequência, isso inflava o total: 5 plantões lançados = 5× o valor
da ocorrência, quando o esperado é que o valor seja somado **uma única vez sobre o valor
cadastrado da modalidade**, independente de quantos plantões forem lançados. Mesmo espírito já
usado para o valor mensal do Diarista (`valorMensalDiaristaUnico`, EPIC-13.23) — a ocorrência fixa
segue exatamente o mesmo padrão "somar uma vez, não por item".

### Backend — item nunca mais resolve/valora ocorrência quando a frequência tem modalidade fixa
`FrequenciaService.adicionarItem`/`atualizarItem`: `TomadorOcorrencia ocorrencia = f.getModalidadeId()
== null ? resolverOcorrencia(req.ocorrenciaId()) : null;` — em modo fixo, `ocorrencia` é sempre
`null`, então `item.setOcorrenciaId(null)` e `item.setOcorrenciaValorCentavos(null)` (via
`calcularValorOcorrencia(null, ...)`, que já retornava `null` para ocorrência ausente). Só
frequências legadas (sem modalidade fixa) continuam resolvendo e valorando ocorrência por item,
exatamente como antes — sem regressão nesse caminho.

### `FrequenciaMedicaResponse` — novo campo `ocorrenciaValorCentavos` + soma condicional
Novo método estático `calcularValorOcorrenciaUnico(modalidadeFreq, ocorrenciaFreq)` (mesma fórmula
de `FrequenciaService.calcularValorOcorrencia`, duplicada por ser contexto estático de DTO sem
acesso a uma instância do service) calcula o valor **sempre** (mesmo com 0 itens — vira o campo
`ocorrenciaValorCentavos` do response, usado como preview no frontend, análogo a
`modalidadeValorCentavos`). Mas só entra em `totalValorCentavos` quando `!itens.isEmpty()` — mesmo
critério de `valorMensalDiaristaUnico`: sem nenhum plantão lançado, não faz sentido aplicar o bônus.

### `FechamentoService` — terceira passada de agregação, ganhou dependência nova
A agregação de Fechamento (`computeAggregation`) somava o valor de ocorrência por item (dentro do
loop principal, via `item.getOcorrenciaValorCentavos()`) — com o item agora sempre `null` em modo
fixo, essa soma simplesmente não acontecia mais, subtraindo silenciosamente o valor do fechamento.
Corrigido com uma **terceira passada** (depois do loop principal de itens e da passada do valor
mensal Diarista): para cada frequência com `modalidadeId != null && ocorrenciaId != null` **e** que
já tenha pelo menos 1 item lançado (`frequenciasComItem`, um `Set<UUID>` derivado de
`todosItens`), soma o valor da ocorrência uma única vez nos 3 acumuladores
(`modalidadeAgg`, `grupoSetorTotal`, `agrupado`) — mesmo padrão já usado pelo bloco Diarista.
`FechamentoService` ganhou `TomadorOcorrenciaRepository` como nova dependência de construtor —
`FechamentoServiceTest` precisou de `@Mock TomadorOcorrenciaRepository ocorrenciaRepo` com stub
padrão `findAllById(any()) → List.of()` no `setUp()` (senão todo teste que chama
`preview`/`executar` quebra com NPE, mesmo os que não têm nenhuma ocorrência envolvida — o método
`computeAggregation` sempre chama `ocorrenciaRepo.findAllById(...)` incondicionalmente).

### Frontend — coluna "OCORRÊNCIA" da tabela de itens fica vazia por design em modo fixo
Como o item não carrega mais `ocorrenciaId`/`ocorrenciaValorCentavos` quando a frequência tem
modalidade fixa, a coluna de ocorrência de cada linha da tabela simplesmente fica vazia (`—`) —
não é um bug, é o resultado esperado de mover a exibição do valor para o nível da frequência. O
aviso informativo em `PlantaoGridPanel`/`PlantaoFormPanel` ("Modalidade: X · Ocorrência: Y") ganhou
o valor com o texto explícito **"aplicada uma única vez, não por plantão"** para deixar claro ao
usuário que o valor não se repete a cada lançamento — sem essa explicitação, o comportamento novo
(valor não aparece mais nas linhas da tabela) parecia "o valor sumiu", quando na verdade só mudou
de lugar (agora é somado uma vez no total apurado da frequência).

### Teste manual via API — confirma o cálculo exato antes de testar a UI
Testado direto via `fetch` (mais rápido e determinístico que clicar na UI): criada frequência com
modalidade "plantão 6h" (R$801,48) + ocorrência "Bonificação" (10%, sem valor fixo) → `POST
/api/frequencias` já retorna `ocorrenciaValorCentavos: 8015` (preview, 10% de 80148 arredondado
HALF_UP) com `totalValorCentavos: 0` (sem itens ainda). Após 3 `POST .../itens`, cada item retorna
`ocorrenciaId: null`/`ocorrenciaValorCentavos: null` (não mais valorado por item) e o `GET
/api/frequencias/{id}` final confirma `totalValorCentavos: 248459` = 3×80148 + 8015 (não 3×8015).
Confirmado também na UI: banner mostra "Ocorrência (aplicada uma única vez, não por plantão):
Bonificação +R$ 80,15", "TOTAL APURADO: R$ 2.484,59", e cada linha da tabela mostra "—" na coluna
Ocorrência.

---

## PDF de Frequência — Ajuste Visual para Igualar ao Formulário Original (pós-EPIC-13)

Cliente pediu 3 correções pontuais em `frequenciaPdf.ts` (`buildHtml`) para o PDF ficar fiel ao
formulário oficial impresso (preto e branco, sem elementos de identidade visual do sistema).

### 1. Remoção de toda cor de destaque — só preto
`.field-label-cell` (laranja `#c25a00`), `.field-value-empresa` (laranja), `.field-value-medico`
(azul `#0047ab`) e `.footer` (cinza `#888`) usavam cores para diferenciar visualmente os campos —
eram decisões de design do sistema, não do formulário oficial. Todas trocadas para `#000` (preto).
Backgrounds em escala de cinza (`thead` `#e0e0e0`, zebra striping `#fafafa`) foram mantidos — não
são "cor" no sentido que o cliente pediu (são tons de cinza estruturais, o próprio formulário
impresso em P&B já tem esse tipo de sombreamento).

### 2. "Barra" entre Tipo de Escala e Setor era um `border-left` de CSS, não um caractere literal
O cliente descreveu "Diarista | Emergência Clínica" como se houvesse um pipe (`|`) separando os
dois valores — na real não existe nenhum caractere `|` no HTML gerado, o efeito visual vinha de
`.field-setor-cell { border-left: 1px solid #000 !important; }`, a borda entre a célula de
`freq.tipoMedico` e a célula de `freq.servicoOperacionalNome` (mesma linha da tabela de campos,
via `colspan`). Removido o `border-left` — as duas células continuam sendo `<td>` separados no
HTML/DOM (nenhuma mudança estrutural), só sem a linha visual entre elas.

### 3. Assinaturas: Horário passa a fazer parte da coluna "Direção Médica", não do "Prestador"
Layout anterior: `colspan="3"` (Data+Turno+Horário) = Prestador, 1 col (Rubrica) = Direção Médica,
1 col (Ocorrência) = Diretor Administrativo. Cliente pediu 2+2+1: Prestador = Data+Turno,
Direção Médica = Horário+Rubrica, Diretor Administrativo = Ocorrência (inalterado). Só o `colspan`
das duas primeiras células de `sig-space-row`/`sig-label-row` mudou (`3`→`2`, `1`→`2`); a tabela de
plantões acima (`table.plantoes`) e suas 5 colunas (`col-data`/`col-turno`/`col-horario`/
`col-rubrica`/última) não mudaram — o `colgroup` do `sig-table` já replicava essas mesmas 5
colunas antes da mudança, só a forma de agrupá-las via `colspan` mudou.

### Verificação sem depender de screenshot (CDP instável neste ambiente, ver seções anteriores)
Mesmo padrão já documentado (interceptar `window.open` para capturar o HTML sem abrir janela real)
— mas desta vez, em vez de só inspecionar a string do HTML capturado, o HTML foi injetado num
`<iframe>` na própria página (`iframe.contentDocument.write(html)`) e os estilos foram checados via
`getComputedStyle` dentro do iframe (`color` de `.field-label-cell`/`.field-value-empresa`/
`.field-value-medico`/`.footer` → todos `rgb(0, 0, 0)`; `borderLeftWidth` de `.field-setor-cell` →
`0px`) — validação mais forte que grep na string, porque confirma o valor **computado** depois do
CSS aplicado (pega heranças/cascata), não só a ausência do texto do hex code no HTML bruto. Como o
script inline do PDF (`window.onload → setTimeout(print, 300)`) já está no HTML capturado,
sobrescrever `iframe.contentWindow.print = function(){}` logo depois do `write()`/`close()` (antes
dos 300ms) evita que a auto-impressão dispare dentro do iframe.

### Refinamento pós-ajuste visual: coluna Turno mais larga + rodapé do sistema removido
Dois pedidos de acompanhamento no mesmo dia: (1) `.col-turno` de `70px` para `95px` — como
`table.plantoes`/`sig-table` usam `table-layout: fixed` com as mesmas classes de `<col>` via
`colgroup`, um único ajuste de CSS já propaga a largura pras duas tabelas (plantões e assinaturas)
sem tocar em nenhum HTML. (2) Removido o `<div class="footer">` ("Gerado pelo Sistema Pin Saúde ·
...") — o cliente não queria nenhuma marca do sistema no rodapé do formulário oficial. Junto com o
`<div>`, removidos os agora-mortos: `.footer` (CSS), `gerarDataHoraAtual()`, `competenciaPorExtenso()`
e a variável `competenciaExt` (única consumidora dessa função) — `MESES_EXT` continua em uso pelo
campo "Competência" do cabeçalho, não foi removida.

---

## Ocorrência única vira checkbox no Portal do Médico (PINSAUDE-13.26, refinamento)

### Só no modal "Nova Frequência Médica" do Portal — admin continua com select sempre
Pedido explícito do cliente: no modal de criação de frequência do **médico** (`NovaFrequenciaModal`
em `PortalFrequenciaPage.tsx`), quando o tomador selecionado tem exatamente **1** ocorrência ativa
cadastrada, trocar o `<select>` por um checkbox simples com o nome da ocorrência — menos fricção
que abrir um dropdown pra escolher a única opção existente. Com 0 ou 2+ ocorrências, mantém o
`<select>` de sempre (0 = disabled com placeholder "Nenhuma"; 2+ = escolha real entre opções). A
versão do **gestor/operação** (`NovaFrequenciaModal` em `FrequenciasPage.tsx`) **não muda** —
continua sempre com `<select>`, independente da quantidade de ocorrências.

```tsx
{ocorrencias.length === 1 ? (
  <label className="flex items-center gap-2.5 cursor-pointer group">
    <input type="checkbox" checked={ocorrenciaId === ocorrencias[0].id}
      onChange={e => setOcorrenciaId(e.target.checked ? ocorrencias[0].id : '')} ... />
    <span>Ocorrência: <span className="font-semibold">{ocorrencias[0].nome}</span></span>
  </label>
) : (
  <div>{/* <select> de sempre */}</div>
)}
```

### Teste manual — toggle temporário de `ativo` num tomador real, sem criar dado novo
Para testar o caminho "exatamente 1 ocorrência" sem sujar o banco com uma modalidade/ocorrência
fake nova (o tomador de teste, SESA, já tem 2 ocorrências cadastradas — "Bonificação"/"T-xax"),
a forma mais simples e 100% reversível foi desativar temporariamente uma delas via
`PUT /api/tomadores/{id}/ocorrencias/{ocId}` (`ativo: false`), testar o checkbox aparecendo com o
médico logado, e reativar (`ativo: true`) logo em seguida — sem nenhum registro novo criado/
removido, só um toggle temporário revertido antes de finalizar.

### Achado incidental: clicar na opção certa de um Dropdown com 2 tomadores duplicados (mesmo texto)
Mesmo bug de dado já documentado (EPIC-15.11, "tomador duplicado, mesmo CNPJ") tornou a automação
do clique mais difícil aqui: como as duas opções do dropdown têm o texto **idêntico**
("SECRETARIA DA SAUDE DO ESTADO DO CEARA — FORTALEZA"), `Array.from(...).find(...)` /
indexação por posição no array de matches (`opts[0]`, `opts[N-1]`) não é confiável — o botão-
gatilho (valor já selecionado) e as opções da lista aberta compartilham o mesmo texto quando o
dropdown reabre com uma seleção prévia, então a ordem no array de matches depende do estado de
abertura, não é fixa. Resolvido ordenando os elementos encontrados por `getBoundingClientRect().top`
e pulando o primeiro (gatilho, sempre no topo/fora da lista) — os itens da lista aberta ficam
agrupados por posição vertical, confiável mesmo com texto duplicado.

---

## Bug: médico não conseguia excluir o próprio plantão no Portal (403 Forbidden)

### `DELETE /{id}/itens/{itemId}` era o único endpoint de item sem a role `medico`
Reportado pelo cliente ao tentar excluir um plantão pelo Portal: `DELETE
/api/frequencias/{id}/itens/{itemId}` retornava 403 mesmo com o botão de excluir existindo na tela
(`FrequenciaItensPanel`, Portal do Médico). Causa: `FrequenciaController.removerItem` tinha
`@PreAuthorize("hasAnyRole('operacao','gestao')")` — **sem** `'medico'`, diferente de **todos** os
outros endpoints de item (`POST .../itens`, `PUT .../itens/{itemId}`, `POST .../documento`, etc.,
todos já liberavam `medico`). Bug pré-existente, não introduzido pela PINSAUDE-13.26 — só apareceu
porque o cliente testou o fluxo de exclusão logo depois dela. Corrigido adicionando `'medico'` à
lista de roles, igualando ao resto do CRUD de itens.

### Nova cobertura: `FrequenciaControllerTest` (não existia teste de RBAC por endpoint pra este controller)
`RbacIntegrationTest` só cobre um endpoint-stub genérico (`/api/faturamento`, que não toca banco) —
nunca testou nenhum endpoint de `FrequenciaController` especificamente. Criado
`FrequenciaControllerTest` com `@WebMvcTest(FrequenciaController.class)` + `@Import(SecurityConfig.class)`
+ `@MockBean FrequenciaService` (mesmo padrão já usado em `ConciliacaoControllerTest`) cobrindo
`removerItem` para as 3 roles que devem ter acesso (`medico`/`operacao`/`gestao` → 204) e os casos
negativos (`financeiro` → 403; sem token → 401) — fecha a lacuna de regressão pra esse bug
especificamente e serve de precedente pra testar outros endpoints deste controller no futuro.

### Verificação end-to-end sem tocar no dado real do cliente
Em vez de testar a correção excluindo o item específico que o cliente reportou (dado real, com
outros itens na mesma frequência — risco desnecessário), criei uma frequência + item descartáveis
via API logada como médico, confirmei `DELETE` retornando `204` (antes: `403`), e apaguei a
frequência de teste inteira em seguida — zero dado residual, zero risco ao dado do cliente. O
cliente pôde então repetir a exclusão real pela própria tela.

---

## Portal do Médico — Remoção de Valores Financeiros de "Minhas Frequências"

### Só o Portal muda — gestor continua vendo tudo normalmente
Pedido explícito do cliente: o médico não deve ver nenhum valor financeiro (R$) nas telas de
"Minhas Frequências" do Portal — nem total da frequência, nem valor por plantão, nem
deslocamento, nem valor de ocorrência. Mudança restrita a `PortalFrequenciaPage.tsx`;
`FrequenciasPage.tsx` (gestor/operação) não foi tocado — `git diff --stat` confirma zero linhas
alteradas nesse arquivo.

### O que foi removido (só exibição — nenhuma mudança de API/backend)
- `FrequenciaCard` (lista): total da frequência (`formatBRL(freq.totalValorCentavos)`) — sobra só
  a contagem de plantões.
- `FrequenciaItensPanel` (toolbar do painel expandido): linha "Total: R$X".
- Tabela de itens (mobile e desktop): colunas/linhas "Valor Unit.", "Deslocamento", "Total" e o
  "+R$X" ao lado do nome da ocorrência — removidas por completo (não só escondidas via CSS).
  Desktop: cabeçalho da tabela reduzido de 7 para 4 colunas (`Data`/`Modalidade`/`Ocorrência`/ações).
- `PlantaoFormPanel` (form de novo plantão): a caixa de preview de valores (Valor/Deslocamento/
  Ocorrência em R$/Total) foi reduzida a uma única linha com só `detalheModalidade(modalidade)`
  (turno/horário/horas — informação operacional, não financeira). O aviso de ocorrência fixa
  ("aplicada uma única vez...") perdeu o `+R$X`, mantendo só o nome da ocorrência.

### Prop `ocorrenciaFixaValorCentavos` removida de ponta a ponta
Como nenhuma tela do Portal mais precisa do valor da ocorrência fixa, a prop foi removida da
assinatura de `PlantaoFormPanel`, do cálculo em `FrequenciaItensPanel`
(`freq.ocorrenciaId ? freq.ocorrenciaValorCentavos : null`) e da chamada que passava a prop —
eliminada em vez de só parar de usá-la, evitando prop morta. `formatBRL`,
`calcularValorPreview` e `calcularValorOcorrenciaPreview` (helpers só usados pelos displays
removidos) também foram deletados do arquivo — nenhum ficou órfão.

### `NovaFrequenciaModal` (Portal) nunca teve valores — nada a remover ali
O modal de criação de frequência já não exibia nenhum valor financeiro antes desta mudança (só
nomes de modalidade/ocorrência, sem preço) — confirmado via teste manual, sem necessidade de
alteração nesse componente.

### Verificação: `document.body.innerText.includes('R$')` como assert rápido
Em vez de inspecionar visualmente cada tela, o teste manual usou uma checagem simples e
abrangente — `document.body.innerText.includes('R$')` deve ser `false` em qualquer tela do
Portal (lista, painel expandido, form de novo plantão) e continuar `true` na tela equivalente do
gestor (prova de que a mudança não vazou pro lado errado nem quebrou o lado que deveria
continuar mostrando valores).

---

## Portal do Médico — Paginação de "Minhas Frequências" (5 por página)

### Só o Portal muda — mesma restrição de escopo das mudanças anteriores desta sessão
Pedido do cliente: paginar a lista de frequências em páginas de 5 e ordenar da competência mais
atual para a mais antiga. Restrito a `PortalFrequenciaPage.tsx` — `FrequenciasPage.tsx` (gestor)
já tinha sua própria paginação (15 por página) desde antes, inalterado.

### Ordenação explícita no cliente, não só confiança na ordem do backend
`FrequenciaService.listar` já retorna ordenado por `competenciaDescCreatedAtDesc` quando filtrado
por `medicoId`, mas a página adicionou um `.sort()` explícito em `filtradas` (`competencia` desc,
`createdAt` desc como desempate) — `competencia` no formato `YYYY-MM` é diretamente comparável
lexicograficamente, sem precisar converter para `Date`. Deixa o requisito auto-evidente no
frontend em vez de depender implicitamente da query do backend continuar assim para sempre.

### Página atual sempre "clampada" — mesmo padrão já usado na paginação de itens (EPIC-13.16)
`pageAtual = Math.min(page, totalPages - 1)` — evita ficar numa página vazia depois que um filtro
reduz o total de resultados ou uma frequência é excluída (a mesma técnica de "derivar a página
válida a cada render" já documentada para a paginação de plantões dentro do modal de detalhe).
`useEffect` reseta `page` para `0` quando `filtroComp`/`filtroStatus` mudam; `handleCriada`
(nova frequência) também reseta pra `0` para garantir que o registro recém-criado apareça.

### Teste manual — criação temporária de 3 frequências extras pra exercitar 2 páginas
O médico de teste só tinha 4 frequências reais (menos que o `PAGE_SIZE=5`, insuficiente pra
testar uma segunda página). Criadas 3 frequências descartáveis com competências mais antigas
(2026-02/03/04) via API, confirmado "Página 1 de 2" com as 5 mais recentes na ordem certa e
"Página 2 de 2" com as 2 mais antigas, botão "Próximo" corretamente desabilitado no fim — as 3
frequências de teste foram excluídas em seguida, voltando ao estado original (4 frequências).

---

## Portal do Médico — Paginação dos Plantões DENTRO de uma Frequência (refinamento da paginação anterior)

### Pedido do usuário era outra paginação, não a que eu tinha entendido primeiro
A paginação anterior (seção acima) pagina o **nível de cima**: a lista de cards "Agosto/2026",
"Julho/2026" etc. O pedido seguinte do usuário ("não expliquei direito, mas deu certo também
kkk") era sobre o **nível de baixo**: dentro de um card já expandido de uma competência
específica, a lista de plantões individuais lançados naquele mês também precisa paginar em 5,
mais recente primeiro. As duas paginações coexistem — a de cima não substitui a de baixo.

### Mesmo padrão já usado no admin (`PainelFrequencia`, EPIC-13.16), mas com sort explícito
`FrequenciaItensPanel` (componente que renderiza a lista de itens dentro do card expandido)
ganhou `itemPage`/`ITENS_POR_PAGINA=5`/`totalItemPages`/`itemPageAtual` (clampado com
`Math.min`, mesmo padrão de sempre) e `useEffect(() => setItemPage(0), [freq.id])` pra resetar
ao trocar de frequência. Diferente do admin (que confia na ordem ascendente que já vem do
backend, já que lá não pediram "mais recente primeiro"), aqui foi adicionado um
`.sort((a,b) => b.dataExecucao.localeCompare(a.dataExecucao) || b.createdAt.localeCompare(a.createdAt))`
explícito sobre `freq.itens` antes de paginar — o backend
(`findByFrequenciaIdOrderByDataExecucaoAscCreatedAtAsc`) sempre retorna em ordem crescente.

### Contadores de "existe algum item" continuam usando `freq.itens.length`, nunca o array paginado
O empty-state (`freq.itens.length === 0`) e o wrapper `{freq.itens.length > 0 && (...)}` que
envolve as duas renderizações (mobile/desktop) continuam checando o **total**, não
`itensPaginados.length` — senão a paginação ficaria presa numa página vazia sempre que a página
atual não fosse a primeira. Só os dois `.map()` (mobile cards e desktop `<tbody>`) trocaram de
`freq.itens` para `itensPaginados`.

### `handleAdd` volta pra página 1 depois de lançar um plantão novo
Sem isso, lançar um plantão numa frequência que já está na página 2 faria o item novo (sempre o
mais recente, então sempre cai na página 1 pela ordenação) ficar invisível até o usuário navegar
manualmente — `setItemPage(0)` foi adicionado ao final de `handleAdd`, mesmo padrão já usado por
`handleCriada` na paginação de nível superior.

### Teste manual reaproveitou dado real já existente — sem precisar criar massa de teste
Ao contrário da paginação de nível superior (que precisou de 3 frequências descartáveis porque só
havia 4 reais), o médico de teste já tinha uma frequência real de Agosto/2026 com 8 plantões
lançados — suficiente por si só pra exercitar 2 páginas (5 + 3) sem nenhum dado fake. Confirmado
via inspeção de DOM: "Página 1 de 2" com datas 28/08→10/08 (5 itens, decrescente), "Página 2 de 2"
com 02/08→03/08/2025 (3 itens, continuando a ordem decrescente), botão "Próximo" desabilitado no
fim, "Anterior" desabilitado no início. Frequência com 1 único plantão (Maio/2026) confirmada sem
nenhum controle de paginação exibido (`totalItemPages > 1` corretamente `false`).

### Bug de pluralização introduzido pela concatenação `plantão{cond ? 'ões' : ''}`
`"plantão" + "ões"` concatenado produz `"plantãoões"` (o `ão` do singular não é removido antes de
acrescentar o sufixo do plural) — só aparece com 0 ou 2+ plantões, por isso passou despercebido em
sessões anteriores até o cliente notar. Corrigido nos 3 pontos do Portal que tinham esse padrão
(toolbar do painel expandido, mensagem de confirmação de exclusão, contador no card da lista)
trocando a concatenação de sufixo por uma ternária da palavra inteira:
`{freq.itens.length !== 1 ? 'plantões' : 'plantão'}`. O mesmo padrão quebrado existe também em
`FrequenciasPage.tsx` (linha do contador no card, visão do gestor) — não corrigido nesta task por
não ter sido pedido e por manter a restrição de escopo já estabelecida nesta sessão (só mexer no
Portal) — sinalizado aqui para quem for corrigir.

---

## Vocabulário "plantão" vs "frequência" por Tipo de Escala (pós-13.26)

### Pedido do cliente: o item lançado é "plantão" para Plantonista, "frequência" para Diarista
Diferente de todas as tasks anteriores desta sessão (restritas ao Portal), este pedido foi
explicitamente "tanto para o Médico como para a visão do Gestor" — `FrequenciasPage.tsx` também
foi alterado. Cada lançamento individual dentro de uma Frequência Médica (o card/modal por
competência) passa a se chamar "plantão"/"plantões" quando `tipoMedico === 'PLANTONISTA'`, mas
"frequência"/"frequências" quando `tipoMedico === 'DIARISTA'` — vocabulário mais alinhado ao dia a
dia de cada tipo de médico. `tipoMedico === null` (frequência legada, criada antes do Tipo de
Escala existir) mantém o rótulo antigo ("plantão"), sem quebrar nada.

### Três helpers puros, duplicados nos dois arquivos (mesmo padrão de `detalheModalidade` etc.)
```typescript
function itemLabel(tipoMedico, count) { /* "plantão"/"plantões"/"frequência"/"frequências" */ }
function itemAgree(tipoMedico, count, stem) { /* stem + 'o'/'os'/'a'/'as' — concordância de gênero */ }
function itemArtigo(tipoMedico, count) { /* "O"/"Os"/"A"/"As" */ }
```
"plantão" é masculino, "frequência" é feminino — qualquer particípio/adjetivo que acompanhe o
rótulo (lançado/apagado/etc.) precisa concordar em gênero **e** número, não só pluralizar. Textos
como "N plantões lançados" viram `itemLabel(tipo, n) + ' ' + itemAgree(tipo, n, 'lançad')`.
Duplicado nos dois arquivos igual a todos os outros helpers deste módulo (nenhum lib
compartilhada entre Portal/gestor até hoje).

### Ambiguidade: "frequência" já é o nome da entidade pai — evitada com "lançamento" em 2 lugares
Como a Frequência Médica (o documento mensal inteiro) e agora também o item Diarista individual
se chamam "frequência", uma frase como "Ocorrência aplicada uma única vez nesta frequência (não
por frequência)" ficaria sem sentido. Nesses 2 pontos específicos (aviso de ocorrência fixa, no
form de 1 item e no grid) o parêntese usa a palavra neutra "lançamento" em vez do rótulo
tipo-dependente — `(não por lançamento)`, funciona igual para os dois tipos sem ambiguidade.
Todo o resto do texto (contadores, botões, títulos, empty states) não tem esse conflito porque só
aparece um "frequência"/"plantão" por frase.

### Achados de bugs de pluralização pré-existentes, corrigidos de brinde nesta mesma varredura
Ao percorrer `FrequenciasPage.tsx` linha por linha atrás de "plantão", achei 2 bugs de
pluralização quebrada que nunca tinham sido notados (mesma classe do bug de `PortalFrequenciaPage.tsx`
já corrigido na sessão anterior, "plantão"+"ões" = "plantãoões"):
- `Adicionar ${qtd} Plantão${qtd === 1 ? '' : 'ões'}` (grid, botão de submit) → "Plantãoões" com 2+.
- `${qtd} plantõe{qtd !== 1 ? 's' : ''}` (rodapé de paginação dos itens) → pior ainda: **"plantõe"
  no singular** (nem palavra é) e só "plantões" corretamente no plural. Provavelmente um
  typo de digitação (“plantõe” em vez de "plantão") que nunca apareceu porque poucas frequências
  têm exatamente 1 item nessa tela.
Ambos substituídos por `itemLabel(tipoMedico, count)`, que resolve os dois de uma vez.

### Coluna "Plantões" da lista de topo (`<TH>`) não foi alterada — heterogênea por linha
A tabela principal de `FrequenciasPage.tsx` (lista de todas as frequências, antes de abrir uma)
tem uma única coluna `<TH>Plantões</TH>` cobrindo linhas de tipos diferentes (Plantonista e
Diarista misturados) — não dá pra ter um cabeçalho de coluna condicional por linha sem duas
colunas separadas. Deixado como está (termo genérico o suficiente para uma coluna de contagem);
o pedido do cliente era sobre a tela "Minhas Frequências"/o item individual, já coberto em todos
os outros lugares.

### Teste manual — item de teste temporário via API, removido ao final
Criado 1 item de teste (`POST /api/frequencias/{id}/itens`) numa frequência PLANTONISTA real com
0 itens até então (a única desse tipo do médico de teste com itens=0, útil pra exercitar o
singular "1 plantão" sem tocar em dado real de produção) — removido via `DELETE` ao final,
confirmado 0 itens novamente. Testado nos dois papéis (médico via Portal, `operacao` via
`/frequencias`), incluindo o grid de adicionar em lote (`PlantaoGridPanel`) exibindo "Adicionar 1
Frequência" corretamente ao preencher uma linha numa frequência Diarista.

---

## PDF de Frequência — Turno Não Fica Mais em Branco para Diarista

### Inferência de Turno a partir da hora de entrada, quando a modalidade não tem turno cadastrado
Modalidade Diarista nunca teve `turno` cadastrado (paga valor mensal fixo, sem turno fixo — ver
seção "Simplificação de Tipos de Modalidade", PINSAUDE-13.22) — a coluna "Turno" do PDF sempre
ficava em branco para esses itens, mesmo o item tendo `horaInicio`/`horaFim` digitados pelo
médico. Pedido do cliente: "você tem as horas, preencha o turno automaticamente". Novo helper em
`frequenciaPdf.ts`:
```typescript
function inferirTurno(item: FrequenciaItemResp): string {
  if (item.modalidadeTurno) return item.modalidadeTurno   // Plantonista: sempre cadastrado, usa direto
  if (item.horaInicio) {
    const hora = parseInt(item.horaInicio.slice(0, 2), 10)
    return (hora >= 6 && hora < 18) ? 'DIURNO' : 'NOTURNO'  // 06:00–17:59 = Diurno, resto = Noturno
  }
  return ''
}
```
Convenção 06:00–18:00 é a mesma já usada nos presets de "Preenchimento Rápido de Turno"
(PINSAUDE-13.20). Usado tanto na coluna "Turno" da tabela de plantões quanto em `gerarOcorrencia`
(texto auto-gerado da coluna Ocorrência quando o campo livre está vazio) — antes só usava
`item.modalidadeTurno` puro, agora usa o mesmo `inferirTurno` para ficar consistente com a coluna.

### Limite conhecido: itens legados sem `horaInicio` continuam com Turno em branco
Descoberto testando com dado real: 3 dos 8 itens de uma frequência Diarista de teste tinham
`horaInicio: null, horaFim: null` mas `horasTrabalhadas: 5` — registros de antes da feature de
horário de entrada/saída (que substituiu o campo antigo `horasTrabalhadas` digitado direto por
`horaInicio`/`horaFim`, calculando as horas). Sem um horário de relógio (só a duração em horas),
não há como inferir Diurno/Noturno — esses 3 itens continuam com a coluna Turno vazia, comportamento
correto e esperado (não é regressão, é ausência genuína do dado necessário).

---

## Remoção do Menu "Minhas Notas" do Portal do Médico

### Só o item de menu foi removido — rota e página continuam existindo
Pedido do cliente: "médico não tem que ver nota". Removida a entrada `{ to: '/portal/notas', label:
'Minhas Notas', ... roles: ['medico'] }` de `navItems` em `layouts/Sidebar.tsx` (+ o import agora
não usado do ícone `Receipt`). A rota `/portal/notas` (`MinhasNotasPage.tsx`) e o link "Ver todas →"
dentro do card "Últimas Notas Fiscais" do Dashboard do médico (`DashboardMedicoPage.tsx`) **não**
foram tocados — o pedido foi especificamente sobre "o menu", interpretado como o item da barra
lateral; se o card de notas do dashboard também precisar sumir, é um pedido separado.

---

## Editar/Excluir Competência de Frequência (Médico + Gestor)

Pedido do cliente: dar um jeito de corrigir ou remover uma Frequência Médica já criada, nas duas
telas (Portal do Médico e visão do Gestor). Antes desta task, `excluir()` só funcionava com
status `RASCUNHO` — mas gerar o PDF (passo quase imediato depois de criar, pra dar ao médico
assinar) já tira a frequência do Rascunho, então **quase nenhuma frequência real ficava
excluível** na prática. Não havia edição nenhuma.

### Escopo decidido com o cliente (via pergunta direta, não assumido)
1. **Campos editáveis: só Competência e Setor Operacional.** Tomador, Tipo de Escala, Modalidade
   e Ocorrência continuam fixos — se algum desses estiver errado, o caminho continua sendo
   excluir e criar de novo (mesma resposta que já valia só pra exclusão antes desta task).
2. **Limite de status: qualquer um exceto FATURADA.** Mesmo limite já usado para editar/remover
   um item individual (`adicionarItem`/`atualizarItem`/`removerItem`) — escolhido pelo cliente
   como "Recomendado" entre as opções, em vez de manter só-Rascunho ou liberar até em Faturada.

### Backend — `PUT /api/frequencias/{id}` novo, `DELETE` com regra trocada
`FrequenciaMedicaEditRequest` (novo DTO, só `competencia` + `servicoOperacionalId`).
`FrequenciaService.atualizar()`: valida que o novo setor pertence ao MESMO tomador da frequência
(tomador não pode mudar aqui), e reusa `findByMedicoIdAndServicoOperacionalIdAndCompetencia`
(já existia para `criar()`) pra checar conflito com outra frequência existente — filtrando a
própria frequência sendo editada (`filter(outra -> !outra.getId().equals(id))`), senão uma edição
que não muda a chave (ou muda só um dos dois campos) sempre "colidiria consigo mesma".

`excluir()`: trocado de `!"RASCUNHO".equals(status)` para `"FATURADA".equals(status)` — inverte a
lógica de allowlist pra blocklist. Ganhou de brinde a limpeza do documento assinado no MinIO antes
de deletar (`storageService.delete(f.getDocumentoAssinadoKey())` quando não-nulo) — antes,
excluir uma frequência com PDF assinado já upado deixaria o arquivo órfão no bucket (não era
possível na prática, já que só Rascunho podia ser excluída e Rascunho nunca tem documento
assinado — mas agora que qualquer status não-Faturada pode, virou um caso real).

### `PUT` roles idênticas ao resto do CRUD — `operacao`, `gestao`, `medico`
Mesmo padrão de `criar`/`excluir`/itens: o médico edita a própria frequência pelo Portal sem
depender de operação. `@Valid` roda antes do `@PreAuthorize` (documentado em outras seções) —
testes de RBAC do `PUT` sempre mandam um corpo válido, senão testariam 400 em vez de 403.

### Frontend — modal pequeno duplicado nos 2 arquivos, mesmo padrão dos outros modais menores
`EditarFrequenciaModal` (Competência `<select>` + Setor `<select>`, sem Dropdown customizado —
não precisa de busca) duplicado em `FrequenciasPage.tsx` (modal centralizado) e
`PortalFrequenciaPage.tsx` (bottom-sheet no mobile, `items-end sm:items-center`). Botão "Editar"
(ícone `Pencil`) ao lado de "Excluir" no cabeçalho/toolbar de cada frequência aberta — os dois
agora usam a mesma condição `!isFaturada` (antes "Excluir" usava `isRascunho`, que foi removida
por ficar sem uso).

`generateCompetencias()` só gera os últimos 12 meses a partir de "agora" — uma frequência mais
antiga que isso (13+ meses atrás) teria sua competência sumindo do `<select>` de edição. Guard:
`competenciaOptions = COMPETENCIAS.includes(freq.competencia) ? COMPETENCIAS : [freq.competencia, ...COMPETENCIAS]`.
Mesmo raciocínio pro setor: se o setor atual da frequência foi desativado depois da criação,
injeta ele na lista de opções (`ativo: false`, sufixo " (inativo)") — mesmo padrão já usado pra
modalidade/ocorrência inativa em outros formulários deste projeto.

### Armadilha ao testar manualmente: `document.querySelectorAll('select')[0]` pega o filtro errado
Ao testar a edição via `javascript_tool`, pegar "o primeiro `<select>` da página" pra mudar a
Competência silenciosamente alterou o **filtro de competência do topo da lista** (também um
`<select>`, que aparece ANTES do modal na ordem do DOM) em vez do campo do modal — o modal
"salvou" sem erro nenhum, mas a mudança real nunca aconteceu, e a lista sumiu (0 resultados) por
causa do filtro now aplicado. Sempre escopar a busca a partir de um elemento âncora dentro do
modal (`title.closest('div.bg-white')`) antes de `querySelectorAll('select')`.

### Teste manual — 3 frequências descartáveis via API, cobrindo os 3 cenários
1. Editar Competência de uma frequência `AGUARDANDO_ASSINATURA` (Abril→Março) pelo Portal — êxito
   confirmado via API antes/depois.
2. Excluir essa mesma frequência (`AGUARDANDO_ASSINATURA`, não Rascunho) pelo Portal — 204,
   confirmado 404 depois.
3. Forçar uma frequência para `FATURADA` via SQL direto (não existe fluxo de teste rápido pra
   fechar de verdade) e confirmar: `PUT`/`DELETE` retornam 422 via `curl`; nem "Editar" nem
   "Excluir" aparecem na UI (Portal e Gestor) — só "PDF"/"Gerar PDF" continuam visíveis.
Todas as 3 frequências de teste (mais uma 4ª usada só pra testar "Editar" no Gestor) foram
removidas ao final — confirmado que a lista do médico voltou ao estado original (6 frequências
reais pré-existentes).

---

## Bug de Produção: `Cannot read properties of undefined (reading 'length')` ao abrir uma competência

### Sintoma reportado
Em produção, clicar numa linha da tabela de Frequências (Gestor) pra abrir o modal de detalhe
lançava `TypeError: Cannot read properties of undefined (reading 'length')` num bundle minificado
— sem stack trace útil (nomes de função ofuscados tipo `cb`, `_u`, `KA`). Reproduzido localmente
apenas indiretamente (ver abaixo), já que o ambiente de dev não tinha o mesmo problema com o
backend/frontend sincronizados.

### Causa raiz: nenhum "bug de lógica" — falta de defesa contra campos ausentes na resposta
`FrequenciaMedicaResp.itens`/`progressoMetas`/`progressoSemanal` são lidos com `.length` direto
em várias dezenas de pontos das duas telas (`FrequenciasPage.tsx`, `PortalFrequenciaPage.tsx`),
sempre assumindo que o backend garante esses campos como array (nunca `undefined`). O backend
*de fato* sempre devolve arrays (confirmado lendo `FrequenciaMedicaResponse.from()` —
`calcularProgressoSemanal` sempre retorna `new ArrayList<>()`, nunca `null`) — mas o frontend não
tinha nenhuma defesa caso a resposta realmente viesse sem esses campos, por qualquer motivo
(versão do backend rodando em produção desatualizada em relação ao frontend já implantado,
resposta cacheada por um proxy/CDN de uma versão anterior da API, etc.). Sem essa defesa, um
skew de versão vira uma tela inteira quebrada, não uma degradação suave.

`progressoSemanal` só é lido dentro do modal (`<ProgressoSemanal semanas={freq.progressoSemanal} />`),
nunca na linha da tabela — por isso o sintoma batia exatamente com "a lista abre normal, só quebra
ao abrir uma competência específica": qualquer campo ausente que só é consumido dentro do modal
teria o mesmo efeito.

### Correção: normalização num único ponto de entrada (`frequenciasApi.ts`), não nos componentes
Em vez de espalhar `?? []` em cada um dos ~30 pontos que leem `.length` nesses 3 campos (frágil —
fácil esquecer um novo ponto de leitura no futuro), criado um único helper aplicado em toda
função de `frequenciasApi` que retorna `FrequenciaMedicaResp` (`listar`, `criar`, `buscarPorId`,
`atualizar`, `gerarPdf`, `uploadDocumentoAssinado`):
```typescript
function normalizeFrequencia(f: FrequenciaMedicaResp): FrequenciaMedicaResp {
  return {
    ...f,
    itens: f.itens ?? [],
    progressoMetas: f.progressoMetas ?? [],
    progressoSemanal: f.progressoSemanal ?? [],
  }
}
```
Isso protege as duas telas contra qualquer skew de versão backend/frontend (passado, presente ou
futuro) sem precisar tocar em nenhum dos pontos de leitura existentes — o contrato "esses 3 campos
são sempre array" passa a ser garantido na borda (camada de API), não espalhado pela UI.

### Teste da correção — `window.fetch` interceptado pra simular um backend antigo
Sem acesso à produção nem forma fácil de rodar uma versão antiga do backend localmente, a
correção foi validada interceptando `window.fetch` no navegador (via `javascript_tool`) pra
remover `itens`/`progressoSemanal`/`progressoMetas` de toda resposta de `/api/frequencias`,
simulando exatamente o formato de resposta de um backend desatualizado. Confirmado: com o
patch de `frequenciasApi.ts`, a lista carrega normalmente (13 frequências) e abrir qualquer linha
mostra o modal com estado vazio ("Nenhum plantão/frequência lançada ainda"), sem crash — zero
erros de console. Repetido em seguida com o `fetch` real (sem interceptação) pra confirmar que o
comportamento com dado completo continua idêntico ao de antes (nenhuma regressão).

**Armadilha do teste**: o patch de `window.fetch` só sobrevive a navegações client-side (React
Router), não a um `navigate()` de página inteira (que recarrega o JS do zero e perde qualquer
monkey-patch) — a sequência de teste precisou navegar primeiro pra uma rota qualquer, aplicar o
patch, e só então clicar no link "Frequências" da sidebar (navegação client-side) pra garantir que
a chamada à API acontecesse depois do patch estar ativo.

### Não corrigido nesta task: por que a produção pode estar com backend desatualizado
Esta correção resolve o **sintoma** (tela quebrando) de forma robusta contra qualquer skew futuro,
mas não investiga nem corrige uma eventual causa de fundo (ex.: o serviço `faturamento` em
produção não ter sido reimplantado junto com o último deploy do frontend). Vale conferir a versão
do backend em produção separadamente — se o backend estiver mesmo desatualizado, os campos novos
desta e de tasks anteriores (`modalidadeId`/`ocorrenciaId` fixos, PINSAUDE-13.26 em diante) também
estariam ausentes nas respostas, mesmo com esta correção evitando o crash.

---

## Múltiplas Frequências por Competência + Modalidade Plantonista Volta a Ser por Lançamento

Três ajustes pedidos depois de mais uso real da PINSAUDE-13.26, todos ligados entre si.

### 1. Paginação padrão da tela de Frequências (Gestor): 15 → 10
`pageSize = 10` em `FrequenciasPage.tsx` — mudança de uma linha, sem nenhum efeito colateral
(a paginação em si já existia desde antes).

### 2. Chave composta pra permitir mais de uma frequência por médico+setor+competência
Antes: `UNIQUE (medico_id, servico_operacional_id, competencia)` — só 1 frequência por
médico+setor+competência, ponto final. Pedido do cliente: liberar mais de uma. A resposta certa
**depende do Tipo de Escala**, confirmado em pergunta direta ao cliente:
- **Diarista**: continua limitado, mas agora por `(medico, setor, competência, modalidade)` — o
  médico pode ter 2+ cargos/valores mensais diferentes no mesmo mês, cada um em sua própria
  frequência (uma modalidade Diarista = um valor mensal fixo; **duas modalidades diferentes
  == duas frequências**, mesmo médico/setor/competência).
- **Plantonista**: **sem nenhuma checagem de duplicidade**. Exemplo real do cliente: o médico
  pode gerar uma "folha" (nome interno pro PDF entregue ao hospital) pros plantões da semana e
  outra pros plantões de fim de semana — mesma médico+setor+competência, PDFs separados. Como o
  item 3 abaixo tira a modalidade do nível da frequência pro Plantonista, não sobra nenhum campo
  natural pra formar uma chave — a saída foi simplesmente não ter chave nenhuma nesse caso.

`V34__frequencia_diarista_unica_por_modalidade.sql`: dropa o `UNIQUE` antigo, cria um **índice
único parcial** que só vale quando `tipo_medico = 'DIARISTA'`:
```sql
ALTER TABLE faturamento.frequencias_medicas
    DROP CONSTRAINT frequencias_medicas_medico_id_servico_operacional_id_compet_key;

CREATE UNIQUE INDEX frequencias_medicas_diarista_unica_idx
    ON faturamento.frequencias_medicas (medico_id, servico_operacional_id, competencia, modalidade_id)
    WHERE tipo_medico = 'DIARISTA';
```
Um índice único parcial (`WHERE tipo_medico = 'DIARISTA'`) simplesmente **não indexa** as linhas
Plantonista — não é que a checagem "passa" pra elas, é que elas nunca entram no índice, então
nunca colidem entre si. `FrequenciaMedicaRepository` ganhou
`existsBy.../findByMedicoIdAndServicoOperacionalIdAndCompetenciaAndTipoMedicoAndModalidadeId`
(substituindo os métodos de 3 argumentos antigos, removidos — só tinham 2 usos, ambos
reescritos). `FrequenciaService.criar()`/`atualizar()` só chamam esse método quando
`"DIARISTA".equals(tipoMedico)` — Plantonista pula a checagem inteira (`if (diarista && ...)`).

### 3. Modalidade do Plantonista volta a ser escolhida por lançamento (reverte parte do 13.26)
Pedido do cliente: no modal "Nova Frequência Médica", só perguntar Modalidade quando a Escala for
Diarista. Pra Plantonista, cada plantão lançado escolhe sua própria modalidade — podendo ter
**turnos diferentes dentro da mesma frequência** (ex.: um plantão Diurno numa data, Noturno
noutra, tudo na mesma "folha"). Isso desfaz, só pra Plantonista, a decisão central do
PINSAUDE-13.26 ("modalidade fixada uma vez na criação, nenhum lançamento pergunta de novo") —
Diarista mantém o comportamento fixo de sempre.

**A boa notícia:** o mecanismo de "modalidade não fixa" já existia — foi construído no 13.26 pra
suportar frequências **legadas** (`modalidadeId IS NULL`) sem quebrar dado antigo:
```java
// resolverModalidadeIdParaItem — já existia, nenhuma mudança de lógica:
if (f.getModalidadeId() != null) return f.getModalidadeId();  // fixa (Diarista)
if (reqModalidadeId == null) throw 422 "Informe a modalidade para este lançamento";
return reqModalidadeId;  // por lançamento (Plantonista, a partir de agora — e legado)
```
Bastou fazer com que **toda frequência Plantonista nova** também nasça com `modalidadeId = null`
(antes: nulo só em dado legado) — o resto (per-item modalidade, ocorrência per-item via
`f.getModalidadeId() == null ? resolverOcorrencia(...) : null`, agregação no Fechamento que já
pula frequências com `modalidadeId == null` na passada de "ocorrência fixa") já funcionava
corretamente sem nenhuma mudança adicional.

**O que de fato mudou no backend** (`FrequenciaService.criar()`):
- `FrequenciaMedicaRequest.modalidadeId` deixou de ser `@NotNull` — obrigatoriedade agora é
  condicional, validada no service (não dá pra expressar "obrigatório só se outro campo for X"
  com Bean Validation puro sem uma anotação customizada, que não valia a pena pra um único caso).
- Diarista: `modalidadeId` obrigatório (422 se faltar), continua validado/fixado como sempre.
- Plantonista: **rejeita** `modalidadeId`/`ocorrenciaId` não-nulos com 422 explicativo — em vez
  de ignorar silenciosamente um valor enviado por engano, força o front a não mandar nenhum dos
  dois (fail-fast, evita um bug silencioso onde o front "acha" que fixou a modalidade mas o
  back ignora).

### Ocorrência do Plantonista também volta a ser por lançamento — mesma decisão, mesmo motivo
Perguntado diretamente ao cliente: sem modalidade fixa, o % da ocorrência não tem mais um único
valor de modalidade pra incidir — a resposta confirmada foi reverter ocorrência junto com
modalidade pro Plantonista (Diarista não muda). Mecanismo idêntico ao da modalidade: já existia
pra dado legado, só passou a valer sempre que `modalidadeId` da frequência é nulo.

### Frontend — `NovaFrequenciaModal` (Gestor + Portal): condicional em `isDiarista`
Os dois arquivos (`FrequenciasPage.tsx`, `PortalFrequenciaPage.tsx`) seguem exatamente o mesmo
padrão: `const isDiarista = tipoMedico === 'DIARISTA'` decide se a seção de Modalidade/Ocorrência
aparece (com o `<Dropdown>`/`<select>` de sempre) ou some, substituída por um aviso explicativo:
> "A modalidade de cada plantão é escolhida no momento do lançamento — turnos/modalidades
> diferentes podem ser lançados dentro desta mesma frequência."

`canSave`/`handleSubmit` seguem a mesma condição: `modalidadeId: isDiarista ? modalidade?.id :
undefined` — nunca manda o campo quando Plantonista, batendo com a validação nova do backend.
`FrequenciaMedicaRequest.modalidadeId` (TS) também virou opcional (`modalidadeId?: string`),
espelhando o DTO Java.

### Testes — reescrita quase completa da seção "Criar frequência" do `FrequenciaServiceTest`
Muitos testes antigos usavam `PLANTONISTA` + `modalidadeId` juntos — combinação que **deixa de
ser válida**. Em vez de só trocar o nome do método mockado (compile fix mecânico), cada teste
precisou de uma segunda leitura: os que testavam validação de modalidade (tipo incompatível,
modalidade de outro tomador, etc.) migraram pra `DIARISTA` — só assim continuam exercitando o
código que validam, já que Plantonista nunca mais chega perto da lógica de lookup de modalidade.
Testes novos cobrem especificamente as duas metades da regra: `criar_plantonista_*` (sem
modalidade, rejeita modalidade/ocorrência informadas, sem checagem de duplicidade — nem chama o
repositório) e `criar_diarista_*` (modalidade obrigatória, duplicata por modalidade, modalidades
diferentes não colidem). Mesmo padrão replicado nos testes de `atualizar()`. 241 testes no total
(era 235 antes desta task).

### Teste manual — API direta pra validar as 3 combinações, sem massa de dado fake residual
1. Duas frequências Plantonista, médico+setor+competência **idênticos** → ambas 201 (antes: a
   segunda daria 409).
2. Duas frequências Diarista, mesma chave + mesma modalidade → 409 na segunda. Terceira com
   modalidade **diferente** → 201.
3. Dois itens lançados na mesma frequência Plantonista com modalidades diferentes (uma com turno
   Diurno, outra sem turno/tipo "Diario") → ambos 201, confirma turnos/modalidades distintas
   convivendo na mesma frequência.
Confirmado também na UI (Gestor e Portal): alternar Tipo de Escala no modal "Nova Frequência"
esconde/mostra Modalidade e Ocorrência em tempo real, sem reload. Todas as 4 frequências de teste
criadas via API foram excluídas ao final — confirmado que a lista do médico voltou aos 6 registros
reais originais.

---

## E-mail Oficial em Produção — pingestao.com.br (pós-EPIC, infra-only)

### Divergência intencional entre os dois ambientes de produção
A partir desta task, **`pingestao.com.br` usa SMTP real** (Hostgator) tanto no `onboarding`
(`spring.mail`) quanto no Keycloak (`smtpServer` do realm) — **`212.85.12.228` e todos os
ambientes locais/dev continuam 100% Mailhog**, propositalmente. Isso é uma mudança **só de infra**,
sem nenhum código/arquivo do git alterado nos dois serviços que enviam e-mail — os dois hosts já
eram totalmente independentes (checkout git, Postgres, Keycloak próprios), então essa divergência é
só configuração local a cada VPS.

Credenciais reais (Hostgator, domínio `pinsaude.com.br`) vivem exclusivamente em
`/home/pinsaude/apps/onboarding/application-prod.yml` (fora do git) e no `smtpServer` do Keycloak em
`pingestao.com.br` (aplicado via Admin API, sem tocar `tools/keycloak/realm-export.json`) — nunca
commitadas. Backup do `application-prod.yml` anterior guardado como
`application-prod.yml.bak-<data>` no mesmo diretório.

### ⚠️ Porta 465 é SSL implícito, não STARTTLS — `ssl.enable`, não `starttls.enable`
A Hostgator (como a maioria dos provedores com porta 465) usa **SSL/TLS implícito** — a conexão já
nasce criptografada, diferente da porta 587 (STARTTLS, começa em texto plano e faz upgrade). Usar
`starttls.enable: true` numa conexão que já é SSL na 465 é o erro mais comum nesse tipo de setup.
Config correta no `spring.mail.properties.mail.smtp`:
```yaml
smtp:
  auth: true
  ssl:
    enable: true
  starttls:
    enable: false
```
Mesma lógica no Keycloak: `"ssl": "true", "starttls": "false"` no `smtpServer` do realm. Confirmado
por teste manual (script Python `smtplib.SMTP_SSL` direto na porta 465) antes de aplicar em
produção — validar credenciais com um teste isolado (fora da aplicação) antes de configurar
`spring.mail`/Keycloak evita descobrir um erro de STARTTLS-vs-SSL só depois do deploy.

### `smtpServer.from` do realm pode já ter divergido do `realm-export.json` do git
Ao inspecionar o `smtpServer` atual de `pingestao.com.br` antes de alterar (sempre fazer isso —
`GET /admin/realms/{realm}` antes de qualquer `PUT`), o campo `from` já estava como
`noreply@pingestao.com` — **diferente** do default versionado em `realm-export.json:35`
(`noreply@pinsaude.com.br`). Ou seja, alguém (ou algum script) já tinha customizado esse campo
direto via Admin API nesse host, sem deixar rastro no git. Reforça o padrão já documentado em outras
seções: **o `realm-export.json` do git nunca é a fonte da verdade pra um host já em produção** — só
vale pra criação inicial do realm (`--import-realm`). Sempre conferir o estado real via `GET` antes
de assumir o que está configurado.

### Testando o pipeline onboarding→e-mail sem tocar em dado real: endpoint público de candidatura
`POST /api/onboarding/publico/candidaturas` (EPIC-14.2, `permitAll` nos dois `SecurityConfig`) é a
forma mais segura de validar ponta a ponta que `spring.mail` está funcionando: cria uma
`CandidaturaMedico` em `RASCUNHO` com um e-mail arbitrário (o do teste) e dispara
`CANDIDATURA_RECEBIDA` automaticamente via `NotificacaoService.publicar()` — sem precisar de token,
sem tocar em nenhum médico/usuário real. CPF de teste com checksum válido reutilizável:
`529.982.247-25`. Registro de teste pode ser removido depois via SQL direto (`DELETE FROM
onboarding.medicos WHERE id = '<id>'`) — não existe endpoint de exclusão de candidatura.

### ⚠️ Ausência de log NÃO é evidência de falha no envio de e-mail
`EmailTemplateService.enviar()` só loga em caso de **falha** (`catch`, sem log de sucesso) — depois
de disparar um e-mail de teste, `tail`/`journalctl` no `onboarding` sem nenhuma linha nova é
justamente o resultado **esperado** de um envio bem-sucedido, não um sinal de que nada aconteceu.
Não confundir com o serviço estar mudo por outro motivo — sempre cruzar com o HTTP status da
chamada que disparou o e-mail (ex.: `201` da candidatura) e, quando possível, confirmação direta do
destinatário.

### Testando o SMTP do Keycloak sem mexer em usuário real — duas tentativas, duas limitações
1. `POST /admin/realms/{realm}/testSMTPConnection` (endpoint dedicado do Keycloak pra esse fim)
   retornou `400 {"error":"unknown_error"}` genérico nesse Keycloak 24 — a mensagem sugere log em
   nível debug pra mais detalhe, não investigado a fundo (fora de escopo desta task). Não confiável
   como teste rápido nessa versão sem mais investigação.
2. Editar temporariamente o `email` de um usuário real via Admin API (mesmo reversível, só pra
   disparar `execute-actions-email` e testar) **é bloqueado pelo classificador de segurança do modo
   automático do Claude Code** — mesmo sendo uma conta de teste/seed documentada
   (`medico@pinsaude.com.br`). Não insistir tentando contornar; é um limite esperado.
   Consequência prática: a validação do transporte SMTP do **Keycloak** especificamente (diferente
   do `onboarding`, validado via candidatura pública) ficou incompleta nesta sessão — recomenda-se
   testar manualmente pela tela de login ("Esqueci minha senha") com uma conta real na primeira
   oportunidade, já que a config em si foi confirmada via `GET` e usa as mesmas credenciais já
   validadas por SMTP puro.

### DNS de `pinsaude.com.br` — levantamento público, sem precisar de credenciais
Antes de pedir acesso ao painel de DNS pra ninguém, dá pra descobrir bastante coisa só com `nslookup`/
`dig` contra um resolver público (`8.8.8.8`) — não confiar no resolver local (nesta rede, o resolver
padrão simplesmente não respondia pro domínio, sem erro claro do motivo; sempre forçar um resolver
público explícito ao investigar DNS de produção). Achados (2026-09-01):

- **Quem administra o DNS**: Hostgator — nameservers `nspro102.hostgator.com.br` /
  `nspro103.hostgator.com.br`. Mesmo provedor do e-mail configurado na seção acima.
- **DKIM já existe** (`default._domainkey.pinsaude.com.br`, chave RSA publicada) — padrão automático
  de cPanel, criado quando a conta de e-mail foi criada no Hostgator. Não precisa de ação.
- **DMARC já existe** e já na política inicial recomendada:
  `v=DMARC1; p=none; rua=mailto:postmaster@pinsaude.com.br`. Não precisa de ação por enquanto — só
  evoluir pra `p=quarantine`/`p=reject` mais adiante, quando o volume real de envio estiver estável.
- **SPF existe, mas NÃO cobre o servidor SMTP novo**: registro atual
  `v=spf1 include:_spf.google.com include:websitewelcome.com ~all`. Resolvendo toda a cadeia de
  `include` (`websitewelcome.com` → `_spf.nfco-mailout.com` → `_netblocks-pro`/`_netblocks-atl.nfco-mailout.com`
  + `eig.spf.a.cloudfilter.net`), nenhum dos blocos IPv4 listados cobre `162.241.63.36`
  (IP de `sh-pro102.hostgator.com.br`, o servidor SMTP usado pelo onboarding/Keycloak) — mesmo sendo
  infraestrutura Hostgator/EIG, é um bloco de IP diferente do coberto pelos includes genéricos de
  hospedagem compartilhada. **Ação pendente**: adicionar esse IP (ou o range `/24`) ao SPF — a forma
  mais confiável é usar a ferramenta "Email Deliverability" do cPanel (gera o registro exato
  recomendado com validação em tempo real) em vez de editar a mão.
- **MX aponta pro Google** (`ASPMX.L.GOOGLE.COM` etc.) — o domínio recebe e-mail via Google Workspace,
  mesmo enviando via SMTP da Hostgator pro `noreply@`. Isso é normal (envio e recebimento são
  mecanismos independentes) — só relevante se algum dia alguém precisar responder a partir desse
  endereço "noreply".

### Método pra checar cobertura de IP num SPF com includes aninhados
SPF records costumam ter múltiplos níveis de `include:` (provedor → sub-provedor → range real de
IPs). Resolver TXT em cada nível manualmente (`nslookup -type=TXT <include> 8.8.8.8`) até achar os
`ip4:`/`ip6:` finais, e comparar contra o IP real do servidor (`nslookup <mail-host> 8.8.8.8`) — não
dá pra confiar só no primeiro nível do SPF, o include mais externo quase nunca lista os IPs
diretamente.

### SPF corrigido (EMAIL-05) — `ip4:` direto, sem depender de include de terceiros
Registro final aplicado em `pinsaude.com.br` (editado manualmente no Zone Editor do cPanel, não pela
ferramenta "Email Deliverability"):
```
v=spf1 include:_spf.google.com include:websitewelcome.com ip4:162.241.63.36 ~all
```
Adicionar o IP do servidor SMTP direto como `ip4:` (em vez de tentar achar/confiar num `include:`
de terceiro que talvez cubra o range) é a correção mais simples e à prova de mudança futura do
provedor de hospedagem compartilhada — não depende de nenhum SPF de terceiro continuar cobrindo
esse IP específico no futuro. DKIM (`default._domainkey`) e DMARC (`p=none`) já estavam corretos
desde antes (EMAIL-04) e permaneceram intocados.

### ⚠️ Validar sempre no nameserver autoritativo, nunca só num resolver público cacheado
Na primeira tentativa de correção, o usuário editou o registro mas o resolver público (`8.8.8.8`)
continuou mostrando o valor antigo — parecia propagação/cache. Consultar direto o nameserver
autoritativo do domínio (`nslookup -type=TXT <dominio> <nameserver-autoritativo>`, sem passar por
nenhum resolver recursivo/cache no meio) mostrou que era o **mesmo valor antigo ali também** —
confirmando que a primeira edição não tinha sido salva de verdade (não era propagação). Só depois de
uma segunda edição o nameserver autoritativo passou a mostrar o valor novo. **Um nameserver
autoritativo não tem cache** — se ele ainda mostra o valor antigo, a mudança não foi salva, ponto
final; não gastar tempo esperando "propagação" antes de descartar essa hipótese.

---

## Backup Automático do Banco — Google Cloud / Drive (BACKUP-02 a 10)

### Projeto GCP e Service Account — só em `pingestao.com.br`
O backup automático (dump dos bancos + upload pro Google Drive) é escopo exclusivo do
`pingestao.com.br` (produção real) — **não** se aplica ao `212.85.12.228`. Recursos criados:

| Recurso | Valor |
|---|---|
| Projeto GCP | `pin-saude-backups` |
| Service Account | `pin-saude@pin-saude-backups.iam.gserviceaccount.com` |
| Chave JSON | `/home/pinsaude/infra/gdrive-service-account.json` (só em `pingestao.com.br`, `chmod 600`, dono `pinsaude:pinsaude`) |

A Service Account não tem nenhuma role de projeto especial — o acesso real à pasta do Drive vem do
compartilhamento da pasta (`Meu Drive/Olicode/backups/DB_Pinsaude`) com o e-mail da Service Account,
não de permissão no GCP.

**A chave JSON nunca deve ir pro git** — é uma credencial sensível (chave privada RSA). Vive apenas
no VPS, nunca commitada, nunca colada em chat/PR/comentário do Notion.

### ⚠️ Sempre checar recursos GCP já existentes antes de criar novos
Ao executar esta task, o projeto `pin-saude-backups`, a Service Account e até uma chave JSON já
existiam — criados manualmente em 01/09/2026, mas a Google Drive API ainda não estava ativada e a
task no Notion continuava com status "Não iniciada" (o trabalho parcial nunca foi registrado). A
chave JSON baixada nessa tentativa anterior também não tinha sido copiada pro VPS — ficou só no
`Downloads/` local.

**Lição:** antes de criar um projeto/Service Account/chave novos no Google Cloud Console, sempre
checar `console.cloud.google.com/projectselector2` (projetos recentes) e
`iam-admin/serviceaccounts?project=<id>` (contas de serviço já existentes) — um trabalho manual
anterior pode já ter avançado parte da task sem que o status no Notion reflita isso. Gerar uma
chave nova sem necessidade cria uma segunda credencial órfã (a antiga continua válida no GCP, mas
sem ninguém sabendo onde está o arquivo).

### Pasta do Drive compartilhada com a Service Account (BACKUP-03)
A estrutura de pastas `Meu Drive/Olicode/Backups/DB_Pinsaude` também já existia (criada na mesma
sessão manual de 01/09), mas **sem** nenhum compartilhamento com a Service Account — mesmo padrão
de trabalho parcial não registrado já visto na BACKUP-02. Compartilhada com
`pin-saude@pin-saude-backups.iam.gserviceaccount.com`, permissão **Editor**, sem notificar por
e-mail (Service Account não tem caixa de entrada).

| Recurso | Valor |
|---|---|
| Pasta no Drive | `Meu Drive/Olicode/Backups/DB_Pinsaude` |
| ID da pasta | `1KiVDuglnZ78gPK0BeoeRfbUrSDG-Ujd3` |
| Permissão da Service Account | Editor |

O arquivo de backup fica de verdade dentro dessa pasta do Drive pessoal — a Service Account só tem
permissão de escrita nela (compartilhamento de pasta), não é uma cópia nem um Drive separado "da
automação". O script (BACKUP-05) vai usar o **ID da pasta** diretamente na chamada da Drive API
(`parents: [ID]` no upload), não o caminho por nome.

### ⚠️ Diálogo "Compartilhar" do Google Drive pode falhar de forma transiente
Ao tentar compartilhar a pasta pela primeira vez, o diálogo retornou
`"O compartilhamento não está disponível no momento. Tente de novo mais tarde."` mesmo com a sessão
válida e a pasta acessível normalmente. Não é erro de permissão nem de UI — só fechar o diálogo,
recarregar a página (ou reabrir via `Ctrl+Alt+A` / menu "Compartilhar") e tentar de novo resolve.

### ⚠️ `pip3` não vem instalado por padrão no Ubuntu 22.04 do `pingestao.com.br` (BACKUP-04)
O host tem Python 3.10.12 (confirmado pela task), mas **nenhum `pip3`** — nem o binário, nem o
módulo (`python3 -m pip` → `No module named pip`). Precisou instalar o pacote `python3-pip` via
apt antes de rodar o `pip3 install` que a task pedia:
```bash
apt-get install -y python3-pip
pip3 install google-api-python-client google-auth
```
Versões instaladas: `google-api-python-client==2.200.0`, `google-auth==2.57.1` (mais
`google-auth-httplib2`, `cryptography`, `requests` etc. como dependências transitivas).

**Cuidado ao rodar `apt-get install` num host de produção com muitos serviços systemd**: o
`needrestart` (hook do apt/dpkg) lista todos os serviços "afetados" por bibliotecas atualizadas —
inclusive todos os `pinsaude-*`, mesmo sem nenhuma dependência real com `python3-pip` — mas
**apenas lista, não reinicia** por padrão (mesmo com `DEBIAN_FRONTEND=noninteractive`). Confirmado
via `ps -eo pid,etime,cmd | grep java`: uptime de cada processo intacto (5 a 26 dias) depois do
`apt-get install`. Se essa lista aparecer, não é motivo de alarme — mas **sempre confirmar via
uptime dos processos**, nunca assumir que "listar" significa "reiniciar".

**`pip install` como root mistura pacotes pip com pacotes apt** — o pip avisa
(`WARNING: Running pip as the 'root' user...`) e não consegue desinstalar versões antigas
gerenciadas pelo apt (`certifi`/`requests`/`cryptography` já vinham do sistema em
`/usr/lib/python3/dist-packages`); as novas versões do pip vão para
`/usr/local/lib/python3.10/dist-packages`, que tem prioridade no `sys.path` — funciona
normalmente (confirmado no teste funcional abaixo), só vale saber que ficam duas versões
coexistindo no disco. Não usamos `venv` aqui porque o script de backup (BACKUP-05) vai rodar via
cron como root, direto com `python3 script.py` — mesmo padrão simples já usado em scripts de
sistema deste VPS.

**⚠️ Aviso futuro**: `google.api_core` emitiu `FutureWarning` dizendo que vai parar de suportar
Python 3.10 em novas releases a partir de **04/10/2026**. A versão instalada agora continua
funcionando normalmente — só significa que um `pip install --upgrade` feito depois dessa data pode
trazer uma versão que exige Python 3.11+, ou será preciso fixar a versão atual no `requirements.txt`
do BACKUP-05.

### Teste ponta a ponta confirma toda a cadeia BACKUP-02→03→04 funcionando junta
Validado com uma chamada real à Drive API (não só import): carregar a chave JSON
(`/home/pinsaude/infra/gdrive-service-account.json`, BACKUP-02), construir o client
(`googleapiclient.discovery.build('drive', 'v3', credentials=...)`) e listar os arquivos da pasta
pelo ID (`1KiVDuglnZ78gPK0BeoeRfbUrSDG-Ujd3`, BACKUP-03) — retornou `[]` (pasta vazia, esperado, o
script de upload ainda não existe). Confirma que a autenticação e o compartilhamento estão
realmente funcionais de ponta a ponta, não só configurados na UI.

### ⚠️⚠️ Service Account NÃO consegue fazer upload pro Drive pessoal (mudança de arquitetura, BACKUP-05)
Ao rodar o script de verdade (`tools/backup/backup-db-drive.py`), o upload falhou com:
```
403 storageQuotaExceeded — "Service Accounts do not have storage quota.
Leverage shared drives, or use OAuth delegation instead."
```
**Causa raiz:** Service Accounts não têm cota de armazenamento própria no Google Drive — mesmo com
Editor na pasta (BACKUP-03), o arquivo criado seria de propriedade da própria Service Account, que
tem 0 bytes de cota. Isso só se resolve com **Shared Drives** (Drives Compartilhados) ou
**domain-wide delegation** — ambos exigem **Google Workspace**, indisponível numa conta Gmail
pessoal como a usada neste projeto (confirmado: `drive.google.com/drive/shared-drives` não oferece
opção de criar um Drive Compartilhado nesta conta).

**Solução adotada: OAuth 2.0 com a conta pessoal do usuário**, não mais Service Account, para a
etapa de upload. O arquivo passa a contar na cota pessoal (400GB) do dono do Drive, não na da
Service Account. A Service Account e a chave gerada na BACKUP-02 **continuam existindo** (não
foram removidas), mas não são mais usadas nesta automação — ficam documentadas aqui só como
histórico, caso o projeto evolua pra Google Workspace no futuro (aí sim Shared Drive + Service
Account voltaria a ser a opção recomendada pela Google).

| Recurso novo | Valor |
|---|---|
| OAuth Client (tipo "App para computador") | `backup-db-drive-script`, projeto `pin-saude-backups` |
| Client ID | `839662367103-0pbbgis6md4c445nqkula4rm0b8b9t35.apps.googleusercontent.com` |
| Tela de consentimento OAuth | Tipo **Externo**, status **Testando** (limite de 100 usuários, sem verificação necessária) |
| Usuário de teste | `fcostanardi@gmail.com` (obrigatório enquanto o app estiver em "Testando") |
| Credencial (token + refresh_token) | `/home/pinsaude/infra/gdrive-oauth-token.json` (só no VPS, `chmod 600`, nunca no git) |
| Escopo OAuth | `https://www.googleapis.com/auth/drive.file` (mesmo escopo mínimo já usado na Service Account) |

### Como gerar/regenerar o refresh_token do OAuth (fluxo local, uma única vez)
O `refresh_token` foi obtido localmente (não no VPS — precisa de um navegador pra completar o
consentimento) via `google-auth-oauthlib`, com o servidor de callback rodando na máquina local:
```python
from google_auth_oauthlib.flow import InstalledAppFlow
flow = InstalledAppFlow.from_client_secrets_file("client_secret_....json", ["https://www.googleapis.com/auth/drive.file"])
creds = flow.run_local_server(port=8765, open_browser=False, access_type="offline", prompt="consent")
# creds.to_json() → salvar como gdrive-oauth-token.json, copiar pro VPS
```
`access_type="offline"` + `prompt="consent"` são obrigatórios pra garantir que um `refresh_token`
seja retornado (sem isso, em reautorizações subsequentes o Google só devolve um `access_token` de
curta duração, sem refresh). O script imprime a URL de autorização — abrir no navegador já logado
com a conta certa, escolher a conta, clicar "Continuar" na tela "O Google não verificou este app"
(esperado — app em modo Testando, não precisa de verificação pra uso pessoal) e aprovar o escopo.
O navegador redireciona pra `http://localhost:8765/?code=...`, que o servidor local captura e troca
pelo token automaticamente.

**Reautorização só é necessária se** o refresh_token for revogado manualmente, ficar 6 meses sem uso,
ou a senha da conta Google mudar seriamente as credenciais de sessão. Não expira por tempo normal.

### ⚠️ SSL corporativo também afeta bibliotecas OAuth Python rodando localmente (Windows)
A troca do código de autorização pelo token (`flow.fetch_token`, via `requests`) falhou na primeira
tentativa com `SSLCertVerificationError: unable to get local issuer certificate` — mesma inspeção
SSL corporativa já documentada pro `pip`/Maven, agora afetando uma chamada HTTPS real de dentro de
um script Python local (não só a instalação de pacotes). Resolvido com um monkeypatch pontual,
local, **nunca usado no script de produção do VPS** (que não tem esse problema — confirmado, rodou
sem nenhum bypass):
```python
import requests
_orig = requests.Session.request
def _no_verify(self, *a, **kw):
    kw["verify"] = False
    return _orig(self, *a, **kw)
requests.Session.request = _no_verify
```

### `os.makedirs` como root + `pg_dump` como `postgres` — bug real encontrado testando ao vivo
O esqueleto original do BACKUP-05 (`os.makedirs(BACKUP_DIR, exist_ok=True)` sem chmod) falha em
produção: o script roda como root (`sudo python3 ...`), então o diretório nasce `root:root` modo
`755` — e o `pg_dump` roda como usuário `postgres` (subprocesso `sudo -u postgres pg_dump ...`),
que não consegue escrever nele. Erro reproduzido manualmente antes de escrever o fix:
```
pg_dump: error: could not open output file "/home/pinsaude/backups/teste.dump": Permission denied
```
Corrigido com `os.chmod(BACKUP_DIR, 0o777)` logo após o `makedirs` — `/home/pinsaude` já é
`drwxr-x--x` (só root e grupo `pinsaude` entram), então abrir esse subdiretório específico pra
escrita não expõe nada a mais externamente.

### Teste real end-to-end (BACKUP-05) — dump + upload de verdade, não simulado
`tools/backup/backup-db-drive.py` rodado manualmente em `pingestao.com.br` gerou e enviou os dois
dumps reais com sucesso:
```
[backup] 'pinsaude' enviado com sucesso: https://drive.google.com/file/d/1b_Bbj3f1o-o_WMlj0byya7RcLr-mm4yD/view
[backup] 'keycloak' enviado com sucesso: https://drive.google.com/file/d/19spdNdboYSNovhpXJRLZk3QnLBh_TF6V/view
[backup] Concluído. 2/2 bancos enviados.
```
Confirmado visualmente no Drive: os 2 arquivos aparecem na pasta `DB_Pinsaude`
(`pinsaude_2026-09-09_15h34.dump` 219KB, `keycloak_2026-09-09_15h34.dump` 210KB) e o uso de
armazenamento da conta subiu de fato — prova de que estão contando na cota pessoal, não na da
Service Account. **Esses são backups reais de produção, não foram apagados** (diferente das tasks
anteriores desse EPIC, que usavam dado sintético de teste).

### ⚠️⚠️ E-mail de "FALHA" com header vermelho + emoji ⚠️ é engolido silenciosamente (BACKUP-06)
Achado mais custoso de investigar deste EPIC inteiro. O e-mail de falha, no design original da
task (header vermelho `#b91c1c` + emoji ⚠️ + assunto em CAIXA ALTA "⚠️ FALHA no backup diário do
banco - Pin Saúde" + bloco de erro cru em fonte monoespaçada), foi enviado **3 vezes** via SMTP —
`smtplib` nunca lançou nenhuma exceção, `server.sendmail(...)` sempre retornou normalmente — mas
**nenhuma das 3 tentativas chegou**, nem na Caixa de Entrada, nem na aba Spam, nem em "Todos os
e-mails" do Gmail. Diagnóstico por eliminação (todos os testes abaixo enviados com o mesmo
domínio/rota SMTP que o e-mail de sucesso, que sempre entregou normalmente):

| Teste | Conteúdo | Resultado |
|---|---|---|
| Assunto real exato + corpo HTML trivial | `⚠️ FALHA no backup diário do banco - Pin Saúde` | ❌ nunca chegou |
| Corpo HTML real (header vermelho + bloco de erro) + assunto neutro | sem "FALHA" no assunto | ❌ nunca chegou |
| Assunto com "FALHA" só em texto, sem emoji/acento | variação solta | ✅ chegou |
| Assunto com emoji ⚠️ isolado, sem o resto | variação solta | ✅ chegou |
| Versão tonalizada (sem CAPS, header âmbar em vez de vermelho, "Aviso" em vez de "FALHA") | conteúdo equivalente | ✅ chegou |

**Nenhum sinal isolado (emoji sozinho, palavra "FALHA" sozinha, acentuação) reproduz o problema —
só a combinação completa (header vermelho forte + "FALHA" em caixa alta + emoji de alerta + bloco
de erro em texto cru) falha.** Tudo aponta pra um filtro anti-phishing silencioso — muito comum
esse padrão visual (banner vermelho de urgência + aviso de "sua conta/serviço falhou") ser
justamente a assinatura visual clássica de phishing, então algum ponto da cadeia (mais provável: o
próprio Hostgator, na saída — o SMTP aceita com 250 OK mas descarta antes de rotear) aplica
descarte silencioso sem devolver erro NENHUM pro cliente SMTP. **Não foi possível confirmar a causa
exata** (sem acesso a logs do Hostgator nem ao Postmaster Tools do Gmail) — só o comportamento
empírico, reproduzido de forma consistente e depois corrigido.

**Correção aplicada** em `enviar_email_falha()`: assunto trocado pra `"Aviso: backup do banco não
concluído - Pin Saúde"` (sem "FALHA" em caixa alta, sem emoji no assunto) e header trocado de
vermelho (`#b91c1c`) pra âmbar (`#b45309` — mesma cor já usada nos e-mails de alerta do tema
Keycloak deste projeto, ver seção "Tema Customizado de E-mail do Keycloak"). Testado e confirmado
entregue. **Lição geral pra qualquer e-mail transacional futuro deste projeto:** evitar a
combinação "vermelho + CAIXA ALTA + emoji de alerta + assunto de urgência" — o padrão de alerta
âmbar/laranja já estabelecido no projeto pra warnings (reservando vermelho só pro mínimo
indispensável, se algum dia for realmente necessário) é mais seguro contra esse tipo de filtro.

### Entrega de e-mail pode atrasar 1-2 minutos — não concluir "não chegou" cedo demais
Ao investigar o achado acima, alguns e-mails que pareciam "nunca terem chegado" (checados ~10-20s
após o envio) na verdade chegaram normalmente **1-2 minutos depois**. Só ficou provado que um
e-mail específico realmente nunca chega quando, mesmo depois de vários minutos e do recebimento de
e-mails enviados *depois* dele, ele continua ausente — nunca concluir "falhou" só por não aparecer
nos primeiros segundos.

### Retenção local (BACKUP-07) — já vinha pronta desde o BACKUP-05, só validada
`cleanup_old_backups()` já existia no esqueleto original (apaga `.dump` do `BACKUP_DIR` com mais
de `RETENTION_DAYS` de idade por `mtime`) e já era chamada **depois** do loop de upload de todos os
bancos, nunca antes — nenhuma mudança de código foi necessária nesta task, só validação real.
Testado criando dois arquivos sintéticos com `touch -d` (`35 dias atrás` e `29 dias atrás`, o caso
de borda) e rodando o script de verdade: o de 35 dias foi removido, o de 29 dias (dentro do limite)
foi mantido — confirma que o corte é estritamente `> 30 dias`, não `>= 30`. Confirmado também que o
**Google Drive nunca é tocado** pela limpeza (nenhuma chamada de delete na Drive API em nenhum
lugar do script) — os 6 arquivos de teste acumulados no Drive ao longo do EPIC continuam lá,
como esperado pela decisão de retenção infinita no Drive (BACKUP-01).

### Crontab configurado e validado com disparo real (BACKUP-08)
Entrada definitiva no crontab do **root** (`crontab -e` como root) em `pingestao.com.br`:
```
0 1 * * * /usr/bin/python3 /home/pinsaude/scripts/backup-db-drive.py >> /home/pinsaude/logs/backup-db.log 2>&1
```
`212.85.12.228` e qualquer ambiente local **nunca** devem ter essa entrada (decisão BACKUP-01).

**Validação não foi só "rodar manual via SSH interativo como root"** (já feito nas tasks
anteriores) — isso não prova que o mecanismo de **cron** funciona, já que cron roda num ambiente
bem mais restrito (sem TTY, `PATH` mínimo, sem as variáveis de um shell de login). Testado de
verdade: adicionada uma entrada temporária pro minuto seguinte (`crontab -e` com o horário atual
+1min), aguardado o disparo real, confirmado no log (`/home/pinsaude/logs/backup-db.log`) que o
dump + upload dos 2 bancos rodaram com sucesso **através do cron**, e confirmado que o e-mail de
sucesso também chegou normalmente. Só depois disso a entrada temporária foi substituída pela
definitiva (`0 1 * * *`). Funcionou de primeira — os pacotes pip instalados sem `--user` (BACKUP-04)
e os arquivos de credencial com caminho absoluto (`/home/pinsaude/infra/...`) não dependem de
nenhuma variável de ambiente específica de shell interativo, então o `PATH` mínimo do cron não foi
um problema aqui — mas vale testar assim (disparo real, não só shell manual) sempre que outro script
crítico for agendado via cron neste projeto.

### Teste de restauração real confirma que os backups são de fato restauráveis (BACKUP-10)
Um backup nunca testado não é garantia de nada — validado de ponta a ponta com os dumps mais
recentes (`pinsaude_2026-09-09_16h04.dump`, `keycloak_2026-09-09_16h04.dump`, gerados pelo disparo
real de cron da BACKUP-08):
```bash
sudo -u postgres createdb pinsaude_restore_test
sudo -u postgres createdb keycloak_restore_test
sudo -u postgres pg_restore -d pinsaude_restore_test /home/pinsaude/backups/pinsaude_....dump
sudo -u postgres pg_restore -d keycloak_restore_test /home/pinsaude/backups/keycloak_....dump
```
Ambos `pg_restore` terminaram com **exit code 0**, sem nenhum warning real (só o
`could not change directory to "/root"` já conhecido e inofensivo, do `sudo -u postgres` tentando
entrar no home do usuário `postgres`). Validação por comparação direta banco restaurado vs. banco
de produção real:

| Verificação | Restaurado | Produção real |
|---|---|---|
| `pinsaude`: tabelas por schema (`faturamento`/`fiscal`/`ledger`/`onboarding`) | 24/8/5/18 | 24/8/5/18 ✅ |
| `onboarding.medicos` (linhas) | 1 | 1 ✅ |
| `faturamento.producoes` / `fiscal.notas_fiscais` (linhas) | 0 / 0 | 0 / 0 ✅ |
| `keycloak`: tabelas no schema `public` | 92 | 92 ✅ |
| `keycloak.user_entity` (linhas + usernames reais) | 8, mesma lista | 8, mesma lista ✅ |

Todos os números batem exatamente — confirma que o `pg_dump -Fc` gerado pelo script produz um dump
íntegro e realmente restaurável, não só "um arquivo que existe". Bancos de teste removidos ao final
(`dropdb pinsaude_restore_test keycloak_restore_test`) — nenhum resíduo na instância real do
PostgreSQL.

---

## Backup Automático — refresh_token expirava a cada 7 dias (2026-09-18)

### Sintoma
E-mail diário `[backup] ERRO: ('invalid_grant: Token has been expired or revoked.', ...)` a partir
de 2026-09-17 — o backup rodou perfeitamente todo dia entre 2026-09-09 e 2026-09-16 (confirmado no
log `/home/pinsaude/logs/backup-db.log` do `pingestao.com`), e parou de funcionar exatamente 7 dias
depois do token ter sido gerado.

### Causa raiz — OAuth Client em "Testing"
Refresh tokens emitidos enquanto o app OAuth (`console.cloud.google.com/auth/audience`, projeto
`pin-saude-backups`) está com **Status de publicação = Testando** expiram automaticamente após
**7 dias** — restrição do próprio Google, documentada mas fácil de não perceber na hora de criar o
client. O client `backup-db-drive-script` (BACKUP-05) nasceu em "Testing" e nunca foi publicado —
por isso o token gerado em 2026-09-09 morreu em 2026-09-16, e todo novo token gerado do mesmo jeito
sofreria o mesmo problema em outros 7 dias.

### Correção definitiva — publicar o app para "Em produção"
Feito uma única vez, em `console.cloud.google.com/auth/audience?project=pin-saude-backups` →
"Publicar app". Isso remove o limite de 7 dias dos refresh tokens (a verificação formal do Google
**não é exigida** para isso — o escopo `drive.file` não é sensível/restrito e o app é de uso
próprio). Pré-requisitos que faltavam em `.../auth/branding` para o botão "Publicar app" habilitar:
- **Página inicial do aplicativo** e **Link da Política de Privacidade**: preenchidos com
  `https://pinsaude.com.br` (não existe uma página de privacidade dedicada no site — reaproveitada
  a home por não haver conteúdo mais específico; se algum dia isso importar para o público real,
  criar uma página própria).
- **Domínio autorizado**: precisou adicionar `pinsaude.com.br` em "Domínios autorizados" na mesma
  tela — sem isso o campo de Homepage/Privacidade acusa "Domínio ausente".

Status final: "Em produção" (não verificado — aceitável, sem aviso de app não verificado na tela de
consentimento porque o escopo usado é `drive.file`, não sensível).

### ⚠️ Client secret original não podia mais ser recuperado
O Google **não permite mais visualizar nem baixar** o client secret depois de criado (só mostra
mascarado, tipo `****ThhT`) — e o arquivo `client_secret_....json` baixado originalmente (BACKUP-05)
já tinha sido apagado da máquina local (nunca versionado, por design). Para regenerar o
`refresh_token` foi preciso **criar um novo secret** para o mesmo OAuth Client
(`.../auth/clients/839662367103-...` → "Add secret") — o client_id continua o mesmo, só o secret
mudou. O secret antigo foi **desativado** (não excluído) na mesma tela depois de confirmar que o
script já funcionava com o novo.

### ⚠️ Armadilha ao capturar o secret via clipboard no Windows — BOM corrompe o valor
O botão de copiar do Console só disponibiliza o valor via clipboard (não há mais download do
secret isolado). Salvar esse valor com `Get-Clipboard | Out-File -Encoding utf8` no PowerShell 5.1
**grava um BOM UTF-8 (`EF BB BF`) na frente do texto** — e como o valor foi depois interpolado numa
string via heredoc do bash e reprocessado por `json.load`/`json.dump` do Python, o BOM não ficou
como um único caractere U+FEFF fácil de `lstrip`: apareceu como 3 codepoints Latin-1 separados
(`ï»¿`) na string do secret, inflando o tamanho de 35 para 38 caracteres e causando
`invalid_client: The provided client secret is invalid.` na troca do código por token. Diagnosticado
comparando `len()`/prefixo/sufixo do secret salvo contra o valor mascarado mostrado na UI
(`****33qo`) — o sufixo batia, mas o prefixo tinha lixo antes de `GOCSPX-`. Corrigido com
`s.lstrip('ï»¿')` sobre a string já decodificada. **Ao capturar qualquer segredo via
clipboard no Windows para um arquivo que será lido por outra ferramenta (Python, Node), sempre
validar `len()` e os primeiros/últimos caracteres contra o que a UI mostra mascarado** — nunca
assumir que o arquivo salvo tem exatamente o que foi copiado.

### ⚠️ `InstalledAppFlow.run_local_server()` não é confiável para automação de navegador
O fluxo documentado no BACKUP-05 original (`flow.run_local_server(port=8765, ...)`) funciona bem
quando um humano cola a URL manualmente no navegador e autoriza em poucos segundos — mas ao pilotar
o consentimento via automação de browser (múltiplas chamadas de ferramenta, cada uma com latência),
o `local_server.handle_request()` da lib é uma chamada **bloqueante de uma única requisição**: se
a primeira conexão que chega em `localhost:8765` não for o callback real do OAuth (ex.: alguma
sondagem do Chrome), a função retorna sem nunca ter capturado o `code`, e lança
`WSGITimeoutError: Timed out waiting for response from authorization server` mesmo com
`timeout_seconds=None`.

**Solução mais robusta para regenerar o token em cenários assim:** não usar `run_local_server` —
construir a URL manualmente com `flow.authorization_url(access_type="offline", prompt="consent")`
(guardando o mesmo objeto `flow` vivo no processo, para preservar o `code_verifier` do PKCE), abrir
essa URL no navegador, completar o consentimento, e depois capturar o `code=` da URL final que o
navegador tenta abrir (ainda que dê erro de conexão em `localhost:8765` — a barra de endereço
continua mostrando a URL completa com o parâmetro `code`). Passar esse código para
`flow.fetch_token(code=<code>)` diretamente — não precisa de nenhum servidor HTTP local de verdade.
Reutilizável para qualquer regeneração futura de refresh_token deste projeto.

### Verificação: sempre confirmar rodando o script de verdade
Depois de qualquer regeneração de token, rodar manualmente `python3
/home/pinsaude/scripts/backup-db-drive.py` no VPS e conferir "Concluído. 2/2 bancos enviados." — não
basta confirmar que o `refresh_token` tem o campo preenchido, o teste real é o dump+upload
completo.

---

## Perfis de Acesso Customizados — Catálogo de Permissões Granulares (PERFIL-01)

Novo épico rastreado no Notion (não mais ClickUp), banco "Perfis de Acesso Customizados —
bloqueio por tela", tasks `PERFIL-01` a `PERFIL-21`. Introduz um segundo nível de RBAC além dos
5 papéis legados do ADR-002 (`medico`/`operacao`/`financeiro`/`contabil`/`gestao`): roles
atômicas `perm_*` no Keycloak, uma por tela, que um *perfil customizado* (role composta,
PERFIL-04) pode agrupar. Decisão completa e catálogo final em
[`docs/adr/004-permissoes-granulares.md`](docs/adr/004-permissoes-granulares.md) — 15 roles
(`perm_medicos`, `perm_empresas`, `perm_tomadores`, `perm_producao`, `perm_frequencias`,
`perm_fechamentos`, `perm_fiscal`, `perm_notas`, `perm_notas_lote`, `perm_conciliacao`,
`perm_caixa`, `perm_ledger`, `perm_gestao`, `perm_usuarios`, `perm_repasses`).

### `@PreAuthorize` no projeto é quase sempre por método — permissões podem ser mais finas que o controller sugere
Contagem real via `Grep '@PreAuthorize' services/` (2026-09-22): 168 ocorrências em 26
arquivos. A imensa maioria dos controllers anota cada endpoint individualmente (não a nível de
classe) — só uns poucos stubs/simples usam uma única anotação de classe
(`FaturamentoController`, `OnboardingController`, `GestaoController`, `RepasseController`).
Isso importa para o catálogo `perm_*`: **`ConciliacaoController` (9 `@PreAuthorize`, todos por
método) foi dividido em duas permissões diferentes** — `perm_conciliacao` (8 endpoints:
upload/extratos/lancamentos/candidatas/sugestoes/conciliar/ignorar/delete-conciliação) e
`perm_caixa` (1 endpoint: `GET /posicao-caixa`) — sem nenhuma mudança estrutural no controller,
só decidindo qual `@PreAuthorize` de método recebe qual role nova.

### Permissão para um serviço ainda-stub (EPIC-09/Repasse) — criar a role agora, não esperar a implementação real
`RepasseController` (`services/repasse`) continua sendo só um stub de 3 endpoints
(EPIC-09 nunca foi implementado de verdade). Mesmo assim, `perm_repasses` entrou no catálogo
final — porque tasks de infraestrutura downstream (criação das roles no Keycloak, CRUD de
perfil) dependem do catálogo estar fechado agora, e uma role Keycloak não usada tem custo zero.
Quando o serviço for implementado, os métodos reais simplesmente herdam a role já existente —
mesmo padrão aditivo já usado no projeto para adapters mock (Clicksign/NFS-e): construir o
contrato antes da implementação real existir.

### Endpoints de referência/lookup compartilhados por várias telas não entram no catálogo por tela
`ServicoController` (`/api/servicos`, catálogo LC116 usado por formulários de Tomadores/
Produção/Frequências) não tem tela própria no Sidebar — fica de fora do catálogo `perm_*`,
mantendo o `hasAnyRole(...)` amplo de sempre. Mesmo raciocínio para os controllers-stub de
smoke test (`/api/faturamento`, `/api/onboarding`, usados só por `RbacIntegrationTest`).

### PERFIL-02 — As 15 roles `perm_*` já existem nos 3 ambientes Keycloak (realm `pinsaude`)
Criadas via Admin API (`POST /admin/realms/pinsaude/roles`), como **realm roles simples**
(`composite: false`) — nunca compostas; quem agrupa várias `perm_*` como filhas é o papel do
*perfil customizado* em si (PERFIL-04). Também registradas em
`tools/keycloak/realm-export.json` (seção `roles.realm`, 21 roles no total: 6 legadas + 15
novas) — fonte de verdade para qualquer ambiente novo que subir do zero via `--import-realm`.

**Credenciais de admin do Keycloak por ambiente** (nunca hardcoded em nenhum arquivo do git):
- **dev local**: `admin`/`admin` (default do `docker-compose.yml`, `KEYCLOAK_ADMIN_PASSWORD`).
- **212.85.12.228** e **pingestao.com**: usuário/senha em `KC_ADMIN_USER`/`KC_ADMIN_PASS` dentro
  de `/home/pinsaude/infra/.env` em cada host (compose real fica em
  `/home/pinsaude/infra/docker-compose.prod.yml`, não em `/home/pinsaude/projeto/
  docker-compose.yml` — esse último é só o arquivo de dev que por acaso está no checkout git).
  Keycloak escuta em `localhost:8180` internamente nos dois hosts — usar essa porta via SSH
  (não a porta pública 8443/nginx) evita qualquer problema de TLS/proxy no Admin API.

### ⚠️ Acento/travessão (`—`) em `-d "..."` do curl no Git Bash do Windows corrompe o JSON silenciosamente
Criar uma role com `description` contendo travessão (`—`) ou acento retornou `400 Bad Request`
genérico (`"For more on this error consult the server log at the debug level"`, sem detalhe
útil) em **todas** as 15 roles de uma vez — parecia um problema de payload/schema do Keycloak,
mas era só a codificação do agrupamento de variável bash `-d "{\"description\":\"$desc\"}"`
interpolando um caractere não-ASCII no codepage do terminal, gerando JSON malformado antes
mesmo de sair do `curl`. Confirmado isolando: a mesma chamada com `description` 100% ASCII
(`"Permissao granular de tela (PERFIL-01/ADR-004)"`, sem cedilha/acento/travessão) retornou
`201` de primeira. **Regra prática**: ao montar JSON via `curl -d` com heredoc/interpolação de
shell no Git Bash, nunca usar acentuação ou pontuação Unicode (`—`, `´`, `ã`, etc.) dentro do
payload — só ASCII puro. Se o texto final precisa de acentuação, gravar num arquivo `.json`
com `Write` (que grava UTF-8 corretamente) e usar `curl -d @arquivo.json` em vez de `-d "..."`.

### Script de criação de role reaproveitável — parametrizado por `KC_URL`/`KC_ADMIN_USER`/`KC_ADMIN_PASS`
Um único script (`create-perm-roles.sh`, mantido só no scratchpad da sessão, não commitado —
tarefa pontual de infra, não faz parte do código do repo) rodou nos 3 ambientes sem alteração,
recebendo as credenciais como variáveis de ambiente via `ssh host "env KC_ADMIN_USER=... bash -s" < script.sh`
— evita reescrever a lógica de obtenção de token/loop de criação por ambiente, e evita colar
senha na linha de comando remota (fica só no `env` do processo SSH, nunca no `history` do shell
remoto). Reexecução é segura — confirmado (`POST /roles` com `name` já existente): retorna
`409 Conflict` com `{"errorMessage":"Role with name perm_medicos already exists"}`, sem
sobrescrever nem duplicar a role.

### PERFIL-03 — Flyway habilitado em `services/gestao`, primeira feature de dados do serviço
`services/gestao` já tinha `spring-boot-starter-data-jpa`/`flyway-core`/datasource pro schema
`gestao` (`svc_gestao`, já com `GRANT CREATE, USAGE ON SCHEMA gestao`, `search_path` e
`ALTER DEFAULT PRIVILEGES` desde `tools/db/init.sql`), mas nunca tinha rodado uma migration de
verdade — `flyway.enabled: false` em `application.yml` (dev) **e** em
`tools/deploy/gestao-application-prod.yml` (prod), sem nenhum arquivo em `db/migration` (só um
`.gitkeep`). Habilitado (`enabled: true` + `ddl-auto: validate`, mesmo padrão dos outros
serviços) e criada a primeira migration (`V1__create_perfis_customizados.sql`, tabela
`gestao.perfis_customizados` — catálogo de perfis de acesso customizados do PERFIL-04/05).
`flyway-maven-plugin` adicionado ao `pom.xml` do gestao, mesmo bloco de `services/onboarding/
pom.xml` trocando usuário/schema (`svc_gestao`/`gestao_dev`/schema `gestao`).

### Entidade com `id` montado em Java (não `@GeneratedValue`) para poder derivar outro campo antes do insert
`PerfilCustomizado.keycloakRoleName` precisa ser `"perfil_custom_" + id` **antes** do primeiro
`save()` (a role Keycloak é criada com esse nome). Como `@GeneratedValue` só atribui o ID depois
do INSERT (ou exige uma segunda roundtrip pra sequence-based strategies), o construtor gera
`UUID.randomUUID()` manualmente e monta o `keycloakRoleName` a partir dele na mesma chamada —
sem anotação `@GeneratedValue` no campo `@Id`. Mesmo padrão de `TEXT[]` já documentado (EPIC-14.1):
`@JdbcTypeCode(SqlTypes.ARRAY)` + `columnDefinition = "text[]"`, sem conversor customizado.

### Verificação mais forte de uma migration nova: subir o serviço de verdade com `ddl-auto: validate`
Além de rodar `flyway:migrate` e inspecionar a tabela via `psql` (confirma o schema físico), o
teste que realmente prova que a entidade JPA bate com o schema é **subir o serviço com
`ddl-auto: validate`** — se o mapeamento Hibernate divergir do que o Flyway criou (tipo errado,
coluna faltando, nullability diferente), o boot falha com `SchemaManagementException` antes de
"Started ...Application" aparecer no log. Buildar o jar (`mvn package -Dmaven.test.skip=true
-pl :pinsaude-gestao`), rodar em background (`java -jar ... > log 2>&1 &`), aguardar "Started
GestaoApplication" + `curl .../actuator/health` → `{"status":"UP"}`, depois encerrar via
`Get-NetTCPConnection -LocalPort <porta> | Stop-Process` (o `$!` do bash captura o PID do job
do shell, não o do processo Java real — usar a porta pra achar o PID de verdade no Windows).

### ⚠️ `mvn.cmd` via PowerShell: múltiplos `-D...=...` inline na mesma chamada `&` pode quebrar o parsing de argumentos
`& $mvn package -pl :pinsaude-gestao -Dmaven.test.skip=true --no-transfer-progress` (argumentos
soltos, um por token, do jeito que normalmente funciona) falhou com
`Unknown lifecycle phase ".test.skip=true"` — o PowerShell/mvn.cmd interpretou algo entre
`-pl :pinsaude-gestao` e `-Dmaven.test.skip=true` de forma equivocada (não reproduzido isolando
cada flag individualmente). **Solução que funcionou de primeira**: montar os argumentos como um
array explícito antes de invocar — `$args = @("package", "-pl", ":pinsaude-gestao",
"-Dmaven.test.skip=true", "--no-transfer-progress"); & $mvn @args`. Preferir esse padrão
(`@args` explícito) em vez de tokens soltos sempre que a chamada `mvn` no PowerShell combinar
`-pl :modulo` com uma ou mais flags `-D`.

### PERFIL-04 — `PerfilService`/`PerfilController`, CRUD de perfis customizados
`services/gestao` ganhou o primeiro endpoint que cria uma **realm role composta** no
Keycloak (`perfil_custom_<uuid>`), cujos filhos são as `perm_*` escolhidas (PERFIL-01/ADR-004).
`KeycloakAdminService` ganhou `createRole`/`deleteRole`/`getRoleComposites`/
`replaceRoleComposites`/`countUsersWithRole`, mesmo padrão `RestClient` já usado por
`assignRole`/`removeRole`. `replaceRoleComposites` faz **replace completo** (busca os
composites atuais, `DELETE` de todos, `POST` do novo conjunto) — mais simples que diff,
aceitável porque o número de `perm_*` por perfil é pequeno. Editar um perfil já em uso **nunca
toca em usuário nenhum diretamente** — a expansão do papel composto acontece a cada emissão de
token, então a mudança já propaga sozinha no próximo login de quem tem esse perfil atribuído
(confirmado testando: atribuir/remover a role de um usuário via Admin API direto, sem passar
pelo `PerfilService`, é só para simular "perfil em uso" no teste do bloqueio de exclusão).

### ⚠️ `@CreationTimestamp`/`@UpdateTimestamp` fica `null` na resposta imediata do `POST` se só capturar o retorno de `repo.save(...)` — precisa de `saveAndFlush`
Para uma entidade com `@Id` **atribuído manualmente em Java** (sem `@GeneratedValue` — mesmo
padrão de `PerfilCustomizado`, EPIC-14.1 `DadosCivisMedico`, etc.), o padrão já estabelecido no
projeto é capturar o retorno de `repo.save(...)` (`var saved = ...Repository.from(repo.save(x))`,
visto em `ChecklistCondutaResponse`/`CadastroPublicoService`) — mas isso **não é suficiente**
quando a entidade tem `@CreationTimestamp`/`@UpdateTimestamp` e o campo é lido de volta
**imediatamente**, dentro do mesmo método `@Transactional`, para montar a resposta HTTP. Erro
reproduzido e confirmado empiricamente em `PerfilService.criar()`: mesmo com `perfil =
repo.save(perfil)`, o `POST /api/perfis` retornava `"createdAt":null,"updatedAt":null` — mas um
`GET` logo em seguida já mostrava os valores corretos. Causa: o gerador do Hibernate para esses
campos só popula o valor no momento do `INSERT`/`UPDATE` físico, que fica **deferido até o commit
da transação** por padrão (Spring não força flush a cada `save()`); capturar o retorno de
`save()` resolve o problema de identidade de objeto (merge() vs a instância original), mas não
resolve o timing do flush. **Solução:** trocar `repo.save(perfil)` por `repo.saveAndFlush(perfil)`
nos dois pontos (`criar()`/`atualizar()`) — força o `INSERT`/`UPDATE` a acontecer ali mesmo,
dentro da transação, e só então os campos gerados ficam populados na instância retornada.
Esse bug nunca tinha aparecido antes no projeto porque nenhum outro DTO de resposta expõe um
campo `@CreationTimestamp`/`@UpdateTimestamp` que seja lido no mesmo request que cria a
entidade — `ChecklistCondutaResponse`, por exemplo, nem expõe `createdAt` (só `verificadoEm`,
setado manualmente, não gerado). **Regra prática:** sempre que uma entidade nova expuser
`createdAt`/`updatedAt` gerados automaticamente **e** o service precisar devolver esses valores
na mesma chamada que cria/atualiza a linha, usar `saveAndFlush` em vez de `save` — testado e
confirmado via chamada HTTP real (`curl`), não só revisão de código.

### Rota nova em `services/gestao` — sempre 2 gateways a atualizar (dev + prod), nunca só um
`gateway/src/main/resources/application.yml` (dev, porta 8086) **e**
`tools/deploy/gateway-application-prod.yml` (prod, porta 8186) precisam da mesma rota nova
(`/api/perfis/**`) — esquecer o segundo faz a rota funcionar em dev e dar 404 em produção sem
nenhum aviso. Mesmo padrão de "toda rota nova precisa dos dois arquivos" já documentado em
[[project-prod-ports]] para o `gateway/application.yml` em geral, agora confirmado
especificamente para `/api/perfis`.

### Editar `gateway/src/main/resources/application.yml` quando já existe um override local não commitado
Esse arquivo já tinha uma mudança local não commitada (porta `8090`→`8091`, workaround do
conflito de porta documentado neste mesmo arquivo) antes de eu começar a editar. Editar direto
por cima misturaria as duas mudanças no mesmo commit. Solução: `git stash push -- <arquivo>`
isola só esse arquivo (volta pro estado do HEAD), edita/commita a mudança pretendida
normalmente, depois `git stash pop` reaplica o override local por cima do commit novo — as duas
mudanças continuam existindo, cada uma no lugar certo (uma commitada, outra só local).

### PERFIL-05 — `convidar()` quebrado em produção para praticamente todo `gestao` real (só a conta seed funcionava)
`UsuarioController.convidar()` tinha um helper `currentCnpjId()` que **lançava 403** se o token
não tivesse `cnpj_id` — mas só a conta seed (`gestao@pinsaude.com.br`) tem esse atributo; os
`gestao` reais de produção não têm. Corrigido chamando `SecurityUtils.currentCnpjTenant()`
(nullable) direto no controller, removendo o helper que lançava. `KeycloakAdminService.createUser`
fazia `Map.of("cnpj_id", List.of(cnpjId))` incondicional — com `cnpjId=null` isso é NPE
(`Map.of`/`List.of` não aceitam `null`), mascarado atrás do 403 anterior (nunca chegava a
executar). Corrigido com o mesmo guard já usado em `onboarding/KeycloakAdminService.
createUserDesabilitado` (`if (cnpjId != null && !cnpjId.isBlank())`).

**Teste real do bug, não só do fix**: criado um usuário `gestao` de teste **sem** `cnpj_id`
(via Admin API), obtido um token ROPC de verdade pra ele, e confirmado que `POST /api/usuarios`
com esse token — reproduzindo exatamente o cenário de produção — cria o usuário normalmente
(`201`), sem 403 e sem NPE. Usuário de teste removido ao final.

### `UsuarioService`/`KeycloakAdminService` passam a reconhecer perfis customizados (PERFIL-04)
`PERFIS_VALIDOS` (5 papéis fixos) virou `perfilValido(String)` — aceita os 5 legados **ou**
qualquer `keycloak_role_name` presente em `perfis_customizados`
(`perfilRepo.findByKeycloakRoleName(perfil).isPresent()`), usado em `convidar()`/`alterarPerfil()`.
`getUserRealmRoles()` filtrava só `PERFIS_NEGOCIO::contains` — um usuário com perfil customizado
sempre voltava com `perfil` vazio em `toDto()` e **sumia** da listagem (`listar()` filtra
`!perfil.isBlank()`). Corrigido aceitando também `name.startsWith("perfil_custom_")`.

**Achado colateral corrigido de brinde**: esse mesmo filtro quebrado também fazia
`alterarPerfil()` **nunca remover** um perfil customizado antigo ao trocar de perfil — o loop
`for (role : rolesAtuais) keycloak.removeRole(...)` simplesmente não via a role customizada
(filtrada fora), então um usuário trocando de perfil customizado pra um papel legado ficava com
**as duas roles atribuídas ao mesmo tempo** no Keycloak (a nova + a antiga órfã, nunca removida).
Confirmado ao vivo: criado um perfil customizado de teste, convidado um usuário com ele
(`perfil` retornado corretamente preenchido, não mais vazio), depois trocado pra `operacao` via
`alterarPerfil()` — `GET .../role-mappings/realm` direto no Keycloak confirmou que a role
customizada **saiu** e só `operacao` ficou. Sem o fix do item anterior, esse teste teria mostrado
as duas roles coexistindo.

### `curl -d "[$var]"` com uma role representation do Keycloak quebra por causa do mesmo bug de encoding já documentado (PERFIL-02)
Ao montar manualmente um teste (atribuir a role `gestao` a um usuário via Admin API bruta, só
pra simular o cenário de bug), `curl -X POST .../role-mappings/realm -d "[$ROLE_REP]"` retornou
`400` — a `description` da role `gestao` tem travessão + acento (`"Gestor com acesso a
relatórios — requer MFA"`), e interpolar essa string num `-d "..."` do Git Bash corrompe o JSON,
exatamente o mesmo bug já documentado no PERFIL-02. **Qualquer payload que incorpore uma
resposta já vinda do Keycloak** (não só um literal digitado à mão) pode carregar acentuação sem
aviso — a regra prática já vale: gravar em arquivo (`curl ... > role.json`) e usar
`curl --data-binary @arquivo.json` em vez de interpolar a variável no `-d "..."`.

### PERFIL-06 — `menuCatalog.ts` + Sidebar reconhecendo perfil customizado
`navItems` extraído de `Sidebar.tsx` para `apps/web/src/config/menuCatalog.ts` — refactor
mecânico, cada item ganhando `perm?: string` (17 ocorrências, 15 valores distintos — bate
exatamente com o catálogo de 15 `perm_*` do ADR-004; `perm_medicos` e `perm_conciliacao`
aparecem 2× porque cobrem 2 telas cada). `Dashboard` e as 4 telas do Portal do Médico **não**
recebem `perm` — de propósito, fora do catálogo (ver ADR-004).

**Algoritmo em `Sidebar.tsx`**: usuário com um dos 5 papéis legados segue o filtro de sempre
(`item.roles.some(r => userRoles.includes(r))`) — código idêntico, zero regressão, já que
nenhum papel legado bate com `perfil_custom_*`. Usuário cujo `realm_access.roles` contém
**qualquer** role `perfil_custom_*` usa um caminho totalmente diferente
(`resolveVisibleItemsPorPerfilCustomizado`): nunca vê o Portal do Médico (`item.roles.includes
('medico')` → `false` sempre), sempre vê itens sem `perm` (ex.: Dashboard — universal, sem
operação sensível própria), e só vê os demais se `perm` estiver no array `permissoes` do perfil
(buscado uma vez via `perfisApi.listar()`, `GET /api/perfis`, `isAuthenticated()` — qualquer
papel logado pode ler). Um usuário nunca tem os dois tipos de role ao mesmo tempo através do
próprio app — `alterarPerfil()` (PERFIL-05) sempre faz replace completo dos roles de negócio.

**`perfisApi.ts` novo** — só `listar()` por enquanto (o suficiente para esta task); `criar`/
`atualizar`/`excluir` ficam para as telas de CRUD (PERFIL-07/08), que os criam quando precisarem.

### ⚠️ Verificação de UI bloqueada neste ambiente: Chrome força `https://localhost:3000` (sem TLS ali) mesmo sem HSTS do servidor
Tentativa de testar esta mudança no navegador (`localhost:3000`, `127.0.0.1:3000`, aba nova,
esperas de até 7s) sempre resultou na URL virando `https://` sozinha e a página caindo num erro
de rede puro (`Frame ... is showing error page`, sem console, sem nenhuma request de rede
registrada) — confirmado via `curl -I` que o servidor Vite **não** envia
`Strict-Transport-Security` nem redirect algum, então a causa é 100% do lado do Chrome (provável
"Sempre usar conexões seguras"/HTTPS-Only Mode ativo no perfil), não do app. A ferramenta
`navigate` recusa URLs `chrome://` (`"Can't interact with browser-internal or unparseable
URLs"`), e `screenshot`/`javascript_tool` falham numa página de erro de rede — não há como abrir
`chrome://settings/security` nem clicar em nada via este conjunto de ferramentas de automação
pra desligar o modo. **Se isso se repetir**: pedir pro usuário desligar "Sempre usar conexões
seguras" em `chrome://settings/security` manualmente, ou testar por fora da automação.
**Verificação alternativa usada nesta task**: `tsc --noEmit` limpo nos dois arquivos (prova a
tipagem/wiring) + diff de texto normalizado por espaço entre o `navItems` antigo (dentro do
`Sidebar.tsx`) e o novo (`menuCatalog.ts`, com os campos `perm` removidos) confirmando **zero
drift semântico** nos campos `to`/`label`/`icon`/`roles`/`end` — mais forte que uma inspeção
visual, mas não substitui um teste real de UI; a task fica sinalizada para uma verificação manual
rápida no navegador do usuário antes do deploy.

### PERFIL-07 — Aba "Perfis" dentro de `/usuarios` (shell + tab + modal)
`App.tsx` troca a rota `/usuarios` de `<UsersPage/>` direto para `<UsuariosShellPage/>`
(shell novo com tab bar de 2 abas — Usuários/Perfis — mesmo padrão visual de
`MedicoPerfilPage.tsx`), que alterna entre `<UsersPage/>` (**sem nenhuma mudança interna**,
igual pedido pela task) e `<PerfisTab/>` (novo). `perfisApi.ts` ganhou `criar`/`atualizar`/
`excluir` (só faltavam desde PERFIL-06, que só precisava de `listar`).

**`menuCatalog.ts` ganhou `area` por item + `permCatalog` derivado** — um novo campo `area:
Area` (`'Cadastros' | 'Faturamento' | 'Fiscal' | 'Financeiro' | 'Gestão'`) em cada um dos 17
itens com `perm`, e um `permCatalog` calculado (IIFE no módulo, roda uma vez no import) que
**deduplica por `perm`** — 15 entradas, não 17, porque `perm_medicos` (Médicos+Aprovação) e
`perm_conciliacao` (Upload Extrato+Conciliação) cobrem 2 telas cada; o label da entrada
deduplicada junta os dois nomes (`"Médicos / Aprovação"`). O checklist do `PerfilFormModal`
usa `permCatalog`, não `navItems` direto — evita mostrar 2 checkboxes que fariam exatamente a
mesma coisa.

**`PerfisTab.tsx` — quantidade de colaboradores por perfil sem chamada extra ao backend**:
carrega `perfisApi.listar()` e `usersApi.listar()` em paralelo (`Promise.all`), monta um
`Map<keycloakRoleName, count>` contando `usuarios.filter(u => u.perfil === ...)` — o campo
`Usuario.perfil` (retornado por `GET /api/usuarios`) é literalmente o `keycloakRoleName` do
perfil customizado quando aplicável (confirmado via chamada real: `perfil":
"perfil_custom_<uuid>"`), então o cruzamento é uma comparação de string direta, sem nenhum
mapeamento adicional. Excluir um perfil em uso fica com o botão **desabilitado** (não só
mostra erro depois de tentar) — `disabled={emUso > 0}` com `title` explicando o motivo,
espelhando a mensagem exata que o backend devolveria em caso de bypass (`422 "Não é possível
excluir um perfil em uso por N colaborador(es)"` — confirmado que o backend ainda bloqueia de
verdade mesmo se o botão fosse forçado via DevTools).

**Confirmação com dado real, não só leitura de tipos**: `POST`/`PUT`/`DELETE` `/api/perfis`
testados via `curl` com o payload exato que `PerfilFormModal` monta (`{nome, permissoes:
string[]}`) — resposta bate 100% com a interface `PerfilCustomizado` do `perfisApi.ts`. Fluxo
completo também testado: criar perfil → convidar usuário com ele (reaproveitando PERFIL-05) →
`GET /api/usuarios` confirma `perfil` = `keycloakRoleName` → `DELETE` bloqueado (`422`,
mensagem exata) → remover vínculo → `DELETE` funciona (`204`) → lista final vazia.

**Mesmo bloqueio de UI do PERFIL-06** (Chrome forçando `https://localhost:3000`) reproduzido
de novo aqui, mesma causa, mesma ausência de solução via as ferramentas de automação — não
repetido em detalhe (ver seção do PERFIL-06 acima). Compensado com a mesma estratégia:
`tsc --noEmit` + `eslint` limpos, mais o teste de integração real contra a API descrito acima
(mais forte que o do PERFIL-06, que era só leitura — aqui exercitei escrita completa).

### PERFIL-08 — `UsersPage`/`InviteUserModal` reconhecendo perfis customizados
Os dois dicionários fixos de 5 papéis (`UsersPage.tsx:PERFIS`, `InviteUserModal.tsx:PERFIS`)
continuam existindo como a base **legada** — nunca removidos, já que `perfil` é `string` livre
ponta a ponta no contrato (`ConvitePayload.perfil`/`AlterarPerfilRequest`, nenhuma mudança de
tipo necessária, só a lista de opções exibidas). Cada tela agora carrega `perfisApi.listar()`
(`UsersPage` em paralelo com `usersApi.listar()` via `Promise.all`, já que ambas já estavam no
`load()`; `InviteUserModal` em um `useEffect` próprio no mount, com `.catch(() => {})` —
falha ao carregar perfis customizados **não** impede convidar com um papel legado, os 5 padrão
continuam disponíveis mesmo se a API de perfis cair) e mescla num array combinado
(`perfilOptions`/`perfisOptions`, `useMemo`/`useState` conforme o componente).

**Cor de badge determinística para perfil customizado** — mesmo princípio de
`UserAvatar`/`AVATAR_COLORS` (já existente no arquivo, indexado por `nome.charCodeAt(0) %
tamanho`), replicado para `CUSTOM_PERFIL_COLORS` (8 combinações bg/text do Tailwind, todas via
`extend.colors` — nunca custom `ds-*`, então nenhum risco do bug de classe morta já documentado
em EPIC-13.21 `bg-ds-surface`). `perfilConfig(perfil, customizados)` resolve primeiro contra o
dicionário legado fixo (`O(1)`), só cai no `Array.find` pelos customizados (mais caro, mas a
lista é pequena) quando não é um dos 5 papéis conhecidos.

**Verificação**: `tsc --noEmit` + `eslint` limpos, mais confirmação com dado real (não só
tipo) — criado um perfil de teste com nome real (`"Atendente Financeiro"`), conferido que a API
retorna exatamente `nome`/`keycloakRoleName` (os dois campos que a lógica de merge consome), e
rodada a função `corPerfilCustomizado` de verdade contra 3 nomes reais de perfis criados ao
longo desta sessão — todas as 3 caíram em cores diferentes e válidas. Mesmo bloqueio de UI do
PERFIL-06/07 (Chrome forçando HTTPS local) impediu o teste visual da tela; compensado com a
mesma estratégia já documentada — recomenda-se checagem manual antes do deploy.

---

### PERFIL-09 — `MedicoController` → `perm_medicos` (primeira aplicação real do catálogo num controller)
Todas as 28 anotações `@PreAuthorize` de `MedicoController.java` ganharam `or
hasRole('perm_medicos')` — **adição em bloco, sem exceção**, incluindo as 4 que hoje são
`hasRole('gestao')` sozinho (o tier mais restrito: `inativar`, `vinculos` GET/POST/DELETE).
Decisão deliberada, não just find-replace cego: o catálogo (ADR-004/PERFIL-01) já define
`perm_medicos` como **uma única permissão cobrindo o controller inteiro** (não há um `perm_*`
mais granular tipo "médicos avançado" para separar `inativar`/`vinculos` do resto) — então
qualquer perfil customizado que inclua `perm_medicos` deve ter paridade completa com o que
`operacao` já enxerga nessa tela **e** com as ações hoje exclusivas de `gestao`, já que não
existe outro jeito de conceder essas ações via perfil customizado senão por essa mesma
permissão. `ContaBancariaController.java` foi **deliberadamente não tocado** apesar de
mencionado na task original do Notion (ver correção no ADR-004) — ver seção específica abaixo.

### ⚠️ Achado: `ContaBancariaController` não é do domínio médico — é conta bancária da **empresa**
A task PERFIL-09 (e a linha original do catálogo em ADR-004) listava `ContaBancariaController`
como sub-recurso de `perm_medicos`, pelo nome sugerir "conta bancária de alguém no contexto de
médico". Conferindo o código antes de aplicar (`domain/ContaBancaria.java`): a entidade tem
`@ManyToOne Empresa empresa` — é a conta bancária da **empresa** (usada em repasses), roteada em
`/api/empresas/{empresaId}/contas`, `@PreAuthorize` de classe `hasRole('gestao')` sem nenhum
`medico` no papel. Os dados bancários **do médico** já são um sub-recurso diferente,
inteiramente dentro do próprio `MedicoController` (`/{id}/dados-bancarios*`, 4 endpoints, já
contados nos 28). Verifiquei também a task de `perm_empresas` (PERFIL-10) — ela também não
reivindica `ContaBancariaController` explicitamente. **Não modificado nesta task**; ADR-004
corrigido com uma nota apontando o achado, sinalizando pra quem for implementar PERFIL-10
decidir se inclui esse controller ali. Lição geral (reforça um padrão já visto em outras EPICs
deste projeto): **nunca confiar no nome de uma classe/controller pra decidir o domínio de uma
permissão — sempre checar o relacionamento JPA real da entidade** antes de aplicar `or
hasRole(...)`, mesmo quando o catálogo/task já "decidiu" isso de antemão.

### Teste real com token de verdade contendo SÓ `perm_medicos` (sem nenhum papel legado)
Criado um usuário de teste no Keycloak com **apenas** a role `perm_medicos` (nenhum dos 5
papéis legados) — token ROPC real, testado contra os 3 tiers de restrição do controller:
`GET /api/medicos` (antes: gestao/operacao/financeiro/contabil) → `200`; `GET
/fila-aprovacao` (antes: gestao/operacao) → `200`; `GET /{id}/vinculos` com UUID fake (antes:
**só** gestao) → `404` (passou da checagem de autorização, chegou na lógica de negócio — prova
que `perm_medicos` sozinho já destrava até a ação mais restrita do controller, confirmando a
decisão de aplicação em bloco). Regressão checada nos dois sentidos: o mesmo token de
`perm_medicos` contra `ContaBancariaController` (empresa) → continua `403` (confirma que a
permissão não vazou pra um domínio que não deveria); um token de `medico` (papel legado, nunca
teve acesso a `/fila-aprovacao`) → continua `403`; sem token → `401`. Usuário de teste removido
ao final. Testes automatizados: `212` no total, `5` falhas — todas em
`ConfiguracaoFiscalServiceTest`/`ConfiguracaoFiscalIntegrationTest`, o problema de clock-drift
**já documentado** (seção EPIC-14.1 deste arquivo) e não relacionado a esta mudança; todos os
testes de `MedicoController`/RBAC/segurança passaram limpos.

### PERFIL-10 — `EmpresaController` → `perm_empresas` (e o gap do `ContaBancariaController` fechado)
`EmpresaController.java` tem uma estrutura mista: `@PreAuthorize("hasRole('gestao')")` a nível
de **classe** cobre os 5 métodos CRUD que não têm anotação própria (`listar`/`buscarPorId`/
`criar`/`atualizar`/`deletar`) — no Spring Security, uma anotação de método **substitui**
inteiramente a de classe, nunca combina, então só o `@PreAuthorize` mais específico vale por
método. As outras 7 anotações são a nível de método (6× `hasAnyRole('gestao','operacao')` +
1× `hasRole('gestao')`, o endpoint `alertas-vencimento`). Total 8, batendo com a task — `or
hasRole('perm_empresas')` aplicado às 8 (incluindo a de classe, que precisa do próprio ajuste
pra afetar os 5 métodos sem anotação individual).

**Fechado o gap sinalizado em PERFIL-09**: `ContaBancariaController.java` (contas bancárias da
**empresa**, não do médico — achado documentado na task anterior) também ganhou `or
hasRole('perm_empresas')` nesta task, mesmo não estando no escopo literal dos "8
`@PreAuthorize`" da task do Notion — é o controller correto pra essa permissão, e deixar sem
fix seria repetir o mesmo buraco que a PERFIL-09 encontrou. ADR-004 atualizado (linha de
`perm_empresas` agora soma `EmpresaController` (8) + `ContaBancariaController` (1) = 9).

**Teste real com token contendo só `perm_empresas`**: `GET /api/empresas` (tier de classe,
`gestao`) → `200`; `GET /documentos/alertas-vencimento` (tier mais restrito, `gestao` sozinho)
→ `200`; `GET /{id}/documentos` (tier `gestao,operacao`) → `404` (passou da autorização); `GET
/api/empresas/{id}/contas` (`ContaBancariaController`, recém-corrigido) → `404` (idem — antes
desta task, teria sido `403`). Regressão checada com um **segundo** usuário de teste, portando
só `perm_medicos` (permissão de outro domínio, criada em PERFIL-09) → `403` em `/api/empresas`,
confirmando que as permissões não vazam entre domínios; papel `medico` legado → `403`; sem
token → `401`. Suite de testes: mesmos `212` testes, mesmas `5` falhas pré-existentes de
`ConfiguracaoFiscalServiceTest`/`IntegrationTest` (clock-drift, já documentado) — `10/10` em
`EmpresaServiceTest`, `8/8` em `ContaBancariaServiceTest`, `6/6` em `RbacIntegrationTest`/
`SecurityIntegrationTest`.

### PERFIL-11 — `ConfiguracaoFiscalController` → `perm_fiscal` (1/2) — `perm_fiscal` cruza dois serviços
`perm_fiscal` é a primeira permissão do catálogo que protege controllers em **dois serviços
diferentes** ao mesmo tempo — `onboarding` (`ConfiguracaoFiscalController`, esta task) e
`fiscal` (5 controllers, PERFIL-12/"2/2" — task separada), porque a tela "Fiscal" do menu
consome os dois back-ends juntos. `ConfiguracaoFiscalController` tem só 1 `@PreAuthorize` de
classe (`hasRole('gestao')`, cobre os 2 endpoints `GET`/`PUT`) — virou `hasRole('gestao') or
hasRole('perm_fiscal')`, mudança de uma linha só.

**Achado, não corrigido (fora do escopo aditivo)**: o item "Fiscal" do `Sidebar.tsx` libera o
menu pra `contabil`/`gestao`/`financeiro`, mas este controller específico do `onboarding`
sempre foi `gestao`-only — `operacao`/`financeiro`/`contabil` nunca tiveram acesso a
`GET/PUT /api/empresas/{id}/configuracao-fiscal`, mesmo sendo alcançável pela mesma tela.
Confirmado ao vivo: um token real de `operacao` continua `403` depois desta mudança (correto —
tarefa é estritamente aditiva, "revisar se o papel bate" não significa "alargar o papel legado
pra bater com o menu"). Pré-existente, não introduzido por esta task — sinalizado aqui caso
vire um bug real reportado no futuro.

**Teste real com token contendo só `perm_fiscal`**: `GET` com UUID de empresa inexistente →
`404` (passou da autorização); `PUT` com corpo inválido → `400` "aliquota: não deve ser nulo"
(passou da autorização, chegou na validação Bean Validation) — os dois provam que
`@PreAuthorize` deixou passar. Regressão: token com `perm_empresas` (domínio errado, criado na
PERFIL-10) → `403`; token de `operacao` (nunca teve acesso) → `403`; sem token → `401`. Suite
de testes: mesmas `5` falhas pré-existentes — desta vez até nos próprios testes deste
controller (`ConfiguracaoFiscalIntegrationTest`), confirmando de novo que é o bug de
clock-drift (competência mínima avança com o relógio real, não tem nada a ver com
`@PreAuthorize`) e não uma regressão desta mudança — `git diff` confirma que só a linha da
anotação mudou, nenhuma lógica de negócio tocada.

---

## PERFIL-12 — faturamento · TomadorController (48!) → perm_tomadores

### Maior controller do monorepo — 48 `@PreAuthorize` em 3 grupos exatos, sem exceção
`TomadorController` (CRUD do Tomador + 8 sub-recursos: alíquotas, CNAEs, empresas, grupos+setores,
médicos+setores, modalidades, ocorrências, turnos-padrão) é de longe o maior controller do
projeto — mais que o dobro do segundo maior (`MedicoController`, 28, PERFIL-09). Catalogados via
`grep -c` os 48 em exatamente 3 strings distintas, cada uma tratada com um único `Edit
replace_all`:
- **13× leitura ampla** — `hasAnyRole('operacao','gestao','financeiro','contabil','medico')`:
  todo GET de listagem/detalhe em qualquer sub-recurso (buscar, buscarPorId, listarCnaes,
  listarServicos, listarGrupos, listarSetoresDoGrupo, listarModalidades,
  listarServicosOperacionais, listarMedicos, listarSetoresDoMedico, listarEmpresas,
  listarOcorrencias, listarHorariosPadrao).
- **2× leitura restrita** — `hasAnyRole('operacao','gestao','financeiro','contabil')`:
  `consultarReceita` (GET receita por CNPJ) e `listarAliquotas` — únicos 2 GETs sem `medico`.
- **33× escrita** — `hasAnyRole('operacao','gestao')`: todo POST/PUT/DELETE, em qualquer
  sub-recurso, sem exceção — inclusive os 8 endpoints N:N de vínculo (grupos↔setores,
  médicos↔setores).

Verificado por grep antes e depois de cada edição: `@PreAuthorize` = 48, `perm_tomadores` = 48,
e os 3 grupos batendo exatamente 13/2/33 — zero anotação órfã, zero duplicidade.

### Teste real reconfirma a lição já documentada (`@Valid` roda antes de `@PreAuthorize`) — desta vez com um caso mais sutil
Os primeiros testes de POST/PUT com corpo vazio/inválido sempre voltavam `400`, inconclusivo
entre "bloqueado por autorização" e "autorizado, mas rejeitado pela validação" (mesmo padrão já
documentado na seção do Ledger EPIC-08.2 e reaplicado em toda esta epic). A correção metodológica
de sempre mandar um corpo `@Valid`-compatível revelou um caso novo, mais sutil: com token
`perm_tomadores` e um corpo Bean-Validation-válido mas com `tipo` inválido
(`"tipo":"PJ"` — não é um valor do enum `TipoTomador`), a resposta foi `400 "Tipo inválido. Use:
HOSPITAL, CLINICA, OPERADORA ou PACIENTE_PF"` — uma mensagem de **validação de negócio dentro do
service**, não do Bean Validation do controller. Isso já é prova suficiente de que passou por
`@PreAuthorize` (senão nunca chegaria no service) — mas para fechar com o mesmo rigor das tasks
anteriores, corrigido `tipo` para `"HOSPITAL"` e um CNPJ com dígito verificador válido
(`11222333000181`, o mesmo CNPJ de teste já usado em outras seções deste arquivo) → `201 Created`
limpo, tomador de teste removido em seguida via `DELETE` (`204`).

**Lição geral reforçada**: nem todo `400` numa tentativa de POST/PUT prova bloqueio de
autorização — pode ser Bean Validation (`@Valid`, roda antes do `@PreAuthorize`) **ou** validação
de negócio dentro do service (roda depois, então já é prova de que passou). Ao testar
autorização, sempre usar GET sem corpo quando possível (inequívoco), ou POST/PUT com um corpo
100% válido até a camada de negócio, nunca parar no primeiro `400` sem diagnosticar de qual
camada ele veio.

### Suite de testes do `faturamento` — módulo 100% limpo, sem nenhuma falha pré-existente
Diferente de `onboarding` (sempre 5 falhas pré-existentes por clock-drift, documentadas em várias
seções deste arquivo), `services/faturamento` roda **341/341 testes verdes** neste módulo,
confirmado após o merge (branch recriada limpa a partir do `main` atualizado, pós-PERFIL-11) —
nenhuma falha pré-existente para distinguir de regressão aqui; qualquer falha futura neste módulo
é, por padrão, uma regressão real.

### Isolamento cross-domain confirmado com endpoint sem corpo
Token com só `perm_tomadores` em `GET /api/producoes` (domínio diferente, controller nunca tocado
por esta epic) → `403` — inequívoco (GET sem corpo, nenhuma ambiguidade de camada de validação).
Confirma que uma `perm_*` nunca vaza acesso para o controller de outro domínio.

---

## PERFIL-13 — faturamento · ProducaoController → perm_producao

### 5 endpoints, 4 combinações de role distintas — sem nenhum tier a nível de classe
`ProducaoController` não tem `@PreAuthorize` de classe (diferente de `EmpresaController`/
`ConfiguracaoFiscalController`) — os 5 endpoints têm cada um sua própria anotação de método,
formando 4 combinações distintas de papel (2 delas compartilhadas por 2 endpoints cada):
- `hasAnyRole('operacao','gestao','financeiro','contabil')` (2×) — `listar`, `buscarPorId`.
- `hasAnyRole('operacao','gestao','medico')` (1×) — `criar` (o médico lança a própria produção
  direto, sem depender de operação — já documentado em EPIC-15.7).
- `hasAnyRole('operacao','gestao')` (1×) — `atualizarServico` (tier mais restrito).
- `hasAnyRole('operacao','gestao','financeiro','contabil','medico')` (1×) — `previewCalculo`.

`or hasRole('perm_producao')` aplicado às 5, verificado por grep antes/depois: `@PreAuthorize` = 5,
`perm_producao` = 5 — bate exatamente com a contagem do ADR-004.

### Teste real — 6 endpoints, incluindo `criar` (POST) com corpo Bean-Validation-inválido de propósito
Com token contendo **só** `perm_producao`: `GET /api/producoes` → `200`; `GET /{id-fake}` → `404`
"Produção não encontrada" (passou autorização, chegou no service); `PUT /{id}/servico` → `404`
idêntico; `POST /preview-calculo` com corpo `{}` → `400` Bean Validation (passou autorização,
rejeitado só pelos `@NotNull` do DTO); `POST /api/producoes` (criar) com corpo `{}` → `400` Bean
Validation, mesmo padrão. Nenhum dos 6 voltou `403` — todos passaram `@PreAuthorize`.

**Regressão dupla, testada com o usuário seed `medico@pinsaude.com.br` (papel legado `medico`)**:
`GET /api/producoes` → continua `403` (medico nunca teve acesso a esse tier); `PUT /{id}/servico`
→ continua `403` (tier `operacao,gestao` apenas); `POST /api/producoes` (criar) → continua passando
autorização (`400` Bean Validation, não `403` — médico sempre teve acesso a criar a própria
produção). Confirma que a mudança é estritamente aditiva nos dois sentidos: `perm_producao` não
amplia o que `medico` já podia fazer, e `medico` não perdeu nada que já tinha.

Cross-domain: token `perm_producao` em `GET /api/tomadores` (controller de outro domínio) → `403`.

Suite: **341/341 testes verdes** em `services/faturamento`, mesmo resultado limpo já confirmado
na PERFIL-12 — nenhuma falha pré-existente neste módulo.

---

## PERFIL-14 — faturamento · FrequenciaController → perm_frequencias

### 11 endpoints em exatamente 2 grupos — leitura ampla (3) vs escrita restrita (8)
`FrequenciaController` (CRUD de Frequência Médica + itens/documento) tem 11 `@PreAuthorize`, sem
nenhum a nível de classe, mas caem em só 2 strings distintas:
- **3× leitura** — `hasAnyRole('operacao','gestao','medico','financeiro','contabil')`: `listar`,
  `buscarPorId`, `getDocumentoUrl`.
- **8× escrita** — `hasAnyRole('operacao','gestao','medico')` (sem `financeiro`/`contabil`):
  `criar`, `atualizar`, `excluir`, `gerarPdf`, `receberDocumentoAssinado`, `adicionarItem`,
  `atualizarItem`, `removerItem`.

`or hasRole('perm_frequencias')` aplicado às 11 com 2 `Edit replace_all`, verificado por grep
antes/depois: `@PreAuthorize` = 11, `perm_frequencias` = 11 — bate com o ADR-004.

### Teste real — 11 endpoints únicos, incluindo o multipart (`receberDocumentoAssinado`)
Com token contendo **só** `perm_frequencias`: os 3 de leitura → `200`/`404` (nenhum `403`); os 8
de escrita → `400` Bean Validation ou `404` "Frequência não encontrada" (nenhum `403`) —
incluindo `POST /{id}/documento` (multipart, sem arquivo anexado) → `415 Unsupported Media Type`,
não `403`, provando que passou `@PreAuthorize` mesmo sem chegar no corpo da requisição
(`415` acontece na negociação de conteúdo, depois da security filter chain).

### Regressão em 2 camadas — cross-domain e a própria divisão leitura/escrita do controller
Confirmado com um usuário `financeiro` temporário (papel legado, só tier de leitura neste
controller): `GET /api/frequencias` → continua `200`; `DELETE /{id}` (tier de escrita, nunca
incluiu `financeiro`) → continua `403`. Prova que a permissão nova não colapsou a distinção
leitura/escrita que já existia — `perm_frequencias` sozinha dá acesso às duas, mas o papel legado
`financeiro` continua restrito exatamente como antes. Cross-domain: token `perm_frequencias` em
`GET /api/tomadores` e `GET /api/producoes` (2 domínios diferentes) → `403` nos dois.

Suite: **341/341 testes verdes** — mesmo módulo limpo já confirmado nas PERFIL-12/13.

---

## PERFIL-15 — faturamento · FechamentoController → perm_fechamentos

### 6 endpoints em exatamente 2 grupos — leitura (4) vs escrita (2)
`FechamentoController` (preview/executar Fechamento por Grupo + status manual por médico) tem 6
`@PreAuthorize`, sem nenhum a nível de classe, em 2 strings distintas:
- **4× leitura** — `hasAnyRole('operacao','gestao','financeiro','contabil')`: `preview`, `listar`,
  `buscarPorId`, `listarStatusMedicos`.
- **2× escrita** — `hasAnyRole('operacao','gestao')`: `executar` (gera as produções do fechamento,
  irreversível na prática) e `salvarStatusMedico`.

`or hasRole('perm_fechamentos')` aplicado às 6 com 2 `Edit replace_all`, verificado por grep
antes/depois: `@PreAuthorize` = 6, `perm_fechamentos` = 6 — bate com o ADR-004.

### Teste real — 6 endpoints, e uma reconfirmação ao vivo da armadilha `@Valid`-antes-`@PreAuthorize`
Com token contendo **só** `perm_fechamentos`: os 4 de leitura → `200`/`404` (nenhum `403`); os 2
de escrita → `400` Bean Validation (nenhum `403`) — todos passaram `@PreAuthorize`.

Ao testar a regressão do tier de escrita com um usuário `financeiro` temporário, o primeiro teste
(`POST /api/fechamentos` com corpo `{}`) voltou `400`, não `403` — inconclusivo por construção
(o `@Valid` do `FechamentoRequest` rejeita o corpo vazio antes do `@PreAuthorize` rodar, mesmo
padrão já documentado em várias seções deste arquivo e reaplicado nas PERFIL-11/12). Corrigido
enviando um corpo Bean-Validation-válido (`tomadorId` + `competencia` preenchidos, ambos com
UUID/competência fake) → **`403` limpo**, confirmando que `financeiro` de fato nunca teve acesso
ao tier de escrita, sem ambiguidade de camada.

### Cross-domain confirmado contra 3 domínios diferentes
Token `perm_fechamentos` em `GET /api/tomadores`, `GET /api/producoes` e `GET /api/frequencias`
(3 controllers de outras 3 permissões já aplicadas nesta epic) → `403` nos três.

Suite: **341/341 testes verdes** — mesmo módulo limpo já confirmado nas PERFIL-12/13/14.

---

## PERFIL-16 — faturamento · ConciliacaoController → perm_conciliacao + perm_caixa

### Primeiro controller do catálogo com 2 `perm_*` diferentes — só possível porque cada endpoint tem sua própria anotação de método
`ConciliacaoController` (Upload Extrato + Conciliação Assistida + Posição de Caixa) tinha, antes
desta task, **9 `@PreAuthorize` idênticos** (`hasAnyRole('operacao','gestao','financeiro','contabil')`,
um por método, nenhum de classe) — já decidido no ADR-004 que 8 vão para `perm_conciliacao` e 1
(`GET /posicao-caixa`) vai para `perm_caixa`, mas só era viável **se os endpoints já estivessem
fisicamente separados** (cada um com sua própria anotação de método, não uma única de classe
cobrindo todos). Confirmado ao ler o controller: são de fato 9 anotações de método distintas,
mesmo com o texto idêntico — a separação foi só uma questão de decidir qual `or hasRole(...)`
vai em qual delas, não uma refatoração estrutural.

**Aplicação:** editada primeiro a anotação de `getPosicaoCaixa` isoladamente (usando contexto
suficiente no `old_string` do Edit pra ficar única), depois um único `Edit replace_all` aplicou
`or hasRole('perm_conciliacao')` às 8 restantes (que já não batiam mais com a string exata de
`getPosicaoCaixa`, agora com `perm_caixa`). Verificado por grep: `@PreAuthorize` = 9,
`perm_conciliacao` = 8, `perm_caixa` = 1 — bate exatamente com o ADR-004.

### Teste real — a validação mais importante desta task é a separação DENTRO do mesmo controller
Além do padrão de sempre (positivo com cada `perm_*`, cross-domain contra outros controllers,
regressão com papel legado), o teste crítico aqui foi confirmar que as **duas permissões não
vazam uma para a outra dentro do próprio `ConciliacaoController`**:
- Token só `perm_conciliacao` em `GET /posicao-caixa` (endpoint de `perm_caixa`) → **`403`**.
- Token só `perm_caixa` em `GET /extratos` (endpoint de `perm_conciliacao`) → **`403`**.

Sem essa granularidade de método (nenhuma anotação de classe cobrindo o controller inteiro), a
separação em 2 permissões teria sido impossível — reforça o achado já documentado no ADR-004 de
que `@PreAuthorize` por método (o padrão predominante no projeto) permite recortes mais finos que
o controller inteiro sempre que a tela justificar.

Os 8 endpoints de `perm_conciliacao` (incluindo o multipart `POST /extratos/upload`, que voltou
`415` sem arquivo — mesmo padrão já visto na PERFIL-14) e o único de `perm_caixa` passaram
`@PreAuthorize` sem nenhum `403`. Cross-domain: `perm_conciliacao` em `GET /api/tomadores` e
`perm_caixa` em `GET /api/fechamentos` → `403` nos dois. Regressão: `operacao` (papel legado)
continua `200` nos dois grupos de endpoints, sem nenhuma mudança de comportamento.

Suite: **341/341 testes verdes** — mesmo módulo limpo já confirmado nas PERFIL-12/13/14/15.

---

## PERFIL-17 — fiscal · Parametros/MotorFiscal/RegraEquiparacao/Fiscal → perm_fiscal (2/2)

### Primeira vez que uma `perm_*` cruza serviços — mesma permissão em 2 codebases diferentes
`perm_fiscal` já tinha sido aplicada em `onboarding/ConfiguracaoFiscalController` na PERFIL-11
(1/2). Esta task fecha a permissão no lado `fiscal` (2/2): 8 `@PreAuthorize` em **5 controllers**
diferentes — `FiscalController` (2 endpoints via 1 anotação de classe), `FiscalParametrosController`
(3 endpoints via 1 anotação de classe), `MotorFiscalController` (1, de método),
`RegraEquiparacaoController` (4 endpoints via 1 anotação de classe) e `ParametroFiscalController`
(4, todas de método — o único dos 5 sem anotação de classe). Confirma que uma mesma `perm_*` do
catálogo pode proteger controllers em serviços Spring Boot totalmente diferentes, sem nenhum
acoplamento entre os deploys — cada serviço só precisa reconhecer a mesma string de role vinda
do JWT do Keycloak (compartilhado entre todos os serviços via realm único).

### 5 arquivos, 3 padrões de anotação — classe, método único, e método múltiplo no mesmo arquivo
- **3 controllers com anotação de classe** (`FiscalController`, `FiscalParametrosController`,
  `RegraEquiparacaoController`): todos `hasRole('contabil') or hasRole('gestao')` — 1 `Edit` por
  arquivo, já que só existe 1 ocorrência em cada.
- **`MotorFiscalController`**: 1 anotação de método, `hasAnyRole('contabil', 'gestao', 'financeiro',
  'operacao')` — única do catálogo com espaço depois da vírgula (`'contabil', 'gestao'`), diferente
  do padrão sem espaço (`'contabil','gestao'`) usado no resto do projeto; o `old_string` do `Edit`
  precisou respeitar essa formatação exata.
- **`ParametroFiscalController`**: 4 anotações de método em 2 strings distintas —
  `hasAnyRole('contabil','gestao','financeiro')` (1×, `listar`) e `hasAnyRole('contabil','gestao')`
  (3×, `criar`/`criarIbsCbs`/`homologar`) — 2 `Edit`, o segundo com `replace_all`.

`or hasRole('perm_fiscal')` aplicado às 8, verificado por grep antes/depois (somando os 5
arquivos): `@PreAuthorize` = 8, `perm_fiscal` = 8 — bate com o ADR-004.

### Teste real — primeiro teste desta epic contra o serviço `fiscal`, exigiu `cnpj_id` no usuário de teste
Diferente do `faturamento` (onde `medico_tomadores`/`producoes` não checam tenant no `@PreAuthorize`
em si), quase todo endpoint do `fiscal` resolve `SecurityUtils.currentCnpjTenant()` do JWT **depois**
de passar pela autorização — sem `cnpj_id` no usuário de teste, `FiscalParametrosController.listar()`
retornaria `[]` silenciosamente em vez de dado real (mascarando se a autorização de fato passou).
Usuário de teste criado com `attributes: {"cnpj_id": ["11.222.333/0001-81"]}` (mesmo CNPJ dos
usuários seed) — `GET /api/fiscal/parametros` retornou as 5 alíquotas reais do tenant, prova mais
forte de que passou por `@PreAuthorize` do que um `404`/`400` genérico.

Todos os 8 endpoints únicos testados com token **só** `perm_fiscal` — nenhum `403`. Dois achados
incidentais (não corrigidos, fora do escopo aditivo): `GET /regras-equiparacao/{id-fake}` e
`PUT /parametros-fiscais/{id-fake}/homologar` retornam **`500`** (não `404`) quando o recurso não
existe — exceções de negócio (`"Regra não encontrada"`/`"Parâmetro não encontrado"`) não são
mapeadas para `ResponseStatusException` nesses dois métodos, diferente do padrão já usado em
outros services do projeto. Sinalizado aqui para quem for mexer nesses controllers no futuro —
não impede a validação de autorização (um `500` ainda prova que passou de `@PreAuthorize`).

### Regressão em 2 direções com o mesmo usuário `financeiro` — tier bloqueado e tier liberado
`financeiro` tem acesso a `ParametroFiscalController.listar` (`contabil,gestao,financeiro`) mas
**nunca** teve acesso a `RegraEquiparacaoController` (`contabil,gestao` apenas, nem no `GET`).
Confirmado com o mesmo token `financeiro` temporário: `GET /api/parametros-fiscais` → continua
`200`; `GET /api/fiscal/regras-equiparacao` e `POST` (corpo Bean-Validation-válido) → continuam
`403` nos dois. Cross-domain: token `perm_fiscal` em `GET /api/nfse` (`perm_notas`, mesmo serviço
`fiscal`, controller diferente) → `403`.

Suite: **88/88 testes verdes** em `services/fiscal` — primeira vez que este módulo é testado
nesta epic; sem nenhuma falha pré-existente.

---

## PERFIL-18 — fiscal · NfseController (10) → perm_notas

### Controller mais heterogêneo do catálogo até agora — 10 endpoints em 6 combinações de role distintas
`NfseController` (emissão, cancelamento, rejeição, aprovação, reprocessamento e consulta de NFS-e)
tem 10 `@PreAuthorize` de método, todos textualmente diferentes uns dos outros mesmo quando
semanticamente parecidos — `hasAnyRole('contabil', 'gestao', 'operacao', 'financeiro')` (2×,
`emitir`/`listar`) é uma string diferente de `hasAnyRole('gestao', 'contabil', 'operacao',
'financeiro')` (1×, `listarExcecoes`) só pela **ordem dos parâmetros**, mesmo cobrindo exatamente
os mesmos 4 papéis. Grupos exatos:
- `contabil,gestao,operacao,financeiro` (2×) — `emitir`, `listar`.
- `contabil,gestao,operacao,financeiro,medico` (3×) — `getStatus`, `downloadXml`, `downloadPdf`
  (únicos endpoints que liberam `medico`, para o médico acompanhar/baixar a própria nota).
- `gestao,contabil` (2×) — `aprovar`, `rejeitar` (ações mais sensíveis, tier mais restrito).
- `gestao,contabil,operacao,financeiro` (1×) — `listarExcecoes`.
- `gestao,contabil,financeiro` (1×) — `cancelar`.
- `gestao,contabil,operacao` (1×) — `reprocessar`.

`or hasRole('perm_notas')` aplicado às 10 com 6 `Edit` (2 delas com `replace_all` cobrindo os
grupos repetidos), verificado por grep: `@PreAuthorize` = 10, `perm_notas` = 10 — bate com o
ADR-004. Ao editar, cuidado extra necessário para não deixar um `old_string` de um grupo casar
acidentalmente com outro por conter o outro como substring (ex.: o grupo de 4 papéis é prefixo
textual do grupo de 5 com `medico` adicionado) — resolvido incluindo sempre a anotação completa
(`@PreAuthorize("...")`) no `old_string`, nunca só um fragmento do meio da string de roles.

### Teste real — 10 endpoints únicos, mais uma trilha de regressão em 3 tiers diferentes do mesmo papel
Todos os 10 endpoints testados com token **só** `perm_notas` — nenhum `403` (mistura de `200`,
`404` "Nota não encontrada" e `400` Bean Validation, todos provando que passou `@PreAuthorize`).

Regressão testada com um único usuário `financeiro` temporário contra **3 tiers diferentes** do
mesmo controller, provando que a granularidade fina não foi achatada pela nova permissão:
- `GET /api/nfse` (tier que sempre incluiu `financeiro`) → continua `200`.
- `POST /{id}/aprovar` (tier `gestao,contabil` — `financeiro` nunca teve acesso) → continua `403`.
- `PUT /{id}/cancelar` (tier `gestao,contabil,financeiro` — inclui `financeiro`) → continua
  passando autorização (`404`, não `403`).

Cross-domain: token `perm_notas` em `GET /api/fiscal/regras-equiparacao` (`perm_fiscal`, mesmo
serviço `fiscal`) e `GET /api/nfse/lote` (`perm_notas_lote`, rota real do `NfseBatchController`
— `/api/nfse-lotes` não existe, a rota correta é `/api/nfse/lote`, achado durante o teste) → `403`
nos dois.

Suite: **88/88 testes verdes** — mesmo módulo limpo já confirmado na PERFIL-17.

---

## PERFIL-19 — fiscal · NfseBatchController → perm_notas_lote

### Menor controller desta epic até agora — 4 endpoints, 2 grupos, sem nenhum achado incidental
`NfseBatchController` (`/api/nfse/lote` — disparo manual + acompanhamento de emissão de NFS-e em
massa, EPIC-05.7) tem 4 `@PreAuthorize` de método, em 2 grupos:
- `hasAnyRole('gestao','contabil','operacao')` (1×) — `emitirLote` (POST, dispara o lote).
- `hasAnyRole('gestao','contabil','operacao','financeiro')` (3×) — `getProgresso`, `listarLotes`,
  `listarErros` (leitura).

`or hasRole('perm_notas_lote')` aplicado às 4 com 2 `Edit` (o segundo com `replace_all`),
verificado por grep: `@PreAuthorize` = 4, `perm_notas_lote` = 4 — bate com o ADR-004.

### Teste real — 4 endpoints, cross-domain contra as 2 permissões irmãs do mesmo serviço fiscal
Todos os 4 endpoints testados com token **só** `perm_notas_lote` — nenhum `403` (`200` em
`listarLotes`, `404` "Lote não encontrado" em `getProgresso`/`listarErros`, `400` Bean Validation
em `emitirLote`). Regressão confirmada com um `financeiro` temporário: `GET /api/nfse/lote`
(tier read, sempre teve acesso) → continua `200`; `POST /emitir` (tier write,
`gestao,contabil,operacao` — `financeiro` nunca teve acesso) com corpo Bean-Validation-válido →
continua `403` direto, sem a ambiguidade `@Valid`-antes-`@PreAuthorize` de outras tasks (o corpo
já veio válido de propósito). Cross-domain: token `perm_notas_lote` em `GET /api/nfse`
(`perm_notas`) e `GET /api/fiscal/regras-equiparacao` (`perm_fiscal`) → `403` nos dois — as 3
permissões do serviço `fiscal` aplicadas até agora nesta epic (`perm_fiscal`, `perm_notas`,
`perm_notas_lote`) continuam mutuamente isoladas.

Suite: **88/88 testes verdes** — mesmo módulo limpo já confirmado nas PERFIL-17/18.

---

## PERFIL-20 — ledger · LedgerController (10) → perm_ledger

### Primeiro carve-out explícito do catálogo — 9 de 10 anotações, uma deliberadamente fora
`LedgerController` (extrato/saldo/ajuste manual com dupla aprovação, `services/ledger`) tem 10
`@PreAuthorize`, mas a própria task no Notion pediu **atenção especial**: o endpoint de criação de
lançamento (`POST /lancamentos`, `criar()`) usa `hasRole('service')` sozinho — é chamado só por
service accounts internas (`ROLE_service`, já documentado em EPIC-08.2), nunca por um usuário
humano de nenhum papel legado. Adicionar `or hasRole('perm_ledger')` ali abriria um caminho para
qualquer perfil customizado criar lançamentos contábeis brutos diretamente, contornando toda a
lógica de negócio que hoje só os eventos RabbitMQ (`ledger.nota.emitida`, etc., EPIC-08.3) e o
fluxo de ajuste com dupla aprovação (EPIC-08.4) exercitam — um problema de segurança real, não só
uma inconsistência de escopo. **Esse endpoint foi deliberadamente deixado intocado.**

Os outros 9 (leitura de lançamentos/saldo/extrato/contas + o fluxo completo de ajuste manual)
compartilham a mesma string `hasAnyRole('financeiro','gestao','contabil')` — um único `Edit
replace_all` aplicou `or hasRole('perm_ledger')` a todos eles de uma vez, sem tocar na anotação
de `criar` (string diferente, `hasRole('service')`, nunca casada pelo `replace_all`). Verificado
por grep: `@PreAuthorize` = 10 (inalterado), `perm_ledger` = 9 — a contagem de 10 no título da
task/ADR-004 refere-se ao total de anotações no controller, não ao total que recebe a permissão.

### Teste real — o teste mais importante desta task é confirmar que `perm_ledger` NÃO destrava `criar`
Todos os 9 endpoints tocados passaram `@PreAuthorize` com token **só** `perm_ledger` (mistura de
`200`/`404`, nenhum `403`). O teste crítico: `POST /lancamentos` com token `perm_ledger` e um
corpo Bean-Validation-completo (`cnpjIdTenant`, `competencia`, `tipoOrigem`, `descricao`,
`correlationId`, `partidas` balanceadas) → **`403` confirmado** — a primeira tentativa com corpo
vazio tinha voltado `400` (mesma ambiguidade `@Valid`-antes-`@PreAuthorize` já documentada em
várias tasks desta epic), corrigida montando o corpo completo do `CriarLancamentoRequest`
(incluindo a lista `partidas: List<PartidaRequest>` aninhada com `@Valid`).

Regressão dupla com o usuário seed `gestao@pinsaude.com.br` (papel legado, sempre teve acesso ao
tier de leitura): `GET /api/ledger/lancamentos` → continua `200`; `POST /lancamentos` com o mesmo
corpo completo → continua `403` — confirma que nem `gestao` (que tem acesso a praticamente tudo
no resto do sistema) nunca teve `ROLE_service`, então o carve-out não é uma regressão nova, é o
comportamento que já existia antes desta task.

Cross-domain: token `perm_ledger` em `GET /api/producoes` (`services/faturamento`, microsserviço
Spring Boot **completamente diferente**, não só controller diferente) → `403` — primeira vez
nesta epic que o teste de cross-domain atravessa dois processos JVM/serviços distintos em vez de
dois controllers do mesmo serviço, reforçando que o isolamento funciona no nível do JWT/role
sozinho, sem depender de nenhum estado compartilhado entre os serviços.

Suite: **36/36 testes verdes** em `services/ledger` — primeira vez que este módulo é testado
nesta epic, sem nenhuma falha pré-existente.

---

## Incidente: 5 PRs "merged" no GitHub nunca chegaram na `main` (PERFIL-04 a 08)

### Sintoma: código de uma feature "concluída" simplesmente não existe na branch atual
Ao iniciar a PERFIL-21, uma investigação de rotina (checar se o frontend já tinha algum
`perm_usuarios`/`perm_gestao` referenciado, antes de decidir se valia a pena aplicar) revelou que
**nenhum** arquivo do frontend tinha qualquer referência a `perm_*` — nem `menuCatalog.ts`
existia. No backend, `services/gestao/src/main/java/.../controller/PerfilController.java` e
`PerfilService.java` também não existiam no source tree, **apesar de `target/classes/` ainda ter
os `.class` compilados** de uma sessão anterior (`git status` limpo, então não eram arquivos
deletados sem commit — simplesmente nunca tinham chegado ali).

### Causa raiz: PR aberto contra o branch anterior da sequência, não contra `main`
As PRs #207 a #211 (PERFIL-04 "CRUD de perfis customizados" até PERFIL-08 "UsersPage
reconhecendo perfis") **todas mostravam "Merged" no GitHub** — mas `gh pr view <n> --json
baseRefName` revelou que cada uma tinha sido aberta com `base` apontando para a branch da task
**anterior** (`feature/perfil-03-flyway-gestao`, depois `feature/perfil-04-perfil-crud`, etc.),
não para `main`. PERFIL-03 (`PR #206`) tinha sido corretamente aberta e mesclada contra `main` —
mas a PR seguinte (#207) foi criada a partir da branch local `feature/perfil-03-flyway-gestao`
**sem antes atualizá-la/recriá-la a partir da `main` pós-merge**, então o `gh pr create` (ou a
criação manual) herdou a branch de origem errada como base. Isso empilhou 5 PRs em cadeia
(`207→base 03`, `208→base 04`, `209→base 05`, `210→base 06`, `211→base 07`) — cada merge
individual é tecnicamente válido (head mesclado no seu base), mas a cadeia inteira nunca reencontra
`main`, formando um "beco sem saída" que o GitHub mostra como 5 PRs verdes sem nenhum aviso.

### Por que passou despercebido por 12 tasks (PERFIL-09 a 20)
Nenhuma das tasks seguintes desta epic tocou os arquivos afetados (`services/gestao/.../Perfil*`,
`apps/web/.../menuCatalog.ts`, `PerfisTab.tsx`, etc.) — todas mexiam em controllers de outros
serviços (`onboarding`, `faturamento`, `fiscal`, `ledger`). O padrão de verificação já estabelecido
nesta epic (`git branch --show-current` + `gh pr view <PR anterior> --json state,mergedAt` antes de
cada nova branch) só confirma que **a PR imediatamente anterior da própria sequência** foi
mesclada — nunca checou se a cadeia inteira, remontando até PERFIL-01/02/03, de fato converge em
`main`. Esse é exatamente o tipo de checagem que faltou.

### Correção aplicada
`git merge-tree` confirmou só **1 arquivo em conflito** (`CLAUDE.md`, aditivo dos dois lados — as
seções PERFIL-04..08 de um lado, PERFIL-09..20 do outro) e **zero conflitos em código** (19 outros
arquivos, incluindo os 8 novos). Resolvido reordenando cronologicamente (PERFIL-04..08 antes de
PERFIL-09..20, consistente com a convenção de todo o resto do arquivo) via extração/remontagem com
`sed` (arquivo grande demais para um `Edit` único). Validado com `mvn compile`+`test` em
`services/gestao` (34/34 verdes) e `tsc --noEmit` no frontend (limpo) **antes** de fechar o merge
commit — confirma que o código recuperado é são, não só que o merge foi mecanicamente limpo.

### Lição para toda sessão futura desta epic (ou qualquer epic com PRs em sequência)
**Nunca abrir uma PR nova a partir de uma branch local de uma task anterior sem primeiro
confirmar/recriar essa branch a partir da `main` pós-merge.** O padrão seguro já usado
consistentemente a partir da PERFIL-09 (stash → `checkout main` → `pull` → `checkout -b
<nova-branch>` → stash pop) é a proteção correta — mas só protege a partir do momento em que é
aplicado; não corrige retroativamente uma cadeia que já começou torta. Ao retomar QUALQUER epic
sequencial após um hiato longo (troca de sessão, reset de contexto), vale conferir não só a PR
mais recente, mas se a **base** dela era de fato `main` (`gh pr view <n> --json baseRefName`) —
um `state: MERGED` sozinho não garante que o conteúdo chegou onde deveria.

---

## PERFIL-21 — gestao · GestaoController + UsuarioController → perm_gestao / perm_usuarios

Última task de aplicação do catálogo `perm_*` (ADR-004) — fecha o épico de Perfis de Acesso
Customizados. Os dois controllers do serviço `gestao` têm exatamente **1 `@PreAuthorize` de
classe cada** (`hasRole('gestao')`), sem nenhuma anotação de método — a mudança mais simples de
toda a epic, uma linha por arquivo.

### Decisão de design: `perm_usuarios` foi wireado, não deixado de fora
O texto original da task no Notion deixava em aberto se valia a pena criar `perm_usuarios` para
`UsuarioController`, já que só `gestao` pode gerir perfis/usuários por definição do próprio
produto. **A resposta já estava decidida no frontend, recuperado pelo merge do PR #225**:
`apps/web/src/config/menuCatalog.ts` já lista `perm_gestao` (linha do item `/gestao`) e
`perm_usuarios` (linha do item `/usuarios`) como entradas normais de `navItems`, com `area:
'Gestão'` — ambos já aparecem como checkboxes selecionáveis no formulário de perfil customizado
(`PerfilFormModal`, via `permCatalog`) desde a PERFIL-07. Deixar `UsuarioController` sem o `or
hasRole('perm_usuarios')` teria sido um bug real e silencioso: um operador monta um perfil
customizado, marca a permissão "Usuários" na tela, salva — e o back-end continua recusando
com 403, porque o checkbox nunca tinha efeito nenhum. Mesmo raciocínio já usado nas decisões de
PERFIL-16 (`perm_caixa`) e PERFIL-20 (carve-out de `perm_ledger`): **o catálogo do frontend é a
fonte da verdade sobre quais permissões devem existir de verdade no backend**, não uma leitura
isolada do texto da task.

### Armadilha ao criar usuário de teste no Keycloak: `invalid_grant: Account is not fully set up` sem nenhum `requiredAction` pendente
Diferente do padrão já documentado (CONFIGURE_TOTP pendente), desta vez o usuário de teste tinha
`requiredActions: []`, `emailVerified: true`, `enabled: true` — e mesmo assim o ROPC falhava com
essa mesma mensagem genérica. Causa: o realm tem User Profile habilitado (Keycloak 24) e o
usuário não tinha `email`/`firstName`/`lastName` preenchidos (só `username` + senha, criado via
`POST /users` mínimo) — **um perfil de usuário incompleto também dispara essa mensagem**, não só
required actions pendentes. Corrigido com um `PUT` de update incluindo `email`/`firstName`/
`lastName`/`emailVerified` no mesmo usuário — login funcionou de primeira depois disso. Vale
registrar como uma segunda causa possível para essa mensagem, além da já documentada de MFA.

### Teste real via 9 combinações — token com só `perm_gestao`, token com só `perm_usuarios`
Dois usuários de teste no Keycloak, cada um só com a `perm_*` sob teste (nenhum papel legado).
Serviço `gestao` subido localmente (porta 8086, Postgres real via docker `pinsaude-postgres`,
schema `gestao`, RabbitMQ real — sem nenhum profile/mocking, igual às tasks anteriores desta
epic). Resultado: `perm_gestao` → `GET /api/gestao` 200, `GET /api/usuarios` 403 (cross-domain);
`perm_usuarios` → `GET /api/usuarios` 200, `GET /api/gestao` 403 (cross-domain); `perm_gestao` →
`POST /api/usuarios` com corpo válido → 403 (prova que é bloqueio de autorização, não Bean
Validation — mesma disciplina metodológica já documentada em PERFIL-12); papel legado `medico`
(nunca teve acesso a nenhum dos dois) → 403 nos dois; sem token → 401 nos dois. Usuários de teste
e o processo do serviço removidos ao final — suite automatizada: 34/34 verdes em
`services/gestao` (sem nenhuma falha pré-existente conhecida nesse módulo).

---

## PERFIL-22 — Testes de Regressão do catálogo perm_* em Todos os Serviços

Última task de aplicação/validação do catálogo `perm_*` (ADR-004) — cobre automaticamente, via
`@WebMvcTest`/`@SpringBootTest` + MockMvc, as 39 combinações distintas de `@PreAuthorize` tocadas
nas PERFIL-09 a 21 (18 controllers, 5 serviços). Cada grupo ganhou 3 asserções mínimas: papel
legado continua autorizando (`@ParameterizedTest` sobre os papéis do grupo), `perm_*` sozinho
também autoriza, e um papel/perm sem acesso continua barrado com 403.

### ⚠️ Nunca `Write` um arquivo de teste sem `Read` primeiro — mesmo achando que é novo
Ao começar esta task, tentei criar `EmpresaControllerTest.java` (onboarding) via `Write` direto,
sem checar antes se já existia — **ele já existia**, com uma suíte completa de testes de CRUD
(não só RBAC) escrita numa task anterior (PERFIL-10). O `Write` sobrescreveu tudo silenciosamente
(a ferramenta não avisa "arquivo já existia" de forma destacada — só a mensagem de retorno muda de
"created" para "updated", fácil de não notar). Percebido a tempo checando `git status --short`
logo em seguida (`M`, não `??`) — revertido com `git checkout -- <arquivo>` antes de qualquer
commit. **Lição prática, sem exceção**: antes de `Write` em qualquer arquivo de teste (ou
qualquer arquivo, de fato) que possa já existir — mesmo com alta confiança de que é novo —
rodar `find`/`git status`/`ls` no caminho exato primeiro, ou usar `Read` (que falha de forma
clara se o arquivo não existir) em vez de assumir. Quando o arquivo já existe, sempre `Edit`
(append/insert), nunca `Write` por cima.

### Padrão de teste — dois estilos coexistem no projeto, ambos válidos
`@WebMvcTest(Controller.class) + @Import(SecurityConfig.class) + @MockBean` (fatia web, sem
Spring Data/DB, ~0.5-1s de boot) é o padrão mais rápido e foi usado para todo controller **sem**
teste prévio. `@SpringBootTest + @AutoConfigureMockMvc + @MockBean` (contexto completo, ~3-15s de
boot, mas ainda sem tocar banco real — `spring.flyway.enabled=false` + H2 `ddl-auto=none`) é o
padrão já estabelecido em `UsuarioControllerTest`/`EmpresaControllerTest`/etc. (onboarding/gestao)
— usado ao **estender** um arquivo pré-existente, para não misturar dois estilos no mesmo arquivo.
Os dois funcionam porque `jwt()` do `SecurityMockMvcRequestPostProcessors` injeta a
`Authentication` direto no `SecurityContext`, sem nunca decodificar um JWT de verdade — não
precisa de `jwk-set-uri`/Keycloak real em nenhum dos dois estilos.

### `@WebMvcTest(controllers = {A.class, B.class, ...})` cobre vários controllers numa só classe
Usado para os 5 controllers que compartilham `perm_fiscal` (`FiscalController`,
`FiscalParametrosController`, `MotorFiscalController`, `RegraEquiparacaoController`,
`ParametroFiscalController`) — uma única `PermFiscalControllersTest` com `@MockBean` para os 4
services envolvidos, em vez de 5 arquivos quase idênticos. Só vale a pena quando os controllers
de fato compartilham a mesma permissão/proposta — para os demais serviços (onde cada controller
tem `perm_*` própria), 1 arquivo por controller continua mais claro.

### `FiscalParametrosController`/`RegraEquiparacaoController` sem `cnpj_id` no JWT de teste
Sem `.jwt(j -> j.claim("cnpj_id", "..."))` no builder do `jwt()`, `SecurityUtils.currentCnpjTenant()`
retorna `null` — `FiscalParametrosController.listar()` já trata isso retornando `[]` sem tocar o
service (comportamento de produção pra `gestao` cross-tenant, documentado em EPIC-05.3); mas
`RegraEquiparacaoController.listar()` chama `requireCnpj()`, que lança 400 sem o claim — ainda
assim prova que passou `@PreAuthorize` (não é ambiguidade tipo `@Valid`, é uma exceção de negócio
que só roda depois da autorização), mas pra manter o teste limpo (200, não 400) o claim foi
incluído nos testes desse controller e do `MotorFiscalController` (que também exige o claim).

### `LedgerControllerTest` — testa também que `perm_ledger` NUNCA destrava o carve-out
Além do padrão de 3 asserções por grupo, este arquivo tem 2 testes negativos extras confirmando
que o carve-out deliberado da PERFIL-20 continua de pé: nem `perm_ledger` nem `gestao` (o papel
legado com mais acesso no resto do sistema) conseguem `POST /api/ledger/lancamentos`, que
permanece exclusivo de `hasRole('service')` (service accounts internas). Sem esse teste, uma
futura edição descuidada do `@PreAuthorize` desse endpoint (ex.: um `replace_all` mal escopado)
passaria despercebida até virar um incidente de segurança em produção.

### Resultado final — 5 serviços, zero regressão
| Serviço | Testes novos | Total do módulo | Resultado |
|---|---|---|---|
| onboarding | 38 (`MedicoControllerTest` novo + 3 arquivos estendidos) | 250 | 245 verdes, 5 falhas pré-existentes (clock-drift, ver EPIC-14.1) |
| faturamento | 66 (3 arquivos novos + 2 estendidos) | 407 | 407/407 |
| fiscal | 73 (3 arquivos novos) | 161 | 161/161 |
| ledger | 9 (1 arquivo novo) | 45 | 45/45 |
| gestao | 7 (1 arquivo novo + 1 estendido) | 41 | 41/41 |

As 5 falhas do onboarding são o mesmo bug de clock-drift já documentado (competência mínima
calculada a partir de `LocalDate.now()`, testes usam competência fixa que envelhece) — confirmado
que nenhum teste novo desta task está na lista de falhas, e que o mesmo padrão de 5 falhas já
existia antes desta task (`git stash`/execução isolada não foi necessária — a lista de nomes de
teste que falha é idêntica à já documentada, não uma falha nova por posição/contagem).

---

## Conciliação feita por gestão — extrato sem tenant

O `TenantFilter` do faturamento força tenant `""` para `gestao` (cross-tenant), mesmo quando o
token tem `cnpj_id`. Antes desta correção, um extrato importado por gestão nascia com
`cnpj_id_tenant = ''`, e tanto o matching automático quanto as sugestões e a busca manual
descartavam esse extrato em silêncio (lista vazia, sem erro, `tenant=` vazio no log do
`MatchingAutomaticoJob`). Gestão é justamente quem mais concilia.

- **Upload**: `POST /api/conciliacao/extratos/upload` aceita `empresa_cnpj` (opcional). Só vale
  quando o token não tem tenant; nesse caso é obrigatório (400 "Informe a empresa dona da conta do
  extrato"). Quem tem tenant no token continua usando o próprio, e o parâmetro é ignorado. A tela de
  Upload mostra o select "Empresa da conta" para gestão (ou para quem não tem `cnpj_id`).
- **Extratos órfãos já importados** (tenant vazio): sugestões e matching procuram candidatas em
  todos os tenants (`ProducaoRepository.findCandidatasParaMatchTodosTenants`). A busca manual
  (`listarCandidatas`) faz o mesmo para gestão. Ao conciliar manualmente um lançamento de extrato
  órfão, o extrato adota o tenant da produção.
- Perfil customizado sem `cnpj_id` e sem `perm_empresas` não consegue listar empresas, então não
  consegue importar extrato: precisa de `cnpj_id` no usuário.

---

## Posição de Caixa — só o que já foi conciliado (redesign)

`GET /api/conciliacao/posicao-caixa?mes=AAAA-MM&q=&page=0&size=10` passou a considerar apenas
créditos de extrato **conciliados** (`lancamentos_extrato.status_conciliacao='CONCILIADO'`, tipo
CREDITO, ligados via `conciliacoes.nota_id` = id da produção). Um CTE (`RECEBIMENTOS_CTE` em
`PosicaoCaixaService`) monta um recebimento por produção. A parte dos médicos é calculada por
participação: `bruto − ROUND(bruto × taxa_pin_pct)`. Produção legada sem participações usa 15%.
- Resumo: `recebido` (o que entrou no banco), `parteMedicos`, `resultadoPin = recebido − parteMedicos`,
  `retencoes = max(valorNotas − recebido, 0)` e `repassado = 0` (EPIC-09 pendente).
- `mes` filtra pela data do depósito (sem `mes` = todos os períodos), `q` busca pelo nome do
  tomador (ILIKE). Paginação: `size` vai de 1 a 100.
- O histórico mensal mostra sempre os últimos 6 meses, completando com zero os meses sem depósito.
- `aReceber`/`notasAguardandoPagamento` (produções EMITIDA ainda não conciliadas) sobram só como
  um aviso na tela.
- Com `mes` inválido, o endpoint devolve 400.

---

## Convenções de Commit e Branch

- **Branch:** `feature/pinsaude-<numero>`
- **Commit:** `#PINSAUDE-<NUMERO> - <descrição em português>`

---

## WhatsApp pela Evolution API (WPP-01)

Envio de WhatsApp não oficial (Evolution API v2.3.8 sobre Baileys), no serviço **Onboarding**,
pacote `whatsapp`. Runbook: `tools/deploy/whatsapp-runbook.md`.

- **Função única de envio:** `EvolutionApiClient.enviarWhatsApp(telefone, texto)`. Sempre manda a
  arte `resources/whatsapp/banner-pinsaude.png` (logo) com o texto como legenda (`/message/sendMedia`).
  Trocar para a Cloud API oficial = mudar só o corpo dessa função.
- **Ponto único para o médico:** `WhatsappService.enviar(medicoId, WhatsappModelo, extras, usuario)`:
  exige opt-in (`onboarding.whatsapp_optin`, aceito=true), celular válido (`Telefone.normalizar` →
  `55DDNNNNNNNNN`), checa `connectionState` antes, passa pelo `WhatsappRitmo` (um envio por vez,
  3–8 s aleatórios entre envios, teto por minuto → 429) e grava cada tentativa em
  `onboarding.whatsapp_envios` (ENVIADO | FALHA | DESCONECTADO). Não é `@Transactional` de propósito:
  o log fica mesmo quando o envio falha. Novos avisos (nota emitida, repasse) = nova constante em
  `WhatsappModelo` + chamada a esse método. Nunca dado de paciente no texto.
- **Rotas:** `/api/medicos/{id}/whatsapp` (GET painel, PUT `/optin`, POST `/enviar`) para
  gestao/operacao/perm_medicos; `/api/onboarding/whatsapp/*` (status, conectar → QR base64,
  desconectar, config, config/email-teste) **só gestão**; webhook público
  `/api/onboarding/webhooks/whatsapp` validado pelo header `x-pinsaude-webhook-token`.
- **Configuração global** em `onboarding.whatsapp_config` (registro único id=1, sem RLS): número
  oficial (conferência contra o `ownerJid` pareado; compara ignorando o 9º dígito) e e-mails de alerta.
- **Alerta de queda por e-mail** (template `email/whatsapp-alerta.html`, tipo `WHATSAPP_ALERTA`):
  webhook `CONNECTION_UPDATE` (só quando uma conexão aberta cai; no máximo 1 por hora; QR expirado e "connecting" não alertam) + `@Scheduled` às 8h
  São Paulo (no máximo 1 por dia; também avisa número divergente). Desconectar pela tela não alerta no dia.
- **Ligar/desligar:** `whatsapp.enabled` + `whatsapp.api-key` (`WHATSAPP_ENABLED`,
  `WHATSAPP_EVOLUTION_API_KEY`). Sem os dois, rotas respondem 503 e as telas mostram "não configurado".
- **Infra:** Evolution só em `127.0.0.1:8095`, com Postgres próprio; em prod fora do
  `network_mode: host` (`tools/deploy/docker-compose.whatsapp.yml`); local com
  `docker compose --profile whatsapp up -d`. Evolution não guarda mensagens/contatos/chats
  (`DATABASE_SAVE_DATA_*=false`).
- **Imagem própria da Evolution** (`tools/deploy/evolution`): 2.3.8 + correção do Baileys PR #3020. Sem ela o
  QR aparece mas o celular diz que expirou (`companion_reg_refresh` ignorado). A 2.4.0 já corrige, mas exige licença.
  O QR muda a cada ~45 s e após a leitura: a tela busca o atual a cada 3 s enquanto o estado é `connecting`.
- **Front:** tela `/whatsapp` (menu Gestão, `somentePapeis: true` no `menuCatalog` = invisível para
  perfis customizados) e aba WhatsApp no `MedicoPerfilPage` (`WhatsappMedicoSection`, prévia com
  `WhatsappPreview` e `/public/whatsapp-banner.png`).
