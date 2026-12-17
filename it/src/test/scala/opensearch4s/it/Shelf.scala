package opensearch4s.it

import java.util.UUID
import java.time.{Instant, LocalDate}

import opensearch4s.{GeoPoint, Sku}
import opensearch4s.Catalogue.{Maker, Product, Review, Status}

object Shelf:
  val Acme: Maker = Maker("ACME", Some("DE"), LocalDate.of(1990, 5, 1))
  val Bolt: Maker = Maker("Bolt", None, LocalDate.of(2005, 3, 2))

  val Berlin: GeoPoint  = GeoPoint(52.52, 13.405)
  val Potsdam: GeoPoint = GeoPoint(52.39, 13.06)
  val Munich: GeoPoint  = GeoPoint(48.137, 11.575)

  def id(number: Long): UUID = UUID(0, number)

  val quiet: Product = Product(
    id = id(1),
    sku = Sku("KB-1"),
    title = "Quiet mechanical keyboard",
    description = None,
    status = Status.Published,
    price = BigDecimal("129.90"),
    stockCount = 5,
    inStock = true,
    tags = List("keyboard", "quiet"),
    maker = Acme,
    reviews = List(Review("ann", 5, "great keys"), Review("bob", 2, "still too loud")),
    location = Some(Berlin),
    embedding = Vector(1f, 0f, 0f),
    releasedAt = Instant.parse("2025-01-15T10:00:00Z"),
    attributes = Map("layout" -> "iso"),
  )

  val loud: Product = quiet.copy(
    id = id(2),
    sku = Sku("KB-2"),
    title = "Loud mechanical keyboard",
    description = Some("clicky switches"),
    price = BigDecimal("79.50"),
    stockCount = 0,
    inStock = false,
    tags = List("keyboard"),
    reviews = List(Review("ann", 3, "fine")),
    location = Some(Potsdam),
    embedding = Vector(0.9f, 0.1f, 0f),
    releasedAt = Instant.parse("2025-02-20T10:00:00Z"),
  )

  val mouse: Product = quiet.copy(
    id = id(3),
    sku = Sku("MS*1"),
    title = "Wireless mouse",
    price = BigDecimal("39.99"),
    stockCount = 12,
    tags = List("mouse", "wireless"),
    maker = Bolt,
    reviews = Nil,
    location = Some(Munich),
    embedding = Vector(0f, 1f, 0f),
    releasedAt = Instant.parse("2024-11-30T23:30:00Z"),
    attributes = Map.empty,
  )

  val display: Product = mouse.copy(
    id = id(4),
    sku = Sku("DS-1"),
    title = "Prototype display",
    status = Status.Draft,
    price = BigDecimal("999.00"),
    stockCount = 1,
    tags = Nil,
    location = None,
    embedding = Vector(0f, 0f, 1f),
    releasedAt = Instant.parse("2023-06-01T00:00:00Z"),
  )

  val all: List[Product] = List(quiet, loud, mouse, display)
