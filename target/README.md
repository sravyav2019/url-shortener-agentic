# URL shortener

A small URL shortener built with Java 21, Spring Boot 4.2 and DynamoDB. It creates random 7 character links with an optional expiry, redirects to the original URL, counts clicks and reports them per link.

## Requirements

- Java 21
- Maven
- DynamoDB: DynamoDB Local for development and tests, or a table in AWS

## Run locally

Start DynamoDB Local on port 8000, for example with Docker:

```sh
docker run --rm -p 8000:8000 amazon/dynamodb-local
```

Then start the application:

```sh
mvn spring-boot:run
```

It listens on http://localhost:8081. Check that it is up:

```sh
curl http://localhost:8081/actuator/health
```

## Configuration

Set in `src/main/resources/application.properties`, or override with environment variables or command line arguments.

| Property | Default | Purpose |
| --- | --- | --- |
| `server.port` | `8081` | HTTP port |
| `app.base-url` | `http://localhost:8081` | Prefix of every `shortUrl`. Trailing slashes are removed. |
| `app.dynamodb.endpoint` | `http://localhost:8000` | DynamoDB endpoint. Leave blank to use AWS. |
| `server.tomcat.max-http-response-header-size` | `32KB` | Leaves room for long URLs in the `Location` header |
| `management.endpoints.web.exposure.include` | `health` | Exposed actuator endpoints |

If you change `server.port`, change `app.base-url` to match. The short URL uses the property, not the request's host or port.

### Using AWS DynamoDB

With a blank endpoint the application uses the standard AWS credential chain and the `us-west-2` region, which is set in `DynamoConfig`:

```sh
mvn package
AWS_PROFILE=my-profile java -jar target/shortener-0.1.0.jar \
  --app.dynamodb.endpoint= \
  --app.base-url=https://short.example.com
```

The credentials need `dynamodb:CreateTable`, `dynamodb:DescribeTable`, `dynamodb:PutItem`, `dynamodb:GetItem` and `dynamodb:UpdateItem` on the `shortener-links` table. `mvn package` runs the tests, so DynamoDB Local must be running.

## API

No endpoint requires authentication. The 400, 404, 410 and 429 responses described below have a JSON body of the form `{"error": "message"}`.

### Create a link

`POST /api/links`

| Field | Type | Required | Notes |
| --- | --- | --- | --- |
| `url` | String | Yes | The URL to shorten |
| `expiresInDays` | Integer | No | 1 to 365. If omitted, the link never expires. |

Without an expiry:

```sh
curl -i -X POST http://localhost:8081/api/links \
  -H 'Content-Type: application/json' \
  -d '{"url": "https://example.com/some/page"}'
```

```
HTTP/1.1 201
Content-Type: application/json

{"code":"aB3xY9z","shortUrl":"http://localhost:8081/r/aB3xY9z"}
```

With an expiry:

```sh
curl -i -X POST http://localhost:8081/api/links \
  -H 'Content-Type: application/json' \
  -d '{"url": "https://example.com/some/page", "expiresInDays": 7}'
```

```
HTTP/1.1 201
Content-Type: application/json

{"code":"Qw7Lm2p","shortUrl":"http://localhost:8081/r/Qw7Lm2p","expiresAt":"2026-12-31T10:15:30Z"}
```

`expiresAt` is an ISO-8601 UTC time in whole seconds: the creation time plus `expiresInDays` periods of exactly 24 hours. The field is absent if the link never expires.

Posting the same URL again creates a new code.

| Status | When |
| --- | --- |
| 201 | The link was created |
| 400 | The body, URL or `expiresInDays` is not acceptable, see below |
| 429 | The client is over the rate limit |

A request returns 400 when:

- the body is missing or is not valid JSON, or `url` is missing or blank
- the URL cannot be parsed or has no host; raw spaces and raw Unicode host names are not accepted
- the scheme is not `http` or `https`
- the URL is longer than 2048 characters
- the host is `localhost` or ends in `.localhost`
- the host is a loopback, private, link-local or unspecified IPv4 or IPv6 address, or is in `0.0.0.0/8`
- the host is an IPv4 address in any form other than plain dotted decimal, such as `2130706433`, `0x7f000001` or `127.1`
- the host is an IPv6 address with a zone identifier
- `expiresInDays` is present but is not a JSON integer from 1 to 365; `0`, `366`, `1.5`, `7.0`, `"7"`, `true` and `null` are all rejected

