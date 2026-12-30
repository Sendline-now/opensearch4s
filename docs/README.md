# opensearch4s guides

[← back to the README](../README.md)

Read [Getting started](getting-started.md) first; the rest can be read in any order. The `Books` index that the guides
search is defined in [Index definitions](indexes.md).

| Guide | Read it when you want to |
| --- | --- |
| [Getting started](getting-started.md) | install the library, or use another runtime |
| [Coming from elastic4s](coming-from-elastic4s.md) | move an OpenSearch project from `elastic4s`, an index at a time |
| [Connecting](connecting.md) | connect to a cluster with authentication, TLS or AWS, set timeouts and retries |
| [Index definitions](indexes.md) | describe an index, create it, change its mapping, swap it behind an alias |
| [JSON codecs](json.md) | derive or write a codec, rename fields, use circe or zio-json |
| [Documents](documents.md) | save, read, update and delete documents, one by one or in bulk |
| [Queries](queries.md) | write a query |
| [Searching](searching.md) | sort, page, highlight, read a few fields, or stream |
| [Aggregations](aggregations.md) | count, measure and group |
| [Errors](errors.md) | handle a failure |
| [Testing](testing.md) | test code that uses the client, with no server |
| [Runtimes](runtimes.md) | know what cancellation does, or write a backend |

## Other documents

* [CHANGELOG.md](../CHANGELOG.md): notable changes per release.
* [COMPATIBILITY.md](../COMPATIBILITY.md): binary compatibility rules and Scala, Java and OpenSearch versions.
* [DESIGN.md](../DESIGN.md): why the library is the way it is.
* [BENCHMARKS.md](../BENCHMARKS.md): the client next to the official Java client and elastic4s, the codecs, the runtimes,
  and how to run it.
* [ROADMAP.md](../ROADMAP.md): what is left out for now, and what to do meanwhile.
