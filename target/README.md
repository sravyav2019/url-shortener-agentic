# URL shortener

A small URL shortener built with Java 21, Spring Boot 4.2 and DynamoDB. It creates random 7 character links with an optional expiry that can be set or changed later, redirects to the original URL, counts clicks and reports them per link. Links can be deleted.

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

The credentials need `dynamodb:CreateTable`, `dynamodb:DescribeTable`, `dynamodb:PutItem`, `dynamodb:GetItem`, `dynamodb:UpdateItem` and `dynamodb:DeleteItem` on the `shortener-links` table. `mvn package` runs the tests, so DynamoDB Local must be running.

## API

No endpoint requires authentication, and links have no owner. This is a known limitation: anyone who knows a code can change that link's expiry or permanently delete the link, and the code is visible in every short URL. This is acceptable only because the application is for local use.

The 400, 404, 410 and 429 responses described below have a JSON body of the form `{"error": "message"}`.

| Endpoint | Purpose |
| --- | --- |
| `POST /api/links` | Create a link |
| `PATCH /api/links/{code}` | Set or change a link's expiry |
| `DELETE /api/links/{code}` | Permanently delete a link |
| `GET /r/{code}` | Follow a link |
| `GET /api/links/{code}/analytics` | Read a link's click count and expiry |

### Create a link

`POST /api/links`

