package opensearch4s.it

import java.time.{Instant, LocalDate}

import org.scalatest.compatible.Assertion

import cats.effect.IO

import opensearch4s.json.RawJson
import opensearch4s.fields.{Bounds, Distance}
import opensearch4s.Catalogue.{Makers, Product, Products, Reviews, Status}
import opensearch4s.{Fuzziness, GeoPoint, MultiMatchType, Query, ScoreFunction, Script, Sku}

final class QueryItSpec extends OpenSearchItSpec:
  private lazy val (index, dropping) =
    val shared = client.index(Products).named(freshName())
    (shared.create >> shared.saveAll(Shelf.all) >> shared.refresh).unsafeRunSync()
    (shared, shared.drop)

  override def afterAll(): Unit =
    dropping.unsafeRunSync()
    super.afterAll()

  private def finds(queries: (Query[Product], Set[Int])*): IO[Assertion] =
    IO.parTraverse(queries.toList)((query, _) => index.search(query).documents.map(_.map(_.id.getLeastSignificantBits.toInt).toSet))
      .asserting(found => queries.map(_._1.json.text).zip(found) shouldBe queries.map((query, expected) => (query.json.text, expected)))

  "A query on the server" should {

    "compare keywords, whatever Scala type they hold" in {
      finds(
        (Products.status === Status.Draft)                    -> Set(4),
        (Products.status =!= Status.Draft)                    -> Set(1, 2, 3),
        Products.sku.in(Sku("KB-1"), Sku("DS-1"))             -> Set(1, 4),
        Products.tags.notIn("keyboard", "mouse")              -> Set(4),
        Products.id.in(Nil)                                   -> Set.empty,
        Products.sku.startsWith("kb", caseInsensitive = true) -> Set(1, 2),
        Products.sku.contains("*")                            -> Set(3),
        Products.sku.wildcard("*-1")                          -> Set(1, 4),
        Products.sku.regexp("KB-[0-9]")                       -> Set(1, 2),
        (Products.titleRaw === "Wireless mouse")              -> Set(3),
      )
    }

    "compare numbers, dates and booleans" in {
      finds(
        Products.price.gt(BigDecimal("79.50"))                           -> Set(1, 4),
        Products.price.between(BigDecimal("39.99"), BigDecimal("79.50")) -> Set(2, 3),
        Products.stockCount.range(Bounds(gt = Some(0), lt = Some(5)))    -> Set(4),
        (Products.price === BigDecimal("129.9"))                         -> Set(1),
        Products.releasedAt.gte(Instant.parse("2025-01-15T10:00:00Z"))   -> Set(1, 2),
        Products.releasedAt.lt(Instant.parse("2024-11-30T23:30:00Z"))    -> Set(4),
        (Products.maker / Makers.founded).lte(LocalDate.of(1990, 5, 1))  -> Set(1, 2),
        Products.inStock.isFalse                                         -> Set(2),
      )
    }

    "match text the way it was analysed" in {
      finds(
        Products.title.matches("keyboards")                                                         -> Set(1, 2),
        Products.title.matches("loud display")                                                      -> Set(2, 4),
        Products.title.matches("loud keyboard", _.requireAllTerms)                                  -> Set(2),
        Products.title.matches("wirless", _.withFuzziness(Fuzziness.Auto))                          -> Set(3),
        Products.title.matchesPhrase("mechanical keyboard")                                         -> Set(1, 2),
        Products.title.matchesPhrasePrefix("wireless mou")                                          -> Set(3),
        Query.multiMatch(Products.title.boosted(2), Products.description)("clicky")                 -> Set(2),
        Query.multiMatch(Products.title, Products.sku)("KB-1", MultiMatchType.MostFields)           -> Set(1),
        Query.simpleQueryString(Products.title)("mechanical -quiet", _.requireAllTerms)             -> Set(2),
        Query.disMax(List(Products.title.matches("mouse"), Products.description.matches("clicky"))) -> Set(2, 3),
      )
    }

    "combine, negate and look for what is missing" in {
      val keyboard = Products.tags === "keyboard"

      finds(
        (keyboard && Products.inStock.isTrue)                                                      -> Set(1),
        (keyboard || Products.status === Status.Draft)                                             -> Set(1, 2, 4),
        !(keyboard || Products.status === Status.Draft)                                            -> Set(3),
        (!keyboard && !(Products.status === Status.Draft))                                         -> Set(3),
        Products.description.isPresent                                                             -> Set(2),
        Products.location.isMissing                                                                -> Set(4),
        Products.tags.isMissing                                                                    -> Set(4),
        Products.title.matches("mechanical").filteredBy(Products.inStock.isFalse)                  -> Set(2),
        Query.ids(List(Shelf.id(3).toString))                                                      -> Set(3),
        Query.bool(should = List(keyboard, Products.inStock.isTrue), minimumShouldMatch = Some(2)) -> Set(1),
        Query.all                                                                                  -> Set(1, 2, 3, 4),
        Query.none                                                                                 -> Set.empty,
      )
    }

    "match all conditions on one and the same nested document" in {
      finds(
        Products.reviews.exists(Reviews.author === "ann" && Reviews.stars.gte(4))                            -> Set(1),
        Products.reviews.exists(Reviews.author === "bob" && Reviews.stars.gte(4))                            -> Set.empty,
        (Products.reviews.exists(Reviews.author === "bob") && Products.reviews.exists(Reviews.stars.gte(4))) -> Set(1),
        Products.reviews.exists(Reviews.text.matches("loud"))                                                -> Set(1),
        Products.reviews.isPresent                                                                           -> Set(1, 2),
        Products.reviews.isMissing                                                                           -> Set(3, 4),
        Products.maker.where(Makers.name === "Bolt" && Makers.country.isMissing)                             -> Set(3, 4),
      )
    }

    "look around a point and near a vector" in {
      finds(
        Products.location.within(Distance.kilometers(50), Shelf.Berlin)                           -> Set(1, 2),
        Products.location.withinBox(topLeft = GeoPoint(53, 13.2), bottomRight = GeoPoint(52, 14)) -> Set(1),
        Products.embedding.nearest(Array(1f, 0f, 0f), k = 2)                                      -> Set(1, 2),
        Products.embedding.nearest(Array(1f, 0f, 0f), k = 1, Products.inStock.isFalse)            -> Set(2),
      )
    }

    "carry boosts and names, scripts and raw JSON" in {
      finds(
        Products.tags.in("mouse").boosted(2).named("mice")                                      -> Set(3),
        Products.title.matches("mouse").constantScore.named("constant")                         -> Set(3),
        (Products.stockCount.gt(1).named("a") || Products.price.gt(BigDecimal(500)).named("b")) -> Set(1, 3, 4),
        Products.reviews.exists(Reviews.stars.gte(3)).boosted(3).named("reviewed")              -> Set(1, 2),
        Products.embedding.nearest(Array(0f, 0f, 1f), k = 1).named("near")                      -> Set(4),
        Query.script(Script("doc['stock_count'].value > params.least").param("least", 4))       -> Set(1, 3),
        Query.raw(RawJson("""{"term":{"in_stock":false}}""")).named("raw")                      -> Set(2),
      )
    }

    "score by functions" in {
      val scored = Query
        .all[Product]
        .scoredBy(
          ScoreFunction.weight(Products.tags === "keyboard", 10),
          ScoreFunction.recent(Products.releasedAt, scale = "365d"),
          ScoreFunction.fieldValue(Products.stockCount, modifier = opensearch4s.FieldModifier.Log1p),
          ScoreFunction.near(Products.stockCount, 5, scale = 10),
          ScoreFunction.script(Script("1.0 + doc['stock_count'].value")),
        )

      index.search(scored).documents.asserting(_.head shouldBe Shelf.quiet)
    }

    "be refused as invalid where the server cannot take it" in {
      index.search(Query.raw(RawJson("""{"nonsense":{}}"""))).documents.attempt.asserting { failed =>
        failed.left.toOption.get shouldBe an[opensearch4s.OpenSearchError.InvalidRequest]
        failed.left.toOption.get.getMessage should include("nonsense")
      }
    }
  }
