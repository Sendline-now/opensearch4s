# Connecting

[← back to the README](../README.md) · [all guides](README.md)

```scala
import scala.concurrent.duration.DurationInt

import opensearch4s.ClientSettings
import opensearch4s.http.RetryPolicy

val settings = ClientSettings
  .of("https://search-1:9200", "https://search-2:9200")
  .withBasicAuth("shop", "secret")
  .withRequestTimeout(10.seconds)     // 30 seconds unless you say otherwise; for the whole answer, body included
  .withConnectTimeout(2.seconds)      // 5 seconds
  .withMaxBulkBytes(50 * 1024 * 1024) // 8 MB
  .withMaxConcurrentRequests(200)     // 100
  .withNodeRest(10.seconds)           // 30 seconds; how long a node that refused a connection is passed over
  .withRetryPolicy(RetryPolicy(attempts = 3, firstDelay = 100.millis, longestDelay = 1.second))
```

The settings' `toString` shows the nodes and nothing else, so it is safe to log.

## Nodes and retries

Requests go round the nodes you name. A node that refuses a connection is passed over for a while. The client does not
discover other nodes; behind a load balancer, name the balancer.

Each request under way has a connection of its own. Beyond `maxConcurrentRequests`, requests wait for their turn inside
the client, and the wait counts towards their timeout. Closing a scroll goes ahead of the others, so that streams given up
under load do not pile up on the server.

| What happened | Is the request sent again? |
| --- | --- |
| the connection could not be made | yes, to every other node that may be up. These do not count as attempts |
| status 429 | yes, after a delay; but not `updateAll`, `deleteAll` or a page of a stream, which may be half done |
| status 502, 503 or 504, or a connection broken midway | only a read: a write may have been done |
| the timeout passed | no |

Up to `attempts` times in all, 4 by default. Delays double from `firstDelay` to `longestDelay`, with jitter. If the server
sends `Retry-After`, the client waits that long, or gives up at once when it is longer than `longestDelay`.
The date form of `Retry-After` works too. `RetryPolicy.Never` turns the repeating off, for the commands of a bulk as well, but not the search for a node that is up,
and except that the JDK's client repeats a `GET` once by itself when the connection breaks.

A load balancer may drop idle connections without a word. The first write after a quiet spell can then fail with
`ConnectionLost`, because the client cannot tell whether it was done. If that happens, set the system property
`jdk.httpclient.keepalive.timeout` to fewer seconds than the balancer's idle timeout.

`index.withTimeout(2.minutes)` overrides the timeout for one index, which a large `updateAll` or `deleteAll` needs.

## Authentication

```scala
import opensearch4s.http.Authentication

settings.withBasicAuth("shop", "secret")
settings.withAuthentication(Authentication.bearer(() => currentToken())) // asked on every request
```

`Authentication` is a trait with one method, from a request to its headers, if you need something else.

## TLS

A public certificate needs nothing. For a private CA, or a client certificate, point at the PEM files:

```scala
import java.nio.file.Path

import opensearch4s.OpenSearchTls

settings.withSslContext(OpenSearchTls.trustingCa(Path.of("/etc/search/ca.pem")))
settings.withSslContext(OpenSearchTls.mutual(Path.of("ca.pem"), Path.of("client.pem"), Path.of("client.key")))
```

## AWS

`opensearch4s-aws` signs requests with Signature Version 4:

```scala
import opensearch4s.aws.{AwsCredentials, AwsService, AwsSigV4}

settings.withAuthentication(AwsSigV4.fromEnvironment("eu-central-1"))
settings.withAuthentication(AwsSigV4("eu-central-1", AwsService.Serverless)(() => AwsCredentials("key", "secret", Some("session"))))
```

The credentials are asked for on every request, so a provider that refreshes them works. The module does not depend on
the AWS SDK; to use its provider chain, call it inside the function and cache what it returns.

The signatures match the test vectors AWS publishes. The client has not been run against AWS itself yet.
Serverless lacks parts of the API of OpenSearch, and which of them this client needs is not known: check what you use,
`stream`, `withRefresh` and `health` above all.

## Health

```scala
client.ping   // false when no node answers; an error when one does and refuses the credentials
client.info   // name and version
client.health // Green, Yellow or Red, with the numbers of nodes and shards
```

## Any other request

`client.execute` sends a request of your own to a node, with the same authentication, and gives back the status, the
headers and the body whatever they are:

```scala
import opensearch4s.http.{HttpMethod, HttpRequest, Repeat}

val request = HttpRequest(HttpMethod.Post, "_reindex")
  .withParam("wait_for_completion", "false")
  .withHeader("X-Opaque-Id", "nightly")
  .withBody(opensearch4s.json.RawJson("""{"source":{"index":"a"},"dest":{"index":"b"}}"""))

client.execute(request).map(response => (response.status, response.header("Content-Type"), response.text))
```

Give the path in segments, `HttpRequest(HttpMethod.Post, "books", "_analyze")`: each is escaped, a slash in it too.
Only `GET` and `HEAD` are repeated after a failure. `withRepeat(Repeat.Always)` says that the request is a read, and
`withRepeat(Repeat.WhenRefused)` that nothing is done when the answer is 429.

## Another HTTP client

`HttpBackend` is the transport: a request in, a `CompletableFuture` out. Wrap the default one to log or measure:

```scala
import java.net.URI

import opensearch4s.http.{HttpBackend, HttpRequest}

final class Logged(inner: HttpBackend) extends HttpBackend:
  def send(node: URI, request: HttpRequest, headers: Vector[(String, String)]) =
    println(s"$node $request")
    inner.send(node, request, headers)

  def close(): Unit = inner.close()

OpenSearchClientResource.fromBackend[IO](settings, Logged(HttpBackend.jdk(settings)))
```

A backend gets every attempt, retries included. It has to honour `request.timeout` and the settings' timeouts and
`maxConcurrentRequests` itself, the timeout for the body as well as the headers, and to stop the exchange when the future
it returned is cancelled.
