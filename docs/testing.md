# Testing

[← back to the README](../README.md) · [all guides](README.md)

Whether a query finds the right documents depends on analysis and scoring, and only OpenSearch can tell. Test that
against a container. For everything around it (what your code sends, and what it does with an answer or a failure)
`opensearch4s-testkit` has `FakeBackend`:

```scala
libraryDependencies += "now.sendline" %% "opensearch4s-testkit" % "0.1.0" % Test
```

```scala
import opensearch4s.testkit.{Answer, FakeBackend}

val backend = FakeBackend.answering {
  case request if request.path.endsWith("/_search")   => Answer.hits()
  case request if request.path.startsWith("/books/_doc") => Answer.error(429, "rejected_execution_exception", "queue is full")
}

OpenSearchClientResource.fromBackend[IO](FakeBackend.Settings, backend).use { client =>
  for
    found <- client.index(Books).search(Books.tags === "sf").documents
    saved <- client.index(Books).save(dune).attempt
  yield
    assert(found.isEmpty && saved.isLeft)
    assert(backend.requests.map(_.toString) == List("POST /books/_search", "PUT /books/_doc/1"))
}
```

* `FakeBackend.inOrder(first, second)` answers the requests one after another.
* `Answer.hits(source*)` is a search answer with those documents, given as JSON: `Answer.hits(RawJson.of(dune).text)`.
  `Answer.scrolled` is a page of a stream. `Answer.saved(id)`, `Answer.savedAll(id*)` and `Answer.acknowledged` answer a
  write, a bulk and a change of an index. `Answer.Json(status, body, headers)` is anything.
* `Answer.Broken(error)` is a connection that failed. `Answer.Never` does not answer: use it to test cancellation, and
  look at `backend.cancelled`.
* The results and errors of the client have no public constructors, so that fields can be added to them later. Make them
  the way the client does, from an answer.
* `FakeBackend.Settings` does not retry. A request it has no answer for fails and says which.

`query.json`, `search.body` and `Books.indexBody` give the JSON without any client.
