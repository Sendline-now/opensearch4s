# Changelog

[← back to the README](README.md)

Notable changes per release. Binary compatibility rules and upgrade notes are in
[COMPATIBILITY.md](COMPATIBILITY.md); what is left out is in [ROADMAP.md](ROADMAP.md).

## Unreleased

### Changed

- ZIO 2.2.0, jsoniter-scala 2.46.0.

## 1.1.0

Binary compatible with `1.0.0`.

### Added

- **`opensearch4s-ox`, a fifth runtime.** On [ox](https://ox.softwaremill.com) a call inside a `supervised` scope returns
  its result, and `stream` is an `ox.flow.Flow`. Needs JDK 21. See [Runtimes](docs/runtimes.md#ox).

## 1.0.0

The first stable release. Breaks now wait for the next major version. Not binary compatible with `0.1.x`: recompile. See
[Upgrading from 0.1.x to 1.0.0](COMPATIBILITY.md#upgrading-from-01x-to-100).

### Changed

- The effects and streams of all runtimes come from [bridge4s](https://github.com/Sendline-now/bridge4s) `1.0.0`. `opensearch4s.Effect` is `bridge4s.AsyncEffect`,
  and `Streamable` and `StreamBridge` are those of bridge4s.

### Dependencies

- opensearch-java 3.11.1, cats-effect 3.7.2 and bridge4s 1.0.0. The build uses sbt 2.1.4.

## 0.1.2

Binary compatible with 0.1.0 and 0.1.1.

### Dependencies

- ZIO 2.1.28. The build uses sbt 2.1.3.

## 0.1.1

Binary compatible with 0.1.0.

### Fixed

- A single request answered about 60 µs later than it could: the JDK HTTP client handed every response to its own
  thread pool before the runtime got it. The exchange now completes on the thread that read it.

## 0.1.0

First public release: `opensearch4s` for OpenSearch 2.19 and 3 on Scala 3.9 LTS.

### Added

- **`opensearch4s-json`**: `JsonCodec` and its derivation for case classes, named tuples, enums and sealed traits, on
  `jsoniter-scala-core`, with field naming and errors that name the path.
- **`opensearch4s-core`**:
  - `Index` definitions: the mapping, the typed fields and the document's id in one place, nested documents and objects,
    settings, analysis and aliases, and `createIfAbsent` that reports how an existing mapping differs.
  - Documents: save, insert, read, update and delete, optimistic concurrency, updates of many documents by query, and
    bulk writes that are split by size and repeat only the refused commands.
  - Typed queries, sorting, highlighting, partial reads into a named tuple or a case class, search cursors, and streams
    over a scroll that is closed however the stream ends.
  - Typed metric and bucket aggregations that return a named tuple.
  - `OpenSearchError`, which tells a request that never arrived from one whose outcome is not known.
  - Several nodes, retries that never repeat a write which may have been done, basic and bearer authentication, TLS from
    PEM files, and an `HttpBackend` to wrap or replace.
- **`opensearch4s-cats`**, **`opensearch4s-zio`**, **`opensearch4s-kyo`**, **`opensearch4s-rapid`**: the client with the
  effect, the stream and the resource of each runtime.
- **`opensearch4s-circe`**, **`opensearch4s-zio-json`**: use the codecs your models already have.
- **`opensearch4s-aws`**: request signing for Amazon OpenSearch Service and Serverless, without the AWS SDK.
- **`opensearch4s-testkit`**: `FakeBackend`, which answers with what you prepared and records what was sent.
