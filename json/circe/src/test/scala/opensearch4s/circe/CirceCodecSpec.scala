package opensearch4s.circe

import scala.util.Try

import io.circe.Codec
import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

import opensearch4s.json.{FieldNaming, JsonBytes, JsonCodec, JsonError}

object CirceCodecSpec:
  final case class Line(sku: String, count: Int) derives Codec.AsObject
  final case class Order(id: Long, lines: List[Line], note: Option[String]) derives Codec.AsObject

  object Order:
    given JsonCodec[Order] = CirceCodec()

  final case class Reading(count: Int, size: Double, tags: List[String]) derives Codec.AsObject

  object Reading:
    given JsonCodec[Reading] = CirceCodec()

  final case class Wrapper(order: Order, at: Int) derives JsonCodec

final class CirceCodecSpec extends AnyWordSpec, Matchers:
  import CirceCodecSpec.*

  private val order = Order(1, List(Line("a", 2)), Some("ü"))

  "A codec made of circe's" should {

    "round-trip a document, alone and inside a derived one" in {
      JsonBytes.writeString(order) shouldBe """{"id":1,"lines":[{"sku":"a","count":2}],"note":"ü"}"""
      JsonBytes.read[Order](JsonBytes.write(order)) shouldBe order
      JsonBytes.readString[Wrapper]("""{"order":{"id":1,"lines":[]},"at":3}""") shouldBe Wrapper(Order(1, Nil, None), 3)
    }

    "keep the path of a value that does not fit" in {
      intercept[JsonError](JsonBytes.readString[Wrapper]("""{"order":{"id":1,"lines":[{"sku":"a","count":"x"}]},"at":3}""")).path shouldBe
        List("order", "lines", "0", "count")
    }

    "name fields the way it is told circe does" in {
      CirceCodec[Order](FieldNaming.snakeCase).fieldName("createdAt") shouldBe "created_at"
    }

    "read documents of other programs the way docs/json.md says" in {
      def count(json: String): Option[Int]         = Try(JsonBytes.readString[Reading](s"""{"count":$json,"size":1,"tags":[]}""").count).toOption
      def size(json: String): Option[Double]       = Try(JsonBytes.readString[Reading](s"""{"count":1,"size":$json,"tags":[]}""").size).toOption
      def tags(json: String): Option[List[String]] = Try(JsonBytes.readString[Reading](s"""{"count":1,"size":1$json}""").tags).toOption

      (count("1.0"), count("1e0"), count("\"1\""), size("\"1\"")) shouldBe (Some(1), Some(1), Some(1), Some(1.0))
      count("1,\"count\":2") shouldBe Some(2)
      val lone = tags(""","tags":["\ud800"]""")
      lone.map(_.map(_.map(_.toInt).toList)) shouldBe Some(List(List(0xd800)))
      JsonBytes.writeString(Reading(1, 1, lone.get)) shouldBe """{"count":1,"size":1.0,"tags":["?"]}"""
      size("1e400") shouldBe Some(Double.PositiveInfinity)
      (tags(""","tags":null"""), tags("")) shouldBe (None, None)
    }
  }
