package opensearch4s.it

import java.time.{Instant, LocalDate, ZoneId}

import opensearch4s.Query
import opensearch4s.json.RawJson
import opensearch4s.fields.Bounds
import opensearch4s.it.Shelf.{display, mouse}
import opensearch4s.aggregations.{Agg, BucketOrder, DateInterval, Stats}
import opensearch4s.Catalogue.{Makers, Product, Products, Reviews, Status}

final class AggregationItSpec extends OpenSearchItSpec:
  private lazy val (index, dropping) =
    val shared = client.index(Products).named(freshName())
    (shared.create >> shared.saveAll(Shelf.all) >> shared.refresh).unsafeRunSync()
    (shared, shared.drop)

  override def afterAll(): Unit =
    dropping.unsafeRunSync()
    super.afterAll()

  "Aggregations" should {

    "measure numbers and dates" in {
      index.search
        .aggregate(
          (
            cheapest = Products.price.min,
            dearest = Products.price.max,
            average = Products.price.avg,
            pieces = Products.stockCount.sum,
            stock = Products.stockCount.stats,
            median = Products.stockCount.percentiles(50, 99.9),
            tags = Products.tags.cardinality,
            tagged = Products.tags.valueCount,
            oldest = Products.releasedAt.min,
            founded = (Products.maker / Makers.founded).max,
          )
        )
        .aggregations
        .asserting { found =>
          found.cheapest.get shouldBe 39.99 +- 0.001
          found.dearest shouldBe Some(999.0)
          found.average.get shouldBe 312.0975 +- 0.001
          found.pieces shouldBe 18.0
          found.stock shouldBe Stats(4, Some(0), Some(12), Some(4.5), 18)
          found.median(50).get shouldBe 3.0 +- 2.0
          found.median(99.9) shouldBe defined
          (found.tags, found.tagged) shouldBe (4L, 5L)
          found.oldest shouldBe Some(display.releasedAt)
          found.founded shouldBe Some(LocalDate.of(2005, 3, 2))
        }
    }

    "measure nothing where nothing matches" in {
      index
        .search(Query.none)
        .aggregate((cheapest = Products.price.min, sum = Products.price.sum, oldest = Products.releasedAt.min, stats = Products.price.stats))
        .aggregations
        .asserting { found =>
          (found.cheapest, found.sum, found.oldest) shouldBe (None, 0.0, None)
          found.stats shouldBe Stats(0, None, None, None, 0)
        }
    }

    "group by values of the field's own type, with aggregations inside" in {
      index.search
        .aggregate(
          (
            statuses = Products.status.terms(order = BucketOrder.KeyAscending),
            makers = (Products.maker / Makers.name)
              .terms(order = BucketOrder.By("dearest"))
              .aggregate((dearest = Products.price.max, inStock = Products.inStock.terms, best = Agg.topHits(Products, size = 1, sort = List(Products.price.asc)))),
            tags = Products.tags.terms(size = 1),
            counts = Products.stockCount.terms(order = BucketOrder.KeyDescending),
          )
        )
        .aggregations
        .asserting { found =>
          found.statuses.counts shouldBe List(Status.Draft -> 1L, Status.Published -> 3L)
          found.makers.keys shouldBe List("Bolt", "ACME")
          found.makers.get("Bolt").get.aggs.dearest shouldBe Some(999.0)
          found.makers.get("ACME").get.aggs.inStock.counts.toSet shouldBe Set(true -> 1L, false -> 1L)
          found.makers.get("Bolt").get.aggs.best.map(_.document) shouldBe List(mouse)
          (found.tags.counts, found.tags.otherCount) shouldBe (List("keyboard" -> 2L), 3L)
          found.counts.keys shouldBe List(12, 5, 1, 0)
        }
    }

    "cut dates by the calendar of a time zone" in {
      val published = index.search(Products.status === Status.Published)
      val berlin    = ZoneId.of("Europe/Berlin")

      for
        utc   <- published.aggregate((months = Products.releasedAt.histogram(DateInterval.Month))).aggregations
        local <- published.aggregate((months = Products.releasedAt.histogram(DateInterval.Month, berlin, minDocCount = 1))).aggregations
        years <- published.aggregate((years = (Products.maker / Makers.founded).histogram(DateInterval.Year, minDocCount = 1))).aggregations
      yield
        utc.months.counts shouldBe List(
          Instant.parse("2024-11-01T00:00:00Z") -> 1L,
          Instant.parse("2024-12-01T00:00:00Z") -> 0L,
          Instant.parse("2025-01-01T00:00:00Z") -> 1L,
          Instant.parse("2025-02-01T00:00:00Z") -> 1L,
        )
        local.months.keys.head shouldBe Instant.parse("2024-11-30T23:00:00Z")
        years.years.counts shouldBe List(LocalDate.of(1990, 1, 1) -> 2L, LocalDate.of(2005, 1, 1) -> 1L)
    }

    "cut numbers and dates into ranges" in {
      index.search
        .aggregate(
          (
            prices = Products.price
              .ranges("cheap" -> Bounds.below(BigDecimal(50)), "middle" -> Bounds.between(BigDecimal(50), BigDecimal(500)), "dear" -> Bounds.from(BigDecimal(500))),
            stock = Products.stockCount.histogram(interval = 5),
            ages = Products.releasedAt.ranges("new" -> Bounds.from(Instant.parse("2025-01-01T00:00:00Z"))),
          )
        )
        .aggregations
        .asserting { found =>
          found.prices.counts shouldBe List("cheap" -> 1L, "middle" -> 2L, "dear" -> 1L)
          found.stock.counts shouldBe List(0.0 -> 2L, 5.0 -> 1L, 10.0 -> 1L)
          found.ages.counts shouldBe List("new" -> 2L)
        }
    }

    "look inside nested documents, at a part and at the whole" in {
      index
        .search(Products.tags === "quiet")
        .aggregate(
          (
            reviews = Products.reviews.aggregate((stars = Reviews.stars.avg, authors = Reviews.author.terms)),
            cheap = Agg.filter(Products.price.lt(BigDecimal(50))),
            everything = Agg.global[Product].aggregate((count = Products.id.valueCount)),
            raw = Agg.raw[Product](RawJson("""{"missing":{"field":"maker.country"}}""")),
          )
        )
        .run
        .asserting { result =>
          result.documents.map(_.id) shouldBe List(Shelf.id(1))
          result.aggs.reviews.count shouldBe 2
          result.aggs.reviews.aggs.stars shouldBe Some(3.5)
          result.aggs.reviews.aggs.authors.keys.toSet shouldBe Set("ann", "bob")
          result.aggs.cheap.count shouldBe 0
          result.aggs.everything.aggs.count shouldBe 4
          result.aggs.raw.text shouldBe """{"doc_count":0}"""
        }
    }
  }
