package opensearch4s

import scala.compiletime.testing.typeCheckErrors

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

import opensearch4s.internal.JsonOut.*
import opensearch4s.json.{JsonBytes, RawJson}
import opensearch4s.Catalogue.{Maker, Product}
import opensearch4s.internal.{Change, Encoded, UpdateWriter}

final class UpdateSpec extends AnyWordSpec, Matchers:

  private def body(update: Update[Product]): String = new String(JsonBytes.writeWith(out => out.obj(update.write(out))), "UTF-8")

  "An update" should {

    "merge plain values as a partial document" in {
      body(Update.of[Product].set(_.price, BigDecimal(5)).set(_.description, None).set(_.maker.name, "A").set(_.maker.country, Some("DE"))) shouldBe
        """{"doc":{"price":5,"descr":null,"maker":{"name":"A","country":"DE"}}}"""
    }

    "replace an object instead of merging into the old one, which takes a script" in {
      body(Update.of[Product].set(_.attributes, Map("a" -> "b"))) shouldBe
        """{"script":{"lang":"painless","source":"ctx._source['attributes'] = params.v0;","params":{"v0":{"a":"b"}}}}"""
    }

    "count, append, remove and unset in one script" in {
      val change = Update.of[Product].append(_.tags, "new").remove(_.tags, "old").unset(_.maker.country)
      body(change) shouldBe
        """{"script":{"lang":"painless","source":"if (ctx._source['tags'] == null) { ctx._source['tags'] = new ArrayList(); } else if (!(ctx._source['tags'] instanceof List)) { ctx._source['tags'] = [ctx._source['tags']]; } ctx._source['tags'].add(params.v0); """ +
        """if (ctx._source['tags'] instanceof List) { def gone = params.v1; ctx._source['tags'].removeIf(item -> item == gone); } else if (ctx._source['tags'] == params.v1) { ctx._source['tags'] = new ArrayList(); } """ +
        """if (ctx._source['maker'] != null) ctx._source['maker'].remove('country');","params":{"v0":"new","v1":"old"}}}"""
    }

    "add in the type of the field, not in the type the number of the request happens to have" in {
      body(Update.of[Product].increment(_.stockCount, 2)) should include(
        "ctx._source['stock_count'] = opensearch4sWhole(ctx._source['stock_count'], params.v0, Integer.MIN_VALUE, Integer.MAX_VALUE);"
      )
      body(Update.of[Product].increment(_.price, BigDecimal(1))) should include("ctx._source['price'] = opensearch4sDecimal(ctx._source['price'], params.v0);")
    }

    "copy a value that a later change of the same update goes into, because all documents share the parameters" in {
      body(Update.of[Product].set(_.tags, List("a")).append(_.tags, "b")) should include("ctx._source['tags'] = opensearch4sCopy(params.v0);")
      body(Update.of[Product].set(_.tags, List("a")).append(_.tags, "b")) should startWith("""{"script":{"lang":"painless","source":"def opensearch4sCopy(""")
      body(Update.of[Product].append(_.tags, "b").set(_.tags, List("a"))) should not include "opensearch4sCopy"
    }

    "replace an object whose JSON starts with a blank" in {
      val changes = Vector(Change.Set(List("attributes"), Encoded(RawJson("\n {\"a\":1}"))))
      new String(JsonBytes.writeWith(out => out.obj(UpdateWriter.write(out, changes))), "UTF-8") should startWith("""{"script":""")
    }

    "take a plain number or value where the field holds a wider number or an Option" in {
      body(Update.of[Product].set(_.price, 12.5).set(_.description, "new").set(_.stockCount, 5)) shouldBe """{"doc":{"price":12.5,"descr":"new","stock_count":5}}"""
      body(Update.of[Product].set(_.price, 12).set(_.description, None).set(_.tags, Nil)) shouldBe """{"doc":{"price":12,"descr":null,"tags":[]}}"""
      body(Update.of[Product].set(_.attributes, Map.empty)) should include(""""params":{"v0":{}}""")
      body(Update.of[Product].increment(_.price, 1)) should include(""""params":{"v0":1}""")
    }

    "check the value and the field when it compiles" in {
      typeCheckErrors("Update.of[Product].set(_.price, \"5\")").map(_.message).mkString should include("a field that holds BigDecimal does not take String")
      typeCheckErrors("Update.of[Product].increment(_.title, 1)").map(_.message).mkString should include("String is not a number, so it cannot be incremented")
      "Update.of[Product].increment(_.title, \"x\")" shouldNot compile
      "Update.of[Product].unset(_.title)" shouldNot compile
      "Update.of[Product].set(_.cached, None)" shouldNot compile
      noException should be thrownBy Update.of[Maker].set(_.country, None)
    }
  }
