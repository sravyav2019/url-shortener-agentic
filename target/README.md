# URL shortener

A small URL shortener built with Java 21, Spring Boot 4.2 and DynamoDB. It creates random 7 character links, redirects to the original URL, counts clicks and reports them per link.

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

No endpoint requires authentication. The 400, 404 and 429 responses described below have a JSON body of the form `{"error": "message"}`.

### Create a link

`POST /api/links`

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

Posting the same URL again creates a new code.

| Status | When |
| --- | --- |
| 201 | The link was created |
| 400 | The body or URL is not acceptable, see below |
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

Returns 404 if the code does not exist. Codes are case-sensitive.

The click is counted before the response is sent. If counting fails, the failure is logged as a warning and the redirect is still returned.

### Read analytics

`GET /api/links/{code}/analytics`

```sh
curl http://localhost:8081/api/links/aB3xY9z/analytics
```

```json
{"code":"aB3xY9z","clicks":1}
```

A new link has 0 clicks. Returns 404 if the code does not exist.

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

The application creates the table at startup and waits for it to become active before it serves requests. An existing table is left as it is. If creation fails for any other reason, startup stops with an error containing:

```
Could not create DynamoDB table 'shortener-links'
```

Locally, the usual cause is that DynamoDB Local is not running at `app.dynamodb.endpoint`.

Links do not expire, and there is no API to edit or delete them.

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
| `LinkController` | The three endpoints and code generation |
| `UrlValidator` | Checks on submitted URLs |
| `InvalidUrlException` | Signals a rejected URL |
| `ApiExceptionHandler` | Turns invalid input into 400 responses |
| `RateLimitInterceptor` | Per-client limit on creating links |
| `WebConfig` | Applies the rate limit to `/api/links` |
| `LinkRepository` | Table creation and all DynamoDB access |
| `DynamoConfig` | DynamoDB client |
