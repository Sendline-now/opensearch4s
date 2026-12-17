package opensearch4s

import java.time.{Instant, LocalDate}

import scala.compiletime.testing.typeCheckErrors

import org.scalatest.Assertion
import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

import opensearch4s.json.RawJson
import opensearch4s.fields.{Bounds, Distance}
import opensearch4s.Catalogue.{Makers, Product, Products, Reviews, Status}

final class QuerySpec extends AnyWordSpec, Matchers:

  private def check(query: Query[Product])(json: String): Assertion = query.json.text shouldBe json

  "A query" should {

    "carry the value in its stored form" in {
      check(Products.status === Status.Published)("""{"term":{"status":{"value":"Published"}}}""")
      check(Products.sku === Sku("a-1"))("""{"term":{"sku":{"value":"a-1"}}}""")
      check(Products.price.lte(BigDecimal("99.90")))("""{"range":{"price":{"lte":99.90}}}""")
      check(Products.tags.in("a", "b"))("""{"terms":{"tags":["a","b"]}}""")
      check(Products.releasedAt.gte(Instant.EPOCH))("""{"range":{"released_at":{"gte":"1970-01-01T00:00:00.000Z"}}}""")
      check(Products.stockCount.range(Bounds(gt = Some(1), lt = Some(9))))("""{"range":{"stock_count":{"gt":1,"lt":9}}}""")
    }

    "explain why a text field cannot be compared or sorted by" in {
      typeCheckErrors("Products.title === \"shoe\"").map(_.message).mkString should include("a text field is searched, not compared")
      typeCheckErrors("Products.title.desc").map(_.message).mkString should include("a text field has no order")
    }

    "search text with the options asked for" in {
      check(Products.title.matches("red shoe"))("""{"match":{"title":{"query":"red shoe"}}}""")
      check(Products.title.matches("red shoe", _.requireAllTerms.withFuzziness(Fuzziness.Auto)))(
        """{"match":{"title":{"query":"red shoe","operator":"and","fuzziness":"AUTO"}}}"""
      )
      check(Products.title.matchesPhrase("red shoe", slop = 2))("""{"match_phrase":{"title":{"query":"red shoe","slop":2}}}""")
      check(Query.multiMatch(Products.title.boosted(3), Products.description)("shoe"))(
        """{"multi_match":{"query":"shoe","fields":["title^3.0","descr"],"type":"best_fields"}}"""
      )
    }

    "escape what the caller typed inside contains, and leave a wildcard pattern alone" in {
      check(Products.titleRaw.contains("50*"))("""{"wildcard":{"title.raw":{"value":"*50\\**"}}}""")
      check(Products.titleRaw.wildcard("sh?e*", caseInsensitive = true))("""{"wildcard":{"title.raw":{"value":"sh?e*","case_insensitive":true}}}""")
    }

    "combine into one bool rather than a tower of them" in {
      val inStock = Products.inStock.isTrue
      val cheap   = Products.price.lt(BigDecimal(10))
      val draft   = Products.status === Status.Draft

      check(inStock && cheap && !draft)(
        """{"bool":{"must":[{"term":{"in_stock":{"value":true}}},{"range":{"price":{"lt":10}}}],"must_not":[{"term":{"status":{"value":"Draft"}}}]}}"""
      )
      check(inStock || cheap || draft)(
        """{"bool":{"should":[{"term":{"in_stock":{"value":true}}},{"range":{"price":{"lt":10}}},{"term":{"status":{"value":"Draft"}}}],"minimum_should_match":1}}"""
      )
      check(inStock && (cheap || draft))(
        """{"bool":{"must":[{"term":{"in_stock":{"value":true}}},{"bool":{"should":[{"range":{"price":{"lt":10}}},{"term":{"status":{"value":"Draft"}}}],"minimum_should_match":1}}]}}"""
      )
      !(!inStock) shouldBe inStock
    }

    "treat an empty list of values as nothing, and no conditions as everything" in {
      Products.tags.in(Nil) shouldBe Query.none
      (Products.tags.in(Nil) && Products.inStock.isTrue) shouldBe Query.none
      (Products.tags.in(Nil) || Products.inStock.isTrue) shouldBe Products.inStock.isTrue
      Products.tags.notIn(Nil) shouldBe Query.all
      Query.allOf(Nil) shouldBe Query.all
      Query.anyOf(Nil) shouldBe Query.none
    }

    "reach nested documents through their own query, and objects by path" in {
      check(Products.reviews.exists(Reviews.stars.gte(4) && Reviews.text.matches("great")))(
        """{"nested":{"path":"reviews","query":{"bool":{"must":[{"range":{"reviews.stars":{"gte":4}}},{"match":{"reviews.text":{"query":"great"}}}]}},"score_mode":"avg"}}"""
      )
      check((Products.maker / Makers.founded).lt(LocalDate.of(2000, 1, 1)))("""{"range":{"maker.founded":{"lt":"2000-01-01"}}}""")
      check(Products.maker.where(Makers.name === "ACME"))("""{"term":{"maker.name":{"value":"ACME"}}}""")
    }

    "take a boost and a name wherever OpenSearch expects them" in {
      check(Products.tags.in("a").boosted(2).named("tagged"))("""{"terms":{"tags":["a"],"boost":2.0,"_name":"tagged"}}""")
      check(Products.title.matches("x").named("title").boosted(1.5))("""{"match":{"title":{"query":"x","boost":1.5,"_name":"title"}}}""")
      check(Query.raw[Product](RawJson("""{"match_all":{}}""")).named("raw"))("""{"bool":{"must":[{"match_all":{}}],"_name":"raw"}}""")
    }

    "look around a point and near a vector" in {
      check(Products.location.within(Distance.kilometers(1.5), GeoPoint(52.5, 13.4)))(
        """{"geo_distance":{"distance":"1500m","location":{"lat":52.5,"lon":13.4}}}"""
      )
      check(Products.embedding.nearest(Array(1f, 0f, 0.5f), k = 5, Products.inStock.isTrue))(
        """{"knn":{"embedding":{"vector":[1.0,0.0,0.5],"k":5,"filter":{"term":{"in_stock":{"value":true}}}}}}"""
      )
      an[IllegalArgumentException] should be thrownBy Products.embedding.nearest(Array(1f), k = 5)
    }

    "reach the attributes of a field that is declared raw, by name and type" in {
      check(Products.attributes.keyword("color") === "red")("""{"term":{"attributes.color":{"value":"red"}}}""")
      check(Products.attributes.number[Int]("size").gte(4))("""{"range":{"attributes.size":{"gte":4}}}""")
      check(Products.attributes.text("note").matches("x"))("""{"match":{"attributes.note":{"query":"x"}}}""")
      "Products.attributes.number[String](\"size\")" shouldNot compile
    }

    "score by functions" in {
      check(Products.title.matches("x").scoredBy(ScoreFunction.recent(Products.releasedAt, scale = "30d"), ScoreFunction.weight(Products.inStock.isTrue, 2)))(
        """{"function_score":{"query":{"match":{"title":{"query":"x"}}},"functions":[""" +
          """{"gauss":{"released_at":{"origin":"now","scale":"30d","decay":0.5}}},{"filter":{"term":{"in_stock":{"value":true}}},"weight":2.0}],""" +
          """"score_mode":"multiply","boost_mode":"multiply"}}"""
      )
      "ScoreFunction.near(Products.stockCount, 5, scale = 10)" should compile
      "ScoreFunction.near(Products.price, BigDecimal(5), scale = 10)" shouldNot compile
    }
  }
