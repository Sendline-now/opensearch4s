package opensearch4s.benchmarks

import java.util.UUID
import java.time.{Instant, LocalDate, LocalDateTime, OffsetDateTime, ZoneOffset}

import scala.compiletime.testing.typeChecks

import io.circe.parser.parse
import io.circe.derivation.renaming
import io.circe.{Codec, Decoder, Encoder}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import com.sksamuel.elastic4s.requests.get.GetResponse
import com.sksamuel.elastic4s.{HitReader, Indexable, JacksonSupport}
import io.circe.derivation.{Configuration, ConfiguredCodec, ConfiguredEnumCodec}
import com.sksamuel.elastic4s.circe.{hitReaderWithCirce, indexableWithCirce}

import opensearch4s.circe.CirceCodec
import opensearch4s.json.{FieldNaming, JsonBytes, JsonCodec, JsonCodecConfig, JsonError}

object ComingFromElastic4sFormatSpec:

  final case class Stored(
      id: UUID,
      title: String,
      subtitle: Option[String],
      price: BigDecimal,
      total: BigInt,
      rating: Double,
      weight: Float,
      views: Long,
      isPublic: Boolean,
      createdAt: Instant,
      day: LocalDate,
      tags: List[String],
      attributes: Map[String, String],
      sizes: Map[Int, Option[Long]],
  ) derives Codec.AsObject

  object Stored:
    given nulls: JsonCodecConfig   = JsonCodecConfig.Default.withOmitNoneFields(false)
    given codec: JsonCodec[Stored] = JsonCodec.derived

  val stored: Stored = Stored(
    id = UUID(1, 2),
    title = "A “quiet” keyboard \\ 键盘",
    subtitle = None,
    price = BigDecimal("12.50"),
    total = BigInt("123456789012345678901234567890"),
    rating = 1.0,
    weight = 0.1f,
    views = Long.MaxValue,
    isPublic = true,
    createdAt = Instant.parse("2026-01-02T03:04:05.123456Z"),
    day = LocalDate.of(2026, 1, 2),
    tags = List("a", "b"),
    attributes = Map("layout" -> "iso"),
    sizes = Map(1 -> Some(2L), 2 -> None),
  )

  final case class Defaults(id: String, subtitle: Option[String], tags: List[String] = List("new"), stars: Int = 3) derives JsonCodec

  object Defaults:
    val circe: Codec[Defaults]     = Codec.AsObject.derived
    val defaulted: Codec[Defaults] = ConfiguredCodec.derived(using Configuration.default.withDefaults)

    val withDefaults: JsonCodec[Defaults] =
      given JsonCodecConfig = JsonCodecConfig.Default.withDecodeMissingAsDefault(true)
      JsonCodec.derived

  sealed trait Payment
  final case class Card(last4: String)    extends Payment
  final case class Cash(currency: String) extends Payment
  case object Free                        extends Payment

  object Payment:
    val wrapped: Codec[Payment]     = Codec.AsObject.derived
    val typed: Codec[Payment]       = ConfiguredCodec.derived(using Configuration.default.withDiscriminator("type"))
    val derived: JsonCodec[Payment] = JsonCodec.derived

  enum Status:
    case Draft, Published

  object Status:
    val wrapped: Codec[Status]     = Codec.AsObject.derived
    val derived: JsonCodec[Status] = JsonCodec.derived

    val named: Codec[Status] =
      given Configuration = Configuration.default
      ConfiguredEnumCodec.derived

  final case class Order(id: String, payment: Payment)

  object Order:
    private given Codec[Payment]     = Payment.wrapped
    private given JsonCodec[Payment] = CirceCodec()

    val circe: Codec[Order]       = Codec.AsObject.derived
    val derived: JsonCodec[Order] = JsonCodec.derived

  final case class Named(firstName: String, userID: String, homeURL: String)

  object Named:
    val circe: Codec[Named] = ConfiguredCodec.derived(using Configuration.default.withSnakeCaseMemberNames)

    val derived: JsonCodec[Named] =
      given JsonCodecConfig = JsonCodecConfig.Default.withFieldNaming(name => renaming.snakeCase(name))
      JsonCodec.derived

    val ownNames: JsonCodec[Named] =
      given JsonCodecConfig = JsonCodecConfig.SnakeCase
      JsonCodec.derived

  def written[A](value: A)(using Encoder[A]): String = summon[Indexable[A]].json(value)

  def hit(source: String): GetResponse = JacksonSupport.mapper.readValue[GetResponse](s"""{"_id":"1","found":true,"_source":$source}""")

  def read[A](source: String)(using Decoder[A]): A = hit(source).to[A](using summon[HitReader[A]])

