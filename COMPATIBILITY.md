# Compatibility

[← back to the README](README.md)

What the artifacts promise, and which versions of Scala, Java and OpenSearch are supported.

* [What the artifacts promise](#what-the-artifacts-promise)
* [Scala versions](#scala-versions)
* [Java versions](#java-versions)
* [OpenSearch versions](#opensearch-versions)
* [Release history](#release-history)

## What the artifacts promise

* `versionScheme := "semver-spec"` describes the contract of published artifacts.
* Binary compatibility is checked by [MiMa](https://github.com/lightbend/mima) on every CI build. `0.1.0` is the first
  baseline.
* While the library is on `0.x`, a minor release may break binary or source compatibility. Every break is listed here
  with a migration section. From `1.0.0` onward, breaks wait for a major release.
* `opensearch4s-kyo` sits outside that promise while Kyo is on a release candidate (`1.0.0-RC7`).

## Scala versions

* Every published module is built with Scala 3.9 LTS (`3.9.0`).
* A project on Scala 3.9 or newer can use the library. One on Scala 3.3 LTS cannot, because TASTy is not forward
  compatible. Scala 2 is not supported.
* CI compiles the integration tests with Scala 3.10, and a separate application against the published artifacts with 3.9
  and 3.10.

## Java versions

| Module | Needs |
| --- | --- |
| `opensearch4s-kyo` | JDK 25, because kyo publishes Java 25 class files |
| `opensearch4s-rapid` | JDK 17. JDK 21 or newer is better: rapid then runs on virtual threads, and before that every request in flight holds a thread of a small pool |
| everything else | JDK 17 |

CI runs the tests on JDK 17, 21 and 25. Building the repository needs JDK 25.

## OpenSearch versions

* The integration tests run against OpenSearch 2.19.9 and 3.10.1.
* Elasticsearch is not supported.
* Request signing for AWS matches the test vectors that AWS publishes. The client has not been run against Amazon
  OpenSearch Service or Serverless yet, nor against a cluster of several nodes.

## Release history

* `0.1.2` — ZIO 2.1.28; binary compatible with 0.1.0 and 0.1.1.
* `0.1.1` — single requests answer sooner; binary compatible with 0.1.0.
* `0.1.0` is the first release.
