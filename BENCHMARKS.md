# Benchmarks

[← back to the README](README.md)

What the client itself costs: rendering a request and reading its answer, with no server and no network. Both libraries
get the same prepared answer, and give back the same case classes.

| | opensearch4s | with circe codecs | elastic4s 9.5.2 |
| --- | ---: | ---: | ---: |
| search, 10 documents | **167,857** ± 6,631 | 39,963 ± 217 | 18,491 ± 286 |
| search, 1000 documents | **2,188** ± 46 | 375 ± 26 | 181 ± 2 |
| bulk of 500 documents | **2,947** ± 30 | 1,160 ± 30 | 672 ± 9 |
| aggregation, 50 buckets with two inside each | **78,656** ± 1,586 | | 17,655 ± 888 |
| rendering a query with four filters | **1,153,808** ± 34,065 | | 261,952 ± 4,606 |

Operations per second; higher is better. Memory allocated by one operation:

| | opensearch4s | with circe codecs | elastic4s 9.5.2 |
| --- | ---: | ---: | ---: |
| search, 10 documents | **16.3 kB** | 93.1 kB | 160.1 kB |
| search, 1000 documents | **1.38 MB** | 9.17 MB | 15.05 MB |
| bulk of 500 documents | **0.64 MB** | 3.75 MB | 6.56 MB |
| aggregation | **41.8 kB** | | 119.1 kB |
| rendering a query | **3.2 kB** | | 23.5 kB |

## How to read this

* This is not how much faster a search gets. OpenSearch takes milliseconds where the client takes microseconds. The
  difference shows with large pages, streams and bulk loads, and in garbage collection.
* `elastic4s` runs with its circe module, so the middle column compares the same codecs. The rest of the distance is
  jsoniter-scala and not building a tree.
* elastic4s is measured with `Id` as its effect, and opensearch4s with the plain synchronous effect of its tests, so no
  runtime is included in either.
* Two runs of the whole table differed by up to a third in a row, for both libraries. Read the ratios, not the digits:
  about ten times for a search, and four to five for an aggregation, a bulk and rendering.

## The run

Intel Core i7-13700KF, Windows 11, Temurin 25.0.1, Scala 3.9.0, JMH 1.37: one thread, 3 forks, 5 × 1 s of warmup and
5 × 1 s of measurement each, with the GC profiler. The forks were pinned to the performance cores. It was a working
desktop, not an idle machine.

```bash
sbt "benchmarks/Jmh/run -prof gc"
```

The code is in [benchmarks](benchmarks/src/main/scala/opensearch4s/benchmarks).
