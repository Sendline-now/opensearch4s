# Index definitions

[← back to the README](../README.md) · [all guides](README.md)

An index definition says how each field of a document is indexed. The guides use this one:

```scala
import java.time.LocalDate

import opensearch4s.json.JsonCodec
import opensearch4s.{Fields, GeoPoint, Index, IndexSettings, UnmappedFields}

final case class Author(name: String, country: Option[String]) derives JsonCodec

final case class Review(user: String, stars: Int, text: String) derives JsonCodec

final case class Book(
    id: String,
    title: String,
    notes: Option[String],
    author: Author,
    reviews: List[Review],
    tags: List[String],
    price: BigDecimal,
    pages: Int,
    inPrint: Boolean,
    published: LocalDate,
    shelf: Option[GeoPoint],
    embedding: Vector[Float],
) derives JsonCodec

object Authors extends Fields[Author]:
  val name    = field.keyword(_.name)
  val country = field.keyword(_.country)

object Reviews extends Fields[Review]:
  val user  = field.keyword(_.user)
  val stars = field.number(_.stars)
  val text  = field.text(_.text)

object Books extends Index[Book, String]("books", _.id):
  val id        = field.keyword(_.id)
  val title     = field.text(_.title, _.analyzer("english"))
  val titleRaw  = field.variant(title, "raw").keyword
  val notes     = field.text(_.notes)
  val author    = field.obj(_.author, Authors)
  val reviews   = field.nested(_.reviews, Reviews)
  val tags      = field.keyword(_.tags)
  val price     = field.scaledFloat(_.price, scalingFactor = 100)
  val pages     = field.number(_.pages)
  val inPrint   = field.boolean(_.inPrint)
  val published = field.date(_.published)
  val shelf     = field.geoPoint(_.shelf)
  val embedding = field.vector(_.embedding, dimension = 3)

  override def indexSettings: IndexSettings   = IndexSettings.Default.withShards(1).withReplicas(1)
  override def unmappedFields: UnmappedFields = UnmappedFields.Rejected
```

The selector `_.title` is checked when it compiles, and the path it stands for comes from the codec, so a renamed field
is renamed in the mapping and in every query. `Option` and collections are looked through: OpenSearch indexes a list
the way it indexes one value.

## Kinds of fields

