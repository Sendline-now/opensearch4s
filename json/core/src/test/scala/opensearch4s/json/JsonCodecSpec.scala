package opensearch4s.json

import java.util.UUID
import java.time.{Instant, LocalDate}

import scala.util.Try

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers
import com.github.plokhotnyuk.jsoniter_scala.macros.JsonCodecMaker

object JsonCodecSpec:

  enum Status derives JsonCodec:
    case Draft, Published

  enum Colour(val hex: String, val unrelated: Thread) derives JsonCodec:
    case Red  extends Colour("#f00", null)
    case Blue extends Colour("#00f", null)

  final case class Maker(name: String, country: Option[String]) derives JsonCodec

  final case class Product(
      id: UUID,
      title: String,
      price: BigDecimal,
      status: Status,
      tags: List[String],
      maker: Option[Maker],
      releasedAt: Instant,
  ) derives JsonCodec

  sealed trait Event derives JsonCodec
  object Event:
    final case class Opened(at: LocalDate)           extends Event
    final case class Moved(type2: String, step: Int) extends Event
    case object Closed                               extends Event

  final case class Renamed(@stored("_from") from: String, firstName: String, @notStored cached: Option[Int], @notStored kept: Int = 7)
  object Renamed:
    given JsonCodecConfig    = JsonCodecConfig.SnakeCase
    given JsonCodec[Renamed] = JsonCodec.derived

  final case class Clashing(@stored("b") a: Int, b: Int)

  final case class Defaulted(size: Int = 10, name: String)
  final case class Lenient(size: Option[Int] = Some(5), note: Option[String] = None)

  opaque type UserId = String
  object UserId:
    def apply(value: String): UserId = value
    given JsonCodec[UserId]          = JsonCodec[String].iemap(raw => Either.cond(raw.nonEmpty, raw, "a user id is not empty"))(identity)

  final case class Tree(value: Int, children: List[Tree]) derives JsonCodec

  final case class Reading(count: Int, size: Double, tags: List[String]) derives JsonCodec

  final case class Plain(a: Int, b: String)

