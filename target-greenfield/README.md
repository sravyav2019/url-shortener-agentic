# URL Shortener

A small URL shortener built with Java 21, Spring Boot 4.2 and Amazon DynamoDB. Create a short link with a POST request, then open it with GET /r/{code}. Each link keeps a click count that you can read from the analytics endpoint.

## Requirements

- Java 21
- Maven
- DynamoDB Local listening on http://localhost:8000 for local runs and tests, or AWS credentials for AWS DynamoDB

## Running locally

Start DynamoDB Local on port 8000, for example:

```
java -jar DynamoDBLocal.jar -sharedDb -port 8000
```

Then start the application:

```
mvn spring-boot:run
```

The server listens on http://localhost:8081.

## Configuration

Settings live in `src/main/resources/application.properties`:

| Property | Value | Purpose |
|---|---|---|
| `server.port` | `8081` | HTTP port |
| `app.dynamodb.endpoint` | `http://localhost:8000` | DynamoDB endpoint. If blank, the app uses AWS with the standard credential chain (for example AWS_PROFILE). Region is US_WEST_2. |
| `app.base-url` | `http://localhost:8081` | Prefix for `shortUrl` values |
| `app.rate-limit.max-creates` | `60` | Create requests allowed per client IP in a 60-second window |
| `management.endpoints.web.exposure.include` | `health` | Only the health endpoint is exposed under actuator |

On startup the application creates the `links` table if it does not exist. The table has partition key `code` (String) and uses PAY_PER_REQUEST billing.

## API

### Create a link

`POST /api/links`

Request body:

```json
{"url": "https://example.com/some/long/path"}
```

Success, `201 Created`:

```json
{"code": "aB3xY9Q", "shortUrl": "http://localhost:8081/r/aB3xY9Q"}
```

- `code` is 7 characters, each a letter or digit.
- `url` must be a string. It must be an absolute http or https URI with a host, and at most 2048 characters. The stored value is the URL exactly as submitted.

Example:

```
curl -i -X POST http://localhost:8081/api/links -H 'Content-Type: application/json' -d '{"url": "https://example.com"}'
```

Errors return `400 Bad Request` with `{"error": "..."}`. Examples of invalid input: a missing or non-string `url`, a malformed or non-object JSON body, `ftp://example.com`, `example.com`, an empty string, or a URL longer than 2048 characters. Nothing is stored for a 400.

### Follow a link

`GET /r/{code}`

- `302 Found` with a `Location` header set to the stored URL. Each request adds exactly one click.
- `404 Not Found` with `{"error": "link not found"}` if the code is unknown or is not 7 letters or digits. Nothing changes in this case.

Example:

```
curl -i http://localhost:8081/r/aB3xY9Q
```

### Analytics

`GET /api/links/{code}/analytics`

- `200 OK` with `{"code": "aB3xY9Q", "clicks": 1}`. `clicks` is an integer. This request does not count a click.
- `404 Not Found` with `{"error": "link not found"}` if the code is unknown or malformed.

Example:

```
curl -i http://localhost:8081/api/links/aB3xY9Q/analytics
```

### Health

`GET /actuator/health` returns `200 OK` when the application is up.

## Rate limiting

Each client IP address may send at most 60 `POST /api/links` requests in any 60-second window. Every create attempt counts, including requests with invalid bodies. The check runs before the body is parsed.

When the limit is exceeded, the response is `429 Too Many Requests`:

```json
{"error": "rate limit exceeded: at most 60 link creations per 60 seconds"}
```

Notes:

- The client is identified by the servlet remote address. `X-Forwarded-For` is not trusted.
- Counts are held in memory for each application instance. With several instances, each instance applies its own limit.
- Other clients are not affected by one client's limit.
- The limit is set by `app.rate-limit.max-creates`.

## Error summary

| Endpoint | Condition | Status |
|---|---|---|
| `POST /api/links` | Invalid body or URL | 400 |
| `POST /api/links` | Rate limit exceeded | 429 |
| `POST /api/links` | No free code after 5 attempts | 500 |
| `GET /r/{code}` | Unknown or malformed code | 404 |
| `GET /api/links/{code}/analytics` | Unknown or malformed code | 404 |

All error bodies contain only the `error` field.

## Testing

```
mvn test
```

Tests that start the Spring context need DynamoDB Local running on http://localhost:8000, because startup creates the table. `HealthTest` checks that `/actuator/health` returns 200.

## Project layout

`src/main/java/dev/sravyav/shortener/`

- `ShortenerApplication`: Spring Boot entry point
- `DynamoConfig`: DynamoDB client bean
- `LinkTableInitializer`: creates the `links` table at startup if it is missing
- `LinkController`: the three HTTP endpoints
- `LinkService`: creates links and retries on code collisions
- `LinkRepository`: DynamoDB reads and writes (conditional put, atomic click update, consistent read)
- `CodeGenerator`: generates random 7-character codes with `SecureRandom`
- `UrlValidator`: validates the submitted URL
- `RateLimiter`: in-memory sliding-window limiter per client IP

## Design notes

- New codes are written with a conditional put (`attribute_not_exists(code)`). A collision causes a new code to be generated, up to 5 attempts in total.
- Clicks are incremented with an atomic `ADD clicks :one` update. The update only succeeds if the item exists, so an unknown code never creates an item.
- Analytics uses a consistent read and never writes.
- The rate limiter is implemented with `java.util.concurrent` and uses no extra dependencies. Stale entries are removed periodically.
- The application has no authentication, link expiry, or deletion.
