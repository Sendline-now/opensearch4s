<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="logos/opensearch4s-dark.svg">
    <img src="logos/opensearch4s-light.svg" alt="opensearch4s" height="96">
  </picture>
</p>

# opensearch4s

An `OpenSearch` client for `Scala 3`. An index is described once, next to its document, and queries, updates and
aggregations built from that description are checked by the compiler. It works with `cats-effect`, `ZIO`, `Kyo`,
`rapid` or `ox`.

[![CI](https://github.com/sendline-now/opensearch4s/actions/workflows/ci.yml/badge.svg)](https://github.com/sendline-now/opensearch4s/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/now.sendline/opensearch4s-core_3?color=blue)](https://central.sonatype.com/search?q=opensearch4s)
[![Scala 3](https://img.shields.io/badge/Scala-3-blue)](https://www.scala-lang.org/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://www.apache.org/licenses/LICENSE-2.0)

If opensearch4s saves you time, a ⭐ on GitHub helps other Scala developers find it.

`opensearch4s-core` talks to OpenSearch over the JDK's own HTTP client. Its only third-party dependency is
[jsoniter-scala](https://github.com/plokhotnyuk/jsoniter-scala).

## What you get

* **One definition, three uses.** `object Books extends Index[Book, String]("books", _.id)` is the mapping that
  creates the index, the source of typed fields for queries, and the codec's stored names. They cannot drift apart.
* **Queries that mean what they say.** OpenSearch answers `term` on a `text` field, or a query on a nested field
  without `nested`, with zero hits and no error. Here a `text` field has no `===`, and a nested field is reached only
  through `exists`. Both mistakes fail to compile.
* **Aggregations with types.** You pass a named tuple of aggregations and get a named tuple of results back:
  `found.authors.buckets.head.aggs.oldest` is an `Option[Double]`. Nothing is cast or looked up by string.
* **Straight from bytes.** A response is parsed once, from bytes into your case classes, with no JSON tree in between.
  See the [benchmarks](BENCHMARKS.md).
* **Five runtimes, one API.** You get your runtime's own effect and stream types. Cancelling a fiber aborts the HTTP
  request, and a stream that stops early gives its scroll back.
* **Answers you can trust.** An answer that covers only some of the shards is an error unless you allow it. A bulk with
  a failed command is an error unless you ask for the details.
* **Typed errors.** You match on `OpenSearchError.VersionConflict`, not on a status and a string.
* **Nothing is out of reach.** `Query.raw`, `Agg.raw`, `search.withRaw` and `client.execute` carry any JSON the typed API
  does not model.

## Quick start

```scala
libraryDependencies += "now.sendline" %% "opensearch4s-cats" % "1.1.0"
```

Start a throwaway OpenSearch on `localhost:9200`:

```bash
docker run --rm -p 127.0.0.1:9200:9200 -e discovery.type=single-node -e DISABLE_SECURITY_PLUGIN=true opensearchproject/opensearch:3.10.1
```

A complete application:

```scala
import cats.effect.{IO, IOApp}

import opensearch4s.json.JsonCodec
import opensearch4s.{ClientSettings, Index, Refresh}
import opensearch4s.runtime.cats.OpenSearchClientResource

final case class Book(id: String, title: String, author: String, year: Int, tags: List[String]) derives JsonCodec

object Books extends Index[Book, String]("books", _.id):
  val title  = field.text(_.title, _.analyzer("english"))
  val author = field.keyword(_.author)
  val year   = field.number(_.year)
  val tags   = field.keyword(_.tags)

object Main extends IOApp.Simple:
  def run: IO[Unit] =
    OpenSearchClientResource[IO](ClientSettings.of("http://localhost:9200")).use { client =>
      val books = client.index(Books).withRefresh(Refresh.WaitFor)

      for
        _     <- books.createIfAbsent
        _     <- books.save(Book("1", "Dune", "Frank Herbert", 1965, List("sf", "classic")))
        found <- books.search(Books.title.matches("dune") && Books.year.lt(1970)).documents
        _     <- IO.println(found)
      yield ()
    }
```

`opensearch4s` needs Scala 3.9 or newer, JDK 17 or newer (JDK 25 for `opensearch4s-kyo`) and OpenSearch 2.19 or newer.
[Getting started](docs/getting-started.md) shows the same program on the other runtimes.

## A short tour

The snippets below continue the quick start: `books` is `client.index(Books)`.

### Searching

```scala
val classics = Books.tags === "classic" && !Books.author.in("Frank Herbert", "Isaac Asimov")

books.search(Books.title.matches("sand planet")).filter(classics).sort(Books.year.desc).limit(20).documents // IO[List[Book]]
books.search(classics).run                                                                                 // hits, scores, total, next cursor
books.search(classics).count                                                                               // IO[Long]
```

More in [Queries](docs/queries.md) and [Searching](docs/searching.md).

### Reading a few fields

A named tuple is the projection and the decoder in one. Its names and types are checked against `Book`:

```scala
books.search(classics).selectAs[(title: String, year: Int)].documents // IO[List[(title: String, year: Int)]]
```

### Aggregations

```scala
books.search
  .aggregate((authors = Books.author.terms(size = 5).aggregate((oldest = Books.year.min)), years = Books.year.stats))
  .aggregations
  .map(found => found.authors.buckets.map(author => (author.key, author.count, author.aggs.oldest)))
```

More in [Aggregations](docs/aggregations.md).

### Updates

```scala
import opensearch4s.Update

books.update("1", Update.of[Book].set(_.title, "Dune Messiah").increment(_.year, 4).append(_.tags, "sequel"))
books.updateAll(classics, Update.of[Book].remove(_.tags, "classic"))
```

More in [Documents](docs/documents.md).

### Streams

```scala
import opensearch4s.runtime.cats.CatsInstances.given

books.search(classics).batchSize(1000).stream // fs2.Stream[IO, Book], over any number of documents
```

### Tests without a server

`opensearch4s-testkit` answers requests with what you prepared and records what was sent:

```scala
import opensearch4s.testkit.{Answer, FakeBackend}

val backend = FakeBackend.inOrder(Answer.hits("""{"id":"1","title":"Dune","author":"Frank Herbert","year":1965,"tags":[]}"""))
OpenSearchClientResource.fromBackend[IO](FakeBackend.Settings, backend).use(_.index(Books).search.documents)
```

More in [Testing](docs/testing.md).

## Choose a runtime

| Module | Effect | Stream | Import |
| --- | --- | --- | --- |
| `opensearch4s-cats` | any `F` with `cats.effect.kernel.Async` | `fs2.Stream` | `opensearch4s.runtime.cats.CatsInstances.given` |
| `opensearch4s-zio` | `zio.Task` | `zio.stream.ZStream` | `opensearch4s.runtime.zio.ZioInstances.given` |
| `opensearch4s-kyo` | `A < (Async & Abort[Throwable])` | `kyo.Stream` | `opensearch4s.runtime.kyo.KyoInstances.given` |
| `opensearch4s-rapid` | `rapid.Task` | `rapid.Stream` | `opensearch4s.runtime.rapid.RapidInstances.given` |
| `opensearch4s-ox` | `Direct[A]`, which is `Ox ?=> A` | `ox.flow.Flow` | `opensearch4s.runtime.ox.OxInstances.given` |

See [Runtimes](docs/runtimes.md).

## Choose a codec

In a new project there is nothing to choose: write `derives JsonCodec`. The rest is for models that have codecs already.

| Your models have | Add | Write |
| --- | --- | --- |
| no codecs | nothing | `derives JsonCodec` |
| jsoniter-scala codecs | nothing | `given JsonCodec[Book] = JsonCodec.fromJsoniter(codec)` |
| circe codecs | `opensearch4s-circe` | `given JsonCodec[Book] = CirceCodec()` |
| zio-json codecs | `opensearch4s-zio-json` | `given JsonCodec[Book] = ZioJsonCodec()` |

jsoniter-scala has no module because `opensearch4s-json` is built on its parser. See [JSON codecs](docs/json.md#codecs-you-already-have).

## Documentation

| Guide | What it covers |
| --- | --- |
| [Getting started](docs/getting-started.md) | installing, the quick start on each runtime |
| [Coming from elastic4s](docs/coming-from-elastic4s.md) | both side by side, the stored documents, what behaves differently |
| [Connecting](docs/connecting.md) | nodes, authentication, TLS, AWS, timeouts, retries |
| [Index definitions](docs/indexes.md) | fields and their mappings, objects and nested documents, settings, aliases |
| [JSON codecs](docs/json.md) | derivation, field names, enums, codecs of your own, circe and zio-json |
| [Documents](docs/documents.md) | saving, reading, updating, bulk writes, optimistic concurrency |
| [Queries](docs/queries.md) | every query, combining them, scoring |
| [Searching](docs/searching.md) | sorting, paging, partial reads, highlighting, streams |
| [Aggregations](docs/aggregations.md) | metrics, buckets, nested documents, raw ones |
| [Errors](docs/errors.md) | `OpenSearchError` and when each case is raised |
| [Testing](docs/testing.md) | `FakeBackend` |
| [Runtimes](docs/runtimes.md) | the five runtimes, cancellation, writing one of your own |

Every Scala block in this README and in the guides is compiled by the build. Other documents:
[CHANGELOG.md](CHANGELOG.md), [COMPATIBILITY.md](COMPATIBILITY.md), [DESIGN.md](DESIGN.md),
[BENCHMARKS.md](BENCHMARKS.md) and [ROADMAP.md](ROADMAP.md).

## Modules

```scala
"now.sendline" %% "opensearch4s-<module>" % "1.1.0"
```

| Module | Notes |
| --- | --- |
| `opensearch4s-json` | `JsonCodec` and its derivation, on `jsoniter-scala-core` |
| `opensearch4s-core` | the client, index definitions, queries, updates, aggregations |
| `opensearch4s-cats`, `-zio`, `-kyo`, `-rapid`, `-ox` | the runtimes |
| `opensearch4s-circe`, `opensearch4s-zio-json` | use the codecs your models already have |
| `opensearch4s-aws` | request signing for Amazon OpenSearch Service and Serverless, with no AWS SDK |
| `opensearch4s-testkit` | `FakeBackend` |

**OpenSearch.** The integration suite runs against OpenSearch 2.19 and 3.10.

**Java.** The class files target Java 17. `opensearch4s-kyo` needs JDK 25, because kyo does, and `opensearch4s-ox`
needs 21. `opensearch4s-rapid` works on 17, but there every request in flight holds a thread of a small pool; from JDK 21 it uses virtual threads.

## Compatibility

Binary compatibility is checked by [MiMa](https://github.com/lightbend/mima) on every build, with `0.1.0` as the first
baseline. `opensearch4s-kyo` sits outside that promise while kyo is on a release candidate.

The rules, and the versions of Scala, Java and OpenSearch, are in **[COMPATIBILITY.md](COMPATIBILITY.md)**. Changes per
release are in **[CHANGELOG.md](CHANGELOG.md)**. What is left out is in **[ROADMAP.md](ROADMAP.md)**.

## Benchmarks

On cats-effect, with OpenSearch on the same machine, time and memory for one operation, lower is better:

<!-- report:readme -->

| Operation | **opensearch4s** | Official Java client | elastic4s |
| --- | ---: | ---: | ---: |
| Search, 1,000 hits | **3.59 ms** | 4.66 ms | 8.42 ms |
| Search, 1,000 hits: memory | **2.17 MB** | 5.04 MB | 16.5 MB |
| Save 100 products in one bulk | **1.49 ms** | 1.46 ms | 1.71 ms |
| Read one product by id | **0.19 ms** | 0.12 ms | 0.20 ms |

<!-- /report -->

The more a response carries, the further ahead `opensearch4s` is. On a single document the official client is the
fastest, by 0.05 to 0.08 ms a request.
[BENCHMARKS.md](BENCHMARKS.md) has the other operations, [five JSON codecs](BENCHMARKS.md#codecs) side by side, the
[four runtimes](BENCHMARKS.md#choosing-a-runtime), and how to run it yourself.

## How it compares

* **[elastic4s](https://github.com/Philippus/elastic4s)** covers far more of the API, supports Scala 2.13, and is a
  client for Elasticsearch, which OpenSearch has been drifting away from since the fork. Its queries name fields by
  string. `opensearch4s` covers less, only for OpenSearch and Scala 3, with typed fields and results. To move, see
  [Coming from elastic4s](docs/coming-from-elastic4s.md).
* **[opensearch-java](https://github.com/opensearch-project/opensearch-java)** is the official client and has every
  endpoint. It has builders and `CompletableFuture`s, and no Scala types.

## Adopters

* [Sendline](https://sendline.now)

Using opensearch4s in production? Open a pull request adding your company to this list.

## Contributing

Bug reports and pull requests are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md). This project follows the
[Contributor Covenant](CODE_OF_CONDUCT.md). Report security issues as [SECURITY.md](SECURITY.md) says, not in a public
issue.

## License

Apache 2.0 — see [LICENSE](LICENSE).
