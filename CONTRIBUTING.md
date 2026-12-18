# Contributing to opensearch4s

## Building

The build needs **JDK 25**, because kyo's macros do. What it publishes targets Java 17.

```bash
sbt Test/compile          # everything, the documentation's snippets included
sbt "testOnly *"          # unit tests
sbt "it/testOnly *"       # integration tests, which need Docker
sbt "scalafmtAll; it/Test/scalafmt; scalafmtSbt"
```

sbt 2 takes several tasks as one string with `;`, and replays the results of tests whose inputs did not change.

| Variable | Effect |
| --- | --- |
| `OPENSEARCH4S_TEST_JAVA_HOME` | the tests run on that JDK (17 or 21), without those of kyo |
| `OPENSEARCH4S_TEST_IMAGE` | the image for the integration tests, `opensearchproject/opensearch:3.10.1` by default |
| `OPENSEARCH4S_TEST_URL` | the integration tests use this server. They create and drop indexes: never point it at data you need |
| `OPENSEARCH4S_TEST_PASSWORD`, `OPENSEARCH4S_TEST_CA` | the password of `admin` there, and the PEM file of its certificate authority |

`SecurityItSpec` starts a server with the security plugin whatever these say.

`consumer` is a separate build: an application that depends on the published artifacts the way a user does. It catches
what the modules cannot see about themselves, such as a dependency missing from a POM or a warning that a macro leaves in
the caller's code. CI runs it on JDK 17 with Scala 3.9 and 3.10, together with the Quick start from `README.md`: keep that
the second `scala` block under its heading, and a complete application.

```bash
sbt 'set every version := "0.0.0-consumer"; set every publishTo := Some(MavenCache("consumer", file("target/consumer-repository"))); publish'
cd consumer && OPENSEARCH4S_VERSION=0.0.0-consumer OPENSEARCH4S_REPOSITORY=../target/consumer-repository sbt run
```

`sbt checkVulnerabilities` asks [osv.dev](https://osv.dev) about every dependency of the published modules. CI does it
once a week.

## Layout

| Path | What lives there |
| --- | --- |
| `json/core` | `JsonCodec` and its derivation |
| `json/circe`, `json/zio` | bridges from other codecs |
| `core` | the client. The API is in `opensearch4s`; what it does with it is in `internal` |
| `runtime/*` | `Effect` and `StreamBridge` for each runtime |
| `aws`, `testkit` | request signing; `FakeBackend` |
| `it` | tests against OpenSearch, compiled by the newest Scala |
| `docs` | the guides, and the project that compiles their snippets |
| `benchmarks` | JMH: the clients against a live OpenSearch, and the codecs; see [BENCHMARKS.md](BENCHMARKS.md) |
| `consumer` | a build of its own that uses the published artifacts |

## Tests

* A query, an aggregation or an update needs two tests: one of the JSON it renders, in `core`, and one in `it` that
  shows OpenSearch does with it what the method's name says. OpenSearch accepts much that it then ignores.
* What has to be the same on every runtime goes into `RuntimeBehaviour`, in the tests of `testkit`.
* What must not compile is tested with `assertDoesNotCompile` or `typeCheckErrors`.

## Style

Formatting is scalafmt's. Warnings fail the build. The code has no comments: name things better, or explain in
[docs/](docs/README.md) or [DESIGN.md](DESIGN.md).

## Documentation

The README is the landing page. Behaviour, defaults and limits belong in the guide for their topic, and reasons in
DESIGN.md. Every `scala` block is compiled, those of one document together and in order, so a block can use what an
earlier one defined.

## Releasing

1. In one pull request, set the version in `build.sbt` and in the install snippets, and add a section to
   [CHANGELOG.md](CHANGELOG.md).
2. After the merge, tag that commit on `main` with the version: `v` and the number, as in `v0.2.0`.
3. The [Release](.github/workflows/release.yml) workflow checks the tag, runs the tests again and then waits for a
   maintainer to approve the `maven-central` environment.
4. After the approval it signs the artifacts and publishes them to Maven Central. A published version cannot be
   replaced or deleted.

## Pull requests

Keep one to a single change, with its tests and its documentation.
