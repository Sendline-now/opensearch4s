# Runtimes

[← back to the README](../README.md) · [all guides](README.md)

| | `opensearch4s-cats` | `opensearch4s-zio` | `opensearch4s-kyo` | `opensearch4s-rapid` |
| --- | --- | --- | --- | --- |
| Client | `Resource` | `ZIO[Scope, …]` or `ZLayer` | `… < Scope` | a function that uses it |
| Effect | any `F` with `Async` | `Task` | `A < (Async & Abort[Throwable])` | `Task` |
| Stream | `fs2.Stream[F, A]` | `ZStream[Any, Throwable, A]` | `Stream[A, Async & Abort[Throwable]]` | `rapid.Stream[A]` |

The calls are the same on all four, and the same tests run on each.

Acquire the client with the `OpenSearchClientResource` of the runtime, once per application: it holds the connection
pool. Closing it abandons the requests in flight.

## Cancellation

Cancelling the fiber that waits for an answer aborts the HTTP exchange and closes its connection. OpenSearch cancels a
search whose client has gone; a write may already have been done.

A stream that fails, is cancelled or stops early closes its scroll. One request is an exception to the rule above: the
search that opens the scroll. It is not aborted, because its answer has the only id the scroll can be closed by. The
fiber is free at once, and the scroll is closed when the answer comes.

Closing waits for the server for at most three seconds. A scroll that could not be closed, because the server did not
answer or the client was closed first, ends by itself after `keepAlive`.

## Code for any runtime

```scala
import opensearch4s.{Effect, OpenSearchClient}

def titleOf[F[*], S[*]](client: OpenSearchClient[F, S], id: String)(using F: Effect[F]): F[Option[String]] =
  F.map(client.index(Books).get(id))(_.map(_.title))
```

`CatsStream[F]`, `ZioStream`, `KStream` and `RapidStream` are the `S` of each runtime. A repository for any `F` of
cats-effect that also streams:

```scala
import fs2.Stream

import opensearch4s.runtime.cats.CatsStream
import opensearch4s.runtime.cats.CatsInstances.given

final class BookRepository[F[_]: Async](client: OpenSearchClient[F, CatsStream[F]]):
  private val books = client.index(Books)

  def find(id: String): F[Option[Book]] = books.get(id)
  def classics: Stream[F, Book]         = books.search(Books.tags === "classic").stream
```

## Kyo

A generic method that streams has to take a `Streamable[KStream, A]`, because kyo needs the `Tag` of the element type.
At a concrete type it is found without asking.

A stream that ends early, after `take` for example, closes its scroll in the background, so that request may leave a
moment after you have the result.

kyo is on a release candidate, so `opensearch4s-kyo` may have to change between minor versions.

## A runtime of your own

Two instances make a backend. `Effect[F]` is the effect: `fromFuture` has to cancel the future when the fiber is
cancelled, and what a function given to `map` or `flatMap` throws has to become an error of the effect.
`StreamBridge[F, S]` is the stream: `paged` acquires a resource, asks for pages until there is `None` and releases the
resource however the stream ends; `foldChunks` reads a stream in chunks.

`runtime/cats` is the shortest example. `RuntimeBehaviour`, in the tests of `testkit`, is the specification.