final class JsonCodecSpec extends AnyWordSpec, Matchers:
  import JsonCodecSpec.*

  private val id      = UUID.fromString("7c5aa3f6-7e0f-4f4e-9f2f-1d2c3b4a5968")
  private val instant = Instant.parse("2026-01-02T03:04:05.123Z")
  private val product = Product(id, "Red \"shoe\" ü", BigDecimal("10.50"), Status.Published, List("a", "b"), Some(Maker("ACME", None)), instant)

  "A derived product codec" should {

    "write the fields in order and leave out a None" in {
      JsonBytes.writeString(product) shouldBe
        """{"id":"7c5aa3f6-7e0f-4f4e-9f2f-1d2c3b4a5968","title":"Red \"shoe\" ü","price":10.50,"status":"Published","tags":["a","b"],"maker":{"name":"ACME"},"releasedAt":"2026-01-02T03:04:05.123Z"}"""
    }

    "read back what it wrote" in {
      JsonBytes.read[Product](JsonBytes.write(product)) shouldBe product
    }

    "read fields in any order, skip the unknown ones and take null for a None" in {
      JsonBytes.readString[Maker]("""{"extra":{"a":[1,2,{"b":null}]},"country":null,"name":"x","more":[]}""") shouldBe Maker("x", None)
    }

    "name the path of the value that does not fit" in {
      val error = intercept[JsonError](JsonBytes.readString[Tree]("""{"value":1,"children":[{"value":2,"children":[]},{"value":"x","children":[]}]}"""))
      error.path shouldBe List("children", "1", "value")
      error.getMessage should startWith("children.1.value: ")
    }

    "not repeat the document in an error message" in {
      val error = intercept[JsonError](JsonBytes.readString[Maker]("""{"name":12345678,"secret":"hunter2"}"""))
      error.getMessage should not include "hunter2"
    }

    "name a field that is missing" in {
      intercept[JsonError](JsonBytes.readString[Maker]("{}")).getMessage shouldBe "name: the field is missing"
    }

    "refuse a value that is not an object, and an object cut short" in {
      an[JsonError] should be thrownBy JsonBytes.readString[Maker]("[]")
      an[JsonError] should be thrownBy JsonBytes.readString[Maker]("""{"name":"x" """)
      an[JsonError] should be thrownBy JsonBytes.readString[Maker]("null")
    }

    "write None as null when asked to" in {
      given JsonCodecConfig = JsonCodecConfig.Default.withOmitNoneFields(false)
      val codec             = JsonCodec.derived[Maker]
      JsonBytes.writeString(Maker("x", None))(using codec) shouldBe """{"name":"x","country":null}"""
    }

    "rename by the config and by @stored, and keep @notStored out of the document" in {
      val value = Renamed("a", "b", Some(1), 2)
      JsonBytes.writeString(value) shouldBe """{"_from":"a","first_name":"b"}"""
      JsonBytes.readString[Renamed]("""{"_from":"a","first_name":"b","cached":5,"kept":9}""") shouldBe Renamed("a", "b", None, 7)
    }

    "tell the stored name of a field" in {
      val codec = JsonCodec[Renamed]
      codec.fieldName("from") shouldBe "_from"
      codec.fieldName("firstName") shouldBe "first_name"
      codec.fieldNames shouldBe List("_from", "first_name")
    }

    "refuse two fields stored under one name" in {
      an[IllegalArgumentException] should be thrownBy JsonCodec.derived[Clashing]
    }

    "use a default for a missing field only when asked to" in {
      val strict  = JsonCodec.derived[Defaulted]
      val lenient =
        given JsonCodecConfig = JsonCodecConfig.Default.withDecodeMissingAsDefault(true)
        JsonCodec.derived[Defaulted]

      intercept[JsonError](JsonBytes.readString("""{"name":"x"}""")(using strict)).path shouldBe List("size")
      JsonBytes.readString("""{"name":"x"}""")(using lenient) shouldBe Defaulted(10, "x")
    }

    "write a None that would be read back as the default of its field" in {
      given JsonCodecConfig    = JsonCodecConfig.Default.withDecodeMissingAsDefault(true)
      given JsonCodec[Lenient] = JsonCodec.derived
      val text                 = JsonBytes.writeString(Lenient(None, None))

      text shouldBe """{"size":null}"""
      JsonBytes.readString[Lenient](text) shouldBe Lenient(None, None)
    }

    "not derive for a field type nobody gave a codec to" in {
      "final case class Outer(inner: Plain) derives JsonCodec" shouldNot compile
    }
  }

  "A derived sum codec" should {

    "write an enum without fields as a string" in {
      JsonBytes.writeString(List(Status.Draft, Status.Published)) shouldBe """["Draft","Published"]"""
      JsonBytes.readString[Status](""""Draft"""") shouldBe Status.Draft
      JsonBytes.readString[Colour](""""Blue"""") shouldBe Colour.Blue
    }

    "write the case beside its fields when any case has some" in {
      val events = List[Event](Event.Opened(LocalDate.of(2026, 1, 2)), Event.Moved("x", 3), Event.Closed)
      val text   = """[{"type":"Opened","at":"2026-01-02"},{"type":"Moved","type2":"x","step":3},{"type":"Closed"}]"""
      JsonBytes.writeString(events) shouldBe text
      JsonBytes.readString[List[Event]](text) shouldBe events
    }

    "find the discriminator wherever it stands" in {
      JsonBytes.readString[Event]("""{"step":3,"type2":"type","type":"Moved"}""") shouldBe Event.Moved("type", 3)
    }

    "name the field of an unknown or missing case" in {
      intercept[JsonError](JsonBytes.readString[Event]("""{"type":"Gone"}""")).path shouldBe List("type")
      intercept[JsonError](JsonBytes.readString[Event]("""{"step":1}""")).getMessage shouldBe "type: the field is missing"
      intercept[JsonError](JsonBytes.readString[Event]("{}")).getMessage shouldBe "type: the field is missing"
    }

    "refuse a discriminator that one of the cases already stores" in {
      given JsonCodecConfig = JsonCodecConfig.Default.withDiscriminatorField("step")
      val codec             = JsonCodec.derived[Event]
      an[IllegalArgumentException] should be thrownBy JsonBytes.write[Event](Event.Closed)(using codec)
    }
  }

  "The built-in codecs" should {

    "read one value where a list is declared, since OpenSearch does not tell them apart" in {
      JsonBytes.readString[List[Int]]("5") shouldBe List(5)
      JsonBytes.readString[Set[String]](""""a"""") shouldBe Set("a")
    }

    "round-trip maps, vectors and long float arrays" in {
      JsonBytes.readString[Map[Long, List[Boolean]]]("""{"1":[true],"2":[]}""") shouldBe Map(1L -> List(true), 2L -> Nil)
      intercept[JsonError](JsonBytes.readString[Map[Long, Int]]("""{"x":1}""")).path shouldBe List("x")
      val floats = Array.tabulate(1000)(_ / 3f)
      JsonBytes.read[Array[Float]](JsonBytes.write(floats)) shouldBe floats
    }

    "validate through iemap, and carry the reason with its path" in {
      JsonBytes.readString[UserId](""""u1"""") shouldBe UserId("u1")
      intercept[JsonError](JsonBytes.readString[Map[String, UserId]]("""{"a":""}""")).getMessage shouldBe "a: a user id is not empty"
    }

    "keep a mapped product a product" in {
      val codec = JsonCodec[Maker].imap(_.name)(Maker(_, None))
      codec.fieldNames shouldBe List("name", "country")
      JsonBytes.writeString("x")(using codec) shouldBe """{"name":"x"}"""
    }

    "read back a text of any length it wrote" in {
      val long = "é" * 6_000_000
      JsonBytes.readString[List[String]](JsonBytes.writeString(List(long))).head == long shouldBe true
    }

    "read null and nothing as an empty collection, since OpenSearch tells neither from one" in {
      JsonBytes.readString[Tree]("""{"value":1,"children":null}""") shouldBe Tree(1, Nil)
      JsonBytes.readString[Tree]("""{"value":1}""") shouldBe Tree(1, Nil)
      JsonBytes.readString[Map[String, Int]]("null") shouldBe Map.empty
    }

    "read documents of other programs the way docs/json.md says" in {
      def count(json: String): Option[Int]         = Try(JsonBytes.readString[Reading](s"""{"count":$json,"size":1,"tags":[]}""").count).toOption
      def size(json: String): Option[Double]       = Try(JsonBytes.readString[Reading](s"""{"count":1,"size":$json,"tags":[]}""").size).toOption
      def tags(json: String): Option[List[String]] = Try(JsonBytes.readString[Reading](s"""{"count":1,"size":1$json}""").tags).toOption

      (count("1.0"), count("1e0"), count("\"1\""), size("\"1\"")) shouldBe (None, None, None, None)
      count("1,\"count\":2") shouldBe Some(2)
      tags(""","tags":["\ud800"]""") shouldBe None
      size("1e400") shouldBe None
      (tags(""","tags":null"""), tags("")) shouldBe (Some(Nil), Some(Nil))
    }

    "refuse a number too large for its type, which could not be written back" in {
      a[JsonError] should be thrownBy JsonBytes.readString[Double]("1e400")
      a[JsonError] should be thrownBy JsonBytes.readString[Float]("1e40")
    }

    "take a codec made by jsoniter-scala" in {
      given JsonCodec[Plain] = JsonCodec.fromJsoniter(JsonCodecMaker.make[Plain])
      JsonBytes.writeString(List(Plain(1, "x"))) shouldBe """[{"a":1,"b":"x"}]"""
      JsonBytes.readString[Plain]("""{"a":1,"b":"x"}""") shouldBe Plain(1, "x")
    }

    "keep every digit of a decimal, and calculate with it afterwards" in {
      val long = "1234567890123456789012345678901234567890.123456789012345678901234567890"
      val read = JsonBytes.readString[BigDecimal](long)
      read shouldBe BigDecimal(new java.math.BigDecimal(long))
      JsonBytes.writeString(read) shouldBe long
      noException should be thrownBy read / 3
    }

    "refuse to write a number JSON has no form for, and say so" in {
      List(Double.NaN, Double.PositiveInfinity).foreach { number =>
        intercept[IllegalArgumentException](JsonBytes.writeString(number)).getMessage should startWith("a value has no JSON form")
      }
    }

    "name what was expected and where, never the value that came" in {
      def refusal[A: JsonCodec](json: String): String = intercept[JsonError](JsonBytes.readString[A](json)).getMessage

      refusal[Status]("\"secret\"") should (include("Draft, Published") and not include "secret")
      refusal[Map[Int, Int]]("""{"a":1}""") shouldBe "a: the key is not an Int"
      refusal[Map[java.util.UUID, Int]]("""{"a":1}""") shouldBe "a: the key is not a UUID"
    }

    "refuse RawJson that only looks like JSON" in {
      val broken =
        List("", " ", "truX", "tru", "[1,]", "[,1]", "{'a':1}", "{a:1}", """{"a" 1}""", """{"a":1,}""", "01", "1.", "-", "1e", "+1", ".5", "[1 2]", "[1}", "\"a\nb\"") ++
          List("\"a", """"\x"""", """"\u12g4"""", "nul", "[1]]", "{}{}", "NaN")
      broken.foreach(text => withClue(s"<$text>: ")(an[IllegalArgumentException] should be thrownBy RawJson(text)))

      val sound = List("0", "-0.5e+10", "1E5", "null", " [ ] ", "{ }", """{"a":[1,{"b":null}],"c":"\u00fC\\ ü"}""", "[[],[[]],{}]", "\"\"")
      sound.foreach(text => withClue(s"<$text>: ")(noException should be thrownBy RawJson(text)))
      noException should be thrownBy RawJson("[" * 100000 + "]" * 100000)
    }

    "carry RawJson as it is, and refuse text that is not one JSON value" in {
      JsonBytes.writeString(List(RawJson("""{ "a": 1 }"""), RawJson("2"))) shouldBe """[{ "a": 1 },2]"""
      JsonBytes.readString[List[RawJson]]("""[{"a":[1]},null]""").map(_.text) shouldBe List("""{"a":[1]}""", "null")
      an[IllegalArgumentException] should be thrownBy RawJson("""{"a":""")
      an[IllegalArgumentException] should be thrownBy RawJson("1 2")
    }

    "be usable from inside one another" in {
      given JsonCodec[Plain] = JsonCodec[String].imap(text =>
        JsonBytes.readString[List[Int]](text) match
          case a :: _ => Plain(a, text)
          case Nil    => Plain(0, text)
      )(plain => JsonBytes.writeString(List(plain.a)))

      JsonBytes.writeString(List(Plain(1, ""), Plain(2, ""))) shouldBe """["[1]","[2]"]"""
      JsonBytes.readString[List[Plain]]("""["[1]","[2]"]""").map(_.a) shouldBe List(1, 2)
    }
  }
