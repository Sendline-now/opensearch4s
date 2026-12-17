# Queries

[← back to the README](../README.md) · [all guides](README.md)

A query starts from a field, and a field offers what its mapping supports:

```scala
Books.title.matches("sand planet")
Books.tags === "classic"
Books.pages.gte(300)
Books.reviews.exists(Reviews.stars === 5 && Reviews.user === "ann")
```

The examples use the [`Books` index](indexes.md). `query.json` shows what any of them sends.

## Every field

`Books.notes.isPresent` and `Books.notes.isMissing`. An empty list counts as missing.

## Keywords

```scala
Books.tags === "classic"              // also =!=, and equalTo
Books.tags.in("classic", "sf")        // at least one; also notIn
Books.titleRaw.startsWith("Dun")
Books.titleRaw.contains("une", caseInsensitive = true)
Books.titleRaw.wildcard("D?ne*")
Books.titleRaw.regexp("Dune( [IVX]+)?")
```

`contains` escapes `*` and `?` in its argument, so text typed by a user is safe there and is not in `wildcard`. Queries
that begin with a wildcard read every term of the index.

`in(List())` matches nothing, and sends nothing a server could read otherwise.

## Numbers, dates, booleans, addresses

```scala
import opensearch4s.fields.Bounds

Books.price.lt(BigDecimal(20))
Books.pages.between(100, 300)                                // both ends included
Books.pages.range(Bounds(gt = Some(100), lte = Some(300)))
Books.published.gte(LocalDate.of(2020, 1, 1))
Books.inPrint.isTrue
```

A moment is compared as it is: `lte` ten o'clock does not take in the rest of that minute, as it would if the JSON of
the date were sent.

## Text

```scala
import opensearch4s.{Fuzziness, MultiMatchType, Query}

Books.title.matches("dune messiah")                          // any of the words
Books.title.matches("dune messiah", _.requireAllTerms)
Books.title.matches("dnue", _.withFuzziness(Fuzziness.Auto)) // misspelled
Books.title.matchesPhrase("children of dune", slop = 1)
Books.title.matchesPhrasePrefix("children of du")            // the last word may be unfinished
Query.multiMatch(Books.title.boosted(3), Books.notes)("dune")
Query.multiMatch(Books.title, Books.notes)("dune", MultiMatchType.CrossFields)
Query.simpleQueryString(Books.title)("dune -messiah")        // syntax for users; never fails to parse
```

A `text` field has no `===`: OpenSearch compares the whole value with single analysed words and finds nothing. Declare
a `field.variant(title, "raw").keyword` and compare with that.

**Search as you type** needs a field whose words are indexed as they are typed. A language analyser such as `english`
indexes "running" as "run", so "runni" finds nothing. Add a variant for it, and ask that one:

```scala
import opensearch4s.Index

object Typed extends Index[Book, String]("books", _.id):
  val title      = field.text(_.title, _.analyzer("english"))
  val titleTyped = field.variant(title, "typed").text(_.analyzer("standard"))

Typed.titleTyped.matchesPhrasePrefix("children of du")
```

## Combining

```scala
(Books.tags === "sf" || Books.tags === "fantasy") && !Books.inPrint.isFalse

val conditions = List(Books.inPrint.isTrue, Books.pages.lt(500))
Query.allOf(conditions)                // no conditions: everything
Query.anyOf(conditions)                // no conditions: nothing

Books.title.matches("dune").filteredBy(Books.inPrint.isTrue)
Query.bool(should = conditions, minimumShouldMatch = Some(1))
```

`&&` and `||` chains become one `bool`, not a tower of them. Conditions under `&&` add to the score; those given to
`filteredBy`, or to the search's own `filter`, do not, and OpenSearch can cache them.

## Objects and nested documents

```scala
(Books.author / Authors.country) === "US"
Books.author.where(Authors.country === "US" && Authors.name.startsWith("F"))

Books.reviews.exists(Reviews.stars.gte(4) && Reviews.text.matches("sand")) // one review that meets both
Books.reviews.isMissing
```

## Places and vectors

```scala
import opensearch4s.fields.Distance

Books.shelf.within(Distance.kilometers(5), of = GeoPoint(52.52, 13.40))
Books.shelf.withinBox(topLeft = GeoPoint(53, 13), bottomRight = GeoPoint(52, 14))
Books.embedding.nearest(Array(0.1f, 0.9f, 0f), k = 10)
Books.embedding.nearest(Array(0.1f, 0.9f, 0f), k = 10, filter = Books.inPrint.isTrue)
```

The filter of `nearest` applies while the neighbours are looked for, so there are still `k` of them. A filter outside
it would apply afterwards and leave fewer. A vector of the wrong length is refused before it is sent.

An index with a vector field is created with `index.knn`. The method is HNSW on Lucene with L2 distance;
`field.vector(_.embedding, 3, _.withEngine(VectorEngine.Faiss).withSpace(VectorSpace.InnerProduct))` changes it.

## Scoring

```scala
import opensearch4s.{FieldModifier, ScoreFunction}

Books.title.matches("dune").boosted(2)
Books.tags.in("sf").constantScore
Query.disMax(List(Books.title.matches("dune"), Books.notes.matches("dune")), tieBreaker = 0.3)

Books.title
  .matches("dune")
  .scoredBy(
    ScoreFunction.weight(Books.inPrint.isTrue, 2),
    ScoreFunction.fieldValue(Books.pages, modifier = FieldModifier.Log1p),
    ScoreFunction.recent(Books.published, scale = "365d"),
  )
```

`near` and `close` score by the distance from a number and from a place. The functions multiply each other and the
query's own score.

## The rest

```scala
import opensearch4s.Script
import opensearch4s.json.RawJson

Query.all[Book]
Query.ids[Book](List("1", "2"))
Query.script[Book](Script("doc['pages'].value > params.least").param("least", 100))
Query.raw[Book](RawJson("""{"more_like_this":{"fields":["title"],"like":"dune"}}"""))
Books.tags.in("sf").named("genre") // hit.matchedQueries says which named queries matched
```
