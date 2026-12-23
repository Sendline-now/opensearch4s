# Benchmarks

[← back to the README](README.md)

What `opensearch4s` costs next to the official Java client and elastic4s, how its codec compares with the others, and
which runtime is the fastest. Every number here is the time or the memory of **one operation, so lower is better**.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="benchmarks/charts/clients-dark.svg">
  <img src="benchmarks/charts/clients-light.svg" width="480" alt="A search that returns 1,000 products, on cats-effect: opensearch4s takes 3.6 ms and 2.2 MB, the official Java client 4.7 ms and 5.0 MB, elastic4s 8.4 ms and 16.5 MB">
</picture>

* **A search that returns 1,000 products takes 3.6 ms with `opensearch4s`, 4.7 ms with the official Java client and
  8.4 ms with elastic4s.**
* **It allocates 2.2 MB, where the Java client allocates 5.0 MB and elastic4s 16.5 MB.** Less garbage means fewer
  pauses under load.
* **On a single document the official Java client is the fastest,** by 0.05 to 0.08 ms a request. Reading one product
  takes it 0.12 ms and `opensearch4s` 0.19 ms.
* **The default codec is second only to jsoniter-scala,** on which it is built, and three to four times as fast as
  Jackson, zio-json and circe at reading.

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

| Operation | Official Java client | **opensearch4s** | elastic4s |
| --- | ---: | ---: | ---: |
| Read one product by id | 0.12 ms | 0.19 ms | 0.20 ms |
| Search, 10 hits | 0.48 ms | 0.50 ms | 0.52 ms |
| Search, 1,000 hits | 4.66 ms | 3.59 ms | 8.42 ms |
| Terms with an average, 10,000 products | 0.28 ms | 0.33 ms | 0.28 ms |
| Save one product | 0.19 ms | 0.27 ms | 0.27 ms |
| Save 100 products in one bulk | 1.46 ms | 1.49 ms | 1.71 ms |
| Update one field | 0.28 ms | 0.33 ms | 0.28 ms |

<!-- /report -->

Memory allocated in the JVM:

<!-- report:clients-memory -->

| Operation | Official Java client | **opensearch4s** | elastic4s |
| --- | ---: | ---: | ---: |
| Read one product by id | 18.8 KB | 22.2 KB | 52.2 KB |
| Search, 10 hits | 79.9 KB | 45.7 KB | 215 KB |
| Search, 1,000 hits | 5.04 MB | 2.17 MB | 16.5 MB |
| Terms with an average, 10,000 products | 38.9 KB | 26.2 KB | 59.3 KB |
| Save one product | 34.0 KB | 23.3 KB | 54.3 KB |
| Save 100 products in one bulk | 0.36 MB | 0.23 MB | 1.47 MB |
| Update one field | 33.0 KB | 23.9 KB | 49.6 KB |

<!-- /report -->

### What to take from it

* **The more documents a response carries, the more the reading of it counts.** `opensearch4s` parses the response once,
  from bytes into your case classes. elastic4s reads each `_source` into a map, writes the map back out as a string, and
  then circe parses that string. The Java client reads the response with Jackson.
  At 1,000 hits `opensearch4s` takes three quarters of the Java client's time and less than half its memory, and
  elastic4s takes more than twice as long with seven times the memory. At 10 hits the three take the same time,
  within 0.04 ms, and the memory keeps the same order.
* **A single document is where the official client leads.** It reads, saves and updates one product 0.05 to 0.08 ms
  sooner than `opensearch4s`, which is a third of a read. The benchmark calls the Java client from its own thread,
  which waits there for the answer. A call of `opensearch4s` starts an effect on its runtime and comes back to a fiber
  from the HTTP client's thread. That way is most of the difference: called without a runtime, the HTTP backend of
  `opensearch4s` answers within 0.02 ms of the Java client. It costs the same whatever the response carries, so it
  shows on one document and not on a thousand. The codec takes under half a microsecond. elastic4s is as fast as
  `opensearch4s` on reads and saves, and as fast as the Java client on updates.
