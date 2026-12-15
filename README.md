# Snippet Searcher — permissions service

Servicio de permisos de Snippet Searcher: es dueño de **quién puede leer cada snippet**. Sabe quién
es el dueño de cada snippet (se entera por `snippet-saved` y `snippet-deleted` de `snippets.out`),
guarda con quién se compartió cada uno y busca usuarios en Auth0 para elegir con quién compartir
(US 7). Cuando se comparte un snippet publica `access-granted` en `permissions.out`, y snippets
mantiene su propia copia de quién puede leer qué.

La arquitectura y cómo se comunica con los otros servicios están en
[snippet-searcher-infra](https://github.com/los-implementadores/snippet-searcher-infra).

Stack: Java 21, Spring Boot 4.1 (con virtual threads), Gradle (Kotlin DSL), Postgres + Flyway,
Redis Streams, JUnit 5 y Testcontainers. Mismas quality gates que el resto de los servicios:
Spotless (google-java-format), Checkstyle y PMD con `maxWarnings = 0`, ArchUnit y un mínimo de
cobertura con JaCoCo (ver [Cobertura](#cobertura)).

Creado desde [snippet-searcher-service-template](https://github.com/los-implementadores/snippet-searcher-service-template)
con `./scripts/init-service.sh permissions`.

## Qué trae

| Pieza | Dónde | Qué hace |
|---|---|---|
| Resource server de Auth0 | `infrastructure/auth/SecurityConfig` | Todo pide `Authorization: Bearer <jwt>` salvo `/actuator/health`. Valida firma, `iss`, `aud` y `exp`. Stateless, sin CSRF |
| CORS | `infrastructure/auth/CorsProperties` | Orígenes permitidos por `CORS_ALLOWED_ORIGINS` (el dev server de Vite). Detrás del proxy no hace falta |
| Correlation id | `infrastructure/observability/CorrelationIdFilter` | Lee o genera `X-Correlation-Id`, lo devuelve en la respuesta y lo pone en el MDC. Es el mismo header que usa el asset service de la cátedra |
| Usuario en los logs | `infrastructure/observability/UserMdcFilter` | Pone el `sub` del token en el MDC (`userId`) |
| Log por request | `infrastructure/observability/RequestLogFilter` | `GET /snippets -> 200 (12 ms)`: 5xx como error y 4xx como warning. Sin query string y sin health checks |
| Llamadas a otros servicios | `infrastructure/http/ServiceClientFactory` | `RestClient` que reenvía el JWT del usuario y el correlation id. Timeouts: 2 s para conectar y 10 s de lectura |
| Errores RFC 7807 | `core/shared/ApiExceptionHandler` | Las excepciones de `core/shared/` salen como `application/problem+json` (404, 403, 400, 502), igual que los errores de Spring |
| Virtual threads | `application.yml` (`spring.threads.virtual.enabled`) | Cada request corre en un virtual thread: uno que espera (otro servicio, una API de terceros, una espera acotada) no ocupa un hilo del sistema operativo |
| Eventos | `messaging/` | Redis Streams sin mediator: lee el `.out` de otro servicio con su consumer group y publica en el suyo por un outbox. Ver [Eventos](#eventos) |
| Trace distribuido | `infrastructure/observability/NewRelicTracePropagation` | Lleva el trace de New Relic por los streams (`traceHeaders`). Ver [Trace distribuido](#trace-distribuido) |
| Logs en JSON | `application-production.yml` | En la imagen de Docker cada línea es un JSON (ECS) con el MDC adentro. Localmente, texto con `[correlationId,userId]` |
| New Relic | `newrelic/`, `Dockerfile` | El agente viene en la imagen, apagado hasta que el ambiente le pase `NEW_RELIC_AGENT_ENABLED=true` y la license key |
| Health | Actuator | `/actuator/health`, `/actuator/health/liveness` y `/actuator/health/readiness` (para el healthcheck de Swarm) |
| Arquitectura | `ArchitectureTest` (ArchUnit) | Las reglas de paquetes. Ver [Arquitectura](#arquitectura) |
| Tests con Postgres y Redis reales | `Containers` (tests) | Testcontainers para lo que H2 no puede hacer. Ver [Tests](#tests) |
| CI/CD | `.github/workflows/ci-cd.yml` | Ver [Ramas e imágenes](#ramas-e-imágenes) |
| Git hooks | `hooks/` | El primer build configura `core.hooksPath`. pre-commit: formato, Checkstyle y PMD; pre-push: tests y mínimo de cobertura |
| Plantillas | `.github/ISSUE_TEMPLATE/`, `.github/pull_request_template.md` | Issues como historias (Given/When/Then) y PR con Definition of Done |

## Arquitectura

El servicio es un monolito modular partido por dominio. Los módulos bajo
`org.snippetsearcher.permissions` están agrupados, así el árbol muestra a qué grupo pertenece cada uno:

```
org.snippetsearcher.permissions
├── Application
├── feature/                 features independientes entre sí
│   ├── ownership/
│   │   └── messaging/       SnippetSaved, SnippetDeleted y sus handlers: registran al dueño y el tombstone
│   ├── sharing/             ShareRequests: compartir con la espera de read-your-writes
│   │   └── api/             ShareController (POST /shares), request y response
│   └── users/
│       └── api/             UserController (GET /users, /users/lookup): buscar con quién compartir y nombrar a los autores
├── core/                    lo que usan las features
│   ├── sharing/             quién es dueño de cada snippet y con quién se compartió (SharingService)
│   ├── users/               UserDirectory: el puerto para buscar usuarios (viven en Auth0)
│   └── shared/              errores y ApiExceptionHandler
├── messaging/               Redis Streams: consumer, dispatcher, MessageHandler y outbox
└── infrastructure/          enganchada por configuración
    ├── auth/                resource server y CORS
    ├── observability/       correlation id, usuario en el MDC, log por request y trace de New Relic por los streams
    ├── http/                RestClient hacia otros servicios
    └── auth0/               UserDirectory sobre la Management API de Auth0, con el token y las búsquedas cacheados
```

- Features (`feature/`): cada una con su `api/`, su `messaging/` o los dos; la lógica queda en la raíz
  de la feature.
- Núcleo (`core/`): lo que comparten las features. Un puerto hacia algo externo (otro servicio, una
  API de terceros) se define acá, y su adapter va en `infrastructure/`.
- Eventos (`messaging/`): Redis Streams, ver [Eventos](#eventos). Los handlers de cada feature lo usan.
- Infraestructura (`infrastructure/`): `auth`, `observability`, `http` y los adapters de cada servicio.

Los tests replican la misma estructura. `TestEndpoints` y `Containers` quedan en la raíz.

Las reglas que mantienen esa forma son tests de ArchUnit en
[`ArchitectureTest`](src/test/java/org/snippetsearcher/permissions/ArchitectureTest.java). Si alguien
rompe una, el build falla con el nombre de la regla, el porqué y la línea que la viola.

| Regla | Por qué |
|---|---|
| Solo `core/sharing` usa `SharingStore` | `core/sharing/` es dueño de `snippet_owner` y `snippet_grant`: las reglas de quién puede leer qué viven en `SharingService`, y todos pasan por él |
| Solo `infrastructure/auth0` conoce Auth0 | La búsqueda pasa por el puerto `UserDirectory` de `core/users/`: la Management API, su token y sus caches quedan en el adapter |
| Las features de `feature/` no dependen entre sí | Son features independientes: una se puede cambiar o sacar sin tocar las otras. Lo que comparten va a `core/` |
| Los controllers (`*Controller`) no dependen de repositorios | Un controller solo traduce HTTP. La persistencia pasa por un servicio, que es donde viven las reglas de negocio y las transacciones |
| `feature/` y `core/` no dependen de `infrastructure/` | La infraestructura se engancha por configuración (filtros, interceptores, beans detrás de puertos de `core/`). El dominio recibe el usuario y el correlation id de Spring, no de esos paquetes |
| `messaging` no depende de ningún otro módulo | Es plomería genérica (streams, reintentos, outbox). Los handlers de cada módulo dependen de `messaging`, nunca al revés |
| Los `MessageHandler` no usan repositorios de otros módulos | Un handler es un punto de entrada, como un controller: usa los servicios de dominio de los otros módulos, que son dueños de sus tablas y sus transacciones |
| Toda clase está en el paquete raíz o en un módulo conocido | Un paquete nuevo obliga a decidir dónde va: se suma a una de las listas de `ArchitectureTest` y se le escriben sus reglas |

Las reglas sobre features, controllers y handlers dicen `allowEmptyShould(false)`, como en
printscript: un typo en un paquete hace fallar la regla en vez de dejarla sin efecto.

## API

Todo pide `Authorization: Bearer <jwt>`. Los errores salen en RFC 7807 (`application/problem+json`).
Detrás del proxy, las rutas llevan el prefijo `/api/permissions`.

### `GET /users?name=<texto>&page=<n>&page_size=<n>`

Busca usuarios para compartir: la lista que se filtra mientras se escribe (US 7).

```http
GET /users?name=an&page=0&page_size=5

200 OK
{"page": 0, "page_size": 5, "count": 2, "users": [{"id": "auth0|abc", "name": "Ana Pérez"}, …]}
```

- Los campos son los de `PaginatedUsers` y `User` de la UI. `count` es el total de coincidencias,
  no solo las de la página.
- `name` busca por **prefijo** del nombre y no distingue mayúsculas. Vacío o ausente: la primera
  página de todos los usuarios. Hasta 100 caracteres.
- `page` arranca en 0 (default 0). `page_size` va de 1 a 50 (default 10). Fuera de eso, `400`.
- Quien llama **no aparece** en los resultados.
- Solo `id` (el `sub`) y `name`. Ningún otro dato del perfil.
- Auth0 pagina solo las primeras 1000 coincidencias: una página más allá es un `400` ("refine the
  name").
- **502** si Auth0 falla, no responde o devuelve `429` (rate limit). No se reintenta en el mismo
  request.
- Las respuestas se cachean 30 s (`USERS_SEARCH_CACHE_TTL`) por texto, usuario y página: un usuario
  recién creado o renombrado puede tardar eso, más lo que tarde el índice de Auth0, en aparecer.
  Ver [Auth0](#auth0).

### `GET /users/lookup?id=<sub>&id=<sub>`

Los nombres de esos usuarios: la UI los muestra como autor de cada snippet en vez del `sub`.

```http
GET /users/lookup?id=auth0|abc&id=google-oauth2|123

200 OK
{"users": [{"id": "auth0|abc", "name": "ana@example.com"}, {"id": "google-oauth2|123", "name": "Beto Gómez"}]}
```

- De 1 a 50 ids (`id` repetido); los repetidos cuentan una vez. Sin ids, más de 50 o uno vacío: `400`.
- **Incluye a quien llama**, a diferencia de la búsqueda: sus propios snippets también llevan autor.
- Un id que no es un usuario no aparece: la UI muestra el `sub` en su lugar.
- Solo `id` y `name`, lo mismo que la búsqueda: no muestra nada que la búsqueda no muestre.
- Una sola búsqueda en Auth0 por request, solo con los ids que no están en cache. Cada nombre se
  guarda 10 min (`USERS_NAME_CACHE_TTL`). Un id no encontrado se vuelve a pedir a los 30 s: el índice
  de Auth0 tarda en ver a un usuario recién registrado.
- **502** si Auth0 falla, como la búsqueda.

### `POST /shares`

Comparte un snippet para lectura (US 7). Solo el dueño puede compartir.

```http
POST /shares
{"snippetId": "4f2a…", "userId": "auth0|abc"}

201 Created
{"snippetId": "4f2a…", "userId": "auth0|abc", "grantedAt": "2026-12-12T16:00:00.123456Z"}
```

- **Idempotente.** La primera vez responde `201`; las siguientes, `200` con el mismo cuerpo. No se
  crea otro grant ni se publica otro `access-granted`.
- **400** si el body es inválido (falta `snippetId` o `userId`, o `snippetId` no es un UUID) o si
  quien llama se lo comparte a sí mismo.
- **403** si quien llama puede ver el snippet (se lo compartieron) pero no es el dueño.
- **404** si quien llama no puede verlo, o si el snippet no existe o está borrado: no se revela que
  existe.
- **401** sin token.
- **Read-your-writes.** Si el snippet todavía no está registrado (su `snippet-saved` no se procesó),
  espera hasta `SHARING_OWNER_WAIT_TIMEOUT` mirando cada `SHARING_OWNER_WAIT_INTERVAL`. Si aparece,
  comparte; si no, `404`. Un snippet borrado da `404` sin esperar. La espera no retiene una
  conexión de la base ni un hilo del sistema operativo (virtual threads). Cada espera deja la línea
  `waited for owner registration, snippetId=…, waitedMs=…` y suma al timer `sharing.owner.wait`
  (tag `outcome`: `registered` o `timeout`).
- **Consistencia eventual.** El usuario con quien se compartió lo ve en snippets un momento después
  del `201`, cuando snippets procesa `access-granted`.
- No se valida contra Auth0 que `userId` exista: la UI lo elige de la búsqueda, y un grant a un id
  inexistente no da acceso a nadie.
- La UI espera que `shareSnippet` devuelva el snippet: el adapter de la UI lo vuelve a pedir a
  snippets después del `201`. Este servicio no conoce los datos del snippet.

## Auth0

La búsqueda de usuarios usa la **Management API** de Auth0 (`GET /api/v2/users`), desde
`infrastructure/auth0/`, detrás del puerto `UserDirectory`.

- **Credenciales propias.** Una aplicación Machine-to-Machine con el scope `read:users`, por Client
  Credentials. El token del usuario nunca sale de la plataforma: el cliente se arma con un
  `RestClient.Builder` común, no con `ServiceClientFactory`.
- **Token cacheado.** Se pide uno nuevo solo cuando el actual está por vencer: usa el `expires_in`
  de la respuesta (24 h por defecto) menos `AUTH0_MANAGEMENT_TOKEN_RENEWAL_MARGIN` (5 min). Si Auth0
  rechaza el token (`401`), se descarta y la próxima búsqueda pide otro.
- **Búsquedas cacheadas** 30 s por texto, usuario que llama y página. La UI además hace debounce.
- **Nombres cacheados** 10 min por usuario (`/users/lookup`). Así, recargar la lista de snippets no
  llega a Auth0. Sus ids van en una sola query: `user_id:"<a>" OR user_id:"<b>"`.
- **Query** (`search_engine=v3`, `include_totals=true`, `fields=user_id,name`,
  `include_fields=true`, `page`, `per_page`):
  - `q=name:<texto>* AND NOT user_id:"<sub de quien llama>"`. Sin texto, solo
    `NOT user_id:"<sub>"`.
  - Prefijo y no sufijo: un comodín al principio necesita al menos 3 caracteres.
  - Lo que escribe el usuario se escapa: los caracteres especiales de Lucene llevan `\`, los
    espacios también (`ana p` es un solo prefijo), y `<` y `>`, que no se pueden escapar, se sacan.
  - Sacar a quien llama en la query (y no después) deja bien `count` y la paginación.
  - El query string va codificado en la URL (`*` sale como `%2A`, el espacio como `%20`); Auth0 lo
    decodifica antes de buscar.
- **Mayúsculas.** Según la documentación de Auth0, `name` es un campo normalizado y la búsqueda no
  distingue mayúsculas. **Falta probarlo una vez contra el tenant real** (ver el checklist del PR de
  la fase 6).
- **Límites de Auth0:**
  - La búsqueda es eventualmente consistente: un usuario recién creado puede tardar en aparecer.
  - Pagina solo las primeras 1000 coincidencias.
  - Rate limits por tenant, más bajos de lo que parecen: de ahí los dos caches.
  - Si la búsqueda tarda más de 2 s, Auth0 responde `503`, que acá es un `502`.
- **A quién muestra.** Devuelve a todos los usuarios del tenant. Está bien si el tenant es solo de
  esta plataforma; si se comparte con otra app, cualquiera que esté logueado vería a sus usuarios.
  **Falta confirmarlo** (checklist del PR de la fase 6).
- **`name` puede ser el email.** Para los usuarios de usuario y contraseña que no cargaron un nombre,
  Auth0 completa `name` con el email. La búsqueda devuelve solo `name`, pero en ese caso es el email.
- En los tests, `FakeManagementApi` (en la raíz de los tests) hace de Management API en un puerto
  local. Los tests nunca le pegan al tenant real.

## Eventos

Lo asincrónico va por Redis Streams, **sin mediator**: cada servicio publica en su `<servicio>.out` y
lee los `.out` que le interesan con su propio consumer group. Es la propuesta (ADR-001) de
[snippet-searcher-infra#1](https://github.com/los-implementadores/snippet-searcher-infra/issues/1),
y así ya funcionan printscript y snippets.

| Stream | Rol | Variable |
|---|---|---|
| `snippets.out` (por defecto) | Lo lee, con el consumer group `permissions` | `EVENTS_INBOUND_STREAM` |
| `permissions.out` | Lo publica, por el outbox | `EVENTS_OUTBOUND_STREAM` |
| `permissions.dead` | Lo publica: lo que no se pudo procesar | `EVENTS_DEAD_LETTER_STREAM` |

Por ahora se lee un solo stream, como en printscript.

| Tipo | Payload | Qué hace este servicio |
|---|---|---|
| `snippet-saved` (entrante) | `{snippetId, ownerId, ...}`: trae más campos, que no se usan | Registra al dueño si el snippet no existía. Si ya existía, no hace nada. Si llega con otro `ownerId`, lo loguea como error y no lo cambia. Si el snippet tiene tombstone, sigue borrado |
| `snippet-deleted` (entrante) | `{snippetId, ownerId}` | Marca el tombstone y borra los grants del snippet |
| Cualquier otro de `snippets.out` | — | Ack y se ignora, sin dead letter |
| `access-granted` (saliente, a `permissions.out`) | `{snippetId, userId}`, **exactamente con esas claves**: snippets lo lee así | Se publica por el outbox al crear un grant nuevo (`POST /shares` que responde `201`). Compartir otra vez no lo vuelve a publicar |

Los handlers están en `feature/ownership/messaging/` y usan `core/sharing/SharingService`. Un
`snippetId` que no es un UUID o un `ownerId` vacío mandan el mensaje directo a `permissions.dead`.

Cada entrada tiene los campos `id`, `type`, `correlationId` y `payload` (JSON), y uno opcional,
`traceHeaders`: los headers de distributed tracing de quien la publicó, como un objeto JSON (ver
[Trace distribuido](#trace-distribuido)). Es el mismo sobre que usan printscript y snippets
(`messaging/EventMessage`).

**Al leer** (`InboundStreamConsumer` → `MessageDispatcher` → los `MessageHandler` del tipo):

- **El consumer group se crea desde `0-0`.** La primera vez que el servicio arranca procesa todo el
  historial del stream, así no se pierde lo que se publicó antes de que existiera.
- **Se ignoran** (ack y se saltean, sin dead letter) los tipos sin handler: el stream es de otro
  servicio y trae eventos que a este no le importan.
- **Lenguaje, opcional.** Un servicio de lenguaje (como printscript) configura `events.language` y
  además ignora los eventos cuyo `payload.language` es otro. Vacío, que es el default, procesa todo.
- **Una sola vez por `id`.** El `id` se guarda en `processed_message` en la misma transacción que lo
  que hacen los handlers, así que una entrega repetida se saltea.
- **Varios handlers por tipo.** Corren todos en la misma transacción, con un solo registro en
  `processed_message`. Si uno falla, se deshace todo y se reintenta el mensaje entero.
- **Ack manual** después de procesar. Si el handler falla, el mensaje queda pendiente y se reintenta
  (`XCLAIM`) cuando pasó `EVENTS_RETRY_AFTER`. Después de `EVENTS_MAX_DELIVERIES` intentos va al dead
  letter con el `error`, el `sourceStream` y el `sourceEntryId`.
- Un payload que no es JSON o que no pasa la validación (Bean Validation sobre el record de
  cualquiera de sus handlers) va directo al dead letter, sin reintentos. Se validan todos antes de
  correr ninguno.

**Al publicar** (`EventPublisher`): el evento se guarda en `outbox_message` en la misma transacción
que el cambio que lo causó, y `OutboxRelay` lo copia al stream de salida. Si la transacción hace
rollback, el evento no sale. Se publica al menos una vez: los consumidores deduplican por `id`.

**Trazabilidad.** El consumer pone el `correlationId` del evento en el MDC antes de procesarlo, y
los eventos que se publican mientras tanto lo copian. Un evento que llega sin `correlationId` usa su
`id`.

**Migraciones.** `V1__create_outbox_message.sql` (con `trace_headers`) y
`V2__create_processed_message.sql` son de `messaging/`. Las del servicio son `V3__create_snippet_owner.sql`
(dueño de cada snippet, con `deleted_at` como tombstone) y `V4__create_snippet_grant.sql` (con quién
se compartió, con clave `(snippet_id, user_id)`).

### Trace distribuido

El `correlationId` une los logs, pero New Relic necesita los headers de distributed tracing
(`traceparent`, `tracestate` y `newrelic`) para unir las transacciones. Por HTTP el agente los pone y
los lee solo. Por Redis no, así que viajan en el campo `traceHeaders` de cada entrada.

- **Al publicar** (`OutboxEventPublisher`): los headers se toman dentro de la transacción que causa
  el evento y quedan en `outbox_message.trace_headers`. `OutboxRelay` los escribe como `traceHeaders`.
- **Al leer** (`InboundStreamConsumer`): cada mensaje es una transacción propia de New Relic,
  llamada `Message/<type>`, que acepta los headers antes de despachar.
- **Opcional.** Una entrada sin `traceHeaders` se procesa igual y arranca un trace nuevo. Sin agente
  (tests, local) la API de New Relic no hace nada y el campo no se escribe.
- **Dónde está.** `messaging/` solo conoce el puerto `TracePropagation`. La implementación con la API
  del agente es `infrastructure/observability/NewRelicTracePropagation`.

### Sumar un handler

Un bean `MessageHandler<T>` por tipo de evento y módulo. Puede haber varios para el mismo tipo: el
dispatcher los encuentra solos y los corre a todos.

```java
@Component
class SnippetSavedHandler implements MessageHandler<SnippetSaved> {

  private final EventPublisher events;

  @Override public String type() { return "snippet-saved"; }
  @Override public Class<SnippetSaved> payloadType() { return SnippetSaved.class; }

  @Override
  public void handle(SnippetSaved payload) {
    // ... usar un servicio de dominio ...
    events.publish("algo-paso", new AlgoPaso(payload.snippetId()));
  }
}

record SnippetSaved(@NotNull UUID snippetId, @NotBlank String ownerId) {}
```

- El payload es un record con anotaciones de Bean Validation que declara solo los campos que usa:
  un campo de más no rompe; uno que falta o es inválido manda el mensaje al dead letter.
- `handle` corre dentro de la transacción del dispatcher, con el `correlationId` en el MDC. Lo que
  publique con `EventPublisher` sale solo si la transacción hace commit.
- Para reintentar, que tire una excepción. Si hay varios handlers para el tipo, se reintenta el
  mensaje entero, así que cada uno tiene que poder repetirse sin romper nada.
- Cada módulo tiene su propio record del payload: las features no dependen entre sí. Dos beans con
  el mismo nombre de clase en dos paquetes chocan, así que cada handler tiene un nombre propio.
- En los tests, `events.enabled` está apagado: se llama al `MessageDispatcher` con un `EventMessage`
  y se lee `outbox_message`. `messaging/RedisStreamsTest` prueba la infraestructura con un Redis real.

## Tests

- **H2** para casi todo (`application-test.yml`), con `events.enabled=false`.
- **Testcontainers** para lo que depende de Postgres o de Redis de verdad: consumer groups,
  `ON CONFLICT`, `SKIP LOCKED`, transacciones concurrentes. `Containers` (en la raíz de los tests)
  levanta un Redis y un Postgres compartidos la primera vez que alguien los pide:

  ```java
  @SpringBootTest
  @ActiveProfiles("test")
  @Testcontainers(disabledWithoutDocker = true)
  class AlgoConPostgresTest {
    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
      Containers.postgres(registry);   // o Containers.redis(registry)
    }
  }
  ```

  Sin Docker esos tests se saltean. El CI corre en `ubuntu-24.04`, que trae Docker.

### Cobertura

`./gradlew build` (y `check`) corre `jacocoTestCoverageVerification`. Si la cobertura baja del
mínimo, el build falla y dice cuánto dio y cuánto se pedía. El hook de pre-push y el CI corren lo
mismo.

| Métrica | Mínimo |
|---|---|
| Líneas | 85% |
| Ramas | 75% |

Son los mismos de printscript-service. El mínimo se sube, nunca se baja. No se miden las clases sin
lógica propia: `Application`, los records de `@ConfigurationProperties` (`*Properties`) y
`SchedulingConfig`.

El reporte queda en `build/reports/jacoco/test/html/index.html` después de `./gradlew test`. En el
CI se sube como el artifact `coverage-report`.

## Límites conocidos

- **Consistencia eventual hacia snippets.** El usuario con quien se compartió ve el snippet un
  momento después del `201`, cuando snippets procesa `access-granted`. Es a propósito: ningún `GET`
  de snippets depende de que este servicio esté arriba.
- **Read-your-writes al compartir.** Este servicio se entera del dueño por `snippet-saved`. Un
  `POST /shares` de un snippet recién creado puede esperar hasta `SHARING_OWNER_WAIT_TIMEOUT` (2 s)
  a que llegue; si no llega, `404`. Si en New Relic crece `sharing.owner.wait` o aparecen muchas
  líneas `waited for owner registration`, el consumer de `snippets.out` se está atrasando.
- **Auth0** (ver [Auth0](#auth0)): la búsqueda es eventualmente consistente, pagina solo las primeras
  1000 coincidencias, tiene rate limits por tenant y devuelve a todos los usuarios del tenant.
- **Sin revocar.** La US 7 es compartir para lectura: no hay `DELETE /shares`. Si algún día se
  revoca, el contrato sería `access-revoked {snippetId, userId}` y snippets tendría que consumirlo:
  se acuerda antes.
- **Backfill.** El consumer group se crea desde `0-0`, así que un permissions recién levantado
  reconstruye los dueños leyendo todo `snippets.out`. Si snippets empieza a recortar su stream
  (`XTRIM` / `MAXLEN`), eso deja de alcanzar: hará falta un backfill explícito (por ejemplo, que
  snippets republique un `snippet-saved` por snippet). No está construido.

## Crear la aplicación M2M en Auth0

La búsqueda de usuarios necesita credenciales propias. Una vez por tenant:

1. En el dashboard de Auth0: **Applications → Applications → Create Application**, tipo
   **Machine to Machine Applications**. Nombre sugerido: `permissions-service`.
2. Elegir la API **Auth0 Management API** y darle **solo** el permiso `read:users`.
3. En la pestaña **Settings** de la aplicación están el **Domain**, el **Client ID** y el **Client
   Secret**:
   - `AUTH0_MANAGEMENT_URL` = `https://` + Domain (sin `/` final).
   - `AUTH0_MANAGEMENT_CLIENT_ID` y `AUTH0_MANAGEMENT_CLIENT_SECRET`.
   - `AUTH0_MANAGEMENT_AUDIENCE` solo hace falta si el tenant usa un dominio propio: es el
     identifier de la Management API (`https://<tenant>.us.auth0.com/api/v2/`), en **Applications →
     APIs → Auth0 Management API**.
4. El secret va al `.env` local (que git ignora) y a los secretos del ambiente. Nunca al repo.
5. Dev y prod comparten el tenant, cada uno con sus usuarios en sus propias conexiones (ver
   `auth0/` en snippet-searcher-infra). `AUTH0_CONNECTIONS` lleva las del ambiente, para que la
   búsqueda no liste a los usuarios del otro: en prod, `snippet-searcher-prod`.

Con la cuenta gratuita, Auth0 limita los tokens M2M por mes: por eso el servicio pide uno solo y lo
reusa hasta que está por vencer.

## Correr local

```bash
cp .env.example .env    # completar AUTH_ISSUER_URI, AUTH_AUDIENCE y AUTH0_MANAGEMENT_*
```

Con la app en la IDE o con Gradle, y la base y Redis en Docker:

```bash
docker compose up -d db redis
./gradlew bootRun
```

O todo en Docker, igual que en los ambientes:

```bash
docker compose up --build
```

Para conseguir un token y probar con `curl`, seguí el README de
[auth0-integration](https://github.com/austral-ingsis/auth0-integration#how-to-use) (Auth0 CLI:
`auth0 test token`).

### Probar el flujo completo con `curl`

Con `docker compose up --build` andando y un token de usuario en `TOKEN` (su `sub` es el dueño):

```bash
# 1. Buscar con quién compartir: devuelve {page, page_size, count, users}, sin quien llama
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8080/users?name=be&page=0&page_size=5"

# 2. Simular que snippets creó un snippet (en la plataforma lo publica snippets)
SNIPPET=$(uuidgen | tr 'A-Z' 'a-z')
OWNER=<el sub del token, por ejemplo auth0|abc>
docker compose exec redis redis-cli XADD snippets.out '*' \
  id "$(uuidgen)" type snippet-saved correlationId prueba-1 \
  payload "{\"snippetId\":\"$SNIPPET\",\"ownerId\":\"$OWNER\"}"

# 3. Compartir: 201 la primera vez, 200 las siguientes
curl -s -w ' %{http_code}\n' -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"snippetId\":\"$SNIPPET\",\"userId\":\"<id de un usuario del paso 1>\"}" \
  localhost:8080/shares

# 4. Ver el access-granted que lee snippets
docker compose exec redis redis-cli XRANGE permissions.out - +
```

En los logs del contenedor quedan `owner registered`, `share granted` y `users searched in Auth0`,
cada línea con su correlation id y el usuario que llamó.

## Logs

El correlation id y el usuario (`sub`) ya están en cada línea: el mensaje cuenta solo qué pasó.
Nunca hay tokens, secretos, emails ni lo que el usuario escribió en la búsqueda.

| Línea | Cuándo |
|---|---|
| `owner registered, snippetId=…` | Llegó el primer `snippet-saved` de un snippet |
| `snippet deleted, snippetId=…, grantsRemoved=…` | Llegó `snippet-deleted`: tombstone y grants borrados |
| `snippet-saved with another owner ignored …` (error) | Un `snippet-saved` quiso cambiar el dueño |
| `share granted, snippetId=…, sharedWith=…` | Grant nuevo y `access-granted` al outbox |
| `share already granted, snippetId=…, sharedWith=…` | Compartir repetido (`200`) |
| `waited for owner registration, snippetId=…, waitedMs=…, registered=…` | La espera de read-your-writes |
| `users searched in Auth0, page=…, pageSize=…, count=…` | Búsqueda que fue a Auth0 (las cacheadas no) |
| `Auth0 management token obtained, expiresInSeconds=…` | Token M2M nuevo (uno por día, normalmente) |
| `Downstream service failure` (error) | Auth0 falló: el request respondió `502` |

## Variables de entorno

| Variable | Default | Para qué |
|---|---|---|
| `AUTH_ISSUER_URI` | obligatoria | Tenant de Auth0, con `https://` y `/` final |
| `AUTH_AUDIENCE` | obligatoria | Identifier de la API en Auth0 |
| `DB_URL` / `DB_USER` / `DB_PASSWORD` | Postgres en `localhost:${DB_PORT}` | Base del servicio |
| `PORT` / `DB_PORT` | `8080` / `5432` | Puertos en tu máquina, para levantar varios servicios a la vez |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173` | Separados por coma. Vacío: ningún origen externo |
| `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6379` | Redis de los streams |
| `EVENTS_ENABLED` | `true` | Prende el consumer y el relay del outbox |
| `EVENTS_INBOUND_STREAM` | `snippets.out` | Stream que lee |
| `EVENTS_OUTBOUND_STREAM` | `permissions.out` | Stream donde publica |
| `EVENTS_DEAD_LETTER_STREAM` | `permissions.dead` | Dead letter de lo que no se pudo procesar |
| `EVENTS_CONSUMER_GROUP` | `permissions` | Consumer group, compartido por todas las réplicas |
| `HOSTNAME` | `permissions` | Nombre de la réplica dentro del grupo (en Swarm, el del contenedor) |
| `EVENTS_RETRY_AFTER` | `30s` | Cuánto espera un mensaje que falló antes de reintentarse |
| `EVENTS_MAX_DELIVERIES` | `5` | Intentos antes de mandarlo al dead letter |
| `EVENTS_POLL_INTERVAL_MS` | `500` | Cada cuánto lee el stream y vacía el outbox |
| `SHARING_OWNER_WAIT_TIMEOUT` | `2s` | Cuánto espera un `POST /shares` el `snippet-saved` de un snippet que todavía no está registrado, antes de responder 404 |
| `SHARING_OWNER_WAIT_INTERVAL` | `100ms` | Cada cuánto mira la tabla de dueños mientras espera |
| `AUTH0_MANAGEMENT_URL` | obligatoria | Tenant de Auth0 para la Management API, con `https://` y sin `/` final: `https://<tenant>.us.auth0.com` |
| `AUTH0_MANAGEMENT_CLIENT_ID` / `AUTH0_MANAGEMENT_CLIENT_SECRET` | obligatorias | La aplicación Machine-to-Machine con `read:users`. El secret nunca va al repo |
| `AUTH0_CONNECTIONS` | vacía | Conexiones de Auth0 de los usuarios del ambiente, separadas por coma. La búsqueda lista solo a esos: dev y prod comparten el tenant, cada uno con sus usuarios. Vacía, lista a todos los del tenant |
| `AUTH0_MANAGEMENT_AUDIENCE` | `${AUTH0_MANAGEMENT_URL}/api/v2/` | Identifier de la Management API. Cambia solo si el tenant usa un dominio propio |
| `AUTH0_MANAGEMENT_TOKEN_RENEWAL_MARGIN` | `5m` | Cuánto antes de que venza se renueva el token |
| `USERS_SEARCH_CACHE_TTL` | `30s` | Cuánto se reusa la respuesta de una búsqueda |
| `NEW_RELIC_AGENT_ENABLED` / `NEW_RELIC_LICENSE_KEY` | `false` / vacía | Solo en la imagen de Docker |

## Convenciones

- **El usuario es el `sub` del token.** Se lee con `@AuthenticationPrincipal Jwt jwt` y `jwt.getSubject()`.
  Es el mismo id en todos los servicios.
- **Scopes vs. permisos de dominio.** El scope (`read:snippets`) se chequea en `SecurityConfig` con
  `hasAuthority("SCOPE_read:snippets")`. Quién puede hacer qué con cada recurso (dueño, compartido)
  se decide en el código del servicio.
- **404 vs. 403.** Si el usuario no puede ver un recurso, la respuesta es 404, para no revelar que existe
  (`ResourceNotFoundException`). Si lo ve pero no lo puede modificar, 403 (`ForbiddenOperationException`).
- **Llamadas a otros servicios** con `ServiceClientFactory.create(url)`. Para APIs de terceros (como la
  Management API de Auth0), un `RestClient.Builder` común: el token del usuario no sale de la plataforma.
  Si un servicio falla, se envuelve en `DownstreamServiceException` (502).
- **El schema es de Flyway.** Los cambios van en `src/main/resources/db/migration` y Hibernate solo
  valida (`ddl-auto: validate`). Nunca se edita una migración que ya corrió.
- **Entre servicios, eventos.** Lo sincrónico es solo lo que el usuario espera. Lo demás va por el
  `.out` de cada servicio, publicado con `EventPublisher` (outbox), nunca escribiendo en el stream de
  otro.
- **Nunca loguear tokens, contraseñas ni secretos.** El correlation id y el usuario ya están en cada línea:
  el mensaje cuenta solo qué pasó (`"snippets listed, count=0"`).
- **Commits** con conventional commits (`feat:`, `fix:`, `chore:`, ...). Una rama `feature/*` y un PR
  a `dev` por cambio.

## Ramas e imágenes

| Rama | Ambiente | Imagen |
|---|---|---|
| `feature/*` | — | PR a `dev`: solo build y tests |
| `dev` | dev | `ghcr.io/los-implementadores/<repo>:dev` y `:dev-<sha>` |
| `main` | prod | `ghcr.io/los-implementadores/<repo>:prod` y `:prod-<sha>`: la imagen de dev, sin recompilar |

Los tags con sha no cambian: sirven para volver a una versión anterior.

**Build once, deploy many.** Solo `dev` compila. Un push a `main` no arma nada: busca el commit de
dev con exactamente el mismo código y le pone `:prod` a esa imagen, con el mismo digest. Así prod
corre la imagen que ya pasó los tests y corrió en dev, y a `main` solo llega código que pasó por
`dev`: un fix pusheado directo a `main` hace fallar la promoción.

El workflow (`.github/workflows/ci-cd.yml`) tiene tres jobs:

- **Build & Test** corre `./gradlew build copyNewRelic`: compila, chequea formato, Checkstyle, PMD
  y ArchUnit, corre los tests y aplica el mínimo de cobertura. En un push a `dev` además
  sube como artifact (`app`) el jar (`build/libs/app.jar`) y el agente de New Relic
  (`build/newrelic`).
- **Publish image** (solo en push a `dev`) baja ese artifact y arma la imagen con él, sin correr Gradle. El
  Dockerfile compila en el stage `app`. El CI lo reemplaza con un build context del mismo nombre
  (`build-contexts: app=app-build`), así que la imagen lleva el jar del mismo commit y del mismo run
  que pasó los tests.
- **Promote to prod** (solo en push a `main`) busca el commit de dev con el mismo árbol, espera su
  `:dev-<sha>` si ese run todavía está publicando y lo copia como `:prod` y `:prod-<sha>` con
  `docker buildx imagetools create`. Verifica que los dos tags tengan el manifest de origen.

Localmente, `docker compose up --build` sigue compilando desde el código. Para armar la imagen con un
jar que ya compilaste, como hace el CI:

```bash
./gradlew bootJar copyNewRelic && docker build --build-context app=build -t permissions .
```

**Cache de Gradle.** `setup-gradle` guarda el Gradle User Home en el cache de GitHub Actions. Por
defecto solo lo escribe la rama default (`main`). Acá también lo escribe `dev`
(`cache-read-only` es falso en `main` y `dev`). Las PR lo leen de su rama base y no lo escriben. Así
casi no se baja nada de Maven Central, que limita los requests por IP y ya devolvió 429 en los runners
compartidos de GitHub.

Las imágenes de un repo privado son privadas. Para que las VMs las bajen, en cada VM:
`docker login ghcr.io` con un token personal con scope `read:packages`.

## Lo que no trae, a propósito

- **PrintScript desde GitHub Packages.** Solo lo necesita el servicio de PrintScript. GitHub Packages
  pide credenciales aunque el paquete sea público: ver el `build.gradle.kts`, el `Dockerfile` (build
  secrets) y el README de printscript-service.
- **La librería de Redis Streams de la cátedra.** Está en Kotlin, su `emit` es `inline reified` (no
  se puede llamar desde Java) y su `receiveAutoAck` pierde el mensaje si el consumer se cae a mitad
  de camino. `messaging/` hace lo mismo con ack manual, outbox, deduplicación y dead letter.
- **Llamadas sin usuario.** Un consumer de Redis o un job no tienen el token de nadie, así que
  `ServiceClientFactory` no manda `Authorization`. Si tiene que llamar a otro servicio protegido,
  necesita un token propio de Auth0 (Client Credentials).
