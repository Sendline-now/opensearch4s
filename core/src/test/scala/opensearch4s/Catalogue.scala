package opensearch4s

import java.util.UUID
import java.time.{Instant, LocalDate}

import opensearch4s.json.{JsonCodec, JsonCodecConfig, RawJson, notStored, stored}

object Catalogue:

  enum Status derives JsonCodec:
    case Draft, Published

  final case class Maker(name: String, country: Option[String], founded: LocalDate) derives JsonCodec

  final case class Review(author: String, stars: Int, text: String) derives JsonCodec

  final case class Product(
      id: UUID,
      sku: Sku,
      title: String,
      @stored("descr") description: Option[String],
      status: Status,
      price: BigDecimal,
      stockCount: Int,
      inStock: Boolean,
      tags: List[String],
      maker: Maker,
      reviews: List[Review],
      location: Option[GeoPoint],
      embedding: Vector[Float],
      releasedAt: Instant,
      attributes: Map[String, String],
      @notStored cached: Option[String] = None,
  )

  object Product:
    given JsonCodecConfig    = JsonCodecConfig.SnakeCase
    given JsonCodec[Product] = JsonCodec.derived

  object Makers extends Fields[Maker]:
    val name    = field.keyword(_.name)
    val country = field.keyword(_.country)
    val founded = field.date(_.founded)

  object Reviews extends Fields[Review]:
    val author = field.keyword(_.author)
    val stars  = field.number(_.stars)
    val text   = field.text(_.text)

  object Products extends Index[Product, UUID]("products", _.id):
    val id          = field.keyword(_.id)
    val sku         = field.keyword(_.sku, _.ignoreAbove(64))
    val title       = field.text(_.title, _.analyzer("english"))
    val titleRaw    = field.variant(title, "raw").keyword
    val description = field.text(_.description)
    val status      = field.keyword(_.status)
    val price       = field.scaledFloat(_.price, scalingFactor = 100)
    val stockCount  = field.number(_.stockCount)
    val inStock     = field.boolean(_.inStock)
    val tags        = field.keyword(_.tags)
    val maker       = field.obj(_.maker, Makers)
    val reviews     = field.nested(_.reviews, Reviews)
    val location    = field.geoPoint(_.location)
    val embedding   = field.vector(_.embedding, dimension = 3)
    val releasedAt  = field.date(_.releasedAt)
    val attributes  = field.raw(_.attributes, RawJson("""{"type":"object","dynamic":true}"""))

    override def indexSettings: IndexSettings   = IndexSettings.Default.withShards(1).withReplicas(0)
    override def unmappedFields: UnmappedFields = UnmappedFields.Rejected
