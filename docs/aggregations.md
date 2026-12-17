# Aggregations

[← back to the README](../README.md) · [all guides](README.md)

Pass a named tuple of aggregations. The answer is a named tuple with the same names:

```scala
import opensearch4s.aggregations.{Agg, BucketOrder, DateInterval}

val books = client.index(Books)

books
  .search(Books.inPrint.isTrue)
  .aggregate(
    (
      cheapest = Books.price.min,
      authors = (Books.author / Authors.name).terms(size = 5).aggregate((pages = Books.pages.avg)),
    )
  )
  .aggregations
  .map { found =>
    val cheapest: Option[Double]                 = found.cheapest
    val averages: List[(String, Option[Double])] = found.authors.buckets.map(author => (author.key, author.aggs.pages))
    (cheapest, averages)
  }
```

`aggregations` asks for no documents. To get both, call `run` and read `result.documents` and `result.aggs`.

## Metrics

| Aggregation | On | Result |
| --- | --- | --- |
| `min`, `max`, `avg` | numbers | `Option[Double]`, `None` when nothing matched |
| `min`, `max` | dates | `Option` of the field's own type |
| `sum` | numbers | `Double` |
| `stats` | numbers | `Stats` |
| `percentiles(50, 99)` | numbers | `Percentiles`; `found.latency(99)` |
| `cardinality`, `valueCount` | everything but text | `Long`; `cardinality` is approximate |

OpenSearch computes metrics in double precision, also for a `BigDecimal` field, and dates to the millisecond.

## Buckets

Buckets have a `key`, a `count`, and `aggs`. The key has the field's own type, except that a numeric `histogram` has
`Double` keys and `ranges` the names you gave.

```scala
import opensearch4s.fields.Bounds

Books.tags.terms                                                  // the ten most frequent
Books.tags.terms(size = 50, order = BucketOrder.KeyAscending)
Books.tags.terms(order = BucketOrder.By("oldest", descending = false)).aggregate((oldest = Books.published.min))

Books.pages.histogram(interval = 100)
Books.published.histogram(DateInterval.Month, ZoneId.of("Europe/Berlin")) // months that begin at midnight in Berlin

Books.price.ranges("cheap" -> Bounds.below(BigDecimal(10)), "rest" -> Bounds.from(BigDecimal(10)))
```

`otherCount` is the number of documents in buckets that were left out. Counts of `terms` are approximate when an index
has several shards; a larger `size` makes them better. Histograms include empty buckets; `minDocCount = 1` leaves them
out.

## Nested documents, parts and the whole

```scala
books.search(Books.tags === "sf").aggregate(
  (
    reviews = Books.reviews.aggregate((stars = Reviews.stars.avg, users = Reviews.user.terms)),
    long = Agg.filter(Books.pages.gt(500)).aggregate((price = Books.price.avg)),
    everything = Agg.global[Book].aggregate((count = Books.id.valueCount)), // ignores the query
    latest = Agg.topHits(Books, size = 1, sort = List(Books.published.desc)),
  )
)
```

`reviews.count` counts reviews, not books.

## Anything else

`Agg.raw` takes the JSON of an aggregation and gives back the JSON of its result:

```scala
import opensearch4s.json.RawJson

Agg.raw[Book](RawJson("""{"significant_terms":{"field":"tags"}}"""))
```
