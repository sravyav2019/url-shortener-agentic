# URL shortener

A small URL shortener built with Java 21, Spring Boot 4.2 and DynamoDB. It creates short links with a random 7 character code or a custom alias that you choose, and with an optional expiry that can be set or changed later. It redirects to the original URL, counts clicks and reports them per link. Links can be deleted, except those with [certain aliases](#delete-a-link).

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

The 10 KB limit on request bodies is not a property. It is fixed in code, see [Request body size](#request-body-size).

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

No endpoint requires authentication, and links have no owner. This is a known limitation: anyone who knows a code can change that link's expiry or, if the code can be [deleted](#delete-a-link), permanently delete the link, and the code is visible in every short URL. Aliases may also be easier to guess than random codes. This is acceptable only because the application is for local use.

The 400, 404, 409, 410, 413 and 429 responses described below have a JSON body of the form `{"error": "message"}`.

| Endpoint | Purpose |
| --- | --- |
| `POST /api/links` | Create a link |
| `GET /api/links/{code}` | Read a link's code, URL, click count and expiry, without counting a click |
| `PATCH /api/links/{code}` | Set or change a link's expiry |
| `DELETE /api/links/{code}` | Permanently delete a link |
| `GET /r/{code}` | Follow a link |
| `GET /api/links/{code}/analytics` | Read a link's click count and expiry |

`{code}` is a generated code or an alias. `DELETE` accepts only codes of exactly 7 letters or digits.

### Request body size

Every request body is limited to 10 KB, which is 10,240 bytes. The limit applies to every method and path, including `GET` and `DELETE`, and is checked before the request is processed. A body larger than the limit returns:

```
HTTP/1.1 413
Content-Type: application/json

{"error":"request body must not be larger than 10 KB"}
```

- A body of exactly 10,240 bytes is accepted. A body of 10,241 bytes or more is rejected.
- The size is taken from the `Content-Length` header when there is one. Otherwise, for example with chunked transfer encoding, the body is counted as it is read, and the request is rejected once it goes over the limit. The server may close the connection after sending the 413, so a client that is still sending may see a connection error instead of the response.
- Requests without a body are not affected.
- A rejected request makes no DynamoDB call, so nothing is created, changed or deleted.
- A `POST /api/links` request rejected for size counts towards the [create limit](#rate-limit), just as a 400 does. If the client is already over its limit, the response is 429 instead.

For example, with a file `large-body.json` that is larger than 10 KB:

```sh
curl -i -X POST http://localhost:8081/api/links \
  -H 'Content-Type: application/json' \
  --data-binary @large-body.json
```

```
HTTP/1.1 413
Content-Type: application/json

{"error":"request body must not be larger than 10 KB"}
```

### Create a link

`POST /api/links`

| Field | Type | Required | Notes |
| --- | --- | --- | --- |
| `url` | String | Yes | The URL to shorten |
| `expiresInDays` | Integer | No | 1 to 365. If omitted, the link has no expiry unless one is [set later](#change-an-expiry). |
| `alias` | String | No | The code to use: 4 to 20 letters, digits or hyphens, see [Custom aliases](#custom-aliases). If omitted, a random 7 character code is generated. |

With only a URL:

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

With an alias, which can be combined with `expiresInDays`:

```sh
curl -i -X POST http://localhost:8081/api/links \
  -H 'Content-Type: application/json' \
  -d '{"url": "https://example.com/some/page", "alias": "spring-sale"}'
```

```
HTTP/1.1 201
Content-Type: application/json

{"code":"spring-sale","shortUrl":"http://localhost:8081/r/spring-sale"}
```

Without an alias, posting the same URL again creates a new code.

| Status | When |
| --- | --- |
| 201 | The link was created |
| 400 | The body, URL, `expiresInDays` or `alias` is not acceptable, see below. No link is created. |
| 409 | The alias is already taken |
| 413 | The request body is larger than 10 KB, see [Request body size](#request-body-size). No link is created. |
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
- `alias` is present but is not a JSON string of 4 to 20 letters, digits or hyphens; `""`, `"abc"`, `"my_link"`, `"my link"`, `1234` and `null` are all rejected

If several fields are invalid, the error is for `url` first, then `expiresInDays`, then `alias`. A body larger than 10 KB is rejected with 413 before any of these checks.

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

An invalid `alias` returns:

```json
{"error":"alias must be 4 to 20 letters, digits or hyphens"}
```

Host names are not resolved through DNS, so a public name that points to a private address is accepted.

#### Custom aliases

- An alias is 4 to 20 characters, each from `A-Z`, `a-z`, `0-9` or `-`. Hyphens may be in any position. Accented and other non-ASCII letters or digits are not accepted.
- Aliases are case-sensitive, so `MyLink` and `mylink` are different links.
- The value is used exactly as sent. It is not trimmed or converted, so `" my-link"` is rejected.
- To get a generated code, leave the field out. An explicit `null` returns 400.
- An alias cannot be added to or changed on an existing link.
- Unless an alias is exactly 7 letters or digits, its link [cannot be deleted](#delete-a-link) through the API.

If the alias is already the code of any link, chosen or generated, the response is:

```
HTTP/1.1 409
Content-Type: application/json

{"error":"alias is already taken"}
```

- The existing link is not changed, and no other code is generated instead.
- This applies even if the URL is the same or the existing link has expired. An expired link keeps its alias.
- If several requests claim the same unused alias at once, one returns 201 and the others return 409.
- All fields are checked first, so a request with an invalid field returns 400 even if its alias is taken.

The AWS SDK retries transient failures, so in rare cases a request that did create the link returns 409, because the first attempt succeeded but its response was lost.

### Read a link

`GET /api/links/{code}`

Returns a link's code, original URL, click count and expiry. Reading the details does not count as a click, and nothing stored is changed, so repeated reads are safe. The code can be a generated code or any alias, and is case-sensitive.

```sh
curl -i http://localhost:8081/api/links/aB3xY9z
```

```
HTTP/1.1 200
Content-Type: application/json

{"code":"aB3xY9z","url":"https://example.com/some/page","clicks":1}
```

If the link has an expiry, the response also includes `expiresAt`, in the same format as the other endpoints:

```
HTTP/1.1 200
Content-Type: application/json

{"code":"Qw7Lm2p","url":"https://example.com/some/page","clicks":1,"expiresAt":"2027-01-23T10:15:30Z"}
```

The field is absent if the link has no expiry.

| Status | When |
| --- | --- |
| 200 | The link exists and has not expired |
| 404 | The code does not exist, or is not of a valid code or alias form. No database lookup is made for a code of the wrong form. |
| 410 | The link has expired. The response has no URL, click count or expiry. |
| 413 | The request body is larger than 10 KB, see [Request body size](#request-body-size). The link is not read. |

The 404 response is:

```json
{"error":"link not found"}
```

An expired link returns:

```
HTTP/1.1 410
Content-Type: application/json
Cache-Control: no-store

{"error":"link has expired"}
```

To make an expired link work again, [change its expiry](#change-an-expiry). These requests are not rate limited.

### Change an expiry

`PATCH /api/links/{code}`

Sets the expiry of an existing link, or replaces the one it has. The code can be a generated code or any alias.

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
- The URL and click count never change, even if the link is being followed at the same time. Other fields in the body, such as `url` and `alias`, are ignored.
- If several requests change the same link at once, the last write wins.
- An expiry can be replaced but not removed: `null` returns 400.
- These requests are not rate limited and do not count towards the limit on creating links.

| Status | When |
| --- | --- |
| 200 | The expiry was set |
| 400 | The body or `expiresInDays` is not acceptable. Nothing is changed. |
| 404 | The code does not exist. No link is created. |
| 413 | The request body is larger than 10 KB, see [Request body size](#request-body-size). Nothing is changed. |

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

Only codes of exactly 7 letters or digits can be deleted. This covers every generated code and aliases of that form, such as `MyLink1`. Links with any other alias, such as `spring-sale` or `abcdefgh`, cannot be deleted through the API: the response is 404 and the link keeps working.

```sh
curl -i -X DELETE http://localhost:8081/api/links/Qw7Lm2p
```

```
HTTP/1.1 204
```

| Status | When |
| --- | --- |
| 204 | The link was deleted. The response has no body. |
| 404 | The code does not exist, has already been deleted or is not exactly 7 letters or digits, even if an alias link with that code exists |
| 413 | The request body is larger than 10 KB, see [Request body size](#request-body-size). Nothing is deleted. |

The 404 response is:

```json
{"error":"link not found"}
```

- There is no ownership check: anyone who knows the code can delete the link. This is acceptable only because the application is for local use.
- Expired links and links without an expiry can be deleted too.
- Afterwards, following the link, reading its details or analytics, changing its expiry with a valid body and deleting it again all return 404.
- If the deleted code was an alias, the alias can be used again for a new link.
- Codes are case-sensitive. Other links are not affected, including links to the same URL.
- If several requests delete the same link at once, one returns 204 and the others return 404.
- No request body is needed. A body of up to 10 KB is ignored, and a larger body returns 413.
- These requests are not rate limited and do not count towards the limit on creating links.

If DynamoDB fails during the delete, the response is 500. The AWS SDK retries transient failures, so in rare cases a request that did delete the link returns 404, because the first attempt succeeded but its response was lost.

### Follow a link

`GET /r/{code}`

The code can be a generated code or any alias.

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
| 413 | The request body is larger than 10 KB, see [Request body size](#request-body-size). No click is counted. |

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

The code can be a generated code or any alias. To read the URL as well, use [Read a link](#read-a-link).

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

Analytics remain available after a link has expired, but not after it has been deleted. A new link has 0 clicks. Returns 404 if the code does not exist, and 413 if the request body is larger than 10 KB, see [Request body size](#request-body-size).

### Rate limit

Each client can make 60 `POST /api/links` requests in any 60 second window. Further requests return 429:

```json
{"error":"Too many requests, try again later"}
```

- Requests that return 400, 409 or 413 count towards the limit. Requests that return 429 do not.
- Only creating links is limited. The other endpoints, including `GET /api/links/{code}`, `PATCH` and `DELETE /api/links/{code}`, are not, and they still work when a client has used up its limit.
- A client is identified by its remote address. `X-Forwarded-For` is ignored, so behind a reverse proxy all users share the proxy's limit.
- The limit is held in memory, so each application instance counts separately and a restart resets it.

## Data storage

All data is in one DynamoDB table, `shortener-links`, with on-demand billing.

| Attribute | Type | Notes |
| --- | --- | --- |
| `code` | String | Partition key. A generated code of 7 base62 characters, or an alias of 4 to 20 letters, digits or hyphens, stored as submitted. |
| `url` | String | The URL as submitted |
| `clicks` | Number | Starts at 0, incremented atomically |
| `expiresAt` | Number | Expiry time in epoch seconds (UTC). Absent if the link has no expiry. |

The application creates the table at startup and waits for it to become active before it serves requests. An existing table is left as it is. If creation fails for any other reason, startup stops with an error containing:

```
Could not create DynamoDB table 'shortener-links'
```

Locally, the usual cause is that DynamoDB Local is not running at `app.dynamodb.endpoint`.

Aliases and generated codes share the `code` key, and nothing records which kind a code is. Aliases need no migration of an existing table.

Creating a link is a single conditional `PutItem` that succeeds only if the code is not in use, so it cannot overwrite an existing link. If the code is in use, a request with an alias returns 409, and a request without one tries another random code, up to 5 in total.

Reading a link's details is a single consistent `GetItem`. It makes no write, so it never changes `clicks` or any other attribute.

Links have no expiry unless one was given at creation or set later with `PATCH /api/links/{code}`. Links created before expiry was supported have no `expiresAt` attribute and need no migration.

Changing an expiry is a single conditional update that writes only `expiresAt`, so it cannot create a link, change a URL or lose clicks counted at the same time. If the code is not exactly 7 letters or digits, the link is read first and the update is sent only if the link exists.

Deleting a link is a single conditional `DeleteItem` that removes the whole item, including its click count. A click or expiry change at the same time cannot recreate it.

Expired links are never removed automatically, so that their analytics still work and they can be made to work again. They stay in the table until they are deleted, and those that [cannot be deleted through the API](#delete-a-link) stay until their item is removed directly in DynamoDB. Do not enable DynamoDB TTL on `expiresAt`: it would delete expired links, and both their short URLs and their analytics would then return 404.

There is no API to change a link's URL or code, or to remove an expiry.

## Tests

The tests start the application, so DynamoDB Local must be running at `app.dynamodb.endpoint`:

```sh
mvn test
```

The tests share the `shortener-links` table with a locally running application. Some of them expect the codes `abcdefgh` and `abc-def` not to exist, so do not use these as aliases in the DynamoDB Local instance that the tests use.

## Code layout

The classes are in `src/main/java/dev/sravyav/shortener`.

| Class | Role |
| --- | --- |
| `ShortenerApplication` | Entry point |
| `LinkController` | The link endpoints, including reading a link's details, code generation, and alias and expiry checks |
| `UrlValidator` | Checks on submitted URLs |
| `InvalidUrlException` | Signals a rejected URL |
| `InvalidExpiryException` | Signals a rejected `expiresInDays` or a rejected body when changing an expiry |
| `InvalidAliasException` | Signals a rejected `alias` |
| `ApiExceptionHandler` | Turns invalid input into 400 responses |
| `BodySizeLimitFilter` | Rejects request bodies larger than 10 KB with 413 before any controller reads them. An oversized `POST /api/links` is counted by the create limit. |
| `RateLimitInterceptor` | Per-client limit on creating links, also used by `BodySizeLimitFilter` |
| `WebConfig` | Applies the rate limit to `/api/links` for `POST` only |
| `LinkRepository` | Table creation and all DynamoDB access |
| `DynamoConfig` | DynamoDB client |
