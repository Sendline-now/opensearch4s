# Design notes

[← back to the README](README.md)

Why `opensearch4s` is shaped the way it is. What it does is in the [guides](docs/README.md).

* [The index is a value you write down](#the-index-is-a-value-you-write-down)
* [The type of a field is its mapping](#the-type-of-a-field-is-its-mapping)
* [Aggregations are named tuples](#aggregations-are-named-tuples)
* [JSON goes straight to bytes](#json-goes-straight-to-bytes)
* [The transport is the JDK's](#the-transport-is-the-jdks)
* [What is sent again](#what-is-sent-again)
* [A bulk is made of lines](#a-bulk-is-made-of-lines)
* [Streams read with a scroll](#streams-read-with-a-scroll)
* [Some sorts have a constant before them](#some-sorts-have-a-constant-before-them)
* [A change computes in the types of its fields](#a-change-computes-in-the-types-of-its-fields)
* [Moments are compared in full](#moments-are-compared-in-full)
* [An index that exists may be the wrong one](#an-index-that-exists-may-be-the-wrong-one)
* [A partial answer is an error](#a-partial-answer-is-an-error)
* [Updates are scripts when they have to be](#updates-are-scripts-when-they-have-to-be)
* [One effect interface](#one-effect-interface)
* [Deliberately not done](#deliberately-not-done)

## The index is a value you write down

A document database can take field names from the case class alone. OpenSearch cannot: what a field can do depends on
its mapping, and `String` may be `text`, `keyword`, `ip` or both. Somebody has to say which, and most clients let you
say it twice, once in the mapping and again in every query.

`object Books extends Index[Book, String]` says it once. A field declared there has a Scala type, a mapping and a path,
and everything else is derived from those. Two alternatives were rejected. Annotations on the case class put search
concerns into the model, and one model can live in two indexes. Deriving the mapping from types guesses, and a wrong
guess is found when the data is already indexed.

The selector `_.title` is a macro. It accepts only a path of fields, and asks the codec for the stored names, so
`JsonCodecConfig.SnakeCase` cannot leave a query behind.

A field not declared is not an error, because adding an index to an existing model should not require all of it.
`undeclaredFields` lists them for a test that wants to insist.

## The type of a field is its mapping

OpenSearch answers these with zero hits or a wrong order rather than an error. All were checked against 2.19 and 3.10:

| Mistake | What OpenSearch does | Here |
| --- | --- | --- |
| `term` on a `text` field | no hits | `TextField` has no `===` |
| a nested field without `nested` | no hits | `NestedField` has only `exists`, `isPresent`, `isMissing` |
| a value that does not fit the field | no hits, or 400 | the field's own type is asked for |

Others fail at run time, and are caught earlier in the same way: sorting by `text`, and a decay function on
`scaled_float`. That last one is why `NumberField` and `ScaledFloatField` are two types.

`Query[A]` carries the document type. A query on `Reviews` does not fit a search of `Books` until `exists` or `where`
has taken it there.

## Aggregations are named tuples

The result of an aggregation has the shape of the request. Named tuples are the one Scala feature that can carry that
shape without a macro or a class written by hand: `(oldest = Books.year.min)` is an
`Agg[Book, Option[Double]]` under a name, and a match type maps the one tuple to the other. This is the reason for
requiring Scala 3.9 rather than 3.3.

Each aggregation carries its own decoder, so a bucket key is read as the field's type and a custom id stays one.

## JSON goes straight to bytes

A search response is mostly documents. Reading it into a tree, and each `_source` again into a document, allocates
several times what the documents weigh. `JsonCodec` works on jsoniter-scala's reader and writer, the response is parsed
where it lies, and `_source` is decoded in place.

`JsonCodec` is a type of its own rather than jsoniter's `JsonValueCodec` for what it adds: the stored names, which
queries need, what a missing field means, and a path in the error. Circe and zio-json are bridges and pay for their own
representation. [Codecs](BENCHMARKS.md#codecs) has the numbers, and
[the clients](BENCHMARKS.md#opensearch4s-the-java-client-and-elastic4s) show what it does to a search that returns 1,000
documents.

## The transport is the JDK's

`java.net.http.HttpClient` is asynchronous, pools connections, speaks TLS, and cancels an exchange when its future is
cancelled. It adds no dependency to conflict with yours. `HttpBackend` is one method for those who want another.

The official `opensearch-java` was considered as a base, as `mongo4s` is built on the official driver. A MongoDB driver
implements a binary protocol. Here the protocol is JSON over HTTP, and wrapping the official client would mean
translating one set of builders to another and passing through its JSON mapper.

## What is sent again

A request is repeated only when that cannot do it twice. A connection that was never made is safe for anything. Status
429 is safe for a write to one document, which was turned away before it was done. A 503 or a broken connection is
ambiguous, so only reads are repeated. A timeout is not repeated at all: the node may be slow because it is overloaded,
and a second copy makes it slower.

`_update_by_query` is the exception to the rule about 429. Its status is that of its worst failure, so 429 may come with
600 documents already changed, and a second run would change them again. It is sent once, and its failure carries the
counts. The next page of a scroll is sent once too: some shards may have moved on, and repeating it would skip
documents.

A bulk is many writes, so it is repeated in part: only the commands refused with 429 are sent again. If it goes in
several requests and a later one fails, the error carries the results so far, since nothing else could tell them.

When it is not known whether a write was done, the error says so. `Unreachable` means that it was not, `ConnectionLost`
and `Timeout` that it may have been.

## A bulk is made of lines

A bulk body is split at newlines before anything in it is parsed, so a newline inside a document would turn the rest of
that document into commands, and a command may name any index. The codecs write none, but a `RawJson` is written as it
came, and somebody else may have chosen its text. In JSON a newline can only stand between tokens, so every line is
written with its newlines turned into spaces. An integration test tries to delete a document of another index this way.

## Streams read with a scroll

Point in time with `search_after` is the newer way, and has two problems. Sorting by `_shard_doc`, which makes it
fast and gives an unambiguous order, exists only in OpenSearch 3. Without it the caller has to supply a unique sort or
lose documents at page boundaries, silently. A scroll sees one state of the index on both versions, and needs no unique sort.

The cost is a context on the server while the stream is open. The stream owns it as a resource and closes it however the
stream ends, also when the first page cannot be decoded, and the integration tests check that none are left.

Cancelling the first page is the hard case. OpenSearch opens the scroll before it answers, so aborting that request
leaves a context nobody knows the id of. A server has 500 of them by default, and a service that puts a timeout on its
streams would use them up. So that one request runs to its end, and the scroll is closed when the answer comes, even if
no one waits for it any more. The cost is a first page that nobody reads. What stays out of reach is an answer that is
lost, or a client that is closed before it arrives: the server closes such a scroll after `keepAlive`.

Pages for users are something else: they outlive the request, so they use `search_after` and a cursor.

## Some sorts have a constant before them

Sort fifty documents by a `scaled_float`, highest first, and ask for ten. OpenSearch 2.19.9 and 3.10.1 return ten that
are not the highest. Take 10,000 and page through them, by `search_after` or by scroll, and many never come, often more
than half. There is no error. [Others](https://forum.opensearch.org/t/query-returns-wrong-sorting-when-sorting-with-scaled-float-field/24061)
have met it too. `double`, `float`, `long`, dates and keywords are right, and so is a `scaled_float` that is not indexed.
A `double` inside a nested document is right by `search_after` and loses documents in a scroll. A date kept to the
nanosecond (`date_nanos`) is the other way round: 3.10.1 refuses to go on from a cursor when the query is `match_all`.

That points at the optimisation that skips documents which cannot compete, using the index of the first sort field. No
option of the request turns it off: not `mode`, `numeric_type` or `track_total_hits`. But it looks at the first key only.
So a sort that begins with one of these, or with any nested field, is sent with `{"opensearch4s.absent":{"unmapped_type":"long"}}` before it, a
field that no document has and that therefore orders nothing. Pages, cursors, scrolls, nested sorts and `top_hits` are
then right, and no slower. The integration tests compare all of them with an order computed in memory, for every type of
number.

The alternatives were to refuse such a sort, which would take away sorting by price, and to sort by a script, which reads
every document.

## A change computes in the types of its fields

Painless takes a small number of a request for an `Integer`, whatever the mapping says, and `Integer + Integer` wraps
around without an error: adding 1 to a `long` that holds 2147483647 stores -2147483648. So an `increment` adds as
`long` and fails when the sum does not fit the field, or adds as `BigDecimal` where the field is one.

The parameters of a script are shared by all documents of `updateAll`. A value that is `set`, and then changed by the
same `Update`, would carry the changes of one document into the next, so the script copies it first.

## Moments are compared in full

OpenSearch completes a date that lacks its last parts: `lte 10:00` means until 10:00:59.999. The JSON of a `java.time`
value leaves zero seconds out, so a comparison with ten o'clock sharp would take in the whole minute, and `deleteAll`
would delete it. Conditions on a `date` field are therefore written with seconds and milliseconds always.

## An index that exists may be the wrong one

A write to a missing index creates it, with a mapping guessed from the document. Deployed in the wrong order, a service
that calls `createIfAbsent` would find an index there and be content, and everything the types promise would be untrue.
So `createIfAbsent` compares what it finds. It fails on a difference that only a new index can repair, and not on a field
that is absent, which is how every mapping looks on the day before `updateMapping`.

The client cannot refuse to write to a missing index by itself: checking before each write costs a request and leaves a
gap. `require_alias` is the server's own answer, and `requiringAlias` sends it.

## A partial answer is an error

When a shard fails, OpenSearch returns 200 and the hits of the others. Code that does not look at `_shards` takes a
part for the whole, so the search asks the server to fail instead, and checks the answer too. `allowPartialResults` is
for a search box, where some results are better than none.

Asked to fail, the server sends 400 for a shard that failed and 503 for one that is not there, under the name it also
uses for a bad query. The client tells them apart by the reason, `all shards failed` or not, because one calls for
another try and the other for another query. `_count` has no such option, and leaves a missing shard out of `failed`, so
there the number of successful shards is compared.

A bulk is the same: 200, with failures inside. `bulk` raises them and `attemptBulk` returns them.

## Updates are scripts when they have to be

`Update.of[A].set(…)` could always be a partial document, but OpenSearch merges objects there: setting a map leaves the
old keys in it. So a set of an object, and everything that depends on the present value, becomes a script. The source
is made from the fields and the values go into parameters. OpenSearch compiles each source once and limits how many it
compiles in a minute, so a value spliced into it would sooner or later be refused.

## One effect interface

`Effect[F]` has the few operations the client uses, instead of a dependency on cats-effect in `core`. A runtime module
gives its instance and a `StreamBridge`, and its users see `Task` or `IO`, never a wrapper.

`Streamable[S, A]` exists for kyo, which needs a `Tag` of the element type where the type is known.

## Deliberately not done

* **Elasticsearch.** The two have diverged, and a client for both can promise only what they share.
* **Scala 2.** Derivation, named tuples and opaque types are the API.
* **Repositories.** `OpenSearchIndex` already is one. A layer above it would have to choose a query language of its own.
* **Evaluating queries in the testkit.** Analysis and scoring are what a search test is about, and an imitation would
  be wrong in exactly those places.
* **Every endpoint.** Cluster administration is better done with the tools for it. `client.execute` sends anything.
