package opensearch4s.benchmarks

import java.time.{Instant, LocalDate}

import io.circe.Codec

import opensearch4s.json.JsonCodec
import opensearch4s.{Fields, Index}
import opensearch4s.benchmarks.sdk.{JavaMaker, JavaProduct}

import scala.jdk.CollectionConverters.given

object Shop:
  final case class Maker(name: String, country: Option[String], founded: LocalDate) derives JsonCodec, Codec.AsObject

  final case class Product(
      id: String,
      title: String,
      description: Option[String],
      price: Double,
      stock: Int,
      inStock: Boolean,
      tags: List[String],
      maker: Maker,
      ratings: Vector[Int],
      releasedAt: Instant,
  ) derives JsonCodec, Codec.AsObject

  object Makers extends Fields[Maker]:
    val name = field.keyword(_.name)

  object Products extends Index[Product, String]("products", _.id):
    val title      = field.text(_.title)
    val price      = field.number(_.price)
    val stock      = field.number(_.stock)
    val inStock    = field.boolean(_.inStock)
    val tags       = field.keyword(_.tags)
    val maker      = field.obj(_.maker, Makers)
    val releasedAt = field.date(_.releasedAt)

  def product(number: Int): Product = Product(
    id = s"product-$number",
    title = s"Quiet mechanical keyboard, model $number",
    description = Option.when(number % 2 == 0)("A keyboard with “tactile” switches, for an office or a home"),
    price = 79.5 + number,
    stock = number   % 40,
    inStock = number % 40 > 0,
    tags = List("keyboard", "quiet", "office"),
    maker = Maker("ACME", Some("DE"), LocalDate.of(1990, 5, 1)),
    ratings = Vector(5, 4, 5, 3, 4),
    releasedAt = Instant.ofEpochSecond(1_760_000_000L + number * 60),
  )

  def toJava(product: Product): JavaProduct =
    JavaProduct(
      product.id,
      product.title,
      product.description.orNull,
      product.price,
      product.stock,
      product.inStock,
      product.tags.asJava,
      JavaMaker(product.maker.name, product.maker.country.orNull, product.maker.founded),
      product.ratings.map(Integer.valueOf).asJava,
      product.releasedAt,
    )