end ComingFromElastic4sFormatSpec

final class ComingFromElastic4sFormatSpec extends AnyWordSpec, Matchers:
  import ComingFromElastic4sFormatSpec.*

  private def same[A](value: A)(using Encoder[A], Decoder[A], JsonCodec[A]) =
    val (before, after) = (written(value), JsonBytes.writeString(value))
    parse(after) shouldBe parse(before)
    JsonBytes.readString[A](before) shouldBe value
    read[A](after) shouldBe value

  "A document that elastic4s stored through circe" should {

    "be read and written the same by a derived codec that keeps the nulls" in {
      same(stored)
      written(stored) should include(""""subtitle":null""")
    }

    "lose only its nulls with the default settings, and both sides still read it" in {
      val short = Defaults("1", None)

      written(short)(using Defaults.circe) shouldBe """{"id":"1","subtitle":null,"tags":["new"],"stars":3}"""
      JsonBytes.writeString(short) shouldBe """{"id":"1","tags":["new"],"stars":3}"""
      read[Defaults]("""{"id":"1","tags":["new"],"stars":3}""")(using Defaults.circe) shouldBe short
      JsonBytes.readString[Defaults]("""{"id":"1","subtitle":null,"tags":["new"],"stars":3}""") shouldBe short
    }

    "be the same through CirceCodec, which prints what circe printed" in {
      val codec = CirceCodec[Stored]()
      JsonBytes.writeString(stored)(using codec) shouldBe written(stored)
      JsonBytes.readString(written(stored))(using codec) shouldBe stored
    }

    "have its missing list read as an empty one, where circe refuses it" in {
      val short = """{"id":"1","subtitle":null,"stars":3}"""

      an[Exception] should be thrownBy read[Defaults](short)(using Defaults.circe)
      JsonBytes.readString[Defaults](short).tags shouldBe Nil
    }

    "have its missing fields read as defaults when both are told to" in {
      val short = """{"id":"1"}"""

      read[Defaults](short)(using Defaults.defaulted) shouldBe Defaults("1", None)
      JsonBytes.readString(short)(using Defaults.withDefaults) shouldBe Defaults("1", None)
      a[JsonError] should be thrownBy JsonBytes.readString[Defaults](short)
    }

    "have a stored null read as the default by circe alone" in {
      val tags  = """{"id":"1","tags":null}"""
      val stars = """{"id":"1","stars":null}"""

      read[Defaults](tags)(using Defaults.defaulted).tags shouldBe List("new")
      JsonBytes.readString(tags)(using Defaults.withDefaults).tags shouldBe Nil

      read[Defaults](stars)(using Defaults.defaulted).stars shouldBe 3
      a[JsonError] should be thrownBy JsonBytes.readString(stars)(using Defaults.withDefaults)
    }
  }

  "A sealed trait" should {

    "be wrapped by circe and tagged here, and neither reads the other" in {
      written[Payment](Card("4242"))(using Payment.wrapped) shouldBe """{"Card":{"last4":"4242"}}"""
      JsonBytes.writeString[Payment](Card("4242"))(using Payment.derived) shouldBe """{"type":"Card","last4":"4242"}"""

      a[JsonError] should be thrownBy JsonBytes.readString[Payment]("""{"Card":{"last4":"4242"}}""")(using Payment.derived)
      an[Exception] should be thrownBy read[Payment]("""{"type":"Card","last4":"4242"}""")(using Payment.wrapped)
    }

    "be the same with circe's withDiscriminator(\"type\")" in {
      List[Payment](Card("4242"), Cash("EUR"), Free).foreach(same(_)(using Payment.typed, Payment.typed, Payment.derived))
    }

    "keep circe's form inside a derived codec when CirceCodec is given for it" in {
      same(Order("1", Card("4242")))(using Order.circe, Order.circe, Order.derived)
      JsonBytes.writeString(Order("1", Free))(using Order.derived) shouldBe """{"id":"1","payment":{"Free":{}}}"""
    }
  }

  "An enum without fields" should {

    "be an object for circe's Codec.AsObject and a string here" in {
      written(Status.Draft)(using Status.wrapped) shouldBe """{"Draft":{}}"""
      JsonBytes.writeString(Status.Draft)(using Status.derived) shouldBe """"Draft""""
      a[JsonError] should be thrownBy JsonBytes.readString[Status]("""{"Draft":{}}""")(using Status.derived)
    }

    "be the same as circe's ConfiguredEnumCodec" in {
      Status.values.foreach { status =>
        JsonBytes.writeString(status)(using Status.derived) shouldBe written(status)(using Status.named)
        JsonBytes.readString(written(status)(using Status.named))(using Status.derived) shouldBe status
      }
    }
  }

  "Snake case" should {

    "be the same with circe's own function and differ on acronyms without it" in {
      val named = Named("Ann", "7", "http://localhost")

      same(named)(using Named.circe, Named.circe, Named.derived)
      Named.derived.fieldName("userID") shouldBe "user_id"
      Named.ownNames.fieldName("userID") shouldBe "user_i_d"
      a[JsonError] should be thrownBy JsonBytes.readString(written(named)(using Named.circe))(using Named.ownNames)
    }

    "reach queries through CirceCodec only when it is told" in {
      CirceCodec[Named](name => renaming.snakeCase(name))(using Named.circe, Named.circe).fieldName("userID") shouldBe "user_id"
      CirceCodec[Named]()(using Named.circe, Named.circe).fieldName("userID") shouldBe "userID"
      CirceCodec[Named](FieldNaming.snakeCase)(using Named.circe, Named.circe).fieldName("firstName") shouldBe "first_name"
    }
  }

  "Dates and times" should {

    "leave out zero seconds here, and be read by both" in {
      val local  = LocalDateTime.of(2026, 1, 2, 3, 4)
      val offset = OffsetDateTime.of(local, ZoneOffset.ofHours(2))

      written(local) shouldBe """"2026-01-02T03:04:00""""
      JsonBytes.writeString(local) shouldBe """"2026-01-02T03:04""""
      written(offset) shouldBe """"2026-01-02T03:04:00+02:00""""
      JsonBytes.writeString(offset) shouldBe """"2026-01-02T03:04+02:00""""

      JsonBytes.readString[LocalDateTime](written(local)) shouldBe local
      JsonBytes.readString[OffsetDateTime](written(offset)) shouldBe offset
      io.circe.parser.decode[LocalDateTime](JsonBytes.writeString(local)) shouldBe Right(local)
      io.circe.parser.decode[OffsetDateTime](JsonBytes.writeString(offset)) shouldBe Right(offset)
    }

    "have no codec here for the types circe has one for" in {
      typeChecks("summon[JsonCodec[java.time.Instant]]") shouldBe true
      typeChecks("summon[Encoder[java.time.ZonedDateTime]]") shouldBe true
      typeChecks("summon[JsonCodec[java.time.ZonedDateTime]]") shouldBe false
      typeChecks("summon[Encoder[java.time.Duration]]") shouldBe true
      typeChecks("summon[JsonCodec[java.time.Duration]]") shouldBe false
      typeChecks("summon[Encoder[java.time.LocalTime]]") shouldBe true
      typeChecks("summon[JsonCodec[java.time.LocalTime]]") shouldBe false
      typeChecks("summon[Encoder[Either[Int, String]]]") shouldBe false
      typeChecks("summon[Encoder[(Int, String)]]") shouldBe true
      typeChecks("summon[JsonCodec[(Int, String)]]") shouldBe false
    }
  }

  "A long decimal" should {

    "be read whole here and through a Double by elastic4s" in {
      val source = """{"price":12345678901234567890.123456789}"""

      hit(source).sourceAsString shouldBe """{"price":1.2345678901234567E19}"""
      JsonBytes.readString[Map[String, BigDecimal]](source) shouldBe Map("price" -> BigDecimal("12345678901234567890.123456789"))
    }
  }