| Field | Type | Required | Notes |
| --- | --- | --- | --- |
| `url` | String | Yes | The URL to shorten |
| `expiresInDays` | Integer | No | 1 to 365. If omitted, the link has no expiry unless one is [set later](#change-an-expiry). |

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

`expiresAt` is an ISO-8601 UTC time in whole seconds: the creation time plus `expiresInDays` periods of exactly 24 hours. The field is absent if the link is created without an expiry.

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

### Change an expiry

`PATCH /api/links/{code}`

Sets the expiry of an existing link, or replaces the one it has.

| Field | Type | Required | Notes |
| --- | --- | --- | --- |
| `expiresInDays` | Integer | Yes | 1 to 365, counted from the time of this request |

```sh
curl -i -X PATCH http://localhost:8081/api/links/Qw7Lm2p \
  -H 'Content-Type: application/json' \
  -d '{"expiresInDays": 30}'
```

```
HTTP/1.1 200
Content-Type: application/json

{"code":"Qw7Lm2p","expiresAt":"2027-01-23T10:15:30Z"}
```

`expiresAt` is an ISO-8601 UTC time in whole seconds: the time of the request plus `expiresInDays` periods of exactly 24 hours. It does not depend on the old expiry, so the new one may be earlier or later.

- It works for links that have no expiry, including links created before expiry was supported.
- An expired link works again, and its click count continues from where it was.
- The URL and click count never change, even if the link is being followed at the same time. Other fields in the body, such as `url`, are ignored.
- If several requests change the same link at once, the last write wins.
- An expiry can be replaced but not removed: `null` returns 400.
- These requests are not rate limited and do not count towards the limit on creating links.

| Status | When |
| --- | --- |
| 200 | The expiry was set |
| 400 | The body or `expiresInDays` is not acceptable. Nothing is changed. |
| 404 | The code does not exist. No link is created. |

The body is checked first, so an invalid body returns 400 even if the code does not exist.

If `expiresInDays` is missing or is not a JSON integer from 1 to 365, the response is 400. The same values are rejected as when creating a link, including `0`, `366`, `1.5`, `7.0`, `"7"`, `true` and `null`:

```json
{"error":"expiresInDays must be a whole number from 1 to 365"}
```

If the body is missing, is not valid JSON or is not a JSON object, the response is 400 with:

```json
{"error":"request body must be a JSON object with expiresInDays"}
```

If the code does not exist, the response is 404 with:

```json
{"error":"link not found"}
```

### Delete a link

`DELETE /api/links/{code}`

Permanently deletes a link and its click count. This cannot be undone.

```sh
curl -i -X DELETE http://localhost:8081/api/links/Qw7Lm2p
```

```
HTTP/1.1 204
```

| Status | When |
| --- | --- |
| 204 | The link was deleted. The response has no body. |
| 404 | The code does not exist, is not 7 base62 characters or has already been deleted |

The 404 response is:

```json
{"error":"link not found"}
```

- There is no ownership check: anyone who knows the code can delete the link. This is acceptable only because the application is for local use.
- Expired links and links without an expiry can be deleted too.
- Afterwards, following the link, reading its analytics, changing its expiry with a valid body and deleting it again all return 404.
- Codes are case-sensitive. Other links are not affected, including links to the same URL.
- If several requests delete the same link at once, one returns 204 and the others return 404.
- No request body is needed, and any body is ignored.
- These requests are not rate limited and do not count towards the limit on creating links.

If DynamoDB fails during the delete, the response is 500. The AWS SDK retries transient failures, so in rare cases a request that did delete the link returns 404, because the first attempt succeeded but its response was lost.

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
| 404 | The code does not exist or the link was deleted, even if it had expired. Codes are case-sensitive. |
| 410 | The link has expired |

The click is counted before the redirect is sent. If counting fails, the failure is logged as a warning and the redirect is still returned. This includes a link that is deleted while it is being followed.

A link is expired from the moment `expiresAt` is reached. Following it then does not count a click and returns:

```
HTTP/1.1 410
Content-Type: application/json
Cache-Control: no-store

{"error":"link has expired"}
```

To make an expired link work again, [change its expiry](#change-an-expiry).

### Read analytics

`GET /api/links/{code}/analytics`

```sh
curl http://localhost:8081/api/links/aB3xY9z/analytics
```

```json
{"code":"aB3xY9z","clicks":1}
```

If the link has an expiry, the response includes its current `expiresAt`, whether that was set at creation or changed later:

```json
{"code":"Qw7Lm2p","clicks":1,"expiresAt":"2027-01-23T10:15:30Z"}
```

Analytics remain available after a link has expired, but not after it has been deleted. A new link has 0 clicks. Returns 404 if the code does not exist.

### Rate limit

Each client can make 60 `POST /api/links` requests in any 60 second window. Further requests return 429:

```json
{"error":"Too many requests, try again later"}
```

- Requests that return 400 count towards the limit. Requests that return 429 do not.
- Only creating links is limited. The other endpoints, including `PATCH` and `DELETE /api/links/{code}`, are not, and they still work when a client has used up its limit.
- A client is identified by its remote address. `X-Forwarded-For` is ignored, so behind a reverse proxy all users share the proxy's limit.
- The limit is held in memory, so each application instance counts separately and a restart resets it.

## Data storage

All data is in one DynamoDB table, `shortener-links`, with on-demand billing.

| Attribute | Type | Notes |
| --- | --- | --- |
| `code` | String | Partition key, 7 base62 characters |
| `url` | String | The URL as submitted |
| `clicks` | Number | Starts at 0, incremented atomically |
| `expiresAt` | Number | Expiry time in epoch seconds (UTC). Absent if the link has no expiry. |

The application creates the table at startup and waits for it to become active before it serves requests. An existing table is left as it is. If creation fails for any other reason, startup stops with an error containing:

```
Could not create DynamoDB table 'shortener-links'
```

Locally, the usual cause is that DynamoDB Local is not running at `app.dynamodb.endpoint`.

Links have no expiry unless one was given at creation or set later with `PATCH /api/links/{code}`. Links created before expiry was supported have no `expiresAt` attribute and need no migration.

Changing an expiry is a single conditional update that writes only `expiresAt`, so it cannot create a link, change a URL or lose clicks counted at the same time.

Deleting a link is a single conditional `DeleteItem` that removes the whole item, including its click count. A click or expiry change at the same time cannot recreate it.

Expired links are kept in the table until they are deleted, so that their analytics still work and they can be made to work again. Do not enable DynamoDB TTL on `expiresAt`: it would delete expired links, and both their short URLs and their analytics would then return 404.

There is no API to change a link's URL or remove an expiry.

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
| `LinkController` | The link endpoints, code generation and expiry checks |
| `UrlValidator` | Checks on submitted URLs |
| `InvalidUrlException` | Signals a rejected URL |
| `InvalidExpiryException` | Signals a rejected `expiresInDays` or a rejected body when changing an expiry |
| `ApiExceptionHandler` | Turns invalid input into 400 responses |
| `RateLimitInterceptor` | Per-client limit on creating links |
| `WebConfig` | Applies the rate limit to `/api/links` |
| `LinkRepository` | Table creation and all DynamoDB access |
| `DynamoConfig` | DynamoDB client |
