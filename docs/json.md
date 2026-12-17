# JSON codecs

[← back to the README](../README.md) · [all guides](README.md)

`JsonCodec[A]` reads and writes `A` directly from and to bytes. `derives JsonCodec` makes one:

```scala
import java.time.Instant

import opensearch4s.json.{JsonCodec, JsonCodecConfig, notStored, stored}

enum Format derives JsonCodec:
  case Paperback, Hardcover

final case class Edition(isbn: String, format: Format, printedAt: Instant, notes: Option[String]) derives JsonCodec
// {"isbn":"…","format":"Paperback","printedAt":"2026-01-02T03:04:05Z"}
```

* A `None` is left out; a missing field, or `null`, is read as `None`.
* Unknown fields are skipped, and fields may come in any order.
* A field that is missing and is not an `Option` is an error that names its path, such as `reviews.2.stars`. The
  message never contains the document's own values, except that the path through a map has its keys.
* A `BigDecimal` keeps every digit. `NaN` and infinities have no form in JSON, and writing one is an
  `IllegalArgumentException`.
* Where a list is declared, one bare value is read as a list of one, and `null` or nothing as an empty list, because
  OpenSearch does not tell them apart. The same goes for a map.
* A repeated field counts once, with its last value.
* Numbers have to be written as numbers of their type: see [below](#documents-written-by-others).

Nothing is derived that you did not ask for: a field whose type has no codec is a compile error.

## Field names

A configuration in scope applies to the codec derived there. Queries and mappings follow the stored names:

```scala
final case class Copy(
    copyId: Long,
    @stored("loc") location: String,
    @notStored cover: Option[String] = None, // not written; read as its default, or None
)

object Copy:
  given JsonCodecConfig = JsonCodecConfig.SnakeCase
  given JsonCodec[Copy] = JsonCodec.derived
// {"copy_id":1,"loc":"A-12"}
```

| `JsonCodecConfig` | Default |
| --- | --- |
| `withFieldNaming` | names as in Scala; `FieldNaming.snakeCase`, `kebabCase`, or a function |
| `withOmitNoneFields` | `true`; `false` writes `null` |
| `withDecodeMissingAsDefault` | `false`; `true` uses the field's default value when it is missing. A `None` whose default is something else is then written as `null` |
| `withDiscriminatorField`, `withDiscriminatorNaming` | `"type"`, and the case's name |

## Enums and sealed traits

An enum whose cases have no fields is a string. Otherwise every case is an object with its name beside its fields:

```scala
sealed trait Movement derives JsonCodec

object Movement:
  final case class Lent(to: String)  extends Movement // {"type":"Lent","to":"ann"}
  case object Returned               extends Movement // {"type":"Returned"}
```

## Wrappers and other types

```scala
import opensearch4s.json.KeyCodec

final case class Isbn(value: String)

object Isbn:
  given JsonCodec[Isbn] = JsonCodec[String].iemap(text => Either.cond(text.length == 13, Isbn(text), "an ISBN has 13 digits"))(_.value)
  given KeyCodec[Isbn]  = KeyCodec[String].imap(Isbn(_))(_.value)
```

`imap` converts, `iemap` converts and may refuse. `KeyCodec` is for a type used as a document id or a map key. With
both, `field.keyword(_.isbn)` is compared with `Isbn` values, and `Index[Edition, Isbn]` has them as ids.

## Documents written by others

OpenSearch takes `"1"` and `1.0` for an `integer` field and keeps the document as it came, so an index that other
programs write to may hold what a strict codec refuses. The codecs differ:

| In the document | derived | circe | zio-json |
| --- | --- | --- | --- |
| `1.0` or `1e0` for an `Int` | error | 1 | error |
| `"1"` for a number | error | 1 | 1 |
| a repeated field | the last | the last | error |
| half of a surrogate pair, `\ud800` | error | kept, and written back as `?` | kept, and written back as `?` |
| `1e400` for a `Double` | error | `Infinity` | `Infinity` |
| `null`, or nothing, for a list | empty | error | error |

The derived codec is strict because a wrong number is worse than an error. Where you need to be lenient, say so for that
type:

```scala
import opensearch4s.json.RawJson

opaque type Count = Int

object Count:
  private def read(raw: RawJson): Either[String, Count] =
    raw.text.stripPrefix("\"").stripSuffix("\"").toDoubleOption.filter(_.isValidInt).map(_.toInt).toRight("not a count")

  given JsonCodec[Count] = JsonCodec[RawJson].iemap(read)(count => RawJson(count.toString))
```

## RawJson

`RawJson` is a JSON value you do not want to model: a field of a document, a query, a mapping. It checks that the text
is one valid JSON value. `raw.as[A]` reads it, and `RawJson.of(value).text` is the JSON of any value with a codec.

## Codecs you already have

| Your models have | Add | Write | Cost |
| --- | --- | --- | --- |
| jsoniter-scala codecs | nothing | `JsonCodec.fromJsoniter(codec)` | none |
| [circe](https://github.com/circe/circe) codecs | `opensearch4s-circe` | `CirceCodec()` | goes through circe's `Json` |
| [zio-json](https://github.com/zio/zio-json) codecs | `opensearch4s-zio-json` | `ZioJsonCodec()` | goes through text |

```scala
import io.circe.Codec
import com.github.plokhotnyuk.jsoniter_scala.macros.JsonCodecMaker

import opensearch4s.circe.CirceCodec

final case class Member(id: String, name: String) derives Codec.AsObject

object Member:
  given JsonCodec[Member] = CirceCodec()

final case class Visit(memberId: String, at: Instant)

object Visit:
  given JsonCodec[Visit] = JsonCodec.fromJsoniter(JsonCodecMaker.make[Visit])
```

`JsonCodecMaker` is in `jsoniter-scala-macros`, which you add yourself. `opensearch4s-json` is built on
`jsoniter-scala-core` alone.

None of these codecs tells how it spells the fields. If yours renames them, say so, or queries and the mapping will use
the wrong names: `CirceCodec(FieldNaming.snakeCase)`, `JsonCodec.fromJsoniter(codec, FieldNaming.snakeCase)`. A derived
`JsonCodec` needs no such reminder.
