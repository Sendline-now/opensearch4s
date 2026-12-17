# Errors

[← back to the README](../README.md) · [all guides](README.md)

Everything that goes wrong with a request is an `OpenSearchError`, raised in your effect:

```scala
import opensearch4s.OpenSearchError

client.index(Books).insert(dune).void.recoverWith {
  case _: OpenSearchError.VersionConflict    => IO.println("already there")
  case error: OpenSearchError.Rejected       => IO.println(error.details.reason) // any refusal by the server
}
```

| Error | Raised when |
| --- | --- |
| `IndexNotFound`, `IndexAlreadyExists` | what they say |
| `DocumentMissing` | `update` found no document. `get` returns `None` and `delete` returns `false` instead |
| `VersionConflict` | `insert` on a taken id, or a write that expected another version |
| `InvalidRequest` | status 400: a query, a script or a document the server does not take |
| `Unauthorized`, `Forbidden` | status 401, 403 |
| `TooManyRequests` | status 429, after the retries |
| `Failed` | any other status |
| `MappingMismatch` | `createIfAbsent` found the index with another mapping; `differences` says where |
| `BulkFailed` | a command of a `bulk` failed; `result` says which, and what was written |
| `BulkInterrupted` | a later request of a large `bulk` failed as a whole; `result` has the commands answered before, `reason` is the failure |
| `SaveStreamFailed` | a chunk of `saveStream` failed; `saved` documents before it were saved, `reason` is the failure |
| `ByQueryFailed` | `updateAll` or `deleteAll` stopped halfway; `result` says how much was done, `failures` why |
| `PartialResults` | some shards failed or were not there. See [Searching](searching.md#partial-answers) |
| `CursorMismatch` | `after` was given a cursor that a search with another sort made |
| `NotAcknowledged` | the cluster did not confirm a change of an index or an alias in time. It **may still be carried out** |
| `DecodingFailed` | the answer is not what the model says, or not one of OpenSearch at all; `error.path` is where |
| `Unreachable` | no node took the request. Nothing was done |
| `ConnectionLost` | the connection broke before the answer came. A write **may have been done** |
| `Timeout` | no whole answer within the request timeout. A write **may have been done** |

Those down to `Failed` are `Rejected` and have `details`: the status, OpenSearch's own `kind` and `reason`, and its causes.

After `ConnectionLost` or `Timeout` it is safe to repeat a `save` or a `delete` by id. An `increment`, or a `save` into a
`KeylessIndex`, could be done twice.

A message names the request's method and path. It does not contain documents, credentials or request bodies, but the
reason OpenSearch gives may quote the value it refused.

Mistakes in calling the library are not `OpenSearchError`s: a negative `limit`, for example, throws an
`IllegalArgumentException` where you write it. Neither is a client used after it was closed, which fails with an
`IllegalStateException`; the requests that closing it cuts off fail with a `CancellationException`.
