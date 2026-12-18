# Benchmarks

[← back to the README](README.md)

What `opensearch4s` costs next to the official Java client and elastic4s, how its codec compares with the others, and
which runtime is the fastest. Every number here is the time or the memory of **one operation, so lower is better**.

<!-- after the run: put the numbers of the chart into the alt text, as mongo4s does -->
<picture>
  <source media="(prefers-color-scheme: dark)" srcset="benchmarks/charts/clients-dark.svg">
  <img src="benchmarks/charts/clients-light.svg" width="480" alt="A search that returns 1,000 products, on cats-effect: time and memory of opensearch4s, the official Java client and elastic4s">
</picture>

<!-- after the run: three or four bold bullets with the numbers that matter, in this order:
* **A search that returns 1,000 products takes X ms with `opensearch4s`, Y ms with the official Java client and Z ms
  with elastic4s.** Say how many times as fast that is, or how much slower.
* **It allocates X MB, where the Java client allocates Y MB and elastic4s Z MB.**
* **On a single document the clients are close, or not.** Say how much of it is the round trip, from getOne.
* **The codec**: say where `derives JsonCodec` stands between jsoniter-scala, Jackson, zio-json and circe.
-->

On this page:

* [opensearch4s, the Java client and elastic4s](#opensearch4s-the-java-client-and-elastic4s)
* [Codecs](#codecs)
* [Choosing a runtime](#choosing-a-runtime)
* [Getting the most out of opensearch4s](#getting-the-most-out-of-opensearch4s)
* [How it was measured](#how-it-was-measured)

## opensearch4s, the Java client and elastic4s

All three talk to the same OpenSearch on the same machine and work with the same document: a product of ten fields with
a maker object, two lists and a date, about 0.3 KB of JSON. The index holds 10,000 of them.

* **[opensearch-java](https://github.com/opensearch-project/opensearch-java)** is the official client. It runs on its
  Apache HttpClient 5 transport with its Jackson mapper, and reads into a Java record with the same fields.
* **[elastic4s](https://github.com/Philippus/elastic4s)** is the established Scala client for Elasticsearch. It runs on
  its `JavaClient`, the Elasticsearch REST client, with its circe module. The calls measured here work unchanged
  against OpenSearch.
* **`opensearch4s`** runs with its default settings on the JDK's HTTP client, with `derives JsonCodec`, on
  cats-effect. The other runtimes are [further down](#choosing-a-runtime).

The operations:

| Operation | What is sent |
| --- | --- |
| Read one product by id | `GET /products/_doc/<id>`, a different product each time |
| Search, 10 hits | a `match` on the title and a `term` filter on a boolean in one `bool` query, 10 products back |
| Search, 1,000 hits | the same query, 1,000 products back |
| Terms with an average | a `terms` aggregation on the tags with an `avg` of the price inside, over all 10,000 products, no hits back |
| Save one product | an index request with an id |
| Save 100 products in one bulk | one `_bulk` request of 100 index commands |
| Update one field | a partial update that sets the price |

Time:

<!-- report:clients-time -->
<!-- /report -->

Memory allocated in the JVM:

<!-- report:clients-memory -->
<!-- /report -->

### What to take from it

* **The more documents a response carries, the more the reading of it counts.** `opensearch4s` parses the response once,
  from bytes into your case classes. elastic4s reads each `_source` into a map, writes the map back out as a string, and
  then circe parses that string. The Java client reads the response with Jackson.
  <!-- after the run: compare the three on "Search, 1,000 hits", in time and in memory, and say whether the order holds
  at 10 hits -->
* <!-- after the run: say how close the three are on a single document (getOne, saveOne, updateOne), and how much of it
  is the round trip -->
* <!-- after the run: say how the bulk of 100 compares; all three send the same 100 commands -->
* <!-- after the run: say how the aggregation compares; its response is small, so this is mostly the server and the
  request -->
* **A network makes these differences smaller.** Here the server is on the same machine. The memory stays the same
  wherever the server is.

## Codecs

A codec turns the JSON bytes of a document into your class and back. There is no server in this part. The same product
as above:

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="benchmarks/charts/codecs-dark.svg">
  <img src="benchmarks/charts/codecs-light.svg" width="480" alt="Reading and writing one product with jsoniter-scala, the opensearch4s JsonCodec, Jackson, zio-json and circe">
</picture>

<!-- report:codecs -->
<!-- /report -->

* **jsoniter-scala** is its own derived codec, with the default configuration. `opensearch4s-json` is built on its reader
  and writer, so it is the practical limit.
* **`JsonCodec`** is what you get from `derives JsonCodec`. It carries more than jsoniter-scala's codec: the stored
  field names that queries use, what a missing field means, and a path in each error. See [JSON codecs](docs/json.md).
* **Jackson** is what the official Java client uses, here with the same mapper and the same Java record.
* **circe and zio-json** are measured the way `opensearch4s-circe` and `opensearch4s-zio-json` call them: circe from
  the bytes, zio-json from a string. The bridges add a copy of each document's bytes to that.

<!-- after the run: say how far JsonCodec is from jsoniter-scala, and how many times as fast as circe and zio-json it is,
in reading and in writing -->

## Choosing a runtime

The API is the same on all four, so this is a choice between effect systems and not between features. The same
operations as above, with the official Java client for reference:

<!-- report:runtimes-time -->
<!-- /report -->

Memory allocated in the JVM:

<!-- report:runtimes-memory -->
<!-- /report -->

<!-- after the run: say how far apart the runtimes are in memory, e.g. "within 15%" -->

* If your application already uses a runtime, stay with it. <!-- after the run: say whether the differences are
  smaller than a round trip -->
* <!-- after the run: say which runtime has the shortest path for one document, and which takes longest on 1,000 hits -->
* These are calls one at a time. They say nothing about how a runtime schedules thousands of fibers.

## Getting the most out of opensearch4s

### Write in bulk

One `saveAll` of 100 products is one request. A hundred `save` calls are a hundred round trips.
<!-- after the run: compare "Save 100 products in one bulk" with 100 times "Save one product" -->
`saveStream` sends a bulk per chunk for a stream of any length; see [Documents](docs/documents.md#bulk-writes).

### Stream what does not fit in a page

OpenSearch refuses a page that ends past the 10,000th hit. `search(...).batchSize(1000).stream` reads any number of
documents a page at a time, with a scroll that is closed when the stream ends. See [Searching](docs/searching.md#streams).

### Prefer `derives JsonCodec` in a hot path

A model that already has circe or zio-json codecs works through the bridges, at the cost those libraries have in
[Codecs](#codecs). `derives JsonCodec` reads and writes the bytes directly.

## How it was measured

<!-- report:run -->
<!-- /report -->

The code is in [ClientBenchmark](benchmarks/src/main/scala/opensearch4s/benchmarks/ClientBenchmark.scala), with the three
clients in [ClientOps](benchmarks/src/main/scala/opensearch4s/benchmarks/ClientOps.scala) and
[JavaShop](benchmarks/src/main/java/opensearch4s/benchmarks/sdk/JavaShop.java), and in
[ProductCodecBenchmark](benchmarks/src/main/scala/opensearch4s/benchmarks/ProductCodecBenchmark.scala).

* One call at a time, from one thread, on a connection that is already open. Each number is the mean of 3 JVMs with 5
  iterations each, after a warmup.
* Before measuring, each client reads back all 9,750 products in stock and compares them with the ones written, reads
  one product by id, saves a bulk of 100 and runs the aggregation. A client that gets any of it wrong stops the run. Each
  codec reads the same product back, and what it writes is read back by `opensearch4s`.
* Each JVM starts with a fresh index of 10,000 products. The index has one shard and no replica. Refresh is off while
  measuring, so every search sees the same documents. Saves go to a second index.
* All three receive plain JSON. The HTTP library of the Java client asks for gzip by default; that is turned off here, as
  it is off in the other two.
* `opensearch4s` runs each call to the end with its runtime's own way of running an effect, so the cost of the runtime
  is included. The Java client is synchronous, and elastic4s's `Future` is awaited.
* The memory is what is allocated in the JVM during one call. It leaves out the server.
* OpenSearch and the JVM run in two containers that share a loopback interface, on separate CPU sets.

<!-- report:errors -->
<!-- /report -->

<!-- report:setup -->
<!-- /report -->

### Reproducing the run

It needs Linux, JDK 25, sbt, Docker and Python 3. The [runner](benchmarks/run-linux.sh) starts a disposable OpenSearch
and stops it at the end.

```bash
SMOKE=1 bash benchmarks/run-linux.sh                 # a few minutes: checks the setup
bash benchmarks/run-linux.sh                         # everything, about an hour
SUITES=ProductCodec bash benchmarks/run-linux.sh     # only this suite
python3 -I benchmarks/report.py target/jmh-<date> --write BENCHMARKS.md --write README.md
```

The last line fills in the tables of this page and of the README, and draws the charts. Without `--write` it prints the
tables.

By default the JVM takes CPUs 0–15 and OpenSearch 16–23. On a smaller machine set `JVM_CPUS` and `DB_CPUS` to two sets
that do not overlap.