* **A bulk of 100 takes the same time with `opensearch4s` and the Java client,** 1.5 ms, and 1.7 ms with elastic4s. All
  three send the same 100 commands. `opensearch4s` allocates two thirds of the Java client's memory and a sixth of
  elastic4s's.
* **The aggregation is mostly the server's work.** Its response is small: the Java client and elastic4s take 0.28 ms and
  `opensearch4s` 0.33 ms.
* **A network makes these differences smaller.** Here the server is on the same machine. The memory stays the same
  wherever the server is.

## Codecs

A codec turns the JSON bytes of a document into your class and back. There is no server in this part. The same product
as above:

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="benchmarks/charts/codecs-dark.svg">
  <img src="benchmarks/charts/codecs-light.svg" width="480" alt="Reading and writing one product: jsoniter-scala takes 0.27 and 0.14 µs, the opensearch4s JsonCodec 0.37 and 0.27 µs, Jackson 1.12 and 0.47 µs, zio-json 1.14 and 0.40 µs, circe 1.70 and 1.28 µs">
</picture>

<!-- report:codecs -->

| Codec | Read: time | Read: memory | Write: time | Write: memory |
| --- | ---: | ---: | ---: | ---: |
| jsoniter-scala | 0.27 µs | 1.10 KB | 0.14 µs | 0.36 KB |
| **opensearch4s JsonCodec** | 0.37 µs | 1.26 KB | 0.27 µs | 0.38 KB |
| Jackson | 1.12 µs | 3.98 KB | 0.47 µs | 1.32 KB |
| zio-json | 1.14 µs | 3.67 KB | 0.40 µs | 2.48 KB |
| circe | 1.70 µs | 7.83 KB | 1.28 µs | 7.76 KB |

<!-- /report -->

* **jsoniter-scala** is its own derived codec, with the default configuration. `opensearch4s-json` is built on its reader
  and writer, so it is the practical limit.
* **`JsonCodec`** is what you get from `derives JsonCodec`. It carries more than jsoniter-scala's codec: the stored
  field names that queries use, what a missing field means, and a path in each error. See [JSON codecs](docs/json.md).
* **Jackson** is what the official Java client uses, here with the same mapper and the same Java record.
* **circe and zio-json** are measured the way `opensearch4s-circe` and `opensearch4s-zio-json` call them: circe from
  the bytes, zio-json from a string. The bridges add a copy of each document's bytes to that.

`JsonCodec` reads a product in 1.4 times the time of jsoniter-scala and writes it in twice the time, for what it
carries on top. It reads three times as fast as Jackson and zio-json and 4.6 times as fast as circe, and writes 1.5
to 1.7 times as fast as Jackson and zio-json and 4.7 times as fast as circe.

## Choosing a runtime

The API is the same on all four, so this is a choice between effect systems and not between features. The same
operations as above, with the official Java client for reference:

<!-- report:runtimes-time -->

| Operation | Official Java client | cats-effect | ZIO | rapid | Kyo |
| --- | ---: | ---: | ---: | ---: | ---: |
| Read one product by id | 0.12 ms | 0.19 ms | 0.19 ms | 0.17 ms | 0.21 ms |
| Search, 10 hits | 0.48 ms | 0.50 ms | 0.52 ms | 0.44 ms | 0.53 ms |
| Search, 1,000 hits | 4.66 ms | 3.59 ms | 3.60 ms | 3.53 ms | 3.69 ms |
| Terms with an average, 10,000 products | 0.28 ms | 0.33 ms | 0.34 ms | 0.28 ms | 0.36 ms |
| Save one product | 0.19 ms | 0.27 ms | 0.27 ms | 0.23 ms | 0.30 ms |
| Save 100 products in one bulk | 1.46 ms | 1.49 ms | 1.47 ms | 1.45 ms | 1.54 ms |
| Update one field | 0.28 ms | 0.33 ms | 0.34 ms | 0.29 ms | 0.36 ms |