For example:

```sh
curl -i -X POST http://localhost:8081/api/links \
  -H 'Content-Type: application/json' \
  -d '{"url": "http://192.168.1.10/"}'
```

```
HTTP/1.1 400
Content-Type: application/json

{"error":"url must not point to a private address"}
```

An invalid `expiresInDays` returns:

```json
{"error":"expiresInDays must be a whole number from 1 to 365"}
```

Host names are not resolved through DNS, so a public name that points to a private address is accepted.

### Follow a link

`GET /r/{code}`

```sh
curl -i http://localhost:8081/r/aB3xY9z
```

```
HTTP/1.1 302
Location: https://example.com/some/page
Cache-Control: no-store
```

| Status | When |
| --- | --- |
| 302 | The link exists and has not expired |
| 404 | The code does not exist. Codes are case-sensitive. |
| 410 | The link has expired |

The click is counted before the redirect is sent. If counting fails, the failure is logged as a warning and the redirect is still returned.

A link is expired from the moment `expiresAt` is reached. Following it then does not count a click and returns:

```
HTTP/1.1 410
Content-Type: application/json
Cache-Control: no-store

{"error":"link has expired"}
```

### Read analytics

`GET /api/links/{code}/analytics`

```sh
curl http://localhost:8081/api/links/aB3xY9z/analytics
```

```json
{"code":"aB3xY9z","clicks":1}
```

If the link has an expiry, the response includes the same `expiresAt` that was returned when it was created:

```json
{"code":"Qw7Lm2p","clicks":1,"expiresAt":"2026-12-31T10:15:30Z"}
```

Analytics remain available after a link has expired. A new link has 0 clicks. Returns 404 if the code does not exist.

### Rate limit

Each client can make 60 `POST /api/links` requests in any 60 second window. Further requests return 429:

```json
{"error":"Too many requests, try again later"}
```

- Requests that return 400 count towards the limit. Requests that return 429 do not.
- A client is identified by its remote address. `X-Forwarded-For` is ignored, so behind a reverse proxy all users share the proxy's limit.
- The limit is held in memory, so each application instance counts separately and a restart resets it.

## Data storage

All data is in one DynamoDB table, `shortener-links`, with on-demand billing.

| Attribute | Type | Notes |
| --- | --- | --- |
| `code` | String | Partition key, 7 base62 characters |
| `url` | String | The URL as submitted |
| `clicks` | Number | Starts at 0, incremented atomically |
| `expiresAt` | Number | Expiry time in epoch seconds (UTC). Absent if the link never expires. |

The application creates the table at startup and waits for it to become active before it serves requests. An existing table is left as it is. If creation fails for any other reason, startup stops with an error containing:

```
Could not create DynamoDB table 'shortener-links'
```

Locally, the usual cause is that DynamoDB Local is not running at `app.dynamodb.endpoint`.

Links expire only if `expiresInDays` was given when they were created. Links created before expiry was supported have no `expiresAt` attribute, so they never expire and need no migration.

Expired links are kept in the table so that their analytics still work. Do not enable DynamoDB TTL on `expiresAt`: it would delete expired links, and both their short URLs and their analytics would then return 404.

There is no API to edit or delete links, or to change an expiry.

## Tests

The tests start the application, so DynamoDB Local must be running at `app.dynamodb.endpoint`:

```sh
mvn test
```

## Code layout

The classes are in `src/main/java/dev/sravyav/shortener`.

| Class | Role |
| --- | --- |
| `ShortenerApplication` | Entry point |
| `LinkController` | The three endpoints, code generation and expiry checks |
| `UrlValidator` | Checks on submitted URLs |
| `InvalidUrlException` | Signals a rejected URL |
| `InvalidExpiryException` | Signals a rejected `expiresInDays` |
| `ApiExceptionHandler` | Turns invalid input into 400 responses |
| `RateLimitInterceptor` | Per-client limit on creating links |
| `WebConfig` | Applies the rate limit to `/api/links` |
| `LinkRepository` | Table creation and all DynamoDB access |
| `DynamoConfig` | DynamoDB client |
