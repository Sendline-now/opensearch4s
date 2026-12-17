package opensearch4s

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

import opensearch4s.json.JsonCodec
import opensearch4s.Catalogue.{Maker, Product, Products}

object IndexSpec:

  final case class Message(name: String, text: String, date: java.time.Instant, field: Int, maker: Maker) derives JsonCodec

  object Messages extends KeylessIndex[Message]("messages"):
    val name  = field.keyword(_.name)
    val text  = field.text(_.text)
    val date  = field.date(_.date)
    val maker = field.keyword(_.maker.name)

final class IndexSpec extends AnyWordSpec, Matchers:
  import IndexSpec.*

  "An index definition" should {

    "render the body that creates it, with the stored names of the fields" in {
      Products.indexBody.text shouldBe
        """{"settings":{"knn":true,"number_of_shards":1,"number_of_replicas":0},"mappings":{"dynamic":"strict","properties":{""" +
        """"id":{"type":"keyword"},"sku":{"type":"keyword","ignore_above":64},""" +
        """"title":{"type":"text","analyzer":"english","fields":{"raw":{"type":"keyword"}}},"descr":{"type":"text"},"status":{"type":"keyword"},""" +
        """"price":{"type":"scaled_float","scaling_factor":100.0},"stock_count":{"type":"integer"},"in_stock":{"type":"boolean"},"tags":{"type":"keyword"},""" +
        """"maker":{"properties":{"name":{"type":"keyword"},"country":{"type":"keyword"},"founded":{"type":"date","format":"strict_date||epoch_millis"}}},""" +
        """"reviews":{"type":"nested","properties":{"author":{"type":"keyword"},"stars":{"type":"integer"},"text":{"type":"text"}}},""" +
        """"location":{"type":"geo_point"},""" +
        """"embedding":{"type":"knn_vector","dimension":3,"method":{"name":"hnsw","engine":"lucene","space_type":"l2"}},""" +
        """"released_at":{"type":"date","format":"strict_date_optional_time_nanos||strict_date_optional_time||epoch_millis"},""" +
        """"attributes":{"type":"object","dynamic":true}}}}"""
    }

    "let a field be called name, text or date, and reach into an object" in {
      Messages.indexMapping.text should include(""""maker.name":{"type":"keyword"}""")
      Messages.maker.path shouldBe "maker.name"
    }

    "tell which fields of the document it does not declare" in {
      Products.undeclaredFields shouldBe Nil
      Messages.undeclaredFields shouldBe List("field")
    }

    "refuse the same path twice" in {
      object Twice extends KeylessIndex[Maker]("twice"):
        val one = field.keyword(_.name)
        val two = field.keyword(_.name)

      val error = intercept[ExceptionInInitializerError | IllegalArgumentException](Twice.two)
      Option(error.getCause).getOrElse(error).getMessage should include("'name' is declared twice")
    }

    "refuse an object as a keyword" in {
      object Wrong extends KeylessIndex[Message]("wrong"):
        val maker = field.keyword(_.maker)

      val error = intercept[ExceptionInInitializerError | IllegalArgumentException](Wrong.maker)
      Option(error.getCause).getOrElse(error).getMessage should include("is stored as an object")
    }
  }

  "The compiler" should {

    "refuse a field that is not there, is not stored, or is of another type" in {
      "object Bad extends KeylessIndex[Maker](\"x\") { val a = field.keyword(_.nam) }" shouldNot compile
      "object Bad extends KeylessIndex[Product](\"x\") { val a = field.keyword(_.cached) }" shouldNot compile
      "object Bad extends KeylessIndex[Product](\"x\") { val a = field.number(_.title) }" shouldNot compile
      "object Bad extends KeylessIndex[Product](\"x\") { val a = field.number(_.price) }" shouldNot compile
      "object Bad extends KeylessIndex[Product](\"x\") { val a = field.nested(_.maker, Catalogue.Reviews) }" shouldNot compile

      object Good extends KeylessIndex[Product]("x"):
        val sku = field.keyword(_.sku)

      Good.sku.path shouldBe "sku"
    }

    "refuse queries OpenSearch answers with silence or an error" in {
      "Products.title.equalTo(\"shoe\")" shouldNot typeCheck
      "Products.title.asc" shouldNot typeCheck
      "Products.title.terms" shouldNot typeCheck
      "Products.price.matches(\"10\")" shouldNot typeCheck
      "Products.reviews / Catalogue.Reviews.stars" shouldNot typeCheck
      "Products.stockCount.equalTo(\"10\")" shouldNot typeCheck
      "Products.sku.equalTo(\"a-1\")" shouldNot typeCheck
      "Products.inStock.isTrue && Catalogue.Reviews.stars.gte(4)" shouldNot typeCheck
      "Products.inStock.isTrue && Products.reviews.exists(Catalogue.Reviews.stars.gte(4))" should compile
    }

    "refuse an aggregation of the outer document inside a nested one" in {
      "Products.reviews.aggregate((s = Catalogue.Reviews.stars.avg))" should compile
      "Products.reviews.aggregate((s = Products.stockCount.avg))" shouldNot typeCheck
      "Products.reviews.aggregate((s = Catalogue.Reviews.stars.avg)).aggregate((p = Products.stockCount.avg))" shouldNot typeCheck
    }
  }