<!-- /report -->

Memory allocated in the JVM:

<!-- report:runtimes-memory -->

| Operation | Official Java client | cats-effect | ZIO | rapid | Kyo |
| --- | ---: | ---: | ---: | ---: | ---: |
| Read one product by id | 18.8 KB | 22.2 KB | 22.5 KB | 20.5 KB | 24.2 KB |
| Search, 10 hits | 79.9 KB | 45.7 KB | 46.6 KB | 44.3 KB | 48.2 KB |
| Search, 1,000 hits | 5.04 MB | 2.17 MB | 2.17 MB | 2.17 MB | 2.18 MB |
| Terms with an average, 10,000 products | 38.9 KB | 26.2 KB | 26.9 KB | 24.6 KB | 28.5 KB |
| Save one product | 34.0 KB | 23.3 KB | 23.6 KB | 21.9 KB | 25.4 KB |
| Save 100 products in one bulk | 357 KB | 227 KB | 224 KB | 225 KB | 229 KB |
| Update one field | 33.0 KB | 23.9 KB | 24.3 KB | 22.5 KB | 25.9 KB |

<!-- /report -->

The memory of the four runtimes is within 20% of each other on every operation.

* If your application already uses a runtime, stay with it. On a single document the four are within 0.07 ms of each
  other, and on 1,000 hits within 5%.
* rapid has the shortest path for one document, and Kyo the longest, on one document and on 1,000 hits.
* These are calls one at a time. They say nothing about how a runtime schedules thousands of fibers.

## Getting the most out of opensearch4s

### Write in bulk

One `saveAll` of 100 products is one request. A hundred `save` calls are a hundred round trips.
With `opensearch4s` the bulk takes 1.5 ms, where a hundred single saves take 27 ms, eighteen times as long.
`saveStream` sends a bulk per chunk for a stream of any length; see [Documents](docs/documents.md#bulk-writes).

### Stream what does not fit in a page

OpenSearch refuses a page that ends past the 10,000th hit. `search(...).batchSize(1000).stream` reads any number of
documents a page at a time, with a scroll that is closed when the stream ends. See [Searching](docs/searching.md#streams).

### Prefer `derives JsonCodec` in a hot path

A model that already has circe or zio-json codecs works through the bridges, at the cost those libraries have in
[Codecs](#codecs). `derives JsonCodec` reads and writes the bytes directly.

## How it was measured

<!-- report:run -->

Measured with [JMH](https://github.com/openjdk/jmh) on December 18, 2026, at commit `1b21313`.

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
  Memory is in decimal units: 1 KB is 1,000 bytes.
* OpenSearch and the JVM run in two containers that share a loopback interface, on separate CPU sets.

<!-- report:errors -->

For the clients, JMH's 99.9% error is at most 9% of the score, and 2% in the median. For the codecs, JMH's 99.9% error is at most 3% of the score, and 1% in the median. Read smaller differences as none.

<!-- /report -->

<!-- report:setup -->

| | |
| --- | --- |
| Machine | Intel Core i7-13700KF, 31 GB RAM, Ubuntu 24.04 in WSL 2 |
| OpenSearch | 3.10.1, a single node, a 4 GB heap |
| JVM | Temurin 25.0.5.1, G1, a 1 GB heap |
| Clients | opensearch-java 3.11.0 with Jackson 2.22.4, elastic4s 9.5.2 with circe 0.14.17 |
| Codecs | jsoniter-scala 2.45.0, circe 0.14.17, zio-json 1.1.3, Jackson 2.22.4 |
| Runtimes | cats-effect 3.7.1, fs2 3.16.0, ZIO 2.1.27, rapid 2.10.0, Kyo 1.0.0-RC7 |
| Scala and JMH | Scala 3.9.0, JMH 1.37 |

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