| Declaration | Mapping | Scala types | What it can do |
| --- | --- | --- | --- |
| `field.text` | `text` | `String`, or a [wrapper](#wrappers) over one | full-text matching |
| `field.keyword` | `keyword` | anything with a `JsonCodec` that is not an object: strings, ids, enums | equality, prefixes, sorting, grouping |
| `field.number` | by type: `integer`, `long`, `double`… | the numeric types except `BigDecimal` | comparison, sorting, metrics |
| `field.scaledFloat` | `scaled_float` | `BigDecimal`, `Double`, `Float` | the same; for money. [Sorting by it](searching.md#sorting) has a catch outside this client |
| `field.date` | `date` | `Instant`, `LocalDate` and the other `java.time` dates | comparison, sorting, calendar buckets |
| `field.boolean` | `boolean` | `Boolean` | `isTrue`, `isFalse` |
| `field.ip` | `ip` | anything written as an address | comparison, `within(cidr)` |
| `field.geoPoint` | `geo_point` | `GeoPoint` | distance, boxes |
| `field.vector` | `knn_vector` | `Vector[Float]`, `Array[Float]` and so on | nearest neighbours |
| `field.obj` | inner `properties` | a case class with `Fields` of its own | `Books.author / Authors.name` |
| `field.nested` | `nested` | a collection of case classes | `exists`, nested sorting and aggregation |
| `field.raw` | whatever you pass | any | `isPresent`, `isMissing`, and fields inside it by name |

The second argument sets mapping parameters: `_.analyzer("english")`, `_.ignoreAbove(256)`, `_.docValues(false)`,
`_.indexed(false)`. `_.param("name", RawJson("…"))` sets any other.

`field.variant(title, "raw").keyword` indexes the same value a second way, as OpenSearch's `fields` do. Match on
`title`, sort by `titleRaw`.

**Dates are indexed to the millisecond.** The document keeps the microseconds of an `Instant.now`, but conditions and
sorting do not see them, so "everything after the last one I have" can miss or repeat some.
`field.date(_.at, _.nanoseconds)` indexes them all, for dates between 1970 and 2262. Aggregations still answer in
milliseconds.

**Object or nested?** Inside an `obj` collection OpenSearch forgets which values belonged together: "a review by Ann
with five stars" also matches a book that Ann gave two stars and Bob five. `nested` keeps them together and costs a
hidden document per element.

### Wrappers

A type of your own over a `Long`, a `BigDecimal`, a date or a `String` says what it is stored as, beside its
[codec](json.md#wrappers-and-other-types):

```scala
import opensearch4s.fields.{DateType, FractionalType, NumericType, TextType}

final case class Cents(value: Long)
final case class Money(value: BigDecimal)
final case class Day(value: LocalDate)
final case class Title(value: String)

given NumericType[Cents]    = NumericType[Long].as[Cents]
given FractionalType[Money] = FractionalType[BigDecimal].as[Money]
given DateType[Day]         = DateType[LocalDate].as(Day(_))
given TextType[Title]       = TextType[String].as[Title]
```

A `keyword` needs the codec alone.

### Sealed traits

The fields of an enum or a sealed trait whose cases hold data cannot be selected, since each case has its own. Declare
such a value raw and name what you search by:

```scala
import opensearch4s.json.RawJson

enum Stock derives JsonCodec:
  case Available(quantity: Int)
  case Announced(on: LocalDate)

final case class Item(id: String, stock: Stock) derives JsonCodec

object Items extends Index[Item, String]("items", _.id):
  val stock    = field.raw(_.stock, RawJson("""{"properties":{"type":{"type":"keyword"},"quantity":{"type":"integer"}}}"""))
  val kind     = stock.keyword("type")
  val quantity = stock.number[Int]("quantity")
```

### Attributes known only by name

A map of attributes has no fields to select. Declare it raw and name the fields, and their types, where you use them:

```scala
import opensearch4s.Query

final case class Gadget(id: String, attributes: Map[String, String]) derives JsonCodec

object Gadgets extends Index[Gadget, String]("gadgets", _.id):
  val attributes = field.raw(_.attributes, RawJson("""{"type":"flat_object"}"""))

val red: Query[Gadget]   = Gadgets.attributes.keyword("color") === "red"
val large: Query[Gadget] = Gadgets.attributes.number[Int]("size").gte(40)
```

Nothing checks that such a field exists or has that type. In a `flat_object` every value is a keyword. In an `object` with
dynamic mapping a string becomes `text` with a keyword beside it, so there it is `keyword("color.keyword")`.

## Fields you did not declare

`Books.undeclaredFields` lists them. What OpenSearch does with them is `unmappedFields`:

* `Mapped`, the default: it guesses a mapping from the first value it sees;
* `Ignored`: it keeps them in the document and does not index them;
* `Rejected`: it refuses the document.

A mistake in a definition, such as a field declared twice, is an exception when the object is first used, and the JVM
reports that as an `ExceptionInInitializerError`. A unit test that reads `Books.indexBody` finds it early.

## Creating and changing

```scala
val books = client.index(Books)

books.create         // fails with IndexAlreadyExists
books.createIfAbsent // false when it was there; fails with MappingMismatch when it is there with another mapping
books.updateMapping  // adds newly declared fields to an existing index
books.dropIfExists   // one index only; a pattern such as books-* is refused

Books.indexBody.text // the JSON that creates it
```

**Create the index before anything writes to it.** By default OpenSearch creates a missing index on the first write, and
guesses the mapping from the document: ids and enums become `text`, nested documents plain objects, vectors numbers.
Queries on it find nothing, or the wrong things, without an error. There are three ways to notice:

```scala
books.mappingDifferences // IO[List[MappingDifference]]: every field that is absent or declared otherwise
books.requiringAlias     // a handle whose writes fail with IndexNotFound unless its name is an alias
```

* `createIfAbsent` reads the mapping of an index that exists, and fails if a field of the definition is there with
  another type or with a parameter that cannot be changed. A field that is merely absent is no failure: `updateMapping`
  adds it. `mappingDifferences` lists both kinds, and `isPermanent` tells them apart. The types and the simple
  parameters are compared, not the `method` of a vector or other JSON objects.
* `requiringAlias` is for names that are aliases, as below. It covers every write of a document except a single
  `delete`, which creates nothing.
* On the server, `action.auto_create_index: false` forbids it for everyone.

OpenSearch can add fields to a mapping and cannot change one. To change one, create a new index, copy the documents and
move an alias:

```scala
import opensearch4s.AliasAction

val next = books.named("books-v2")

for
  _ <- next.create
  _ <- next.saveStream(books.search.stream)
  _ <- client.updateAliases(AliasAction.Remove("books-v1", "books"), AliasAction.Add("books-v2", "books"))
yield ()
```

What is written to the old index during the copy is not in the new one. Pause the writers, or have them write to both
with [versions](documents.md#copies-of-another-store).

An alias cannot have the name of an index that exists. To start with one, create the first index under another name and
point the alias at it. Where `books` is already an index, replace it in one step:

```scala
books.named("books-v1").create >> client.updateAliases(AliasAction.Add("books-v1", "books")) // the first time

client.updateAliases(AliasAction.RemoveIndex("books"), AliasAction.Add("books-v2", "books")) // after copying it
```

`createIfAbsent` on the alias finds the index behind it. Where there is no alias yet it creates an index called
`books`, also with `requiringAlias`, so call it on the name with the version.

`named` gives the same definition under another name, which also serves an index per tenant or per month.
`client.indexesBehind("books")` tells what an alias points at.

## Settings

`IndexSettings` has `withShards`, `withReplicas`, `withRefreshInterval`, `withMaxResultWindow` and `withAlias`. Analysis
is JSON, under `withAnalysis`; `withSetting(name, json)` sets anything else:

```scala
IndexSettings.Default.withAnalysis(RawJson("""{"normalizer":{"lower":{"type":"custom","filter":["lowercase"]}}}"""))
```

`updateSettings` changes those that an open index lets change. Before a large import, for example:

```scala
import scala.concurrent.duration.DurationInt

books.updateSettings(IndexSettings.Default.withoutRefresh.withReplicas(0))
books.updateSettings(IndexSettings.Default.withRefreshInterval(1.second).withReplicas(1)) // afterwards
```

## Documents without an id

Log lines and events rarely have one. `KeylessIndex` lets OpenSearch choose it:

```scala
import java.time.Instant

import opensearch4s.KeylessIndex

final case class Event(at: Instant, message: String) derives JsonCodec

object Events extends KeylessIndex[Event]("events"):
  val at      = field.date(_.at)
  val message = field.text(_.message)

client.index(Events).save(Event(Instant.now, "started")).map(_.id) // the id it was given
```
