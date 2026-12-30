# Coming from elastic4s

[← back to the README](../README.md) · [all guides](README.md)

`elastic4s` is a client for Elasticsearch. Pointed at an OpenSearch cluster it creates indexes, searches, aggregates and
writes. The parts of Elasticsearch that OpenSearch does not have are refused by the server. If your cluster is
OpenSearch, this page is about moving to a client written for it.

Both libraries speak plain HTTP, so one service can have both and move an index at a time:

```scala together
def clients(uri: String) =
  val elastic = Resource.make(
    IO(ElasticClient(JavaClient(ElasticProperties(uri))))
  )(client => IO.fromFuture(IO(client.close())))

  (elastic, OpenSearchClientResource[IO](ClientSettings.of(uri))).tupled
```

Each has its own connections. They share no state, and each reads what the other writes, once the codecs agree.
That is the part that needs care: circe and `derives JsonCodec` write sealed traits differently. Read
[The stored data](#the-stored-data) before anything else.

This page was checked against `elastic4s` 9.5.2 with its circe module and its default HTTP client,
`elastic4s-client-esjava`, on OpenSearch 3.10.1.

## Side by side

The same small program over an index of products, in both libraries. `elastic4s` answers with a `Future` here, and
`opensearch4s` with the `IO` of cats-effect.

### The model and the index

<table>
<tr><th width="50%">elastic4s</th><th width="50%">opensearch4s</th></tr>
<tr><td valign="top">

```scala elastic4s
final case class Product(
    id: String,
    title: String,
    brand: String,
    price: Double,
    stock: Int,
) derives Codec.AsObject

client.execute(
  createIndex("products").mapping(
    properties(
      keywordField("id"),
      textField("title").analyzer("english"),
      keywordField("brand"),
      doubleField("price"),
      intField("stock")
    )
  )
)
```

</td><td valign="top">

```scala opensearch4s
final case class Product(
    id: String,
    title: String,
    brand: String,
    price: Double,
    stock: Int,
) derives JsonCodec

object Products
    extends Index[Product, String]("products", _.id):
  val id    = field.keyword(_.id)
  val title = field.text(_.title, _.analyzer("english"))
  val brand = field.keyword(_.brand)
  val price = field.number(_.price)
  val stock = field.number(_.stock)

products.create
```

</td></tr>
</table>

### Connecting, saving, reading

<table>
<tr><th width="50%">elastic4s</th><th width="50%">opensearch4s</th></tr>
<tr><td valign="top">

```scala elastic4s
ElasticClient(
  JavaClient(ElasticProperties(uri))
)

client.execute(
  indexInto("products")
    .id(product.id)
    .doc(product)
    .refresh(RefreshPolicy.WaitFor)
)

client.execute(get("products", "1")).map {
  case RequestSuccess(_, _, _, found) =>
    found.toOpt[Product]
  case failed: RequestFailure =>
    throw failed.error.asException
}
```

</td><td valign="top">

```scala opensearch4s
OpenSearchClientResource[IO](
  ClientSettings.of(uri)
)

val products = client.index(Products)

products
  .withRefresh(Refresh.WaitFor)
  .save(product)

products.get("1")
```

</td></tr>
</table>

### Searching and aggregating

<table>
<tr><th width="50%">elastic4s</th><th width="50%">opensearch4s</th></tr>
<tr><td valign="top">

```scala elastic4s
client
  .execute(
    search("products")
      .query(
        boolQuery()
          .must(matchQuery("title", "quiet keyboard"))
          .filter(
            termQuery("brand", "ACME"),
            rangeQuery("price").lt(100)
          )
      )
      .sortByFieldAsc("price")
      .limit(20)
  )
  .map(_.result.to[Product])

client
  .execute(
    search("products").size(0).aggs(
      termsAgg("brands", "brand")
        .subAggregations(avgAgg("price", "price"))
    )
  )
  .map { response =>
    response.result.aggregations
      .result[Terms]("brands")
      .buckets
      .map(b => b.key -> b.avg("price").value)
  }
```

</td><td valign="top">

```scala opensearch4s
products
  .search(Products.title.matches("quiet keyboard"))
  .filter(
    Products.brand === "ACME" &&
      Products.price.lt(100)
  )
  .sort(Products.price.asc)
  .limit(20)
  .documents

products.search
  .aggregate(
    (brands = Products.brand.terms
      .aggregate((price = Products.price.avg)))
  )
  .aggregations
  .map { found =>
    found.brands.buckets
      .map(b => b.key -> b.aggs.price)
  }
```

</td></tr>
</table>

[`ComingFromElastic4sSideBySideSpec`](../benchmarks/src/test/scala/opensearch4s/benchmarks/ComingFromElastic4sSideBySideSpec.scala)
compiles both programs, with their imports, and checks that this page shows the same code.
[`ComingFromElastic4sItSpec`](../it/src/test/scala/opensearch4s/it/ComingFromElastic4sItSpec.scala) runs both against
one OpenSearch and compares what they do.

## Before you start

Stay with `elastic4s` if one of these is a requirement:

* **Elasticsearch.** `opensearch4s` does not support it. If one code base has to talk to both servers, `elastic4s`
  covers what the two have in common.
* **Scala 2, or Scala 3 before 3.9.** `elastic4s` 9.5 is published for Scala 2.13 and 3.
* **An API that `opensearch4s` has no types for**: suggesters, `_msearch`, index templates, ingest pipelines, snapshots,
  tasks, pipeline aggregations, a DSL for analyzers. `client.execute`, `Query.raw`, `Agg.raw` and `search.withRaw` send
  any of them as JSON, and that is worse than the DSL you have if you use a lot of it. See the
  [roadmap](../ROADMAP.md).
* **Your own HTTP stack.** `elastic4s` has clients for Pekko, Akka, sttp and http4s, and one that discovers nodes.
  `opensearch4s` uses the JDK's client and goes round the nodes you name.

On an OpenSearch cluster these calls of `elastic4s` get a 400: `createPointInTime`, `search.knn`, a mapping with
`DenseVectorField` or `FlattenedField`, and the index lifecycle calls. Here a vector is
[`field.vector`](queries.md#places-and-vectors), a `flat_object` is a [`field.raw`](indexes.md#attributes-known-only-by-name),
and long reads are streams.

## One index at a time

1. Add `opensearch4s` next to `elastic4s`, as above, with the same address and credentials. See
   [Connecting](connecting.md).
2. Pick an index and write its `Index` definition with the fields it [really has](#the-mapping). Compare the two before
   anything writes:

   ```scala
   client.index(Articles).mappingDifferences // empty when the definition fits
   ```

3. Give the model a codec that matches [what is stored](#the-stored-data), and read real documents through it.
   `withDecodingErrors` shows what does not decode, without failing the read:

   ```scala
   client.index(Articles).search.withDecodingErrors.stream.collect { case Left(error) => error }
   ```

4. Move the reads, then the writes. Instances with the old code may still run: with matching codecs each library reads
   what the other wrote. Guards against lost updates work across both, because the sequence numbers are the server's:
   `replace` fails if `elastic4s` changed the document since it was read, and `ifSeqNo` the other way round.
5. When the last index has moved, drop `elastic4s`.

## The stored data

**The shortest way is to keep the circe codecs.** `opensearch4s-circe` prints and reads through the same `Encoder` and
`Decoder`, so the documents stay as they were, character for character:

```scala
import io.circe.Codec

import opensearch4s.Index
import opensearch4s.circe.CirceCodec
import opensearch4s.json.JsonCodec

final case class Article(id: String, title: String, subtitle: Option[String]) derives Codec.AsObject

object Article:
  given JsonCodec[Article] = CirceCodec()

object Articles extends Index[Article, String]("articles", _.id):
  val title = field.text(_.title)
```

You can move every call first and the codecs later. If your circe codec renames fields, tell `CirceCodec`, or queries
will use the wrong names: `CirceCodec(name => renaming.snakeCase(name))`, with circe's own function from
`io.circe.derivation`. Models with zio-json codecs have [`ZioJsonCodec`](json.md#codecs-you-already-have).

**`derives JsonCodec` is [faster](../BENCHMARKS.md#codecs)**, and for most types it writes the same JSON. These are the differences:

| Type | circe | `derives JsonCodec` | To match |
| --- | --- | --- | --- |
| `Option`, when `None` | `null` | left out; reads both | nothing, or `withOmitNoneFields(false)` for the `null` |
| sealed trait, `enum` with fields | `{"Card":{"last4":"4242"}}` | `{"type":"Card","last4":"4242"}`; **does not read circe's** | `CirceCodec()` for that type |
| `enum` without fields, `derives Codec.AsObject` | `{"Draft":{}}` | `"Draft"`; **does not read circe's** | `CirceCodec()` for that type |
| `enum` with `ConfiguredEnumCodec` | `"Draft"` | the same | nothing |
| `LocalDateTime`, `OffsetDateTime` on a full minute | `2026-01-02T03:04:00` | `2026-01-02T03:04`; each reads the other's | nothing |
| `ZonedDateTime`, `LocalTime`, `Duration`, tuples | a string, or an array | no codec, does not compile | `CirceCodec()`, or [`iemap`](json.md#wrappers-and-other-types) |
| strings, numbers, `BigDecimal`, `UUID`, `Instant`, `LocalDate`, lists, maps | | the same | nothing |

`null` and a missing field are the same to a query: `exists` matches neither. Only code that reads the JSON itself sees
a difference.

A derived codec can hold a circe one, so a sealed trait does not force the whole model to stay on circe:

```scala
enum Payment derives Codec.AsObject:
  case Card(last4: String)
  case Cash(currency: String)

object Payment:
  given JsonCodec[Payment] = CirceCodec()

final case class Order(id: String, payment: Payment) derives JsonCodec
// {"id":"1","payment":{"Card":{"last4":"4242"}}}
```

If the circe codec was derived with a `Configuration`, these are the counterparts:

| circe | `JsonCodecConfig` |
| --- | --- |
| `withDiscriminator("type")` | nothing, `type` is the default; `withDiscriminatorField` for another name |
| `withSnakeCaseMemberNames` | `withFieldNaming(name => renaming.snakeCase(name))` |
| `withDefaults` | `withDecodeMissingAsDefault(true)`, for missing fields only |

* **`JsonCodecConfig.SnakeCase` is not circe's snake case.** They agree on `firstName` and differ on acronyms: `userID`
  is `user_id` in circe and `user_i_d` here. Keep circe's function while circe is on the classpath, or put
  `@stored("user_id")` on such fields.
* **A stored `null` in a field with a default** is the default for circe with `withDefaults`. Here it is an empty list for
  a list, and an error for a number or a string.
* **A missing list** is an error in circe and an empty list here.
* **Decimals are read whole.** `elastic4s` reads `_source` into a map and prints it again before circe sees it, so a
  `BigDecimal` passes through a `Double`: `12345678901234567890.123456789` arrives as `1.2345678901234567E19`. The
  stored document is right, unless it was read that way and saved back.

[`ComingFromElastic4sFormatSpec`](../benchmarks/src/test/scala/opensearch4s/benchmarks/ComingFromElastic4sFormatSpec.scala)
runs both libraries over the same models and compares the JSON.

### Ids

`elastic4s` takes the `_id` with each request. An `Index` takes it from the document, `_.id` above. Where the old
documents do not have the id among their fields, keep it out of the JSON and take it from the hit:

```scala
import opensearch4s.json.notStored

final case class Remark(@notStored id: String = "", text: String) derives JsonCodec

object Remarks extends Index[Remark, String]("remarks", _.id):
  val text = field.text(_.text)

client.index(Remarks).search.run.map(_.hits.map(hit => hit.document.copy(id = hit.id)))
```

`get` returns such a document with the default id. Where OpenSearch chose the ids, use a
[`KeylessIndex`](indexes.md#documents-without-an-id).

## The mapping

A definition does not change an index that exists. `createIfAbsent` compares the two and fails with `MappingMismatch`
if a field has another type; `mappingDifferences` lists the differences and changes nothing.

If the index was created with `createIndex(...).mapping(...)`, declare the same fields. If nobody created it,
OpenSearch guessed: a string is `text` with a `keyword` beside it, for ids and enums too. Declare what is there:

```scala
final case class Ticket(id: String, status: String) derives JsonCodec

object Tickets extends Index[Ticket, String]("tickets", _.id):
  val status    = field.text(_.status)
  val statusRaw = field.variant(status, "keyword").keyword

client.index(Tickets).search(Tickets.statusRaw === "open")
```

In `elastic4s` that is `termQuery("status.keyword", "open")`. Without the `.keyword` it finds nothing, and there is no
error; here a `text` field has no `===`. To get a better mapping, copy the documents into a new index and move an alias:
see [Creating and changing](indexes.md#creating-and-changing).

## The calls

`books` is `client.index(Books)` from [Index definitions](indexes.md).

| `elastic4s`, inside `client.execute(...)` | `opensearch4s` |
| --- | --- |
| `createIndex("books").mapping(...)`, `indexExists`, `deleteIndex` | `books.create`, `books.exists`, `books.drop` |
| `indexInto("books").id(id).doc(book)` | `books.save(book)` |
| `indexInto(...).createOnly(true)` | `books.insert(book)` |
| `indexInto(...).ifSeqNo(n).ifPrimaryTerm(t)` | `books.getVersioned(id)`, then `books.replace` |
| `indexInto(...).version(42).versionType(External)` | `books.saveVersion(book, 42)` |
| `get("books", id)`, `multiget(...)` | `books.get(id)`, `books.getMany(ids)` |
| `updateById("books", id).doc("pages" -> 300)` | `books.update(id, Update.of[Book].set(_.pages, 300))` |
| `updateById("books", id).docAsUpsert(book)` | `books.upsert(book, change)`, or `books.save(book)` |
| `deleteById("books", id)`, `deleteByQuery`, `updateByQuerySync` | `books.delete(id)`, `books.deleteAll`, `books.updateAll` |
| `bulk(...)` | `books.saveAll`, `books.bulk(List(BulkCommand.Save(book)))` |
| `matchQuery("title", "dune")` | `Books.title.matches("dune")` |
| `termQuery("tags", "sf")`, `termsQuery("tags", "sf", "war")` | `Books.tags === "sf"`, `Books.tags.in("sf", "war")` |
| `rangeQuery("pages").gte(100).lt(300)` | `Books.pages.gte(100) && Books.pages.lt(300)` |
| `nestedQuery("reviews", query)` | `Books.reviews.exists(query)` |
| `boolQuery().must(a, b)`, `.should(a, b)`, `.not(a)` | `a && b`, `a \|\| b`, `!a` |
| `search(...).from(40).size(20)` | `search.skip(40).limit(20)` |
| `search(...).searchAfter(values)` | `search.after(cursor)` |
| `search(...).trackTotalHits(true)`, `count(...)` | `search.countingAll`, `search.count` |
| `search(...).keepAlive("1m")` and `searchScroll` | `search.stream` |
| `rawQuery(json)`, `client.show(request)` | `Query.raw(RawJson(json))`, `search.body.text` |

## What behaves differently

**Failures.** `client.execute` succeeds with a `Response`, and a refusal is a `RequestFailure` inside it. Here a refusal
is an [`OpenSearchError`](errors.md) in the effect, and the value is the result itself:

| | `elastic4s` | `opensearch4s` |
| --- | --- | --- |
| the index is missing | `RequestFailure`; `.result` throws a `NoSuchElementException` | `IndexNotFound` |
| `get` of a missing document | `RequestSuccess` with `found = false`; `to` throws, `toOpt` is `None` | `None` |
| the id is taken, or the version is old | `RequestFailure`, `version_conflict_engine_exception` | `VersionConflict` |
| `update` of a missing document | `RequestFailure`, `document_missing_exception` | `DocumentMissing` |
| a command of a bulk is refused | `RequestSuccess`; look at `result.failures` | `BulkFailed`, or `attemptBulk` for both lists |
| some shards failed | `RequestSuccess`; look at `result.shards.failed` | `PartialResults`, unless `allowPartialResults` |
| indexing gets a 429 or a 503 | the `Future` fails with a `RuntimeException` | 429 is retried, then `TooManyRequests`; 503 is `Failed` |
| one hit does not decode | `to` throws; `safeTo` gives a `Try` for each | `DecodingFailed`; `withDecodingErrors` gives an `Either` for each |

Two of these were easy to miss before and now stop the call: a bulk with failures, and a search over a part of the shards.
Code that only checked `isSuccess` may start to fail where it lost documents silently.

**An object in an update is replaced.** `updateById(...).doc("maker" -> Map(...))` merges into the stored object and keeps
its other keys. `set(_.maker, ...)` replaces it. To change one key, set that key: `set(_.maker.name, "ACME")`.

**Updates are retried.** The server repeats an update up to three times when another write gets in between.
`elastic4s` leaves that at the server's default, no retries, unless you call `retryOnConflict`.

**A second condition adds to the first.** `boolQuery().must(a).must(b)` keeps only `b`; `withMust` is the one that adds.
Here `search.filter(a).filter(b)` and `a && b` keep both. When you translate a query, compare what `client.show` prints
with `search.body`.

**Cancellation reaches the server.** Canceling the fiber aborts the HTTP request. A `Future` cannot be canceled, and
its request goes on.

**Timeouts.** The Java client under `elastic4s` allows 30 seconds of silence on the socket. Here it is 30 seconds for the
whole answer, so a long `updateAll` needs [`withTimeout`](connecting.md#nodes-and-retries).

**Retries.** With several nodes, the Java client sends a request that got a 502, 503 or 504, or lost its connection, to
the next node, writes included. `opensearch4s` repeats only reads after these, on a single node too, and reports a write as
`ConnectionLost` or `Failed`. See [Nodes and retries](connecting.md#nodes-and-retries).

**What is the same.** A search returns 10 hits unless you set a limit. Totals stop at 10,000. No write refreshes the index
unless asked; `withRefresh` sets it on the handle, for every write through it.

## Tests

* Code that took an `HttpClient` stub: `FakeBackend` in `opensearch4s-testkit` answers with what you prepared and records
  the requests. See [Testing](testing.md).
* Tests against a container stay as they are. Use the `opensearchproject/opensearch` image, and
  `withRefresh(Refresh.Immediate)` where you had `refreshImmediately`.
